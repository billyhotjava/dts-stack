package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Publishes complete staged batches and keeps the last valid target on rollback. */
@Service
public class AtomicModelRefreshService {
    private static final int DEFAULT_LOCK_TIMEOUT_SECONDS = 15;
    private static final int DEFAULT_STATEMENT_TIMEOUT_SECONDS = 600;

    private final IngestionSourceResolver sources;
    private final JdbcMetadataService metadata;
    private final PlatformInfraClient platform;
    private final JdbcTemplate ledger;
    private final int lockTimeoutSeconds;
    private final int statementTimeoutSeconds;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private TargetTableProvisioner targetTableProvisioner;

    public AtomicModelRefreshService(
        IngestionSourceResolver sources,
        JdbcMetadataService metadata,
        PlatformInfraClient platform,
        JdbcTemplate ledger
    ) {
        this(sources, metadata, platform, ledger, DEFAULT_LOCK_TIMEOUT_SECONDS, DEFAULT_STATEMENT_TIMEOUT_SECONDS);
    }

    @Autowired
    public AtomicModelRefreshService(
        IngestionSourceResolver sources,
        JdbcMetadataService metadata,
        PlatformInfraClient platform,
        JdbcTemplate ledger,
        @Value("${dts.ingestion.atomic-refresh.lock-timeout-seconds:15}") int lockTimeoutSeconds,
        @Value("${dts.ingestion.atomic-refresh.statement-timeout-seconds:600}") int statementTimeoutSeconds
    ) {
        if (lockTimeoutSeconds < 1 || lockTimeoutSeconds > 3600
            || statementTimeoutSeconds < 1 || statementTimeoutSeconds > 86400) {
            throw new IllegalArgumentException("ATOMIC_REFRESH_TIMEOUT_INVALID");
        }
        this.sources = sources;
        this.metadata = metadata;
        this.platform = platform;
        this.ledger = ledger;
        this.lockTimeoutSeconds = lockTimeoutSeconds;
        this.statementTimeoutSeconds = statementTimeoutSeconds;
    }

    /** Addax inspects writer metadata before running preSql, so its scratch table must already exist. */
    public void prepare(IngestionTask task, IngestionExecution execution) throws Exception {
        if (!AtomicModelRefreshPlan.required(task, execution)) return;
        if (isSharedDatabaseRefresh(task, execution)) {
            prepareSharedDb(task, execution);
            return;
        }
        var binding = binding(task, execution);
        if (ModelTargetGuard.isBound(task)) platform.validateModelIngestionTarget(binding);
        var info = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
        try (Connection connection = metadata.openConnection(info); var sql = connection.createStatement()) {
            if (!connection.getCatalog().equals(binding.path("databaseName").asText())) {
                throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
            }
            if (ManagedFileTargetBinding.isRecreate(binding)) {
                // A schema-wide publication must not pick up a scratch table containing unverified file data.
                PostgresRebuildViews.captureTargetAccess(connection, binding.path("objectId").asLong());
            }
            sql.setQueryTimeout(10);
            if (ModelFileBatch.of(task, execution) != null) {
                String target = AtomicModelRefreshPlan.quote(binding.path("schemaName").asText()) + "."
                    + AtomicModelRefreshPlan.quote(binding.path("tableName").asText());
                if (task.getSourceConfig() != null && task.getSourceConfig().path("_fileLanding").isObject()) {
                    FileScopeLedger.preflight(
                        connection, target, task.getId(), FileBatchScope.of(task),
                        task.getSourceConfig().path("_fileHash").asText(null), execution.getEffectiveConfigChecksum()
                    );
                }
            }
            var values = JSON.convertValue(binding, new TypeReference<Map<String, Object>>() {});
            sql.execute(ModelTargetGuard.isBound(task)
                ? AtomicModelRefreshPlan.preparationSql(values, execution.getId())
                : AtomicModelRefreshPlan.filePreparationSql(values, execution.getId()));
        }
    }

    private void prepareSharedDb(IngestionTask task, IngestionExecution execution) throws Exception {
        List<JsonNode> bindings = SharedDatabaseTargetBinding.list(execution);
        if (bindings.isEmpty()) return;
        for (JsonNode binding : bindings) {
            var info = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
            try (Connection connection = metadata.openConnection(info); var sql = connection.createStatement()) {
                if (!connection.getCatalog().equals(binding.path("databaseName").asText())) {
                    throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
                }
                sql.setQueryTimeout(10);
                var values = JSON.convertValue(binding, new TypeReference<Map<String, Object>>() {});
                sql.execute(AtomicModelRefreshPlan.sharedDbPreparationSql(values, execution.getId()));
            }
        }
    }

    /** Only historical, unbound Airflow runs call this overload without an execution binding. */
    public boolean requiresCommitRecovery(IngestionTask task) {
        boolean legacyStagedFile = ManagedFileTargetBinding.candidate(task)
            && "create_new".equals(task.getSourceConfig().path("_fileLanding").path("landingMode").asText());
        return AtomicModelRefreshPlan.required(task)
            || legacyStagedFile
            || SharedDatabaseTargetBinding.candidate(task);
    }

    public boolean managedFileCandidate(IngestionTask task) {
        return ManagedFileTargetBinding.candidate(task);
    }

    public boolean sharedDatabaseCandidate(IngestionTask task) {
        return SharedDatabaseTargetBinding.candidate(task);
    }

    public boolean requiresCommitRecovery(IngestionTask task, IngestionExecution execution) {
        return AtomicModelRefreshPlan.required(task, execution);
    }

    public JsonNode managedFileBinding(IngestionExecution execution) {
        return ManagedFileTargetBinding.get(execution);
    }

    /** The metadata transaction that records success also records the published file schema. */
    public void recordRecreatedSchema(IngestionTask task, IngestionExecution execution) {
        if (ManagedFileTargetBinding.isRecreate(ManagedFileTargetBinding.get(execution))) {
            targetTableProvisioner.saveRecreatedSchemaSnapshot(task, execution);
        }
    }

    public List<JsonNode> sharedDatabaseBindings(IngestionExecution execution) {
        return SharedDatabaseTargetBinding.list(execution);
    }

    private boolean isSharedDatabaseRefresh(IngestionTask task, IngestionExecution execution) {
        return !ModelTargetGuard.isBound(task)
            && !ManagedFileTargetBinding.candidate(task)
            && SharedDatabaseTargetBinding.candidate(task)
            && SharedDatabaseTargetBinding.hasAny(execution);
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
        if (ModelTargetGuard.isBound(task)) {
            return AtomicModelRefreshPlan.marker(binding.path("modelSpecId").asText(), binding.path("physicalVersion").asText(), executionId);
        }
        if ("DB_SHARED_FULL_REFRESH".equals(binding.path("mode").asText())) {
            return AtomicModelRefreshPlan.sharedDbMarker(binding.path("bindingId").asText(), executionId);
        }
        return AtomicModelRefreshPlan.fileMarker(binding.path("bindingId").asText(), executionId);
    }

    private static String stageTableName(JsonNode binding, Long executionId) {
        String configured = binding.path("stageTableName").asText(null);
        return (configured != null && !configured.isBlank()) ? configured.trim() : AtomicModelRefreshPlan.stageName(executionId);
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
        if (isSharedDatabaseRefresh(task, execution)) {
            return observeSharedDbCommit(task, execution);
        }
        JsonNode binding = binding(task, execution);
        var info = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
        return observeCommit(info, binding, execution.getId(), stageMarker(task, binding, execution.getId()));
    }

    private CommitObservation observeSharedDbCommit(IngestionTask task, IngestionExecution execution) throws Exception {
        List<JsonNode> bindings = SharedDatabaseTargetBinding.list(execution);
        long totalRows = 0L;
        boolean anyCommitted = false;
        boolean anyUncommitted = false;
        for (JsonNode b : bindings) {
            var info = sources.resolveJdbcInfo(UUID.fromString(b.path("dataSourceId").asText()));
            CommitObservation obs = observeCommit(info, b, execution.getId(), stageMarker(task, b, execution.getId()));
            if (obs.state() == CommitState.UNKNOWN) {
                return new CommitObservation(CommitState.UNKNOWN, null);
            }
            if (obs.state() == CommitState.COMMITTED) {
                anyCommitted = true;
                totalRows += obs.rowsWritten() == null ? 0L : obs.rowsWritten();
            } else {
                anyUncommitted = true;
            }
        }
        if (anyCommitted && !anyUncommitted) {
            return new CommitObservation(CommitState.COMMITTED, totalRows);
        }
        return new CommitObservation(CommitState.NOT_COMMITTED, null);
    }

    private CommitObservation observeCommit(
        JdbcMetadataService.JdbcConnectionInfo info,
        JsonNode binding,
        Long executionId,
        String expectedMarker
    ) throws Exception {
        try (Connection connection = metadata.openConnection(info); var sql = connection.createStatement()) {
            if (!connection.getCatalog().equals(binding.path("databaseName").asText())) {
                throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
            }
            connection.setAutoCommit(false);
            sql.setQueryTimeout(10);
            sql.execute("SET LOCAL lock_timeout='5s'");
            sql.execute("SET LOCAL statement_timeout='10s'");
            String target = AtomicModelRefreshPlan.quote(binding.path("schemaName").asText()) + "."
                + AtomicModelRefreshPlan.quote(binding.path("tableName").asText());
            String stage = AtomicModelRefreshPlan.quote(binding.path("schemaName").asText()) + "."
                + AtomicModelRefreshPlan.quote(stageTableName(binding, executionId));
            sql.execute("LOCK TABLE " + target + " IN SHARE ROW EXCLUSIVE MODE");
            boolean exists;
            try (var query = connection.prepareStatement("select to_regclass(?) is not null")) {
                query.setQueryTimeout(10);
                query.setString(1, stage);
                try (var row = query.executeQuery()) {
                    row.next();
                    exists = row.getBoolean(1);
                }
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
        if (isSharedDatabaseRefresh(task, execution)) {
            commitSharedDb(task, execution, status);
            return;
        }
        JsonNode binding = binding(task, execution);
        var connectionInfo = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
        CommitObservation observation = observeCommit(connectionInfo, binding, execution.getId(), stageMarker(task, binding, execution.getId()));
        if (observation.state() == CommitState.COMMITTED) {
            execution.setRowsRead(observation.rowsWritten());
            execution.setRowsWritten(observation.rowsWritten());
            execution.setRowsFailed(0L);
            return;
        }
        if (!"running".equalsIgnoreCase(status)) throw new IllegalStateException("MODEL_REFRESH_EXECUTION_NOT_RUNNING");
        if (observation.state() == CommitState.UNKNOWN) throw new IllegalStateException("MODEL_REFRESH_COMMIT_UNCONFIRMED");
        if (execution.getRowsRead() == null || execution.getRowsWritten() == null || execution.getRowsFailed() == null
            || execution.getRowsFailed() != 0 || execution.getRowsWritten() < 0
            || !execution.getRowsRead().equals(execution.getRowsWritten())) {
            throw new IllegalStateException("MODEL_REFRESH_INCOMPLETE_BATCH：接入行数未完整核对，原数据已保留");
        }
        JsonNode latestTarget = null;
        if (ModelTargetGuard.isBound(task)) {
            latestTarget = platform.resolveCurrentModelIngestionTarget(binding);
            if (latestTarget == null) {
                platform.validateModelIngestionTarget(binding);
            }
        }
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

    private void commitSharedDb(IngestionTask task, IngestionExecution execution, String status) throws Exception {
        CommitObservation observation = observeSharedDbCommit(task, execution);
        if (observation.state() == CommitState.COMMITTED) {
            execution.setRowsRead(observation.rowsWritten());
            execution.setRowsWritten(observation.rowsWritten());
            execution.setRowsFailed(0L);
            return;
        }
        if (!"running".equalsIgnoreCase(status)) throw new IllegalStateException("MODEL_REFRESH_EXECUTION_NOT_RUNNING");
        if (observation.state() == CommitState.UNKNOWN) throw new IllegalStateException("MODEL_REFRESH_COMMIT_UNCONFIRMED");
        if (execution.getRowsRead() == null || execution.getRowsWritten() == null || execution.getRowsFailed() == null
            || execution.getRowsFailed() != 0 || execution.getRowsWritten() < 0
            || !execution.getRowsRead().equals(execution.getRowsWritten())) {
            throw new IllegalStateException("MODEL_REFRESH_INCOMPLETE_BATCH：接入行数未完整核对，原数据已保留");
        }
        List<JsonNode> bindings = SharedDatabaseTargetBinding.list(execution);
        if (bindings.isEmpty()) throw new IllegalStateException("DB_SHARED_TARGET_BINDING_REQUIRED");
        // All bindings for one task target the same dataSourceId; execute replacement in a single transaction per dataSource.
        Map<String, List<JsonNode>> byDataSource = new LinkedHashMap<>();
        for (JsonNode b : bindings) {
            byDataSource.computeIfAbsent(b.path("dataSourceId").asText(), k -> new ArrayList<>()).add(b);
        }
        long totalStagedRows = 0L;
        for (var entry : byDataSource.entrySet()) {
            var connectionInfo = sources.resolveJdbcInfo(UUID.fromString(entry.getKey()));
            try (Connection connection = metadata.openConnection(connectionInfo)) {
                connection.setAutoCommit(false);
                boolean committed = false;
                try {
                    for (JsonNode b : entry.getValue()) {
                        totalStagedRows += replaceSharedDbTable(connection, task, b, execution, bindings.size() == 1);
                    }
                    if (bindings.size() > 1 && totalStagedRows != execution.getRowsWritten()) {
                        throw new IllegalStateException("MODEL_REFRESH_ROW_COUNT_MISMATCH：暂存总行数不一致，原数据已保留");
                    }
                    connection.commit();
                    committed = true;
                } finally {
                    if (!committed) connection.rollback();
                }
            }
        }
    }

    /**
     * Atomically replaces only this task's rows ({@code WHERE "_dts_task_id" = ?}) in a shared target
     * table from its isolated staging table, injecting {@code _dts_task_id} and {@code _dts_execution_id}.
     */
    long replaceSharedDbTable(
        Connection connection,
        IngestionTask task,
        JsonNode binding,
        IngestionExecution execution,
        boolean singleTableExecution
    ) throws SQLException {
        if (task.getId() == null || execution.getId() == null) {
            throw new IllegalStateException("MODEL_REFRESH_TASK_REQUIRED");
        }
        String schema = binding.path("schemaName").asText();
        String table = binding.path("tableName").asText();
        String stageTable = stageTableName(binding, execution.getId());
        if (!connection.getCatalog().equals(binding.path("databaseName").asText())) {
            throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
        }
        String target = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(table);
        String stage = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(stageTable);
        String marker = stageMarker(task, binding, execution.getId());
        try (var sql = connection.createStatement()) {
            sql.execute("SET LOCAL lock_timeout='" + lockTimeoutSeconds + "s'");
            sql.execute("SET LOCAL statement_timeout='" + statementTimeoutSeconds + "s'");
            sql.execute("LOCK TABLE " + target + " IN SHARE ROW EXCLUSIVE MODE");
            if (requireStageOwner(connection, stage, marker)) {
                try (var rows = sql.executeQuery("select count(*) from " + stage)) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
            long expectedOid = binding.path("objectId").asLong(-1);
            try (var query = connection.prepareStatement(
                "select c.oid::bigint from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname=? and c.relname=? and c.relkind='r'"
            )) {
                query.setString(1, schema);
                query.setString(2, table);
                try (var row = query.executeQuery()) {
                    if (!row.next() || row.getLong(1) != expectedOid) {
                        throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
                    }
                }
            }
            if (!binding.path("schemaFingerprint").asText().equals(ManagedFileTargetBinding.fingerprint(connection, target))) {
                throw new IllegalStateException("DB_SHARED_TARGET_SCHEMA_CHANGED");
            }
            long stageRows;
            try (var rows = sql.executeQuery("select count(*) from " + stage)) {
                rows.next();
                stageRows = rows.getLong(1);
            }
            if (singleTableExecution && stageRows != execution.getRowsWritten()) {
                throw new IllegalStateException("MODEL_REFRESH_ROW_COUNT_MISMATCH：暂存行数不一致，原数据已保留");
            }

            Map<String, String> targetCols = loadWritableColumns(connection, schema, table);
            Map<String, String> stageCols = loadWritableColumns(connection, schema, stageTable);
            if (targetCols.isEmpty() || stageCols.isEmpty()) {
                throw new IllegalStateException("MODEL_REFRESH_COLUMNS_MISSING");
            }
            if (!targetCols.containsKey(DtsOdsTechnicalColumns.TASK_ID)
                || !targetCols.containsKey(DtsOdsTechnicalColumns.EXECUTION_ID)) {
                throw new IllegalStateException("DB_SHARED_REFRESH_TECHNICAL_COLUMNS_MISSING：共用目标表缺少平台技术列，原数据已保留");
            }
            for (var stageEntry : stageCols.entrySet()) {
                String targetType = targetCols.get(stageEntry.getKey());
                if (targetType == null || !ModelTargetGuard.type(stageEntry.getValue()).equals(ModelTargetGuard.type(targetType))) {
                    throw new IllegalStateException("MODEL_INGESTION_TARGET_SCHEMA_CHANGED：目标表字段 " + stageEntry.getKey() + " 已变更，原数据已保留");
                }
            }

            // Delete ONLY this task's rows; never touch other tasks' rows in the shared table.
            String taskIdStr = task.getId().toString();
            String executionIdStr = execution.getId().toString();
            String batchIdStr = execution.getBatchId();
            try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM " + target + " WHERE CAST(" + AtomicModelRefreshPlan.quote(DtsOdsTechnicalColumns.TASK_ID) + " AS text) = ?"
            )) {
                delete.setString(1, taskIdStr);
                delete.executeUpdate();
            }

            List<String> colNames = new ArrayList<>();
            List<String> selectExprs = new ArrayList<>();
            List<String> bindParams = new ArrayList<>();
            for (var entry : stageCols.entrySet()) {
                String colName = entry.getKey();
                String colType = targetCols.get(colName);
                String quoted = AtomicModelRefreshPlan.quote(colName);
                colNames.add(quoted);
                if (DtsOdsTechnicalColumns.TASK_ID.equals(colName)) {
                    selectExprs.add("CAST(? AS " + colType + ")");
                    bindParams.add(taskIdStr);
                } else if (DtsOdsTechnicalColumns.EXECUTION_ID.equals(colName)) {
                    selectExprs.add("CAST(? AS " + colType + ")");
                    bindParams.add(executionIdStr);
                } else if (DtsOdsTechnicalColumns.BATCH_ID.equals(colName) && batchIdStr != null && !batchIdStr.isBlank()) {
                    selectExprs.add("CAST(? AS " + colType + ")");
                    bindParams.add(batchIdStr);
                } else if (DtsOdsTechnicalColumns.IMPORT_TIME.equals(colName)) {
                    selectExprs.add("COALESCE(s." + quoted + ", CAST(CURRENT_TIMESTAMP AS " + colType + "))");
                } else {
                    selectExprs.add("s." + quoted);
                }
            }
            String insertSql = "INSERT INTO " + target + " (" + String.join(",", colNames)
                + ") OVERRIDING SYSTEM VALUE SELECT " + String.join(",", selectExprs) + " FROM " + stage + " s";
            int inserted;
            try (PreparedStatement insert = connection.prepareStatement(insertSql)) {
                for (int i = 0; i < bindParams.size(); i++) {
                    insert.setString(i + 1, bindParams.get(i));
                }
                inserted = insert.executeUpdate();
            }
            if (inserted != stageRows) {
                throw new IllegalStateException("MODEL_REFRESH_ROW_COUNT_MISMATCH");
            }
            advanceOwnedSequences(connection, target);
            sql.executeUpdate("COMMENT ON TABLE " + stage + " IS '" + marker + ":committed'");
            return stageRows;
        }
    }

    private static Map<String, String> loadWritableColumns(Connection connection, String schema, String table) throws SQLException {
        Map<String, String> cols = new LinkedHashMap<>();
        try (var query = connection.prepareStatement("""
            select a.attname, format_type(a.atttypid, a.atttypmod) as column_type
              from pg_attribute a
              join pg_class c on c.oid = a.attrelid
              join pg_namespace n on n.oid = c.relnamespace
             where n.nspname = ? and c.relname = ? and a.attnum > 0 and not a.attisdropped and a.attgenerated = ''
             order by a.attnum
            """)) {
            query.setString(1, schema);
            query.setString(2, table);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    cols.put(rows.getString(1), rows.getString(2));
                }
            }
        }
        return cols;
    }

    /** Called only after terminal metadata commits; a failed cleanup leaves an identifiable temporary table. */
    public void cleanup(IngestionTask task, Long executionId) throws Exception {
        List<JsonNode> bindingsToClean = new ArrayList<>();
        if (ModelTargetGuard.isBound(task)) {
            bindingsToClean.add(resolveFrozenModelBinding(task, executionId));
        } else {
            String tables = ledger.queryForObject("select target_tables::text from ingestion_execution where id=?", String.class, executionId);
            JsonNode tablesJson = tables == null ? null : JSON.readTree(tables);
            JsonNode fileBinding = ManagedFileTargetBinding.from(tablesJson);
            if (fileBinding != null) {
                bindingsToClean.add(fileBinding);
            } else {
                List<JsonNode> dbBindings = SharedDatabaseTargetBinding.listFrom(tablesJson);
                if (!dbBindings.isEmpty()) {
                    bindingsToClean.addAll(dbBindings);
                } else {
                    throw new IllegalStateException("FILE_TARGET_BINDING_REQUIRED");
                }
            }
        }
        for (JsonNode binding : bindingsToClean) {
            var info = sources.resolveJdbcInfo(UUID.fromString(binding.path("dataSourceId").asText()));
            try (Connection connection = metadata.openConnection(info); var sql = connection.createStatement()) {
                sql.setQueryTimeout(10);
                if (!connection.getCatalog().equals(binding.path("databaseName").asText())) {
                    throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
                }
                String stageTable = stageTableName(binding, executionId);
                String stage = AtomicModelRefreshPlan.quote(binding.path("schemaName").asText()) + "."
                    + AtomicModelRefreshPlan.quote(stageTable);
                try (var query = connection.prepareStatement("select to_regclass(?) is not null")) {
                    query.setString(1, stage);
                    try (var row = query.executeQuery()) {
                        row.next();
                        if (!row.getBoolean(1)) continue;
                    }
                }
                requireStageOwner(connection, stage, stageMarker(task, binding, executionId));
                sql.executeUpdate("DROP TABLE IF EXISTS " + stage);
            }
        }
    }

    private JsonNode resolveFrozenModelBinding(IngestionTask task, Long executionId) {
        JsonNode current = task.getDestinationConfig().path("modelTarget");
        if (executionId != null) {
            try {
                List<String> snapshots = ledger.queryForList("""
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
            query.setString(1, target);
            query.setString(2, target);
            try (var columns = query.executeQuery(); var sql = connection.createStatement()) {
                while (columns.next()) {
                    String sequence = columns.getString("sequence_name");
                    if (sequence == null) continue;
                    Long maximum;
                    try (var rows = sql.executeQuery("select max(" + AtomicModelRefreshPlan.quote(columns.getString("attname")) + ") from " + target)) {
                        rows.next();
                        maximum = rows.getObject(1, Long.class);
                    }
                    if (maximum == null) continue;
                    long last;
                    try (var rows = sql.executeQuery("select last_value from " + sequence)) {
                        rows.next();
                        last = rows.getLong(1);
                    }
                    if (maximum >= last) {
                        try (var advance = connection.prepareStatement("select setval(?::regclass,?,true)")) {
                            advance.setString(1, sequence);
                            advance.setLong(2, maximum);
                            advance.execute();
                        }
                    }
                }
            }
        }
    }

    private void replace(Connection connection, IngestionTask task, JsonNode binding, JsonNode latestTarget, IngestionExecution execution) throws SQLException {
        ModelFileBatch fileBatch = ModelFileBatch.of(task, execution);
        FileBatchScope scope = fileBatch == null ? null : FileBatchScope.of(task);
        boolean recreate = ManagedFileTargetBinding.isRecreate(binding);
        String schema = binding.path("schemaName").asText();
        String table = binding.path("tableName").asText();
        if (!connection.getCatalog().equals(binding.path("databaseName").asText())) {
            throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
        }
        String target = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(table);
        String stage = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(execution.getId()));
        long expectedOid = binding.path("objectId").asLong(-1);
        try (var sql = connection.createStatement()) {
            sql.execute("SET LOCAL lock_timeout='" + lockTimeoutSeconds + "s'");
            sql.execute("SET LOCAL statement_timeout='" + statementTimeoutSeconds + "s'");
            PostgresRebuildViews.Candidates viewCandidates = null;
            if (recreate) {
                viewCandidates = PostgresRebuildViews.findCandidates(connection, expectedOid);
                requireFileRecreatePolicy(task, binding, viewCandidates.views(), expectedOid);
                // A reader of a view takes the view lock before reading its base tables.
                viewCandidates.lock(connection);
            }
            sql.execute("LOCK TABLE " + target + (recreate ? " IN ACCESS EXCLUSIVE MODE" : " IN SHARE ROW EXCLUSIVE MODE"));
            if (recreate) sql.execute("LOCK TABLE " + stage + " IN ACCESS EXCLUSIVE MODE");
            String marker = stageMarker(task, binding, execution.getId());
            if (requireStageOwner(connection, stage, marker)) return;
            try (var query = connection.prepareStatement("select c.oid::bigint from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname=? and c.relname=? and c.relkind='r'")) {
                query.setString(1, schema);
                query.setString(2, table);
                try (var row = query.executeQuery()) {
                    if (!row.next() || row.getLong(1) != expectedOid) {
                        throw new IllegalStateException("MODEL_REFRESH_TARGET_CHANGED");
                    }
                }
            }
            if (latestTarget != null && latestTarget.hasNonNull("objectId")
                && latestTarget.path("objectId").asLong(-1) != expectedOid) {
                throw new IllegalStateException("MODEL_INGESTION_TARGET_SCHEMA_CHANGED：目标表已在模型构建中替换，本次在途写入已中止并保留新表结构");
            }
            if (!ModelTargetGuard.isBound(task)
                && !binding.path("schemaFingerprint").asText().equals(ManagedFileTargetBinding.fingerprint(connection, target))) {
                throw new IllegalStateException("FILE_TARGET_SCHEMA_CHANGED");
            }
            String scopeWhere = scope == null ? "" : """
                 and btrim(r.task_snapshot#>>'{sourceConfig,_fileLanding,scopeCode}')=?
                 and btrim(r.task_snapshot#>>'{sourceConfig,_fileLanding,periodCode}')=?
                """;
            var parameters = new ArrayList<Object>();
            String latestSql;
            if (!ModelTargetGuard.isBound(task)) {
                latestSql = """
                    select e.id from ingestion_execution e
                     join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
                     where e.task_id=? and e.target_tables#>>'{0,fileWriteBinding,dataSourceId}'=?
                     and e.target_tables#>>'{0,fileWriteBinding,objectId}'=?
                    """;
                parameters.addAll(List.of(task.getId(), binding.path("dataSourceId").asText(), binding.path("objectId").asText()));
            } else {
                latestSql = """
                    select e.id from ingestion_execution e join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
                     where r.task_snapshot#>>'{destinationConfig,modelTarget,modelSpecId}'=?
                       and r.task_snapshot#>>'{destinationConfig,modelTarget,objectId}'=?
                       and (cast(? as bigint) is null or e.task_id=cast(? as bigint))
                    """;
                parameters.addAll(java.util.Arrays.asList(
                    binding.path("modelSpecId").asText(),
                    binding.path("objectId").asText(),
                    fileBatch == null ? null : task.getId(),
                    fileBatch == null ? null : task.getId()
                ));
            }
            if (scope != null) {
                parameters.add(scope.scopeCode());
                parameters.add(scope.periodCode());
            }
            List<Long> latest = ledger.queryForList(latestSql + scopeWhere + " order by e.created_at desc,e.id desc limit 1",
                Long.class, parameters.toArray());
            if (latest.isEmpty() || !latest.getFirst().equals(execution.getId())) {
                throw new IllegalStateException("MODEL_REFRESH_SUPERSEDED：已有更新接入批次，本批次未替换原数据");
            }
            try (var rows = sql.executeQuery("select count(*) from " + stage)) {
                rows.next();
                if (rows.getLong(1) != execution.getRowsWritten()) {
                    throw new IllegalStateException("MODEL_REFRESH_ROW_COUNT_MISMATCH：暂存行数不一致，原数据已保留");
                }
            }
            if (viewCandidates != null) {
                recreateFileTarget(connection, sql, task, binding, execution, fileBatch, target, stage, viewCandidates);
                sql.executeUpdate("COMMENT ON TABLE " + stage + " IS '" + marker + ":committed'");
                return;
            }
            record TargetCol(String type, boolean nullable, boolean hasDefault, boolean identity) {}
            var targetCols = new LinkedHashMap<String, TargetCol>();
            try (var query = connection.prepareStatement("""
                select a.attname,format_type(a.atttypid,a.atttypmod) as column_type,
                       a.attnotnull, (a.atthasdef or a.attidentity <> '') as has_default, a.attidentity <> '' as is_identity
                  from pg_attribute a join pg_class c on c.oid=a.attrelid
                  join pg_namespace n on n.oid=c.relnamespace
                 where n.nspname=? and c.relname=? and a.attnum>0 and not a.attisdropped and a.attgenerated=''
                 order by a.attnum
                """)) {
                query.setString(1, schema);
                query.setString(2, table);
                try (var rows = query.executeQuery()) {
                    while (rows.next()) {
                        targetCols.put(rows.getString(1), new TargetCol(rows.getString(2), !rows.getBoolean(3), rows.getBoolean(4), rows.getBoolean(5)));
                    }
                }
            }
            if (targetCols.isEmpty()) throw new IllegalStateException("MODEL_REFRESH_COLUMNS_MISSING");
            var stageCols = loadWritableColumns(connection, schema, AtomicModelRefreshPlan.stageName(execution.getId()));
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
            String projection = String.join(",", columns);
            int inserted;
            if (fileBatch != null) {
                boolean modelBound = ModelTargetGuard.isBound(task);
                boolean autoId = !modelBound && "true".equalsIgnoreCase(task.getSourceConfig().path("_autoId").asText().trim());
                var stageColumnTypes = new LinkedHashMap<String, String>();
                stageCols.keySet().forEach(name -> stageColumnTypes.put(name, targetCols.get(name).type()));
                if (targetCols.values().stream().anyMatch(TargetCol::identity)) {
                    List<?> fileColumns = JSON.convertValue(task.getSourceConfig().get("_fileColumns"), List.class);
                    JsonNode destination = task.getDestinationConfig();
                    Object prefix = JSON.convertValue(destination.get("_columnPrefix"), Object.class);
                    Object suffix = JSON.convertValue(destination.get("_columnSuffix"), Object.class);
                    Set<String> mappedColumns = Set.copyOf(modelBound
                        ? FileSourceColumnNames.protectedWriterTargetNames(fileColumns, prefix, suffix)
                        : FileSourceColumnNames.managedWriterTargetNames(fileColumns, prefix, suffix, autoId));
                    stageColumnTypes.keySet().removeIf(name -> targetCols.get(name).identity() && !mappedColumns.contains(name));
                }
                inserted = fileBatch.write(connection, target, stage, stageColumnTypes, autoId, scope, execution);
            } else {
                sql.executeUpdate("DELETE FROM " + target);
                inserted = sql.executeUpdate("INSERT INTO " + target + " (" + projection + ") OVERRIDING SYSTEM VALUE SELECT " + projection + " FROM " + stage);
            }
            if (inserted != execution.getRowsWritten()) throw new IllegalStateException("MODEL_REFRESH_ROW_COUNT_MISMATCH");
            advanceOwnedSequences(connection, target);
            sql.executeUpdate("COMMENT ON TABLE " + stage + " IS '" + marker + ":committed'");
        }
    }

    private void recreateFileTarget(
        Connection connection, Statement sql, IngestionTask task, JsonNode binding, IngestionExecution execution,
        ModelFileBatch fileBatch, String target, String stage, PostgresRebuildViews.Candidates viewCandidates
    ) throws SQLException {
        String schema = binding.path("schemaName").asText();
        String table = binding.path("tableName").asText();
        boolean autoId = binding.path("recreateAutoId").asBoolean();
        var stagedColumns = loadWritableColumns(connection, schema, stageTableName(binding, execution.getId()));
        var plannedColumns = new LinkedHashMap<String, String>();
        if (autoId) plannedColumns.put("id", "bigint");
        for (JsonNode column : binding.path("recreateColumns")) {
            plannedColumns.put(column.path("name").asText(), column.path("type").asText());
        }
        if (!new ArrayList<>(stagedColumns.keySet()).equals(new ArrayList<>(plannedColumns.keySet()))
            || plannedColumns.entrySet().stream().anyMatch(column ->
                !ModelTargetGuard.type(column.getValue()).equals(
                    ModelTargetGuard.type(stagedColumns.get(column.getKey()).replace("time without time zone", "time"))))) {
            throw new IllegalStateException("FILE_RECREATE_STAGE_CHANGED：暂存表结构已变化，本次全量重建已停止。");
        }
        if (fileBatch == null || fileBatch.mode() != FileLoadMode.REPLACE) {
            throw new IllegalStateException("FILE_RECREATE_BATCH_INVALID：全量重建需要已确认的完整文件替换批次。");
        }
        FileScopeLedger.preflight(connection, target, task.getId(), null, fileBatch.fileHash(), null);
        long targetOid = binding.path("objectId").asLong();
        var views = viewCandidates.capture(connection, targetOid);
        var originalAccess = PostgresRebuildViews.captureTargetAccess(connection, targetOid);
        try {
            views.drop(connection);
            sql.execute("DROP TABLE " + target + " RESTRICT");
            // The stage uses its own identity sequence. INCLUDING ALL creates an independent identity for the new ODS.
            sql.execute("CREATE TABLE " + target + " (LIKE " + stage + " INCLUDING ALL)");
            int inserted = fileBatch.write(connection, target, stage, stagedColumns, autoId, null, execution);
            if (inserted != execution.getRowsWritten()) {
                throw new IllegalStateException("FILE_RECREATE_ROW_COUNT_MISMATCH：重建写入行数与暂存不一致。");
            }
            advanceOwnedSequences(connection, target);
            originalAccess.restore(connection, schema, table);
            views.restore(connection);
        } catch (SQLException failure) {
            String message = "2BP01".equals(failure.getSQLState())
                ? "重建时发现新的依赖对象，已停止切换。"
                : "重建原表或恢复 STG 视图失败，请核对新字段与下游视图使用的字段和类型。";
            throw new IllegalStateException("FILE_RECREATE_SWITCH_FAILED：" + message, failure);
        }
    }

    private void requireFileRecreatePolicy(
        IngestionTask task, JsonNode binding, List<PostgresRebuildViews.ViewRef> views, long targetOid
    ) {
        String database = binding.path("databaseName").asText();
        String schema = binding.path("schemaName").asText();
        String table = binding.path("tableName").asText();
        var targets = new ArrayList<PlatformInfraClient.TargetPolicyQuery>();
        targets.add(new PlatformInfraClient.TargetPolicyQuery(database, schema, table, targetOid));
        for (var view : views) {
            targets.add(new PlatformInfraClient.TargetPolicyQuery(database, view.schema(), view.name()));
        }
        var policy = platform.inspectTargetStructurePolicy(
            UUID.fromString(binding.path("dataSourceId").asText()), targets, task.getId()
        );
        if (policy == null || !policy.platformReachable()) {
            throw new IllegalStateException("FILE_RECREATE_POLICY_UNAVAILABLE：暂时无法核对目标表和 STG 视图的管理关系。");
        }
        for (var target : targets) {
            var item = policy.findExact(target.database(), target.schema(), target.table());
            if (target == targets.getFirst()) {
                if (item == null || item.isModelDerived() || !item.structureMutationAllowed()) {
                    throw new IllegalStateException("FILE_RECREATE_TARGET_FORBIDDEN：当前目标表不允许接入任务全量重建。");
                }
                if (item.modelOwnedOds() == null) {
                    throw new IllegalStateException("FILE_RECREATE_POLICY_UNAVAILABLE：平台尚无法核对原表的管理归属。");
                }
                if (item.modelOwnedOds()) {
                    throw new IllegalStateException("FILE_RECREATE_MODEL_OWNED：原表由建模维护，请从建模流程处理重建。");
                }
            } else if (item == null || !item.managedStg() || !item.isModelDerived()) {
                throw new IllegalStateException("FILE_RECREATE_UNMANAGED_VIEW：依赖视图 " + target.schema() + "." + target.table()
                    + " 未登记为当前数据源的 STG 视图，不能随原表重建。");
            }
        }
    }
}
