\set ON_ERROR_STOP on
BEGIN;
LOCK TABLE public.databasechangeloglock IN EXCLUSIVE MODE;
DO $quiet$ BEGIN
 IF EXISTS(SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND pid<>pg_backend_pid() AND backend_type='client backend')
 OR EXISTS(SELECT 1 FROM public.databasechangeloglock WHERE locked) THEN RAISE EXCEPTION 'Repair requires no clients and a free Liquibase lock'; END IF;
END $quiet$;
-- liquibase:repair  Run by fix-platform-ingestion.sh apply while platform and ingestion are stopped.
-- Platform 20260815-01 runs CREATE INDEX CONCURRENTLY uk_..._published_history, DROP INDEX CONCURRENTLY
-- uk_model_release_candidate_active_plan and a rename as three statements outside a transaction. Stopped
-- in between, it leaves the new index next to the old one (the rerun fails on "already exists") or only
-- the new one (the rerun halts on the missing old index). Either way put back one index under the old
-- name, as before the changeset, so that it reruns from the start.
DO $$
DECLARE
 recorded boolean := EXISTS (SELECT 1 FROM public.databasechangelog
                              WHERE id = '20260815-01-model-release-candidate-published-history' AND author = 'codex');
 has_new boolean := to_regclass('public.uk_model_release_candidate_active_plan_published_history') IS NOT NULL;
 has_old boolean := to_regclass('public.uk_model_release_candidate_active_plan') IS NOT NULL;
BEGIN
 IF recorded OR NOT has_new THEN RETURN; END IF;
 IF has_old THEN
  DROP INDEX public.uk_model_release_candidate_active_plan_published_history;
  RAISE NOTICE 'REPAIRED 20260815-01: dropped uk_model_release_candidate_active_plan_published_history left by an interrupted run; the changeset reruns';
 ELSE
  ALTER INDEX public.uk_model_release_candidate_active_plan_published_history RENAME TO uk_model_release_candidate_active_plan;
  RAISE NOTICE 'REPAIRED 20260815-01: renamed the leftover uk_model_release_candidate_active_plan_published_history back to uk_model_release_candidate_active_plan; the changeset reruns';
 END IF;
END $$;

COMMIT;
