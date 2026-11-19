package com.yuzhi.dts.dataservice.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Writes audit events to the local outbox in the dts-admin {@code /api/audit-events} wire format.
 * Never reads dts-admin; never stores token plaintext or returned data (F3/T03).
 */
@Component
public class AuditEventWriter {

    private static final Logger log = LoggerFactory.getLogger(AuditEventWriter.class);

    private final AuditOutboxRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AuditEventWriter(AuditOutboxRepository repository, ObjectMapper objectMapper, Clock clock) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /** Best effort: a failure is logged and never fails the caller's request. */
    public void record(AuditEvent event) {
        try {
            insert(event);
        } catch (JsonProcessingException | DataAccessException ex) {
            log.error(
                "event=audit_outbox_write_failed action={} target={} cause={}",
                event.action().name(),
                event.targetId(),
                ex.getClass().getSimpleName()
            );
        }
    }

    public void recordStrict(AuditEvent event) {
        try {
            insert(event);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法序列化产品授权审计记录", ex);
        }
    }

    private void insert(AuditEvent event) throws JsonProcessingException {
        Instant now = clock.instant();
        UUID id = UUID.randomUUID();
        repository.insert(id, event.action().name(), objectMapper.writeValueAsString(toPayload(event, id, now)), now);
    }

    static Map<String, Object> toPayload(AuditEvent event, UUID id, Instant now) {
        AuditActions action = event.action();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", "dataservice-" + id);
        body.put("producer", AuditActions.PRODUCER);
        body.put("sourceSystem", AuditActions.SOURCE_SYSTEM);
        body.put("occurredAt", now.toString());
        body.put("actor", event.actor());
        if (event.actorName() != null) {
            body.put("actorName", event.actorName());
        }
        if (event.actorRoles() != null && !event.actorRoles().isEmpty()) {
            body.put("actorRoles", event.actorRoles());
        }
        body.put("module", AuditActions.MODULE_KEY);
        body.put("moduleKey", AuditActions.MODULE_KEY);
        body.put("moduleName", AuditActions.MODULE_NAME);
        body.put("buttonCode", action.name());
        body.put("operationCode", action.name());
        body.put("operationName", action.displayName());
        body.put("operationType", action.operationType());
        body.put("result", event.success() ? "SUCCESS" : "FAILED");
        body.put("summary", event.summary() == null ? action.displayName() : event.summary());
        if (event.clientIp() != null) {
            body.put("clientIp", event.clientIp());
        }
        if (event.userAgent() != null) {
            body.put("clientAgent", event.userAgent().length() > 256 ? event.userAgent().substring(0, 256) : event.userAgent());
        }
        if (event.requestUri() != null) {
            body.put("requestUri", event.requestUri());
        }
        if (event.httpMethod() != null) {
            body.put("httpMethod", event.httpMethod());
        }
        if (event.targetId() != null) {
            body.put("targetTable", AuditActions.TARGET_TABLE);
            body.put("targetIds", List.of(event.targetId()));
        }
        if (event.details() != null && !event.details().isEmpty()) {
            body.put("details", event.details());
        }
        return body;
    }

    public record AuditEvent(
        AuditActions action,
        String actor,
        String actorName,
        List<String> actorRoles,
        boolean success,
        String summary,
        String clientIp,
        String userAgent,
        String requestUri,
        String httpMethod,
        String targetId,
        Map<String, Object> details
    ) {}
}
