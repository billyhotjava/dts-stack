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

class ApiBusinessKeyUpsertTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void upsertWriteModeComputesDeterministicBusinessKeyAndExecutesOnConflictDoUpdate() throws Exception {
        List<String> executedSqls = new ArrayList<>();
        List<String> boundBusinessKeys = new ArrayList<>();

        Connection conn = mockConnection(executedSqls, boundBusinessKeys, false);
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenReturn(conn);

        ApiRawLandingService service = new ApiRawLandingService(metadata, objectMapper, new ApiProperties());

        ExecutionPlan plan = upsertPlan("upsert", List.of("tenant_id", "meta.order_id"));
        try (var session = service.openSession(plan, task(), execution("exec-upsert-1", 301L), new ApiExecutionWorkers.Control(), Map.of())) {
            session.accept(page("orders", 1, "{\"tenant_id\":\"T1\",\"meta\":{\"order_id\":\"O-100\"},\"status\":\"NEW\"}"));
            session.accept(page("orders", 2, "{\"tenant_id\":\"T1\",\"meta\":{\"order_id\":\"O-100\"},\"status\":\"PAID\"}"));
            var result = session.publish(r -> {});

            assertThat(result.rowsWritten()).isEqualTo(1L);
            assertThat(result.metrics()).containsEntry("orders.writeMode", "upsert");
            assertThat(result.metrics()).containsEntry("orders.businessKeyFields", List.of("tenant_id", "meta.order_id"));
        }

        // Deterministic composite business key bound for both records
        assertThat(boundBusinessKeys).containsExactly("[\"T1\",\"O-100\"]", "[\"T1\",\"O-100\"]");

        // Stage table includes _dts_business_key + unique constraint
        assertThat(executedSqls).anyMatch(sql ->
            sql.startsWith("CREATE TEMPORARY TABLE")
                && sql.contains("_dts_business_key TEXT")
                && sql.contains("UNIQUE (_dts_source_resource, _dts_business_key)")
        );
        // Stage insert upserts duplicates within the same run
        assertThat(executedSqls).anyMatch(sql ->
            sql.startsWith("INSERT INTO \"pg_temp\"")
                && sql.contains("ON CONFLICT (_dts_source_resource, _dts_business_key) DO UPDATE SET")
        );
        // Target DDL ensures _dts_business_key column and unique index
        assertThat(executedSqls).anyMatch(sql ->
            sql.contains("ALTER TABLE") && sql.contains("ADD COLUMN IF NOT EXISTS _dts_business_key TEXT")
        );
        assertThat(executedSqls).anyMatch(sql ->
            sql.contains("CREATE UNIQUE INDEX IF NOT EXISTS")
                && sql.contains("(_dts_source_resource, _dts_business_key)")
        );
        // Publish SQL performs business-key ON CONFLICT DO UPDATE updating raw record, hash, import time, execution id
        assertThat(executedSqls).anyMatch(sql ->
            sql.contains("ON CONFLICT (_dts_source_resource, _dts_business_key) DO UPDATE SET")
                && sql.contains("_dts_raw_record = EXCLUDED._dts_raw_record")
                && sql.contains("_dts_record_hash = EXCLUDED._dts_record_hash")
                && sql.contains("_dts_import_time = EXCLUDED._dts_import_time")
                && sql.contains("_dts_execution_id = EXCLUDED._dts_execution_id")
        );
    }

    @Test
    void incrementalUpdateWriteModeAliasWithCommaSeparatedPrimaryKeyFieldsTriggersUpsert() throws Exception {
        List<String> executedSqls = new ArrayList<>();
        List<String> boundBusinessKeys = new ArrayList<>();

        Connection conn = mockConnection(executedSqls, boundBusinessKeys, true);
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenReturn(conn);

        ApiRawLandingService service = new ApiRawLandingService(metadata, objectMapper, new ApiProperties());

        ExecutionPlan plan = new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of(
                "syncMode", "incremental",
                "sourceConfig", Map.of(
                    "baseUrl", "https://api.example.test",
                    "resources", List.of(Map.of(
                        "resourceId", "orders",
                        "path", "/v1/orders",
                        "method", "GET",
                        "targetTable", "public.ods_api_orders",
                        "landing", Map.of(
                            "writeMode", "INCREMENTAL_UPDATE",
                            "primaryKeyFields", "order_id"
                        )
                    ))
                )
            ),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("cursor", "updated_at", "task_success"),
            Map.of("engine", "api-http")
        );

        try (var session = service.openSession(plan, task(), execution("exec-upsert-2", 302L), new ApiExecutionWorkers.Control(), Map.of())) {
            session.accept(page("orders", 1, "{\"order_id\":9001,\"amount\":55}"));
            session.publish(r -> {});
        }

        assertThat(boundBusinessKeys).containsExactly("9001");
        assertThat(executedSqls).anyMatch(sql ->
            sql.contains("INSERT INTO \"public\".\"ods_api_orders\"")
                && sql.contains("ON CONFLICT (_dts_source_resource, _dts_business_key) DO UPDATE SET")
        );
        // When column and unique index already exist, no ALTER TABLE / CREATE UNIQUE INDEX DDL is issued
        assertThat(executedSqls).noneMatch(sql -> sql.contains("ADD COLUMN IF NOT EXISTS _dts_business_key"));
    }

    @Test
    void upsertWriteModeRejectsMissingBusinessKeyFields() {
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        ApiRawLandingService service = new ApiRawLandingService(metadata, objectMapper, new ApiProperties());

        ExecutionPlan missingKeyPlan = upsertPlan("upsert", List.of());

        assertThatThrownBy(() ->
            service.openSession(missingKeyPlan, task(), execution("exec-invalid", 303L), new ApiExecutionWorkers.Control(), Map.of())
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("businessKeyFields");
    }

    @Test
    void appendDedupBehaviorRemainsUntouchedWithoutBusinessKeyDdlOrUpsert() throws Exception {
        List<String> executedSqls = new ArrayList<>();
        List<String> boundBusinessKeys = new ArrayList<>();

        Connection conn = mockConnection(executedSqls, boundBusinessKeys, false);
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenReturn(conn);

        ApiRawLandingService service = new ApiRawLandingService(metadata, objectMapper, new ApiProperties());

        ExecutionPlan appendPlan = new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of(
                "syncMode", "incremental",
                "sourceConfig", Map.of(
                    "baseUrl", "https://api.example.test",
                    "resources", List.of(Map.of(
                        "resourceId", "orders",
                        "path", "/v1/orders",
                        "method", "GET",
                        "targetTable", "public.ods_api_orders",
                        "landing", Map.of("writeMode", "append_dedup")
                    ))
                )
            ),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );

        try (var session = service.openSession(appendPlan, task(), execution("exec-append-1", 304L), new ApiExecutionWorkers.Control(), Map.of())) {
            session.accept(page("orders", 1, "{\"order_id\":\"O-1\"}"));
            session.publish(r -> {});
        }

        assertThat(boundBusinessKeys).isEmpty();
        assertThat(executedSqls).noneMatch(sql -> sql.contains("_dts_business_key"));
        assertThat(executedSqls).anyMatch(sql ->
            sql.contains("ON CONFLICT (_dts_source_resource, _dts_record_hash) DO NOTHING")
        );
    }

    @Test
    void computeBusinessKeyHandlesSingleCompositeNestedAndMissingFieldsDeterministically() throws Exception {
        ApiRawLandingService service = new ApiRawLandingService(mock(JdbcMetadataService.class), objectMapper, new ApiProperties());

        String single = service.computeBusinessKey(objectMapper.readTree("{\"id\":\"A-1\"}"), List.of("id"), "h1");
        assertThat(single).isEqualTo("A-1");

        String composite = service.computeBusinessKey(
            objectMapper.readTree("{\"org\":\"HQ\",\"meta\":{\"seq\":7}}"),
            List.of("org", "meta.seq"),
            "h2"
        );
        assertThat(composite).isEqualTo("[\"HQ\",\"7\"]");

        String missingFallback = service.computeBusinessKey(
            objectMapper.readTree("{\"other\":\"x\"}"),
            List.of("id"),
            "deadbeef"
        );
        assertThat(missingFallback).isEqualTo("__hash__:deadbeef");
    }

    private Connection mockConnection(
        List<String> executedSqls,
        List<String> boundBusinessKeys,
        boolean businessKeyAlreadyReady
    ) throws Exception {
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
            } else if (sql.contains("business_key_column")) {
                when(rs.next()).thenReturn(true);
                when(rs.getBoolean("business_key_column")).thenReturn(businessKeyAlreadyReady);
                when(rs.getBoolean("business_key_index")).thenReturn(businessKeyAlreadyReady);
            } else if (sql.contains("to_regclass")) {
                when(rs.next()).thenReturn(true);
                when(rs.getBoolean("table_exists")).thenReturn(true);
                when(rs.getBoolean("task_column")).thenReturn(true);
                when(rs.getBoolean("publication_index")).thenReturn(true);
            } else if (sql.contains("pg_catalog.pg_class")) {
                when(rs.next()).thenReturn(true);
                when(rs.getBoolean(1)).thenReturn(true);
            } else if (sql.contains("FROM dts_api_ingestion_batch_receipt")) {
                when(rs.next()).thenReturn(false);
            }
            if (sql.startsWith("INSERT INTO \"pg_temp\"")) {
                when(ps.executeBatch()).thenReturn(new int[] { 1 });
                org.mockito.Mockito.doAnswer(setInv -> {
                    if (Integer.valueOf(13).equals(setInv.getArgument(0))) {
                        boundBusinessKeys.add(setInv.getArgument(1, String.class));
                    }
                    return null;
                }).when(ps).setString(any(Integer.class), any());
            } else if (sql.contains("ON CONFLICT (_dts_source_resource, _dts_business_key) DO UPDATE")) {
                when(ps.executeLargeUpdate()).thenReturn(1L);
            } else if (sql.contains("ON CONFLICT (_dts_source_resource, _dts_record_hash) DO NOTHING")) {
                when(ps.executeLargeUpdate()).thenReturn(1L);
            }
            return ps;
        });
        return conn;
    }

    private ExecutionPlan upsertPlan(String writeMode, List<String> businessKeyFields) {
        return new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of(
                "syncMode", "incremental",
                "sourceConfig", Map.of(
                    "baseUrl", "https://api.example.test",
                    "resources", List.of(Map.of(
                        "resourceId", "orders",
                        "path", "/v1/orders",
                        "method", "GET",
                        "targetTable", "public.ods_api_orders",
                        "landing", Map.of(
                            "writeMode", writeMode,
                            "businessKeyFields", businessKeyFields
                        )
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
        task.setName("api-upsert-task");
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
        byte[] body = ("{\"items\":[" + recordJson + "]}").getBytes(StandardCharsets.UTF_8);
        return new ApiHttpEngine.ApiHttpResult(
            resourceId,
            URI.create("https://api.example.test/v1/orders?page=" + pageNo),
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
