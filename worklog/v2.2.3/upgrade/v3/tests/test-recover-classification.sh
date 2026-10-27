#!/usr/bin/env bash
# Execute the recovery controller with deterministic fake Docker; never touches real containers.
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d); trap 'RC=$?; if ((RC)); then tail -n 12 "$T"/*.log 2>/dev/null || true; fi; rm -rf -- "$T"' EXIT
mkdir -p "$T/bin" "$T/deploy" "$T/original/before"
: > "$T/deploy/docker-compose.legacy.yml"
export RECOVERY_TARGET=$T/deploy RECOVERY_CALLS=$T/calls RECOVERY_SHA=$(cat "$HERE/CLASSIFICATION_IMAGE_COMMIT")
export RECOVERY_SCENARIO=ok
cat > "$T/bin/docker-compose" <<'MOCK'
#!/usr/bin/env bash
printf 'compose %s\n' "$*" >> "$RECOVERY_CALLS"
case " $* " in
 *' config '*) printf 'services:\n  dts-platform:\n    image: dts-platform:1.0.0\n  dts-analytics:\n    image: dts-analytics:1.0.0\n  dts-ingestion:\n    image: dts-ingestion:1.0.0\n' ;;
 *' ps -q '*) echo "${@: -1}" ;;
 *) exit 95 ;;
esac
MOCK
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf 'docker %s\n' "$*" >> "$RECOVERY_CALLS"
case "$1" in
 inspect)
  CID=$2; FMT=${@: -1}
  case "$FMT" in
   *project.working_dir*) echo "$RECOVERY_TARGET" ;;
   *compose.project*) echo deploy ;;
   *compose.service*) echo "$CID" ;;
   *State.Status*) echo 'running healthy' ;;
   *Image*) echo "sha256:$CID" ;;
   *) exit 96 ;;
  esac ;;
 image)
  case "${@: -1}" in
   *Architecture*) echo arm64 ;;
   *revision*) if [[ $RECOVERY_SCENARIO == revision ]]; then echo 0000000000000000000000000000000000000000; else echo "$RECOVERY_SHA"; fi ;;
   *Id*) IMAGE=$3; echo "sha256:${IMAGE%%:*}" ;;
   *) exit 97 ;;
  esac ;;
 ps) printf 'dts-pg\ndts-platform\ndts-analytics\ndts-ingestion\n' ;;
 exec)
  SQL=$(cat)
  if [[ $SQL == *classification-check:screens* ]]; then
   if [[ $RECOVERY_SCENARIO == missing ]]; then
    printf 'R|FAILED|1|0|1|bad sql\nS|1|SECRET|f|f|FAILED|bad sql|one||||MISSING\n'
   else printf 'R|APPLY_COMPLETE|1|1|0|\nS|1|SECRET|t|f|APPLIED||one|snapshot-1|1||CURRENT\n'; fi
   printf 'Z|classification-check-v1\n'
  elif [[ $SQL == *classification-check:catalog* ]]; then
   printf 'P|RECONCILIATION_FAILED|541|1|540|1|0|0|\nC|screen:1|CURRENT|snapshot-1|1|SECRET|t\nZ|classification-check-v1\n'
  elif [[ $SQL == *'SELECT id,exectype'* ]]; then
   printf '20260801-03-retire-ingestion-task-direct-dbt|EXECUTED\n20260801-05-retire-modeling-plan-version-review|EXECUTED\n20260801-07-retire-legacy-modeling-plan-sql-model|EXECUTED\n'
  elif [[ $SQL == *'WITH RECURSIVE documents'* ]]; then
   if [[ $RECOVERY_SCENARIO == published ]]; then printf '40\t9\t1\n'; fi
  else
   N=0; [[ $RECOVERY_SCENARIO != drift ]] || N=1
   printf 'COUNT\tfixture\t%s\n' "$N"
  fi ;;
 *) exit 98 ;;
esac
MOCK
for TOOL in python python3 jq; do
 cat > "$T/bin/$TOOL" <<'BLOCK'
#!/usr/bin/env bash
printf 'FORBIDDEN host dependency %s\n' "$0" >> "$RECOVERY_CALLS"
exit 99
BLOCK
done
chmod +x "$T/bin/"*
export PATH="$T/bin:$PATH"
printf 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0\nIMAGE_DTS_ANALYTICS=dts-analytics:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\n' > "$T/deploy/imgversion.conf"
printf 'mode=apply\ntarget=%s\nproject=deploy\n' "$T/deploy" > "$T/original/run.meta"
printf 'FAILED stage=classification-check exit=1\n' > "$T/original/console.log"
printf 'fixture backup\n' > "$T/original/pg-cluster.before.sql.gz"
(cd "$T/original"; sha256sum pg-cluster.before.sql.gz > backup.sha256)
for KIND in screens admin keycloak dependencies identityextras; do printf 'COUNT\tfixture\t0\n' > "$T/original/before/$KIND.tsv"; done
(cd "$HERE"; sha256sum sql/screen-inventory-tsv.sql sql/admin-inventory-tsv.sql sql/keycloak-inventory-tsv.sql sql/analytics-dependencies.sql sql/keycloak-extras.sql) > "$T/original/before/sql.sha256"
printf 'side=before\nwrites_frozen=yes\n' > "$T/original/before/capture.meta"
(cd "$T/original/before"; sha256sum *.tsv capture.meta sql.sha256 > SHA256SUMS)
BASE=(--target "$T/deploy" --from-evidence "$T/original" --source-sha "$RECOVERY_SHA")
bash "$HERE/recover-classification.sh" "${BASE[@]}" --output "$T/preview" > "$T/preview.log" 2>&1
[[ ! -f $T/preview/COMPLETE ]]
bash "$HERE/recover-classification.sh" "${BASE[@]}" --output "$T/complete" --complete --yes > "$T/complete.log" 2>&1
[[ -f $T/complete/COMPLETE ]]
for SCENARIO in missing revision published; do
 export RECOVERY_SCENARIO=$SCENARIO
 if bash "$HERE/recover-classification.sh" "${BASE[@]}" --output "$T/fail-$SCENARIO" --complete --yes > "$T/$SCENARIO.log" 2>&1; then cat "$T/$SCENARIO.log"; exit 1; fi
 [[ ! -f $T/fail-$SCENARIO/COMPLETE ]]
done
export RECOVERY_SCENARIO=drift
if bash "$HERE/recover-classification.sh" "${BASE[@]}" --output "$T/drift" --complete --yes > "$T/drift.log" 2>&1; then exit 1; fi
[[ ! -f $T/drift/COMPLETE ]]
REVIEW=$(cat "$T/drift/preservation-review.sha256")
bash "$HERE/recover-classification.sh" "${BASE[@]}" --output "$T/reviewed" --complete --yes --accept-preservation-sha256 "$REVIEW" > "$T/reviewed.log" 2>&1
[[ -f $T/reviewed/COMPLETE ]]
# Recovery may inspect/query/configure only; no start, stop, build, tagging or SQL writes.
! grep -Eq 'compose .* (start|stop|up|down)|docker (run|build|tag|stop)|UPDATE analytics_|pg_dumpall' "$RECOVERY_CALLS"
! grep -q 'FORBIDDEN host dependency' "$RECOVERY_CALLS"
grep -q 'FAILED stage=classification-check' "$T/original/console.log"
printf 'PASS classification recovery checks, failures and reviewed differences\n'
