package com.yuzhi.dts.dataservice.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.audit.AuditOutboxRepository.PendingEvent;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AuditForwarderTest {

    private static final Instant NOW = Instant.parse("2026-11-16T02:00:00Z");

    private AuditOutboxRepository repository;
    private AdminAuditClient client;
    private AuditForwarder forwarder;

    @BeforeEach
    void setUp() {
        repository = mock(AuditOutboxRepository.class);
        client = mock(AdminAuditClient.class);
        forwarder = new AuditForwarder(repository, client, new DataserviceProperties(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void deliveredEventsAreMarkedSent() {
        PendingEvent a = new PendingEvent(UUID.randomUUID(), "{}", 0);
        PendingEvent b = new PendingEvent(UUID.randomUUID(), "{}", 0);
        when(repository.findDue(NOW, 100)).thenReturn(List.of(a, b));
        when(client.submit(anyString())).thenReturn(new AdminAuditClient.Result(AdminAuditClient.Outcome.DELIVERED, null));
        assertThat(forwarder.forwardDue()).isEqualTo(2);
        verify(repository).markSent(a.id(), NOW);
        verify(repository).markSent(b.id(), NOW);
    }

    @Test
    void adminDownBacksOffAndStopsTheBatchWithoutDropping() {
        PendingEvent a = new PendingEvent(UUID.randomUUID(), "{}", 2);
        PendingEvent b = new PendingEvent(UUID.randomUUID(), "{}", 0);
        when(repository.findDue(NOW, 100)).thenReturn(List.of(a, b));
        when(client.submit(anyString())).thenReturn(new AdminAuditClient.Result(AdminAuditClient.Outcome.RETRY, "HTTP_503"));
        assertThat(forwarder.forwardDue()).isZero();
        verify(repository).markRetry(a.id(), 3, NOW.plusSeconds(20), "RETRY", "HTTP_503");
        verify(repository, never()).markRetry(eq(b.id()), anyInt(), any(), anyString(), anyString());
        verify(repository, never()).markSent(any(), any());
    }

    @Test
    void backoffIsCappedAtFiveMinutes() {
        assertThat(forwarder.backoff(1)).isEqualTo(Duration.ofSeconds(5));
        assertThat(forwarder.backoff(4)).isEqualTo(Duration.ofSeconds(40));
        assertThat(forwarder.backoff(10)).isEqualTo(Duration.ofMinutes(5));
        assertThat(forwarder.backoff(64)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void rejectedEventsStopRetrying() {
        PendingEvent a = new PendingEvent(UUID.randomUUID(), "{}", 0);
        when(repository.findDue(NOW, 100)).thenReturn(List.of(a));
        when(client.submit(anyString())).thenReturn(new AdminAuditClient.Result(AdminAuditClient.Outcome.REJECTED, "HTTP_422"));
        forwarder.forwardDue();
        verify(repository).markRejected(a.id(), 1, "HTTP_422");
        verify(repository, never()).markRetry(any(), anyInt(), any(), anyString(), anyString());
    }

    @Test
    void payloadCarriesCatalogFieldsAndNoSecrets() {
        Map<String, Object> body = AuditEventWriter.toPayload(
            new AuditEventWriter.AuditEvent(
                AuditActions.OPEN_MDM_QUERY,
                AuditActions.OPEN_API_ACTOR,
                "外部应用：办公",
                null,
                true,
                "办公 调用 mdm.users",
                "10.1.2.3",
                "curl",
                "/openapi/mdm/v1/users",
                "GET",
                "oa",
                Map.of("apiCode", "mdm.users", "rows", 3)
            ),
            UUID.fromString("00000000-0000-0000-0000-00000000000a"),
            NOW
        );
        assertThat(body)
            .containsEntry("eventId", "dataservice-00000000-0000-0000-0000-00000000000a")
            .containsEntry("producer", "dts-dataservice")
            .containsEntry("sourceSystem", "dataservice")
            .containsEntry("buttonCode", "OPEN_MDM_QUERY")
            .containsEntry("operationCode", "OPEN_MDM_QUERY")
            .containsEntry("moduleKey", "services.external-apps")
            .containsEntry("result", "SUCCESS")
            .containsEntry("targetTable", "ds_external_app")
            .containsEntry("targetIds", List.of("oa"))
            .containsEntry("targetIp", AuditEventWriter.resolveLocalHostIp())
            .containsEntry("affectedFeature", "外部应用 / mdm.users")
            .containsEntry("occurredAt", "2026-11-16T02:00:00Z")
            .doesNotContainKey("errorReason");
    }

    @Test
    void failedAuditPayloadPopulatesAllSixAuditElements() {
        Map<String, Object> body = AuditEventWriter.toPayload(
            new AuditEventWriter.AuditEvent(
                AuditActions.OPEN_DATA_QUERY,
                AuditActions.OPEN_API_ACTOR,
                "外部应用：办公",
                null,
                false,
                "办公 调用 data.contract_summary（失败）",
                "203.0.113.10",
                "curl/8.5.0",
                "/openapi/data/v1/contract_summary",
                "POST",
                "oa",
                Map.of("apiCode", "data.contract_summary", "httpStatus", 403, "errorCode", "IP_NOT_ALLOWED"),
                "10.20.30.40",
                "外部应用 / data.contract_summary",
                "IP_NOT_ALLOWED: 调用方 IP 不在白名单内"
            ),
            UUID.fromString("00000000-0000-0000-0000-00000000000c"),
            NOW
        );
        assertThat(body)
            .containsEntry("occurredAt", "2026-11-16T02:00:00Z")
            .containsEntry("clientIp", "203.0.113.10")
            .containsEntry("targetIp", "10.20.30.40")
            .containsEntry("operationCode", "OPEN_DATA_QUERY")
            .containsEntry("result", "FAILED")
            .containsEntry("affectedFeature", "外部应用 / data.contract_summary")
            .containsEntry("errorReason", "IP_NOT_ALLOWED: 调用方 IP 不在白名单内");
    }

    /** Producer side of the shared fixture that dts-admin replays (AuditIngestOpenApiActorTest). */
    @Test
    void openMdmQueryPayloadMatchesTheSharedAdminIngestFixture() throws Exception {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("apiCode", "mdm.users");
        details.put("httpStatus", 200);
        details.put("rows", 3);
        details.put("appCode", "oa");
        details.put("appName", "办公系统");
        Map<String, Object> body = AuditEventWriter.toPayload(
            new AuditEventWriter.AuditEvent(
                AuditActions.OPEN_MDM_QUERY,
                AuditActions.OPEN_API_ACTOR,
                "外部应用：办公系统",
                null,
                true,
                "办公系统 调用 mdm.users",
                "10.1.2.3",
                "curl/8.5.0",
                "/openapi/mdm/v1/users",
                "GET",
                "oa",
                details,
                "10.1.0.8",
                "外部应用 / mdm.users",
                null
            ),
            UUID.fromString("00000000-0000-0000-0000-00000000000a"),
            NOW
        );
        ObjectMapper mapper = new ObjectMapper();
        Map<String, Object> fixture = mapper.readValue(
            Files.readString(Path.of("src/test/resources/contracts/admin-audit-ingest/open-mdm-query.json")),
            new TypeReference<>() {}
        );
        assertThat(mapper.readValue(mapper.writeValueAsString(body), new TypeReference<Map<String, Object>>() {})).isEqualTo(fixture);
    }
}
