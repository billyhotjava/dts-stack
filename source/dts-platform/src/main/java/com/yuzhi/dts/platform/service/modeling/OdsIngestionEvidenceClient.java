package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.DtsIngestionProperties;

import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.List;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.UUID;

/**
 * Fixed service-only pull; no execution configuration, credentials, or business rows leave
 * ingestion.
 */
@Component
public class OdsIngestionEvidenceClient {
    private final DtsIngestionProperties properties;
    private final RestTemplate http;

    public OdsIngestionEvidenceClient(
            DtsIngestionProperties properties, RestTemplateBuilder builder) {
        this.properties = properties;
        http =
                builder.setConnectTimeout(Duration.ofSeconds(3))
                        .setReadTimeout(Duration.ofSeconds(8))
                        .build();
    }

    public record Evidence(
            boolean found,
            Long executionId,
            Long revisionId,
            String effectiveChecksum,
            Instant completedAt,
            Long rowsWritten,
            ModelIngestionTargetService.Target target) {}

    public record ObservationScope(UUID scopeId, UUID modelSpecId, String environment, JsonNode physicalTarget) {}

    /** Returns one explicit observation per scope, including scopes with no task or execution. */
    public String observations(List<ObservationScope> scopes) {
        if (scopes.isEmpty()) return "[]";
        if (scopes.size() > 500) throw new IllegalArgumentException("ODS observation window exceeds 500");
        if (!properties.isEnabled() || properties.getBaseUrl() == null || properties.getServiceToken() == null)
            throw new org.springframework.web.client.RestClientException("ODS observations are not configured");
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-DTS-Service", properties.getServiceName());
        headers.set("X-DTS-Service-Token", properties.getServiceToken());
        JsonNode response = http.exchange(properties.getBaseUrl().replaceAll("/+$", "")
            + "/api/ingestion/internal/ods-maintenance/observations", HttpMethod.POST,
            new HttpEntity<>(Map.of("scopes",scopes),headers), JsonNode.class).getBody();
        if (response == null || !response.isArray() || response.size() != scopes.size())
            throw new org.springframework.web.client.RestClientException("Incomplete ODS observations");
        var expected = scopes.stream().map(scope -> scope.scopeId().toString()).collect(java.util.stream.Collectors.toSet());
        var seen = new java.util.HashSet<String>();
        for (JsonNode row : response) {
            String id = row.path("scopeId").asText();
            if (!expected.contains(id) || !seen.add(id) || !row.has("task") || !row.has("latest") || !row.has("physical"))
                throw new org.springframework.web.client.RestClientException("Invalid ODS observations");
        }
        return response.toString();
    }

    public record TargetUsage(String tableName, String department, long tasks, String version, List<String> taskIds, boolean sourceManaged, String taskName, List<String> columns) {}

    public List<TargetUsage> sourceMaintainers(UUID dataSourceId, String schema, List<String> tables) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-DTS-Service", properties.getServiceName());
        headers.set("X-DTS-Service-Token", properties.getServiceToken());
        if (!properties.isEnabled() || properties.getBaseUrl() == null || properties.getServiceToken() == null)
            throw new IllegalStateException("ODS_TARGET_USAGE_UNAVAILABLE：无法核对接入维护方");
        var response = http.exchange(properties.getBaseUrl().replaceAll("/+$", "")
                + "/api/ingestion/internal/ods-maintenance/source-maintainers", HttpMethod.POST,
            new HttpEntity<>(Map.of("dataSourceId", dataSourceId, "schema", schema, "tables", tables), headers),
            TargetUsage[].class).getBody();
        if (response == null) throw new IllegalStateException("ODS_TARGET_USAGE_UNAVAILABLE：缺少维护方查询结果");
        return List.of(response);
    }

    /**
     * Physical-table-based writer & committed-batch lookup for pre-run ODS readiness checks (F3/S16/T02).
     * Queries ingestion by (dataSourceId, schema, tables) without modelTarget binding.
     */
    public List<TargetUsage> queryPhysicalTableWriters(UUID dataSourceId, String schema, List<String> tables) {
        if (dataSourceId == null || tables == null || tables.isEmpty()) {
            return List.of();
        }
        String effectiveSchema = (schema == null || schema.isBlank()) ? "public" : schema.trim().toLowerCase(java.util.Locale.ROOT);
        return sourceMaintainers(dataSourceId, effectiveSchema, tables);
    }

    public Evidence latest(UUID model, UUID version, Long oid) {
        if (!properties.isEnabled()
                || properties.getBaseUrl() == null
                || properties.getServiceToken() == null) return null;
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-DTS-Service", properties.getServiceName());
        headers.set("X-DTS-Service-Token", properties.getServiceToken());
        try {
            return http.exchange(
                            properties.getBaseUrl().replaceAll("/+$", "")
                                    + "/api/ingestion/internal/ods-maintenance/readiness",
                            HttpMethod.POST,
                            new HttpEntity<>(
                                    Map.of(
                                            "modelSpecId",
                                            model,
                                            "physicalVersion",
                                            version,
                                            "objectId",
                                            oid),
                                    headers),
                            Evidence.class)
                    .getBody();
        } catch (org.springframework.web.client.RestClientException failure) {
            return null;
        }
    }
}
