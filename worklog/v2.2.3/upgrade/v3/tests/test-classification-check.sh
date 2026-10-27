#!/usr/bin/env bash
# Read-only classification checks exercised with Docker doubles; no real service or database is touched.
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
sql=$(cat)
if [[ $sql == *classification-check:screens* ]]; then
 n=$(( $(cat "$FIXTURE/calls" 2>/dev/null || echo 0) + 1 )); echo "$n" > "$FIXTURE/calls"
 if [[ ${RECOVER:-no} == yes && $n -gt 1 ]]; then cat "$FIXTURE/recovered"; else cat "$FIXTURE/screens"; fi
else cat "$FIXTURE/catalog"; fi
MOCK
chmod +x "$T/bin/docker"
export PATH="$T/bin:$PATH" DTS_CLASSIFY_POLL_SECONDS=1
source "$HERE/lib/classification-check.sh"
cases=0
for scenario in running paused unknown failed_recovers stale missing_consumer mismatched_version blocked configuration_strict configuration_continue configuration_all configuration_network configuration_other_failure configuration_pending configuration_paused configuration_catalog_failed configuration_catalog_running configuration_catalog_lowered configuration_stale configuration_blocked screen_unknown screen_running screen_failed_zero invalid_policy; do
 export FIXTURE="$T/$scenario" RECOVER=no
 mkdir -p "$FIXTURE"
 printf 'R|APPLY_COMPLETE|1|1|0|\nS|1|SECRET|t|f|APPLIED||original|snapshot-1|1|\nZ|classification-check-v1\n' > "$FIXTURE/screens"
 printf 'P|APPLY_COMPLETE|1|1|0|1|0|0|\nC|screen:1|CURRENT|snapshot-1|1|SECRET|t\nZ|classification-check-v1\n' > "$FIXTURE/catalog"
 expected=1; wait=0; policy=strict
 case "$scenario" in
  running|paused|unknown)
   state=APPLY_RUNNING; [[ $scenario != paused ]] || state=PAUSED; [[ $scenario != unknown ]] || state=UNRECOGNIZED
   sed -i "s/P|APPLY_COMPLETE/P|$state/" "$FIXTURE/catalog" ;;
  failed_recovers)
   cp "$FIXTURE/screens" "$FIXTURE/recovered"
   printf 'R|FAILED|1|0|1|source was missing\nS|1|SECRET|f|f|FAILED|source was missing|original|||\nZ|classification-check-v1\n' > "$FIXTURE/screens"
   export RECOVER=yes; wait=3; expected=0 ;;
  stale) sed -i 's/SECRET|t$/SECRET|f/' "$FIXTURE/catalog" ;;
  missing_consumer) sed -i '/^C|/d' "$FIXTURE/catalog" ;;
  mismatched_version) sed -i 's/|1|SECRET|t/|2|SECRET|t/' "$FIXTURE/catalog" ;;
  blocked) sed -i 's/original|snapshot-1|1|$/original|snapshot-1|1|BLOCKED_UPSTREAM/' "$FIXTURE/screens" ;;
  screen_unknown|screen_running|screen_failed_zero)
   policy=continue-unresolved
   state=UNRECOGNIZED
   [[ $scenario != screen_running ]] || state=APPLY_RUNNING
   [[ $scenario != screen_failed_zero ]] || state=FAILED
   sed -i "s/R|APPLY_COMPLETE/R|$state/" "$FIXTURE/screens" ;;
  configuration_*|invalid_policy)
   policy=continue-unresolved
   printf 'R|FAILED|2|1|1|Screen contains data sources without classification identity: component.sqlConfig:sql:未绑定有效数据库\nS|1|SECRET|t|f|APPLIED||original|snapshot-1|1|\nS|2|INTERNAL|f|f|FAILED|Screen contains data sources without classification identity: component.sqlConfig:sql:未绑定有效数据库|未绑定设备屏|||\nZ|classification-check-v1\n' > "$FIXTURE/screens"
   case "$scenario" in
    configuration_strict) policy=strict ;;
    configuration_continue) expected=0; wait=4 ;;
    configuration_all) expected=0; sed -i '/^S|1|/d;s/R|FAILED|2|1|1/R|FAILED|1|0|1/' "$FIXTURE/screens" ;;
    configuration_network) sed -i 's/Screen contains data sources without classification identity: component.sqlConfig:sql:未绑定有效数据库/Platform classification contract call failed: Connection refused/g' "$FIXTURE/screens" ;;
    configuration_other_failure) sed -i 's/R|FAILED|2|1|1/R|FAILED|3|1|2/' "$FIXTURE/screens" ;;
    configuration_pending)
     sed -i '/^Z|/i S|3|SECRET|f|f|-||pending|||' "$FIXTURE/screens" ;;
    configuration_paused) sed -i 's/R|FAILED/R|PAUSED/' "$FIXTURE/screens" ;;
    configuration_catalog_failed) sed -i 's/P|APPLY_COMPLETE/P|FAILED/' "$FIXTURE/catalog" ;;
    configuration_catalog_running) sed -i 's/P|APPLY_COMPLETE/P|APPLY_RUNNING/' "$FIXTURE/catalog" ;;
    configuration_catalog_lowered) sed -i 's/P|APPLY_COMPLETE|1|1|0|1|0|0|/P|RECONCILIATION_FAILED|1|1|0|1|0|1|/' "$FIXTURE/catalog" ;;
    configuration_stale) sed -i 's/SECRET|t$/SECRET|f/' "$FIXTURE/catalog" ;;
    configuration_blocked) sed -i 's/original|snapshot-1|1|$/original|snapshot-1|1|BLOCKED_INVALID_EVIDENCE/' "$FIXTURE/screens" ;;
    invalid_policy) policy=skip-everything ;;
   esac ;;

 esac
 rc=0; dts_classification_check fake "$FIXTURE/out" "$wait" "$policy" > "$FIXTURE/result" 2>&1 || rc=$?
 if [[ $expected == 0 && $rc != 0 || $expected != 0 && $rc == 0 ]]; then
  echo "FAIL $scenario expected=$expected actual=$rc"; cat "$FIXTURE/result"; exit 1
 fi
 if [[ $scenario == configuration_continue || $scenario == configuration_all ]]; then
  grep -q '^WARN classification: .*screen(s).*deferred' "$FIXTURE/result"
  grep -q '^classification: .*ready; .*deferred' "$FIXTURE/result"
  grep -q $'^2\tINTERNAL\tMISSING\tFAILED\t.*\t未绑定设备屏$' "$FIXTURE/out/screen-classification-failures.tsv"
  [[ $(cat "$FIXTURE/calls") == 1 ]] || { echo 'FAIL configuration exceptions caused a wait'; exit 1; }
  if grep -q '^STOP classification' "$FIXTURE/result"; then echo 'FAIL a deferred screen stopped the check'; exit 1; fi
 fi
 if [[ $scenario == invalid_policy ]]; then [[ $rc == 2 ]] || exit 1; fi
 cases=$((cases+1))
 echo "PASS $scenario"
done
printf 'PASS %s classification-check cases; fake Docker, per-screen configuration failures and strict system checks.\n' "$cases"
