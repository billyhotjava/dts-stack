\set ON_ERROR_STOP on
\pset pager off
BEGIN TRANSACTION READ ONLY;
SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '60s';

SELECT current_database() AS database_name, current_user AS checked_by,
       current_setting('server_version') AS pg_version;

-- Run separately in the actual platform/analytics/ingestion databases.
-- Counts are metadata preflight only, not a migration or full data acceptance.
DO $preflight$
DECLARE
    item text;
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
        'modeling_plan', 'modeling_sql_model', 'modeling_standard_binding',
        'modeling_business_object'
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

    relation := to_regclass('public.modeling_model_spec');
    IF relation IS NOT NULL THEN
        SELECT EXISTS(SELECT 1 FROM pg_attribute
                       WHERE attrelid = relation AND attname = 'contract_version'
                         AND attnum > 0 AND NOT attisdropped) INTO has_column;
        IF has_column THEN
            EXECUTE format('SELECT count(*) FROM %s WHERE contract_version IS DISTINCT FROM 2',
                           relation) INTO amount;
        ELSE
            EXECUTE format('SELECT count(*) FROM %s', relation) INTO amount;
        END IF;
        RAISE NOTICE 'MODEL_SPEC_REQUIRING_REVIEW count=% contract_column_exists=%',
                     amount, has_column;
        IF amount > 0 THEN
            failures := array_append(failures, 'modeling_model_spec: legacy rows require review');
        END IF;
    END IF;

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
