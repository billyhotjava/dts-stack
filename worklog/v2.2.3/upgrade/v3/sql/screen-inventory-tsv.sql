\set ON_ERROR_STOP on
\set QUIET on
\pset format unaligned
\pset tuples_only on
\pset pager off
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '60s';

-- Restricted metadata only. Raw component SQL, credentials and full screen JSON are not exported.
-- The original PostgreSQL backup and application export remain the recovery sources.
-- MD5 compares content equality; it is not the release/archive integrity checksum.
WITH inventory AS (
SELECT jsonb_build_object(
    'schema', 1, 'kind', 'dts-screen-inventory',
    'captured_at', transaction_timestamp(), 'database', current_database(),
    'screens', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
            'id', s.id, 'name', s.name, 'creator_id', s.creator_id, 'archived', s.archived,
            'content_md5', md5(jsonb_build_object(
                'description', s.description, 'width', s.width, 'height', s.height,
                'background_color', s.background_color, 'background_image', s.background_image,
                'theme', to_jsonb(s)->'theme', 'components_json', s.components_json,
                'variables_json', to_jsonb(s)->'variables_json',
                'pages_json', to_jsonb(s)->'pages_json',
                'carousel_json', to_jsonb(s)->'carousel_json',
                'v2_spec_json', to_jsonb(s)->'v2_spec_json')::text)
        ) ORDER BY s.id) FROM public.analytics_screen s
    ), '[]'::jsonb),
    'versions', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
            'id', v.id, 'screen_id', v.screen_id, 'version_no', v.version_no,
            'status', v.status, 'current_published', v.current_published,
            'content_md5', md5(jsonb_build_object(
                'name', v.name, 'description', v.description,
                'width', v.width, 'height', v.height, 'creator_id', v.creator_id,
                'background_color', v.background_color, 'background_image', v.background_image,
                'theme', to_jsonb(v)->'theme', 'components_json', v.components_json,
                'variables_json', to_jsonb(v)->'variables_json',
                'pages_json', to_jsonb(v)->'pages_json',
                'carousel_json', to_jsonb(v)->'carousel_json',
                'v2_spec_json', to_jsonb(v)->'v2_spec_json')::text)
        ) ORDER BY v.id) FROM public.analytics_screen_version v
    ), '[]'::jsonb),
    'access', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
            'id', a.id, 'screen_id', a.screen_id, 'grantee_type', a.grantee_type,
            'grantee_id', a.grantee_id, 'permission', a.permission,
            'level_override', COALESCE(to_jsonb(a)->'level_override', 'false'::jsonb)
        ) ORDER BY a.id) FROM public.analytics_screen_access a
    ), '[]'::jsonb)
) AS data
)
SELECT 'DTS_SCREEN_TSV_V1'
UNION ALL
SELECT 'COUNT' || E'\t' || kind || E'\t' || jsonb_array_length(data->key)::text
FROM inventory CROSS JOIN (VALUES
 ('SCREEN','screens'),('VERSION','versions'),('ACCESS','access')) AS groups(kind,key)
UNION ALL
SELECT kind || E'\t' || (record->>'id') || E'\t' || md5(record::text)
FROM inventory CROSS JOIN (VALUES
 ('SCREEN','screens'),('VERSION','versions'),('ACCESS','access')) AS groups(kind,key)
CROSS JOIN LATERAL jsonb_array_elements(data->key) AS records(record);
ROLLBACK;
