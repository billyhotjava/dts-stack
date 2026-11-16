package com.yuzhi.dts.dataservice.audit;

import com.yuzhi.dts.dataservice.audit.AuditOutboxRepository.PendingEvent;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * Delivers the outbox to dts-admin. Failures back off exponentially up to the configured maximum;
 * events are never dropped (ADR-6). A rejected event (contract/actor problem) keeps retrying at the
 * maximum interval so it stays visible until an operator fixes the cause. V1 runs one instance.
 */
@Service
public class AuditForwarder {

    private static final Logger log = LoggerFactory.getLogger(AuditForwarder.class);
    private static final Duration BASE_BACKOFF = Duration.ofSeconds(5);
    private static final int PURGE_EVERY_N_RUNS = 720;

    private final AuditOutboxRepository repository;
    private final AdminAuditClient client;
    private final DataserviceProperties properties;
    private final Clock clock;
    private final AtomicInteger runs = new AtomicInteger();

    public AuditForwarder(AuditOutboxRepository repository, AdminAuditClient client, DataserviceProperties properties, Clock clock) {
        this.repository = repository;
        this.client = client;
        this.properties = properties;
        this.clock = clock;
    }

    /** @return number of events delivered in this run */
    public synchronized int forwardDue() {
        if (!properties.getAudit().isEnabled()) {
            return 0;
        }
        int delivered = 0;
        try {
            List<PendingEvent> due = repository.findDue(clock.instant(), Math.max(1, properties.getAudit().getBatchSize()));
            for (PendingEvent event : due) {
                AdminAuditClient.Result result = client.submit(event.payloadJson());
                Instant now = clock.instant();
                switch (result.outcome()) {
                    case DELIVERED -> {
                        repository.markSent(event.id(), now);
                        delivered++;
                    }
                    case RETRY -> {
                        int attempts = event.attempts() + 1;
                        repository.markRetry(event.id(), attempts, now.plus(backoff(attempts)), "RETRY", result.error());
                        if (attempts == 1 || attempts % 20 == 0) {
                            log.warn("event=audit_forward_retry id={} attempts={} reason={}", event.id(), attempts, result.error());
                        }
                        // dts-admin is likely unavailable: stop this batch and keep order.
                        return delivered;
                    }
                    case REJECTED -> {
                        int attempts = event.attempts() + 1;
                        repository.markRetry(event.id(), attempts, now.plus(maxBackoff()), "REJECTED", result.error());
                        log.error("event=audit_forward_rejected id={} attempts={} reason={}", event.id(), attempts, result.error());
                    }
                }
            }
            if (runs.incrementAndGet() % PURGE_EVERY_N_RUNS == 0) {
                int purged = repository.purgeSentBefore(clock.instant().minus(properties.getAudit().getRetainSent()));
                if (purged > 0) {
                    log.info("event=audit_outbox_purged rows={}", purged);
                }
            }
        } catch (DataAccessException ex) {
            log.error("event=audit_forward_db_error cause={}", ex.getClass().getSimpleName());
        }
        return delivered;
    }

    Duration backoff(int attempts) {
        Duration max = maxBackoff();
        if (attempts >= 20) {
            return max;
        }
        Duration candidate = BASE_BACKOFF.multipliedBy(1L << Math.max(0, attempts - 1));
        return candidate.compareTo(max) > 0 ? max : candidate;
    }

    private Duration maxBackoff() {
        return properties.getAudit().getMaxBackoff();
    }
}
