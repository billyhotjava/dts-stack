#!/usr/bin/env bash
# 扩大已有 ODS 表业务字段容量：保留数据，依赖这些表的视图按原定义恢复。
set -euo pipefail
umask 077

usage() {
    cat <<'USAGE'
已有 ODS 表字段改为 text（手工运行，不随补丁自动执行）
  bash tools/widen-ods-text.sh check                 查看哪些字段要改、会影响哪些视图，不改库
  bash tools/widen-ods-text.sh apply --yes           备份后改为 text，并恢复视图
  末尾可加表名，只处理这些表，例如：
  bash tools/widen-ods-text.sh check ods_tech_state_v2
  专利台账旧模板未升级时，显式指定专利表：
  bash tools/widen-ods-text.sh check ods_patent_register
  bash tools/widen-ods-text.sh apply --yes ods_patent_register
  按设备管理（EQP）模型包核对时，显式指定要处理的表：
  bash tools/widen-ods-text.sh check ods_eqp_project_info ods_eqp_node_plan_import ods_eqp_payment_plan ods_eqp_risk

默认依据平台 ODS 模板，只放宽实表中仍为 varchar(n) 的对应业务字段。
显式指定专利或 EQP 表名时，正式模型包声明为 text 的业务字段也纳入检查，即使平台模板尚未更新。
_dts_ 开头的技术字段不改。apply 前请暂停相关表的文件接入和模型构建。
USAGE
}

die() { printf '[停止] %s\n' "$*" >&2; exit 1; }

action=${1:-}
case "$action" in
    check) shift ;;
    apply) [[ "${2:-}" == --yes ]] || { usage >&2; exit 2; }; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
esac

ident='^[A-Za-z_][A-Za-z0-9_]{0,62}$'
use_patent_model=false
use_eqp_model=false
for t in "$@"; do
    [[ "$t" =~ $ident ]] || die "表名不合法：$t（只写 public 下的表名，如 ods_tech_state_v2）"
    case "$t" in
        ods_patent_register) use_patent_model=true ;;
        ods_eqp_project_info|ods_eqp_node_plan_import|ods_eqp_payment_plan|ods_eqp_risk) use_eqp_model=true ;;
    esac
done

stack=${DTS_STACK_DIR:-/data/dts-stack}
[[ -f "$stack/.env" ]] || die "找不到 $stack/.env"
env_value() { sed -nE "s/^$1=[\"']?([^\"' ]+)[\"']?.*\$/\\1/p" "$stack/.env" | tail -1; }
db=${PG_DATABASE:-$(env_value PG_DB_BIADMIN)}
platform_db=${PG_PLATFORM_DATABASE:-$(env_value PG_DB_DTPS)}
[[ -n "$db" ]] || die "$stack/.env 中没有 PG_DB_BIADMIN"
[[ -n "$platform_db" ]] || die "$stack/.env 中没有 PG_DB_DTPS"
pg=${PG_CONTAINER:-$(docker ps --filter label=com.docker.compose.service=dts-pg --format '{{.Names}}')}
[[ -n "$pg" && "$pg" != *$'\n'* ]] || die "找不到唯一运行中的 dts-pg 容器；可用 PG_CONTAINER=容器名 指定"

psql_in() { local d=$1; shift; docker exec -i "$pg" sh -c 'db=$1; shift; exec psql -X -q -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "$db" "$@"' sh "$d" "$@"; }
psql_cmd=(psql_in "$db")
dump_cmd=(docker exec -i "$pg" sh -c 'db=$1; shift; exec pg_dump -U "${POSTGRES_USER:-postgres}" -d "$db" "$@"' sh "$db")

# 先合并同表同列的平台模板声明。仅为显式选中的表补入专利 r5、EQP r3 模型包的 TEXT 字段。
[[ "$(psql_in "$platform_db" -At -c "SELECT to_regclass('public.modeling_ods_template') IS NOT NULL")" == t ]] ||
    die "平台库 $platform_db 中没有 ODS 模板（modeling_ods_template），请先完成 1123 补丁升级"
scope_list=""
arg_filter=""
model_filter=false
if [[ $# -gt 0 ]]; then
    scope_list=$(printf ",'%s'" "$@" | cut -c2-)
    model_filter="t.table_name IN ($scope_list)"
    arg_filter="AND $model_filter"
fi
template_rows=$(psql_in "$platform_db" -At -F '|' -c "
  WITH candidates AS (
    SELECT t.table_name, c->>'name' AS column_name,
           bool_and(lower(coalesce(c->>'dataType', c->>'data_type', '')) = 'text'
                    OR (lower(coalesce(c->>'dataType', c->>'data_type', '')) IN ('string', 'varchar', 'character varying')
                        AND coalesce(c->>'length', '') = '')) AS is_text
      FROM modeling_ods_template t CROSS JOIN LATERAL jsonb_array_elements(t.columns_json) c
     WHERE t.schema_name = 'public' AND c->>'name' NOT LIKE '\\_dts\\_%' AND c->>'name' <> 'id' $arg_filter
     GROUP BY 1, 2
    UNION ALL
    SELECT t.table_name, unnest(t.column_names), true
      FROM (VALUES
        ('ods_patent_register', ARRAY[
            'seq_no', 'patent_name', 'patent_type', 'patent_no', 'application_date', 'authorization_date',
            'first_publication_date', 'patentee', 'inventors', 'department_name', 'agency_name', 'patent_status'
        ]),
        ('ods_eqp_project_info', ARRAY[
            'seq_no', 'parent_device_no', 'device_no', 'device_name', 'resp_unit', 'resp_person',
            'capability_deadline', 'approved_amount', 'contract_amount', 'paid_amount', 'unpaid_amount', 'deduction_amount'
        ]),
        ('ods_eqp_node_plan_import', ARRAY[
            'seq_no', 'device_no', 'device_name', 'node_name', 'plan_finish_date', 'actual_finish_date'
        ]),
        ('ods_eqp_payment_plan', ARRAY[
            'seq_no', 'device_no', 'device_name', 'payment_node_name', 'payment_condition', 'payment_ratio',
            'plan_payment_date', 'actual_payment_date'
        ]),
        ('ods_eqp_risk', ARRAY[
            'seq_no', 'project_no', 'project_name', 'risk_name', 'risk_desc', 'risk_category', 'control_finish_date',
            'actual_finish_date', 'lead_leader', 'lead_dept', 'resp_person', 'risk_level'
        ])
      ) AS t(table_name, column_names)
     WHERE $model_filter
  )
  SELECT table_name, column_name, bool_or(is_text)
    FROM candidates GROUP BY 1, 2 ORDER BY 1, 2")
values=""
while IFS='|' read -r t c is_text; do
    [[ -n "$t" ]] || continue
    [[ "$t" =~ $ident && "$c" =~ $ident ]] || die "模板中有无法处理的表名或字段名：$t.$c"
    [[ "$is_text" == t ]] && is_text=true || is_text=false
    values+=",('$t','$c',$is_text)"
done <<< "$template_rows"
if [[ -z "$scope_list" ]]; then
    scope_list=$(awk -F'|' 'NF && $1 != "" {print "\x27" $1 "\x27"}' <<< "$template_rows" | sort -u | paste -sd, -)
fi
[[ -n "$scope_list" ]] || { echo "平台里没有 ODS 模板，无需处理。"; exit 0; }
[[ -n "$values" ]] || values=",(NULL::text,NULL::text,false)"
tpl_sql="SELECT * FROM (VALUES ${values#,}) AS v(table_name, column_name, is_text)"

# 要改的字段：模板为 text、物理表为 varchar(n) 的业务字段
varchar_sql="SELECT c.oid, c.relname, a.attname, format_type(a.atttypid, a.atttypmod) AS old_type, tpl.is_text
  FROM pg_class c JOIN pg_attribute a ON a.attrelid=c.oid
  JOIN ($tpl_sql) tpl ON tpl.table_name=c.relname AND tpl.column_name=a.attname
  WHERE c.relnamespace='public'::regnamespace AND c.relkind='r' AND a.attnum>0 AND NOT a.attisdropped
    AND a.atttypid='varchar'::regtype AND a.atttypmod>0"
changes_sql="SELECT oid, relname, attname, old_type FROM ($varchar_sql) w WHERE is_text"
# 依赖这些表的全部视图（含视图上再建的视图）
views_sql="WITH RECURSIVE dep(oid) AS (
    SELECT r.ev_class FROM pg_depend d JOIN pg_rewrite r ON r.oid=d.objid AND d.classid='pg_rewrite'::regclass
     WHERE d.refclassid='pg_class'::regclass AND d.refobjid IN (SELECT DISTINCT oid FROM ($changes_sql) x) AND r.ev_class<>d.refobjid
    UNION
    SELECT r.ev_class FROM dep JOIN pg_depend d ON d.refobjid=dep.oid AND d.refclassid='pg_class'::regclass
      JOIN pg_rewrite r ON r.oid=d.objid AND d.classid='pg_rewrite'::regclass WHERE r.ev_class<>dep.oid)
  SELECT c.oid, n.nspname, c.relname, c.relkind FROM dep JOIN pg_class c ON c.oid=dep.oid
    JOIN pg_namespace n ON n.oid=c.relnamespace"
plan_fingerprint_sql="SELECT md5(coalesce((SELECT string_agg(relname||'.'||attname||':'||old_type, '|' ORDER BY relname, attname) FROM ($changes_sql) c), '')
  || '#' || coalesce((SELECT string_agg(v.oid::text||':'||v.relkind::text||':'||pg_get_viewdef(v.oid), '|' ORDER BY v.oid) FROM ($views_sql) v), ''))"

echo "数据库：$db，ODS 模板来自 $platform_db（容器 $pg）"
if [[ "$use_patent_model" == true ]]; then
    echo "专利字段扩容依据：patent-dbt-model-20261113-r5-integrated.zip"
fi
if [[ "$use_eqp_model" == true ]]; then
    echo "设备管理字段扩容依据：eqp-dbt-model-20261113-r3-integrated.zip"
fi
"${psql_cmd[@]}" -P pager=off <<SQL
SELECT s.name AS 表, CASE
    WHEN NOT EXISTS (SELECT 1 FROM ($tpl_sql) tp WHERE tp.table_name=s.name) THEN '没有 ODS 模板，跳过'
    WHEN c.oid IS NULL THEN '表不存在，跳过'
    WHEN count(w.attname)=0 THEN '无需处理'
    ELSE concat_ws('；',
      CASE WHEN count(w.attname) FILTER (WHERE w.is_text)>0
           THEN '待改 ' || count(w.attname) FILTER (WHERE w.is_text) || ' 个字段：'
                || string_agg(DISTINCT w.old_type, ',') FILTER (WHERE w.is_text) || ' -> text' END,
      CASE WHEN count(w.attname) FILTER (WHERE NOT w.is_text)>0
           THEN count(w.attname) FILTER (WHERE NOT w.is_text) || ' 个字段模板仍是 varchar，不改（导入新模型包后再执行）' END)
  END AS 状态
  FROM unnest(ARRAY[$scope_list]) AS s(name)
  LEFT JOIN pg_class c ON c.relname=s.name AND c.relkind='r' AND c.relnamespace='public'::regnamespace
  LEFT JOIN ($varchar_sql) w ON w.oid=c.oid
 GROUP BY s.name, c.oid ORDER BY s.name;
SELECT nspname AS 模式, relname AS 受影响的视图,
       CASE relkind WHEN 'v' THEN '视图，改完按原定义恢复' WHEN 'm' THEN '物化视图，脚本不处理' ELSE relkind::text END AS 说明
  FROM ($views_sql) v ORDER BY nspname, relname;
SQL

change_count=$("${psql_cmd[@]}" -At -c "SELECT count(*) FROM ($changes_sql) c")
view_kinds=$("${psql_cmd[@]}" -At -c "SELECT count(*) FILTER (WHERE relkind<>'v') FROM ($views_sql) v")
if [[ "$change_count" == 0 ]]; then
    echo "没有需要改成 text 的字段。"
    exit 0
fi
[[ "$view_kinds" == 0 ]] || die "有物化视图或其他对象依赖这些表，脚本不处理，请人工核对。"
if [[ "$action" == check ]]; then
    echo "共 $change_count 个字段待改。确认后执行：bash tools/widen-ods-text.sh apply --yes${*:+ $*}"
    exit 0
fi

fingerprint=$("${psql_cmd[@]}" -At -c "$plan_fingerprint_sql")
table_names=$("${psql_cmd[@]}" -At -c "SELECT DISTINCT 'public.'||relname FROM ($changes_sql) c ORDER BY 1")
view_names=$("${psql_cmd[@]}" -At -c "SELECT nspname||'.'||relname FROM ($views_sql) v ORDER BY 1")
backup_root=${BACKUP_ROOT:-/data/dtsbackup/stack}/$(date +%Y%m%d)
mkdir -p "$backup_root"
backup=$(mktemp -d "$backup_root/ods-text-$(date +%H%M%S).XXXX")
echo "备份目录：$backup"

table_opts=(); view_opts=()
while IFS= read -r n; do [[ -z "$n" ]] || table_opts+=(--table "$n"); done <<< "$table_names"
while IFS= read -r n; do [[ -z "$n" ]] || view_opts+=(--table "$n"); done <<< "$view_names"
"${dump_cmd[@]}" --format=custom "${table_opts[@]}" "${view_opts[@]}" > "$backup/before.dump"
docker exec -i "$pg" pg_restore -l < "$backup/before.dump" > "$backup/before.list" || die "备份文件无法读取：$backup/before.dump"
if [[ ${#view_opts[@]} -gt 0 ]]; then
    "${dump_cmd[@]}" --schema-only "${view_opts[@]}" > "$backup/views.sql"
else
    : > "$backup/views.sql"
fi

{
cat <<SQL
BEGIN;
SET LOCAL lock_timeout = '10s';
SET LOCAL statement_timeout = '30min';
DO \$\$
DECLARE t text;
BEGIN
  FOR t IN SELECT DISTINCT relname FROM ($changes_sql) c ORDER BY 1 LOOP
    EXECUTE format('LOCK TABLE public.%I IN ACCESS EXCLUSIVE MODE', t);
  END LOOP;
  IF ($plan_fingerprint_sql) <> '$fingerprint' THEN
    RAISE EXCEPTION '备份后表结构或视图有变化，未做任何修改；请重新执行 check';
  END IF;
END \$\$;
CREATE TEMP TABLE ods_text_changes AS $changes_sql;
CREATE TEMP TABLE ods_text_views AS $views_sql;
CREATE TEMP TABLE ods_text_data(relname text, row_count bigint, digest text);
DO \$\$
DECLARE t text; v text; alters text;
BEGIN
  FOR t IN SELECT DISTINCT relname FROM ods_text_changes ORDER BY 1 LOOP
    EXECUTE format('INSERT INTO ods_text_data SELECT %L, count(*), md5(coalesce(string_agg(md5(row_to_json(x)::text), '''' ORDER BY md5(row_to_json(x)::text)), '''')) FROM public.%I x', t, t);
  END LOOP;
  SELECT string_agg(format('%I.%I', nspname, relname), ', ') INTO v FROM ods_text_views;
  IF v IS NOT NULL THEN
    EXECUTE 'DROP VIEW ' || v || ' RESTRICT';
  END IF;
  FOR t IN SELECT DISTINCT relname FROM ods_text_changes ORDER BY 1 LOOP
    SELECT string_agg(format('ALTER COLUMN %I TYPE text', attname), ', ' ORDER BY attname) INTO alters
      FROM ods_text_changes WHERE relname = t;
    EXECUTE format('ALTER TABLE public.%I %s', t, alters);
  END LOOP;
END \$\$;
SQL
printf '%s\n' '\o /dev/null'   # pg_dump 的 SELECT set_config(...) 不打印到屏幕
cat "$backup/views.sql"
printf '%s\n' '\o'
cat <<'SQL'
DO $$
DECLARE r record; n bigint; d text;
BEGIN
  IF EXISTS (SELECT 1 FROM ods_text_changes c JOIN pg_attribute a ON a.attrelid=c.oid AND a.attname=c.attname
             WHERE a.atttypid <> 'text'::regtype) THEN
    RAISE EXCEPTION '字段类型没有全部改成 text，全部回滚';
  END IF;
  FOR r IN SELECT * FROM ods_text_data LOOP
    EXECUTE format('SELECT count(*), md5(coalesce(string_agg(md5(row_to_json(x)::text), '''' ORDER BY md5(row_to_json(x)::text)), '''')) FROM public.%I x', r.relname)
      INTO n, d;
    IF n <> r.row_count OR d <> r.digest THEN
      RAISE EXCEPTION '表 % 改前改后数据不一致，全部回滚', r.relname;
    END IF;
  END LOOP;
  FOR r IN SELECT * FROM ods_text_views LOOP
    IF to_regclass(format('%I.%I', r.nspname, r.relname)) IS NULL THEN
      RAISE EXCEPTION '视图 %.% 没有恢复，全部回滚', r.nspname, r.relname;
    END IF;
    EXECUTE format('SELECT * FROM %I.%I LIMIT 0', r.nspname, r.relname);
  END LOOP;
END $$;
SELECT relname AS 表, count(*) AS 改为text的字段 FROM ods_text_changes GROUP BY relname ORDER BY relname;
SELECT relname AS 表, row_count AS 行数 FROM ods_text_data ORDER BY relname;
COMMIT;
SQL
} > "$backup/migration.sql"

if ! "${psql_cmd[@]}" -P pager=off < "$backup/migration.sql" > "$backup/apply.log" 2>&1; then
    cat "$backup/apply.log" >&2
    die "执行失败，事务已回滚，数据库没有变化。日志：$backup/apply.log"
fi
cat "$backup/apply.log"
echo "完成：字段已改为 text，数据核对一致，视图已恢复。"
echo "备份：$backup/before.dump（恢复命令见 $backup/README.txt）"
cat > "$backup/README.txt" <<EOF
本目录是 widen-ods-text.sh 改字段前的备份。确需恢复时，先暂停接入和构建，再执行：
docker exec -i $pg sh -c 'exec pg_restore --exit-on-error --clean --if-exists --single-transaction -U "\${POSTGRES_USER:-postgres}" -d $db' < $backup/before.dump
恢复会覆盖这些表在备份之后写入的数据；超过原长度的新数据无法恢复回 varchar。
EOF
