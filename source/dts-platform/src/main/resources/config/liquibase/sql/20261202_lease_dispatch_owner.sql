SET LOCAL lock_timeout = '5s';
ALTER TABLE modeling_dbt_runtime_profile_lease
    ADD COLUMN materialization_dispatch_id uuid,
    ADD COLUMN operational_dispatch_id uuid,
    ALTER COLUMN pipeline_run_id DROP NOT NULL;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM modeling_legacy_lease_owner_check
                WHERE status IN ('ISSUED','CONSUMED') AND (pointer_count<>1 OR matched_count<>1)) THEN
        RAISE EXCEPTION 'MODEL_ACTIVE_LEASE_OWNER_UNRESOLVED';
    END IF;
END $$;

UPDATE modeling_dbt_runtime_profile_lease l SET materialization_dispatch_id=d.id
  FROM modeling_legacy_lease_owner_check v JOIN modeling_materialization_dispatch d ON d.profile_lease_id=v.id
 WHERE l.id=v.id AND v.pointer_count=1 AND v.matched_count=1;
UPDATE modeling_dbt_runtime_profile_lease l SET operational_dispatch_id=d.id
  FROM modeling_legacy_lease_owner_check v JOIN modeling_operational_run_dispatch d ON d.profile_lease_id=v.id
 WHERE l.id=v.id AND v.pointer_count=1 AND v.matched_count=1;

ALTER TABLE modeling_materialization_dispatch ADD CONSTRAINT uk_s17_materialization_runtime UNIQUE(id,tenant_id,execution_target_key,airflow_run_id);
ALTER TABLE modeling_operational_run_dispatch ADD CONSTRAINT uk_s17_operational_runtime UNIQUE(id,tenant_id,execution_target_key,airflow_run_id);
ALTER TABLE modeling_dbt_runtime_profile_lease
    DROP CONSTRAINT fk_dbt_profile_lease_pipeline_run,
    ADD CONSTRAINT ck_profile_lease_dispatch CHECK (num_nonnulls(materialization_dispatch_id,operational_dispatch_id)=1) NOT VALID,
    ADD CONSTRAINT fk_s17_lease_materialization FOREIGN KEY (materialization_dispatch_id,tenant_id,execution_target_key,dag_run_id)
        REFERENCES modeling_materialization_dispatch(id,tenant_id,execution_target_key,airflow_run_id),
    ADD CONSTRAINT fk_s17_lease_operational FOREIGN KEY (operational_dispatch_id,tenant_id,execution_target_key,dag_run_id)
        REFERENCES modeling_operational_run_dispatch(id,tenant_id,execution_target_key,airflow_run_id),
    ADD CONSTRAINT uk_s17_lease_materialization UNIQUE(id,materialization_dispatch_id),
    ADD CONSTRAINT uk_s17_lease_operational UNIQUE(id,operational_dispatch_id);
-- Validate new attachments even when old terminal leases have no provable owner.
ALTER TABLE modeling_materialization_dispatch ADD CONSTRAINT fk_s17_materialization_lease FOREIGN KEY(profile_lease_id,id)
    REFERENCES modeling_dbt_runtime_profile_lease(id,materialization_dispatch_id) NOT VALID;
ALTER TABLE modeling_operational_run_dispatch ADD CONSTRAINT fk_s17_operational_lease FOREIGN KEY(profile_lease_id,id)
    REFERENCES modeling_dbt_runtime_profile_lease(id,operational_dispatch_id) NOT VALID;
