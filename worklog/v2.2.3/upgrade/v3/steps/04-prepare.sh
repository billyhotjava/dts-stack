#!/usr/bin/env bash
# Step 04: release a stale Liquibase lock, archive and clear the retired metadata, repair an interrupted index.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/04-prepare.sh --run DIR --yes
Changes the database. With only PG running and nothing connected to dts_platform:
  - releases a stale Liquibase lock (same lock row, zero clients, in one transaction);
  - archives into a dts_v223_retire_<time> schema and clears the old modeling data, asset references
    and dbt selectors that v2.2.3 refuses to start with (all old models with --drop-old-models from
    step 01), in one transaction;
  - puts back the index state an interrupted platform 20260815-01 leaves behind.
The rollback point is the step 03 backup (when step 03 was recorded by hand, the retirement dumps
dts_platform first). Rerunning is safe: what is already archived is not archived again.
--yes confirms the database is a copy for the upgrade and the old models are no longer used.
HELP
 exit 0
fi
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
RUN_ARG=''; YES=no
while (( $# )); do
 case "$1" in
 --run) [[ $# -ge 2 ]] || { echo 'STOP: missing value for --run' >&2; exit 2; }; RUN_ARG=$2; shift 2 ;;
 --yes) YES=yes; shift ;;
 *) echo "STOP: unknown option: $1 (see --help)" >&2; exit 2 ;;
 esac
done
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
[[ $YES == yes ]] || { echo 'STOP: 04-prepare.sh changes the database; add --yes' >&2; exit 2; }
load_run "$RUN_ARG"
require_done 03-backup
begin_step 'Release a stale lock, archive old modeling data, repair an interrupted index' changes
resolve_pg
DROP_MODELS=(); [[ $DROP == no ]] || DROP_MODELS=(--drop-old-models)
STAGE=only-pg; LOGF=$RUN/stop.log
AGAIN=$(stop_non_pg) || exit 1
[[ -z ${AGAIN// } ]] || printf 'WARN: came back and stopped again:%s\n' "$AGAIN" | tee -a "$RUN/advisories.txt"
if ((${#DROP_MODELS[@]})); then
 printf '[04] Archive legacy metadata, clear retired dbt selectors and drop ALL old modeling data.\n'
else
 printf '[04] Archive supported legacy metadata and clear retired dbt selectors.\n'
fi
STAGE=liquibase-lock; LOGF=''
release_stale_lock "before old-model preparation" || exit 1
STAGE=legacy-prepare
# Each attempt gets its own evidence directory; the retirement refuses to reuse one.
N=1; PREP=$RUN/prepare; while [[ -e $PREP ]]; do N=$((N + 1)); PREP=$RUN/prepare-$N; done
BACKUP_ARG=()
if [[ -s $RUN/pg-cluster.before.sql.gz ]] && (cd "$RUN" && sha256sum --quiet -c backup.sha256 2>/dev/null); then
 BACKUP_ARG=(--cluster-backup="$RUN/pg-cluster.before.sql.gz")
else
 note "no verified step 03 backup in this run: the retirement dumps dts_platform itself first"
fi
LOGF=$PREP.log
bash "$RETIRE" apply "$PG" dts_platform "$PREP" --copied-pg --old-models-unused --yes "${DROP_MODELS[@]}" "${BACKUP_ARG[@]}" 2>&1 | tee "$PREP.log"
{ grep -E '^NOTICE:  (STALE_LIQUIBASE_LOCK|DROPPED|PREPARED|NOOP)' "$PREP.log" || true; } | sed 's/^NOTICE:  //' | while IFS= read -r LINE; do note "prepare: $LINE"; done
# A platform 20260815-01 interrupted between its index statements fails every rerun; put the index back.
STAGE=index-repair; LOGF=$RUN/repair.log
platform_sql < "$REPAIR_SQL" >> "$RUN/repair.log" 2>&1
{ grep '^NOTICE:  REPAIRED' "$RUN/repair.log" || true; } | sed 's/^NOTICE:  //' | sort -u | while IFS= read -r LINE; do note "prepare: $LINE"; done
STAGE=done
