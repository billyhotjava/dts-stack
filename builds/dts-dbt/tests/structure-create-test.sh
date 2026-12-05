#!/usr/bin/env bash
# Real dbt/PostgreSQL regression for structure CREATE-only materializations.
# Usage: structure-create-test.sh [--baseline] [--dbt-image declared-tag] [postgres-image ...]
# --baseline uses ordinary dbt materializations: protection assertions must fail on real data replacement.
# Uses existing images only; no image builds/pulls or application deployment. Logs and projects are retained.
set -euo pipefail

TEST_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
# The committed image configuration is the only source of the DTS runtime tag.
# shellcheck disable=SC1091
source "$TEST_ROOT/imgversion.conf"
DBT_IMAGE="$IMAGE_DBT"
BASELINE=false
while [ "$#" -gt 0 ]; do
  case "$1" in
    --baseline) BASELINE=true; shift ;;
    --dbt-image)
      [ "$#" -ge 2 ] || { echo '--dbt-image requires the declared tag' >&2; exit 2; }
      [ "$2" = "$IMAGE_DBT" ] || { echo 'dbt image must match committed IMAGE_DBT' >&2; exit 2; }
      DBT_IMAGE="$2"; shift 2 ;;
    --help|-h) sed -n '2,5p' "$0"; exit 0 ;;
    --*) echo "unsupported option: $1" >&2; exit 2 ;;
    *) break ;;
  esac
done
PG_IMAGES=("$@")
[ "${#PG_IMAGES[@]}" -gt 0 ] || PG_IMAGES=(postgres:17.6)
for image in "$DBT_IMAGE" "${PG_IMAGES[@]}"; do
  docker image inspect "$image" >/dev/null || { echo "required existing image unavailable: $image" >&2; exit 2; }
done
if [ "$BASELINE" = false ]; then
  [ -f "$TEST_ROOT/services/dts-dbt/macros/dts_platform/dts_structure_create.sql" ] || { echo 'structure macro is missing' >&2; exit 2; }
fi

WORK="$(mktemp -d "${TMPDIR:-/var/tmp}/dts-structure-create.XXXXXX")"
chmod 0755 "$WORK"
TEST_ID="${WORK##*/}"
NET="$TEST_ID"
PG=""
SEC=(--security-opt seccomp=unconfined)
failures=0
checks=0
LAST_STATUS=0
LAST_LOG=""
cleanup() {
  [ -z "$PG" ] || docker rm -fv "$PG" >/dev/null 2>&1 || true
  docker network rm "$NET" >/dev/null 2>&1 || true
  printf 'structure-create artifacts=%s\n' "$WORK"
}
trap cleanup EXIT
docker network create --internal "$NET" >/dev/null
mkdir -p "$WORK/profiles"
cat > "$WORK/profiles/profiles.yml" <<'YAML'
qa:
  target: qa
  outputs:
    qa:
      type: postgres
      host: "{{ env_var('PGHOST') }}"
      user: postgres
      password: structure_create_qa
      port: 5432
      dbname: postgres
      schema: public
      threads: 2
YAML
chmod -R a+rX "$WORK/profiles"

check_eq() {
  checks=$((checks + 1))
  if [ "$2" = "$3" ]; then
    printf '  PASS %s: %s\n' "$1" "$3"
  else
    printf '  FAIL %s: expected=%s actual=%s\n' "$1" "$2" "$3"
    failures=$((failures + 1))
  fi
}
query() { docker exec "$PG" psql -X -v ON_ERROR_STOP=1 -U postgres -d postgres -Atq -c "$1"; }
snapshot() {
  query "select 'public.$1'::regclass::oid::text || '|' ||
    (select count(*)::text from public.$1) || '|' ||
    (select md5(coalesce(string_agg(to_jsonb(r)::text, E'\n' order by to_jsonb(r)::text), '')) from public.$1 r)"
}
view_snapshot() {
  local rows definition
  rows="$(snapshot "$1")" || return $?
  definition="$(query "select pg_get_viewdef('public.$1'::regclass,true)")" || return $?
  printf '%s|%s' "$rows" "$definition"
}
project() { # directory original-materialization alias SQL structure|data
  local directory="$1" original="$2" alias="$3" sql="$4" purpose="$5" selected
  mkdir -p "$directory/models" "$directory/macros"
  printf "name: structure_qa\nversion: '1.0'\nconfig-version: 2\nprofile: qa\n" > "$directory/dbt_project.yml"
  cp "$TEST_ROOT/services/dts-dbt/macros/dts_platform/dts_schema_only.sql" "$directory/macros/"
  cp "$TEST_ROOT/services/dts-dbt/macros/dts_platform/dts_empty_ref.sql" "$directory/macros/"
  if [ "$BASELINE" = false ]; then cp "$TEST_ROOT/services/dts-dbt/macros/dts_platform/dts_structure_create.sql" "$directory/macros/"; fi
  cat > "$directory/models/sources.yml" <<'YAML'
version: 2
sources:
  - name: qa
    schema: public
    tables:
      - name: qa_source_data
YAML
  printf "{{ config(materialized='%s', alias='%s', unique_key='id') }}\n%s\n" "$original" "$alias" "$sql" > "$directory/models/main.sql"
  if [ "$purpose" = structure ] && [ "$BASELINE" = false ]; then
    selected=dts_structure_table
    [ "$original" != view ] || selected=dts_structure_view
    printf "{{ config(materialized='%s', dts_build_purpose='STRUCTURE_BUILD') }}\n" "$selected" >> "$directory/models/main.sql"
  fi
  chmod -R a+rX "$directory"
}
run_dbt() { # project label dbt-command...
  local directory="$1" label="$2"
  shift 2
  LAST_LOG="$WORK/$label.log"
  if docker run --rm "${SEC[@]}" --network "$NET" \
    -e PGHOST="$PG" -e DBT_SEND_ANONYMOUS_USAGE_STATS=false \
    -v "$directory":/p -v "$WORK/profiles":/profiles:ro -w /p --entrypoint /bin/bash \
    "$DBT_IMAGE" -lc 'exec dbt "$@"' -- "$@" --project-dir /p --profiles-dir /profiles > "$LAST_LOG" 2>&1; then
    LAST_STATUS=0
  else
    LAST_STATUS=$?
  fi
}
check_refused() {
  local rejected=false duplicate=false
  [ "$LAST_STATUS" -eq 0 ] || rejected=true
  grep -Eqi 'already exists|42P07' "$LAST_LOG" && duplicate=true || true
  check_eq "$1 rejected" true "$rejected"
  check_eq "$1 is a real duplicate-relation error" true "$duplicate"
}

index=0
for image in "${PG_IMAGES[@]}"; do
  index=$((index + 1))
  PG="$TEST_ID-pg-$index"
  docker run -d "${SEC[@]}" --name "$PG" --network "$NET" \
    -e POSTGRES_PASSWORD=structure_create_qa "$image" >/dev/null
  ready=false
  for _ in $(seq 1 60); do
    if docker exec "$PG" pg_isready -U postgres >/dev/null 2>&1; then ready=true; break; fi
    sleep 1
  done
  [ "$ready" = true ] || { echo "PostgreSQL did not become ready: $image" >&2; exit 2; }
  sleep 1
  server_version="$(query 'show server_version_num')"
  printf '== server=%s image=%s baseline=%s dbt=%s\n' "$server_version" "$image" "$BASELINE" "$DBT_IMAGE"
  query "create table qa_source_data(id integer,value text); insert into qa_source_data values(1,'source-A'),(2,'source-B');"

  if [ "$BASELINE" = false ]; then
    query "create table qa_prior_output(id integer); insert into qa_prior_output values (17)"
    oid="$(query "select 'qa_prior_output'::regclass::oid")"
    pin="$(query "select jsonb_build_object('mode','ARCHIVE_FOR_VIEW','databaseName',current_database(),
        'schemaName',current_schema(),'tableName',c.relname,'objectId',c.oid::bigint,'columnSignature',
        md5(jsonb_build_array((select jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,
        a.attidentity,a.attgenerated,a.attcollation,null) order by a.attnum) from pg_attribute a
        where a.attrelid=c.oid and a.attnum>0 and not a.attisdropped),null)::text))
        from pg_class c where c.oid=$oid")"
    dir="$WORK/pg$index-archive-view"
    project "$dir" view qa_prior_output "select id from {{ source('qa','qa_source_data') }}" structure
    printf "{{ config(dts_reviewed_table=fromjson('%s')) }}\n" "$pin" >> "$dir/models/main.sql"
    cp "$dir/models/main.sql" "$dir/approval.sql"
    printf "{{ config(dts_reviewed_table=none) }}\n" >> "$dir/models/main.sql"
    run_dbt "$dir" "pg$index-archive-no-approval" run
    check_refused 'unapproved view conversion'
    check_eq 'unapproved table retained' 17 "$(query 'select id from qa_prior_output')"
    mv "$dir/approval.sql" "$dir/models/main.sql"
    query "alter table qa_prior_output rename to qa_manual_original; create table qa_prior_output(id integer); insert into qa_prior_output values(31)"
    run_dbt "$dir" "pg$index-archive-replaced" run
    check_eq 'manual same-name replacement invalidates oid approval' 1 "$(grep -c -m1 MODEL_TABLE_REUSE_STALE "$LAST_LOG")"
    check_eq 'replacement table untouched' 31 "$(query 'select id from qa_prior_output')"
    query "drop table qa_prior_output; alter table qa_manual_original rename to qa_prior_output; grant select on qa_prior_output to public"
    run_dbt "$dir" "pg$index-archive-grants" run
    check_eq 'changed read access rolls back conversion' 1 "$(grep -c -m1 MODEL_TABLE_VIEW_ACCESS_CHANGED "$LAST_LOG")"
    check_eq 'access conflict preserves original table' "$oid|17" "$(query "select 'qa_prior_output'::regclass::oid,id from qa_prior_output")"
    query "revoke select on qa_prior_output from public"
    query "alter table qa_prior_output add column manual_edit text"
    run_dbt "$dir" "pg$index-archive-column-drift" run
    check_eq 'manual edit invalidates column approval' 1 "$(grep -c -m1 MODEL_TABLE_REUSE_STALE "$LAST_LOG")"
    query "alter table qa_prior_output drop column manual_edit; create view qa_external_reader as select id from qa_prior_output"
    run_dbt "$dir" "pg$index-archive-reader" run
    check_eq 'late reader blocks migration' 1 "$(grep -c -m1 MODEL_TABLE_VIEW_MIGRATION_BLOCKED "$LAST_LOG")"
    query "drop view qa_external_reader; create table __dts_archive_$oid(unrelated text)"
    cp "$dir/models/main.sql" "$dir/approved.sql"
    sed -i 's/select id from/select missing_column from/' "$dir/models/main.sql"
    run_dbt "$dir" "pg$index-archive-rollback" run
    check_eq 'invalid view fails' 1 "$([ "$LAST_STATUS" != 0 ] && echo 1 || echo 0)"
    check_eq 'failed conversion restores original oid and data' "$oid|17" "$(query "select 'qa_prior_output'::regclass::oid,id from qa_prior_output")"
    mv "$dir/approved.sql" "$dir/models/main.sql"
    run_dbt "$dir" "pg$index-archive-success" run
    check_eq 'reviewed conversion succeeds' 0 "$LAST_STATUS"
    check_eq 'archived relation retains oid and data' "$oid|17" "$(query "select '__dts_archive_${oid}_1'::regclass::oid,id from __dts_archive_${oid}_1")"
    check_eq 'view at original name reads live source' 'v|1,2' "$(query "select relkind,(select string_agg(id::text,',' order by id) from qa_prior_output) from pg_class where oid='qa_prior_output'::regclass")"
    run_dbt "$dir" "pg$index-archive-repeat" run
    check_eq 'stale request cannot archive twice' 1 "$([ "$LAST_STATUS" != 0 ] && echo 1 || echo 0)"
    check_eq 'retained table unchanged on replay' 17 "$(query "select id from __dts_archive_${oid}_1")"
  fi

  # Existing business table: rejection must preserve physical identity and every row.
  query "create table qa_existing_table(id integer,value text); insert into qa_existing_table values(7,'keep-table');"
  before="$(snapshot qa_existing_table)"
  dir="$WORK/pg$index-existing-table"
  project "$dir" table qa_existing_table "select 100 as id, 'replacement'::text as value" structure
  run_dbt "$dir" "pg$index-existing-table" run --full-refresh
  check_refused 'existing table'
  actual="$(snapshot qa_existing_table)"
  check_eq 'existing table oid/count/content' "$before" "$actual"

  # Replacing a selected view preserves its readers; incompatible changes roll back.
  query "create view qa_existing_view as select * from qa_source_data where id=1;
         create view qa_external_reader as select id from qa_existing_view;"
  dir="$WORK/pg$index-existing-view"
  project "$dir" view qa_existing_view "select 100 as id, 'replacement'::text as value" structure
  run_dbt "$dir" "pg$index-existing-view" run --full-refresh
  check_eq 'selected view replaced' 0 "$LAST_STATUS"
  check_eq 'external reader retained' 100 "$(query 'select id from qa_external_reader')"

  if [ "$BASELINE" = false ]; then
    query "create table qa_budget(id int); insert into qa_budget values (23);
           create view qa_budget_view as select id from qa_budget;
           create view qa_unselected as select id from qa_budget;"
    before="$(snapshot qa_budget)"
    view_id="$(query "select 'qa_budget_view'::regclass::oid")"
    pin="$(query "select jsonb_build_object('databaseName',current_database(),'schemaName','public','tableName','qa_budget',
       'objectId',c.oid::bigint,'dependentViews',jsonb_build_array('public.qa_budget_view'),
       'columnSignature',md5(jsonb_build_array(
         (select jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,a.attidentity,a.attgenerated,a.attcollation,d.adbin::text)
            order by a.attnum) from pg_attribute a left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
           where a.attrelid=c.oid and a.attnum>0 and not a.attisdropped),
         null)::text)) from pg_class c where c.oid='qa_budget'::regclass")"
    dir="$WORK/pg$index-reviewed-budget"
    project "$dir" table qa_budget "select 1 as id" structure
    printf "{{ config(materialized='dts_structure_recreate', dts_reviewed_table=fromjson('%s')) }}\n" "$pin" >> "$dir/models/main.sql"
    run_dbt "$dir" "pg$index-unselected-reader" run --full-refresh
    check_eq 'unselected reader blocks rebuild' 1 "$([ "$LAST_STATUS" != 0 ] && echo 1 || echo 0)"
    check_eq 'blocked rebuild preserves old rows and oid' "$before" "$(snapshot qa_budget)"
    check_eq 'unselected view remains readable' 23 "$(query 'select id from qa_unselected')"
    query "drop view qa_unselected"
    run_dbt "$dir" "pg$index-reviewed-budget" run --full-refresh
    check_eq 'reviewed rebuild succeeds' 0 "$LAST_STATUS"
    check_eq 'reviewed table rebuilt empty' 0 "$(query 'select count(*) from qa_budget')"
    check_eq 'selected view retains oid' "$view_id" "$(query "select 'qa_budget_view'::regclass::oid")"
    check_eq 'selected view reads new table' 0 "$(query 'select count(*) from qa_budget_view')"

    # Incompatible column rename/drop: approved view with no external readers is dropped via RESTRICT so its node can recreate it.
    pin2="$(query "select jsonb_build_object('databaseName',current_database(),'schemaName','public','tableName','qa_budget',
       'objectId',c.oid::bigint,'dependentViews',jsonb_build_array('public.qa_budget_view'),
       'columnSignature',md5(jsonb_build_array(
         (select jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,a.attidentity,a.attgenerated,a.attcollation,d.adbin::text)
            order by a.attnum) from pg_attribute a left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
           where a.attrelid=c.oid and a.attnum>0 and not a.attisdropped),
         null)::text)) from pg_class c where c.oid='qa_budget'::regclass")"
    dir="$WORK/pg$index-reviewed-budget-rename"
    project "$dir" table qa_budget "select 1 as new_id" structure
    printf "{{ config(materialized='dts_structure_recreate', dts_reviewed_table=fromjson('%s')) }}\n" "$pin2" >> "$dir/models/main.sql"
    run_dbt "$dir" "pg$index-reviewed-budget-rename" run --full-refresh
    check_eq 'incompatible column change rebuild succeeds' 0 "$LAST_STATUS"
    check_eq 'new column present after rebuild' "new_id" "$(query "select attname from pg_attribute where attrelid='qa_budget'::regclass and attnum>0 and not attisdropped")"
    check_eq 'stale dependent view dropped cleanly for recreation' "f" "$(query "select to_regclass('public.qa_budget_view') is not null")"
  fi

  # The relation appears after candidate SQL compilation: CREATE must still refuse atomically.
  dir="$WORK/pg$index-race"
  project "$dir" table qa_race "select 100 as id, 'replacement'::text as value" structure
  actual="$(query "select to_regclass('public.qa_race') is null")"
  check_eq 'race target initially absent' t "$actual"
  run_dbt "$dir" "pg$index-race-compile" compile
  check_eq 'race candidate compiled before external CREATE' 0 "$LAST_STATUS"
  query "create table qa_race(id integer,value text); insert into qa_race values(9,'external-owner');"
  before="$(snapshot qa_race)"
  run_dbt "$dir" "pg$index-race" run --full-refresh
  check_refused 'concurrent external CREATE'
  actual="$(snapshot qa_race)"
  check_eq 'external CREATE oid/count/content' "$before" "$actual"

  # Missing relations are created; a constant dimension must still create zero stored rows.
  dir="$WORK/pg$index-new-table"
  project "$dir" table qa_new_table "select * from (values(1,'new-A'::text),(2,'new-B'::text)) as v(id,value)" structure
  run_dbt "$dir" "pg$index-new-table" run --full-refresh
  check_eq 'missing table created' 0 "$LAST_STATUS"
  actual="$(query 'select count(*) from qa_new_table')"
  check_eq 'missing constant table has zero stored rows' 0 "$actual"
  dir="$WORK/pg$index-new-view"
  project "$dir" view qa_new_view "select id,value from {{ source('qa','qa_source_data') }}" structure
  run_dbt "$dir" "pg$index-new-view" run --full-refresh
  check_eq 'missing view created' 0 "$LAST_STATUS"
  actual="$(query "select relkind from pg_class where oid='public.qa_new_view'::regclass")"
  check_eq 'missing relation is a view' v "$actual"
  check_eq 'new view reads live source rows' 2 "$(query 'select count(*) from qa_new_view')"

  # A technical STG becomes ephemeral in a structure project and never replaces a stored STG view.
  query "create view qa_shared_stg as select * from qa_source_data where id=1;"
  before="$(view_snapshot qa_shared_stg)"
  dir="$WORK/pg$index-stg"
  project "$dir" table qa_stg_main "select id,value from {{ ref('technical_stg') }}" structure
  cat > "$dir/models/technical_stg.sql" <<'SQL'
{{ config(materialized='view', alias='qa_shared_stg') }}
select id,value from {{ source('qa','qa_source_data') }} where id=2
SQL
  if [ "$BASELINE" = false ]; then printf "{{ config(materialized='ephemeral') }}\n" >> "$dir/models/technical_stg.sql"; fi
  run_dbt "$dir" "pg$index-stg" run --full-refresh
  check_eq 'structure with technical STG created' 0 "$LAST_STATUS"
  actual="$(view_snapshot qa_shared_stg)"
  check_eq 'persistent STG oid/count/content/definition' "$before" "$actual"
  actual="$(query 'select count(*) from qa_stg_main')"
  check_eq 'structure consuming ephemeral STG has zero stored rows' 0 "$actual"

  if [ "$BASELINE" = false ]; then
    query "create sequence qa_view_reads;
           create view qa_legacy_view as select id,0::bigint as evaluation
             from (select id from qa_source_data where false limit 0) as old_source;
           grant select on qa_legacy_view to public;"
    before="$(query "select oid::text||'|'||relacl::text from pg_class where oid='qa_legacy_view'::regclass")"
    check_eq 'legacy view starts empty' 0 "$(query 'select count(*) from qa_legacy_view')"
    dir="$WORK/pg$index-repair-view"
    project "$dir" view qa_legacy_view "select id,evaluation from {{ ref('technical_stg') }}" structure
    cat > "$dir/models/technical_stg.sql" <<'SQL'
{{ config(materialized='ephemeral') }}
select id,nextval('qa_view_reads') as evaluation from {{ source('qa','qa_source_data') }}
SQL
    run_dbt "$dir" "pg$index-repair-view" run --full-refresh
    check_eq 'legacy view repaired' 0 "$LAST_STATUS"
    check_eq 'creating the view never runs source expressions' f "$(query 'select is_called from qa_view_reads')"
    check_eq 'repaired view retains oid and grants' "$before" "$(query "select oid::text||'|'||relacl::text from pg_class where oid='qa_legacy_view'::regclass")"
    check_eq 'repaired view reads the live ephemeral source' 2 "$(query 'select count(evaluation) from qa_legacy_view')"
  fi

  # Ordinary data projects carry common macros but receive no structure override.
  for kind in table view incremental; do
    dir="$WORK/pg$index-data-$kind"
    project "$dir" "$kind" "qa_data_$kind" "select * from (values(1,'data-A'::text),(2,'data-B'::text)) as v(id,value)" data
    run_dbt "$dir" "pg$index-data-$kind" run
    check_eq "ordinary $kind data build succeeds" 0 "$LAST_STATUS"
    actual="$(query "select count(*) from qa_data_$kind")"
    check_eq "ordinary $kind data build fills rows" 2 "$actual"
    if [ "$kind" = incremental ]; then
      query "insert into qa_data_incremental values(99,'keep-incremental');"
      run_dbt "$dir" "pg$index-data-incremental-again" run
      check_eq 'ordinary incremental rerun succeeds' 0 "$LAST_STATUS"
      actual="$(query "select count(*) from qa_data_incremental where id=99 and value='keep-incremental'")"
      check_eq 'ordinary incremental preserves unrelated existing data' 1 "$actual"
    fi
  done

  if [ "$BASELINE" = false ]; then
    # Existing verified targets accept lossless values without changing their schema.
    query "create table qa_run_types(id int primary key,label varchar(3),note text,amount numeric);
           insert into qa_run_types values(1,'old','before',1.2);
           create table qa_run_amount(id bigint primary key, code integer, external_id bigint,
              amount numeric(5,2), coarse numeric(3,-2), fraction numeric(2,4));
           insert into qa_run_amount values(1,0,0,2.00,0,0);
           create sequence qa_run_amount_pre_hook;
           create table qa_run_amount_input(id integer, code smallint, external_id integer,
              amount numeric(7,3), coarse numeric, fraction numeric(5,5));
           insert into qa_run_amount_input values(1,32767,2147483647,-999.990,-99900,0.00990);"
    dir="$WORK/pg$index-run-types"
    project "$dir" dts_data_run qa_run_types "select 1 as id,'中ab'::text as label,'源'::varchar(1) as note,3.2::numeric(4,1) as amount" data
    cp "$TEST_ROOT/services/dts-dbt/macros/dts_platform/dts_data_run.sql" "$dir/macros/"
    printf "{{ config(dts_operation_mode='INCREMENTAL', dts_max_target_rows=10) }}\n" >> "$dir/models/main.sql"
    run_dbt "$dir" "pg$index-lossless-data-types" run
    check_eq 'lossless target types commit' 0 "$LAST_STATUS"
    check_eq 'text, widened varchar and numeric preserve values' '中ab|源|3.2' "$(query "select label||'|'||note||'|'||amount from qa_run_types")"
    before="$(snapshot qa_run_types)"
    # PostgreSQL would otherwise accept this assignment by discarding the trailing space.
    dir="$WORK/pg$index-run-overlength"
    project "$dir" dts_data_run qa_run_types "select 1 as id,'中ab '::text as label,'changed'::text as note,9.2::numeric as amount" data
    cp "$TEST_ROOT/services/dts-dbt/macros/dts_platform/dts_data_run.sql" "$dir/macros/"
    printf "{{ config(dts_operation_mode='INCREMENTAL', dts_max_target_rows=10) }}\n" >> "$dir/models/main.sql"
    run_dbt "$dir" "pg$index-overlength-data" run
    check_eq 'overlength rejected before writes' 1 "$LAST_STATUS"
    check_eq 'overlength reports type error' MODEL_STRUCTURE_TYPES_CHANGED "$(grep -m1 -o MODEL_STRUCTURE_TYPES_CHANGED "$LAST_LOG")"
    check_eq 'overlength preserves target rows' "$before" "$(snapshot qa_run_types)"

    dir="$WORK/pg$index-run-numeric"
    project "$dir" dts_data_run qa_run_amount \
      "select id,code,external_id,amount,coarse,fraction from {{ source('qa', 'qa_run_amount_input') }}" data
    cp "$TEST_ROOT/services/dts-dbt/macros/dts_platform/dts_data_run.sql" "$dir/macros/"
    printf '      - name: qa_run_amount_input\n' >> "$dir/models/sources.yml"
    cat >> "$dir/models/main.sql" <<'SQL'
{{ config(dts_operation_mode='INCREMENTAL', dts_max_target_rows=10,
          pre_hook="select nextval('qa_run_amount_pre_hook')") }}
SQL
    cat > "$dir/models/contract.yml" <<'YAML'
version: 2
models:
  - name: main
    config:
      contract:
        enforced: true
    columns:
      - {name: id, data_type: bigint}
      - {name: code, data_type: smallint}
      - {name: external_id, data_type: integer}
      - {name: amount, data_type: 'numeric(5,2)'}
      - {name: coarse, data_type: 'numeric(3,-2)'}
      - {name: fraction, data_type: 'numeric(2,4)'}
YAML
    before_oid="$(query "select 'qa_run_amount'::regclass::oid")"
    run_dbt "$dir" "pg$index-lossless-contract-types" run
    check_eq 'lossless integer and decimal writes under enforced contract succeed' 0 "$LAST_STATUS"
    check_eq 'widened integers and bounded decimals preserve values' '1|32767|2147483647|-999.99|-99900|0.0099' \
      "$(query "select id||'|'||code||'|'||external_id||'|'||amount||'|'||coarse||'|'||fraction from qa_run_amount")"
    check_eq 'compatible data run preserves physical table' "$before_oid" "$(query "select 'qa_run_amount'::regclass::oid")"
    before="$(snapshot qa_run_amount)"
    before_hook="$(query 'select last_value::text||is_called::text from qa_run_amount_pre_hook')"
    for sample in rounding:amount=1.239 overflow:amount=1000.000 coarse:coarse=-99901 infinity:coarse="'Infinity'" fraction:fraction=0.01000; do
      assignment="${sample#*:}"
      query "update qa_run_amount_input set amount=-999.990, coarse=-99900, fraction=0.00990"
      query "update qa_run_amount_input set $assignment"
      run_dbt "$dir" "pg$index-decimal-${sample%%:*}" run
      check_eq "unsafe $assignment rejected" 1 "$LAST_STATUS"
      check_eq "unsafe $assignment reports type error" MODEL_STRUCTURE_TYPES_CHANGED "$(grep -m1 -o MODEL_STRUCTURE_TYPES_CHANGED "$LAST_LOG" || true)"
      check_eq "unsafe $assignment leaves target rows and hooks untouched" "$before|$before_hook" \
        "$(snapshot qa_run_amount)|$(query 'select last_value::text||is_called::text from qa_run_amount_pre_hook')"
    done

    # Native contract errors still prevent writes after the integer-widening projection.
    query "update qa_run_amount_input set fraction=0.00990"
    sed -i 's/name: external_id, data_type: integer/name: external_id, data_type: text/' "$dir/models/contract.yml"
    run_dbt "$dir" "pg$index-contract-mismatch" run
    check_eq 'unrelated type mismatch still fails the enforced dbt contract' 1 "$LAST_STATUS"
    check_eq 'dbt contract failure is retained' 'enforced contract that failed' "$(grep -m1 -o 'enforced contract that failed' "$LAST_LOG" || true)"
    check_eq 'dbt contract failure leaves target rows and hooks untouched' "$before|$before_hook" \
      "$(snapshot qa_run_amount)|$(query 'select last_value::text||is_called::text from qa_run_amount_pre_hook')"
  fi

  # ODS still delegates to the verified schema-only materialization, including identity/default/PK.
  query "create table qa_owned_ods(ods_id bigint generated by default as identity primary key,patent_no text not null,loaded_at timestamp not null default now()); insert into qa_owned_ods(patent_no) values('KEEP-ODS');"
  before="$(snapshot qa_owned_ods)"
  ods_columns="$(query "select string_agg(a.attname||'/'||format_type(a.atttypid,a.atttypmod)||'/'||a.attnotnull||'/'||a.attidentity::text||'/'||coalesce(pg_get_expr(d.adbin,d.adrelid),''),'|' order by a.attnum) from pg_attribute a left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum where a.attrelid='public.qa_owned_ods'::regclass and a.attnum>0 and not a.attisdropped")"
  ods_keys="$(query "select pg_get_constraintdef(oid) from pg_constraint where conrelid='public.qa_owned_ods'::regclass and contype='p'")"
  ods_contract="$ods_columns|$ods_keys"
  dir="$WORK/pg$index-ods"
  project "$dir" dts_schema_only qa_owned_ods "select null::bigint as ods_id,null::text as patent_no,null::timestamp as loaded_at where false" data
  cat > "$dir/models/main.sql" <<'SQL'
{{ config(materialized='dts_schema_only', alias='qa_owned_ods', dts_ods_landing=true, dts_reuse_existing=true,
dts_columns=[{'name':'ods_id','data_type':'bigint','nullable':false,'identity':true},
{'name':'patent_no','data_type':'text','nullable':false},
{'name':'loaded_at','data_type':'timestamp','nullable':false,'default':'CURRENT_TIMESTAMP'}], dts_primary_keys=['ods_id']) }}
select null::bigint as ods_id,null::text as patent_no,null::timestamp as loaded_at where false
SQL
  if [ "$BASELINE" = false ]; then printf "{{ config(materialized='dts_structure_table', dts_build_purpose='STRUCTURE_BUILD') }}\n" >> "$dir/models/main.sql"; fi
  run_dbt "$dir" "pg$index-ods" run --full-refresh
  check_eq 'ODS verified reuse succeeds' 0 "$LAST_STATUS"
  actual="$(snapshot qa_owned_ods)"
  check_eq 'ODS oid/count/content preserved' "$before" "$actual"
  ods_columns="$(query "select string_agg(a.attname||'/'||format_type(a.atttypid,a.atttypmod)||'/'||a.attnotnull||'/'||a.attidentity::text||'/'||coalesce(pg_get_expr(d.adbin,d.adrelid),''),'|' order by a.attnum) from pg_attribute a left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum where a.attrelid='public.qa_owned_ods'::regclass and a.attnum>0 and not a.attisdropped")"
  ods_keys="$(query "select pg_get_constraintdef(oid) from pg_constraint where conrelid='public.qa_owned_ods'::regclass and contype='p'")"
  after_contract="$ods_columns|$ods_keys"
  check_eq 'ODS identity/default/primary-key contract preserved' "$ods_contract" "$after_contract"
  actual="$(query "insert into qa_owned_ods(patent_no) values('AFTER-VERIFY') returning ods_id||'|'||(loaded_at is not null)::text")"
  check_eq 'ODS identity and timestamp default still work' '2|true' "$actual"

  # Unsupported structure hooks must fail before any business side effect.
  dir="$WORK/pg$index-hooks"
  project "$dir" table qa_hooks "select 1 as id,'hook-target'::text as value" structure
  printf "{{ config(pre_hook='create table qa_hook_marker(id integer)') }}\n" >> "$dir/models/main.sql"
  run_dbt "$dir" "pg$index-hooks" run --full-refresh
  supported=false
  grep -q 'MODEL_STRUCTURE_CONFIG_UNSUPPORTED' "$LAST_LOG" && supported=true || true
  check_eq 'unsupported structure configuration is explicit' true "$supported"
  actual="$(query "select to_regclass('public.qa_hook_marker') is null")"
  check_eq 'unsupported hook has no side effect' t "$actual"

  docker rm -fv "$PG" >/dev/null
  PG=""
done
printf 'structure-create checks=%s failures=%s baseline=%s artifacts=%s\n' "$checks" "$failures" "$BASELINE" "$WORK"
[ "$failures" -eq 0 ]
