#!/usr/bin/env bash
# 显式开发验证入口；普通 run-tests.sh 不会自动启动真实容器。
# 无网络、无端口、无宿主挂载、仅 tmpfs；不读取/修改正式 Compose 项目。
set -euo pipefail
umask 077
if [[ ${1:-} != --run-isolated || $# -gt 2 ]]; then
 echo 'Usage: bash tests/integration-migration-locks.sh --run-isolated [COPY_OF_PLATFORM_DUMP]'
 echo 'Uses an already loaded postgres:17.6 image by ID; optional dump is read-only input.'
 exit 2
fi
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
DUMP=${2:-}
[[ -z $DUMP || ( -f $DUMP && ! -L $DUMP ) ]] || { echo 'STOP: dump must be a regular file' >&2; exit 2; }
for TOOL in docker timeout awk mktemp; do command -v "$TOOL" >/dev/null; done
IMAGE=$(docker image inspect postgres:17.6 --format '{{.Id}}')
[[ $IMAGE =~ ^sha256:[a-f0-9]{64}$ ]] || exit 2
LOGS=$(mktemp -d "${TMPDIR:-/tmp}/dts-v3-sql-test.XXXXXX")
CID=''; PEER=''
cleanup() {
 local rc=$?
 trap - EXIT
 # 只删除本次 docker run 返回的测试容器 ID；不按名称匹配、不清理其他容器/卷。
 [[ ! $CID =~ ^[a-f0-9]{64}$ ]] || docker rm -f "$CID" >/dev/null 2>&1 || true
 [[ -z $PEER ]] || wait "$PEER" 2>/dev/null || true
 printf 'SQL test exit=%s; private logs: %s\n' "$rc" "$LOGS"
 exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
# 与正式 legacy PG 一致：Docker 18.09 ARM64 的默认 seccomp 会拒绝新版 PG 系统调用。
# 只对这个隔离、无挂载的临时容器使用，不修改 Docker 或正式容器的配置。
CID=$(docker run -d --network none --security-opt seccomp=unconfined \
 --tmpfs /var/lib/postgresql/data:rw,size=512m --memory=384m --pids-limit=96 \
 -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_USER=postgres -e POSTGRES_DB=dts_platform \
 -e PGDATA=/var/lib/postgresql/data/pgdata \
 "$IMAGE" -c shared_buffers=16MB -c fsync=off -c synchronous_commit=off)
[[ $CID =~ ^[a-f0-9]{64}$ ]] || exit 2
READY=no
for ROUND in {1..60}; do
 if [[ $(docker inspect "$CID" --format '{{.State.Running}}') != true ]]; then break; fi
 # 等正式 postmaster；初始化阶段的临时 Unix-socket server 还不算就绪。
 if [[ $(docker exec "$CID" psql -X -At -U postgres -d dts_platform -c 'SHOW listen_addresses' 2>/dev/null || true) == '*' ]]; then READY=yes; break; fi
 sleep 1
done
[[ $READY == yes ]] || { docker logs "$CID" > "$LOGS/start.log" 2>&1; exit 1; }
# 复用正式 SQL 传输层，确认 psql 参数和 Docker timeout 同样有效。
DTS_PROBE_TIMEOUT_SECONDS=1
# The test sessions poll every 6 seconds; three polls need about 13 seconds.
DTS_WAITER_SECONDS=25
source "$HERE/lib/migration-state.sh"
q() { dts_pg_query "$CID" "$@"; }
reset_lock() {
 q <<'SQL'
DELETE FROM public.databasechangeloglock;
INSERT INTO public.databasechangeloglock VALUES(1,true,'2026-10-21 01:02:03','old-holder (192.0.2.10)');
SQL
}
release() {
 q -v expected_id=1 -v 'expected_holder=old-holder (192.0.2.10)' \
   -v 'expected_granted=2026-10-21 01:02:03' < "$HERE/sql/release-stale-lock.sql"
}
assert_locked() { [[ $(q <<< 'SELECT locked FROM public.databasechangeloglock WHERE id=1') == t ]]; }
start_peer() {
 # 用 application_name 唯一标识测试会话；不连接任何正式数据库。
 docker exec -e PGAPPNAME=dts_v3_test_peer "$CID" psql -X -q -U postgres -d dts_platform \
  -v ON_ERROR_STOP=1 -c "$1" > "$LOGS/peer.log" 2>&1 &
 PEER=$!
 local ready=no
 for round in {1..50}; do
  if [[ $(q <<< "SELECT count(*) FROM pg_stat_activity WHERE application_name='dts_v3_test_peer' AND query LIKE '%pg_sleep%' AND state='active'") == 1 ]]; then ready=yes; break; fi
  sleep 0.1
 done
 [[ $ready == yes ]]
}
stop_peer() {
 q <<< "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name='dts_v3_test_peer'" > /dev/null
 wait "$PEER" 2>/dev/null || true
 PEER=''
}
q <<'SQL'
CREATE TABLE public.databasechangeloglock(id integer PRIMARY KEY, locked boolean, lockgranted timestamp, lockedby text);
CREATE TABLE public.databasechangelog(id text, author text, orderexecuted integer);
SQL
reset_lock
P=$(q -v ips= < "$HERE/sql/migration-probe.sql")
dts_probe_valid "$P"
[[ $(dts_lock_state "$P") == STALE ]]
[[ $(release) == RELEASED ]]
[[ $(dts_lock_state "$(q -v ips= < "$HERE/sql/migration-probe.sql")") == FREE ]]
echo 'PASS exact lock generation released; full probe validated'
reset_lock
q <<< "UPDATE public.databasechangeloglock SET lockedby='new-holder (192.0.2.20)'" >/dev/null
if release > "$LOGS/generation.log" 2>&1; then echo 'FAIL changed generation was released'; exit 1; fi
assert_locked
grep -q LOCK_CHANGED "$LOGS/generation.log"
echo 'PASS changed lock generation refused and preserved'
reset_lock
start_peer 'SELECT pg_sleep(30)'
if release > "$LOGS/reconnect.log" 2>&1; then echo 'FAIL late client was ignored'; exit 1; fi
grep -q CLIENT_RECONNECTED "$LOGS/reconnect.log"
stop_peer
assert_locked
echo 'PASS late client refused; lock preserved'
reset_lock
start_peer 'BEGIN; LOCK TABLE public.databasechangeloglock IN ACCESS EXCLUSIVE MODE; SELECT pg_sleep(30)'
if release > "$LOGS/timeout.log" 2>&1; then echo 'FAIL blocked release did not time out'; exit 1; fi
grep -q 'statement timeout\|lock timeout' "$LOGS/timeout.log"
stop_peer
assert_locked
[[ $(release) == RELEASED ]]
echo 'PASS blocked SQL canceled; lock preserved'
q <<'SQL'
CREATE TABLE public.model_release_candidate(id integer);
CREATE INDEX uk_model_release_candidate_active_plan ON public.model_release_candidate(id);
CREATE INDEX uk_model_release_candidate_active_plan_published_history ON public.model_release_candidate(id);
SQL
q < "$HERE/sql/liquibase-repair.sql" > "$LOGS/repair.log" 2>&1
[[ $(q <<< "SELECT to_regclass('public.uk_model_release_candidate_active_plan_published_history') IS NULL") == t ]]
q <<< 'ALTER INDEX uk_model_release_candidate_active_plan RENAME TO uk_model_release_candidate_active_plan_published_history' >/dev/null
q < "$HERE/sql/liquibase-repair.sql" >> "$LOGS/repair.log" 2>&1
[[ $(q <<< "SELECT to_regclass('public.uk_model_release_candidate_active_plan') IS NOT NULL") == t ]]
echo 'PASS both interrupted-index repair states'
# The waiter proof on real pg_stat_activity: one TCP session polls the held lock as Liquibase does
# (SELECT, ROLLBACK, pause), another one keeps writing. Sessions from 127.0.0.1 stand in for a container.
probe_ips() { q -v "ips=$1" < "$HERE/sql/migration-probe.sql"; }
start_script() {
 docker exec -i -e PGAPPNAME=dts_v3_test_peer "$CID" psql -X -q -h 127.0.0.1 -U postgres -d dts_platform < "$1" > "$LOGS/peer.log" 2>&1 &
 PEER=$!
}
for i in 1 2 3 4 5 6; do printf '%s\n' 'BEGIN;' 'SELECT locked FROM public.databasechangeloglock WHERE id=1;' 'ROLLBACK;' '\! sleep 6'; done > "$LOGS/poll.sql"
for i in 1 2 3 4 5 6 7 8; do printf '%s\n' 'UPDATE public.databasechangeloglock SET lockedby = lockedby WHERE id = 2;' '\! sleep 3'; done > "$LOGS/work.sql"
reset_lock
start_script "$LOGS/poll.sql"
V=$(dts_watch_waiter probe_ips 127.0.0.1 "$LOGS/waiter-poll.txt") || { echo "FAIL polling session not proven a waiter: $V"; exit 1; }
[[ $V == PROVEN\|* ]]
grep -q '|Q|[0-9]*|127.0.0.1|idle|[0-9.]*|ROLLBACK;$' "$LOGS/waiter-poll.txt"
stop_peer
echo "PASS a session polling the lock is proven a waiter ($V)"
start_script "$LOGS/work.sql"
if V=$(dts_watch_waiter probe_ips 127.0.0.1 "$LOGS/waiter-work.txt"); then echo "FAIL working session taken for a waiter: $V"; exit 1; fi
[[ $V == BUSY\|* ]] || { echo "FAIL working session: $V"; exit 1; }
stop_peer
echo "PASS a session running other SQL is not taken for a waiter ($V)"
q <<< "UPDATE public.databasechangeloglock SET locked = false, lockedby = NULL, lockgranted = NULL" > /dev/null
# pg_restore --list stops after the table of contents. Fed a large dump through docker exec, the bare
# command fails with "connection reset by peer"; the form in the retirement script reads the rest and
# keeps pg_restore's exit status.
DRAIN='pg_restore --list; rc=$?; cat > /dev/null; exit $rc'
grep -qF -- "sh -c '$DRAIN'" "$HERE/lib/legacy-model-retirement.sh"
docker exec "$CID" pg_dump -U postgres -d dts_platform -Fc > "$LOGS/toc.dump"
{ cat "$LOGS/toc.dump"; head -c 300M /dev/zero; } > "$LOGS/large.dump"
if docker exec -i "$CID" pg_restore --list < "$LOGS/large.dump" > /dev/null 2> "$LOGS/toc-bare.log"; then
 echo 'NOTE the bare pg_restore --list did not fail this time'
else grep -q 'connection reset by peer' "$LOGS/toc-bare.log"; fi
docker exec -i "$CID" sh -c "$DRAIN" < "$LOGS/large.dump" > "$LOGS/large.list"
grep -q 'TABLE public databasechangeloglock' "$LOGS/large.list"
rm -f "$LOGS/large.dump"
echo 'PASS pg_restore --list of a large dump keeps its own exit status'
if [[ -n $DUMP ]]; then
 # 可选：把已脱离现场的旧库备份读入此临时容器，验证真实归档 SQL。
 docker exec "$CID" dropdb -U postgres dts_platform
 docker exec "$CID" createdb -U postgres dts_platform
 docker exec -i "$CID" pg_restore -U postgres -d dts_platform --no-owner --no-privileges --exit-on-error \
  < "$DUMP" > "$LOGS/restore.log" 2>&1
 awk '/^cat > .*prepare.sql.*<<.SQL./{inside=1;next} inside && /^SQL$/{exit} inside{print}' \
  "$HERE/lib/legacy-model-retirement.sh" > "$LOGS/prepare.sql"
 [[ -s $LOGS/prepare.sql ]]
 q <<'SQL'
CREATE TABLE public.dts_v3_preserved_payload(value text);
INSERT INTO public.dts_v3_preserved_payload VALUES('physical data must survive');
SQL
 reset_lock
 if q -v do_apply=true -v archive=dts_v223_test_retire -v target_db=dts_platform -v drop_models=true \
    < "$LOGS/prepare.sql" > "$LOGS/held-prepare.log" 2>&1; then echo 'FAIL cleanup accepted a held lock'; exit 1; fi
 grep -q 'LIQUIBASE_LOCK still held' "$LOGS/held-prepare.log"
 assert_locked
 [[ $(release) == RELEASED ]]
 q -v do_apply=true -v archive=dts_v223_test_retire -v target_db=dts_platform -v drop_models=true \
  < "$LOGS/prepare.sql" > "$LOGS/prepare.log" 2>&1
 grep -q 'PREPARED archive=dts_v223_test_retire' "$LOGS/prepare.log"
 [[ $(q <<< 'SELECT count(*) FROM public.modeling_sql_model') == 0 ]]
 [[ $(q <<< 'SELECT count(*)>0 FROM dts_v223_test_retire.modeling_sql_model') == t ]]
 [[ $(q <<< 'SELECT value FROM public.dts_v3_preserved_payload') == 'physical data must survive' ]]
 echo 'PASS old-dump archive: held lock refused; model data archived; physical payload unchanged'
fi
echo 'PASS isolated PostgreSQL SQL tests; no deployment mounts or network used'
