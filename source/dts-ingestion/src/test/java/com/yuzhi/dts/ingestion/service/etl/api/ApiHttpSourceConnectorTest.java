package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApiHttpSourceConnectorTest {

    private final ApiHttpSourceConnector connector = new ApiHttpSourceConnector();

    @Test
    void supportsApiAliases() {
        SourceConnectorContext context = new SourceConnectorContext(
            null,
            "api-task",
            UUID.randomUUID(),
            "http_api",
            Map.of(),
            "full_refresh",
            Map.of(),
            List.of()
        );

        assertThat(connector.supports(context)).isTrue();
    }

    @Test
    void buildExecutionPlan_usesApiHttpEngineAndCursorPolicyForIncremental() {
        UUID sourceId = UUID.randomUUID();
        SourceConnectorContext context = new SourceConnectorContext(
            1L,
            "api-task",
            sourceId,
            "api",
            Map.of(
                "sourceSystem",
                "CRM",
                "resource",
                Map.of(
                    "resourceId",
                    "orders",
                    "path",
                    "/orders",
                    "fields",
                    List.of(Map.of("sourceField", "id", "targetColumn", "id")),
                    "cursor",
                    Map.of("field", "updatedAt")
                )
            ),
            "incremental",
            Map.of("cursor", Map.of("field", "updatedAt")),
            List.of()
        );

        ExecutionPlan plan = connector.buildExecutionPlan(context);

        assertThat(plan.engine()).isEqualTo("api-http");
        assertThat(plan.connectorType()).isEqualTo("api");
        assertThat(plan.checkpointPolicy().type()).isEqualTo("cursor");
        assertThat(plan.checkpointPolicy().cursorField()).isEqualTo("updatedAt");
        assertThat(plan.payload()).containsEntry("sourceDataSourceId", sourceId.toString());
        assertThat(plan.payload()).containsEntry("streams", List.of("orders"));
        @SuppressWarnings("unchecked")
        Map<String, Object> sourceConfig = (Map<String, Object>) plan.payload().get("sourceConfig");
        @SuppressWarnings("unchecked")
        Map<String, Object> resource = (Map<String, Object>) sourceConfig.get("resource");
        assertThat(resource)
            .containsEntry("targetTable", "ods_api_crm_orders")
            .doesNotContainKey("fields");
        @SuppressWarnings("unchecked")
        List<Map<String, String>> mappings = (List<Map<String, String>>) plan.payload().get("odsMappings");
        assertThat(mappings).hasSize(1);
        assertThat(mappings.get(0)).containsEntry("source", "orders").containsEntry("target", "ods_api_crm_orders");
    }

    @Test
    void buildExecutionPlan_usesConfiguredApiTablePrefix() {
        ApiProperties properties = new ApiProperties();
        properties.setTablePrefix("ods_ext_");
        ApiHttpSourceConnector prefixedConnector = new ApiHttpSourceConnector(properties);
        UUID sourceId = UUID.randomUUID();
        SourceConnectorContext context = new SourceConnectorContext(
            1L,
            "api-task",
            sourceId,
            "api",
            Map.of(
                "sourceSystem",
                "CRM",
                "resource",
                Map.of("resourceId", "orders", "path", "/orders")
            ),
            "full_refresh",
            Map.of(),
            List.of()
        );

        ExecutionPlan plan = prefixedConnector.buildExecutionPlan(context);

        @SuppressWarnings("unchecked")
        Map<String, Object> sourceConfig = (Map<String, Object>) plan.payload().get("sourceConfig");
        @SuppressWarnings("unchecked")
        Map<String, Object> resource = (Map<String, Object>) sourceConfig.get("resource");
        assertThat(resource).containsEntry("targetTable", "ods_ext_crm_orders");
        @SuppressWarnings("unchecked")
        List<Map<String, String>> mappings = (List<Map<String, String>>) plan.payload().get("odsMappings");
        assertThat(mappings.get(0)).containsEntry("target", "ods_ext_crm_orders");
    }

    @Test
    void buildExecutionPlan_promotesNestedRuntimePoliciesAndResources() {
        UUID sourceId = UUID.randomUUID();
        SourceConnectorContext context = new SourceConnectorContext(
            1L,
            "api-task",
            sourceId,
            "api",
            Map.of(
                "api",
                Map.of(
                    "requestPolicy",
                    Map.of("allowHttp", true),
                    "rateLimit",
                    Map.of("requestsPerSecond", 2),
                    "tls",
                    Map.of("verifyTls", false)
                ),
                "readerConfig",
                Map.of("resources", List.of(Map.of("resourceId", "orders", "path", "/v1/orders")))
            ),
            "full_refresh",
            Map.of(),
            List.of()
        );

        ExecutionPlan plan = connector.buildExecutionPlan(context);

        @SuppressWarnings("unchecked")
        Map<String, Object> sourceConfig = (Map<String, Object>) plan.payload().get("sourceConfig");
        assertThat(sourceConfig)
            .containsEntry("requestPolicy", Map.of("allowHttp", true))
            .containsEntry("rateLimit", Map.of("requestsPerSecond", 2))
            .containsEntry("tls", Map.of("verifyTls", false));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> resources = (List<Map<String, Object>>) sourceConfig.get("resources");
        assertThat(resources).hasSize(1);
        assertThat(resources.get(0)).containsEntry("path", "/v1/orders");
    }

    @Test
    void validate_requiresDataSourceId() {
        SourceConnectorContext context = new SourceConnectorContext(
            null,
            "api-task",
            null,
            "api",
            Map.of(),
            "full_refresh",
            Map.of(),
            List.of()
        );

        assertThatThrownBy(() -> connector.validate(context))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("API 数据源不能为空");
    }

    @Test
    void fullCollectionDoesNotSendIncrementalCursorAndRetainsPaging() {
        Map<String, Object> cursor = Map.of("field", "updatedAt", "parameterName", "updatedAfter", "startValue", "2026-01-01");
        Map<String, Object> resource = Map.of("resourceId", "orders", "path", "/orders",
            "cursor", cursor, "pagination", Map.of("type", "page", "pageSize", 50));
        ExecutionPlan plan = connector.buildExecutionPlan(syncContext("full_refresh", Map.of("resource", resource, "cursor", cursor)));

        @SuppressWarnings("unchecked")
        Map<String, Object> source = (Map<String, Object>) plan.payload().get("sourceConfig");
        @SuppressWarnings("unchecked")
        Map<String, Object> actual = (Map<String, Object>) source.get("resource");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> resources = (List<Map<String, Object>>) source.get("resources");
        assertThat(source).doesNotContainKey("cursor");
        assertThat(actual).doesNotContainKey("cursor").containsEntry("pagination", Map.of("type", "page", "pageSize", 50));
        assertThat(resources).allSatisfy(item -> assertThat(item).doesNotContainKey("cursor"));
        assertThat(plan.checkpointPolicy().type()).isEqualTo("none");
        assertThat(resource).containsEntry("cursor", cursor);
    }

    @Test
    void incrementalCollectionRequiresChangeCursorInsteadOfPaginationAlone() {
        SourceConnectorContext context = syncContext("incremental", Map.of("resource",
            Map.of("resourceId", "orders", "path", "/orders", "pagination", Map.of("type", "page"))));

        assertThatThrownBy(() -> connector.validate(context))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("API 增量采集需要配置响应游标字段");
    }

    @Test
    void everyIncrementalResourceMustDefineItsOwnChangeCursor() {
        SourceConnectorContext context = syncContext("incremental", Map.of("resources", List.of(
            Map.of("resourceId", "orders", "path", "/orders", "cursor", Map.of("field", "updatedAt")),
            Map.of("resourceId", "customers", "path", "/customers"))));

        assertThatThrownBy(() -> connector.buildExecutionPlan(context))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("customers");
    }

    @Test
    void normalizedIncrementalModeRetainsTheCursorAndUsesCursorCheckpoints() {
        ExecutionPlan plan = connector.buildExecutionPlan(syncContext(" INCREMENTAL ", Map.of("resource",
            Map.of("resourceId", "orders", "path", "/orders", "cursor", Map.of("field", "updatedAt")))));

        assertThat(plan.payload()).containsEntry("syncMode", "incremental");
        assertThat(plan.checkpointPolicy().type()).isEqualTo("cursor");
        assertThat(plan.checkpointPolicy().cursorField()).isEqualTo("updatedAt");
    }

    @Test
    void snapshotReplaceValidationRejectsIncrementalPaginationMultiResourceRedirectsAndMissingPolicy() {
        Map<String, Object> validPolicy = Map.of(
            "successPath", "success",
            "successValue", true,
            "codePath", "code",
            "successCode", "1000000000",
            "totalPath", "data.total"
        );
        Map<String, Object> validResource = Map.of(
            "resourceId", "budget_exec",
            "path", "/nccloud/api/pim/bi/queryData",
            "method", "POST",
            "bodyTemplate", "{}",
            "recordPath", "data.datas",
            "responsePolicy", validPolicy,
            "landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", false)
        );
        // Valid full_refresh single non-paginated snapshot passes validation
        connector.validate(syncContext("full_refresh", Map.of("resource", validResource)));

        // Incremental rejected
        Map<String, Object> incResource = new java.util.LinkedHashMap<>(validResource);
        incResource.put("cursor", Map.of("field", "ts"));
        assertThatThrownBy(() -> connector.validate(syncContext("incremental", Map.of("resource", incResource))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("快照替换仅支持单资源、无分页的全量采集");

        // Pagination rejected
        Map<String, Object> pagedResource = new java.util.LinkedHashMap<>(validResource);
        pagedResource.put("pagination", Map.of("type", "page", "pageSize", 100));
        assertThatThrownBy(() -> connector.validate(syncContext("full_refresh", Map.of("resource", pagedResource))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("快照替换仅支持单资源、无分页的全量采集");

        // Multiple resources rejected
        assertThatThrownBy(() -> connector.validate(syncContext("full_refresh", Map.of(
            "resources", List.of(validResource, Map.of("resourceId", "second", "path", "/second"))
        ))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("快照替换仅支持单资源、无分页的全量采集");

        // Redirects rejected
        assertThatThrownBy(() -> connector.validate(syncContext("full_refresh", Map.of(
            "requestPolicy", Map.of("followRedirects", true),
            "resource", validResource
        ))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不允许跟随重定向");

        // Missing responsePolicy / totalPath rejected
        Map<String, Object> noPolicyResource = new java.util.LinkedHashMap<>(validResource);
        noPolicyResource.remove("responsePolicy");
        assertThatThrownBy(() -> connector.validate(syncContext("full_refresh", Map.of("resource", noPolicyResource))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("业务成功条件、记录路径和总条数路径");
    }

    private SourceConnectorContext syncContext(String mode, Map<String, Object> source) {
        return new SourceConnectorContext(42L, "orders", UUID.randomUUID(), "api", source, mode, Map.of(), List.of());
    }

}
