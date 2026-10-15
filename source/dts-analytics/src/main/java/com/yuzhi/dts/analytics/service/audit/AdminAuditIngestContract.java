package com.yuzhi.dts.analytics.service.audit;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Producer side of the dts-admin {@code POST /api/audit-events} ingest contract (S10DC-178).
 *
 * <p>dts-admin {@code AuditIngestIdempotencyService} rejects any event without an {@code eventId}
 * (HTTP 400, logged as {@code eventId=missing}); the analytics producers historically omitted it,
 * so every analytics audit event was silently lost. Every analytics producer now goes through
 * {@link #stamp(Map)} + {@link #validate(Map)} before an event is written to the durable outbox, and
 * {@code AdminAuditIngestContractTest} (analytics) / {@code AuditIngestAnalyticsProducerContractTest}
 * (admin) pin the wire shape on both sides with shared fixtures under
 * {@code dts-analytics/src/test/resources/contracts/admin-audit-ingest/}.
 */
public final class AdminAuditIngestContract {

    /** Authenticated producer name dts-admin resolves from {@code X-DTS-Service}. */
    public static final String PRODUCER = "dts-analytics";
    public static final String SOURCE_SYSTEM = "analytics";
    /** dts-admin {@code AuditIngestFingerprint} limit. */
    public static final int MAX_EVENT_ID_LENGTH = 128;

    /**
     * Fields every analytics audit event must carry. {@code eventId} is hard-required by dts-admin;
     * the rest are required so the admin catalog can classify the event instead of filing it under
     * an unclassified/generic bucket.
     */
    public static final List<String> REQUIRED_FIELDS = List.of(
        "eventId",
        "producer",
        "sourceSystem",
        "occurredAt",
        "actor",
        "module",
        "buttonCode",
        "operationCode",
        "operationName",
        "result"
    );

    private AdminAuditIngestContract() {}

    /** Adds the transport identity fields (eventId, producer, sourceSystem, occurredAt) when absent. */
    public static Map<String, Object> stamp(Map<String, Object> body) {
        Map<String, Object> stamped = new LinkedHashMap<>();
        stamped.put("eventId", text(body == null ? null : body.get("eventId")) != null
            ? text(body.get("eventId"))
            : newEventId());
        stamped.put("producer", PRODUCER);
        stamped.put("sourceSystem", SOURCE_SYSTEM);
        if (body != null) {
            body.forEach((key, value) -> {
                if (key != null && value != null && !stamped.containsKey(key)) {
                    stamped.put(key, value);
                }
            });
        }
        if (text(stamped.get("occurredAt")) == null) {
            stamped.put("occurredAt", Instant.now().toString());
        }
        if (text(stamped.get("operationName")) == null) {
            String fallback = firstText(stamped.get("summary"), stamped.get("action"), stamped.get("operationCode"));
            if (fallback != null) {
                stamped.put("operationName", fallback);
            }
        }
        return stamped;
    }

    /** Throws {@link IllegalArgumentException} naming every contract violation. */
    public static void validate(Map<String, Object> body) {
        List<String> violations = violations(body);
        if (!violations.isEmpty()) {
            throw new IllegalArgumentException("analytics audit event violates dts-admin ingest contract: " + violations);
        }
    }

    public static List<String> violations(Map<String, Object> body) {
        List<String> violations = new ArrayList<>();
        if (body == null) {
            violations.add("body:missing");
            return violations;
        }
        for (String field : REQUIRED_FIELDS) {
            if (text(body.get(field)) == null) {
                violations.add(field + ":missing");
            }
        }
        String eventId = text(body.get("eventId"));
        if (eventId != null && eventId.length() > MAX_EVENT_ID_LENGTH) {
            violations.add("eventId:too-long");
        }
        if (text(body.get("producer")) != null && !PRODUCER.equals(text(body.get("producer")))) {
            violations.add("producer:unexpected");
        }
        if (text(body.get("sourceSystem")) != null && !SOURCE_SYSTEM.equals(text(body.get("sourceSystem")))) {
            violations.add("sourceSystem:unexpected");
        }
        String occurredAt = text(body.get("occurredAt"));
        if (occurredAt != null) {
            try {
                Instant.parse(occurredAt);
            } catch (DateTimeParseException ex) {
                violations.add("occurredAt:not-iso8601");
            }
        }
        return violations;
    }

    public static String newEventId() {
        return "analytics-" + UUID.randomUUID();
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            String text = text(value);
            if (text != null) {
                return text;
            }
        }
        return null;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }
}
