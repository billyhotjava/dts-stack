#!/usr/bin/env bash
# Step 01 (read-only): preflight and preview; makes the run directory the later steps work on.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/01-check.sh [--target DIR] [--project NAME] [--compose-file FILE]... [--output DIR]
                               [--timeout SECONDS] [--classification-wait SECONDS] [--drop-old-models] [--legacy-domain-ids FILE]
                               [--resume-airflow|--hold-airflow]
Read-only, like fix-platform-ingestion.sh check: images and programs, Compose dependencies, which
services run and whether what platform/ingestion need is ready, the old-model preview, screen
clearance and secret advisories, the Liquibase lock and the clients of dts_platform, free disk space.
Makes a new run directory <output>/fix-platform-ingestion-steps-<time>-<pid> and prints the next step.
Warnings do not stop this step; steps 02 and later stop on them before changing anything.
--classification-wait (default 600, 0..3600): how long step 09 waits for background classification.
Known per-screen source-configuration failures are listed for individual repair without blocking
the upgrade; these screens stay unavailable. System failures still stop step 09.
The options are kept in the run directory for the later steps (--timeout, --drop-old-models and the
Airflow choice included); 10-airflow.sh can still be told --resume-airflow later.
Steps: 01-check 02-stop 03-backup 04-prepare 05-compare 06-resume 07-start 08-verify 09-dependents
10-airflow; status.sh shows where a run is, mark-done.sh records a step finished by hand.
HELP
 exit 0
fi
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
TARGET=/data/dts-stack; PROJECT=''; ROOT_OUT=/data/dts-upgrade-evidence; WAIT=600; CLASS_WAIT=600; DROP=no; HOLD_AIRFLOW=yes; LEGACY_DOMAIN_IDS=''; FILES=()
while (( $# )); do
 case "$1" in
 --drop-old-models) DROP=yes; shift ;;
 --resume-airflow) HOLD_AIRFLOW=no; shift ;;
 --hold-airflow) HOLD_AIRFLOW=yes; shift ;;
 --target|--project|--compose-file|--output|--timeout|--classification-wait|--legacy-domain-ids)
  [[ $# -ge 2 && -n $2 && $2 != --* ]] || { echo "STOP: missing value for $1" >&2; exit 2; }
  case "$1" in --target) TARGET=$2;; --project) PROJECT=$2;; --compose-file) FILES+=("$2");; --output) ROOT_OUT=$2;; --timeout) WAIT=$2;; --classification-wait) CLASS_WAIT=$2;; --legacy-domain-ids) LEGACY_DOMAIN_IDS=$2;; esac
  shift 2 ;;
 *) echo "STOP: unknown option: $1 (see --help)" >&2; exit 2 ;;
 esac
done
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
[[ $WAIT =~ ^[1-9][0-9]{0,5}$ ]] || { echo 'STOP: invalid timeout' >&2; exit 2; }
[[ $CLASS_WAIT =~ ^[0-9]{1,4}$ ]] && ((CLASS_WAIT <= 3600)) || { echo 'STOP: invalid --classification-wait (0..3600)' >&2; exit 2; }
canonical "$TARGET" && [[ -d $TARGET && -f $TARGET/.env && -f $TARGET/imgversion.conf ]] || { echo 'STOP: target must be an existing canonical absolute directory with its own .env and imgversion.conf' >&2; exit 2; }
PROJECT=${PROJECT:-${TARGET##*/}}
[[ $PROJECT =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ ]] || { echo 'STOP: invalid Compose project' >&2; exit 2; }
((${#FILES[@]})) || FILES=(docker-compose.legacy.yml)
setup_compose
canonical "$ROOT_OUT" && [[ $ROOT_OUT != "$TARGET" && $ROOT_OUT != "$TARGET"/* ]] || { echo 'STOP: --output must be a canonical absolute directory outside the deployment' >&2; exit 2; }
RUN=$ROOT_OUT/fix-platform-ingestion-steps-$(date +%Y%m%d-%H%M%S)-$$
canonical "$RUN" && [[ ! -e $RUN && ! -L $RUN && $TARGET != "$RUN"/* ]] || { echo 'STOP: the run directory must be NEW and outside the deployment' >&2; exit 2; }
install -d -m 700 "$RUN" "$RUN/private" "$RUN/steps"
OUT=$RUN
if [[ -n $LEGACY_DOMAIN_IDS ]]; then
 bash "$V3/lib/legacy-domain-retirement.sh" validate "$LEGACY_DOMAIN_IDS"
 cp -- "$LEGACY_DOMAIN_IDS" "$RUN/private/legacy-domain-ids"
 cp -- "$LEGACY_DOMAIN_IDS.meta" "$RUN/private/legacy-domain-ids.meta"
 LEGACY_DOMAIN_IDS=$RUN/private/legacy-domain-ids
 DOMAIN_EVIDENCE=$(awk -F= '$1=="source_evidence"{print substr($0,length($1)+2)}' "$LEGACY_DOMAIN_IDS.meta")
 sha256sum "$LEGACY_DOMAIN_IDS" "$LEGACY_DOMAIN_IDS.meta" "$DOMAIN_EVIDENCE" > "$RUN/domain-source.sha256"
fi
{
 printf 'declare -g TARGET=%q PROJECT=%q ROOT_OUT=%q WAIT=%q CLASS_WAIT=%q DROP=%q HOLD_AIRFLOW=%q\n' "$TARGET" "$PROJECT" "$ROOT_OUT" "$WAIT" "$CLASS_WAIT" "$DROP" "$HOLD_AIRFLOW"
 printf 'declare -ga FILES=('; printf '%q ' "${FILES[@]}"; printf ')\n'
} > "$RUN/run.env"
printf 'declare -g LEGACY_DOMAIN_IDS=%q\n' "$LEGACY_DOMAIN_IDS" >> "$RUN/run.env"
printf 'mode=steps\ntarget=%s\nproject=%s\nhold_airflow=%s\ndrop_old_models=%s\ntimeout=%s\n' "$TARGET" "$PROJECT" "$HOLD_AIRFLOW" "$DROP" "$WAIT" > "$RUN/run.meta"
begin_step 'Preflight and read-only preview'
DROP_MODELS=(); [[ $DROP == no ]] || DROP_MODELS=(--drop-old-models)
sha256sum "$V3/lib/legacy-domain-retirement.sh" "$STEPS_DIR"/*.sh "$RETIRE" "$CAPTURE" "$COMPARE" "$STATE_LIB" "$CONSOLE_LIB" "$PROBE_SQL" "$RELEASE_SQL" "$REPAIR_SQL" "$CLASSIFY_LIB" "$V3"/sql/{screen,catalog}-classification-check.sql > "$RUN/scripts.sha256"
(cd "$TARGET"; "${COMPOSE[@]}" config) > "$RUN/private/compose.yml" 2> "$RUN/private/compose.stderr"
(cd "$TARGET"; "${COMPOSE[@]}" config --services) > "$RUN/services.txt"
for SERVICE in dts-pg dts-platform dts-ingestion; do grep -Fxq -- "$SERVICE" "$RUN/services.txt" || { echo "STOP: missing Compose service $SERVICE" >&2; exit 1; }; done
awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0} s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc);d=0;next} s&&/^    depends_on:/ {d=1;next} s&&d&&/^    [^ ]/ {d=0} s&&d&&/^      [A-Za-z0-9_.-]+:$/ {x=$0;sub(/^ +/,"",x);sub(/:$/,"",x);print svc "\t" x} s&&d&&/^      - [A-Za-z0-9_.-]+$/ {x=$0;sub(/^ +- /,"",x);print svc "\t" x}' "$RUN/private/compose.yml" > "$RUN/depends-on.tsv"
resolve_pg
if [[ -n $LEGACY_DOMAIN_IDS ]]; then
 bash "$V3/lib/legacy-domain-retirement.sh" preview "$PG" dts_platform "$LEGACY_DOMAIN_IDS" "$RUN/domain-preview"
fi
docker exec "$PG" sh -c 'pg_isready -U "$POSTGRES_USER" -d postgres && command -v pg_dumpall && command -v pg_restore' > "$RUN/private/pg-tools.log" 2>&1
awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0} s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc)} s&&/^    image: / {r=$0;sub(/^    image: /,"",r);gsub(/["\047]/,"",r);print svc "\t" r}' "$RUN/private/compose.yml" > "$RUN/private/resolved-images.tsv"
: > "$RUN/images.tsv"
for SERVICE in dts-platform dts-ingestion; do
 case "$SERVICE" in dts-platform) KEY=IMAGE_DTS_PLATFORM;; dts-ingestion) KEY=IMAGE_DTS_INGESTION;; esac
 REF=$(awk -F= -v k="$KEY" '$1==k{v=substr($0,length(k)+2);n++}END{if(n!=1)exit 1;print v}' "$TARGET/imgversion.conf")
 RESOLVED=$(awk -F '\t' -v s="$SERVICE" '$1==s{v=$2;n++}END{if(n!=1)exit 1;print v}' "$RUN/private/resolved-images.tsv")
 [[ $REF == "$RESOLVED" ]] || { echo "STOP: $SERVICE image differs from imgversion.conf" >&2; exit 1; }
 [[ $(docker image inspect "$REF" --format '{{.Architecture}}') == arm64 ]] || { echo "STOP: missing ARM64 image for $SERVICE" >&2; exit 1; }
 printf '%s\t%s\t%s\n' "$SERVICE" "$REF" "$(docker image inspect "$REF" --format '{{.Id}}')" >> "$RUN/images.tsv"
done
# Both images run /app/app.jar with the same entrypoint, so only the jar's class tree tells them apart.
while IFS=$'\t' read -r SERVICE REF IMAGE_ID; do
 read -r NP NI <<< "$(docker run --rm --network none --entrypoint sh "$IMAGE_ID" -c 'p=$(grep -a -c BOOT-INF/classes/com/yuzhi/dts/platform/ /app/app.jar); i=$(grep -a -c BOOT-INF/classes/com/yuzhi/dts/ingestion/ /app/app.jar); echo "${p:-0} ${i:-0}"' 2>/dev/null)"
 printf '%s\tplatform_classes=%s\tingestion_classes=%s\n' "$SERVICE" "${NP:-?}" "${NI:-?}" >> "$RUN/image-programs.tsv"
 case "$SERVICE:${NP:-}:${NI:-}" in
 dts-platform:[1-9]*:0|dts-ingestion:0:[1-9]*) ;;
 *) echo "STOP: $REF for $SERVICE does not hold the $SERVICE program (jar: platform classes=${NP:-?}, ingestion classes=${NI:-?}); load the correct image, then recreate the container" >&2; exit 1 ;;
 esac
done < "$RUN/images.tsv"
printf 'Current state (lines starting with > are worth writing down):\n'
note "run: steps$( ((${#DROP_MODELS[@]})) && echo ' --drop-old-models'), evidence $RUN"
while IFS=$'\t' read -r SERVICE REF IMAGE_ID; do
 note "$SERVICE image $REF = ${IMAGE_ID:7:12}, $(awk -F '\t' -v s="$SERVICE" '$1 == s { print $2 ", " $3 }' "$RUN/image-programs.tsv")"
 CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE" 2>/dev/null || true)
 if [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]]; then
  note "$SERVICE container ${CID:0:12}: $(docker inspect "$CID" --format 'status {{.State.Status}}, restarts {{.RestartCount}}, last start {{.State.StartedAt}}, exit code {{.State.ExitCode}}' 2>/dev/null || echo unknown)"
 else
  note "$SERVICE container: none"
 fi
done < "$RUN/images.tsv"
DEPS=$(awk -F '\t' '$1 == "dts-platform" { printf " %s", $2 }' "$RUN/depends-on.tsv")
note "compose: dts-platform waits for${DEPS:- nothing}"
[[ " $DEPS " == *' dts-ingestion '* ]] || note "NOTE: the Compose file no longer makes dts-platform wait for dts-ingestion (edited on site). start.sh then starts both at once; the steps are not affected, 07-start.sh starts dts-platform only after dts-ingestion is healthy."
load_graph
STAGE=dependencies
check_dependencies warn
note "running: $(cut -f1 "$RUN/health-$STEP.tsv" | xargs)"
STAGE=read-only-preview; LOGF=$RUN/preview.log
printf '[01] Read-only legacy preview\n'
bash "$RETIRE" preview "$PG" dts_platform "$RUN/preview" "${DROP_MODELS[@]}" > "$RUN/preview.log" 2>&1
grep -E '^NOTICE:  (PREVIEW|NOOP)' "$RUN/preview.log" | sed 's/^NOTICE:  /  /' || true
LOGF=''
STAGE=read-only-advisories
touch "$RUN/advisories.txt"
env_value() { awk -F= -v k="$1" '$1==k{v=substr($0,length(k)+2)}END{gsub(/^["\047]|["\047]$/,"",v);print v}' "$TARGET/.env"; }
# v2.2.3 shows a screen to its creator or grantee only when their personnel clearance covers
# the screen classification; 06patch let creators through regardless.
clearance_report() {
 local kcdb realm
 kcdb=$(env_value PG_DB_KEYCLOAK); kcdb=${kcdb:-dts_keycloak}
 realm=$(env_value KC_REALM); realm=${realm:-S10}
 [[ $kcdb =~ ^[A-Za-z0-9_]+$ && $realm =~ ^[A-Za-z0-9_.-]+$ ]] || return 1
 docker exec -i "$PG" sh -c 'exec psql -X -At -U "$POSTGRES_USER" -d dts_analytics -v ON_ERROR_STOP=1' \
  > "$RUN/private/clearance-screens.tsv" 2> "$RUN/private/clearance.stderr" <<'SQL' || return 1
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
  > "$RUN/private/clearance-levels.tsv" 2>> "$RUN/private/clearance.stderr" <<'SQL' || return 1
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
  }' "$RUN/private/clearance-levels.tsv" "$RUN/private/clearance-screens.tsv" > "$RUN/screen-clearance.tsv" || return 1
}
if clearance_report; then
 LOST=$(awk -F '\t' '$5 != "OK" && $5 != "OVERRIDE"' "$RUN/screen-clearance.tsv" | wc -l)
 if ((LOST)); then
  printf 'WARN screen-clearance: %s screen access(es) need a decision before users can see them on v2.2.3 (clearance below classification or unresolved); raise personnel levels or lower classifications per %s/screen-clearance.tsv, then have the users sign in again.\n' "$LOST" "$RUN" | tee -a "$RUN/advisories.txt"
 else
  printf 'screen-clearance: every creator and user grant covers its screen classification (personnel levels only; step 09 checks the screen classification snapshots).\n'
 fi
else
 printf 'WARN screen-clearance: report unavailable; see %s/private/clearance.stderr.\n' "$RUN" | tee -a "$RUN/advisories.txt"
fi
# A copied database keeps the old site keys; v2.2.3 then cannot read data source credentials.
PLATFORM_CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q dts-platform 2>/dev/null || true)
if [[ $PLATFORM_CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]]; then
 DECRYPT=$(docker logs --since "$(docker inspect "$PLATFORM_CID" --format '{{.State.StartedAt}}')" "$PLATFORM_CID" 2>&1 | grep -c 'Failed to decrypt secrets' || true)
 if (( ${DECRYPT:-0} > 0 )); then
  printf 'WARN secrets: dts-platform logged %s failure(s) to decrypt data source secrets since it started, so the database holds secrets from other site keys. Migrate the old site keys with site-secrets.sh (plan, stop the project, apply), ideally before the first start: only the built-in biadmin source re-encrypts itself.\n' "$DECRYPT" | tee -a "$RUN/advisories.txt"
 fi
fi
STAGE=liquibase-lock
PROBE=$(migration_probe "$(target_ips)")
LOCK_STATE=$(dts_lock_state "$PROBE")
HOLDER=$(awk -F '|' '$1 == "L" { print $4 }' <<< "$PROBE")
note "liquibase state: $LOCK_STATE"
note "liquibase: last changeset $(awk -F '|' '$1 == "L" { print "#" $2 " " $3 }' <<< "$PROBE"); lock ${HOLDER:+held by }${HOLDER:-free}"
CLIENTS=$(clients "$PROBE")
note "dts_platform clients: $(awk -F '|' 'NF > 1 { printf "%s%s %s x%s", (n++ ? ", " : ""), ($8 == "-" ? "OUTSIDE THE PROJECT" : $8), $2, $4 } END { if (!n) printf "none" }' <<< "$CLIENTS")"
if grep -q '|-$' <<< "$CLIENTS"; then
 show_clients "$(grep '|-$' <<< "$CLIENTS")"
 printf 'WARN clients: something outside this Compose project is connected to dts_platform (above; dts-pg publishes its port on the host). If it runs dts-platform or dts-ingestion (e.g. in k8s) it competes for their Liquibase lock and comes back after every stop. Step 02 stops the project and then refuses to continue while it is still connected; stop it first.\n' | tee -a "$RUN/advisories.txt"
fi
if [[ $LOCK_STATE == ACTIVE ]]; then
 printf 'liquibase: a migration is running (lock held by %s):\n' "$HOLDER"; show_sessions "$PROBE"
elif [[ -n $HOLDER ]]; then
 printf 'WARN liquibase: the shared Liquibase lock is held by %s state is %s; only a quiescent, generation-checked stale lock can be released by the steps.\n' "$HOLDER" "$LOCK_STATE" | tee -a "$RUN/advisories.txt"
fi
STAGE=space-check
check_space warn
STAGE=diagnostic
LOGF=$RUN/diagnostic.log
bash "$CAPTURE" before "$PG" "$RUN/diagnostic" > "$RUN/diagnostic.log" 2>&1
LOGF=''
# Step 02 would stop here unless the running platform/ingestion only wait for the lock; tell it now.
if [[ $LOCK_STATE == WAITING || $LOCK_STATE == UNKNOWN ]]; then
 STAGE=liquibase-holder
 HRC=0; holder_not_running "$PROBE" || HRC=$?
 ((HRC == 0)) || { holder_stop "$HRC"; exit 2; }
fi
STAGE=done
printf 'CHECK PASS: nothing was stopped or changed. Evidence and the run directory: %s\n' "$RUN"
[[ ! -s $RUN/advisories.txt ]] || printf 'Handle the WARN lines above before step 02: it stops on missing or unready dependencies, outside clients and too little disk space.\n'
