package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ApiRequestReplayPolicyTest {

    @Test
    void everyResourceMustBeReplayableAndResourceOverridesTakePrecedence() {
        assertThat(key(Map.of(), List.of(Map.of("method", "HEAD"), Map.of("path", "/default-get")))).isEqualTo("read-only");
        assertThat(key(Map.of(), List.of(Map.of("method", "GET"), Map.of("method", "POST")))).isNull();
        var headers = Map.of("Idempotency-Key", "stable");
        assertThat(key(headers, List.of(Map.of("method", "POST")))).startsWith("sha256:");
        assertThat(key(headers, List.of(Map.of("method", "POST", "headers", Map.of("idempotency-key", " "))))).isNull();
        assertThat(key(Map.of(), List.of(Map.of("method", "PATCH", "headers", headers)))).startsWith("sha256:");
        assertThat(ApiRequestReplayPolicy.retryAllowed(Map.of("method", "DELETE", "retryPolicy", Map.of("idempotent", false)),
            Map.of("retryPolicy", Map.of("idempotent", true)))).isFalse();
    }

    private String key(Map<String, String> headers, List<Map<String, Object>> resources) {
        return ApiRequestReplayPolicy.planKey(new ExecutionPlan("api-http", "api", null, null,
            Map.of("sourceConfig", Map.of("resources", resources, "defaultHeaders", headers)), List.of(), null, Map.of()));
    }
}
