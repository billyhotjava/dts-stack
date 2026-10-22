#!/usr/bin/env bash
# Step 02: check again what must hold before anything changes, then stop every project service except PG.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/02-stop.sh --run DIR --yes
Before changing anything: what dts-platform/dts-ingestion need must run and be ready (it waits up to the
run's --timeout for services still starting), the disk must have room for the backup and the
migrations, and no Liquibase migration may be running (a restart-looping platform/ingestion is
stopped only when it is shown not to hold the lock).
Then stops every project service except PG (platform/ingestion even while restart-looping) and checks
that nothing outside the project is still connected to dts_platform; if something is, the services
that were running are started again and the step stops. --yes confirms a maintenance outage.
Rerunning is safe: the list of services to bring back later only grows.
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
[[ $YES == yes ]] || { echo 'STOP: 02-stop.sh stops the project services; add --yes' >&2; exit 2; }
load_run "$RUN_ARG"
require_done 01-check
begin_step 'Stop project services except PG' changes
resolve_pg
load_graph
STAGE=dependencies
if [[ -s $RUN/running-before.tsv ]]; then
 # An earlier attempt got past this check and may have stopped services already.
 note "rerun of step 02: dependencies were ready before the first attempt; now only reported"
 check_dependencies warn
else
 check_dependencies stop
fi
STAGE=space-check
check_space stop
cp -p "$TARGET/.env" "$TARGET/imgversion.conf" "$RUN/private/"
for FILE in "${FILES[@]}"; do cp --parents -p "$TARGET/$FILE" "$RUN/private/"; done
# What runs now is what steps 06/09/10 bring back. A rerun after a partial stop adds to the lists.
STAGE=inventory
docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT" > "$RUN/private/running-ids.txt"
touch "$RUN/resume-services.txt" "$RUN/held-services.txt"
printf '# %s\n' "$(date '+%F %T')" >> "$RUN/running-before.tsv"
STOP=()
while IFS= read -r CID; do
 [[ -n $CID ]] || continue
 SERVICE=$(docker inspect "$CID" --format '{{index .Config.Labels "com.docker.compose.service"}}')
 [[ $SERVICE =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] && grep -Fxq -- "$SERVICE" "$RUN/services.txt" || { echo 'STOP: running orphan service requires manual review' >&2; exit 1; }
 [[ $(readlink -m -- "$(docker inspect "$CID" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')") == "$TARGET" ]] || { echo 'STOP: mixed deployment paths in Compose project' >&2; exit 1; }
 printf '%s\t%s\n' "$CID" "$SERVICE" >> "$RUN/running-before.tsv"
 [[ $SERVICE != dts-pg ]] || continue
 STOP+=("$SERVICE")
 case "$SERVICE" in
 dts-platform|dts-ingestion) ;;
 dts-airflow-*) grep -Fxq -- "$SERVICE" "$RUN/held-services.txt" || printf '%s\n' "$SERVICE" >> "$RUN/held-services.txt" ;;
 *) grep -Fxq -- "$SERVICE" "$RUN/resume-services.txt" || printf '%s\n' "$SERVICE" >> "$RUN/resume-services.txt" ;;
 esac
done < "$RUN/private/running-ids.txt"
# Targets crash-looping on Liquibase can sit between restarts and be missing from docker ps.
for SERVICE in dts-ingestion dts-platform; do [[ " ${STOP[*]-} " == *" $SERVICE "* ]] || STOP+=("$SERVICE"); done
STAGE=migration-guard; LOGF=$RUN/private/probe.stderr
# Stopping a JVM in the middle of a Liquibase migration leaves the lock held and half-built indexes.
TIPS=$(target_ips)
for ROUND in 1 2 3; do
 PROBE=$(migration_probe "$TIPS")
 LOCK_STATE=$(dts_lock_state "$PROBE")
 HOLDER=$(awk -F '|' '$1=="L"{print $4}' <<< "$PROBE")
 if [[ $LOCK_STATE == ACTIVE ]]; then
  printf '%s\n' "$PROBE" > "$RUN/migration-running.txt"; show_sessions "$PROBE" >&2
  echo "STOP: a platform/ingestion Liquibase migration is running (lock held by $HOLDER); nothing was changed. Do not stop, restart or remove that container: wait until it finishes or fails (diagnose.sh shows its progress), then rerun this step." >&2
  exit 1
 fi
 [[ $LOCK_STATE != FREE && $LOCK_STATE != STALE ]] || break
 sleep 1
done
if [[ $LOCK_STATE == WAITING || $LOCK_STATE == UNKNOWN ]]; then
 HRC=0; holder_not_running "$PROBE" || HRC=$?
 if ((HRC)); then printf '%s\n' "$PROBE" > "$RUN/migration-unknown.txt"; show_sessions "$PROBE" >&2; holder_stop "$HRC"; exit 1; fi
fi
STAGE=stop; LOGF=$RUN/stop.log
printf '[02] Stop project services except PG; temporarily interrupt access.\n'
(cd "$TARGET"; "${COMPOSE[@]}" stop "${STOP[@]}") >> "$RUN/stop.log" 2>&1
for SERVICE in dts-ingestion dts-platform; do
 for CID in $(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE"); do
  [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo "STOP: unexpected container id for $SERVICE" >&2; exit 1; }
  docker stop "$CID" >> "$RUN/stop.log" 2>&1
  case "$(docker inspect "$CID" --format '{{.State.Status}}')" in running*|restarting*|paused*) echo "STOP: $SERVICE is still running or restarting" >&2; exit 1;; esac
 done
done
AGAIN=$(stop_non_pg) || exit 1
[[ -z ${AGAIN// } ]] || printf 'WARN: stopped again after compose stop:%s\n' "$AGAIN" | tee -a "$RUN/advisories.txt"
note "stopped: ${STOP[*]}"
STAGE=outside-clients; LOGF=$RUN/private/probe.stderr
CLIENTS=$(outside_clients)
if [[ -n $CLIENTS ]]; then
 printf '%s\n' "$CLIENTS" > "$RUN/outside-clients.txt"
 show_clients "$CLIENTS" >&2
 # Nothing has changed yet: bring back what was running, except the two targets.
 mapfile -t BACK < <(cat "$RUN/resume-services.txt" "$RUN/held-services.txt")
 if ((${#BACK[@]})); then (cd "$TARGET"; "${COMPOSE[@]}" start "${BACK[@]}") >> "$RUN/resume.log" 2>&1 || true; fi
 echo "STOP: with the project stopped, these clients are still connected to dts_platform. If one runs dts-platform or dts-ingestion (e.g. in k8s) it competes for the Liquibase lock; stop or disconnect it, then rerun this step. Nothing was changed in the database; the other services were started again, dts-platform and dts-ingestion stay stopped." >&2
 exit 1
fi
STAGE=done
