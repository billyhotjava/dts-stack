#!/usr/bin/env bash
# Offline preparation only: preserve unused legacy modeling metadata before retirement.
# Does not start services, edit deployment files, reset Airflow or change Liquibase history.
set -euo pipefail
umask 077
export LC_ALL=C
if [[ $# -lt 4 || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage:
  bash 07-prepare-legacy-model-retirement.sh preview PG_CONTAINER DATABASE NEW_EVIDENCE_DIR
  bash 07-prepare-legacy-model-retirement.sh apply PG_CONTAINER DATABASE NEW_EVIDENCE_DIR \
    --copied-pg --old-models-unused --yes
For isolated tests only: add --rehearsal and use a dts_rehearsal_* database.
Requires Bash, Docker and GNU tools; psql/pg_dump run inside the existing PG container.
apply requires all other containers in the PG Compose project stopped (except --rehearsal).
Keep a full pre-upgrade PG cold backup and original images for rollback after migrations.
HELP
 exit 2
fi
MODE=$1; PG=$2; DB=$3; OUT=$4; shift 4
COPIED=no; UNUSED=no; YES=no; REHEARSAL=no
for ARG in "$@"; do
 case "$ARG" in
 --copied-pg) COPIED=yes;;
 --old-models-unused) UNUSED=yes;;
 --yes) YES=yes;;
 --rehearsal) REHEARSAL=yes;;
 *) printf 'STOP: unknown argument: %s\n' "$ARG" >&2; exit 2;;
 esac
done
[[ $MODE == preview || $MODE == apply ]] || { echo 'STOP: use preview or apply' >&2; exit 2; }
[[ $PG =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || exit 2
if [[ $REHEARSAL == yes ]]; then
 [[ $DB =~ ^dts_rehearsal_[a-z0-9_]+$ && ${#DB} -le 63 ]] || { echo 'STOP: rehearsal database must start with dts_rehearsal_' >&2; exit 2; }
else
 [[ $DB == dts_platform ]] || { echo 'STOP: only dts_platform is supported outside isolated rehearsal' >&2; exit 2; }
fi
[[ $OUT == /* && $OUT != / && $OUT != *$'\n'* && $OUT != *$'\t'* && ! -e $OUT && ! -L $OUT ]] || { echo 'STOP: output must be a new absolute directory' >&2; exit 2; }
for TOOL in docker install readlink sha256sum date sort; do command -v "$TOOL" >/dev/null || { printf 'STOP: missing %s\n' "$TOOL" >&2; exit 2; }; done
[[ $(readlink -m -- "$OUT") == "$OUT" ]] || { echo 'STOP: output must have canonical parents without symlinks' >&2; exit 2; }
[[ $(docker inspect "$PG" --format '{{.State.Running}}') == true ]] || { echo 'STOP: PG is not running' >&2; exit 2; }
ROOT=$(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')
PROJECT=$(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project"}}')
[[ $ROOT == /* && $PROJECT =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ ]] || { echo 'STOP: select a PG container belonging to the formal Compose deployment' >&2; exit 2; }
ROOT=$(readlink -m -- "$ROOT")
[[ $OUT != "$ROOT" && $OUT != "$ROOT"/* && $ROOT != "$OUT"/* ]] || { echo 'STOP: evidence must be outside the deployment directory and its parents' >&2; exit 2; }
if [[ $MODE == apply ]]; then
 [[ $COPIED == yes && $UNUSED == yes && $YES == yes ]] || { echo 'STOP: apply requires --copied-pg --old-models-unused --yes' >&2; exit 2; }
 if [[ $REHEARSAL == no ]]; then
  PG_ID=$(docker inspect "$PG" --format '{{.Id}}')
  RUNNING=$(docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT")
  while IFS= read -r ID; do
   [[ -z $ID || $ID == "$PG_ID" ]] || { echo 'STOP: stop the other Compose project containers first; keep only PG running' >&2; exit 2; }
  done <<< "$RUNNING"
 fi
fi
install -d -m 700 "$OUT"
trap 'RC=$?; if ((RC)); then printf "FAILED: exit=%s; preserve evidence at %s. Services were not started.\n" "$RC" "$OUT" >&2; fi' EXIT
ARCHIVE="dts_v223_retire_$(date -u +%Y%m%d%H%M%S)_$$"
printf 'mode=%s\ncontainer=%s\ndatabase=%s\nproject=%s\narchive=%s\ncopied_pg_operator_assertion=%s\nold_models_unused_operator_assertion=%s\n' "$MODE" "$PG" "$DB" "$PROJECT" "$ARCHIVE" "$COPIED" "$UNUSED" > "$OUT/run.meta"
docker inspect "$PG" --format 'image={{.Image}}{{range .Mounts}}{{printf "\nmount=%s -> %s" .Source .Destination}}{{end}}' >> "$OUT/run.meta"
sha256sum "${BASH_SOURCE[0]}" > "$OUT/script.sha256"
cat > "$OUT/prepare.sql" <<'SQL'
\set ON_ERROR_STOP on
\pset pager off
BEGIN;
\if :do_apply
\else
SET TRANSACTION READ ONLY;
\endif
SET LOCAL search_path = pg_catalog, public;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '120s';
SELECT set_config('dts.retire_apply', :'do_apply', true) AS apply,
       set_config('dts.retire_archive', :'archive', true) AS archive,
       set_config('dts.retire_database', :'target_db', true) AS target_database;
SELECT 'SYSTEM_IDENTIFIER' AS item, system_identifier::text AS value FROM pg_control_system();
DO $prepare$
DECLARE
 do_apply boolean := current_setting('dts.retire_apply')::boolean;
 archive_name text := current_setting('dts.retire_archive');
 models text[] := ARRAY['modeling_plan','modeling_sql_model','modeling_plan_version','modeling_plan_review'];
 assets text[] := ARRAY['asset_grant','asset_ownership'];
 targets text[] := ARRAY[]::text[];
 model_oids oid[] := ARRAY[]::oid[];
 target_oids oid[] := ARRAY[]::oid[];
 item text; predicate text; n bigint; total bigint := 0; mismatch bigint;
 selectors integer; exists_models integer := 0;
BEGIN
 IF current_database() <> current_setting('dts.retire_database') THEN RAISE EXCEPTION 'Wrong database'; END IF;
 IF do_apply AND NOT pg_try_advisory_xact_lock(hashtext('dts-v223-legacy-retirement')) THEN RAISE EXCEPTION 'Another preparation is running'; END IF;
 IF do_apply AND EXISTS(SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND pid<>pg_backend_pid() AND backend_type='client backend') THEN
  RAISE EXCEPTION 'Other database clients remain connected; stop writers first';
 END IF;
 FOREACH item IN ARRAY ARRAY['databasechangelog','ingestion_task','asset_grant','asset_ownership'] LOOP
  IF to_regclass('public.'||item) IS NULL THEN RAISE EXCEPTION 'Missing DTS table: %',item; END IF;
 END LOOP;
 FOREACH item IN ARRAY models LOOP
  IF to_regclass('public.'||item) IS NOT NULL THEN
   targets:=array_append(targets,item); model_oids:=array_append(model_oids,to_regclass('public.'||item)::oid);
   IF item IN ('modeling_plan','modeling_sql_model') THEN exists_models:=exists_models+1; END IF;
  END IF;
 END LOOP;
 IF exists_models=1 THEN RAISE EXCEPTION 'Unexpected partial plan/sql-model schema'; END IF;
 targets:=targets||assets||ARRAY['ingestion_task'];
 FOREACH item IN ARRAY targets LOOP
  target_oids:=array_append(target_oids,to_regclass('public.'||item)::oid);
  IF do_apply THEN EXECUTE format('LOCK TABLE public.%I IN ACCESS EXCLUSIVE MODE',item); END IF;
 END LOOP;
 IF EXISTS(SELECT 1 FROM pg_class WHERE oid=ANY(target_oids) AND (relkind<>'r' OR relrowsecurity OR relhassubclass OR relispartition)) THEN
  RAISE EXCEPTION 'Partitioned/inherited/foreign tables or row security require review';
 END IF;
 IF EXISTS(SELECT 1 FROM pg_constraint WHERE contype='f' AND confrelid=ANY(array_remove(target_oids,'public.ingestion_task'::regclass::oid)) AND NOT conrelid=ANY(target_oids)) THEN
  RAISE EXCEPTION 'External incoming foreign keys require review; no cascade is performed';
 END IF;
 IF EXISTS(SELECT 1 FROM pg_constraint c WHERE c.contype='f' AND (c.conrelid=ANY(model_oids) OR c.confrelid=ANY(model_oids))
   AND NOT coalesce((
    (c.conrelid=to_regclass('public.modeling_plan_review') AND c.confrelid=to_regclass('public.modeling_plan') AND c.conname='fk_modeling_plan_review_plan') OR
    (c.conrelid=to_regclass('public.modeling_plan_version') AND c.confrelid=to_regclass('public.modeling_plan') AND c.conname='fk_modeling_plan_version_plan') OR
    (c.conrelid=to_regclass('public.modeling_plan') AND c.confrelid=to_regclass('public.catalog_domain') AND c.conname='fk_modeling_plan_domain') OR
    (c.conrelid=to_regclass('public.modeling_sql_model') AND c.confrelid=to_regclass('public.modeling_model_spec') AND c.conname='fk_modeling_sql_model_spec')
   ), false)) THEN RAISE EXCEPTION 'Unknown modeling foreign keys require review'; END IF;
 IF EXISTS(SELECT 1 FROM pg_trigger WHERE NOT tgisinternal AND tgenabled<>'D' AND tgrelid=ANY(target_oids)
   AND NOT coalesce((tgrelid=to_regclass('public.modeling_sql_model') AND (
    (tgname='trg_modeling_sql_model_spec_delete_guard' AND md5(pg_get_functiondef(tgfoid))='2ee4aa8615cac3359cdfa70c07ce8eef') OR
    -- 20260724_09 BEFORE INSERT/UPDATE binding check: present once platform migrated that far
    -- (a failed first start), and never fired by the DELETE below.
    (tgname='trg_modeling_sql_model_spec_binding' AND md5(pg_get_functiondef(tgfoid))='7fdbd3742cc3551219582b42944cde26'))), false)) THEN
  RAISE EXCEPTION 'Custom triggers require review';
 END IF;
 IF EXISTS(SELECT 1 FROM pg_depend d JOIN pg_rewrite r ON r.oid=d.objid JOIN pg_class v ON v.oid=r.ev_class
    WHERE d.refobjid=ANY(model_oids) AND v.relkind IN ('v','m')) THEN
  RAISE EXCEPTION 'Views depending on old modeling tables require review';
 END IF;
 -- Other retirement paths are intentionally not erased by this script.
 FOREACH item IN ARRAY ARRAY['semantic_subject_domain','semantic_business_object','semantic_object_table_mapping','semantic_dimension','semantic_metric','semantic_model','semantic_generated_artifact','semantic_model_dimension','semantic_model_metric','semantic_model_review_log','semantic_model_run','modeling_legacy_object_migration_batch','modeling_legacy_object_migration','modeling_legacy_api_usage','modeling_model_registration_step','modeling_standard_binding','modeling_business_object','modeling_dimension_definition_legacy_map','modeling_dimension_definition_migration_batch'] LOOP
  IF to_regclass('public.'||item) IS NOT NULL THEN
   EXECUTE format('SELECT count(*) FROM public.%I',item) INTO n;
   IF n<>0 THEN RAISE EXCEPTION 'Other legacy metadata requires a separate plan: % (% rows)',item,n; END IF;
  END IF;
 END LOOP;
 IF EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='modeling_sql_model' AND column_name='model_spec_id') THEN
  EXECUTE 'SELECT count(*) FROM public.modeling_sql_model WHERE model_spec_id IS NOT NULL' INTO n;
  IF n<>0 THEN RAISE EXCEPTION 'SQL models linked to ModelSpec require review'; END IF;
 END IF;
 -- Preserve governance/lineage evidence rather than silently deleting it.
 FOREACH item IN ARRAY ARRAY['asset_permission_audit','asset_permission_policy_injection','catalog_asset_tag','catalog_classification_event','catalog_classification_migration_item','catalog_classification_snapshot','catalog_external_asset_identity','catalog_external_asset_sync_item','catalog_dataset_lineage'] LOOP
  IF to_regclass('public.'||item) IS NOT NULL THEN
   predicate:=CASE WHEN item='catalog_dataset_lineage' THEN 'upper(upstream_asset_type) IN (''MODELING_SQL_MODEL'',''MODELING_PLAN'') OR upper(downstream_asset_type) IN (''MODELING_SQL_MODEL'',''MODELING_PLAN'')' ELSE 'upper(asset_type) IN (''MODELING_SQL_MODEL'',''MODELING_PLAN'')' END;
   EXECUTE format('SELECT count(*) FROM public.%I WHERE %s',item,predicate) INTO n;
   IF n<>0 THEN RAISE EXCEPTION 'Legacy asset evidence requires a separate plan: % (% rows)',item,n; END IF;
  END IF;
 END LOOP;
 SELECT count(*) INTO selectors FROM information_schema.columns WHERE table_schema='public' AND table_name='ingestion_task' AND column_name IN ('dbt_model_selector','dbt_dag_selector');
 IF selectors=1 THEN RAISE EXCEPTION 'Unexpected partial selector schema'; END IF;
 IF selectors=2 THEN
  IF EXISTS(SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attnum=ANY(c.conkey)
     WHERE c.conrelid='public.ingestion_task'::regclass AND a.attname IN ('dbt_model_selector','dbt_dag_selector'))
   OR EXISTS(SELECT 1 FROM pg_index i JOIN pg_attribute a ON a.attrelid=i.indrelid AND a.attnum=ANY(i.indkey::smallint[])
     WHERE i.indrelid='public.ingestion_task'::regclass AND a.attname IN ('dbt_model_selector','dbt_dag_selector'))
   OR EXISTS(SELECT 1 FROM pg_depend d JOIN pg_rewrite r ON r.oid=d.objid JOIN pg_class v ON v.oid=r.ev_class
     JOIN pg_attribute a ON a.attrelid=d.refobjid AND a.attnum=d.refobjsubid
     WHERE d.refobjid='public.ingestion_task'::regclass AND a.attname IN ('dbt_model_selector','dbt_dag_selector') AND v.relkind IN ('v','m')) THEN
   RAISE EXCEPTION 'Selector constraints/indexes/views require review';
  END IF;
 END IF;
 FOREACH item IN ARRAY targets LOOP
  IF item='ingestion_task' THEN
   IF selectors=0 THEN RAISE NOTICE 'SELECTORS_ALREADY_RETIRED'; CONTINUE; END IF;
   predicate:='WHERE nullif(btrim(dbt_model_selector),'''') IS NOT NULL OR nullif(btrim(dbt_dag_selector),'''') IS NOT NULL';
  ELSE
   predicate:=CASE WHEN item=ANY(assets) THEN 'WHERE upper(asset_type) IN (''MODELING_SQL_MODEL'',''MODELING_PLAN'')' ELSE '' END;
  END IF;
  EXECUTE format('SELECT count(*) FROM public.%I %s',item,predicate) INTO n;
  total:=total+n;
  RAISE NOTICE 'PREVIEW % rows=%',item,n;
 END LOOP;
 IF total=0 THEN RAISE NOTICE 'NOOP: no supported legacy records remain'; RETURN; END IF;
 IF NOT do_apply THEN RAISE NOTICE 'PREVIEW_ONLY: no archive, updates or deletes'; RETURN; END IF;
 IF to_regnamespace(archive_name) IS NOT NULL THEN RAISE EXCEPTION 'Archive already exists'; END IF;
 EXECUTE format('CREATE SCHEMA %I',archive_name);
 EXECUTE format('REVOKE ALL ON SCHEMA %I FROM PUBLIC',archive_name);
 FOREACH item IN ARRAY targets LOOP
  IF item='ingestion_task' THEN
   IF selectors=0 THEN CONTINUE; END IF;
   predicate:='WHERE nullif(btrim(dbt_model_selector),'''') IS NOT NULL OR nullif(btrim(dbt_dag_selector),'''') IS NOT NULL';
   EXECUTE format('CREATE TABLE %I.%I AS SELECT id,dbt_model_selector,dbt_dag_selector FROM public.%I %s',archive_name,item,item,predicate);
   EXECUTE format('SELECT count(*) FROM ((SELECT id,dbt_model_selector,dbt_dag_selector FROM public.%1$I %3$s EXCEPT ALL SELECT * FROM %2$I.%1$I) UNION ALL (SELECT * FROM %2$I.%1$I EXCEPT ALL SELECT id,dbt_model_selector,dbt_dag_selector FROM public.%1$I %3$s)) delta',item,archive_name,predicate) INTO mismatch;
  ELSE
   predicate:=CASE WHEN item=ANY(assets) THEN 'WHERE upper(asset_type) IN (''MODELING_SQL_MODEL'',''MODELING_PLAN'')' ELSE '' END;
   EXECUTE format('CREATE TABLE %I.%I AS SELECT * FROM public.%I %s',archive_name,item,item,predicate);
   EXECUTE format('SELECT count(*) FROM ((SELECT to_jsonb(s) FROM public.%1$I s %3$s EXCEPT ALL SELECT to_jsonb(a) FROM %2$I.%1$I a) UNION ALL (SELECT to_jsonb(a) FROM %2$I.%1$I a EXCEPT ALL SELECT to_jsonb(s) FROM public.%1$I s %3$s)) delta',item,archive_name,predicate) INTO mismatch;
  END IF;
  IF mismatch<>0 THEN RAISE EXCEPTION 'Archive differs from source: %',item; END IF;
 END LOOP;
 EXECUTE format('REVOKE ALL ON ALL TABLES IN SCHEMA %I FROM PUBLIC',archive_name);
 FOREACH item IN ARRAY assets LOOP
  EXECUTE format('DELETE FROM public.%I WHERE upper(asset_type) IN (''MODELING_SQL_MODEL'',''MODELING_PLAN'')',item);
 END LOOP;
 FOREACH item IN ARRAY ARRAY['modeling_plan_review','modeling_plan_version','modeling_sql_model','modeling_plan'] LOOP
  IF to_regclass('public.'||item) IS NOT NULL THEN EXECUTE format('DELETE FROM public.%I',item); END IF;
 END LOOP;
 IF selectors=2 THEN
  EXECUTE format('UPDATE public.ingestion_task t SET dbt_model_selector=NULL,dbt_dag_selector=NULL FROM %I.ingestion_task a WHERE t.id=a.id',archive_name);
 END IF;
 RAISE NOTICE 'PREPARED archive=%; start official migrations separately',archive_name;
END
$prepare$;
COMMIT;
SQL
DO_APPLY=false
if [[ $MODE == apply ]]; then
 # The dump is private. Existing full-cluster cold backup is still needed for complete rollback.
 docker exec "$PG" sh -c 'exec pg_dump -U "$POSTGRES_USER" -d "$1" -Fc --no-owner --no-acl' sh "$DB" > "$OUT/dts_platform.before.dump" 2> "$OUT/backup.log"
 [[ -s $OUT/dts_platform.before.dump ]] || { echo 'STOP: empty backup' >&2; exit 1; }
 docker exec -i "$PG" pg_restore --list < "$OUT/dts_platform.before.dump" > "$OUT/backup.list"
 (cd "$OUT"; sha256sum dts_platform.before.dump > backup.sha256)
 DO_APPLY=true
fi
if ! docker exec -i "$PG" sh -c 'exec psql -X -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1 -v do_apply="$2" -v archive="$3" -v target_db="$1"' sh "$DB" "$DO_APPLY" "$ARCHIVE" < "$OUT/prepare.sql" > "$OUT/prepare.log" 2>&1; then
 cat "$OUT/prepare.log" >&2
 exit 1
fi
cat "$OUT/prepare.log"
(cd "$OUT"; sha256sum run.meta prepare.sql prepare.log script.sha256 > SHA256SUMS)
printf 'PASS %s: %s\n' "$MODE" "$OUT"
if [[ $MODE == apply ]]; then
 printf 'Preparation only. Services, Airflow and Liquibase history were not changed.\n'
else
 printf 'Read-only preview completed. Use a NEW evidence directory for apply.\n'
fi
