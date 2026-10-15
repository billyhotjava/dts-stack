package com.yuzhi.dts.analytics.service.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsAuditOutboxEvent;
import com.yuzhi.dts.analytics.repository.AnalyticsAuditOutboxRepository;
import com.yuzhi.dts.analytics.service.audit.AdminAuditIngestClient.SubmissionResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * Durable delivery of analytics audit events to dts-admin (S10DC-178).
 *
 * <p>Producers ({@link AnalyticsAuditForwarderService}, {@code ScreenAuditService},
 * {@code SemanticAuditService}) call {@link #enqueue(String, Map)}; the event is stamped with the
 * admin ingest contract fields (eventId/producer/...), validated and written to
 * {@code analytics_audit_outbox} in its own transaction. {@link #dispatchPending()} redelivers with
 * exponential backoff until dts-admin acknowledges (201 RECORDED / 200 DUPLICATE — admin dedupes on
 * eventId, so at-least-once delivery is safe). Permanent rejections become DEAD rows that stay in
 * the table for review and replay; nothing is dropped silently. Failures are logged at ERROR with
 * counts and exported as {@code analytics.audit.outbox.*} metrics.
 */
@Service
public class AnalyticsAuditOutboxService {

    private static final Logger LOG = LoggerFactory.getLogger(AnalyticsAuditOutboxService.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final List<String> DELIVERABLE = List.of(
        AnalyticsAuditOutboxEvent.STATUS_PENDING,
        AnalyticsAuditOutboxEvent.STATUS_RETRY
    );
    static final int ERROR_LOG_ATTEMPT_THRESHOLD = 5;
    static final int RETENTION_DAYS = 30;
    private static final int MAX_BATCHES_PER_CYCLE = 10;

    private final AnalyticsAuditOutboxRepository outbox;
    private final AdminAuditIngestClient client;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final TransactionOperations requiresNew;
    private final Clock clock;

    private final AtomicLong pendingBacklog = new AtomicLong();
    private final AtomicLong retryBacklog = new AtomicLong();
    private final AtomicLong deadBacklog = new AtomicLong();
    private final AtomicLong oldestUndeliveredAgeSeconds = new AtomicLong();
    private final AtomicLong enqueueFailures = new AtomicLong();

    @Autowired
    public AnalyticsAuditOutboxService(
        AnalyticsAuditOutboxRepository outbox,
        AdminAuditIngestClient client,
        ObjectMapper objectMapper,
        MeterRegistry meterRegistry,
        PlatformTransactionManager transactionManager
    ) {
        this(outbox, client, objectMapper, meterRegistry, requiresNew(transactionManager), Clock.systemUTC());
    }

    AnalyticsAuditOutboxService(
        AnalyticsAuditOutboxRepository outbox,
        AdminAuditIngestClient client,
        ObjectMapper objectMapper,
        MeterRegistry meterRegistry,
        TransactionOperations requiresNew,
        Clock clock
    ) {
        this.outbox = outbox;
        this.client = client;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.requiresNew = requiresNew;
        this.clock = clock;
        registerGauge("pending", pendingBacklog);
        registerGauge("retry", retryBacklog);
        registerGauge("dead", deadBacklog);
        Gauge.builder("analytics.audit.outbox.oldest.age.seconds", oldestUndeliveredAgeSeconds, AtomicLong::get)
            .description("Age of the oldest analytics audit event not yet acknowledged by dts-admin")
            .register(meterRegistry);
        if (!client.isEnabled()) {
            LOG.warn("dts-admin audit ingest endpoint is not configured; analytics audit events will not be recorded centrally");
        }
    }

    /**
     * Persists one audit event for guaranteed delivery. Never throws: audit must not break the
     * business call, but a failure here is logged at ERROR and counted.
     *
     * @param source producer component tag (fallback / screen / semantic)
     * @return the eventId when the event was stored
     */
    public Optional<String> enqueue(String source, Map<String, Object> body) {
        if (!client.isEnabled() || body == null) {
            return Optional.empty();
        }
        String tag = StringUtils.hasText(source) ? source : "unknown";
        Map<String, Object> stamped = null;
        try {
            stamped = AdminAuditIngestContract.stamp(body);
            AdminAuditIngestContract.validate(stamped);
            String payloadJson = objectMapper.writeValueAsString(stamped);
            Map<String, Object> event = stamped;
            String eventId = String.valueOf(event.get("eventId"));
            requiresNew.executeWithoutResult(status -> {
                if (outbox.findByEventId(eventId).isPresent()) {
                    return;
                }
                AnalyticsAuditOutboxEvent row = new AnalyticsAuditOutboxEvent();
                row.setEventId(eventId);
                row.setAction(truncate(firstText(event.get("action"), event.get("operationCode")), 128));
                row.setActor(truncate(firstText(event.get("actor")), 255));
                row.setPayloadJson(payloadJson);
                row.setStatus(AnalyticsAuditOutboxEvent.STATUS_PENDING);
                row.setAttempts(0);
                row.setNextAttemptAt(clock.instant());
                row.setCreatedAt(clock.instant());
                outbox.save(row);
            });
            counter("analytics.audit.outbox.enqueued", "source", tag).increment();
            return Optional.of(eventId);
        } catch (Exception failure) {
            long total = enqueueFailures.incrementAndGet();
            counter("analytics.audit.outbox.enqueue.failed", "source", tag, "reason", failure.getClass().getSimpleName())
                .increment();
            Map<String, Object> view = stamped != null ? stamped : body;
            LOG.error(
                "Analytics audit event could not be persisted for delivery source={} eventId={} action={} actor={} totalEnqueueFailures={} cause={}",
                tag,
                view.get("eventId"),
                firstText(view.get("action"), view.get("operationCode")),
                view.get("actor"),
                total,
                safeMessage(failure)
            );
            return Optional.empty();
        }
    }

    @Scheduled(
        fixedDelayString = "${analytics.audit-outbox.dispatch-delay-ms:2000}",
        initialDelayString = "${analytics.audit-outbox.initial-delay-ms:15000}"
    )
    public void dispatchPending() {
        if (!client.isEnabled()) {
            return;
        }
        for (int batch = 0; batch < MAX_BATCHES_PER_CYCLE; batch++) {
            List<AnalyticsAuditOutboxEvent> due;
            try {
                due = outbox.findTop50ByStatusInAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(DELIVERABLE, clock.instant());
            } catch (RuntimeException failure) {
                LOG.error("Analytics audit outbox could not be read; delivery deferred: {}", safeMessage(failure));
                return;
            }
            if (due.isEmpty()) {
                return;
            }
            for (AnalyticsAuditOutboxEvent event : due) {
                try {
                    deliver(event);
                } catch (RuntimeException failure) {
                    LOG.error(
                        "Analytics audit outbox state update failed eventId={}; it will be redelivered: {}",
                        event.getEventId(),
                        safeMessage(failure)
                    );
                    return;
                }
            }
            if (due.size() < 50) {
                return;
            }
        }
    }

    /** Delivers one outbox row and records the outcome. Package-visible for tests. */
    String deliver(AnalyticsAuditOutboxEvent event) {
        Instant now = clock.instant();
        int attempts = event.getAttempts() + 1;
        event.setAttempts(attempts);
        Map<String, Object> body;
        try {
            body = objectMapper.readValue(event.getPayloadJson(), MAP_TYPE);
        } catch (Exception malformed) {
            return markDead(event, "PAYLOAD_MALFORMED");
        }
        SubmissionResult result = client.submit(event.getEventId(), body);
        if (result.delivered()) {
            event.setStatus(AnalyticsAuditOutboxEvent.STATUS_SENT);
            event.setSentAt(now);
            event.setLastError(null);
            outbox.save(event);
            counter("analytics.audit.outbox.delivered", "outcome", result.outcome().name().toLowerCase(java.util.Locale.ROOT)).increment();
            if (attempts > 1) {
                LOG.info(
                    "Analytics audit event delivered after retry eventId={} action={} attempts={}",
                    event.getEventId(),
                    event.getAction(),
                    attempts
                );
            }
            return AnalyticsAuditOutboxEvent.STATUS_SENT;
        }
        if (result.outcome() == AdminAuditIngestClient.Outcome.PERMANENT) {
            return markDead(event, result.errorCode());
        }
        Duration delay = backoff(attempts);
        event.setStatus(AnalyticsAuditOutboxEvent.STATUS_RETRY);
        event.setLastError(result.errorCode());
        event.setNextAttemptAt(now.plus(delay));
        outbox.save(event);
        counter("analytics.audit.outbox.retry", "reason", String.valueOf(result.errorCode())).increment();
        if (attempts >= ERROR_LOG_ATTEMPT_THRESHOLD) {
            LOG.error(
                "Analytics audit event still not accepted by dts-admin eventId={} action={} attempts={} reason={} nextAttemptInSeconds={}",
                event.getEventId(),
                event.getAction(),
                attempts,
                result.errorCode(),
                delay.toSeconds()
            );
        } else {
            LOG.warn(
                "Analytics audit event delivery deferred eventId={} action={} attempts={} reason={} nextAttemptInSeconds={}",
                event.getEventId(),
                event.getAction(),
                attempts,
                result.errorCode(),
                delay.toSeconds()
            );
        }
        return AnalyticsAuditOutboxEvent.STATUS_RETRY;
    }

    @Scheduled(
        fixedDelayString = "${analytics.audit-outbox.backlog-report-delay-ms:60000}",
        initialDelayString = "${analytics.audit-outbox.initial-delay-ms:15000}"
    )
    public void reportBacklog() {
        try {
            long pending = outbox.countByStatus(AnalyticsAuditOutboxEvent.STATUS_PENDING);
            long retry = outbox.countByStatus(AnalyticsAuditOutboxEvent.STATUS_RETRY);
            long dead = outbox.countByStatus(AnalyticsAuditOutboxEvent.STATUS_DEAD);
            long oldestAge = outbox
                .findFirstByStatusInOrderByCreatedAtAsc(DELIVERABLE)
                .map(AnalyticsAuditOutboxEvent::getCreatedAt)
                .map(created -> Math.max(0L, Duration.between(created, clock.instant()).toSeconds()))
                .orElse(0L);
            pendingBacklog.set(pending);
            retryBacklog.set(retry);
            deadBacklog.set(dead);
            oldestUndeliveredAgeSeconds.set(oldestAge);
            if (retry > 0 || dead > 0) {
                LOG.error(
                    "Analytics audit outbox has undelivered events pending={} retry={} dead={} oldestUndeliveredAgeSeconds={} enqueueFailuresSinceStart={}; " +
                    "dead rows require review and replay (UPDATE analytics_audit_outbox SET status='RETRY', next_attempt_at=now() WHERE status='DEAD')",
                    pending,
                    retry,
                    dead,
                    oldestAge,
                    enqueueFailures.get()
                );
            }
        } catch (RuntimeException failure) {
            LOG.error("Analytics audit outbox backlog could not be measured: {}", safeMessage(failure));
        }
    }

    @Scheduled(cron = "${analytics.audit-outbox.retention-cron:0 40 3 * * *}")
    public void purgeDelivered() {
        try {
            int purged = outbox.purgeSentBefore(clock.instant().minus(RETENTION_DAYS, ChronoUnit.DAYS));
            if (purged > 0) {
                LOG.info("Purged {} delivered analytics audit outbox rows older than {} days", purged, RETENTION_DAYS);
            }
        } catch (RuntimeException failure) {
            LOG.warn("Analytics audit outbox retention purge failed: {}", safeMessage(failure));
        }
    }

    private String markDead(AnalyticsAuditOutboxEvent event, String reason) {
        event.setStatus(AnalyticsAuditOutboxEvent.STATUS_DEAD);
        event.setLastError(reason);
        outbox.save(event);
        counter("analytics.audit.outbox.dead", "reason", String.valueOf(reason)).increment();
        LOG.error(
            "Analytics audit event rejected by dts-admin and dead-lettered eventId={} action={} actor={} attempts={} reason={}",
            event.getEventId(),
            event.getAction(),
            event.getActor(),
            event.getAttempts(),
            reason
        );
        return AnalyticsAuditOutboxEvent.STATUS_DEAD;
    }

    static Duration backoff(int attempts) {
        long seconds = Math.min(300L, 5L << Math.min(Math.max(attempts - 1, 0), 6));
        return Duration.ofSeconds(seconds);
    }

    private void registerGauge(String status, AtomicLong value) {
        Gauge.builder("analytics.audit.outbox.backlog", value, AtomicLong::get)
            .description("Analytics audit events awaiting dts-admin acknowledgement, by status")
            .tag("status", status)
            .register(meterRegistry);
    }

    private Counter counter(String name, String... tags) {
        return Counter.builder(name).tags(tags).register(meterRegistry);
    }

    private static TransactionOperations requiresNew(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            if (value != null && StringUtils.hasText(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return null;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String safeMessage(Throwable failure) {
        String message = failure.getMessage();
        String value = StringUtils.hasText(message) ? message : failure.getClass().getSimpleName();
        return value.length() <= 300 ? value : value.substring(0, 300);
    }
}
