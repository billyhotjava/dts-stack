package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.AdminInboundServiceAuthProperties;
import com.yuzhi.dts.admin.config.AuditIngestProperties;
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

/** Sprint110 F3/T03: replays the dts-dataservice producer fixture for third-party open-MDM calls. */
class AuditIngestOpenApiActorTest {

    private static final String TOKEN = "test-only-dataservice-pairwise-token-110";
    private static final String PLATFORM_TOKEN = "test-only-platform-pairwise-token-110";
    private final ObjectMapper mapper = new ObjectMapper();
    private AuditV2Service audit;
    private MockMvc mvc;
    private Map<String, Object> body;

    @BeforeEach
    void setUp() throws Exception {
        body = mapper.readValue(
            Files.readString(Path.of("../dts-dataservice/src/test/resources/contracts/admin-audit-ingest/open-mdm-query.json")),
            new TypeReference<>() {}
        );
        var properties = new AdminInboundServiceAuthProperties();
        properties.setTrustedServices(Map.of("dts-dataservice", TOKEN, "dts-platform", PLATFORM_TOKEN));
        properties.afterPropertiesSet();
        audit = mock(AuditV2Service.class);
        when(audit.record(any())).thenReturn(new AuditEntry());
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
        mvc = MockMvcBuilders.standaloneSetup(
            new AuditIngestResource(
                idempotency,
                new AdminInboundServiceAuthenticator(properties),
                mock(AdminKeycloakUserRepository.class),
                new AuditIngestProperties()
            )
        ).build();
    }

    @Test
    void openApiCallIsRecordedUnderTheMachineActorWithDataserviceSource() throws Exception {
        send("dts-dataservice", TOKEN, 201);
        send("dts-dataservice", TOKEN, 200);
        ArgumentCaptor<AuditActionRequest> captured = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(audit).record(captured.capture());
        assertThat(captured.getValue().actorId()).isEqualTo("_system:open-api");
        assertThat(captured.getValue().actorName()).isEqualTo("外部应用调用");
        assertThat(captured.getValue().sourceSystem()).isEqualTo("dataservice");
        assertThat(captured.getValue().targetIp()).isEqualTo("10.1.0.8");
        assertThat(captured.getValue().affectedFeature()).isEqualTo("外部应用 / mdm.users");
    }

    @Test
    void dataApiCallIsRecordedUnderTheSameMachineActor() throws Exception {
        body = mapper.readValue(
            Files.readString(Path.of("../dts-dataservice/src/test/resources/contracts/admin-audit-ingest/open-data-query.json")),
            new TypeReference<>() {}
        );
        send("dts-dataservice", TOKEN, 201);
        ArgumentCaptor<AuditActionRequest> captured = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(audit).record(captured.capture());
        assertThat(captured.getValue().actorId()).isEqualTo("_system:open-api");
        assertThat(captured.getValue().sourceSystem()).isEqualTo("dataservice");
        assertThat(captured.getValue().targetIp()).isEqualTo("10.1.0.8");
        assertThat(captured.getValue().affectedFeature()).isEqualTo("外部应用 / data.contract_summary");
    }

    @Test
    void openApiActorNeedsMatchingOperationAndButtonCodes() throws Exception {
        body.put("buttonCode", "OPEN_DATA_QUERY");
        send("dts-dataservice", TOKEN, 422);
        body.remove("buttonCode");
        body.remove("operationCode");
        send("dts-dataservice", TOKEN, 422);
        verify(audit, never()).record(any());
    }

    @Test
    void otherServicesCannotUseTheOpenApiActor() throws Exception {
        send("dts-platform", PLATFORM_TOKEN, 422);
        verify(audit, never()).record(any());
    }

    @ParameterizedTest
    @ValueSource(strings = { "buttonCode", "operationCode" })
    void openApiActorIsBoundToTheQueryAction(String field) throws Exception {
        body.put(field, "DATASERVICE_APP_CREATE");
        send("dts-dataservice", TOKEN, 422);
        verify(audit, never()).record(any());
    }

    @ParameterizedTest
    @ValueSource(strings = { "_system:scheduler", "_system:semantic-publish", "anonymous" })
    void dataserviceCannotUseOtherMachineActors(String actor) throws Exception {
        body.put("actor", actor);
        send("dts-dataservice", TOKEN, 422);
        verify(audit, never()).record(any());
    }

    private void send(String service, String token, int expectedStatus) throws Exception {
        mvc
            .perform(
                post("/api/audit-events")
                    .header("X-DTS-Service", service)
                    .header("X-DTS-Service-Token", token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsBytes(body))
            )
            .andExpect(status().is(expectedStatus));
    }
}
