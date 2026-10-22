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
ARGS=$*; printf '%s\n' "${ARGS//$'\n'/ }" >> "$FAKE_CALLS"
# Image ids: platform tag -> ...1, ingestion tag -> ...2; FAKE_SWAP makes the platform container run ...2.
case "$1" in
 image) [[ $3 == dts-platform:* ]] && echo 'sha256:platform000001' || echo 'sha256:ingestion00002' ;;
 inspect)
  case "${@: -1}" in
  # diagnose inspects all containers at once: inspect ID... --format FORMAT
  *Config.Hostname*) for ID in "${@:2:$#-3}"; do case $ID in
   platid) echo 'platid0001 172.28.0.17 |/dts-stack_dts-platform_1|running|dts-stack' ;;
   ingid) echo 'ingid00002 172.28.0.11 |/dts-stack_dts-ingestion_1|running|dts-stack' ;;
   k8sid) echo 'dts-platform-7d9f |/k8s_dts-platform_dts-platform-7d9f_default_1|running|' ;;
   *) echo 'pgid000003 172.28.0.2 |/dts-stack_dts-pg_1|running|dts-stack' ;;
   esac; done ;;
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
  else printf 'platid\ningid\npgid\n'; [[ ${FAKE_LOCK:-} != k8s ]] || echo k8sid
  fi ;;
 logs)
  # Spring Boot output of one failed start, as docker logs --timestamps shows it.
  echo '2026-10-21T01:00:01.000000000Z :: Running Spring Boot 3.4.5 :: Startup profile(s) prod ::'
  echo '2026-10-21T01:00:30.000000000Z 2026-10-21T09:00:30.1+08:00 ERROR 1 --- [main] o.s.boot.SpringApplication : Application run failed'
  echo '2026-10-21T01:00:30.000000000Z org.springframework.context.ApplicationContextException: Unable to start web server'
  case ${FAKE_LOG:-halt} in
  halt) echo 'Caused by: liquibase.exception.MigrationFailedException: Migration failed for changeset config/liquibase/changelog/20260801_03_retire_dimension_definition_legacy_migration.xml::20260801-03-retire-dimension-definition-legacy-migration::codex:'
        echo '     Reason: '
        echo '          config/liquibase/master.xml : DIMENSION_DEFINITION_LEGACY_MIGRATION_RETIREMENT_BLOCKED: finish all migration batches'
        echo 'Caused by: liquibase.exception.PreconditionFailedException: Preconditions Failed' ;;
  lock) echo 'Caused by: liquibase.exception.LockException: Could not acquire change log lock.  Currently locked by platid0001 (172.28.0.17) since 10/21/26, 9:01 AM' ;;
  checksum) echo 'Caused by: liquibase.exception.ValidationFailedException: Validation Failed:'
            echo '     1 changesets check sum'
            echo '          config/liquibase/changelog/20260719_03_model_spec_v2_expand.xml::20260719-03::codex was: 9:aaaa but is now: 9:bbbb' ;;
  sql) echo 'Caused by: liquibase.exception.MigrationFailedException: Migration failed for changeset config/liquibase/changelog/20260725_01_x.xml::20260725-01::codex:'
       echo '     Reason: liquibase.exception.DatabaseException: ERROR: could not create unique index "ux_x" Detail: Key (code)=(A) is duplicated.' ;;
  esac ;;
 exec)
  SQLTEXT=$(cat)
  if [[ $SQLTEXT == *'liquibase:probe'* ]]; then
   [[ ${FAKE_PROBE_FAILURE:-0} == 0 ]] || exit 71
   if [[ ${FAKE_PROBE_PARTIAL:-0} == 1 ]]; then echo 'L|100|partial|'; exit 0; fi
   if [[ ${FAKE_NULL_HOLDER:-0} == 1 ]]; then printf 'L|100|fixture|\nH|1||\nZ|probe-complete-v2\n'; exit 0; fi
   # FAKE_LOCK: free (default), stale/busy (held by the platform container), gone (holder no longer exists).
   case ${FAKE_LOCK:-free} in
   free) echo 'L|519|20260731-01-fixture|' ;;
   gone) echo 'L|519|20260731-01-fixture|deadbeef0001 (172.28.0.99) since 2026-10-21 09:01:00' ;;
   # A second platform in a k8s pod holds the lock and stays connected (pod IPs are unknown to docker).
   k8s) echo 'L|519|20260731-01-fixture|dts-platform-7d9f (10.244.1.5) since 2026-10-21 09:01:00'
        echo 'C|10.244.1.5|PostgreSQL JDBC Driver|3|0|0|0' ;;
   *) echo 'L|519|20260731-01-fixture|platid0001 (172.28.0.17) since 2026-10-21 09:01:00'
      if [[ $FAKE_LOCK == busy && $* == *ips=172.28.0.17* ]]; then
       printf 'S|4242|active|Lock:virtualxid|300|CREATE INDEX CONCURRENTLY ux ON t ((a || b))\nB|4242|77|172.28.0.9|idle in transaction|900|SELECT 1\n'
      fi ;;
   esac
   case ${FAKE_LOCK:-free} in
    free) : ;;
    gone) echo 'H|1|deadbeef0001 (172.28.0.99)|2026-10-21 09:01:00' ;;
    k8s) echo 'H|1|dts-platform-7d9f (10.244.1.5)|2026-10-21 09:01:00' ;;
    *) echo 'H|1|platid0001 (172.28.0.17)|2026-10-21 09:01:00' ;;
   esac
   if [[ ${FAKE_LOCK:-} == waiter && $* == *ips=172.28.0.17* ]]; then echo 'S|4242|active|-|0|SELECT LOCKED FROM public.databasechangeloglock'; fi
   # FAKE_POLL: the platform container polls the lock every 10s, as a Liquibase waiter does.
   if [[ ${FAKE_POLL:-0} == 1 && $* == *ips=172.28.0.17* ]]; then
    K=$(grep -c 'ips=172.28.0.17' "$FAKE_CALLS"); printf 'Q|4300|172.28.0.17|idle|%s.004|ROLLBACK\n' "$((1000 + 10 * K))"
   fi
   printf 'C|172.28.0.11|PostgreSQL JDBC Driver|10|0|0|0\nC|172.28.0.17|PostgreSQL JDBC Driver|10|1|1|3\n'
   printf 'Z|probe-complete-v2\n'
  else
   printf '%s\n' "$SQLTEXT" > "$FAKE_SQL"; printf 'BEGIN\nNOTICE:  platform 03 DIMENSION 未绑定维度定义/非 DIMENSION 带维度定义: 3 行   <== 会 HALT\nROLLBACK\n'
  fi ;;
 *) exit 98 ;;
esac
MOCK
chmod +x "$T/bin/docker"; export PATH="$T/bin:$PATH"
fail() { echo "FAIL $CASE: $*" >&2; exit 1; }
N=0
for CASE in help report colors no_pg lock lock_idle checksum sql swapped migrating lock_gone dep_removed k8s_holder waiting probe_failure probe_partial null_holder; do
 W=$T/$CASE; mkdir -p "$W/evidence/prepare"; export FAKE_CALLS=$W/calls FAKE_SQL=$W/sql; : > "$FAKE_CALLS"; unset DTS_COLOR TMPDIR FAKE_POLL DTS_WAITER_SECONDS FAKE_NULL_HOLDER FAKE_NO_PG FAKE_LOG FAKE_SWAP FAKE_LOCK FAKE_PROBE_FAILURE FAKE_PROBE_PARTIAL; mkdir -p "$W/target"; printf 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\n' > "$W/target/imgversion.conf"
 printf 'services:\n  dts-platform:\n    depends_on:\n      dts-pg:\n        condition: service_healthy\n      dts-ingestion:\n        condition: service_healthy\n    image: dts-platform:1.0.0\n' > "$W/target/docker-compose.legacy.yml"
 printf 'NOTICE:  PREVIEW ingestion_task rows=2\nFAILED: exit=1; preserve evidence\n' > "$W/evidence/prepare.log"
 case $CASE in
 help) bash "$HERE/diagnose.sh" --help > "$W/out"; grep -q 'Read-only' "$W/out" || fail help ;;
 report)
  mkdir -p "$W/tmp"; TMPDIR=$W/tmp bash "$HERE/diagnose.sh" --target "$W/target" --project dts-stack --evidence "$W/evidence" > "$W/out" 2>&1 || fail "rc=$?"
  [[ -z $(ls -A "$W/tmp") ]] || fail 'temporary copy left behind'
  # The closing block repeats what needs attention, with its line number on the screen.
  grep -q '^== 需要关注：[0-9]* 行' "$W/out" || fail 'no attention block'
  HALT=$(grep -n '<== 会 HALT$' "$W/out" | head -n 1 | cut -d: -f1)
  grep -q "^  $HALT: platform 03 DIMENSION .*<== 会 HALT\$" "$W/out" || fail 'HALT line not listed'
  grep -q '^  [0-9]*: .*prepare.log:2:FAILED: exit=1' "$W/out" || fail 'evidence line not listed'
  if grep -q '^  [0-9]*:    锁空闲' "$W/out"; then fail 'a free lock was listed'; fi
  grep -q -- '-- dts-platform: 标签 dts-platform:1.0.0 .*装的是 platform$' "$W/out" || fail 'platform image check'
  grep -q -- '-- dts-ingestion: .*装的是 ingestion$' "$W/out" || fail 'ingestion image check'
  ! grep -q '<== 镜像装错' "$W/out" || fail 'false image alarm'
  grep -q 'dts-platform.*Restarting' "$W/out" || fail 'container status'
  grep -q '20260801_03_retire_dimension_definition_legacy_migration.xml::' "$W/out" || fail 'changeset not reported'
  grep -q 'DIMENSION_DEFINITION_LEGACY_MIGRATION_RETIREMENT_BLOCKED' "$W/out" || fail 'halt message not reported'
  grep -q '\[退役拦截\]' "$W/out" || fail 'halt kind not named'
  grep -q '^   start failed at 2026-10-21T01:00:30.000000000Z$' "$W/out" || fail 'failure time not shown'
  grep -q '^   Migration failed for changeset config/liquibase/changelog/20260801_03_retire_dimension_definition_legacy_migration.xml::' "$W/out" || fail 'failed changeset line'
  grep -q '^   DIMENSION_DEFINITION_LEGACY_MIGRATION_RETIREMENT_BLOCKED: finish all migration batches$' "$W/out" || fail 'halt line'
  grep -q '^   Caused by: liquibase.exception.PreconditionFailedException: Preconditions Failed$' "$W/out" || fail 'innermost cause'
  grep -q '^   锁空闲' "$W/out" || fail 'free lock'
  grep -q '^     172.28.0.17  dts-stack_dts-platform_1（running）  PostgreSQL JDBC Driver：10 个会话，1 个执行中，1 个在事务中（最久 3 秒）$' "$W/out" || fail 'project client line'
  ! grep -q '<== 不属于本项目' "$W/out" || fail 'false outside-client alarm'
  grep -q '^-- docker-compose.legacy.yml 中 dts-platform 启动前等待： dts-pg dts-ingestion$' "$W/out" || fail 'platform dependencies'
  ! grep -q '不再等 dts-ingestion' "$W/out" || fail 'false dependency alarm'
  ! grep -qiE '\b(update|insert|delete|truncate|alter|drop|create)\b' <(grep -v '^--' "$HERE/sql/migration-probe.sql") || fail 'probe SQL writes'
  grep -q '3 行   <== 会 HALT' "$W/out" || fail 'diagnosis rows'
  ! grep -qxE 'BEGIN|ROLLBACK' "$W/out" || fail 'psql noise kept'
  grep -q 'prepare.log:2:FAILED: exit=1' "$W/out" || fail 'evidence failure line'
  grep -q 'BEGIN READ ONLY' "$FAKE_SQL" && grep -q '^ROLLBACK;' "$FAKE_SQL" || fail 'SQL is not a read-only transaction'
  grep -q 'label=com.docker.compose.project=dts-stack' "$FAKE_CALLS" || fail 'project not derived from target' ;;
 colors)
  export DTS_COLOR=always FAKE_LOCK=busy; bash "$HERE/diagnose.sh" > "$W/out" 2>&1 || fail "rc=$?"
  grep -q $'^\e\\[1;36m== 5\\. Liquibase' "$W/out" || fail 'step color'
  grep -q $'^\e\\[1;31m   ACTIVE：' "$W/out" || fail 'stop color'
  grep -q $'^\e\\[33m.*<== 会 HALT' "$W/out" || fail 'warn color' ;;
 swapped)
  export FAKE_SWAP=1; bash "$HERE/diagnose.sh" --target "$W/target" --project dts-stack > "$W/out" 2>&1 || fail "rc=$?"
  grep -q -- '-- dts-platform: .*装的是 ingestion$' "$W/out" && grep -q '<== 镜像装错：dts-platform 应运行 platform 程序' "$W/out" || fail 'swap not reported'
  grep -q '<== 容器用的不是 dts-platform:1.0.0 当前指向的镜像' "$W/out" || fail 'stale container not reported' ;;
 lock|checksum|sql)
  # lock: the restarted platform container carries the holder's host name and only polls the lock.
  export FAKE_LOG=$CASE; [[ $CASE != lock ]] || export FAKE_LOCK=stale FAKE_POLL=1
  bash "$HERE/diagnose.sh" > "$W/out" 2>&1 || fail "rc=$?"
  case $CASE in
  lock) grep -q '\[锁未释放\]' "$W/out" || fail 'lock kind'
   grep -q '^   Could not acquire change log lock.  Currently locked by platid0001 (172.28.0.17)' "$W/out" || fail 'lock line'
   grep -q '^   持有者 platid0001 (172.28.0.17) since 2026-10-21 09:01:00；对应容器：dts-stack_dts-platform_1（running）$' "$W/out" || fail 'holder container'
   grep -q '^   dts-stack_dts-platform_1 带着持有者的主机名' "$W/out" || fail 'watch notice'
   grep -q '^   WAITING（已证实）：dts-stack_dts-platform_1 在 [0-9]* 秒内轮询锁表 3 次' "$W/out" && grep -q '^   apply 会停掉它' "$W/out" || fail 'waiter verdict' ;;
  checksum) grep -q '\[checksum 不符\]' "$W/out" && grep -q '20260719-03::codex was: 9:aaaa but is now: 9:bbbb' "$W/out" || fail 'checksum kind' ;;
  sql) grep -q '\[SQL 报错\]' "$W/out" && grep -q 'ERROR: could not create unique index' "$W/out" || fail 'sql kind' ;;
  esac ;;
 lock_idle)
  # The same container shows no poll in the window: it may be migrating between statements.
  export FAKE_LOCK=stale DTS_WAITER_SECONDS=4
  if bash "$HERE/diagnose.sh" > "$W/out" 2>&1; then fail 'unproven holder was accepted'; fi
  grep -q '^   UNKNOWN：4 秒内没看到 dts-stack_dts-platform_1 轮询锁表' "$W/out" && grep -q 'docker logs --tail 50 dts-stack_dts-platform_1' "$W/out" || fail 'undecided verdict' ;;
 migrating)
  export FAKE_LOCK=busy; bash "$HERE/diagnose.sh" > "$W/out" 2>&1 || fail "rc=$?"
  grep -q '^   ACTIVE：' "$W/out" || fail 'running verdict'
  grep -q '^     pid 4242 active，等待 Lock:virtualxid，已运行 300 秒：CREATE INDEX CONCURRENTLY ux ON t ((a || b))$' "$W/out" || fail 'session line'
  grep -q '^       被 pid 77 阻塞（172.28.0.9，idle in transaction，900 秒）：SELECT 1$' "$W/out" || fail 'blocker line'
  grep -q '<== 迁移被上面的会话阻塞' "$W/out" || fail 'blocked verdict' ;;
 lock_gone)
  export FAKE_LOCK=gone; bash "$HERE/diagnose.sh" > "$W/out" 2>&1 || fail "rc=$?"
  grep -q '对应容器：本机找不到' "$W/out" && grep -q '^   STALE：持有者的地址没有连着 dts_platform' "$W/out" || fail 'gone verdict' ;;
 dep_removed)
  # The site commented out the dts-ingestion dependency of dts-platform.
  printf 'services:\n  dts-platform:\n    depends_on:\n      dts-pg:\n        condition: service_healthy\n      #dts-ingestion:\n      #  condition: service_healthy\n    image: dts-platform:1.0.0\n' > "$W/target/docker-compose.legacy.yml"
  bash "$HERE/diagnose.sh" --target "$W/target" --project dts-stack > "$W/out" 2>&1 || fail "rc=$?"
  grep -q '启动前等待： dts-pg$' "$W/out" && grep -q '<== 不再等 dts-ingestion（现场改过）' "$W/out" || fail 'removed dependency not reported' ;;
 k8s_holder)
  export FAKE_LOCK=k8s; if bash "$HERE/diagnose.sh" > "$W/out" 2>&1; then fail 'outside holder was treated as certainly stale'; fi
  grep -q '^  [0-9]*:    UNKNOWN：k8s_dts-platform_dts-platform-7d9f_default_1 带着持有者的主机名' "$W/out" || fail 'UNKNOWN not listed at the end'
  grep -q '^   持有者 dts-platform-7d9f (10.244.1.5) since 2026-10-21 09:01:00；对应容器：k8s_dts-platform_dts-platform-7d9f_default_1（running，不属于本项目）$' "$W/out" || fail 'k8s holder'
  grep -q '^   UNKNOWN：k8s_dts-platform_dts-platform-7d9f_default_1 带着持有者的主机名，但 Docker 看不到它的地址' "$W/out" || fail 'outside holder verdict'
  grep -q '^     10.244.1.5  本机容器中找不到  PostgreSQL JDBC Driver：3 个会话' "$W/out" && grep -q '^       <== 来源未归属' "$W/out" || fail 'outside client' ;;
 waiting)
  # One poll caught running is not enough by itself; the repeated poll proves the waiter.
  export FAKE_LOCK=waiter FAKE_POLL=1; bash "$HERE/diagnose.sh" > "$W/out" 2>&1 || fail "rc=$?"
  grep -q '^   WAITING（已证实）：' "$W/out" || fail 'waiter misclassified'
  if grep -q '^   ACTIVE：' "$W/out"; then fail 'lock polling is not DDL'; fi ;;
 null_holder)
  export FAKE_NULL_HOLDER=1
  if bash "$HERE/diagnose.sh" > "$W/out" 2>&1; then fail 'missing ownership was accepted'; fi
  grep -q '^   UNKNOWN：锁行存在' "$W/out" || fail 'missing owner not reported'
  if grep -q '^   锁空闲' "$W/out"; then fail 'held lock with null ownership reported free'; fi ;;
 probe_failure|probe_partial)
  if [[ $CASE == probe_failure ]]; then export FAKE_PROBE_FAILURE=1; else export FAKE_PROBE_PARTIAL=1; fi
  if bash "$HERE/diagnose.sh" > "$W/out" 2>&1; then fail 'probe failure was accepted'; fi
  grep -q UNKNOWN "$W/out" || fail 'missing UNKNOWN status'
  if grep -q '^   锁空闲' "$W/out"; then fail 'failed probe reported free'; fi ;;
 no_pg)
  export FAKE_NO_PG=1; if bash "$HERE/diagnose.sh" > "$W/out" 2>&1; then fail 'missing PG was accepted'; fi
  grep -q 'PG 未运行' "$W/out" || fail 'no PG message'; ! grep -q '^exec' "$FAKE_CALLS" || fail 'exec without PG' ;;
 esac
 ! grep -vE '^(ps|logs|exec|inspect|image inspect|run --rm --network none) ' "$FAKE_CALLS" | grep -q . || fail "non read-only docker call: $(grep -vE '^(ps|logs|exec|inspect|image inspect|run --rm --network none) ' "$FAKE_CALLS" | head -n 1)"
 # One inspect for the whole container map, not one per container.
 [[ $CASE == help || $CASE == no_pg ]] || [[ $(grep -c -- '--format {{.Config.Hostname}}' "$FAKE_CALLS") == 1 ]] || fail 'container map not inspected in one call'
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s diagnose cases; fake docker, read-only calls only.\n' "$N"
