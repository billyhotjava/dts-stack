#!/usr/bin/env bash
# Offline tests: fake docker returns canned containers, logs and psql output; the tool must stay read-only.
set -euo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Run as root'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$FAKE_CALLS"
case "$1" in
 ps)
  if [[ $* == *--format* ]]; then printf 'dts-pg\tUp 2 hours (healthy)\ndts-platform\tRestarting (1) 5 seconds ago\n'
  elif [[ $* == *service=dts-pg* ]]; then [[ ${FAKE_NO_PG:-0} == 1 ]] || echo pgid
  elif [[ $* == *service=dts-platform* ]]; then echo platid
  fi ;;
 logs) echo 'liquibase.exception.MigrationFailedException: Migration failed for changeset config/liquibase/changelog/20260801_03_retire_dimension_definition_legacy_migration.xml::20260801-03-retire-dimension-definition-legacy-migration::codex:'
       echo '     Reason: liquibase.exception.PreconditionFailedException: Preconditions Failed ... DIMENSION_DEFINITION_LEGACY_MIGRATION_RETIREMENT_BLOCKED: finish all migration batches' ;;
 exec) cat > "$FAKE_SQL"; printf 'BEGIN\nNOTICE:  platform 03 DIMENSION 未绑定维度定义/非 DIMENSION 带维度定义: 3 行   <== 会 HALT\nROLLBACK\n' ;;
 *) exit 98 ;;
esac
MOCK
chmod +x "$T/bin/docker"; export PATH="$T/bin:$PATH"
fail() { echo "FAIL $CASE: $*" >&2; exit 1; }
N=0
for CASE in help report no_pg; do
 W=$T/$CASE; mkdir -p "$W/evidence/prepare"; export FAKE_CALLS=$W/calls FAKE_SQL=$W/sql; : > "$FAKE_CALLS"; unset FAKE_NO_PG
 printf 'NOTICE:  PREVIEW ingestion_task rows=2\nFAILED: exit=1; preserve evidence\n' > "$W/evidence/prepare.log"
 case $CASE in
 help) bash "$HERE/diagnose.sh" --help > "$W/out"; grep -q 'Read-only' "$W/out" || fail help ;;
 report)
  bash "$HERE/diagnose.sh" --target /data/dts-stack --evidence "$W/evidence" > "$W/out" 2>&1 || fail "rc=$?"
  grep -q 'dts-platform.*Restarting' "$W/out" || fail 'container status'
  grep -q '20260801_03_retire_dimension_definition_legacy_migration.xml::' "$W/out" || fail 'changeset not reported'
  grep -q 'DIMENSION_DEFINITION_LEGACY_MIGRATION_RETIREMENT_BLOCKED' "$W/out" || fail 'halt message not reported'
  grep -q '3 行   <== 会 HALT' "$W/out" || fail 'diagnosis rows'
  ! grep -qxE 'BEGIN|ROLLBACK' "$W/out" || fail 'psql noise kept'
  grep -q 'prepare.log:2:FAILED: exit=1' "$W/out" || fail 'evidence failure line'
  grep -q 'BEGIN READ ONLY' "$FAKE_SQL" && grep -q '^ROLLBACK;' "$FAKE_SQL" || fail 'SQL is not a read-only transaction'
  grep -q 'label=com.docker.compose.project=dts-stack' "$FAKE_CALLS" || fail 'project not derived from target' ;;
 no_pg)
  export FAKE_NO_PG=1; bash "$HERE/diagnose.sh" > "$W/out" 2>&1 || fail "rc=$?"
  grep -q 'PG 未运行' "$W/out" || fail 'no PG message'; ! grep -q '^exec' "$FAKE_CALLS" || fail 'exec without PG' ;;
 esac
 ! grep -vE '^(ps|logs|exec) ' "$FAKE_CALLS" | grep -q . || fail "non read-only docker call: $(grep -vE '^(ps|logs|exec) ' "$FAKE_CALLS" | head -n 1)"
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s diagnose cases; fake docker, read-only calls only.\n' "$N"
