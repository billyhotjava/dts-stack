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
