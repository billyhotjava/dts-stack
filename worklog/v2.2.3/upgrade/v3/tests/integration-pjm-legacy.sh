#!/usr/bin/env bash
# Explicit integration test of lib/pjm-legacy.sh check on a disposable PG. The PJM objects are copied
# read-only (pg_dump) from DTS_PJM_SOURCE_PG, a PG that holds tables built by the v4 PJM models, such as
# the upgraded 84.99 copy. No ports, host data or deployment mounts; the source is never written.
set -euo pipefail
[[ ${DTS_RUN_PG_TEST:-} == 1 ]] || { echo 'Set DTS_RUN_PG_TEST=1 to run the isolated PostgreSQL test.'; exit 2; }
SRC=${DTS_PJM_SOURCE_PG:?set DTS_PJM_SOURCE_PG to the PG container holding the v4 PJM tables}
SRC_DB=${DTS_PJM_SOURCE_DB:-biadmin}
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d)
PG="dts-f2-pjm-test-$$"
cleanup() { docker rm -fv "$PG" >/dev/null 2>&1 || true; rm -rf -- "$T"; }
trap cleanup EXIT
docker image inspect postgres:17.6 >/dev/null
docker run -d --name "$PG" --network none --memory 512m --security-opt seccomp=unconfined --ulimit nproc=65535:65535 --tmpfs /var/lib/postgresql/data \
 -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_USER=postgres -e TZ=Asia/Shanghai postgres:17.6 >/dev/null
ready=no
for ((n=0; n<30; n++)); do
 if docker exec "$PG" pg_isready -U postgres >/dev/null 2>&1; then ready=yes; break; fi
 sleep 1
done
[[ $ready == yes ]] || { docker logs "$PG"; exit 1; }
for db in biadmin dts_analytics dts_platform; do docker exec "$PG" createdb -U postgres "$db"; done
sql() { docker exec -i "$PG" psql -X -q -At -v ON_ERROR_STOP=1 -U postgres -d "$1"; }

docker exec "$SRC" sh -c 'exec psql -X -At -U "$POSTGRES_USER" -d "$1" -c "SELECT pg_get_functiondef('\''public.dts_try_to_date(text)'\''::regprocedure)"' sh "$SRC_DB" > "$T/functions.sql"
printf ';\n' >> "$T/functions.sql"
sql biadmin < "$T/functions.sql"
docker exec "$SRC" sh -c 'exec pg_dump -U "$POSTGRES_USER" -Fc -t "public.ods_*_v2" -t "public.stg_pm__*" -t "public.dim_*" -t "public.biz_*_v2" "$1"' sh "$SRC_DB" > "$T/pjm.dump"
docker exec -i "$PG" pg_restore -U postgres -d biadmin --no-owner --no-privileges < "$T/pjm.dump"
sql dts_analytics <<< 'CREATE TABLE analytics_screen(id int, components_json text);'

run_check() { # NAME [ARGS…]; sets RC
 RC=0; bash "$HERE/lib/pjm-legacy.sh" check "$PG" "$T/$1" "${@:2}" > "$T/$1.log" 2>&1 || RC=$?
}
verdict() { awk -F '\t' -v m="$2" '$1 == m { print $8 }' "$T/$1/pjm-model-reconcile.tsv"; }
fail() { echo "FAIL $1"; cat "$T/$2.log"; exit 1; }

run_check base
[[ $RC == 0 ]] || fail 'v4 tables do not reconcile with the package' base
grep -q 'PASS same=[1-9][0-9]* diff=0 error=0 missing=[0-9]* references=0 ' "$T/base.log" || fail 'unexpected baseline summary' base
BASE_MISSING=$(grep -o 'missing_sha256=[0-9a-f]*' "$T/base.log")
echo "PASS real PG: $(grep -o 'same=[0-9]* diff=0 error=0 missing=[0-9]*' "$T/base.log") on the copied v4 tables"

# A changed value in an ADS table stops the check and names the column.
COL=$(sql biadmin <<< "SELECT column_name FROM information_schema.columns WHERE table_name = 'biz_ads_quality_kpi_v2' AND data_type IN ('integer','bigint','numeric') ORDER BY ordinal_position LIMIT 1")
sql biadmin <<< "UPDATE biz_ads_quality_kpi_v2 SET \"$COL\" = \"$COL\" + 1 WHERE ctid = (SELECT ctid FROM biz_ads_quality_kpi_v2 WHERE \"$COL\" IS NOT NULL LIMIT 1)"
run_check tampered
[[ $RC == 1 && $(verdict tampered biz_ads_quality_kpi_v2) == DIFF ]] || fail 'a changed ADS value passed' tampered
awk -F '\t' -v c="$COL" '$1 == "biz_ads_quality_kpi_v2" && index("," $7 ",", "," c ",")' "$T/tampered/pjm-model-reconcile.tsv" | grep -q . || fail "column $COL not named" tampered
sql biadmin <<< "UPDATE biz_ads_quality_kpi_v2 SET \"$COL\" = \"$COL\" - 1 WHERE ctid = (SELECT ctid FROM biz_ads_quality_kpi_v2 WHERE \"$COL\" IS NOT NULL LIMIT 1)"
echo "PASS real PG: a changed ADS value stops the check and names $COL"

# Stored references to row-derived ids stop the check, in analytics content and in other biadmin tables.
sql dts_analytics <<< "INSERT INTO analytics_screen VALUES (1, '{\"filter\":\"node_id = project_node:7\"}')"
run_check ref_screen
[[ $RC == 1 ]] && grep -q $'dts_analytics\tanalytics_screen\t1' "$T/ref_screen/pjm-id-references.tsv" || fail 'a screen referencing a node id passed' ref_screen
sql dts_analytics <<< 'DELETE FROM analytics_screen'
sql biadmin <<< "CREATE TABLE public.screen_links(node_id text); INSERT INTO public.screen_links VALUES ('project_node:7')"
run_check ref_table
[[ $RC == 1 ]] && grep -q $'biadmin\tpublic.screen_links.node_id\t1' "$T/ref_table/pjm-id-references.tsv" || fail 'a table referencing a node id passed' ref_table
sql biadmin <<< 'DROP TABLE public.screen_links'
echo 'PASS real PG: stored references to row-derived ids stop the check'

# current_date is fixed to the day each dwd table was built. Rebuild every copied PJM table from the
# package SQL as of 2026-01-15 with one node lacking last_update_time (so its as_of_date follows the
# date), then: built on that day → PASS although today differs; claimed another day → DIFF.
mkdir -p "$T/m"
awk -v dir="$T/m" '
 /^-- @@model / { name = $3; meta = name "\t" $7; body = dir "/" name ".sql"; printf "" > body; print meta > (dir "/meta.tsv"); next }
 /^-- @@end$/ { close(body); body = ""; next }
 /^-- @@/ { next }
 body != "" { print > body }
' "$HERE/sql/pjm-model-reconcile.sql"
sql biadmin <<< "UPDATE ods_project_subject_domain_v2 SET last_update_time = '' WHERE id = (SELECT min(id) FROM ods_project_subject_domain_v2)"
{
 printf '\\set ON_ERROR_STOP on\nBEGIN;\n'
 for d in $(grep -o "asof_[a-z0-9_]*" "$HERE/sql/pjm-model-reconcile.sql" | sort -u); do printf "\\\\set %s '2026-01-15'\n" "$d"; done
 while IFS=$'\t' read -r NAME DEPS; do
  [[ $(sql biadmin <<< "SELECT relkind FROM pg_class WHERE oid = to_regclass('public.\"$NAME\"')") == r ]] || continue
  printf 'TRUNCATE public."%s";\nINSERT INTO public."%s" WITH ' "$NAME" "$NAME"
  if [[ $DEPS != - ]]; then for DEP in ${DEPS//,/ }; do printf '"__pjm_%s" AS (\n' "$DEP"; cat "$T/m/$DEP.sql"; printf '),\n'; done; fi
  printf '"__pjm_self" AS (\n'; cat "$T/m/$NAME.sql"; printf ')\nSELECT * FROM "__pjm_self";\n'
  [[ $NAME != biz_dwd_* ]] || printf "UPDATE public.\"%s\" SET etl_time = '2026-01-15 09:00';\n" "$NAME"
 done < "$T/m/meta.tsv"
 printf 'COMMIT;\n'
} > "$T/rebuild.sql"
sql biadmin < "$T/rebuild.sql"
run_check dated
[[ $RC == 0 ]] || fail 'tables built as of their etl_time day did not reconcile' dated
sql biadmin <<< "UPDATE biz_dwd_project_node_v2 SET etl_time = '2027-03-01 09:00'"
run_check redated
[[ $RC == 1 && $(verdict redated biz_dwd_project_node_v2) == DIFF ]] || fail 'a different build day was not noticed' redated
awk -F '\t' '$1 == "biz_dwd_project_node_v2" && index("," $7 ",", ",as_of_date,")' "$T/redated/pjm-model-reconcile.tsv" | grep -q . || fail 'as_of_date not named' redated
sql biadmin <<< "UPDATE biz_dwd_project_node_v2 SET etl_time = '2026-01-15 09:00'"
echo 'PASS real PG: current_date follows the etl_time day of each dwd table'

# A dwd table without etl_time (not built by the v4 models) makes it and its dependents ERROR.
sql biadmin <<< 'ALTER TABLE biz_dwd_material_delivery_v2 RENAME COLUMN etl_time TO built_at'
run_check foreign
[[ $RC == 1 && $(verdict foreign biz_dwd_material_delivery_v2) == ERROR && $(verdict foreign biz_dws_material_delivery_monthly_v2) == ERROR ]] || fail 'a table not built by v4 passed' foreign
sql biadmin <<< 'ALTER TABLE biz_dwd_material_delivery_v2 RENAME COLUMN built_at TO etl_time'
echo 'PASS real PG: a table not built by the v4 models is an ERROR for it and its dependents'

# A lost table changes the missing list, so a retire confirmed for the old list is refused (T15).
sql biadmin <<< 'DROP TABLE biz_ads_material_delivery_kpi_v2'
run_check lost
[[ $RC == 0 ]] && grep -q $'^biz_ads_material_delivery_kpi_v2\tads$' "$T/lost/pjm-missing-models.txt" || fail 'a lost table is not listed as missing' lost
[[ $(grep -o 'missing_sha256=[0-9a-f]*' "$T/lost.log") != "$BASE_MISSING" ]] || fail 'the missing list hash did not change' lost
echo 'PASS real PG: a lost table changes the confirmed missing list'

# ---- retire, status and restore (T15) on the same disposable copy, in rehearsal mode ----
L=$HERE/lib/pjm-legacy.sh
R=$T/rt
run() { # NAME COMMAND ARGS… ; sets RC
 RC=0; bash "$L" "$2" "$PG" "$R" "${@:3}" > "$T/$1.log" 2>&1 || RC=$?
}
rt_check() { RC=0; bash "$L" check "$PG" "$R" > "$T/rt-check.log" 2>&1 || RC=$?; }
rt_check
[[ $RC == 0 ]] || fail 'check before retire' rt-check
SHA=$(grep -o 'missing_sha256=[0-9a-f]*' "$T/rt-check.log" | cut -d = -f 2)
mart_md5() { sql biadmin <<< "SELECT md5(string_agg(md5(t::text), '' ORDER BY md5(t::text))) FROM biz_dws_progress_monthly_v2 t"; }
BEFORE=$(mart_md5)
run preview preview
[[ $RC == 0 ]] && grep -q 'OK retire=10 keep=0' "$T/preview.log" || fail 'preview of the 06patch ODS' preview
run formal retire --confirm-missing="$SHA" --yes
[[ $RC == 2 ]] && grep -q 'formal Compose deployment' "$T/formal.log" || fail 'retire outside Compose without --rehearsal was not refused' formal
run wrongsha retire --confirm-missing=0000000000000000000000000000000000000000000000000000000000000000 --yes --rehearsal
[[ $RC == 1 ]] && grep -q 'does not match the missing model list' "$T/wrongsha.log" || fail 'a wrong missing-list confirmation was accepted' wrongsha
echo 'PASS real PG: retire needs the formal PG or --rehearsal, and the exact missing-list hash'

sql dts_platform <<< "CREATE TABLE ingestion_execution(status text); INSERT INTO ingestion_execution VALUES ('running');
 CREATE TABLE modeling_materialization_dispatch(status text);"
run busy_ingestion retire --confirm-missing="$SHA" --yes --rehearsal
[[ $RC == 1 ]] && grep -q 'ingestion execution(s) are not finished' "$T/busy_ingestion.log" || fail 'retire ran during an ingestion' busy_ingestion
sql dts_platform <<< "UPDATE ingestion_execution SET status = 'success'; INSERT INTO modeling_materialization_dispatch VALUES ('QUEUED');"
run busy_build retire --confirm-missing="$SHA" --yes --rehearsal
[[ $RC == 1 ]] && grep -q 'build dispatch(es) are in progress' "$T/busy_build.log" || fail 'retire ran during a model build' busy_build
sql dts_platform <<< "UPDATE modeling_materialization_dispatch SET status = 'FAILED';"
echo 'PASS real PG: unfinished ingestion or model builds stop retire'

# A writer holding its lock past lock_timeout: retire gives up without dropping anything.
docker exec "$PG" psql -X -q -U postgres -d biadmin -c "BEGIN; INSERT INTO ods_material_info_v2(project_no) VALUES ('writer'); SELECT pg_sleep(15);" > /dev/null 2>&1 &
WRITER=$!
sleep 2
run locked retire --confirm-missing="$SHA" --yes --rehearsal
wait "$WRITER" || true
[[ $RC == 1 ]] && grep -q 'could not lock the PJM tables' "$T/locked.log" || fail 'retire did not stop on a concurrent writer' locked
[[ $(sql biadmin <<< "SELECT count(*) FROM pg_class WHERE relname LIKE 'ods\_%\_v2' AND relkind = 'r'") == 10 ]] || fail 'tables were dropped after an aborted retire' locked
grep -q $'\tRETIRE_ABORTED\t' "$R/pjm-legacy-journal.tsv" || fail 'abort not journaled' locked
echo 'PASS real PG: a concurrent writer makes retire give up; nothing dropped'

# Data changed after check: retire refuses until check is run again.
sql biadmin <<< "UPDATE ods_tech_state_v2 SET remark = coalesce(remark, '') || 'x' WHERE id = (SELECT min(id) FROM ods_tech_state_v2)"
run drifted retire --confirm-missing="$SHA" --yes --rehearsal
[[ $RC == 1 ]] && grep -q 'changed since check' "$T/drifted.log" || fail 'retire ignored a change after check' drifted
sql biadmin <<< "UPDATE ods_tech_state_v2 SET remark = nullif(left(remark, length(remark) - 1), '') WHERE id = (SELECT min(id) FROM ods_tech_state_v2)"
echo 'PASS real PG: a change after check stops retire'

run retired retire --confirm-missing="$SHA" --yes --rehearsal
[[ $RC == 0 ]] && grep -q 'pjm-legacy-retire: OK retired=' "$T/retired.log" || fail 'retire' retired
[[ $(sql biadmin <<< "SELECT count(*) FROM pg_class WHERE relname LIKE 'ods\_%\_v2' OR relname LIKE 'stg\_pm\_\_%'") == 0 ]] || fail 'ODS tables or old stg views remain' retired
[[ $(mart_md5) == "$BEFORE" ]] || fail 'a mart changed during retire' retired
[[ -s $R/pjm-legacy-retired.json && -s $R/private/pjm-legacy.dump ]] || fail 'no receipt or backup' retired
[[ $(sql postgres <<< "SELECT count(*) FROM pg_database WHERE datname LIKE 'pjm\_legacy\_verify\_%'") == 0 ]] || fail 'verification database left behind' retired
# The backup was restored and compared: 10 ODS business, 6 row-number, 6 id and 6 file fingerprints, two per mart.
MARTS=$(awk -F '\t' 'NR > 1 && $2 == "r" && $1 !~ /^ods_/' "$R/pjm-inventory.tsv" | wc -l)
[[ $(ls "$R/private/fingerprints" | wc -l) == $((28 + 2 * MARTS)) && $(wc -l < "$R/private/fingerprints/ods_project_subject_domain_v2.rows.tsv") == 50 ]] || fail 'fingerprints incomplete' retired
VERIFY=$(ls -d "$R"/private/retire-*/verify-fingerprints | tail -n 1)
[[ $(ls "$VERIFY" | wc -l) == $((28 + 2 * MARTS)) && -f ${VERIFY%/verify-fingerprints}/verify.diff && ! -s ${VERIFY%/verify-fingerprints}/verify.diff ]] || fail 'the backup was not compared after restoring it' retired
run again retire --confirm-missing="$SHA" --yes --rehearsal
[[ $RC == 0 ]] && grep -q 'already retired' "$T/again.log" || fail 'second retire' again
echo 'PASS real PG: retire dropped 10 ODS tables and 6 old views, marts unchanged, backup verified; rerun is a no-op'

# Receipt lost after the commit: status names it, retire only writes the receipt.
sed -i '$d' "$R/pjm-legacy-journal.tsv"; rm -f "$R/pjm-legacy-retired.json"
run status_nr status
grep -q 'RETIRED_NO_RECEIPT' "$T/status_nr.log" || fail 'status did not show the missing receipt' status_nr
run receipt retire --confirm-missing="$SHA" --yes --rehearsal
[[ $RC == 0 ]] && grep -q 'receipt recovered' "$T/receipt.log" && [[ -s $R/pjm-legacy-retired.json ]] || fail 'receipt not recovered' receipt
echo 'PASS real PG: a lost receipt is recovered without a second backup or drop'

# One ODS rebuilt as the package declares it: it cannot be put back; the others can.
awk -F '\t' '$1 == "ods_budget_v2" {
  col = "\"" $3 "\" " $4 ($7 == "t" ? " generated by default as identity" : "") ($8 == "CURRENT_TIMESTAMP" ? " default now()" : "") ($5 == "f" ? " not null" : "")
  ddl = ddl (ddl == "" ? "" : ", ") col; if ($6 == "k") key = key (key == "" ? "" : ", ") "\"" $3 "\"" }
  END { printf "CREATE TABLE public.ods_budget_v2 (%s, primary key (%s));\n", ddl, key }' "$HERE/sql/pjm-ods-expected.tsv" | sql biadmin
run status_rb status
grep -q 'ods_budget_v2 *REBUILT_EMPTY' "$T/status_rb.log" || fail 'a rebuilt ODS is not REBUILT_EMPTY' status_rb
run ods_all restore --ods --yes --rehearsal
[[ $RC == 1 ]] && grep -q 'ods_budget_v2 exists again' "$T/ods_all.log" || fail 'restore over a rebuilt ODS was not refused' ods_all
OTHERS=$(printf '%s\n' ods_material_info_v2 ods_progress_measure_v2 ods_project_subject_domain_v2 ods_quality_issue_v2 ods_quality_measure_v2 ods_risk_info_v2 ods_risk_measure_v2 ods_tech_state_measure_v2 ods_tech_state_v2 | paste -sd,)
run ods_some restore --ods --tables="$OTHERS" --yes --rehearsal
[[ $RC == 0 ]] || fail 'restore of the other ODS tables' ods_some
[[ $(sql biadmin <<< "SELECT count(*) FROM pg_class WHERE relname LIKE 'stg\_pm\_\_%' AND relkind = 'v'") == 6 ]] || fail 'old stg views not restored' ods_some
run status_rs status
grep -q 'ods_material_info_v2 *RESTORED' "$T/status_rs.log" && grep -q 'ods_budget_v2 *REBUILT_EMPTY' "$T/status_rs.log" || fail 'status after a partial restore' status_rs
echo 'PASS real PG: a rebuilt ODS is never overwritten; the others are restored with matching fingerprints and their views'

# A build from empty ODS: status shows the empty mart, restore --marts brings it back.
sql biadmin <<< 'TRUNCATE biz_dws_progress_monthly_v2'
run status_empty status
grep -q 'biz_dws_progress_monthly_v2 *EMPTY_AFTER_BUILD' "$T/status_empty.log" || fail 'empty mart not shown' status_empty
run marts restore --marts --tables=biz_dws_progress_monthly_v2 --yes --rehearsal
[[ $RC == 0 && $(mart_md5) == "$BEFORE" ]] || fail 'restore --marts' marts
echo 'PASS real PG: restore --marts puts an emptied mart back exactly'

run scratch restore --to-scratch --yes
[[ $RC == 0 && $(sql pjm_legacy_restore <<< 'SELECT count(*) > 0 FROM ods_project_subject_domain_v2') == t ]] || fail 'restore --to-scratch' scratch
run scratch_drop restore --drop-scratch --yes
[[ $RC == 0 && $(sql postgres <<< "SELECT count(*) FROM pg_database WHERE datname = 'pjm_legacy_restore'") == 0 ]] || fail 'restore --drop-scratch' scratch_drop
echo 'PASS real PG: the backup can be read in a separate scratch database and removed'

# ---- verify-import and verify-build (T16): emulate the platform and the ingestion on a second round ----
# State now: nine 06patch ODS tables restored, ods_budget_v2 already as declared (KEEP).
R=$T/rt2
rt_check
[[ $RC == 0 ]] || fail 'check before the second retire' rt-check
SHA=$(grep -o 'missing_sha256=[0-9a-f]*' "$T/rt-check.log" | cut -d = -f 2)
run retired2 retire --confirm-missing="$SHA" --yes --rehearsal
[[ $RC == 0 ]] && grep -q 'kept=ods_budget_v2' "$T/retired2.log" || fail 'second retire with one KEEP table' retired2
run vi_unbuilt verify-import
[[ $RC == 1 ]] && grep -q 'NOT_BUILT' "$T/vi_unbuilt.log" || fail 'verify-import before the ODS were built' vi_unbuilt
# "Build only the ODS models": the declared structure, ids starting far from the old ones.
for t in ods_material_info_v2 ods_progress_measure_v2 ods_project_subject_domain_v2 ods_quality_issue_v2 ods_quality_measure_v2 ods_risk_info_v2 ods_risk_measure_v2 ods_tech_state_measure_v2 ods_tech_state_v2; do
 awk -F '\t' -v t="$t" '$1 == t {
   col = "\"" $3 "\" " $4 ($7 == "t" ? " generated by default as identity (start with 1000)" : "") ($8 == "CURRENT_TIMESTAMP" ? " default now()" : "") ($5 == "f" ? " not null" : "")
   ddl = ddl (ddl == "" ? "" : ", ") col; if ($6 == "k") key = key (key == "" ? "" : ", ") "\"" $3 "\"" }
   END { printf "CREATE TABLE public.%s (%s, primary key (%s));\n", t, ddl, key }' "$HERE/sql/pjm-ods-expected.tsv"
done | sql biadmin
# "Import each original Excel once": the old business rows and file lineage, new import time and execution.
run scratch2 restore --to-scratch --yes
import_once() { # TABLE
 local cols; cols=$(awk -F '\t' -v t="$1" '$1 == t && ($6 == "b" || $3 ~ /^_dts_(source_sheet|row_number|file_hash|source_file|source_system|source_table)$/) { printf "%s\"%s\"", (n++ ? ", " : ""), $3 }' "$HERE/sql/pjm-ods-expected.tsv")
 if [[ $(sql pjm_legacy_restore <<< "SELECT count(*) FROM information_schema.columns WHERE table_name = '$1' AND column_name = '_dts_row_number'") == 1 ]]; then
  docker exec "$PG" psql -X -q -U postgres -d pjm_legacy_restore -c "COPY (SELECT $cols FROM public.\"$1\") TO STDOUT" \
   | docker exec -i "$PG" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d biadmin -c "COPY public.\"$1\" ($cols) FROM STDIN"
  sql biadmin <<< "UPDATE public.\"$1\" SET _dts_execution_id = 'exec-test', _dts_task_id = 'task-test' WHERE _dts_execution_id IS NULL"
 fi
}
for t in ods_material_info_v2 ods_progress_measure_v2 ods_project_subject_domain_v2 ods_quality_issue_v2 ods_quality_measure_v2 ods_tech_state_v2; do import_once "$t"; done
import_once ods_material_info_v2
run vi_dup verify-import
[[ $RC == 1 ]] && grep -q 'ods_material_info_v2 was imported more than once' "$T/vi_dup.log" || fail 'a double import was not noticed' vi_dup
sql biadmin <<< 'TRUNCATE public.ods_material_info_v2'
import_once ods_material_info_v2
run vi verify-import
[[ $RC == 0 ]] && grep -q 'pjm-import-check: PASS' "$T/vi.log" || fail 'verify-import after a clean import' vi
[[ $(wc -l < "$R/pjm-id-map/ods_project_subject_domain_v2.tsv") == 51 ]] && awk -F '\t' 'NR > 1 && $3 == $4 { bad = 1 } END { exit bad }' "$R/pjm-id-map/ods_project_subject_domain_v2.tsv" || fail 'old-to-new id map' vi
run scratch2_drop restore --drop-scratch --yes
echo 'PASS real PG: verify-import finds unbuilt ODS and double imports, passes a clean import and maps old to new ids'

# "Build the downstream models" today, the way dbt would: views for stg, tables recomputed from the new ODS.
TODAY=$(sql biadmin <<< 'SELECT current_date')
{
 printf '\\set ON_ERROR_STOP on\nBEGIN;\n'
 for d in $(grep -o "asof_[a-z0-9_]*" "$HERE/sql/pjm-model-reconcile.sql" | sort -u); do printf "\\\\set %s '%s'\n" "$d" "$TODAY"; done
 while IFS=$'\t' read -r NAME DEPS; do
  KIND=$(sql biadmin <<< "SELECT relkind FROM pg_class WHERE oid = to_regclass('public.\"$NAME\"')")
  if [[ $NAME == stg_* ]]; then printf 'CREATE OR REPLACE VIEW public."%s" AS ' "$NAME"
  elif [[ $KIND == r ]]; then printf 'TRUNCATE public."%s";\nINSERT INTO public."%s" ' "$NAME" "$NAME"
  else printf 'CREATE TABLE public."%s" AS ' "$NAME"; fi
  printf 'WITH '
  if [[ $DEPS != - ]]; then for DEP in ${DEPS//,/ }; do printf '"__pjm_%s" AS (\n' "$DEP"; cat "$T/m/$DEP.sql"; printf '),\n'; done; fi
  printf '"__pjm_self" AS (\n'; cat "$T/m/$NAME.sql"; printf ')\nSELECT * FROM "__pjm_self";\n'
 done < "$T/m/meta.tsv"
 printf 'COMMIT;\n'
} > "$T/build.sql"
sql biadmin < "$T/build.sql"
run vb verify-build
[[ $RC == 0 ]] && grep -q 'pjm-build-check: PASS' "$T/vb.log" || fail 'verify-build after a faithful rebuild' vb
awk -F '\t' '$1 == "biz_dwd_project_node_v2" && $5 == "SAME" && $6 == "SAME" && $7 == "SAME"' "$R/pjm-build-check.tsv" | grep -q . || fail 'project node not checked both ways' vb
awk -F '\t' '$7 == "NEW_MODEL"' "$R/pjm-build-check.tsv" | grep -q . || fail 'models the site never had are not reported' vb
echo "PASS real PG: verify-build passes a rebuild made today ($TODAY) whose business content equals the tables built on 2026-01-15"
sql biadmin <<< 'TRUNCATE biz_dws_quality_monthly_v2'
run vb_empty verify-build
[[ $RC == 1 ]] && awk -F '\t' '$1 == "biz_dws_quality_monthly_v2" && $7 == "EMPTY_AFTER_BUILD"' "$R/pjm-build-check.tsv" | grep -q . || fail 'an emptied mart passed verify-build' vb_empty
run vb_restore restore --marts --tables=biz_dws_quality_monthly_v2 --yes --rehearsal
sql biadmin <<< "UPDATE ods_quality_issue_v2 SET issue_name = issue_name || 'x' WHERE id = (SELECT min(id) FROM ods_quality_issue_v2)"
run vb_stale verify-build
[[ $RC == 1 ]] && awk -F '\t' '$1 == "biz_dwd_quality_issue_v2" && $7 == "DIFF_BUILD"' "$R/pjm-build-check.tsv" | grep -q . || fail 'a build not matching the ODS passed verify-build' vb_stale
echo 'PASS real PG: verify-build stops on an emptied mart and on tables not built from the current ODS'
echo 'PASS 20 pjm-legacy cases (check, retire, status, restore, verify-import, verify-build) on a disposable PG with the copied v4 PJM tables.'
