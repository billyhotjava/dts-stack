package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ApiSnapshotStreamingIT {
    @Container private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");
    private static final String ROWS = "{\"data\":{\"rows\":[{\"id\":1},{\"id\":2},{\"id\":1},{\"id\":1}],\"total\":4},\"code\":100,\"ok\":";
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void stagesBeforeEnvelopeCompletionPreservesDuplicateHashesAndRollsBackLateFailure() throws Exception {
        var target = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(target);
        var metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenAnswer(call -> target.getConnection());
        var guard = mock(ModelTargetGuard.class);
        when(guard.checkUnboundTarget(any(), any(), any(), any()))
            .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, true, true));
        var properties = new ApiProperties();
        properties.getLanding().setBatchSize(2);
        var landing = new ApiRawLandingService(metadata, null, mapper, properties, guard, null);
        var task = new IngestionTask();
        task.setId(9L);
        task.setSourceDataSourceId(UUID.randomUUID());
        task.setDestinationConfig(mapper.valueToTree(Map.of("jdbcUrl", POSTGRES.getJdbcUrl())));
        var resource = Map.of("resourceId", "orders", "path", "/orders", "targetTable", "ods_stream", "recordPath", "data.rows",
            "responsePolicy", Map.of("successPath", "ok", "successValue", true, "codePath", "code", "successCode", "100", "totalPath", "data.total"),
            "landing", Map.of("writeMode", "replace_snapshot"));
        var plan = new ExecutionPlan("api-http", "api", "1.0", null,
            Map.of("syncMode", "full_refresh", "sourceConfig", Map.of("baseUrl", "https://erp.test", "resources", List.of(resource))),
            List.of(), null, Map.of());
        var page = new ApiHttpEngine.ApiHttpResult("orders", URI.create("https://erp.test/orders"), 200, Map.of(), null, 1, 1, List.of(), null);

        try (var session = landing.openSession(plan, task, execution(1), new ApiExecutionWorkers.Control(), Map.of())) {
            var counts = session.stageSnapshot(session.snapshotReader(), page, body("true}"), 1024);
            assertThat(counts.rows()).isEqualTo(4);
            assertThat(jdbc.queryForObject("SELECT to_regclass('ods_stream') IS NULL", Boolean.class)).isTrue();
            assertThat(session.publish(result -> {}).rowsWritten()).isEqualTo(4);
        }
        List<String> hashes = jdbc.queryForList("SELECT _dts_record_hash FROM ods_stream ORDER BY _dts_record_no", String.class);
        assertThat(hashes.get(2)).isEqualTo(hashes.getFirst() + "#2");
        assertThat(hashes.get(3)).isEqualTo(hashes.getFirst() + "#3");
        try (var session = landing.openSession(plan, task, execution(2), new ApiExecutionWorkers.Control(), Map.of())) {
            assertThatThrownBy(() -> session.stageSnapshot(session.snapshotReader(), page, body("false}"), 1024))
                .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BUSINESS_ERROR");
        }
        assertThat(jdbc.queryForList("SELECT DISTINCT _dts_batch_id FROM ods_stream", String.class)).containsExactly("batch-1");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dts_api_ingestion_batch_receipt", Integer.class)).isOne();
    }

    private ByteArrayInputStream body(String end) {
        return new ByteArrayInputStream((ROWS + end).getBytes(StandardCharsets.UTF_8));
    }

    private IngestionExecution execution(long id) {
        var execution = new IngestionExecution();
        execution.setId(id);
        execution.setBatchId("batch-" + id);
        execution.setEffectiveConfigChecksum("fixture");
        execution.setRuntimeControlSnapshot(mapper.createObjectNode().put("apiCommitReceiptVersion", 1));
        return execution;
    }
}
