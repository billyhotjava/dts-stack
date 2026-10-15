package com.yuzhi.dts.analytics.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsAuditOutboxEvent;
import com.yuzhi.dts.analytics.repository.AnalyticsAuditOutboxRepository;
import com.yuzhi.dts.analytics.service.audit.AdminAuditIngestClient.Outcome;
import com.yuzhi.dts.analytics.service.audit.AdminAuditIngestClient.SubmissionResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionOperations;

class AnalyticsAuditOutboxServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-15T03:33:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AnalyticsAuditOutboxRepository repository;
    private AdminAuditIngestClient client;
    private SimpleMeterRegistry registry;
    private AnalyticsAuditOutboxService service;
    private final List<AnalyticsAuditOutboxEvent> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        repository = mock(AnalyticsAuditOutboxRepository.class);
        client = mock(AdminAuditIngestClient.class);
        registry = new SimpleMeterRegistry();
        when(client.isEnabled()).thenReturn(true);
        when(repository.findByEventId(anyString())).thenReturn(Optional.empty());
        when(repository.save(any(AnalyticsAuditOutboxEvent.class))).thenAnswer(invocation -> {
            AnalyticsAuditOutboxEvent event = invocation.getArgument(0);
            saved.add(event);
            return event;
        });
        service = new AnalyticsAuditOutboxService(
            repository,
            client,
            objectMapper,
            registry,
            TransactionOperations.withoutTransaction(),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void enqueuePersistsContractStampedEventForDurableDelivery() throws Exception {
        Optional<String> eventId = service.enqueue("fallback", validBody());

        assertThat(eventId).isPresent();
        assertThat(saved).hasSize(1);
        AnalyticsAuditOutboxEvent row = saved.get(0);
        assertThat(row.getEventId()).isEqualTo(eventId.orElseThrow());
        assertThat(row.getStatus()).isEqualTo("PENDING");
        assertThat(row.getAction()).isEqualTo("执行治理分析查询");
        assertThat(row.getActor()).isEqualTo("xiezm");
        assertThat(row.getNextAttemptAt()).isEqualTo(NOW);
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = objectMapper.readValue(row.getPayloadJson(), Map.class);
        assertThat(payload).containsEntry("eventId", row.getEventId()).containsEntry("producer", "dts-analytics");
        assertThat(registry.get("analytics.audit.outbox.enqueued").tag("source", "fallback").counter().count()).isEqualTo(1.0);
    }

    @Test
    void enqueueRejectsContractViolationsLoudlyWithoutThrowing() {
        Map<String, Object> body = validBody();
        body.remove("actor");

        assertThat(service.enqueue("fallback", body)).isEmpty();

        assertThat(saved).isEmpty();
        assertThat(registry.get("analytics.audit.outbox.enqueue.failed").tag("reason", "IllegalArgumentException").counter().count())
            .isEqualTo(1.0);
    }

    @Test
    void enqueueSurvivesDatabaseFailureAndCountsIt() {
        when(repository.save(any(AnalyticsAuditOutboxEvent.class))).thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(service.enqueue("screen", validBody())).isEmpty();

        assertThat(registry.get("analytics.audit.outbox.enqueue.failed").tag("source", "screen").counter().count()).isEqualTo(1.0);
    }

    @Test
    void enqueueIsSkippedWhenAdminEndpointDisabled() {
        when(client.isEnabled()).thenReturn(false);

        assertThat(service.enqueue("fallback", validBody())).isEmpty();
        verify(repository, never()).save(any());
    }

    @Test
    void acknowledgedEventIsMarkedSent() throws Exception {
        AnalyticsAuditOutboxEvent row = queuedRow();
        when(client.submit(eq(row.getEventId()), anyMap())).thenReturn(new SubmissionResult(Outcome.RECORDED, null));

        assertThat(service.deliver(row)).isEqualTo("SENT");

        assertThat(row.getStatus()).isEqualTo("SENT");
        assertThat(row.getSentAt()).isEqualTo(NOW);
        assertThat(row.getAttempts()).isEqualTo(1);
        assertThat(registry.get("analytics.audit.outbox.delivered").tag("outcome", "recorded").counter().count()).isEqualTo(1.0);
    }

    @Test
    void duplicateAcknowledgementAlsoCountsAsDelivered() throws Exception {
        AnalyticsAuditOutboxEvent row = queuedRow();
        when(client.submit(eq(row.getEventId()), anyMap())).thenReturn(new SubmissionResult(Outcome.DUPLICATE, null));

        assertThat(service.deliver(row)).isEqualTo("SENT");
    }

    @Test
    void transientFailureIsRetriedWithBackoffInsteadOfDropped() throws Exception {
        AnalyticsAuditOutboxEvent row = queuedRow();
        when(client.submit(eq(row.getEventId()), anyMap())).thenReturn(new SubmissionResult(Outcome.RETRYABLE, "HTTP_503"));

        assertThat(service.deliver(row)).isEqualTo("RETRY");

        assertThat(row.getStatus()).isEqualTo("RETRY");
        assertThat(row.getLastError()).isEqualTo("HTTP_503");
        assertThat(row.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(5));
        assertThat(registry.get("analytics.audit.outbox.retry").tag("reason", "HTTP_503").counter().count()).isEqualTo(1.0);
    }

    @Test
    void permanentRejectionIsDeadLetteredAndKeptForReplay() throws Exception {
        AnalyticsAuditOutboxEvent row = queuedRow();
        when(client.submit(eq(row.getEventId()), anyMap())).thenReturn(new SubmissionResult(Outcome.PERMANENT, "HTTP_400"));

        assertThat(service.deliver(row)).isEqualTo("DEAD");

        assertThat(row.getStatus()).isEqualTo("DEAD");
        assertThat(row.getLastError()).isEqualTo("HTTP_400");
        verify(repository, never()).delete(any());
        assertThat(registry.get("analytics.audit.outbox.dead").tag("reason", "HTTP_400").counter().count()).isEqualTo(1.0);
    }

    @Test
    void dispatchDeliversEveryDueRow() throws Exception {
        AnalyticsAuditOutboxEvent first = queuedRow();
        AnalyticsAuditOutboxEvent second = queuedRow();
        when(repository.findTop50ByStatusInAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(any(), eq(NOW)))
            .thenReturn(List.of(first, second))
            .thenReturn(List.of());
        when(client.submit(anyString(), anyMap())).thenReturn(new SubmissionResult(Outcome.RECORDED, null));

        service.dispatchPending();

        assertThat(first.getStatus()).isEqualTo("SENT");
        assertThat(second.getStatus()).isEqualTo("SENT");
    }

    @Test
    void backlogReportExportsGauges() {
        when(repository.countByStatus("PENDING")).thenReturn(3L);
        when(repository.countByStatus("RETRY")).thenReturn(2L);
        when(repository.countByStatus("DEAD")).thenReturn(1L);
        AnalyticsAuditOutboxEvent oldest = new AnalyticsAuditOutboxEvent();
        oldest.setCreatedAt(NOW.minusSeconds(120));
        when(repository.findFirstByStatusInOrderByCreatedAtAsc(any())).thenReturn(Optional.of(oldest));

        service.reportBacklog();

        assertThat(registry.get("analytics.audit.outbox.backlog").tag("status", "pending").gauge().value()).isEqualTo(3.0);
        assertThat(registry.get("analytics.audit.outbox.backlog").tag("status", "retry").gauge().value()).isEqualTo(2.0);
        assertThat(registry.get("analytics.audit.outbox.backlog").tag("status", "dead").gauge().value()).isEqualTo(1.0);
        assertThat(registry.get("analytics.audit.outbox.oldest.age.seconds").gauge().value()).isEqualTo(120.0);
    }

    @Test
    void backoffIsExponentialAndCapped() {
        assertThat(AnalyticsAuditOutboxService.backoff(1)).isEqualTo(Duration.ofSeconds(5));
        assertThat(AnalyticsAuditOutboxService.backoff(2)).isEqualTo(Duration.ofSeconds(10));
        assertThat(AnalyticsAuditOutboxService.backoff(20)).isEqualTo(Duration.ofSeconds(300));
    }

    private AnalyticsAuditOutboxEvent queuedRow() throws Exception {
        Map<String, Object> body = AdminAuditIngestContract.stamp(validBody());
        AnalyticsAuditOutboxEvent row = new AnalyticsAuditOutboxEvent();
        row.setEventId(String.valueOf(body.get("eventId")));
        row.setPayloadJson(objectMapper.writeValueAsString(body));
        row.setStatus("PENDING");
        row.setNextAttemptAt(NOW);
        row.setCreatedAt(NOW);
        return row;
    }

    private static Map<String, Object> validBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("actor", "xiezm");
        body.put("module", "governed-bi");
        body.put("buttonCode", "ANALYSIS_QUERY");
        body.put("operationCode", "ANALYSIS_QUERY");
        body.put("operationName", "执行治理分析查询");
        body.put("action", "执行治理分析查询");
        body.put("result", "SUCCESS");
        return body;
    }
}
