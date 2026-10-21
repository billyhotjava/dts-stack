\set ON_ERROR_STOP on
\set QUIET on
\pset format unaligned
\pset tuples_only on
\pset pager off
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout='60s';
DO $guard$ BEGIN
 IF current_database() <> 'dts_keycloak' THEN RAISE EXCEPTION 'Expected dts_keycloak'; END IF;
END $guard$;
-- Credential payloads and personal data are hashed in the database, never exported.
WITH users AS (SELECT u.* FROM public.user_entity u JOIN public.realm r ON r.id=u.realm_id WHERE r.name='S10'),
inventory AS (
 SELECT 'IDENTITY' kind,u.id id,to_jsonb(u) data FROM users u
 UNION ALL SELECT 'CREDENTIAL',c.id,to_jsonb(c) FROM public.credential c JOIN users u ON u.id=c.user_id
 UNION ALL SELECT 'REALM_ROLE',m.user_id||':'||m.role_id,to_jsonb(m) FROM public.user_role_mapping m JOIN users u ON u.id=m.user_id
 UNION ALL SELECT 'GROUP_MEMBER',m.user_id||':'||m.group_id,to_jsonb(m) FROM public.user_group_membership m JOIN users u ON u.id=m.user_id
), kinds(kind) AS (VALUES('IDENTITY'),('CREDENTIAL'),('REALM_ROLE'),('GROUP_MEMBER')),
lines AS (
 SELECT 'COUNT' || E'\t' || k.kind || E'\t' || count(i.id)::text line FROM kinds k LEFT JOIN inventory i ON i.kind=k.kind GROUP BY k.kind
 UNION ALL SELECT 'ROW' || E'\t' || kind || E'\t' || id || E'\t' || md5(data::text) FROM inventory
)
SELECT line FROM lines ORDER BY line;
ROLLBACK;
