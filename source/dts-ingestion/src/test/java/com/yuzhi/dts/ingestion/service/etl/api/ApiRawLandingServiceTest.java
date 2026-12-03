package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real target transactions: page staging, all-resource publication and commit receipts. */
@Testcontainers
class ApiRawLandingServiceTest {
    @Container private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("f2_api_landing_test").withUsername("f2_test").withPassword("f2_test");
    private final ObjectMapper objectMapper = new ObjectMapper();
    private JdbcTemplate jdbc;
    private JdbcMetadataService metadata;
    private ApiRawLandingService service;

    @BeforeEach void resetTarget() throws Exception {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("DROP SCHEMA public CASCADE");
        jdbc.execute("CREATE SCHEMA public");
        metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenAnswer(call ->
            DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        service = new ApiRawLandingService(metadata, objectMapper, new ApiProperties());
    }

    @Test void pagesRemainInvisibleUntilTheWholeBatchPublishes() throws Exception {
        var task = task(); var execution = execution();
        try (var session = service.openSession(plan(), task, execution, new ApiExecutionWorkers.Control(), Map.of())) {
            session.accept(page("orders", 1, objectMapper.readTree("{\"id\":1}")));
            assertThat(tableExists("ods_api_crm_orders")).isFalse();
            session.accept(page("orders", 2, objectMapper.readTree("{\"id\":2}")));
            assertThat(session.publish(result -> {}).rowsWritten()).isEqualTo(2);
        }
        assertThat(count("ods_api_crm_orders")).isEqualTo(2);
        var receipt = service.observeCommit(task, execution);
        assertThat(receipt.state()).isEqualTo(ApiRawLandingService.CommitState.COMMITTED);
        assertThat(receipt.result().rowsRead()).isEqualTo(2);
        assertThat(receipt.result().rowsWritten()).isEqualTo(2);
    }

    @Test void aLaterResourceFailureRollsBackEarlierRowsCheckpointsAndReceipt() throws Exception {
        var setup = execution(); setup.setId(99L); setup.setBatchId("setup-customers");
        service.land(plan(), task(), setup, List.of(page("customers", 1, objectMapper.readTree("{\"id\":99}"))));
        jdbc.execute("ALTER TABLE ods_api_crm_customers ADD CONSTRAINT reject_new_rows CHECK (false) NOT VALID");
        var execution = execution();
        assertThatThrownBy(() -> service.land(plan(), task(), execution, List.of(
            page("orders", 1, objectMapper.readTree("{\"id\":1,\"updatedAt\":\"2026-01-01T00:00:00Z\"}")),
            page("customers", 1, objectMapper.readTree("{\"id\":2}")))))
            .isInstanceOf(IllegalStateException.class);
        assertThat(tableExists("ods_api_crm_orders")).isFalse();
        assertThat(count("ods_api_crm_customers")).isEqualTo(1);
        assertThat(service.loadCheckpoints(plan(), task())).isEmpty();
        assertThat(service.observeCommit(task(), execution).state()).isEqualTo(ApiRawLandingService.CommitState.NOT_COMMITTED);
    }

    @Test void closingAnUnpublishedPageSessionLeavesNoVisibleBatch() throws Exception {
        var execution = execution();
        try (var session = service.openSession(plan(), task(), execution, new ApiExecutionWorkers.Control(), Map.of())) {
            session.accept(page("orders", 1, objectMapper.readTree("{\"id\":1}")));
        }
        assertThat(tableExists("ods_api_crm_orders")).isFalse();
        assertThat(service.observeCommit(task(), execution).state()).isEqualTo(ApiRawLandingService.CommitState.NOT_COMMITTED);
    }

    @Test void committedIdentityCannotPublishAgainAndItsReceiptCanBeRecovered() throws Exception {
        var execution = execution();
        var pages = List.of(page("orders", 1, objectMapper.readTree("{\"id\":1,\"updatedAt\":\"2026-01-01T00:00:00Z\"}")));
        assertThat(service.land(plan(), task(), execution, pages).rowsWritten()).isEqualTo(1);
        assertThatThrownBy(() -> service.land(plan(), task(), execution, pages)).isInstanceOf(IllegalStateException.class);
        assertThat(count("ods_api_crm_orders")).isEqualTo(1);
        assertThat(service.observeCommit(task(), execution).state()).isEqualTo(ApiRawLandingService.CommitState.COMMITTED);
        assertThat(service.loadCheckpoints(plan(), task())).containsEntry("orders", "2026-01-01T00:00:00Z");
    }

    @Test void aConcurrentCheckpointAdvanceRejectsPublicationWithoutOverwritingIt() throws Exception {
        var checkpoints = service.loadCheckpoints(plan(), task());
        var execution = execution();
        try (var session = service.openSession(plan(), task(), execution, new ApiExecutionWorkers.Control(), checkpoints)) {
            session.accept(page("orders", 1, objectMapper.readTree("{\"id\":1,\"updatedAt\":\"2026-01-01T00:00:00Z\"}")));
            jdbc.update("INSERT INTO dts_api_ingestion_checkpoint(task_id,resource_id,cursor_value) VALUES (10,'orders','2026-02-01T00:00:00Z')");
            assertThatThrownBy(() -> session.publish(result -> {})).isInstanceOf(IllegalStateException.class)
                .cause().isInstanceOf(ApiHttpException.class)
                .satisfies(error -> assertThat(((ApiHttpException) error).getCode()).isEqualTo("API_RUNTIME_CHECKPOINT_CHANGED"));
        }
        assertThat(tableExists("ods_api_crm_orders")).isFalse();
        assertThat(service.loadCheckpoints(plan(), task())).containsEntry("orders", "2026-02-01T00:00:00Z");
    }

    @Test void backfillWritesRowsWithoutAdvancingTheIncrementalCheckpoint() throws Exception {
        service.loadCheckpoints(plan(), task());
        jdbc.update("INSERT INTO dts_api_ingestion_checkpoint(task_id,resource_id,cursor_value) VALUES (10,'orders','2026-02-01T00:00:00Z')");
        var execution = execution();
        execution.setBackfillWindowStart(Instant.parse("2026-01-01T00:00:00Z"));
        execution.setBackfillWindowEnd(Instant.parse("2026-01-02T00:00:00Z"));
        assertThat(service.land(plan(), task(), execution,
            List.of(page("orders", 1, objectMapper.readTree("{\"id\":1,\"updatedAt\":\"2026-01-01T00:00:00Z\"}")))).rowsWritten()).isEqualTo(1);
        assertThat(service.loadCheckpoints(plan(), task())).containsEntry("orders", "2026-02-01T00:00:00Z");
    }

    @Test void configuredPrefixAndBoundedPageBatchesPreserveEveryRecord() throws Exception {
        var properties = new ApiProperties(); properties.setTablePrefix("ods_ext_"); properties.getLanding().setBatchSize(2);
        var landing = new ApiRawLandingService(metadata, objectMapper, properties);
        var result = landing.land(planWithoutResourceMappings(), task(), execution(), List.of(
            page("orders", 1, objectMapper.readTree("{\"id\":1}")),
            page("orders", 1, objectMapper.readTree("{\"id\":2}")),
            page("orders", 2, objectMapper.readTree("{\"id\":3}"))));
        assertThat(result.rowsWritten()).isEqualTo(3);
        assertThat(count("ods_ext_orders")).isEqualTo(3);
    }

    @Test void registeredTargetConnectionIsUsedForCheckpointAndPublication() throws Exception {
        var sources = mock(IngestionSourceResolver.class); var targetId = UUID.randomUUID();
        var info = new JdbcMetadataService.JdbcConnectionInfo(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            "org.postgresql.Driver", "42.3.9", Map.of("sslmode", "disable"));
        when(sources.resolveJdbcInfo(targetId)).thenReturn(info);
        var task = task(); task.setDestinationConfig(objectMapper.createObjectNode().put("targetDataSourceId", targetId.toString()));
        var landing = new ApiRawLandingService(metadata, sources, objectMapper, new ApiProperties());
        assertThat(landing.land(plan(), task, execution(), List.of(page("orders", 1, objectMapper.readTree("{\"id\":1}")))).rowsWritten()).isEqualTo(1);
        verify(metadata, atLeastOnce()).openConnection(info);
    }

    @Test void publishedApiTablesRecordTaskAndBatchIdsIncludingPreExistingLegacyTables() throws Exception {
        // Legacy API table created before _dts_task_id was part of the raw landing contract.
        jdbc.execute("CREATE TABLE ods_api_crm_orders (id BIGSERIAL PRIMARY KEY, _dts_raw_record JSONB NOT NULL, "
            + "_dts_source_system TEXT, _dts_source_resource TEXT, _dts_endpoint TEXT, "
            + "_dts_import_time TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(), _dts_batch_id TEXT, "
            + "_dts_execution_id TEXT, _dts_page_no INTEGER, _dts_record_no INTEGER, _dts_cursor_value TEXT, "
            + "_dts_record_hash TEXT NOT NULL, UNIQUE (_dts_source_resource, _dts_record_hash))");
        var task = task();
        var execution = execution();
        assertThat(service.land(plan(), task, execution, List.of(
            page("orders", 1, objectMapper.readTree("{\"id\":1}")),
            page("customers", 1, objectMapper.readTree("{\"id\":2}")))).rowsWritten()).isEqualTo(2);

        Long orderMatches = jdbc.queryForObject(
            "SELECT count(*) FROM ods_api_crm_orders WHERE \"_dts_task_id\"::text = ? AND \"_dts_batch_id\"::text = ?",
            Long.class, String.valueOf(task.getId()), execution.getBatchId());
        Long customerMatches = jdbc.queryForObject(
            "SELECT count(*) FROM ods_api_crm_customers WHERE \"_dts_task_id\"::text = ? AND \"_dts_batch_id\"::text = ?",
            Long.class, String.valueOf(task.getId()), execution.getBatchId());
        assertThat(orderMatches).isEqualTo(1L);
        assertThat(customerMatches).isEqualTo(1L);
    }

    @Test void publicationToAReadyTableDoesNotWaitForOrdinaryReaders() throws Exception {
        var setup = execution(); setup.setId(99L); setup.setBatchId("setup-orders");
        service.land(plan(), task(), setup, List.of(page("orders", 1, objectMapper.readTree("{\"id\":99}"))));
        var properties = new ApiProperties();
        properties.setReadTimeout(java.time.Duration.ofSeconds(1));
        var landing = new ApiRawLandingService(metadata, objectMapper, properties);
        try (var reader = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            reader.setAutoCommit(false);
            try {
                try (var statement = reader.createStatement(); var rows = statement.executeQuery("SELECT count(*) FROM ods_api_crm_orders")) {
                    assertThat(rows.next()).isTrue();
                }
                assertThat(landing.land(plan(), task(), execution(),
                    List.of(page("orders", 1, objectMapper.readTree("{\"id\":1}")))).rowsWritten()).isEqualTo(1);
            } finally { reader.rollback(); }
        }
        assertThat(count("ods_api_crm_orders")).isEqualTo(2);
    }

    @Test void unboundApiPublicationResolvesConnectionSchemaWhenModelTargetGuardIsInjected() throws Exception {
        var platform = mock(com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient.class);
        org.mockito.Mockito.when(platform.inspectTargetStructurePolicy(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.any()
        )).thenReturn(com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient.TargetStructurePolicyResult.unreachable());
        var guard = new com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard(platform);
        var landing = new ApiRawLandingService(metadata, null, objectMapper, new ApiProperties(), guard, null);

        var result = landing.land(plan(), task(), execution(), List.of(page("orders", 1, objectMapper.readTree("{\"id\":7}"))));

        assertThat(result.rowsWritten()).isEqualTo(1);
        @SuppressWarnings("unchecked")
        var sent = (org.mockito.ArgumentCaptor<List<com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient.TargetPolicyQuery>>)
            (org.mockito.ArgumentCaptor<?>) org.mockito.ArgumentCaptor.forClass(List.class);
        verify(platform).inspectTargetStructurePolicy(org.mockito.ArgumentMatchers.isNull(), sent.capture(), org.mockito.ArgumentMatchers.eq(10L));
        assertThat(sent.getValue()).hasSize(1);
        assertThat(sent.getValue().getFirst().schema()).isEqualTo("public");
        assertThat(sent.getValue().getFirst().table()).isEqualTo("ods_api_crm_orders");
    }

    @Test void snapshotReplaceRejectsBackfillLegacyRowsAndPrePublishCancellation() throws Exception {
        var targets = mock(com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.class);
        when(targets.checkUnboundTarget(any(), any(), any(), any()))
            .thenReturn(new com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.UnboundTargetPolicy(true, true, true));
        var landing = new ApiRawLandingService(metadata, null, objectMapper, new ApiProperties(), targets, null);
        ExecutionPlan snapshotPlan = new ExecutionPlan(
            "api-http", "api", "1.2.0", null,
            Map.of(
                "syncMode", "full_refresh",
                "sourceConfig", Map.of(
                    "baseUrl", "https://erp.example.test",
                    "resources", List.of(Map.of(
                        "resourceId", "budget_exec",
                        "path", "/nccloud/api/pim/bi/queryData",
                        "method", "POST",
                        "bodyTemplate", "{}",
                        "recordPath", "data.datas",
                        "targetTable", "ods_api_erp_guard",
                        "responsePolicy", Map.of(
                            "successPath", "success", "successValue", true,
                            "codePath", "code", "successCode", "1000000000",
                            "totalPath", "data.total"
                        ),
                        "landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", false)
                    ))
                )
            ),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );

        // 1. Backfill execution rejected immediately
        var backfillExec = execution();
        backfillExec.setBackfillWindowStart(Instant.parse("2026-01-01T00:00:00Z"));
        backfillExec.setBackfillWindowEnd(Instant.parse("2026-01-02T00:00:00Z"));
        assertThatThrownBy(() -> landing.openSession(snapshotPlan, task(), backfillExec, new ApiExecutionWorkers.Control(), Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("非回补");

        // 2. Pre-existing legacy table containing NULL _dts_task_id row rejected without modifying data
        jdbc.execute("CREATE TABLE ods_api_erp_guard (id BIGSERIAL PRIMARY KEY, _dts_raw_record JSONB NOT NULL, "
            + "_dts_source_system TEXT, _dts_source_resource TEXT, _dts_endpoint TEXT, "
            + "_dts_import_time TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(), _dts_batch_id TEXT, "
            + "_dts_execution_id TEXT, _dts_task_id TEXT, _dts_page_no INTEGER, _dts_record_no INTEGER, "
            + "_dts_cursor_value TEXT, _dts_record_hash TEXT NOT NULL, UNIQUE (_dts_source_resource, _dts_record_hash))");
        jdbc.execute("INSERT INTO ods_api_erp_guard(_dts_raw_record, _dts_source_resource, _dts_record_hash) "
            + "VALUES ('{\"legacy\":true}'::jsonb, 'budget_exec', 'legacy-hash')");
        var legacyPage = new ApiHttpEngine.ApiHttpResult(
            "budget_exec", URI.create("https://erp.example.test/nccloud/api/pim/bi/queryData"), 200,
            Map.of(), "{\"data\":{\"datas\":[{\"id\":1}],\"total\":1}}".getBytes(StandardCharsets.UTF_8),
            1, 1, List.of(objectMapper.readTree("{\"id\":1}")), null, 1L
        );
        assertThatThrownBy(() -> landing.land(snapshotPlan, task(), execution(), List.of(legacyPage)))
            .isInstanceOf(IllegalStateException.class)
            .hasStackTraceContaining("无可验证归属的数据");
        assertThat(count("ods_api_erp_guard")).isEqualTo(1);

        // 3. Clean table round 1 publishes, then round 2 cancelled before publish preserves round 1 intact
        jdbc.execute("DROP TABLE ods_api_erp_guard");
        var exec1 = execution();
        exec1.setId(201L);
        exec1.setBatchId("snap-batch-1");
        assertThat(landing.land(snapshotPlan, task(), exec1, List.of(legacyPage)).rowsWritten()).isEqualTo(1);
        assertThat(count("ods_api_erp_guard")).isEqualTo(1);

        var exec2 = execution();
        exec2.setId(202L);
        exec2.setBatchId("snap-batch-2");
        var cancelControl = new ApiExecutionWorkers.Control();
        var round2Page = new ApiHttpEngine.ApiHttpResult(
            "budget_exec", URI.create("https://erp.example.test/nccloud/api/pim/bi/queryData"), 200,
            Map.of(), "{\"data\":{\"datas\":[{\"id\":2},{\"id\":3}],\"total\":2}}".getBytes(StandardCharsets.UTF_8),
            1, 1, List.of(objectMapper.readTree("{\"id\":2}"), objectMapper.readTree("{\"id\":3}")), null, 2L
        );
        try (var session = landing.openSession(snapshotPlan, task(), exec2, cancelControl, Map.of())) {
            session.accept(round2Page);
            cancelControl.requestStop(new ApiHttpException("API_RUNTIME_CANCELLED", "API 执行已请求停止", null, 0));
            assertThatThrownBy(() -> session.publish(result -> {}))
                .isInstanceOf(ApiHttpException.class)
                .extracting("code")
                .isEqualTo("API_RUNTIME_CANCELLED");
        }
        assertThat(count("ods_api_erp_guard")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT _dts_batch_id FROM ods_api_erp_guard", String.class)).isEqualTo("snap-batch-1");
    }

    @Test void paginatedSnapshotPublishesOnlyCompleteDataForTheSameScope() throws Exception {
        var targets = mock(com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.class);
        when(targets.checkUnboundTarget(any(), any(), any(), any()))
            .thenReturn(new com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.UnboundTargetPolicy(true, true, true));
        var landing = new ApiRawLandingService(metadata, null, objectMapper, new ApiProperties(), targets, null);
        ExecutionPlan plan = pagedSnapshotPlan("current");
        landing.requireBulkLoadMode(plan, task(), "FULL");
        assertThatThrownBy(() -> landing.requireBulkLoadMode(plan, task(), "APPEND"))
            .hasMessageContaining("INGESTION_BATCH_MODE_MISMATCH");
        var first = execution();
        first.setId(301L);
        first.setBatchId("paged-first");
        assertThat(landing.land(plan, task(), first,
            List.of(snapshotPage(1, 2, "current", 1), snapshotPage(2, 2, "current", 2))).rowsWritten()).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT _dts_execution_id FROM ods_api_paged_snapshot", String.class))
            .containsExactly("301", "301");

        var second = execution();
        second.setId(302L);
        second.setBatchId("paged-second");
        try (var session = landing.openSession(plan, task(), second, new ApiExecutionWorkers.Control(), Map.of())) {
            assertThat(session.snapshotReader()).isNull();
            session.accept(snapshotPage(1, 2, "current", 3));
        }
        assertThat(jdbc.queryForList("SELECT _dts_batch_id FROM ods_api_paged_snapshot", String.class))
            .containsExactly("paged-first", "paged-first");
        assertThatThrownBy(() -> landing.land(plan, task(), second, List.of(snapshotPage(1, 2, "current", 3))))
            .hasStackTraceContaining("源端总条数不一致");
        assertThatThrownBy(() -> landing.land(plan, task(), second,
            List.of(snapshotPage(1, 2, "current", 3), snapshotPage(2, 2, "current", 3))))
            .hasStackTraceContaining("存在重复记录");
        assertThatThrownBy(() -> landing.land(plan, task(), second,
            List.of(snapshotPage(1, 2, "current", 3), snapshotPage(2, 3, "current", 4))))
            .hasStackTraceContaining("声明总数");
        assertThatThrownBy(() -> landing.land(plan, task(), second,
            List.of(snapshotPage(1, 2, "current", 3), snapshotPage(2, 2, "other", 4))))
            .hasStackTraceContaining("取数范围");
        assertThatThrownBy(() -> landing.land(plan, task(), second,
            List.of(snapshotPage(1, 2, "current&offset=0", 3), snapshotPage(2, 2, "current&offset=5", 4))))
            .hasStackTraceContaining("取数范围");
        assertThatThrownBy(() -> landing.land(pagedSnapshotPlan("other"), task(), second,
            List.of(snapshotPage(1, 2, "other", 3), snapshotPage(2, 2, "other", 4))))
            .hasStackTraceContaining("取数范围");
        assertThat(jdbc.queryForList("SELECT _dts_batch_id FROM ods_api_paged_snapshot", String.class))
            .containsExactly("paged-first", "paged-first");

        assertThat(landing.land(plan, task(), second,
            List.of(snapshotPage(1, 1, "current", 4))).rowsWritten()).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT _dts_raw_record->>'id' FROM ods_api_paged_snapshot", String.class))
            .containsExactly("4");
    }

    private ApiHttpEngine.ApiHttpResult snapshotPage(int page, long total, String scope, int id) throws Exception {
        return new ApiHttpEngine.ApiHttpResult("orders",
            URI.create("https://erp.example.test/orders?scope=" + scope + "&page=" + page),
            200, Map.of(), new byte[0], 1, page, List.of(objectMapper.readTree("{\"id\":" + id + "}")), null, total);
    }

    private ExecutionPlan pagedSnapshotPlan(String scope) {
        Map<String, Object> resource = Map.of(
            "resourceId", "orders",
            "path", "/orders",
            "query", Map.of("scope", scope),
            "pagination", Map.of("type", "page"),
            "recordPath", "data.records",
            "targetTable", "ods_api_paged_snapshot",
            "responsePolicy", Map.of(
                "successPath", "success", "successValue", true,
                "codePath", "code", "successCode", 0,
                "totalPath", "data.total"
            ),
            "landing", Map.of("writeMode", "replace_snapshot")
        );
        return new ExecutionPlan("api-http", "api", "1.2.0", null,
            Map.of("syncMode", "full_refresh", "sourceConfig",
                Map.of("baseUrl", "https://erp.example.test", "resource", resource)),
            List.of(), new ExecutionPlan.CheckpointPolicy("none", null, "task_success"), Map.of());
    }

    @Test void bulkLoadAppendAndUpsertUseTheirActualPostgresWriters() throws Exception {
        var first = execution();
        var second = execution();
        second.setId(101L);
        second.setBatchId("batch-2");
        var pagesBefore = List.of(page("orders", 1, objectMapper.readTree("{\"id\":1,\"name\":\"before\",\"updatedAt\":\"2026-06-01T00:00:00Z\"}")));
        var pagesAfter = List.of(page("orders", 1, objectMapper.readTree("{\"id\":1,\"name\":\"after\",\"updatedAt\":\"2026-06-02T00:00:00Z\"}")));
        var append = bulkLoadPlan("ods_api_append", Map.of("writeMode", "append_dedup"));
        service.requireBulkLoadMode(append, task(), "INCREMENTAL");
        service.requireBulkLoadMode(append, task(), "APPEND");
        assertThatThrownBy(() -> service.requireBulkLoadMode(append, task(), "UPSERT"))
            .hasMessageContaining("INGESTION_BATCH_MODE_MISMATCH");
        service.land(append, task(), first, pagesBefore);
        service.land(append, task(), second, pagesAfter);
        assertThat(count("ods_api_append")).isEqualTo(2);
        assertThat(service.loadCheckpoints(append, task())).containsEntry("orders", "2026-06-02T00:00:00Z");

        first.setId(102L);
        first.setBatchId("batch-3");
        second.setId(103L);
        second.setBatchId("batch-4");
        var upsert = bulkLoadPlan("ods_api_upsert", Map.of("writeMode", "upsert", "businessKeyFields", List.of("id")));
        service.requireBulkLoadMode(upsert, task(), "UPSERT");
        assertThatThrownBy(() -> service.requireBulkLoadMode(upsert, task(), "APPEND"))
            .hasMessageContaining("INGESTION_BATCH_MODE_MISMATCH");
        service.land(upsert, task(), first, pagesBefore);
        service.land(upsert, task(), second, pagesAfter);
        assertThat(jdbc.queryForList("SELECT _dts_raw_record->>'name' FROM ods_api_upsert", String.class)).containsExactly("after");
    }

    private ExecutionPlan bulkLoadPlan(String target, Map<String, Object> landing) {
        return new ExecutionPlan("api-http", "api", "1.2.0", null, Map.of("syncMode", "incremental", "sourceConfig",
            Map.of("resource", Map.of("resourceId", "orders", "targetTable", target, "landing", landing,
                "cursor", Map.of("type", "datetime", "field", "updatedAt")))),
            List.of(), new ExecutionPlan.CheckpointPolicy("cursor", "updatedAt", "resource_success"), Map.of());
    }

    @Test void bulkLoadRejectsAConnectionSchemaDifferentFromTheApprovedDestination() {
        var task = task();
        ((com.fasterxml.jackson.databind.node.ObjectNode) task.getDestinationConfig()).put("schema", "ods");
        var execution = execution();
        execution.setReplaceMode("BULK_LOAD_APPEND");
        var plan = bulkLoadPlan("ods_api_orders", Map.of("writeMode", "append_dedup"));

        assertThatThrownBy(() -> service.openSession(plan, task, execution, new ApiExecutionWorkers.Control(), Map.of()))
            .hasMessageContaining("INGESTION_BATCH_TARGET_MISMATCH");
        assertThat(tableExists("ods_api_orders")).isFalse();
    }

    private boolean tableExists(String name) { return Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, name)); }
    private long count(String table) { return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class); }

    private ExecutionPlan plan() {
        return new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of(
                "sourceConfig",
                Map.of(
                    "sourceSystem",
                    "CRM",
                    "resources",
                    List.of(
                        Map.of(
                            "resourceId",
                            "orders",
                            "targetTable",
                            "ods_api_crm_orders",
                            "cursor",
                            Map.of("type", "datetime", "field", "updatedAt")
                        ),
                        Map.of("resourceId", "customers", "targetTable", "ods_api_crm_customers")
                    )
                )
            ),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("cursor", "updatedAt", "resource_success"),
            Map.of("engine", "api-http")
        );
    }

    private ExecutionPlan planWithoutResourceMappings() {
        return new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of("sourceConfig", Map.of("sourceSystem", "CRM")),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "resource_success"),
            Map.of("engine", "api-http")
        );
    }

    private IngestionTask task() {
        IngestionTask task = new IngestionTask();
        task.setId(10L);
        task.setName("api-task");
        task.setDestinationConfig(
            objectMapper.valueToTree(
                Map.of("jdbcUrl", "jdbc:postgresql://target/biadmin", "username", "biadmin", "password", "secret")
            )
        );
        return task;
    }

    private IngestionExecution execution() {
        IngestionExecution execution = new IngestionExecution();
        execution.setId(100L);
        execution.setBatchId("batch-1");
        execution.setEffectiveConfigChecksum("sealed-config-1");
        execution.setRuntimeControlSnapshot(objectMapper.createObjectNode().put("apiCommitReceiptVersion", 1));
        return execution;
    }

    private ApiHttpEngine.ApiHttpResult page(String resourceId, int pageNo, JsonNode record) {
        byte[] body = ("{\"data\":{\"items\":[" + record + "]}}").getBytes(StandardCharsets.UTF_8);
        return new ApiHttpEngine.ApiHttpResult(
            resourceId,
            URI.create("https://api.example.test/" + resourceId),
            200,
            Map.of(),
            body,
            1,
            pageNo,
            List.of(record),
            record.path("updatedAt").asText(null)
        );
    }
}
