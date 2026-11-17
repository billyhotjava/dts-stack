-- READ ONLY controls. Target tables and real batch/task IDs must be resolved from this run.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SELECT array_agg(id ORDER BY id) AS ids, count(*) AS rows, sum(amount) AS amount
FROM s109_case.source_orders;
SELECT id, amount, updated_at, updated_at AT TIME ZONE 'Asia/Shanghai' AS shanghai_time
FROM s109_case.boundary_orders ORDER BY id;
SELECT array_agg(id ORDER BY id) AS ids, count(*) AS rows, sum(amount) AS amount
FROM s109_case.boundary_orders
WHERE updated_at >= TIMESTAMPTZ '2026-10-01 00:00:00+08'
  AND updated_at < TIMESTAMPTZ '2026-11-01 00:00:00+08';
-- Expected boundary control: {101}, 1 row, 1.00.
COMMIT;
