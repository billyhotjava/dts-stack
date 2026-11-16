package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/** Current file coverage manifests, committed in the same target transaction as the rows. */
final class FileScopeLedger {
    private static final String HEAD = "\"public\".\"dts_file_scope_head\"";
    private static final String BATCH = "\"public\".\"dts_file_scope_batch\"";
    private static final String OWNER = "dts:file-scope:v1";
    record View(String batchId, String fileHash, String checksum, long rows, boolean legacyRows) {}
    private FileScopeLedger() {}

    static long objectId(Connection c, String target) throws SQLException {
        try (var q = c.prepareStatement("select to_regclass(?)::oid::bigint")) {
            q.setQueryTimeout(10); q.setString(1, target);
            try (var r = q.executeQuery()) { r.next(); return r.getLong(1); }
        }
    }

    static View inspect(Connection c, String target, long oid, Long taskId, String scope, String period) throws SQLException {
        boolean exists = exists(c);
        String batch = null, hash = null, checksum = null;
        long rows = 0;
        if (exists && taskId != null) {
            requireOwner(c);
            try (var q = c.prepareStatement("select batch_id,file_hash,config_checksum from " + HEAD
                + " where target_oid=? and task_id=? and scope_code=? and period_code=?")) {
                bindScope(q, oid, taskId, scope, period);
                try (var r = q.executeQuery()) {
                    if (r.next()) { batch = r.getString(1); hash = r.getString(2); checksum = r.getString(3); }
                }
            }
            try (var q = c.prepareStatement("select coalesce(sum(row_count),0) from " + BATCH
                + " where target_oid=? and task_id=? and scope_code=? and period_code=?")) {
                bindScope(q, oid, taskId, scope, period);
                try (var r = q.executeQuery()) { r.next(); rows = r.getLong(1); }
            }
        }
        boolean legacy = false;
        if (taskId != null && oid != 0) {
            String tracked = exists ? " and not exists(select 1 from " + BATCH + " b where b.target_oid=?"
                + " and b.task_id=? and b.batch_id=cast(t.\"_dts_batch_id\" as text))" : "";
            try (var q = c.prepareStatement("select exists(select 1 from " + target
                + " t where cast(t.\"_dts_task_id\" as text)=?" + tracked + ")")) {
                q.setQueryTimeout(10); q.setString(1, taskId.toString());
                if (exists) { q.setLong(2, oid); q.setLong(3, taskId); }
                try (var r = q.executeQuery()) { r.next(); legacy = r.getBoolean(1); }
            }
        }
        return new View(batch, hash, checksum, rows, legacy);
    }

    static void preflight(Connection c, String target, Long taskId, FileBatchScope scope,
                          String fileHash, String checksum) throws SQLException {
        long oid = objectId(c, target);
        if (scope == null) {
            if (exists(c)) {
                requireOwner(c);
                try (var q = c.prepareStatement("select exists(select 1 from " + HEAD + " where target_oid=? and task_id=?)")) {
                    q.setQueryTimeout(10); q.setLong(1, oid); q.setLong(2, taskId);
                    try (var r = q.executeQuery()) {
                        r.next();
                        if (r.getBoolean(1)) throw new IllegalStateException(
                            "FILE_SCOPE_MODE_CHANGE_REQUIRES_REVIEW：本任务已有期次批次，请继续按范围写入或另建任务");
                    }
                }
            }
            return;
        }
        if (scope.expectedObjectId() != null && scope.expectedObjectId() != oid)
            throw new IllegalStateException("FILE_SCOPE_TARGET_CHANGED：目标表已变化，请重新预览");
        if (checksum == null || checksum.isBlank()) throw new IllegalStateException("FILE_SCOPE_REVISION_REQUIRED");
        View current = inspect(c, target, oid, taskId, scope.scopeCode(), scope.periodCode());
        if (current.legacyRows()) throw new IllegalStateException(
            "FILE_SCOPE_LEGACY_ROWS：本任务存在未标识范围的历史数据，请先核对归属或另建任务");
        boolean samePayload = Objects.equals(current.fileHash(), fileHash) && Objects.equals(current.checksum(), checksum);
        if (!Objects.equals(current.batchId(), scope.expectedBatchId()) && !samePayload)
            throw new IllegalStateException("FILE_SCOPE_VERSION_CONFLICT：该范围已有更新批次，请重新预览确认");
    }

    static void deleteSuperseded(Connection c, String target, ModelFileBatch batch, FileBatchScope scope,
                                 String checksum) throws SQLException {
        ensureTables(c);
        preflight(c, target, Long.valueOf(batch.taskId()), scope, batch.fileHash(), checksum);
        long oid = objectId(c, target);
        String sameFile = batch.mode() == FileLoadMode.APPEND ? " and file_hash=?" : "";
        try (var q = c.prepareStatement("delete from " + target + " where cast(\"_dts_task_id\" as text)=?"
            + " and cast(\"_dts_batch_id\" as text) in(select batch_id from " + BATCH
            + " where target_oid=? and task_id=? and scope_code=? and period_code=?" + sameFile + ")")) {
            q.setQueryTimeout(60); q.setString(1, batch.taskId()); q.setLong(2, oid); q.setLong(3, Long.parseLong(batch.taskId()));
            q.setString(4, scope.scopeCode()); q.setString(5, scope.periodCode());
            if (batch.mode() == FileLoadMode.APPEND) q.setString(6, batch.fileHash());
            q.executeUpdate();
        }
        try (var q = c.prepareStatement("delete from " + BATCH
            + " where target_oid=? and task_id=? and scope_code=? and period_code=?" + sameFile)) {
            bindScope(q, oid, Long.parseLong(batch.taskId()), scope.scopeCode(), scope.periodCode());
            if (batch.mode() == FileLoadMode.APPEND) q.setString(5, batch.fileHash());
            q.executeUpdate();
        }
    }

    static void record(Connection c, String target, ModelFileBatch batch, FileBatchScope scope,
                       IngestionExecution execution, int rows) throws SQLException {
        long oid = objectId(c, target);
        String suffix = "(target_oid,task_id,scope_code,period_code,batch_id,execution_id,file_hash,config_checksum";
        try (var q = c.prepareStatement("insert into " + BATCH + suffix
            + ",row_count) values(?,?,?,?,?,?,?,?,?)")) {
            bindScope(q, oid, Long.parseLong(batch.taskId()), scope.scopeCode(), scope.periodCode());
            bindBatch(q, batch, execution); q.setLong(9, rows); q.executeUpdate();
        }
        try (var q = c.prepareStatement("insert into " + HEAD + suffix + ") values(?,?,?,?,?,?,?,?)"
            + " on conflict(target_oid,task_id,scope_code,period_code) do update set batch_id=excluded.batch_id,"
            + "execution_id=excluded.execution_id,file_hash=excluded.file_hash,config_checksum=excluded.config_checksum,updated_at=current_timestamp")) {
            bindScope(q, oid, Long.parseLong(batch.taskId()), scope.scopeCode(), scope.periodCode());
            bindBatch(q, batch, execution); q.executeUpdate();
        }
    }

    private static void bindBatch(java.sql.PreparedStatement q, ModelFileBatch batch, IngestionExecution execution) throws SQLException {
        q.setString(5, batch.batchId()); q.setLong(6, execution.getId());
        q.setString(7, batch.fileHash()); q.setString(8, execution.getEffectiveConfigChecksum());
    }

    private static void bindScope(java.sql.PreparedStatement q, long oid, Long taskId, String scope, String period) throws SQLException {
        q.setQueryTimeout(10); q.setLong(1, oid); q.setLong(2, taskId); q.setString(3, scope); q.setString(4, period);
    }

    private static boolean exists(Connection c) throws SQLException {
        try (var q = c.prepareStatement("select to_regclass(?) is not null,to_regclass(?) is not null")) {
            q.setQueryTimeout(10); q.setString(1, HEAD); q.setString(2, BATCH);
            try (var r = q.executeQuery()) {
                r.next();
                if (r.getBoolean(1) != r.getBoolean(2)) throw new IllegalStateException("FILE_SCOPE_LEDGER_INCOMPLETE");
                return r.getBoolean(1);
            }
        }
    }

    private static void requireOwner(Connection c) throws SQLException {
        for (String table : new String[]{HEAD, BATCH}) {
            try (var q = c.prepareStatement("select obj_description(to_regclass(?),'pg_class')")) {
                q.setQueryTimeout(10); q.setString(1, table);
                try (var r = q.executeQuery()) {
                    r.next();
                    if (!OWNER.equals(r.getString(1))) throw new IllegalStateException("FILE_SCOPE_LEDGER_COLLISION");
                }
            }
        }
    }

    private static void ensureTables(Connection c) throws SQLException {
        if (!exists(c)) {
            try (var s = c.createStatement()) {
                s.setQueryTimeout(10);
                s.execute("select pg_advisory_xact_lock(hashtext('dts:file-scope:v1'))");
                if (!exists(c)) {
                    String common = "target_oid bigint not null,task_id bigint not null,scope_code varchar(128) not null,"
                        + "period_code varchar(128) not null,batch_id varchar(128) not null,execution_id bigint not null,"
                        + "file_hash varchar(128) not null,config_checksum varchar(128) not null,updated_at timestamptz not null default current_timestamp,";
                    s.execute("create table " + HEAD + "(" + common + "primary key(target_oid,task_id,scope_code,period_code))");
                    s.execute("create table " + BATCH + "(" + common + "row_count bigint not null check(row_count>=0),"
                        + "primary key(target_oid,task_id,scope_code,period_code,batch_id))");
                    s.execute("create index dts_file_scope_batch_owner on " + BATCH + "(target_oid,task_id,batch_id)");
                    s.execute("comment on table " + HEAD + " is '" + OWNER + "'");
                    s.execute("comment on table " + BATCH + " is '" + OWNER + "'");
                }
            }
        }
        requireOwner(c);
    }
}
