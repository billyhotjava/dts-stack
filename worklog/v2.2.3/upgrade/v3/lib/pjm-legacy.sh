#!/usr/bin/env bash
# Rebuilding the PJM marts of an upgraded 06patch site on the v2.2.3 PJM model package (sprint107 F2/T14-T16).
# check, preview and status only read. retire and restore change the warehouse database and need --yes.
set -euo pipefail
umask 077
export LC_ALL=C
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
MODELS_SQL=$HERE/sql/pjm-model-reconcile.sql
ODS_TSV=$HERE/sql/pjm-ods-expected.tsv
usage() {
 cat <<'HELP'
Usage:
  bash lib/pjm-legacy.sh check   PG_CONTAINER [DATABASE] NEW_EVIDENCE_DIR [--timeout=60s]
  bash lib/pjm-legacy.sh preview PG_CONTAINER [DATABASE] EVIDENCE_DIR
  bash lib/pjm-legacy.sh retire  PG_CONTAINER [DATABASE] EVIDENCE_DIR --confirm-missing=SHA256 --yes [--rehearsal]
  bash lib/pjm-legacy.sh status  PG_CONTAINER [DATABASE] EVIDENCE_DIR
  bash lib/pjm-legacy.sh verify-import PG_CONTAINER [DATABASE] EVIDENCE_DIR
  bash lib/pjm-legacy.sh verify-build  PG_CONTAINER [DATABASE] EVIDENCE_DIR
  bash lib/pjm-legacy.sh restore PG_CONTAINER [DATABASE] EVIDENCE_DIR --ods|--marts [--tables=a,b] --yes [--rehearsal]
  bash lib/pjm-legacy.sh restore PG_CONTAINER [DATABASE] EVIDENCE_DIR --to-scratch|--drop-scratch --yes

check (read-only) recomputes every PJM model of the v2.2.3 package from the site's current ODS tables,
with current_date fixed to the day each dwd table was built, and compares the result row by row with
the site's current table (etl_time excluded). It also freezes the inventory of the site's PJM objects,
lists the package models the site does not have, and looks for stored references to the row-derived
ids that a rebuild renumbers (project_node:, quality_issue:, risk_info:, tech_state:).

preview (read-only) classifies the 10 PJM ODS tables against the package declaration: RETIRE (old
structure), KEEP (already as declared), ABSENT, or STOP (different business columns, unexpected
dependents), and stops when anything in the check inventory changed since.

retire drops the RETIRE tables and the 06patch stg views on them, under a write freeze: Airflow
scheduler/triggerer stopped, no unfinished ingestion execution or model build dispatch, and one session
holding EXCLUSIVE locks on every PJM table from the inventory re-check through backup to the drop. The
backup (pg_dump of the ODS, the views and the PJM marts) is restored into a scratch database and must give
the same row fingerprints before anything is dropped. --confirm-missing must repeat check's missing_sha256.

status (read-only) shows each table's state from the journal and the database and what may come next.
verify-import (read-only, after the ODS models were built and each original Excel file imported once)
compares every ODS table with its retire fingerprints: business rows must be the same multiset (NEW_CONTENT
when the table was empty before), the file hash the same, and each (sheet, row number) must carry the
same business row; it maps old to new ids in pjm-id-map/. DUPLICATED, NOT_IMPORTED, FILE_CHANGED or DIFF stop.
verify-build (read-only, after the downstream build) checks every PJM model: recomputed from the new ODS
with current_date fixed to the day the old tables were built, its business columns must equal the old
table's; recomputed with the day the new table was built, all columns must equal the new table (which
also proves source_row_id, source_imported_at and the row-derived ids follow the new ODS). Old tables
lost or emptied stop; models the site never had are reported.
restore --marts puts the backed-up PJM marts back (any time, e.g. after a build from empty ODS);
--ods puts back retired ODS tables whose name is still free; --to-scratch restores the backup into the
separate database pjm_legacy_restore for reading, --drop-scratch removes it.

DATABASE defaults to biadmin. --timeout bounds each check statement (1s..600s, default 60s).
--rehearsal is for a disposable PG outside any Compose project: it skips the Airflow container check.
Exit 0 PASS/OK, 1 STOP, 2 cannot run.
HELP
}
[[ $# -ge 3 && ${1:-} != --help ]] || { usage; exit 2; }
MODE=$1; PG=$2; shift 2
DB=biadmin; TIMEOUT=60s; CONFIRM=''; YES=no; REHEARSAL=no; TABLES=''; WHAT=''; POS=()
for ARG in "$@"; do
 case "$ARG" in
 --timeout=*) TIMEOUT=${ARG#--timeout=};;
 --confirm-missing=*) CONFIRM=${ARG#--confirm-missing=};;
 --tables=*) TABLES=${ARG#--tables=};;
 --yes) YES=yes;;
 --rehearsal) REHEARSAL=yes;;
 --ods|--marts|--to-scratch|--drop-scratch)
  [[ -z $WHAT ]] || { echo 'STOP: choose one of --ods, --marts, --to-scratch, --drop-scratch' >&2; exit 2; }
  WHAT=${ARG#--};;
 --*) printf 'STOP: unknown argument: %s\n' "$ARG" >&2; exit 2;;
 *) POS+=("$ARG");;
 esac
done
case ${#POS[@]} in 1) DIR=${POS[0]};; 2) DB=${POS[0]}; DIR=${POS[1]};; *) usage; exit 2;; esac
case $MODE in
check|preview|status|verify-import|verify-build)
 [[ $YES == no && $REHEARSAL == no && -z $CONFIRM$TABLES$WHAT ]] || { printf 'STOP: %s only reads; it takes no --yes, --rehearsal, --confirm-missing, --tables or restore choice\n' "$MODE" >&2; exit 2; };;
retire)
 [[ -z $TABLES$WHAT ]] || { echo 'STOP: retire takes no --tables or restore choice' >&2; exit 2; }
 [[ $YES == yes && $CONFIRM =~ ^[0-9a-f]{64}$ ]] || { echo 'STOP: retire requires --confirm-missing=<missing_sha256 printed by check> and --yes' >&2; exit 2; };;
restore)
 [[ -n $WHAT && $YES == yes && -z $CONFIRM ]] || { echo 'STOP: restore requires one of --ods, --marts, --to-scratch, --drop-scratch, and --yes' >&2; exit 2; }
 [[ -z $TABLES || $WHAT == ods || $WHAT == marts ]] || { echo 'STOP: --tables is for --ods or --marts' >&2; exit 2; }
 [[ -z $TABLES || $TABLES =~ ^[a-z_][a-z0-9_]*(,[a-z_][a-z0-9_]*)*$ ]] || { echo 'STOP: --tables is a comma list of table names' >&2; exit 2; }
 [[ $REHEARSAL == no || $WHAT == ods || $WHAT == marts ]] || { echo 'STOP: --rehearsal is for --ods or --marts' >&2; exit 2; };;
*) echo 'STOP: use check, preview, retire, status, restore, verify-import or verify-build' >&2; exit 2;;
esac
[[ $PG =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo 'STOP: invalid PG container name' >&2; exit 2; }
[[ $DB =~ ^[a-z_][a-z0-9_]{0,62}$ ]] || { echo 'STOP: invalid database name' >&2; exit 2; }
[[ $TIMEOUT =~ ^([1-9][0-9]{0,5})(ms|s)$ ]] || { echo 'STOP: --timeout must look like 60s or 500ms' >&2; exit 2; }
LIMIT=600; [[ ${BASH_REMATCH[2]} == s ]] || LIMIT=600000
(( ${BASH_REMATCH[1]} <= LIMIT )) || { echo 'STOP: --timeout is at most 600s' >&2; exit 2; }
[[ $DIR == /* && $DIR != / && $DIR != *$'\n'* && $DIR != *$'\t'* && ! -L $DIR ]] || { echo 'STOP: evidence must be an absolute directory' >&2; exit 2; }
if [[ $MODE == check ]]; then
 [[ ! -e $DIR ]] || { echo 'STOP: check writes a new evidence directory' >&2; exit 2; }
else
 [[ -d $DIR && -f $DIR/pjm-model-check.txt && -f $DIR/run.meta ]] || { echo 'STOP: evidence must be the directory written by check' >&2; exit 2; }
 grep -qx "database=$DB" "$DIR/run.meta" || { printf 'STOP: the check in %s was for another database\n' "$DIR" >&2; exit 2; }
fi
for TOOL in docker install readlink sha256sum awk sort df date; do command -v "$TOOL" >/dev/null || { printf 'STOP: missing %s\n' "$TOOL" >&2; exit 2; }; done
[[ $(readlink -m -- "$DIR") == "$DIR" ]] || { echo 'STOP: evidence must have canonical parents without symlinks' >&2; exit 2; }
HEADER=$(head -n 1 "$MODELS_SQL" 2>/dev/null || true)
[[ $HEADER =~ ^--\ generated-from:\ ([^ ]+)\ sha256=([0-9a-f]{64})\ models=([0-9]+)\ ods=10$ ]] || { echo 'STOP: sql/pjm-model-reconcile.sql is missing or not generated by tools/gen-pjm-reconcile.py' >&2; exit 2; }
PACKAGE=${BASH_REMATCH[1]}; PACKAGE_SHA=${BASH_REMATCH[2]}; MODEL_COUNT=${BASH_REMATCH[3]}
[[ $(grep -c '^-- @@model ' "$MODELS_SQL") == "$MODEL_COUNT" && $(grep -c '^-- @@end$' "$MODELS_SQL") == "$MODEL_COUNT" ]] || { echo 'STOP: sql/pjm-model-reconcile.sql is truncated' >&2; exit 2; }
[[ $(head -n 1 "$ODS_TSV" 2>/dev/null) == "# ${HEADER#-- }" ]] || { echo 'STOP: sql/pjm-ods-expected.tsv is missing or from another package' >&2; exit 2; }
[[ $(docker inspect "$PG" --format '{{.State.Running}}' 2>/dev/null) == true ]] || { echo 'STOP: PG is not running' >&2; exit 2; }
if [[ $MODE != check ]]; then
 CHECK_LINE=$(cat "$DIR/pjm-model-check.txt")
 [[ $CHECK_LINE =~ ^pjm-model-check:\ (PASS|STOP)\ .*\ missing_sha256=([0-9a-f]{64})\ inventory_sha256=([0-9a-f]{64})\ package_sha256=([0-9a-f]{64})$ ]] || { echo 'STOP: pjm-model-check.txt is not a check summary' >&2; exit 2; }
 CHECK_VERDICT=${BASH_REMATCH[1]}; MISSING_SHA=${BASH_REMATCH[2]}; INVENTORY_SHA=${BASH_REMATCH[3]}
 [[ ${BASH_REMATCH[4]} == "$PACKAGE_SHA" ]] || { echo 'STOP: the check was made with SQL from another PJM package; run check again with this tool' >&2; exit 2; }
 [[ $(sha256sum "$DIR/pjm-inventory.tsv" | cut -d ' ' -f 1) == "$INVENTORY_SHA" && $(sha256sum "$DIR/pjm-missing-models.txt" | cut -d ' ' -f 1) == "$MISSING_SHA" ]] || { echo 'STOP: the check inventory or missing list was changed after check' >&2; exit 2; }
fi

install -d -m 700 "$DIR" "$DIR/private"
WORK=$DIR/private/models
install -d -m 700 "$WORK"
STAMP=$(date +%Y%m%d%H%M%S)
RUN=$DIR/private/$MODE-$STAMP-$$
install -d -m 700 "$RUN"
trap 'RC=$?; if ((RC == 2)); then printf "FAILED: %s could not run; evidence at %s\n" "$MODE" "$DIR" >&2; fi' EXIT
if [[ $MODE == check ]]; then
 printf 'mode=%s\ncontainer=%s\ndatabase=%s\npackage=%s\npackage_sha256=%s\ntimeout=%s\n' "$MODE" "$PG" "$DB" "$PACKAGE" "$PACKAGE_SHA" "$TIMEOUT" > "$DIR/run.meta"
 sha256sum "${BASH_SOURCE[0]}" "$MODELS_SQL" "$ODS_TSV" > "$DIR/script.sha256"
fi

# Split the generated file: one SQL body per model, and meta lines name, layer, timed, asof, dependencies, columns.
awk -v dir="$WORK" '
 /^-- @@model / { name = $3; meta = name "\t" $4 "\t" $5 "\t" $6 "\t" $7; body = dir "/" name ".sql"; printf "" > body; next }
 /^-- @@columns / { print meta "\t" $3 > (dir "/meta.tsv"); next }
 /^-- @@end$/ { close(body); body = ""; next }
 body != "" { print > body }
' "$MODELS_SQL"
[[ $(wc -l < "$WORK/meta.tsv") == "$MODEL_COUNT" ]] || { echo 'STOP: cannot parse sql/pjm-model-reconcile.sql' >&2; exit 2; }
if awk -F '\t' '$1 !~ /^[a-z_][a-z0-9_]*$/' "$WORK/meta.tsv" | grep -q .; then echo 'STOP: unsafe model name in the generated file' >&2; exit 2; fi
ODS=(ods_budget_v2 ods_material_info_v2 ods_progress_measure_v2 ods_project_subject_domain_v2 ods_quality_issue_v2
 ods_quality_measure_v2 ods_risk_info_v2 ods_risk_measure_v2 ods_tech_state_measure_v2 ods_tech_state_v2)
NAMES=$(cut -f1 "$WORK/meta.tsv"; printf '%s\n' "${ODS[@]}")
JOURNAL=$DIR/pjm-legacy-journal.tsv
SCRATCH=pjm_legacy_restore
DUMP=$DIR/private/pjm-legacy.dump

psql_db() { # DATABASE, SQL on stdin; rows as name|value…
 docker exec -i "$PG" sh -c 'exec psql -X -q -At -F "|" -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$1"' sh "$1"
}
sql_list() { awk 'BEGIN { ORS = "" } { printf "%s'\''%s'\''", (NR > 1 ? "," : ""), $0 }'; }
journal() { printf '%s\t%s\t%s\n' "$(date '+%Y-%m-%dT%H:%M:%S%z')" "$1" "${2:-}" >> "$JOURNAL"; }
ods_list() { printf '%s\n' "${ODS[@]}" | sql_list; }

# inventory_of LIST OUT: rows, columns and row fingerprint of each object in LIST (name<TAB>kind…).
inventory_of() {
 {
  printf "BEGIN READ ONLY;\nSET LOCAL statement_timeout = '%s';\n" "$TIMEOUT"
  while IFS=$'\t' read -r NAME KIND _; do
   printf "SELECT 'I', '%s', '%s', (SELECT md5(string_agg(attname || ' ' || format_type(atttypid, atttypmod), ',' ORDER BY attnum)) FROM pg_attribute WHERE attrelid = 'public.\"%s\"'::regclass AND attnum > 0 AND NOT attisdropped), s.n, s.f FROM (SELECT count(*) AS n, md5(coalesce(string_agg(h, '' ORDER BY h), '')) AS f FROM (SELECT md5(t::text) AS h FROM public.\"%s\" t) x) s;\n" "$NAME" "$KIND" "$NAME" "$NAME"
  done < "$1"
  printf 'ROLLBACK;\n'
 } > "$2.sql"
 psql_db "$DB" < "$2.sql" > "$2.out" 2> "$2.stderr" || return 1
 { printf 'name\tkind\trows\tcolumns_md5\tfingerprint_md5\n'; awk -F '|' -v OFS='\t' '$1 == "I" { print $2, $3, $5, $4, $6 }' "$2.out" | sort; } > "$2"
}

# drift: 0 when every object of the check inventory still has the same columns, rows and content.
drift() {
 tail -n +2 "$DIR/pjm-inventory.tsv" > "$RUN/inventory.list"
 inventory_of "$RUN/inventory.list" "$RUN/inventory.now" && cmp -s "$RUN/inventory.now" "$DIR/pjm-inventory.tsv"
}

# classify OUT: the 10 ODS tables against the package declaration (see usage).
classify() {
 local list; list=$(ods_list)
 psql_db "$DB" > "$RUN/classify.out" 2> "$RUN/classify.stderr" <<SQL || return 1
BEGIN READ ONLY;
SELECT 'C', c.relname, a.attnum, a.attname,
 replace(replace(replace(format_type(a.atttypid, a.atttypmod), 'character varying', 'varchar'), 'timestamp without time zone', 'timestamp'), 'timestamp with time zone', 'timestamptz'),
 CASE WHEN a.attnotnull THEN 'f' ELSE 't' END,
 CASE WHEN a.attidentity <> '' OR coalesce(pg_get_expr(d.adbin, d.adrelid), '') LIKE 'nextval(%' THEN 't' ELSE 'f' END,
 CASE WHEN coalesce(pg_get_expr(d.adbin, d.adrelid), '') ~* '(now\(|current_timestamp)' THEN 't' ELSE 'f' END
 FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
 LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
 WHERE n.nspname = 'public' AND c.relkind = 'r' AND c.relname IN ($list) ORDER BY 2, 3;
SELECT 'K', c.relname, a.attname FROM pg_index i JOIN pg_class c ON c.oid = i.indrelid JOIN pg_namespace n ON n.oid = c.relnamespace
 JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum = ANY(i.indkey)
 WHERE i.indisprimary AND n.nspname = 'public' AND c.relname IN ($list);
SELECT 'N', c.relname, (xpath('/row/n/text()', query_to_xml(format('SELECT count(*) AS n FROM public.%I', c.relname), false, true, '')))[1]::text
 FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relkind = 'r' AND c.relname IN ($list);
SELECT 'D', t.relname, v.relname FROM pg_depend d JOIN pg_rewrite r ON r.oid = d.objid JOIN pg_class v ON v.oid = r.ev_class
 JOIN pg_class t ON t.oid = d.refobjid JOIN pg_namespace n ON n.oid = t.relnamespace
 WHERE n.nspname = 'public' AND t.relname IN ($list) AND v.oid <> t.oid GROUP BY 2, 3;
SELECT 'X', c.relname, c.relkind FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 WHERE n.nspname = 'public' AND c.relkind <> 'r' AND c.relname IN ($list);
ROLLBACK;
SQL
 tr '|' '\t' < "$RUN/classify.out" > "$RUN/classify.tsv"
 awk -F '\t' -v OFS='\t' -v list="${ODS[*]}" '
  FNR == NR { if ($0 ~ /^#/) next
   t = $1; ne[t]++; et[t, $3] = $4; en[t, $3] = $5; ec[t, $3] = $6; ei[t, $3] = $7; ed[t, $3] = $8; eo[t, $2] = $3
   if ($6 == "k") ek[t] = ek[t] "," $3; next }
  $1 == "C" { t = $2; ac[t]++; an[t, ac[t]] = $4; at[t, $4] = $5; anl[t, $4] = $6; aid[t, $4] = $7; anow[t, $4] = $8; next }
  $1 == "K" { ak[$2] = ak[$2] "," $3; next }
  $1 == "N" { rows[$2] = $3; next }
  $1 == "D" { dep[$2] = dep[$2] (dep[$2] == "" ? "" : ",") $3; if ($3 != "stg_pm__" substr($2, 5)) bad[$2] = 1; next }
  $1 == "X" { other[$2] = $3; next }
  function sorted(s,   n, a, i, j, x, r) { n = split(substr(s, 2), a, ","); for (i = 2; i <= n; i++) { x = a[i]; for (j = i - 1; j >= 1 && a[j] > x; j--) a[j + 1] = a[j]; a[j + 1] = x }
   r = ""; for (i = 1; i <= n; i++) r = r "," a[i]; return r }
  END {
   print "table", "exists", "rows", "business_columns", "dts_columns", "dependents", "action"
   n = split(list, names, " ")
   for (i = 1; i <= n; i++) {
    t = names[i]
    if (!(t in ac)) { print t, (t in other ? "not-a-table" : "f"), "-", "-", "-", "-", (t in other ? "STOP" : "ABSENT"); continue }
    want = ""; for (j = 1; j <= ne[t]; j++) { c = eo[t, j]; if (ec[t, c] == "b") want = want "," c ":" et[t, c] }
    have = ""; nd = 0; cur = (ac[t] == ne[t])
    for (j = 1; j <= ac[t]; j++) {
     c = an[t, j]
     if (c ~ /^_dts_/) nd++
     else if (!((t, c) in ec) || ec[t, c] != "k") have = have "," c ":" at[t, c]
     if (!((t, c) in et) || et[t, c] != at[t, c] || en[t, c] != anl[t, c] || (ei[t, c] == "t" && aid[t, c] != "t") || (ed[t, c] == "CURRENT_TIMESTAMP" && anow[t, c] != "t")) cur = 0
    }
    if (sorted(ek[t]) != sorted(ak[t])) cur = 0
    bus = (want == have) ? "SAME" : "DIFF"
    dts = (nd == 0) ? "NONE" : (cur ? "CURRENT" : "LEGACY")
    action = (bus == "DIFF" || bad[t]) ? "STOP" : (dts == "CURRENT" ? "KEEP" : "RETIRE")
    print t, "t", rows[t], bus, dts, (dep[t] == "" ? "-" : dep[t]), action
   }
  }' "$ODS_TSV" "$RUN/classify.tsv" > "$1"
}

# freeze: STOP unless nothing can write to the PJM tables (see usage).
freeze() {
 local project; project=$(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project"}}' 2>/dev/null || true)
 if [[ $REHEARSAL == yes ]]; then
  [[ -z $project || $project == '<no value>' ]] || { echo 'STOP: --rehearsal is for a disposable PG outside any Compose project' >&2; return 2; }
 else
  [[ -n $project && $project != '<no value>' ]] || { echo 'STOP: select the PG container of the formal Compose deployment (or --rehearsal for a disposable PG)' >&2; return 2; }
  local airflow; airflow=$(docker ps --format '{{.Names}}' | grep -E '^dts-airflow-(scheduler|triggerer)$' || true)
  [[ -z $airflow ]] || { printf 'STOP: stop the Airflow scheduler and triggerer first (running: %s); scheduled ingestion and model builds must not write during this step\n' "$(tr '\n' ' ' <<< "$airflow")"; return 1; }
 fi
 psql_db dts_platform > "$RUN/freeze.out" 2> "$RUN/freeze.stderr" <<'SQL' || { echo "STOP: cannot read ingestion and build state from dts_platform; see $RUN/freeze.stderr"; return 1; }
BEGIN READ ONLY;
SELECT 'S', 'ingestion', CASE WHEN to_regclass('public.ingestion_execution') IS NULL THEN '-1' ELSE
 (xpath('/row/n/text()', query_to_xml($q$SELECT count(*) AS n FROM public.ingestion_execution WHERE coalesce(status, '') NOT IN ('success','failed','cancelled','deleted','rollback_reconciliation_required')$q$, false, true, '')))[1]::text END;
SELECT 'S', 'dispatch', CASE WHEN to_regclass('public.modeling_materialization_dispatch') IS NULL THEN '-1' ELSE
 (xpath('/row/n/text()', query_to_xml($q$SELECT count(*) AS n FROM public.modeling_materialization_dispatch WHERE status IN ('PENDING','CLAIMED','QUEUED','SUBMITTED')$q$, false, true, '')))[1]::text END;
ROLLBACK;
SQL
 local ingestion dispatch
 ingestion=$(awk -F '|' '$1 == "S" && $2 == "ingestion" { print $3 }' "$RUN/freeze.out")
 dispatch=$(awk -F '|' '$1 == "S" && $2 == "dispatch" { print $3 }' "$RUN/freeze.out")
 if [[ $REHEARSAL == no && ( $ingestion == -1 || $dispatch == -1 ) ]]; then echo 'STOP: dts_platform has no ingestion or build tables; is this the right PG?'; return 1; fi
 [[ $ingestion == -1 || $ingestion == 0 ]] || { printf 'STOP: %s ingestion execution(s) are not finished; wait for them or cancel them in the ingestion pages, and pause scheduled ingestion tasks\n' "$ingestion"; return 1; }
 [[ $dispatch == -1 || $dispatch == 0 ]] || { printf 'STOP: %s model build dispatch(es) are in progress; wait for them to finish\n' "$dispatch"; return 1; }
}

# fingerprints SPEC OUTDIR DATABASE: SPEC lines are file<TAB>table<TAB>select list<TAB>group columns;
# each file gets value<TAB>…<TAB>count lines, sorted.
fingerprints() {
 install -d -m 700 "$2"
 {
  printf 'BEGIN READ ONLY;\n'
  while IFS=$'\t' read -r FILE TABLE SELECT GROUP; do
   printf '\\echo T|%s\nSELECT %s, count(*) FROM public."%s" GROUP BY %s ORDER BY %s;\n' "$FILE" "$SELECT" "$TABLE" "$GROUP" "$GROUP"
  done < "$1"
  printf 'ROLLBACK;\n'
 } > "$2.sql"
 psql_db "$3" < "$2.sql" > "$2.out" 2> "$2.stderr" || return 1
 awk -F '|' -v dir="$2" '/^T\|/ { if (f) close(f); f = dir "/" $2; printf "" > f; next } { line = $1; for (i = 2; i <= NF; i++) line = line "\t" $i; print line > f }' "$2.out"
}

# fingerprint_spec: ODS business rows, ODS (sheet,row,business) and file hashes, PJM marts all/business.
fingerprint_spec() {
 local t b
 while IFS=$'\t' read -r t _ _ _ _ _ action; do
  [[ $action == RETIRE || $action == KEEP ]] || continue
  b=$(awk -F '\t' -v t="$t" '$1 == t && $6 == "b" { printf "%s\"%s\"", (n++ ? ", " : ""), $3 }' "$ODS_TSV")
  printf '%s.business.tsv\t%s\tmd5(ROW(%s)::text)\t1\n' "$t" "$t" "$b"
  if grep -q $'^C\t'"$t"$'\t[0-9]*\t_dts_row_number\t' "$RUN/classify.tsv" && grep -q $'^C\t'"$t"$'\t[0-9]*\t_dts_source_sheet\t' "$RUN/classify.tsv"; then
   printf '%s.rows.tsv\t%s\tcoalesce(_dts_source_sheet, '"''"'), coalesce(_dts_row_number::text, '"''"'), md5(ROW(%s)::text)\t1, 2, 3\n' "$t" "$t" "$b"
   printf '%s.ids.tsv\t%s\tcoalesce(_dts_source_sheet, '"''"'), coalesce(_dts_row_number::text, '"''"'), id::text\t1, 2, 3\n' "$t" "$t"
  fi
  if grep -q $'^C\t'"$t"$'\t[0-9]*\t_dts_file_hash\t' "$RUN/classify.tsv" && grep -q $'^C\t'"$t"$'\t[0-9]*\t_dts_source_file\t' "$RUN/classify.tsv"; then
   printf '%s.files.tsv\t%s\tcoalesce(_dts_file_hash, '"''"'), coalesce(_dts_source_file, '"''"')\t1, 2\n' "$t" "$t"
  fi
 done < <(tail -n +2 "$RUN/preview.tsv")
 awk -F '\t' 'NR > 1 && $2 == "r" && $1 !~ /^ods_/ { print $1 }' "$DIR/pjm-inventory.tsv" | while IFS= read -r t; do
  awk -F '\t' -v t="$t" '$1 == t {
   n = split($6, cols, ","); all = ""; bus = ""
   for (i = 1; i <= n; i++) { split(cols[i], p, ":"); if (p[2] == "x") continue
    all = all (all == "" ? "" : ", ") "\"" p[1] "\""; if (p[2] == "b") bus = bus (bus == "" ? "" : ", ") "\"" p[1] "\"" }
   printf "%s.all.tsv\t%s\tmd5(ROW(%s)::text)\t1\n", t, t, all
   printf "%s.business.tsv\t%s\tmd5(ROW(%s)::text)\t1\n", t, t, bus }' "$WORK/meta.tsv"
 done
}

copy_functions() { # TARGET_DATABASE: the dts_* helper functions the old stg views and the PJM SQL call
 printf "SELECT pg_get_functiondef(p.oid) || ';' FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'public' AND p.proname LIKE 'dts\\\\_%%';\n" \
  | psql_db "$DB" > "$RUN/functions.sql" && psql_db "$1" < "$RUN/functions.sql" > /dev/null
}
restore_into() { # DATABASE [TOC_LIST] [pg_restore options…]: restore the backup (or the TOC entries listed)
 local target=$1 list=${2:-}; shift 2 || shift $#
 docker exec -i "$PG" bash -c 'db=$1 list=$2; shift 2; if [[ -n $list ]]; then exec pg_restore -U "$POSTGRES_USER" -d "$db" --no-owner --no-privileges --exit-on-error "$@" -L <(printf "%s\n" "$list"); else exec pg_restore -U "$POSTGRES_USER" -d "$db" --no-owner --no-privileges --exit-on-error "$@"; fi' bash "$target" "$list" "$@" < "$DUMP"
}
toc_for() { # TABLES (space separated) [VIEWS]: TOC entries of the backup for these tables (and views)
 docker exec -i "$PG" sh -c 'pg_restore -l; rc=$?; cat > /dev/null; exit $rc' < "$DUMP" > "$RUN/toc.txt"
 awk -v tables="$1" -v views="${2:-}" '
  BEGIN { n = split(tables, t, " "); for (i = 1; i <= n; i++) want[t[i]] = 1; m = split(views, v, " "); for (i = 1; i <= m; i++) wantv[v[i]] = 1 }
  /^;/ || NF < 5 { next }
  { line = $0; sub(/^[0-9]+; [0-9]+ [0-9]+ /, "", line); split(line, w, " ")
    if (w[1] == "VIEW" && w[2] == "public" && (w[3] in wantv)) { print; next }
    type = w[1]; k = 2
    if (w[2] ~ /^(DATA|OWNED|SET)$/) { type = type " " w[2]; k = 3; if (w[3] == "BY") { type = type " BY"; k = 4 } }
    if (w[k] != "public") next
    name = w[k + 1]
    if (type ~ /^(TABLE|TABLE DATA|DEFAULT|CONSTRAINT|INDEX)$/ && (name in want)) { print; next }
    if (type ~ /^SEQUENCE/) for (x in want) if (index(name, x "_") == 1) { print; next }
  }' "$RUN/toc.txt"
}

# chain NAME DEPS: the query recomputing NAME from the ODS tables (upstream models as CTEs).
chain() {
 printf 'WITH '
 if [[ $2 != - ]]; then
  local dep; for dep in ${2//,/ }; do printf '"__pjm_%s" AS (\n' "$dep"; cat "$WORK/$dep.sql"; printf '),\n'; done
 fi
 printf '"__pjm_self" AS (\n'; cat "$WORK/$1.sql"; printf ')\nSELECT * FROM "__pjm_self"\n'
}
asof_set() { awk -F '\t' '{ printf "\\set asof_%s '\''%s'\''\n", $1, $2 }' "$1"; }
first_error() { grep -m 1 -o 'ERROR: .*' "$1" 2>/dev/null | tr '\t' ' ' | cut -c1-200 || true; }
# reconcile_model NAME DEPS COLUMNS ASOF_FILE PREFIX: compares the recomputation (dates from ASOF_FILE)
# with the current table, etl_time excluded; sets LINE to M|name|new|old|only_new|only_old|columns.
reconcile_model() {
 {
  asof_set "$4"
  printf "BEGIN READ ONLY;\nSET LOCAL statement_timeout = '%s';\nWITH __pjm_new AS (\n" "$TIMEOUT"
  chain "$1" "$2"
  printf '), __pjm_old AS (SELECT * FROM public."%s")\n' "$1"
  awk -v cols="$3" -v name="$1" 'BEGIN {
   n = split(cols, all, ","); k = 0
   for (i = 1; i <= n; i++) { split(all[i], p, ":"); if (p[2] != "x") c[++k] = p[1] }
   rn = ""; ro = ""; diff = ""
   for (i = 1; i <= k; i++) {
    rn = rn (i > 1 ? ", " : "") "n.\"" c[i] "\""; ro = ro (i > 1 ? ", " : "") "o.\"" c[i] "\""
    diff = diff ",\n CASE WHEN EXISTS (SELECT n.\"" c[i] "\"::text FROM __pjm_new n EXCEPT ALL SELECT o.\"" c[i] "\"::text FROM __pjm_old o) OR EXISTS (SELECT o.\"" c[i] "\"::text FROM __pjm_old o EXCEPT ALL SELECT n.\"" c[i] "\"::text FROM __pjm_new n) THEN '\''" c[i] "'\'' END"
   }
   printf "SELECT '\''M'\'', '\''%s'\'', (SELECT count(*) FROM __pjm_new), (SELECT count(*) FROM __pjm_old),\n", name
   printf " (SELECT count(*) FROM (SELECT ROW(%s)::text FROM __pjm_new n EXCEPT ALL SELECT ROW(%s)::text FROM __pjm_old o) x),\n", rn, ro
   printf " (SELECT count(*) FROM (SELECT ROW(%s)::text FROM __pjm_old o EXCEPT ALL SELECT ROW(%s)::text FROM __pjm_new n) y),\n", ro, rn
   printf " concat_ws('\'','\''%s);\n", diff
  }'
  printf 'ROLLBACK;\n'
 } > "$5.check.sql"
 LINE=''
 psql_db "$DB" < "$5.check.sql" > "$5.out" 2> "$5.stderr" && LINE=$(grep "^M|$1|" "$5.out")
}
# business_fingerprint NAME DEPS COLUMNS ASOF_FILE OUT: md5<TAB>count of the business columns of the recomputation.
business_fingerprint() {
 local cols; cols=$(awk -v cols="$3" 'BEGIN { n = split(cols, all, ","); for (i = 1; i <= n; i++) { split(all[i], p, ":"); if (p[2] == "b") printf "%sn.\"%s\"", (k++ ? ", " : ""), p[1] } }')
 {
  asof_set "$4"
  printf "BEGIN READ ONLY;\nSET LOCAL statement_timeout = '%s';\nWITH __pjm_new AS (\n" "$TIMEOUT"
  chain "$1" "$2"
  printf ")\nSELECT 'F', md5(ROW(%s)::text), count(*) FROM __pjm_new n GROUP BY 2 ORDER BY 2;\nROLLBACK;\n" "$cols"
 } > "$5.sql"
 psql_db "$DB" < "$5.sql" > "$5.out" 2> "$5.stderr" || return 1
 awk -F '|' '$1 == "F" { print $2 "\t" $3 }' "$5.out" > "$5"
}

run_check() {
 local OUT=$DIR
 # 1. Inventory: which PJM objects exist, their columns, rows and a row fingerprint; dwd build dates
 # (an empty dwd table has no build date and recomputes to no rows on any day; today is used).
 {
  printf "BEGIN READ ONLY;\nSET LOCAL statement_timeout = '%s';\n" "$TIMEOUT"
  printf "SELECT 'Z', current_setting('TimeZone');\n"
  printf "SELECT 'E', c.relname, c.relkind, EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = c.oid AND a.attname = 'etl_time' AND NOT a.attisdropped) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relkind IN ('r','v','m','p') AND c.relname IN (%s) ORDER BY 1, 2;\n" "$(sql_list <<< "$NAMES")"
  printf 'ROLLBACK;\n'
 } > "$OUT/private/inventory-list.sql"
 psql_db "$DB" < "$OUT/private/inventory-list.sql" > "$OUT/private/inventory-list.out" 2> "$OUT/private/inventory.stderr" || { echo "STOP: cannot read database $DB; see $OUT/private/inventory.stderr" >&2; exit 2; }
 TZ_NAME=$(awk -F '|' '$1 == "Z" { print $2 }' "$OUT/private/inventory-list.out")
 [[ -n $TZ_NAME ]] || { echo 'STOP: cannot read the database time zone' >&2; exit 2; }
 printf 'timezone=%s\n' "$TZ_NAME" >> "$OUT/run.meta"
 awk -F '|' '$1 == "E" { print $2 "\t" $3 "\t" $4 }' "$OUT/private/inventory-list.out" > "$OUT/private/existing.tsv"
 [[ -s $OUT/private/existing.tsv ]] || { echo "STOP: database $DB has no PJM object; check the database name" >&2; exit 2; }
 inventory_of "$OUT/private/existing.tsv" "$OUT/private/inventory.tsv" || { echo "STOP: cannot read the PJM objects of $DB; see $OUT/private/inventory.tsv.stderr" >&2; exit 2; }
 cp "$OUT/private/inventory.tsv" "$OUT/pjm-inventory.tsv"
 {
  printf "BEGIN READ ONLY;\nSET LOCAL statement_timeout = '%s';\n" "$TIMEOUT"
  awk -F '\t' '$1 ~ /^biz_dwd_/ && $3 == "t" { printf "SELECT '\''A'\'', '\''%s'\'', CASE WHEN count(*) = 0 THEN current_date ELSE min(etl_time)::date END, CASE WHEN count(*) = 0 THEN current_date ELSE max(etl_time)::date END FROM public.\"%s\";\n", $1, $1 }' "$OUT/private/existing.tsv"
  printf 'ROLLBACK;\n'
 } > "$OUT/private/asof.sql"
 psql_db "$DB" < "$OUT/private/asof.sql" > "$OUT/private/asof.out" 2>> "$OUT/private/inventory.stderr" || { echo "STOP: cannot read the dwd build dates; see $OUT/private/inventory.stderr" >&2; exit 2; }
 awk -F '|' '$1 == "A" && $3 != "" && $3 == $4 { print $2 "\t" $3 }' "$OUT/private/asof.out" > "$OUT/private/asof.tsv"
 INVENTORY_SHA=$(sha256sum "$OUT/pjm-inventory.tsv" | cut -d ' ' -f 1)

 # 2. Stored references to the row-derived ids (D31): screens, cards and other content, and id columns
 # outside the PJM models. Values are matched, not column names, so EQP's own source_row_id is ignored.
 PATTERN='\m(project_node|quality_issue|risk_info|tech_state):[0-9]+'
 : > "$OUT/private/references.out"; REF_FAIL=no
 {
  printf "BEGIN READ ONLY;\nSET LOCAL statement_timeout = '%s';\n" "$TIMEOUT"
  printf "SELECT 'T', c.table_name, string_agg(quote_ident(c.column_name) || '::text', ', ' ORDER BY c.ordinal_position) FROM information_schema.columns c JOIN information_schema.tables t USING (table_schema, table_name) WHERE c.table_schema = 'public' AND t.table_type = 'BASE TABLE' AND c.data_type IN ('text','json','jsonb','character varying') AND c.column_name ~ '(sql|query|json|definition|config|payload|filter|param|component|spec|state|variables|pages)' AND c.table_name !~ '(audit|log|outbox|trace|history|event|evidence|migration|lock|changelog|nl2sql|explore_session|report_run)' GROUP BY c.table_name ORDER BY 2;\n"
  printf 'ROLLBACK;\n'
 } > "$OUT/private/references-list.sql"
 for REFDB in dts_analytics dts_platform; do
  if psql_db "$REFDB" < "$OUT/private/references-list.sql" > "$OUT/private/references-$REFDB.list" 2>> "$OUT/private/references.stderr"; then
   {
    printf "BEGIN READ ONLY;\nSET LOCAL statement_timeout = '%s';\n" "$TIMEOUT"
    PATTERN=$PATTERN awk -F '|' -v db="$REFDB" '$1 == "T" { p = ENVIRON["PATTERN"]; printf "SELECT '\''R'\'', '\''%s'\'', '\''%s'\'', count(*) FROM public.\"%s\" WHERE concat_ws('\'' '\'', %s) ~ '\''%s'\'';\n", db, $2, $2, $3, p }' "$OUT/private/references-$REFDB.list"
    printf 'ROLLBACK;\n'
   } > "$OUT/private/references-$REFDB.sql"
   psql_db "$REFDB" < "$OUT/private/references-$REFDB.sql" >> "$OUT/private/references.out" 2>> "$OUT/private/references.stderr" || REF_FAIL=yes
  else REF_FAIL=yes; fi
 done
 {
  printf "BEGIN READ ONLY;\nSET LOCAL statement_timeout = '%s';\n" "$TIMEOUT"
  printf "SELECT 'C', table_schema, table_name, column_name FROM information_schema.columns WHERE table_schema NOT IN ('pg_catalog','information_schema') AND column_name IN ('node_id','issue_id','risk_id','tech_state_id') AND NOT (table_schema = 'public' AND table_name IN (%s)) ORDER BY 2, 3, 4;\n" "$(sql_list <<< "$NAMES")"
  printf 'ROLLBACK;\n'
 } > "$OUT/private/references-columns.sql"
 if psql_db "$DB" < "$OUT/private/references-columns.sql" > "$OUT/private/references-columns.out" 2>> "$OUT/private/references.stderr"; then
  {
   printf "BEGIN READ ONLY;\nSET LOCAL statement_timeout = '%s';\n" "$TIMEOUT"
   PATTERN=$PATTERN awk -F '|' -v db="$DB" '$1 == "C" { p = ENVIRON["PATTERN"]; printf "SELECT '\''R'\'', '\''%s'\'', '\''%s.%s.%s'\'', count(*) FROM \"%s\".\"%s\" WHERE \"%s\"::text ~ '\''%s'\'';\n", db, $2, $3, $4, $2, $3, $4, p }' "$OUT/private/references-columns.out"
   printf 'ROLLBACK;\n'
  } > "$OUT/private/references-$DB.sql"
  psql_db "$DB" < "$OUT/private/references-$DB.sql" >> "$OUT/private/references.out" 2>> "$OUT/private/references.stderr" || REF_FAIL=yes
 else REF_FAIL=yes; fi
 { printf 'database\tobject\tmatches\n'; awk -F '|' -v OFS='\t' '$1 == "R" { print $2, $3, $4 }' "$OUT/private/references.out"; } > "$OUT/pjm-id-references.tsv"
 REFS=$(awk -F '\t' 'NR > 1 && $3 > 0' "$OUT/pjm-id-references.tsv" | wc -l)

 # 3. Reconcile each existing model against its recomputation, one read-only session per model.
 SAME=0; DIFF=0; ERROR=0; MISSING=0
 printf 'model\tlayer\tnew_rows\told_rows\tonly_new\tonly_old\tdiff_columns\tverdict\n' > "$OUT/pjm-model-reconcile.tsv"
 printf 'model\tlayer\n' > "$OUT/pjm-missing-models.txt"
 while IFS=$'\t' read -r NAME LAYER TIMED ASOF DEPS COLUMNS; do
  if ! grep -q "^$NAME"$'\t' "$OUT/private/existing.tsv"; then
   MISSING=$((MISSING + 1)); printf '%s\t%s\n' "$NAME" "$LAYER" >> "$OUT/pjm-missing-models.txt"
   printf '%s\t%s\t-\t-\t-\t-\t-\tMISSING\n' "$NAME" "$LAYER" >> "$OUT/pjm-model-reconcile.tsv"; continue
  fi
  if reconcile_model "$NAME" "$DEPS" "$COLUMNS" "$OUT/private/asof.tsv" "$WORK/$NAME"; then
   IFS='|' read -r _ _ NEW OLD ONLY_NEW ONLY_OLD COLS <<< "$LINE"
   if [[ $ONLY_NEW == 0 && $ONLY_OLD == 0 && $NEW == "$OLD" ]]; then VERDICT=SAME; SAME=$((SAME + 1)); else VERDICT=DIFF; DIFF=$((DIFF + 1)); fi
   printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$NAME" "$LAYER" "$NEW" "$OLD" "$ONLY_NEW" "$ONLY_OLD" "${COLS:--}" "$VERDICT" >> "$OUT/pjm-model-reconcile.tsv"
  else
   ERROR=$((ERROR + 1))
   printf '%s\t%s\t-\t-\t-\t-\t%s\tERROR\n' "$NAME" "$LAYER" "$(first_error "$WORK/$NAME.stderr")" >> "$OUT/pjm-model-reconcile.tsv"
  fi
 done < "$WORK/meta.tsv"
 MISSING_SHA=$(sha256sum "$OUT/pjm-missing-models.txt" | cut -d ' ' -f 1)

 VERDICT=PASS
 if ((DIFF || ERROR || REFS)) || [[ $REF_FAIL == yes ]]; then VERDICT=STOP; fi
 SUMMARY="pjm-model-check: $VERDICT same=$SAME diff=$DIFF error=$ERROR missing=$MISSING references=$REFS missing_sha256=$MISSING_SHA inventory_sha256=$INVENTORY_SHA package_sha256=$PACKAGE_SHA"
 printf '%s\n' "$SUMMARY" > "$OUT/pjm-model-check.txt"
 printf '%s\n' "$SUMMARY"
 if ((DIFF || ERROR)); then
  printf 'STOP: %s model(s) differ or could not be recomputed; see %s/pjm-model-reconcile.tsv. Confirm the site runs the v4 PJM models before retiring anything.\n' "$((DIFF + ERROR))" "$OUT"
  awk -F '\t' 'NR > 1 && ($8 == "DIFF" || $8 == "ERROR") { if (++n <= 20) printf "  %s %s: %s\n", $8, $1, $7 }' "$OUT/pjm-model-reconcile.tsv"
 fi
 if ((REFS)); then
  printf 'STOP: %s stored object(s) reference row-derived PJM ids that a rebuild renumbers; see %s/pjm-id-references.tsv.\n' "$REFS" "$OUT"
 fi
 [[ $REF_FAIL == no ]] || printf 'STOP: the id reference scan could not read every table; see %s/private/references.stderr.\n' "$OUT"
 if ((MISSING)); then
  printf 'REVIEW: %s package model(s) do not exist on this site (listed in %s/pjm-missing-models.txt); confirm the list with --confirm-missing=%s when retiring.\n' "$MISSING" "$OUT" "$MISSING_SHA"
 fi
 [[ $VERDICT == PASS ]]
}

run_preview() { # writes RUN/preview.tsv; 0 OK, 1 STOP
 local stop=0
 [[ $CHECK_VERDICT == PASS ]] || { echo 'STOP: check did not PASS; nothing may be retired'; stop=1; }
 classify "$RUN/preview.tsv" || { echo "STOP: cannot read the ODS tables; see $RUN/classify.stderr" >&2; exit 2; }
 cp "$RUN/preview.tsv" "$DIR/pjm-legacy-preview.tsv"
 if ! drift; then
  echo "STOP: PJM objects changed since check (rows, columns or content); run check again. Differences: $RUN/inventory.now"
  diff "$DIR/pjm-inventory.tsv" "$RUN/inventory.now" 2>/dev/null | head -n 10 | sed 's/^/  /' || true
  stop=1
 fi
 awk -F '\t' 'NR > 1 && $7 == "STOP" { printf "STOP: %s: business columns %s, dependents %s (only the 06patch stg view on it may depend on it)\n", $1, $4, $6 }' "$RUN/preview.tsv"
 grep -q $'\tSTOP$' "$RUN/preview.tsv" && stop=1
 printf 'pjm-legacy-preview: %s retire=%s keep=%s absent=%s stop=%s\n' "$( ((stop)) && echo STOP || echo OK)" \
  "$(grep -c $'\tRETIRE$' "$RUN/preview.tsv" || true)" "$(grep -c $'\tKEEP$' "$RUN/preview.tsv" || true)" \
  "$(grep -c $'\tABSENT$' "$RUN/preview.tsv" || true)" "$(grep -c $'\tSTOP$' "$RUN/preview.tsv" || true)"
 return "$stop"
}

HOLD_IN=''; HOLD_OUT=''; HOLD_PID=''; VERIFY_DB=''
hold() { [[ -n $HOLD_IN ]] && printf '%s\n' "$1" >&"$HOLD_IN" 2>/dev/null; }
hold_wait() { # MARKER SECONDS
 local line
 while IFS= read -r -t "$2" line <&"$HOLD_OUT"; do
  [[ $line == "$1" ]] && return 0
  printf '%s\n' "$line" >> "$RUN/hold.out"
 done
 return 1
}
hold_end() { # close the holding session; an open transaction is rolled back by psql on EOF
 if [[ -n $HOLD_IN ]]; then exec {HOLD_IN}>&- 2>/dev/null || true; HOLD_IN=''; fi
 if [[ -n $HOLD_PID ]]; then wait "$HOLD_PID" 2>/dev/null || true; HOLD_PID=''; fi
}
drop_verify_db() {
 [[ -z $VERIFY_DB ]] || printf 'DROP DATABASE IF EXISTS "%s";\n' "$VERIFY_DB" | psql_db postgres > /dev/null 2>> "$RUN/verify.stderr" || true
 VERIFY_DB=''
}
abort_retire() {
 hold "ROLLBACK;" || true
 hold_end; drop_verify_db
 journal RETIRE_ABORTED "$1"
 printf 'STOP: %s; nothing was dropped. Evidence: %s\n' "$1" "$RUN"
 exit 1
}

write_manifest() { # TABLES VIEWS DUMP_SHA FINGERPRINTS_SHA
 {
  printf '{\n "database": "%s",\n "package_sha256": "%s",\n "check": "%s",\n "retired": [' "$DB" "$PACKAGE_SHA" "$CHECK_LINE"
  local first=1 t
  for t in $1; do
   awk -F '\t' -v t="$t" -v sep="$( ((first)) && echo '' || echo ',')" '$1 == t { printf "%s\n  {\"table\": \"%s\", \"rows\": %s, \"dts_columns\": \"%s\"}", sep, $1, $3, $5 }' "$RUN/preview.tsv"
   first=0
  done
  printf '\n ],\n "kept": ['; first=1
  for t in $(awk -F '\t' 'NR > 1 && $7 == "KEEP" { print $1 }' "$RUN/preview.tsv"); do printf '%s"%s"' "$( ((first)) && echo '' || echo ', ')" "$t"; first=0; done
  printf '],\n "views": ['; first=1
  for t in $2; do printf '%s"%s"' "$( ((first)) && echo '' || echo ', ')" "$t"; first=0; done
  printf '],\n "backup": {"file": "private/pjm-legacy.dump", "sha256": "%s"},\n "fingerprints": {"dir": "private/fingerprints", "sha256": "%s"}\n}\n' "$3" "$4"
 } > "$DIR/pjm-legacy-retired.json"
}

run_retire() {
 [[ $CONFIRM == "$MISSING_SHA" ]] || { printf 'STOP: --confirm-missing does not match the missing model list of this check (%s); review %s/pjm-missing-models.txt\n' "$MISSING_SHA" "$DIR"; exit 1; }
 local last; last=$( [[ -f $JOURNAL ]] && awk -F '\t' '$2 ~ /^(RETIRE_BEGIN|DROP_COMMITTING|RETIRED|RETIRE_ABORTED)$/ { e = $2; d = $3 } END { print e "\t" d }' "$JOURNAL" || true)
 local event=${last%%$'\t'*} detail=${last#*$'\t'}
 if [[ $event == DROP_COMMITTING || $event == RETIRED ]]; then
  local tables t present=''; tables=$(field tables "$detail")
  for t in ${tables//,/ }; do
   [[ $(printf "SELECT to_regclass('public.\"%s\"') IS NOT NULL;\n" "$t" | psql_db "$DB") == f ]] || present+=" $t"
  done
  if [[ -z $present ]]; then
   if [[ $event == DROP_COMMITTING ]]; then
    local views; views=$(field views "$detail")
    cp "$DIR/private/retire-preview.tsv" "$RUN/preview.tsv"
    write_manifest "${tables//,/ }" "${views//,/ }" "$(field dump_sha256 "$detail")" "$(field fingerprints_sha256 "$detail")"
    journal RETIRED "$detail"
    echo "pjm-legacy-retire: OK receipt recovered; the drop had been committed. See $DIR/pjm-legacy-retired.json"
   else
    echo "pjm-legacy-retire: OK already retired ($tables); see $DIR/pjm-legacy-retired.json"
   fi
   return 0
  fi
  [[ $event == DROP_COMMITTING ]] || { printf 'STOP: the journal says retired, but these tables exist again:%s; run status\n' "$present"; exit 1; }
  journal RETIRE_ABORTED "drop not committed:$present still present"
 fi
 run_preview || exit 1
 cp "$RUN/preview.tsv" "$DIR/private/retire-preview.tsv"
 local retire views t
 retire=$(awk -F '\t' 'NR > 1 && $7 == "RETIRE" { printf "%s%s", (n++ ? " " : ""), $1 }' "$RUN/preview.tsv")
 [[ -n $retire ]] || { journal NOTHING_TO_RETIRE; echo 'pjm-legacy-retire: OK nothing to retire (all ODS tables absent or already as declared)'; return 0; }
 views=$(awk -F '\t' 'NR > 1 && $7 == "RETIRE" && $6 != "-" { gsub(",", " ", $6); printf "%s%s", (n++ ? " " : ""), $6 }' "$RUN/preview.tsv")
 local rc=0; freeze || rc=$?
 ((rc == 0)) || exit "$rc"
 local marts; marts=$(awk -F '\t' 'NR > 1 && $2 == "r" && $1 !~ /^ods_/ { printf "%s%s", (n++ ? " " : ""), $1 }' "$DIR/pjm-inventory.tsv")
 local lock="" dumpargs=() bytes avail keep
 keep=$(awk -F '\t' 'NR > 1 && $7 == "KEEP" { printf "%s%s", (n++ ? " " : ""), $1 }' "$RUN/preview.tsv")
 # KEEP tables are locked, fingerprinted and backed up too, so verify-import can compare them later.
 for t in $retire $keep $marts; do lock+="${lock:+, }public.\"$t\""; done
 for t in $retire $keep $views $marts; do dumpargs+=(-t "public.$t"); done
 bytes=$(printf "SELECT coalesce(sum(pg_total_relation_size(c.oid)), 0) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relname IN (%s);\n" "$(printf '%s\n' $retire $keep $marts | sql_list)" | psql_db "$DB")
 avail=$(df -Pk "$DIR" | awk 'NR == 2 { print $4 }')
 (( avail * 1024 >= bytes * 2 )) || { printf 'STOP: %s needs about %s MB free for the backup; only %s MB available\n' "$DIR" "$((bytes * 2 / 1048576 + 1))" "$((avail / 1024))"; exit 1; }
 journal RETIRE_BEGIN "tables=${retire// /,};check=$MISSING_SHA"
 trap '' PIPE
 coproc HOLDER { exec docker exec -i "$PG" sh -c 'exec psql -X -q -At -F "|" -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$1"' sh "$DB" 2>> "$RUN/hold.stderr"; }
 HOLD_IN=${HOLDER[1]}; HOLD_OUT=${HOLDER[0]}; HOLD_PID=$HOLDER_PID
 hold "BEGIN; SET LOCAL idle_in_transaction_session_timeout = '30min'; SET LOCAL lock_timeout = '5s'; LOCK TABLE $lock IN EXCLUSIVE MODE; SELECT 'LOCKED';" || abort_retire 'the holding session did not start'
 hold_wait LOCKED 30 || abort_retire "could not lock the PJM tables within 5 seconds: something is writing or building; see $RUN/hold.stderr"
 drift || abort_retire "PJM objects changed since check (see $RUN/inventory.now); run check again"
 fingerprint_spec > "$RUN/fingerprints.spec"
 cp "$RUN/fingerprints.spec" "$DIR/private/fingerprints.spec"
 fingerprints "$RUN/fingerprints.spec" "$DIR/private/fingerprints" "$DB" || abort_retire "cannot fingerprint the tables; see $DIR/private/fingerprints.stderr"
 docker exec "$PG" sh -c 'exec pg_dump -U "$POSTGRES_USER" -Fc "$@"' sh "${dumpargs[@]}" "$DB" > "$DUMP" 2> "$RUN/dump.stderr" || abort_retire "pg_dump failed; see $RUN/dump.stderr"
 local dsha fsha; dsha=$(sha256sum "$DUMP" | cut -d ' ' -f 1)
 VERIFY_DB=pjm_legacy_verify_${STAMP}_$$
 printf 'CREATE DATABASE "%s";\n' "$VERIFY_DB" | psql_db postgres > /dev/null 2> "$RUN/verify.stderr" || abort_retire "cannot create the scratch database to verify the backup; see $RUN/verify.stderr"
 copy_functions "$VERIFY_DB" 2>> "$RUN/verify.stderr" || abort_retire "cannot copy the helper functions into the scratch database; see $RUN/verify.stderr"
 restore_into "$VERIFY_DB" '' 2>> "$RUN/verify.stderr" > /dev/null || abort_retire "the backup does not restore cleanly; see $RUN/verify.stderr"
 fingerprints "$RUN/fingerprints.spec" "$RUN/verify-fingerprints" "$VERIFY_DB" || abort_retire "cannot fingerprint the restored backup; see $RUN/verify-fingerprints.stderr"
 diff -r "$DIR/private/fingerprints" "$RUN/verify-fingerprints" > "$RUN/verify.diff" || abort_retire "the restored backup differs from the locked tables (see $RUN/verify.diff)"
 drop_verify_db
 fsha=$(cd "$DIR/private/fingerprints" && sha256sum -- * | sha256sum | cut -d ' ' -f 1)
 local detail="tables=${retire// /,};views=${views// /,};dump_sha256=$dsha;fingerprints_sha256=$fsha"
 journal DROP_COMMITTING "$detail"
 local drops=""
 for t in $views; do drops+="DROP VIEW public.\"$t\"; "; done
 for t in $retire; do drops+="DROP TABLE public.\"$t\"; "; done
 hold "SET LOCAL statement_timeout = '60s'; $drops SELECT 'P', count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relname IN ($(printf '%s\n' $retire $views | sql_list)); SELECT 'DROPPED';" || abort_retire 'the holding session ended before the drop'
 hold_wait DROPPED 120 || abort_retire "the drop failed; see $RUN/hold.stderr"
 [[ $(grep '^P|' "$RUN/hold.out" | tail -n 1) == 'P|0' ]] || abort_retire 'objects remained after the drop'
 hold "COMMIT; SELECT 'COMMITTED';" || true
 if ! hold_wait COMMITTED 60; then
  hold_end
  printf 'STOP: the commit was sent but not confirmed. Run: bash %s status %s %s %s\n' "${BASH_SOURCE[0]}" "$PG" "$DB" "$DIR"
  exit 1
 fi
 hold_end
 for t in $retire $views; do
  [[ $(printf "SELECT to_regclass('public.\"%s\"') IS NULL;\n" "$t" | psql_db "$DB") == t ]] || { printf 'STOP: %s still exists after the commit; run status\n' "$t"; exit 1; }
 done
 write_manifest "$retire" "$views" "$dsha" "$fsha"
 journal RETIRED "$detail"
 printf 'pjm-legacy-retire: OK retired=%s views=%s kept=%s backup=%s\n' "${retire// /,}" "${views// /,}" \
  "$(awk -F '\t' 'NR > 1 && $7 == "KEEP" { printf "%s%s", (n++ ? "," : ""), $1 }' "$RUN/preview.tsv")" "$DUMP"
 echo 'Next: build only the 10 ODS models on the platform, import each original Excel file once, then run verify-import (sprint107 F2/T16).'
}

retired_detail() { awk -F '\t' '$2 == "DROP_COMMITTING" { d = $3 } END { print d }' "$JOURNAL" 2>/dev/null || true; }
field() { local v=${2#*"$1"=}; if [[ $v != "$2" ]]; then printf '%s' "${v%%;*}"; fi; }

run_status() {
 classify "$RUN/now.tsv" || { echo "STOP: cannot read the ODS tables; see $RUN/classify.stderr" >&2; exit 2; }
 local detail retired committed=no
 detail=$(retired_detail); retired=$(field tables "$detail" | tr ',' ' ')
 if [[ -f $JOURNAL ]] && awk -F '\t' '$2 == "RETIRED" { f = 1 } END { exit !f }' "$JOURNAL"; then committed=yes; fi
 {
  printf 'table\tstate\trows\tnext\n'
  awk -F '\t' -v OFS='\t' -v retired=" $retired " -v committed="$committed" -v journal="$JOURNAL" '
   BEGIN { while ((getline line < journal) > 0) { split(line, f, "\t"); if (f[2] == "RESTORED_ODS") { n = split(f[3], r, ","); for (i = 1; i <= n; i++) restored[r[i]] = 1 }; if (f[2] == "RETIRE_BEGIN") begun = 1 } }
   NR == 1 { next }
   { t = $1; was = index(retired, " " t " ") > 0
     if ($7 == "ABSENT") state = was ? (committed == "yes" ? "RETIRED" : "RETIRED_NO_RECEIPT") : "ABSENT"
     else if ($5 == "CURRENT") state = ($3 > 0) ? "REBUILT_LOADED" : "REBUILT_EMPTY"
     else if ($7 == "RETIRE") state = (was && (t in restored)) ? "RESTORED" : (begun ? "RETIRE_PENDING" : "LEGACY")
     else state = "UNKNOWN"
     if (!was && $5 == "CURRENT") state = "KEEP"
     next_step["LEGACY"] = "retire"; next_step["RETIRE_PENDING"] = "run retire again"
     next_step["RETIRED_NO_RECEIPT"] = "run retire again: it only writes the receipt"
     next_step["RETIRED"] = "build the ODS model on the platform; or restore --ods"
     next_step["REBUILT_EMPTY"] = "import its original Excel once"; next_step["REBUILT_LOADED"] = "verify-import; old data: restore --to-scratch"
     next_step["KEEP"] = "nothing (reused as declared)"; next_step["RESTORED"] = "retire again when ready"
     next_step["ABSENT"] = "nothing"; next_step["UNKNOWN"] = "STOP: structure is neither the 06patch nor the package one; inspect by hand"
     print t, state, $3, next_step[state] }' "$RUN/now.tsv"
 } > "$DIR/pjm-legacy-status.tsv"
 tail -n +2 "$DIR/pjm-inventory.tsv" | awk -F '\t' '$2 == "r" && $1 !~ /^ods_/' > "$RUN/marts.list"
 if [[ -s $RUN/marts.list ]]; then
  {
   printf 'BEGIN READ ONLY;\n'
   awk -F '\t' '{ printf "SELECT '\''Q'\'', '\''%s'\'', '\''%s'\'', CASE WHEN to_regclass('\''public.\"%s\"'\'') IS NULL THEN '\''-'\'' ELSE (xpath('\''/row/n/text()'\'', query_to_xml('\''SELECT count(*) AS n FROM public.\"%s\"'\'', false, true, '\'''\'')))[1]::text END;\n", $1, $3, $1, $1 }' "$RUN/marts.list"
   printf 'ROLLBACK;\n'
  } | psql_db "$DB" > "$RUN/marts.out" 2> "$RUN/marts.stderr" || { echo "STOP: cannot read the PJM marts; see $RUN/marts.stderr" >&2; exit 2; }
  awk -F '|' -v OFS='\t' '$1 == "Q" { state = ($4 == "-") ? "LOST" : ($4 == 0 && $3 > 0) ? "EMPTY_AFTER_BUILD" : "PRESENT"
   print $2, state, $4, (state == "PRESENT" ? "-" : "restore --marts --tables=" $2 " (or import and rebuild)") }' "$RUN/marts.out" >> "$DIR/pjm-legacy-status.tsv"
 fi
 column -t -s $'\t' "$DIR/pjm-legacy-status.tsv" 2>/dev/null || cat "$DIR/pjm-legacy-status.tsv"
 if grep -q $'\tUNKNOWN\t\|\tLOST\t\|\tEMPTY_AFTER_BUILD\t' "$DIR/pjm-legacy-status.tsv"; then echo 'pjm-legacy-status: ATTENTION'; else echo 'pjm-legacy-status: OK'; fi
}

run_restore() {
 local detail dsha; detail=$(retired_detail)
 [[ -n $detail && -f $DUMP ]] || { echo 'STOP: this evidence directory has no committed retire with a backup'; exit 1; }
 dsha=$(field dump_sha256 "$detail")
 [[ $(sha256sum "$DUMP" | cut -d ' ' -f 1) == "$dsha" ]] || { echo 'STOP: the backup file does not match the journal'; exit 1; }
 case $WHAT in
 to-scratch|drop-scratch)
  if [[ $WHAT == drop-scratch ]]; then
   printf 'DROP DATABASE IF EXISTS "%s";\n' "$SCRATCH" | psql_db postgres > /dev/null; journal SCRATCH_DROPPED
   echo "pjm-legacy-restore: OK dropped database $SCRATCH"; return 0
  fi
  [[ $(printf "SELECT count(*) FROM pg_database WHERE datname = '%s';\n" "$SCRATCH" | psql_db postgres) == 0 ]] || { printf 'STOP: database %s already exists; use --drop-scratch first\n' "$SCRATCH"; exit 1; }
  printf 'CREATE DATABASE "%s";\n' "$SCRATCH" | psql_db postgres > /dev/null
  copy_functions "$SCRATCH" && restore_into "$SCRATCH" '' > /dev/null 2> "$RUN/restore.stderr" || { printf 'DROP DATABASE IF EXISTS "%s";\n' "$SCRATCH" | psql_db postgres > /dev/null || true; echo "STOP: the backup did not restore; see $RUN/restore.stderr"; exit 1; }
  journal SCRATCH_CREATED "$SCRATCH"
  printf 'pjm-legacy-restore: OK the backed-up tables are readable in database %s (not a data source; drop it with --drop-scratch)\n' "$SCRATCH"; return 0;;
 esac
 local rc=0; freeze || rc=$?
 ((rc == 0)) || exit "$rc"
 local selected t views='' list
 if [[ $WHAT == ods ]]; then
  selected=${TABLES//,/ }; [[ -n $selected ]] || selected=$(field tables "$detail" | tr ',' ' ')
  classify "$RUN/now.tsv" || { echo "STOP: cannot read the ODS tables; see $RUN/classify.stderr" >&2; exit 2; }
  for t in $selected; do
   [[ ",$(field tables "$detail")," == *",$t,"* ]] || { printf 'STOP: %s was not retired in this evidence directory\n' "$t"; exit 1; }
   awk -F '\t' -v t="$t" '$1 == t && $7 == "ABSENT" { f = 1 } END { exit !f }' "$RUN/now.tsv" || { printf 'STOP: %s exists again (rebuilt from the package or restored); it cannot be put back. Read the old rows with restore --to-scratch\n' "$t"; exit 1; }
   [[ ",$(field views "$detail")," != *",stg_pm__${t#ods_},"* ]] || views+=" stg_pm__${t#ods_}"
  done
  list=$(toc_for "$selected" "$views")
  restore_into "$DB" "$list" --single-transaction > /dev/null 2> "$RUN/restore.stderr" || { echo "STOP: restore failed and was rolled back; see $RUN/restore.stderr"; exit 1; }
 else
  local all; all=$(awk -F '\t' 'NR > 1 && $2 == "r" && $1 !~ /^ods_/ { print $1 }' "$DIR/pjm-inventory.tsv")
  selected=${TABLES//,/ }; [[ -n $selected ]] || selected=$all
  for t in $selected; do grep -qx "$t" <<< "$all" || { printf 'STOP: %s is not a backed-up PJM mart\n' "$t"; exit 1; }; done
  list=$(toc_for "$selected")
  restore_into "$DB" "$list" --single-transaction --clean --if-exists > /dev/null 2> "$RUN/restore.stderr" || { echo "STOP: restore failed and was rolled back; see $RUN/restore.stderr"; exit 1; }
 fi
 # The restored tables must give the fingerprints taken at retire.
 for t in $selected; do awk -F '\t' -v t="$t" '$2 == t' "$DIR/private/fingerprints.spec"; done > "$RUN/fingerprints.spec"
 fingerprints "$RUN/fingerprints.spec" "$RUN/fingerprints" "$DB" || { echo "STOP: restored, but cannot fingerprint; see $RUN/fingerprints.stderr"; exit 1; }
 local f
 for f in "$RUN"/fingerprints/*; do
  cmp -s "$f" "$DIR/private/fingerprints/$(basename "$f")" || { printf 'STOP: restored %s differs from the backup fingerprint\n' "$(basename "$f")"; exit 1; }
 done
 if [[ $WHAT == ods ]]; then journal RESTORED_ODS "$(tr ' ' ',' <<< "$selected" | sed 's/^,//')"; else journal RESTORED_MARTS "$(tr ' ' ',' <<< "$selected" | sed 's/^,//')"; fi
 printf 'pjm-legacy-restore: OK %s restored and fingerprints match: %s\n' "$WHAT" "$(tr '\n' ' ' <<< "$selected")"
}

committed_or_stop() {
 if [[ -f $JOURNAL ]] && awk -F '\t' '$2 == "RETIRED" { f = 1 } END { exit !f }' "$JOURNAL"; then return 0; fi
 echo 'STOP: this evidence directory has no committed retire; run retire (or status) first'; exit 1
}

run_verify_import() {
 committed_or_stop
 classify "$RUN/now.tsv" || { echo "STOP: cannot read the ODS tables; see $RUN/classify.stderr" >&2; exit 2; }
 local t state rows spec=''
 printf 'table\tstate\n' > "$RUN/states.tsv"
 while IFS=$'\t' read -r t _ rows _ dts _ action; do
  if [[ $action == ABSENT ]]; then state=NOT_BUILT; elif [[ $dts == CURRENT ]]; then state=CURRENT; else state=OLD_STRUCTURE; fi
  printf '%s\t%s\n' "$t" "$state" >> "$RUN/states.tsv"
  [[ $state != CURRENT ]] || awk -F '\t' -v t="$t" '$2 == t' "$DIR/private/fingerprints.spec" >> "$RUN/ods.spec"
 done < <(tail -n +2 "$RUN/now.tsv")
 [[ -s $RUN/ods.spec ]] && { fingerprints "$RUN/ods.spec" "$RUN/fp" "$DB" || { echo "STOP: cannot fingerprint the new ODS tables; see $RUN/fp.stderr" >&2; exit 2; }; }
 install -d -m 700 "$DIR/pjm-id-map"
 local old new verdict stop=0 ofile nfile
 printf 'table\told_rows\tnew_rows\tfile_hash\tbusiness\ttechnical\tverdict\n' > "$DIR/pjm-import-check.tsv"
 while IFS=$'\t' read -r t state; do
  [[ $t != table ]] || continue
  if [[ $state != CURRENT ]]; then
   printf '%s\t-\t-\t-\t-\t-\t%s\n' "$t" "$state" >> "$DIR/pjm-import-check.tsv"; stop=1; continue
  fi
  old=$DIR/private/fingerprints/$t.business.tsv; new=$RUN/fp/$t.business.tsv
  verdict=$(awk -F '\t' -v oldf="$old" '
   BEGIN { while ((getline l < oldf) > 0) { split(l, f, "\t"); o[f[1]] = f[2]; on += f[2]; ok++ } }
   { n[$1] = $2; nn += $2; nk++ }
   END {
    if (on == 0 && nn == 0) { print 0 "\t" 0 "\tSAME"; exit }
    if (on == 0) { print on "\t" nn "\tNEW_CONTENT"; exit }
    if (nn == 0) { print on "\t" nn "\tNOT_IMPORTED"; exit }
    same = (ok == nk); k = 0; mult = (ok == nk)
    for (h in o) { if (!(h in n) || n[h] != o[h]) same = 0; if (!(h in n) || n[h] % o[h]) mult = 0; else if (k == 0) k = n[h] / o[h]; else if (n[h] / o[h] != k) mult = 0 }
    print on "\t" nn "\t" (same ? "SAME" : (mult && k > 1) ? "DUPLICATED" : "DIFF") }' "$new")
  local orows=${verdict%%$'\t'*} rest=${verdict#*$'\t'}; local nrows=${rest%%$'\t'*} business=${rest#*$'\t'}
  local filev=- technical=-
  ofile=$DIR/private/fingerprints/$t.files.tsv; nfile=$RUN/fp/$t.files.tsv
  if [[ -s $ofile ]]; then
   if [[ -s $nfile ]] && cmp -s <(cut -f1 "$ofile" | sort -u) <(cut -f1 "$nfile" | sort -u); then filev=SAME; else filev=FILE_CHANGED; fi
  fi
  if [[ -s $DIR/private/fingerprints/$t.rows.tsv ]]; then
   if cmp -s "$DIR/private/fingerprints/$t.rows.tsv" "$RUN/fp/$t.rows.tsv"; then
    technical=SAME
    join -t $'\t' <(awk -F '\t' '{ print $1 "|" $2 "\t" $3 }' "$DIR/private/fingerprints/$t.ids.tsv" | sort) \
                  <(awk -F '\t' '{ print $1 "|" $2 "\t" $3 }' "$RUN/fp/$t.ids.tsv" | sort) \
     | awk -F '\t' -v OFS='\t' 'BEGIN { print "sheet", "row_number", "old_id", "new_id" } { split($1, k, "|"); print k[1], k[2], $2, $3 }' > "$DIR/pjm-id-map/$t.tsv"
   else technical=DIFF; fi
  fi
  if [[ $business == SAME && $filev != FILE_CHANGED && $technical != DIFF ]]; then verdict=SAME
  elif [[ $business == NEW_CONTENT || $business == NOT_IMPORTED || $business == DUPLICATED ]]; then verdict=$business
  elif [[ $filev == FILE_CHANGED ]]; then verdict=FILE_CHANGED
  else verdict=DIFF; fi
  [[ $verdict == SAME || $verdict == NEW_CONTENT ]] || stop=1
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$t" "$orows" "$nrows" "$filev" "$business" "$technical" "$verdict" >> "$DIR/pjm-import-check.tsv"
 done < "$RUN/states.tsv"
 column -t -s $'\t' "$DIR/pjm-import-check.tsv" 2>/dev/null || cat "$DIR/pjm-import-check.tsv"
 local summary
 summary="pjm-import-check: $( ((stop)) && echo STOP || echo PASS) $(awk -F '\t' 'NR > 1 { c[$7]++ } END { for (v in c) printf "%s=%d ", tolower(v), c[v] }' "$DIR/pjm-import-check.tsv")"
 printf '%s\n' "$summary" | tee "$DIR/pjm-import-check.txt"
 journal VERIFY_IMPORT "$summary"
 if ((stop)); then
  awk -F '\t' 'NR > 1 {
   if ($7 == "DUPLICATED") printf "STOP: %s was imported more than once; clear it with the ingestion rollback (level 1) and import its file once\n", $1
   else if ($7 == "NOT_IMPORTED") printf "STOP: %s had rows before but is empty; import its original Excel file\n", $1
   else if ($7 == "NOT_BUILT") printf "STOP: %s does not exist; build the ODS model on the platform first\n", $1
   else if ($7 == "OLD_STRUCTURE") printf "STOP: %s still has the 06patch structure (restored?); it was not rebuilt from the package\n", $1
   else if ($7 == "FILE_CHANGED") printf "STOP: %s was imported from another file than before; the row-by-row comparison does not apply\n", $1
   else if ($7 == "DIFF") printf "STOP: %s differs from the rows before retire (same file); compare its fingerprints\n", $1 }' "$DIR/pjm-import-check.tsv"
  exit 1
 fi
 echo 'Next: build the downstream dwd/dws/ads models, then run verify-build.'
}

run_verify_build() {
 committed_or_stop
 # Build dates of the dwd tables now; the old ones are in private/asof.tsv from check.
 {
  printf "BEGIN READ ONLY;\n"
  awk -F '\t' '$3 == "t" { printf "SELECT '\''A'\'', '\''%s'\'', CASE WHEN to_regclass('\''public.\"%s\"'\'') IS NULL THEN NULL ELSE (xpath('\''/row/d/text()'\'', query_to_xml('\''SELECT CASE WHEN count(*) = 0 THEN current_date WHEN min(etl_time)::date = max(etl_time)::date THEN min(etl_time)::date END AS d FROM public.\"%s\"'\'', false, true, '\'''\'')))[1]::text END;\n", $1, $1, $1 }' "$WORK/meta.tsv"
  awk -F '\t' '{ printf "SELECT '\''E'\'', '\''%s'\'', CASE WHEN to_regclass('\''public.\"%s\"'\'') IS NULL THEN '\''-'\'' ELSE (xpath('\''/row/n/text()'\'', query_to_xml('\''SELECT count(*) AS n FROM public.\"%s\"'\'', false, true, '\'''\'')))[1]::text END;\n", $1, $1, $1 }' "$WORK/meta.tsv"
  printf 'ROLLBACK;\n'
 } > "$RUN/now.sql"
 psql_db "$DB" < "$RUN/now.sql" > "$RUN/now.out" 2> "$RUN/now.stderr" || { echo "STOP: cannot read the PJM tables; see $RUN/now.stderr" >&2; exit 2; }
 awk -F '|' '$1 == "A" && $3 != "" { print $2 "\t" $3 }' "$RUN/now.out" > "$RUN/asof-now.tsv"
 local stop=0 name layer timed asof deps columns before now inv fidelity business verdict
 printf 'model\tlayer\trows_before\trows_now\tbuild\tbusiness_as_before\tverdict\n' > "$DIR/pjm-build-check.tsv"
 while IFS=$'\t' read -r name layer timed asof deps columns; do
  now=$(awk -F '|' -v m="$name" '$1 == "E" && $2 == m { print $3 }' "$RUN/now.out")
  inv=$(awk -F '\t' -v m="$name" '$1 == m { print $2 "\t" $3 }' "$DIR/pjm-inventory.tsv")
  before=${inv#*$'\t'}; [[ -n $inv ]] || before=-
  fidelity=-; business=-
  if [[ $now == - ]]; then
   if [[ -n $inv ]]; then verdict=LOST; stop=1; else verdict=NOT_BUILT; fi
  elif [[ -n $inv && $before != 0 && $now == 0 ]]; then verdict=EMPTY_AFTER_BUILD; stop=1
  else
   if reconcile_model "$name" "$deps" "$columns" "$RUN/asof-now.tsv" "$RUN/$name.build"; then
    IFS='|' read -r _ _ n o a b _ <<< "$LINE"; [[ $a == 0 && $b == 0 && $n == "$o" ]] && fidelity=SAME || fidelity=DIFF
   else fidelity=ERROR; fi
   if [[ -n $inv && ${inv%%$'\t'*} == r && -f $DIR/private/fingerprints/$name.business.tsv ]]; then
    if business_fingerprint "$name" "$deps" "$columns" "$DIR/private/asof.tsv" "$RUN/$name.business.tsv"; then
     cmp -s "$RUN/$name.business.tsv" "$DIR/private/fingerprints/$name.business.tsv" && business=SAME || business=DIFF
    else business=ERROR; fi
   fi
   if [[ $fidelity != SAME ]]; then verdict=DIFF_BUILD; stop=1
   elif [[ $business == DIFF || $business == ERROR ]]; then verdict=DIFF_BUSINESS; stop=1
   elif [[ -z $inv ]]; then verdict=NEW_MODEL
   else verdict=SAME; fi
  fi
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$name" "$layer" "$before" "$now" "$fidelity" "$business" "$verdict" >> "$DIR/pjm-build-check.tsv"
 done < "$WORK/meta.tsv"
 local summary
 summary="pjm-build-check: $( ((stop)) && echo STOP || echo PASS) $(awk -F '\t' 'NR > 1 { c[$7]++ } END { for (v in c) printf "%s=%d ", tolower(v), c[v] }' "$DIR/pjm-build-check.tsv")"
 awk -F '\t' 'NR > 1 && $7 != "SAME" && $7 != "NOT_BUILT"' "$DIR/pjm-build-check.tsv" | column -t -s $'\t' 2>/dev/null || true
 printf '%s\n' "$summary" | tee "$DIR/pjm-build-check.txt"
 journal VERIFY_BUILD "$summary"
 if ((stop)); then
  echo "STOP: see $DIR/pjm-build-check.tsv. LOST/EMPTY_AFTER_BUILD: import the ODS data and rebuild, or put the old table back with restore --marts --tables=<model>. DIFF_*: compare private/verify-build-*/<model>.* before using the screens."
  exit 1
 fi
 echo 'Next: check the 8 screens against the screenshots taken before the rebuild; budget and risk components show data for the first time.'
}

case $MODE in
check) run_check;;
preview) run_preview;;
retire) run_retire;;
status) run_status;;
restore) run_restore;;
verify-import) run_verify_import;;
verify-build) run_verify_build;;
esac
