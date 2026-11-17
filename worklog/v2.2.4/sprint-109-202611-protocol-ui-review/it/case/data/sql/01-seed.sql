-- Synthetic SOURCE data only. Run in a disposable PostgreSQL database, never the DTS metadata DB.
-- No IF NOT EXISTS: an existing schema must be investigated, not overwritten.
\set ON_ERROR_STOP on
BEGIN;
CREATE SCHEMA s109_case;
COMMENT ON SCHEMA s109_case IS 'Sprint 109 synthetic input fixtures v1; no production metadata';
CREATE TABLE s109_case.fixture_owner (fixture_version text PRIMARY KEY);
INSERT INTO s109_case.fixture_owner VALUES ('s109-f2-f3-cases-v1');

CREATE TABLE s109_case.source_orders (
    id bigint PRIMARY KEY, item_code text NOT NULL, org_code text NOT NULL,
    period text NOT NULL, amount numeric(18,2) NOT NULL,
    updated_at timestamptz NOT NULL, is_deleted boolean NOT NULL DEFAULT false
);
INSERT INTO s109_case.source_orders VALUES
    (1,'A','ORG_A','2026-10',10,'2026-10-01T00:00:00Z',false),
    (2,'B','ORG_A','2026-10',20,'2026-10-01T00:00:00Z',false);

CREATE TABLE s109_case.boundary_orders (
    id bigint PRIMARY KEY, amount numeric(18,2) NOT NULL, updated_at timestamptz NOT NULL
);
INSERT INTO s109_case.boundary_orders VALUES
    (101,1,'2026-10-31T15:59:59.999999Z'),
    (102,2,'2026-10-31T16:00:00Z');

-- A genuine legacy target shape for isolated component integration, not a forged DTS deployment.
CREATE TABLE s109_case.legacy_api_target (
    item_code text, amount numeric(18,2), _dts_batch_id text
);
INSERT INTO s109_case.legacy_api_target VALUES ('LEGACY',30,'fixture-old-batch');

CREATE TABLE s109_case.dim_code (category_code text PRIMARY KEY, category_name text NOT NULL);
INSERT INTO s109_case.dim_code VALUES ('A','标准类别甲'),('B','标准类别乙');
CREATE TABLE s109_case.dim_code_duplicate (category_code text, category_name text);
INSERT INTO s109_case.dim_code_duplicate VALUES ('A','标准类别甲'),('A','冲突类别甲'),('B','标准类别乙');
COMMIT;
