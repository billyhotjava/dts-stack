package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.DtsIngestionProperties;

import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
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
