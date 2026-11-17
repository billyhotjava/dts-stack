-- Operator-only READ-ONLY upgrade preflight. The one-off model read is not a runtime service dependency.
-- Do not substitute this report for the verified full database/DAG backup or environment-specific deployment approval.
begin transaction isolation level repeatable read read only;
-- Upgrade-only inspection of saved model bindings; no cross-service column/foreign key is created.
select 'invalid_model_bindings' as section,count(*) from ingestion_task t
 where nullif(t.destination_config#>>'{modelTarget,modelSpecId}','') is not null
 and not exists(select 1 from modeling_model_spec m where m.id::text=t.destination_config#>>'{modelTarget,modelSpecId}');
select 'archived_ingestion_scope' as section,m.tenant_id,count(distinct t.id) as tasks,count(distinct e.id) as executions
 from ingestion_task t join modeling_model_spec m on m.id::text=t.destination_config#>>'{modelTarget,modelSpecId}'
 left join ingestion_execution e on e.task_id=t.id where m.status='ARCHIVED' group by m.tenant_id;
select t.id,t.name,t.status,t.airflow_enabled,t.airflow_dag_id,
 count(e.id) filter(where lower(e.status) in ('running','preparing','queued','cancel_requested')) as unfinished_executions
 from ingestion_task t join modeling_model_spec m on m.id::text=t.destination_config#>>'{modelTarget,modelSpecId}'
 left join ingestion_execution e on e.task_id=t.id where m.status='ARCHIVED'
 group by t.id,t.name,t.status,t.airflow_enabled,t.airflow_dag_id order by t.id;
select 'unfinished_ingestion_rollback' as section,o.task_id,o.status from ingestion_rollback_operation o
 join ingestion_task t on t.id=o.task_id join modeling_model_spec m on m.id::text=t.destination_config#>>'{modelTarget,modelSpecId}'
 where m.status='ARCHIVED' and o.status not in ('COMPLETED','ABORTED','RESTORED');
rollback;
