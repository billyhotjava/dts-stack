-- Session-local JSON operations. No permanent schema/functions, dependencies or application code.
CREATE FUNCTION pg_temp.dts_binding_patch(node jsonb, database_id bigint) RETURNS jsonb
LANGUAGE plpgsql AS $fn$
DECLARE result jsonb; e record;
BEGIN
 IF jsonb_typeof(node)='object' THEN
  result='{}'::jsonb;
  FOR e IN SELECT * FROM jsonb_each(node) LOOP
   result=result || jsonb_build_object(e.key,CASE WHEN e.key IN ('databaseId','database_id') AND e.value='"{{DATABASE_ID}}"'::jsonb
    THEN to_jsonb(database_id) ELSE pg_temp.dts_binding_patch(e.value,database_id) END);
  END LOOP;
 ELSIF jsonb_typeof(node)='array' THEN
  SELECT COALESCE(jsonb_agg(pg_temp.dts_binding_patch(value,database_id) ORDER BY ord),'[]'::jsonb) INTO result
   FROM jsonb_array_elements(node) WITH ORDINALITY a(value,ord);
 ELSE result=node;
 END IF;
 RETURN result;
END $fn$;
CREATE FUNCTION pg_temp.dts_binding_paths(node jsonb,prefix text) RETURNS SETOF text
LANGUAGE plpgsql AS $fn$
DECLARE e record; location text;
BEGIN
 IF jsonb_typeof(node)='object' THEN
  FOR e IN SELECT * FROM jsonb_each(node) LOOP
   location=prefix||'/'||replace(replace(e.key,'~','~0'),'/','~1');
   IF e.key IN ('databaseId','database_id') AND e.value='"{{DATABASE_ID}}"'::jsonb THEN RETURN NEXT location;
   ELSE RETURN QUERY SELECT * FROM pg_temp.dts_binding_paths(e.value,location); END IF;
  END LOOP;
 ELSIF jsonb_typeof(node)='array' THEN
  FOR e IN SELECT value,ord FROM jsonb_array_elements(node) WITH ORDINALITY a(value,ord) LOOP
   RETURN QUERY SELECT * FROM pg_temp.dts_binding_paths(e.value,prefix||'/'||(e.ord-1)::text);
  END LOOP;
 END IF;
END $fn$;
CREATE FUNCTION pg_temp.dts_binding_fields(row_data jsonb,database_id bigint) RETURNS jsonb
LANGUAGE plpgsql AS $fn$
DECLARE field text; original jsonb; patched jsonb; result jsonb='{}'::jsonb;
BEGIN
 FOREACH field IN ARRAY ARRAY['components_json','pages_json','v2_spec_json','variables_json','carousel_json'] LOOP
  IF NULLIF(btrim(row_data->>field),'') IS NOT NULL THEN
   original=(row_data->>field)::jsonb; patched=pg_temp.dts_binding_patch(original,database_id);
   IF original IS DISTINCT FROM patched THEN result=result||jsonb_build_object(field,patched::text); END IF;
  END IF;
 END LOOP;
 RETURN result;
END $fn$;
CREATE FUNCTION pg_temp.dts_binding_row_paths(row_data jsonb) RETURNS SETOF text
LANGUAGE plpgsql AS $fn$
DECLARE field text;
BEGIN
 FOREACH field IN ARRAY ARRAY['components_json','pages_json','v2_spec_json','variables_json','carousel_json'] LOOP
  IF NULLIF(btrim(row_data->>field),'') IS NOT NULL THEN
   RETURN QUERY SELECT * FROM pg_temp.dts_binding_paths((row_data->>field)::jsonb,'/'||field);
  END IF;
 END LOOP;
END $fn$;
CREATE FUNCTION pg_temp.dts_binding_database(database_id bigint) RETURNS jsonb
LANGUAGE plpgsql AS $fn$
DECLARE result jsonb; source_id text;
BEGIN
 SELECT jsonb_build_object('id',id,'name',name,'engine',engine,'source_id',COALESCE(
  details_json::jsonb->>'platformDataSourceId',details_json::jsonb->>'platform_data_source_id',
  details_json::jsonb#>>'{platform,dataSourceId}',details_json::jsonb#>>'{platform,id}')) INTO result
 FROM analytics_database WHERE id=database_id;
 source_id=result->>'source_id';
 IF source_id IS NULL OR source_id='' THEN RAISE EXCEPTION 'Database requires an explicit platform data-source identity'; END IF;
 PERFORM source_id::uuid;
 RETURN result;
END $fn$;
