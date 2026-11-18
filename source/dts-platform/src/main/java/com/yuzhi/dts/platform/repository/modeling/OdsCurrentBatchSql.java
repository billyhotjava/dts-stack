package com.yuzhi.dts.platform.repository.modeling;

/** Correlates the latest sealed batch to this exact registered physical target (alias t). */
final class OdsCurrentBatchSql {
    private OdsCurrentBatchSql() {}
    static final String LATEST = """
        select batch.*
          from jsonb_to_recordset(cast(:observations as jsonb)) fact("scopeId" uuid,physical jsonb)
          cross join lateral jsonb_to_record(fact.physical) batch(id bigint,task_revision_id bigint,
              effective_config_checksum text,status text,rows_read bigint,rows_written bigint,rows_failed bigint,
              end_time timestamptz,revision_checksum text,sealed boolean,sync_mode text,binding jsonb)
         where fact."scopeId"=t.id and batch.id is not null
        """;

    static com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient.ObservationScope scope(java.sql.ResultSet row)
        throws java.sql.SQLException {
        var target = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        target.put("modelSpecId",row.getString("model_spec_id"));
        target.put("physicalVersion",row.getString("physical_version"));
        target.put("objectId",row.getLong("object_id"));
        target.put("dataSourceId",row.getString("data_source_id"));
        target.put("databaseName",row.getString("database_name"));
        target.put("schemaName",row.getString("schema_name"));
        target.put("tableName",row.getString("identifier"));
        return new com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient.ObservationScope(
            row.getObject("id",java.util.UUID.class),row.getObject("model_spec_id",java.util.UUID.class),null,target);
    }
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
