package com.yuzhi.dts.ingestion.service;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;

/** Durable notification state. No platform request or target data write occurs here. */
@Service
public class IngestionLineageDeliveryStore {
    private final JdbcTemplate jdbc;

    public IngestionLineageDeliveryStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(IngestionExecution execution) {
        if (!"success".equalsIgnoreCase(execution.getStatus())) return;
        jdbc.update("insert into ingestion_lineage_delivery(execution_id,status,attempt_count,max_attempts,next_attempt_at) "
            + "values(?,'PENDING',0,3,now()) on conflict(execution_id) do nothing", execution.getId());
    }

    @Transactional(readOnly = true)
    public List<Long> due() {
        return jdbc.queryForList("select execution_id from ingestion_lineage_delivery "
            + "where status in ('PENDING','RETRY_WAIT','SENDING') and next_attempt_at <= now() "
            + "order by next_attempt_at,execution_id limit 50", Long.class);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Attempt claim(long executionId) {
        View view = locked(executionId);
        if (view == null || !List.of("PENDING", "RETRY_WAIT", "SENDING").contains(view.status())
            || view.nextAttemptAt() == null || view.nextAttemptAt().isAfter(Instant.now())) return null;
        if (view.attemptCount() >= view.maxAttempts()) {
            jdbc.update("update ingestion_lineage_delivery set status='EXHAUSTED',next_attempt_at=null,updated_at=now() "
                + "where execution_id=?", executionId);
            return null;
        }
        int attempt = view.attemptCount() + 1;
        jdbc.update("update ingestion_lineage_delivery set status='SENDING',attempt_count=?,error_type=null,"
            + "next_attempt_at=now()+interval '120 seconds',updated_at=now() where execution_id=?", attempt, executionId);
        return new Attempt(executionId, attempt);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean complete(Attempt attempt) {
        return jdbc.update("update ingestion_lineage_delivery set status='DELIVERED',next_attempt_at=null,error_type=null,"
            + "completed_at=now(),updated_at=now() where execution_id=? and status='SENDING' and attempt_count=?",
            attempt.executionId(), attempt.count()) == 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(Attempt attempt, RuntimeException failure) {
        View view = locked(attempt.executionId());
        if (view == null || !"SENDING".equals(view.status()) || view.attemptCount() != attempt.count()) return;
        boolean retry = temporary(failure);
        String state = !retry ? "FAILED" : view.attemptCount() >= view.maxAttempts() ? "EXHAUSTED" : "RETRY_WAIT";
        // Each manual recovery grants another bounded three attempts; the cumulative counter never resets.
        int remaining = Math.max(0, view.maxAttempts() - view.attemptCount());
        Instant next = "RETRY_WAIT".equals(state) ? Instant.now().plusSeconds(remaining >= 2 ? 30 : 60) : null;
        jdbc.update("update ingestion_lineage_delivery set status=?,next_attempt_at=?,error_type=?,updated_at=now() "
            + "where execution_id=?", state, next == null ? null : Timestamp.from(next),
            failure.getClass().getSimpleName(), attempt.executionId());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean resume(long executionId) {
        View view = locked(executionId);
        if (view == null || !List.of("FAILED", "EXHAUSTED").contains(view.status())) return false;
        jdbc.update("update ingestion_lineage_delivery set status='PENDING',max_attempts=attempt_count+3,"
            + "next_attempt_at=now(),updated_at=now() where execution_id=?", executionId);
        return true;
    }

    @Transactional(readOnly = true)
    public View status(long executionId) {
        return read(executionId, false);
    }

    private View locked(long executionId) {
        jdbc.execute("set local lock_timeout='5s'");
        return read(executionId, true);
    }

    private View read(long executionId, boolean lock) {
        var rows = jdbc.query("select execution_id,status,attempt_count,max_attempts,next_attempt_at,error_type,completed_at "
            + "from ingestion_lineage_delivery where execution_id=?" + (lock ? " for update" : ""),
            (row, number) -> new View(row.getLong("execution_id"), row.getString("status"), row.getInt("attempt_count"),
                row.getInt("max_attempts"), row.getTimestamp("next_attempt_at") == null ? null : row.getTimestamp("next_attempt_at").toInstant(),
                row.getString("error_type"), row.getTimestamp("completed_at") == null ? null : row.getTimestamp("completed_at").toInstant()),
            executionId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private boolean temporary(RuntimeException failure) {
        if (failure instanceof ResourceAccessException) return true;
        return failure instanceof HttpStatusCodeException http && switch (http.getStatusCode().value()) {
            case 408, 429, 500, 502, 503, 504 -> true;
            default -> false;
        };
    }

    public record Attempt(long executionId, int count) {}
    public record View(long executionId, String status, int attemptCount, int maxAttempts,
                       Instant nextAttemptAt, String errorType, Instant completedAt) {}
}
