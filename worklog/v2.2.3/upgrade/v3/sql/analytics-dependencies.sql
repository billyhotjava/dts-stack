\set ON_ERROR_STOP on
\set QUIET on
\pset format unaligned
\pset tuples_only on
\pset pager off
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL lock_timeout='3s';
SET LOCAL statement_timeout='60s';
DO $guard$ BEGIN IF current_database()<>'dts_analytics' THEN RAISE EXCEPTION 'Expected dts_analytics'; END IF; END $guard$;
-- Preserve every verified 06patch field. Exclude only columns absent on 06patch.
-- No SQL bodies, connection details, password hashes or public tokens leave PG.
WITH inventory AS (
 SELECT 'DATABASE' kind,id::text id,to_jsonb(t)-ARRAY['tenant_id','platform_data_source_id'] data FROM public.analytics_database t
 UNION ALL SELECT 'CARD',id::text,to_jsonb(t)-ARRAY['query_dataset_id','query_dataset_version','semantic_contract_version','lifecycle_status','published_revision_id','version_no','idempotency_key'] FROM public.analytics_card t
 UNION ALL SELECT 'DASHBOARD',id::text,to_jsonb(t)-ARRAY['lifecycle_status','published_revision_id','registration_status','version_no'] FROM public.analytics_dashboard t
 UNION ALL SELECT 'DASHBOARD_CARD',id::text,to_jsonb(t) FROM public.analytics_dashboard_card t
 UNION ALL SELECT 'PUBLIC_LINK',id::text,to_jsonb(t) FROM public.analytics_public_link t
 UNION ALL SELECT 'ANALYTICS_USER',id::text,to_jsonb(t) FROM public.analytics_user t
 UNION ALL SELECT 'COLLECTION',id::text,to_jsonb(t) FROM public.analytics_collection t
 UNION ALL SELECT 'VIRTUAL_DATASET',id::text,to_jsonb(t) FROM public.analytics_virtual_dataset t
 UNION ALL SELECT 'PERMISSIONS_GRAPH',id::text,to_jsonb(t) FROM public.analytics_permissions_graph t
), kinds(kind) AS (VALUES ('DATABASE'),('CARD'),('DASHBOARD'),('DASHBOARD_CARD'),('PUBLIC_LINK'),('ANALYTICS_USER'),('COLLECTION'),('VIRTUAL_DATASET'),('PERMISSIONS_GRAPH')),
lines AS (
 SELECT 'COUNT'||E'\t'||k.kind||E'\t'||count(i.id)::text line FROM kinds k LEFT JOIN inventory i ON i.kind=k.kind GROUP BY k.kind
 UNION ALL SELECT 'ROW'||E'\t'||kind||E'\t'||id||E'\t'||md5(data::text) FROM inventory
)
SELECT line FROM lines ORDER BY line;
ROLLBACK;
