package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.IngestionAccessContractService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OdsModelTargetMigrationServiceTest {

    private static final UUID LAKE_ID = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void blocksExecutionWhenLegacyModelTargetTaskHasActiveExecution() throws Exception {
        IngestionTask legacy = legacyBoundTask(101L, "ods_orders");
        IngestionExecution running = new IngestionExecution();
        running.setId(901L);
        running.setTask(legacy);
        running.setStatus("running");

        var taskRepo = mock(IngestionTaskRepository.class);
        when(taskRepo.findAll()).thenReturn(List.of(legacy));
        var execRepo = mock(IngestionExecutionRepository.class);
        when(execRepo.findByStatusesIgnoreCase(any())).thenReturn(List.of(running));

        var sourceResolver = mock(IngestionSourceResolver.class);
        var metadata = mock(JdbcMetadataService.class);
        when(sourceResolver.resolveJdbcInfo(LAKE_ID)).thenThrow(new IllegalStateException("skip"));

        var service = new OdsModelTargetMigrationService(
            taskRepo, execRepo, sourceResolver, metadata, null, null, mapper
        );

        var preview = service.preview();
        assertThat(preview.canExecute()).isFalse();
        assertThat(preview.activeExecutions()).hasSize(1);

        assertThatThrownBy(() -> service.execute(false))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("ODS_MIGRATION_ACTIVE_EXECUTION_BLOCKED");
    }

    @Test
    void executesIdempotentlyAddsTechnicalColumnsBackfillsSoleOwnerAndConvertsTaskToTemplateRef() throws Exception {
        IngestionTask legacy = legacyBoundTask(101L, "ods_orders");

        var taskRepo = mock(IngestionTaskRepository.class);
        when(taskRepo.findAll()).thenReturn(List.of(legacy));
        when(taskRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var execRepo = mock(IngestionExecutionRepository.class);
        when(execRepo.findByStatusesIgnoreCase(any())).thenReturn(List.of());

        var sourceResolver = mock(IngestionSourceResolver.class);
        var jdbcInfo = new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://localhost:5432/lake", "postgres", "secret", "org.postgresql.Driver", null, Map.of()
        );
        when(sourceResolver.resolveJdbcInfo(LAKE_ID)).thenReturn(jdbcInfo);

        var metadata = mock(JdbcMetadataService.class);
        Connection connection = mock(Connection.class);
        when(metadata.openConnection(jdbcInfo)).thenReturn(connection);
        when(metadata.getTableColumns(jdbcInfo, "ods.ods_orders"))
            .thenReturn(List.of(new JdbcMetadataService.ColumnMeta("order_no", Types.VARCHAR, "varchar", 64, 0)));

        // OID query returns stable 7777
        PreparedStatement oidStmt = mock(PreparedStatement.class);
        ResultSet oidRs = mock(ResultSet.class);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.contains("SELECT c.oid::bigint"))).thenReturn(oidStmt);
        when(oidStmt.executeQuery()).thenReturn(oidRs);
        when(oidRs.next()).thenReturn(true, true, true);
        when(oidRs.getLong(1)).thenReturn(7777L);

        // Columns query: initially missing _dts_task_id and _dts_execution_id
        PreparedStatement colsStmt = mock(PreparedStatement.class);
        ResultSet colsRs = mock(ResultSet.class);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.contains("SELECT a.attname"))).thenReturn(colsStmt);
        when(colsStmt.executeQuery()).thenReturn(colsRs);
        when(colsRs.next()).thenReturn(true, false);
        when(colsRs.getString(1)).thenReturn("order_no");

        // Row count query returns 25 before and after
        Statement stmt = mock(Statement.class);
        when(connection.createStatement()).thenReturn(stmt);
        ResultSet countRs = mock(ResultSet.class);
        when(stmt.executeQuery("SELECT COUNT(*) FROM \"ods\".\"ods_orders\"")).thenReturn(countRs);
        when(countRs.next()).thenReturn(true, true);
        when(countRs.getLong(1)).thenReturn(25L);

        // Backfill UPDATE returns 25 rows updated
        PreparedStatement backfillStmt = mock(PreparedStatement.class);
        when(connection.prepareStatement("UPDATE \"ods\".\"ods_orders\" SET \"_dts_task_id\" = ? WHERE \"_dts_task_id\" IS NULL"))
            .thenReturn(backfillStmt);
        when(backfillStmt.executeUpdate()).thenReturn(25);

        var snapshotService = mock(IngestionSchemaSnapshotService.class);
        when(snapshotService.findByTask(101L)).thenReturn(List.of());
        var contractService = mock(IngestionAccessContractService.class);
        var platformClient = mock(PlatformInfraClient.class);
        when(platformClient.fetchOdsTemplate("ods_orders")).thenReturn(mapper.readTree("""
            {
              "id": "22222222-2222-2222-2222-222222222222",
              "code": "fin_pkg:ods_orders",
              "packageKey": "fin_pkg",
              "revision": 4
            }
            """));

        var service = new OdsModelTargetMigrationService(
            taskRepo, execRepo, sourceResolver, metadata, snapshotService, contractService, mapper, platformClient, new IngestionTargetResolver()
        );

        var result = service.execute(false);
        assertThat(result.dryRun()).isFalse();
        assertThat(result.migratedTasks()).isEqualTo(1);
        assertThat(result.tables()).hasSize(1);
        var tbl = result.tables().getFirst();
        assertThat(tbl.oidBefore()).isEqualTo(7777L);
        assertThat(tbl.oidAfter()).isEqualTo(7777L);
        assertThat(tbl.rowCountBefore()).isEqualTo(25L);
        assertThat(tbl.rowCountAfter()).isEqualTo(25L);
        assertThat(tbl.addedTechnicalColumns()).isTrue();
        assertThat(tbl.backfilledNullRows()).isEqualTo(25L);

        // Task metadata converted: modelTarget removed, odsTemplateRef populated from platform migrated template
        assertThat(ModelTargetGuard.isBound(legacy)).isFalse();
        assertThat(legacy.getDestinationConfig().path("targetDataSourceId").asText()).isEqualTo(LAKE_ID.toString());
        assertThat(legacy.getDestinationConfig().path("schema").asText()).isEqualTo("ods");
        assertThat(legacy.getDestinationConfig().path("table").asText()).isEqualTo("ods_orders");
        assertThat(legacy.getDestinationConfig().path("odsTemplateRef").path("templateId").asText())
            .isEqualTo("22222222-2222-2222-2222-222222222222");
        assertThat(legacy.getDestinationConfig().path("odsTemplateRef").path("templateCode").asText())
            .isEqualTo("fin_pkg:ods_orders");
        assertThat(legacy.getDestinationConfig().path("odsTemplateRef").path("packageKey").asText())
            .isEqualTo("fin_pkg");
        assertThat(legacy.getDestinationConfig().path("odsTemplateRef").path("revision").asInt())
            .isEqualTo(4);
        assertThat(legacy.getDestinationConfig().path("odsTemplateRef").path("source").asText()).isEqualTo("LEGACY_MIGRATION");
        assertThat(legacy.getDestinationConfig().path("odsTemplateRef").path("tableName").asText()).isEqualTo("ods_orders");

        verify(backfillStmt).setString(1, "101");
        verify(stmt).execute("ALTER TABLE \"ods\".\"ods_orders\" ADD COLUMN IF NOT EXISTS \"_dts_task_id\" VARCHAR(64)");
        verify(stmt).execute("ALTER TABLE \"ods\".\"ods_orders\" ADD COLUMN IF NOT EXISTS \"_dts_execution_id\" VARCHAR(128)");
        verify(contractService).recordDraftRevision(legacy, null, false);
        verify(contractService).activateDraftRevision(101L);

        // Re-running execute is idempotent (0 tasks left to migrate)
        var secondRun = service.execute(false);
        assertThat(secondRun.migratedTasks()).isZero();
        assertThat(secondRun.tables()).isEmpty();
    }

    private IngestionTask legacyBoundTask(Long id, String tableName) throws Exception {
        IngestionTask task = new IngestionTask();
        task.setId(id);
        task.setName("legacy-" + tableName);
        task.setStatus("active");
        task.setSourceType("mysqlreader");
        task.setSyncMode("full_refresh");
        task.setDestinationConfig(mapper.readTree("""
            {
              "modelTarget": {
                "schemaVersion": 1,
                "modelSpecId": "11111111-1111-1111-1111-111111111111",
                "modelRevision": 3,
                "dataSourceId": "%s",
                "databaseName": "lake",
                "schemaName": "ods",
                "tableName": "%s",
                "objectId": 7777
              }
            }
            """.formatted(LAKE_ID, tableName)));
        return task;
    }
}
