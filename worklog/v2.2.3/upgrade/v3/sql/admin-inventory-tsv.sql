\set ON_ERROR_STOP on
\set QUIET on
\pset format unaligned
\pset tuples_only on
\pset pager off
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout='60s';
DO $guard$ BEGIN
 IF current_database() <> 'dts_admin' THEN RAISE EXCEPTION 'Expected dts_admin'; END IF;
END $guard$;
-- Compare every original 06patch field, including IDs, contact details, role data,
-- enabled state and original audit fields. Only v2.2.3-added columns are excluded.
WITH inventory AS (
 SELECT 'USER' kind,id,to_jsonb(t)-ARRAY['sync_error','sync_state','access_state','source_system','source_version'] data FROM public.admin_keycloak_user t
 UNION ALL SELECT 'PERSON',id,to_jsonb(t) FROM public.person_profile t
 UNION ALL SELECT 'ROLE_MEMBER',id,to_jsonb(t)-'keycloak_id' FROM public.admin_role_member t
 UNION ALL SELECT 'ROLE_ASSIGNMENT',id,to_jsonb(t)-'keycloak_id' FROM public.admin_role_assignment t
 UNION ALL SELECT 'CUSTOM_ROLE',id,to_jsonb(t) FROM public.admin_custom_role t
 UNION ALL SELECT 'ORGANIZATION',id,to_jsonb(t) FROM public.organization_node t
), kinds(kind) AS (VALUES('USER'),('PERSON'),('ROLE_MEMBER'),('ROLE_ASSIGNMENT'),('CUSTOM_ROLE'),('ORGANIZATION')),
lines AS (
 SELECT 'COUNT' || E'\t' || k.kind || E'\t' || count(i.id)::text line
 FROM kinds k LEFT JOIN inventory i ON i.kind=k.kind GROUP BY k.kind
 UNION ALL SELECT 'ROW' || E'\t' || kind || E'\t' || id::text || E'\t' || md5(data::text) FROM inventory
)
SELECT line FROM lines ORDER BY line;
ROLLBACK;
