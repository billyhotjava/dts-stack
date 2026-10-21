\set ON_ERROR_STOP on
\set QUIET on
\pset format unaligned
\pset tuples_only on
\pset pager off
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL lock_timeout='3s';
SET LOCAL statement_timeout='60s';
DO $guard$ BEGIN
 IF current_database()<>'dts_keycloak' THEN RAISE EXCEPTION 'Expected dts_keycloak'; END IF;
 IF NOT EXISTS(SELECT 1 FROM public.realm WHERE name='S10') THEN RAISE EXCEPTION 'Missing S10 realm'; END IF;
END $guard$;
WITH users AS (SELECT u.id FROM public.user_entity u JOIN public.realm r ON r.id=u.realm_id WHERE r.name='S10'),
inventory AS (
 SELECT 'ATTRIBUTE' kind,t.id::text id,to_jsonb(t) data FROM public.user_attribute t JOIN users u ON u.id=t.user_id
 UNION ALL SELECT 'REQUIRED_ACTION',t.user_id||':'||t.required_action,to_jsonb(t) FROM public.user_required_action t JOIN users u ON u.id=t.user_id
 UNION ALL SELECT 'ROLE_DEFINITION',t.id::text,to_jsonb(t) FROM public.keycloak_role t JOIN public.realm r ON r.id=t.realm_id WHERE r.name='S10'
 UNION ALL SELECT 'GROUP_DEFINITION',t.id::text,to_jsonb(t) FROM public.keycloak_group t JOIN public.realm r ON r.id=t.realm_id WHERE r.name='S10'
), kinds(kind) AS (VALUES('ATTRIBUTE'),('REQUIRED_ACTION'),('ROLE_DEFINITION'),('GROUP_DEFINITION')),
lines AS (
 SELECT 'COUNT'||E'\t'||k.kind||E'\t'||count(i.id)::text line FROM kinds k LEFT JOIN inventory i ON i.kind=k.kind GROUP BY k.kind
 UNION ALL SELECT 'ROW'||E'\t'||kind||E'\t'||id||E'\t'||md5(data::text) FROM inventory
)
SELECT line FROM lines ORDER BY line;
ROLLBACK;
