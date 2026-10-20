#!/usr/bin/env bash
# Controller tests only: real temporary files/gzip/chown-free operations; Docker is mocked.
set -euo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Run as root for the root-only operator entry point'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
OPS=$(cd -- "$HERE/../.." && pwd)
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf 'docker %s\n' "$*" >> "$FAKE_CALLS"
case "$1" in
 image)
  REF=$3; FMT=${@: -1}
  if [[ $FMT == *Architecture* ]]; then echo "${FAKE_ARCH:-arm64}"; exit 0; fi
  N=1; [[ $REF != dts-ingestion:* ]] || N=2
  if [[ ${FAKE_DRIFT:-0} == 1 && -e $FAKE_STATE/prepared ]]; then N=9; fi
  printf 'sha256:%064d\n' "$N" ;;
 inspect)
  CID=$2; FMT=${@: -1}
  case "$FMT" in
   *project.working_dir*) echo "$FAKE_TARGET" ;;
   *com.docker.compose.project*) echo "${FAKE_PG_PROJECT:-fixture}" ;;
   *com.docker.compose.service*) echo "$CID" ;;
   *State.Running*) echo "${FAKE_PG_RUNNING:-true}" ;;
   *State.Status*)
    if [[ ${FAKE_STUCK:-} == "$CID" ]]; then echo 'restarting none'
    elif [[ -e $FAKE_STATE/dstop-$CID && ! -e $FAKE_STATE/up-$CID ]]; then echo 'exited none'
    elif [[ ${FAKE_UNHEALTHY:-} == "$CID" ]]; then echo 'running unhealthy'
    else echo 'running healthy'; fi ;;
   '{{.Id}}') echo "$CID" ;;
   '{{.Image}}') N=1; [[ $CID != dts-ingestion ]] || N=2; printf 'sha256:%064d\n' "$N" ;;
   *) printf 'image=fixture\n' ;;
  esac ;;
 ps)
  [[ ${FAKE_DOCKER_FAILURE:-0} == 0 ]] || exit 99
  printf 'dts-pg\n'
  if [[ ! -e $FAKE_STATE/stopped ]]; then
   printf 'dts-admin\ndts-airflow-scheduler\ndts-proxy\n'
   [[ ${FAKE_ORPHAN:-0} == 0 ]] || printf 'orphan-service\n'
  fi ;;
 exec)
  if [[ $* == *'exec pg_dumpall'* ]]; then
   printf -- '-- fixture full cluster and roles dump\n'
   [[ ${FAKE_BACKUP_FAILURE:-0} == 0 ]] || exit 55
  elif [[ $2 == -i ]]; then
   SQL=$(cat)
   if [[ $SQL == *'screen-clearance:screens'* ]]; then
    [[ ${FAKE_CLEARANCE:-} != fail ]] || exit 3
    if [[ ${FAKE_CLEARANCE:-} == blocked ]]; then
     printf 'S\t2\tCONFIDENTIAL\tgaoxin\tdevice\nS\t3\tPUBLIC\tbob\tpublic\n'
     printf 'G\t2\tUSER\tcarol\tVIEWER\tt\nG\t2\tUSER\tdave\tMANAGER\tf\nG\t2\tROLE\tROLE_X\tVIEWER\tf\n'
    else printf 'S\t1\tSECRET\talice\tok\n'; fi
   elif [[ $SQL == *'screen-clearance:levels'* ]]; then
    printf 'alice\tGENERAL\ngaoxin\tGENERAL\ncarol\tGENERAL\ndave\tIMPORTANT\n'
   elif [[ $SQL == *'SELECT id,exectype'* ]]; then
    KIND=EXECUTED; [[ ${FAKE_MARK_RAN:-0} == 0 ]] || KIND=MARK_RAN
    printf '20260801-03-retire-ingestion-task-direct-dbt|%s\n' "$KIND"
    printf '20260801-05-retire-modeling-plan-version-review|EXECUTED\n'
    if [[ ${FAKE_MISSING_MIGRATION:-0} == 0 ]]; then printf '20260801-07-retire-legacy-modeling-plan-sql-model|EXECUTED\n'; fi
   else
    VALUE=0
    if [[ ${FAKE_DIFFERENCE:-0} == 1 && -e $FAKE_STATE/prepared ]]; then VALUE=1; fi
    printf 'COUNT\tfixture\t%s\n' "$VALUE"
   fi
  else printf 'ready\n'; fi ;;
 stop) touch "$FAKE_STATE/dstop-$2" ;;
 logs) [[ ${FAKE_DECRYPT:-0} == 0 ]] || echo 'WARN InfraSecretService : Failed to decrypt secrets for data source a0: Tag mismatch' ;;
 *) exit 98 ;;
esac
MOCK
cat > "$T/bin/docker-compose" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf 'compose %s\n' "$*" >> "$FAKE_CALLS"
while (( $# )); do
 case "$1" in -p|--project-directory|-f) shift 2;; *) break;; esac
done
case "$1" in
 config)
  if [[ ${2:-} == --services ]]; then printf 'dts-pg\ndts-platform\ndts-ingestion\ndts-platform-webapp\ndts-admin\ndts-proxy\ndts-airflow-scheduler\n'; else
   # Long-form depends_on as rendered by docker-compose 1.29 config.
   printf 'services:\n  dts-airflow-scheduler:\n    depends_on:\n      dts-platform:\n        condition: service_started\n    image: dts-airflow-om:2.9.3-om\n'
   printf '  dts-ingestion:\n    depends_on:\n      dts-pg:\n        condition: service_healthy\n    image: dts-ingestion:1.0.0\n'
   printf '  dts-platform:\n    depends_on:\n      dts-ingestion:\n        condition: service_healthy\n    image: %s\n' "${FAKE_PLATFORM_REF:-dts-platform:1.0.0}"
   printf '  dts-platform-webapp:\n    depends_on:\n      dts-platform:\n        condition: service_healthy\n    image: dts-platform-webapp:1.0.0\n'
  fi ;;
 ps) [[ $3 == dts-platform-webapp && ! -e $FAKE_STATE/up-dts-platform-webapp ]] || echo "$3" ;;
 stop) touch "$FAKE_STATE/stopped" ;;
 up) touch "$FAKE_STATE/up-${@: -1}" ;;
 start|logs) : ;;
 *) exit 97 ;;
esac
MOCK
chmod +x "$T/bin/"*
export PATH="$T/bin:$PATH"
# `! grep` never trips set -e, so negative assertions must fail explicitly.
absent() { if grep -Eq -- "$1" "$FAKE_CALLS"; then echo "FAIL $CASE: unexpected call matching $1" >&2; exit 1; fi; }
N=0
for CASE in help check success no_yes missing_helper docker_failure pg_stopped project_mismatch image_mismatch wrong_arch backup_failure prepare_failure preservation_difference dependency_failure ingestion_health platform_health missing_migration mark_ran image_drift running_orphan evidence_exists evidence_in_target timeout_invalid override restart_loop_stuck dependent_health hold_airflow airflow_health clearance_warn clearance_unavailable decrypt_warn; do
 C="$T/$CASE"; P="$C/upgrade/v2/phases3"; Q="$C/upgrade/v2/phase2"
 mkdir -p "$P" "$Q" "$C/target" "$C/state"
 cp "$HERE/01-fix-platform-ingestion.sh" "$P/"
 cp "$OPS/v2/phase2/01-capture-preservation.sh" "$OPS/v2/phase2/02-compare-preservation.sh" "$Q/"
 cp "$OPS/v2/phase2/analytics-dependencies.sql" "$OPS/v2/phase2/keycloak-extras.sql" "$Q/"
 cp "$OPS/screen-inventory-tsv.sql" "$OPS/admin-inventory-tsv.sql" "$OPS/keycloak-inventory-tsv.sql" "$C/upgrade/"
 cat > "$Q/07-prepare-legacy-model-retirement.sh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf 'retire %s\n' "$*" >> "$FAKE_CALLS"
if [[ $1 == apply ]]; then
 [[ ${FAKE_PREPARE_FAILURE:-0} == 0 ]] || exit 56
 touch "$FAKE_STATE/prepared"
fi
mkdir -p "$4"
printf 'fixture preparation %s\n' "$1"
MOCK
 printf 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\n' > "$C/target/imgversion.conf"
 : > "$C/target/.env"; : > "$C/target/docker-compose.legacy.yml"
 export FAKE_TARGET="$C/target" FAKE_CALLS="$C/calls" FAKE_STATE="$C/state"
 : > "$FAKE_CALLS"
 unset FAKE_DOCKER_FAILURE FAKE_PG_RUNNING FAKE_PG_PROJECT FAKE_PLATFORM_REF FAKE_ARCH FAKE_BACKUP_FAILURE FAKE_PREPARE_FAILURE FAKE_DIFFERENCE FAKE_UNHEALTHY FAKE_MISSING_MIGRATION FAKE_MARK_RAN FAKE_DRIFT FAKE_ORPHAN FAKE_STUCK FAKE_CLEARANCE FAKE_DECRYPT
 EXPECT=fail
 CMD=(bash "$P/01-fix-platform-ingestion.sh" apply --yes --target "$FAKE_TARGET" --project fixture --output "$C/output" --timeout 1)
 case "$CASE" in
 help) EXPECT=pass; CMD=(bash "$P/01-fix-platform-ingestion.sh" --help) ;;
 check) EXPECT=pass; CMD=(bash "$P/01-fix-platform-ingestion.sh" check --target "$FAKE_TARGET" --project fixture --output "$C/output" --timeout 1) ;;
 success) EXPECT=pass ;;
 no_yes) CMD=(bash "$P/01-fix-platform-ingestion.sh" apply) ;;
 missing_helper) rm "$Q/07-prepare-legacy-model-retirement.sh" ;;
 docker_failure) export FAKE_DOCKER_FAILURE=1 ;;
 pg_stopped) export FAKE_PG_RUNNING=false ;;
 project_mismatch) export FAKE_PG_PROJECT=other ;;
 image_mismatch) export FAKE_PLATFORM_REF=dts-platform:wrong ;;
 wrong_arch) export FAKE_ARCH=amd64 ;;
 backup_failure) export FAKE_BACKUP_FAILURE=1 ;;
 prepare_failure) export FAKE_PREPARE_FAILURE=1 ;;
 preservation_difference) export FAKE_DIFFERENCE=1 ;;
 dependency_failure) export FAKE_UNHEALTHY=dts-admin ;;
 ingestion_health) export FAKE_UNHEALTHY=dts-ingestion ;;
 platform_health) export FAKE_UNHEALTHY=dts-platform ;;
 missing_migration) export FAKE_MISSING_MIGRATION=1 ;;
 mark_ran) export FAKE_MARK_RAN=1 ;;
 image_drift) export FAKE_DRIFT=1 ;;
 running_orphan) export FAKE_ORPHAN=1 ;;
 evidence_exists) mkdir "$C/output" ;;
 evidence_in_target) CMD=(bash "$P/01-fix-platform-ingestion.sh" apply --yes --target "$FAKE_TARGET" --project fixture --output "$FAKE_TARGET/output") ;;
 timeout_invalid) CMD+=(--timeout invalid) ;;
 override) EXPECT=pass; : > "$FAKE_TARGET/site.yml"; CMD+=(--compose-file docker-compose.legacy.yml --compose-file site.yml) ;;
 restart_loop_stuck) export FAKE_STUCK=dts-platform ;;
 dependent_health) export FAKE_UNHEALTHY=dts-platform-webapp ;;
 hold_airflow) EXPECT=pass; CMD+=(--hold-airflow) ;;
 airflow_health) export FAKE_UNHEALTHY=dts-airflow-scheduler ;;
 clearance_warn|clearance_unavailable|decrypt_warn)
  EXPECT=pass; CMD=(bash "$P/01-fix-platform-ingestion.sh" check --target "$FAKE_TARGET" --project fixture --output "$C/output" --timeout 1)
  case "$CASE" in clearance_warn) export FAKE_CLEARANCE=blocked ;; clearance_unavailable) export FAKE_CLEARANCE=fail ;; decrypt_warn) export FAKE_DECRYPT=1 ;; esac ;;
 esac
 set +e
 "${CMD[@]}" > "$C/result.log" 2>&1
 RC=$?
 set -e
 if [[ $EXPECT == pass && $RC != 0 || $EXPECT == fail && $RC == 0 ]]; then cat "$C/result.log"; echo "FAIL $CASE: unexpected exit $RC" >&2; exit 1; fi
 if [[ $EXPECT == fail ]]; then [[ ! -e $C/output/COMPLETE ]]; fi
 case "$CASE" in
 help|no_yes|missing_helper|docker_failure|pg_stopped|project_mismatch|image_mismatch|wrong_arch|running_orphan|evidence_exists|evidence_in_target|timeout_invalid)
  absent '^compose .* (stop|start|up) ' ;;
 check)
  absent '^compose .* (stop|start|up) '
  grep -qx $'1\tSECRET\tcreator:alice\tGENERAL\tOK\tok' "$C/output/screen-clearance.tsv"
  if grep -q '^WARN' "$C/result.log"; then echo "FAIL $CASE: unexpected warning" >&2; exit 1; fi ;;
 clearance_warn)
  absent '^compose .* (stop|start|up) '
  # GENERAL creator of a CONFIDENTIAL screen is shut out; a level_override VIEWER and an IMPORTANT
  # manager are fine; a role grant needs review; PUBLIC screens are not listed.
  grep -qx $'2\tCONFIDENTIAL\tcreator:gaoxin\tGENERAL\tBLOCKED\tdevice' "$C/output/screen-clearance.tsv"
  grep -qx $'2\tCONFIDENTIAL\tuser:carol/VIEWER\tGENERAL\tOVERRIDE\tdevice' "$C/output/screen-clearance.tsv"
  grep -qx $'2\tCONFIDENTIAL\tuser:dave/MANAGER\tIMPORTANT\tOK\tdevice' "$C/output/screen-clearance.tsv"
  grep -qx $'2\tCONFIDENTIAL\trole:ROLE_X/VIEWER\t-\tREVIEW\tdevice' "$C/output/screen-clearance.tsv"
  if grep -q $'^3\t' "$C/output/screen-clearance.tsv"; then echo "FAIL $CASE: PUBLIC screen listed" >&2; exit 1; fi
  grep -q '^WARN screen-clearance: 2 screen access' "$C/result.log" ;;
 clearance_unavailable)
  grep -q '^WARN screen-clearance: report unavailable' "$C/result.log"
  grep -q '^CHECK PASS' "$C/result.log" ;;
 decrypt_warn)
  grep -q '^WARN secrets: dts-platform logged 1 failure' "$C/result.log"
  grep -q '^CHECK PASS' "$C/result.log" ;;
 backup_failure|restart_loop_stuck) absent '^retire apply ' ;;
 prepare_failure|preservation_difference) absent '^compose .* (start|up) ' ;;
 dependency_failure|image_drift) absent '^compose .* up ' ;;
 ingestion_health) absent '^compose .* up .*dts-platform$' ;;
 dependent_health) absent '^compose .* start .*dts-airflow-' ;;
 hold_airflow)
  [[ -f $C/output/COMPLETE ]]
  absent '^compose .* (start|up) .*dts-airflow-'
  grep -qx $'dts-airflow-scheduler\theld' "$C/output/airflow.tsv" ;;
 success|override)
  [[ -f $C/output/COMPLETE ]]
  (cd "$C/output"; sha256sum --quiet -c SHA256SUMS; sha256sum --quiet -c backup.sha256)
  gzip -t "$C/output/pg-cluster.before.sql.gz"
  grep -qx dts-airflow-scheduler "$C/output/held-services.txt"
  absent '^compose .* up .*dts-airflow-'
  FIRST=$(grep -n '^compose .* up .*dts-ingestion$' "$FAKE_CALLS" | cut -d: -f1)
  SECOND=$(grep -n '^compose .* up .*dts-platform$' "$FAKE_CALLS" | cut -d: -f1)
  (( FIRST < SECOND ))
  # Restart-looping targets were absent from docker ps; they must still be stopped before cleanup.
  APPLY=$(grep -n '^retire apply ' "$FAKE_CALLS" | cut -d: -f1)
  for SERVICE in dts-ingestion dts-platform; do
   STOPPED=$(grep -n "^docker stop $SERVICE\$" "$FAKE_CALLS" | head -n 1 | cut -d: -f1)
   [[ -n $STOPPED ]]
   (( STOPPED < APPLY ))
  done
  WEBAPP=$(grep -n '^compose .* up .*dts-platform-webapp$' "$FAKE_CALLS" | cut -d: -f1)
  [[ -n $WEBAPP ]]
  (( SECOND < WEBAPP ))
  grep -qx $'dts-platform-webapp\tready' "$C/output/dependents.tsv"
  # Airflow is held through the migration and resumed only after the dependents are ready.
  AIRFLOW=$(grep -n '^compose .* start .*dts-airflow-scheduler' "$FAKE_CALLS" | cut -d: -f1)
  [[ -n $AIRFLOW ]]
  (( WEBAPP < AIRFLOW ))
  grep -qx $'dts-airflow-scheduler\tresumed' "$C/output/airflow.tsv" ;;
 esac
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s phase3 controller cases; mocked Docker/retirement, real filesystem/gzip and preservation comparison; no live deployment or database operations.\n' "$N"
