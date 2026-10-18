\set ON_ERROR_STOP on
\pset pager off
BEGIN TRANSACTION READ ONLY;
SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '60s';

SELECT current_database() AS database_name, current_user AS checked_by,
       current_setting('server_version') AS pg_version;

-- Run separately in the actual platform/analytics/ingestion databases.
-- This checks known data blockers, not every Liquibase schema/dependency precondition.
DO $preflight$
DECLARE
    item text;
    column_name text;
    relation regclass;
    amount bigint;
    has_column boolean;
    predicates text[];
    failures text[] := ARRAY[]::text[];
BEGIN
    FOREACH item IN ARRAY ARRAY[
        'semantic_subject_domain', 'semantic_business_object',
        'semantic_object_table_mapping', 'semantic_dimension', 'semantic_metric',
        'semantic_model', 'semantic_generated_artifact', 'semantic_model_dimension',
        'semantic_model_metric', 'semantic_model_review_log', 'semantic_model_run',
        'modeling_legacy_object_migration_batch', 'modeling_legacy_object_migration',
        'modeling_legacy_api_usage', 'modeling_model_registration_step',
        'modeling_plan', 'modeling_sql_model', 'modeling_plan_review', 'modeling_plan_version',
        'modeling_standard_binding', 'modeling_business_object',
        'modeling_dimension_definition_legacy_map', 'modeling_dimension_definition_migration_batch'
    ] LOOP
        relation := to_regclass(format('public.%I', item));
        IF relation IS NULL THEN
            RAISE NOTICE 'NOT_PRESENT table=%', item;
        ELSE
            EXECUTE format('SELECT count(*) FROM %s', relation) INTO amount;
            RAISE NOTICE 'LEGACY_ROWS table=% count=%', item, amount;
            IF amount > 0 THEN
                failures := array_append(failures, item || ': requires reviewed migration/archive');
            END IF;
        END IF;
    END LOOP;

    FOREACH item IN ARRAY ARRAY['modeling_model_spec', 'modeling_model_spec_revision'] LOOP
        relation := to_regclass(format('public.%I', item));
        IF relation IS NULL THEN
            CONTINUE;
        END IF;
        predicates := ARRAY[]::text[];
        SELECT EXISTS(SELECT 1 FROM pg_attribute
                       WHERE attrelid = relation AND attname = 'contract_version'
                         AND attnum > 0 AND NOT attisdropped) INTO has_column;
        IF has_column THEN
            predicates := array_append(predicates, 'contract_version IS DISTINCT FROM 2');
        ELSE
            predicates := array_append(predicates, 'TRUE');
        END IF;
        FOREACH column_name IN ARRAY CASE WHEN item = 'modeling_model_spec'
            THEN ARRAY['object_id', 'process_id', 'dimensions', 'metrics',
                       'dbt_project_key', 'dbt_unique_id', 'legacy_ref', 'legacy_refs']
            ELSE ARRAY['spec_json'] END LOOP
            SELECT EXISTS(SELECT 1 FROM pg_attribute
                           WHERE attrelid = relation AND attname = column_name
                             AND attnum > 0 AND NOT attisdropped) INTO has_column;
            IF has_column THEN
                predicates := array_append(predicates, format('%I IS NOT NULL', column_name));
            END IF;
        END LOOP;
        EXECUTE format('SELECT count(*) FROM %s WHERE %s', relation,
                       array_to_string(predicates, ' OR ')) INTO amount;
        RAISE NOTICE 'MODEL_SPEC_REQUIRING_REVIEW table=% count=%', item, amount;
        IF amount > 0 THEN
            failures := array_append(failures, item || ': legacy version/columns require review');
        END IF;
    END LOOP;

    FOREACH item IN ARRAY ARRAY[
        'asset_grant|asset_type', 'asset_ownership|asset_type',
        'asset_permission_audit|asset_type', 'asset_permission_policy_injection|asset_type',
        'catalog_asset_tag|asset_type', 'catalog_classification_event|asset_type',
        'catalog_classification_migration_item|asset_type', 'catalog_classification_snapshot|asset_type',
        'catalog_dataset_lineage|upstream_asset_type', 'catalog_dataset_lineage|downstream_asset_type',
        'catalog_external_asset_identity|asset_type', 'catalog_external_asset_sync_item|asset_type'
    ] LOOP
        relation := to_regclass(format('public.%I', split_part(item, '|', 1)));
        IF relation IS NULL THEN CONTINUE; END IF;
        column_name := split_part(item, '|', 2);
        SELECT EXISTS(SELECT 1 FROM pg_attribute
                       WHERE attrelid = relation AND attname = column_name
                         AND attnum > 0 AND NOT attisdropped) INTO has_column;
        IF NOT has_column THEN
            failures := array_append(failures, item || ': unexpected schema requires review');
            CONTINUE;
        END IF;
        EXECUTE format(
            'SELECT count(*) FROM %s WHERE upper(%I) IN (''MODELING_SQL_MODEL'', ''MODELING_PLAN'')',
            relation, column_name) INTO amount;
        RAISE NOTICE 'LEGACY_CATALOG_REFERENCES column=% count=%', item, amount;
        IF amount > 0 THEN
            failures := array_append(failures, item || ': legacy asset references require migration');
        END IF;
    END LOOP;

    relation := to_regclass('public.ingestion_task');
    IF relation IS NOT NULL THEN
        predicates := ARRAY[]::text[];
        FOREACH item IN ARRAY ARRAY['dbt_model_selector', 'dbt_dag_selector'] LOOP
            SELECT EXISTS(SELECT 1 FROM pg_attribute
                           WHERE attrelid = relation AND attname = item
                             AND attnum > 0 AND NOT attisdropped) INTO has_column;
            IF has_column THEN
                predicates := array_append(predicates,
                    format('nullif(btrim(%I), '''') IS NOT NULL', item));
            END IF;
        END LOOP;
        IF cardinality(predicates) > 0 THEN
            EXECUTE format('SELECT count(*) FROM %s WHERE %s', relation,
                           array_to_string(predicates, ' OR ')) INTO amount;
            RAISE NOTICE 'INGESTION_DIRECT_DBT_REQUIRING_REVIEW count=%', amount;
            IF amount > 0 THEN
                failures := array_append(failures, 'ingestion_task: direct dbt selectors require migration');
            END IF;
            SELECT
                (SELECT count(*) FROM pg_constraint c WHERE c.conrelid = relation AND EXISTS(
                    SELECT 1 FROM unnest(c.conkey) k(attnum) JOIN pg_attribute a
                        ON a.attrelid = relation AND a.attnum = k.attnum
                    WHERE a.attname IN ('dbt_model_selector', 'dbt_dag_selector'))) +
                (SELECT count(*) FROM pg_index i WHERE i.indrelid = relation AND EXISTS(
                    SELECT 1 FROM unnest(i.indkey::smallint[]) k(attnum) JOIN pg_attribute a
                        ON a.attrelid = relation AND a.attnum = k.attnum
                    WHERE a.attname IN ('dbt_model_selector', 'dbt_dag_selector'))) +
                (SELECT count(DISTINCT v.oid) FROM pg_depend d
                    JOIN pg_rewrite r ON r.oid = d.objid
                    JOIN pg_class v ON v.oid = r.ev_class
                    JOIN pg_attribute a ON a.attrelid = d.refobjid AND a.attnum = d.refobjsubid
                    WHERE d.refobjid = relation AND v.relkind IN ('v', 'm')
                      AND a.attname IN ('dbt_model_selector', 'dbt_dag_selector'))
                INTO amount;
            RAISE NOTICE 'INGESTION_DIRECT_DBT_SCHEMA_DEPENDENCIES count=%', amount;
            IF amount > 0 THEN
                failures := array_append(failures, 'ingestion_task: selector index/constraint/view requires review');
            END IF;
        END IF;
    END IF;

    relation := to_regclass('public.analytics_screen');
    IF relation IS NOT NULL THEN
        EXECUTE format('SELECT count(*) FROM %s', relation) INTO amount;
        RAISE NOTICE 'SCREEN_TOTAL count=%', amount;
        SELECT EXISTS(SELECT 1 FROM pg_attribute
                       WHERE attrelid = relation AND attname = 'classification'
                         AND attnum > 0 AND NOT attisdropped) INTO has_column;
        IF has_column THEN
            EXECUTE format(
                'SELECT count(*) FROM %s WHERE classification IS NULL OR btrim(classification) = ''''',
                relation) INTO amount;
            RAISE NOTICE 'SCREEN_CLASSIFICATION_REQUIRING_REVIEW count=%', amount;
            IF amount > 0 THEN
                failures := array_append(failures, 'analytics_screen: missing classification requires review');
            END IF;
        END IF;
    END IF;

    IF cardinality(failures) > 0 THEN
        RAISE EXCEPTION 'UPGRADE_PREFLIGHT_REVIEW_REQUIRED: %', array_to_string(failures, '; ');
    END IF;
    RAISE NOTICE 'READONLY_PREFLIGHT_COMPLETE: not a full migration/browser PASS';
END
$preflight$;
ROLLBACK;
