package com.yuzhi.dts.analytics.service.audit;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Fallback audit producer for analytics API calls (request filter + governed analysis queries).
 *
 * <p>S10DC-178: events used to be POSTed fire-and-forget without an {@code eventId}; dts-admin
 * rejected every one of them (400, {@code eventId=missing}) and the failure was only logged at WARN.
 * Events are now stamped per {@link AdminAuditIngestContract} and handed to the durable
 * {@link AnalyticsAuditOutboxService}, which retries until dts-admin acknowledges.
 */
@Service
public class AnalyticsAuditForwarderService {

    static final String OUTBOX_SOURCE = "fallback";

    private final AnalyticsAuditOutboxService outbox;

    public AnalyticsAuditForwarderService(AnalyticsAuditOutboxService outbox) {
        this.outbox = outbox;
    }

    @Async
    public void record(AnalyticsAuditEvent event) {
        if (event == null || !StringUtils.hasText(event.actor())) {
            return;
        }
        outbox.enqueue(OUTBOX_SOURCE, toIngestBody(event, Instant.now()));
    }

    /** Wire payload for dts-admin {@code /api/audit-events}; pinned by the shared contract fixtures. */
    static Map<String, Object> toIngestBody(AnalyticsAuditEvent event, Instant occurredAt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", AdminAuditIngestContract.newEventId());
        body.put("producer", AdminAuditIngestContract.PRODUCER);
        body.put("sourceSystem", AdminAuditIngestContract.SOURCE_SYSTEM);
        body.put("occurredAt", occurredAt.toString());
        body.put("actor", event.actor());
        if (StringUtils.hasText(event.actorName())) {
            body.put("actorName", event.actorName());
        }
        body.put("module", event.module());
        String actionCode = StringUtils.hasText(event.actionCode()) ? event.actionCode() : fallbackActionCode(event);
        body.put("buttonCode", actionCode);
        body.put("operationCode", actionCode);
        body.put("operationName", event.action());
        body.put("summary", event.action());
        body.put("action", event.action());
        body.put("operationType", event.operationType());
        body.put("operationTypeCode", event.operationType());
        body.put("resourceType", event.resourceType());
        if (StringUtils.hasText(event.resourceId())) {
            body.put("resourceId", event.resourceId());
            body.put("targetIds", List.of(event.resourceId()));
        }
        body.put("targetTable", event.resourceType());
        body.put("result", event.result());
        body.put("httpMethod", event.httpMethod());
        body.put("requestUri", event.requestUri());
        if (StringUtils.hasText(event.clientIp())) {
            body.put("clientIp", event.clientIp());
        }
        if (StringUtils.hasText(event.clientAgent())) {
            body.put("clientAgent", event.clientAgent());
        }
        if (event.latencyMs() != null) {
            body.put("latencyMs", event.latencyMs());
        }
        if (StringUtils.hasText(event.targetIp())) {
            body.put("targetIp", event.targetIp());
        }
        if (StringUtils.hasText(event.affectedFeature())) {
            body.put("affectedFeature", event.affectedFeature());
        }
        if (StringUtils.hasText(event.errorReason())) {
            body.put("errorReason", event.errorReason());
        }
        if (event.httpStatus() != null) {
            body.put("httpStatus", event.httpStatus());
        }
        body.values().removeIf(java.util.Objects::isNull);
        return body;
    }

    private static String fallbackActionCode(AnalyticsAuditEvent event) {
        String type = StringUtils.hasText(event.operationType()) ? event.operationType() : "OPERATE";
        return "ANALYTICS_" + type.trim().toUpperCase(java.util.Locale.ROOT);
    }

    public record AnalyticsAuditEvent(
        String actor,
        String actorName,
        String module,
        String actionCode,
        String action,
        String operationType,
        String resourceType,
        String resourceId,
        String result,
        String httpMethod,
        String requestUri,
        String clientIp,
        String clientAgent,
        Integer latencyMs,
        String targetIp,
        String affectedFeature,
        String errorReason,
        Integer httpStatus
    ) {
        public AnalyticsAuditEvent(
            String actor,
            String actorName,
            String module,
            String actionCode,
            String action,
            String operationType,
            String resourceType,
            String resourceId,
            String result,
            String httpMethod,
            String requestUri,
            String clientIp,
            String clientAgent,
            Integer latencyMs
        ) {
            this(
                actor,
                actorName,
                module,
                actionCode,
                action,
                operationType,
                resourceType,
                resourceId,
                result,
                httpMethod,
                requestUri,
                clientIp,
                clientAgent,
                latencyMs,
                null,
                null,
                null,
                null
            );
        }
    }
}
