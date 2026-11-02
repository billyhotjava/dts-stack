package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.DtsIngestionProperties;

import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Fixed internal endpoint, bounded request, no forwarded user or source credentials. */
@Component
public class OdsIngestionQuiescenceClient {
    private final DtsIngestionProperties properties;
    private final RestTemplate http;

    public OdsIngestionQuiescenceClient(
            DtsIngestionProperties properties, RestTemplateBuilder builder) {
        this.properties = properties;
        this.http =
                builder.setConnectTimeout(Duration.ofSeconds(3))
                        .setReadTimeout(Duration.ofSeconds(8))
                        .build();
    }

    public record Task(
            Long id,
            String name,
            String sourceType,
            String status,
            boolean scheduled,
            String dagId,
            boolean idle) {}

    public record Proof(boolean quiescent, List<Task> tasks, List<String> blockers) {}

    public Proof check(UUID model) {
        if (!properties.isEnabled()
                || properties.getBaseUrl() == null
                || properties.getServiceToken() == null) return unavailable();
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-DTS-Service", properties.getServiceName());
        headers.set("X-DTS-Service-Token", properties.getServiceToken());
        try {
            var response =
                    http.exchange(
                                    properties.getBaseUrl().replaceAll("/+$", "")
                                            + "/api/ingestion/internal/ods-maintenance/check",
                                    HttpMethod.POST,
                                    new HttpEntity<>(Map.of("modelSpecId", model), headers),
                                    Proof.class)
                            .getBody();
            if (response == null || response.tasks() == null || response.blockers() == null)
                return unavailable();
            if (response.tasks().size() > 500) return unavailable();
            return response;
        } catch (org.springframework.web.client.RestClientException failure) {
            return unavailable();
        }
    }

    private static Proof unavailable() {
        return new Proof(false, List.of(), List.of("ODS_WRITER_PROOF_UNAVAILABLE"));
    }
}
