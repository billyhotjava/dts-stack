#!/usr/bin/env bash
# Step 07: start dts-ingestion, then dts-platform, each alone, and wait while they migrate.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/07-start.sh --run DIR
Starts dts-ingestion and, once it is healthy, dts-platform (docker-compose up --no-deps), each after
checking the Liquibase lock (a stale one is released only with zero clients and the same lock row).
While a service starts, the last changeset and the working SQL are shown every 30 seconds; the
run's --timeout counts from the last progress, 12 times that is the limit.
A service that is already healthy on the expected image is skipped, so after a failure only what is
left is started again. A failed start stops that container and shows the failed changeset and the
innermost cause from its log; fix it and rerun this step.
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
require_done 06-resume
if [[ -n ${LEGACY_DOMAIN_IDS:-} ]]; then
 sha256sum --quiet -c "$RUN/domain-source.sha256" || { echo 'STOP: legacy-domain source evidence changed since step 01' >&2; exit 2; }
fi
begin_step 'Start ingestion, then platform' changes
resolve_pg
STAGE=images
printf '[07] Start ingestion, then platform; verify health and pinned image IDs.\n'
while IFS=$'\t' read -r SERVICE REF IMAGE_ID; do
 [[ $(docker image inspect "$REF" --format '{{.Id}}') == "$IMAGE_ID" ]] || { echo "STOP: image tag $REF changed for $SERVICE since step 01; start a new run with 01-check.sh" >&2; exit 1; }
done < "$RUN/images.tsv"
STAGE=start-target-services
for SERVICE in dts-ingestion dts-platform; do
 EXPECTED=$(awk -F '\t' -v s="$SERVICE" '$1==s{print $3}' "$RUN/images.tsv")
 CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
 if [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ && $(ready_state "$CID") == 'running healthy' && $(docker inspect "$CID" --format '{{.Image}}') == "$EXPECTED" ]]; then
  note "$SERVICE already healthy on ${EXPECTED:7:12}; not started again"
  continue
 fi
 # Checked before every start: a healthy ingestion does not prove the lock free, and a client may reconnect.
 LOGF=''
 release_stale_lock "before starting $SERVICE"
 SEEN=$(migration_probe '' 2>> "$RUN/private/probe.stderr" | awk -F '|' '$1 == "L" { print $2 }' || true); FROM=$SEEN; T0=$SECONDS; PFAILS=0
 (cd "$TARGET"; "${COMPOSE[@]}" up -d --no-deps --no-build "$SERVICE") > "$RUN/$SERVICE.start.log" 2>&1
 CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
 [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo "STOP: missing container $SERVICE" >&2; exit 1; }
 [[ $(docker inspect "$CID" --format '{{.Image}}') == "$EXPECTED" ]] || { echo "STOP: unexpected runtime image for $SERVICE" >&2; exit 1; }
 read -r STARTED RESTARTS IPS <<< "$(docker inspect "$CID" --format '{{.State.StartedAt}} {{.RestartCount}} {{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}')"
 END=$((SECONDS+WAIT)); LIMIT=$((SECONDS+12*WAIT)); READY=no; WHY="no migration progress for ${WAIT}s"; REPORT=$SECONDS
 while (( SECONDS < END )); do
  STATE=$(docker inspect "$CID" --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.State.StartedAt}} {{.RestartCount}}')
  case "$STATE" in
  'running healthy '*) READY=yes; break ;;
  'exited '*|'dead '*) WHY=failed; break ;;
  'running none '*) WHY='it has no health check'; break ;;
  esac
  [[ ${STATE#* * } == "$STARTED $RESTARTS" ]] || { WHY=failed; break; }
  # Progress is only shown and extends the wait; a failed probe (busy PG, timeout) is counted, not fatal.
  PROBE=$(migration_probe "$IPS" 2>> "$RUN/private/probe.stderr") || { PROBE=''; PFAILS=$((PFAILS + 1)); }
  NOW=$(awk -F '|' '$1 == "L" { print $2 }' <<< "$PROBE")
  if [[ -n $NOW && $NOW != "$SEEN" ]] || dts_migration_busy "$PROBE"; then END=$((SECONDS+WAIT)); fi
  (( END <= LIMIT )) || { END=$LIMIT; WHY="still starting after the $((12*WAIT))s limit"; }
  SEEN=${NOW:-$SEEN}
  if (( SECONDS >= REPORT )); then
   REPORT=$((SECONDS+30))
   printf '  %s starting (%s): last changeset #%s %s%s\n' "$SERVICE" "${STATE% * *}" "${NOW:-?}" "$(awk -F '|' '$1 == "L" { print $3 }' <<< "$PROBE")" \
    "$( ((PFAILS)) && printf ' (%s progress probes failed, see private/probe.stderr)' "$PFAILS")"
   show_sessions "$PROBE"
  fi
  sleep 3
 done
 # Only this start's output; older restart-loop failures in the same container would mislead.
 docker logs --timestamps --since "$STARTED" "$CID" > "$RUN/$SERVICE.log" 2>&1 || true
 if [[ $READY != yes && $WHY == failed ]]; then
  EXITED=$(docker inspect "$CID" --format 'exit={{.State.ExitCode}} oom_killed={{.State.OOMKilled}} restarts={{.RestartCount}}' 2>/dev/null || true)
  # Every restart would only wait on the lock the failed start left behind; end the loop first.
  docker stop "$CID" >> "$RUN/stop.log" 2>&1 || true
  release_stale_lock "left by the failed $SERVICE" 2> "$RUN/private/release-after-$SERVICE.txt" \
   || note "liquibase: lock left in place after the failure (private/release-after-$SERVICE.txt); rerunning this step checks it again before starting $SERVICE"
  note "$SERVICE FAILED after $((SECONDS-T0))s ($EXITED); changesets #$FROM -> #${SEEN:-?}; container ${CID:0:12} stopped"
  printf '%s failed during startup. Why, from its log:\n' "$SERVICE" >&2
  awk -f "$FAILURE_AWK" "$RUN/$SERVICE.log" | cut -c1-300 | sed 's/^/  /' >&2
  echo "STOP: $SERVICE failed during startup and was stopped; fix the reason above, then rerun this step. Full log: $RUN/$SERVICE.log" >&2
  exit 1
 elif [[ $READY != yes ]]; then
  note "$SERVICE NOT HEALTHY after $((SECONDS-T0))s: $WHY; changesets #$FROM -> #${SEEN:-?}; container ${CID:0:12} left running"
  show_sessions "$(migration_probe "$IPS" 2>> "$RUN/private/probe.stderr")" >&2
  echo "STOP: $SERVICE is not healthy: $WHY; full log: $RUN/$SERVICE.log. Do not restart it while a migration session is listed above: an interrupted migration leaves the Liquibase lock held. Rerun this step once it is healthy (it is then skipped) or after it fails." >&2
  exit 1
 fi
 printf '%s\thealthy\n' "$SERVICE" >> "$RUN/runtime.tsv"
 note "$SERVICE healthy after $((SECONDS-T0))s; changesets #$FROM -> #$(migration_probe '' 2>> "$RUN/private/probe.stderr" | awk -F '|' '$1 == "L" { print $2 }'); container ${CID:0:12}$( ((PFAILS)) && printf '; %s progress probes failed' "$PFAILS")"
done
if [[ -n ${LEGACY_DOMAIN_IDS:-} ]]; then
 STAGE=legacy-domains
 N=1; DOMAIN_OUT=$RUN/legacy-domains
 while [[ -e $DOMAIN_OUT ]]; do N=$((N+1)); DOMAIN_OUT=$RUN/legacy-domains-$N; done
 bash "$V3/lib/legacy-domain-retirement.sh" apply "$PG" dts_platform "$LEGACY_DOMAIN_IDS" "$DOMAIN_OUT"
 note "legacy domains: explicit 06patch IDs archived; current IDs/references retained; $DOMAIN_OUT"
fi
STAGE=done
