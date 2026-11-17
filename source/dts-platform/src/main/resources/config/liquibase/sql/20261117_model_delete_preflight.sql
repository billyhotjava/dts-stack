-- READ-ONLY preflight for the 20261117_04 upgrade. Run against the exact database to be upgraded.
-- This is not a backup. Do not deploy the destructive changeset before verified DB/DAG backups and operator approval.
begin transaction isolation level repeatable read read only;
select 'model_status' as section,tenant_id,status,count(*) from modeling_model_spec group by tenant_id,status order by 2,3;
select 'archived_scope' as section,m.tenant_id,count(distinct m.id) as models,count(distinct r.id) as runs
 from modeling_model_spec m left join modeling_pipeline_run r on r.model_spec_id=m.id and r.tenant_id=m.tenant_id
 where m.status='ARCHIVED' group by m.tenant_id;
select distinct b.tenant_id,b.id as binding_id,b.dag_id,b.airflow_paused
 from modeling_plan_execution_binding b join modeling_plan_execution_binding_entry e on e.binding_id=b.id and e.tenant_id=b.tenant_id
 join modeling_model_spec m on m.id=e.model_spec_id and m.tenant_id=e.tenant_id where m.status='ARCHIVED' order by 1,2;
select m.tenant_id,count(*) as derived_query_datasets from query_dataset_asset q
 join modeling_model_spec m on m.id=q.source_model_spec_id where m.status='ARCHIVED' group by m.tenant_id;
select i.tenant_id,i.owner_model_id,i.upstream_model_id as archived_upstream
 from modeling_model_definition_input i join modeling_model_spec upstream on upstream.id=i.upstream_model_id
 join modeling_model_spec owner on owner.id=i.owner_model_id
 where upstream.status='ARCHIVED' and owner.status<>'ARCHIVED';
select 'unfinished_model_run' as section,r.id,r.status,r.operational_active_claim_key from modeling_pipeline_run r
 where (r.operational_active_claim_key is not null or r.status in ('PENDING','CLAIMED','QUEUED','SUBMITTED','RUNNING','UNKNOWN','CANCEL_REQUESTED')) and (
 exists(select 1 from modeling_model_spec m where m.id=r.model_spec_id and m.status='ARCHIVED') or
 exists(select 1 from modeling_plan_execution_binding_entry e join modeling_model_spec m on m.id=e.model_spec_id
  where e.binding_id=r.execution_binding_id and m.status='ARCHIVED'));
rollback;
