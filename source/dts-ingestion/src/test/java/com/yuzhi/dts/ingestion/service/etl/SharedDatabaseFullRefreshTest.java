package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class SharedDatabaseFullRefreshTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void configureSharedDbRedirectsWriterToIsolatedStagingTableWithoutAlterColumnDefaultOrGlobalDelete() {
        String bindingId = UUID.randomUUID().toString();
        Map<String, Object> binding = Map.of(
            "schemaName", "ods",
            "tableName", "ods_orders",
            "stageTableName", "_dts_model_refresh_77",
            "bindingId", bindingId
        );
        Map<String, Object> conn = new LinkedHashMap<>();
        conn.put("jdbcUrl", List.of("jdbc:postgresql://localhost:5432/lake"));
        conn.put("table", List.of("ods.ods_orders"));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("connection", new ArrayList<>(List.of(conn)));
        params.put("postSql", List.of("DELETE FROM ods.ods_orders"));
        Map<String, Object> writer = new LinkedHashMap<>();
        writer.put("name", "postgresqlwriter");
        writer.put("parameter", params);
        Map<String, Object> job = new LinkedHashMap<>();
        job.put("job", Map.of("content", List.of(Map.of("writer", writer))));

        AtomicModelRefreshPlan.configureSharedDb(job, List.of(binding), Map.of("executionId", 77L));

        assertThat(conn.get("table")).isEqualTo(List.of("\"ods\".\"_dts_model_refresh_77\""));
        assertThat(params).doesNotContainKey("postSql");
        @SuppressWarnings("unchecked")
        List<String> preSql = (List<String>) params.get("preSql");
        assertThat(preSql).hasSize(1);
        assertThat(preSql.getFirst())
            .contains("CREATE TABLE \"ods\".\"_dts_model_refresh_77\" (LIKE \"ods\".\"ods_orders\"")
            .doesNotContain("ALTER COLUMN")
            .doesNotContain("SET DEFAULT");
    }

    @Test
    void replaceSharedDbTableDeletesOnlyOwnTaskIdRowsAndExplicitlyInjectsTaskAndExecutionId() throws Exception {
        String bindingId = UUID.randomUUID().toString();
        JsonNode binding = mapper.readTree("""
            {
              "schemaVersion": 1,
              "mode": "DB_SHARED_FULL_REFRESH",
              "dataSourceId": "%s",
              "databaseName": "lake",
              "schemaName": "ods",
              "tableName": "ods_orders",
              "stageTableName": "_dts_model_refresh_88",
              "objectId": 5001,
              "schemaFingerprint": "fp-1",
              "bindingId": "%s"
            }
            """.formatted(UUID.randomUUID(), bindingId));

        IngestionTask task = new IngestionTask();
        task.setId(42L);
        task.setSyncMode("full_refresh");
        task.setSourceType("mysqlreader");

        IngestionExecution execution = new IngestionExecution();
        execution.setId(88L);
        execution.setBatchId("batch-88");
        execution.setRowsWritten(3L);

        Connection connection = mock(Connection.class);
        when(connection.getCatalog()).thenReturn("lake");
        Statement stmt = mock(Statement.class);
        when(connection.createStatement()).thenReturn(stmt);

        // Stage owner marker
        PreparedStatement ownerStmt = mock(PreparedStatement.class);
        ResultSet ownerRs = mock(ResultSet.class);
        when(connection.prepareStatement("select obj_description(to_regclass(?),'pg_class')")).thenReturn(ownerStmt);
        when(ownerStmt.executeQuery()).thenReturn(ownerRs);
        when(ownerRs.next()).thenReturn(true);
        when(ownerRs.getString(1)).thenReturn(AtomicModelRefreshPlan.sharedDbMarker(bindingId, 88L));

        // OID check
        PreparedStatement oidStmt = mock(PreparedStatement.class);
        ResultSet oidRs = mock(ResultSet.class);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.contains("select c.oid::bigint"))).thenReturn(oidStmt);
        when(oidStmt.executeQuery()).thenReturn(oidRs);
        when(oidRs.next()).thenReturn(true);
        when(oidRs.getLong(1)).thenReturn(5001L);

        // Fingerprint check
        PreparedStatement fpStmt = mock(PreparedStatement.class);
        ResultSet fpRs = mock(ResultSet.class);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.contains("md5(string_agg"))).thenReturn(fpStmt);
        when(fpStmt.executeQuery()).thenReturn(fpRs);
        when(fpRs.next()).thenReturn(true);
        when(fpRs.getString(1)).thenReturn("fp-1");

        // Stage count
        ResultSet countRs = mock(ResultSet.class);
        when(stmt.executeQuery("select count(*) from \"ods\".\"_dts_model_refresh_88\"")).thenReturn(countRs);
        when(countRs.next()).thenReturn(true);
        when(countRs.getLong(1)).thenReturn(3L);

        // Columns for target and stage
        PreparedStatement colsStmt = mock(PreparedStatement.class);
        ResultSet targetColsRs = mock(ResultSet.class);
        ResultSet stageColsRs = mock(ResultSet.class);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.contains("format_type(a.atttypid, a.atttypmod)"))).thenReturn(colsStmt);
        when(colsStmt.executeQuery()).thenReturn(targetColsRs, stageColsRs);
        when(targetColsRs.next()).thenReturn(true, true, true, false);
        when(targetColsRs.getString(1)).thenReturn("order_no", "_dts_task_id", "_dts_execution_id");
        when(targetColsRs.getString(2)).thenReturn("text", "character varying(64)", "character varying(128)");
        when(stageColsRs.next()).thenReturn(true, true, true, false);
        when(stageColsRs.getString(1)).thenReturn("order_no", "_dts_task_id", "_dts_execution_id");
        when(stageColsRs.getString(2)).thenReturn("text", "character varying(64)", "character varying(128)");

        // Scoped DELETE and INSERT statements
        PreparedStatement deleteStmt = mock(PreparedStatement.class);
        PreparedStatement insertStmt = mock(PreparedStatement.class);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.startsWith("DELETE FROM \"ods\".\"ods_orders\" WHERE CAST(\"_dts_task_id\" AS text) = ?")))
            .thenReturn(deleteStmt);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.startsWith("INSERT INTO \"ods\".\"ods_orders\"")))
            .thenReturn(insertStmt);
        when(insertStmt.executeUpdate()).thenReturn(3);

        // Sequences check
        PreparedStatement seqStmt = mock(PreparedStatement.class);
        ResultSet seqRs = mock(ResultSet.class);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.contains("pg_get_serial_sequence"))).thenReturn(seqStmt);
        when(seqStmt.executeQuery()).thenReturn(seqRs);
        when(seqRs.next()).thenReturn(false);

        var service = new AtomicModelRefreshService(
            mock(IngestionSourceResolver.class),
            mock(JdbcMetadataService.class),
            mock(PlatformInfraClient.class),
            mock(JdbcTemplate.class),
            20,
            900
        );

        long written = service.replaceSharedDbTable(connection, task, binding, execution, true);

        assertThat(written).isEqualTo(3L);
        verify(stmt).execute("SET LOCAL lock_timeout='20s'");
        verify(stmt).execute("SET LOCAL statement_timeout='900s'");
        verify(deleteStmt).setString(1, "42");
        verify(deleteStmt).executeUpdate();
        verify(insertStmt).setString(1, "42");
        verify(insertStmt).setString(2, "88");
        verify(insertStmt).executeUpdate();
        verify(stmt).executeUpdate("COMMENT ON TABLE \"ods\".\"_dts_model_refresh_88\" IS '"
            + AtomicModelRefreshPlan.sharedDbMarker(bindingId, 88L) + ":committed'");
    }

    @Test
    void isSharedDatabaseTargetFailsClosedOnSqlErrorInsteadOfFallingBackToExclusiveTruncate() throws Exception {
        Connection connection = mock(Connection.class);
        when(connection.prepareStatement(anyString())).thenThrow(new java.sql.SQLException("statement timeout"));

        IngestionTask task = new IngestionTask();
        task.setId(42L);

        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            mock(JdbcMetadataService.class),
            mapper,
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)
        );

        java.lang.reflect.Method method = TargetTableProvisioner.class.getDeclaredMethod(
            "isSharedDatabaseTarget",
            Connection.class,
            IngestionTask.class,
            String.class,
            String.class,
            String.class
        );
        method.setAccessible(true);

        assertThatThrownBy(() -> {
            try {
                method.invoke(provisioner, connection, task, UUID.randomUUID().toString(), "ods", "ods_orders");
            } catch (java.lang.reflect.InvocationTargetException ite) {
                throw ite.getTargetException();
            }
        })
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("DB_SHARED_TARGET_CHECK_FAILED");
    }
}
