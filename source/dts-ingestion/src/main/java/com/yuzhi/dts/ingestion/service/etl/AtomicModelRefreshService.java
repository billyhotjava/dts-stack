package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Commits a complete staged batch while retaining target identity and the last valid data. */
@Service
public class AtomicModelRefreshService {
    private final IngestionSourceResolver sources;
    private final JdbcMetadataService metadata;
    private final PlatformInfraClient platform;
    private final JdbcTemplate ledger;

    public AtomicModelRefreshService(IngestionSourceResolver sources,JdbcMetadataService metadata,
        PlatformInfraClient platform,JdbcTemplate ledger) {
        this.sources=sources; this.metadata=metadata; this.platform=platform; this.ledger=ledger;
    }
    /** Addax inspects writer metadata before running preSql, so its scratch table must already exist. */
    public void prepare(IngestionTask task, IngestionExecution execution) throws Exception {
        if (!AtomicModelRefreshPlan.required(task)) return;
        var binding = task.getDestinationConfig().path("modelTarget");
        platform.validateModelIngestionTarget(binding);
        var info = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
        try (Connection connection = metadata.openConnection(info); var sql = connection.createStatement()) {
            if (!connection.getCatalog().equals(binding.path("databaseName").asText()))
                throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
            sql.setQueryTimeout(10);
            sql.execute(AtomicModelRefreshPlan.preparationSql(java.util.Map.of(
                "schemaName", binding.path("schemaName").asText(), "tableName", binding.path("tableName").asText(),
                "modelSpecId", binding.path("modelSpecId").asText(), "physicalVersion", binding.path("physicalVersion").asText()),
                execution.getId()));
        }
    }

    @org.springframework.transaction.annotation.Transactional
    public void commit(IngestionTask task,IngestionExecution execution) throws Exception {
        if(!AtomicModelRefreshPlan.required(task)) return;
        if(execution.getRowsRead()==null || execution.getRowsWritten()==null || execution.getRowsFailed()==null
            || execution.getRowsFailed()!=0 || execution.getRowsWritten()<0
            || !execution.getRowsRead().equals(execution.getRowsWritten()))
            throw new IllegalStateException("MODEL_REFRESH_INCOMPLETE_BATCH：接入行数未完整核对，原数据已保留");
        String status = ledger.queryForObject("select status from ingestion_execution where id=? for update", String.class, execution.getId());
        if (!"running".equalsIgnoreCase(status))
            throw new IllegalStateException("MODEL_REFRESH_EXECUTION_NOT_RUNNING");
        JsonNode binding=task.getDestinationConfig().path("modelTarget");
        platform.validateModelIngestionTarget(binding);
        var connectionInfo=sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
        try(Connection connection=metadata.openConnection(connectionInfo)) {
            connection.setAutoCommit(false);
            boolean committed=false;
            try {
                replace(connection,task,binding,execution);
                connection.commit();
                committed=true;
            } finally {
                if(!committed) connection.rollback();
            }
        }
    }
    /** Called only after terminal metadata commits; a failed cleanup leaves an identifiable temporary table. */
    public void cleanup(IngestionTask task, Long executionId) throws Exception {
        var binding = task.getDestinationConfig().path("modelTarget");
        var info = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
        try (Connection connection = metadata.openConnection(info); var sql = connection.createStatement()) {
            sql.setQueryTimeout(10);
            if (!connection.getCatalog().equals(binding.path("databaseName").asText()))
                throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
            String stage = AtomicModelRefreshPlan.quote(binding.path("schemaName").asText()) + "."
                + AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(executionId));
            try (var query = connection.prepareStatement("select to_regclass(?) is not null")) {
                query.setString(1, stage);
                try (var row = query.executeQuery()) { row.next(); if (!row.getBoolean(1)) return; }
            }
            requireStageOwner(connection, stage, binding, executionId);
            sql.executeUpdate("DROP TABLE IF EXISTS " + AtomicModelRefreshPlan.quote(binding.path("schemaName").asText())
                + "." + AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(executionId)));
        }
    }

    private static boolean requireStageOwner(Connection connection, String stage, JsonNode binding, Long executionId) throws SQLException {
        try (var query = connection.prepareStatement("select obj_description(to_regclass(?),'pg_class')")) {
            query.setString(1, stage);
            try (var row = query.executeQuery()) {
                String expected = AtomicModelRefreshPlan.marker(binding.path("modelSpecId").asText(), binding.path("physicalVersion").asText(), executionId);
                if (!row.next()) throw new IllegalStateException("MODEL_REFRESH_STAGE_COLLISION");
                String marker = row.getString(1);
                if (expected.equals(marker)) return false;
                if ((expected + ":committed").equals(marker)) return true;
                throw new IllegalStateException("MODEL_REFRESH_STAGE_COLLISION");
            }
        }
    }

    /** Explicit source IDs must not make the next default-generated key collide after replacement. */
    private static void advanceOwnedSequences(Connection connection, String target) throws SQLException {
        try (var query = connection.prepareStatement("""
            select a.attname,pg_get_serial_sequence(?,a.attname) as sequence_name
              from pg_attribute a where a.attrelid=?::regclass and a.attnum>0 and not a.attisdropped
                and (a.attidentity<>'' or a.atthasdef)
            """)) {
            query.setString(1,target);query.setString(2,target);
            try (var columns=query.executeQuery();var sql=connection.createStatement()) {
                while(columns.next()) {
                    String sequence=columns.getString("sequence_name");
                    if(sequence==null) continue;
                    Long maximum;
                    try(var rows=sql.executeQuery("select max("+AtomicModelRefreshPlan.quote(columns.getString("attname"))+") from "+target)) {
                        rows.next();maximum=rows.getObject(1,Long.class);
                    }
                    if(maximum==null) continue;
                    long last;
                    try(var rows=sql.executeQuery("select last_value from "+sequence)){rows.next();last=rows.getLong(1);}
                    if(maximum>=last) try(var advance=connection.prepareStatement("select setval(?::regclass,?,true)")) {
                        advance.setString(1,sequence);advance.setLong(2,maximum);advance.execute();
                    }
                }
            }
        }
    }

    private void replace(Connection connection,IngestionTask task,JsonNode binding,IngestionExecution execution) throws SQLException {
        ModelFileBatch fileBatch=ModelFileBatch.of(task,execution);
        String schema=binding.path("schemaName").asText(),table=binding.path("tableName").asText();
        if(!connection.getCatalog().equals(binding.path("databaseName").asText()))
            throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
        String target=AtomicModelRefreshPlan.quote(schema)+"."+AtomicModelRefreshPlan.quote(table);
        String stage=AtomicModelRefreshPlan.quote(schema)+"."+AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(execution.getId()));
        try(var sql=connection.createStatement()) {
            sql.execute("SET LOCAL lock_timeout='5s'");
            sql.execute("SET LOCAL statement_timeout='60s'");
            sql.execute("LOCK TABLE "+target+" IN SHARE ROW EXCLUSIVE MODE");
            try(var query=connection.prepareStatement("select c.oid::bigint from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname=? and c.relname=? and c.relkind='r'")) {
                query.setString(1,schema);query.setString(2,table);
                try(var row=query.executeQuery()) {
                    if(!row.next() || row.getLong(1)!=binding.path("objectId").asLong(-1))
                        throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
                }
            }
            Long newer=ledger.queryForObject("""
                select max(e.id) from ingestion_execution e join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
                 where r.task_snapshot#>>'{destinationConfig,modelTarget,modelSpecId}'=?
                   and r.task_snapshot#>>'{destinationConfig,modelTarget,physicalVersion}'=?
                   and r.task_snapshot#>>'{destinationConfig,modelTarget,objectId}'=?
                   and (cast(? as bigint) is null or e.task_id=cast(? as bigint))
                """,Long.class,binding.path("modelSpecId").asText(),binding.path("physicalVersion").asText(),binding.path("objectId").asText(),
                fileBatch==null?null:task.getId(),fileBatch==null?null:task.getId());
            if(newer==null || newer>execution.getId()) throw new IllegalStateException("MODEL_REFRESH_SUPERSEDED：已有更新接入批次，本批次未替换原数据");
            if (requireStageOwner(connection,stage,binding,execution.getId())) return;
            try(var rows=sql.executeQuery("select count(*) from "+stage)) {
                rows.next();
                if(rows.getLong(1)!=execution.getRowsWritten()) throw new IllegalStateException("MODEL_REFRESH_ROW_COUNT_MISMATCH：暂存行数不一致，原数据已保留");
            }
            var columns=new ArrayList<String>();
            var columnTypes=new java.util.LinkedHashMap<String,String>();
            try(var query=connection.prepareStatement("""
                select a.attname,format_type(a.atttypid,a.atttypmod) as column_type from pg_attribute a join pg_class c on c.oid=a.attrelid
                 join pg_namespace n on n.oid=c.relnamespace
                 where n.nspname=? and c.relname=? and a.attnum>0 and not a.attisdropped and a.attgenerated=''
                 order by a.attnum
                """)) {
                query.setString(1,schema); query.setString(2,table);
                try(var rows=query.executeQuery()){while(rows.next()) {
                    columns.add(AtomicModelRefreshPlan.quote(rows.getString(1)));
                    columnTypes.put(rows.getString(1),rows.getString(2));
                }}
            }
            if(columns.isEmpty()) throw new IllegalStateException("MODEL_REFRESH_COLUMNS_MISSING");
            String projection=String.join(",",columns);
            int inserted;
            if(fileBatch!=null) {
                inserted=fileBatch.write(connection,target,stage,columnTypes);
            } else {
                sql.executeUpdate("DELETE FROM "+target);
                inserted=sql.executeUpdate("INSERT INTO "+target+" ("+projection+") OVERRIDING SYSTEM VALUE SELECT "+projection+" FROM "+stage);
            }
            if(inserted!=execution.getRowsWritten()) throw new IllegalStateException("MODEL_REFRESH_ROW_COUNT_MISMATCH");
            advanceOwnedSequences(connection,target);
            String marker = AtomicModelRefreshPlan.marker(binding.path("modelSpecId").asText(), binding.path("physicalVersion").asText(), execution.getId());
            sql.executeUpdate("COMMENT ON TABLE " + stage + " IS '" + marker + ":committed'");
        }
    }
}
