#!/usr/bin/env bash
# Shared by steps/NN-*.sh, the step-by-step form of fix-platform-ingestion.sh apply. 01-check.sh makes a
# run directory; every later step works on it (--run DIR), records what it did and can be rerun. A step
# finished by hand is recorded with mark-done.sh, so the next step can go on.
set -euo pipefail
umask 077
export LC_ALL=C
(( BASH_VERSINFO[0] > 4 || (BASH_VERSINFO[0] == 4 && BASH_VERSINFO[1] >= 4) )) || { echo 'STOP: Bash 4.4+ required; use bash, not sh' >&2; exit 2; }
STEPS_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
V3=$(dirname -- "$STEPS_DIR")
RETIRE="$V3/lib/legacy-model-retirement.sh"
CAPTURE="$V3/lib/capture-preservation.sh"
COMPARE="$V3/lib/compare-preservation.sh"
PROBE_SQL="$V3/sql/migration-probe.sql"
REPAIR_SQL="$V3/sql/liquibase-repair.sql"
RELEASE_SQL="$V3/sql/release-stale-lock.sql"
STATE_LIB="$V3/lib/migration-state.sh"
CONSOLE_LIB="$V3/lib/console.sh"
FAILURE_AWK="$V3/lib/startup-failure.awk"
CLASSIFY_LIB="$V3/lib/classification-check.sh"
for FILE in "$RETIRE" "$CAPTURE" "$COMPARE" "$PROBE_SQL" "$REPAIR_SQL" "$RELEASE_SQL" "$STATE_LIB" "$CONSOLE_LIB" "$FAILURE_AWK" "$CLASSIFY_LIB" "$V3"/sql/{screen-inventory-tsv,admin-inventory-tsv,keycloak-inventory-tsv,analytics-dependencies,keycloak-extras,screen-classification-check,catalog-classification-check}.sql; do
 [[ -f $FILE && ! -L $FILE ]] || { echo "STOP: incomplete v3 directory; missing $FILE." >&2; exit 2; }
done
for TOOL in docker awk sort sha256sum gzip readlink install date cp cut cmp grep sleep df mkdir rmdir mv dirname bash diff tee xargs sed timeout stat du; do
 command -v "$TOOL" >/dev/null || { echo "STOP: missing offline command: $TOOL" >&2; exit 2; }
done
source "$STATE_LIB" || exit 2
source "$CONSOLE_LIB" || exit 2
source "$CLASSIFY_LIB" || exit 2

STEP_NAMES=(01-check 02-stop 03-backup 04-prepare 05-compare 06-resume 07-start 08-verify 09-dependents 10-airflow)
LOCK_PARENT=/data/dts-upgrade-evidence/fix-platform-ingestion-locks
RUN=''; OUT=''; STEP=''; STAGE=''; LOGF=''; LOCK=''; PROGRESS_PID=''; TEE=''

canonical() { [[ $1 == /* && $1 != / && $1 != *$'\n'* && $1 != *$'\t'* && $(readlink -m -- "$1") == "$1" ]]; }
# The step after $1, or nothing after the last one.
next_step() { local i; for i in "${!STEP_NAMES[@]}"; do [[ ${STEP_NAMES[$i]} != "$1" ]] || { echo "${STEP_NAMES[$((i + 1))]:-}"; return; }; done; }
step_command() {
 local file
 case "$1" in
 01-check)
  printf 'bash %s/01-check.sh --target %s --project %s --output %s --timeout %s --classification-wait %s' "$STEPS_DIR" "$TARGET" "$PROJECT" "$ROOT_OUT" "$WAIT" "${CLASS_WAIT:-600}"
  for file in "${FILES[@]}"; do printf ' --compose-file %s' "$file"; done
  [[ $DROP == no ]] || printf ' --drop-old-models'
  [[ $HOLD_AIRFLOW == yes ]] || printf ' --resume-airflow'
  printf '   (makes a new run directory)' ;;
 02-stop|04-prepare) printf 'bash %s/%s.sh --run %s --yes' "$STEPS_DIR" "$1" "$RUN" ;;
 '') printf '(none: the last step is done)' ;;
 *) printf 'bash %s/%s.sh --run %s' "$STEPS_DIR" "$1" "$RUN" ;;
 esac
}

# --run DIR: an existing run directory made by 01-check.sh. Loads its settings (run.env).
load_run() {
 RUN=$1
 canonical "$RUN" && [[ -d $RUN && -f $RUN/run.env && -d $RUN/steps ]] || { echo "STOP: --run must name a run directory made by 01-check.sh: $RUN" >&2; exit 2; }
 source "$RUN/run.env"
 OUT=$RUN
 setup_compose
}
setup_compose() {
 local file
 COMPOSE=(docker-compose)
 if ! command -v docker-compose >/dev/null; then
  docker compose version >/dev/null 2>&1 || { echo 'STOP: offline Compose is unavailable' >&2; exit 2; }
  COMPOSE=(docker compose)
 fi
 COMPOSE+=(-p "$PROJECT" --project-directory "$TARGET")
 for file in "${FILES[@]}"; do
  [[ $file != /* && $file != *..* && -f $TARGET/$file ]] || { echo "STOP: invalid Compose file: $file" >&2; exit 2; }
  COMPOSE+=(-f "$TARGET/$file")
 done
}
# The one running PG container of the deployment, checked again by every step (it may have been recreated).
resolve_pg() {
 PG=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q dts-pg)
 [[ $PG =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo 'STOP: one existing PG container is required; restore PG first' >&2; exit 1; }
 PG=$(docker inspect "$PG" --format '{{.Id}}')
 [[ $(docker inspect "$PG" --format '{{.State.Running}}') == true ]] || { echo 'STOP: PG must be running; start it with Compose (dts-pg only) and rerun this step' >&2; exit 1; }
 [[ $(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project"}}') == "$PROJECT" && $(readlink -m -- "$(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')") == "$TARGET" && $(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.service"}}') == dts-pg ]] || { echo 'STOP: PG project or deployment path mismatch' >&2; exit 1; }
}

# Lines starting with "  > " are the facts to write down on site; summary.txt keeps them too.
note() { printf '  > %s\n' "$*" | tee -a "$OUT/summary.txt"; }
step_done() { [[ -f $RUN/steps/$1.done ]]; }
require_done() {
 step_done "$1" && return 0
 printf 'STOP: step %s is not done for this run. Run it first:\n  %s\nor, if you did it by hand:\n  bash %s/mark-done.sh --run %s --step %s --note "<what you did>"\n' "$1" "$(step_command "$1")" "$STEPS_DIR" "$RUN" "$1" >&2
 exit 2
}
# Starts this step's output: everything shown goes to the terminal (colored), console.log and the step's
# own log; with "changes", the project lock keeps a second step or apply run out meanwhile.
begin_step() {
 local title=$1 changes=${2:-} candidate
 STEP=$(basename -- "$0" .sh); STAGE=$STEP
 install -d -m 700 "$RUN/steps" "$RUN/private"
 STEPLOG=$RUN/steps/$STEP.log
 dts_paint_for 1
 exec 3>&1 4>&2
 exec > >(trap '' INT; tee -a "$RUN/console.log" "$STEPLOG" | dts_highlight) 2>&1
 TEE=$!
 trap 'end_step $?' EXIT
 trap 'exit 130' INT
 trap 'exit 143' TERM
 printf '=== %s  %s  (%s)\n' "$STEP" "$title" "$(date '+%F %T')"
 if [[ $changes == changes ]]; then
  install -d -m 700 "$LOCK_PARENT"
  candidate="$LOCK_PARENT/$(printf '%s\n%s\n' "$TARGET" "$PROJECT" | sha256sum | cut -d ' ' -f1)"
  mkdir -- "$candidate" 2>/dev/null || { echo "STOP: another step or apply run holds the project lock ($candidate). If none is running (it was killed), remove that directory and rerun." >&2; exit 1; }
  LOCK=$candidate
 fi
}
# EXIT trap: records the result, tells what to do next, and lists what needs attention in this step.
end_step() {
 local rc=$1 next
 [[ -z $PROGRESS_PID ]] || kill "$PROGRESS_PID" 2>/dev/null || true
 [[ -z $LOCK ]] || rmdir -- "$LOCK" 2>/dev/null || true
 exec 1>&3 2>&4
 wait "$TEE" 2>/dev/null || true
 {
  if ((rc)); then
   printf 'time=%s exit=%s stage=%s\n' "$(date '+%F %T')" "$rc" "$STAGE" > "$RUN/steps/$STEP.failed"
   if [[ -n $LOGF && -s $LOGF ]]; then printf -- '--- last lines of %s ---\n' "$LOGF"; tail -n 15 -- "$LOGF"; fi
   printf 'FAILED step=%s stage=%s exit=%s; evidence=%s. No automatic database rollback.\n' "$STEP" "$STAGE" "$rc" "$RUN"
   if [[ $STEP == 01-check ]]; then
    printf 'Nothing was changed. After fixing the cause, run 01-check.sh again with the same options (it makes a new run directory).\n'
   else
    printf 'After fixing the cause, run this step again:\n  %s\nor, if you finished it by hand, record that and go on:\n  bash %s/mark-done.sh --run %s --step %s --note "<what you did>"\n' \
     "$(step_command "$STEP")" "$STEPS_DIR" "$RUN" "$STEP"
   fi
  else
   rm -f -- "$RUN/steps/$STEP.failed"
   printf 'time=%s how=script\n' "$(date '+%F %T')" > "$RUN/steps/$STEP.done"
   next=$(next_step "$STEP")
   printf 'STEP %s PASS. Next:\n  %s\n' "$STEP" "$(step_command "$next")"
  fi
 } 2>&1 | tee -a "$RUN/console.log" "$STEPLOG" | dts_highlight >&2
 dts_attention_block "$STEPLOG" " steps/$STEP.log" "$RUN/steps/$STEP.attention.txt" | tee -a "$RUN/console.log" | dts_highlight || true
}

# ---- dependency graph (from depends-on.tsv): LATER = the targets and what waits on them, Airflow aside;
# AFTER = everything that waits on a target; NEEDS = what the targets wait on, transitively.
load_graph() {
 local service dep queue
 declare -gA WAITS=() LATER=([dts-ingestion]=1 [dts-platform]=1) AFTER=([dts-ingestion]=1 [dts-platform]=1) NEEDS=()
 while IFS=$'\t' read -r service dep; do WAITS[$service]+=" $dep"; done < "$RUN/depends-on.tsv"
 grow LATER; grow AFTER
 queue=(); for service in "${!LATER[@]}"; do queue+=(${WAITS[$service]-}); done
 while ((${#queue[@]})); do
  dep=${queue[0]}; queue=("${queue[@]:1}")
  [[ -z ${AFTER[$dep]-} && -z ${NEEDS[$dep]-} && $dep != dts-pg ]] || continue
  NEEDS[$dep]=1; queue+=(${WAITS[$dep]-})
 done
}
grow() {
 local -n SET=$1
 local grown=yes service dep
 while [[ $grown == yes ]]; do
  grown=no
  for service in "${!WAITS[@]}"; do
   [[ -z ${SET[$service]-} && $service != dts-pg && ( $1 == AFTER || $service != dts-airflow-* ) ]] || continue
   for dep in ${WAITS[$service]}; do [[ -z ${SET[$dep]-} ]] || { SET[$service]=1; grown=yes; break; }; done
  done
 done
}

# ---- service state
ready_state() { docker inspect "$1" --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}'; }
# "<service>\t<status> <health>" of every running project container into $1.
record_health() {
 docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT" | while read -r cid; do
  service=$(docker inspect "$cid" --format '{{index .Config.Labels "com.docker.compose.service"}}') && printf '%s\t%s\n' "$service" "$(ready_state "$cid")" || true
 done | sort -u > "$1"
}
# Prints the state of a service once it is running (and healthy, with a health check), waiting up to
# --timeout; returns 1 with the last state when it is unhealthy, exited, missing or still not ready.
wait_ready() {
 local cid end state
 cid=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$1")
 [[ $cid =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo missing; return 1; }
 end=$((SECONDS + WAIT))
 while :; do
  state=$(ready_state "$cid")
  case "$state" in
  'running healthy'|'running none') echo "$state"; return 0 ;;
  'exited '*|'dead '*|'running unhealthy') echo "$state"; return 1 ;;
  esac
  (( SECONDS < end )) || { echo "$state"; return 1; }
  sleep 3
 done
}
# What platform/ingestion need must run and be ready. $1=warn only reports; $1=stop waits for services
# still starting and stops when one is missing or not ready.
check_dependencies() {
 local mode=$1 missing='' notready='' dep state others running
 record_health "$RUN/health-$STEP.tsv"
 running=$(cut -f1 "$RUN/health-$STEP.tsv")
 for dep in $(printf '%s\n' "${!NEEDS[@]}" | sort); do grep -Fxq -- "$dep" <<< "$running" || missing+=" $dep"; done
 if [[ -n $missing ]]; then
  others=$(grep -Fxv -f <(printf '%s\n' "${!AFTER[@]}") "$RUN/services.txt" | xargs)
  printf 'WARN dependencies: not running:%s. The steps start only %s themselves, so start everything else first (this leaves those alone), wait until it is up, then rerun:\n  cd %s && %s up -d %s\n' "$missing" "$(printf '%s\n' "${!LATER[@]}" | sort | xargs)" "$TARGET" "${COMPOSE[*]}" "$others" | tee -a "$RUN/advisories.txt"
  [[ $mode == warn ]] || { echo 'STOP: start the services listed above first; nothing was changed' >&2; exit 1; }
 fi
 for dep in $(printf '%s\n' "${!NEEDS[@]}" | sort); do
  grep -Fxq -- "$dep" <<< "$running" || continue
  if [[ $mode == stop ]]; then state=$(wait_ready "$dep") || notready+=" $dep ($state)"
  else
   state=$(awk -F '\t' -v s="$dep" '$1 == s { print $2 }' "$RUN/health-$STEP.tsv")
   [[ $state == 'running healthy' || $state == 'running none' ]] || notready+=" $dep ($state)"
  fi
 done
 if [[ -n $notready ]]; then
  printf 'WARN dependencies: not ready:%s. dts-platform and dts-ingestion need them; find out why (docker logs <container>) and fix them first.\n' "$notready" | tee -a "$RUN/advisories.txt"
  [[ $mode == warn ]] || { echo 'STOP: a service dts-platform/dts-ingestion need is not ready; nothing was changed' >&2; exit 1; }
 fi
 others=$(awk -F '\t' 'FILENAME == ARGV[1] { skip[$1] = 1; next } !($1 in skip) && $2 !~ /^running (healthy|none)$/ { printf " %s (%s)", $1, $2 }' \
  <(printf '%s\n' dts-pg "${!NEEDS[@]}" "${!AFTER[@]}") "$RUN/health-$STEP.tsv")
 [[ -z $others ]] || printf 'WARN services: not ready:%s. dts-platform and dts-ingestion do not need them; the steps restart them after the cleanup but do not wait for them.\n' "$others" | tee -a "$RUN/advisories.txt"
}

# ---- free disk space for the backup (next to the evidence) and the migrations (PG data). $1=warn|stop.
check_space() {
 local mode=$1 sizes db_total db_platform margin out_free need_out need_pg=0 pg_free=0 pgdir
 mb() { echo $(( $1 / 1048576 )); }
 free_bytes() { df -PB1 -- "$1" | awk 'NR == 2 { print $4 }'; }
 sizes=$(platform_sql <<'SQL'
-- space:sizes
SELECT coalesce(sum(pg_database_size(datname)), 0), pg_database_size('dts_platform') FROM pg_database WHERE datallowconn;
SQL
)
 IFS='|' read -r db_total db_platform <<< "$sizes"
 [[ $db_total =~ ^[0-9]+$ && $db_platform =~ ^[0-9]+$ ]] || { echo "STOP: cannot read the database sizes: $sizes" >&2; exit 1; }
 margin=$((1 << 30)); out_free=$(free_bytes "$RUN")
 pgdir=$(docker inspect "$PG" --format '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{.Source}}{{end}}{{end}}')
 if [[ -d $pgdir && $(stat -c %d -- "$pgdir") != $(stat -c %d -- "$RUN") ]]; then
  need_out=$((db_total + margin)); need_pg=$((db_platform + margin)); pg_free=$(free_bytes "$pgdir")
 else
  need_out=$((db_total + db_platform + margin))
 fi
 note "space: databases $(mb "$db_total") MB (dts_platform $(mb "$db_platform") MB); free at the evidence $(mb "$out_free") MB, needed $(mb "$need_out") MB$( ((need_pg)) && printf '; free at the PG data %s MB, needed %s MB' "$(mb "$pg_free")" "$(mb "$need_pg")")"
 if (( out_free < need_out || pg_free < need_pg )); then
  { printf 'WARN space: not enough free disk space for the backup and the migrations (above). Free space, e.g. evidence directories of earlier runs (keep the oldest backup taken before any change), or use another disk for the evidence. Largest entries under %s:\n' "$ROOT_OUT"
    du -sh -- "$ROOT_OUT"/* 2>/dev/null | sort -h | tail -n 10 | sed 's/^/  /'
  } | tee -a "$RUN/advisories.txt"
  [[ $mode == warn ]] || { echo 'STOP: not enough free disk space; nothing was changed' >&2; exit 1; }
 fi
}

# ---- Liquibase lock and clients (same rules as fix-platform-ingestion.sh; see lib/migration-state.sh)
platform_sql() { dts_pg_query "$PG" "$@"; }
migration_probe() {
 local result rc
 if result=$(platform_sql -v "ips=$1" < "$PROBE_SQL" 2>> "$RUN/private/probe.stderr"); then
  dts_probe_valid "$result" || { echo "STOP: UNKNOWN lock state: incomplete probe; see $RUN/private/probe.stderr" >&2; return 2; }
 else
  rc=$?; echo "STOP: UNKNOWN lock state: SQL probe failed or timed out (exit=$rc); see $RUN/private/probe.stderr" >&2; return "$rc"
 fi
 printf '%s\n' "$result"
}
show_sessions() {
 awk -F '|' 'function rest(k,  i, p) { p = 1; for (i = 1; i < k; i++) p += length($i) + 1; return substr($0, p) }
  $1 == "S" { printf "  database session pid %s %s, wait %s, %ss: %s\n", $2, $3, $4, $5, rest(6) }
  $1 == "B" { printf "    blocked by pid %s (%s, %s, %ss): %s\n", $3, $4, $5, $6, rest(7) }' <<< "$1"
}
project_ips() {
 local ids cid
 ids=$(docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT") || return 1
 for cid in $ids; do
  docker inspect "$cid" --format '{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}|{{index .Config.Labels "com.docker.compose.service"}}' || return 1
 done
}
# The C lines of a probe, each with the project service at that address or "-" (local sockets included).
clients() {
 local map
 map=$(project_ips) || { echo 'STOP: cannot map client containers; ownership is UNKNOWN' >&2; return 1; }
 awk -F '|' 'FILENAME == ARGV[1] {n=split($1,a," ");for(i=1;i<=n;i++)at[a[i]]=$2;next}
  $1=="C" {print $0 "|" ($2 in at ? at[$2] : "-")}' <(printf '%s\n' "$map") - <<< "$1"
}
show_clients() {
 awk -F '|' '{ printf "  client %s (%s) %s: %s sessions, %s active, %s in a transaction (oldest %ss)\n", $2, ($8 == "-" ? "NOT in this project" : $8), $3, $4, $5, $6, $7 }' <<< "$1"
}
target_ips() {
 local service ids cid
 for service in dts-platform dts-ingestion; do
  ids=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$service") || return 1
  for cid in $ids; do
   docker inspect "$cid" --format '{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}' || return 1
  done
 done | tr '\n' ' '
}
holder_container() {
 local host service ids cid
 host=$(awk -F '|' '$1 == "H" { h = $3 } END { sub(/ \(.*/, "", h); print h }' <<< "$1")
 [[ -n $host ]] || return 2
 for service in dts-platform dts-ingestion; do
  ids=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$service") || return 2
  for cid in $ids; do
   [[ $(docker inspect "$cid" --format '{{.State.Running}}') == true ]] || continue
   [[ $(docker inspect "$cid" --format '{{.Config.Hostname}}') == "$host" ]] || continue
   printf '%s %s\n' "$service" "$(docker inspect "$cid" --format '{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}')"
   return 0
  done
 done
 return 1
}
# The lock is held while platform/ingestion run: stopping them is safe only when none of them holds it
# (host name, or the container with the holder's host name only polls the lock). 0 = safe, 3 = working.
holder_not_running() {
 local found service ips verdict rc polls held
 held=$(awk -F '|' '$1 == "H" { print $3 " since " $4 }' <<< "$1")
 found=$(holder_container "$1"); rc=$?
 if ((rc == 1)); then
  note "liquibase: the lock holder ${held%% since *} is no running platform/ingestion container (recreated, removed or elsewhere), so stopping them is safe; a holder still connected elsewhere stops step 02 after the project is stopped"
  return 0
 elif ((rc != 0)); then
  echo "the lock row names no holder ($held), or Docker cannot tell which container carries its host name" >&2
  return 1
 fi
 read -r service ips <<< "$found"
 printf '  %s (%s) carries the host name of the lock holder %s; watching its database sessions for up to %ss to tell a waiter from a migration...\n' "$service" "${ips% }" "$held" "$DTS_WAITER_SECONDS"
 verdict=$(dts_watch_waiter migration_probe "$ips" "$RUN/private/waiter-$service.txt"); rc=$?
 printf '%s\n' "$verdict" > "$RUN/private/waiter-$service.verdict"
 case $rc in
 0) IFS='|' read -r _ _ polls _ <<< "$verdict"
  note "liquibase: $service only waits for the lock (it polled it $polls times, nothing else ran, no changeset was recorded), so the lock was left by its previous run; stopping it is safe"
  return 0 ;;
 3) printf '%s carries the host name of the lock holder %s and is working: %s\n' "$service" "$held" "${verdict#*|}" >&2; return 3 ;;
 4) printf 'the Liquibase lock changed while %s was watched: %s\n' "$service" "${verdict#*|}" >&2 ;;
 2) printf 'cannot read the sessions of %s; see %s/private/probe.stderr\n' "$service" "$RUN" >&2 ;;
 *) printf '%s carries the host name of the lock holder and did not show the lock poll within %ss (%s polls seen)\n' "$service" "$DTS_WAITER_SECONDS" "${verdict#*|}" >&2 ;;
 esac
 return 1
}
holder_stop() {
 if (($1 == 3)); then
  echo "STOP: a platform/ingestion Liquibase migration may be running (above); nothing was changed. Do not stop, restart or remove it: wait until it finishes or fails (diagnose.sh section 5 shows it), then rerun this step." >&2
 else
  printf 'STOP: the Liquibase lock is held and it cannot be shown that the running platform/ingestion only wait for it; nothing was changed. Run diagnose.sh: if section 5 shows a working session, wait. If the log of the service named above ends with "Waiting for changelog lock" or "Could not acquire change log lock", it only waits; stop both and rerun this step:\n  cd %s && %s stop dts-platform dts-ingestion\n' "$TARGET" "${COMPOSE[*]}" >&2
 fi
}
# Releases a stale lock only with zero clients and the same lock generation, in one transaction.
release_stale_lock() {
 local p c outside state held hid hby granted tag round logf=$LOGF
 LOGF=$RUN/private/release.stderr
 for round in 1 2 3 4 5 6 7 8 9 10; do
  p=$(migration_probe '') || return 1
  state=$(dts_lock_state "$p")
  c=$(clients "$p") || return 1
  outside=$(awk -F '|' '$8=="-"' <<< "$c")
  if [[ $state == FREE ]]; then
   [[ -z $outside ]] || { show_clients "$outside" >&2; echo 'STOP: outside or unmapped clients are connected to dts_platform; no service will be started' >&2; return 1; }
   LOGF=$logf; return 0
  fi
  [[ -n $c && $round != 10 ]] || break
  sleep 1
 done
 [[ $state == STALE && -z $c ]] || { show_clients "$c" >&2; echo "STOP: lock is $state or clients remain connected; not releasing it $1. Keep migration writers stopped and review diagnose.sh." >&2; return 1; }
 held=$(awk -F '|' '$1=="L"{print $4}' <<< "$p")
 IFS='|' read -r tag hid hby granted <<< "$(awk -F '|' '$1=="H"{print}' <<< "$p")"
 [[ $hid =~ ^[0-9]+$ && -n $hby && -n $granted ]] || { echo 'STOP: incomplete lock generation; nothing was released' >&2; return 1; }
 if ! tag=$(platform_sql -v "expected_id=$hid" -v "expected_holder=$hby" -v "expected_granted=$granted" < "$RELEASE_SQL" 2>> "$RUN/private/release.stderr"); then
  echo "STOP: lock changed, a client reconnected, or release timed out; nothing was force-cleared. See $RUN/private/release.stderr" >&2; return 1
 fi
 [[ $tag == RELEASED ]] || { echo 'STOP: release was not confirmed; nothing else will start' >&2; return 1; }
 printf 'WARN: released a verified stale Liquibase lock %s: %s\n' "$1" "$held" | tee -a "$RUN/advisories.txt"
 LOGF=$logf
}
# Stops every running non-PG project container, retrying those a restart policy brings back; prints
# the names it had to stop.
stop_non_pg() {
 local round id left ids stopped=''
 for round in 1 2 3 4 5; do
  left=''
  ids=$(docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT") || { echo 'STOP: Docker status failed; cannot assume services stopped' >&2; return 1; }
  for id in $ids; do [[ $id == "$PG" ]] || left+=" $id"; done
  [[ -n $left ]] || { printf '%s\n' "$stopped"; return 0; }
  for id in $left; do
   [[ $(readlink -m -- "$(docker inspect "$id" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')") == "$TARGET" ]] || { echo "STOP: container $id belongs to another deployment path; left untouched" >&2; return 1; }
   docker stop "$id" >> "$RUN/stop.log" 2>&1 || true
   stopped+=" $(docker inspect "$id" --format '{{.Name}}' 2>/dev/null || echo "$id")"
  done
  sleep 2
 done
 for id in $left; do printf '  still running: %s %s\n' "$id" "$(docker inspect "$id" --format '{{.Name}} {{.State.Status}} restart={{.HostConfig.RestartPolicy.Name}} image={{.Config.Image}}' 2>/dev/null)" >&2; done
 echo 'STOP: a non-PG project container keeps running after 5 stop rounds; find what restarts it (names above)' >&2
 return 1
}
# Every client still connected to dts_platform while only PG runs is outside this project.
outside_clients() {
 local probe c
 probe=$(migration_probe '') || exit 1
 c=$(clients "$probe") || exit 1
 printf '%s' "$c"
}
