ALTER TABLE modeling_model_implementation ADD COLUMN writer_source uuid, ADD COLUMN writer_database text, ADD COLUMN writer_schema text;
ALTER TABLE modeling_plan_execution_binding_entry ADD COLUMN writer_source uuid, ADD COLUMN writer_database text, ADD COLUMN writer_schema text;
ALTER TABLE modeling_plan_execution_binding_view ADD COLUMN writer_source uuid, ADD COLUMN writer_database text, ADD COLUMN writer_schema text;
ALTER TABLE modeling_pipeline_run ADD COLUMN writer_source uuid, ADD COLUMN writer_database text, ADD COLUMN writer_schema text;
-- PostgreSQL expands to_jsonb(composite) at execution, so the inventory also works before adding the fields.
UPDATE modeling_model_implementation i SET writer_source=w.data_source_id,writer_database=w.database_name,writer_schema=w.schema_name
  FROM modeling_writer_inventory w WHERE i.model_spec_id=w.model_spec_id AND w.kind='DRAFT';

DO $$
BEGIN
 IF EXISTS (SELECT 1 FROM modeling_writer_inventory WHERE num_nulls(identifier,data_source_id,database_name,schema_name)>0) THEN
    RAISE EXCEPTION 'MODEL_PHYSICAL_TARGET_UNRESOLVED';
 END IF;
 IF EXISTS (SELECT 1 FROM modeling_writer_inventory WHERE kind IN ('DEPLOYMENT','RUN')
            GROUP BY kind,owner_id,model_spec_id HAVING count(DISTINCT (data_source_id,database_name,schema_name))>1)
 THEN RAISE EXCEPTION 'MODEL_PHYSICAL_TARGET_AMBIGUOUS'; END IF;
 IF EXISTS (SELECT 1 FROM modeling_writer_inventory GROUP BY data_source_id,database_name,schema_name,identifier
            HAVING count(DISTINCT model_spec_id)>1) THEN RAISE EXCEPTION 'MODEL_PHYSICAL_TARGET_CONFLICT'; END IF;
END $$;

UPDATE modeling_plan_execution_binding_entry m SET writer_source=w.data_source_id,writer_database=w.database_name,writer_schema=w.schema_name
  FROM modeling_writer_inventory w WHERE w.kind='DEPLOYMENT' AND m.binding_id=w.owner_id AND m.model_spec_id=w.model_spec_id;
UPDATE modeling_plan_execution_binding_view m SET writer_source=w.data_source_id,writer_database=w.database_name,writer_schema=w.schema_name
  FROM modeling_writer_inventory w WHERE w.kind='DEPLOYMENT' AND m.binding_id=w.owner_id AND m.model_spec_id=w.model_spec_id;
UPDATE modeling_pipeline_run m SET writer_source=w.data_source_id,writer_database=w.database_name,writer_schema=w.schema_name
  FROM modeling_writer_inventory w WHERE w.kind='RUN' AND m.id=w.owner_id AND m.model_spec_id=w.model_spec_id;

CREATE FUNCTION modeling_check_writer(p_model uuid,p_identifier text,p_source uuid,p_database text,p_schema text)
RETURNS void LANGUAGE plpgsql VOLATILE AS $$
BEGIN
 IF num_nulls(p_identifier,p_source,p_database,p_schema)>0 THEN RAISE EXCEPTION 'MODEL_PHYSICAL_TARGET_UNRESOLVED'; END IF;
 -- All writers of the same relation serialize before reading the committed owner, including cross-tenant writers.
 PERFORM pg_advisory_xact_lock(hashtextextended(p_identifier,1703));
 IF EXISTS (SELECT 1 FROM modeling_writer_inventory w WHERE w.model_spec_id<>p_model AND w.identifier=p_identifier
               AND ((w.data_source_id,w.database_name,w.schema_name)=(p_source,p_database,p_schema)
                    OR num_nulls(w.data_source_id,w.database_name,w.schema_name)>0)) THEN
   RAISE EXCEPTION 'MODEL_PHYSICAL_TARGET_CONFLICT' USING ERRCODE='23505',CONSTRAINT='modeling_physical_writer';
 END IF;
END $$;

CREATE FUNCTION modeling_check_writer_row() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE w record;
        coord_count integer := 0;
BEGIN
 IF TG_TABLE_NAME='modeling_model_implementation' AND TG_WHEN='BEFORE' THEN
    IF nullif(current_setting('dts.writer_source',true),'') IS NOT NULL THEN
       NEW.writer_source=current_setting('dts.writer_source')::uuid;
       NEW.writer_database=current_setting('dts.writer_database');
       NEW.writer_schema=current_setting('dts.writer_schema');
    END IF;
    RETURN NEW;
 END IF;
 FOR w IN SELECT * FROM modeling_writer_inventory
           WHERE model_spec_id=NEW.model_spec_id AND
                ((TG_TABLE_NAME='modeling_model_implementation' AND kind='DRAFT')
                 OR (TG_TABLE_NAME='modeling_pipeline_run' AND kind='RUN' AND owner_id=(to_jsonb(NEW)->>'id')::uuid)
                 OR (TG_TABLE_NAME='modeling_ods_target' AND kind='ODS' AND owner_id=(to_jsonb(NEW)->>'id')::uuid)
                 OR (kind='DEPLOYMENT' AND owner_id=(to_jsonb(NEW)->>'binding_id')::uuid))
 LOOP
   coord_count := coord_count+1;
   IF coord_count>1 THEN RAISE EXCEPTION 'MODEL_PHYSICAL_TARGET_AMBIGUOUS'; END IF;
   PERFORM modeling_check_writer(w.model_spec_id,w.identifier,w.data_source_id,w.database_name,w.schema_name);
   IF w.kind IN ('DEPLOYMENT','RUN') AND to_jsonb(NEW)->>'writer_source' IS NULL THEN
      IF w.kind='RUN' THEN
        UPDATE modeling_pipeline_run SET writer_source=w.data_source_id,writer_database=w.database_name,writer_schema=w.schema_name
         WHERE id=w.owner_id;
      ELSE
        EXECUTE format('UPDATE %I SET writer_source=$1,writer_database=$2,writer_schema=$3 WHERE binding_id=$4 AND model_spec_id=$5',TG_TABLE_NAME)
         USING w.data_source_id,w.database_name,w.schema_name,w.owner_id,w.model_spec_id;
      END IF;
   END IF;
 END LOOP;
 RETURN NULL;
END $$;

-- Re-resolve coordinates whenever an existing assignment is repinned to a different output.
CREATE FUNCTION modeling_reset_writer_pin() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 NEW.writer_source=NULL; NEW.writer_database=NULL; NEW.writer_schema=NULL;
 RETURN NEW;
END $$;
CREATE TRIGGER modeling_reset_writer_pin BEFORE UPDATE OF target_identifier,implementation_revision,implementation_checksum,model_spec_id ON modeling_plan_execution_binding_entry
 FOR EACH ROW WHEN ((OLD.target_identifier,OLD.implementation_revision,OLD.implementation_checksum,OLD.model_spec_id)
   IS DISTINCT FROM (NEW.target_identifier,NEW.implementation_revision,NEW.implementation_checksum,NEW.model_spec_id))
 EXECUTE FUNCTION modeling_reset_writer_pin();
CREATE TRIGGER modeling_reset_writer_pin BEFORE UPDATE OF target_identifier,implementation_revision,implementation_checksum,model_spec_id ON modeling_plan_execution_binding_view
 FOR EACH ROW WHEN ((OLD.target_identifier,OLD.implementation_revision,OLD.implementation_checksum,OLD.model_spec_id)
   IS DISTINCT FROM (NEW.target_identifier,NEW.implementation_revision,NEW.implementation_checksum,NEW.model_spec_id))
 EXECUTE FUNCTION modeling_reset_writer_pin();
CREATE TRIGGER modeling_reset_writer_pin BEFORE UPDATE OF target,implementation_revision,implementation_checksum,model_spec_id ON modeling_pipeline_run
 FOR EACH ROW WHEN ((OLD.target,OLD.implementation_revision,OLD.implementation_checksum,OLD.model_spec_id)
   IS DISTINCT FROM (NEW.target,NEW.implementation_revision,NEW.implementation_checksum,NEW.model_spec_id))
 EXECUTE FUNCTION modeling_reset_writer_pin();

CREATE TRIGGER modeling_set_writer_target BEFORE INSERT OR UPDATE OF inputs_json,settings_json,dbt_unique_id,materialization
 ON modeling_model_implementation FOR EACH ROW EXECUTE FUNCTION modeling_check_writer_row();
CREATE TRIGGER modeling_check_draft_writer AFTER INSERT OR UPDATE OF inputs_json,settings_json,dbt_unique_id,materialization,status,import_reset_id
 ON modeling_model_implementation FOR EACH ROW EXECUTE FUNCTION modeling_check_writer_row();
CREATE TRIGGER modeling_check_entry_writer AFTER INSERT OR UPDATE OF target_identifier,implementation_revision,implementation_checksum,model_spec_id ON modeling_plan_execution_binding_entry FOR EACH ROW EXECUTE FUNCTION modeling_check_writer_row();
CREATE TRIGGER modeling_check_view_writer AFTER INSERT OR UPDATE OF target_identifier,implementation_revision,implementation_checksum,model_spec_id ON modeling_plan_execution_binding_view FOR EACH ROW EXECUTE FUNCTION modeling_check_writer_row();
CREATE TRIGGER modeling_check_run_writer AFTER INSERT OR UPDATE OF status,operational_active_claim_key,target,implementation_revision,implementation_checksum,model_spec_id ON modeling_pipeline_run FOR EACH ROW EXECUTE FUNCTION modeling_check_writer_row();
CREATE TRIGGER modeling_check_ods_writer AFTER INSERT OR UPDATE OF identifier,data_source_id,database_name,schema_name ON modeling_ods_target FOR EACH ROW EXECUTE FUNCTION modeling_check_writer_row();
