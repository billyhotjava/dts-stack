package com.yuzhi.dts.ingestion.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
import com.yuzhi.dts.ingestion.service.etl.api.ApiHttpEngine;
import com.yuzhi.dts.ingestion.service.etl.api.ApiHttpException;
import com.yuzhi.dts.ingestion.service.etl.api.ApiAuthProviderRegistry;
import com.yuzhi.dts.ingestion.service.etl.api.ApiDiagnosticEventBuffer;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ResponseStatusException;

class ApiConnectorContractResourceTest {

    private IngestionSourceResolver sourceResolver;
    private ApiHttpEngine apiHttpEngine;
    private ApiConnectorContractResource resource;
    private HttpServer server;
    private ExecutorService serverExecutor;

    @BeforeEach
    void setUp() {
        sourceResolver = mock(IngestionSourceResolver.class);
        apiHttpEngine = mock(ApiHttpEngine.class);
        resource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, apiHttpEngine, new ApiDiagnosticEventBuffer());
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            serverExecutor = null;
        }
    }

    @Test
    void getContract_exposesApiSourceContractAndAuthProviders() {
        Map<String, Object> contract = resource.getContract().getBody();

        assertThat(contract)
            .containsEntry("contractVersion", "1.2.0")
            .containsEntry("connectorType", "api")
            .containsEntry("defaultReaderType", "httpreader");
        @SuppressWarnings("unchecked")
        List<String> syncModes = (List<String>) contract.get("syncModes");
        assertThat(syncModes).contains("full_refresh", "incremental");
        @SuppressWarnings("unchecked")
        List<String> sourceTypes = (List<String>) contract.get("sourceTypes");
        assertThat(sourceTypes).contains("api_http", "https", "httpreader");
        @SuppressWarnings("unchecked")
        Map<String, Object> odsLanding = (Map<String, Object>) contract.get("odsLanding");
        assertThat(odsLanding)
            .containsEntry("mode", "raw_record")
            .containsEntry("rawRecordColumn", "_dts_raw_record")
            .containsEntry("normalizationLayer", "stg");
        @SuppressWarnings("unchecked")
        List<String> technicalColumns = (List<String>) odsLanding.get("technicalColumns");
        assertThat(technicalColumns).contains("_dts_batch_id", "_dts_execution_id", "_dts_cursor_value");
        assertThat((List<?>) contract.get("authProviders")).hasSizeGreaterThanOrEqualTo(5);
        @SuppressWarnings("unchecked")
        List<Object> authProviders = (List<Object>) contract.get("authProviders");
        assertThat(authProviders)
            .anySatisfy(provider -> assertThat(provider).hasFieldOrPropertyWithValue("id", "jwtLogin").hasFieldOrPropertyWithValue("enabled", true))
            .anySatisfy(provider -> assertThat(provider).hasFieldOrPropertyWithValue("id", "customSignature").hasFieldOrPropertyWithValue("enabled", false))
            .anySatisfy(provider -> assertThat(provider).hasFieldOrPropertyWithValue("id", "mtls").hasFieldOrPropertyWithValue("enabled", false));
    }

    @Test
    void testConnection_shouldReturnConnectedSampleSummary() {
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn((IngestionSourceResolver.ApiConnectionInfo) apiInfo(dataSourceId));
        when(apiHttpEngine.execute(any(ExecutionPlan.class))).thenReturn(
            List.of(
                new ApiHttpEngine.ApiHttpResult(
                    "orders",
                    URI.create("https://crm.example.test/v1/orders"),
                    200,
                    Map.of(),
                    "{}".getBytes(StandardCharsets.UTF_8),
                    1,
                    1,
                    List.of(JsonNodeFactory.instance.objectNode().put("id", 1)),
                    null
                )
            )
        );

        Map<String, Object> body = resource
            .testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.<String, Object>of("resourceId", "orders", "path", "/v1/orders", "recordPath", "$.data.items"),
                    Map.of()
                )
            )
            .getBody();

        assertThat(body)
            .containsEntry("connected", true)
            .containsEntry("httpStatus", 200)
            .containsEntry("authOk", true)
            .containsEntry("sampleCount", 1)
            .containsEntry("recordPathResolved", true);
        assertThat((List<?>) body.get("sampleRecords")).hasSize(1);
        ArgumentCaptor<ExecutionPlan> planCaptor = ArgumentCaptor.forClass(ExecutionPlan.class);
        verify(apiHttpEngine).execute(planCaptor.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> sourceConfig = (Map<String, Object>) planCaptor.getValue().payload().get("sourceConfig");
        assertThat(sourceConfig)
            .containsEntry("baseUrl", "https://crm.example.test")
            .containsKey("secrets");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> resources = (List<Map<String, Object>>) sourceConfig.get("resources");
        assertThat(resources.get(0)).containsEntry("path", "/v1/orders");
        @SuppressWarnings("unchecked")
        Map<String, Object> pagination = (Map<String, Object>) resources.get(0).get("pagination");
        assertThat(pagination).containsEntry("maxPages", 1);
    }

    @Test
    void testConnection_shouldReturnAuthFailureInsteadOfThrowing() {
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn((IngestionSourceResolver.ApiConnectionInfo) apiInfo(dataSourceId));
        when(apiHttpEngine.execute(any(ExecutionPlan.class))).thenThrow(
            new ApiHttpException("API_RUNTIME_AUTH", "API 鉴权失败: HTTP 401", 401, 1)
        );

        Map<String, Object> body = resource
            .testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.<String, Object>of("resourceId", "orders", "path", "/v1/orders"),
                    Map.of()
                )
            )
            .getBody();

        assertThat(body)
            .containsEntry("connected", false)
            .containsEntry("httpStatus", 401)
            .containsEntry("authOk", false)
            .containsEntry("failureCategory", "PERMISSION_ERROR");
        assertThat(body.get("advice")).isInstanceOf(String.class);
    }

    @Test
    void testConnection_shouldRejectRawSourceConfigAndSecretsBeforeSave() {
        assertThatThrownBy(() -> resource.testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    null,
                    Map.<String, Object>of("resourceId", "orders", "path", "/v1/orders", "recordPath", "$.data.items"),
                    Map.of(),
                    Map.<String, Object>of(
                        "baseUrl",
                        "https://crm.example.test",
                        "auth",
                        Map.of("provider", "bearerToken", "tokenRef", "accessToken"),
                        "defaultHeaders",
                        Map.of("X-Tenant", "demo")
                    ),
                    Map.<String, Object>of("accessToken", "token-123")
                )
            ))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("MANAGED_API_DATASOURCE_REQUIRED");
        verify(sourceResolver, org.mockito.Mockito.never()).resolveApiInfo(any(UUID.class));
        verify(apiHttpEngine, org.mockito.Mockito.never()).execute(any());
    }

    @Test
    void testConnection_shouldRejectPolicyAndNetworkOverrides() {
        UUID dataSourceId = UUID.randomUUID();

        assertThatThrownBy(() -> resource.testConnection(
            new ApiConnectorContractResource.ApiConnectionTestRequest(
                dataSourceId,
                Map.of("path", "/v1/orders"),
                Map.of(),
                Map.of("baseUrl", "http://169.254.169.254", "headers", Map.of("Host", "localhost")),
                Map.of("token", "attacker-controlled")
            )
        )).isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_TEST_OVERRIDE_FORBIDDEN");

        assertThatThrownBy(() -> resource.testConnection(
            new ApiConnectorContractResource.ApiConnectionTestRequest(
                dataSourceId,
                Map.of("path", "/v1/orders"),
                Map.of("allowHttp", true, "allowedHosts", List.of("169.254.169.254"))
            )
        )).isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_TEST_OVERRIDE_FORBIDDEN");

        assertThatThrownBy(() -> resource.testConnection(
            new ApiConnectorContractResource.ApiConnectionTestRequest(
                dataSourceId,
                Map.of("path", "//169.254.169.254/latest/meta-data"),
                Map.of()
            )
        )).isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_TEST_RESOURCE_PATH_INVALID");

        assertThatThrownBy(() -> resource.testConnection(
            new ApiConnectorContractResource.ApiConnectionTestRequest(
                dataSourceId,
                Map.of("path", "/v1/orders", "headers", Map.of("Host", "localhost")),
                Map.of()
            )
        )).isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_TEST_RESOURCE_FIELD_FORBIDDEN");

        verify(sourceResolver, org.mockito.Mockito.never()).resolveApiInfo(any(UUID.class));
        verify(apiHttpEngine, org.mockito.Mockito.never()).execute(any());
    }

    @Test
    void testConnection_shouldReturnNetworkFailureInsteadOfThrowing() {
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn((IngestionSourceResolver.ApiConnectionInfo) apiInfo(dataSourceId));
        when(apiHttpEngine.execute(any(ExecutionPlan.class))).thenThrow(
            new ApiHttpException("API_RUNTIME_NETWORK", "API_RUNTIME_NETWORK: connect timed out", null, 1)
        );

        Map<String, Object> body = resource
            .testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.<String, Object>of("resourceId", "orders", "path", "/v1/orders"),
                    Map.of()
                )
            )
            .getBody();

        assertThat(body)
            .containsEntry("connected", false)
            .containsEntry("authOk", true)
            .containsEntry("sampleCount", 0)
            .containsEntry("recordPathResolved", false)
            .containsEntry("failureCategory", "CONNECTION_ERROR")
            .containsEntry("errorCode", "API_RUNTIME_NETWORK");
        assertThat(body.get("advice")).asString().contains("网络连通性");
    }

    @Test
    void testConnection_shouldNormalizeSavedNestedRuntimeConfigBeforeExecution() {
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn(
            new IngestionSourceResolver.ApiConnectionInfo(
                dataSourceId,
                "CRM API",
                "https://crm.example.test",
                "none",
                Map.of("provider", "none"),
                Map.of(),
                Map.of(
                    "connectorType",
                    "api",
                    "api",
                    Map.of(
                        "requestPolicy",
                        Map.of("allowHttp", true, "readTimeoutMillis", 9000),
                        "rateLimit",
                        Map.of("requestsPerSecond", 3),
                        "tls",
                        Map.of("verifyTls", false)
                    ),
                    "readerConfig",
                    Map.of(
                        "resources",
                        List.of(Map.of("resourceId", "orders", "path", "/v1/orders", "recordPath", "$.data.items"))
                    )
                ),
                Map.of()
            )
        );
        when(apiHttpEngine.execute(any(ExecutionPlan.class))).thenReturn(List.of());

        resource.testConnection(
            new ApiConnectorContractResource.ApiConnectionTestRequest(dataSourceId, Map.of(), Map.of())
        );

        ArgumentCaptor<ExecutionPlan> planCaptor = ArgumentCaptor.forClass(ExecutionPlan.class);
        verify(apiHttpEngine).execute(planCaptor.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> sourceConfig = (Map<String, Object>) planCaptor.getValue().payload().get("sourceConfig");
        assertThat(sourceConfig)
            .containsEntry("rateLimit", Map.of("requestsPerSecond", 3))
            .containsEntry("tls", Map.of("verifyTls", false));
        @SuppressWarnings("unchecked")
        Map<String, Object> requestPolicy = (Map<String, Object>) sourceConfig.get("requestPolicy");
        assertThat(requestPolicy)
            .containsEntry("allowHttp", true)
            .containsEntry("connectTimeoutMillis", 5000L)
            .containsEntry("readTimeoutMillis", 5000L)
            .containsEntry("maxResponseBytes", 1024 * 1024);
        assertThat(sourceConfig).containsEntry("retryPolicy", Map.of("maxRetries", 0));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> resources = (List<Map<String, Object>>) sourceConfig.get("resources");
        assertThat(resources).hasSize(1);
        assertThat(resources.get(0)).containsEntry("path", "/v1/orders");
    }

    @Test
    void testConnection_shouldCallMockApiWithManagedConfigAndReturnSample() throws Exception {
        startMockApi(exchange -> {
            if (!"Bearer token-123".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                write(exchange, 401, "{\"error\":\"unauthorized\"}");
                return;
            }
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1,\"name\":\"order-1\"}]}}");
        });
        resource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, realHttpEngine(), new ApiDiagnosticEventBuffer());
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn(
            managedApiInfo(
                dataSourceId,
                mockApiBaseUrl(),
                "bearerToken",
                Map.of("provider", "bearerToken", "tokenRef", "accessToken"),
                Map.of("accessToken", "token-123")
            )
        );

        Map<String, Object> body = resource
            .testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.<String, Object>of("resourceId", "orders", "path", "/v1/orders", "recordPath", "$.data.items"),
                    Map.of()
                )
            )
            .getBody();

        assertThat(body)
            .containsEntry("connected", true)
            .containsEntry("httpStatus", 200)
            .containsEntry("authOk", true)
            .containsEntry("sampleCount", 1)
            .containsEntry("recordPathResolved", true);
        assertThat((List<?>) body.get("sampleRecords")).hasSize(1);
    }

    @Test
    void testConnection_shouldAcceptFrontendNestedApiKeyAuthConfig() throws Exception {
        startMockApi(exchange -> {
            if (!"key-123".equals(exchange.getRequestHeaders().getFirst("X-API-Key"))) {
                write(exchange, 401, "{\"error\":\"missing api key\"}");
                return;
            }
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}]}}");
        });
        resource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, realHttpEngine(), new ApiDiagnosticEventBuffer());
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn(
            managedApiInfo(
                dataSourceId,
                mockApiBaseUrl(),
                "apiKey",
                Map.of(
                    "provider", "apiKey",
                    "config", Map.of("name", "X-API-Key", "location", "header"),
                    "secretRefs", Map.of("value", "value")
                ),
                Map.of("value", "key-123")
            )
        );

        Map<String, Object> body = resource
            .testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.<String, Object>of("resourceId", "orders", "path", "/v1/orders", "recordPath", "$.data.items"),
                    Map.of()
                )
            )
            .getBody();

        assertThat(body)
            .containsEntry("connected", true)
            .containsEntry("httpStatus", 200)
            .containsEntry("authOk", true)
            .containsEntry("sampleCount", 1);
    }

    @Test
    void testConnection_shouldAcceptFrontendNestedBasicAuthConfig() throws Exception {
        startMockApi(exchange -> {
            if (!"Basic YXBpLXVzZXI6YXBpLXBhc3M=".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                write(exchange, 401, "{\"error\":\"missing basic auth\"}");
                return;
            }
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}]}}");
        });
        resource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, realHttpEngine(), new ApiDiagnosticEventBuffer());
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn(
            managedApiInfo(
                dataSourceId,
                mockApiBaseUrl(),
                "basic",
                Map.of(
                    "provider", "basic",
                    "config", Map.of("username", "api-user"),
                    "secretRefs", Map.of("password", "password")
                ),
                Map.of("password", "api-pass")
            )
        );

        Map<String, Object> body = resource
            .testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.<String, Object>of("resourceId", "orders", "path", "/v1/orders", "recordPath", "$.data.items"),
                    Map.of()
                )
            )
            .getBody();

        assertThat(body)
            .containsEntry("connected", true)
            .containsEntry("httpStatus", 200)
            .containsEntry("authOk", true)
            .containsEntry("sampleCount", 1);
    }

    @Test
    void testConnection_shouldClassifyMockApiAuthFailureWithRealEngine() throws Exception {
        startMockApi(exchange -> write(exchange, 401, "{\"error\":\"unauthorized\"}"));
        resource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, realHttpEngine(), new ApiDiagnosticEventBuffer());
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn(
            managedApiInfo(
                dataSourceId,
                mockApiBaseUrl(),
                "bearerToken",
                Map.of("provider", "bearerToken", "tokenRef", "accessToken"),
                Map.of("accessToken", "wrong-token")
            )
        );

        Map<String, Object> body = resource
            .testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.<String, Object>of("resourceId", "orders", "path", "/v1/orders", "recordPath", "$.data.items"),
                    Map.of()
                )
            )
            .getBody();

        assertThat(body)
            .containsEntry("connected", false)
            .containsEntry("httpStatus", 401)
            .containsEntry("authOk", false)
            .containsEntry("sampleCount", 0)
            .containsEntry("recordPathResolved", false)
            .containsEntry("failureCategory", "PERMISSION_ERROR")
            .containsEntry("errorCode", "API_RUNTIME_AUTH");
    }

    @Test
    void testConnection_enforcesPrivateTargetsAndRedactsSecretsOnFailure() throws Exception {
        java.net.InetAddress privateIp = java.net.InetAddress.getByName("10.18.24.7");
        UUID blockedId = UUID.randomUUID();
        ApiProperties properties = new ApiProperties();
        properties.setPrivateTargets(List.of("erp-approved.internal.test:8443"));
        ApiHttpEngine engine = new ApiHttpEngine(properties);
        Class<?> resolverType = Class.forName("com.yuzhi.dts.ingestion.service.etl.api.ApiHttpEngine$HostAddressResolver");
        Object fakeResolver = java.lang.reflect.Proxy.newProxyInstance(
            resolverType.getClassLoader(),
            new Class<?>[] { resolverType },
            (proxy, method, args) -> new java.net.InetAddress[] { privateIp }
        );
        org.springframework.test.util.ReflectionTestUtils.setField(engine, "hostAddressResolver", fakeResolver);
        ApiConnectorContractResource realResource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, engine, new ApiDiagnosticEventBuffer());

        String secretVal = "SYN_TEST_CONN_ENC_SECRET%2B%3D";
        String sigVal = "SYN_TEST_CONN_SIG_999";
        when(sourceResolver.resolveApiInfo(blockedId)).thenReturn(
            new IngestionSourceResolver.ApiConnectionInfo(
                blockedId,
                "Blocked Private API",
                "https://erp-unapproved.internal.test:8443",
                "jwtLogin",
                Map.of(
                    "provider", "jwtLogin",
                    "loginUrl", "/nccloud/opm/accesstoken?client_secret={{secrets.password}}&signature=" + sigVal,
                    "tokenPath", "data.access_token"
                ),
                Map.of("signature", sigVal),
                Map.of("connectorType", "api"),
                Map.of("password", secretVal)
            )
        );

        Map<String, Object> blockedBody = realResource
            .testConnection(new ApiConnectorContractResource.ApiConnectionTestRequest(blockedId, Map.of("path", "/health"), Map.of()))
            .getBody();
        assertThat(blockedBody)
            .containsEntry("connected", false)
            .containsEntry("errorCode", "API_RUNTIME_BLOCKED_URL")
            .containsEntry("message", "API host 解析到未经批准的非公网地址")
            .containsEntry("failureCategory", "GOVERNANCE_LIMIT")
            .containsEntry("advice", "请核对 API 的协议、主机和端口。访问内网时请使用托管连接的同源地址。若现场设置了目标名单，请核实主机和端口已登记。");
        assertThat(String.valueOf(blockedBody))
            .doesNotContain(secretVal)
            .doesNotContain(sigVal)
            .doesNotContain("client_secret=");
    }

    @Test
    void testConnection_shouldSupportReadOnlyPostPreviewWithBodyTemplateAndRejectMutatingMethods() throws Exception {
        String signature = "a".repeat(64);
        startMockApi(exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                write(exchange, 405, "{\"error\":\"method not allowed\"}");
                return;
            }
            if (exchange.getRequestURI().getPath().equals("/nccloud/opm/accesstoken")) {
                write(exchange, 200, "{\"token\":\"fixture-token\"}");
                return;
            }
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!"{}".equals(reqBody) || !signature.equals(exchange.getRequestHeaders().getFirst("signature"))) {
                write(exchange, 400, "{\"error\":\"unexpected body\"}");
                return;
            }
            write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"total\":2,\"datas\":[{\"budget_code\":\"B01\"},{\"budget_code\":\"B02\"}]}}");
        });
        resource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, realHttpEngine(), new ApiDiagnosticEventBuffer());
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn(
            managedApiInfo(
                dataSourceId,
                mockApiBaseUrl(),
                "jwtLogin",
                Map.of("provider", "jwtLogin", "config", Map.of("loginUrl", mockApiBaseUrl() + "/nccloud/opm/accesstoken", "tokenPath", "token")),
                Map.of()
            )
        );

        Map<String, Object> body = resource
            .testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.of(
                        "path", "/nccloud/api/pim/bi/queryData",
                        "method", "POST",
                        "recordPath", "data.datas",
                        "bodyTemplate", "{}",
                        "opmBodySignature", signature,
                        "responsePolicy", Map.of("successPath", "success", "successValue", true, "codePath", "code", "successCode", "1000000000", "totalPath", "data.total")
                    ),
                    Map.of()
                )
            )
            .getBody();

        assertThat(body)
            .containsEntry("connected", true)
            .containsEntry("httpStatus", 200)
            .containsEntry("sampleCount", 2)
            .containsEntry("recordPathResolved", true);
        assertThat((List<?>) body.get("sampleRecords")).hasSize(2);

        assertThatThrownBy(() -> resource.testConnection(
            new ApiConnectorContractResource.ApiConnectionTestRequest(
                dataSourceId,
                Map.of("path", "/v1/orders", "method", "PUT", "bodyTemplate", "{}"),
                Map.of()
            )
        )).isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_TEST_METHOD_FORBIDDEN");

        assertThatThrownBy(() -> resource.testConnection(
            new ApiConnectorContractResource.ApiConnectionTestRequest(
                dataSourceId,
                Map.of("path", "/v1/orders", "method", "POST", "bodyTemplate", "{\"k\":\"{{secrets.password}}\"}"),
                Map.of()
            )
        )).isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_TEST_BODY_INVALID");
    }

    @Test
    void rejectsUnregisteredPostForRequestedAndSavedResourcesBeforeHttp() {
        UUID id = UUID.randomUUID();
        var auth = Map.<String, Object>of("provider", "jwtLogin", "loginUrl", "/nccloud/opm/accesstoken?client_secret={{secrets.password}}");
        var unregistered = Map.<String, Object>of("path", "/v1/orders", "method", "POST", "bodyTemplate", "{}");
        var approved = Map.<String, Object>of("path", "/nccloud/api/pim/bi/queryData", "method", "POST", "bodyTemplate", "{}");
        when(sourceResolver.resolveApiInfo(id)).thenReturn(new IngestionSourceResolver.ApiConnectionInfo(
            id, "OPM", "https://erp.test", "jwtLogin", auth, Map.of(), Map.of("resource", unregistered), Map.of()));
        for (var request : List.of(unregistered, Map.<String, Object>of())) {
            assertThatThrownBy(() -> resource.testConnection(new ApiConnectorContractResource.ApiConnectionTestRequest(id, request, Map.of())))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_TEST_POST_NOT_READ_ONLY");
        }
        when(sourceResolver.resolveApiInfo(id)).thenReturn((IngestionSourceResolver.ApiConnectionInfo) apiInfo(id));
        assertThatThrownBy(() -> resource.testConnection(new ApiConnectorContractResource.ApiConnectionTestRequest(id, approved, Map.of())))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_TEST_POST_NOT_READ_ONLY");
        for (var invalid : List.of(
            Map.<String, Object>of("path", "/orders", "method", "GET", "opmBodySignature", "a".repeat(64)),
            Map.<String, Object>of("path", "/nccloud/api/pim/bi/queryData", "method", "POST", "bodyTemplate", "{}", "opmBodySignature", "invalid")
        )) {
            assertThatThrownBy(() -> resource.testConnection(new ApiConnectorContractResource.ApiConnectionTestRequest(id, invalid, Map.of())))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_TEST_SIGNATURE_INVALID");
        }
        verify(apiHttpEngine, org.mockito.Mockito.never()).execute(any());
    }

    @Test
    void previewDistinguishesCapacityAndTimeoutFromConnectionFailures() {
        UUID id = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(id)).thenReturn((IngestionSourceResolver.ApiConnectionInfo) apiInfo(id));
        when(apiHttpEngine.execute(any())).thenThrow(
            new ApiHttpException("API_RUNTIME_RESPONSE_TOO_LARGE", "limit", null, 1),
            new ApiHttpException("API_RUNTIME_NETWORK", "timeout", null, 1, new java.net.SocketTimeoutException()));
        var request = new ApiConnectorContractResource.ApiConnectionTestRequest(id, Map.of("path", "/orders"), Map.of());
        assertThat(resource.testConnection(request).getBody()).containsEntry("previewStatus", "response_limit").doesNotContainKeys("connected", "authOk");
        assertThat(resource.testConnection(request).getBody()).containsEntry("previewStatus", "timeout").doesNotContainKeys("connected", "authOk");
    }

    @Test
    void verifiesSnapshotCountsAndEmptyPolicyWithoutRequiringPagedSourcesToReturnAllRows() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var json = new java.util.concurrent.atomic.AtomicReference<>("{\"ok\":true,\"code\":0,\"total\":2,\"rows\":[{\"id\":1}]}");
        startMockApi(exchange -> {
            calls.incrementAndGet();
            write(exchange, 200, json.get());
        });
        resource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, realHttpEngine(), new ApiDiagnosticEventBuffer());
        UUID id = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(id)).thenReturn(managedApiInfo(id, mockApiBaseUrl(), "none", Map.of("provider","none"), Map.of()));
        var probe = new java.util.LinkedHashMap<String, Object>();
        probe.put("path", "/orders");
        probe.put("recordPath", "rows");
        probe.put("responsePolicy", Map.of("successPath", "ok", "successValue", true, "codePath", "code", "successCode", "0", "totalPath", "total"));
        probe.put("landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", false));
        var request = new ApiConnectorContractResource.ApiConnectionTestRequest(id, probe, Map.of());
        assertThat(resource.testConnection(request).getBody()).containsEntry("connected", true).containsEntry("previewStatus", "snapshot_incomplete");
        probe.remove("landing");
        probe.put("pagination", Map.of("type", "page", "pageSize", 1));
        assertThat(resource.testConnection(request).getBody()).containsEntry("connected", true).doesNotContainKey("previewStatus");
        assertThat(calls).hasValue(2);
        probe.remove("pagination");
        json.set("{\"ok\":true,\"code\":0,\"total\":0,\"rows\":[]}");
        probe.put("landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", false));
        assertThat(resource.testConnection(request).getBody()).containsEntry("previewStatus", "snapshot_incomplete");
        probe.put("landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", true));
        assertThat(resource.testConnection(request).getBody()).containsEntry("connected", true).doesNotContainKey("previewStatus");
        json.set("{\"ok\":true,\"code\":0,\"rows\":[]}");
        assertThat(resource.testConnection(request).getBody()).containsEntry("connected", true)
            .containsEntry("previewStatus", "invalid_sample").containsEntry("errorCode", "API_RUNTIME_RESPONSE_PARSE");
    }

    @Test
    void testConnection_emitsStructuredStartOkFailedAndRejectedLogsWithoutQueryOrSecretLeak() {
        UUID dataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveApiInfo(dataSourceId)).thenReturn((IngestionSourceResolver.ApiConnectionInfo) apiInfo(dataSourceId));

        Logger logger = (Logger) LoggerFactory.getLogger(ApiConnectorContractResource.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            // 1. Success (path contains query string that must be stripped in logs)
            when(apiHttpEngine.execute(any(ExecutionPlan.class))).thenReturn(
                List.of(
                    new ApiHttpEngine.ApiHttpResult(
                        "orders",
                        URI.create("https://crm.example.test/v1/orders?api_key=SECRET_QUERY_VAL"),
                        200,
                        Map.of(),
                        "{}".getBytes(StandardCharsets.UTF_8),
                        1,
                        1,
                        List.of(JsonNodeFactory.instance.objectNode().put("id", 1)),
                        null
                    )
                )
            );
            resource.testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.of("resourceId", "orders", "path", "/v1/orders?api_key=SECRET_QUERY_VAL", "recordPath", "$.data.items"),
                    Map.of()
                )
            );

            // 2. HTTP 200 business error
            when(apiHttpEngine.execute(any(ExecutionPlan.class))).thenThrow(
                new ApiHttpException("API_RUNTIME_BUSINESS_ERROR", "API 返回业务失败，成功标识与配置不符", 200, 1)
            );
            resource.testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.of("resourceId", "orders", "path", "/v1/orders"),
                    Map.of()
                )
            );

            // 3. Rejected non-OPM POST preview
            assertThatThrownBy(() -> resource.testConnection(
                new ApiConnectorContractResource.ApiConnectionTestRequest(
                    dataSourceId,
                    Map.of("resourceId", "orders", "path", "/v1/orders", "method", "POST"),
                    Map.of()
                )
            )).isInstanceOf(ResponseStatusException.class);

            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_connection_test_start")
                .contains("data_source_id=" + dataSourceId)
                .contains("auth=bearerToken")
                .contains("path=/v1/orders"));
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_connection_test_ok")
                .contains("http_status=200")
                .contains("sample_count=1"));
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_connection_test_failed")
                .contains("connected=true")
                .contains("http_status=200")
                .contains("preview_status=invalid_sample")
                .contains("error_code=API_RUNTIME_BUSINESS_ERROR"));
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_connection_test_rejected")
                .contains("http_status=400")
                .contains("API_TEST_POST_NOT_READ_ONLY"));
            assertThat(String.join("\n", messages))
                .doesNotContain("SECRET_QUERY_VAL")
                .doesNotContain("token-123");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void diagnoseConnection_forcesFreshLoginExplainsGatewayFailureAndLeaksNothing() throws Exception {
        String loginSig = "1".repeat(64);
        String bizSig = "2".repeat(64);
        String secret = "ENC_DIAG_SECRET";
        String token = "DIAG_ACCESS_TOKEN_123";
        java.util.concurrent.atomic.AtomicInteger logins = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> businessBody = new java.util.concurrent.atomic.AtomicReference<>(
            "{\"code\":\"5001\",\"msg\":\"签名验证失败 SECRET_NOTE\"}");
        startMockApi(exchange -> {
            if (exchange.getRequestURI().getPath().equals("/nccloud/opm/accesstoken")) {
                logins.incrementAndGet();
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"" + token + "\",\"expires_in\":3600}}");
                return;
            }
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Server", "nginx/1.20.1");
            write(exchange, 200, businessBody.get());
        });
        ApiDiagnosticEventBuffer buffer = new ApiDiagnosticEventBuffer();
        buffer.attach();
        try {
            resource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, realHttpEngine(), buffer);
            UUID id = UUID.randomUUID();
            when(sourceResolver.resolveApiInfo(id)).thenReturn(new IngestionSourceResolver.ApiConnectionInfo(
                id,
                "用友 ERP",
                mockApiBaseUrl(),
                "jwtLogin",
                Map.of(
                    "provider", "jwtLogin",
                    "loginUrl", "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=BI&biz_center=S001&client_secret={{secrets.password}}&signature=" + loginSig,
                    "loginMethod", "POST",
                    "tokenPath", "data.access_token",
                    "expiresInPath", "data.expires_in",
                    "tokenPlacement", "header",
                    "tokenHeaderName", "access_token"
                ),
                Map.of("client_id", "BI", "signature", bizSig, "repeat_check", "Y", "ucg_flag", "y", "Content-Type", "application/json;charset=utf-8"),
                Map.of("connectorType", "api", "requestPolicy", Map.of("allowHttp", true)),
                Map.of("password", secret)
            ));
            Map<String, Object> resourceConfig = Map.of(
                "path", "/nccloud/api/pim/bi/queryProject",
                "method", "POST",
                "bodyTemplate", "{}",
                "recordPath", "data.datas",
                "responsePolicy", Map.of("successPath", "success", "successValue", true, "codePath", "code", "successCode", "1000000000", "totalPath", "data.total"),
                "landing", Map.of("writeMode", "replace_snapshot")
            );

            // A normal preview caches the token; the diagnosis must log in again instead of reusing it.
            resource.testConnection(new ApiConnectorContractResource.ApiConnectionTestRequest(id, resourceConfig, Map.of()));
            assertThat(logins.get()).isEqualTo(1);

            Map<String, Object> body = resource
                .diagnoseConnection(new ApiConnectorContractResource.ApiConnectionDiagnoseRequest(id, resourceConfig, true))
                .getBody();

            assertThat(logins.get()).isEqualTo(2);
            assertThat((Map<String, Object>) body.get("verdict")).containsEntry("code", "DIAG_MISSING_TOP_LEVEL_SUCCESS");
            assertThat((Map<String, Object>) body.get("test")).containsEntry("previewStatus", "invalid_sample").doesNotContainKey("sampleRecords");
            List<Map<String, Object>> steps = (List<Map<String, Object>>) body.get("steps");
            assertThat(steps).extracting(step -> step.get("name")).containsExactly("取令牌", "业务调用", "响应校验");
            assertThat((Map<String, Object>) steps.get(1).get("fields"))
                .containsEntry("auth_source", "LOGIN")
                .doesNotContainKey("token_source")
                .containsEntry("sig_source", "default_headers")
                .containsEntry("req_body_sha8", "44136fa3")
                .containsEntry("server", "nginx/1.20.1");
            List<ApiDiagnosticEventBuffer.Event> events = (List<ApiDiagnosticEventBuffer.Event>) body.get("events");
            assertThat(events).isNotEmpty().allSatisfy(event -> {
                assertThat(event.runId()).isEqualTo(body.get("runId"));
                assertThat(event.dataSourceId()).isEqualTo(id.toString());
                assertThat(event.message()).doesNotContain("event=api_connection_diagnose_done");
            });
            assertThat(events).anySatisfy(event -> assertThat(event.message()).startsWith("event=api_connection_test_start "));
            assertThat(events).anySatisfy(event -> assertThat(event.message()).startsWith("event=api_connection_test_failed "));
            assertThat(String.valueOf(body))
                .doesNotContain(loginSig).doesNotContain(bizSig).doesNotContain(secret).doesNotContain(token).doesNotContain("SECRET_NOTE");

            assertThatThrownBy(() -> resource.diagnoseConnection(new ApiConnectorContractResource.ApiConnectionDiagnoseRequest(id, resourceConfig, true)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("API_DIAGNOSE_TOO_FREQUENT");

            Map<String, Object> recentForId = resource.diagnosticEvents(50, id).getBody();
            List<ApiDiagnosticEventBuffer.Event> scopedEvents = (List<ApiDiagnosticEventBuffer.Event>) recentForId.get("events");
            assertThat(scopedEvents).isNotEmpty().allSatisfy(event -> {
                assertThat(event.dataSourceId()).isEqualTo(id.toString());
                assertThat(event.message()).doesNotContain("event=api_connection_diagnose_done");
            });
            Map<String, Object> recentForOther = resource.diagnosticEvents(50, UUID.randomUUID()).getBody();
            assertThat((List<?>) recentForOther.get("events")).isEmpty();
            assertThat(resource.diagnosticInfo().getBody()).containsKeys("sourceRevision", "buildTimestamp", "capabilities");
        } finally {
            buffer.detach();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void diagnoseConnectionReportsRedirectAndReturnsConfigChecksWithoutThrottleOnValidationFailure() throws Exception {
        String loginSig = "c".repeat(64);
        String bizSig = "d".repeat(64);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        startMockApi(exchange -> {
            calls.incrementAndGet();
            if (exchange.getRequestURI().getPath().equals("/nccloud/opm/accesstoken")) {
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"tok-302\",\"expires_in\":3600}}");
                return;
            }
            exchange.getResponseHeaders().set("Location", "https://erp.example.test/nccloud/api/pim/bi/queryData");
            exchange.getResponseHeaders().set("Server", "nginx/1.24");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        ApiDiagnosticEventBuffer buffer = new ApiDiagnosticEventBuffer();
        buffer.attach();
        try {
            resource = new ApiConnectorContractResource(new ApiAuthProviderRegistry(), sourceResolver, realHttpEngine(), buffer);

            // 1) Misconfigured connection (authProvider != jwtLogin): returns structured config checks without calling upstream or locking for 5s
            UUID badConfigId = UUID.randomUUID();
            when(sourceResolver.resolveApiInfo(badConfigId)).thenReturn(new IngestionSourceResolver.ApiConnectionInfo(
                badConfigId,
                "错误配置用友",
                mockApiBaseUrl(),
                "bearerToken",
                Map.of("provider", "bearerToken", "loginUrl", "/nccloud/opm/accesstoken?client_id=BI"),
                Map.of(),
                Map.of("connectorType", "api", "requestPolicy", Map.of("allowHttp", true)),
                Map.of()
            ));
            Map<String, Object> opmProbe = Map.of(
                "path", "/nccloud/api/pim/bi/queryData",
                "method", "POST",
                "bodyTemplate", "{}",
                "recordPath", "data.datas",
                "responsePolicy", Map.of("successPath", "success", "successValue", true, "codePath", "code", "successCode", "1000000000", "totalPath", "data.total"),
                "landing", Map.of("writeMode", "replace_snapshot")
            );
            Map<String, Object> configRejected = resource
                .diagnoseConnection(new ApiConnectorContractResource.ApiConnectionDiagnoseRequest(badConfigId, opmProbe, true))
                .getBody();
            assertThat(calls.get()).isZero();
            assertThat((Map<String, Object>) configRejected.get("verdict")).containsEntry("code", "CONFIG_NOT_OPM_CONNECTION");
            assertThat((List<Map<String, Object>>) configRejected.get("checks"))
                .anySatisfy(check -> assertThat(check).containsEntry("item", "认证方式").containsEntry("status", "FAIL"));
            // Must not be throttled because no outbound call happened
            assertThat(resource.diagnoseConnection(new ApiConnectorContractResource.ApiConnectionDiagnoseRequest(badConfigId, opmProbe, true)).getStatusCode().value())
                .isEqualTo(200);

            // 2) 400 invalid signature must not trigger 5s throttle; subsequent valid call executes immediately and diagnoses 302 redirect
            UUID redirectId = UUID.randomUUID();
            when(sourceResolver.resolveApiInfo(redirectId)).thenReturn(new IngestionSourceResolver.ApiConnectionInfo(
                redirectId,
                "重定向用友",
                mockApiBaseUrl(),
                "jwtLogin",
                Map.of(
                    "provider", "jwtLogin",
                    "loginUrl", "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=BI&biz_center=S001&client_secret={{secrets.password}}&signature=" + loginSig,
                    "loginMethod", "POST",
                    "tokenPath", "data.access_token",
                    "tokenPlacement", "header",
                    "tokenHeaderName", "access_token"
                ),
                Map.of("client_id", "BI", "signature", bizSig, "repeat_check", "Y", "ucg_flag", "y", "Content-Type", "application/json;charset=utf-8"),
                Map.of("connectorType", "api", "requestPolicy", Map.of("allowHttp", true)),
                Map.of("password", "secret")
            ));
            Map<String, Object> invalidProbe = new java.util.LinkedHashMap<>(opmProbe);
            invalidProbe.put("opmBodySignature", "not-hex");
            assertThatThrownBy(() -> resource.diagnoseConnection(new ApiConnectorContractResource.ApiConnectionDiagnoseRequest(redirectId, invalidProbe, true)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("API_TEST_SIGNATURE_INVALID");

            Map<String, Object> redirectBody = resource
                .diagnoseConnection(new ApiConnectorContractResource.ApiConnectionDiagnoseRequest(redirectId, opmProbe, true))
                .getBody();
            assertThat((Map<String, Object>) redirectBody.get("verdict")).containsEntry("code", "DIAG_REDIRECT_NOT_ALLOWED");
            List<Map<String, Object>> steps = (List<Map<String, Object>>) redirectBody.get("steps");
            assertThat(steps).extracting(step -> step.get("name")).contains("取令牌", "业务调用");
            Map<String, Object> callStep = steps.stream().filter(step -> "业务调用".equals(step.get("name"))).findFirst().orElseThrow();
            assertThat((Map<String, Object>) callStep.get("fields"))
                .containsEntry("status", "302")
                .containsEntry("location_target", "https://erp.example.test/nccloud/api/pim/bi/queryData");
        } finally {
            buffer.detach();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void diagnoseTask_supportsArbitrarySavedOpmAndGenericApiEndpointsAndOverrides() throws Exception {
        String loginSig = "e".repeat(64);
        String savedBizSig = "f".repeat(64);
        String overrideBizSig = "9".repeat(64);
        String secret = "TASK_DIAG_SECRET";
        String token = "TASK_DIAG_TOKEN";
        String bearerSecret = "BEARER_DIAG_SECRET";
        java.util.concurrent.atomic.AtomicReference<String> receivedPath = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> receivedBody = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> receivedSig = new java.util.concurrent.atomic.AtomicReference<>();

        startMockApi(exchange -> {
            String path = exchange.getRequestURI().getPath();
            if ("/nccloud/opm/accesstoken".equals(path)) {
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"" + token + "\",\"expires_in\":3600}}");
                return;
            }
            if ("/nccloud/api/pim/bi/queryCustomContract".equals(path)) {
                receivedPath.set(path);
                receivedSig.set(exchange.getRequestHeaders().getFirst("signature"));
                receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"total\":1,\"datas\":[{\"contract_no\":\"C-001\"}]}}");
                return;
            }
            if ("/v1/customers".equals(path)) {
                write(exchange, 200, "{\"items\":[{\"id\":1,\"name\":\"Alice\"}]}");
                return;
            }
            write(exchange, 404, "{\"error\":\"not found\"}");
        });

        ApiDiagnosticEventBuffer buffer = new ApiDiagnosticEventBuffer();
        buffer.attach();
        try {
            com.yuzhi.dts.ingestion.repository.IngestionTaskRepository taskRepo = mock(com.yuzhi.dts.ingestion.repository.IngestionTaskRepository.class);
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            resource = new ApiConnectorContractResource(
                new ApiAuthProviderRegistry(),
                sourceResolver,
                realHttpEngine(),
                buffer,
                taskRepo,
                mapper
            );
            ApiTaskDiagnosisResource taskDiagnosisResource = new ApiTaskDiagnosisResource(resource);

            // 1. Custom YonBIP OPM endpoint NOT in any hardcoded whitelist, with body & signature overrides
            UUID opmDsId = UUID.randomUUID();
            when(sourceResolver.resolveApiInfo(opmDsId)).thenReturn(new IngestionSourceResolver.ApiConnectionInfo(
                opmDsId,
                "用友 ERP 连接",
                mockApiBaseUrl(),
                "jwtLogin",
                Map.of(
                    "provider", "jwtLogin",
                    "loginUrl", "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=BI&biz_center=S001&client_secret={{secrets.password}}&signature=" + loginSig,
                    "loginMethod", "POST",
                    "tokenPath", "data.access_token",
                    "tokenPlacement", "header",
                    "tokenHeaderName", "access_token"
                ),
                Map.of("client_id", "BI", "signature", savedBizSig, "repeat_check", "Y", "ucg_flag", "y", "Content-Type", "application/json;charset=utf-8"),
                Map.of("connectorType", "api", "requestPolicy", Map.of("allowHttp", true)),
                Map.of("password", secret)
            ));
            com.yuzhi.dts.ingestion.domain.IngestionTask opmTask = new com.yuzhi.dts.ingestion.domain.IngestionTask();
            opmTask.setId(101L);
            opmTask.setName("合同台账接入");
            opmTask.setStatus("active");
            opmTask.setSourceType("httpreader");
            opmTask.setSourceDataSourceId(opmDsId);
            opmTask.setSyncMode("full_refresh");
            opmTask.setSourceConfig(mapper.valueToTree(Map.of(
                "resource", Map.of(
                    "path", "/nccloud/api/pim/bi/queryCustomContract",
                    "method", "POST",
                    "bodyTemplate", "{}",
                    "recordPath", "data.datas",
                    "responsePolicy", Map.of("successPath", "success", "successValue", true, "codePath", "code", "successCode", "1000000000", "totalPath", "data.total"),
                    "landing", Map.of("writeMode", "replace_snapshot")
                )
            )));
            when(taskRepo.findById(101L)).thenReturn(java.util.Optional.of(opmTask));

            Map<String, Object> opmBody = taskDiagnosisResource.diagnoseTask(
                101L,
                new ApiConnectorContractResource.ApiTaskDiagnoseRequest(true, "{\"year\":2026}", overrideBizSig)
            ).getBody();

            assertThat(receivedPath.get()).isEqualTo("/nccloud/api/pim/bi/queryCustomContract");
            assertThat(receivedBody.get()).isEqualTo("{\"year\":2026}");
            assertThat(receivedSig.get()).isEqualTo(overrideBizSig);
            assertThat((Map<String, Object>) opmBody.get("verdict")).containsEntry("code", "PASS_ALL_CHECKS");
            assertThat((Map<String, Object>) opmBody.get("test"))
                .containsEntry("connected", true)
                .containsEntry("sampleCount", 1)
                .doesNotContainKey("sampleRecords");
            assertThat((Map<String, Object>) opmBody.get("target"))
                .containsEntry("taskId", 101L)
                .containsEntry("taskName", "合同台账接入")
                .containsEntry("isYonbipOpm", true)
                .containsEntry("resourcePath", "/nccloud/api/pim/bi/queryCustomContract")
                .containsEntry("overriddenBody", true)
                .containsEntry("overriddenSignature", true);
            assertThat(String.valueOf(opmBody))
                .doesNotContain(loginSig).doesNotContain(savedBizSig).doesNotContain(overrideBizSig)
                .doesNotContain(secret).doesNotContain(token).doesNotContain("C-001");
            List<ApiDiagnosticEventBuffer.Event> opmEvents = (List<ApiDiagnosticEventBuffer.Event>) opmBody.get("events");
            assertThat(opmEvents)
                .anySatisfy(event -> assertThat(event.message()).startsWith("event=api_connection_test_start ").contains("task_id=101"))
                .anySatisfy(event -> assertThat(event.message()).startsWith("event=api_connection_test_ok ").contains("task_id=101"))
                .noneSatisfy(event -> assertThat(event.message()).startsWith("event=api_task_diagnose_done "));

            // Per-task 5s cooldown blocks immediate repeat
            assertThatThrownBy(() -> taskDiagnosisResource.diagnoseTask(101L, new ApiConnectorContractResource.ApiTaskDiagnoseRequest(true, null, null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("API_DIAGNOSE_TOO_FREQUENT");

            // 2. Generic REST API GET task (bearerToken)
            UUID genericDsId = UUID.randomUUID();
            when(sourceResolver.resolveApiInfo(genericDsId)).thenReturn(new IngestionSourceResolver.ApiConnectionInfo(
                genericDsId,
                "CRM 接口",
                mockApiBaseUrl(),
                "bearerToken",
                Map.of("provider", "bearerToken", "tokenRef", "accessToken"),
                Map.of("Accept", "application/json"),
                Map.of("connectorType", "api", "requestPolicy", Map.of("allowHttp", true)),
                Map.of("accessToken", bearerSecret)
            ));
            com.yuzhi.dts.ingestion.domain.IngestionTask getTask = new com.yuzhi.dts.ingestion.domain.IngestionTask();
            getTask.setId(102L);
            getTask.setName("CRM 客户接入");
            getTask.setStatus("active");
            getTask.setSourceType("httpreader");
            getTask.setSourceDataSourceId(genericDsId);
            getTask.setSyncMode("full_refresh");
            getTask.setSourceConfig(mapper.valueToTree(Map.of(
                "resource", Map.of("path", "/v1/customers", "method", "GET", "recordPath", "items")
            )));
            when(taskRepo.findById(102L)).thenReturn(java.util.Optional.of(getTask));

            // Invalid body override on GET must fail with 400 and MUST NOT throttle subsequent valid run
            assertThatThrownBy(() -> taskDiagnosisResource.diagnoseTask(102L, new ApiConnectorContractResource.ApiTaskDiagnoseRequest(true, "{}", null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("API_TEST_BODY_INVALID");

            Map<String, Object> getBody = taskDiagnosisResource.diagnoseTask(102L, null).getBody();
            assertThat((Map<String, Object>) getBody.get("verdict")).containsEntry("code", "PASS_ALL_CHECKS");
            assertThat((Map<String, Object>) getBody.get("target"))
                .containsEntry("taskId", 102L)
                .containsEntry("isYonbipOpm", false)
                .containsEntry("authProvider", "bearerToken")
                .containsEntry("method", "GET")
                .containsEntry("resourcePath", "/v1/customers");
            assertThat(String.valueOf(getBody)).doesNotContain(bearerSecret).doesNotContain("Alice");

            // 3. Rejects missing / deleted / non-API tasks cleanly
            when(taskRepo.findById(999L)).thenReturn(java.util.Optional.empty());
            assertThatThrownBy(() -> taskDiagnosisResource.diagnoseTask(999L, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("API_TASK_NOT_FOUND");

            com.yuzhi.dts.ingestion.domain.IngestionTask deletedTask = new com.yuzhi.dts.ingestion.domain.IngestionTask();
            deletedTask.setId(103L);
            deletedTask.setStatus("deleted");
            deletedTask.setSourceType("httpreader");
            when(taskRepo.findById(103L)).thenReturn(java.util.Optional.of(deletedTask));
            assertThatThrownBy(() -> taskDiagnosisResource.diagnoseTask(103L, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("API_TASK_DIAGNOSE_DELETED");

            com.yuzhi.dts.ingestion.domain.IngestionTask dbTask = new com.yuzhi.dts.ingestion.domain.IngestionTask();
            dbTask.setId(104L);
            dbTask.setStatus("active");
            dbTask.setSourceType("mysqlreader");
            when(taskRepo.findById(104L)).thenReturn(java.util.Optional.of(dbTask));
            assertThatThrownBy(() -> taskDiagnosisResource.diagnoseTask(104L, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("API_TASK_DIAGNOSE_NOT_API");

            assertThat((List<String>) resource.diagnosticInfo().getBody().get("capabilities")).contains("task_diagnosis");
        } finally {
            buffer.detach();
        }
    }

    private Object apiInfo(UUID dataSourceId) {
        return new IngestionSourceResolver.ApiConnectionInfo(
            dataSourceId,
            "CRM API",
            "https://crm.example.test",
            "bearerToken",
            Map.of("provider", "bearerToken", "tokenRef", "accessToken"),
            Map.of("Accept", "application/json"),
            Map.of("connectorType", "api"),
            Map.of("accessToken", "token-123")
        );
    }

    private IngestionSourceResolver.ApiConnectionInfo managedApiInfo(
        UUID dataSourceId,
        String baseUrl,
        String authProvider,
        Map<String, Object> auth,
        Map<String, Object> secrets
    ) {
        return new IngestionSourceResolver.ApiConnectionInfo(
            dataSourceId,
            "Managed API",
            baseUrl,
            authProvider,
            auth,
            Map.of(),
            Map.of("connectorType", "api"),
            secrets
        );
    }

    private ApiHttpEngine realHttpEngine() {
        ApiProperties properties = new ApiProperties();
        properties.setAllowHttp(true);
        properties.setAllowedHosts(List.of("127.0.0.1"));
        var engine = new ApiHttpEngine(properties);
        org.springframework.test.util.ReflectionTestUtils.setField(engine, "allowNonGlobalTargetsForTests", true);
        return engine;
    }

    private String mockApiBaseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void startMockApi(MockApiHandler handler) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler::handle);
        serverExecutor = Executors.newSingleThreadExecutor();
        server.setExecutor(serverExecutor);
        server.start();
    }

    private void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @FunctionalInterface
    private interface MockApiHandler {
        void handle(HttpExchange exchange) throws IOException;
    }
}
