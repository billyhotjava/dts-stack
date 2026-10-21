package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.AdminInboundServiceAuthProperties;
import com.yuzhi.dts.admin.config.AuditIngestProperties;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.audit.AuditEntryRepository;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.service.audit.AuditActionRequest;
import com.yuzhi.dts.admin.service.audit.AuditIngestFingerprint;
import com.yuzhi.dts.admin.service.audit.AuditIngestIdempotencyService;
import com.yuzhi.dts.admin.service.audit.AuditIngestPersistenceService;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Uses the actual pairwise authenticator and replays the producer's shared event fixture. */
class AuditIngestSemanticPublishActorTest {

    private static final String TOKEN = "test-only-analytics-pairwise-token-144";
    private final ObjectMapper mapper = new ObjectMapper();
    private AuditV2Service audit;
    private MockMvc mvc;
    private Map<String, Object> body;

    @BeforeEach
    void setUp() throws Exception {
        body = mapper.readValue(Files.readString(Path.of(
            "../dts-analytics/src/test/resources/contracts/admin-audit-ingest/system/semantic-publish.json"
        )), new TypeReference<>() {});
        var properties = new AdminInboundServiceAuthProperties();
        properties.setTrustedServices(Map.of("dts-analytics", TOKEN, "dts-platform", "test-only-platform-pairwise-token-144"));
        properties.afterPropertiesSet();
        audit = mock(AuditV2Service.class);
        when(audit.record(any())).thenReturn(new AuditEntry());
        var users = mock(AdminKeycloakUserRepository.class);
        var user = new AdminKeycloakUser();
        user.setUsername("xiezm");
        user.setFullName("测试xiezm");
        when(users.findByUsernameIgnoreCase("xiezm")).thenReturn(Optional.of(user));
        var entries = mock(AuditEntryRepository.class);
        Map<String, AuditEntry> saved = new HashMap<>();
        when(entries.findByIngestProducerAndIngestEventId(any(), any()))
            .thenAnswer(call -> Optional.ofNullable(saved.get(call.getArgument(0) + "|" + call.getArgument(1))));
        when(entries.saveAndFlush(any())).thenAnswer(call -> {
            AuditEntry entry = call.getArgument(0);
            saved.put(entry.getIngestProducer() + "|" + entry.getIngestEventId(), entry);
            return entry;
        });
        var persistence = new AuditIngestPersistenceService(audit, entries);
        var idempotency = new AuditIngestIdempotencyService(entries, persistence, new AuditIngestFingerprint(mapper));
        mvc = MockMvcBuilders.standaloneSetup(new AuditIngestResource(
            idempotency, new AdminInboundServiceAuthenticator(properties), users, new AuditIngestProperties()
        )).build();
    }

    @Test
    void authenticatedSemanticPublishIsAcceptedAndRetriesAreDeduplicated() throws Exception {
        send("dts-analytics", TOKEN, 201);
        send("dts-analytics", TOKEN, 200);
        ArgumentCaptor<AuditActionRequest> captured = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(audit).record(captured.capture());
        assertThat(captured.getValue().actorId()).isEqualTo("_system:semantic-publish");
        assertThat(captured.getValue().actorName()).isEqualTo("平台语义同步任务");
        assertThat(captured.getValue().sourceSystem()).isEqualTo("analytics");
    }

    @Test
    void anExistingHumanUserRetainsTheirRealIdentity() throws Exception {
        body.put("actor", "xiezm");
        send("dts-analytics", TOKEN, 201);
        ArgumentCaptor<AuditActionRequest> captured = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(audit).record(captured.capture());
        assertThat(captured.getValue().actorId()).isEqualTo("xiezm");
    }

    @Test
    void wrongServiceCannotUseAnalyticsMachineActor() throws Exception {
        send("dts-platform", "test-only-platform-pairwise-token-144", 422);
        verify(audit, never()).record(any());
    }

    @Test
    void invalidTokenCannotPublishAuditEvents() throws Exception {
        send("dts-analytics", "invalid-test-token", 401);
        verify(audit, never()).record(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"anonymous", "user:7", "service:dts-analytics", "_system:scheduler", "_system:unknown"})
    void otherUnresolvedOrMachineIdentitiesRemainRejected(String actor) throws Exception {
        body.put("actor", actor);
        send("dts-analytics", TOKEN, 422);
        verify(audit, never()).record(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"buttonCode", "operationCode"})
    void machineIdentityIsBoundToBothSemanticPublishActionFields(String field) throws Exception {
        body.put(field, "SEMANTIC_QUERY_EXECUTE");
        send("dts-analytics", TOKEN, 422);
        verify(audit, never()).record(any());
    }

    private void send(String service, String token, int expectedStatus) throws Exception {
        mvc.perform(post("/api/audit-events")
            .header("X-DTS-Service", service).header("X-DTS-Service-Token", token)
            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(body)))
            .andExpect(status().is(expectedStatus));
    }
}
