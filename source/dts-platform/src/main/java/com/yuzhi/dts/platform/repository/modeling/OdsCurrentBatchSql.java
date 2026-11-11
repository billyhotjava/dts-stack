package com.yuzhi.dts.platform.repository.modeling;

/** Correlates the latest sealed batch to this exact registered physical target (alias t). */
final class OdsCurrentBatchSql {
    private OdsCurrentBatchSql() {}
    static final String LATEST = """
        select e.id,e.task_revision_id,e.effective_config_checksum,e.status,e.rows_read,e.rows_written,e.rows_failed,e.end_time,
               r.effective_config_checksum as revision_checksum,
               r.runtime_snapshot is not null and r.runtime_snapshot_iv is not null as sealed,
               r.task_snapshot->>'syncMode' as sync_mode,
               r.task_snapshot#>'{destinationConfig,modelTarget}' as binding
          from ingestion_execution e join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
         where r.task_snapshot#>>'{destinationConfig,modelTarget,modelSpecId}'=t.model_spec_id::text
           and r.task_snapshot#>>'{destinationConfig,modelTarget,physicalVersion}'=t.physical_version::text
           and r.task_snapshot#>>'{destinationConfig,modelTarget,objectId}'=t.object_id::text
           and r.task_snapshot#>>'{destinationConfig,modelTarget,dataSourceId}'=t.data_source_id::text
           and r.task_snapshot#>>'{destinationConfig,modelTarget,databaseName}'=t.database_name
           and r.task_snapshot#>>'{destinationConfig,modelTarget,schemaName}'=t.schema_name
           and r.task_snapshot#>>'{destinationConfig,modelTarget,tableName}'=t.identifier
         order by e.id desc limit 1
        """;
    static final String RECEIPTED = """
        batch.sealed and batch.effective_config_checksum=batch.revision_checksum
        and lower(batch.status)='success' and lower(batch.sync_mode)='full_refresh'
        and batch.end_time is not null and batch.rows_written>=0 and batch.rows_read=batch.rows_written
        and coalesce(batch.rows_failed,0)=0
        and exists(select 1 from modeling_ods_ingestion_evidence proof
            where proof.target_id=t.id and proof.physical_version=t.physical_version and proof.object_id=t.object_id
              and proof.execution_id=batch.id and proof.task_revision_id=batch.task_revision_id
              and proof.effective_checksum=batch.effective_config_checksum)
        """;
}
