package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    public AtomicModelRefreshService(IngestionSourceResolver sources,JdbcMetadataService metadata,
        PlatformInfraClient platform,JdbcTemplate ledger) {
        this.sources=sources; this.metadata=metadata; this.platform=platform; this.ledger=ledger;
    }
    /** Addax inspects writer metadata before running preSql, so its scratch table must already exist. */
    public void prepare(IngestionTask task, IngestionExecution execution) throws Exception {
        if (!AtomicModelRefreshPlan.required(task, execution)) return;
        var binding = binding(task, execution);
        if (ModelTargetGuard.isBound(task)) platform.validateModelIngestionTarget(binding);
        var info = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
        try (Connection connection = metadata.openConnection(info); var sql = connection.createStatement()) {
            if (!connection.getCatalog().equals(binding.path("databaseName").asText()))
                throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
            sql.setQueryTimeout(10);
            if (ModelFileBatch.of(task, execution) != null) {
                String target = AtomicModelRefreshPlan.quote(binding.path("schemaName").asText()) + "."
                    + AtomicModelRefreshPlan.quote(binding.path("tableName").asText());
                if (task.getSourceConfig() != null && task.getSourceConfig().path("_fileLanding").isObject()) FileScopeLedger.preflight(connection, target, task.getId(), FileBatchScope.of(task),
                    task.getSourceConfig().path("_fileHash").asText(null), execution.getEffectiveConfigChecksum());
            }
            var values = JSON.convertValue(binding, new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String,Object>>() {});
            sql.execute(ModelTargetGuard.isBound(task) ? AtomicModelRefreshPlan.preparationSql(values, execution.getId())
                : AtomicModelRefreshPlan.filePreparationSql(values, execution.getId()));
        }
    }


    public boolean requiresCommitRecovery(IngestionTask task) {
        return AtomicModelRefreshPlan.required(task) || ManagedFileTargetBinding.candidate(task);
    }

    public boolean managedFileCandidate(IngestionTask task) { return ManagedFileTargetBinding.candidate(task); }

    public boolean requiresCommitRecovery(IngestionTask task, IngestionExecution execution) {
        return AtomicModelRefreshPlan.required(task, execution);
    }

    public JsonNode managedFileBinding(IngestionExecution execution) {
        return ManagedFileTargetBinding.get(execution);
    }

    private JsonNode binding(IngestionTask task, IngestionExecution execution) {
        if (ModelTargetGuard.isBound(task)) {
            return resolveFrozenModelBinding(task, execution == null ? null : execution.getId());
        }
        JsonNode binding = ManagedFileTargetBinding.get(execution);
        if (binding == null) throw new IllegalStateException("FILE_TARGET_BINDING_REQUIRED");
        return binding;
    }

    private static String stageMarker(IngestionTask task, JsonNode binding, Long executionId) {
        return ModelTargetGuard.isBound(task)
            ? AtomicModelRefreshPlan.marker(binding.path("modelSpecId").asText(), binding.path("physicalVersion").asText(), executionId)
            : AtomicModelRefreshPlan.fileMarker(binding.path("bindingId").asText(), executionId);
    }

    public enum CommitState { COMMITTED, NOT_COMMITTED, UNKNOWN }
    public record CommitObservation(CommitState state, Long rowsWritten) {}

    /**
     * Target observation is used while the caller owns this execution's metadata lock.
     * The target/stage lock order matches replacement and drains an in-flight target
     * transaction before absence of a commit marker can be trusted.
     */
    public CommitObservation observeCommit(IngestionTask task, IngestionExecution execution) throws Exception {
        if (!AtomicModelRefreshPlan.required(task, execution)) throw new IllegalArgumentException("MODEL_REFRESH_REQUIRED");
        JsonNode binding = binding(task, execution);
        var info = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
        return observeCommit(info, binding, execution.getId(), stageMarker(task, binding, execution.getId()));
    }

    private CommitObservation observeCommit(JdbcMetadataService.JdbcConnectionInfo info, JsonNode binding, Long executionId, String expectedMarker)
        throws Exception {
        try (Connection connection = metadata.openConnection(info); var sql = connection.createStatement()) {
            if (!connection.getCatalog().equals(binding.path("databaseName").asText()))
                throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
            connection.setAutoCommit(false);
            sql.setQueryTimeout(10);
            sql.execute("SET LOCAL lock_timeout='5s'");
            sql.execute("SET LOCAL statement_timeout='10s'");
            String target = AtomicModelRefreshPlan.quote(binding.path("schemaName").asText()) + "."
                + AtomicModelRefreshPlan.quote(binding.path("tableName").asText());
            String stage = AtomicModelRefreshPlan.quote(binding.path("schemaName").asText()) + "."
                + AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(executionId));
            sql.execute("LOCK TABLE " + target + " IN SHARE ROW EXCLUSIVE MODE");
            boolean exists;
            try (var query = connection.prepareStatement("select to_regclass(?) is not null")) {
                query.setQueryTimeout(10);
                query.setString(1, stage);
                try (var row = query.executeQuery()) { row.next(); exists = row.getBoolean(1); }
            }
            CommitObservation observation;
            if (!exists) {
                observation = new CommitObservation(CommitState.UNKNOWN, null);
            } else {
                sql.execute("LOCK TABLE " + stage + " IN ACCESS EXCLUSIVE MODE");
                if (requireStageOwner(connection, stage, expectedMarker)) {
                    try (var row = sql.executeQuery("select count(*) from " + stage)) {
                        row.next();
                        observation = new CommitObservation(CommitState.COMMITTED, row.getLong(1));
                    }
                } else {
                    observation = new CommitObservation(CommitState.NOT_COMMITTED, null);
                }
            }
            connection.rollback(); // Read-only observation: release both locks before returning.
            return observation;
        }
    }

    // Domain rejections occur before publication or after the target transaction has rolled back.
    // The metadata caller can therefore persist their failure without a rollback-only marker.
    @org.springframework.transaction.annotation.Transactional(noRollbackFor = IllegalStateException.class)
    public void commit(IngestionTask task, IngestionExecution execution) throws Exception {
        if (!AtomicModelRefreshPlan.required(task, execution)) return;
        String status = ledger.queryForObject("select status from ingestion_execution where id=? for update", String.class, execution.getId());
        JsonNode binding = binding(task, execution);
        var connectionInfo = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
        CommitObservation observation = observeCommit(connectionInfo, binding, execution.getId(), stageMarker(task, binding, execution.getId()));
        if (observation.state() == CommitState.COMMITTED) {
            // The original target transaction already checked complete counts and zero rejected rows.
            // Recover that original attempt even if its log statistics or local status were lost.
            execution.setRowsRead(observation.rowsWritten());
            execution.setRowsWritten(observation.rowsWritten());
            execution.setRowsFailed(0L);
            return;
        }
        if (!"running".equalsIgnoreCase(status)) throw new IllegalStateException("MODEL_REFRESH_EXECUTION_NOT_RUNNING");
        if (observation.state() == CommitState.UNKNOWN) throw new IllegalStateException("MODEL_REFRESH_COMMIT_UNCONFIRMED");
        if (execution.getRowsRead()==null || execution.getRowsWritten()==null || execution.getRowsFailed()==null
            || execution.getRowsFailed()!=0 || execution.getRowsWritten()<0
            || !execution.getRowsRead().equals(execution.getRowsWritten()))
            throw new IllegalStateException("MODEL_REFRESH_INCOMPLETE_BATCH：接入行数未完整核对，原数据已保留");
        JsonNode latestTarget = null;
        if (ModelTargetGuard.isBound(task)) {
            latestTarget = platform.resolveCurrentModelIngestionTarget(binding);
            if (latestTarget == null) {
                platform.validateModelIngestionTarget(binding);
            }
        }
        // Reuse the same resolved endpoint for observation and replacement.
        try (Connection connection = metadata.openConnection(connectionInfo)) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                replace(connection, task, binding, latestTarget, execution);
                connection.commit();
                committed = true;
            } finally {
                if (!committed) connection.rollback();
            }
        }
    }
    /** Called only after terminal metadata commits; a failed cleanup leaves an identifiable temporary table. */
    public void cleanup(IngestionTask task, Long executionId) throws Exception {
        JsonNode binding;
        if (ModelTargetGuard.isBound(task)) {
            binding = resolveFrozenModelBinding(task, executionId);
        } else {
            String tables = ledger.queryForObject("select target_tables::text from ingestion_execution where id=?", String.class, executionId);
            binding = ManagedFileTargetBinding.from(JSON.readTree(tables));
            if (binding == null) throw new IllegalStateException("FILE_TARGET_BINDING_REQUIRED");
        }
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
            requireStageOwner(connection, stage, stageMarker(task, binding, executionId));
            sql.executeUpdate("DROP TABLE IF EXISTS " + AtomicModelRefreshPlan.quote(binding.path("schemaName").asText())
                + "." + AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(executionId)));
        }
    }

    private JsonNode resolveFrozenModelBinding(IngestionTask task, Long executionId) {
        JsonNode current = task.getDestinationConfig().path("modelTarget");
        if (executionId != null) {
            try {
                java.util.List<String> snapshots = ledger.queryForList("""
                    select (r.task_snapshot #> '{destinationConfig,modelTarget}')::text
                      from ingestion_execution e
                      join ingestion_task_revision r on r.id = e.task_revision_id
                     where e.id = ?
                    """, String.class, executionId);
                if (!snapshots.isEmpty() && snapshots.getFirst() != null && !snapshots.getFirst().isBlank()) {
                    JsonNode frozen = JSON.readTree(snapshots.getFirst());
                    if (frozen != null && frozen.isObject()
                        && !java.util.Objects.equals(
                            frozen.path("physicalVersion").asText(null),
                            current.path("physicalVersion").asText(null))) {
                        return frozen;
                    }
                }
            } catch (Exception ignored) {
                // Fall back to task binding when revision ledger is absent in lightweight tests.
            }
        }
        return current;
    }

    private static boolean requireStageOwner(Connection connection, String stage, String expected) throws SQLException {
        try (var query = connection.prepareStatement("select obj_description(to_regclass(?),'pg_class')")) {
            query.setString(1, stage);
            try (var row = query.executeQuery()) {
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

    private void replace(Connection connection,IngestionTask task,JsonNode binding,JsonNode latestTarget,IngestionExecution execution) throws SQLException {
        ModelFileBatch fileBatch=ModelFileBatch.of(task,execution);
        FileBatchScope scope = fileBatch == null ? null : FileBatchScope.of(task);
        String schema=binding.path("schemaName").asText(),table=binding.path("tableName").asText();
        if(!connection.getCatalog().equals(binding.path("databaseName").asText()))
            throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
        String target=AtomicModelRefreshPlan.quote(schema)+"."+AtomicModelRefreshPlan.quote(table);
        String stage=AtomicModelRefreshPlan.quote(schema)+"."+AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(execution.getId()));
        try(var sql=connection.createStatement()) {
            sql.execute("SET LOCAL lock_timeout='5s'");
            sql.execute("SET LOCAL statement_timeout='60s'");
            sql.execute("LOCK TABLE "+target+" IN SHARE ROW EXCLUSIVE MODE");
            if (requireStageOwner(connection,stage,stageMarker(task,binding,execution.getId()))) return;
            long expectedOid = binding.path("objectId").asLong(-1);
            try(var query=connection.prepareStatement("select c.oid::bigint from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname=? and c.relname=? and c.relkind='r'")) {
                query.setString(1,schema);query.setString(2,table);
                try(var row=query.executeQuery()) {
                    if(!row.next() || row.getLong(1)!=expectedOid)
                        throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
                }
            }
            if (latestTarget != null && latestTarget.hasNonNull("objectId")
                && latestTarget.path("objectId").asLong(-1) != expectedOid) {
                throw new IllegalStateException("MODEL_INGESTION_TARGET_SCHEMA_CHANGED：目标表已在模型构建中替换，本次在途写入已中止并保留新表结构");
            }
            if (!ModelTargetGuard.isBound(task)
                && !binding.path("schemaFingerprint").asText().equals(ManagedFileTargetBinding.fingerprint(connection,target)))
                throw new IllegalStateException("FILE_TARGET_SCHEMA_CHANGED");
            String scopeWhere = scope == null ? "" : """
                 and btrim(r.task_snapshot#>>'{sourceConfig,_fileLanding,scopeCode}')=?
                 and btrim(r.task_snapshot#>>'{sourceConfig,_fileLanding,periodCode}')=?
                """;
            var parameters = new java.util.ArrayList<Object>();
            String latestSql;
            if (!ModelTargetGuard.isBound(task)) {
                latestSql = """
                    select e.id from ingestion_execution e
                     join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
                     where e.task_id=? and e.target_tables#>>'{0,fileWriteBinding,dataSourceId}'=?
                     and e.target_tables#>>'{0,fileWriteBinding,objectId}'=?
                    """;
                parameters.addAll(java.util.List.of(task.getId(), binding.path("dataSourceId").asText(), binding.path("objectId").asText()));
            } else {
                latestSql = """
                    select e.id from ingestion_execution e join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
                     where r.task_snapshot#>>'{destinationConfig,modelTarget,modelSpecId}'=?
                       and r.task_snapshot#>>'{destinationConfig,modelTarget,objectId}'=?
                       and (cast(? as bigint) is null or e.task_id=cast(? as bigint))
                    """;
                parameters.addAll(java.util.Arrays.asList(binding.path("modelSpecId").asText(),
                    binding.path("objectId").asText(), fileBatch == null ? null : task.getId(), fileBatch == null ? null : task.getId()));
            }
            if (scope != null) { parameters.add(scope.scopeCode()); parameters.add(scope.periodCode()); }
            java.util.List<Long> latest = ledger.queryForList(latestSql + scopeWhere + " order by e.created_at desc,e.id desc limit 1",
                Long.class, parameters.toArray());
            if(latest.isEmpty() || !latest.getFirst().equals(execution.getId())) throw new IllegalStateException("MODEL_REFRESH_SUPERSEDED：已有更新接入批次，本批次未替换原数据");
            try(var rows=sql.executeQuery("select count(*) from "+stage)) {
                rows.next();
                if(rows.getLong(1)!=execution.getRowsWritten()) throw new IllegalStateException("MODEL_REFRESH_ROW_COUNT_MISMATCH：暂存行数不一致，原数据已保留");
            }
            record TargetCol(String type, boolean nullable, boolean hasDefault, boolean identity) {}
            var targetCols = new java.util.LinkedHashMap<String, TargetCol>();
            try(var query=connection.prepareStatement("""
                select a.attname,format_type(a.atttypid,a.atttypmod) as column_type,
                       a.attnotnull, (a.atthasdef or a.attidentity <> '') as has_default, a.attidentity <> '' as is_identity
                  from pg_attribute a join pg_class c on c.oid=a.attrelid
                  join pg_namespace n on n.oid=c.relnamespace
                 where n.nspname=? and c.relname=? and a.attnum>0 and not a.attisdropped and a.attgenerated=''
                 order by a.attnum
                """)) {
                query.setString(1,schema); query.setString(2,table);
                try(var rows=query.executeQuery()){while(rows.next()) {
                    String colName = rows.getString(1);
                    String colType = rows.getString(2);
                    targetCols.put(colName, new TargetCol(colType, !rows.getBoolean(3), rows.getBoolean(4), rows.getBoolean(5)));
                }}
            }
            if(targetCols.isEmpty()) throw new IllegalStateException("MODEL_REFRESH_COLUMNS_MISSING");
            var stageCols = new java.util.LinkedHashMap<String, String>();
            try(var query=connection.prepareStatement("""
                select a.attname,format_type(a.atttypid,a.atttypmod) as column_type
                  from pg_attribute a join pg_class c on c.oid=a.attrelid
                  join pg_namespace n on n.oid=c.relnamespace
                 where n.nspname=? and c.relname=? and a.attnum>0 and not a.attisdropped and a.attgenerated=''
                 order by a.attnum
                """)) {
                query.setString(1,schema); query.setString(2,AtomicModelRefreshPlan.stageName(execution.getId()));
                try(var rows=query.executeQuery()){while(rows.next()) {
                    stageCols.put(rows.getString(1), rows.getString(2));
                }}
            }
            if (stageCols.isEmpty()) throw new IllegalStateException("MODEL_REFRESH_COLUMNS_MISSING");
            var columns = new ArrayList<String>();
            for (var stageEntry : stageCols.entrySet()) {
                TargetCol dest = targetCols.get(stageEntry.getKey());
                if (dest == null || !ModelTargetGuard.type(stageEntry.getValue()).equals(ModelTargetGuard.type(dest.type()))) {
                    throw new IllegalStateException("MODEL_INGESTION_TARGET_SCHEMA_CHANGED：目标表字段 " + stageEntry.getKey() + " 已变更，在途批次已安全中止并保留原数据");
                }
                columns.add(AtomicModelRefreshPlan.quote(stageEntry.getKey()));
            }
            for (var targetEntry : targetCols.entrySet()) {
                if (!stageCols.containsKey(targetEntry.getKey()) && !targetEntry.getValue().nullable() && !targetEntry.getValue().hasDefault()) {
                    throw new IllegalStateException("MODEL_INGESTION_TARGET_SCHEMA_CHANGED：目标表新增无默认值必填字段 " + targetEntry.getKey() + "，在途批次已安全中止");
                }
            }
            String projection=String.join(",",columns);
            int inserted;
            if(fileBatch!=null) {
                boolean modelBound = ModelTargetGuard.isBound(task);
                var stageColumnTypes = new java.util.LinkedHashMap<String, String>();
                stageCols.keySet().forEach(name -> stageColumnTypes.put(name, targetCols.get(name).type()));
                if (modelBound && targetCols.values().stream().anyMatch(TargetCol::identity)) {
                    List<?> fileColumns = JSON.convertValue(task.getSourceConfig().get("_fileColumns"), List.class);
                    JsonNode destination = task.getDestinationConfig();
                    Set<String> mappedColumns = Set.copyOf(FileSourceColumnNames.protectedWriterTargetNames(
                        fileColumns,
                        JSON.convertValue(destination.get("_columnPrefix"), Object.class),
                        JSON.convertValue(destination.get("_columnSuffix"), Object.class)
                    ));
                    // LIKE INCLUDING IDENTITY gives the stage its own sequence. Only mapped IDs came from the file.
                    stageColumnTypes.keySet().removeIf(name -> targetCols.get(name).identity() && !mappedColumns.contains(name));
                }
                inserted=fileBatch.write(connection,target,stage,stageColumnTypes,
                    !modelBound && task.getSourceConfig().path("_autoId").asBoolean(false), scope, execution);
            } else {
                sql.executeUpdate("DELETE FROM "+target);
                inserted=sql.executeUpdate("INSERT INTO "+target+" ("+projection+") OVERRIDING SYSTEM VALUE SELECT "+projection+" FROM "+stage);
            }
            if(inserted!=execution.getRowsWritten()) throw new IllegalStateException("MODEL_REFRESH_ROW_COUNT_MISMATCH");
            advanceOwnedSequences(connection,target);
            String marker = stageMarker(task, binding, execution.getId());
            sql.executeUpdate("COMMENT ON TABLE " + stage + " IS '" + marker + ":committed'");
        }
    }
}
