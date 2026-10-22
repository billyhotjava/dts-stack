#!/usr/bin/env bash
# Step 08 (read-only): check that the three retirement changesets really executed.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/08-verify.sh --run DIR
Read-only. Checks in dts_platform that the retirement changesets 20260801-03 (ingestion), -05 and -07
(platform) are recorded as EXECUTED or RERAN, once each. Can be rerun.
HELP
 exit 0
fi
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
RUN_ARG=''
while (( $# )); do
 case "$1" in
 --run) [[ $# -ge 2 ]] || { echo 'STOP: missing value for --run' >&2; exit 2; }; RUN_ARG=$2; shift 2 ;;
 *) echo "STOP: unknown option: $1 (see --help)" >&2; exit 2 ;;
 esac
done
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
load_run "$RUN_ARG"
require_done 07-start
begin_step 'Verify the retirement changesets'
resolve_pg
STAGE=verify-migrations; LOGF=$RUN/private/migrations.stderr
printf '[08] Verify the three retirement changesets actually executed.\n'
docker exec -i "$PG" sh -c 'exec psql -X -At -F "|" -U "$POSTGRES_USER" -d dts_platform -v ON_ERROR_STOP=1' > "$RUN/migrations.tsv" 2> "$RUN/private/migrations.stderr" <<'SQL'
SELECT id,exectype FROM public.databasechangelog WHERE author='codex' AND id IN (
'20260801-03-retire-ingestion-task-direct-dbt',
'20260801-05-retire-modeling-plan-version-review',
'20260801-07-retire-legacy-modeling-plan-sql-model') ORDER BY id;
SQL
while IFS='|' read -r ID KIND; do note "migration $ID: $KIND"; done < "$RUN/migrations.tsv"
awk -F '|' 'NF!=2 || ($2!="EXECUTED" && $2!="RERAN") {bad=1} {seen[$1]++;n++} END {if(n!=3)bad=1;for(k in seen)if(seen[k]!=1)bad=1;exit bad}' "$RUN/migrations.tsv" || { echo "STOP: retirement migration verification failed; see $RUN/migrations.tsv" >&2; exit 1; }
STAGE=done
