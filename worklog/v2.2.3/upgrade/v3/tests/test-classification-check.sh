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
for scenario in running paused unknown failed_recovers stale missing_consumer mismatched_version blocked; do
 export FIXTURE="$T/$scenario" RECOVER=no
 mkdir -p "$FIXTURE"
 printf 'R|APPLY_COMPLETE|1|1|0|\nS|1|SECRET|t|f|APPLIED||original|snapshot-1|1|\nZ|classification-check-v1\n' > "$FIXTURE/screens"
 printf 'P|APPLY_COMPLETE|1|1|0|1|0|0|\nC|screen:1|CURRENT|snapshot-1|1|SECRET|t\nZ|classification-check-v1\n' > "$FIXTURE/catalog"
 expected=1; wait=0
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
 esac
 rc=0; dts_classification_check fake "$FIXTURE/out" "$wait" > "$FIXTURE/result" 2>&1 || rc=$?
 if [[ $expected == 0 && $rc != 0 || $expected != 0 && $rc == 0 ]]; then
  echo "FAIL $scenario expected=$expected actual=$rc"; cat "$FIXTURE/result"; exit 1
 fi
 echo "PASS $scenario"
done
echo 'PASS 8 classification-check cases; fake Docker, current snapshots and migration completion checks.'
