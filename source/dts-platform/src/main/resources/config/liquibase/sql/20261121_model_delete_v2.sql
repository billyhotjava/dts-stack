-- One deletion order for the API, import reset and archived-model upgrade.
-- Only platform metadata is removed; this function never connects to a warehouse.
-- v2: also remove dangling virtual asset memberships in catalog_data_product_member.
create or replace function modeling_delete_models(p_tenant text, p_models uuid[], p_apply boolean default true) returns jsonb
language plpgsql as $$
declare
    bindings uuid[];
    candidates uuid[];
    runs uuid[];
    dispatches uuid[];
    leases uuid[];
    catalog_keys text[];
    model_count integer;
    task_count integer;
    run_count integer;
begin
    if p_tenant is null or btrim(p_tenant) = '' or p_models is null then
        raise exception 'MODEL_SPEC_DELETE_SCOPE_INVALID';
    end if;
    -- A read-only preview does not admit work or acquire row locks. Apply rechecks under locks.
    if p_apply then
        -- Match the plan -> model -> task locking order used by deployment and run admission.
        perform p.id from modeling_warehouse_plan p where p.tenant_id=p_tenant and p.id in
            (select s.plan_id from modeling_model_spec s where s.tenant_id=p_tenant and s.id=any(p_models))
            order by p.id for update;
        perform s.id from modeling_model_spec s where s.tenant_id=p_tenant and s.id=any(p_models)
            order by s.id for update;
    end if;
    select count(*) into model_count from modeling_model_spec where tenant_id=p_tenant and id=any(p_models);
    if model_count <> (select count(distinct id) from unnest(p_models) id) then
        raise exception 'MODEL_SPEC_DELETE_SCOPE_CHANGED';
    end if;
    if exists (
        select 1 from modeling_model_spec s where s.tenant_id=p_tenant and not(s.id=any(p_models)) and (
            exists(select 1 from jsonb_array_elements(coalesce(s.depends_on,'[]'::jsonb)) ref
                where ref->>'modelSpecId'=any(p_models::text[]))
            or exists(select 1 from jsonb_array_elements(coalesce(s.dimension_refs,'[]'::jsonb)) ref
                where ref->>'modelSpecId'=any(p_models::text[])))
        union all
        select 1 from modeling_model_implementation impl where impl.tenant_id=p_tenant and not(impl.model_spec_id=any(p_models))
            and exists(select 1 from jsonb_array_elements(impl.inputs_json) input where input->>'modelSpecId'=any(p_models::text[]))
        union all
        select 1 from modeling_model_definition_input i where i.tenant_id=p_tenant
            and i.upstream_model_id=any(p_models) and not(i.owner_model_id=any(p_models))
        union all
        select 1 from modeling_lineage_edge e join modeling_model_spec s on s.id=e.to_model_spec_id
            where s.tenant_id=p_tenant and e.from_model_spec_id=any(p_models) and not(s.id=any(p_models))
    ) then raise exception 'MODEL_SPEC_DELETE_REFERENCED'; end if;

    select coalesce(array_agg(distinct binding_id),'{}'::uuid[]) into bindings
        from modeling_plan_execution_binding_entry where tenant_id=p_tenant and model_spec_id=any(p_models);
    if p_apply then
        perform id from modeling_plan_execution_binding where tenant_id=p_tenant and id=any(bindings) order by id for update;
    end if;
    select coalesce(array_agg(distinct candidate_id),'{}'::uuid[]) into candidates
        from modeling_model_release_candidate_entry where tenant_id=p_tenant and model_spec_id=any(p_models);
    if p_apply then
        perform id from modeling_model_release_candidate where tenant_id=p_tenant and id=any(candidates) order by id for update;
    end if;
    select coalesce(array_agg(id),'{}'::uuid[]) into runs from modeling_pipeline_run
        where tenant_id=p_tenant and (model_spec_id=any(p_models) or execution_binding_id=any(bindings));
    select coalesce(array_agg(id),'{}'::uuid[]) into leases from modeling_dbt_runtime_profile_lease
        where pipeline_run_id=any(runs);
    select coalesce(array_agg(d.id),'{}'::uuid[]) into dispatches from modeling_materialization_dispatch d
        where d.tenant_id=p_tenant and (d.profile_lease_id=any(leases) or d.id in
            (select pipeline_run_group_id from modeling_pipeline_run where id=any(runs)));
    -- A queued or uncertain dispatch can still start work. Never remove its callback records.
    if exists(select 1 from modeling_pipeline_run where id=any(runs)
        and (operational_active_claim_key is not null or status in ('PENDING','CLAIMED','QUEUED','SUBMITTED','RUNNING','UNKNOWN','CANCEL_REQUESTED')))
        or exists(select 1 from modeling_operational_run_dispatch where tenant_id=p_tenant
            and binding_id=any(bindings) and status not in ('COMPLETED','FAILED','BLOCKED'))
        or exists(select 1 from modeling_materialization_dispatch where tenant_id=p_tenant
            and (id=any(dispatches) or candidate_id=any(candidates)) and status not in ('COMPLETED','FAILED','BLOCKED'))
        or exists(select 1 from modeling_ods_rebuild where tenant_id=p_tenant and model_spec_id=any(p_models) and state='ACTIVE')
        or exists(select 1 from modeling_ods_preparation where tenant_id=p_tenant and model_spec_id=any(p_models) and state='RUNNING')
    then raise exception 'MODEL_SPEC_DELETE_RUNNING'; end if;

    if not p_apply then
        return jsonb_build_object('modelCount',model_count,'taskCount',cardinality(bindings),'runCount',cardinality(runs));
    end if;

    insert into modeling_deleted_plan_dag(tenant_id,binding_id,dag_id)
        select tenant_id,id,dag_id from modeling_plan_execution_binding
        where tenant_id=p_tenant and id=any(bindings)
        on conflict (dag_id) do nothing;
    task_count := cardinality(bindings);
    run_count := cardinality(runs);
    insert into modeling_deleted_model_notice(model_spec_id,tenant_id)
        select id,tenant_id from modeling_model_spec where tenant_id=p_tenant and id=any(p_models)
        on conflict(model_spec_id) do nothing;
    delete from modeling_materialization_source_pin where dispatch_id=any(dispatches);
    delete from modeling_materialization_dispatch where id=any(dispatches);
    delete from modeling_operational_run_dispatch where tenant_id=p_tenant
        and (binding_id=any(bindings) or profile_lease_id=any(leases));
    delete from modeling_dbt_runtime_profile_lease where id=any(leases);
    delete from modeling_physical_relation_observation where tenant_id=p_tenant
        and (model_spec_id=any(p_models) or execution_binding_id=any(bindings) or pipeline_run_id=any(runs));
    delete from modeling_pipeline_run where id=any(runs);
    delete from modeling_run_plan where tenant_id=p_tenant and binding_id=any(bindings);
    delete from modeling_plan_execution_binding_entry where tenant_id=p_tenant and binding_id=any(bindings);
    delete from modeling_plan_execution_binding where tenant_id=p_tenant and id=any(bindings);

    delete from modeling_ods_generation_fence where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_ods_ingestion_evidence where target_id in
        (select id from modeling_ods_target where tenant_id=p_tenant and model_spec_id=any(p_models));
    delete from modeling_ods_rebuild where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_ods_preparation where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_ods_target where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_build_wait where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_model_release_candidate_entry where tenant_id=p_tenant and model_spec_id=any(p_models);
    -- Retain shared release orders. Only empty orders touched by this deletion are removed.
    select coalesce(array_agg(id),'{}'::uuid[]) into candidates from modeling_model_release_candidate c
        where c.tenant_id=p_tenant and c.id=any(candidates) and not exists
            (select 1 from modeling_model_release_candidate_entry e where e.tenant_id=c.tenant_id and e.candidate_id=c.id);
    delete from modeling_materialization_source_pin where dispatch_id in
        (select id from modeling_materialization_dispatch where tenant_id=p_tenant and candidate_id=any(candidates));
    delete from modeling_materialization_dispatch where tenant_id=p_tenant and candidate_id=any(candidates);
    delete from modeling_model_asset_registration_task where tenant_id=p_tenant and candidate_id=any(candidates);
    delete from modeling_model_release_candidate_command where tenant_id=p_tenant and candidate_id=any(candidates);
    delete from modeling_model_release_candidate where tenant_id=p_tenant and id=any(candidates);

    delete from modeling_model_definition_input where tenant_id=p_tenant and owner_model_id=any(p_models);
    -- Self references are checked at statement end: delete every event for each selected model together.
    delete from modeling_model_definition_event where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_model_definition_restore where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_model_lifecycle_event where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_model_reclassification_command where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_model_implementation_command_receipt where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_model_implementation_revision where tenant_id=p_tenant and implementation_id in
        (select id from modeling_model_implementation where tenant_id=p_tenant and model_spec_id=any(p_models));
    -- fk_modeling_implementation_current_revision is initially deferred; both ends disappear in this transaction.
    delete from modeling_model_implementation where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_dbt_implementation_draft where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_dbt_artifact where model_spec_id=any(p_models);
    delete from modeling_catalog_model_serving_projection where tenant_id=p_tenant and model_spec_id=any(p_models);
    -- CatalogAssetKey.semanticModel / biDataset: these are virtual assets, never the physical table's DATASET key.
    select coalesce(array_agg(asset_key),'{}'::text[]) into catalog_keys from (
        select 'semantic-model:'||id::text asset_key from modeling_model_spec where tenant_id=p_tenant and id=any(p_models)
        union all select 'bi-dataset:'||id::text from query_dataset_asset where source_model_spec_id=any(p_models)
    ) owned;
    delete from catalog_asset_projection_event where asset_key=any(catalog_keys) and asset_type in ('SEMANTIC_MODEL','BI_DATASET');
    delete from catalog_asset_tag where asset_key=any(catalog_keys) and asset_type in ('SEMANTIC_MODEL','BI_DATASET');
    delete from catalog_data_product_member where asset_key=any(catalog_keys) and asset_type in ('SEMANTIC_MODEL','BI_DATASET');
    -- Producer references and registration evidence cascade from their canonical catalog projection.
    delete from catalog_asset_semantic_projection where asset_key=any(catalog_keys) and asset_type in ('SEMANTIC_MODEL','BI_DATASET');
    delete from query_dataset_asset where source_model_spec_id=any(p_models);
    delete from modeling_model_context_migration_evidence where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_model_context_migration_issue where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_model_access where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_lineage_edge where from_model_spec_id=any(p_models) or to_model_spec_id=any(p_models);
    delete from modeling_model_spec_import_apply_result r using modeling_model_spec_import_run i
        where i.id=r.run_id and i.tenant_id=p_tenant and r.model_spec_id=any(p_models);
    delete from modeling_model_spec_revision where tenant_id=p_tenant and model_spec_id=any(p_models);
    delete from modeling_model_spec where tenant_id=p_tenant and id=any(p_models);
    return jsonb_build_object('modelCount',model_count,'taskCount',task_count,'runCount',run_count);
end;
$$;
