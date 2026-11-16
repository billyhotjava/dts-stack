package com.yuzhi.dts.dataservice.audit;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** ds_audit_outbox: events wait here until dts-admin acknowledges them (ADR-6, F3/T03). */
@Repository
public class AuditOutboxRepository {

    private final JdbcTemplate jdbc;

    public AuditOutboxRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, String action, String payloadJson, Instant now) {
        jdbc.update(
            "insert into ds_audit_outbox (id, action, stage, payload, created_at, attempts, next_attempt_at) " +
            "values (?, ?, 'PENDING', cast(? as jsonb), ?, 0, ?)",
            id,
            action,
            payloadJson,
            Timestamp.from(now),
            Timestamp.from(now)
        );
    }

    public List<PendingEvent> findDue(Instant now, int limit) {
        return jdbc.query(
            "select id, payload::text as payload, attempts from ds_audit_outbox where sent_at is null and stage <> 'REJECTED' and next_attempt_at <= ? " +
            "order by created_at, id limit ?",
            (rs, n) -> new PendingEvent(rs.getObject("id", UUID.class), rs.getString("payload"), rs.getInt("attempts")),
            Timestamp.from(now),
            limit
        );
    }

    public void markSent(UUID id, Instant now) {
        jdbc.update("update ds_audit_outbox set sent_at = ?, stage = 'SENT', last_error = null where id = ?", Timestamp.from(now), id);
    }

    public void markRetry(UUID id, int attempts, Instant nextAttemptAt, String stage, String error) {
        jdbc.update(
            "update ds_audit_outbox set attempts = ?, next_attempt_at = ?, stage = ?, last_error = ? where id = ?",
            attempts,
            Timestamp.from(nextAttemptAt),
            stage,
            error,
            id
        );
    }

    /** dts-admin refused the event itself (4xx other than auth): sending it again cannot succeed, so stop. */
    public void markRejected(UUID id, int attempts, String error) {
        jdbc.update("update ds_audit_outbox set attempts = ?, stage = 'REJECTED', last_error = ? where id = ?", attempts, error, id);
    }

    /** Events still waiting to be delivered; rejected events are not part of the backlog. */
    public long countPending() {
        Long n = jdbc.queryForObject("select count(*) from ds_audit_outbox where sent_at is null and stage <> 'REJECTED'", Long.class);
        return n == null ? 0 : n;
    }

    public long countRejected() {
        Long n = jdbc.queryForObject("select count(*) from ds_audit_outbox where stage = 'REJECTED'", Long.class);
        return n == null ? 0 : n;
    }

    public int purgeSentBefore(Instant cutoff) {
        return jdbc.update("delete from ds_audit_outbox where sent_at is not null and sent_at < ?", Timestamp.from(cutoff));
    }

    public record PendingEvent(UUID id, String payloadJson, int attempts) {}
}
