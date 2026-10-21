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
# Image ids: platform tag -> ...1, ingestion tag -> ...2; FAKE_SWAP makes the platform container run ...2.
case "$1" in
 image) [[ $3 == dts-platform:* ]] && echo 'sha256:platform000001' || echo 'sha256:ingestion00002' ;;
 inspect)
  case "${@: -1}" in
  '{{.Image}}') if [[ $2 == platid && ${FAKE_SWAP:-0} == 1 ]]; then echo 'sha256:ingestion00002'; elif [[ $2 == platid ]]; then echo 'sha256:platform000001'; else echo 'sha256:ingestion00002'; fi ;;
  *) echo 'running 2026-10-21T09:00:00Z 3' ;;
  esac ;;
 run) [[ $2 == --rm && $3 == --network && $4 == none ]] || exit 97
  [[ $7 == sha256:platform000001 ]] && echo '7768 0' || echo '0 766' ;;
 ps)
  if [[ $* == *--format* ]]; then printf 'dts-pg\tUp 2 hours (healthy)\ndts-platform\tRestarting (1) 5 seconds ago\n'
  elif [[ $* == *service=dts-pg* ]]; then [[ ${FAKE_NO_PG:-0} == 1 ]] || echo pgid
  elif [[ $* == *service=dts-platform* ]]; then echo platid
  elif [[ $* == *service=dts-ingestion* ]]; then echo ingid
  fi ;;
 logs)
  case ${FAKE_LOG:-halt} in
  halt) echo 'liquibase.exception.MigrationFailedException: Migration failed for changeset config/liquibase/changelog/20260801_03_retire_dimension_definition_legacy_migration.xml::20260801-03-retire-dimension-definition-legacy-migration::codex:'
        echo '     Reason: liquibase.exception.PreconditionFailedException: Preconditions Failed ... DIMENSION_DEFINITION_LEGACY_MIGRATION_RETIREMENT_BLOCKED: finish all migration batches' ;;
  lock) echo 'INFO liquibase.lockservice : Waiting for changelog lock....'
        echo 'liquibase.exception.LockException: Could not acquire change log lock.  Currently locked by dts-platform (172.28.0.11) since 10/21/26, 9:01 AM' ;;
  checksum) echo 'liquibase.exception.ValidationFailedException: Validation Failed:'
            echo '     1 changesets check sum'
            echo '          config/liquibase/changelog/20260719_03_model_spec_v2_expand.xml::20260719-03::codex was: 9:aaaa but is now: 9:bbbb' ;;
  sql) echo 'liquibase.exception.MigrationFailedException: Migration failed for changeset config/liquibase/changelog/20260725_01_x.xml::20260725-01::codex:'
       echo '     Reason: liquibase.exception.DatabaseException: ERROR: could not create unique index "ux_x" Detail: Key (code)=(A) is duplicated.' ;;
  esac ;;
 exec) cat > "$FAKE_SQL"; printf 'BEGIN\nNOTICE:  platform 03 DIMENSION 未绑定维度定义/非 DIMENSION 带维度定义: 3 行   <== 会 HALT\nROLLBACK\n' ;;
 *) exit 98 ;;
esac
MOCK
chmod +x "$T/bin/docker"; export PATH="$T/bin:$PATH"
fail() { echo "FAIL $CASE: $*" >&2; exit 1; }
N=0
for CASE in help report no_pg lock checksum sql swapped; do
 W=$T/$CASE; mkdir -p "$W/evidence/prepare"; export FAKE_CALLS=$W/calls FAKE_SQL=$W/sql; : > "$FAKE_CALLS"; unset FAKE_NO_PG FAKE_LOG FAKE_SWAP; mkdir -p "$W/target"; printf 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\n' > "$W/target/imgversion.conf"
 printf 'NOTICE:  PREVIEW ingestion_task rows=2\nFAILED: exit=1; preserve evidence\n' > "$W/evidence/prepare.log"
 case $CASE in
 help) bash "$HERE/diagnose.sh" --help > "$W/out"; grep -q 'Read-only' "$W/out" || fail help ;;
 report)
  bash "$HERE/diagnose.sh" --target "$W/target" --project dts-stack --evidence "$W/evidence" > "$W/out" 2>&1 || fail "rc=$?"
  grep -q -- '-- dts-platform: 标签 dts-platform:1.0.0 .*装的是 platform$' "$W/out" || fail 'platform image check'
  grep -q -- '-- dts-ingestion: .*装的是 ingestion$' "$W/out" || fail 'ingestion image check'
  ! grep -q '<== 镜像装错' "$W/out" || fail 'false image alarm'
  grep -q 'dts-platform.*Restarting' "$W/out" || fail 'container status'
  grep -q '20260801_03_retire_dimension_definition_legacy_migration.xml::' "$W/out" || fail 'changeset not reported'
  grep -q 'DIMENSION_DEFINITION_LEGACY_MIGRATION_RETIREMENT_BLOCKED' "$W/out" || fail 'halt message not reported'
  grep -q '\[退役拦截\]' "$W/out" || fail 'halt kind not named'
  grep -q '^ *Reason: .*Preconditions Failed' "$W/out" || fail 'failure block not shown'
  grep -q '3 行   <== 会 HALT' "$W/out" || fail 'diagnosis rows'
  ! grep -qxE 'BEGIN|ROLLBACK' "$W/out" || fail 'psql noise kept'
  grep -q 'prepare.log:2:FAILED: exit=1' "$W/out" || fail 'evidence failure line'
  grep -q 'BEGIN READ ONLY' "$FAKE_SQL" && grep -q '^ROLLBACK;' "$FAKE_SQL" || fail 'SQL is not a read-only transaction'
  grep -q 'label=com.docker.compose.project=dts-stack' "$FAKE_CALLS" || fail 'project not derived from target' ;;
 swapped)
  export FAKE_SWAP=1; bash "$HERE/diagnose.sh" --target "$W/target" --project dts-stack > "$W/out" 2>&1 || fail "rc=$?"
  grep -q -- '-- dts-platform: .*装的是 ingestion$' "$W/out" && grep -q '<== 镜像装错：dts-platform 应运行 platform 程序' "$W/out" || fail 'swap not reported'
  grep -q '<== 容器用的不是 dts-platform:1.0.0 当前指向的镜像' "$W/out" || fail 'stale container not reported' ;;
 lock|checksum|sql)
  export FAKE_LOG=$CASE; bash "$HERE/diagnose.sh" > "$W/out" 2>&1 || fail "rc=$?"
  case $CASE in
  lock) grep -q '\[锁未释放\]' "$W/out" || fail 'lock kind' ;;
  checksum) grep -q '\[checksum 不符\]' "$W/out" && grep -q '20260719-03::codex was: 9:aaaa but is now: 9:bbbb' "$W/out" || fail 'checksum kind' ;;
  sql) grep -q '\[SQL 报错\]' "$W/out" && grep -q 'ERROR: could not create unique index' "$W/out" || fail 'sql kind' ;;
  esac ;;
 no_pg)
  export FAKE_NO_PG=1; bash "$HERE/diagnose.sh" > "$W/out" 2>&1 || fail "rc=$?"
  grep -q 'PG 未运行' "$W/out" || fail 'no PG message'; ! grep -q '^exec' "$FAKE_CALLS" || fail 'exec without PG' ;;
 esac
 ! grep -vE '^(ps|logs|exec|inspect|image inspect|run --rm --network none) ' "$FAKE_CALLS" | grep -q . || fail "non read-only docker call: $(grep -vE '^(ps|logs|exec|inspect|image inspect|run --rm --network none) ' "$FAKE_CALLS" | head -n 1)"
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s diagnose cases; fake docker, read-only calls only.\n' "$N"
