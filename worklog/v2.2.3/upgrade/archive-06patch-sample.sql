\set ON_ERROR_STOP on
\pset pager off
\if :{?copy_confirmed}
\else
\echo STOP: pass -v copy_confirmed=true only for a verified independent copy
DO $copy_guard$ BEGIN RAISE EXCEPTION 'Independent copy not confirmed'; END $copy_guard$;
\endif
\if :copy_confirmed
\else
\echo STOP: independent copy not confirmed
DO $copy_guard$ BEGIN RAISE EXCEPTION 'Independent copy not confirmed'; END $copy_guard$;
\endif
\if :{?apply}
\else
\set apply false
\endif
-- Case-specific to the audited 06patch sample, NOT a generic data-cleanup script.
-- Full cluster cold backup is the rollback source after product migrations drop tables.
BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';
DO $guard$
BEGIN
 IF current_database() <> 'dts_platform' THEN
   RAISE EXCEPTION 'Wrong database: expected dts_platform';
 END IF;
 IF to_regnamespace('dts_upgrade_archive_20261020') IS NOT NULL THEN
   RAISE EXCEPTION 'Archive schema already exists; do not repeat';
 END IF;
END $guard$;
LOCK TABLE public.modeling_plan, public.modeling_sql_model,
 public.modeling_plan_version, public.modeling_plan_review,
 public.asset_grant, public.asset_ownership IN ACCESS EXCLUSIVE MODE;
DO $counts$
BEGIN
 IF (SELECT count(*) FROM public.modeling_plan) <> 1
 OR (SELECT count(*) FROM public.modeling_sql_model) <> 14
 OR (SELECT count(*) FROM public.modeling_plan_version) <> 1
 OR (SELECT count(*) FROM public.modeling_plan_review) <> 0
 OR EXISTS(SELECT 1 FROM public.modeling_sql_model WHERE model_spec_id IS NOT NULL)
 OR (SELECT count(*) FROM public.asset_grant
     WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN')) <> 98
 OR (SELECT count(*) FROM public.asset_ownership
     WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN')) <> 98 THEN
   RAISE EXCEPTION 'Dataset differs from audited sample; prepare a new reviewed plan';
 END IF;
END $counts$;
DO $dependencies$
BEGIN
 IF EXISTS (
   SELECT 1 FROM pg_constraint
   WHERE contype='f'
    AND confrelid IN ('public.modeling_plan'::regclass,'public.modeling_sql_model'::regclass,
      'public.modeling_plan_version'::regclass,'public.modeling_plan_review'::regclass,
      'public.asset_grant'::regclass,'public.asset_ownership'::regclass)
    AND conrelid NOT IN ('public.modeling_plan'::regclass,'public.modeling_sql_model'::regclass,
      'public.modeling_plan_version'::regclass,'public.modeling_plan_review'::regclass,
      'public.asset_grant'::regclass,'public.asset_ownership'::regclass)
 ) THEN
   RAISE EXCEPTION 'Unexpected incoming FK: review before any archive/removal';
 END IF;
 IF EXISTS (
   SELECT 1 FROM pg_trigger WHERE NOT tgisinternal AND (tgtype::integer & 8) <> 0
    AND NOT (tgname='trg_modeling_sql_model_spec_delete_guard'
      AND md5(pg_get_functiondef(tgfoid))='2ee4aa8615cac3359cdfa70c07ce8eef')
    AND tgrelid IN
    ('public.modeling_plan'::regclass,'public.modeling_sql_model'::regclass,
     'public.modeling_plan_version'::regclass,'public.modeling_plan_review'::regclass,
     'public.asset_grant'::regclass,'public.asset_ownership'::regclass)
 ) THEN
   RAISE EXCEPTION 'Custom triggers require review';
 END IF;
END $dependencies$;
CREATE SCHEMA dts_upgrade_archive_20261020;
REVOKE ALL ON SCHEMA dts_upgrade_archive_20261020 FROM PUBLIC;
CREATE TABLE dts_upgrade_archive_20261020.modeling_plan AS TABLE public.modeling_plan;
CREATE TABLE dts_upgrade_archive_20261020.modeling_sql_model AS TABLE public.modeling_sql_model;
CREATE TABLE dts_upgrade_archive_20261020.modeling_plan_version AS TABLE public.modeling_plan_version;
CREATE TABLE dts_upgrade_archive_20261020.modeling_plan_review AS TABLE public.modeling_plan_review;
CREATE TABLE dts_upgrade_archive_20261020.asset_grant AS SELECT * FROM public.asset_grant
 WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN');
CREATE TABLE dts_upgrade_archive_20261020.asset_ownership AS SELECT * FROM public.asset_ownership
 WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN');
REVOKE ALL ON ALL TABLES IN SCHEMA dts_upgrade_archive_20261020 FROM PUBLIC;
DO $verify$
DECLARE
 item text;
 predicate text;
 mismatch bigint;
BEGIN
 FOREACH item IN ARRAY ARRAY['modeling_plan','modeling_sql_model',
   'modeling_plan_version','modeling_plan_review','asset_grant','asset_ownership'] LOOP
   predicate := CASE WHEN item IN ('asset_grant','asset_ownership')
      THEN ' WHERE upper(asset_type) IN (''MODELING_SQL_MODEL'',''MODELING_PLAN'')'
      ELSE '' END;
   EXECUTE format(
    'SELECT count(*) FROM (
       (SELECT to_jsonb(s) FROM public.%1$I s %2$s
        EXCEPT ALL SELECT to_jsonb(a) FROM dts_upgrade_archive_20261020.%1$I a)
       UNION ALL
       (SELECT to_jsonb(a) FROM dts_upgrade_archive_20261020.%1$I a
        EXCEPT ALL SELECT to_jsonb(s) FROM public.%1$I s %2$s)
     ) differences',item,predicate) INTO mismatch;
   IF mismatch <> 0 THEN RAISE EXCEPTION 'Archive mismatch: %',item; END IF;
 END LOOP;
END $verify$;
-- Only obsolete modeling records and their exact old asset identities are removed
-- from live tables; other assets, users, data sources and analytics databases remain.
DELETE FROM public.asset_grant WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN');
DELETE FROM public.asset_ownership WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN');
DELETE FROM public.modeling_plan_review;
DELETE FROM public.modeling_plan_version;
DELETE FROM public.modeling_sql_model;
DELETE FROM public.modeling_plan;
SELECT 'archived_plan' AS object, count(*) FROM dts_upgrade_archive_20261020.modeling_plan
UNION ALL SELECT 'archived_sql_model',count(*) FROM dts_upgrade_archive_20261020.modeling_sql_model
UNION ALL SELECT 'archived_version',count(*) FROM dts_upgrade_archive_20261020.modeling_plan_version
UNION ALL SELECT 'archived_grant',count(*) FROM dts_upgrade_archive_20261020.asset_grant
UNION ALL SELECT 'archived_ownership',count(*) FROM dts_upgrade_archive_20261020.asset_ownership;
\if :apply
COMMIT;
\echo ARCHIVE_APPLIED_ONLY_ON_REHEARSAL_COPY
\else
ROLLBACK;
\echo DRY_RUN_ROLLED_BACK
\endif
