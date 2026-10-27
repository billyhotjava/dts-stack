-- Read-only: exact database keys only; SQL strings containing placeholders are not bindings.
BEGIN READ ONLY;
SET LOCAL statement_timeout='30s';
SET LOCAL lock_timeout='3s';
WITH RECURSIVE documents AS (
 SELECT v.screen_id,v.id version_id,NULLIF(btrim(f.document),'')::jsonb value
 FROM analytics_screen_version v JOIN analytics_screen s ON s.id=v.screen_id
 CROSS JOIN LATERAL (VALUES(v.components_json),(v.pages_json),(v.v2_spec_json),(v.variables_json),(v.carousel_json)) f(document)
 WHERE v.current_published AND NOT s.archived AND NULLIF(btrim(f.document),'') IS NOT NULL
), walk AS (
 SELECT screen_id,version_id,NULL::text key,value FROM documents
 UNION ALL
 SELECT w.screen_id,w.version_id,c.key,c.value FROM walk w CROSS JOIN LATERAL (
  SELECT key,value FROM jsonb_each(CASE WHEN jsonb_typeof(w.value)='object' THEN w.value ELSE '{}'::jsonb END)
  UNION ALL
  SELECT NULL::text,value FROM jsonb_array_elements(CASE WHEN jsonb_typeof(w.value)='array' THEN w.value ELSE '[]'::jsonb END)
 ) c
)
SELECT screen_id,version_id,count(*) FROM walk
WHERE key IN ('databaseId','database_id') AND value='"{{DATABASE_ID}}"'::jsonb
GROUP BY screen_id,version_id ORDER BY screen_id,version_id;
ROLLBACK;
