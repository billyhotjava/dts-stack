package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.AuditDictionaryProperties;
import com.yuzhi.dts.admin.config.AuditIngestProperties;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.audit.AuditActionCatalogRepository;
import com.yuzhi.dts.admin.repository.audit.AuditClassificationMissRepository;
import com.yuzhi.dts.admin.repository.audit.AuditEntryRepository;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator.Decision;
import com.yuzhi.dts.admin.service.audit.AuditActionCatalogService;
import com.yuzhi.dts.admin.service.audit.AuditButtonRegistry;
import com.yuzhi.dts.admin.service.audit.AuditDictionarySignatureGuard;
import com.yuzhi.dts.admin.service.audit.AuditIngestFingerprint;
import com.yuzhi.dts.admin.service.audit.AuditIngestIdempotencyService;
import com.yuzhi.dts.admin.service.audit.AuditIngestPersistenceService;
import com.yuzhi.dts.admin.service.audit.AuditRecorder;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.audit.ChangeSnapshotFormatter;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Non-mocked end-to-end contract test wiring real {@link AuditIngestResource} ->
 * {@link AuditV2Service} -> {@link AuditRecorder} -> {@link AuditButtonRegistry} ->
 * {@link AuditActionCatalogService} for payloads produced by
 * {@code IngestionHttpAuditForwarderService.toIngestBody(...)}.
 */
class AuditIngestIngestionContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, AuditEntry> ingestedByKey = new HashMap<>();
    private final List<AuditEntry> savedEntries = new ArrayList<>();

    private MockMvc mockMvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ingestedByKey.clear();
        savedEntries.clear();

        AuditEntryRepository auditEntryRepository = mock(AuditEntryRepository.class);
        when(auditEntryRepository.findByIngestProducerAndIngestEventId(any(), any()))
            .thenAnswer(inv -> Optional.ofNullable(ingestedByKey.get(inv.getArgument(0) + "|" + inv.getArgument(1))));
        when(auditEntryRepository.save(any(AuditEntry.class)))
            .thenAnswer(inv -> {
                AuditEntry entry = inv.getArgument(0);
                savedEntries.add(entry);
                return entry;
            });
        when(auditEntryRepository.saveAndFlush(any(AuditEntry.class)))
            .thenAnswer(inv -> {
                AuditEntry entry = inv.getArgument(0);
                ingestedByKey.put(entry.getIngestProducer() + "|" + entry.getIngestEventId(), entry);
                return entry;
            });

        AuditActionCatalogRepository catalogRepository = mock(AuditActionCatalogRepository.class);
        when(catalogRepository.findFirstBySourceSystemIgnoreCaseAndActionCodeIgnoreCaseAndEnabledTrue(any(), any()))
            .thenReturn(Optional.empty());
        AuditClassificationMissRepository missRepository = mock(AuditClassificationMissRepository.class);
        when(missRepository.findOne(any())).thenReturn(Optional.empty());
        when(missRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        DefaultResourceLoader resourceLoader = new DefaultResourceLoader();
        AuditDictionaryProperties dictProps = new AuditDictionaryProperties();
        dictProps.setVerifySignatures(false);
        AuditButtonRegistry buttonRegistry = new AuditButtonRegistry(
            resourceLoader,
            objectMapper,
            new AuditDictionarySignatureGuard(dictProps, resourceLoader),
            "classpath:config/audit-button-registry.json"
        );
        ObjectProvider<Clock> clockProvider = mock(ObjectProvider.class);
        when(clockProvider.getIfAvailable(any())).thenReturn(Clock.systemUTC());
        AuditRecorder recorder = new AuditRecorder(auditEntryRepository, clockProvider, objectMapper);
        AuditV2Service auditV2Service = new AuditV2Service(
            recorder,
            buttonRegistry,
            new ChangeSnapshotFormatter(objectMapper),
            objectMapper,
            new AuditActionCatalogService(catalogRepository, missRepository)
        );

        AuditIngestPersistenceService persistence = new AuditIngestPersistenceService(auditV2Service, auditEntryRepository);
        AuditIngestIdempotencyService idempotencyService = new AuditIngestIdempotencyService(
            auditEntryRepository,
            persistence,
            new AuditIngestFingerprint(objectMapper)
        );

        AdminInboundServiceAuthenticator authenticator = mock(AdminInboundServiceAuthenticator.class);
        when(authenticator.authenticate(any())).thenReturn(new Decision(true, "dts-ingestion", "valid token"));

        AdminKeycloakUserRepository userRepository = mock(AdminKeycloakUserRepository.class);
        AdminKeycloakUser alice = new AdminKeycloakUser();
        alice.setUsername("alice");
        alice.setFullName("Alice");
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(alice));

        AuditIngestProperties properties = new AuditIngestProperties();
        properties.setContainerCidrs(List.of("172.16.0.0/12"));

        mockMvc = MockMvcBuilders
            .standaloneSetup(new AuditIngestResource(idempotencyService, authenticator, userRepository, properties))
            .build();
    }

    @Test
    void acceptsIngestionHttpFilterWritePayloadsWithoutPathIdAndPreservesExplicitTargetIds() throws Exception {
        // 1. Unauthenticated 401 POST /api/tasks (no targetIds)
        Map<String, Object> failedCreate = ingestionIngestPayload(
            "ingestion-evt-401",
            "unauthenticated",
            "未认证请求",
            "ingestion.tasks",
            "INGESTION_TASKS_CREATE",
            "新增接入任务",
            "CREATE",
            "ingestion.tasks",
            null,
            "FAILED",
            "POST",
            "/api/tasks",
            "10.10.4.1",
            "10.88.4.1",
            "数据接入 / 新增接入任务",
            "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)",
            401
        );
        postAndAssertRecorded(failedCreate, "ingestion-evt-401");
        AuditEntry entry401 = savedEntries.get(savedEntries.size() - 1);
        assertThat(entry401.getSourceSystem()).isEqualTo("ingestion");
        assertThat(entry401.getActorId()).isEqualTo("unauthenticated");
        assertThat(entry401.getResult()).isEqualTo("FAILED");
        assertThat(entry401.getHttpStatus()).isEqualTo(401);
        assertThat(entry401.getTargetIp()).isEqualTo("10.88.4.1");
        assertThat(entry401.getAffectedFeature()).isEqualTo("数据接入 / 新增接入任务");
        assertThat(entry401.getErrorMessage()).contains("UNAUTHENTICATED");
        assertThat(entry401.getTargets()).isEmpty();

        // 2. Authenticated 201 POST /api/tasks (no targetIds)
        Map<String, Object> successCreate = ingestionIngestPayload(
            "ingestion-evt-201",
            "alice",
            "alice",
            "ingestion.tasks",
            "INGESTION_TASKS_CREATE",
            "新增接入任务",
            "CREATE",
            "ingestion.tasks",
            null,
            "SUCCESS",
            "POST",
            "/api/tasks",
            "10.10.4.2",
            "10.88.4.2",
            "数据接入 / 新增接入任务",
            null,
            201
        );
        postAndAssertRecorded(successCreate, "ingestion-evt-201");
        AuditEntry entry201 = savedEntries.get(savedEntries.size() - 1);
        assertThat(entry201.getSourceSystem()).isEqualTo("ingestion");
        assertThat(entry201.getActorId()).isEqualTo("alice");
        assertThat(entry201.getResult()).isEqualTo("SUCCESS");
        assertThat(entry201.getHttpStatus()).isEqualTo(201);
        assertThat(entry201.getTargets()).isEmpty();

        // 3. Authenticated 200 POST /api/rollback/execute (no targetIds)
        Map<String, Object> rollback = ingestionIngestPayload(
            "ingestion-evt-rollback",
            "alice",
            "alice",
            "ingestion.rollback",
            "INGESTION_ROLLBACK_UPDATE",
            "修改数据回滚",
            "UPDATE",
            "ingestion.rollback",
            null,
            "SUCCESS",
            "POST",
            "/api/rollback/execute",
            "10.10.4.3",
            "10.88.4.3",
            "数据接入 / 修改数据回滚",
            null,
            200
        );
        postAndAssertRecorded(rollback, "ingestion-evt-rollback");

        // 4. Authenticated 200 PUT /api/infra/settings (no targetIds)
        Map<String, Object> settings = ingestionIngestPayload(
            "ingestion-evt-settings",
            "alice",
            "alice",
            "ingestion.infra",
            "INGESTION_INFRA_UPDATE",
            "修改基础设施",
            "UPDATE",
            "ingestion.infra",
            null,
            "SUCCESS",
            "PUT",
            "/api/infra/settings",
            "10.10.4.4",
            "10.88.4.4",
            "数据接入 / 修改基础设施",
            null,
            200
        );
        postAndAssertRecorded(settings, "ingestion-evt-settings");

        // 5. Authenticated 200 POST /api/tasks/123/execute WITH explicit targetIds=["123"]
        Map<String, Object> executeWithId = ingestionIngestPayload(
            "ingestion-evt-exec-123",
            "alice",
            "alice",
            "ingestion.tasks",
            "INGESTION_TASKS_EXECUTE",
            "执行接入任务",
            "EXECUTE",
            "ingestion.tasks",
            "123",
            "SUCCESS",
            "POST",
            "/api/tasks/123/execute",
            "10.10.4.5",
            "10.88.4.5",
            "数据接入 / 执行接入任务",
            null,
            200
        );
        postAndAssertRecorded(executeWithId, "ingestion-evt-exec-123");
        AuditEntry entryWithId = savedEntries.get(savedEntries.size() - 1);
        assertThat(entryWithId.getTargets())
            .hasSize(1)
            .allSatisfy(t -> {
                assertThat(t.getTargetTable()).isEqualTo("ingestion.tasks");
                assertThat(t.getTargetId()).isEqualTo("123");
            });
    }

    private void postAndAssertRecorded(Map<String, Object> payload, String eventId) throws Exception {
        mockMvc
            .perform(
                post("/api/audit-events")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(payload))
            )
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("RECORDED"))
            .andExpect(jsonPath("$.eventId").value(eventId));
    }

    private static Map<String, Object> ingestionIngestPayload(
        String eventId,
        String actor,
        String actorName,
        String module,
        String actionCode,
        String action,
        String operationType,
        String resourceType,
        String resourceId,
        String result,
        String httpMethod,
        String requestUri,
        String clientIp,
        String targetIp,
        String affectedFeature,
        String errorReason,
        int httpStatus
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", eventId);
        body.put("producer", "dts-ingestion");
        body.put("sourceSystem", "ingestion");
        body.put("occurredAt", "2026-12-06T08:50:00Z");
        body.put("actor", actor);
        body.put("actorName", actorName);
        body.put("module", module);
        body.put("moduleKey", module);
        body.put("moduleName", "数据接入");
        body.put("buttonCode", actionCode);
        body.put("operationCode", actionCode);
        body.put("operationName", action);
        body.put("summary", action);
        body.put("action", action);
        body.put("operationType", operationType);
        body.put("operationTypeCode", operationType);
        body.put("resourceType", resourceType);
        body.put("targetTable", resourceType);
        if (resourceId != null) {
            body.put("resourceId", resourceId);
            body.put("targetIds", List.of(resourceId));
        }
        body.put("result", result);
        body.put("httpMethod", httpMethod);
        body.put("requestUri", requestUri);
        body.put("clientIp", clientIp);
        body.put("targetIp", targetIp);
        body.put("affectedFeature", affectedFeature);
        if (errorReason != null) {
            body.put("errorReason", errorReason);
        }
        body.put("httpStatus", httpStatus);
        body.put("clientAgent", "JUnit");
        body.put("durationMs", 8L);
        return body;
    }
}
