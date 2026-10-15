package com.yuzhi.dts.analytics.service.audit;

import com.yuzhi.dts.analytics.config.DtsAdminProperties;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * Narrow adapter for dts-admin {@code POST /api/audit-events}. Classifies every response so the
 * outbox dispatcher can decide between "delivered", "retry later" and "dead-letter for review"
 * instead of logging a WARN and dropping the event (S10DC-178).
 */
@Component
public class AdminAuditIngestClient {

    private final DtsAdminProperties adminProperties;
    private final RestTemplate restTemplate;
    private final URI endpoint;

    public AdminAuditIngestClient(DtsAdminProperties adminProperties, RestTemplateBuilder restTemplateBuilder) {
        this.adminProperties = adminProperties;
        this.restTemplate = restTemplateBuilder
            .setConnectTimeout(Duration.ofSeconds(3))
            .setReadTimeout(Duration.ofSeconds(10))
            .build();
        this.endpoint = resolveEndpoint(adminProperties);
    }

    public boolean isEnabled() {
        return endpoint != null;
    }

    public URI endpoint() {
        return endpoint;
    }

    @SuppressWarnings("rawtypes")
    public SubmissionResult submit(String eventId, Map<String, Object> body) {
        if (endpoint == null) {
            return SubmissionResult.retryable("ADMIN_ENDPOINT_NOT_CONFIGURED");
        }
        try {
            ResponseEntity<Map> response = restTemplate.postForEntity(
                endpoint,
                new HttpEntity<>(body, AdminAuditHttpHeadersFactory.build(adminProperties)),
                Map.class
            );
            Map<?, ?> responseBody = response.getBody();
            String status = responseBody == null || responseBody.get("status") == null
                ? null
                : String.valueOf(responseBody.get("status"));
            String acknowledged = responseBody == null || responseBody.get("eventId") == null
                ? null
                : String.valueOf(responseBody.get("eventId"));
            if (acknowledged != null && !acknowledged.equals(eventId)) {
                return SubmissionResult.retryable("ACK_EVENT_ID_MISMATCH");
            }
            int code = response.getStatusCode().value();
            if (code == 201 || "RECORDED".equalsIgnoreCase(status)) {
                return SubmissionResult.recorded();
            }
            if ("DUPLICATE".equalsIgnoreCase(status)) {
                return SubmissionResult.duplicate();
            }
            if (response.getStatusCode().is2xxSuccessful()) {
                return SubmissionResult.recorded();
            }
            return SubmissionResult.retryable("HTTP_" + code);
        } catch (HttpStatusCodeException ex) {
            int code = ex.getStatusCode().value();
            if (code == 409) {
                return SubmissionResult.permanent("IDEMPOTENCY_CONFLICT");
            }
            if (code == 400 || code == 404 || code == 405 || code == 413 || code == 415 || code == 422) {
                // Contract / actor rejections never succeed on blind retry; dead-letter them so they stay
                // durable and visible for an operator replay after the cause is fixed.
                return SubmissionResult.permanent("HTTP_" + code);
            }
            // 401/403 (token rotation), 408/429 and 5xx are recoverable without changing the event.
            return SubmissionResult.retryable("HTTP_" + code);
        } catch (RestClientException ex) {
            return SubmissionResult.retryable("TRANSPORT_" + ex.getClass().getSimpleName());
        }
    }

    static URI resolveEndpoint(DtsAdminProperties properties) {
        if (properties == null || !properties.isEnabled() || !StringUtils.hasText(properties.getBaseUrl())) {
            return null;
        }
        String base = properties.getBaseUrl().trim().replaceAll("/+$", "");
        String apiPath = StringUtils.hasText(properties.getApiPath())
            ? "/" + properties.getApiPath().trim().replaceAll("^/+", "").replaceAll("/+$", "")
            : "/api";
        if ("/".equals(apiPath)) {
            apiPath = "";
        }
        return URI.create(base + apiPath + "/audit-events");
    }

    public enum Outcome {
        RECORDED,
        DUPLICATE,
        RETRYABLE,
        PERMANENT,
    }

    public record SubmissionResult(Outcome outcome, String errorCode) {
        public boolean delivered() {
            return outcome == Outcome.RECORDED || outcome == Outcome.DUPLICATE;
        }

        static SubmissionResult recorded() {
            return new SubmissionResult(Outcome.RECORDED, null);
        }

        static SubmissionResult duplicate() {
            return new SubmissionResult(Outcome.DUPLICATE, null);
        }

        static SubmissionResult retryable(String errorCode) {
            return new SubmissionResult(Outcome.RETRYABLE, errorCode);
        }

        static SubmissionResult permanent(String errorCode) {
            return new SubmissionResult(Outcome.PERMANENT, errorCode);
        }
    }
}
