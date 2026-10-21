-- liquibase:release  Only called after a complete probe and zero connected clients.
-- 不无条件清锁：先串行化锁表写入，再核对客户端和本次观察到的锁版本。
\set ON_ERROR_STOP on
BEGIN;
LOCK TABLE public.databasechangeloglock IN EXCLUSIVE MODE;
DO $guard$
BEGIN
 IF EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname=current_database()
            AND pid<>pg_backend_pid() AND backend_type='client backend') THEN
  RAISE EXCEPTION 'CLIENT_RECONNECTED: database clients appeared after the probe; lock was not released';
 END IF;
END
$guard$;
WITH released AS (
 UPDATE public.databasechangeloglock SET locked=false,lockgranted=NULL,lockedby=NULL
 WHERE id=:'expected_id'::integer AND locked
   AND coalesce(lockedby,'')=:'expected_holder'
   AND coalesce(lockgranted::text,'')=:'expected_granted'
 RETURNING id
)
SELECT count(*)=1 AS released FROM released \gset
\if :released
COMMIT;
\echo RELEASED
\else
ROLLBACK;
-- PG 17 的 psql 不支持 \quit <退出码>；用 ON_ERROR_STOP + 数据库异常可靠返回非零。
DO $changed$ BEGIN
 RAISE EXCEPTION 'LOCK_CHANGED: lock generation changed; nothing was released';
END $changed$;
\endif
