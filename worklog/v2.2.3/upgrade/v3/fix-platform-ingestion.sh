#!/usr/bin/env bash
# Single operator entry point; uses lib/ for the legacy retirement and the preservation checks.
set -euo pipefail
umask 077
export LC_ALL=C
# Recovery commands stay in this operator entry point; never rerun the retirement apply for bindings.
case ${1:-} in
 bindings|recover-classification)
  COMMAND=$1; shift
  ENTRY_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
  if [[ $COMMAND == bindings ]]; then exec bash "$ENTRY_DIR/screen-bindings.sh" "$@";
  else exec bash "$ENTRY_DIR/recover-classification.sh" "$@"; fi
  ;;
esac
if [[ ${1:-} == --help || ${1:-} == -h ]]; then
 cat <<'HELP'
Usage: bash fix-platform-ingestion.sh [check|apply] [options]
       bash fix-platform-ingestion.sh bindings <preview|apply|rollback> [options]
       bash fix-platform-ingestion.sh recover-classification [options]
Recovery commands do not rerun retirement, init, stop/start or start Airflow. No host Python/jq/psql.
  --target DIR          Existing v2.2.3 deployment (default /data/dts-stack)
  --project NAME        Existing Compose project (default target directory name)
  --compose-file FILE   Relative Compose file; repeat for overrides
  --output DIR          Evidence root outside the deployment (default /data/dts-upgrade-evidence);
                        every run writes a new fix-platform-ingestion-<mode>-<time>-<pid> directory in it
  --drop-old-models     Also archive and empty ALL old modeling data (models, revisions, runs,
                        imports, warehouse plans, dimension definitions, semantic tables and
                        asset-type references; seeded templates are kept) so dbt models can be
                        re-imported on v2.2.3. check previews the row counts.
  --timeout SECONDS     Wait per started service (default 600); for ingestion/platform it counts from
                        the last Liquibase progress, so a long first migration is shown, not cut off
  --classification-wait SECONDS
                        After the services started, wait up to this long (default 600, 0..3600) for
                        v2.2.3 to give screens classification snapshots. Known unresolved-source
                        configuration failures are listed for individual repair; apply continues
                        while those screens stay unavailable. System failures still stop apply.
  --hold-airflow        Keep Airflow stopped after apply (default)
  --resume-airflow      Explicitly resume only Airflow services that were running before apply
  --yes                 Required for apply
check is the default: read-only database preview, no stop/start or data changes.
Both modes warn, without stopping, about screens whose creator or grantees lack the
personnel clearance v2.2.3 requires, and about platform secret decryption failures.
apply --yes confirms this is a consistent COPIED 06patch database, old modeling
workflows are unused, external writes are frozen, and a maintenance outage is approved.
It stops non-PG project containers (ingestion/platform even while restart-looping, retrying
containers that come back, and again right before the cleanup),
backs up ALL databases/roles, archives supported old modeling metadata, checks five
preservation inventories, resumes prior services except Airflow, starts ingestion
before platform, checks health/migrations, starts services that wait on them, and
keeps Airflow stopped for screen/user acceptance (use --resume-airflow to opt in).
Platform and ingestion share one Liquibase lock: apply refuses to stop a migration that is
running (DDL, or a container holding the lock that runs other SQL). It stops platform/ingestion
only when none of them holds the lock: the holder's host name is no running platform/ingestion
container, or the container with that name only polls the lock (Liquibase does every 10s; watched
for up to DTS_WAITER_SECONDS=35s). It shows migration progress while waiting, and stops a target
that fails or restart-loops, printing the failed changeset and the innermost cause from its log.
apply starts only ingestion, platform and the services that wait on them; everything else
they need must already run and be ready (start it with Compose, leaving those alone; apply
waits up to --timeout for those still starting), or apply stops before changing anything.
Other services that fail are only reported. Before any change apply also checks that the disk
has room for its backup of every database (and, on the PG data's filesystem, for the
migrations); the backup shows its size every 30 seconds. It also stops while anything outside this Compose project is
still connected to dts_platform after the project is stopped (a second platform/ingestion,
e.g. in k8s, would compete for the lock), and only releases a lock with zero clients and a matching lock generation in one transaction.
Everything printed is also saved as console.log in the evidence directory. Lines that need attention
are colored on a terminal (red: handle first, yellow: read; DTS_COLOR=auto|always|never) and listed
again at the end, with their console.log line numbers, under "== 需要关注" and in attention.txt.
Keep the complete v3 directory (lib/ and sql/ are required).
Requires root, Bash 4.4+, GNU tools including timeout, loaded ARM64 images, running PG, offline Compose.
SQL probes default to 10s statement / 3s lock / 15s Docker CLI timeout.
DTS_PROBE_TIMEOUT_SECONDS=1..60 overrides the statement limit (CLI limit is 5s longer).
HELP
 exit 0
fi
(( BASH_VERSINFO[0] > 4 || (BASH_VERSINFO[0] == 4 && BASH_VERSINFO[1] >= 4) )) || { echo 'STOP: Bash 4.4+ required; use bash, not sh' >&2; exit 2; }
MODE=check; TARGET=/data/dts-stack; PROJECT=''; OUT=''; WAIT=600; CLASS_WAIT=600; YES=no; HOLD_AIRFLOW=yes; DROP_MODELS=()
FILES=()
if [[ ${1:-} == check || ${1:-} == apply ]]; then MODE=$1; shift; fi
while (( $# )); do
 case "$1" in
 --yes) YES=yes; shift ;;
 --hold-airflow) HOLD_AIRFLOW=yes; shift ;;
 --resume-airflow) HOLD_AIRFLOW=no; shift ;;
 --drop-old-models) DROP_MODELS=(--drop-old-models); shift ;;
 --target|--project|--compose-file|--output|--timeout|--classification-wait)
  [[ $# -ge 2 && -n $2 && $2 != --* ]] || { echo "STOP: missing value for $1" >&2; exit 2; }
  case "$1" in --target) TARGET=$2;; --project) PROJECT=$2;; --compose-file) FILES+=("$2");; --output) OUT=$2;; --timeout) WAIT=$2;; --classification-wait) CLASS_WAIT=$2;; esac
  shift 2 ;;
 *) echo "STOP: unknown option: $1" >&2; exit 2 ;;
 esac
done
[[ $MODE != apply || $YES == yes ]] || { echo 'STOP: apply requires --yes; read --help first' >&2; exit 2; }
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
[[ $WAIT =~ ^[1-9][0-9]{0,5}$ ]] || { echo 'STOP: invalid timeout' >&2; exit 2; }
[[ $CLASS_WAIT =~ ^[0-9]{1,4}$ ]] && ((CLASS_WAIT <= 3600)) || { echo 'STOP: invalid --classification-wait (0..3600)' >&2; exit 2; }
for TOOL in docker awk sort sha256sum gzip readlink install date cp cut cmp grep sleep df mkdir rmdir mv dirname bash diff tee xargs sed timeout stat du; do
 command -v "$TOOL" >/dev/null || { echo "STOP: missing offline command: $TOOL" >&2; exit 2; }
done
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
RETIRE="$HERE/lib/legacy-model-retirement.sh"
CAPTURE="$HERE/lib/capture-preservation.sh"
COMPARE="$HERE/lib/compare-preservation.sh"
PROBE_SQL="$HERE/sql/migration-probe.sql"
REPAIR_SQL="$HERE/sql/liquibase-repair.sql"
STATE_LIB="$HERE/lib/migration-state.sh"
CONSOLE_LIB="$HERE/lib/console.sh"
RELEASE_SQL="$HERE/sql/release-stale-lock.sql"
FAILURE_AWK="$HERE/lib/startup-failure.awk"
CLASSIFY_LIB="$HERE/lib/classification-check.sh"
for FILE in "$RETIRE" "$CAPTURE" "$COMPARE" "$PROBE_SQL" "$REPAIR_SQL" "$STATE_LIB" "$CONSOLE_LIB" "$RELEASE_SQL" "$FAILURE_AWK" "$CLASSIFY_LIB" "$HERE"/sql/{screen-inventory-tsv,admin-inventory-tsv,keycloak-inventory-tsv,analytics-dependencies,keycloak-extras,screen-classification-check,catalog-classification-check}.sql; do
 [[ -f $FILE && ! -L $FILE ]] || { echo "STOP: incomplete v3 directory; missing $FILE." >&2; exit 2; }
done
source "$STATE_LIB" || exit 2
source "$CONSOLE_LIB" || exit 2
source "$CLASSIFY_LIB" || exit 2
[[ $TARGET == /* && $TARGET != / && $TARGET != *$'\n'* && $TARGET != *$'\t'* && $(readlink -m -- "$TARGET") == "$TARGET" && -d $TARGET ]] || { echo 'STOP: target must be an existing canonical absolute directory' >&2; exit 2; }
[[ -f $TARGET/.env && -f $TARGET/imgversion.conf ]] || { echo 'STOP: target must contain its own .env and imgversion.conf' >&2; exit 2; }
PROJECT=${PROJECT:-${TARGET##*/}}
[[ $PROJECT =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ ]] || { echo 'STOP: invalid Compose project' >&2; exit 2; }
((${#FILES[@]})) || FILES=(docker-compose.legacy.yml)
COMPOSE=(docker-compose)
if ! command -v docker-compose >/dev/null; then
 docker compose version >/dev/null 2>&1 || { echo 'STOP: offline Compose is unavailable' >&2; exit 2; }
 COMPOSE=(docker compose)
fi
COMPOSE+=(-p "$PROJECT" --project-directory "$TARGET")
for FILE in "${FILES[@]}"; do
 [[ $FILE != /* && $FILE != *..* && -f $TARGET/$FILE ]] || { echo "STOP: invalid Compose file: $FILE" >&2; exit 2; }
 COMPOSE+=(-f "$TARGET/$FILE")
done
# --output names an evidence root; each run gets its own new directory, so reruns need no cleanup.
ROOT_OUT=${OUT:-/data/dts-upgrade-evidence}
[[ $ROOT_OUT == /* && $ROOT_OUT != / && $ROOT_OUT != *$'\n'* && $ROOT_OUT != *$'\t'* && $(readlink -m -- "$ROOT_OUT") == "$ROOT_OUT" && $ROOT_OUT != "$TARGET" && $ROOT_OUT != "$TARGET"/* ]] || { echo 'STOP: evidence root must be a canonical absolute directory outside the deployment' >&2; exit 2; }
OUT=$ROOT_OUT/fix-platform-ingestion-$MODE-$(date +%Y%m%d-%H%M%S)-$$
[[ $OUT == /* && $OUT != / && $OUT != *$'\n'* && $OUT != *$'\t'* && $(readlink -m -- "$OUT") == "$OUT" && ! -e $OUT && ! -L $OUT && $OUT != "$TARGET" && $OUT != "$TARGET"/* && $TARGET != "$OUT"/* ]] || { echo 'STOP: evidence must be a NEW canonical directory outside deployment and its parents' >&2; exit 2; }
install -d -m 700 "$OUT" "$OUT/private"
STAGE=preflight; LOCK=''; LOGF=''; PROGRESS_PID=''
# Everything shown on screen, stderr included, is also kept in console.log (without colors). The tee
# ignores Ctrl-C so that the lines printed while exiting still reach both.
dts_paint_for 1
exec 3>&1 4>&2
exec > >(trap '' INT; tee -a "$OUT/console.log" | dts_highlight) 2>&1
TEE=$!
# Lines starting with "  > " are the facts to write down on site; summary.txt keeps them too.
note() { printf '  > %s\n' "$*" | tee -a "$OUT/summary.txt"; }
# A failure shows the tail of the stage's own log, so the reason is on screen without opening files.
# Every run ends with what needs attention, where it cannot scroll away (also kept in attention.txt).
finish() {
 local RC=$1
 # The backup progress loop holds the console pipe; it must end before the tee can.
 [[ -z $PROGRESS_PID ]] || kill "$PROGRESS_PID" 2>/dev/null || true
 [[ -z $LOCK ]] || rmdir -- "$LOCK" 2>/dev/null || true
 exec 1>&3 2>&4
 wait "$TEE" 2>/dev/null || true
 if ((RC)); then
  { if [[ -n $LOGF && -s $LOGF ]]; then printf -- '--- last lines of %s ---\n' "$LOGF"; tail -n 15 -- "$LOGF"; fi
    printf 'FAILED stage=%s exit=%s; evidence=%s. Review before retry; no automatic database rollback.\n' "$STAGE" "$RC" "$OUT"
  } 2>&1 | tee -a "$OUT/console.log" | dts_highlight >&2
 fi
 dts_attention_block "$OUT/console.log" ' console.log' "$OUT/attention.txt" | tee -a "$OUT/console.log" | dts_highlight || true
}
trap 'finish $?' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
printf 'mode=%s\ntarget=%s\nproject=%s\nyes_operator_assertions=%s\nhold_airflow=%s\ndrop_old_models=%s\nclassification_wait=%s\n' "$MODE" "$TARGET" "$PROJECT" "$YES" "$HOLD_AIRFLOW" "$( ((${#DROP_MODELS[@]})) && echo yes || echo no)" "$CLASS_WAIT" > "$OUT/run.meta"
sha256sum "${BASH_SOURCE[0]}" "$RETIRE" "$CAPTURE" "$COMPARE" "$STATE_LIB" "$CONSOLE_LIB" "$PROBE_SQL" "$RELEASE_SQL" "$REPAIR_SQL" "$CLASSIFY_LIB" "$HERE"/sql/{screen,catalog}-classification-check.sql > "$OUT/scripts.sha256"
(cd "$TARGET"; "${COMPOSE[@]}" config) > "$OUT/private/compose.yml" 2> "$OUT/private/compose.stderr"
(cd "$TARGET"; "${COMPOSE[@]}" config --services) > "$OUT/services.txt"
for SERVICE in dts-pg dts-platform dts-ingestion; do grep -Fxq -- "$SERVICE" "$OUT/services.txt" || { echo "STOP: missing Compose service $SERVICE" >&2; exit 1; }; done
awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0} s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc);d=0;next} s&&/^    depends_on:/ {d=1;next} s&&d&&/^    [^ ]/ {d=0} s&&d&&/^      [A-Za-z0-9_.-]+:$/ {x=$0;sub(/^ +/,"",x);sub(/:$/,"",x);print svc "\t" x} s&&d&&/^      - [A-Za-z0-9_.-]+$/ {x=$0;sub(/^ +- /,"",x);print svc "\t" x}' "$OUT/private/compose.yml" > "$OUT/depends-on.tsv"
PG=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q dts-pg)
[[ $PG =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo 'STOP: one existing PG container is required; restore PG first' >&2; exit 1; }
PG=$(docker inspect "$PG" --format '{{.Id}}')
[[ $(docker inspect "$PG" --format '{{.State.Running}}') == true ]] || { echo 'STOP: PG must already be running; this script does not repair PGDATA' >&2; exit 1; }
[[ $(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project"}}') == "$PROJECT" && $(readlink -m -- "$(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')") == "$TARGET" && $(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.service"}}') == dts-pg ]] || { echo 'STOP: PG project or deployment path mismatch' >&2; exit 1; }
docker exec "$PG" sh -c 'pg_isready -U "$POSTGRES_USER" -d postgres && command -v pg_dumpall && command -v pg_restore' > "$OUT/private/pg-tools.log" 2>&1
awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0} s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc)} s&&/^    image: / {r=$0;sub(/^    image: /,"",r);gsub(/["\047]/,"",r);print svc "\t" r}' "$OUT/private/compose.yml" > "$OUT/private/resolved-images.tsv"
: > "$OUT/images.tsv"
for SERVICE in dts-platform dts-ingestion; do
 case "$SERVICE" in dts-platform) KEY=IMAGE_DTS_PLATFORM;; dts-ingestion) KEY=IMAGE_DTS_INGESTION;; esac
 REF=$(awk -F= -v k="$KEY" '$1==k{v=substr($0,length(k)+2);n++}END{if(n!=1)exit 1;print v}' "$TARGET/imgversion.conf")
 RESOLVED=$(awk -F '\t' -v s="$SERVICE" '$1==s{v=$2;n++}END{if(n!=1)exit 1;print v}' "$OUT/private/resolved-images.tsv")
 [[ $REF == "$RESOLVED" ]] || { echo "STOP: $SERVICE image differs from imgversion.conf" >&2; exit 1; }
 [[ $(docker image inspect "$REF" --format '{{.Architecture}}') == arm64 ]] || { echo "STOP: missing ARM64 image for $SERVICE" >&2; exit 1; }
 printf '%s\t%s\t%s\n' "$SERVICE" "$REF" "$(docker image inspect "$REF" --format '{{.Id}}')" >> "$OUT/images.tsv"
done
# Both images run /app/app.jar with the same entrypoint, so only the jar's class tree tells them apart.
# A swapped tag starts the other program, which then halts on the other service's changelog.
while IFS=$'\t' read -r SERVICE REF IMAGE_ID; do
 read -r NP NI <<< "$(docker run --rm --network none --entrypoint sh "$IMAGE_ID" -c 'p=$(grep -a -c BOOT-INF/classes/com/yuzhi/dts/platform/ /app/app.jar); i=$(grep -a -c BOOT-INF/classes/com/yuzhi/dts/ingestion/ /app/app.jar); echo "${p:-0} ${i:-0}"' 2>/dev/null)"
 printf '%s\tplatform_classes=%s\tingestion_classes=%s\n' "$SERVICE" "${NP:-?}" "${NI:-?}" >> "$OUT/image-programs.tsv"
 case "$SERVICE:${NP:-}:${NI:-}" in
 dts-platform:[1-9]*:0|dts-ingestion:0:[1-9]*) ;;
 *) echo "STOP: $REF for $SERVICE does not hold the $SERVICE program (jar: platform classes=${NP:-?}, ingestion classes=${NI:-?}); load the correct image, then recreate the container" >&2; exit 1 ;;
 esac
done < "$OUT/images.tsv"
printf 'Current state (lines starting with > are worth writing down):\n'
note "run: $MODE$( ((${#DROP_MODELS[@]})) && echo ' --drop-old-models'), evidence $OUT"
while IFS=$'\t' read -r SERVICE REF IMAGE_ID; do
 note "$SERVICE image $REF = ${IMAGE_ID:7:12}, $(awk -F '\t' -v s="$SERVICE" '$1 == s { print $2 ", " $3 }' "$OUT/image-programs.tsv")"
 CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE" 2>/dev/null || true)
 if [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]]; then
  note "$SERVICE container ${CID:0:12}: $(docker inspect "$CID" --format 'status {{.State.Status}}, restarts {{.RestartCount}}, last start {{.State.StartedAt}}, exit code {{.State.ExitCode}}' 2>/dev/null || echo unknown)"
 else
  note "$SERVICE container: none"
 fi
done < "$OUT/images.tsv"
DEPS=$(awk -F '\t' '$1 == "dts-platform" { printf " %s", $2 }' "$OUT/depends-on.tsv")
note "compose: dts-platform waits for${DEPS:- nothing}"
if [[ " $DEPS " != *' dts-ingestion '* ]]; then
 note "NOTE: the Compose file no longer makes dts-platform wait for dts-ingestion (edited on site). start.sh then starts both at once and they migrate concurrently on one Liquibase lock; apply is not affected, it starts dts-platform only after dts-ingestion is healthy."
fi
# Step 8 starts the targets' dependents (LATER: e.g. dts-platform-webapp; Airflow, and anything reachable
# only through it, waits for step 9). AFTER is everything that waits on a target, directly or not.
declare -A WAITS=() LATER=([dts-ingestion]=1 [dts-platform]=1) AFTER=([dts-ingestion]=1 [dts-platform]=1) NEEDS=()
while IFS=$'\t' read -r SERVICE DEP; do WAITS[$SERVICE]+=" $DEP"; done < "$OUT/depends-on.tsv"
grow() {
 local -n SET=$1
 local GROWN=yes SERVICE DEP
 while [[ $GROWN == yes ]]; do
  GROWN=no
  for SERVICE in "${!WAITS[@]}"; do
   [[ -z ${SET[$SERVICE]-} && $SERVICE != dts-pg && ( $1 == AFTER || $SERVICE != dts-airflow-* ) ]] || continue
   for DEP in ${WAITS[$SERVICE]}; do [[ -z ${SET[$DEP]-} ]] || { SET[$SERVICE]=1; GROWN=yes; break; }; done
  done
 done
}
grow LATER; grow AFTER
# What those services wait on must already run: apply only resumes services that were running.
QUEUE=(); for SERVICE in "${!LATER[@]}"; do QUEUE+=(${WAITS[$SERVICE]-}); done
while ((${#QUEUE[@]})); do
 DEP=${QUEUE[0]}; QUEUE=("${QUEUE[@]:1}")
 [[ -z ${AFTER[$DEP]-} && -z ${NEEDS[$DEP]-} && $DEP != dts-pg ]] || continue
 NEEDS[$DEP]=1; QUEUE+=(${WAITS[$DEP]-})
done
# "<service>\t<status> <health>" of every running project container, kept with the evidence.
ready_state() { docker inspect "$1" --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}'; }
docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT" | while read -r CID; do
 SERVICE=$(docker inspect "$CID" --format '{{index .Config.Labels "com.docker.compose.service"}}') && printf '%s\t%s\n' "$SERVICE" "$(ready_state "$CID")" || true
done | sort -u > "$OUT/health-before.tsv"
RUNNING=$(cut -f1 "$OUT/health-before.tsv" | sort -u)
note "running: $(xargs <<< "$RUNNING")"
MISSING=''; for DEP in $(printf '%s\n' "${!NEEDS[@]}" | sort); do grep -Fxq -- "$DEP" <<< "$RUNNING" || MISSING+=" $DEP"; done
if [[ -n $MISSING ]]; then
 OTHERS=$(grep -Fxv -f <(printf '%s\n' "${!AFTER[@]}") "$OUT/services.txt" | xargs)
 printf 'WARN dependencies: not running:%s. apply starts only %s itself and resumes only what runs now, so they would stay down. Start everything else first (this leaves those alone), wait until it is up, then rerun:\n  %s up -d %s\n' "$MISSING" "$(printf '%s\n' "${!LATER[@]}" | sort | xargs)" "${COMPOSE[*]}" "$OTHERS" | tee -a "$OUT/advisories.txt"
 [[ $MODE == check ]] || { echo "STOP: start the services listed above first; nothing was changed" >&2; exit 1; }
fi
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
# What platform/ingestion need must be ready before anything changes; one that does not come back after
# the cleanup would leave the database changed and both applications down.
NOTREADY=''
for DEP in $(printf '%s\n' "${!NEEDS[@]}" | sort); do
 grep -Fxq -- "$DEP" <<< "$RUNNING" || continue
 if [[ $MODE == apply ]]; then STATE=$(wait_ready "$DEP") || NOTREADY+=" $DEP ($STATE)"
 else
  STATE=$(awk -F '\t' -v s="$DEP" '$1 == s { print $2 }' "$OUT/health-before.tsv")
  [[ $STATE == 'running healthy' || $STATE == 'running none' ]] || NOTREADY+=" $DEP ($STATE)"
 fi
done
if [[ -n $NOTREADY ]]; then
 printf 'WARN dependencies: not ready:%s. dts-platform and dts-ingestion need them; find out why (docker logs <container>) and fix them before apply.\n' "$NOTREADY" | tee -a "$OUT/advisories.txt"
 [[ $MODE == check ]] || { echo 'STOP: a service dts-platform/dts-ingestion need is not ready; nothing was changed' >&2; exit 1; }
fi
# Anything else already failing is only reported: apply restarts it after the cleanup without waiting.
OTHERS_BAD=$(awk -F '\t' 'FILENAME == ARGV[1] { skip[$1] = 1; next } !($1 in skip) && $2 !~ /^running (healthy|none)$/ { printf " %s (%s)", $1, $2 }' \
 <(printf '%s\n' dts-pg "${!NEEDS[@]}" "${!AFTER[@]}") "$OUT/health-before.tsv")
[[ -z $OTHERS_BAD ]] || printf 'WARN services: not ready before apply:%s. dts-platform and dts-ingestion do not need them; apply restarts them after the cleanup but does not wait for them.\n' "$OTHERS_BAD" | tee -a "$OUT/advisories.txt"
STAGE=read-only-preview; LOGF=$OUT/preview.log
printf '[1/9] Read-only legacy preview; evidence=%s\n' "$OUT"
bash "$RETIRE" preview "$PG" dts_platform "$OUT/preview" "${DROP_MODELS[@]}" > "$OUT/preview.log" 2>&1
grep -E '^NOTICE:  (PREVIEW|NOOP)' "$OUT/preview.log" | sed 's/^NOTICE:  /  /' || true
LOGF=''
# Read-only advisories: they never stop the run; both are decisions for the operator.
STAGE=read-only-advisories
touch "$OUT/advisories.txt"
env_value() { awk -F= -v k="$1" '$1==k{v=substr($0,length(k)+2)}END{gsub(/^["\047]|["\047]$/,"",v);print v}' "$TARGET/.env"; }
# v2.2.3 shows a screen to its creator or grantee only when their personnel clearance covers
# the screen classification; 06patch let creators through regardless.
clearance_report() {
 local kcdb realm
 kcdb=$(env_value PG_DB_KEYCLOAK); kcdb=${kcdb:-dts_keycloak}
 realm=$(env_value KC_REALM); realm=${realm:-S10}
 [[ $kcdb =~ ^[A-Za-z0-9_]+$ && $realm =~ ^[A-Za-z0-9_.-]+$ ]] || return 1
 docker exec -i "$PG" sh -c 'exec psql -X -At -U "$POSTGRES_USER" -d dts_analytics -v ON_ERROR_STOP=1' \
  > "$OUT/private/clearance-screens.tsv" 2> "$OUT/private/clearance.stderr" <<'SQL' || return 1
-- screen-clearance:screens
SELECT 'S' || E'\t' || s.id || E'\t' || upper(coalesce(nullif(btrim(s.classification), ''), '-')) || E'\t'
       || coalesce(u.platform_username, '-') || E'\t' || regexp_replace(coalesce(s.name, ''), '[\t\r\n]', ' ', 'g')
  FROM public.analytics_screen s LEFT JOIN public.analytics_user u ON u.id = s.creator_id
 WHERE NOT s.archived
UNION ALL
SELECT 'G' || E'\t' || a.screen_id || E'\t' || upper(coalesce(a.grantee_type, '-')) || E'\t' || coalesce(a.grantee_id::text, '-')
       || E'\t' || upper(coalesce(a.permission, '-')) || E'\t' || CASE WHEN a.level_override THEN 't' ELSE 'f' END
  FROM public.analytics_screen_access a JOIN public.analytics_screen s ON s.id = a.screen_id
 WHERE NOT s.archived;
SQL
 docker exec -i "$PG" sh -c 'exec psql -X -At -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1 -v realm="$2"' sh "$kcdb" "$realm" \
  > "$OUT/private/clearance-levels.tsv" 2>> "$OUT/private/clearance.stderr" <<'SQL' || return 1
-- screen-clearance:levels
SELECT u.username || E'\t' || coalesce(max(a.value) FILTER (WHERE a.name = 'person_security_level'), '-')
  FROM public.user_entity u JOIN public.realm r ON r.id = u.realm_id
  LEFT JOIN public.user_attribute a ON a.user_id = u.id
 WHERE r.name = :'realm'
 GROUP BY u.username;
SQL
 # Same ladders as SecurityLevelCatalog / PlatformContext: data PUBLIC<INTERNAL<SECRET<CONFIDENTIAL,
 # personnel GENERAL→SECRET, IMPORTANT/CORE→CONFIDENTIAL. Role/department grants need manual review.
 awk -F '\t' -v OFS='\t' '
  function drank(v) { v = toupper(v); if (v == "PUBLIC" || v == "NON_SECRET") return 0; if (v == "INTERNAL") return 1
   if (v == "SECRET") return 2; if (v == "CONFIDENTIAL" || v == "TOP_SECRET" || v == "CORE") return 3; return -1 }
  function prank(v) { v = toupper(v); if (v == "0" || v == "GENERAL" || v == "GN" || v == "GE" || v == "G") return 2
   if (v == "1" || v == "IMPORTANT" || v == "IMPORTAN" || v == "IM" || v == "I" || v == "2" || v == "CORE" || v == "CO" || v == "C") return 3
   return -1 }
  function verdict(level, rank) { if (level == "" || level == "-" || prank(level) < 0) return "LEVEL_MISSING"
   return prank(level) >= rank ? "OK" : "BLOCKED" }
  FNR == NR { level[tolower($1)] = $2; next }
  $1 == "S" { cls[$2] = $3; name[$2] = $5; creator[$2] = $4; order[++n] = $2; next }
  $1 == "G" { grants[++g] = $0 }
  END {
   for (i = 1; i <= n; i++) {
    id = order[i]; r = drank(cls[id])
    if (r == 0) continue
    if (r < 0) { print id, cls[id], "everyone", "-", "UNKNOWN_CLASSIFICATION", name[id]; continue }
    who = creator[id]; lv = (who == "-") ? "-" : level[tolower(who)]
    print id, cls[id], "creator:" who, (lv == "" ? "-" : lv), (who == "-" ? "NO_CREATOR" : verdict(lv, r)), name[id]
   }
   for (j = 1; j <= g; j++) {
    split(grants[j], f, "\t"); id = f[2]; if (!(id in cls)) continue; r = drank(cls[id]); if (r <= 0) continue
    subject = tolower(f[3]) ":" f[4] "/" f[5]
    if (f[3] != "USER") { print id, cls[id], subject, "-", "REVIEW", name[id]; continue }
    lv = level[tolower(f[4])]; v = verdict(lv, r)
    if (v != "OK" && f[5] == "VIEWER" && f[6] == "t") v = "OVERRIDE"
    print id, cls[id], subject, (lv == "" ? "-" : lv), v, name[id]
   }
  }' "$OUT/private/clearance-levels.tsv" "$OUT/private/clearance-screens.tsv" > "$OUT/screen-clearance.tsv" || return 1
}
if clearance_report; then
 LOST=$(awk -F '\t' '$5 != "OK" && $5 != "OVERRIDE"' "$OUT/screen-clearance.tsv" | wc -l)
 if ((LOST)); then
  printf 'WARN screen-clearance: %s screen access(es) need a decision before users can see them on v2.2.3 (clearance below classification or unresolved); raise personnel levels or lower classifications per %s/screen-clearance.tsv, then have the users sign in again.\n' "$LOST" "$OUT" | tee -a "$OUT/advisories.txt"
 else
  printf 'screen-clearance: every creator and user grant covers its screen classification (personnel levels only; apply checks the screen classification snapshots after startup).\n'
 fi
else
 printf 'WARN screen-clearance: report unavailable; see %s/private/clearance.stderr.\n' "$OUT" | tee -a "$OUT/advisories.txt"
fi
# A copied database keeps the old site keys; v2.2.3 then cannot read data source credentials.
PLATFORM_CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q dts-platform 2>/dev/null || true)
if [[ $PLATFORM_CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]]; then
 # Only the current start: a restart-looping container's whole log can be very large and counts old runs.
 DECRYPT=$(docker logs --since "$(docker inspect "$PLATFORM_CID" --format '{{.State.StartedAt}}')" "$PLATFORM_CID" 2>&1 | grep -c 'Failed to decrypt secrets' || true)
 if (( ${DECRYPT:-0} > 0 )); then
  printf 'WARN secrets: dts-platform logged %s failure(s) to decrypt data source secrets since it started, so the database holds secrets from other site keys. Migrate the old site keys with site-secrets.sh (plan, stop the project, apply), ideally before the first start: only the built-in biadmin source re-encrypts itself.\n' "$DECRYPT" | tee -a "$OUT/advisories.txt"
 fi
fi
# Platform and ingestion both run Liquibase on dts_platform and share its DATABASECHANGELOGLOCK. A JVM
# stopped or killed mid-migration leaves the lock held; every later start then waits five minutes on it
# and fails with "Could not acquire change log lock", which Spring reports as "Unable to start web server".
platform_sql() { dts_pg_query "$PG" "$@"; }
migration_probe() {
 local result rc
 if result=$(platform_sql -v "ips=$1" < "$PROBE_SQL" 2>> "$OUT/private/probe.stderr"); then
  dts_probe_valid "$result" || { echo "STOP: UNKNOWN lock state: incomplete probe; see $OUT/private/probe.stderr" >&2; return 2; }
 else
  rc=$?; echo "STOP: UNKNOWN lock state: SQL probe failed or timed out (exit=$rc); see $OUT/private/probe.stderr" >&2; return "$rc"
 fi
 printf '%s\n' "$result"
}
show_sessions() {
 awk -F '|' 'function rest(k,  i, p) { p = 1; for (i = 1; i < k; i++) p += length($i) + 1; return substr($0, p) }
  $1 == "S" { printf "  database session pid %s %s, wait %s, %ss: %s\n", $2, $3, $4, $5, rest(6) }
  $1 == "B" { printf "    blocked by pid %s (%s, %s, %ss): %s\n", $3, $4, $5, $6, rest(7) }' <<< "$1"
}
# "<ip> ...|<service>" of every running container of this project.
project_ips() {
 local ids cid
 ids=$(docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT") || return 1
 for cid in $ids; do
  docker inspect "$cid" --format '{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}|{{index .Config.Labels "com.docker.compose.service"}}' || return 1
 done
}
clients() {
 local map
 map=$(project_ips) || { echo 'STOP: cannot map client containers; ownership is UNKNOWN' >&2; return 1; }
 # 本地 socket、回环连接也必须列出；不能因为没有容器 IP 就忽略潜在写入者。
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
# "<service> <ip> ..." of the running platform/ingestion container whose host name the lock holder carries
# (a container keeps its host name across restarts, a recreated one gets a new one); returns 1 when there
# is none and 2 when the holder has no host name or Docker cannot tell.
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
# The lock is held while platform/ingestion run (WAITING or UNKNOWN). Stopping them is safe only when none
# of them holds it, which this shows from the host name or by watching the holder's container poll the
# lock (lib/migration-state.sh). Notes the proof and returns 0; otherwise prints why and returns 1, or 3
# when that container is working (it may be migrating).
holder_not_running() {
 local found service ips verdict rc polls held
 held=$(awk -F '|' '$1 == "H" { print $3 " since " $4 }' <<< "$1")
 found=$(holder_container "$1"); rc=$?
 if ((rc == 1)); then
  note "liquibase: the lock holder ${held%% since *} is no running platform/ingestion container (recreated, removed or elsewhere), so stopping them is safe; a holder still connected elsewhere stops apply after the project is stopped"
  return 0
 elif ((rc != 0)); then
  echo "the lock row names no holder ($held), or Docker cannot tell which container carries its host name" >&2
  return 1
 fi
 read -r service ips <<< "$found"
 printf '  %s (%s) carries the host name of the lock holder %s; watching its database sessions for up to %ss to tell a waiter from a migration...\n' "$service" "${ips% }" "$held" "$DTS_WAITER_SECONDS"
 verdict=$(dts_watch_waiter migration_probe "$ips" "$OUT/private/waiter-$service.txt"); rc=$?
 printf '%s\n' "$verdict" > "$OUT/private/waiter-$service.verdict"
 case $rc in
 0) IFS='|' read -r _ _ polls _ <<< "$verdict"
  note "liquibase: $service only waits for the lock (it polled it $polls times, nothing else ran, no changeset was recorded), so the lock was left by its previous run; stopping it is safe"
  return 0 ;;
 3) printf '%s carries the host name of the lock holder %s and is working: %s\n' "$service" "$held" "${verdict#*|}" >&2; return 3 ;;
 4) printf 'the Liquibase lock changed while %s was watched: %s\n' "$service" "${verdict#*|}" >&2 ;;
 2) printf 'cannot read the sessions of %s; see %s/private/probe.stderr\n' "$service" "$OUT" >&2 ;;
 *) printf '%s carries the host name of the lock holder and did not show the lock poll within %ss (%s polls seen)\n' "$service" "$DTS_WAITER_SECONDS" "${verdict#*|}" >&2 ;;
 esac
 return 1
}
# STOP text when holder_not_running cannot show it; $1 is its return code.
holder_stop() {
 if (($1 == 3)); then
  echo "STOP: a platform/ingestion Liquibase migration may be running (above); nothing was changed. Do not stop, restart or remove it: wait until it finishes or fails (diagnose.sh section 5 shows it), then rerun." >&2
 else
  printf 'STOP: the Liquibase lock is held and it cannot be shown that the running platform/ingestion only wait for it; nothing was changed. Run diagnose.sh: if section 5 shows a working session, wait. If the log of the service named above ends with "Waiting for changelog lock" or "Could not acquire change log lock", it only waits; stop both and rerun:\n  cd %s && %s stop dts-platform dts-ingestion\n' "$TARGET" "${COMPOSE[*]}" >&2
 fi
}
release_stale_lock() {
 local p c outside state held hid hby granted tag round logf=$LOGF
 LOGF=$OUT/private/release.stderr
 for round in 1 2 3 4 5 6 7 8 9 10; do
  p=$(migration_probe '') || return 1
  state=$(dts_lock_state "$p")
  c=$(clients "$p") || return 1
  outside=$(awk -F '|' '$8=="-"' <<< "$c")
  if [[ $state == FREE ]]; then
   [[ -z $outside ]] || { show_clients "$outside" >&2; echo 'STOP: outside or unmapped clients reconnected; no service will be started' >&2; return 1; }
   LOGF=$logf; return 0
  fi
  [[ -n $c && $round != 10 ]] || break
  sleep 1
 done
 [[ $state == STALE && -z $c ]] || { show_clients "$c" >&2; echo "STOP: lock is $state or clients remain connected; not releasing it $1. Keep migration writers stopped and review diagnose.sh." >&2; return 1; }
 held=$(awk -F '|' '$1=="L"{print $4}' <<< "$p")
 IFS='|' read -r tag hid hby granted <<< "$(awk -F '|' '$1=="H"{print}' <<< "$p")"
 [[ $hid =~ ^[0-9]+$ && -n $hby && -n $granted ]] || { echo 'STOP: incomplete lock generation; nothing was released' >&2; return 1; }
 # 条件更新在数据库内串行化锁表，并再次检查重连；不会清除刚换了持有者的新锁。
 if ! tag=$(platform_sql -v "expected_id=$hid" -v "expected_holder=$hby" -v "expected_granted=$granted" < "$RELEASE_SQL" 2>> "$OUT/private/release.stderr"); then
  echo "STOP: lock changed, a client reconnected, or release timed out; nothing was force-cleared. See $OUT/private/release.stderr" >&2; return 1
 fi
 [[ $tag == RELEASED ]] || { echo 'STOP: release was not confirmed; nothing else will start' >&2; return 1; }
 printf 'WARN: released a verified stale Liquibase lock %s: %s\n' "$1" "$held" | tee -a "$OUT/advisories.txt"
 LOGF=$logf
}
TIPS=$(target_ips)
PROBE=$(migration_probe "$TIPS")
LOCK_STATE=$(dts_lock_state "$PROBE")
HOLDER=$(awk -F '|' '$1 == "L" { print $4 }' <<< "$PROBE")
note "liquibase state: $LOCK_STATE"
note "liquibase: last changeset $(awk -F '|' '$1 == "L" { print "#" $2 " " $3 }' <<< "$PROBE"); lock ${HOLDER:+held by }${HOLDER:-free}"
CLIENTS=$(clients "$PROBE")
note "dts_platform clients: $(awk -F '|' 'NF > 1 { printf "%s%s %s x%s", (n++ ? ", " : ""), ($8 == "-" ? "OUTSIDE THE PROJECT" : $8), $2, $4 } END { if (!n) printf "none" }' <<< "$CLIENTS")"
if grep -q '|-$' <<< "$CLIENTS"; then
 show_clients "$(grep '|-$' <<< "$CLIENTS")"
 printf 'WARN clients: something outside this Compose project is connected to dts_platform (above; dts-pg publishes its port on the host). If it runs dts-platform or dts-ingestion (e.g. in k8s) it competes for their Liquibase lock and comes back after every stop. apply stops the project and then refuses to continue while it is still connected; stop it first.\n' | tee -a "$OUT/advisories.txt"
fi
if [[ $LOCK_STATE == ACTIVE ]]; then
 printf 'liquibase: a migration is running (lock held by %s):\n' "$HOLDER"; show_sessions "$PROBE"
elif [[ -n $HOLDER ]]; then
 printf 'WARN liquibase: the shared Liquibase lock is held by %s state is %s; only a quiescent, generation-checked stale lock can be released by apply.\n' "$HOLDER" "$LOCK_STATE" | tee -a "$OUT/advisories.txt"
fi
# Step 3 writes a backup of every database next to the evidence, and the first start of platform builds
# indexes and rewrites tables in dts_platform. A disk that fills up during either can stop PG, so the room
# is checked before anything changes. Database sizes are on-disk sizes; the gzipped backup is usually
# smaller, so the estimate errs on the safe side.
STAGE=space-check
free_bytes() { df -PB1 -- "$1" | awk 'NR == 2 { print $4 }'; }
mb() { echo $(( $1 / 1048576 )); }
SIZES=$(platform_sql <<'SQL'
-- space:sizes
SELECT coalesce(sum(pg_database_size(datname)), 0), pg_database_size('dts_platform') FROM pg_database WHERE datallowconn;
SQL
)
IFS='|' read -r DB_TOTAL DB_PLATFORM <<< "$SIZES"
[[ $DB_TOTAL =~ ^[0-9]+$ && $DB_PLATFORM =~ ^[0-9]+$ ]] || { echo "STOP: cannot read the database sizes: $SIZES" >&2; exit 1; }
MARGIN=$((1 << 30)); OUT_FREE=$(free_bytes "$OUT"); NEED_PG=0; PG_FREE=0
PGDIR=$(docker inspect "$PG" --format '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{.Source}}{{end}}{{end}}')
if [[ -d $PGDIR && $(stat -c %d -- "$PGDIR") != $(stat -c %d -- "$OUT") ]]; then
 NEED_OUT=$((DB_TOTAL + MARGIN)); NEED_PG=$((DB_PLATFORM + MARGIN)); PG_FREE=$(free_bytes "$PGDIR")
else
 # Same filesystem as the PG data (or the data directory is not visible): both needs add up.
 NEED_OUT=$((DB_TOTAL + DB_PLATFORM + MARGIN))
fi
note "space: databases $(mb "$DB_TOTAL") MB (dts_platform $(mb "$DB_PLATFORM") MB); free at the evidence $(mb "$OUT_FREE") MB, needed $(mb "$NEED_OUT") MB$( ((NEED_PG)) && printf '; free at the PG data %s MB, needed %s MB' "$(mb "$PG_FREE")" "$(mb "$NEED_PG")")"
if (( OUT_FREE < NEED_OUT || PG_FREE < NEED_PG )); then
 { printf 'WARN space: not enough free disk space for the backup and the migrations (above). Free space, e.g. evidence directories of earlier runs (keep the oldest backup taken before any change), or put --output on another disk. Largest entries under %s:\n' "$ROOT_OUT"
   du -sh -- "$ROOT_OUT"/* 2>/dev/null | sort -h | tail -n 10 | sed 's/^/  /'
 } | tee -a "$OUT/advisories.txt"
 [[ $MODE == check ]] || { echo 'STOP: not enough free disk space; nothing was changed' >&2; exit 1; }
fi
STAGE=read-only-preview
if [[ $MODE == check ]]; then
 bash "$CAPTURE" before "$PG" "$OUT/diagnostic" > "$OUT/diagnostic.log" 2>&1
 # apply would stop here unless the running platform/ingestion only wait for the lock; tell it now.
 if [[ $LOCK_STATE == WAITING || $LOCK_STATE == UNKNOWN ]]; then
  HRC=0; holder_not_running "$PROBE" || HRC=$?
  ((HRC == 0)) || { holder_stop "$HRC"; echo 'STOP: check did not pass; apply would stop at the same point' >&2; exit 2; }
 fi
 printf 'CHECK PASS: no services stopped or started; diagnostic data only. Evidence: %s\n' "$OUT"
 exit 0
fi
STAGE=maintenance-lock
LOCK_PARENT=/data/dts-upgrade-evidence/fix-platform-ingestion-locks
install -d -m 700 "$LOCK_PARENT"
LOCK_CANDIDATE="$LOCK_PARENT/$(printf '%s\n%s\n' "$TARGET" "$PROJECT" | sha256sum | cut -d ' ' -f1)"
mkdir -- "$LOCK_CANDIDATE" || { echo 'STOP: another operation or interrupted operation owns the project lock' >&2; exit 1; }
LOCK=$LOCK_CANDIDATE
printf '%s\n' "$LOCK" > "$OUT/lock-path.txt"
cp -p "$TARGET/.env" "$TARGET/imgversion.conf" "$OUT/private/"
for FILE in "${FILES[@]}"; do cp --parents -p "$TARGET/$FILE" "$OUT/private/"; done
# Capture state before stopping; Docker errors are fatal, never treated as stopped.
docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT" > "$OUT/running-ids.txt"
: > "$OUT/running-before.tsv"; : > "$OUT/resume-services.txt"; : > "$OUT/held-services.txt"
STOP=(); RESUME=()
while IFS= read -r CID; do
 [[ -n $CID ]] || continue
 SERVICE=$(docker inspect "$CID" --format '{{index .Config.Labels "com.docker.compose.service"}}')
 [[ $SERVICE =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] && grep -Fxq -- "$SERVICE" "$OUT/services.txt" || { echo 'STOP: running orphan service requires manual review' >&2; exit 1; }
 [[ $(readlink -m -- "$(docker inspect "$CID" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')") == "$TARGET" ]] || { echo 'STOP: mixed deployment paths in Compose project' >&2; exit 1; }
 printf '%s\t%s\n' "$CID" "$SERVICE" >> "$OUT/running-before.tsv"
 [[ $SERVICE != dts-pg ]] || continue
 STOP+=("$SERVICE")
 case "$SERVICE" in
 dts-platform|dts-ingestion) ;;
 dts-airflow-*) printf '%s\n' "$SERVICE" >> "$OUT/held-services.txt" ;;
 *) RESUME+=("$SERVICE"); printf '%s\n' "$SERVICE" >> "$OUT/resume-services.txt" ;;
 esac
done < "$OUT/running-ids.txt"
# Targets crash-looping on Liquibase can sit between restarts and be missing from docker ps;
# stop them explicitly so the restart policy cannot bring them back during the cleanup.
for SERVICE in dts-ingestion dts-platform; do
 [[ " ${STOP[*]-} " == *" $SERVICE "* ]] || STOP+=("$SERVICE")
done
# Stops every running non-PG project container, retrying containers that a restart policy or a
# crash loop brings back; names whatever still runs. Prints the ids it had to stop.
stop_non_pg() {
 local ROUND ID LEFT IDS STOPPED=''
 for ROUND in 1 2 3 4 5; do
  LEFT=''
  IDS=$(docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT") || { echo 'STOP: Docker status failed; cannot assume services stopped' >&2; return 1; }
  for ID in $IDS; do [[ $ID == "$PG" ]] || LEFT+=" $ID"; done
  [[ -n $LEFT ]] || { printf '%s\n' "$STOPPED"; return 0; }
  for ID in $LEFT; do
   # 重启/重建发生在预检之后时，再核对目录；不能只靠同名项目标签停止其他实例。
   [[ $(readlink -m -- "$(docker inspect "$ID" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')") == "$TARGET" ]] || { echo "STOP: container $ID belongs to another deployment path; left untouched" >&2; return 1; }
   docker stop "$ID" >> "$OUT/stop.log" 2>&1 || true
   STOPPED+=" $(docker inspect "$ID" --format '{{.Name}}' 2>/dev/null || echo "$ID")"
  done
  sleep 2
 done
 for ID in $LEFT; do printf '  still running: %s %s\n' "$ID" "$(docker inspect "$ID" --format '{{.Name}} {{.State.Status}} restart={{.HostConfig.RestartPolicy.Name}} image={{.Config.Image}}' 2>/dev/null)" >&2; done
 echo 'STOP: a non-PG project container keeps running after 5 stop rounds; find what restarts it (names above)' >&2
 return 1
}
STAGE=migration-guard; LOGF=$OUT/private/probe.stderr
# Stopping a JVM in the middle of a Liquibase migration leaves the lock held and, for changesets that run
# outside a transaction, half-built indexes; refuse while platform or ingestion is still migrating.
TIPS=$(target_ips)
for ROUND in 1 2 3; do
 PROBE=$(migration_probe "$TIPS")
 LOCK_STATE=$(dts_lock_state "$PROBE")
 HOLDER=$(awk -F '|' '$1=="L"{print $4}' <<< "$PROBE")
 if [[ $LOCK_STATE == ACTIVE ]]; then
  printf '%s\n' "$PROBE" > "$OUT/migration-running.txt"; show_sessions "$PROBE" >&2
  echo "STOP: a platform/ingestion Liquibase migration is running (lock held by $HOLDER); nothing was changed. Do not stop, restart or remove that container: wait until it finishes or fails (diagnose.sh shows its progress), then rerun. If it makes no progress, have the owner of the blocking session shown above end it. It runs because the services were started before apply; start everything except dts-platform, dts-ingestion and what waits on them, and let apply start those." >&2
  exit 1
 fi
 [[ $LOCK_STATE != FREE && $LOCK_STATE != STALE ]] || break
 sleep 1
done
# Held while platform/ingestion run (a restart loop waiting on it, typically): stop them only when none
# of them holds it.
if [[ $LOCK_STATE == WAITING || $LOCK_STATE == UNKNOWN ]]; then
 HRC=0; holder_not_running "$PROBE" || HRC=$?
 if ((HRC)); then
  printf '%s\n' "$PROBE" > "$OUT/migration-unknown.txt"; show_sessions "$PROBE" >&2
  holder_stop "$HRC"; exit 1
 fi
fi
STAGE=stop-non-pg; LOGF=$OUT/stop.log
printf '[2/9] Stop project services except PG; temporarily interrupt access.\n'
(cd "$TARGET"; "${COMPOSE[@]}" stop "${STOP[@]}") > "$OUT/stop.log" 2>&1
for SERVICE in dts-ingestion dts-platform; do
 CIDS=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
 for CID in $CIDS; do
  [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo "STOP: unexpected container id for $SERVICE" >&2; exit 1; }
  docker stop "$CID" >> "$OUT/stop.log" 2>&1
  case "$(docker inspect "$CID" --format '{{.State.Status}}')" in running*|restarting*|paused*) echo "STOP: $SERVICE is still running or restarting" >&2; exit 1;; esac
 done
done
AGAIN=$(stop_non_pg) || exit 1
[[ -z ${AGAIN// } ]] || printf 'WARN: stopped again after compose stop:%s\n' "$AGAIN" | tee -a "$OUT/advisories.txt"
docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT" > "$OUT/only-pg-ids.txt"
note "stopped: ${STOP[*]}"
STAGE=outside-clients; LOGF=$OUT/private/probe.stderr
# Only PG runs now, so every client still connected to dts_platform is outside this project.
PROBE=$(migration_probe '')
CLIENTS=$(clients "$PROBE")
if [[ -n $CLIENTS ]]; then
 printf '%s\n' "$CLIENTS" > "$OUT/outside-clients.txt"
 show_clients "$CLIENTS" >&2
 # Nothing has changed yet: bring back what was running, except the two targets.
 mapfile -t HELD < "$OUT/held-services.txt"
 if ((${#RESUME[@]} + ${#HELD[@]})); then (cd "$TARGET"; "${COMPOSE[@]}" start "${RESUME[@]}" "${HELD[@]}") >> "$OUT/resume.log" 2>&1 || true; fi
 echo "STOP: with the project stopped, these clients are still connected to dts_platform. If one runs dts-platform or dts-ingestion (e.g. in k8s) it competes for the Liquibase lock; stop or disconnect it, then rerun apply. Nothing was changed in the database; the other services were started again, dts-platform and dts-ingestion stay stopped." >&2
 exit 1
fi
STAGE=cluster-backup; LOGF=$OUT/private/cluster-backup.stderr
printf '[3/9] Back up ALL PG databases and roles; do not interrupt.\n'
df -Pk "$OUT" > "$OUT/disk-space.txt"
# A large cluster takes long to dump: show the size written so far, so nobody takes it for a hang.
( while sleep "${DTS_PROGRESS_SECONDS:-30}" < /dev/null > /dev/null 2>&1; do
   printf '  backup: %s MB written so far\n' "$(( $(stat -c %s -- "$OUT/pg-cluster.before.sql.gz.partial" 2>/dev/null || echo 0) / 1048576 ))"
  done ) &
PROGRESS_PID=$!
docker exec "$PG" sh -c 'exec pg_dumpall -U "$POSTGRES_USER" --quote-all-identifiers' 2> "$OUT/private/cluster-backup.stderr" | gzip -c > "$OUT/pg-cluster.before.sql.gz.partial"
kill "$PROGRESS_PID" 2>/dev/null || true; wait "$PROGRESS_PID" 2>/dev/null || true; PROGRESS_PID=''
gzip -t "$OUT/pg-cluster.before.sql.gz.partial"
[[ -s $OUT/pg-cluster.before.sql.gz.partial ]] || exit 1
mv "$OUT/pg-cluster.before.sql.gz.partial" "$OUT/pg-cluster.before.sql.gz"
(cd "$OUT"; sha256sum pg-cluster.before.sql.gz > backup.sha256)
note "backup: pg-cluster.before.sql.gz $(( $(wc -c < "$OUT/pg-cluster.before.sql.gz") / 1048576 )) MB, sha256 $(cut -c1-16 "$OUT/backup.sha256")"
LOGF=$OUT/before.log
bash "$CAPTURE" before "$PG" "$OUT/before" --writes-frozen > "$OUT/before.log" 2>&1
STAGE=legacy-prepare; LOGF=$OUT/stop.log
# The backup takes minutes; anything a restart policy brought back meanwhile is stopped again.
AGAIN=$(stop_non_pg) || exit 1
[[ -z ${AGAIN// } ]] || printf 'WARN: came back during the backup and stopped again:%s\n' "$AGAIN" | tee -a "$OUT/advisories.txt"
if ((${#DROP_MODELS[@]})); then
 printf '[4/9] Archive legacy metadata, clear retired dbt selectors and drop ALL old modeling data.\n'
else
 printf '[4/9] Archive supported legacy metadata and clear retired dbt selectors.\n'
fi
LOGF=''
release_stale_lock "before old-model preparation" || exit 1
# Step 3 backed up every database and role with the services stopped; the retirement does not dump again.
bash "$RETIRE" apply "$PG" dts_platform "$OUT/prepare" --copied-pg --old-models-unused --yes "${DROP_MODELS[@]}" \
 --cluster-backup="$OUT/pg-cluster.before.sql.gz" 2>&1 | tee "$OUT/prepare.log"
{ grep -E '^NOTICE:  (STALE_LIQUIBASE_LOCK|DROPPED|PREPARED|NOOP)' "$OUT/prepare.log" || true; } | sed 's/^NOTICE:  //' | while IFS= read -r LINE; do note "prepare: $LINE"; done
# A platform 20260815-01 interrupted between its index statements fails every rerun; put the index back.
LOGF=$OUT/repair.log
platform_sql < "$REPAIR_SQL" > "$OUT/repair.log" 2>&1
{ grep '^NOTICE:  REPAIRED' "$OUT/repair.log" || true; } | sed 's/^NOTICE:  //' | while IFS= read -r LINE; do note "prepare: $LINE"; done
STAGE=preservation-compare; LOGF=$OUT/comparison.log
bash "$CAPTURE" after "$PG" "$OUT/after" --writes-frozen > "$OUT/after.log" 2>&1
bash "$COMPARE" "$OUT/before" "$OUT/after" "$OUT/comparison" > "$OUT/comparison.log" 2>&1
printf '[5/9] Screens, users, identities and dependencies match.\n'
STAGE=resume-dependencies; LOGF=$OUT/resume.log
if ((${#RESUME[@]})); then (cd "$TARGET"; "${COMPOSE[@]}" start "${RESUME[@]}") > "$OUT/resume.log" 2>&1; fi
# Wait for what platform/ingestion need (all were ready before the cleanup). The rest is started and
# reported only: a service that was already failing must not stop the upgrade halfway.
for SERVICE in "${RESUME[@]}"; do
 [[ -n ${NEEDS[$SERVICE]-} ]] || continue
 STATE=$(wait_ready "$SERVICE") || { echo "STOP: dependency $SERVICE is not ready ($STATE); see $OUT/resume.log" >&2; exit 1; }
done
for SERVICE in "${RESUME[@]}"; do
 [[ -z ${NEEDS[$SERVICE]-} ]] || continue
 CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
 STATE=missing
 [[ ! $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || STATE=$(docker inspect "$CID" --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.State.ExitCode}}')
 case "$STATE" in
 'running healthy '*|'running none '*|'running starting '*) ;;
 'exited '*' 0') note "$SERVICE finished (a one-off task, exit 0)" ;;
 *) printf 'WARN services: %s is %s after the restart; dts-platform/dts-ingestion do not need it, so apply goes on. Check it with docker logs.\n' "$SERVICE" "$STATE" | tee -a "$OUT/advisories.txt" ;;
 esac
done
STAGE=start-target-services; LOGF=''
printf '[6/9] Start ingestion, then platform; verify health and pinned image IDs.\n'
# Sequential startup preserves platform's ingestion dependency without restarting other services.
while IFS=$'\t' read -r SERVICE REF IMAGE_ID; do
 [[ $(docker image inspect "$REF" --format '{{.Id}}') == "$IMAGE_ID" ]] || { echo "STOP: image tag changed for $SERVICE" >&2; exit 1; }
done < "$OUT/images.tsv"
for SERVICE in dts-ingestion dts-platform; do
 # 顺序启动仍要重新检查；healthy 不能证明锁残留，重连客户端也可能改变锁记录。
 # 有锁时必须重新满足零客户端与原锁版本匹配，否则保持原状并退出。
 release_stale_lock "before starting $SERVICE"
 SEEN=$(migration_probe '' 2>> "$OUT/private/probe.stderr" | awk -F '|' '$1 == "L" { print $2 }' || true); FROM=$SEEN; T0=$SECONDS; PFAILS=0
 (cd "$TARGET"; "${COMPOSE[@]}" up -d --no-deps --no-build "$SERVICE") > "$OUT/$SERVICE.start.log" 2>&1
 CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
 [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo "STOP: missing container $SERVICE" >&2; exit 1; }
 EXPECTED=$(awk -F '\t' -v s="$SERVICE" '$1==s{print $3}' "$OUT/images.tsv")
 [[ $(docker inspect "$CID" --format '{{.Image}}') == "$EXPECTED" ]] || { echo "STOP: unexpected runtime image for $SERVICE" >&2; exit 1; }
 read -r STARTED RESTARTS IPS <<< "$(docker inspect "$CID" --format '{{.State.StartedAt}} {{.RestartCount}} {{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}')"
 # The first start after the upgrade runs many changesets. The timeout counts from the last progress (a
 # new changeset or a working migration session), and progress is shown so nobody restarts a slow start;
 # LIMIT keeps a service that never turns healthy but stays busy from being waited on forever.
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
  PROBE=$(migration_probe "$IPS" 2>> "$OUT/private/probe.stderr") || { PROBE=''; PFAILS=$((PFAILS + 1)); }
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
 docker logs --timestamps --since "$STARTED" "$CID" > "$OUT/$SERVICE.log" 2>&1 || true
 if [[ $READY != yes && $WHY == failed ]]; then
  EXITED=$(docker inspect "$CID" --format 'exit={{.State.ExitCode}} oom_killed={{.State.OOMKilled}} restarts={{.RestartCount}}' 2>/dev/null || true)
  # Every restart would only wait on the lock the failed start left behind; end the loop first.
  docker stop "$CID" >> "$OUT/stop.log" 2>&1 || true
  # Refused while the other service is connected; the next run stops the project first and releases it.
  release_stale_lock "left by the failed $SERVICE" 2> "$OUT/private/release-after-$SERVICE.txt" \
   || note "liquibase: lock left in place after the failure (private/release-after-$SERVICE.txt); the next apply stops the project and releases it"
  note "$SERVICE FAILED after $((SECONDS-T0))s ($EXITED); changesets #$FROM -> #${SEEN:-?}; container ${CID:0:12} stopped"
  printf '%s failed during startup. Why, from its log:\n' "$SERVICE" >&2
  awk -f "$FAILURE_AWK" "$OUT/$SERVICE.log" | cut -c1-300 | sed 's/^/  /' >&2
  echo "STOP: $SERVICE failed during startup and was stopped; fix the reason above, then rerun. Full log: $OUT/$SERVICE.log" >&2
  exit 1
 elif [[ $READY != yes ]]; then
  note "$SERVICE NOT HEALTHY after $((SECONDS-T0))s: $WHY; changesets #$FROM -> #${SEEN:-?}; container ${CID:0:12} left running"
  show_sessions "$(migration_probe "$IPS" 2>> "$OUT/private/probe.stderr")" >&2
  echo "STOP: $SERVICE is not healthy: $WHY; full log: $OUT/$SERVICE.log. Do not restart it while a migration session is listed above: an interrupted migration leaves the Liquibase lock held." >&2
  exit 1
 fi
 printf '%s\thealthy\n' "$SERVICE" >> "$OUT/runtime.tsv"
 note "$SERVICE healthy after $((SECONDS-T0))s; changesets #$FROM -> #$(migration_probe '' 2>> "$OUT/private/probe.stderr" | awk -F '|' '$1 == "L" { print $2 }'); container ${CID:0:12}$( ((PFAILS)) && printf '; %s progress probes failed' "$PFAILS")"
done
STAGE=verify-migrations
printf '[7/9] Verify the three retirement changesets actually executed.\n'
docker exec -i "$PG" sh -c 'exec psql -X -At -F "|" -U "$POSTGRES_USER" -d dts_platform -v ON_ERROR_STOP=1' > "$OUT/migrations.tsv" 2> "$OUT/private/migrations.stderr" <<'SQL'
SELECT id,exectype FROM public.databasechangelog WHERE author='codex' AND id IN (
'20260801-03-retire-ingestion-task-direct-dbt',
'20260801-05-retire-modeling-plan-version-review',
'20260801-07-retire-legacy-modeling-plan-sql-model') ORDER BY id;
SQL
while IFS='|' read -r ID KIND; do note "migration $ID: $KIND"; done < "$OUT/migrations.tsv"
awk -F '|' 'NF!=2 || ($2!="EXECUTED" && $2!="RERAN") {bad=1} {seen[$1]++;n++} END {if(n!=3)bad=1;for(k in seen)if(seen[k]!=1)bad=1;exit bad}' "$OUT/migrations.tsv" || { echo "STOP: retirement migration verification failed; see $OUT/migrations.tsv" >&2; exit 1; }
STAGE=start-dependents
printf '[8/9] Start services that wait on ingestion/platform; Airflow remains stopped unless --resume-airflow is explicitly requested.\n'
# Services gated on a healthy ingestion/platform (e.g. dts-platform-webapp) were never created
# while the targets crash-looped. Airflow, and anything reachable only through it, waits for step 9.
: > "$OUT/dependents.tsv"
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
   (cd "$TARGET"; "${COMPOSE[@]}" up -d --no-deps --no-build "$SERVICE") >> "$OUT/dependents.start.log" 2>&1
   CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
  fi
  [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo "STOP: missing container $SERVICE" >&2; exit 1; }
  END=$((SECONDS+WAIT)); READY=no
  while (( SECONDS < END )); do
   STATE=$(docker inspect "$CID" --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}')
   case "$STATE" in 'running healthy'|'running none') READY=yes; break;; 'exited '*|'dead '*|'running unhealthy') break;; esac
   sleep 3
  done
  [[ $READY == yes ]] || { echo "STOP: dependent service $SERVICE is not ready; see $OUT/dependents.start.log" >&2; exit 1; }
  printf '%s\tready\n' "$SERVICE" >> "$OUT/dependents.tsv"
  note "$SERVICE ready"
 done
 [[ $ORDERED == yes ]] || { echo 'STOP: dependency cycle among dependent services' >&2; exit 1; }
 PENDING=("${NEXT[@]}")
done
# Compare once more with everything running. Platform/ingestion migrations never touch these databases,
# but users and background jobs (e.g. the screen clearance retry) may by now, so a difference is shown
# for the acceptance instead of failing an upgrade whose checks above passed.
STAGE=final-preservation
if bash "$CAPTURE" after "$PG" "$OUT/after-startup" --writes-frozen > "$OUT/after-startup.log" 2>&1 \
 && bash "$COMPARE" "$OUT/before" "$OUT/after-startup" "$OUT/comparison-startup" > "$OUT/comparison-startup.log" 2>&1; then
 note "preservation after startup: screens, users and identities unchanged"
else
 printf 'WARN preservation: with the services running, screens, users or identities no longer match the backup (or could not be read); check %s/comparison-startup.log and after-startup.log during the acceptance.\n' "$OUT" | tee -a "$OUT/advisories.txt"
 note "preservation after startup: DIFFERENT or unreadable, see comparison-startup.log"
fi
# Services derive screen snapshots in the background. Defer known per-screen source-configuration
# failures without granting access; infrastructure, stale snapshots and catalog failures still stop.
STAGE=classification-check; LOGF=$OUT/private/classification.stderr
printf '[8/9] Screen classification snapshots (waits up to %ss for the v2.2.3 background migration).\n' "$CLASS_WAIT"
if dts_classification_check "$PG" "$OUT" "$CLASS_WAIT" continue-unresolved; then
 if [[ -s "$OUT/screen-classification-failures.tsv" ]]; then
  note "classification: completed with screen exceptions; see screen-classification-failures.tsv"
 else
  note "classification: every screen has a snapshot"
 fi
else
 note "classification: NOT READY, see screen-classification.tsv"
 printf 'STOP: the services run and the databases are upgraded, but screens are hidden (see above); Airflow stays stopped and COMPLETE is not written. Look again later with diagnose.sh (section 7); a build with the legacy-screen fix derives them on start.\n' >&2
 exit 1
fi
STAGE=resume-airflow
# 默认保持 Airflow 停止，先验收大屏和用户；旧 DAG 不因数据库升级自动恢复调度。
# 只有显式 --resume-airflow 才恢复本次运行前已启动的 Airflow 服务；不改 DAG 暂停标志。
: > "$OUT/airflow.tsv"
mapfile -t HELD < "$OUT/held-services.txt"
if ((${#HELD[@]})) && [[ $HOLD_AIRFLOW == no ]]; then
 printf '[9/9] Resume the Airflow services that were running; DAG pause flags unchanged.\n'
 (cd "$TARGET"; "${COMPOSE[@]}" start "${HELD[@]}") > "$OUT/airflow.start.log" 2>&1
 for SERVICE in "${HELD[@]}"; do
  CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
  [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo "STOP: missing Airflow container $SERVICE" >&2; exit 1; }
  END=$((SECONDS+WAIT)); READY=no
  while (( SECONDS < END )); do
   STATE=$(docker inspect "$CID" --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}')
   case "$STATE" in 'running healthy'|'running none') READY=yes; break;; 'exited '*|'dead '*|'running unhealthy') break;; esac
   sleep 3
  done
  [[ $READY == yes ]] || { echo "STOP: Airflow service $SERVICE is not ready; see $OUT/airflow.start.log" >&2; exit 1; }
  printf '%s\tresumed\n' "$SERVICE" >> "$OUT/airflow.tsv"
  note "$SERVICE resumed"
 done
else
 REASON='none was running'; [[ $HOLD_AIRFLOW == no ]] || REASON='default hold; use --resume-airflow to opt in'
 printf '[9/9] Airflow not resumed (%s).\n' "$REASON"
 for SERVICE in "${HELD[@]}"; do printf '%s\theld\n' "$SERVICE" >> "$OUT/airflow.tsv"; done
fi
(cd "$OUT"; sha256sum run.meta scripts.sha256 images.tsv migrations.tsv runtime.tsv depends-on.tsv dependents.tsv airflow.tsv backup.sha256 > SHA256SUMS)
printf 'complete\n' > "$OUT/COMPLETE"
note "result: PASS"
printf 'PASS: platform and ingestion healthy; retirement migrations executed. Evidence: %s (summary.txt has the > lines)\n' "$OUT"
if grep -q $'\theld$' "$OUT/airflow.tsv"; then
 printf 'Airflow remains stopped (default). After the acceptance, start what ran before:\n  cd %s && %s start %s\n' "$TARGET" "${COMPOSE[*]}" "$(awk -F '\t' '$2 == "held" { print $1 }' "$OUT/airflow.tsv" | xargs)"
fi
printf 'Browser validation of original screens, queries, resources and user permissions is still required.\n'
