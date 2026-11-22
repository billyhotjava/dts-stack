package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository.StoredTemplate;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.PlatformDbtMacrosFixture;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateColumn;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OdsPhysicalReferenceAndPrecheckTest {

    @Test
    void scopedProjectRendersReadOnlyEphemeralOdsBridgeUsingRuntimeSchemaWithoutChangingStgSql(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("dbt_project.yml"), "name: dts\nversion: '1.0.0'\nmodel-paths: ['models']\n");
        Files.createDirectories(workspace.resolve("models"));
        PlatformDbtMacrosFixture.install(workspace);

        DbtConfigService dbtConfig = mock(DbtConfigService.class);
        DbtConfigService.DbtWorkspaceConfig runtimeConfig = mock(DbtConfigService.DbtWorkspaceConfig.class);
        when(dbtConfig.resolveProjectDir()).thenReturn(workspace.toString());
        when(dbtConfig.loadRuntimeConfig()).thenReturn(runtimeConfig);
        when(runtimeConfig.schema()).thenReturn("ods_lake_custom");

        OdsTemplateRepository templateRepo = mock(OdsTemplateRepository.class);
        OdsTemplateView template = new OdsTemplateView(
            UUID.randomUUID(), "finance:ods_finance_budget", "finance", "public", "ods_finance_budget",
            "预算表", null, null, "FIN", null, null, 1, List.of(), List.of("id"), List.of(), "PACKAGE_IMPORT", null, null, Instant.now()
        );
        when(templateRepo.findByCodeOrTableName("default", "ods_finance_budget"))
            .thenReturn(Optional.of(new StoredTemplate(template, "a".repeat(64), null)));

        DbtScopedProjectService scopedService = new DbtScopedProjectService(dbtConfig, new DbtProperties());
        scopedService.setOdsTemplateRepository(templateRepo);

        String stgSql = "{{ config(materialized='view') }}\nselect o.id, o.budget_no from {{ ref('ods_finance_budget') }} o\n";
        String stgChecksum = ModelPackageChecksum.sha256Text(stgSql);
        String dwdSql = "{{ config(materialized='table') }}\nselect id, budget_no from {{ ref('stg_fin__budget') }}\n";
        String dwdChecksum = ModelPackageChecksum.sha256Text(dwdSql);

        CandidateArtifactEntry entry = new CandidateArtifactEntry(
            UUID.randomUUID(),
            1,
            "1".repeat(64),
            1,
            "2".repeat(64),
            "model.finance.dwd_fin__budget",
            List.of(
                new CandidateArtifact("models/stg/stg_fin__budget.sql", stgChecksum, stgSql, "STG", "view"),
                new CandidateArtifact("models/dwd/dwd_fin__budget.sql", dwdChecksum, dwdSql, "MODEL", "table")
            )
        );

        DbtScopedProjectService.ScopedCandidateProject project = scopedService.prepareCandidate(List.of(entry));
        Path projectDir = Path.of(project.projectDir());

        // stg SQL preserves original {{ ref('ods_finance_budget') }} untouched
        String writtenStg = Files.readString(projectDir.resolve("models/stg/stg_fin__budget.sql"));
        assertThat(writtenStg).contains("{{ ref('ods_finance_budget') }}");

        // Ephemeral bridge node uses runtime schema from DbtConfigService, never hardcoded
        Path bridgeFile = projectDir.resolve("models/.dts-ods-bridges/ods_finance_budget.sql");
        assertThat(Files.isRegularFile(bridgeFile)).isTrue();
        String bridgeSql = Files.readString(bridgeFile);
        assertThat(bridgeSql)
            .contains("materialized='ephemeral'")
            .contains("SELECT * FROM \"ods_lake_custom\".\"ods_finance_budget\"");
    }

    @Test
    void sqlReadSetGuardAdmitsVerifiedEphemeralOdsBridgeAndRejectsUndeclaredTables() {
        CandidateArtifact bridge = OdsPhysicalReferenceBridge.renderArtifact("ods_lake", "ods_finance_budget");
        String stgSql = "select id from {{ ref('ods_finance_budget') }}";
        CandidateArtifactEntry validEntry = new CandidateArtifactEntry(
            UUID.randomUUID(), 1, "1".repeat(64), 1, "2".repeat(64), "model.fin.stg_fin",
            List.of(
                bridge,
                new CandidateArtifact("models/stg/stg_fin.sql", ModelPackageChecksum.sha256Text(stgSql), stgSql, "MODEL", "view")
            )
        );
        assertThatCode(() -> ModelingSqlReadSetGuard.requireArtifacts(List.of(validEntry), List.of())).doesNotThrowAnyException();

        String directSneakySql = "select * from secret_schema.secret_table";
        CandidateArtifactEntry sneakyEntry = new CandidateArtifactEntry(
            UUID.randomUUID(), 1, "1".repeat(64), 1, "2".repeat(64), "model.fin.bad",
            List.of(new CandidateArtifact("models/dwd/bad.sql", ModelPackageChecksum.sha256Text(directSneakySql), directSneakySql, "MODEL", "table"))
        );
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireArtifacts(List.of(sneakyEntry), List.of(), List.of("ods_lake.ods_finance_budget")))
            .isInstanceOf(ModelSpecException.class)
            .hasMessageContaining("未声明的表");
    }

    @Test
    void precheckAllowsWidenedTypesAndExtraColumnsAndReportsMissingOrIncompatibleFields() {
        OdsTargetSchemaInspector inspector = mock(OdsTargetSchemaInspector.class);
        OdsTemplateService templateService = mock(OdsTemplateService.class);
        OdsPhysicalTablePrecheckService precheck = new OdsPhysicalTablePrecheckService(inspector, templateService);

        OdsTemplateView template = new OdsTemplateView(
            UUID.randomUUID(), "finance:ods_finance_budget", "finance", "public", "ods_finance_budget",
            "预算", null, null, "FIN", null, null, 1,
            List.of(
                OdsTemplateColumn.of("id", "主键", "bigint", false, true, true, null, null),
                OdsTemplateColumn.of("budget_no", "预算号", "varchar(500)", true, false, false, null, null),
                OdsTemplateColumn.of("unused_col", "未用列", "varchar(100)", true, false, false, null, null)
            ),
            List.of("id"), List.of(), "PACKAGE_IMPORT", null, null, Instant.now()
        );
        when(templateService.findByTableNames(eq("default"), any()))
            .thenReturn(Map.of("ods_finance_budget", template));

        String downstreamSql = "select o.id, o.budget_no from {{ ref('ods_finance_budget') }} o";

        // 1. Widened varchar(500)->text + extra ingestion column + unused_col absent => PASS
        OdsSchemaDiff.Table widenedTable = new OdsSchemaDiff.Table(
            true, "BASE TABLE", 100L,
            List.of(
                new OdsSchemaDiff.Column("id", "bigint", false, true, "IDENTITY", null),
                new OdsSchemaDiff.Column("budget_no", "text", true, false, "NONE", null),
                new OdsSchemaDiff.Column("extra_excel_col", "text", true, false, "NONE", null)
            ),
            List.of()
        );
        when(inspector.inspect(List.of("ods_finance_budget")))
            .thenReturn(Map.of(
                "ods_finance_budget",
                new OdsTargetSchemaInspector.Observation("biadmin", "public", "ods_finance_budget", "a".repeat(64), Instant.now(), widenedTable)
            ));

        var okReport = precheck.checkDownstreamReferences("default", List.of(downstreamSql), null);
        assertThat(okReport.passed()).isTrue();
        assertThat(okReport.queryFailed()).isFalse();

        // 2. Narrowed column type (bigint -> integer) + missing used column (budget_no) => FAIL listing exact columns
        OdsSchemaDiff.Table badTable = new OdsSchemaDiff.Table(
            true, "BASE TABLE", 100L,
            List.of(new OdsSchemaDiff.Column("id", "integer", false, true, "NONE", null)),
            List.of()
        );
        when(inspector.inspect(List.of("ods_finance_budget")))
            .thenReturn(Map.of(
                "ods_finance_budget",
                new OdsTargetSchemaInspector.Observation("biadmin", "public", "ods_finance_budget", "b".repeat(64), Instant.now(), badTable)
            ));
        var badReport = precheck.checkDownstreamReferences("default", List.of(downstreamSql), null);
        assertThat(badReport.passed()).isFalse();
        assertThat(badReport.tables().getFirst().columnIssues()).hasSize(2);
        assertThat(badReport.tables().getFirst().columnIssues())
            .extracting(OdsPhysicalTablePrecheckService.ColumnIssue::columnName)
            .containsExactlyInAnyOrder("id", "budget_no");

        // 3. Warehouse query exception is clearly separated from table missing
        when(inspector.inspect(List.of("ods_finance_budget"))).thenThrow(new RuntimeException("connection refused"));
        var errReport = precheck.checkDownstreamReferences("default", List.of(downstreamSql), null);
        assertThat(errReport.passed()).isFalse();
        assertThat(errReport.queryFailed()).isTrue();
        assertThat(errReport.errorCode()).isEqualTo("ODS_WAREHOUSE_QUERY_FAILED");
    }

    @Test
    void precheckUsesPhysicalVarcharTypeForLegacyColumnsWithoutAKnownWidth() {
        String table = "ods_finance_aux_balance_personal";
        String tenant = "default";
        var inspector = mock(OdsTargetSchemaInspector.class);
        var templateService = mock(OdsTemplateService.class);
        var legacyTemplate = mock(OdsTemplateView.class);
        when(legacyTemplate.sourceOrigin()).thenReturn("LEGACY_MIGRATION");
        when(legacyTemplate.columns()).thenReturn(List.of(
            OdsTemplateColumn.of("legacy_code", "旧编码", "varchar", true, false, false, null, null),
            OdsTemplateColumn.of("legacy_description", "旧说明", "text", true, false, false, null, null),
            OdsTemplateColumn.of("wrong_type", "非字符列", "text", true, false, false, null, null),
            OdsTemplateColumn.of("sized_code", "已约定宽度", "varchar(500)", true, false, false, null, null)
        ));
        when(templateService.findByTableNames(tenant, Set.of(table))).thenReturn(Map.of(table, legacyTemplate));
        var structure = new OdsSchemaDiff.Table(
            true, "BASE TABLE", 100L,
            List.of(
                new OdsSchemaDiff.Column("legacy_code", "character varying(500)", true, false, "NONE", null),
                new OdsSchemaDiff.Column("legacy_description", "varchar(500)", true, false, "NONE", null),
                new OdsSchemaDiff.Column("wrong_type", "numeric", true, false, "NONE", null),
                new OdsSchemaDiff.Column("sized_code", "character varying(250)", true, false, "NONE", null)
            ),
            List.of()
        );
        when(inspector.inspect(List.of(table))).thenReturn(Map.of(
            table, new OdsTargetSchemaInspector.Observation("biadmin", "public", table, "a".repeat(64), Instant.now(), structure)
        ));
        var service = new OdsPhysicalTablePrecheckService(inspector, templateService);

        var legacy = service.checkDownstreamReferences(tenant, List.of(), Set.of(table));

        assertThat(legacy.passed()).isFalse();
        assertThat(legacy.tables().getFirst().columnIssues())
            .extracting(OdsPhysicalTablePrecheckService.ColumnIssue::columnName)
            .containsExactly("wrong_type", "sized_code");

        when(legacyTemplate.sourceOrigin()).thenReturn("PACKAGE_IMPORT");
        var imported = service.checkDownstreamReferences(tenant, List.of(), Set.of(table));

        assertThat(imported.tables().getFirst().columnIssues())
            .extracting(OdsPhysicalTablePrecheckService.ColumnIssue::columnName)
            .containsExactly("legacy_code", "legacy_description", "wrong_type", "sized_code");
    }

    @Test
    void physicalReadinessListsMultiWritersAndSupportsHistoricalConfirmation() {
        OdsIngestionEvidenceClient client = mock(OdsIngestionEvidenceClient.class);
        OdsTemplateRepository repo = mock(OdsTemplateRepository.class);
        DbtConfigService dbtConfig = mock(DbtConfigService.class);
        DbtConfigService.DbtWorkspaceConfig cfg = mock(DbtConfigService.DbtWorkspaceConfig.class);
        UUID lakeId = UUID.randomUUID();
        when(dbtConfig.loadRuntimeConfig()).thenReturn(cfg);
        when(cfg.targetDataSourceId()).thenReturn(lakeId);
        when(cfg.schema()).thenReturn("public");

        when(client.queryPhysicalTableWriters(lakeId, "public", List.of("ods_shared")))
            .thenReturn(List.of(
                new OdsIngestionEvidenceClient.TargetUsage("ods_shared", "DEPT_A", 1, "exec-101", List.of("11"), true, "任务A", List.of()),
                new OdsIngestionEvidenceClient.TargetUsage("ods_shared", "DEPT_B", 0, null, List.of("12"), true, "任务B", List.of())
            ));
        when(repo.hasTableReadinessConfirmation("default", lakeId, "public", "ods_shared")).thenReturn(false);

        OdsPhysicalReadinessService readiness = new OdsPhysicalReadinessService(client, repo, dbtConfig);
        var result = readiness.checkPhysicalTables("default", List.of("ods_shared"));
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().ready()).isTrue();
        assertThat(result.getFirst().writers()).hasSize(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findRetiredModelTablesResolvesAllHistoricalRevisionsAndCustomTableNames() {
        var namedJdbc = mock(org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.class);
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var repo = new OdsTemplateRepository(jdbc, mapper);
        org.springframework.test.util.ReflectionTestUtils.setField(repo, "namedJdbc", namedJdbc);
        UUID retiredOdsId = UUID.fromString("339a5e8b-ed87-3f74-8962-0bf1253a36f6");

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        when(namedJdbc.query(sqlCaptor.capture(), org.mockito.ArgumentMatchers.anyMap(), org.mockito.ArgumentMatchers.any(org.springframework.jdbc.core.ResultSetExtractor.class)))
            .thenReturn(Map.of(
                new com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef(retiredOdsId, 1), "ods_fin_research_fund",
                new com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef(retiredOdsId, 2), "ods_fin_research_fund"
            ));

        var resolved = repo.findRetiredModelTables("default", List.of(retiredOdsId));

        assertThat(resolved).hasSize(2);
        String sql = sqlCaptor.getValue().replaceAll("\\s+", " ");
        assertThat(sql)
            .contains("join modeling_model_spec_revision rev")
            .contains("spec.status = 'RETIRED_TO_TEMPLATE'")
            .contains("template.package_key = 'platform_ods'")
            .doesNotContain("implementation.model_revision = spec.revision")
            .doesNotContain("split_part(implementation.dbt_unique_id");
    }
}
