-- Field simulation only (not part of the upgrade tools package): run once against the COPIED
-- 06patch dts_platform on the v2.2.3 node, with only dts-pg running and before any v2.2.3 app starts:
--   docker exec -i <dts-pg container> sh -c 'exec psql -X -U "$POSTGRES_USER" -d dts_platform' < fieldsim-selectors.sql
-- Expected: 3 rows inserted, blocking_rows = 2; dts-ingestion then stops at 20260801_03 as on site.
\set ON_ERROR_STOP on
\pset pager off
BEGIN;
-- Simulation fixture for the copied 06patch database: give it ingestion tasks that still carry
-- the retired direct-dbt selectors, as on site (the 25.38 sample has no ingestion tasks).
DO $guard$
BEGIN
 IF current_database() <> 'dts_platform' THEN RAISE EXCEPTION 'run against dts_platform'; END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'public'
                 AND table_name = 'ingestion_task' AND column_name = 'dbt_dag_selector') THEN
  RAISE EXCEPTION 'selector columns missing: not a pre-retirement 06patch copy';
 END IF;
 IF EXISTS (SELECT 1 FROM public.databasechangelog WHERE id = '20260801-03-retire-ingestion-task-direct-dbt') THEN
  RAISE EXCEPTION 'retirement changeset already executed on this database';
 END IF;
 IF EXISTS (SELECT 1 FROM public.ingestion_task WHERE name LIKE 'fieldsim-%') THEN
  RAISE EXCEPTION 'fixture already present';
 END IF;
END
$guard$;
INSERT INTO public.ingestion_task
 (name, description, source_type, sync_mode, status, airflow_enabled, created_by, dbt_model_selector, dbt_dag_selector)
VALUES
 ('fieldsim-dag-selector',   '现场模拟：仅 DAG 族选择器',     'postgresqlreader', 'full_refresh', 'draft', false, 'fieldsim', NULL,            'tab:fieldsite'),
 ('fieldsim-model-selector', '现场模拟：模型与 DAG 族选择器', 'postgresqlreader', 'full_refresh', 'draft', false, 'fieldsim', 'tag:fieldsite', 'tab:fieldsite'),
 ('fieldsim-blank-selector', '现场模拟：空白选择器按空处理',   'postgresqlreader', 'full_refresh', 'draft', false, 'fieldsim', '',              '   ');
SELECT id, name, coalesce(dbt_model_selector, '<null>') AS model_sel, '[' || coalesce(dbt_dag_selector, '<null>') || ']' AS dag_sel
  FROM public.ingestion_task WHERE name LIKE 'fieldsim-%' ORDER BY id;
-- Same predicate as the first 20260801_03 precondition; 2 reproduces the site HALT.
SELECT count(*) AS blocking_rows FROM public.ingestion_task
 WHERE nullif(btrim(dbt_model_selector), '') IS NOT NULL OR nullif(btrim(dbt_dag_selector), '') IS NOT NULL;
COMMIT;
