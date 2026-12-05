DROP TRIGGER modeling_reset_writer_pin ON modeling_pipeline_run;
DROP TRIGGER modeling_check_run_writer ON modeling_pipeline_run;

CREATE TRIGGER modeling_reset_writer_pin
 BEFORE UPDATE OF target,implementation_revision,implementation_checksum,model_spec_id,
        tenant_id,plan_id,environment,run_purpose,release_candidate_id,execution_binding_id,
        scope_checksum,model_revision,model_checksum
 ON modeling_pipeline_run
 FOR EACH ROW WHEN (
   (OLD.target,OLD.implementation_revision,OLD.implementation_checksum,OLD.model_spec_id,
    OLD.tenant_id,OLD.plan_id,OLD.environment,OLD.run_purpose,OLD.release_candidate_id,
    OLD.execution_binding_id,OLD.scope_checksum,OLD.model_revision,OLD.model_checksum)
   IS DISTINCT FROM
   (NEW.target,NEW.implementation_revision,NEW.implementation_checksum,NEW.model_spec_id,
    NEW.tenant_id,NEW.plan_id,NEW.environment,NEW.run_purpose,NEW.release_candidate_id,
    NEW.execution_binding_id,NEW.scope_checksum,NEW.model_revision,NEW.model_checksum)
 )
 EXECUTE FUNCTION modeling_reset_writer_pin();

CREATE TRIGGER modeling_check_run_writer
 AFTER INSERT OR UPDATE OF status,operational_active_claim_key,target,implementation_revision,
       implementation_checksum,model_spec_id,tenant_id,plan_id,environment,run_purpose,
       release_candidate_id,execution_binding_id,scope_checksum,model_revision,model_checksum
 ON modeling_pipeline_run
 FOR EACH ROW EXECUTE FUNCTION modeling_check_writer_row();
