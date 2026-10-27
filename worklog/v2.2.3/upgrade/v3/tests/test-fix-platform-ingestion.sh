#!/usr/bin/env bash
# Controller tests only: real temporary files/gzip/chown-free operations; Docker is mocked.
set -euo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Run as root for the root-only operator entry point'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
ARGS=$*; printf 'docker %s\n' "${ARGS//$'\n'/ }" >> "$FAKE_CALLS"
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
   *Mounts*) echo "$FAKE_TARGET/services/dts-pg/data" ;;
   '{{.State.StartedAt}}') echo 2026-10-21T01:00:00.000000000Z ;;
   *IPAddress*com.docker.compose.service*) case $CID in dts-ingestion) IP=11;; dts-platform) IP=17;; dts-pg) IP=2;; *) IP=30;; esac; echo "172.28.0.$IP |$CID" ;;
   *Config.Hostname*) if [[ ${FAKE_OWNER_CURRENT:-0} == 1 ]]; then echo dts-platform; else echo old-unrelated-host; fi ;;
   *project.working_dir*)
    if [[ ${FAKE_LATE_PATH:-0} == 1 && $CID == dts-admin && -e $FAKE_STATE/dumped ]]; then echo /another/deployment; else echo "$FAKE_TARGET"; fi ;;
   *com.docker.compose.project*) echo "${FAKE_PG_PROJECT:-fixture}" ;;
   *com.docker.compose.service*) echo "$CID" ;;
   *State.Running*) echo "${FAKE_PG_RUNNING:-true}" ;;
   *State.Status*)
    if [[ ${FAKE_STUCK:-} == "$CID" ]]; then S='restarting none'
    elif [[ -e $FAKE_STATE/dstop-$CID && ! -e $FAKE_STATE/up-$CID ]]; then S='exited none'
    elif [[ ${FAKE_UNHEALTHY:-} == "$CID" ]]; then S='running unhealthy'
    elif [[ ${FAKE_SLOW:-} == "$CID" && $(cat "$FAKE_STATE/probes" 2>/dev/null || echo 0) -lt 3 ]]; then S='running starting'
    elif [[ ${FAKE_LONG_UPDATE:-} == "$CID" && $(cat "$FAKE_STATE/longprobes" 2>/dev/null || echo 0) -lt 4 ]]; then S='running starting'
    elif [[ ${FAKE_CRASH:-} == "$CID" && -e $FAKE_STATE/up-$CID ]]; then S='restarting unhealthy'
    # FAKE_ONESHOT: a one-off task that runs to completion once it is started again.
    elif [[ ${FAKE_ONESHOT:-} == "$CID" && -e $FAKE_STATE/up-$CID ]]; then S='exited none'
    else S='running healthy'; fi
    # A crash-looping target has restarted since step 6 read its start time.
    RC=0; [[ ${FAKE_CRASH:-} != "$CID" ]] || RC=1
    if [[ $FMT == *StartedAt* ]]; then echo "$S 2026-10-21T01:00:00.000000000Z $RC"
    elif [[ $FMT == *ExitCode* ]]; then echo "$S 0"
    else echo "$S"; fi ;;
   *StartedAt*IPAddress*) IP=11; [[ $CID != dts-platform ]] || IP=17; echo "2026-10-21T01:00:00.000000000Z 0 172.28.0.$IP " ;;
   *IPAddress*) IP=11; [[ $CID != dts-platform ]] || IP=17; echo "172.28.0.$IP " ;;
   *ExitCode*) echo 'exit=1 oom_killed=false restarts=1' ;;
   '{{.Id}}') echo "$CID" ;;
   '{{.Name}}') echo "/$CID" ;;
   '{{.Image}}') N=1; [[ $CID != dts-ingestion ]] || N=2; printf 'sha256:%064d\n' "$N" ;;
   *) printf 'image=fixture\n' ;;
  esac ;;
 ps)
  [[ ${FAKE_DOCKER_FAILURE:-0} == 0 ]] || exit 99
  printf 'dts-pg\n'
  # Targets run when apply started them, or from the beginning with FAKE_LOOP (a restart loop).
  for S in dts-ingestion dts-platform; do
   if [[ ${FAKE_LOOP:-0} == 1 && ! -e $FAKE_STATE/stopped ]] || [[ -e $FAKE_STATE/up-$S && ! -e $FAKE_STATE/dstop-$S ]]; then echo "$S"; fi
  done
  if [[ ! -e $FAKE_STATE/stopped ]]; then
   [[ ${FAKE_ADMIN_DOWN:-0} == 1 ]] || printf 'dts-admin\n'
   [[ -z ${FAKE_EXTRA:-} ]] || echo "$FAKE_EXTRA"
   printf 'dts-airflow-scheduler\ndts-proxy\n'
   [[ ${FAKE_ORPHAN:-0} == 0 ]] || printf 'orphan-service\n'
  else
   # A restart policy brings a container back after compose stop, during the backup, or forever.
   if [[ -n ${FAKE_KEEP:-} ]]; then echo "$FAKE_KEEP"
   elif [[ -n ${FAKE_RETURN:-} && ! -e $FAKE_STATE/dstop-$FAKE_RETURN ]]; then echo "$FAKE_RETURN"
   elif [[ -n ${FAKE_RETURN_LATE:-} && -e $FAKE_STATE/dumped && ! -e $FAKE_STATE/dstop-$FAKE_RETURN_LATE ]]; then echo "$FAKE_RETURN_LATE"; fi
  fi ;;
 exec)
  if [[ $* == *'exec pg_dumpall'* ]]; then
   printf -- '-- fixture full cluster and roles dump\n'; touch "$FAKE_STATE/dumped"
   [[ -z ${FAKE_DUMP_SLOW:-} ]] || sleep "$FAKE_DUMP_SLOW"
   [[ ${FAKE_BACKUP_FAILURE:-0} == 0 ]] || exit 55
  elif [[ $2 == -i ]]; then
   SQL=$(cat)
   if [[ $SQL == *'classification-check:screens'* ]]; then
    # FAKE_CLASSIFY: ok (default), missing (the v2.2.3 migration failed), floor (06patch level kept),
    # pending (snapshot appears on the second look), unreadable.
    { case ${FAKE_CLASSIFY:-ok} in
     ok) printf 'R|APPLY_COMPLETE|1|1|0|\nS|1|SECRET|t|f|APPLIED||ok\n' ;;
     floor) printf 'R|APPLY_COMPLETE|2|2|0|\nS|1|SECRET|t|f|APPLIED||ok\nS|2|CONFIDENTIAL|t|t|APPLIED||device\n' ;;
     missing) printf 'R|FAILED|2|1|1|Platform classification contract call failed\nS|1|SECRET|t|f|APPLIED||ok\nS|2|CONFIDENTIAL|f|f|FAILED|Platform classification contract call failed|device\n' ;;
     pending|retry)
      K=$(( $(cat "$FAKE_STATE/classify" 2>/dev/null || echo 0) + 1 )); echo "$K" > "$FAKE_STATE/classify"
      if ((K < 2)); then
       R='none|0|0|0|'; [[ ${FAKE_CLASSIFY:-} != retry ]] || R='FAILED|1|0|1|Platform classification contract call failed: ResourceAccessException I/O error on POST request for "http://dts-platform:8081/api/catalog/classifications/consumers/sql-sources"'
       printf 'R|%s\nS|1|SECRET|f|f|-||ok\n' "$R"
      else printf 'R|APPLY_COMPLETE|1|1|0|\nS|1|SECRET|t|f|APPLIED||ok\n'; fi ;;
     unresolved) printf 'R|FAILED|2|1|1|Screen contains data sources without classification identity: component.sqlConfig:sql:未绑定有效数据库\nS|1|SECRET|t|f|APPLIED||ok\nS|2|CONFIDENTIAL|f|f|FAILED|Screen contains data sources without classification identity: component.sqlConfig:sql:未绑定有效数据库|device\n' ;;
     unreadable) exit 3 ;;
    esac; } | awk -F '|' -v OFS='|' '$1 == "S" { print $0, ($4 == "t" ? "snapshot-" $2 : ""), ($4 == "t" ? "1" : ""), ""; next } { print }'
    printf 'Z|classification-check-v1\n'
   elif [[ $SQL == *'classification-check:catalog'* ]]; then
    case ${FAKE_CATALOG:-done} in
     done) printf 'P|APPLY_COMPLETE|8|8|0|8|0|0|\n' ;;
     none) printf 'P|none|0|0|0|0|0|0|\nL|bi_report_link|8\nL|catalog_dataset|0\n' ;;
     failed) printf 'P|FAILED|8|8|0|6|2|0|fixture catalog failure\n' ;;
     running) printf 'P|APPLY_RUNNING|8|8|0|6|0|0|\n' ;;
     stale) printf 'P|APPLY_COMPLETE|8|8|0|8|0|0|\n' ;;
     # Unclassified datasets are BLOCKED and end the run RECONCILIATION_FAILED; only lowered/missing items matter.
     blocked) printf 'P|RECONCILIATION_FAILED|141|8|133|8|0|0|\n' ;;
     lowered) printf 'P|RECONCILIATION_FAILED|141|8|133|8|0|2|\n' ;;
    esac
    FRESH=t; [[ ${FAKE_CATALOG:-} != stale ]] || FRESH=f
    printf 'C|screen:1|CURRENT|snapshot-1|1|SECRET|%s\nC|screen:2|CURRENT|snapshot-2|1|CONFIDENTIAL|t\n' "$FRESH"
    printf 'N|8\nZ|classification-check-v1\n'
   elif [[ $SQL == *'screen-clearance:screens'* ]]; then
    [[ ${FAKE_CLEARANCE:-} != fail ]] || exit 3
    if [[ ${FAKE_CLEARANCE:-} == blocked ]]; then
     printf 'S\t2\tCONFIDENTIAL\tgaoxin\tdevice\nS\t3\tPUBLIC\tbob\tpublic\n'
     printf 'G\t2\tUSER\tcarol\tVIEWER\tt\nG\t2\tUSER\tdave\tMANAGER\tf\nG\t2\tROLE\tROLE_X\tVIEWER\tf\n'
    else printf 'S\t1\tSECRET\talice\tok\n'; fi
   elif [[ $SQL == *'screen-clearance:levels'* ]]; then
    printf 'alice\tGENERAL\ngaoxin\tGENERAL\ncarol\tGENERAL\ndave\tIMPORTANT\n'
   elif [[ $SQL == *'space:sizes'* ]]; then
    printf '%s|%s\n' "${FAKE_DB_BYTES:-1048576}" 524288
   elif [[ $SQL == *'liquibase:probe'* ]]; then
    [[ ${FAKE_PROBE_FAILURE:-0} == 0 ]] || exit 71
    [[ ${FAKE_PROBE_SLOW:-0} == 0 ]] || exec sleep 30
    if [[ ${FAKE_PROBE_PARTIAL:-0} == 1 ]]; then echo 'L|100|partial|'; exit 0; fi
    if [[ ${FAKE_NULL_HOLDER:-0} == 1 ]]; then printf 'L|100|fixture|\nH|1||\nZ|probe-complete-v2\n'; exit 0; fi
    # FAKE_SLOW: each probe after the slow target started sees one more changeset.
    N=0
    if [[ -n ${FAKE_SLOW:-} && -e $FAKE_STATE/up-$FAKE_SLOW ]]; then N=$(( $(cat "$FAKE_STATE/probes" 2>/dev/null || echo 0) + 1 )); echo "$N" > "$FAKE_STATE/probes"; fi
    # FAKE_PROBE_FLAKY: once platform started, every second probe fails (busy PG, timeout).
    if [[ ${FAKE_PROBE_FLAKY:-0} == 1 && -e $FAKE_STATE/up-dts-platform ]]; then F=$(( $(cat "$FAKE_STATE/flaky" 2>/dev/null || echo 0) + 1 )); echo "$F" > "$FAKE_STATE/flaky"; (( F % 2 )) || exit 71; fi
    LONG=0
    if [[ -n ${FAKE_LONG_UPDATE:-} && -e $FAKE_STATE/up-$FAKE_LONG_UPDATE ]]; then LONG=1; echo $(( $(cat "$FAKE_STATE/longprobes" 2>/dev/null || echo 0) + 1 )) > "$FAKE_STATE/longprobes"; fi
    LOCK=''
    # FAKE_CRASH: the crashed platform left the lock it took on its first start.
    if [[ ${FAKE_BUSY:-0} == 1 || ( ${FAKE_FOREIGN:-} == late && -e $FAKE_STATE/prepared ) || ( ! -e $FAKE_STATE/released && ( ${FAKE_STALE:-0} == 1 || ( -n ${FAKE_CRASH:-} && -e $FAKE_STATE/up-${FAKE_CRASH:-} ) ) ) ]]; then LOCK='dts-platform (172.28.0.11) since 2026-10-21 09:00:00'; fi
    printf 'L|%s|20261019-04-fixture|%s\n' "$((100 + N))" "$LOCK"
    [[ -z $LOCK ]] || printf 'H|1|dts-platform (172.28.0.11)|2026-10-21 09:00:00\n'
    [[ ${FAKE_BUSY:-0} == 0 || ! $* =~ ips=[^[:space:]] ]] || printf 'S|4242|active|-|120|CREATE INDEX CONCURRENTLY ux ON t ((a || b))\nB|4242|77|172.28.0.9|idle in transaction|900|SELECT 1\n'
    [[ ${FAKE_WAITING:-0} == 0 || ! $* =~ ips=[^[:space:]] ]] || printf 'S|4242|active|-|0|SELECT LOCKED FROM public.databasechangeloglock WHERE ID=1\n'
    [[ ${FAKE_ORDINARY:-0} == 0 || ! $* =~ ips=[^[:space:]] ]] || printf 'S|4242|active|-|0|SELECT 1\n'
    [[ $LONG == 0 || ! $* =~ ips=[^[:space:]] ]] || printf 'S|4310|active|-|30|UPDATE public.big SET x = 1\n'
    # FAKE_POLL: the container with the holder's host name polls the lock every 10s (1), or works (busy).
    if [[ -n ${FAKE_POLL:-} && $* =~ ips=[^[:space:]] ]]; then
     K=$(( $(cat "$FAKE_STATE/polls" 2>/dev/null || echo 0) + 1 )); echo "$K" > "$FAKE_STATE/polls"
     printf "Q|4301|172.28.0.17|idle|900.000|SET application_name = 'PostgreSQL JDBC Driver'\n"
     if [[ $FAKE_POLL == busy ]]; then printf 'S|4302|active|-|5|UPDATE public.ingestion_task SET x = 1\n'
     else printf 'Q|4300|172.28.0.17|idle|%s.004|ROLLBACK\n' "$((1000 + 10 * K))"; fi
    fi
    # Every running platform/ingestion keeps its connection pool open.
    for S in dts-ingestion dts-platform; do
     IP=11; [[ $S != dts-platform ]] || IP=17
     if [[ ${FAKE_LOOP:-0} == 1 && ! -e $FAKE_STATE/stopped ]] || [[ -e $FAKE_STATE/up-$S && ! -e $FAKE_STATE/dstop-$S ]]; then printf 'C|172.28.0.%s|PostgreSQL JDBC Driver|10|0|0|0\n' "$IP"; fi
    done
    # FAKE_FOREIGN: a client outside the project (e.g. a k8s pod) is connected throughout, or from step 4 on.
    if [[ ${FAKE_FOREIGN:-} == always || ( ${FAKE_FOREIGN:-} == late && -e $FAKE_STATE/prepared ) ]]; then printf 'C|10.244.1.5|PostgreSQL JDBC Driver|3|1|1|42\n'; fi
    [[ -e $FAKE_STATE/stopped ]] || printf 'C|172.28.0.30|PostgreSQL JDBC Driver|2|0|0|0\n'
    printf 'Z|probe-complete-v2\n'
   elif [[ $SQL == *'liquibase:repair'* ]]; then
    [[ ${FAKE_HALF_INDEX:-0} == 0 ]] || echo 'NOTICE:  REPAIRED 20260815-01: dropped uk_model_release_candidate_active_plan_published_history left by an interrupted run; the changeset reruns' >&2
   elif [[ $SQL == *'liquibase:release'* ]]; then
    [[ ${FAKE_LOCK_CHANGED:-0} == 0 ]] || { echo LOCK_CHANGED; exit 3; }
    [[ ${FAKE_CLIENT_RECONNECT:-0} == 0 ]] || { echo CLIENT_RECONNECTED >&2; exit 4; }
    if [[ ! -e $FAKE_STATE/released ]] && [[ ${FAKE_STALE:-0} == 1 || ( -n ${FAKE_CRASH:-} && -e $FAKE_STATE/up-$FAKE_CRASH ) ]]; then
     echo RELEASED; touch "$FAKE_STATE/released"; echo 'sql release' >> "$FAKE_CALLS"
    fi
   elif [[ $SQL == *'SELECT id,exectype'* ]]; then
    KIND=EXECUTED; [[ ${FAKE_MARK_RAN:-0} == 0 ]] || KIND=MARK_RAN
    printf '20260801-03-retire-ingestion-task-direct-dbt|%s\n' "$KIND"
    printf '20260801-05-retire-modeling-plan-version-review|EXECUTED\n'
    if [[ ${FAKE_MISSING_MIGRATION:-0} == 0 ]]; then printf '20260801-07-retire-legacy-modeling-plan-sql-model|EXECUTED\n'; fi
   else
    VALUE=0
    if [[ ${FAKE_DIFFERENCE:-0} == 1 && -e $FAKE_STATE/prepared ]]; then VALUE=1; fi
    if [[ ${FAKE_STARTUP_DIFFERENCE:-0} == 1 && -e $FAKE_STATE/up-dts-platform ]]; then VALUE=1; fi
    printf 'COUNT\tfixture\t%s\n' "$VALUE"
   fi
  else printf 'ready\n'; fi ;;
 stop) touch "$FAKE_STATE/dstop-$2" ;;
 run) # jar class counts: image ...1 is platform, ...2 ingestion; FAKE_SWAP puts ingestion behind the platform tag
  [[ $2 == --rm && $3 == --network && $4 == none ]] || exit 97
  if [[ $7 == *1 && ${FAKE_SWAP:-0} == 0 ]]; then echo '7768 0'; else echo '0 766'; fi ;;
 logs)
  [[ ${FAKE_DECRYPT:-0} == 0 ]] || echo 'WARN InfraSecretService : Failed to decrypt secrets for data source a0: Tag mismatch'
  # FAKE_CRASH: the first start halts on 05, every restart then waits on the lock it left.
  if [[ -n ${FAKE_CRASH:-} && $* == *--since* ]]; then printf '%s\n' \
   '2026-10-21T01:00:01Z :: Running Spring Boot 3.4.5 :: Startup profile(s) prod ::' \
   '2026-10-21T01:00:30Z 2026-10-21T09:00:30.1+08:00 ERROR 1 --- [main] o.s.boot.SpringApplication : Application run failed' \
   '2026-10-21T01:00:30Z org.springframework.context.ApplicationContextException: Unable to start web server' \
   '2026-10-21T01:00:30Z Caused by: liquibase.exception.MigrationFailedException: Migration failed for changeset config/liquibase/changelog/20260801_05_retire_modeling_plan_version_review.xml::20260801-05-retire-modeling-plan-version-review::codex:' \
   '2026-10-21T01:00:30Z           config/liquibase/master.xml : MODELING_PLAN_VERSION_REVIEW_RETIREMENT_BLOCKED: empty both tables' \
   '2026-10-21T01:00:30Z Caused by: liquibase.exception.PreconditionFailedException: Preconditions Failed' \
   '2026-10-21T01:00:40Z :: Running Spring Boot 3.4.5 :: Startup profile(s) prod ::' \
   '2026-10-21T01:05:41Z 2026-10-21T09:05:41.1+08:00 ERROR 1 --- [main] o.s.boot.SpringApplication : Application run failed' \
   '2026-10-21T01:05:41Z Caused by: liquibase.exception.LockException: Could not acquire change log lock.  Currently locked by dts-platform (172.28.0.11) since 10/21/26, 9:00 AM'
  fi ;;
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
  if [[ ${2:-} == --services ]]; then printf 'dts-pg\ndts-platform\ndts-ingestion\ndts-platform-webapp\ndts-admin\ndts-proxy\ndts-airflow-scheduler\n'; [[ -z ${FAKE_EXTRA:-} ]] || echo "$FAKE_EXTRA"; else
   # Long-form depends_on as rendered by docker-compose 1.29 config.
   printf 'services:\n  dts-airflow-scheduler:\n    depends_on:\n      dts-platform:\n        condition: service_started\n    image: dts-airflow-om:2.9.3-om\n'
   printf '  dts-ingestion:\n    depends_on:\n      dts-pg:\n        condition: service_healthy\n    image: dts-ingestion:1.0.0\n'
   # FAKE_NO_INGESTION_DEP: the site commented out platform's wait for ingestion.
   DEP=dts-ingestion; [[ ${FAKE_NO_INGESTION_DEP:-0} == 0 ]] || DEP=dts-pg
   printf '  dts-platform:\n    depends_on:\n      %s:\n        condition: service_healthy\n    image: %s\n' "$DEP" "${FAKE_PLATFORM_REF:-dts-platform:1.0.0}"
   # platform-webapp also needs dts-admin, which needs dts-proxy: apply must find both running.
   printf '  dts-platform-webapp:\n    depends_on:\n      dts-admin:\n        condition: service_healthy\n      dts-platform:\n        condition: service_healthy\n    image: dts-platform-webapp:1.0.0\n'
   printf '  dts-admin:\n    depends_on:\n      dts-proxy:\n        condition: service_started\n    image: dts-admin:1.0.0\n'
  fi ;;
 ps) [[ $3 == dts-platform-webapp && ! -e $FAKE_STATE/up-dts-platform-webapp ]] || echo "$3" ;;
 stop) touch "$FAKE_STATE/stopped" ;;
 up) touch "$FAKE_STATE/up-${@: -1}"; rm -f "$FAKE_STATE/dstop-${@: -1}" ;;
 start) shift; for S in "$@"; do touch "$FAKE_STATE/up-$S"; done ;;
 logs) : ;;
 *) exit 97 ;;
esac
MOCK
chmod +x "$T/bin/"*
export PATH="$T/bin:$PATH"
export DTS_CLASSIFY_POLL_SECONDS=1
# `! grep` never trips set -e, so negative assertions must fail explicitly.
absent() { if grep -Eq -- "$1" "$FAKE_CALLS"; then echo "FAIL $CASE: unexpected call matching $1" >&2; exit 1; fi; }
N=0
trap 'if [[ $- == *e* ]]; then printf "FAIL case=%s\n" "${CASE:-setup}" >&2; [[ ! -f ${C:-}/result.log ]] || tail -15 "$C/result.log" >&2; fi' ERR
# 可用 DTS_V3_TEST_CASES 临时选择用例；默认仍运行完整回归。
for CASE in ${DTS_V3_TEST_CASES:-help check success no_yes missing_helper docker_failure pg_stopped project_mismatch image_mismatch wrong_arch backup_failure prepare_failure preservation_difference dependency_failure ingestion_health platform_health missing_migration mark_ran image_drift running_orphan rerun evidence_in_target timeout_invalid override restart_loop_stuck dependent_health hold_airflow airflow_health clearance_warn clearance_unavailable decrypt_warn container_returns container_back_late container_keeps_running drop_old_models image_swapped stale_lock migration_running slow_migration crash_loop ingestion_dep_removed dependency_missing dependency_missing_check outside_client outside_client_check outside_client_late half_index stale_waiter waiter_current ordinary_query idle_holder probe_failure probe_partial probe_timeout lock_changed client_reconnected resume_airflow null_holder late_path startup_preservation_difference restart_waiter restart_waiter_check recreated_holder busy_holder probe_flaky long_update colors dependency_unhealthy_check unrelated_unhealthy oneshot_finished space_short space_short_check backup_progress catalog_blocked catalog_lowered classification_missing classification_unresolved classification_floor classification_pending classification_unreadable catalog_none catalog_failed catalog_running classification_stale classification_retry classification_wait_invalid}; do
 C="$T/$CASE"; P="$C/v3"
 mkdir -p "$P/lib" "$P/sql" "$C/target" "$C/state"
 cp "$HERE/fix-platform-ingestion.sh" "$P/"
 cp "$HERE/lib/capture-preservation.sh" "$HERE/lib/compare-preservation.sh" "$HERE/lib/startup-failure.awk" "$HERE/lib/migration-state.sh" "$HERE/lib/console.sh" "$HERE/lib/classification-check.sh" "$P/lib/"
 cp "$HERE"/sql/*.sql "$P/sql/"
 cat > "$P/lib/legacy-model-retirement.sh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf 'retire %s\n' "$*" >> "$FAKE_CALLS"
[[ $1 != preview ]] || echo 'NOTICE:  PREVIEW fixture rows=1'
if [[ $1 == apply ]]; then
 [[ ${FAKE_PREPARE_FAILURE:-0} == 0 ]] || { echo 'ERROR:  fixture prepare failure'; exit 56; }
 touch "$FAKE_STATE/prepared"
fi
mkdir -p "$4"
printf 'fixture preparation %s\n' "$1"
MOCK
 printf 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\n' > "$C/target/imgversion.conf"
 : > "$C/target/.env"; : > "$C/target/docker-compose.legacy.yml"
 export FAKE_TARGET="$C/target" FAKE_CALLS="$C/calls" FAKE_STATE="$C/state"
 : > "$FAKE_CALLS"
 unset FAKE_CLASSIFY FAKE_CATALOG FAKE_EXTRA FAKE_ONESHOT FAKE_DB_BYTES FAKE_DUMP_SLOW FAKE_LOOP FAKE_POLL FAKE_PROBE_FLAKY FAKE_LONG_UPDATE FAKE_NULL_HOLDER FAKE_LATE_PATH FAKE_STARTUP_DIFFERENCE FAKE_WAITING FAKE_OWNER_CURRENT FAKE_ORDINARY FAKE_PROBE_FAILURE FAKE_PROBE_PARTIAL FAKE_PROBE_SLOW FAKE_LOCK_CHANGED FAKE_CLIENT_RECONNECT FAKE_ADMIN_DOWN FAKE_FOREIGN FAKE_HALF_INDEX FAKE_DOCKER_FAILURE FAKE_PG_RUNNING FAKE_PG_PROJECT FAKE_PLATFORM_REF FAKE_ARCH FAKE_BACKUP_FAILURE FAKE_PREPARE_FAILURE FAKE_DIFFERENCE FAKE_UNHEALTHY FAKE_MISSING_MIGRATION FAKE_MARK_RAN FAKE_DRIFT FAKE_ORPHAN FAKE_STUCK FAKE_CLEARANCE FAKE_DECRYPT FAKE_KEEP FAKE_RETURN FAKE_RETURN_LATE FAKE_SWAP FAKE_STALE FAKE_BUSY FAKE_SLOW FAKE_CRASH FAKE_NO_INGESTION_DEP
 EXPECT=fail
 CMD=(bash "$P/fix-platform-ingestion.sh" apply --yes --target "$FAKE_TARGET" --project fixture --output "$C/output" --timeout 1)
 case "$CASE" in
 help) EXPECT=pass; CMD=(bash "$P/fix-platform-ingestion.sh" --help) ;;
 check) EXPECT=pass; CMD=(bash "$P/fix-platform-ingestion.sh" check --target "$FAKE_TARGET" --project fixture --output "$C/output" --timeout 1) ;;
 success) EXPECT=pass ;;
 no_yes) CMD=(bash "$P/fix-platform-ingestion.sh" apply) ;;
 missing_helper) rm "$P/lib/legacy-model-retirement.sh" ;;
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
 rerun)
  # The same --output root is reused: an earlier run leaves its directory, the next one makes a new one.
  EXPECT=pass; "${CMD[@]}" > /dev/null 2>&1; rm -f -- "$FAKE_STATE"/*; : > "$FAKE_CALLS" ;;
 container_returns) EXPECT=pass; export FAKE_RETURN=dts-admin ;;
 container_back_late) EXPECT=pass; export FAKE_RETURN_LATE=dts-admin ;;
 container_keeps_running) export FAKE_KEEP=dts-admin ;;
 drop_old_models) EXPECT=pass; CMD+=(--drop-old-models) ;;
 image_swapped) export FAKE_SWAP=1 ;;
 stale_lock) EXPECT=pass; export FAKE_STALE=1 ;;
 # The lock holder's host name belongs to no running container: whatever platform/ingestion do, they do not hold it.
 stale_waiter) EXPECT=pass; export FAKE_STALE=1 FAKE_WAITING=1 ;;
 ordinary_query) EXPECT=pass; export FAKE_STALE=1 FAKE_ORDINARY=1 ;;
 recreated_holder) EXPECT=pass; export FAKE_STALE=1 FAKE_LOOP=1 ;;
 # The running platform container carries the holder's host name (restarted, not recreated): only a
 # repeated Liquibase poll shows it is a waiter; one caught poll, idle sessions or other SQL do not.
 restart_waiter) EXPECT=pass; export FAKE_STALE=1 FAKE_LOOP=1 FAKE_OWNER_CURRENT=1 FAKE_POLL=1 ;;
 restart_waiter_check) EXPECT=pass; export FAKE_STALE=1 FAKE_LOOP=1 FAKE_OWNER_CURRENT=1 FAKE_POLL=1; CMD[2]=check ;;
 waiter_current) export FAKE_STALE=1 FAKE_WAITING=1 FAKE_OWNER_CURRENT=1; CMD=(env DTS_WAITER_SECONDS=4 "${CMD[@]}") ;;
 idle_holder) export FAKE_STALE=1 FAKE_LOOP=1 FAKE_OWNER_CURRENT=1; CMD=(env DTS_WAITER_SECONDS=4 "${CMD[@]}") ;;
 busy_holder) export FAKE_STALE=1 FAKE_LOOP=1 FAKE_OWNER_CURRENT=1 FAKE_POLL=busy ;;
 # Every second probe fails while platform starts; the successful ones still show its progress.
 probe_flaky) EXPECT=pass; export FAKE_SLOW=dts-platform FAKE_PROBE_FLAKY=1; CMD+=(--timeout 7) ;;
 # One long data UPDATE, no changeset recorded for ~12s: a working session is progress.
 long_update) EXPECT=pass; export FAKE_LONG_UPDATE=dts-platform; CMD+=(--timeout 4) ;;
 # A dependency of the targets is unhealthy: apply stops before any change (dependency_failure), check warns.
 dependency_unhealthy_check) EXPECT=pass; export FAKE_UNHEALTHY=dts-admin; CMD[2]=check ;;
 # An unrelated service is unhealthy before and after: reported, the upgrade goes on.
 unrelated_unhealthy) EXPECT=pass; export FAKE_EXTRA=dts-kafka-ui FAKE_UNHEALTHY=dts-kafka-ui ;;
 # A one-off task was still running when apply started; started again, it finishes with exit 0.
 oneshot_finished) EXPECT=pass; export FAKE_EXTRA=dts-openmetadata-ingestion FAKE_ONESHOT=dts-openmetadata-ingestion ;;
 # The databases would not fit next to the evidence: apply stops before any change, check warns.
 space_short|space_short_check)
  export FAKE_DB_BYTES=$((1 << 60)); mkdir -p "$C/output/fix-platform-ingestion-apply-earlier"; : > "$C/output/fix-platform-ingestion-apply-earlier/pg-cluster.before.sql.gz"
  [[ $CASE == space_short ]] || { EXPECT=pass; CMD[2]=check; } ;;
 # A slow backup shows how much it has written.
 backup_progress) EXPECT=pass; export FAKE_DUMP_SLOW=3; CMD=(env DTS_PROGRESS_SECONDS=1 "${CMD[@]}") ;;
 # The terminal gets colors, console.log never does.
 colors) EXPECT=pass; export FAKE_STALE=1; CMD=(env DTS_COLOR=always "${CMD[@]}") ;;
 null_holder) export FAKE_NULL_HOLDER=1 ;;
 late_path) export FAKE_RETURN_LATE=dts-admin FAKE_LATE_PATH=1 ;;
 startup_preservation_difference) EXPECT=pass; export FAKE_STARTUP_DIFFERENCE=1 ;;
 probe_failure) export FAKE_PROBE_FAILURE=1 ;;
 probe_partial) export FAKE_PROBE_PARTIAL=1 ;;
 probe_timeout) export FAKE_PROBE_SLOW=1; CMD=(env DTS_PROBE_TIMEOUT_SECONDS=1 "${CMD[@]}") ;;
 lock_changed) export FAKE_STALE=1 FAKE_LOCK_CHANGED=1 ;;
 client_reconnected) export FAKE_STALE=1 FAKE_CLIENT_RECONNECT=1 ;;
 migration_running) export FAKE_BUSY=1 ;;
 # Changesets keep coming for ~9s; without progress-based waiting a 4s timeout would stop the run.
 slow_migration) EXPECT=pass; export FAKE_SLOW=dts-platform; CMD+=(--timeout 4) ;;
 crash_loop) export FAKE_CRASH=dts-platform ;;
 ingestion_dep_removed) EXPECT=pass; export FAKE_NO_INGESTION_DEP=1 ;;
 dependency_missing) export FAKE_ADMIN_DOWN=1 ;;
 dependency_missing_check) EXPECT=pass; export FAKE_ADMIN_DOWN=1; CMD[2]=check ;;
 outside_client) export FAKE_FOREIGN=always ;;
 outside_client_check) EXPECT=pass; export FAKE_FOREIGN=always; CMD[2]=check ;;
 # The outside client connects only after the cleanup, while a stale lock waits to be released.
 outside_client_late) export FAKE_FOREIGN=late FAKE_STALE=1 ;;
 half_index) EXPECT=pass; export FAKE_HALF_INDEX=1 ;;
 evidence_in_target) CMD=(bash "$P/fix-platform-ingestion.sh" apply --yes --target "$FAKE_TARGET" --project fixture --output "$FAKE_TARGET/output") ;;
 timeout_invalid) CMD+=(--timeout invalid) ;;
 override) EXPECT=pass; : > "$FAKE_TARGET/site.yml"; CMD+=(--compose-file docker-compose.legacy.yml --compose-file site.yml) ;;
 restart_loop_stuck) export FAKE_STUCK=dts-platform ;;
 dependent_health) export FAKE_UNHEALTHY=dts-platform-webapp ;;
 hold_airflow) EXPECT=pass; CMD+=(--hold-airflow) ;;
 classification_missing) export FAKE_CLASSIFY=missing; CMD+=(--classification-wait 0) ;;
 classification_unresolved) EXPECT=pass; export FAKE_CLASSIFY=unresolved; CMD+=(--classification-wait 5) ;;
 classification_floor) EXPECT=pass; export FAKE_CLASSIFY=floor ;;
 classification_pending) EXPECT=pass; export FAKE_CLASSIFY=pending; CMD+=(--classification-wait 5) ;;
 classification_unreadable) export FAKE_CLASSIFY=unreadable; CMD+=(--classification-wait 0) ;;
 catalog_none) export FAKE_CATALOG=none; CMD+=(--classification-wait 0) ;;
 catalog_running) export FAKE_CATALOG=running; CMD+=(--classification-wait 0) ;;
 classification_stale) export FAKE_CATALOG=stale; CMD+=(--classification-wait 0) ;;
 classification_retry) EXPECT=pass; export FAKE_CLASSIFY=retry; CMD+=(--classification-wait 5) ;;
 catalog_failed) export FAKE_CATALOG=failed ;;
 catalog_blocked) EXPECT=pass; export FAKE_CATALOG=blocked ;;
 catalog_lowered) export FAKE_CATALOG=lowered ;;
 classification_wait_invalid) CMD+=(--classification-wait 3601) ;;
 resume_airflow) EXPECT=pass; CMD+=(--resume-airflow) ;;
 airflow_health) export FAKE_UNHEALTHY=dts-airflow-scheduler; CMD+=(--resume-airflow) ;;
 clearance_warn|clearance_unavailable|decrypt_warn)
  EXPECT=pass; CMD=(bash "$P/fix-platform-ingestion.sh" check --target "$FAKE_TARGET" --project fixture --output "$C/output" --timeout 1)
  case "$CASE" in clearance_warn) export FAKE_CLEARANCE=blocked ;; clearance_unavailable) export FAKE_CLEARANCE=fail ;; decrypt_warn) export FAKE_DECRYPT=1 ;; esac ;;
 esac
 PREV=$(ls -d "$C/output"/fix-platform-ingestion-* 2>/dev/null | sort || true)
 set +e
 "${CMD[@]}" > "$C/result.log" 2>&1
 RC=$?
 set -e
 RUN=$(comm -13 <(printf '%s\n' $PREV) <(ls -d "$C/output"/fix-platform-ingestion-* 2>/dev/null | sort) | head -n 1)
 if [[ $EXPECT == pass && $RC != 0 || $EXPECT == fail && $RC == 0 ]]; then cat "$C/result.log"; echo "FAIL $CASE: unexpected exit $RC" >&2; exit 1; fi
 if [[ $EXPECT == fail ]]; then [[ -z $RUN || ! -e $RUN/COMPLETE ]]; fi
 # Every run that got an evidence directory ends with the attention block, on screen and in console.log.
 if [[ -n $RUN && -f $RUN/console.log ]]; then
  if grep -q $'\e' "$RUN/console.log"; then echo "FAIL $CASE: colors in console.log" >&2; exit 1; fi
  grep -q '^== 需要关注：' "$RUN/console.log"; [[ $(sed 's/\x1b\[[0-9;]*m//g' "$C/result.log" | grep '^== 需要关注：') == $(grep '^== 需要关注：' "$RUN/console.log") ]]
  [[ -f $RUN/attention.txt ]]
  # Each listed line number points at that very line of console.log.
  while IFS= read -r LINE; do [[ $(sed -n "${LINE%%:*}p" "$RUN/console.log") == "${LINE#*: }" ]] || { echo "FAIL $CASE: wrong line number in $LINE" >&2; exit 1; }; done < "$RUN/attention.txt"
 fi
 case "$CASE" in
 waiter_current|idle_holder|busy_holder|probe_failure|probe_partial|probe_timeout|null_holder)
  absent '^compose .* (stop|start|up) '; absent '^docker stop '; absent '^sql release$'; absent '^retire apply '
  case $CASE in
  waiter_current|idle_holder)
   grep -q '^dts-platform carries the host name of the lock holder and did not show the lock poll within 4s' "$C/result.log"
   grep -q '^STOP: the Liquibase lock is held and it cannot be shown that the running platform/ingestion only wait for it; nothing was changed' "$C/result.log"
   grep -q ' stop dts-platform dts-ingestion$' "$C/result.log" ;;
  busy_holder)
   grep -q '^dts-platform carries the host name of the lock holder dts-platform (172.28.0.11) since 2026-10-21 09:00:00 and is working: pid 4302 active: UPDATE public.ingestion_task' "$C/result.log"
   grep -q '^STOP: a platform/ingestion Liquibase migration may be running' "$C/result.log" ;;
  null_holder) grep -q '^the lock row names no holder' "$C/result.log" ;;
  esac ;;
 restart_waiter|restart_waiter_check)
  grep -q '^  dts-platform (172.28.0.17) carries the host name of the lock holder dts-platform (172.28.0.11) since 2026-10-21 09:00:00; watching' "$C/result.log"
  grep -q '^  > liquibase: dts-platform only waits for the lock (it polled it [3-9] times, nothing else ran, no changeset was recorded)' "$C/result.log"
  if [[ $CASE == restart_waiter ]]; then
   [[ -f $RUN/COMPLETE ]]
   STOPPED=$(grep -n '^compose .* stop ' "$FAKE_CALLS" | head -1 | cut -d: -f1); RELEASED=$(grep -n '^sql release$' "$FAKE_CALLS" | head -1 | cut -d: -f1)
   (( STOPPED < RELEASED ))
  else grep -q '^CHECK PASS' "$C/result.log"; absent '^compose .* (stop|start|up) '; fi ;;
 stale_waiter|ordinary_query|recreated_holder)
  [[ -f $RUN/COMPLETE ]]
  grep -q '^  > liquibase: the lock holder dts-platform (172.28.0.11) is no running platform/ingestion container' "$C/result.log"
  STOPPED=$(grep -n '^compose .* stop ' "$FAKE_CALLS" | head -1 | cut -d: -f1); RELEASED=$(grep -n '^sql release$' "$FAKE_CALLS" | head -1 | cut -d: -f1)
  (( STOPPED < RELEASED ))
  [[ $CASE != recreated_holder ]] || grep -q '^  > running: dts-admin dts-airflow-scheduler dts-ingestion dts-pg dts-platform dts-proxy$' "$C/result.log" ;;
 probe_flaky)
  [[ -f $RUN/COMPLETE ]]
  grep -q '^  > dts-platform healthy after [0-9]*s; changesets #100 -> #[0-9]*; container dts-platform; [1-9] progress probes failed$' "$C/result.log"
  if grep -q '^STOP' "$C/result.log"; then echo "FAIL $CASE: a failed progress probe printed STOP" >&2; exit 1; fi ;;
 long_update)
  [[ -f $RUN/COMPLETE ]]
  [[ $(cat "$FAKE_STATE/longprobes") -ge 4 ]]
  grep -q '^  database session pid 4310 active, wait -, 30s: UPDATE public.big SET x = 1$' "$C/result.log" ;;
 late_path)
  absent '^docker stop dts-admin$'; absent '^retire apply '
  grep -q 'belongs to another deployment path; left untouched' "$C/result.log" ;;
 startup_preservation_difference)
  # Users and background jobs may change screens once everything runs: a warning, not a failed upgrade.
  [[ -f $RUN/COMPLETE && -f $RUN/after-startup/SHA256SUMS ]]
  absent '^compose .* (start|up) .*dts-airflow-'
  grep -q '^WARN preservation: with the services running, screens, users or identities no longer match the backup' "$C/result.log"
  grep -q '^  > preservation after startup: DIFFERENT or unreadable' "$C/result.log" ;;
 lock_changed|client_reconnected)
  absent '^compose .* up '; absent '^retire apply '; grep -q '^STOP: lock changed, a client reconnected, or release timed out' "$C/result.log" ;;
 esac
 case "$CASE" in
 help|no_yes|missing_helper|docker_failure|pg_stopped|project_mismatch|image_mismatch|wrong_arch|running_orphan|evidence_in_target|timeout_invalid|image_swapped)
  absent '^compose .* (stop|start|up) ' ;;
 check)
  absent '^compose .* (stop|start|up) '
  grep -qx '  PREVIEW fixture rows=1' "$C/result.log"
  grep -qx $'1\tSECRET\tcreator:alice\tGENERAL\tOK\tok' "$RUN/screen-clearance.tsv"
  if grep -q '^WARN' "$C/result.log"; then echo "FAIL $CASE: unexpected warning" >&2; exit 1; fi ;;
 clearance_warn)
  absent '^compose .* (stop|start|up) '
  # GENERAL creator of a CONFIDENTIAL screen is shut out; a level_override VIEWER and an IMPORTANT
  # manager are fine; a role grant needs review; PUBLIC screens are not listed.
  grep -qx $'2\tCONFIDENTIAL\tcreator:gaoxin\tGENERAL\tBLOCKED\tdevice' "$RUN/screen-clearance.tsv"
  grep -qx $'2\tCONFIDENTIAL\tuser:carol/VIEWER\tGENERAL\tOVERRIDE\tdevice' "$RUN/screen-clearance.tsv"
  grep -qx $'2\tCONFIDENTIAL\tuser:dave/MANAGER\tIMPORTANT\tOK\tdevice' "$RUN/screen-clearance.tsv"
  grep -qx $'2\tCONFIDENTIAL\trole:ROLE_X/VIEWER\t-\tREVIEW\tdevice' "$RUN/screen-clearance.tsv"
  if grep -q $'^3\t' "$RUN/screen-clearance.tsv"; then echo "FAIL $CASE: PUBLIC screen listed" >&2; exit 1; fi
  grep -q '^WARN screen-clearance: 2 screen access' "$C/result.log" ;;
 classification_missing|catalog_failed|catalog_lowered|classification_unreadable|catalog_none|catalog_running|classification_stale)
  # The services run and are upgraded, but the run must not complete and Airflow stays stopped.
  grep -q '^FAILED stage=classification-check' "$C/result.log"; [[ ! -e $RUN/COMPLETE ]]
  absent '^compose .* start .*dts-airflow-'
  grep -q '^STOP: the services run and the databases are upgraded, but screens are hidden' "$C/result.log"
  case "$CASE" in
  classification_missing)
   grep -q '^STOP classification: 1 of 2 screen(s) have no current classification snapshot' "$C/result.log"
   grep -qx '  screen 2 device (CONFIDENTIAL): Platform classification contract call failed' "$C/result.log"
   # A generic contract failure may be a network/server fault, not proof of unclassified tables.
   if grep -q '^  cause: the warehouse tables' "$C/result.log"; then echo 'FAIL: guessed classification cause'; exit 1; fi
   grep -qx $'2\tCONFIDENTIAL\tMISSING\tFAILED\tPlatform classification contract call failed\tdevice' "$RUN/screen-classification.tsv"
   grep -qx $'1\tSECRET\tCURRENT\tAPPLIED\t\tok' "$RUN/screen-classification.tsv"
   grep -q 'STOP classification: 1 of 2' "$RUN/attention.txt" ;;
  catalog_failed) grep -q '^STOP classification: the platform legacy classification migration FAILED: fixture catalog failure' "$C/result.log" ;;
  classification_unreadable) grep -q '^STOP classification: cannot read the screen/catalog classification state' "$C/result.log" ;;
  catalog_lowered) grep -q '^STOP classification: the platform legacy classification migration found 2 object(s) whose new classification is missing or lower' "$C/result.log" ;;
  catalog_none) grep -q '^STOP classification: the platform has not migrated' "$C/result.log" ;;
  catalog_running) grep -q 'status=APPLY_RUNNING' "$C/result.log" ;;
  classification_stale) grep -q $'1\tSECRET\tSTALE\tAPPLIED\tplatform consumer' "$RUN/screen-classification.tsv" ;;
  esac ;;
 classification_unresolved)
  [[ -f $RUN/COMPLETE ]]
  grep -q '^WARN classification: 1 screen(s).*deferred' "$C/result.log"
  grep -q '^classification: 1 of 2 screen(s) ready; 1 deferred' "$C/result.log"
  grep -q 'classification: completed with screen exceptions' "$RUN/summary.txt"
  grep -q $'^2\tCONFIDENTIAL\tMISSING\tFAILED\t.*\tdevice$' "$RUN/screen-classification-failures.tsv"
  absent '^compose .* start .*dts-airflow-'
  if grep -q 'next look in' "$C/result.log"; then echo 'FAIL configuration failures waited for a retry'; exit 1; fi ;;
 classification_floor)
  grep -q '^WARN classification: 1 screen(s) kept their 06patch level' "$C/result.log"
  grep -qx $'2\tCONFIDENTIAL\tLEVEL_06PATCH\tAPPLIED\t\tdevice' "$RUN/screen-classification.tsv"; [[ -e $RUN/COMPLETE ]] ;;
 classification_pending)
  grep -q '^  ... screen classification: 1 screen(s) without a snapshot, screen migration none, catalog migration APPLY_COMPLETE; next look in 1s' "$C/result.log"
  grep -q '^classification: all 1 screen(s) have a classification snapshot' "$C/result.log"; [[ -e $RUN/COMPLETE ]] ;;
 catalog_blocked)
  grep -q '^WARN classification: 133 platform object(s) have no trustworthy 06patch classification' "$C/result.log"
  if grep -q '^STOP classification' "$C/result.log"; then echo "FAIL $CASE: blocked items stopped the run" >&2; exit 1; fi
  [[ -e $RUN/COMPLETE ]] ;;
 classification_retry)
  # An early FAILED batch (platform still starting) is shown as a retry, not as a failure.
  grep -q '^  ... screen classification: 1 screen(s) without a snapshot, screen migration retrying every minute after a failed batch (platform not reachable yet),' "$C/result.log"
  if grep -q 'screen migration FAILED' "$C/result.log"; then echo "FAIL $CASE: retry shown as FAILED" >&2; exit 1; fi
  [[ -e $RUN/COMPLETE ]] ;;
 classification_wait_invalid) grep -q '^STOP: invalid --classification-wait' "$C/result.log" ;;
 clearance_unavailable)
  grep -q '^WARN screen-clearance: report unavailable' "$C/result.log"
  grep -q '^CHECK PASS' "$C/result.log" ;;
 decrypt_warn)
  grep -q '^WARN secrets: dts-platform logged 1 failure' "$C/result.log"
  grep -qx 'docker logs --since 2026-10-21T01:00:00.000000000Z dts-platform' "$FAKE_CALLS"
  grep -q '^CHECK PASS' "$C/result.log" ;;
 backup_failure|restart_loop_stuck) absent '^retire apply ' ;;
 prepare_failure|preservation_difference)
  absent '^compose .* (start|up) '
  if [[ $CASE == prepare_failure ]]; then grep -q '^ERROR:  fixture prepare failure' "$C/result.log"; grep -q '^FAILED stage=legacy-prepare' "$C/result.log"; fi ;;
 rerun)
  [[ -f $RUN/COMPLETE && $(ls -d "$C/output"/fix-platform-ingestion-apply-* | wc -l) == 2 ]] ;;
 container_returns|container_back_late)
  [[ -f $RUN/COMPLETE ]]
  STOPPED=$(grep -n '^docker stop dts-admin$' "$FAKE_CALLS" | tail -n 1 | cut -d: -f1); APPLY=$(grep -n '^retire apply ' "$FAKE_CALLS" | cut -d: -f1)
  [[ -n $STOPPED ]] && (( STOPPED < APPLY ))
  if [[ $CASE == container_returns ]]; then grep -q '^WARN: stopped again after compose stop: /dts-admin' "$C/result.log"
  else
   DUMP=$(grep -n 'exec pg_dumpall' "$FAKE_CALLS" | cut -d: -f1); (( DUMP < STOPPED ))
   grep -q '^WARN: came back during the backup and stopped again: /dts-admin' "$C/result.log"
  fi ;;
 container_keeps_running)
  absent '^retire apply '
  grep -q 'still running: dts-admin' "$C/result.log"; grep -q 'keeps running after 5 stop rounds' "$C/result.log" ;;
 image_swapped)
  grep -q 'STOP: dts-platform:1.0.0 for dts-platform does not hold the dts-platform program (jar: platform classes=0, ingestion classes=766)' "$C/result.log" ;;
 stale_lock)
  [[ -f $RUN/COMPLETE ]]
  grep -q 'state is STALE' "$C/result.log"
  grep -q '^WARN: released a verified stale Liquibase lock before old-model preparation: dts-platform (172.28.0.11) since 2026-10-21 09:00:00$' "$C/result.log"
  RELEASED=$(grep -n '^sql release$' "$FAKE_CALLS" | cut -d: -f1); FIRST=$(grep -n '^compose .* up .*dts-ingestion$' "$FAKE_CALLS" | cut -d: -f1)
  (( RELEASED < FIRST )) ;;
 migration_running)
  absent '^compose .* (stop|start|up) '; absent '^docker stop '
  grep -q '^  database session pid 4242 active, wait -, 120s: CREATE INDEX CONCURRENTLY ux ON t ((a || b))$' "$C/result.log"
  grep -q '^    blocked by pid 77 (172.28.0.9, idle in transaction, 900s): SELECT 1$' "$C/result.log"
  grep -q '^STOP: a platform/ingestion Liquibase migration is running (lock held by dts-platform (172.28.0.11)' "$C/result.log" ;;
 slow_migration)
  [[ -f $RUN/COMPLETE ]]
  grep -q '^  dts-platform starting (running starting): last changeset #101 20261019-04-fixture$' "$C/result.log"
  [[ $(cat "$FAKE_STATE/probes") -ge 3 ]] ;;
 dependency_unhealthy_check)
  grep -q '^WARN dependencies: not ready: dts-admin (running unhealthy)' "$C/result.log"; grep -q '^CHECK PASS' "$C/result.log" ;;
 unrelated_unhealthy)
  [[ -f $RUN/COMPLETE ]]
  grep -q '^WARN services: not ready before apply: dts-kafka-ui (running unhealthy)' "$C/result.log"
  grep -q '^WARN services: dts-kafka-ui is running unhealthy 0 after the restart' "$C/result.log"
  grep -qx $'dts-kafka-ui\trunning unhealthy' "$RUN/health-before.tsv" ;;
 oneshot_finished)
  [[ -f $RUN/COMPLETE ]]
  grep -q '^  > dts-openmetadata-ingestion finished (a one-off task, exit 0)$' "$C/result.log"
  if grep -q '^WARN services' "$C/result.log"; then echo "FAIL $CASE: a finished one-off task was reported" >&2; exit 1; fi ;;
 space_short|space_short_check)
  grep -q '^  > space: databases 1099511627776 MB' "$C/result.log"
  grep -q '^WARN space: not enough free disk space' "$C/result.log"
  grep -q '/fix-platform-ingestion-apply-earlier$' "$C/result.log"
  if [[ $CASE == space_short ]]; then
   absent '^compose .* (stop|start|up) '; absent '^docker stop '; absent 'exec pg_dumpall'
   grep -q '^STOP: not enough free disk space; nothing was changed' "$C/result.log"
  else grep -q '^CHECK PASS' "$C/result.log"; fi ;;
 backup_progress)
  [[ -f $RUN/COMPLETE ]]; grep -q '^  backup: 0 MB written so far$' "$C/result.log" ;;
 colors)
  [[ -f $RUN/COMPLETE ]]
  grep -q $'^\e\\[1;36m\\[6/9\\] Start ingestion' "$C/result.log"
  grep -q $'^\e\\[33mWARN liquibase: the shared Liquibase lock is held' "$C/result.log"
  grep -q $'^\e\\[32mPASS: platform and ingestion healthy' "$C/result.log"
  grep -q $'^\e\\[33m  [0-9]*: WARN: released a verified stale Liquibase lock' "$C/result.log" ;;
 crash_loop)
  absent '^compose .* up .*dts-platform-webapp$'
  UP=$(grep -n '^compose .* up .*dts-platform$' "$FAKE_CALLS" | cut -d: -f1); STOPPED=$(grep -n '^docker stop dts-platform$' "$FAKE_CALLS" | tail -n 1 | cut -d: -f1)
  (( UP < STOPPED ))
  grep -q '^  > dts-platform FAILED after [0-9]*s (exit=1 oom_killed=false restarts=1); changesets #100 -> #100; container dts-platform stopped$' "$C/result.log"
  grep -q '^dts-platform failed during startup. Why, from its log:$' "$C/result.log"
  grep -q '^  Migration failed for changeset config/liquibase/changelog/20260801_05_retire_modeling_plan_version_review.xml::' "$C/result.log"
  grep -q '^  MODELING_PLAN_VERSION_REVIEW_RETIREMENT_BLOCKED: empty both tables$' "$C/result.log"
  grep -q '^  Could not acquire change log lock.  Currently locked by dts-platform (172.28.0.11)' "$C/result.log"
  # dts-ingestion is still connected, so the lock stays for the next run, which stops the project first.
  absent '^sql release$'
  grep -q '^  > liquibase: lock left in place after the failure (private/release-after-dts-platform.txt); the next apply stops the project and releases it$' "$C/result.log"
  grep -q '^STOP: lock is .* or clients remain connected; not releasing it left by the failed dts-platform' "$RUN/private/release-after-dts-platform.txt"
  grep -q '^STOP: dts-platform failed during startup and was stopped' "$C/result.log"
  # The STOP and FAILED lines reach console.log as well.
  grep -q '^STOP: dts-platform failed during startup and was stopped' "$RUN/console.log"
  grep -q '^FAILED stage=start-target-services exit=1' "$RUN/console.log"
  # The closing list keeps the failure, its cause lines and the STOP.
  grep -q '^== 需要关注：[0-9]* 行' "$C/result.log"
  grep -q '^[0-9]*:   > dts-platform FAILED after ' "$RUN/attention.txt"
  grep -q '^[0-9]*: dts-platform failed during startup. Why, from its log:$' "$RUN/attention.txt"
  grep -q '^[0-9]*:   MODELING_PLAN_VERSION_REVIEW_RETIREMENT_BLOCKED: empty both tables$' "$RUN/attention.txt"
  grep -q '^[0-9]*: STOP: dts-platform failed during startup and was stopped' "$RUN/attention.txt"
  grep -q '^[0-9]*: FAILED stage=start-target-services exit=1' "$RUN/attention.txt" ;;
 ingestion_dep_removed)
  [[ -f $RUN/COMPLETE ]]
  grep -q '^  > compose: dts-platform waits for dts-pg$' "$C/result.log"
  grep -q '^  > NOTE: the Compose file no longer makes dts-platform wait for dts-ingestion' "$C/result.log"
  FIRST=$(grep -n '^compose .* up .*dts-ingestion$' "$FAKE_CALLS" | cut -d: -f1); SECOND=$(grep -n '^compose .* up .*dts-platform$' "$FAKE_CALLS" | cut -d: -f1)
  (( FIRST < SECOND )) ;;
 platform_health)
  grep -q '^STOP: dts-platform is not healthy: no migration progress for 1s; full log: ' "$C/result.log" ;;
 dependency_missing|dependency_missing_check)
  absent '^compose .* (stop|start|up) '; absent '^docker stop '
  grep -q '^WARN dependencies: not running: dts-admin\. apply starts only dts-ingestion dts-platform dts-platform-webapp itself' "$C/result.log"
  # The command starts everything that does not wait on a target, and nothing that does.
  UPLINE=$(grep '^  docker-compose -p fixture .* up -d ' "$C/result.log")
  for S in dts-pg dts-admin dts-proxy; do [[ " $UPLINE " == *" $S "* ]] || { echo "FAIL $CASE: $S missing from $UPLINE" >&2; exit 1; }; done
  for S in dts-platform dts-ingestion dts-platform-webapp dts-airflow-scheduler; do [[ " $UPLINE " != *" $S "* ]] || { echo "FAIL $CASE: $S in $UPLINE" >&2; exit 1; }; done
  if [[ $CASE == dependency_missing ]]; then grep -q '^STOP: start the services listed above first; nothing was changed' "$C/result.log"; else grep -q '^CHECK PASS' "$C/result.log"; fi ;;
 outside_client|outside_client_check)
  grep -q '^  > dts_platform clients: OUTSIDE THE PROJECT 10.244.1.5 x3, dts-[a-z-]* 172.28.0.30 x2$' "$C/result.log"
  grep -q '^  client 10.244.1.5 (NOT in this project) PostgreSQL JDBC Driver: 3 sessions, 1 active, 1 in a transaction (oldest 42s)$' "$C/result.log"
  grep -q '^WARN clients: something outside this Compose project is connected to dts_platform' "$C/result.log"
  absent '^retire apply '; absent 'exec pg_dumpall'
  if [[ $CASE == outside_client ]]; then
   grep -q '^STOP: with the project stopped, these clients are still connected to dts_platform' "$C/result.log"
   grep -q '^C|10.244.1.5|PostgreSQL JDBC Driver|3|1|1|42|-$' "$RUN/outside-clients.txt"
   # The services it stopped come back, the targets stay down.
   grep -q '^compose .* start dts-admin dts-proxy dts-airflow-scheduler$' "$FAKE_CALLS"; absent '^compose .* (start|up) .*dts-(platform|ingestion)\b'
  else grep -q '^CHECK PASS' "$C/result.log"; fi ;;
 outside_client_late)
  absent '^compose .* up '
  LAST_RELEASE=$(grep -n '^sql release$' "$FAKE_CALLS" | tail -1 | cut -d: -f1); PREPARED=$(grep -n '^retire apply ' "$FAKE_CALLS" | cut -d: -f1); (( LAST_RELEASE < PREPARED ))
  grep -q '^STOP: lock is .* or clients remain connected' "$C/result.log"
  grep -q 'not releasing it before starting dts-ingestion' "$C/result.log" ;;
 half_index)
  [[ -f $RUN/COMPLETE ]]
  grep -q '^  > prepare: REPAIRED 20260815-01: dropped uk_model_release_candidate_active_plan_published_history' "$C/result.log" ;;
 drop_old_models)
  [[ -f $RUN/COMPLETE ]] && grep -qx 'drop_old_models=yes' "$RUN/run.meta"
  grep -q '^retire preview .* --drop-old-models$' "$FAKE_CALLS"; grep -q '^retire apply .* --drop-old-models --cluster-backup=' "$FAKE_CALLS" ;;
 dependency_failure)
  # The unhealthy dependency is found before anything changes.
  absent '^compose .* (stop|start|up) '; absent '^docker stop '; absent '^retire apply '
  grep -q '^WARN dependencies: not ready: dts-admin (running unhealthy)' "$C/result.log"
  grep -q '^STOP: a service dts-platform/dts-ingestion need is not ready; nothing was changed' "$C/result.log" ;;
 image_drift) absent '^compose .* up ' ;;
 ingestion_health) absent '^compose .* up .*dts-platform$' ;;
 dependent_health) absent '^compose .* start .*dts-airflow-' ;;
 hold_airflow)
  [[ -f $RUN/COMPLETE ]]
  absent '^compose .* (start|up) .*dts-airflow-'
  grep -qx $'dts-airflow-scheduler\theld' "$RUN/airflow.tsv" ;;
 success|override|resume_airflow)
  [[ -f $RUN/COMPLETE ]]
  (cd "$RUN"; sha256sum --quiet -c SHA256SUMS; sha256sum --quiet -c backup.sha256)
  gzip -t "$RUN/pg-cluster.before.sql.gz"
  # The retirement uses the step 3 backup instead of dumping dts_platform again.
  grep -qx "retire apply dts-pg dts_platform $RUN/prepare --copied-pg --old-models-unused --yes --cluster-backup=$RUN/pg-cluster.before.sql.gz" "$FAKE_CALLS"
  grep -qx dts-airflow-scheduler "$RUN/held-services.txt"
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
  grep -qx $'dts-platform-webapp\tready' "$RUN/dependents.tsv"
  # 默认保持旧调度停止，恢复必须显式传 --resume-airflow。
  if [[ $CASE == resume_airflow ]]; then
   AIRFLOW=$(grep -n '^compose .* start .*dts-airflow-scheduler' "$FAKE_CALLS" | cut -d: -f1)
   [[ -n $AIRFLOW ]]; (( WEBAPP < AIRFLOW ))
   grep -qx $'dts-airflow-scheduler\tresumed' "$RUN/airflow.tsv"
  else
   absent '^compose .* start .*dts-airflow-'
   grep -qx $'dts-airflow-scheduler\theld' "$RUN/airflow.tsv"
   grep -q '^Airflow remains stopped (default)' "$C/result.log" && grep -q '^  cd .* && docker-compose -p fixture .* start dts-airflow-scheduler$' "$C/result.log"
  fi
  [[ -d $RUN/after-startup && -d $RUN/comparison-startup ]]; grep -q '^  > preservation after startup: screens, users and identities unchanged$' "$C/result.log"
  # The > lines an operator writes down, on screen and in summary.txt.
  for LINE in '> compose: dts-platform waits for dts-ingestion' '> liquibase: last changeset #100 20261019-04-fixture; lock free' \
   '> stopped: dts-admin dts-airflow-scheduler dts-proxy dts-ingestion dts-platform' '> backup: pg-cluster.before.sql.gz 0 MB, sha256 ' \
   '> dts-ingestion healthy after ' '> dts-platform healthy after ' '> migration 20260801-05-retire-modeling-plan-version-review: EXECUTED' \
   '> dts-platform-webapp ready' '> classification: every screen has a snapshot' '> result: PASS'; do
   grep -qF -- "  $LINE" "$C/result.log" || { echo "FAIL $CASE: missing record line $LINE" >&2; exit 1; }
   grep -qF -- "${LINE#> }" "$RUN/summary.txt" || { echo "FAIL $CASE: summary.txt lacks $LINE" >&2; exit 1; }
  done
  grep -q 'NOTE: the Compose file' "$C/result.log" && { echo "FAIL $CASE: false dependency note" >&2; exit 1; } || true
  # Everything on screen is in console.log too.
  grep -q '^\[6/9\] Start ingestion, then platform' "$RUN/console.log" && grep -q '^PASS: platform and ingestion healthy' "$RUN/console.log"
  grep -q '^  > dts_platform clients: dts-[a-z-]* 172.28.0.30 x2$' "$C/result.log"
  grep -q '^  > running: dts-admin dts-airflow-scheduler dts-pg dts-proxy$' "$C/result.log"
  grep -q '^== 需要关注：无' "$C/result.log"; [[ ! -s $RUN/attention.txt ]]
  grep -q '^  > space: databases 1 MB (dts_platform 0 MB); free at the evidence [0-9]* MB, needed 1025 MB$' "$C/result.log"
  [[ -s $RUN/health-before.tsv ]]
  grep -q '^classification: all 1 screen(s) have a classification snapshot\.$' "$C/result.log"
  grep -qx $'1\tSECRET\tCURRENT\tAPPLIED\t\tok' "$RUN/screen-classification.tsv"
  if grep -qE '^(WARN dependencies|WARN clients)' "$C/result.log"; then echo "FAIL $CASE: false warning" >&2; exit 1; fi ;;
 esac
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s fix-platform-ingestion cases; mocked Docker/retirement, real filesystem/gzip and preservation comparison; no live deployment or database operations.\n' "$N"
