CREATE TEMP TABLE dts_binding_result(value jsonb) ON COMMIT DROP;
DO $preview$
DECLARE database_id bigint=current_setting('dts.bindings.database')::bigint;
 ids bigint[]=string_to_array(current_setting('dts.bindings.screens'),',')::bigint[];
 selected jsonb; row_data jsonb; fields jsonb; paths jsonb; versions jsonb; items jsonb='[]'::jsonb;
BEGIN
 selected=pg_temp.dts_binding_database(database_id);
 IF cardinality(ids)<>(SELECT count(*) FROM analytics_screen WHERE id=ANY(ids) AND NOT archived) THEN
  RAISE EXCEPTION 'Every selected screen must exist and be unarchived'; END IF;
 FOR row_data IN SELECT to_jsonb(s) FROM analytics_screen s WHERE id=ANY(ids) ORDER BY id LOOP
  fields=pg_temp.dts_binding_fields(row_data,database_id);
  SELECT COALESCE(jsonb_agg(p ORDER BY p),'[]'::jsonb) INTO paths FROM pg_temp.dts_binding_row_paths(row_data) p;
  IF jsonb_array_length(paths)=0 THEN RAISE EXCEPTION 'Screen % has no exact database placeholder to repair',row_data->>'id'; END IF;
  SELECT COALESCE(jsonb_agg(v.id ORDER BY v.id),'[]'::jsonb) INTO versions FROM analytics_screen_version v
   WHERE screen_id=(row_data->>'id')::bigint AND current_published
   AND EXISTS(SELECT 1 FROM pg_temp.dts_binding_row_paths(to_jsonb(v)));
  items=items||jsonb_build_array(jsonb_build_object('before',row_data,'fields',fields,'paths',paths,'published_versions_requiring_republish',versions));
 END LOOP;
 INSERT INTO dts_binding_result VALUES(jsonb_build_object('schema',1,'target',current_setting('dts.bindings.target'),
  'project',current_setting('dts.bindings.project'),'database',selected,'items',items));
END $preview$;
SELECT jsonb_pretty(value) FROM dts_binding_result;
