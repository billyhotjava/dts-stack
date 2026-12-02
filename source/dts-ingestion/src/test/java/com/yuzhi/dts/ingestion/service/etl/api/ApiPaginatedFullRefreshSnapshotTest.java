package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ApiPaginatedFullRefreshSnapshotTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void snapshotConfigAllowsPaginatedFullRefreshAndRejectsIncremental() {
        Map<String, Object> pagedSource = Map.of(
            "baseUrl", "https://api.example.test",
            "resources", List.of(Map.of(
                "resourceId", "orders",
                "path", "/v1/orders",
                "method", "GET",
                "recordPath", "data.items",
                "targetTable", "ods_api_orders",
                "pagination", Map.of("type", "page", "pageParam", "page", "sizeParam", "pageSize", "pageSize", 2),
                "landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", false)
            ))
        );

        ApiSnapshotConfig resolved = ApiSnapshotConfig.resolve(pagedSource, "full_refresh");
        assertThat(resolved).isNotNull();
        assertThat(resolved.resourceId()).isEqualTo("orders");
        assertThat(resolved.paginated()).isTrue();
        assertThat(resolved.allowEmpty()).isFalse();

        assertThatThrownBy(() -> ApiSnapshotConfig.resolve(pagedSource, "incremental"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("单资源的全量采集");
    }

    @Test
    void paginatedFullRefreshStagesMultiplePagesWithSameExecutionIdAndPrunesPriorRowsOnlyOnPublish() throws Exception {
        List<String> executedSqls = new ArrayList<>();
        List<String> deleteParams = new ArrayList<>();
        List<String> stagedExecutionIds = new ArrayList<>();

        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(conn.getSchema()).thenReturn("public");
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.execute(anyString())).thenAnswer(inv -> {
            executedSqls.add(inv.getArgument(0, String.class));
            return true;
        });
        when(conn.prepareStatement(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            executedSqls.add(sql);
            PreparedStatement ps = mock(PreparedStatement.class);
            ResultSet rs = mock(ResultSet.class);
            when(ps.executeQuery()).thenReturn(rs);
            if (sql.contains("pg_try_advisory")) {
                when(rs.next()).thenReturn(true);
                when(rs.getBoolean(1)).thenReturn(true);
            } else if (sql.contains("obj_description")) {
                when(rs.next()).thenReturn(true);
                when(rs.getString(1)).thenReturn("dts:api-batch-receipt:v1");
                when(rs.getBoolean(2)).thenReturn(true);
            } else if (sql.contains("to_regclass")) {
                when(rs.next()).thenReturn(true);
                when(rs.getBoolean(1)).thenReturn(true);
            } else if (sql.contains("pg_catalog.pg_class")) {
                when(rs.next()).thenReturn(true);
                when(rs.getBoolean(1)).thenReturn(true);
            } else if (sql.contains("FROM dts_api_ingestion_batch_receipt")) {
                when(rs.next()).thenReturn(false);
            }
            if (sql.startsWith("INSERT INTO \"pg_temp\"")) {
                when(ps.executeBatch()).thenReturn(new int[] { 1 });
                org.mockito.Mockito.doAnswer(setInv -> {
                    if (Integer.valueOf(7).equals(setInv.getArgument(0))) {
                        stagedExecutionIds.add(setInv.getArgument(1, String.class));
                    }
                    return null;
                }).when(ps).setString(any(Integer.class), any());
            } else if (sql.contains("ON CONFLICT (_dts_source_resource, _dts_record_hash) DO UPDATE")) {
                when(ps.executeLargeUpdate()).thenReturn(2L);
            } else if (sql.startsWith("DELETE FROM")) {
                when(ps.executeLargeUpdate()).thenReturn(1L);
                org.mockito.Mockito.doAnswer(setInv -> {
                    deleteParams.add(setInv.getArgument(0) + "=" + setInv.getArgument(1));
                    return null;
                }).when(ps).setString(any(Integer.class), any());
            }
            return ps;
        });

        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenReturn(conn);
        ApiRawLandingService service = new ApiRawLandingService(metadata, objectMapper, new ApiProperties());

        ExecutionPlan plan = paginatedPlan();
        IngestionTask task = task();
        IngestionExecution exec = execution("exec-run-2", 200L);

        try (var session = service.openSession(plan, task, exec, new ApiExecutionWorkers.Control(), Map.of())) {
            // Paginated snapshot must return null snapshotReader so ApiIngestionExecutor loops all pages.
            assertThat(session.snapshotReader()).isNull();

            session.accept(page("orders", 1, "{\"id\":1}"));
            session.accept(page("orders", 2, "{\"id\":2}"));

            // Prior rows MUST NOT be deleted before publish (all pages succeeded).
            assertThat(executedSqls.stream().noneMatch(sql -> sql.startsWith("DELETE FROM"))).isTrue();

            var result = session.publish(r -> {});
            assertThat(result.rowsWritten()).isEqualTo(2L);
            assertThat(result.metrics()).containsEntry("orders.rowsDeleted", 1L);
            assertThat(result.metrics()).containsEntry("orders.rowsWritten", 2L);
        }

        // Both pages stamped with the same execution id.
        assertThat(stagedExecutionIds).containsExactly("exec-run-2", "exec-run-2");

        // Publish performed atomic upsert + stale prior-execution row pruning.
        assertThat(executedSqls).anyMatch(sql -> sql.contains("ON CONFLICT (_dts_source_resource, _dts_record_hash) DO UPDATE"));
        assertThat(executedSqls).anyMatch(sql ->
            sql.startsWith("DELETE FROM") && sql.contains("_dts_source_resource = ? AND _dts_execution_id IS DISTINCT FROM ?")
        );
        assertThat(deleteParams).contains("1=orders", "2=exec-run-2", "3=10");
    }

    @Test
    void paginatedFullRefreshLeavesTargetUntouchedWhenSecondPageFailsBeforePublish() throws Exception {
        List<String> executedSqls = new ArrayList<>();
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(conn.getSchema()).thenReturn("public");
        when(conn.createStatement()).thenReturn(stmt);
        when(conn.prepareStatement(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            executedSqls.add(sql);
            PreparedStatement ps = mock(PreparedStatement.class);
            ResultSet rs = mock(ResultSet.class);
            when(ps.executeQuery()).thenReturn(rs);
            if (sql.contains("pg_try_advisory")) {
                when(rs.next()).thenReturn(true);
                when(rs.getBoolean(1)).thenReturn(true);
            }
            if (sql.startsWith("INSERT INTO \"pg_temp\"")) {
                when(ps.executeBatch()).thenReturn(new int[] { 1 });
            }
            return ps;
        });

        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenReturn(conn);
        ApiRawLandingService service = new ApiRawLandingService(metadata, objectMapper, new ApiProperties());

        try (var session = service.openSession(paginatedPlan(), task(), execution("exec-fail", 201L), new ApiExecutionWorkers.Control(), Map.of())) {
            session.accept(page("orders", 1, "{\"id\":1}"));
            // Simulate page 2 HTTP failure: publish() is never invoked, session closes.
        }

        assertThat(executedSqls.stream().noneMatch(sql -> sql.startsWith("DELETE FROM"))).isTrue();
        assertThat(executedSqls.stream().noneMatch(sql -> sql.contains("ON CONFLICT (_dts_source_resource, _dts_record_hash) DO UPDATE"))).isTrue();
    }

    private ExecutionPlan paginatedPlan() {
        return new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of(
                "syncMode", "full_refresh",
                "sourceConfig", Map.of(
                    "baseUrl", "https://api.example.test",
                    "resources", List.of(Map.of(
                        "resourceId", "orders",
                        "path", "/v1/orders",
                        "method", "GET",
                        "recordPath", "data.items",
                        "targetTable", "public.ods_api_orders",
                        "pagination", Map.of("type", "page", "pageParam", "page", "sizeParam", "pageSize", "pageSize", 1),
                        "landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", false)
                    ))
                )
            ),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );
    }

    private IngestionTask task() {
        IngestionTask task = new IngestionTask();
        task.setId(10L);
        task.setName("paged-snapshot-task");
        task.setDestinationConfig(objectMapper.createObjectNode().put("jdbcUrl", "jdbc:postgresql://target/biadmin"));
        return task;
    }

    private IngestionExecution execution(String execId, Long id) {
        IngestionExecution execution = new IngestionExecution();
        execution.setId(id);
        execution.setExecutionId(execId);
        execution.setBatchId("batch-" + id);
        execution.setEffectiveConfigChecksum("chk-1");
        execution.setRuntimeControlSnapshot(objectMapper.createObjectNode().put("apiCommitReceiptVersion", 1));
        return execution;
    }

    private ApiHttpEngine.ApiHttpResult page(String resourceId, int pageNo, String recordJson) throws Exception {
        byte[] body = ("{\"data\":{\"items\":[" + recordJson + "]}}").getBytes(StandardCharsets.UTF_8);
        return new ApiHttpEngine.ApiHttpResult(
            resourceId,
            URI.create("https://api.example.test/v1/orders?page=" + pageNo + "&pageSize=1"),
            200,
            Map.of(),
            body,
            1,
            pageNo,
            List.of(objectMapper.readTree(recordJson)),
            null
        );
    }
}
