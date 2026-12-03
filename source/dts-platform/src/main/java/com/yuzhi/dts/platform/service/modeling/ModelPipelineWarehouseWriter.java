package com.yuzhi.dts.platform.service.modeling;

import static com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.invalid;
import static com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.quoted;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory.RuntimeTarget;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.BatchInput;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.TargetIdentity;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.WriteResult;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Append an admitted output group and its idempotency receipt in the same warehouse transaction. */
@Component
final class ModelPipelineWarehouseWriter {

    private static final String RECEIPTS = "__dts_control.pipeline_stage_group_receipt";
    private static final int BATCH_SIZE = 200;
    private static final int MAX_GROUP_ROWS = 1_000_000;
    private static final int TIMEOUT_SECONDS = 120;
    private static final TypeReference<List<WriteResult>> RESULTS = new TypeReference<>() {};

    private final DbtTargetConnectionFactory connections;
    private final ObjectMapper json;

    ModelPipelineWarehouseWriter(DbtTargetConnectionFactory connections, ObjectMapper json) {
        this.connections = connections;
        this.json = json;
    }

    record Output(String stageId, CatalogDataset target, List<String> fields, String sql, List<CatalogDataset> sources, List<BatchInput> batches) {}

    List<WriteResult> write(RuntimeTarget runtime, TargetIdentity pin, String tenant, UUID runId, String groupKey, List<Output> outputs) {
        String signature = signature(pin, outputs);
        try (Connection destination = connections.open(runtime)) {
            destination.setAutoCommit(false);
            try {
                configure(destination, pin.database());
                ensureReceiptTable(destination);
                List<WriteResult> existing = claim(destination, tenant, runId, groupKey, signature);
                if (existing != null) {
                    destination.commit();
                    return existing;
                }

                List<WriteResult> results = new ArrayList<>();
                try (Connection source = connections.open(runtime)) {
                    source.setReadOnly(true);
                    source.setAutoCommit(false);
                    sql(source, "set transaction isolation level repeatable read read only");
                    configure(source, pin.database());
                    lockOutputTables(destination, outputs);
                    for (BatchInput batch : outputs.stream().flatMap(output -> output.batches().stream()).distinct().toList()) {
                        requireIntactBatch(source, batch);
                    }
                    long processed = 0;
                    for (Output output : outputs) {
                        for (CatalogDataset input : output.sources()) {
                            requirePhysicalTable(source, input);
                        }
                        long count = append(source, destination, output, MAX_GROUP_ROWS - processed);
                        processed += count;
                        results.add(new WriteResult(output.stageId(), output.target().getId(), count));
                    }
                    source.rollback();
                }

                saveReceipt(destination, tenant, runId, groupKey, results);
                destination.commit();
                return List.copyOf(results);
            } catch (SQLException | RuntimeException error) {
                try {
                    destination.rollback();
                } catch (SQLException rollback) {
                    error.addSuppressed(rollback);
                }
                throw error;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("无法确认编排写入已提交。重试同一次运行会先核对目标库回执", failure);
        }
    }

    private static void configure(Connection connection, String expectedDatabase) throws SQLException {
        if (!expectedDatabase.equals(connection.getCatalog())) {
            throw invalid("仓库连接的实际数据库与已固定目标不一致");
        }
        sql(connection, "set local search_path = pg_catalog");
        sql(connection, "set local lock_timeout = '5s'");
        sql(connection, "set local statement_timeout = '" + TIMEOUT_SECONDS + "s'");
    }

    private static void ensureReceiptTable(Connection connection) throws SQLException {
        if (receiptTableExists(connection)) {
            requireReceiptOwner(connection);
            return;
        }
        // Coordinates first-time initialization with other instances and the dbt-owned control schema.
        sql(connection, "select pg_advisory_xact_lock(hashtext(current_database()), hashtext('__dts_control.model_data_receipt'))");
        sql(connection, "create schema if not exists __dts_control authorization current_user");
        try (var statement = connection.prepareStatement("""
            select nspowner = (select oid from pg_roles where rolname=current_user)
              from pg_namespace where nspname='__dts_control'
            """); var rows = statement.executeQuery()) {
            if (!rows.next() || !rows.getBoolean(1)) {
                throw invalid("数仓执行账户不是受管编排回执模式的所有者");
            }
        }
        sql(connection, "revoke all on schema __dts_control from public");
        sql(connection, """
            create table if not exists __dts_control.pipeline_stage_group_receipt (
                tenant_id text not null,
                run_id uuid not null,
                group_key varchar(80) not null,
                input_checksum varchar(64) not null,
                outputs jsonb,
                primary key (tenant_id, run_id, group_key)
            )
            """);
        requireReceiptOwner(connection);
        sql(connection, "revoke all on " + RECEIPTS + " from public");
    }

    private static boolean receiptTableExists(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("select to_regclass(?) is not null")) {
            statement.setString(1, RECEIPTS);
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getBoolean(1);
            }
        }
    }

    private static void requireReceiptOwner(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("""
            select r.relkind = 'r' and r.relowner = (select oid from pg_roles where rolname=current_user) and r.relowner=n.nspowner
              from pg_class r join pg_namespace n on r.relnamespace=n.oid
             where n.nspname='__dts_control' and r.relname='pipeline_stage_group_receipt'
            """); var rows = statement.executeQuery()) {
            if (!rows.next() || !rows.getBoolean(1)) {
                throw invalid("目标库的编排回执表不受当前执行账户管理");
            }
        }
    }

    private List<WriteResult> claim(Connection connection, String tenant, UUID runId, String group, String checksum) throws SQLException {
        try (var insert = connection.prepareStatement("""
            insert into __dts_control.pipeline_stage_group_receipt (tenant_id, run_id, group_key, input_checksum)
            values (?, ?, ?, ?) on conflict do nothing
            """)) {
            bindKey(insert, tenant, runId, group);
            insert.setString(4, checksum);
            if (insert.executeUpdate() == 1) {
                return null;
            }
        }
        try (var select = connection.prepareStatement("""
            select input_checksum, outputs from __dts_control.pipeline_stage_group_receipt
             where tenant_id=? and run_id=? and group_key=?
            """)) {
            bindKey(select, tenant, runId, group);
            try (var rows = select.executeQuery()) {
                if (!rows.next() || !checksum.equals(rows.getString(1)) || rows.getString(2) == null) {
                    throw invalid("编排执行编号已被不同的输入版本或不完整回执占用");
                }
                try {
                    return json.readValue(rows.getString(2), RESULTS);
                } catch (JsonProcessingException malformed) {
                    throw new IllegalStateException("数仓编排写入回执格式无效", malformed);
                }
            }
        }
    }

    private void saveReceipt(Connection connection, String tenant, UUID runId, String group, List<WriteResult> results) throws SQLException {
        try (var update = connection.prepareStatement("""
            update __dts_control.pipeline_stage_group_receipt set outputs=cast(? as jsonb)
             where tenant_id=? and run_id=? and group_key=? and outputs is null
            """)) {
            update.setString(1, encode(results));
            update.setString(2, tenant);
            update.setObject(3, runId);
            update.setString(4, group);
            if (update.executeUpdate() != 1) {
                throw invalid("无法写入唯一的编排执行回执");
            }
        }
    }

    private static void bindKey(PreparedStatement statement, String tenant, UUID runId, String group) throws SQLException {
        statement.setString(1, tenant);
        statement.setObject(2, runId);
        statement.setString(3, group);
    }

    private String signature(TargetIdentity pin, List<Output> outputs) {
        var contract = outputs.stream()
            .map(output -> List.of(output.stageId(), output.target().getId(), qualified(output.target()),
                output.fields(), output.sql(), output.sources().stream().map(CatalogDataset::getId).sorted().toList(),
                output.batches().stream().map(batch -> List.of(batch.dataset().getId(), batch.taskId(), batch.batchId(), batch.rowsWritten())).toList()))
            .toList();
        return ModelRunPlanSqlCompiler.sha256(encode(List.of(pin, contract)));
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法编码编排写入回执", failure);
        }
    }

    private static void lockOutputTables(Connection connection, List<Output> outputs) throws SQLException {
        for (Output output : outputs.stream().sorted(Comparator.comparing(item -> qualified(item.target()))).toList()) {
            requirePhysicalTable(connection, output.target());
            sql(connection, "lock table " + qualified(output.target()) + " in share row exclusive mode");
        }
    }

    private static void requirePhysicalTable(Connection connection, CatalogDataset asset) throws SQLException {
        String schema = asset.getHiveDatabase().toLowerCase(Locale.ROOT);
        if (schema.startsWith("pg_") || schema.equals("information_schema") || schema.equals("__dts_control")) {
            throw invalid("编排不能读写数据库系统表或平台运行回执");
        }
        try (var statement = connection.prepareStatement("""
            select c.relkind in ('r', 'p') and not c.relrowsecurity
              from pg_class c join pg_namespace n on n.oid=c.relnamespace
             where n.nspname=? and c.relname=?
            """)) {
            statement.setString(1, asset.getHiveDatabase());
            statement.setString(2, asset.getHiveTable());
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || !rows.getBoolean(1)) {
                    throw invalid("编排只能读写无独立行级授权的 PostgreSQL 受管表");
                }
            }
        }
    }

    private static void requireIntactBatch(Connection connection, BatchInput batch) throws SQLException {
        requirePhysicalTable(connection, batch.dataset());
        try (var statement = connection.prepareStatement("select count(*) from (select 1 from " + qualified(batch.dataset())
            + " where cast(\"_dts_task_id\" as text)=? and cast(\"_dts_batch_id\" as text)=? limit ?) as batch_rows")) {
            statement.setString(1, batch.taskId().toString());
            statement.setString(2, batch.batchId());
            statement.setLong(3, batch.rowsWritten() == Long.MAX_VALUE ? Long.MAX_VALUE : batch.rowsWritten() + 1L);
            try (var rows = statement.executeQuery()) {
                rows.next();
                if (rows.getLong(1) != batch.rowsWritten()) {
                    throw invalid("已提交的上游批次已变化，无法完整读取原始阶段结果");
                }
            }
        }
    }

    private static long append(Connection source, Connection destination, Output output, long availableRows) throws SQLException {
        List<String> fields = output.fields();
        String columns = fields.stream().map(ModelPipelineDataStageExecutor::quoted).collect(Collectors.joining(", "));
        String parameters = String.join(", ", java.util.Collections.nCopies(fields.size(), "?"));
        try (PreparedStatement select = source.prepareStatement(output.sql());
             PreparedStatement insert = destination.prepareStatement("insert into " + qualified(output.target()) + " (" + columns + ") values (" + parameters + ")")) {
            select.setFetchSize(BATCH_SIZE);
            select.setQueryTimeout(TIMEOUT_SECONDS);
            insert.setQueryTimeout(TIMEOUT_SECONDS);
            try (ResultSet rows = select.executeQuery()) {
                var metadata = rows.getMetaData();
                if (metadata.getColumnCount() != fields.size()) {
                    throw invalid("加工查询返回字段数与已发布模型不一致");
                }
                for (int index = 1; index <= fields.size(); index++) {
                    if (!fields.get(index - 1).equals(metadata.getColumnLabel(index))) {
                        throw invalid("加工查询返回列名与已发布模型输出不一致");
                    }
                }
                long count = 0;
                while (rows.next()) {
                    if (++count > availableRows) {
                        throw invalid("编排输出超过单次运行的数据量限额，本次写入已回滚");
                    }
                    for (int index = 1; index <= fields.size(); index++) {
                        insert.setObject(index, rows.getObject(index));
                    }
                    insert.addBatch();
                    if (count % BATCH_SIZE == 0) {
                        executeBatch(insert);
                    }
                }
                if (count % BATCH_SIZE != 0) {
                    executeBatch(insert);
                }
                return count;
            }
        }
    }

    private static void executeBatch(PreparedStatement statement) throws SQLException {
        for (int count : statement.executeBatch()) {
            if (count != 1 && count != Statement.SUCCESS_NO_INFO) {
                throw new SQLException("写入目标的行数与加工结果不一致");
            }
        }
    }

    private static String qualified(CatalogDataset asset) {
        return quoted(asset.getHiveDatabase()) + "." + quoted(asset.getHiveTable());
    }

    private static void sql(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.setQueryTimeout(TIMEOUT_SECONDS);
            statement.execute(sql);
        }
    }
}
