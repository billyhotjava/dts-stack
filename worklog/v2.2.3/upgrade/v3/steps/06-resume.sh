#!/usr/bin/env bash
# Step 06: start again the services step 02 stopped (Airflow aside), and wait for what platform/ingestion need.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/06-resume.sh --run DIR
Starts the services that ran before step 02 (except dts-platform, dts-ingestion and Airflow) and any
service dts-platform/dts-ingestion need that is not running, then waits until those needed services
are ready (up to the run's --timeout). Other services that do not come back are reported, not fatal;
a one-off task that ran to completion (exit 0) counts as finished. Can be rerun.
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
require_done 05-compare
begin_step 'Start the other services again' changes
resolve_pg
load_graph
STAGE=resume-dependencies; LOGF=$RUN/resume.log
printf '[06] Start the services that ran before step 02 (Airflow stays stopped).\n'
mapfile -t RESUME < <(grep -v '^#' "$RUN/resume-services.txt" 2>/dev/null || true)
START=("${RESUME[@]}"); CREATE=()
for DEP in $(printf '%s\n' "${!NEEDS[@]}" | sort); do
 [[ " ${START[*]-} " != *" $DEP "* ]] || continue
 CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$DEP")
 if [[ -z $CID ]]; then CREATE+=("$DEP")
 elif [[ $(docker inspect "$CID" --format '{{.State.Status}}') != running ]]; then START+=("$DEP"); fi
done
if ((${#START[@]})); then (cd "$TARGET"; "${COMPOSE[@]}" start "${START[@]}") >> "$RUN/resume.log" 2>&1; fi
if ((${#CREATE[@]})); then (cd "$TARGET"; "${COMPOSE[@]}" up -d --no-deps --no-build "${CREATE[@]}") >> "$RUN/resume.log" 2>&1; fi
for DEP in $(printf '%s\n' "${!NEEDS[@]}" | sort); do
 STATE=$(wait_ready "$DEP") || { echo "STOP: dependency $DEP is not ready ($STATE); see $RUN/resume.log and docker logs. Fix it, then rerun this step." >&2; exit 1; }
done
for SERVICE in "${RESUME[@]}"; do
 [[ -z ${NEEDS[$SERVICE]-} ]] || continue
 CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
 STATE=missing
 [[ ! $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || STATE=$(docker inspect "$CID" --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.State.ExitCode}}')
 case "$STATE" in
 'running healthy '*|'running none '*|'running starting '*) ;;
 'exited '*' 0') note "$SERVICE finished (a one-off task, exit 0)" ;;
 *) printf 'WARN services: %s is %s after the restart; dts-platform/dts-ingestion do not need it, so the steps go on. Check it with docker logs.\n' "$SERVICE" "$STATE" | tee -a "$RUN/advisories.txt" ;;
 esac
done
note "resumed: ${START[*]-}${CREATE[*]:+ (created: ${CREATE[*]})}"
STAGE=done
