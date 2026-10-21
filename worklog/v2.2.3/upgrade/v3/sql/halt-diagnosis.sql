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
-- The Liquibase lock that platform and ingestion share, and where their migrations stopped.
DO $$
DECLARE r record;
BEGIN
 IF to_regclass('public.databasechangeloglock') IS NOT NULL THEN
  FOR r IN EXECUTE 'SELECT locked, lockedby, lockgranted FROM public.databasechangeloglock' LOOP
   RAISE NOTICE 'Liquibase 锁: locked=% lockedby=% since=% %', r.locked, r.lockedby, r.lockgranted,
    CASE WHEN r.locked THEN '   <== 锁未释放：platform/ingestion 启动会一直等待后失败' ELSE '' END;
  END LOOP;
 END IF;
 IF to_regclass('public.databasechangelog') IS NOT NULL THEN
  FOR r IN EXECUTE 'SELECT orderexecuted, id, exectype, dateexecuted FROM public.databasechangelog ORDER BY orderexecuted DESC LIMIT 6' LOOP
   RAISE NOTICE '最近执行的 changeset: #% % % %', r.orderexecuted, r.id, r.exectype, r.dateexecuted;
  END LOOP;
 END IF;
END $$;
-- Other sessions: a count per database, then those on dts_platform (step 4 needs none) or with a
-- transaction open for over a minute.
SELECT datname, count(*) AS sessions
  FROM pg_stat_activity WHERE backend_type = 'client backend' AND pid <> pg_backend_pid() GROUP BY datname ORDER BY datname;
SELECT datname, pid, usename, application_name, client_addr, state, now() - xact_start AS xact_age, left(query, 60) AS query
  FROM pg_stat_activity
 WHERE backend_type = 'client backend' AND pid <> pg_backend_pid()
   AND (datname = 'dts_platform' OR xact_start < now() - interval '1 minute')
 ORDER BY xact_start NULLS LAST, pid LIMIT 20;
ROLLBACK;
