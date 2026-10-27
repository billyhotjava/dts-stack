#!/usr/bin/env bash
# Step 09: start the services that wait on ingestion/platform (e.g. dts-platform-webapp), compare once more,
# and check screen snapshots, deferring known per-screen source-configuration failures.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/09-dependents.sh --run DIR
Starts, in dependency order, the services that wait on dts-ingestion/dts-platform (Airflow aside, see
10-airflow.sh) and waits until each is ready. Then compares the preservation inventories with the
step 03 baseline once more; with everything running, users and background jobs may have changed
screens or users, so a difference is a WARN for the acceptance, not a failure. Last, it waits up to
--classification-wait (step 01, default 600s) for v2.2.3 to derive screen snapshots. Known per-screen
unresolved-source configuration failures are listed in screen-classification-failures.tsv for
individual repair; the step continues while these screens stay unavailable. System failures, stale
snapshots and unfinished catalog migrations still stop the step. Can be rerun.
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
STAGE=classification-check; LOGF=$RUN/private/classification.stderr
printf '[09] Screen classification snapshots (waits up to %ss for the v2.2.3 background migration).\n' "${CLASS_WAIT:-600}"
if dts_classification_check "$PG" "$RUN" "${CLASS_WAIT:-600}" continue-unresolved; then
 if [[ -s "$RUN/screen-classification-failures.tsv" ]]; then
  note "classification: completed with screen exceptions; see screen-classification-failures.tsv"
 else
  note "classification: every screen has a snapshot"
 fi
else
 note "classification: NOT READY, see screen-classification.tsv"
 echo "STOP: the services run and the databases are upgraded, but screens are hidden (see above). Rerun this step once a build with the legacy-screen fix runs, or record a decision with mark-done.sh." >&2
 exit 1
fi
STAGE=done
