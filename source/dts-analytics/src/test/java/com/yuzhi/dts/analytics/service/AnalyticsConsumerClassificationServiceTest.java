package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsCard;
import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.domain.AnalyticsExploreSession;
import com.yuzhi.dts.analytics.domain.AnalyticsReportRun;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsSemanticModel;
import com.yuzhi.dts.analytics.domain.AnalyticsTable;
import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsExploreSessionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsMetricRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsSemanticModelRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsTableRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

class AnalyticsConsumerClassificationServiceTest {

    private AnalyticsClassificationClient client;
    private AnalyticsScreenRepository screenRepository;
    private AnalyticsSemanticModelRepository semanticModelRepository;
    private AnalyticsTableRepository tableRepository;
    private AnalyticsDatabaseRepository databaseRepository;
    private ObjectMapper objectMapper;
    private AnalyticsConsumerClassificationService service;

    @BeforeEach
    void setUp() {
        client = Mockito.mock(AnalyticsClassificationClient.class);
        screenRepository = Mockito.mock(AnalyticsScreenRepository.class);
        when(screenRepository.updateBackgroundClassification(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(1);
        semanticModelRepository = Mockito.mock(AnalyticsSemanticModelRepository.class);
        tableRepository = Mockito.mock(AnalyticsTableRepository.class);
        databaseRepository = Mockito.mock(AnalyticsDatabaseRepository.class);
        objectMapper = new ObjectMapper();
        service = new AnalyticsConsumerClassificationService(
            client,
            Mockito.mock(AnalyticsCardRepository.class),
            Mockito.mock(AnalyticsDashboardCardRepository.class),
            Mockito.mock(AnalyticsMetricRepository.class),
            screenRepository,
            tableRepository,
            databaseRepository,
            semanticModelRepository,
            objectMapper
        );
    }

    @Test
    void semantic_card_inherits_the_physical_table_classification_instead_of_database_fallback() {
        AnalyticsCard card = new AnalyticsCard();
        card.setId(42L);
        card.setDatabaseId(1L);
        card.setDatasetQueryJson("""
            {
              "database": 1,
              "type": "semantic",
              "semantic_query": {
                "base": "model_spec_budget_kpi",
                "joins": [],
                "measures": ["model_spec_budget_kpi.pjm_budg_remaining"],
                "dimensions": ["model_spec_budget_kpi.snapshot_date"]
              }
            }
            """);

        AnalyticsSemanticModel model = new AnalyticsSemanticModel();
        model.setModelName("model_spec_budget_kpi");
        model.setTableId(15L);
        when(semanticModelRepository.findByModelNameIgnoreCase("model_spec_budget_kpi"))
            .thenReturn(Optional.of(model));

        AnalyticsTable table = new AnalyticsTable();
        table.setId(15L);
        table.setDatabaseId(1L);
        table.setSchemaName("public");
        table.setName("biz_ads_budget_kpi_v2");
        when(tableRepository.findById(15L)).thenReturn(Optional.of(table));

        AnalyticsDatabase database = new AnalyticsDatabase();
        database.setId(1L);
        database.setDetailsJson("{\"platformDataSourceId\":\"a0000000-0000-0000-0000-000000000001\"}");
        when(databaseRepository.findById(1L)).thenReturn(Optional.of(database));

        service.deriveCard(card);

        verify(client).derive(
            eq("CARD"),
            eq("analytics-card:42"),
            isNull(),
            eq(List.of(new AnalyticsClassificationClient.SubjectRef(
                "ASSET",
                "source:a0000000-0000-0000-0000-000000000001/schema:public/table:biz_ads_budget_kpi_v2"
            ))),
            eq("dts-analytics:card:42")
        );
    }

    @Test
    void governed_analysis_card_inherits_its_published_query_dataset_classification() {
        UUID queryDatasetId = UUID.fromString("f306fd06-e1bb-4344-9eb5-f0620bb8f52c");
        AnalyticsCard card = new AnalyticsCard();
        card.setId(43L);
        card.setDatabaseId(1L);
        card.setQueryDatasetId(queryDatasetId);
        card.setDatasetQueryJson("{\"version\":\"dts.analysis/v1\"}");

        service.deriveCard(card);

        verify(client).derive(
            eq("CARD"),
            eq("analytics-card:43"),
            isNull(),
            eq(List.of(new AnalyticsClassificationClient.SubjectRef(
                "ASSET",
                "bi-dataset:" + queryDatasetId
            ))),
            eq("dts-analytics:card:43")
        );
    }

    @Test
    void unresolved_api_source_can_be_saved_as_governance_blocked_draft() throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(16L);
        screen.setClassification("CONFIDENTIAL");
        screen.setManualClassificationFloor("CONFIDENTIAL");
        screen.setComponentsJson("[]");
        screen.setPagesJson("""
            [
              {
                "id": "overview",
                "components": [
                  {
                    "id": "project-overview",
                    "dataSource": {
                      "type": "api",
                      "sourceType": "api",
                      "apiConfig": {
                        "url": "/bi/api/project-cockpit/screen/overview",
                        "method": "GET"
                      }
                    }
                  }
                ]
              }
            ]
            """);

        service.prepareScreenDraft(screen);

        assertThat(screen.getClassification()).isEqualTo("CONFIDENTIAL");
        assertThat(screen.getClassificationSnapshotId()).isNull();
        assertThat(screen.getClassificationSnapshotVersion()).isNull();
        JsonNode evidence = objectMapper.readTree(screen.getClassificationEvidenceJson());
        assertThat(evidence.path("status").asText()).isEqualTo("BLOCKED_UNRESOLVED");
        assertThat(evidence.path("unresolvedSources").size()).isEqualTo(1);
        assertThat(evidence.path("unresolvedSources").get(0).asText())
            .contains("/bi/api/project-cockpit/screen/overview");
    }

    @Test
    void unresolved_api_source_remains_blocked_for_strict_derivation() {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(16L);
        screen.setClassification("CONFIDENTIAL");
        screen.setManualClassificationFloor("CONFIDENTIAL");
        screen.setComponentsJson("[]");
        screen.setPagesJson("""
            [
              {
                "id": "overview",
                "components": [
                  {
                    "id": "project-overview",
                    "dataSource": {
                      "type": "api",
                      "apiConfig": {
                        "url": "/bi/api/project-cockpit/screen/overview"
                      }
                    }
                  }
                ]
              }
            ]
            """);

        assertThatThrownBy(() -> service.deriveScreen(screen))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("without classification identity")
            .hasMessageContaining("/bi/api/project-cockpit/screen/overview");
    }

    @Test
    void pending_upstream_classification_can_be_saved_as_governance_blocked_draft() throws Exception {
        AnalyticsScreen screen = databaseScreen(17L);
        AnalyticsClassificationClient.ClassificationContractException pending =
            pendingSourceClassification();
        when(client.derive(
            eq("SCREEN"),
            eq("screen:17"),
            eq("SECRET"),
            eq(List.of(new AnalyticsClassificationClient.SubjectRef(
                "ASSET",
                "data-source:a0000000-0000-0000-0000-000000000001"
            ))),
            eq("dts-analytics:screen:17")
        )).thenThrow(pending);

        service.prepareScreenDraft(screen);

        assertThat(screen.getClassification()).isEqualTo("SECRET");
        assertThat(screen.getClassificationSnapshotId()).isNull();
        assertThat(screen.getClassificationSnapshotVersion()).isNull();
        JsonNode evidence = objectMapper.readTree(screen.getClassificationEvidenceJson());
        assertThat(evidence.path("status").asText()).isEqualTo("BLOCKED_UPSTREAM");
        assertThat(evidence.path("blockers").get(0).asText())
            .isEqualTo("CONSUMER_CLASSIFICATION_SOURCE_MISSING");
        assertThat(service.hasUnresolvedScreenSources(screen)).isTrue();
        verify(screenRepository).save(screen);

        when(screenRepository.findById(17L)).thenReturn(Optional.of(screen));
        assertThatThrownBy(() -> service.requireCurrentScreen(17L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("governance-blocked");
        verify(client, never()).requireCurrent("SCREEN", "screen:17");

        assertThatThrownBy(() -> service.deriveScreen(screen)).isSameAs(pending);
    }

    @Test
    void unrelated_platform_failure_still_blocks_draft_save() {
        AnalyticsScreen screen = databaseScreen(18L);
        AnalyticsClassificationClient.ClassificationContractException failure =
            new AnalyticsClassificationClient.ClassificationContractException(
                "Platform classification contract call failed"
            );
        when(client.derive(
            eq("SCREEN"),
            eq("screen:18"),
            eq("SECRET"),
            any(),
            eq("dts-analytics:screen:18")
        )).thenThrow(failure);

        assertThatThrownBy(() -> service.prepareScreenDraft(screen)).isSameAs(failure);
        verify(screenRepository, never()).save(screen);
    }

    @Test
    void blocked_source_screen_counts_as_blocked_and_keeps_its_level() throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(31L);
        screen.setClassification("SECRET");
        screen.setManualClassificationFloor("SECRET");
        screen.setComponentsJson("[]");
        screen.setClassificationSnapshotId("old-snapshot");

        service.markScreenClassificationBlocked(screen, "密级服务暂不可用，请稍后重试");

        JsonNode evidence = objectMapper.readTree(screen.getClassificationEvidenceJson());
        assertThat(evidence.path("status").asText()).isEqualTo("BLOCKED_SOURCE");
        assertThat(evidence.path("reason").asText()).contains("密级服务暂不可用");
        assertThat(screen.getClassification()).isEqualTo("SECRET");
        assertThat(screen.getClassificationSnapshotId()).isNull();
        assertThat(service.hasUnresolvedScreenSources(screen)).isTrue();
    }

    @Test
    void screen_reads_card_from_its_draft_or_published_version() {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(30L);
        screen.setComponentsJson("""
            [{"id": "c1", "type": "bar", "dataSource": {"type": "card", "cardConfig": {"cardId": 7}}}]
            """);
        AnalyticsScreenVersion published = new AnalyticsScreenVersion();
        published.setComponentsJson("""
            [{"id": "c2", "type": "kpi", "dataSource": {"type": "metric", "metricConfig": {"cardId": 8, "metricId": 3}}}]
            """);

        assertThat(service.screenReadsCard(screen, null, 7L)).isTrue();
        assertThat(service.screenReadsCard(screen, null, 8L)).isFalse();
        assertThat(service.screenReadsCard(screen, published, 8L)).isTrue();
        assertThat(service.screenReadsCard(screen, published, 9L)).isFalse();
    }

    @Test
    void sql_with_placeholder_database_is_kept_as_unresolved_instead_of_dropped() throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(19L);
        screen.setClassification("INTERNAL");
        screen.setComponentsJson("""
            [
              {
                "id": "dept-filter",
                "type": "filter-select",
                "name": "事业部/科室",
                "dataSource": {
                  "type": "sql",
                  "sqlConfig": {
                    "databaseId": "{{DATABASE_ID}}",
                    "query": "SELECT dept AS label FROM public.biz_dwd_project_node_v2"
                  }
                }
              }
            ]
            """);
        screen.setPagesJson("[]");

        service.prepareScreenDraft(screen);

        JsonNode evidence = objectMapper.readTree(screen.getClassificationEvidenceJson());
        assertThat(evidence.path("status").asText()).isEqualTo("BLOCKED_UNRESOLVED");
        assertThat(evidence.path("unresolvedSources").get(0).asText())
            .contains("事业部/科室")
            .contains(":sql:");
        verify(client, never()).resolveSqlSources(any());
        assertThatThrownBy(() -> service.deriveScreen(screen))
            .isInstanceOf(AnalyticsConsumerClassificationService.ScreenSourcesUnresolvedException.class);
    }

    @Test
    void rejected_sql_source_names_the_component() {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(20L);
        screen.setClassification("INTERNAL");
        screen.setComponentsJson("""
            [
              {
                "id": "kpi",
                "type": "number-card",
                "name": "风险总数",
                "dataSource": {"type": "sql", "sqlConfig": {"databaseId": 1, "query": "SELECT 1"}}
              },
              {
                "id": "dept-filter",
                "type": "filter-select",
                "name": "事业部/科室",
                "dataSource": {
                  "type": "sql",
                  "sqlConfig": {"databaseId": 1, "query": "SELECT dept FROM biz_dwd_project_node_v2"}
                }
              }
            ]
            """);
        screen.setPagesJson("[]");
        AnalyticsDatabase database = new AnalyticsDatabase();
        database.setId(1L);
        database.setDetailsJson("{\"platformDataSourceId\":\"a0000000-0000-0000-0000-000000000001\"}");
        when(databaseRepository.findById(1L)).thenReturn(Optional.of(database));
        String body = """
            {"status":-1,"message":"SQL 数据来源 biz_dwd_project_node_v2 在多个库中同名（public, staging），请写成 schema.表名",
             "code":"CONSUMER_SQL_SOURCE_AMBIGUOUS","data":{"sourceIndex":1,"table":"biz_dwd_project_node_v2"}}
            """;
        when(client.resolveSqlSources(any())).thenThrow(new AnalyticsClassificationClient.ClassificationContractException(
            "Platform classification contract call failed",
            HttpClientErrorException.create(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "Unprocessable Entity",
                HttpHeaders.EMPTY,
                body.getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8
            )
        ));

        assertThatThrownBy(() -> service.prepareScreenDraft(screen))
            .isInstanceOfSatisfying(AnalyticsConsumerClassificationService.ScreenSqlSourceException.class, ex -> {
                assertThat(ex.getLocation()).contains("事业部/科室").doesNotContain("风险总数");
                assertThat(ex.getReason()).contains("public, staging");
            });
        verify(screenRepository, never()).save(screen);
    }

    @Test
    void low_personnel_clearance_cannot_read_confidential_card() {
        when(client.requireCurrent("CARD", "analytics-card:7"))
            .thenReturn(current("CONFIDENTIAL"));

        assertThatThrownBy(() -> service.requireCardPersonnelClearance(7L, "GENERAL"))
            .isInstanceOf(AnalyticsConsumerClassificationService.PersonnelClassificationDeniedException.class);
    }

    @Test
    void low_personnel_clearance_cannot_read_confidential_dashboard_batch_url() {
        when(client.requireCurrent("REPORT", "analytics-dashboard:9"))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "REPORT",
                "analytics-dashboard:9",
                "CONFIDENTIAL",
                "snapshot-9",
                4L,
                List.of(),
                null,
                List.of()
            ));

        assertThatThrownBy(() -> service.requireDashboardPersonnelClearance(9L, "GENERAL"))
            .isInstanceOf(AnalyticsConsumerClassificationService.PersonnelClassificationDeniedException.class);
    }

    @Test
    void unknown_card_classification_fails_closed() {
        when(client.requireCurrent("CARD", "analytics-card:7"))
            .thenReturn(current("UNKNOWN_LEVEL"));

        assertThatThrownBy(() -> service.requireCardPersonnelClearance(7L, "CORE"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("missing or unknown");
    }

    @Test
    void matching_clearance_can_read_and_seal_export() {
        when(client.requireCurrent("CARD", "analytics-card:7"))
            .thenReturn(current("SECRET"));
        when(client.sealExport(eq("file:7"), any(), eq("dts-analytics:card-export:7")))
            .thenReturn(new AnalyticsClassificationClient.ExportSeal("snapshot-7", "file:7", "SECRET", 3L));

        AnalyticsClassificationClient.ExportSeal seal =
            service.sealCardExport(7L, "file:7", "GENERAL");

        assertThat(seal.effectiveLevel()).isEqualTo("SECRET");
        verify(client).sealExport(eq("file:7"), any(), eq("dts-analytics:card-export:7"));
    }

    @Test
    void blocked_clearance_never_creates_export_seal() {
        when(client.requireCurrent("CARD", "analytics-card:7"))
            .thenReturn(current("CONFIDENTIAL"));

        assertThatThrownBy(() -> service.sealCardExport(7L, "file:7", "GENERAL"))
            .isInstanceOf(AnalyticsConsumerClassificationService.PersonnelClassificationDeniedException.class);
        verify(client, never()).sealExport(any(), any(), any());
    }

    @Test
    void sealScreenExport_enforcesPersonnelClearanceAndSeals() {
        AnalyticsScreen screen = databaseScreen(19L);
        when(screenRepository.findById(19L)).thenReturn(Optional.of(screen));
        when(client.requireCurrent("SCREEN", "screen:19"))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "SCREEN", "screen:19", "SECRET", "snap-19", 1L, List.of(), null, List.of()));
        when(client.sealExport(eq("file:screen:19"), any(), eq("dts-analytics:screen-export:19")))
            .thenReturn(new AnalyticsClassificationClient.ExportSeal("snap-19", "file:screen:19", "SECRET", 1L));

        assertThatThrownBy(() -> service.sealScreenExport(19L, "file:screen:19", "INTERNAL"))
            .isInstanceOf(AnalyticsConsumerClassificationService.PersonnelClassificationDeniedException.class);
        verify(client, never()).sealExport(eq("file:screen:19"), any(), any());

        AnalyticsClassificationClient.ExportSeal seal =
            service.sealScreenExport(19L, "file:screen:19", "SECRET");
        assertThat(seal.effectiveLevel()).isEqualTo("SECRET");
    }

    @Test
    void sealReportRunExport_supportsSessionRunsWithClearanceAndSeal() {
        AnalyticsExploreSessionRepository sessionRepo = Mockito.mock(AnalyticsExploreSessionRepository.class);
        service.setExploreSessionRepository(sessionRepo);

        AnalyticsExploreSession session = new AnalyticsExploreSession();
        session.setTitle("产线分析");
        session.setStepsJson("[{\"title\":\"步骤1\"}]");
        when(sessionRepo.findById(55L)).thenReturn(Optional.of(session));
        when(client.derive("REPORT", "report-session:55", "INTERNAL", List.of(), "dts-analytics:report-session:55"))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "REPORT", "report-session:55", "INTERNAL", "snap-s55", 1L, List.of(), "INTERNAL", List.of()));
        when(client.sealExport(eq("file:run:55"), any(), eq("dts-analytics:report-run:500")))
            .thenReturn(new AnalyticsClassificationClient.ExportSeal("snap-s55", "file:run:55", "INTERNAL", 1L));

        AnalyticsReportRun run = new AnalyticsReportRun();
        org.springframework.test.util.ReflectionTestUtils.setField(run, "id", 500L);
        run.setSourceType("session");
        run.setSourceId(55L);

        assertThatThrownBy(() -> service.sealReportRunExport(run, "file:run:55", "PUBLIC"))
            .isInstanceOf(AnalyticsConsumerClassificationService.PersonnelClassificationDeniedException.class);

        AnalyticsClassificationClient.ExportSeal seal =
            service.sealReportRunExport(run, "file:run:55", "INTERNAL");
        assertThat(seal.snapshotId()).isEqualTo("snap-s55");
    }

    @Test
    void sealReportRunExport_failsClosedWhenSessionRepositoryIsNull() {
        AnalyticsReportRun run = new AnalyticsReportRun();
        org.springframework.test.util.ReflectionTestUtils.setField(run, "id", 501L);
        run.setSourceType("session");
        run.setSourceId(55L);

        assertThatThrownBy(() -> service.sealReportRunExport(run, "file:run:55", "CONFIDENTIAL"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Explore session repository is required");
        Mockito.verifyNoInteractions(client);
    }

    @Test
    void sealReportRunExport_resolvesMixedPublicTableAndInlineSqlSources() {
        AnalyticsExploreSessionRepository sessionRepo = Mockito.mock(AnalyticsExploreSessionRepository.class);
        service.setExploreSessionRepository(sessionRepo);

        AnalyticsDatabase db = new AnalyticsDatabase();
        db.setId(1L);
        db.setDetailsJson("{\"platformDataSourceId\":\"a0000000-0000-0000-0000-000000000001\"}");
        when(databaseRepository.findById(1L)).thenReturn(Optional.of(db));

        AnalyticsTable table = new AnalyticsTable();
        table.setId(10L);
        table.setDatabaseId(1L);
        table.setSchemaName("public");
        table.setName("pub_kpi");
        when(tableRepository.findById(10L)).thenReturn(Optional.of(table));

        AnalyticsExploreSession session = new AnalyticsExploreSession();
        session.setStepsJson("""
            [
              {"title":"公开表","tableId":10},
              {"title":"涉密SQL","params":{"databaseId":1,"query":"SELECT * FROM secret.fin_salary"}}
            ]
            """);
        when(sessionRepo.findById(66L)).thenReturn(Optional.of(session));

        var pubRef = new AnalyticsClassificationClient.SubjectRef(
            "ASSET", "source:a0000000-0000-0000-0000-000000000001/schema:public/table:pub_kpi");
        var sqlRef = new AnalyticsClassificationClient.SubjectRef(
            "ASSET", "source:a0000000-0000-0000-0000-000000000001/schema:secret/table:fin_salary");
        when(client.resolveSqlSources(List.of(new AnalyticsClassificationClient.SqlSource(
            UUID.fromString("a0000000-0000-0000-0000-000000000001"), "SELECT * FROM secret.fin_salary"))))
            .thenReturn(List.of(sqlRef));
        when(client.derive(
            eq("REPORT"),
            eq("report-session:66"),
            isNull(),
            eq(List.of(pubRef, sqlRef)),
            eq("dts-analytics:report-session:66")))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "REPORT", "report-session:66", "CONFIDENTIAL", "snap-s66", 1L, List.of(), null, List.of()));

        AnalyticsReportRun run = new AnalyticsReportRun();
        org.springframework.test.util.ReflectionTestUtils.setField(run, "id", 502L);
        run.setSourceType("session");
        run.setSourceId(66L);

        assertThatThrownBy(() -> service.sealReportRunExport(run, "file:run:66", "SECRET"))
            .isInstanceOf(AnalyticsConsumerClassificationService.PersonnelClassificationDeniedException.class);
        verify(client).resolveSqlSources(any());
        verify(client).derive(eq("REPORT"), eq("report-session:66"), isNull(), eq(List.of(pubRef, sqlRef)), any());
        verify(client, never()).sealExport(any(), any(), any());
    }

    @Test
    void sealReportRunExport_includesStandaloneDatabaseIdAlongsideTable() {
        AnalyticsExploreSessionRepository sessionRepo = Mockito.mock(AnalyticsExploreSessionRepository.class);
        service.setExploreSessionRepository(sessionRepo);

        AnalyticsDatabase db1 = new AnalyticsDatabase();
        db1.setId(1L);
        db1.setDetailsJson("{\"platformDataSourceId\":\"a0000000-0000-0000-0000-000000000001\"}");
        when(databaseRepository.findById(1L)).thenReturn(Optional.of(db1));

        AnalyticsDatabase db2 = new AnalyticsDatabase();
        db2.setId(2L);
        db2.setDetailsJson("{\"platformDataSourceId\":\"b0000000-0000-0000-0000-000000000002\"}");
        when(databaseRepository.findById(2L)).thenReturn(Optional.of(db2));

        AnalyticsTable table = new AnalyticsTable();
        table.setId(10L);
        table.setDatabaseId(1L);
        table.setSchemaName("public");
        table.setName("pub_kpi");
        when(tableRepository.findById(10L)).thenReturn(Optional.of(table));

        AnalyticsExploreSession session = new AnalyticsExploreSession();
        session.setStepsJson("""
            [
              {"title":"公开表","tableId":10},
              {"title":"独立数据源","databaseId":2}
            ]
            """);
        when(sessionRepo.findById(67L)).thenReturn(Optional.of(session));

        var pubRef = new AnalyticsClassificationClient.SubjectRef(
            "ASSET", "source:a0000000-0000-0000-0000-000000000001/schema:public/table:pub_kpi");
        var dbRef = new AnalyticsClassificationClient.SubjectRef(
            "ASSET", "data-source:b0000000-0000-0000-0000-000000000002");
        when(client.derive(
            eq("REPORT"),
            eq("report-session:67"),
            isNull(),
            eq(List.of(pubRef, dbRef)),
            eq("dts-analytics:report-session:67")))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "REPORT", "report-session:67", "SECRET", "snap-s67", 1L, List.of(), null, List.of()));
        when(client.sealExport(eq("file:run:67"), any(), eq("dts-analytics:report-run:503")))
            .thenReturn(new AnalyticsClassificationClient.ExportSeal("snap-s67", "file:run:67", "SECRET", 1L));

        AnalyticsReportRun run = new AnalyticsReportRun();
        org.springframework.test.util.ReflectionTestUtils.setField(run, "id", 503L);
        run.setSourceType("session");
        run.setSourceId(67L);

        AnalyticsClassificationClient.ExportSeal seal = service.sealReportRunExport(run, "file:run:67", "SECRET");
        assertThat(seal.effectiveLevel()).isEqualTo("SECRET");
        verify(client).derive(eq("REPORT"), eq("report-session:67"), isNull(), eq(List.of(pubRef, dbRef)), any());
    }

    @Test
    void sealReportRunExport_rejectsUnresolvedPlaceholderSql() {
        AnalyticsExploreSessionRepository sessionRepo = Mockito.mock(AnalyticsExploreSessionRepository.class);
        service.setExploreSessionRepository(sessionRepo);

        AnalyticsExploreSession session = new AnalyticsExploreSession();
        session.setStepsJson("[{\"title\":\"未绑定SQL\",\"params\":{\"databaseId\":\"{{DATABASE_ID}}\",\"query\":\"SELECT * FROM secret.fin_salary\"}}]");
        when(sessionRepo.findById(68L)).thenReturn(Optional.of(session));

        AnalyticsReportRun run = new AnalyticsReportRun();
        org.springframework.test.util.ReflectionTestUtils.setField(run, "id", 504L);
        run.setSourceType("session");
        run.setSourceId(68L);

        assertThatThrownBy(() -> service.sealReportRunExport(run, "file:run:68", "CONFIDENTIAL"))
            .isInstanceOf(AnalyticsConsumerClassificationService.ScreenSourcesUnresolvedException.class);
        Mockito.verifyNoInteractions(client);
    }

    @Test
    void legacy_screen_with_unclassified_sources_keeps_its_06patch_level() throws Exception {
        AnalyticsScreen screen = databaseScreen(17L);
        screen.setManualClassificationFloor("CONFIDENTIAL");
        when(client.derive(eq("SCREEN"), eq("screen:17"), eq("CONFIDENTIAL"), eq(List.of(new AnalyticsClassificationClient.SubjectRef(
            "ASSET", "data-source:a0000000-0000-0000-0000-000000000001"))), eq("dts-analytics:screen:17")))
            .thenThrow(pendingSourceClassification());
        when(client.derive("SCREEN", "screen:17", "CONFIDENTIAL", List.of(), "upgrade:v2.2.3:legacy-floor:screen:17"))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "SCREEN", "screen:17", "CONFIDENTIAL", "snapshot-17", 1L, List.of(), "CONFIDENTIAL", List.of()));

        var derivation = service.deriveLegacyScreen(screen);

        assertThat(derivation.legacyFloor()).isTrue();
        assertThat(screen.getClassification()).isEqualTo("CONFIDENTIAL");
        assertThat(screen.getClassificationSnapshotId()).isEqualTo("snapshot-17");
        assertThat(screen.getClassificationSnapshotVersion()).isEqualTo(1L);
        JsonNode evidence = objectMapper.readTree(screen.getClassificationEvidenceJson());
        assertThat(evidence.path("legacyFloor").asBoolean()).isTrue();
        assertThat(evidence.path("legacyLevel").asText()).isEqualTo("CONFIDENTIAL");
        assertThat(evidence.path("blocker").asText()).isEqualTo("CONSUMER_CLASSIFICATION_SOURCE_MISSING");
        assertThat(evidence.path("blockerDetail").asText()).contains("data-source:a0000000-0000-0000-0000-000000000001");
        // The evidence the upgrade check (v3 screen-classification-check.sql) and the recompute query look for.
        assertThat(screen.getClassificationEvidenceJson()).contains("\"legacyFloor\":true");
        assertThat(service.isLegacyFloor(screen)).isTrue();
        assertThat(service.hasUnresolvedScreenSources(screen)).isFalse();
        verify(screenRepository).updateBackgroundClassification(eq(17L), any(), eq("CONFIDENTIAL"),
            eq("CONFIDENTIAL"), eq("snapshot-17"), eq(1L), any(), any());
    }

    @Test
    void legacy_screen_derivation_does_not_hide_other_failures() {
        AnalyticsScreen screen = databaseScreen(18L);
        var outage = new AnalyticsClassificationClient.ClassificationContractException(
            "Platform classification contract call failed",
            HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE, "Unavailable", HttpHeaders.EMPTY,
                new byte[0], StandardCharsets.UTF_8));
        when(client.derive(eq("SCREEN"), eq("screen:18"), eq("SECRET"), any(), eq("dts-analytics:screen:18"))).thenThrow(outage);

        assertThatThrownBy(() -> service.deriveLegacyScreen(screen)).isSameAs(outage);
        verify(client, never()).derive(eq("SCREEN"), eq("screen:18"), eq("SECRET"), eq(List.of()), any());
        assertThat(screen.getClassificationSnapshotId()).isNull();
        assertThat(outage.describe()).isEqualTo("Platform classification contract call failed: HTTP 503");
    }

    @Test
    void legacy_floor_screen_is_raised_once_its_sources_are_classified() throws Exception {
        AnalyticsScreen screen = databaseScreen(19L);
        screen.setClassificationSnapshotId("floor-19");
        screen.setClassificationEvidenceJson("{\"legacyFloor\":true,\"legacyLevel\":\"SECRET\"}");
        var sources = List.of(new AnalyticsClassificationClient.SubjectRef("ASSET", "data-source:a0000000-0000-0000-0000-000000000001"));
        when(client.derive("SCREEN", "screen:19", "SECRET", sources, "dts-analytics:screen:19"))
            .thenThrow(pendingSourceClassification())
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "SCREEN", "screen:19", "CONFIDENTIAL", "snapshot-19", 2L, List.of(), "SECRET", List.of()));

        assertThat(service.recomputeLegacyFloorScreen(screen)).isFalse();
        assertThat(screen.getClassificationSnapshotId()).isEqualTo("floor-19");
        assertThat(service.recomputeLegacyFloorScreen(screen)).isTrue();
        assertThat(screen.getClassification()).isEqualTo("CONFIDENTIAL");
        assertThat(screen.getClassificationSnapshotId()).isEqualTo("snapshot-19");
        assertThat(service.isLegacyFloor(screen)).isFalse();
        assertThat(service.recomputeLegacyFloorScreen(screen)).isFalse();
    }

    private AnalyticsClassificationClient.ClassificationResult current(String effectiveLevel) {
        return new AnalyticsClassificationClient.ClassificationResult(
            "CARD",
            "analytics-card:7",
            effectiveLevel,
            "snapshot-7",
            3L,
            List.of(),
            null,
            List.of()
        );
    }

    private AnalyticsScreen databaseScreen(long id) {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(id);
        screen.setClassification("SECRET");
        screen.setManualClassificationFloor("SECRET");
        screen.setComponentsJson("""
            [
              {
                "id": "project-total",
                "dataSource": {
                  "type": "sql",
                  "sqlConfig": {"databaseId": 1}
                }
              }
            ]
            """);
        screen.setPagesJson("[]");

        AnalyticsDatabase database = new AnalyticsDatabase();
        database.setId(1L);
        database.setDetailsJson(
            "{\"platformDataSourceId\":\"a0000000-0000-0000-0000-000000000001\"}"
        );
        when(databaseRepository.findById(1L)).thenReturn(Optional.of(database));
        return screen;
    }

    private AnalyticsClassificationClient.ClassificationContractException pendingSourceClassification() {
        String body = """
            {
              "title": "Internal Server Error",
              "status": 500,
              "detail": "Consumer source classification is missing or pending: ASSET/data-source:a0000000-0000-0000-0000-000000000001",
              "message": "error.http.500"
            }
            """;
        HttpServerErrorException remote = HttpServerErrorException.create(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "Internal Server Error",
            HttpHeaders.EMPTY,
            body.getBytes(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8
        );
        return new AnalyticsClassificationClient.ClassificationContractException(
            "Platform classification contract call failed",
            remote
        );
    }
}
