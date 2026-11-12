#!/usr/bin/env bash
# PJM 存量 ODS varchar(500) -> text；保留数据，保存并恢复其直属 STG 视图。
# bash migrate-pjm-ods-text.sh check
# bash migrate-pjm-ods-text.sh apply
# PG_CONTAINER / PG_DATABASE / BACKUP_DIR 可覆盖；默认识别部署中的 dts-pg，库 biadmin。
set -euo pipefail
umask 077
mode=${1:-check}
[[ "$mode" == check || "$mode" == apply ]] || { echo "用法：bash $0 check|apply" >&2; exit 2; }
[[ $# -le 1 ]] || { echo "不支持多余参数" >&2; exit 2; }
pg=${PG_CONTAINER:-$(docker ps --filter label=com.docker.compose.service=dts-pg --format '{{.Names}}')}
[[ -n "$pg" && "$pg" != *$'\n'* ]] || { echo "找不到唯一运行中的 dts-pg；请指定 PG_CONTAINER" >&2; exit 1; }
db=${PG_DATABASE:-biadmin}
psql=(docker exec -i "$pg" sh -c 'db=$1; shift; exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$db" "$@"' sh "$db")
dump=(docker exec -i "$pg" sh -c 'db=$1; shift; exec pg_dump -U "$POSTGRES_USER" -d "$db" "$@"' sh "$db")
targets="'ods_budget_v2','ods_material_info_v2','ods_progress_measure_v2','ods_project_subject_domain_v2','ods_quality_issue_v2','ods_quality_measure_v2','ods_risk_info_v2','ods_risk_measure_v2','ods_tech_state_measure_v2','ods_tech_state_v2'"
tables_sql="SELECT c.oid,c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relname IN ($targets)"
changes_sql="SELECT c.oid,c.relname,a.attname FROM ($tables_sql) c JOIN pg_attribute a ON a.attrelid=c.oid WHERE a.attnum>0 AND NOT a.attisdropped AND a.atttypid='varchar'::regtype AND a.atttypmod=504"
views_sql="SELECT DISTINCT v.oid,n.nspname,v.relname,v.relkind FROM ($changes_sql) t JOIN pg_depend d ON d.refobjid=t.oid AND d.refclassid='pg_class'::regclass JOIN pg_rewrite r ON r.oid=d.objid AND d.classid='pg_rewrite'::regclass JOIN pg_class v ON v.oid=r.ev_class JOIN pg_namespace n ON n.oid=v.relnamespace WHERE v.oid<>t.oid"
echo "目标数据库：$db；容器：$pg"
"${psql[@]}" -P pager=off -c "SELECT relname AS ods_table,count(*) AS varchar500_fields FROM ($changes_sql) t GROUP BY relname ORDER BY relname;" -c "SELECT nspname,relname,relkind FROM ($views_sql) v ORDER BY relname;"
[[ "$mode" == apply ]] || exit 0
change_count=$("${psql[@]}" -Atq -c "SELECT count(*) FROM ($changes_sql) c")
[[ "$change_count" =~ ^[0-9]+$ ]] || { echo "无法读取字段数量" >&2; exit 1; }
if [[ "$change_count" == 0 ]]; then
  echo "没有待扩容的 varchar(500) 字段，无需执行。"
  exit 0
fi
# 只处理普通 ODS 表和对应直属 STG 视图；其他依赖交由管理员核对。
"${psql[@]}" -q <<SQL
DO \$preflight\$
BEGIN
  IF EXISTS (SELECT 1 FROM ($tables_sql) t JOIN pg_class c ON c.oid=t.oid WHERE c.relkind<>'r') THEN
    RAISE EXCEPTION '目标中含普通表以外的对象，停止';
  END IF;
  IF EXISTS (SELECT 1 FROM ($views_sql) v WHERE v.relkind<>'v' OR v.nspname<>'public'
    OR v.relname NOT IN (SELECT 'stg_pm__'||substring(relname FROM 5) FROM ($tables_sql) t)) THEN
    RAISE EXCEPTION '发现对应 STG 以外的依赖，停止；请人工核对';
  END IF;
END
\$preflight\$;
SQL
table_names=$("${psql[@]}" -Atq -c "SELECT 'public.'||relname FROM ($tables_sql) t ORDER BY relname")
view_names=$("${psql[@]}" -Atq -c "SELECT nspname||'.'||relname FROM ($views_sql) v ORDER BY relname")
snapshot=$("${psql[@]}" -Atq -c "SELECT md5(coalesce(string_agg(oid::text||':'||nspname||':'||relname||':'||relkind::text||':'||pg_get_viewdef(oid)||':'||coalesce((SELECT relowner::text||':'||coalesce(relacl::text,'')||':'||coalesce(reloptions::text,'')||':'||coalesce(obj_description(oid,'pg_class'),'') FROM pg_class WHERE oid=v.oid),''),'|' ORDER BY oid),'')) FROM ($views_sql) v")
backup=$(mktemp -d "${BACKUP_DIR:-/var/tmp}/pjm-ods-text-$(date +%Y%m%d-%H%M%S)-XXXXXX")
opts=()
while IFS= read -r name; do [[ -z "$name" ]] || opts+=(--table "$name"); done <<< "$table_names"
view_opts=()
while IFS= read -r name; do [[ -z "$name" ]] || view_opts+=(--table "$name"); done <<< "$view_names"
echo "备份目录：$backup"
"${dump[@]}" --format=custom "${opts[@]}" "${view_opts[@]}" > "$backup/before.dump"
if [[ ${#view_opts[@]} -gt 0 ]]; then
  "${dump[@]}" --schema-only "${view_opts[@]}" > "$backup/views.sql"
else
  : > "$backup/views.sql"
fi
{
cat <<SQL
BEGIN;
SET LOCAL lock_timeout='10s';
SET LOCAL statement_timeout='5min';
CREATE TEMP TABLE pjm_text_targets AS $tables_sql;
DO \$lock\$
DECLARE t record;
BEGIN
  FOR t IN SELECT relname FROM pjm_text_targets ORDER BY relname LOOP
    EXECUTE format('LOCK TABLE public.%I IN ACCESS EXCLUSIVE MODE',t.relname);
  END LOOP;
END
\$lock\$;
CREATE TEMP TABLE pjm_text_changes AS $changes_sql;
CREATE TEMP TABLE pjm_text_views AS $views_sql;
DO \$verify_plan\$
BEGIN
  IF EXISTS (SELECT 1 FROM pjm_text_views v WHERE v.relkind<>'v' OR v.nspname<>'public'
    OR v.relname NOT IN (SELECT 'stg_pm__'||substring(relname FROM 5) FROM pjm_text_targets)) THEN
    RAISE EXCEPTION '锁定表后发现 STG 以外的依赖，停止';
  END IF;
  IF (SELECT count(*) FROM pjm_text_changes)<>$change_count THEN
    RAISE EXCEPTION '备份后字段结构有变化，未执行；请重新 check/apply';
  END IF;
  IF (SELECT md5(coalesce(string_agg(oid::text||':'||nspname||':'||relname||':'||relkind::text||':'||pg_get_viewdef(oid)||':'||coalesce((SELECT relowner::text||':'||coalesce(relacl::text,'')||':'||coalesce(reloptions::text,'')||':'||coalesce(obj_description(oid,'pg_class'),'') FROM pg_class WHERE oid=v.oid),''),'|' ORDER BY oid),'')) FROM pjm_text_views v)<>'$snapshot' THEN
    RAISE EXCEPTION '备份后视图定义有变化，未执行；请重新 check/apply';
  END IF;
END
\$verify_plan\$;
CREATE TEMP TABLE pjm_text_data(table_name text,rows bigint,digest text);
DO \$snapshot_data\$
DECLARE t record;
BEGIN
  FOR t IN SELECT relname FROM pjm_text_targets ORDER BY relname LOOP
    EXECUTE format('INSERT INTO pjm_text_data SELECT %L,count(*),md5(coalesce(string_agg(md5(row_to_json(t)::text),%L ORDER BY md5(row_to_json(t)::text)),%L)) FROM public.%I t',t.relname,'','',t.relname);
  END LOOP;
END
\$snapshot_data\$;
DO \$migrate\$
DECLARE v record; t record; alters text;
BEGIN
  FOR v IN SELECT * FROM pjm_text_views ORDER BY relname LOOP
    EXECUTE format('DROP VIEW %I.%I RESTRICT',v.nspname,v.relname);
  END LOOP;
  FOR t IN SELECT DISTINCT relname FROM pjm_text_changes ORDER BY relname LOOP
    SELECT string_agg(format('ALTER COLUMN %I TYPE text',attname),', ' ORDER BY attname) INTO alters
      FROM pjm_text_changes WHERE relname=t.relname;
    EXECUTE format('ALTER TABLE public.%I %s',t.relname,alters);
  END LOOP;
END
\$migrate\$;
SQL
cat "$backup/views.sql"
cat <<'SQL'
DO $validate$
DECLARE t record; v record; actual_rows bigint; actual_digest text;
BEGIN
  IF EXISTS (SELECT 1 FROM pjm_text_changes c LEFT JOIN pg_attribute a ON a.attrelid=c.oid AND a.attname=c.attname AND NOT a.attisdropped WHERE a.atttypid IS DISTINCT FROM 'text'::regtype::oid) THEN
    RAISE EXCEPTION '字段扩容后类型不符，全部回滚';
  END IF;
  FOR t IN SELECT * FROM pjm_text_data LOOP
    EXECUTE format('SELECT count(*),md5(coalesce(string_agg(md5(row_to_json(t)::text),%L ORDER BY md5(row_to_json(t)::text)),%L)) FROM public.%I t','','',t.table_name) INTO actual_rows,actual_digest;
    IF actual_rows<>t.rows OR actual_digest<>t.digest THEN
      RAISE EXCEPTION '表 % 数据核对不一致，全部回滚',t.table_name;
    END IF;
  END LOOP;
  FOR v IN SELECT * FROM pjm_text_views LOOP
    IF to_regclass(format('%I.%I',v.nspname,v.relname)) IS NULL THEN
      RAISE EXCEPTION '视图 % 未恢复，全部回滚',v.relname;
    END IF;
    EXECUTE format('SELECT * FROM %I.%I LIMIT 0',v.nspname,v.relname);
  END LOOP;
END
$validate$;
SELECT count(*) AS widened_fields FROM pjm_text_changes;
SELECT * FROM pjm_text_data ORDER BY table_name;
COMMIT;
SQL
} > "$backup/migration.sql"
"${psql[@]}" -f - < "$backup/migration.sql" > "$backup/apply.log" 2>&1 || { cat "$backup/apply.log" >&2; echo "执行失败，请核对 $backup/apply.log 的 COMMIT 状态；事务内步骤失败会回滚" >&2; exit 1; }
cat "$backup/apply.log"
echo "扩容成功，ODS 数据已核对，原 STG 视图已恢复。备份：$backup/before.dump"
echo "请重新生成新包的导入预览，完成 ODS 结构确认/构建，再重新绑定接入任务。"
