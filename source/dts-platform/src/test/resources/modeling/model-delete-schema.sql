create table modeling_warehouse_plan(id uuid primary key, tenant_id text);
create table modeling_model_spec(id uuid primary key, tenant_id text, plan_id uuid references modeling_warehouse_plan,
 status text, depends_on jsonb default '[]', dimension_refs jsonb default '[]', name text, revision int default 1, current_checksum text default repeat('a',64), contract_version int default 2, import_reset_id uuid);
create table modeling_model_spec_revision(model_spec_id uuid references modeling_model_spec, tenant_id text, revision int,
 primary key(model_spec_id,revision));
create table modeling_plan_execution_binding(id uuid primary key, tenant_id text, dag_id text, airflow_paused boolean default true);
create table modeling_model_release_candidate(id uuid primary key, tenant_id text);
create table modeling_model_implementation(id uuid primary key,tenant_id text,model_spec_id uuid references modeling_model_spec,
 implementation_revision int, plan_id uuid, project_key text, dbt_unique_id text, import_reset_id uuid, inputs_json jsonb default '[]', unique(tenant_id,id));
create table modeling_model_implementation_revision(tenant_id text,implementation_id uuid,revision int,
 primary key(tenant_id,implementation_id,revision),
 foreign key(tenant_id,implementation_id) references modeling_model_implementation(tenant_id,id));
alter table modeling_model_implementation add foreign key(tenant_id,id,implementation_revision)
 references modeling_model_implementation_revision(tenant_id,implementation_id,revision) deferrable initially deferred;
create table modeling_model_definition_event(id uuid primary key,tenant_id text,model_spec_id uuid references modeling_model_spec,
 publication_id uuid references modeling_model_definition_event,head_after_id uuid references modeling_model_definition_event);
create table modeling_model_definition_input(tenant_id text,owner_model_id uuid,publication_id uuid references modeling_model_definition_event,
 upstream_model_id uuid,upstream_revision int,foreign key(upstream_model_id,upstream_revision) references modeling_model_spec_revision);
create table modeling_model_definition_restore(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_model_lifecycle_event(id uuid primary key,tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_model_release_candidate_entry(id uuid primary key,tenant_id text,candidate_id uuid references modeling_model_release_candidate,
 model_spec_id uuid references modeling_model_spec,implementation_id uuid references modeling_model_implementation);
create table modeling_plan_execution_binding_entry(tenant_id text,binding_id uuid references modeling_plan_execution_binding,
 model_spec_id uuid references modeling_model_spec,implementation_id uuid references modeling_model_implementation,
 definition_publication_id uuid references modeling_model_definition_event,published_release_id uuid references modeling_model_lifecycle_event);
create table modeling_pipeline_run(id uuid primary key,tenant_id text,model_spec_id uuid references modeling_model_spec,
 execution_binding_id uuid references modeling_plan_execution_binding,release_candidate_entry_id uuid references modeling_model_release_candidate_entry,
 pipeline_run_group_id uuid,status text,operational_active_claim_key text);
create table modeling_dbt_runtime_profile_lease(id uuid primary key,pipeline_run_id uuid references modeling_pipeline_run);
create table modeling_materialization_dispatch(id uuid primary key,tenant_id text,candidate_id uuid references modeling_model_release_candidate,
 profile_lease_id uuid references modeling_dbt_runtime_profile_lease,status text);
create table modeling_materialization_source_pin(dispatch_id uuid references modeling_materialization_dispatch);
create table modeling_operational_run_dispatch(tenant_id text,binding_id uuid references modeling_plan_execution_binding,
 profile_lease_id uuid references modeling_dbt_runtime_profile_lease,status text);
create table modeling_physical_relation_observation(tenant_id text,model_spec_id uuid references modeling_model_spec,
 execution_binding_id uuid references modeling_plan_execution_binding,pipeline_run_id uuid references modeling_pipeline_run);
create table modeling_run_plan(tenant_id text,binding_id uuid references modeling_plan_execution_binding);
create table modeling_ods_target(id uuid primary key,tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_ods_preparation(tenant_id text,model_spec_id uuid references modeling_model_spec,state text);
create table modeling_ods_rebuild(id uuid primary key,tenant_id text,model_spec_id uuid references modeling_model_spec,
 target_id uuid references modeling_ods_target,state text);
create table modeling_ods_generation_fence(tenant_id text,model_spec_id uuid references modeling_model_spec,job_id uuid references modeling_ods_rebuild);
create table modeling_ods_ingestion_evidence(target_id uuid references modeling_ods_target);
create table modeling_model_import_reset(id uuid primary key,tenant_id text,plan_id uuid,project_key text,scope_checksum text,
 idempotency_key text,reason text,model_count integer,items_json jsonb,created_by text,created_date timestamptz,unique(tenant_id,idempotency_key));
create table modeling_model_spec_import_run(id uuid primary key,tenant_id text);
create table modeling_model_spec_import_apply_result(run_id uuid references modeling_model_spec_import_run,model_spec_id uuid);
create table modeling_lineage_edge(from_model_spec_id uuid references modeling_model_spec,to_model_spec_id uuid references modeling_model_spec);
create table modeling_build_wait(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_model_reclassification_command(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_model_implementation_command_receipt(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_dbt_implementation_draft(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_dbt_artifact(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_catalog_model_serving_projection(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_model_context_migration_evidence(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_model_context_migration_issue(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_model_access(tenant_id text,model_spec_id uuid references modeling_model_spec);
create table modeling_model_asset_registration_task(tenant_id text,candidate_id uuid);
create table query_dataset_asset(id uuid primary key,source_model_spec_id uuid);
create table query_dataset_version(dataset_id uuid references query_dataset_asset on delete cascade);
create table catalog_asset_semantic_projection(asset_type text,asset_key text);
create table catalog_asset_projection_event(asset_type text,asset_key text);
create table catalog_asset_tag(asset_type text,asset_key text);
create table catalog_data_product_member(asset_type text,asset_key text);
create table modeling_model_release_candidate_command(tenant_id text,candidate_id uuid references modeling_model_release_candidate);
create function modeling_reject_materialization_source_pin_mutation() returns trigger language plpgsql as $$ begin raise exception 'APPEND_ONLY'; end; $$;
create trigger trg_materialization_source_pin_append_only before update or delete on modeling_materialization_source_pin for each row execute function modeling_reject_materialization_source_pin_mutation();
create function modeling_reject_implementation_command_receipt_mutation() returns trigger language plpgsql as $$ begin raise exception 'APPEND_ONLY'; end; $$;
create trigger trg_model_implementation_command_receipt_append_only before update or delete on modeling_model_implementation_command_receipt for each row execute function modeling_reject_implementation_command_receipt_mutation();
create function modeling_reject_release_candidate_command_mutation() returns trigger language plpgsql as $$ begin raise exception 'APPEND_ONLY'; end; $$;
create trigger trg_model_release_candidate_command_append_only before update or delete on modeling_model_release_candidate_command for each row execute function modeling_reject_release_candidate_command_mutation();
create function modeling_reject_reclassification_command_mutation() returns trigger language plpgsql as $$ begin raise exception 'APPEND_ONLY'; end; $$;
create trigger trg_model_reclassification_command_append_only before update or delete on modeling_model_reclassification_command for each row execute function modeling_reject_reclassification_command_mutation();
create function reject_physical_relation_observation_mutation() returns trigger language plpgsql as $$ begin raise exception 'APPEND_ONLY'; end; $$;
create trigger trg_physical_relation_observation_append_only before update or delete on modeling_physical_relation_observation for each row execute function reject_physical_relation_observation_mutation();

create table ingestion_task(id bigint primary key,destination_config jsonb,airflow_dag_id text,addax_job_path text,status text default 'draft',airflow_enabled boolean default false);
create table ingestion_task_revision(id bigint primary key,task_id bigint references ingestion_task on delete cascade,
 previous_airflow_dag_id text,published_dag_path text);
create table ingestion_execution(id bigint primary key,task_id bigint references ingestion_task,task_revision_id bigint references ingestion_task_revision on delete set null,
 status text,airflow_dag_id text,submission_dag_id text,runtime_artifacts jsonb);
create table ingestion_schema_snapshot(task_id bigint references ingestion_task,ingestion_execution_id bigint references ingestion_execution);
create table ingestion_incremental_audit(task_id bigint references ingestion_task);
create table ingestion_incremental_state(task_id bigint references ingestion_task);
create table ingestion_lineage_delivery(execution_id bigint references ingestion_execution on delete cascade);
create table ingestion_history_sync(task_id bigint references ingestion_task on delete cascade);
create table ingestion_task_secret_migration(task_id bigint references ingestion_task on delete cascade);
create table ingestion_realtime_status(task_id bigint);
create table ingestion_task_change_log(task_id bigint);
create table ingestion_task_legacy_dbt_selector_archive(task_id bigint);
create table ingestion_rollback_operation(task_id bigint,status text);

create table catalog_ingestion_lineage_receipt(task_id bigint primary key);
create table catalog_ingestion_lineage_delivery(task_id bigint references catalog_ingestion_lineage_receipt on delete cascade);
create table staging_table_metadata(task_id bigint);
