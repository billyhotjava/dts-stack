-- Retire the design identity; retain the revisions and execution ledgers.
create or replace function modeling_delete_models(p_tenant text, p_models uuid[], p_apply boolean default true) returns jsonb
language plpgsql as $$
declare
    bindings uuid[];
    candidates uuid[];
    runs uuid[];
    dispatches uuid[];
    retirement_id uuid := gen_random_uuid();
    catalog_keys text[];
    model_count integer;
    shared_users text;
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
    select count(*) into model_count from modeling_model_spec where tenant_id=p_tenant and import_reset_id is null and id=any(p_models);
    if model_count <> (select count(distinct id) from unnest(p_models) id) then
        raise exception 'MODEL_SPEC_DELETE_SCOPE_CHANGED';
    end if;
    if exists (
        select 1 from modeling_model_spec s where s.tenant_id=p_tenant and s.import_reset_id is null and not(s.id=any(p_models)) and (
            exists(select 1 from jsonb_array_elements(coalesce(s.depends_on,'[]'::jsonb)) ref
                where ref->>'modelSpecId'=any(p_models::text[]))
            or exists(select 1 from jsonb_array_elements(coalesce(s.dimension_refs,'[]'::jsonb)) ref
                where ref->>'modelSpecId'=any(p_models::text[])))
        union all
        select 1 from modeling_model_implementation impl where impl.tenant_id=p_tenant and impl.import_reset_id is null and not(impl.model_spec_id=any(p_models))
            and exists(select 1 from jsonb_array_elements(impl.inputs_json) input where input->>'modelSpecId'=any(p_models::text[]))
        union all
        select 1 from modeling_model_definition_input i
          join modeling_model_spec owner on owner.id=i.owner_model_id and owner.tenant_id=i.tenant_id and owner.import_reset_id is null
         where i.tenant_id=p_tenant and i.publication_id=(
             select head_after_id from modeling_model_definition_event h where h.tenant_id=i.tenant_id
              and h.model_spec_id=i.owner_model_id order by h.event_order desc limit 1)
            and i.upstream_model_id=any(p_models) and not(i.owner_model_id=any(p_models))
        union all
        select 1 from modeling_lineage_edge e join modeling_model_spec s on s.id=e.to_model_spec_id
            where s.tenant_id=p_tenant and s.import_reset_id is null and e.from_model_spec_id=any(p_models) and not(s.id=any(p_models))
    ) then raise exception 'MODEL_SPEC_DELETE_REFERENCED'; end if;

    -- An import stores STG/ephemeral SQL used by several models on one of them only; the others compile it into
    -- their own SQL from that holder. Deleting the holder alone would leave them unable to build or run.
    -- Only model nodes count: platform macro copies stored with an import are supplied by the platform itself.
    with recursive held as (
        select a.plan_id, a.project_key, a.dbt_unique_id
          from modeling_dbt_artifact a join modeling_model_spec s on s.id=a.model_spec_id and s.tenant_id=p_tenant
         where a.model_spec_id=any(p_models) and a.artifact_type='SQL' and a.node_kind in ('STG','EPHEMERAL')
           and a.status in ('COMPILED','IMPORTED') and a.dbt_unique_id like 'model.%'
        except
        select a.plan_id, a.project_key, a.dbt_unique_id
          from modeling_dbt_artifact a join modeling_model_spec s on s.id=a.model_spec_id and s.tenant_id=p_tenant
         where s.import_reset_id is null and not(a.model_spec_id=any(p_models)) and a.artifact_type='SQL' and a.node_kind in ('STG','EPHEMERAL')
           and a.status in ('COMPILED','IMPORTED') and a.dbt_unique_id like 'model.%'
    ), uses(consumer, plan_id, project_key, node) as (
        -- Each remaining model's current revision, then what the technical nodes it reads read in turn.
        select d.model_spec_id, d.plan_id, d.project_key, elem.value
          from modeling_dbt_artifact d
          join modeling_model_spec s on s.id=d.model_spec_id and s.tenant_id=p_tenant and s.revision=d.revision
          cross join lateral jsonb_array_elements_text(
              case when d.content is json array then d.content::jsonb else '[]'::jsonb end) elem(value)
         where s.import_reset_id is null and not(d.model_spec_id=any(p_models)) and d.artifact_type='DEPENDENCY' and d.node_kind='MODEL'
           and d.status in ('COMPILED','IMPORTED')
        union
        select u.consumer, u.plan_id, u.project_key, elem.value
          from uses u
          join modeling_dbt_artifact t on t.plan_id=u.plan_id and t.project_key is not distinct from u.project_key
           and t.dbt_unique_id=u.node and t.artifact_type='DEPENDENCY' and t.node_kind in ('STG','EPHEMERAL')
           and t.status in ('COMPILED','IMPORTED')
          join modeling_model_spec holder on holder.id=t.model_spec_id and holder.tenant_id=p_tenant and holder.import_reset_id is null
          cross join lateral jsonb_array_elements_text(
              case when t.content is json array then t.content::jsonb else '[]'::jsonb end) elem(value)
    )
    select string_agg(pair, '、' order by pair) into shared_users from (
        select distinct regexp_replace(u.node, '^.*\.', '') || ' ← ' || coalesce(c.name, c.id::text) as pair
          from uses u
          join held h on h.plan_id=u.plan_id and h.project_key is not distinct from u.project_key and h.dbt_unique_id=u.node
          join modeling_model_spec c on c.id=u.consumer
    ) pairs;
    if shared_users is not null then
        raise exception 'MODEL_SPEC_DELETE_REFERENCED: %', shared_users;
    end if;

    -- A pending task can still own a leaf view that is absent from the imported member rows.
    if exists (select 1 from modeling_pending_binding_view_candidate
        where tenant_id=p_tenant and model_spec_id=any(p_models)) then
        raise exception 'MODEL_SPEC_DELETE_TASK_SCOPE_PENDING';
    end if;

    select coalesce(array_agg(distinct binding_id),'{}'::uuid[]) into bindings
        from modeling_execution_binding_member where tenant_id=p_tenant and model_spec_id=any(p_models);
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
    select coalesce(array_agg(distinct pipeline_run_group_id),'{}'::uuid[]) into dispatches
        from modeling_pipeline_run where id=any(runs);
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

    insert into modeling_deleted_model_notice(model_spec_id,tenant_id)
        select id,tenant_id from modeling_model_spec where tenant_id=p_tenant and id=any(p_models)
        on conflict(model_spec_id) do nothing;
    update modeling_model_implementation set import_reset_id=retirement_id, status='INACTIVE', last_modified_date=current_timestamp
     where tenant_id=p_tenant and model_spec_id=any(p_models);
    update modeling_model_spec set import_reset_id=retirement_id,last_modified_date=current_timestamp
     where tenant_id=p_tenant and id=any(p_models);
    delete from modeling_lineage_edge where from_model_spec_id=any(p_models) or to_model_spec_id=any(p_models);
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
    return jsonb_build_object('modelCount',model_count,'taskCount',cardinality(bindings),'runCount',cardinality(runs));
end;
$$;
