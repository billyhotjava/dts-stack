-- Legacy releases pin their revisions in the deployed snapshot, not in the binding entry columns.
WITH evidence AS (
    SELECT DISTINCT e.id AS entry_id, e.binding_id, e.model_spec_id,
           CASE
               WHEN o.data_source_id IS NOT NULL THEN o.data_source_id
               WHEN lower(o.adapter)='postgres'
                AND b.execution_target_key=nullif(current_setting('dts.s17_legacy_target_key',true),'')
                AND o.database_name=nullif(current_setting('dts.writer_database',true),'')
                AND o.schema_name=nullif(current_setting('dts.writer_schema',true),'')
               THEN nullif(current_setting('dts.writer_source',true),'')::uuid
           END AS data_source_id,
           nullif(btrim(o.database_name),'') AS database_name,
           nullif(btrim(o.schema_name),'') AS schema_name
      FROM modeling_plan_execution_binding_entry e
      JOIN modeling_plan_execution_binding b ON b.id=e.binding_id AND b.tenant_id=e.tenant_id
      JOIN modeling_execution_binding_dispatch_entry_snapshot s
        ON s.scope_checksum=b.desired_scope_checksum AND s.entry_id=e.id
       AND s.binding_id=b.id AND s.tenant_id=e.tenant_id AND s.plan_id=b.plan_id
       AND s.environment=b.environment AND s.execution_target_key=b.execution_target_key
       AND s.model_spec_id=e.model_spec_id AND s.target_identifier=e.target_identifier
       AND s.publication_kind='LEGACY_RELEASE' AND s.publication_id=e.published_release_id
      JOIN modeling_physical_relation_observation o
        ON o.tenant_id=s.tenant_id AND o.model_spec_id=s.model_spec_id
       AND o.model_revision=s.model_revision AND o.model_checksum=s.model_checksum
       AND o.implementation_revision=s.implementation_revision AND o.implementation_checksum=s.implementation_checksum
       AND o.identifier=s.target_identifier AND o.verified AND o.relation_exists
      LEFT JOIN modeling_model_release_candidate c
        ON c.id=o.release_candidate_id AND c.tenant_id=s.tenant_id AND c.plan_id=s.plan_id
      LEFT JOIN modeling_plan_execution_binding ob
        ON ob.id=o.execution_binding_id AND ob.tenant_id=s.tenant_id AND ob.plan_id=s.plan_id
     WHERE nullif(to_jsonb(e)->>'writer_source','') IS NULL
       AND coalesce(c.environment,ob.environment)=s.environment
       AND coalesce(c.execution_target_key,ob.execution_target_key)=s.execution_target_key
)
SELECT entry_id,binding_id,model_spec_id,data_source_id,database_name,schema_name
  FROM (
       SELECT evidence.*, count(*) OVER (PARTITION BY entry_id) AS coordinate_count
         FROM evidence
  ) candidates
 WHERE coordinate_count=1 AND num_nulls(data_source_id,database_name,schema_name)=0
