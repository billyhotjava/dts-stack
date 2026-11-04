#!/usr/bin/env bash
# Offline tests of steps/: the step-by-step apply, on the Docker/Compose/retirement test doubles of
# test-fix-platform-ingestion.sh (read from that file at run time, so both use the same fakes).
set -euo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Run as root for the root-only steps'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
# The here-document that follows the line containing $1 in the apply test.
mock() { awk -v key="$1" 'on && $0 == "MOCK" { exit } on { print } index($0, key) { on = 1 }' "$HERE/tests/test-fix-platform-ingestion.sh"; }
mock '"$T/bin/docker" <<'"'"'MOCK'"'" > "$T/bin/docker"
mock '"$T/bin/docker-compose" <<'"'"'MOCK'"'" > "$T/bin/docker-compose"
mock 'legacy-model-retirement.sh" <<'"'"'MOCK'"'" > "$T/retire-mock.sh"
for F in "$T/bin/docker" "$T/bin/docker-compose" "$T/retire-mock.sh"; do [[ $(head -n 1 "$F") == '#!/usr/bin/env bash' && $(wc -l < "$F") -gt 5 ]] || { echo "FAIL setup: cannot read the test doubles into $F" >&2; exit 1; }; done
chmod +x "$T/bin/"*
export PATH="$T/bin:$PATH"
export DTS_CLASSIFY_POLL_SECONDS=1
fail() { echo "FAIL $CASE: $*" >&2; [[ ! -f ${LAST:-} ]] || tail -n 25 "$LAST" >&2; exit 1; }
absent() { if grep -Eq -- "$1" "$FAKE_CALLS"; then fail "unexpected call matching $1"; fi; }
setup() {
 C=$T/$CASE; P=$C/v3
 mkdir -p "$P/lib" "$P/sql" "$P/steps" "$C/target" "$C/state" "$C/output"
 cp "$HERE"/steps/*.sh "$P/steps/"
 cp "$HERE/lib/legacy-domain-retirement.sh" "$P/lib/"
 cp "$HERE/lib/capture-preservation.sh" "$HERE/lib/compare-preservation.sh" "$HERE/lib/startup-failure.awk" "$HERE/lib/migration-state.sh" "$HERE/lib/console.sh" "$HERE/lib/classification-check.sh" "$P/lib/"
 cp "$HERE"/sql/*.sql "$P/sql/"
 cp "$T/retire-mock.sh" "$P/lib/legacy-model-retirement.sh"
 printf 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\n' > "$C/target/imgversion.conf"
 : > "$C/target/.env"; : > "$C/target/docker-compose.legacy.yml"
 export FAKE_TARGET="$C/target" FAKE_CALLS="$C/calls" FAKE_STATE="$C/state"
 : > "$FAKE_CALLS"
 unset FAKE_CLASSIFY FAKE_CATALOG FAKE_EXTRA FAKE_ONESHOT FAKE_DB_BYTES FAKE_DUMP_SLOW FAKE_LOOP FAKE_POLL FAKE_PROBE_FLAKY FAKE_LONG_UPDATE FAKE_NULL_HOLDER \
  FAKE_LATE_PATH FAKE_STARTUP_DIFFERENCE FAKE_WAITING FAKE_OWNER_CURRENT FAKE_ORDINARY FAKE_PROBE_FAILURE FAKE_PROBE_PARTIAL \
  FAKE_PROBE_SLOW FAKE_LOCK_CHANGED FAKE_CLIENT_RECONNECT FAKE_ADMIN_DOWN FAKE_FOREIGN FAKE_HALF_INDEX FAKE_DOCKER_FAILURE \
  FAKE_PG_RUNNING FAKE_PG_PROJECT FAKE_PLATFORM_REF FAKE_ARCH FAKE_BACKUP_FAILURE FAKE_PREPARE_FAILURE FAKE_DIFFERENCE \
  FAKE_UNHEALTHY FAKE_MISSING_MIGRATION FAKE_MARK_RAN FAKE_DRIFT FAKE_ORPHAN FAKE_STUCK FAKE_CLEARANCE FAKE_DECRYPT FAKE_KEEP \
  FAKE_RETURN FAKE_RETURN_LATE FAKE_SWAP FAKE_STALE FAKE_BUSY FAKE_SLOW FAKE_CRASH FAKE_NO_INGESTION_DEP
 RUN=''
}
# step NAME [ARGS...]: runs one step (01 takes the run options, the others --run RUN); RC and LAST are set.
step() {
 local name=$1; shift
 LAST=$C/out-$name-$((++N_RUNS)).log
 set +e
 if [[ $name == 01-check ]]; then bash "$P/steps/01-check.sh" --target "$FAKE_TARGET" --project fixture --output "$C/output" --timeout 1 "$@" > "$LAST" 2>&1
 elif [[ $name == mark-done || $name == status ]]; then bash "$P/steps/$name.sh" "$@" > "$LAST" 2>&1
 else bash "$P/steps/$name.sh" --run "$RUN" "$@" > "$LAST" 2>&1; fi
 RC=$?
 set -e
 [[ -n $RUN ]] || RUN=$(ls -d "$C/output"/fix-platform-ingestion-steps-* 2>/dev/null | head -n 1)
}
ok() { step "$@"; [[ $RC == 0 ]] || fail "step $1 exited $RC"; [[ -f $RUN/steps/$1.done || $1 == mark-done || $1 == status ]] || fail "no done record for $1"; }
through() { local s; for s in "$@"; do case $s in 02-stop|04-prepare) ok "$s" --yes ;; *) ok "$s" ;; esac; done; }
line() { grep -n -m1 -E -- "$1" "$FAKE_CALLS" | cut -d: -f1; }
N=0; N_RUNS=0
for CASE in full_run order yes_required prepare_rerun manual_done note_required stop_rerun backup_again start_skips_healthy platform_fixed airflow_later project_lock space_short dependency_unhealthy status_output check_failure screens_hidden screens_unresolved; do
 setup
 case $CASE in
 full_run)
  through 01-check 02-stop 03-backup 04-prepare 05-compare 06-resume 07-start 08-verify 09-dependents 10-airflow
  [[ -f $RUN/COMPLETE ]] || fail 'no COMPLETE'
  (cd "$RUN"; sha256sum --quiet -c SHA256SUMS; sha256sum --quiet -c backup.sha256) || fail 'checksums'
  STOPPED=$(line '^compose .* stop '); DUMP=$(line 'exec pg_dumpall'); PREP=$(line '^retire apply ')
  UPI=$(line '^compose .* up .*dts-ingestion$'); UPP=$(line '^compose .* up .*dts-platform$'); WEB=$(line '^compose .* up .*dts-platform-webapp$')
  (( STOPPED < DUMP && DUMP < PREP && PREP < UPI && UPI < UPP && UPP < WEB )) || fail "order stop=$STOPPED dump=$DUMP prepare=$PREP ingestion=$UPI platform=$UPP webapp=$WEB"
  grep -qx "retire apply dts-pg dts_platform $RUN/prepare --copied-pg --old-models-unused --yes --cluster-backup=$RUN/pg-cluster.before.sql.gz" "$FAKE_CALLS" || fail 'retirement without the step 03 backup'
  absent '^compose .* start .*dts-airflow-'
  grep -qx $'dts-airflow-scheduler\theld' "$RUN/airflow.tsv" || fail 'airflow not held'
  grep -q '^  > result: PASS$' "$RUN/summary.txt" || fail 'no PASS in summary'
  if grep -q $'\e' "$RUN/console.log"; then fail 'colors in console.log'; fi
  grep -q 'STEP 03-backup PASS. Next:' "$RUN/console.log" && grep -q "bash $P/steps/04-prepare.sh --run $RUN --yes" "$RUN/console.log" || fail 'next-step hint'
  [[ -f $RUN/steps/07-start.attention.txt ]] || fail 'no attention list'
  step status --run "$RUN"; grep -q 'All steps are done; the run is COMPLETE' "$LAST" || fail 'status after the run' ;;
 order)
  through 01-check; step 03-backup
  [[ $RC == 2 ]] && grep -q '^STOP: step 02-stop is not done for this run' "$LAST" || fail 'step 03 ran before 02'
  absent 'exec pg_dumpall' ;;
 yes_required)
  through 01-check; step 02-stop
  [[ $RC == 2 ]] && grep -q 'add --yes' "$LAST" || fail '02 without --yes'
  absent '^compose .* stop ' ;;
 prepare_rerun)
  through 01-check 02-stop 03-backup
  export FAKE_PREPARE_FAILURE=1; step 04-prepare --yes
  [[ $RC != 0 && -f $RUN/steps/04-prepare.failed && ! -f $RUN/steps/04-prepare.done ]] || fail 'failure not recorded'
  grep -q '^FAILED step=04-prepare stage=legacy-prepare' "$LAST" && grep -q "mark-done.sh --run $RUN --step 04-prepare" "$LAST" || fail 'failure guidance'
  grep -q '^== 需要关注：' "$LAST" || fail 'no attention block'
  step 05-compare; [[ $RC == 2 ]] || fail '05 ran after a failed 04'
  unset FAKE_PREPARE_FAILURE; through 04-prepare 05-compare
  [[ ! -f $RUN/steps/04-prepare.failed ]] || fail 'stale failure record' ;;
 manual_done)
  through 01-check 02-stop 03-backup
  export FAKE_PREPARE_FAILURE=1; step 04-prepare --yes; [[ $RC != 0 ]] || fail '04 should fail'
  step mark-done --run "$RUN" --step 04 --note 'archived the old models by hand with the DBA'
  [[ $RC == 0 ]] || fail "mark-done exited $RC"
  grep -q 'how=manual note=archived the old models by hand with the DBA' "$RUN/steps/04-prepare.done" || fail 'manual record'
  ls "$RUN"/steps/04-prepare.failed.* > /dev/null || fail 'failed record not kept'
  grep -q 'step 04-prepare done by hand' "$RUN/summary.txt" || fail 'summary'
  unset FAKE_PREPARE_FAILURE; through 05-compare
  step status --run "$RUN"; grep -q '04-prepare     done by hand' "$LAST" && grep -q "05-compare     done" "$LAST" || fail 'status' ;;
 note_required)
  through 01-check; step mark-done --run "$RUN" --step 02
  [[ $RC == 2 && ! -f $RUN/steps/02-stop.done ]] || fail 'marked without a note' ;;
 stop_rerun)
  through 01-check 02-stop 02-stop
  grep -qx dts-admin "$RUN/resume-services.txt" && grep -qx dts-proxy "$RUN/resume-services.txt" || fail 'resume list lost on rerun'
  grep -q 'rerun of step 02' "$LAST" || fail 'rerun not noted' ;;
 backup_again)
  through 01-check 02-stop 03-backup; step 03-backup
  [[ $RC == 2 ]] && grep -q 'already has a backup' "$LAST" || fail 'backup overwritten'
  ok 03-backup --again
  ls "$RUN"/pg-cluster.before.sql.gz.* > /dev/null && [[ -f $RUN/pg-cluster.before.sql.gz && -d $RUN/before ]] || fail 'earlier backup not kept' ;;
 start_skips_healthy)
  through 01-check 02-stop 03-backup 04-prepare 05-compare 06-resume 07-start 07-start
  grep -q 'dts-ingestion already healthy' "$LAST" && grep -q 'dts-platform already healthy' "$LAST" || fail 'healthy targets started again'
  [[ $(grep -c '^compose .* up .*dts-platform$' "$FAKE_CALLS") == 1 ]] || fail 'platform started twice' ;;
 platform_fixed)
  export FAKE_CRASH=dts-platform
  through 01-check 02-stop 03-backup 04-prepare 05-compare 06-resume
  step 07-start
  [[ $RC != 0 && -f $RUN/steps/07-start.failed ]] && grep -q '^STOP: dts-platform failed during startup and was stopped; fix the reason above, then rerun this step' "$LAST" || fail 'crash not reported'
  grep -q 'MODELING_PLAN_VERSION_REVIEW_RETIREMENT_BLOCKED' "$LAST" || fail 'cause not shown'
  unset FAKE_CRASH; through 07-start 08-verify
  grep -q 'dts-ingestion already healthy' "$C"/out-07-start-*.log || fail 'ingestion started again' ;;
 airflow_later)
  through 01-check 02-stop 03-backup 04-prepare 05-compare 06-resume 07-start 08-verify 09-dependents 10-airflow
  absent '^compose .* start .*dts-airflow-'
  ok 10-airflow --resume-airflow
  grep -q '^compose .* start dts-airflow-scheduler$' "$FAKE_CALLS" && grep -qx $'dts-airflow-scheduler\tresumed' "$RUN/airflow.tsv" || fail 'airflow not resumed later' ;;
 project_lock)
  through 01-check
  LOCKDIR=/data/dts-upgrade-evidence/fix-platform-ingestion-locks/$(printf '%s\n%s\n' "$FAKE_TARGET" fixture | sha256sum | cut -d ' ' -f1)
  install -d -m 700 /data/dts-upgrade-evidence/fix-platform-ingestion-locks; mkdir "$LOCKDIR"
  step 02-stop --yes; rmdir "$LOCKDIR"
  [[ $RC == 1 ]] && grep -q 'holds the project lock' "$LAST" || fail 'lock ignored'
  absent '^compose .* stop ' ;;
 space_short)
  export FAKE_DB_BYTES=$((1 << 60))
  through 01-check; grep -q '^WARN space: not enough free disk space' "$LAST" || fail 'no space warning in 01'
  step 02-stop --yes
  [[ $RC == 1 ]] && grep -q '^STOP: not enough free disk space; nothing was changed' "$LAST" || fail 'no space STOP in 02'
  absent '^compose .* stop '; absent '^docker stop ' ;;
 dependency_unhealthy)
  export FAKE_UNHEALTHY=dts-admin
  through 01-check; grep -q '^WARN dependencies: not ready: dts-admin (running unhealthy)' "$LAST" || fail 'no warning in 01'
  step 02-stop --yes
  [[ $RC == 1 ]] && grep -q '^STOP: a service dts-platform/dts-ingestion need is not ready; nothing was changed' "$LAST" || fail 'no STOP in 02'
  absent '^compose .* stop ' ;;
 status_output)
  through 01-check 02-stop 03-backup
  step status --output "$C/output"
  [[ $RC == 0 ]] || fail "status exited $RC"
  grep -q '03-backup      done' "$LAST" && grep -q '04-prepare     not run' "$LAST" && grep -q "bash $P/steps/04-prepare.sh --run $RUN --yes" "$LAST" || fail 'status lines' ;;
 screens_unresolved)
  ok 01-check --classification-wait 5
  through 02-stop 03-backup 04-prepare 05-compare 06-resume 07-start 08-verify
  export FAKE_CLASSIFY=unresolved
  through 09-dependents 10-airflow
  [[ -f $RUN/COMPLETE ]] || fail 'configuration failure blocked later steps'
  grep -q '^WARN classification: 1 screen(s).*deferred' "$C"/out-09-dependents-*.log || fail 'no exception warning'
  grep -q 'classification: completed with screen exceptions' "$RUN/summary.txt" || fail 'no exception summary'
  grep -q $'^2\tCONFIDENTIAL\tMISSING\tFAILED\t.*\tdevice$' "$RUN/screen-classification-failures.tsv" || fail 'no failed screen inventory'
  absent '^compose .* start .*dts-airflow-'
  unset FAKE_CLASSIFY
  ok 09-dependents
  [[ ! -s $RUN/screen-classification-failures.tsv ]] || fail 'old exceptions remained after the screen was repaired' ;;
 screens_hidden)
  # Step 09 fails while a screen has no classification snapshot; it passes on a rerun once it has one.
  ok 01-check --classification-wait 0
  through 02-stop 03-backup 04-prepare 05-compare 06-resume 07-start 08-verify
  export FAKE_CLASSIFY=missing; step 09-dependents
  [[ $RC == 1 && -f $RUN/steps/09-dependents.failed ]] || fail '09 passed with a hidden screen'
  grep -q '^STOP classification: 1 of 2 screen(s) have no current classification snapshot' "$LAST" && grep -q 'screens are hidden' "$LAST" || fail 'no classification STOP'
  grep -qx $'2\tCONFIDENTIAL\tMISSING\tFAILED\tPlatform classification contract call failed\tdevice' "$RUN/screen-classification.tsv" || fail 'tsv'
  step 10-airflow; [[ $RC == 2 && ! -f $RUN/COMPLETE ]] || fail '10 ran after a failed 09'
  unset FAKE_CLASSIFY; through 09-dependents 10-airflow
  [[ -f $RUN/COMPLETE ]] && grep -q '^  > classification: every screen has a snapshot$' "$RUN/summary.txt" || fail 'no COMPLETE after the rerun' ;;
 check_failure)
  export FAKE_SWAP=1; step 01-check
  [[ $RC != 0 && -f $RUN/steps/01-check.failed ]] && grep -q 'run 01-check.sh again with the same options' "$LAST" || fail 'check failure'
  step status --run "$RUN"; grep -q '01-check       FAILED' "$LAST" && grep -q -- "01-check.sh --target $FAKE_TARGET --project fixture --output $C/output --timeout 1" "$LAST" || fail 'status after a failed check'
  absent '^compose .* (stop|start|up) ' ;;
 esac
 N=$((N + 1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s step cases; the apply test doubles, real files; no live deployment or database operations.\n' "$N"
