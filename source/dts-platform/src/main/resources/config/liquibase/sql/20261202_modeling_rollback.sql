SET LOCAL lock_timeout='5s';
LOCK TABLE modeling_model_spec, modeling_model_implementation, modeling_materialization_dispatch,
           modeling_operational_run_dispatch, modeling_dbt_runtime_profile_lease IN SHARE ROW EXCLUSIVE MODE;
DO $$
BEGIN
 IF EXISTS (SELECT 1 FROM modeling_dbt_runtime_profile_lease l
             LEFT JOIN modeling_pipeline_run p ON p.id=l.pipeline_run_id WHERE p.id IS NULL)
    OR EXISTS (SELECT 1 FROM modeling_model_spec GROUP BY tenant_id,plan_id,lower(name) HAVING count(*)>1)
    OR EXISTS (SELECT 1 FROM modeling_model_spec WHERE dimension_profile->>'dimensionCode' IS NOT NULL
                GROUP BY tenant_id,lower(dimension_profile->>'dimensionCode') HAVING count(*)>1)
    OR EXISTS (SELECT 1 FROM modeling_model_implementation GROUP BY tenant_id,project_key,dbt_unique_id HAVING count(*)>1)
 THEN RAISE EXCEPTION 'MODEL_FORWARD_RECOVERY_REQUIRED'; END IF;
END $$;
DROP TRIGGER modeling_check_ods_writer ON modeling_ods_target;
DROP TRIGGER modeling_check_run_writer ON modeling_pipeline_run;
DROP TRIGGER modeling_check_view_writer ON modeling_plan_execution_binding_view;
DROP TRIGGER modeling_check_entry_writer ON modeling_plan_execution_binding_entry;
DROP TRIGGER modeling_check_draft_writer ON modeling_model_implementation;
DROP TRIGGER modeling_set_writer_target ON modeling_model_implementation;
DROP TRIGGER modeling_reset_writer_pin ON modeling_plan_execution_binding_entry;
DROP TRIGGER modeling_reset_writer_pin ON modeling_plan_execution_binding_view;
DROP TRIGGER modeling_reset_writer_pin ON modeling_pipeline_run;
DROP FUNCTION modeling_reset_writer_pin();
DROP FUNCTION modeling_check_writer_row();
DROP FUNCTION modeling_check_writer(uuid,text,uuid,text,text);
ALTER TABLE modeling_model_implementation DROP COLUMN writer_source,DROP COLUMN writer_database,DROP COLUMN writer_schema;
ALTER TABLE modeling_plan_execution_binding_entry DROP COLUMN writer_source,DROP COLUMN writer_database,DROP COLUMN writer_schema;
ALTER TABLE modeling_plan_execution_binding_view DROP COLUMN writer_source,DROP COLUMN writer_database,DROP COLUMN writer_schema;
ALTER TABLE modeling_pipeline_run DROP COLUMN writer_source,DROP COLUMN writer_database,DROP COLUMN writer_schema;
ALTER TABLE modeling_materialization_dispatch DROP CONSTRAINT fk_s17_materialization_lease;
ALTER TABLE modeling_operational_run_dispatch DROP CONSTRAINT fk_s17_operational_lease;
ALTER TABLE modeling_dbt_runtime_profile_lease DROP COLUMN materialization_dispatch_id,DROP COLUMN operational_dispatch_id,
 ALTER COLUMN pipeline_run_id SET NOT NULL,
 ADD CONSTRAINT fk_dbt_profile_lease_pipeline_run FOREIGN KEY(pipeline_run_id) REFERENCES modeling_pipeline_run(id) ON DELETE RESTRICT;
ALTER TABLE modeling_materialization_dispatch DROP CONSTRAINT uk_s17_materialization_runtime;
ALTER TABLE modeling_operational_run_dispatch DROP CONSTRAINT uk_s17_operational_runtime;
