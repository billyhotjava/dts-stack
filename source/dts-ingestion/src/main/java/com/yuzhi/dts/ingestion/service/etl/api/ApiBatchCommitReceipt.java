package com.yuzhi.dts.ingestion.service.etl.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;

/** A receipt is written in the very transaction that publishes raw rows and cursors. */
final class ApiBatchCommitReceipt {
    private static final String TABLE = "dts_api_ingestion_batch_receipt";
    private static final String SNAPSHOT_INDEX = "dts_api_receipt_snapshot_target_exec_idx";
    private static final String OWNER = "dts:api-batch-receipt:v1";
    private static final TypeReference<Map<String, Object>> METRICS = new TypeReference<>() {};

    private ApiBatchCommitReceipt() {}

    static boolean tryLock(Connection connection, IngestionTask task, IngestionExecution execution) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT pg_try_advisory_xact_lock(hashtextextended(?, 0))")) {
            statement.setQueryTimeout(10);
            statement.setString(1, "dts-api-batch:" + task.getId() + ":" + execution.getId() + ":" + execution.getBatchId());
            try (var row = statement.executeQuery()) {
                row.next();
                return row.getBoolean(1);
            }
        }
    }

    static boolean tryLease(Connection connection, IngestionTask task, IngestionExecution execution) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT pg_try_advisory_lock(hashtextextended(?, 0))")) {
            statement.setQueryTimeout(10);
            statement.setString(1, "dts-api-batch:" + task.getId() + ":" + execution.getId() + ":" + execution.getBatchId());
            try (var row = statement.executeQuery()) { row.next(); return row.getBoolean(1); }
        }
    }

    static void ensure(Connection connection) throws SQLException {
        if (snapshotIndexReady(connection)) return;
        // Serialize first creation and upgrades of older receipt stores. Ready stores skip all DDL.
        try (var lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
            lock.setQueryTimeout(10);
            lock.setString(1, "dts-api-batch-receipt-ddl");
            lock.execute();
        }
        if (snapshotIndexReady(connection)) return;
        if (!exists(connection)) {
            try (var statement = connection.createStatement()) {
                statement.setQueryTimeout(10);
                statement.execute("CREATE TABLE " + TABLE + " (task_id BIGINT NOT NULL, execution_id BIGINT NOT NULL,"
                    + " batch_id TEXT NOT NULL, config_checksum TEXT NOT NULL, rows_read BIGINT NOT NULL,"
                    + " rows_written BIGINT NOT NULL, metrics JSONB NOT NULL, source_tables JSONB NOT NULL, target_tables JSONB NOT NULL, committed_at TIMESTAMPTZ NOT NULL DEFAULT now(),"
                    + " PRIMARY KEY (task_id, execution_id, batch_id))");
                statement.execute("COMMENT ON TABLE " + TABLE + " IS '" + OWNER + "'");
            }
        } else {
            requireOwner(connection);
        }
        try (var statement = connection.createStatement()) {
            statement.setQueryTimeout(60);
            statement.execute("CREATE INDEX " + SNAPSHOT_INDEX + " ON " + TABLE
                + " ((metrics #>> '{snapshot,target}'), execution_id DESC) WHERE (metrics #>> '{snapshot,target}') IS NOT NULL");
        }
    }

    private static boolean snapshotIndexReady(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("""
            SELECT obj_description(t.oid, 'pg_class'), EXISTS (
                SELECT 1 FROM pg_index i JOIN pg_class idx ON idx.oid = i.indexrelid
                WHERE i.indrelid = t.oid AND idx.relname = ? AND i.indisvalid
            ) FROM pg_class t WHERE t.oid = to_regclass(?)
            """)) {
            statement.setQueryTimeout(10);
            statement.setString(1, SNAPSHOT_INDEX);
            statement.setString(2, TABLE);
            try (var row = statement.executeQuery()) {
                if (!row.next()) return false;
                if (!OWNER.equals(row.getString(1))) throw new IllegalStateException("API_RECEIPT_STORE_COLLISION");
                return row.getBoolean(2);
            }
        }
    }

    static ApiIngestionResult read(Connection connection, ObjectMapper mapper,
        IngestionTask task, IngestionExecution execution) throws Exception {
        if (!exists(connection)) return null;
        requireOwner(connection);
        try (var statement = connection.prepareStatement("SELECT config_checksum, rows_read, rows_written, metrics::text, source_tables::text, target_tables::text FROM "
            + TABLE + " WHERE task_id=? AND execution_id=? AND batch_id=?")) {
            statement.setQueryTimeout(10);
            statement.setLong(1, task.getId());
            statement.setLong(2, execution.getId());
            statement.setString(3, execution.getBatchId());
            try (var row = statement.executeQuery()) {
                if (!row.next()) return null;
                if (!Objects.equals(execution.getEffectiveConfigChecksum(), row.getString(1)))
                    throw new IllegalStateException("API_RECEIPT_IDENTITY_MISMATCH");
                long read = row.getLong(2), written = row.getLong(3);
                if (read < 0 || written < 0 || written > read) throw new IllegalStateException("API_RECEIPT_COUNTS_INVALID");
                execution.setSourceTables(mapper.readTree(row.getString(5)));
                execution.setTargetTables(mapper.readTree(row.getString(6)));
                return ApiIngestionResult.success(read, written, mapper.readValue(row.getString(4), METRICS));
            }
        }
    }

    record SnapshotPublication(long taskId, long executionId, String batchId, String resourceId, String scope) {}

    static SnapshotPublication latestSnapshot(Connection connection, String target) throws SQLException {
        try (var statement = connection.prepareStatement("""
            SELECT task_id, execution_id, batch_id, metrics #>> '{snapshot,resource}', metrics #>> '{snapshot,scope}'
            FROM dts_api_ingestion_batch_receipt
            WHERE metrics #>> '{snapshot,target}' = ?
            ORDER BY execution_id DESC
            LIMIT 1
            """)) {
            statement.setQueryTimeout(10);
            statement.setString(1, target);
            try (var row = statement.executeQuery()) {
                return row.next()
                    ? new SnapshotPublication(row.getLong(1), row.getLong(2), row.getString(3), row.getString(4), row.getString(5))
                    : null;
            }
        }
    }

    static void write(Connection connection, ObjectMapper mapper, IngestionTask task, IngestionExecution execution,
        long rowsRead, long rowsWritten, Map<String, Object> metrics) throws Exception {
        try (var statement = connection.prepareStatement("INSERT INTO " + TABLE
            + " (task_id, execution_id, batch_id, config_checksum, rows_read, rows_written, metrics, source_tables, target_tables)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb)")) {
            statement.setQueryTimeout(10);
            statement.setLong(1, task.getId());
            statement.setLong(2, execution.getId());
            statement.setString(3, execution.getBatchId());
            statement.setString(4, execution.getEffectiveConfigChecksum());
            statement.setLong(5, rowsRead);
            statement.setLong(6, rowsWritten);
            statement.setString(7, mapper.writeValueAsString(metrics));
            statement.setString(8, mapper.writeValueAsString(execution.getSourceTables()));
            statement.setString(9, mapper.writeValueAsString(execution.getTargetTables()));
            statement.executeUpdate();
        }
    }

    private static boolean exists(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            statement.setQueryTimeout(10);
            statement.setString(1, TABLE);
            try (var row = statement.executeQuery()) { row.next(); return row.getBoolean(1); }
        }
    }

    private static void requireOwner(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT obj_description(to_regclass(?), 'pg_class')")) {
            statement.setQueryTimeout(10);
            statement.setString(1, TABLE);
            try (var row = statement.executeQuery()) {
                if (!row.next() || !OWNER.equals(row.getString(1))) throw new IllegalStateException("API_RECEIPT_STORE_COLLISION");
            }
        }
    }

    static void requireIdentity(IngestionTask task, IngestionExecution execution) {
        if (task == null || execution == null || task.getId() == null || execution.getId() == null || execution.getBatchId() == null
            || execution.getBatchId().isBlank() || execution.getEffectiveConfigChecksum() == null
            || execution.getEffectiveConfigChecksum().isBlank() || execution.getRuntimeControlSnapshot() == null
            || execution.getRuntimeControlSnapshot().path("apiCommitReceiptVersion").asInt() != 1)
            throw new IllegalStateException("API_RECEIPT_ORIGINAL_IDENTITY_REQUIRED");
    }
}
