create view ingestion_model_task_cleanup_scope as
        select t.id as task_id,lower(t.destination_config#>>'{modelTarget,modelSpecId}') as model_ref,
            array(select distinct dag from (
                select t.airflow_dag_id dag
                union all select r.previous_airflow_dag_id from ingestion_task_revision r where r.task_id=t.id
                union all select regexp_replace(regexp_replace(r.published_dag_path,'^.*/',''),'\.py$','') from ingestion_task_revision r where r.task_id=t.id
                union all select e.airflow_dag_id from ingestion_execution e where e.task_id=t.id
                union all select e.submission_dag_id from ingestion_execution e where e.task_id=t.id
                union all select regexp_replace(regexp_replace(file->>'path','^.*/',''),'\.py$','')
                    from ingestion_execution e cross join lateral jsonb_array_elements(coalesce(e.runtime_artifacts->'files','[]'::jsonb)) file
                    where e.task_id=t.id and file->>'kind'='dag'
            ) dags where nullif(btrim(dag),'') is not null) as dag_ids,
            array(select t.addax_job_path where nullif(btrim(t.addax_job_path),'') is not null) as job_paths,
            coalesce((select jsonb_agg(e.runtime_artifacts) from ingestion_execution e
                where e.task_id=t.id and e.runtime_artifacts is not null),'[]'::jsonb) as runtime_manifests,
            coalesce((select jsonb_agg(e.runtime_control_snapshot) from ingestion_execution e
                where e.task_id=t.id and e.runtime_control_snapshot is not null and e.artifacts_cleaned_at is null),'[]'::jsonb) as runtime_controls
 from ingestion_task t;

-- Ingestion owns task deletion. Runtime callers wait for idle writers; the one-off upgrade is explicitly forced.
create function ingestion_delete_model_tasks(p_models text[],p_force boolean default false) returns jsonb
language plpgsql as $$
declare tasks bigint[]; executions integer;
begin
    perform id from ingestion_task where lower(destination_config#>>'{modelTarget,modelSpecId}')=any(p_models)
        order by id for update;
    select coalesce(array_agg(id),'{}'::bigint[]) into tasks from ingestion_task
        where lower(destination_config#>>'{modelTarget,modelSpecId}')=any(p_models);
    if not p_force and (
        exists(select 1 from ingestion_execution where task_id=any(tasks)
            and coalesce(lower(status),'') not in ('success','failed','cancelled','canceled','skipped'))
        or exists(select 1 from ingestion_rollback_operation where task_id=any(tasks)
            and status not in ('COMPLETED','ABORTED','RESTORED'))
    ) then return jsonb_build_object('taskCount',0,'executionCount',0,'waiting',true); end if;
    select count(*) into executions from ingestion_execution where task_id=any(tasks);
    insert into ingestion_deleted_task_artifact(task_id,model_ref,dag_ids,job_paths,runtime_manifests,runtime_controls)
        select task_id,model_ref,dag_ids,job_paths,runtime_manifests,runtime_controls
        from ingestion_model_task_cleanup_scope where task_id=any(tasks)
        on conflict(task_id) do nothing;
    delete from ingestion_schema_snapshot where task_id=any(tasks)
        or ingestion_execution_id in (select id from ingestion_execution where task_id=any(tasks));
    delete from ingestion_incremental_audit where task_id=any(tasks);
    delete from ingestion_incremental_state where task_id=any(tasks);
    delete from ingestion_realtime_status where task_id=any(tasks);
    delete from staging_table_metadata where task_id=any(tasks);
    delete from ingestion_task_change_log where task_id=any(tasks);
    delete from ingestion_task_legacy_dbt_selector_archive where task_id=any(tasks);
    delete from ingestion_execution where task_id=any(tasks);
    -- Declared cascades remove task revisions, history sync, execution-lineage delivery and secret-migration state.
    -- Immutable security/rollback audit journals remain. Catalog delivery receipts are removed by their owner API.
    delete from ingestion_task where id=any(tasks);
    return jsonb_build_object('taskCount',cardinality(tasks),'executionCount',executions,'waiting',false);
end;
$$;
