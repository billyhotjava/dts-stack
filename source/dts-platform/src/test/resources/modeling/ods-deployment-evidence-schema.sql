create table modeling_model_release_candidate (
  id uuid,tenant_id text,plan_id uuid,environment text,status text,version int,idempotency_key text,request_hash text,
  created_by text,created_date timestamptz,submitted_by text,submitted_date timestamptz,approved_by text,approved_date timestamptz,
  published_by text,published_date timestamptz,last_modified_by text,last_modified_date timestamptz,origin text,
  execution_target_key text,adapter text,profile_key text,target_name text,review_excluded_model_ids jsonb);

create table modeling_model_release_candidate_entry (
  id uuid,tenant_id text,candidate_id uuid,plan_id uuid,model_spec_id uuid,revision int,checksum text,
  implementation_id uuid,implementation_mode text,status text,sort_order int,selected_reason text,
  implementation_revision int,implementation_checksum text,dbt_unique_id text,target_identifier text,
  artifact_bundle_checksum text,dependency_snapshot_checksum text);

create table modeling_pipeline_run (id uuid,tenant_id text,pipeline_run_group_id uuid,release_candidate_id uuid,
  release_candidate_entry_id uuid,run_purpose text,status text,model_revision int,model_checksum text,
  implementation_revision int,implementation_checksum text,target text,dbt_invocation_id uuid,
  model_spec_id uuid,release_candidate_version int,scoped_bundle_checksum text,attempt int,created_date timestamptz);

create table modeling_materialization_dispatch (id uuid,tenant_id text,candidate_id uuid,status text,attempt int,last_modified_at timestamptz,candidate_version int,scoped_bundle_checksum text);

create table modeling_physical_relation_observation (id uuid,tenant_id text,release_candidate_id uuid,
  pipeline_run_group_id uuid,pipeline_run_id uuid,model_spec_id uuid,model_revision int,model_checksum text,
  implementation_revision int,implementation_checksum text,adapter text,database_name text,schema_name text,
  identifier text,actual_type text,actual_columns jsonb,metadata_checksum text,observed_at timestamptz,
  observation_attempt int,created_date timestamptz,verified boolean,relation_exists boolean,
  release_candidate_version int,dbt_invocation_id uuid,scoped_bundle_checksum text,run_purpose text);

create table modeling_ods_generation_fence (tenant_id text,model_spec_id uuid,execution_target_key text,
  suspended boolean,invalidated_before timestamptz);

create table if not exists modeling_model_spec_revision (
  tenant_id text,model_spec_id uuid,revision int,content_checksum text,contract_version int,snapshot_json jsonb);
