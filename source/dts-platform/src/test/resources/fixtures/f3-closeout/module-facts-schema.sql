-- Query-seam fixture in an isolated test database. Full migration/view coverage remains in the existing migration suites.
drop schema public cascade;
create schema public;
create table modeling_plan_execution_binding (
 id uuid primary key, tenant_id text, plan_id uuid, environment text, execution_target_key text,
 version int, job_revision int, desired_scope_checksum text, desired_deployment_checksum text,
 deployed_checksum text, deployment_status text, airflow_paused boolean, last_modified_date timestamp,
 dependency_bundle_checksum text
);
create table modeling_plan_execution_binding_entry (
 id uuid primary key, tenant_id text, binding_id uuid, model_spec_id uuid, model_revision int,
 dbt_unique_id text, target_identifier text
);
create table modeling_plan_execution_binding_view (
 tenant_id text, binding_id uuid, model_spec_id uuid, model_revision int, model_checksum text,
 implementation_revision int, implementation_checksum text, target_identifier text
);
create view modeling_execution_binding_member as
 select tenant_id,binding_id,model_spec_id,'WRITE'::text as member_role,id as entry_id,model_revision,null::text as model_checksum,
        null::int as implementation_revision,null::text as implementation_checksum,dbt_unique_id,target_identifier
 from modeling_plan_execution_binding_entry
 union all
 select tenant_id,binding_id,model_spec_id,'VIEW'::text,null::uuid,model_revision,model_checksum,
        implementation_revision,implementation_checksum,null::text,target_identifier
 from modeling_plan_execution_binding_view;
create table modeling_execution_binding_entry_snapshot (
 entry_id uuid, tenant_id text, binding_id uuid, model_spec_id uuid, model_revision int, model_checksum text,
 implementation_id uuid, implementation_revision int, implementation_checksum text, ownership text,
 input_mode text, inputs_json jsonb
);
create table modeling_model_implementation (
 id uuid primary key, tenant_id text, plan_id uuid, model_spec_id uuid, input_mode text, inputs_json jsonb
);
create table modeling_model_implementation_revision (
 tenant_id text, implementation_id uuid, revision int, content_checksum text, input_mode text, inputs_json jsonb
);
create table modeling_pipeline_run (
 id uuid primary key, tenant_id text, plan_id uuid, model_spec_id uuid, model_revision int, model_checksum text,
 implementation_revision int, implementation_checksum text, pipeline_run_group_id uuid, run_purpose text,
 dbt_invocation_id uuid, scoped_bundle_checksum text, environment text, execution_binding_id uuid,
 binding_version int, status text, dbt_selector text, created_date timestamp, last_modified_date timestamp
);
create table modeling_operational_run_dispatch (
 id uuid primary key, tenant_id text, binding_id uuid, binding_version int, execution_target_key text,
 status text, last_error_code text, created_at timestamp, last_modified_at timestamp
);
create table modeling_physical_relation_observation (
 id uuid primary key, tenant_id text, release_candidate_id uuid, pipeline_run_id uuid, pipeline_run_group_id uuid,
 model_spec_id uuid, model_revision int, model_checksum text, implementation_revision int, implementation_checksum text,
 run_purpose text, dbt_invocation_id uuid, scoped_bundle_checksum text, adapter text, database_name text,
 schema_name text, identifier text, data_source_id uuid, object_id bigint, verified boolean, relation_exists boolean,
 actual_type text, columns_checksum text, error_code text, observed_at timestamp, created_date timestamp, metadata_checksum text
);
create table modeling_model_release_candidate (id uuid primary key, tenant_id text, execution_target_key text);
create table modeling_model_lifecycle_event (
 id uuid primary key, tenant_id text, model_spec_id uuid, event_type text, status text, external_ref text,
 details_json jsonb, created_date timestamp
);
create table modeling_run_plan (
 id uuid primary key, tenant_id text, checksum text, consumed_run_group_id uuid, document jsonb
);
create table modeling_ods_generation_fence (
 tenant_id text, model_spec_id uuid, execution_target_key text, suspended boolean, invalidated_before timestamp
);
