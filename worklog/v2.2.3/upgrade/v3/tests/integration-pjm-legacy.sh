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
echo 'PASS 6 pjm-legacy check cases on a disposable PG with the copied v4 PJM tables.'
