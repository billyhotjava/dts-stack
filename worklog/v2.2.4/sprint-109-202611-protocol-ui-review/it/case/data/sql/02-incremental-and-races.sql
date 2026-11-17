-- MANUAL two-connection recipe: do not execute this whole file with psql -f.
\echo 'Copy the labelled sections into separate sessions following data/README.md. Whole-file execution disabled.'
\quit

-- Session A: insert lower key with same watermark, keep this transaction OPEN.
BEGIN;
INSERT INTO s109_case.source_orders VALUES
    (3,'C','ORG_A','2026-10',5,'2026-10-01T01:00:00Z',false);
-- Do not COMMIT yet.

-- Session B: larger key commits FIRST. Now run one real incremental ingestion via DTS.
BEGIN;
INSERT INTO s109_case.source_orders VALUES
    (4,'D','ORG_A','2026-10',7,'2026-10-01T01:00:00Z',false);
COMMIT;

-- Session A, only AFTER the first incremental execution finished:
COMMIT;
-- Run the next incremental ingestion. Expected ids 1,2,3,4; sum 42.00.
-- Run again without source changes: same set and amount.

-- Separate frozen-upper-bound experiment, after the execution has frozen its bound:
INSERT INTO s109_case.source_orders VALUES
    (5,'E','ORG_A','2026-10',5,'2026-10-01T02:00:00Z',false);
-- After the next applicable range has committed: ids 1..5; sum 47.00.
-- Do not use time sleeps as proof of the freeze point; record actual plan/SQL bound evidence.
