-- Read-only diagnosis of the v2.2.3 Liquibase retirement halts (dts_platform); used by diagnose.sh.
\pset pager off
BEGIN READ ONLY;
SELECT id, exectype, dateexecuted FROM databasechangelog WHERE id LIKE '20260801-%' ORDER BY orderexecuted;
DO $$
DECLARE r record; n bigint;
BEGIN
 FOR r IN SELECT * FROM (VALUES
  ('ingestion 03 旧 dbt 选择器', 'ingestion_task', $q$SELECT count(*) FROM ingestion_task WHERE nullif(btrim(dbt_model_selector),'') IS NOT NULL OR nullif(btrim(dbt_dag_selector),'') IS NOT NULL$q$),
  ('platform 01 semantic_* 旧语义数据', 'semantic_model', $q$SELECT (SELECT count(*) FROM semantic_subject_domain)+(SELECT count(*) FROM semantic_business_object)+(SELECT count(*) FROM semantic_object_table_mapping)+(SELECT count(*) FROM semantic_dimension)+(SELECT count(*) FROM semantic_metric)+(SELECT count(*) FROM semantic_model)+(SELECT count(*) FROM semantic_generated_artifact)+(SELECT count(*) FROM semantic_model_dimension)+(SELECT count(*) FROM semantic_model_metric)+(SELECT count(*) FROM semantic_model_review_log)+(SELECT count(*) FROM semantic_model_run)$q$),
  ('platform 01 旧建模迁移台账', 'modeling_legacy_object_migration', $q$SELECT (SELECT count(*) FROM modeling_legacy_object_migration_batch)+(SELECT count(*) FROM modeling_legacy_object_migration)+(SELECT count(*) FROM modeling_legacy_api_usage)+(SELECT count(*) FROM modeling_model_registration_step)$q$),
  ('platform 02 standard_binding+business_object', 'modeling_business_object', $q$SELECT (SELECT count(*) FROM modeling_standard_binding)+(SELECT count(*) FROM modeling_business_object)$q$),
  ('platform 02/03 model_spec 非 v2', 'modeling_model_spec', $q$SELECT count(*) FROM modeling_model_spec WHERE contract_version IS DISTINCT FROM 2$q$),
  ('platform 02 model_spec v1 遗留列', 'modeling_model_spec', $q$SELECT count(*) FROM modeling_model_spec WHERE object_id IS NOT NULL OR process_id IS NOT NULL OR dimensions IS NOT NULL OR metrics IS NOT NULL OR dbt_project_key IS NOT NULL OR dbt_unique_id IS NOT NULL OR legacy_ref IS NOT NULL OR legacy_refs IS NOT NULL$q$),
  ('platform 03 维度迁移台账', 'modeling_dimension_definition_legacy_map', $q$SELECT (SELECT count(*) FROM modeling_dimension_definition_legacy_map)+(SELECT count(*) FROM modeling_dimension_definition_migration_batch)$q$),
  ('platform 03 DIMENSION 未绑定维度定义/非 DIMENSION 带维度定义', 'modeling_model_spec', $q$SELECT count(*) FROM modeling_model_spec WHERE contract_version = 2 AND NOT ((model_type = 'DIMENSION' AND dimension_definition_id IS NOT NULL AND dimension_definition_revision IS NOT NULL) OR (model_type <> 'DIMENSION' AND dimension_definition_id IS NULL AND dimension_definition_revision IS NULL))$q$),
  ('platform 05 plan_version+plan_review', 'modeling_plan_version', $q$SELECT (SELECT count(*) FROM modeling_plan_review)+(SELECT count(*) FROM modeling_plan_version)$q$),
  ('platform 07 plan+sql_model', 'modeling_plan', $q$SELECT (SELECT count(*) FROM modeling_plan)+(SELECT count(*) FROM modeling_sql_model)$q$),
  ('platform 07 资产授权/归属引用', 'asset_grant', $q$SELECT (SELECT count(*) FROM asset_grant WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))+(SELECT count(*) FROM asset_ownership WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))$q$),
  ('platform 07 其他资产证据引用', 'catalog_dataset_lineage', $q$SELECT (SELECT count(*) FROM asset_permission_audit WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))+(SELECT count(*) FROM asset_permission_policy_injection WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))+(SELECT count(*) FROM catalog_asset_tag WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))+(SELECT count(*) FROM catalog_classification_event WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))+(SELECT count(*) FROM catalog_classification_migration_item WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))+(SELECT count(*) FROM catalog_classification_snapshot WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))+(SELECT count(*) FROM catalog_dataset_lineage WHERE upper(upstream_asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN') OR upper(downstream_asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))+(SELECT count(*) FROM catalog_external_asset_identity WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))+(SELECT count(*) FROM catalog_external_asset_sync_item WHERE upper(asset_type) IN ('MODELING_SQL_MODEL','MODELING_PLAN'))$q$)
 ) v(label, tbl, q) LOOP
  IF to_regclass('public.' || r.tbl) IS NULL THEN RAISE NOTICE '%: 表不存在（已退役，或此版本尚未创建）', r.label; CONTINUE; END IF;
  BEGIN
   EXECUTE r.q INTO n;
   RAISE NOTICE '%: % 行%', r.label, n, CASE WHEN n > 0 THEN '   <== 会 HALT' ELSE '' END;
  EXCEPTION WHEN undefined_column OR undefined_table THEN
   RAISE NOTICE '%: 列/表不存在（已退役，或此版本尚未创建）', r.label;
  END;
 END LOOP;
END $$;
-- Rows that stop platform 20260801_02/03 (model_spec contract and DIMENSION pinning), at most 30.
DO $$
DECLARE r record; k int := 0;
BEGIN
 IF to_regclass('public.modeling_model_spec') IS NULL THEN RETURN; END IF;
 BEGIN
  FOR r IN EXECUTE $q$SELECT id, name, model_type, status, contract_version, dimension_definition_id, dimension_definition_revision
    FROM modeling_model_spec
   WHERE contract_version IS DISTINCT FROM 2
      OR NOT ((model_type = 'DIMENSION' AND dimension_definition_id IS NOT NULL AND dimension_definition_revision IS NOT NULL)
           OR (model_type <> 'DIMENSION' AND dimension_definition_id IS NULL AND dimension_definition_revision IS NULL))
   ORDER BY model_type, name LIMIT 30$q$ LOOP
   k := k + 1;
   RAISE NOTICE '  model_spec 明细 %: id=% name=% type=% status=% contract=% dimension_definition=%/%', k, r.id, r.name, r.model_type, r.status, r.contract_version, r.dimension_definition_id, r.dimension_definition_revision;
  END LOOP;
 EXCEPTION WHEN undefined_column THEN RAISE NOTICE '  model_spec 明细：缺少维度定义列（platform 尚未迁移到该版本）';
 END;
END $$;
-- 05 and 07 also halt with empty tables: on a missing expected foreign key, or on any other foreign key or
-- view on their tables (07 runs after 05 has dropped plan_version/plan_review with their two keys).
DO $$
DECLARE r record; x text;
BEGIN
 FOR r IN SELECT * FROM (VALUES
  ('platform 05', ARRAY['modeling_plan_review','modeling_plan_version'], 2,
   ARRAY['modeling_plan_review|fk_modeling_plan_review_plan|modeling_plan','modeling_plan_version|fk_modeling_plan_version_plan|modeling_plan']),
  ('platform 07', ARRAY['modeling_plan','modeling_sql_model'], 2,
   ARRAY['modeling_plan|fk_modeling_plan_domain|catalog_domain','modeling_sql_model|fk_modeling_sql_model_spec|modeling_model_spec',
         'modeling_plan_review|fk_modeling_plan_review_plan|modeling_plan','modeling_plan_version|fk_modeling_plan_version_plan|modeling_plan'])
 ) v(label, tbls, expected, known) LOOP
  IF EXISTS (SELECT 1 FROM unnest(r.tbls) t WHERE to_regclass('public.' || t) IS NULL) THEN CONTINUE; END IF;
  FOR x IN SELECT k FROM unnest(r.known[1:r.expected]) k
    WHERE NOT EXISTS (SELECT 1 FROM pg_constraint c WHERE c.contype = 'f' AND c.conname = split_part(k, '|', 2)
      AND c.conrelid = to_regclass('public.' || split_part(k, '|', 1)) AND c.confrelid = to_regclass('public.' || split_part(k, '|', 3))) LOOP
   RAISE NOTICE '% 缺少预期外键 %   <== 会 HALT', r.label, x;
  END LOOP;
  FOR x IN SELECT format('%s.%s -> %s', c.conrelid::regclass, c.conname, c.confrelid::regclass) FROM pg_constraint c
    WHERE c.contype = 'f'
      AND (c.conrelid IN (SELECT to_regclass('public.' || t) FROM unnest(r.tbls) t) OR c.confrelid IN (SELECT to_regclass('public.' || t) FROM unnest(r.tbls) t))
      AND NOT EXISTS (SELECT 1 FROM unnest(r.known) k WHERE c.conname = split_part(k, '|', 2)
        AND c.conrelid = to_regclass('public.' || split_part(k, '|', 1)) AND c.confrelid = to_regclass('public.' || split_part(k, '|', 3))) LOOP
   RAISE NOTICE '% 未知外键 %   <== 会 HALT（表清空也一样，需删除该外键）', r.label, x;
  END LOOP;
  FOR x IN SELECT DISTINCT w.ev_class::regclass::text FROM pg_depend d JOIN pg_rewrite w ON w.oid = d.objid JOIN pg_class v ON v.oid = w.ev_class
    WHERE d.refobjid IN (SELECT to_regclass('public.' || t) FROM unnest(r.tbls) t) AND v.relkind IN ('v', 'm') LOOP
   RAISE NOTICE '% 依赖视图 %   <== 会 HALT（表清空也一样，需删除该视图）', r.label, x;
  END LOOP;
 END LOOP;
END $$;
-- Where the shared migration history stopped (the lock holder is resolved by diagnose.sh section 5).
DO $$
DECLARE r record;
BEGIN
 IF to_regclass('public.databasechangelog') IS NOT NULL THEN
  FOR r IN EXECUTE 'SELECT orderexecuted, id, exectype, dateexecuted FROM public.databasechangelog ORDER BY orderexecuted DESC LIMIT 6' LOOP
   RAISE NOTICE '最近执行的 changeset: #% % % %', r.orderexecuted, r.id, r.exectype, r.dateexecuted;
  END LOOP;
 END IF;
END $$;
-- Platform 20260815-01 builds a new index, drops the old one and renames, outside a transaction; an
-- interrupted run leaves an index state that fails every rerun (sql/liquibase-repair.sql puts it back).
DO $$
BEGIN
 IF to_regclass('public.databasechangelog') IS NULL OR to_regclass('public.uk_model_release_candidate_active_plan_published_history') IS NULL
    OR EXISTS (SELECT 1 FROM public.databasechangelog WHERE id = '20260815-01-model-release-candidate-published-history') THEN RETURN; END IF;
 RAISE NOTICE 'platform 20260815_01 中途被中断，留下了 uk_model_release_candidate_active_plan_published_history%   <== 再启动会失败；fix-platform-ingestion apply 第 4 步会恢复',
  CASE WHEN to_regclass('public.uk_model_release_candidate_active_plan') IS NULL THEN '，旧索引已删' ELSE '（新旧索引并存）' END;
END $$;
-- Other sessions: a count per database, then those on dts_platform (step 4 needs none) or with a
-- transaction open for over a minute, with what each waits on and which sessions block it.
SELECT datname, count(*) AS sessions
  FROM pg_stat_activity WHERE backend_type = 'client backend' AND pid <> pg_backend_pid() GROUP BY datname ORDER BY datname;
SELECT datname, pid, client_addr, state, wait_event_type || ':' || wait_event AS waits, pg_blocking_pids(pid) AS blocked_by,
       date_trunc('second', now() - xact_start) AS xact_age, left(regexp_replace(query, '\s+', ' ', 'g'), 60) AS query
  FROM pg_stat_activity
 WHERE backend_type = 'client backend' AND pid <> pg_backend_pid()
   AND (datname = 'dts_platform' OR xact_start < now() - interval '1 minute')
 ORDER BY xact_start NULLS LAST, pid LIMIT 20;
ROLLBACK;
