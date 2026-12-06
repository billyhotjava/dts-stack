package com.yuzhi.dts.ingestion.service.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.IngestionAdminAuditProperties;
import com.yuzhi.dts.ingestion.domain.IngestionHttpAuditOutboxEvent;
import com.yuzhi.dts.ingestion.repository.IngestionHttpAuditOutboxRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class IngestionHttpAuditForwarderService {

    private static final Logger log = LoggerFactory.getLogger(IngestionHttpAuditForwarderService.class);
    static final String PRODUCER = "dts-ingestion";
    static final String SOURCE_SYSTEM = "ingestion";
    static final String STATUS_PENDING = "PENDING";

    private final IngestionAdminAuditProperties properties;
    private final IngestionHttpAuditOutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;

    public IngestionHttpAuditForwarderService(
        IngestionAdminAuditProperties properties,
        IngestionHttpAuditOutboxRepository outboxRepository,
        ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
    }

    public boolean isEnabled() {
        return properties != null && properties.isConfigured();
    }

    @Async
    public void record(IngestionHttpAuditEvent event) {
        enqueue(event);
    }

    public boolean enqueue(IngestionHttpAuditEvent event) {
        if (event == null || !isEnabled()) {
            return false;
        }
        String actor = StringUtils.hasText(event.actor()) ? event.actor().trim() : null;
        if (actor == null) {
            return false;
        }
        Instant now = Instant.now();
        Map<String, Object> body = toIngestBody(event, now);
        String eventId = String.valueOf(body.get("eventId"));
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize ingestion HTTP audit event {}: {}", eventId, ex.getMessage());
            return false;
        }
        IngestionHttpAuditOutboxEvent row = new IngestionHttpAuditOutboxEvent();
        row.setId(UUID.randomUUID());
        row.setEventId(eventId);
        row.setPayloadJson(payloadJson);
        row.setStatus(STATUS_PENDING);
        row.setAttempts(0);
        row.setNextAttemptAt(now);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        outboxRepository.save(row);
        return true;
    }

    public static Map<String, Object> toIngestBody(IngestionHttpAuditEvent event, Instant occurredAt) {
        Instant timestamp = occurredAt != null ? occurredAt : Instant.now();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", "ingestion-" + UUID.randomUUID());
        body.put("producer", PRODUCER);
        body.put("sourceSystem", SOURCE_SYSTEM);
        body.put("occurredAt", timestamp.toString());
        body.put("actor", event.actor());
        if (StringUtils.hasText(event.actorName())) {
            body.put("actorName", event.actorName());
        }
        if (event.actorRoles() != null && !event.actorRoles().isEmpty()) {
            body.put("actorRoles", event.actorRoles());
        }
        body.put("module", StringUtils.hasText(event.module()) ? event.module() : "ingestion.general");
        body.put("moduleKey", StringUtils.hasText(event.module()) ? event.module() : "ingestion.general");
        body.put("moduleName", "数据接入");
        String actionCode = StringUtils.hasText(event.actionCode()) ? event.actionCode() : "INGESTION_API_REQUEST";
        body.put("buttonCode", actionCode);
        body.put("operationCode", actionCode);
        body.put("operationName", event.action());
        body.put("summary", event.action());
        body.put("action", event.action());
        body.put("operationType", event.operationType());
        body.put("operationTypeCode", event.operationType());
        body.put("resourceType", event.resourceType());
        body.put("targetTable", event.resourceType());
        if (StringUtils.hasText(event.resourceId())) {
            body.put("resourceId", event.resourceId());
            body.put("targetIds", List.of(event.resourceId()));
        }
        body.put("result", StringUtils.hasText(event.result()) ? event.result() : "SUCCESS");
        body.put("httpMethod", event.httpMethod());
        body.put("requestUri", event.requestUri());
        if (StringUtils.hasText(event.clientIp())) {
            body.put("clientIp", event.clientIp());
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
        if (StringUtils.hasText(event.clientAgent())) {
            body.put("clientAgent", event.clientAgent());
        }
        if (event.durationMs() != null) {
            body.put("durationMs", event.durationMs());
        }
        body.values().removeIf(Objects::isNull);
        return body;
    }

    public record IngestionHttpAuditEvent(
        String actor,
        String actorName,
        List<String> actorRoles,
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
        String targetIp,
        String affectedFeature,
        String errorReason,
        Integer httpStatus,
        String clientAgent,
        Long durationMs
    ) {}
}
