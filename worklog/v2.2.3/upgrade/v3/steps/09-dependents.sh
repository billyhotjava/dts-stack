#!/usr/bin/env bash
# Step 09: start the services that wait on ingestion/platform (e.g. dts-platform-webapp), then compare once more.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/09-dependents.sh --run DIR
Starts, in dependency order, the services that wait on dts-ingestion/dts-platform (Airflow aside, see
10-airflow.sh) and waits until each is ready. Then compares the preservation inventories with the
step 03 baseline once more; with everything running, users and background jobs may have changed
screens or users, so a difference is a WARN for the acceptance, not a failure. Can be rerun.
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
require_done 08-verify
begin_step 'Start the services that wait on ingestion/platform' changes
resolve_pg
load_graph
STAGE=start-dependents; LOGF=$RUN/dependents.start.log
printf '[09] Start services that wait on ingestion/platform; Airflow is step 10.\n'
: > "$RUN/dependents.tsv"
PENDING=()
for SERVICE in "${!LATER[@]}"; do [[ $SERVICE == dts-ingestion || $SERVICE == dts-platform ]] || PENDING+=("$SERVICE"); done
while ((${#PENDING[@]})); do
 NEXT=(); ORDERED=no
 for SERVICE in "${PENDING[@]}"; do
  BLOCKED=no
  for DEP in ${WAITS[$SERVICE]-}; do for OTHER in "${PENDING[@]}"; do [[ $OTHER != "$DEP" ]] || BLOCKED=yes; done; done
  if [[ $BLOCKED == yes ]]; then NEXT+=("$SERVICE"); continue; fi
  ORDERED=yes
  CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
  if [[ -z $CID ]] || [[ $(docker inspect "$CID" --format '{{.State.Status}}') != running* ]]; then
   (cd "$TARGET"; "${COMPOSE[@]}" up -d --no-deps --no-build "$SERVICE") >> "$RUN/dependents.start.log" 2>&1
  fi
  STATE=$(wait_ready "$SERVICE") || { echo "STOP: dependent service $SERVICE is not ready ($STATE); see $RUN/dependents.start.log and docker logs, fix it, then rerun this step" >&2; exit 1; }
  printf '%s\tready\n' "$SERVICE" >> "$RUN/dependents.tsv"
  note "$SERVICE ready"
 done
 [[ $ORDERED == yes ]] || { echo 'STOP: dependency cycle among dependent services' >&2; exit 1; }
 PENDING=("${NEXT[@]}")
done
STAGE=final-preservation; LOGF=''
if [[ ! -f $RUN/before/SHA256SUMS ]]; then
 printf 'WARN preservation: no step 03 inventories in this run, so screens and users were not compared after startup; check them during the acceptance.\n' | tee -a "$RUN/advisories.txt"
else
 N=1; AFTER_DIR=$RUN/after-startup; CMP=$RUN/comparison-startup
 while [[ -e $AFTER_DIR || -e $CMP ]]; do N=$((N + 1)); AFTER_DIR=$RUN/after-startup-$N; CMP=$RUN/comparison-startup-$N; done
 if bash "$CAPTURE" after "$PG" "$AFTER_DIR" --writes-frozen > "$AFTER_DIR.log" 2>&1 \
  && bash "$COMPARE" "$RUN/before" "$AFTER_DIR" "$CMP" > "$CMP.log" 2>&1; then
  note "preservation after startup: screens, users and identities unchanged"
 else
  printf 'WARN preservation: with the services running, screens, users or identities no longer match the backup (or could not be read); check %s.log during the acceptance.\n' "$CMP" | tee -a "$RUN/advisories.txt"
  note "preservation after startup: DIFFERENT or unreadable, see ${CMP##*/}.log"
 fi
fi
STAGE=done
