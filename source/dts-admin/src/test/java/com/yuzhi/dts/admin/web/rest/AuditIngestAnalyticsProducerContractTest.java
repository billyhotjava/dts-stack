package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.AuditIngestProperties;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.audit.AuditEntryRepository;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator.Decision;
import com.yuzhi.dts.admin.service.audit.AuditActionRequest;
import com.yuzhi.dts.admin.service.audit.AuditIngestFingerprint;
import com.yuzhi.dts.admin.service.audit.AuditIngestIdempotencyService;
import com.yuzhi.dts.admin.service.audit.AuditIngestPersistenceService;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Consumer half of the analytics -> dts-admin audit ingest contract (S10DC-178).
 *
 * <p>Replays the golden payloads that dts-analytics pins in its own
 * {@code AdminAuditIngestContractTest} through the real {@link AuditIngestResource} +
 * {@link AuditIngestIdempotencyService}. If admin tightens validation (e.g. a new required field)
 * or analytics drops a field (e.g. {@code eventId}, the S10DC-178 root cause) one of the two
 * builds fails instead of production silently rejecting every analytics audit event.
 */
class AuditIngestAnalyticsProducerContractTest {

    private static final Path ANALYTICS_FIXTURES = Path.of("../dts-analytics/src/test/resources/contracts/admin-audit-ingest");
    private static final Path ADMIN_CHANGELOGS = Path.of("src/main/resources/config/liquibase/changelog");

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, AuditEntry> ingested = new HashMap<>();
    private AuditV2Service auditV2Service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        auditV2Service = mock(AuditV2Service.class);
        AdminInboundServiceAuthenticator authenticator = mock(AdminInboundServiceAuthenticator.class);
        AdminKeycloakUserRepository userRepository = mock(AdminKeycloakUserRepository.class);
        AuditEntryRepository entries = mock(AuditEntryRepository.class);
        when(auditV2Service.record(any())).thenAnswer(invocation -> new AuditEntry());
        when(entries.findByIngestProducerAndIngestEventId(any(), any()))
            .thenAnswer(invocation -> Optional.ofNullable(ingested.get(invocation.getArgument(0) + "|" + invocation.getArgument(1))));
        when(entries.saveAndFlush(any(AuditEntry.class))).thenAnswer(invocation -> {
            AuditEntry entry = invocation.getArgument(0);
            ingested.put(entry.getIngestProducer() + "|" + entry.getIngestEventId(), entry);
            return entry;
        });
        when(authenticator.authenticate(any())).thenReturn(new Decision(true, "dts-analytics", "valid token"));
        AdminKeycloakUser user = new AdminKeycloakUser();
        user.setUsername("xiezm");
        user.setEmail("xiezm@platform.local");
        user.setFullName("测试xiezm");
        when(userRepository.findByUsernameIgnoreCase("xiezm")).thenReturn(Optional.of(user));

        AuditIngestIdempotencyService idempotency = new AuditIngestIdempotencyService(
            entries,
            new AuditIngestPersistenceService(auditV2Service, entries),
            new AuditIngestFingerprint(objectMapper)
        );
        AuditIngestProperties properties = new AuditIngestProperties();
        properties.setContainerCidrs(List.of("172.16.0.0/12"));
        mockMvc = MockMvcBuilders
            .standaloneSetup(new AuditIngestResource(idempotency, authenticator, userRepository, properties))
            .build();
    }

    @Test
    void everyAnalyticsProducerFixtureIsRecordedOnceAndDeduplicatedOnRetry() throws Exception {
        List<Path> fixtures = fixtures();
        assertThat(fixtures).as("analytics contract fixtures").hasSizeGreaterThanOrEqualTo(3);
        for (Path fixture : fixtures) {
            Map<String, Object> body = read(fixture);
            String eventId = String.valueOf(body.get("eventId"));

            mockMvc
                .perform(post("/api/audit-events").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECORDED"))
                .andExpect(jsonPath("$.eventId").value(eventId));

            // The analytics outbox redelivers the identical payload after a lost acknowledgement.
            mockMvc
                .perform(post("/api/audit-events").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DUPLICATE"))
                .andExpect(jsonPath("$.eventId").value(eventId));
        }

        ArgumentCaptor<AuditActionRequest> captor = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(auditV2Service, org.mockito.Mockito.times(fixtures.size())).record(captor.capture());
        for (AuditActionRequest request : captor.getAllValues()) {
            assertThat(request.actorId()).isEqualTo("xiezm");
            assertThat(request.sourceSystem()).isEqualTo("analytics");
            assertThat(request.metadata()).containsKey("ingestEventId");
        }
    }

    @Test
    void analyticsFixtureWithoutEventIdIsRejectedAsInS10dc178() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(read(ANALYTICS_FIXTURES.resolve("analysis-query.json")));
        body.remove("eventId");

        mockMvc
            .perform(post("/api/audit-events").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(body)))
            .andExpect(status().isBadRequest());
    }

    @Test
    void everyAnalyticsFixtureButtonCodeIsRegisteredInTheAdminActionCatalog() throws Exception {
        StringBuilder changelogs = new StringBuilder();
        try (Stream<Path> files = Files.list(ADMIN_CHANGELOGS)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".xml")).toList()) {
                changelogs.append(Files.readString(file));
            }
        }
        for (Path fixture : fixtures()) {
            String buttonCode = String.valueOf(read(fixture).get("buttonCode"));
            assertThat(changelogs.toString())
                .as("admin audit action catalog must classify analytics button %s (%s)", buttonCode, fixture.getFileName())
                .contains("'" + buttonCode + "'");
        }
    }

    private List<Path> fixtures() throws Exception {
        try (Stream<Path> files = Files.list(ANALYTICS_FIXTURES)) {
            return files.filter(path -> path.toString().endsWith(".json")).sorted().toList();
        }
    }

    private Map<String, Object> read(Path fixture) throws Exception {
        return objectMapper.readValue(Files.readString(fixture), new TypeReference<>() {});
    }
}
