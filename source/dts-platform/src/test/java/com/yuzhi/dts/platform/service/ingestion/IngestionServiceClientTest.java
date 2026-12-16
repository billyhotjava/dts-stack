package com.yuzhi.dts.platform.service.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.yuzhi.dts.platform.config.DtsIngestionProperties;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

@ExtendWith(OutputCaptureExtension.class)
class IngestionServiceClientTest {

    private IngestionServiceClient client;
    private MockRestServiceServer longServer;

    @BeforeEach
    void setUp() {
        DtsIngestionProperties properties = new DtsIngestionProperties();
        properties.setBaseUrl("http://ingestion.test");
        properties.setServiceName("dts-platform");

        client = new IngestionServiceClient(new RestTemplateBuilder(), properties);
        RestTemplate longRestTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "longRestTemplate");
        longServer = MockRestServiceServer.bindTo(longRestTemplate).ignoreExpectOrder(true).build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @CsvSource({
        "不合格, %E4%B8%8D%E5%90%88%E6%A0%BC",
        "不合格 + A&B%, %E4%B8%8D%E5%90%88%E6%A0%BC%20%2B%20A%26B%25"
    })
    void forwardsTaskListKeywordWithSingleEncoding(String keyword, String encodedKeyword) {
        DtsIngestionProperties properties = new DtsIngestionProperties();
        properties.setBaseUrl("http://ingestion.test/ingestion%20gateway/");
        IngestionServiceClient gatewayClient = new IngestionServiceClient(new RestTemplateBuilder(), properties);
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(gatewayClient, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("sourceKind", "file");
        params.put("query", keyword);
        params.put("sort", List.of("lastRunAt,desc", "id,asc"));
        params.put("page", 0);

        String expectedUri = "http://ingestion.test/ingestion%20gateway/api/ingestion/tasks/list?sourceKind=file&query=" +
            encodedKeyword + "&sort=lastRunAt%2Cdesc&sort=id%2Casc&page=0";
        server.expect(requestTo(expectedUri))
            .andExpect(method(GET))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON)
                .body("{\"content\":[],\"totalElements\":0}"));

        ApiResponse<Map<String, Object>> response = gatewayClient.listTasks(params);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getData()).containsEntry("totalElements", 0);
        server.verify();
    }

    @Test
    void readsLocalFactsAndHistoryStatusWithoutIssuingCommands() {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("http://ingestion.test/api/ingestion/tasks/61/facts?environment=qa"))
            .andExpect(method(GET))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON)
                .body("{\"taskId\":61,\"lastCommittedBatch\":{\"rowCount\":2},\"latestAttempt\":{\"status\":\"FAILED\"}}"));
        server.expect(requestTo("http://ingestion.test/api/ingestion/tasks/61/history-sync"))
            .andExpect(method(GET))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON)
                .body("{\"taskId\":61,\"status\":\"IDLE\"}"));

        var facts = client.getTaskFacts(61L, "qa");
        var history = client.getTaskHistorySync(61L);

        assertThat(facts.getStatus()).isEqualTo(200);
        assertThat(facts.getData()).containsKeys("lastCommittedBatch", "latestAttempt");
        assertThat(history.getData()).containsEntry("status", "IDLE");
        server.verify();
    }

    @Test
    void shouldTreatAcceptedAsyncExecutionPayloadAsSuccessResponse() {
        longServer
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks/7/execute/async"))
            .andExpect(method(POST))
            .andRespond(
                withStatus(HttpStatus.ACCEPTED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(
                        """
                        {
                          "taskId": 7,
                          "taskName": "dm8test",
                          "status": "submitted",
                          "async": true,
                          "pollIntervalMs": 15000,
                          "message": "任务已提交，正在后台触发执行"
                        }
                        """
                    )
            );

        ApiResponse<Map<String, Object>> response = client.executeTaskAsync(7L);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("任务已提交，正在后台触发执行");
        assertThat(response.getData()).containsEntry("taskId", 7);
        assertThat(response.getData()).containsEntry("status", "submitted");
        assertThat(response.getData()).containsEntry("async", true);
        longServer.verify();
    }

    @Test
    void shouldForwardExecutionIdempotencyKeyWithoutLeakingItIntoPayload() {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks/7/execute/async"))
            .andExpect(method(POST))
            .andExpect(header("Idempotency-Key", "browser-command-1"))
            .andRespond(
                withStatus(HttpStatus.ACCEPTED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"taskId\":7,\"executionId\":91,\"status\":\"submitted\",\"idempotent\":true}")
            );

        ApiResponse<Map<String, Object>> response = client.executeTaskAsync(7L, "browser-command-1");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getData()).containsEntry("executionId", 91);
        server.verify();
    }

    @Test
    void shouldForwardCurrentUserContextToIngestion() {
        SecurityContextHolder.getContext()
            .setAuthentication(
                new UsernamePasswordAuthenticationToken(
                    "xiezm",
                    null,
                    java.util.List.of(
                        new SimpleGrantedAuthority("ROLE_INST_DATA_OWNER"),
                        new SimpleGrantedAuthority("ROLE_EMPLOYEE")
                    )
                )
            );
        longServer
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks"))
            .andExpect(method(POST))
            .andExpect(header("X-DTS-Service", "dts-platform"))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andExpect(header("X-DTS-User", "xiezm"))
            .andExpect(header("X-DTS-Roles", "ROLE_INST_DATA_OWNER,ROLE_EMPLOYEE"))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"status\":200,\"message\":\"ok\",\"data\":{\"task\":{\"id\":11}}}")
            );

        ApiResponse<Map<String, Object>> response = client.createIngestionTask(Map.of("name", "demo"));

        assertThat(response.getStatus()).isEqualTo(200);
        longServer.verify();
    }

    @Test
    void shouldSendConfiguredServiceTokenOnEveryIngestionRequest() {
        DtsIngestionProperties properties = new DtsIngestionProperties();
        properties.setBaseUrl("http://ingestion.test");
        properties.setServiceName("dts-platform");
        properties.setServiceToken("platform-to-ingestion-secret");
        IngestionServiceClient tokenClient = new IngestionServiceClient(new RestTemplateBuilder(), properties);
        RestTemplate tokenRestTemplate = (RestTemplate) ReflectionTestUtils.getField(tokenClient, "restTemplate");
        MockRestServiceServer tokenServer = MockRestServiceServer.bindTo(tokenRestTemplate).build();
        tokenServer
            .expect(requestTo("http://ingestion.test/api/ingestion/templates"))
            .andExpect(method(GET))
            .andExpect(header("X-DTS-Service-Token", "platform-to-ingestion-secret"))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("[]"));

        tokenClient.listTemplates();

        tokenServer.verify();
    }

    @Test
    void shouldProxyApiConnectionTestToIngestionApiEndpoint() {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/api/test-connection"))
            .andExpect(method(POST))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"connected\":true,\"httpStatus\":200,\"authOk\":true,\"sampleCount\":1}")
            );

        ApiResponse<Object> response = client.testApiConnection(Map.of("dataSourceId", "11111111-2222-3333-4444-555555555555"));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getData()).isInstanceOf(Map.class);
        server.verify();
    }

    @Test
    void shouldUseLongRestTemplateForApiConnectionDiagnosisAndForwardDataSourceIdForEvents() {
        UUID sourceId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        longServer
            .expect(requestTo("http://ingestion.test/api/ingestion/api/diagnose-connection"))
            .andExpect(method(POST))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"runId\":\"run-1\",\"verdict\":{\"code\":\"PASS_ALL_CHECKS\"}}")
            );

        ApiResponse<Object> diagResponse = client.diagnoseApiConnection(Map.of("dataSourceId", sourceId.toString(), "freshLogin", true));
        assertThat(diagResponse.getStatus()).isEqualTo(200);
        longServer.verify();

        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/api/diagnostic-events?limit=50&dataSourceId=" + sourceId))
            .andExpect(method(GET))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"capacity\":500,\"dataSourceId\":\"" + sourceId + "\",\"events\":[]}")
            );

        ApiResponse<Object> eventsResponse = client.getApiDiagnosticEvents(50, sourceId);
        assertThat(eventsResponse.getStatus()).isEqualTo(200);
        server.verify();
    }

    @Test
    void shouldUseLongRestTemplateForTaskDiagnosis() {
        longServer
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks/42/diagnose"))
            .andExpect(method(POST))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"runId\":\"run-task-42\",\"verdict\":{\"code\":\"PASS_ALL_CHECKS\"}}")
            );

        ApiResponse<Object> response = client.diagnoseTask(42L, Map.of("freshLogin", true));
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getData()).isInstanceOf(Map.class);
        longServer.verify();
    }

    @Test
    void shouldPreserveSafeTableDiscoveryFailureEnvelope() {
        longServer
            .expect(requestTo("http://ingestion.test/api/ingestion/metadata/tables"))
            .andExpect(method(POST))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(
                        "{" +
                        "\"status\":502," +
                        "\"message\":\"数据库认证失败，请检查用户名、密码及来源 IP 授权\"," +
                        "\"code\":\"JDBC_METADATA_AUTH_FAILED\"," +
                        "\"data\":null" +
                        "}"
                    )
            );

        ApiResponse<Object> response = client.discoverTables(Map.of("source", Map.of("dataSourceId", UUID.randomUUID())));

        assertThat(response.getStatus()).isEqualTo(502);
        assertThat(response.getMessage()).isEqualTo("数据库认证失败，请检查用户名、密码及来源 IP 授权");
        assertThat(response.getCode()).isEqualTo("JDBC_METADATA_AUTH_FAILED");
        assertThat(response.getData()).isNull();
        longServer.verify();
    }

    @Test
    void shouldProxyAccessDefaultsAndTaskRevisionEndpointsWithoutChangingTheirContract() {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/access/default-policy"))
            .andExpect(method(GET))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"policyKey\":\"INGESTION_DEFAULT\",\"version\":3,\"status\":\"ACTIVE\",\"defaults\":{}}")
            );
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks/7/revisions"))
            .andExpect(method(GET))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("[{\"revisionNumber\":2,\"revisionState\":\"ACTIVE\",\"sourceKind\":\"DATABASE\"}]")
            );
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks/7/effective-config"))
            .andExpect(method(GET))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"taskId\":7,\"revisionNumber\":3,\"revisionState\":\"ACTIVE\",\"sourceKind\":\"DATABASE\",\"effectiveConfig\":{}}")
            );

        ApiResponse<Object> defaults = client.getAccessDefaultPolicy();
        ApiResponse<Object> revisions = client.getTaskRevisions(7L);
        ApiResponse<Object> effective = client.getTaskEffectiveConfig(7L);
        assertThat(defaults.getStatus()).isEqualTo(200);
        assertThat(defaults.getData()).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("policyKey", "INGESTION_DEFAULT")
            .containsEntry("version", 3);
        assertThat(revisions.getStatus()).isEqualTo(200);
        assertThat(revisions.getData()).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
            .hasSize(1);
        assertThat(effective.getStatus()).isEqualTo(200);
        assertThat(effective.getData()).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("revisionNumber", 3)
            .containsEntry("sourceKind", "DATABASE");
        server.verify();
    }

    @Test
    void shouldPreserveEffectiveConfigConflictStatusFromIngestion() {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks/7/effective-config"))
            .andExpect(method(GET))
            .andRespond(
                withStatus(HttpStatus.CONFLICT)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"status\":409,\"message\":\"任务尚未生成可用的配置版本\"}")
            );

        ApiResponse<Object> response = client.getTaskEffectiveConfig(7L);

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getData()).isNull();
        server.verify();
    }

    @Test
    void shouldForwardOnlyTheTaskDesignConcurrencyHeader() {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks/7/design"))
            .andExpect(method(org.springframework.http.HttpMethod.PUT))
            .andExpect(header("If-Match", "\"checksum-r4\""))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"taskId\":7,\"planChecksum\":\"checksum-r5\"}")
            );

        ApiResponse<Map<String, Object>> response = client.updateTaskDesign(
            7L,
            Map.of("taskName", "demo"),
            "\"checksum-r4\""
        );

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getData()).containsEntry("planChecksum", "checksum-r5");
        server.verify();
    }

    @ParameterizedTest
    @MethodSource("managedTaskCreateErrors")
    void shouldProjectOnlyExactSafeManagedTaskCreateErrors(
        HttpStatus status,
        String downstreamBody,
        String expectedMessage,
        String expectedCode,
        CapturedOutput output
    ) {
        longServer
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks"))
            .andExpect(method(POST))
            .andRespond(
                withStatus(status)
                    .header("X-Request-Id", "req-managed-task-rejection")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(downstreamBody)
            );

        ApiResponse<Map<String, Object>> response = client.createIngestionTask(Map.of("name", "file-access", "draft", true));

        assertThat(response.getStatus()).isEqualTo(status.value());
        assertThat(response.getMessage()).isEqualTo(expectedMessage);
        assertThat(response.getCode()).isEqualTo(expectedCode);
        assertThat(response.getData()).isNull();
        assertThat(output.getAll())
            .doesNotContain("opaque-secret", "SELECT raw_sql", "private_table", "raw-token");
        longServer.verify();
    }

    private static Stream<Arguments> managedTaskCreateErrors() {
        String rawMessage = "接入配置不能包含明文凭据，请使用托管连接或密钥引用";
        String sharedActiveMessage = "目标表 public.ods_orders 正由任务“订单接入”（#12，执行 #99）写入，请稍后重试或选择排队";
        String derivedMessage = "目标表 public.dwd_orders 由模型构建产生，不能作为接入落地目标";
        String generic = "ingestion service error";
        String rawBody = """
            {"status":400,"code":"INGESTION_RAW_CREDENTIALS_FORBIDDEN","message":"接入配置不能包含明文凭据，请使用托管连接或密钥引用","data":null}
            """;
        String staleSealMessage = "CLASSIFICATION_SEAL_STALE: 数据密级封存已变化，请刷新页面后重试";
        String staleSealBody = """
            {"status":409,"code":"CLASSIFICATION_SEAL_STALE","message":"CLASSIFICATION_SEAL_STALE: 数据密级封存已变化，请刷新页面后重试","data":null}
            """;
        String sharedActiveBody = """
            {"status":409,"code":"INGESTION_SHARED_TARGET_ACTIVE","message":"目标表 public.ods_orders 正由任务“订单接入”（#12，执行 #99）写入，请稍后重试或选择排队","data":null}
            """;
        String derivedBody = """
            {"status":400,"code":"INGESTION_TARGET_FORBIDDEN_DERIVED","message":"目标表 public.dwd_orders 由模型构建产生，不能作为接入落地目标","data":null}
            """;
        String legacyInUseBody = """
            {"status":409,"code":"INGESTION_FILE_TARGET_IN_USE","message":"目标表已被其他接入任务使用，一张落地表只能由一个任务写入。请更换新表名；如果这张表是模型贴源表，可把写入目标改为“追加写入已有模型表”。","data":null}
            """;
        String legacyExistsBody = """
            {"status":409,"code":"INGESTION_FILE_TARGET_EXISTS","message":"目标表已存在，新建模式不会覆盖已有表。请选择已有模型表或更换新表名。","data":null}
            """;
        String secretBearingConflict = """
            {"status":409,"code":"INGESTION_SHARED_TARGET_ACTIVE","message":"目标表 public.ods_orders 冲突 password=opaque-secret jdbc:postgresql://db:5432/app","data":null}
            """;
        return Stream.of(
            Arguments.of(HttpStatus.BAD_REQUEST, rawBody, rawMessage, "INGESTION_RAW_CREDENTIALS_FORBIDDEN"),
            Arguments.of(HttpStatus.CONFLICT, staleSealBody, staleSealMessage, "CLASSIFICATION_SEAL_STALE"),
            Arguments.of(
                HttpStatus.CONFLICT,
                staleSealBody.replace(staleSealMessage, staleSealMessage + " password=opaque-secret"),
                generic,
                null
            ),
            Arguments.of(HttpStatus.CONFLICT, sharedActiveBody, sharedActiveMessage, "INGESTION_SHARED_TARGET_ACTIVE"),
            Arguments.of(HttpStatus.BAD_REQUEST, derivedBody, derivedMessage, "INGESTION_TARGET_FORBIDDEN_DERIVED"),
            Arguments.of(
                HttpStatus.CONFLICT,
                secretBearingConflict,
                "目标表 public.ods_orders 冲突 password=*** jdbc:***",
                "INGESTION_SHARED_TARGET_ACTIVE"
            ),
            Arguments.of(HttpStatus.CONFLICT, legacyInUseBody, generic, null),
            Arguments.of(HttpStatus.CONFLICT, legacyExistsBody, generic, null),
            Arguments.of(HttpStatus.BAD_REQUEST, rawBody.replace("INGESTION_RAW_CREDENTIALS_FORBIDDEN", "REMOTE_REJECTED"), generic, null),
            Arguments.of(HttpStatus.CONFLICT, rawBody, generic, null),
            Arguments.of(HttpStatus.BAD_REQUEST, rawBody.replace("\"status\":400", "\"status\":409"), generic, null),
            Arguments.of(HttpStatus.BAD_REQUEST, rawBody.replace(rawMessage, rawMessage + " password=opaque-secret"), generic, null),
            Arguments.of(HttpStatus.BAD_REQUEST, rawBody.replace("\"data\":null", "\"data\":{\"password\":\"opaque-secret\"}"), generic, null),
            Arguments.of(HttpStatus.CONFLICT, sharedActiveBody.replace("\"data\":null", "\"data\":null,\"detail\":\"SELECT raw_sql\""), generic, null),
            Arguments.of(HttpStatus.BAD_REQUEST, rawBody.replace("\"code\":\"INGESTION_RAW_CREDENTIALS_FORBIDDEN\",", ""), generic, null),
            Arguments.of(HttpStatus.CONFLICT, "{\"status\":409,\"code\":\"HTTP_409\",\"message\":\"请求状态冲突\",\"data\":null}", generic, null),
            Arguments.of(HttpStatus.BAD_REQUEST, "{not-json password=opaque-secret", generic, null),
            Arguments.of(HttpStatus.CONFLICT, sharedActiveBody + "{\"password\":\"opaque-secret\"}", generic, null),
            Arguments.of(HttpStatus.BAD_REQUEST, "[]", generic, null),
            Arguments.of(HttpStatus.BAD_REQUEST, "null", generic, null)
        );
    }

    @ParameterizedTest
    @CsvSource({
        "'日志未解析出有效记录，无法落地 ODS。2 行未匹配模板 NGINX（示例行号: 1, 2）', true",
        "'日志未解析出有效记录，无法落地 ODS。2 行未匹配模板 NGINX（示例行号: 1, 2） 附加内部信息', false",
        "'日志未解析出有效记录，无法落地 ODS。2 行未匹配模板 UNKNOWN（示例行号: 1, 2）', false"
    })
    void exposesOnlyTheKnownLogLandingDiagnostic(String message, boolean expectedToPreserve) {
        longServer.expect(requestTo("http://ingestion.test/api/ingestion/files/land"))
            .andExpect(method(POST))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body("""
                {"status":400,"code":"INGESTION_FILE_INVALID","message":"%s","data":null}
                """.formatted(message)));

        var response = client.landUploadedFile(Map.of("fileId", "fixture", "loadMode", "REPLACE", "logTemplate", "NGINX"));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getCode()).isEqualTo(expectedToPreserve ? "INGESTION_FILE_INVALID" : null);
        assertThat(response.getMessage()).isEqualTo(expectedToPreserve ? message : "ingestion service error");
        assertThat(response.getData()).isNull();
        longServer.verify();
    }

    @Test
    void shouldForwardTargetInspectAlignTemplateAndDeptHeaders() {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        var req = new org.springframework.mock.web.MockHttpServletRequest();
        req.addHeader("X-Active-Dept", "DEPT_FIN");
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(req)
        );
        try {
            server
                .expect(requestTo("http://ingestion.test/api/ingestion/targets/inspect"))
                .andExpect(method(POST))
                .andExpect(header("X-DTS-Dept", "DEPT_FIN"))
                .andExpect(header("X-Active-Dept", "DEPT_FIN"))
                .andRespond(
                    withStatus(HttpStatus.OK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":200,\"message\":\"ok\",\"data\":{\"inspectionSkipped\":false,\"items\":[]}}")
                );
            longServer
                .expect(requestTo("http://ingestion.test/api/ingestion/tasks/9/align-template"))
                .andExpect(method(POST))
                .andExpect(header("X-DTS-Dept", "DEPT_FIN"))
                .andRespond(
                    withStatus(HttpStatus.OK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":200,\"message\":\"ok\",\"data\":{\"aligned\":true}}")
                );

            ApiResponse<Object> inspected = client.inspectTargets(Map.of("targets", java.util.List.of("ods_finance_budget")));
            ApiResponse<Map<String, Object>> aligned = client.alignTaskTemplate(9L, Map.of("templateCode", "finance:ods_finance_budget"));

            assertThat(inspected.getStatus()).isEqualTo(200);
            assertThat(aligned.getStatus()).isEqualTo(200);
            assertThat(aligned.getData()).containsEntry("aligned", true);
            server.verify();
            longServer.verify();
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void downstreamErrorLogUsesStableMetadataAndNeverIncludesResponseSecrets(CapturedOutput output) {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/api/test-connection"))
            .andExpect(method(POST))
            .andRespond(
                withStatus(HttpStatus.BAD_REQUEST)
                    .header("X-Request-Id", "req-rollback-42")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(
                        "{\"code\":\"REMOTE_REJECTED\",\"status\":400," +
                        "\"message\":\"password=downstream-secret\",\"token\":\"raw-token\"}"
                    )
            );

        ApiResponse<Object> response = client.testApiConnection(Map.of("dataSourceId", UUID.randomUUID().toString()));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getMessage()).isEqualTo("ingestion service error");
        assertThat(response.getData()).isNull();
        assertThat(output.getAll())
            .contains("code=INGESTION_HTTP_ERROR", "status=400", "requestId=req-rollback-42")
            .doesNotContain("downstream-secret", "raw-token", "REMOTE_REJECTED", "password");
        server.verify();
    }

    @Test
    @SuppressWarnings("unchecked")
    void taskAccessMetadataProjectionNeverMaterializesSensitiveConfiguration() {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server
            .expect(requestTo("http://ingestion.test/api/ingestion/tasks/7"))
            .andExpect(method(GET))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(
                        """
                        {
                          "id":7,
                          "sourceKind":"FILE",
                          "sourceType":"excelreader",
                          "sourceDataSourceId":"11111111-2222-3333-4444-555555555555",
                          "targetDataSourceId":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                          "sourceConfig":{
                            "_fileId":"file-7",
                            "_fileType":"res",
                            "_fileLanding":{"targetDataSourceId":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                              "targetTable":"public.series","token":"secret"},
                            "password":"source-password",
                            "classificationSeal":{"effectiveLevel":"INTERNAL","fileFloor":"INTERNAL","checksum":"checksum"}
                          },
                          "destinationConfig":{
                            "targetDataSourceId":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                            "password":"target-password",
                            "secureProps":{"token":"token"}
                          }
                        }
                        """
                    )
            );

        ApiResponse<Map<String, Object>> response = client.getTaskAccessMetadata(7L);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getData())
            .containsEntry("sourceKind", "FILE")
            .containsEntry("sourceDataSourceId", "11111111-2222-3333-4444-555555555555")
            .containsEntry("targetDataSourceId", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        Map<String, Object> sourceConfig = (Map<String, Object>) response.getData().get("sourceConfig");
        assertThat(sourceConfig)
            .containsEntry("_fileId", "file-7")
            .containsEntry("_fileType", "res")
            .containsEntry("_fileLanding", Map.of("targetDataSourceId", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                "targetTable", "public.series"))
            .doesNotContainKey("password");
        assertThat((Map<String, Object>) sourceConfig.get("classificationSeal"))
            .containsEntry("effectiveLevel", "INTERNAL")
            .containsEntry("fileFloor", "INTERNAL")
            .doesNotContainKey("checksum");
        assertThat((Map<String, Object>) response.getData().get("destinationConfig"))
            .containsEntry("targetDataSourceId", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
            .doesNotContainKeys("password", "secureProps");
        server.verify();
    }

    @Test
    void createIsNotRetriedAfterAmbiguousReadTimeout() {
        assertSingleWriteCall(
            "/api/ingestion/tasks",
            true,
            true,
            candidate -> candidate.createIngestionTask(Map.of("name", "already-created"))
        );
    }

    @Test
    void admitIsNotRetriedAfterDownstreamServerError() {
        assertSingleWriteCall(
            "/api/ingestion/tasks/7/admit",
            false,
            false,
            candidate -> candidate.admitTask(7L, Map.of("classification", "INTERNAL"))
        );
    }

    @Test
    void executeIsNotRetriedAfterAmbiguousReadTimeout() {
        assertSingleWriteCall(
            "/api/ingestion/tasks/7/execute",
            true,
            true,
            candidate -> candidate.executeTask(7L)
        );
    }

    @Test
    void rollbackExecuteIsNotRetriedAfterDownstreamServerError() {
        assertSingleWriteCall(
            "/api/ingestion/rollback/execute",
            true,
            false,
            candidate -> candidate.rollbackExecute(Map.of("taskId", 7L))
        );
    }

    @Test
    void getStillRetriesTransientServerFailuresAccordingToConfiguration() {
        ClientHarness harness = newClientHarness(false);
        harness.server()
            .expect(org.springframework.test.web.client.ExpectedCount.once(), requestTo("http://ingestion.test/api/ingestion/tasks/7"))
            .andExpect(method(GET))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        harness.server()
            .expect(org.springframework.test.web.client.ExpectedCount.once(), requestTo("http://ingestion.test/api/ingestion/tasks/7"))
            .andExpect(method(GET))
            .andRespond(
                withStatus(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"status\":200,\"message\":\"ok\",\"data\":{\"id\":7}}")
            );

        ApiResponse<Map<String, Object>> response = harness.client().getTask(7L);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getData()).containsEntry("id", 7);
        harness.server().verify();
    }

    private void assertSingleWriteCall(
        String path,
        boolean useLongClient,
        boolean simulateReadTimeout,
        java.util.function.Function<IngestionServiceClient, ApiResponse<?>> invocation
    ) {
        ClientHarness harness = newClientHarness(useLongClient);
        var expectation = harness.server()
            .expect(
                org.springframework.test.web.client.ExpectedCount.once(),
                requestTo("http://ingestion.test" + path)
            )
            .andExpect(method(POST));
        if (simulateReadTimeout) {
            expectation.andRespond(request -> {
                throw new org.springframework.web.client.ResourceAccessException("Read timed out after downstream commit");
            });
        } else {
            expectation.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        }

        ApiResponse<?> response = invocation.apply(harness.client());

        assertThat(response.getStatus()).isEqualTo(500);
        harness.server().verify();
    }

    private ClientHarness newClientHarness(boolean useLongClient) {
        DtsIngestionProperties properties = new DtsIngestionProperties();
        properties.setBaseUrl("http://ingestion.test");
        properties.setServiceName("dts-platform");
        properties.getRetry().setWaitDurationMs(1);
        IngestionServiceClient candidate = new IngestionServiceClient(new RestTemplateBuilder(), properties);
        String field = useLongClient ? "longRestTemplate" : "restTemplate";
        RestTemplate template = (RestTemplate) ReflectionTestUtils.getField(candidate, field);
        MockRestServiceServer server = MockRestServiceServer.bindTo(template).build();
        return new ClientHarness(candidate, server);
    }

    private record ClientHarness(IngestionServiceClient client, MockRestServiceServer server) {}

    @ParameterizedTest
    @CsvSource({
        "UNKNOWN_VARIABLE, UNKNOWN_VARIABLE: HydroFxi, true",
        "UNKNOWN_VARIABLE, UNKNOWN_VARIABLE: /private/secret, false",
        "TOO_MANY_ITEMS, TOO_MANY_ITEMS, true",
        "RANGE_INVALID, RANGE_INVALID, true",
        "RANGE_INVALID, RANGE_INVALID: debug, false"
    })
    void restrictsSeriesDiagnostics(String code, String message, boolean visible) {
        longServer.expect(requestTo("http://ingestion.test/api/ingestion/wind/res/series/query"))
            .andExpect(method(POST))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body("""
                {"status":400,"code":"%s","message":"%s","data":null}
                """.formatted(code, message)));
        var response = client.resSeries(Map.of("mode", "STATS"), false);
        assertThat(response.getCode()).isEqualTo(visible ? code : null);
        assertThat(response.getMessage()).isEqualTo(visible ? message : "ingestion service error");
        longServer.verify();
    }
}
