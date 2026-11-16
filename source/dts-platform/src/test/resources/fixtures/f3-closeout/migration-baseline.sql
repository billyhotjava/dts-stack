-- Minimal pre-F3 schema for exercising these additive migrations on a dedicated test database.
create table modeling_plan_execution_binding (id uuid primary key);
create table modeling_operational_run_dispatch (id uuid primary key, next_attempt_at timestamptz, created_at timestamptz, status text);
create table modeling_pipeline_run (id uuid primary key, tenant_id text, model_spec_id uuid, environment text,
    created_date timestamptz, run_purpose text, operational_active_claim_key text);
create table modeling_physical_relation_observation (id uuid primary key, tenant_id text, model_spec_id uuid,
    relation_exists boolean, observed_at timestamptz, created_date timestamptz);
create table modeling_plan_execution_binding_entry (tenant_id text, model_spec_id uuid, model_revision integer, binding_id uuid);
create table modeling_model_lifecycle_event (id uuid primary key, tenant_id text, model_spec_id uuid,
    details_json jsonb, created_date timestamptz, event_type text, status text);
