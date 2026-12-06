package com.yuzhi.dts.ingestion.service.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.IngestionAdminAuditProperties;
import com.yuzhi.dts.ingestion.domain.IngestionHttpAuditOutboxEvent;
import com.yuzhi.dts.ingestion.repository.IngestionHttpAuditOutboxRepository;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

@Service
public class IngestionHttpAuditDispatcher {

    private static final Logger log = LoggerFactory.getLogger(IngestionHttpAuditDispatcher.class);
    private static final List<String> DUE_STATUSES = List.of("PENDING", "RETRY");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final IngestionAdminAuditProperties properties;
    private final IngestionHttpAuditOutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;

    public IngestionHttpAuditDispatcher(
        IngestionAdminAuditProperties properties,
        IngestionHttpAuditOutboxRepository outboxRepository,
        ObjectMapper objectMapper,
        RestTemplateBuilder restTemplateBuilder
    ) {
        this.properties = properties;
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplateBuilder
            .setConnectTimeout(Duration.ofSeconds(5))
            .setReadTimeout(Duration.ofSeconds(15))
            .build();
    }

    @Scheduled(fixedDelayString = "${dts.admin.dispatch-interval-ms:5000}")
    public void dispatchPending() {
        if (properties == null || !properties.isConfigured()) {
            return;
        }
        int batchSize = Math.max(1, Math.min(properties.getBatchSize(), 100));
        Instant now = Instant.now();
        List<IngestionHttpAuditOutboxEvent> due = outboxRepository.findByStatusInAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
            DUE_STATUSES,
            now,
            PageRequest.of(0, batchSize)
        );
        for (IngestionHttpAuditOutboxEvent row : due) {
            dispatchOne(row);
        }
    }

    void dispatchOne(IngestionHttpAuditOutboxEvent row) {
        if (row == null || properties == null || !properties.isConfigured()) {
            return;
        }
        Instant now = Instant.now();
        int nextAttempt = row.getAttempts() + 1;
        row.setAttempts(nextAttempt);
        row.setUpdatedAt(now);
        try {
            Map<String, Object> body = objectMapper.readValue(row.getPayloadJson(), MAP_TYPE);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            String serviceName = StringUtils.hasText(properties.getServiceName())
                ? properties.getServiceName().trim()
                : "dts-ingestion";
            headers.set("X-DTS-Service", serviceName);
            headers.set("X-DTS-Service-Token", stripBearerPrefix(properties.getServiceToken().trim()));
            ResponseEntity<Map> response = restTemplate.postForEntity(
                buildEndpoint(properties.getBaseUrl(), properties.getApiPath()),
                new HttpEntity<>(body, headers),
                Map.class
            );
            Map<?, ?> responseBody = response.getBody();
            String acknowledged = responseBody == null || responseBody.get("eventId") == null
                ? null
                : String.valueOf(responseBody.get("eventId"));
            String ackStatus = responseBody == null || responseBody.get("status") == null
                ? null
                : String.valueOf(responseBody.get("status"));
            if (
                row.getEventId().equals(acknowledged) &&
                ((response.getStatusCode().value() == 201 && "RECORDED".equalsIgnoreCase(ackStatus)) ||
                    (response.getStatusCode().value() == 200 && "DUPLICATE".equalsIgnoreCase(ackStatus)))
            ) {
                row.setStatus("SENT");
                row.setSentAt(now);
                row.setLastError(null);
                outboxRepository.save(row);
                return;
            }
            markRetryOrDead(row, nextAttempt, now, "UNEXPECTED_ACK_" + response.getStatusCode().value(), false);
        } catch (HttpStatusCodeException ex) {
            int code = ex.getStatusCode().value();
            boolean permanent = code == 400 || code == 404 || code == 405 || code == 409 || code == 422;
            markRetryOrDead(row, nextAttempt, now, "HTTP_" + code, permanent);
        } catch (RestClientException ex) {
            markRetryOrDead(row, nextAttempt, now, "TRANSPORT_FAILURE", false);
        } catch (Exception ex) {
            log.warn("Invalid ingestion HTTP audit payload for event {}: {}", row.getEventId(), ex.getMessage());
            markRetryOrDead(row, nextAttempt, now, "INVALID_PAYLOAD", true);
        }
    }

    private void markRetryOrDead(
        IngestionHttpAuditOutboxEvent row,
        int attempts,
        Instant now,
        String errorCode,
        boolean permanent
    ) {
        int maxAttempts = Math.max(1, properties.getMaxAttempts());
        if (permanent || attempts >= maxAttempts) {
            row.setStatus("DEAD");
        } else {
            long delaySeconds = Math.min(300L, 5L << Math.min(Math.max(attempts - 1, 0), 6));
            row.setStatus("RETRY");
            row.setNextAttemptAt(now.plusSeconds(delaySeconds));
        }
        row.setLastError(errorCode);
        outboxRepository.save(row);
    }

    private URI buildEndpoint(String baseUrl, String apiPath) {
        String base = baseUrl.trim().replaceAll("/+$", "");
        String path = StringUtils.hasText(apiPath)
            ? "/" + apiPath.trim().replaceAll("^/+", "").replaceAll("/+$", "")
            : "";
        return URI.create(base + path + "/audit-events");
    }

    private String stripBearerPrefix(String token) {
        return token.regionMatches(true, 0, "Bearer ", 0, "Bearer ".length())
            ? token.substring("Bearer ".length()).trim()
            : token;
    }
}
