package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.IngestionAccessContractService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

class OdsTemplateAlignmentServiceTest {

    private static final UUID LAKE_ID = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void wideningRulesAllowSafeWideningAndRejectNarrowing() {
        assertThat(OdsTemplateAlignmentService.isSafeWidening("integer", "BIGINT")).isTrue();
        assertThat(OdsTemplateAlignmentService.isSafeWidening("character varying(50)", "VARCHAR(200)")).isTrue();
        assertThat(OdsTemplateAlignmentService.isSafeWidening("character varying(50)", "TEXT")).isTrue();
        assertThat(OdsTemplateAlignmentService.isSafeWidening("numeric(10,2)", "NUMERIC(18,4)")).isTrue();
        assertThat(OdsTemplateAlignmentService.isSafeWidening("date", "TIMESTAMP")).isTrue();

        assertThat(OdsTemplateAlignmentService.isSafeWidening("bigint", "INTEGER")).isFalse();
        assertThat(OdsTemplateAlignmentService.isSafeWidening("character varying(200)", "VARCHAR(50)")).isFalse();
        assertThat(OdsTemplateAlignmentService.isSafeWidening("text", "VARCHAR(100)")).isFalse();
        assertThat(OdsTemplateAlignmentService.isSafeWidening("numeric(18,4)", "NUMERIC(10,2)")).isFalse();
    }

    @Test
    void addsNewNullableColumnsWidensSafeTypesPreservesExtrasAndSkipsNarrowing() throws Exception {
        IngestionTask task = new IngestionTask();
        task.setId(55L);
        task.setName("预算导入");
        task.setStatus("active");
        task.setSourceType("excelreader");
        task.setSyncMode("full_refresh");
        task.setDestinationConfig(mapper.readTree("{\"targetDataSourceId\":\"" + LAKE_ID + "\",\"schema\":\"ods\",\"table\":\"ods_budget\"}"));

        var taskRepo = mock(IngestionTaskRepository.class);
        when(taskRepo.findByIdForUpdate(55L)).thenReturn(Optional.of(task));
        when(taskRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var sourceResolver = mock(IngestionSourceResolver.class);
        var jdbcInfo = new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://localhost:5432/lake", "postgres", "secret", "org.postgresql.Driver", null, Map.of()
        );
        when(sourceResolver.resolveJdbcInfo(LAKE_ID)).thenReturn(jdbcInfo);

        var metadata = mock(JdbcMetadataService.class);
        Connection connection = mock(Connection.class);
        when(metadata.openConnection(jdbcInfo)).thenReturn(connection);
        when(connection.getCatalog()).thenReturn("lake");

        PreparedStatement existingStmt = mock(PreparedStatement.class);
        ResultSet existingRs = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(existingStmt);
        when(existingStmt.executeQuery()).thenReturn(existingRs);
        when(existingRs.next()).thenReturn(true, true, true, true, true, false);
        when(existingRs.getString("attname")).thenReturn("amount", "code", "legacy_extra", "_dts_task_id", "_dts_execution_id");
        when(existingRs.getString("physical_type")).thenReturn("integer", "character varying(200)", "text", "character varying(64)", "character varying(128)");

        Statement ddlStmt = mock(Statement.class);
        when(connection.createStatement()).thenReturn(ddlStmt);

        var guard = mock(ModelTargetGuard.class);
        when(guard.checkUnboundTarget(task, connection, "ods", "ods_budget"))
            .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, true, true));

        var service = new OdsTemplateAlignmentService(
            taskRepo,
            new IngestionTargetResolver(),
            sourceResolver,
            metadata,
            guard,
            mock(PlatformInfraClient.class),
            mock(IngestionAccessContractService.class),
            mapper
        );

        var req = new OdsTemplateAlignmentService.AlignTemplateRequest(
            "tpl-1",
            "ods_budget",
            "ods_budget",
            "2",
            false,
            List.of(
                new OdsTemplateAlignmentService.TemplateColumn("amount", "金额", "bigint", null, null, null, true, null, null, null, null, null),
                new OdsTemplateAlignmentService.TemplateColumn("code", "编码", "varchar", 50, null, null, true, null, null, null, null, null),
                new OdsTemplateAlignmentService.TemplateColumn("dept_name", "部门名称", "varchar", 120, null, null, true, null, null, null, null, null)
            )
        );

        var result = service.alignTaskToTemplate(55L, req);

        assertThat(result.tableCreated()).isFalse();
        assertThat(result.addedColumns()).containsExactly("dept_name");
        assertThat(result.widenedColumns()).extracting(OdsTemplateAlignmentService.WidenedColumn::name).containsExactly("amount");
        assertThat(result.preservedExtraColumns()).containsExactly("legacy_extra");
        assertThat(result.skippedNarrowingColumns()).extracting(OdsTemplateAlignmentService.NarrowingSkipped::name).containsExactly("code");
        assertThat(result.warnings()).hasSize(1);
        assertThat(result.odsTemplateRef()).containsEntry("templateCode", "ods_budget").containsEntry("revision", "2");
        assertThat(task.getDestinationConfig().path("odsTemplateRef").path("revision").asText()).isEqualTo("2");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(ddlStmt, org.mockito.Mockito.atLeast(2)).execute(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues())
            .anyMatch(s -> s.contains("ADD COLUMN IF NOT EXISTS \"dept_name\" VARCHAR(120)"))
            .anyMatch(s -> s.contains("ALTER COLUMN \"amount\" TYPE BIGINT"))
            .noneMatch(s -> s.toUpperCase().contains("DROP COLUMN"))
            .noneMatch(s -> s.contains("ALTER COLUMN \"code\" TYPE"));
    }

    @ParameterizedTest
    @CsvSource({
        "1,负责人,false,false",
        "2,负责人,true,false",
        "1,项目负责人,true,true"
    })
    void recordsRevisionOnlyWhenTemplateReferenceOrPhysicalMetadataChanges(
        String revision, String comment, boolean savesRevision, boolean changesComment
    ) throws Exception {
        var task = new IngestionTask();
        task.setId(67L);
        task.setStatus("active");
        task.setSourceType("excelreader");
        var sourceConfig = mapper.readTree("{\"_fileColumns\":[{\"name\":\"contract_no\"}]}");
        task.setSourceConfig(sourceConfig);
        task.setDestinationConfig(mapper.valueToTree(Map.of(
            "targetDataSourceId", LAKE_ID.toString(),
            "table", "public.ods_contract",
            "odsTemplateRef", Map.of("templateId", "tpl-1", "templateCode", "ods_contract",
                "tableName", "ods_contract", "revision", 1, "alignedAt", "2026-11-22T00:00:00Z")
        )));

        var taskRepo = mock(IngestionTaskRepository.class);
        when(taskRepo.findByIdForUpdate(67L)).thenReturn(Optional.of(task));
        var sourceResolver = mock(IngestionSourceResolver.class);
        var jdbcInfo = new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://localhost:5432/lake", "postgres", "secret", "org.postgresql.Driver", null, Map.of()
        );
        when(sourceResolver.resolveJdbcInfo(LAKE_ID)).thenReturn(jdbcInfo);
        var metadata = mock(JdbcMetadataService.class);
        var connection = mock(Connection.class);
        when(metadata.openConnection(jdbcInfo)).thenReturn(connection);
        var existingStmt = mock(PreparedStatement.class);
        var existingRows = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(existingStmt);
        when(existingStmt.executeQuery()).thenReturn(existingRows);
        when(existingRows.next()).thenReturn(true, true, true, false);
        when(existingRows.getString("attname")).thenReturn("resp_person", "_dts_task_id", "_dts_execution_id");
        when(existingRows.getString("physical_type")).thenReturn("character varying(500)", "character varying(64)", "character varying(128)");
        when(existingRows.getString("column_comment")).thenReturn("负责人", null, null);
        var ddl = mock(Statement.class);
        when(connection.createStatement()).thenReturn(ddl);
        var contracts = mock(IngestionAccessContractService.class);
        var service = new OdsTemplateAlignmentService(
            taskRepo, new IngestionTargetResolver(), sourceResolver, metadata, null, null, contracts, mapper
        );
        var request = new OdsTemplateAlignmentService.AlignTemplateRequest("tpl-1", "ods_contract", "ods_contract", revision,
            false, List.of(new OdsTemplateAlignmentService.TemplateColumn(
                "resp_person", "负责人", "varchar", 500, null, null, true, comment, null, null, null, null
            )));

        var result = service.alignTaskToTemplate(67L, request);

        assertThat(result.addedColumns()).isEmpty();
        assertThat(result.widenedColumns()).isEmpty();
        assertThat(result.odsTemplateRef()).containsEntry("revision", revision);
        assertThat(task.getSourceConfig()).isEqualTo(sourceConfig);
        if (savesRevision) {
            verify(taskRepo).save(task);
            verify(contracts).recordDraftRevision(task, null, false);
            verify(contracts).activateDraftRevision(67L);
        } else {
            verify(taskRepo, never()).save(any());
            verifyNoInteractions(contracts);
            assertThat(result.odsTemplateRef()).containsEntry("alignedAt", "2026-11-22T00:00:00Z");
            assertThat(task.getDestinationConfig().path("odsTemplateRef").path("revision").isInt()).isTrue();
        }
        if (changesComment) {
            verify(ddl).execute("COMMENT ON COLUMN \"public\".\"ods_contract\".\"resp_person\" IS '项目负责人'");
        } else {
            verify(connection, never()).createStatement();
        }
    }

    @Test
    void strictModeRejectsTypeNarrowing() throws Exception {
        IngestionTask task = new IngestionTask();
        task.setId(56L);
        task.setDestinationConfig(mapper.readTree("{\"targetDataSourceId\":\"" + LAKE_ID + "\",\"schema\":\"ods\",\"table\":\"ods_budget\"}"));

        var taskRepo = mock(IngestionTaskRepository.class);
        when(taskRepo.findByIdForUpdate(56L)).thenReturn(Optional.of(task));
        var sourceResolver = mock(IngestionSourceResolver.class);
        var jdbcInfo = new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://localhost:5432/lake", "postgres", "secret", "org.postgresql.Driver", null, Map.of()
        );
        when(sourceResolver.resolveJdbcInfo(LAKE_ID)).thenReturn(jdbcInfo);
        var metadata = mock(JdbcMetadataService.class);
        Connection connection = mock(Connection.class);
        when(metadata.openConnection(jdbcInfo)).thenReturn(connection);

        PreparedStatement existingStmt = mock(PreparedStatement.class);
        ResultSet existingRs = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(existingStmt);
        when(existingStmt.executeQuery()).thenReturn(existingRs);
        when(existingRs.next()).thenReturn(true, false);
        when(existingRs.getString("attname")).thenReturn("amount");
        when(existingRs.getString("physical_type")).thenReturn("bigint");

        var guard = mock(ModelTargetGuard.class);
        when(guard.checkUnboundTarget(task, connection, "ods", "ods_budget"))
            .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, true, true));

        var service = new OdsTemplateAlignmentService(
            taskRepo, new IngestionTargetResolver(), sourceResolver, metadata, guard, null, null, mapper
        );

        var req = new OdsTemplateAlignmentService.AlignTemplateRequest(
            "tpl-1", "ods_budget", "ods_budget", "2", true,
            List.of(new OdsTemplateAlignmentService.TemplateColumn(
                "amount", "金额", "integer", null, null, null, true, null, null, null, null, null))
        );

        assertThatThrownBy(() -> service.alignTaskToTemplate(56L, req))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TEMPLATE_ALIGN_NARROWING_FORBIDDEN");
        verify(connection).rollback();
        verify(taskRepo, never()).save(any());
    }
}
