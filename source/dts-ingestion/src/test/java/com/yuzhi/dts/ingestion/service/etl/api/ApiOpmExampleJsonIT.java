package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorContext;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ApiOpmExampleJsonIT {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    private final ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private final UUID sourceId = UUID.randomUUID();

    @Test
    void managedOpmSnapshotPublishesCompleteBatchesAndPreservesPreviousDataOnFailure() throws Exception {
        ArrayNode initial = fixture();
        initial.add(initial.get(0).deepCopy());
        AtomicReference<JsonNode> response = new AtomicReference<>(envelope(true, initial.size(), initial));
        AtomicInteger logins = new AtomicInteger();
        AtomicInteger businessStatus = new AtomicInteger(200);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/nccloud/opm/accesstoken", exchange -> {
            boolean valid = "POST".equals(exchange.getRequestMethod())
                && "client_secret=fixture%2B%2F%3D".equals(exchange.getRequestURI().getRawQuery())
                && "application/x-www-form-urlencoded".equals(exchange.getRequestHeaders().getFirst("Content-Type"))
                && exchange.getRequestBody().readAllBytes().length == 0;
            if (valid) {
                logins.incrementAndGet();
            }
            respond(exchange, valid ? 200 : 400, mapper.readTree("""
                {"success":true,"code":1000000000,"data":{"access_token":"fixture-token","expires_in":3600}}
                """));
        });
        server.createContext("/nccloud/api/pim/bi/queryData", exchange -> {
            boolean valid = "POST".equals(exchange.getRequestMethod())
                && "fixture-token".equals(exchange.getRequestHeaders().getFirst("access_token"))
                && "fixture-signature".equals(exchange.getRequestHeaders().getFirst("signature"))
                && "{}".equals(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, valid ? businessStatus.get() : 400, response.get());
        });

        ApiProperties policy = new ApiProperties();
        // Local HTTP stub. Production private destinations are exercised by the egress policy tests.
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, policy, InetAddress::getAllByName, true);
        var metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenAnswer(call ->
            DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        var targets = mock(ModelTargetGuard.class);
        when(targets.checkUnboundTarget(any(), any(), anyString(), anyString()))
            .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, true, true));
        var landing = new ApiRawLandingService(metadata, null, mapper, policy, targets);
        var executor = new ApiIngestionExecutor(engine, landing, null, policy);
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        IngestionTask task = new IngestionTask();
        task.setId(100L);
        task.setName("opm-snapshot");
        task.setSourceDataSourceId(sourceId);
        task.setDestinationConfig(mapper.valueToTree(Map.of("jdbcUrl", POSTGRES.getJdbcUrl())));
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            ExecutionPlan plan = plan(task, baseUrl, Map.of(), false);
            assertThat(executor.execute(plan, task, execution(1)).rowsWritten()).isEqualTo(116);
            assertRecords(jdbc, initial);

            ArrayNode changed = initial.deepCopy();
            changed.remove(1);
            changed.set(1, fixtureRow(2).put("budget_name", "合成采购项目变更"));
            changed.add(fixtureRow(116));
            response.set(envelope(true, changed.size(), changed));
            assertThat(executor.execute(plan, task, execution(3)).rowsWritten()).isEqualTo(116);
            assertRecords(jdbc, changed);
            assertThat(logins.get()).isEqualTo(1);

            reject(executor, plan, task, 2, "已有更新的 API 快照");
            reject(executor, plan(task, baseUrl, Map.of("org", "new-scope"), false), task, 4, "取数范围已变更");
            response.set(envelope(true, initial.size() + 1, initial));
            reject(executor, plan, task, 5, "总条数不一致");
            response.set(envelope(false, 0, mapper.createArrayNode()));
            ExecutionPlan permitsEmpty = plan(task, baseUrl, Map.of(), true);
            assertThatThrownBy(() -> executor.execute(permitsEmpty, task, execution(6))).isInstanceOf(ApiHttpException.class);
            assertRecords(jdbc, changed);

            response.set(envelope(true, 0, mapper.createArrayNode()));
            reject(executor, plan, task, 7, "禁止用空快照");
            assertRecords(jdbc, changed);
            response.set(envelope(true, changed.size(), changed));
            jdbc.execute("ALTER TABLE ods_api_erp_snapshot ADD CONSTRAINT reject_insert CHECK (false) NOT VALID");
            assertThatThrownBy(() -> executor.execute(plan, task, execution(8))).isInstanceOf(IllegalStateException.class);
            assertRecords(jdbc, changed);
            jdbc.execute("ALTER TABLE ods_api_erp_snapshot DROP CONSTRAINT reject_insert");
            jdbc.execute("""
                CREATE FUNCTION skip_snapshot_delete() RETURNS trigger LANGUAGE plpgsql AS
                'BEGIN RETURN NULL; END;'
                """);
            jdbc.execute("""
                CREATE TRIGGER skip_snapshot_delete BEFORE DELETE ON ods_api_erp_snapshot
                FOR EACH ROW EXECUTE FUNCTION skip_snapshot_delete()
                """);
            response.set(envelope(true, 1, mapper.createArrayNode().add(fixtureRow(117))));
            reject(executor, plan, task, 9, "目标表行数或批次归属校验失败");
            assertRecords(jdbc, changed);
            jdbc.execute("DROP TRIGGER skip_snapshot_delete ON ods_api_erp_snapshot");

            businessStatus.set(206);
            reject(executor, plan, task, 10, "一页完整响应");
            businessStatus.set(200);
            response.set(envelope(true, 1, mapper.createArrayNode().addNull()));
            reject(executor, plan, task, 11, "每条记录必须是 JSON 对象");
            assertRecords(jdbc, changed);
            response.set(envelope(true, changed.size(), changed));

            when(targets.checkUnboundTarget(any(), any(), anyString(), anyString()))
                .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, false, false));
            reject(executor, plan, task, 12, "写入权限未获验证");
            assertRecords(jdbc, changed);
            when(targets.checkUnboundTarget(any(), any(), anyString(), anyString()))
                .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, true, true));

            response.set(envelope(true, 0, mapper.createArrayNode()));
            assertThat(executor.execute(permitsEmpty, task, execution(13)).rowsWritten()).isZero();
            assertRecords(jdbc, mapper.createArrayNode());
            var otherTask = new IngestionTask();
            otherTask.setId(101L);
            otherTask.setName("other-task");
            otherTask.setSourceDataSourceId(sourceId);
            otherTask.setDestinationConfig(task.getDestinationConfig());
            response.set(envelope(true, changed.size(), changed));
            reject(executor, plan(otherTask, baseUrl, Map.of(), false), otherTask, 14, "已归属其他任务");
        } finally {
            executor.shutdownWorkers();
            server.stop(0);
        }
    }

    private ExecutionPlan plan(IngestionTask task, String baseUrl, Map<String, String> query, boolean allowEmpty) {
        Map<String, Object> resource = Map.of(
            "resourceId", "erp", "path", "/nccloud/api/pim/bi/queryData", "method", "POST",
            "query", query, "bodyTemplate", "{}", "recordPath", "data.datas", "targetTable", "ods_api_erp_snapshot",
            "responsePolicy", Map.of("successPath", "success", "successValue", true,
                "codePath", "code", "successCode", "1000000000", "totalPath", "data.total"),
            "landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", allowEmpty)
        );
        Map<String, Object> config = Map.of(
            "sourceDataSourceId", sourceId.toString(), "baseUrl", baseUrl, "authProvider", "jwtLogin",
            "auth", Map.of("provider", "jwtLogin", "loginUrl", "/nccloud/opm/accesstoken?client_secret={{secrets.password}}",
                "tokenPath", "data.access_token", "expiresInPath", "data.expires_in",
                "tokenPlacement", "header", "tokenHeaderName", "access_token",
                "loginContentType", "application/x-www-form-urlencoded"),
            "secrets", Map.of("password", "fixture%2B%2F%3D"),
            "requestPolicy", Map.of("allowHttp", true),
            "defaultHeaders", Map.of("signature", "fixture-signature", "Content-Type", "application/json"),
            "resource", resource
        );
        return new ApiHttpSourceConnector().buildExecutionPlan(
            new SourceConnectorContext(task.getId(), task.getName(), sourceId, "httpreader", config, "full_refresh", Map.of(), List.of())
        );
    }

    private IngestionExecution execution(long id) {
        IngestionExecution execution = new IngestionExecution();
        execution.setId(id);
        execution.setBatchId("fixture-batch-" + id);
        execution.setEffectiveConfigChecksum("fixture-config");
        execution.setRuntimeControlSnapshot(mapper.createObjectNode().put("apiCommitReceiptVersion", 1));
        return execution;
    }

    private ArrayNode fixture() {
        ArrayNode records = mapper.createArrayNode();
        for (int i = 0; i < 115; i++) {
            records.add(fixtureRow(i));
        }
        return records;
    }

    private ObjectNode fixtureRow(int rowNumber) {
        ObjectNode row = mapper.createObjectNode();
        for (String field : List.of(
            "pk_group", "meas_name", "budget_code", "in_date", "out_date", "out_code", "in_code", "out_mny", "pk_org",
            "out_qty", "material_type", "po_qty", "material_spec", "pray_mny", "ct_mny", "pray_qty", "budget_mny", "po_price",
            "praybill_code", "supplier_name", "out_person", "material_name", "req_dept", "ct_code", "po_mny", "po_code",
            "out_dept", "out_project_name", "budget_name", "expense_type", "in_price", "warehouse_name", "in_mny", "req_person",
            "out_project_code", "in_qty", "out_price", "material_code", "pray_price"
        )) {
            row.putNull(field);
        }
        row.put("pk_org", "fixture-org");
        row.put("budget_code", "fixture-budget-" + rowNumber % 3);
        row.put("budget_name", "合成采购项目");
        row.put("praybill_code", "fixture-request-" + rowNumber / 2);
        row.put("material_code", "fixture-material-" + rowNumber);
        row.put("pray_mny", new BigDecimal("1234567890123456.123456").add(BigDecimal.valueOf(rowNumber, 2)));
        return row;
    }

    private JsonNode envelope(boolean success, long total, ArrayNode records) {
        var root = mapper.createObjectNode().put("success", success).put("code", success ? 1000000000 : 1);
        root.putObject("data").put("total", total).set("datas", records);
        return root;
    }

    private void respond(HttpExchange exchange, int status, JsonNode response) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(response);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var body = exchange.getResponseBody()) {
            body.write(bytes);
        }
    }

    private void assertRecords(JdbcTemplate jdbc, ArrayNode expected) {
        List<JsonNode> actual = jdbc.query("SELECT _dts_raw_record::text FROM ods_api_erp_snapshot", (row, index) -> {
            try {
                return mapper.readTree(row.getString(1));
            } catch (IOException error) {
                throw new IllegalStateException("测试目标不是合法 JSON", error);
            }
        });
        assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
    }

    private void reject(ApiIngestionExecutor executor, ExecutionPlan plan, IngestionTask task, long id, String reason) {
        assertThatThrownBy(() -> executor.execute(plan, task, execution(id)))
            .isInstanceOf(RuntimeException.class)
            .hasStackTraceContaining(reason);
    }
}
