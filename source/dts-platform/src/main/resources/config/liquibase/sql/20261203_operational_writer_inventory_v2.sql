-- The same SELECT runs on the previous release during the read-only upgrade check.
-- Missing JSON fields on pre-upgrade rows are NULL.
WITH heads AS (
    SELECT i.model_spec_id, i.tenant_id, i.implementation_revision, i.current_implementation_checksum checksum,
           coalesce((select nullif(trim(v #>> '{config,visualImplementation,settings,targetPhysicalName}'),'')
                      from jsonb_array_elements(i.inputs_json) with ordinality a(v,n)
                     where nullif(trim(v #>> '{config,visualImplementation,settings,targetPhysicalName}'),'') is not null
                     order by n desc limit 1), nullif(trim(i.settings_json->>'targetPhysicalName'),''),
                    substring(i.dbt_unique_id from '[^.]+$')) identifier,
           coalesce(to_jsonb(i)->>'writer_source',nullif(current_setting('dts.writer_source',true),''))::uuid data_source_id,
           coalesce(to_jsonb(i)->>'writer_database',nullif(current_setting('dts.writer_database',true),'')) database_name,
           coalesce(to_jsonb(i)->>'writer_schema',nullif(current_setting('dts.writer_schema',true),'')) schema_name
      FROM modeling_model_implementation i
     WHERE i.import_reset_id IS NULL AND i.status='ACTIVE' AND lower(i.materialization)<>'ephemeral'
), members AS (
    SELECT m.model_spec_id,m.tenant_id,m.implementation_revision,m.implementation_checksum,m.target_identifier,m.binding_id,
           to_jsonb(m)->>'writer_source' source,to_jsonb(m)->>'writer_database' db,to_jsonb(m)->>'writer_schema' ns
      FROM modeling_plan_execution_binding_entry m
    UNION ALL
    SELECT m.model_spec_id,m.tenant_id,m.implementation_revision,m.implementation_checksum,m.target_identifier,m.binding_id,
           to_jsonb(m)->>'writer_source',to_jsonb(m)->>'writer_database',to_jsonb(m)->>'writer_schema'
      FROM modeling_plan_execution_binding_view m
), pinned AS (
    SELECT m.model_spec_id,m.tenant_id,m.implementation_revision,m.implementation_checksum checksum,m.target_identifier identifier,
           b.environment,b.execution_target_key,'DEPLOYMENT' kind,b.id owner_id,m.source::uuid,m.db,m.ns
      FROM members m JOIN modeling_plan_execution_binding b ON b.id=m.binding_id
    UNION ALL
    -- For operational runs p.target is the dbt profile target (for example dev).
    -- scope_checksum identifies the deployed model snapshot even after the binding is updated.
    SELECT p.model_spec_id,p.tenant_id,p.implementation_revision,p.implementation_checksum,
           CASE WHEN p.run_purpose='OPERATIONAL_RUN' THEN s.target_identifier ELSE p.target END,
           p.environment,coalesce(c.execution_target_key,b.execution_target_key),'RUN',p.id,
           coalesce(to_jsonb(p)->>'writer_source',to_jsonb(e)->>'writer_source')::uuid,
           coalesce(to_jsonb(p)->>'writer_database',to_jsonb(e)->>'writer_database'),
           coalesce(to_jsonb(p)->>'writer_schema',to_jsonb(e)->>'writer_schema')
      FROM modeling_pipeline_run p
      LEFT JOIN modeling_model_release_candidate c ON c.id=p.release_candidate_id
      LEFT JOIN modeling_plan_execution_binding b ON b.id=p.execution_binding_id
      LEFT JOIN modeling_execution_binding_dispatch_entry_snapshot s
        ON p.run_purpose='OPERATIONAL_RUN' AND s.tenant_id=p.tenant_id AND s.plan_id=p.plan_id
       AND s.binding_id=p.execution_binding_id AND s.scope_checksum=p.scope_checksum AND s.model_spec_id=p.model_spec_id
       AND s.model_revision=p.model_revision AND s.model_checksum=p.model_checksum
       AND s.implementation_revision=p.implementation_revision AND s.implementation_checksum=p.implementation_checksum
       AND s.environment=p.environment AND s.execution_target_key=b.execution_target_key
      LEFT JOIN modeling_plan_execution_binding_entry e
        ON s.scope_checksum=b.desired_scope_checksum AND e.id=s.entry_id AND e.tenant_id=s.tenant_id
       AND e.binding_id=s.binding_id AND e.model_spec_id=s.model_spec_id
       AND e.target_identifier=s.target_identifier
     WHERE p.operational_active_claim_key IS NOT NULL OR p.status IN ('PENDING','CLAIMED','QUEUED','SUBMITTED','RUNNING','UNKNOWN','CANCEL_REQUESTED','DBT_RUNNING')
), observations AS (
    SELECT DISTINCT o.model_spec_id,o.implementation_revision,o.implementation_checksum,o.identifier,
           coalesce(c.environment,b.environment) environment,
           coalesce(c.execution_target_key,b.execution_target_key) execution_target_key,
           o.data_source_id,o.database_name,o.schema_name
      FROM modeling_physical_relation_observation o
      LEFT JOIN modeling_model_release_candidate c ON c.id=o.release_candidate_id
      LEFT JOIN modeling_plan_execution_binding b ON b.id=o.execution_binding_id
     WHERE o.verified AND o.relation_exists AND o.data_source_id IS NOT NULL
       AND (c.id IS NOT NULL OR b.id IS NOT NULL)
)
SELECT model_spec_id,tenant_id,'DRAFT' kind,model_spec_id owner_id,identifier,data_source_id,database_name,schema_name FROM heads
UNION ALL
SELECT p.model_spec_id,p.tenant_id,p.kind,p.owner_id,p.identifier,
       coalesce(p.source,o.data_source_id,h.data_source_id),coalesce(p.db,o.database_name,h.database_name),coalesce(p.ns,o.schema_name,h.schema_name)
  FROM pinned p LEFT JOIN observations o ON p.source IS NULL AND o.model_spec_id=p.model_spec_id AND o.identifier=p.identifier
   AND o.implementation_revision=p.implementation_revision AND o.implementation_checksum=p.checksum
   AND o.environment=p.environment AND o.execution_target_key=p.execution_target_key
  LEFT JOIN heads h ON h.model_spec_id=p.model_spec_id AND h.identifier=p.identifier
   AND h.implementation_revision=p.implementation_revision AND h.checksum=p.checksum
UNION ALL
SELECT model_spec_id,tenant_id,'ODS',id,identifier,data_source_id,database_name,schema_name FROM modeling_ods_target
