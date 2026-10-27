CREATE TEMP TABLE dts_binding_result(value jsonb) ON COMMIT DROP;
DO $write$
DECLARE plan jsonb=current_setting('dts.bindings.plan')::jsonb;
 rollback_mode boolean=current_setting('dts.bindings.mode')='rollback';
 database_id bigint; item jsonb; row_data jsonb; after_data jsonb; expected jsonb; fields jsonb;
 calculated jsonb; normalized jsonb; expected_paths jsonb; supplied_paths jsonb; screen_id bigint;
 items jsonb='[]'::jsonb;
 metadata text[]=ARRAY['classification','manual_classification_floor','classification_snapshot_id',
  'classification_snapshot_version','classification_derived_at','classification_evidence_json'];
BEGIN
 IF plan->>'schema' IS DISTINCT FROM '1' OR plan->>'target' IS DISTINCT FROM current_setting('dts.bindings.target')
  OR plan->>'project' IS DISTINCT FROM current_setting('dts.bindings.project')
  OR jsonb_typeof(plan->'items') IS DISTINCT FROM 'array' THEN RAISE EXCEPTION 'Plan deployment or schema mismatch'; END IF;
 IF jsonb_array_length(plan->'items') NOT BETWEEN 1 AND 100 OR
  (SELECT count(DISTINCT value#>>'{before,id}') FROM jsonb_array_elements(plan->'items'))<>jsonb_array_length(plan->'items') THEN
  RAISE EXCEPTION 'Plan must contain 1..100 distinct screens'; END IF;
 database_id=(plan#>>'{database,id}')::bigint;
 IF database_id<=0 THEN RAISE EXCEPTION 'Invalid database ID'; END IF;
 PERFORM 1 FROM analytics_database WHERE id=database_id FOR SHARE;
 IF NOT FOUND OR pg_temp.dts_binding_database(database_id) IS DISTINCT FROM plan->'database' THEN
  RAISE EXCEPTION 'Database source identity changed'; END IF;
 FOR item IN SELECT value FROM jsonb_array_elements(plan->'items') ORDER BY (value#>>'{before,id}')::bigint LOOP
  screen_id=(item#>>'{before,id}')::bigint;
  calculated=pg_temp.dts_binding_fields(item->'before',database_id);
  SELECT COALESCE(jsonb_object_agg(key,value::jsonb),'{}'::jsonb) INTO calculated FROM jsonb_each_text(calculated);
  SELECT COALESCE(jsonb_object_agg(key,value::jsonb),'{}'::jsonb) INTO normalized FROM jsonb_each_text(item->'fields');
  SELECT COALESCE(jsonb_agg(p ORDER BY p),'[]'::jsonb) INTO expected_paths FROM pg_temp.dts_binding_row_paths(item->'before') p;
  SELECT COALESCE(jsonb_agg(p ORDER BY p),'[]'::jsonb) INTO supplied_paths FROM jsonb_array_elements_text(item->'paths') p;
  IF calculated='{}'::jsonb OR calculated IS DISTINCT FROM normalized OR expected_paths IS DISTINCT FROM supplied_paths THEN
   RAISE EXCEPTION 'Plan mapping is invalid'; END IF;
  expected=CASE WHEN rollback_mode THEN item->'after' ELSE item->'before' END;
  SELECT to_jsonb(s) INTO row_data FROM analytics_screen s WHERE id=screen_id FOR UPDATE;
  IF NOT FOUND OR (row_data->>'archived')::boolean IS DISTINCT FROM false OR
   (CASE WHEN rollback_mode THEN (row_data-metadata) IS DISTINCT FROM (expected-metadata)
        ELSE row_data IS DISTINCT FROM expected END) THEN
   RAISE EXCEPTION 'Screen content or classification changed; preview again'; END IF;
  fields=item->'fields';
  IF rollback_mode THEN SELECT jsonb_object_agg(key,item->'before'->key) INTO fields FROM jsonb_object_keys(fields) k(key); END IF;
  UPDATE analytics_screen s SET
   components_json=CASE WHEN fields ? 'components_json' THEN fields->>'components_json' ELSE s.components_json END,
   pages_json=CASE WHEN fields ? 'pages_json' THEN fields->>'pages_json' ELSE s.pages_json END,
   v2_spec_json=CASE WHEN fields ? 'v2_spec_json' THEN fields->>'v2_spec_json' ELSE s.v2_spec_json END,
   variables_json=CASE WHEN fields ? 'variables_json' THEN fields->>'variables_json' ELSE s.variables_json END,
   carousel_json=CASE WHEN fields ? 'carousel_json' THEN fields->>'carousel_json' ELSE s.carousel_json END,
   updated_at=clock_timestamp(),classification_snapshot_id=NULL,classification_snapshot_version=NULL,
   classification_derived_at=NULL,classification_evidence_json=NULL
   WHERE s.id=screen_id RETURNING to_jsonb(s) INTO after_data;
  INSERT INTO analytics_screen_audit_log(screen_id,actor_id,action,before_json,after_json,request_id,created_at)
   VALUES(screen_id,NULL,'UPDATE',row_data::text,after_data::text,'upgrade:screen-bindings:'||gen_random_uuid()::text,clock_timestamp());
  items=items||jsonb_build_array(item||jsonb_build_object('after',after_data));
 END LOOP;
 INSERT INTO dts_binding_result VALUES(plan||jsonb_build_object('items',items));
END $write$;
SELECT jsonb_pretty(value) FROM dts_binding_result;
