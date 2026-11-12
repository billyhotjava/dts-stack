#!/usr/bin/env bash
# PJM r3 全范围清理。纯 Bash + Docker + PostgreSQL psql，不依赖 Python/jq。
# check/plan 只查询业务数据；apply 必须显式指定计划与包名确认。
set -euo pipefail
umask 077
HERE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
PACKAGE_SHA=9086d0a67b8f6e74098758bed5d994809786c44bcfdca92063d0a8cd8a9d3f35
LIST_SHA=842f563664cab98ddebeca60c6c93cce4846dacb6b030de4efa77d1f8afa477d
PACKAGE="$HERE/pjm-dbt-model-20261112-r3-integrated.zip"
LIST="$HERE/tables-pm-v2.txt"
MODE="${1:-check}"; [[ $# == 0 ]] || shift
TENANT=default; PLAN_ID=; DB=${PLATFORM_DB:-dts_platform}; AFDB=${AIRFLOW_DB:-airflow}
PLAN_FILE=; RECEIPT=; OUT=; CONFIRM=; STOP=0
die(){ echo "停止：$*" >&2; exit 1; }
usage(){ cat <<'HELP'
用法（先检查，再离线执行）：
  bash reset-pjm-import.sh check [--plan-id UUID] [--out 文件]
  bash reset-pjm-import.sh plan  [--plan-id UUID] [--out 文件]
  bash reset-pjm-import.sh apply --plan-file 文件 --confirm pm_analytics_v3 [--stop-services]
  bash reset-pjm-import.sh verify --receipt 文件
  bash reset-pjm-import.sh rollback --receipt 文件 --confirm pm_analytics_v3 [--stop-services]
可选 --tenant 租户 --database 平台库 --airflow-db Airflow库 --package r3包路径
环境变量 PG_CONTAINER、BACKUP_DIR 可指定数据库容器和轻量回执目录。
apply 可停止本 Compose 项目的平台/接入/执行服务；不会自动重启。
不改物理表，不清业务数据，不做整库备份。旧模型保留历史并退役，新包使用新一代身份。
HELP
}
[[ "$MODE" != -h && "$MODE" != --help ]] || { usage; exit 0; }
case "$MODE" in check|plan|apply|verify|rollback) ;; *) usage; exit 2;; esac
while (($#)); do
 case "$1" in
  --plan-id|--tenant|--database|--airflow-db|--plan-file|--receipt|--out|--confirm|--package)
   (($# >= 2)) || die "$1 缺少参数"
   case "$1" in
    --plan-id) PLAN_ID=$2;; --tenant) TENANT=$2;; --database) DB=$2;; --airflow-db) AFDB=$2;;
    --plan-file) PLAN_FILE=$2;; --receipt) RECEIPT=$2;; --out) OUT=$2;; --confirm) CONFIRM=$2;; --package) PACKAGE=$2;;
   esac; shift 2;;
  --stop-services) STOP=1; shift;;
  *) die "未知参数 $1";;
 esac
done
[[ "$DB" =~ ^[a-z_][a-z0-9_]{0,62}$ && "$AFDB" =~ ^[a-z_][a-z0-9_]{0,62}$ ]] || die "数据库名不合法"
[[ "$TENANT" =~ ^[A-Za-z0-9_.:-]{1,128}$ ]] || die "租户标识不合法"
[[ -z "$PLAN_ID" || "$PLAN_ID" =~ ^[0-9a-fA-F-]{36}$ ]] || die "方案 ID 不合法"
[[ -r "$PACKAGE" && -r "$LIST" ]] || die "缺少已确认的 r3 包或清单"
[[ "$(sha256sum "$PACKAGE" | awk '{print $1}')" == "$PACKAGE_SHA" ]] || die "r3 包校验不一致"
[[ "$(sha256sum "$LIST" | awk '{print $1}')" == "$LIST_SHA" ]] || die "53 对象清单被修改"
SCRIPT_SHA=$(sha256sum "${BASH_SOURCE[0]}" | awk '{print $1}')
PG=${PG_CONTAINER:-$(docker ps --filter label=com.docker.compose.service=dts-pg --format '{{.Names}}')}
[[ -n "$PG" && "$PG" != *$'\n'* ]] || die "找不到唯一数据库容器，请指定 PG_CONTAINER"
[[ "$(docker inspect --format '{{.State.Running}}' "$PG")" == true ]] || die "数据库容器未运行"
COMPOSE=$(docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}' "$PG")
[[ -n "$COMPOSE" && "$COMPOSE" != '<no value>' ]] || die "数据库容器没有 Compose 项目标识"
PG_ID=$(docker inspect --format '{{.Id}}' "$PG")
PSQL=(docker exec -i "$PG" sh -c 'db=$1; shift; exec psql -XqAt -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "$db" "$@"' bash "$DB"
 -v tenant="$TENANT" -v plan_id="$PLAN_ID" -v database="$DB" -v airflow_db="$AFDB"
 -v pg="$PG" -v pg_id="$PG_ID" -v compose="$COMPOSE" -v script_sha="$SCRIPT_SHA" -v package_sha="$PACKAGE_SHA")

# 仅会话临时函数/临时表；不会安装任何永久数据库对象。
common_sql(){
cat <<'SQL'
SET TIME ZONE 'UTC';
SET standard_conforming_strings=on;
SET statement_timeout='60s';
CREATE TEMP TABLE _pjm_ctx(payload jsonb NOT NULL);
CREATE TEMP TABLE _pjm_input(payload jsonb NOT NULL);
CREATE TEMP TABLE _pjm_targets(name text PRIMARY KEY, unique_id text UNIQUE NOT NULL);
INSERT INTO _pjm_ctx VALUES(jsonb_build_object('tenant',:'tenant','plan_id',nullif(:'plan_id',''),
'database',:'database','airflow_db',:'airflow_db','pg',:'pg','pg_id',:'pg_id','compose',:'compose',
'script_sha',:'script_sha','package_sha',:'package_sha','frozen_bindings','[]'::jsonb));
SQL
while IFS= read -r line; do
 line=${line%%#*}; line=$(printf '%s' "$line" | tr -d '[:space:]')
 [[ -n "$line" ]] || continue
 name=${line##*.}
 [[ "$name" =~ ^[a-z_][a-z0-9_]{0,62}$ ]] || die "清单对象不合法"
 printf "INSERT INTO _pjm_targets VALUES ('%s','model.pm_analytics_v3.%s');\n" "$name" "$name"
done < "$LIST"
cat <<'SQL'
CREATE FUNCTION pg_temp.pjm_hash(j jsonb) RETURNS text LANGUAGE sql IMMUTABLE
AS $$ SELECT encode(sha256(convert_to(j::text,'UTF8')),'hex') $$;
CREATE FUNCTION pg_temp.pjm_task_targets(j jsonb) RETURNS text[] LANGUAGE plpgsql AS $$
DECLARE mapping jsonb:=coalesce(j->'mapping','[]'); result text[];
BEGIN
 IF jsonb_typeof(mapping)='object' THEN mapping:=jsonb_build_array(mapping); END IF;
 IF mapping='null'::jsonb THEN mapping:='[]'; END IF;
 IF jsonb_typeof(mapping)<>'array' THEN RAISE EXCEPTION 'TASK_MAPPING_UNKNOWN'; END IF;
 SELECT coalesce(array_agg(distinct regexp_replace(v,'^.*\.','')) FILTER(WHERE nullif(v,'') IS NOT NULL),ARRAY[]::text[])
 INTO result FROM (
 SELECT j->>'model_table' v UNION ALL SELECT j->>'landing_table'
 UNION ALL SELECT coalesce(x->>'target',x->>'targetTable',x->>'target_table',x->>'destinationTable')
 FROM jsonb_array_elements(mapping) x) q;
 RETURN result;
END $$;
CREATE FUNCTION pg_temp.pjm_snapshot() RETURNS jsonb LANGUAGE sql STABLE AS $$
WITH cfg AS (SELECT payload j FROM _pjm_ctx),
 ms AS (SELECT s.* FROM modeling_model_spec s,cfg WHERE s.tenant_id=j->>'tenant'
 AND s.plan_id=(j->>'plan_id')::uuid AND (s.name IN(SELECT name FROM _pjm_targets)
 OR s.id IN(SELECT i.model_spec_id FROM modeling_model_implementation i
 WHERE i.tenant_id=j->>'tenant' AND i.project_key='pm_analytics_v3' AND i.dbt_unique_id IN(SELECT unique_id FROM _pjm_targets)))),
 im AS (SELECT i.* FROM modeling_model_implementation i,cfg WHERE i.tenant_id=j->>'tenant'
 AND ((i.project_key='pm_analytics_v3' AND i.dbt_unique_id IN(SELECT unique_id FROM _pjm_targets)) OR i.model_spec_id IN(SELECT id FROM ms))),
 cs AS (SELECT c.* FROM modeling_model_release_candidate c,cfg WHERE c.tenant_id=j->>'tenant'
 AND c.id IN(SELECT candidate_id FROM modeling_model_release_candidate_entry WHERE tenant_id=j->>'tenant' AND model_spec_id IN(SELECT id FROM ms))),
 bs AS (SELECT b.* FROM modeling_plan_execution_binding b,cfg WHERE b.tenant_id=j->>'tenant'
 AND (b.id IN(SELECT x::uuid FROM jsonb_array_elements_text(j->'frozen_bindings') x)
 OR b.id IN(SELECT binding_id FROM modeling_plan_execution_binding_entry WHERE tenant_id=j->>'tenant' AND model_spec_id IN(SELECT id FROM ms)))),
 ats AS (SELECT a.* FROM modeling_model_spec_import_apply_attempt a,cfg WHERE a.tenant_id=j->>'tenant'
 AND a.plan_id=(j->>'plan_id')::uuid AND EXISTS(SELECT 1 FROM jsonb_array_elements_text(a.selected_unique_ids) x WHERE x IN(SELECT unique_id FROM _pjm_targets)))
SELECT jsonb_build_object(
 'models',coalesce((SELECT jsonb_agg(to_jsonb(ms) ORDER BY id) FROM ms),'[]'),
 'implementations',coalesce((SELECT jsonb_agg(to_jsonb(im) ORDER BY id) FROM im),'[]'),
 'revisions',coalesce((SELECT jsonb_agg(to_jsonb(r) ORDER BY r.id) FROM modeling_model_spec_revision r JOIN ms ON ms.id=r.model_spec_id AND ms.revision=r.revision
 WHERE r.tenant_id=(SELECT j->>'tenant' FROM cfg)),'[]'),
 'candidates',coalesce((SELECT jsonb_agg(to_jsonb(cs) ORDER BY id) FROM cs),'[]'),
 'entries',coalesce((SELECT jsonb_agg(to_jsonb(e) ORDER BY e.id) FROM modeling_model_release_candidate_entry e
 WHERE e.candidate_id IN(SELECT id FROM cs) AND e.tenant_id=(SELECT j->>'tenant' FROM cfg)),'[]'),
 'bindings',coalesce((SELECT jsonb_agg(to_jsonb(bs) ORDER BY id) FROM bs),'[]'),
 'binding_entries',coalesce((SELECT jsonb_agg(to_jsonb(e) ORDER BY e.id) FROM modeling_plan_execution_binding_entry e
 WHERE e.binding_id IN(SELECT id FROM bs) AND e.tenant_id=(SELECT j->>'tenant' FROM cfg)),'[]'),
 'attempts',coalesce((SELECT jsonb_agg(to_jsonb(a)-'owner_token' ORDER BY id) FROM ats a),'[]'),
 'history',coalesce((SELECT jsonb_agg(x ORDER BY dbt_unique_id) FROM (
 SELECT distinct on(r.dbt_unique_id) r.dbt_unique_id,r.status,r.model_spec_id,r.created_date,r.applied_action
 FROM modeling_model_spec_import_apply_result r JOIN modeling_model_spec_import_apply_attempt a ON a.id=r.attempt_id,cfg
 WHERE a.tenant_id=j->>'tenant' AND a.plan_id=(j->>'plan_id')::uuid AND r.dbt_unique_id IN(SELECT unique_id FROM _pjm_targets)
 ORDER BY r.dbt_unique_id,r.created_date DESC,r.id DESC) x),'[]'),
 'tasks',coalesce((SELECT jsonb_agg(jsonb_build_object('id',i.id,'name',i.name,'status',i.status,
 'airflow_enabled',i.airflow_enabled,'dag_id',i.airflow_dag_id,
 'model_id',i.destination_config #>> '{modelTarget,modelSpecId}','model_table',i.destination_config #>> '{modelTarget,tableName}',
 'landing_table',i.source_config #>> '{_fileLanding,targetTable}','mapping',i.table_mapping,'jdbc_host',substring(i.destination_config->>'jdbcUrl' from '^jdbc:postgresql://([A-Za-z0-9_.-]+)(?::[0-9]+)?/'),
 'jdbc_database',substring(i.destination_config->>'jdbcUrl' from '^jdbc:postgresql://[A-Za-z0-9_.-]+(?::[0-9]+)?/([A-Za-z0-9_]+)(?:\?|$)'),
 'last_modified_by',i.last_modified_by,'last_modified_date',i.last_modified_date) ORDER BY i.id)
 FROM ingestion_task i WHERE i.destination_config #>> '{modelTarget,modelSpecId}' IN(SELECT id::text FROM ms)
 OR pg_temp.pjm_task_targets(jsonb_build_object('mapping',i.table_mapping,'jdbc_host',substring(i.destination_config->>'jdbcUrl' from '^jdbc:postgresql://([A-Za-z0-9_.-]+)(?::[0-9]+)?/'),
 'jdbc_database',substring(i.destination_config->>'jdbcUrl' from '^jdbc:postgresql://[A-Za-z0-9_.-]+(?::[0-9]+)?/([A-Za-z0-9_]+)(?:\?|$)'),'landing_table',i.source_config #>> '{_fileLanding,targetTable}',
 'model_table',i.destination_config #>> '{modelTarget,tableName}')) && ARRAY(SELECT name FROM _pjm_targets)),'[]'),
 'dispatches',coalesce((SELECT jsonb_agg(jsonb_build_object('id',d.id,'status',d.status,'dag_id',d.airflow_dag_id) ORDER BY d.id)
 FROM modeling_materialization_dispatch d,cfg WHERE d.tenant_id=j->>'tenant' AND d.candidate_id IN(SELECT id FROM cs)),'[]'),
 'runs',coalesce((SELECT jsonb_agg(jsonb_build_object('id',r.id,'status',r.status,'finished_date',r.finished_date,'dag_id',r.airflow_dag_id) ORDER BY r.id)
 FROM modeling_pipeline_run r,cfg WHERE r.tenant_id=j->>'tenant' AND r.model_spec_id IN(SELECT id FROM ms)),'[]'),
 'rebuilds',coalesce((SELECT jsonb_agg(jsonb_build_object('id',r.id)) FROM modeling_ods_rebuild r,cfg
 WHERE r.tenant_id=j->>'tenant' AND r.model_spec_id IN(SELECT id FROM ms) AND r.state='ACTIVE'),'[]'),
 'external_refs',coalesce((SELECT jsonb_agg(jsonb_build_object('id',s.id,'name',s.name) ORDER BY s.id)
 FROM modeling_model_spec s,cfg WHERE s.tenant_id=j->>'tenant' AND s.status<>'ARCHIVED' AND s.id NOT IN(SELECT id FROM ms)
 AND EXISTS(SELECT 1 FROM (
 SELECT x->>'modelSpecId' id FROM jsonb_array_elements(coalesce(s.depends_on,'[]')) x
 UNION SELECT x->>'modelSpecId' FROM jsonb_array_elements(coalesce(s.dimension_refs,'[]')) x) refs
 WHERE refs.id IN(SELECT id::text FROM ms))),'[]'))
$$;
CREATE FUNCTION pg_temp.pjm_analyze(s jsonb) RETURNS jsonb LANGUAGE plpgsql AS $$
DECLARE obj jsonb; blocks jsonb; result jsonb;
BEGIN
 WITH m AS(SELECT x FROM jsonb_array_elements(s->'models') x),
 i AS(SELECT x FROM jsonb_array_elements(s->'implementations') x)
 SELECT coalesce(jsonb_agg(jsonb_build_object('name',t.name,'unique_id',t.unique_id,
 'state',CASE WHEN EXISTS(SELECT 1 FROM m WHERE x->>'name'=t.name AND x->>'import_reset_id' IS NULL AND x->>'status'<>'ARCHIVED') THEN 'EXISTS'
 WHEN EXISTS(SELECT 1 FROM m WHERE x->>'name'=t.name AND x->>'import_reset_id' IS NULL) THEN 'ARCHIVED'
 WHEN EXISTS(SELECT 1 FROM m WHERE x->>'name'=t.name) OR EXISTS(SELECT 1 FROM i WHERE x->>'dbt_unique_id'=t.unique_id) THEN 'RETIRED' ELSE 'ABSENT' END,
 'last_import_status',(SELECT h->>'status' FROM jsonb_array_elements(s->'history') h WHERE h->>'dbt_unique_id'=t.unique_id LIMIT 1)) ORDER BY t.name),'[]')
 INTO obj FROM _pjm_targets t;
 WITH m AS(SELECT x FROM jsonb_array_elements(s->'models') x),
 i AS(SELECT x FROM jsonb_array_elements(s->'implementations') x),
 ce AS(SELECT x FROM jsonb_array_elements(s->'entries') x),
 be AS(SELECT x FROM jsonb_array_elements(s->'binding_entries') x),
 errors AS(
 SELECT 'DUPLICATE_MODEL' code,x->>'name' detail FROM m WHERE x->>'import_reset_id' IS NULL GROUP BY x->>'name' HAVING count(*)>1
 UNION ALL SELECT 'DUPLICATE_IMPLEMENTATION',x->>'dbt_unique_id' FROM i WHERE x->>'import_reset_id' IS NULL GROUP BY x->>'dbt_unique_id' HAVING count(*)>1
 UNION ALL SELECT 'MISSING_IMPLEMENTATION',x->>'name' FROM m WHERE NOT EXISTS(SELECT 1 FROM i WHERE i.x->>'model_spec_id'=m.x->>'id')
 UNION ALL SELECT 'ORPHAN_IMPLEMENTATION',x->>'dbt_unique_id' FROM i WHERE NOT EXISTS(SELECT 1 FROM m WHERE m.x->>'id'=i.x->>'model_spec_id')
 UNION ALL SELECT 'IDENTITY_INCONSISTENT',x->>'dbt_unique_id' FROM i WHERE x->>'project_key'<>'pm_analytics_v3'
 OR x->>'plan_id'<>(SELECT payload->>'plan_id' FROM _pjm_ctx)
 OR x->>'dbt_unique_id' NOT IN(SELECT unique_id FROM _pjm_targets)
 OR EXISTS(SELECT 1 FROM m WHERE m.x->>'id'=i.x->>'model_spec_id' AND (m.x->>'import_reset_id') IS DISTINCT FROM (i.x->>'import_reset_id'))
 UNION ALL SELECT 'LEGACY_OR_OUTSIDE_MODEL',x->>'name' FROM m WHERE x->>'contract_version'<>'2' OR x->>'name' NOT IN(SELECT name FROM _pjm_targets)
 UNION ALL SELECT 'DOMAIN_REQUIRED',x->>'name' FROM m WHERE x->>'import_reset_id' IS NULL AND x->>'domain_id' IS NULL
 UNION ALL SELECT 'REVISION_INCONSISTENT',x->>'name' FROM m WHERE x->>'import_reset_id' IS NULL AND NOT EXISTS(
 SELECT 1 FROM jsonb_array_elements(s->'revisions') r WHERE r->>'model_spec_id'=x->>'id' AND r->>'revision'=x->>'revision'
 AND r->>'content_checksum'=x->>'current_checksum' AND r->>'status'=x->>'status')
 UNION ALL SELECT 'MIXED_CANDIDATE',c->>'id' FROM jsonb_array_elements(s->'candidates') c WHERE EXISTS(
 SELECT 1 FROM ce WHERE x->>'candidate_id'=c->>'id' AND x->>'model_spec_id' NOT IN(SELECT x->>'id' FROM m))
 UNION ALL SELECT 'RUNNING_CANDIDATE',c->>'id' FROM jsonb_array_elements(s->'candidates') c WHERE c->>'status' IN('BUILDING','PUBLISHING')
 UNION ALL SELECT 'MIXED_BINDING',b->>'id' FROM jsonb_array_elements(s->'bindings') b WHERE EXISTS(
 SELECT 1 FROM be WHERE x->>'binding_id'=b->>'id' AND x->>'model_spec_id' NOT IN(SELECT x->>'id' FROM m))
 UNION ALL SELECT 'MIXED_TASK',(t->>'id') FROM jsonb_array_elements(s->'tasks') t WHERE NOT pg_temp.pjm_task_targets(t) <@ ARRAY(SELECT name FROM _pjm_targets)
 OR (t->>'model_id' IS NOT NULL AND t->>'model_id' NOT IN(SELECT x->>'id' FROM m))
 UNION ALL SELECT 'TASK_DATABASE_UNKNOWN_OR_OTHER',t->>'id' FROM jsonb_array_elements(s->'tasks') t
 WHERE (lower(t->>'status')<>'deleted' OR (t->>'airflow_enabled')::boolean) AND t->>'model_id' IS NULL AND
 (t->>'jdbc_database' IS DISTINCT FROM 'biadmin' OR coalesce(t->>'jdbc_host','') NOT IN('dts-pg','localhost','127.0.0.1',(SELECT payload->>'pg' FROM _pjm_ctx)))
 UNION ALL SELECT 'RUNNING_DISPATCH',d->>'id' FROM jsonb_array_elements(s->'dispatches') d WHERE d->>'status' NOT IN('COMPLETED','FAILED','BLOCKED','CANCELLED','ABANDONED','EXPIRED')
 UNION ALL SELECT 'RUNNING_PIPELINE',r->>'id' FROM jsonb_array_elements(s->'runs') r WHERE r->>'finished_date' IS NULL
 AND r->>'status' NOT IN('BUILT','SUCCEEDED','PUBLISHED','FAILED','CANCELLED','BLOCKED','REJECTED','QUALITY_FAILED')
 UNION ALL SELECT 'ACTIVE_ODS_REBUILD',r->>'id' FROM jsonb_array_elements(s->'rebuilds') r
 UNION ALL SELECT 'EXTERNAL_REFERENCE',r->>'name' FROM jsonb_array_elements(s->'external_refs') r
 UNION ALL SELECT 'MIXED_IMPORT_ATTEMPT',a->>'id' FROM jsonb_array_elements(s->'attempts') a
 WHERE a->>'status'='RUNNING' AND EXISTS(SELECT 1 FROM jsonb_array_elements_text(a->'selected_unique_ids') u WHERE u NOT IN(SELECT unique_id FROM _pjm_targets))
 ) SELECT coalesce(jsonb_agg(jsonb_build_object('code',code,'detail',detail) ORDER BY code,detail),'[]') INTO blocks FROM errors;
 WITH m AS(SELECT x FROM jsonb_array_elements(s->'models') x),
 cs AS(SELECT c FROM jsonb_array_elements(s->'candidates') c
 WHERE c->>'status' NOT IN('CANCELLED','STALE','REJECTED','ROLLED_BACK','STRUCTURE_READY','STRUCTURE_FAILED'))
 SELECT jsonb_build_object('objects',obj,'blockers',blocks,
 'retire_ids',coalesce((SELECT jsonb_agg(x->>'id' ORDER BY x->>'id') FROM m WHERE x->>'import_reset_id' IS NULL),'[]'),
 'implementation_ids',coalesce((SELECT jsonb_agg(i->>'id' ORDER BY i->>'id') FROM jsonb_array_elements(s->'implementations') i
 WHERE i->>'import_reset_id' IS NULL AND i->>'model_spec_id' IN(SELECT x->>'id' FROM m WHERE x->>'import_reset_id' IS NULL)),'[]'),
 'candidate_ids',coalesce((SELECT jsonb_agg(c->>'id' ORDER BY c->>'id') FROM cs),'[]'),
 'entry_ids',coalesce((SELECT jsonb_agg(e->>'id' ORDER BY e->>'id') FROM jsonb_array_elements(s->'entries') e
 WHERE e->>'candidate_id' IN(SELECT c->>'id' FROM cs) OR e->>'active_claim_key' IS NOT NULL),'[]'),
 'binding_ids',coalesce((SELECT jsonb_agg(b->>'id' ORDER BY b->>'id') FROM jsonb_array_elements(s->'bindings') b
 WHERE EXISTS(SELECT 1 FROM jsonb_array_elements(s->'binding_entries') e WHERE e->>'binding_id'=b->>'id')),'[]'),
 'task_ids',coalesce((SELECT jsonb_agg(t->'id' ORDER BY (t->>'id')::bigint) FROM jsonb_array_elements(s->'tasks') t
 WHERE lower(t->>'status')<>'deleted' OR (t->>'airflow_enabled')::boolean),'[]'),
 'attempt_ids',coalesce((SELECT jsonb_agg(a->>'id' ORDER BY a->>'id') FROM jsonb_array_elements(s->'attempts') a
 WHERE a->>'status'='RUNNING' AND NOT (a->>'cancel_requested')::boolean),'[]')) INTO result;
 RETURN result;
END $$;
CREATE FUNCTION pg_temp.pjm_validate_doc() RETURNS jsonb LANGUAGE plpgsql AS $$
DECLARE d jsonb; ctx jsonb;
BEGIN
 SELECT payload INTO STRICT d FROM _pjm_input;
 SELECT payload INTO ctx FROM _pjm_ctx;
 IF d->>'format' IS DISTINCT FROM 'pjm-clean-v1' OR d->>'checksum' IS DISTINCT FROM pg_temp.pjm_hash(d-'checksum')
 OR d->>'package_sha' IS DISTINCT FROM ctx->>'package_sha'
 OR d->>'database' IS DISTINCT FROM current_database() OR d->>'pg' IS DISTINCT FROM ctx->>'pg'
 OR d->>'compose' IS DISTINCT FROM ctx->>'compose' OR d->>'pg_id' IS DISTINCT FROM ctx->>'pg_id'
 THEN RAISE EXCEPTION 'PLAN_OR_RECEIPT_MISMATCH'; END IF;
 IF (SELECT count(*) FROM _pjm_targets)<>53 OR jsonb_array_length(d->'analysis'->'objects')<>53 THEN RAISE EXCEPTION 'EXPECTED_53_OBJECTS'; END IF;
 UPDATE _pjm_ctx SET payload=payload||jsonb_build_object('tenant',d->>'tenant','plan_id',d->>'plan_id',
 'frozen_bindings',coalesce(d->'snapshot'->'bindings','[]'));
 -- Store frozen binding IDs, not objects.
 UPDATE _pjm_ctx SET payload=jsonb_set(payload,'{frozen_bindings}',coalesce(
 (SELECT jsonb_agg(b->>'id') FROM jsonb_array_elements(d->'snapshot'->'bindings') b),'[]'));
 RETURN d;
END $$;
CREATE FUNCTION pg_temp.pjm_clean(d jsonb) RETURNS void LANGUAGE plpgsql AS $$
DECLARE a jsonb:=d->'analysis'; s jsonb:=d->'snapshot'; rid uuid:=(d->>'reset_id')::uuid;
 tenant text:=d->>'tenant'; mids uuid[]; iids uuid[]; cids uuid[]; eids uuid[]; bids uuid[]; tids bigint[]; aids uuid[];
 actor text:='offline-root-maintenance'; items jsonb; changed integer;
BEGIN
 IF jsonb_array_length(a->'blockers')<>0 THEN RAISE EXCEPTION 'PLAN_HAS_BLOCKERS'; END IF;
 SELECT array_agg(x::uuid) INTO mids FROM jsonb_array_elements_text(a->'retire_ids') x;
 SELECT array_agg(x::uuid) INTO iids FROM jsonb_array_elements_text(a->'implementation_ids') x;
 SELECT array_agg(x::uuid) INTO cids FROM jsonb_array_elements_text(a->'candidate_ids') x;
 SELECT array_agg(x::uuid) INTO eids FROM jsonb_array_elements_text(a->'entry_ids') x;
 SELECT array_agg(x::uuid) INTO bids FROM jsonb_array_elements_text(a->'binding_ids') x;
 SELECT array_agg(x::bigint) INTO tids FROM jsonb_array_elements_text(a->'task_ids') x;
 SELECT array_agg(x::uuid) INTO aids FROM jsonb_array_elements_text(a->'attempt_ids') x;
 SELECT coalesce(jsonb_agg(jsonb_build_object('modelSpecId',m->>'id','name',m->>'name','status',m->>'status',
 'revision',(m->>'revision')::int,'dbtUniqueId',(SELECT i->>'dbt_unique_id' FROM jsonb_array_elements(s->'implementations') i
 WHERE i->>'model_spec_id'=m->>'id' LIMIT 1))),'[]') INTO items
 FROM jsonb_array_elements(s->'models') m WHERE (m->>'id')::uuid=any(mids);
 IF cardinality(mids)>0 THEN
 INSERT INTO modeling_model_import_reset(id,tenant_id,plan_id,project_key,scope_checksum,idempotency_key,reason,model_count,items_json,created_by,created_date)
 VALUES(rid,tenant,(d->>'plan_id')::uuid,'pm_analytics_v3',pg_temp.pjm_hash(items),'pjm-offline:'||rid,
 'Offline package cleanup by root; local receipt '||rid,cardinality(mids),items,actor,clock_timestamp());
 END IF;
 UPDATE modeling_model_spec_revision r SET status='ARCHIVED',
 snapshot_json=jsonb_set(jsonb_set(r.snapshot_json,'{status}','"ARCHIVED"'::jsonb),'{updatedAt}',
 to_jsonb(to_char(clock_timestamp() AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"'))),
 last_modified_date=clock_timestamp(),created_by=coalesce(created_by,actor)
 FROM modeling_model_spec m WHERE m.id=r.model_spec_id AND m.tenant_id=r.tenant_id AND m.revision=r.revision
 AND m.tenant_id=tenant AND m.id=any(mids) AND r.status<>'ARCHIVED';
 UPDATE modeling_model_spec SET version=version+case when status<>'ARCHIVED' then 1 else 0 end,
 last_modified_date=case when status<>'ARCHIVED' then clock_timestamp() else last_modified_date end,
 status='ARCHIVED',import_reset_id=rid WHERE tenant_id=tenant AND id=any(mids) AND import_reset_id IS NULL;
 GET DIAGNOSTICS changed=ROW_COUNT;
 IF changed<>coalesce(cardinality(mids),0) THEN RAISE EXCEPTION 'MODEL_ROW_COUNT_CHANGED'; END IF;
 UPDATE modeling_model_implementation SET import_reset_id=rid WHERE tenant_id=tenant AND id=any(iids) AND import_reset_id IS NULL;
 GET DIAGNOSTICS changed=ROW_COUNT;
 IF changed<>coalesce(cardinality(iids),0) THEN RAISE EXCEPTION 'IMPLEMENTATION_ROW_COUNT_CHANGED'; END IF;
 UPDATE modeling_model_release_candidate SET status='STALE',version=version+1,last_modified_by=actor,last_modified_date=clock_timestamp()
 WHERE tenant_id=tenant AND id=any(cids);
 UPDATE modeling_model_release_candidate_entry e SET active_claim_key=NULL,status=c.status
 FROM modeling_model_release_candidate c WHERE c.id=e.candidate_id AND c.tenant_id=e.tenant_id AND e.tenant_id=tenant AND e.id=any(eids);
 DELETE FROM modeling_plan_execution_binding_entry WHERE tenant_id=tenant AND binding_id=any(bids);
 UPDATE modeling_plan_execution_binding SET deployment_status='DISABLED',version=version+1,activation_required=true,airflow_paused=true,
 last_modified_by=actor,last_modified_date=clock_timestamp() WHERE tenant_id=tenant AND id=any(bids);
 UPDATE ingestion_task SET status='deleted',airflow_enabled=false,last_modified_by=actor,last_modified_date=clock_timestamp() WHERE id=any(tids);
 UPDATE modeling_model_spec_import_apply_attempt SET cancel_requested=true,last_modified_by=actor,last_modified_date=clock_timestamp()
 WHERE tenant_id=tenant AND id=any(aids);
END $$;
CREATE FUNCTION pg_temp.pjm_restore(d jsonb) RETURNS void LANGUAGE plpgsql AS $$
DECLARE cfg jsonb; k text; fields text; old jsonb:=d->'snapshot';
 configs jsonb:='{
 "models":{"table":"modeling_model_spec","columns":["status","version","import_reset_id","last_modified_date"]},
 "implementations":{"table":"modeling_model_implementation","columns":["import_reset_id"]},
 "revisions":{"table":"modeling_model_spec_revision","columns":["status","snapshot_json","last_modified_date","created_by"]},
 "candidates":{"table":"modeling_model_release_candidate","columns":["status","version","last_modified_by","last_modified_date"]},
 "entries":{"table":"modeling_model_release_candidate_entry","columns":["status","active_claim_key"]},
 "bindings":{"table":"modeling_plan_execution_binding","columns":["deployment_status","version","activation_required","airflow_paused","last_modified_by","last_modified_date"]},
 "tasks":{"table":"ingestion_task","columns":["status","airflow_enabled","last_modified_by","last_modified_date"]},
 "attempts":{"table":"modeling_model_spec_import_apply_attempt","columns":["cancel_requested","last_modified_by","last_modified_date"]}}';
BEGIN
 FOR k,cfg IN SELECT * FROM jsonb_each(configs) LOOP
 SELECT string_agg(format('%I=old.%I',c,c),',') INTO fields FROM jsonb_array_elements_text(cfg->'columns') c;
 EXECUTE format('UPDATE %I t SET %s FROM jsonb_populate_recordset(NULL::%I,$1) old WHERE t.id=old.id',cfg->>'table',fields,cfg->>'table') USING old->k;
 END LOOP;
 INSERT INTO modeling_plan_execution_binding_entry SELECT * FROM jsonb_populate_recordset(NULL::modeling_plan_execution_binding_entry,old->'binding_entries');
 DELETE FROM modeling_model_import_reset WHERE id=(d->>'reset_id')::uuid AND idempotency_key='pjm-offline:'||(d->>'reset_id');
END $$;
SQL
}
load_doc(){
 [[ -r "$1" ]] || die "读不到计划/回执：$1"
 cat <<'SQL'
COPY _pjm_input(payload) FROM STDIN WITH(FORMAT csv,DELIMITER E'\x02',QUOTE E'\x01',ESCAPE E'\x01');
SQL
 awk 'NF{print}' "$1"
 printf '\\.\n'
}
render(){
 { common_sql; load_doc "$1"; cat <<'SQL'
SELECT pg_temp.pjm_validate_doc() IS NOT NULL AS doc_valid \gset
SELECT format('%-44s %-10s 上次导入=%s',o->>'name',o->>'state',coalesce(o->>'last_import_status','-'))
FROM _pjm_input,jsonb_array_elements(payload->'analysis'->'objects') o;
SELECT '待退役模型='||jsonb_array_length(payload->'analysis'->'retire_ids')||
'，待作废发布单='||jsonb_array_length(payload->'analysis'->'candidate_ids')||
'，待解除绑定='||jsonb_array_length(payload->'analysis'->'binding_ids')||
'，待撤下接入任务='||jsonb_array_length(payload->'analysis'->'task_ids') FROM _pjm_input;
SELECT '阻断：'||(b->>'code')||' '||coalesce(b->>'detail','') FROM _pjm_input,jsonb_array_elements(payload->'analysis'->'blockers') b;
SELECT CASE WHEN jsonb_array_length(payload->'analysis'->'blockers')=0 THEN '结论：计划无阻断，可以离线执行。'
ELSE '结论：有阻断，不能执行 apply；不得按无记录继续。' END FROM _pjm_input;
SQL
 } | "${PSQL[@]}"
}
worker_names(){
 docker ps --filter "label=com.docker.compose.project=$COMPOSE" --format '{{.Names}}|{{.Label "com.docker.compose.service"}}' |
 awk -F'|' '$2~/^(dts-platform|dts-ingestion|dts-dbt|airflow-scheduler|airflow-worker|airflow-triggerer)$/{print $1}'
}
offline(){
 local names
 names=$(worker_names) || die "读取服务状态失败"
 if [[ -n "$names" ]]; then
  [[ $STOP == 1 ]] || die "请先停止这些服务，或显式加 --stop-services：$names"
  mapfile -t active <<<"$names"
  docker stop --time 30 "${active[@]}"
 fi
 names=$(worker_names) || die "读取服务状态失败"
 [[ -z "$names" ]] || die "执行服务仍在运行"
}
lock_sql(){
 cat <<'SQL'
BEGIN;
SET LOCAL lock_timeout='10s';
SET LOCAL statement_timeout='60s';
LOCK TABLE modeling_model_spec,modeling_model_spec_revision,modeling_model_implementation,
modeling_model_release_candidate,modeling_model_release_candidate_entry,modeling_plan_execution_binding,
modeling_plan_execution_binding_entry,ingestion_task,modeling_model_spec_import_apply_attempt,modeling_model_import_reset
IN SHARE ROW EXCLUSIVE MODE;
SQL
}
if [[ "$MODE" == check || "$MODE" == plan ]]; then
 if [[ -n "$OUT" ]]; then [[ ! -e "$OUT" ]] || die "输出文件已存在"; mkdir -p "$(dirname -- "$OUT")"
 else work=$(mktemp -d "${BACKUP_DIR:-/var/tmp}/pjm-plan-XXXXXXXX"); OUT="$work/plan.json"; fi
 { common_sql; cat <<'SQL'
DO $$ DECLARE plans uuid[]; BEGIN
 IF (SELECT payload->>'plan_id' FROM _pjm_ctx) IS NULL THEN
 SELECT array_agg(distinct p) INTO plans FROM (
 SELECT m.plan_id p FROM modeling_model_spec m,_pjm_ctx WHERE m.tenant_id=payload->>'tenant' AND m.name IN(SELECT name FROM _pjm_targets)
 UNION SELECT i.plan_id FROM modeling_model_implementation i,_pjm_ctx WHERE i.tenant_id=payload->>'tenant'
 AND i.project_key='pm_analytics_v3' AND i.dbt_unique_id IN(SELECT unique_id FROM _pjm_targets)) x;
 IF coalesce(cardinality(plans),0)<>1 THEN RAISE EXCEPTION 'PLAN_AMBIGUOUS: supply --plan-id; candidates=%',plans; END IF;
 UPDATE _pjm_ctx SET payload=jsonb_set(payload,'{plan_id}',to_jsonb(plans[1]::text));
 END IF;
 IF NOT EXISTS(SELECT 1 FROM modeling_warehouse_plan p,_pjm_ctx WHERE p.id=(payload->>'plan_id')::uuid AND p.tenant_id=payload->>'tenant')
 THEN RAISE EXCEPTION 'PLAN_NOT_FOUND'; END IF;
END $$;
CREATE TEMP TABLE _pjm_document AS
SELECT (SELECT payload FROM _pjm_ctx)||jsonb_build_object('format','pjm-clean-v1','project','pm_analytics_v3',
'reset_id',gen_random_uuid()::text,'snapshot',s,'db_hash',md5(s::text),'analysis',pg_temp.pjm_analyze(s)) payload
FROM (SELECT pg_temp.pjm_snapshot() s) x;
SELECT payload||jsonb_build_object('checksum',pg_temp.pjm_hash(payload)) FROM _pjm_document;
SQL
 } | "${PSQL[@]}" > "$OUT.pending" || die "检查查询失败，未产生可执行计划"
 mv -- "$OUT.pending" "$OUT"; chmod 600 "$OUT"
 render "$OUT"
 echo "只读检查报告/执行计划：$OUT"
 echo "业务数据未修改；下一步应审阅计划，不能直接假定已清理。"
 exit 0
fi
[[ "$MODE" != apply || -n "$PLAN_FILE" ]] || die "先 plan，再用 --plan-file 指定计划"
[[ "$MODE" == apply || -n "$RECEIPT" ]] || die "需要 --receipt"
DOC=${PLAN_FILE:-$RECEIPT}
if [[ "$MODE" == verify ]]; then
 { common_sql; load_doc "$DOC"; cat <<'SQL'
SELECT pg_temp.pjm_validate_doc() IS NOT NULL AS doc_valid \gset
DO $$ DECLARE a jsonb:=pg_temp.pjm_analyze(pg_temp.pjm_snapshot()); BEGIN
 IF jsonb_array_length(a->'blockers')>0 OR jsonb_array_length(a->'retire_ids')>0
 OR jsonb_array_length(a->'candidate_ids')>0 OR jsonb_array_length(a->'binding_ids')>0 OR jsonb_array_length(a->'task_ids')>0
 THEN RAISE EXCEPTION 'NOT_CLEAN_OR_NEW_IMPORT_EXISTS: %',a->'blockers'; END IF;
END $$;
SELECT '校验通过：53 对象已核对，旧模型身份、发布占用、调度条目和关联任务已清理。物理表尚未清理。';
SQL
 } | "${PSQL[@]}"
 exit 0
fi
[[ $(id -u) == 0 && "$CONFIRM" == pm_analytics_v3 ]] || die "离线维护需 root 并加 --confirm pm_analytics_v3"
# Preflight before stopping services.
{ common_sql; load_doc "$DOC"; cat <<SQL
SELECT pg_temp.pjm_validate_doc() IS NOT NULL AS doc_valid \gset
DO \$\$ DECLARE d jsonb; BEGIN SELECT payload INTO d FROM _pjm_input;
IF d->'analysis' IS DISTINCT FROM pg_temp.pjm_analyze(d->'snapshot') THEN RAISE EXCEPTION 'PLAN_ACTIONS_CHANGED'; END IF;
IF '$MODE'='apply' AND (d->>'script_sha' IS DISTINCT FROM (SELECT payload->>'script_sha' FROM _pjm_ctx)
 OR jsonb_array_length(d->'analysis'->'blockers')<>0) THEN RAISE EXCEPTION 'STALE_SCRIPT_OR_BLOCKED_PLAN'; END IF;
IF '$MODE'='rollback' AND d->>'after_hash' IS NULL THEN RAISE EXCEPTION 'NO_COMMITTED_RECEIPT'; END IF;
END \$\$;
SQL
} | "${PSQL[@]}" >/dev/null || die "计划/回执校验失败"
if [[ "$MODE" == apply ]]; then
 RECEIPT=${RECEIPT:-"${PLAN_FILE%.json}.receipt.json"}
 [[ ! -e "$RECEIPT" && ! -e "$RECEIPT.pending" ]] || die "已有回执，先 verify，不能覆盖重跑"
fi
offline
if [[ "$MODE" == apply ]]; then
 dag_text=$({ common_sql; load_doc "$DOC"; cat <<'SQL'
SELECT d FROM (
SELECT b->>'dag_id' d FROM _pjm_input,jsonb_array_elements(payload->'snapshot'->'bindings') b
UNION SELECT b->>'dag_id' FROM _pjm_input,jsonb_array_elements(payload->'snapshot'->'dispatches') b
UNION SELECT b->>'dag_id' FROM _pjm_input,jsonb_array_elements(payload->'snapshot'->'runs') b
UNION SELECT b->>'dag_id' FROM _pjm_input,jsonb_array_elements(payload->'snapshot'->'tasks') b) x WHERE nullif(d,'') IS NOT NULL ORDER BY d;
SQL
 } | "${PSQL[@]}") || die "读取 DAG 范围失败"
 dag_values=
 while IFS= read -r d; do
  [[ -n "$d" ]] || continue
  [[ "$d" =~ ^[A-Za-z0-9_.:-]{1,250}$ ]] || die "不支持的 DAG ID"
  dag_values+="('$d'),"
 done <<<"$dag_text"
 if [[ -n "$dag_values" ]]; then
  { cat <<SQL
BEGIN; SET LOCAL lock_timeout='10s'; SET LOCAL statement_timeout='30s';
CREATE TEMP TABLE _pjm_dags(id text PRIMARY KEY);
INSERT INTO _pjm_dags VALUES ${dag_values%,};
DO \$\$ BEGIN IF EXISTS(SELECT 1 FROM dag_run WHERE dag_id IN(SELECT id FROM _pjm_dags) AND state IN('running','queued'))
THEN RAISE EXCEPTION 'AIRFLOW_RUNS_ACTIVE: finish runs first'; END IF; END \$\$;
UPDATE dag SET is_paused=true WHERE dag_id IN(SELECT id FROM _pjm_dags);
COMMIT;
SQL
  } | docker exec -i "$PG" sh -c 'exec psql -XqAt -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "$1"' sh "$AFDB" ||
   die "Airflow 状态不允许清理；服务保持停止，模型数据未清理"
 fi
 { common_sql; load_doc "$DOC"; cat <<'SQL'
SELECT pg_temp.pjm_validate_doc() IS NOT NULL AS doc_valid \gset
SQL
 lock_sql; cat <<'SQL'
DO $$ DECLARE d jsonb; s jsonb; BEGIN SELECT payload INTO d FROM _pjm_input; s:=pg_temp.pjm_snapshot();
 IF md5(s::text) IS DISTINCT FROM d->>'db_hash' THEN RAISE EXCEPTION 'STATE_CHANGED: generate a new plan'; END IF;
 IF jsonb_array_length(pg_temp.pjm_analyze(s)->'blockers')<>0 THEN RAISE EXCEPTION 'NEW_BLOCKERS'; END IF;
 PERFORM pg_advisory_xact_lock(hashtextextended('model-import-reset:'||(d->>'tenant')||':pm_analytics_v3',0));
 PERFORM pg_temp.pjm_clean(d);
END $$;
CREATE TEMP TABLE _pjm_receipt AS SELECT (payload-'checksum')||jsonb_build_object('state','COMMITTED',
'after',s,'after_hash',md5(s::text)) payload FROM _pjm_input,(SELECT pg_temp.pjm_snapshot() s) x;
SELECT payload||jsonb_build_object('checksum',pg_temp.pjm_hash(payload)) FROM _pjm_receipt;
COMMIT;
SQL
 } | "${PSQL[@]}" > "$RECEIPT.pending" ||
  die "未确认事务提交，请保留 .pending 并核对状态；服务/DAG 保持停止，不能直接重跑"
 mv -- "$RECEIPT.pending" "$RECEIPT"; chmod 600 "$RECEIPT"
 echo "清理已提交，轻量回执：$RECEIPT"
 echo "服务未重启，DAG 已暂停；物理表和表内数据未修改，没有做整库备份。"
 bash "${BASH_SOURCE[0]}" verify --receipt "$RECEIPT" --database "$DB" --airflow-db "$AFDB" --package "$PACKAGE"
else
 { common_sql; load_doc "$DOC"; cat <<'SQL'
SELECT pg_temp.pjm_validate_doc() IS NOT NULL AS doc_valid \gset
SQL
 lock_sql; cat <<'SQL'
DO $$ DECLARE d jsonb; BEGIN SELECT payload INTO d FROM _pjm_input;
 IF md5(pg_temp.pjm_snapshot()::text) IS DISTINCT FROM d->>'after_hash' THEN RAISE EXCEPTION 'STATE_CHANGED_AFTER_CLEANUP'; END IF;
 PERFORM pg_temp.pjm_restore(d);
 IF md5(pg_temp.pjm_snapshot()::text) IS DISTINCT FROM d->>'db_hash' THEN RAISE EXCEPTION 'ROLLBACK_VERIFICATION_FAILED'; END IF;
END $$;
COMMIT;
SQL
 } | "${PSQL[@]}" || die "撤销未成功；保留回执核对"
 echo "已撤销本次平台元数据修改；服务/DAG 启停状态没有自动恢复。"
fi
