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
import com.yuzhi.dts.admin.domain.audit.AuditActionCatalogEntry;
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
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
 * Non-mocked contract test wiring real {@link AuditIngestResource} ->
 * {@link AuditV2Service} -> {@link AuditRecorder} -> {@link AuditButtonRegistry} ->
 * {@link AuditActionCatalogService} with seeded {@link AuditActionCatalogEntry} rows
 * matching production Liquibase catalog definitions.
 */
class AuditIngestCatalogContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, AuditEntry> ingestedByKey = new HashMap<>();
    private final List<AuditEntry> savedEntries = new ArrayList<>();
    private final Map<String, AuditActionCatalogEntry> catalogEntries = new HashMap<>();

    private MockMvc mockMvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ingestedByKey.clear();
        savedEntries.clear();
        catalogEntries.clear();

        seedCatalog("analytics", "analytics.screen", "数据大屏", "SCREEN_CREATE", "新建大屏", "CREATE", "SCREEN", false);
        seedCatalog(
            "analytics",
            "analytics.dashboard",
            "分析仪表板",
            "VIS_DASHBOARD_EDIT",
            "编辑仪表板",
            "UPDATE",
            "DASHBOARD",
            false
        );
        seedCatalog(
            "analytics",
            "analytics.semantic",
            "自助BI与语义层",
            "SEMANTIC_VDS_CREATE",
            "创建虚拟数据集",
            "CREATE",
            "SEMANTIC_VDS",
            false
        );
        seedCatalog(
            "analytics",
            "analytics.semantic",
            "自助BI与语义层",
            "SEMANTIC_MODEL_DELETE",
            "删除语义模型",
            "DELETE",
            "SEMANTIC",
            false
        );
        seedCatalog(
            "platform",
            "platform.modeling",
            "模型管理",
            "MODELING_GOVERNANCE_POLICY_UPDATE",
            "修改模型发布治理策略",
            "UPDATE",
            "model_governance_policy",
            true
        );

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
            .thenAnswer(inv -> {
                String source = inv.<String>getArgument(0).trim().toLowerCase(Locale.ROOT);
                String code = inv.<String>getArgument(1).trim().toUpperCase(Locale.ROOT);
                return Optional.ofNullable(catalogEntries.get(source + "|" + code));
            });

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
        when(authenticator.authenticate(any()))
            .thenAnswer(inv -> {
                HttpServletRequest req = inv.getArgument(0);
                String svc = req != null ? req.getHeader("X-DTS-Service") : null;
                if (svc == null || svc.isBlank()) {
                    svc = "dts-analytics";
                }
                return new Decision(true, svc, "valid token");
            });

        AdminKeycloakUserRepository userRepository = mock(AdminKeycloakUserRepository.class);
        AdminKeycloakUser alice = new AdminKeycloakUser();
        alice.setUsername("alice");
        alice.setFullName("Alice");
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(alice));

        AdminKeycloakUser xiezm = new AdminKeycloakUser();
        xiezm.setUsername("xiezm");
        xiezm.setFullName("XieZM");
        when(userRepository.findByUsernameIgnoreCase("xiezm")).thenReturn(Optional.of(xiezm));

        AuditIngestProperties properties = new AuditIngestProperties();
        properties.setContainerCidrs(List.of("172.16.0.0/12"));

        mockMvc = MockMvcBuilders
            .standaloneSetup(new AuditIngestResource(idempotencyService, authenticator, userRepository, properties))
            .build();
    }

    @Test
    void acceptsUnauthenticatedPreFilter401AnalyticsCreatePayloadsWhenCatalogDisallowsEmptyTargets() throws Exception {
        Map<String, Object> screen401 = analyticsPayload(
            "analytics-401-screen-create",
            "unauthenticated",
            "未认证请求",
            "analytics.screen",
            "SCREEN_CREATE",
            "新增大屏",
            "CREATE",
            "SCREEN",
            "FAILED",
            "POST",
            "/api/screen",
            "10.10.9.1",
            "10.88.9.1",
            "新增大屏",
            "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)",
            401
        );
        postAndExpect("dts-analytics", screen401, 201, "RECORDED");

        AuditEntry saved = savedEntries.get(savedEntries.size() - 1);
        assertThat(saved.getSourceSystem()).isEqualTo("analytics");
        assertThat(saved.getModuleKey()).isEqualTo("analytics.screen");
        assertThat(saved.getActorId()).isEqualTo("unauthenticated");
        assertThat(saved.getResult()).isEqualTo("FAILED");
        assertThat(saved.getHttpStatus()).isEqualTo(401);
        assertThat(saved.getTargetIp()).isEqualTo("10.88.9.1");
        assertThat(saved.getErrorMessage()).contains("UNAUTHENTICATED");
        assertThat(saved.getMetadata()).doesNotContainKey("classificationReason");
        assertThat(saved.getTargets()).isEmpty();

        Map<String, Object> dashboard401 = analyticsPayload(
            "analytics-401-dashboard-edit",
            "unauthenticated",
            "未认证请求",
            "analytics.dashboard",
            "VIS_DASHBOARD_EDIT",
            "修改仪表板",
            "UPDATE",
            "analytics.dashboard",
            "FAILED",
            "POST",
            "/api/dashboard",
            "10.10.9.2",
            "10.88.9.2",
            "修改仪表板",
            "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)",
            401
        );
        postAndExpect("dts-analytics", dashboard401, 201, "RECORDED");

        Map<String, Object> vds403 = analyticsPayload(
            "analytics-403-vds-create",
            "unauthenticated",
            "未认证请求",
            "analytics.semantic",
            "SEMANTIC_VDS_CREATE",
            "新增语义模型",
            "CREATE",
            "analytics.semantic",
            "FAILED",
            "POST",
            "/api/semantic/vds",
            "10.10.9.3",
            "10.88.9.3",
            "新增语义模型",
            "ACCESS_DENIED: 无权访问该资源 (HTTP 403)",
            403
        );
        postAndExpect("dts-analytics", vds403, 201, "RECORDED");
    }

    @Test
    void acceptsSingletonGovernancePolicyUpdateWithEmptyTargetsOnBoth200And403() throws Exception {
        Map<String, Object> forbidden = platformGovernancePolicyPayload(
            "platform-gov-policy-403",
            "alice",
            "FAILED",
            403,
            "ACCESS_DENIED: 无权访问该资源 (HTTP 403)"
        );
        postAndExpect("dts-platform", forbidden, 201, "RECORDED");

        AuditEntry saved403 = savedEntries.get(savedEntries.size() - 1);
        assertThat(saved403.getSourceSystem()).isEqualTo("platform");
        assertThat(saved403.getModuleKey()).isEqualTo("platform.modeling");
        assertThat(saved403.getOperationCode()).isEqualTo("MODELING_GOVERNANCE_POLICY_UPDATE");
        assertThat(saved403.getActorId()).isEqualTo("alice");
        assertThat(saved403.getResult()).isEqualTo("FAILED");
        assertThat(saved403.getHttpStatus()).isEqualTo(403);
        assertThat(saved403.getTargets()).isEmpty();

        Map<String, Object> success = platformGovernancePolicyPayload(
            "platform-gov-policy-200",
            "alice",
            "SUCCESS",
            200,
            null
        );
        postAndExpect("dts-platform", success, 201, "RECORDED");

        AuditEntry saved200 = savedEntries.get(savedEntries.size() - 1);
        assertThat(saved200.getResult()).isEqualTo("SUCCESS");
        assertThat(saved200.getHttpStatus()).isEqualTo(200);
        assertThat(saved200.getTargets()).isEmpty();
    }

    @Test
    void preservesAuthenticatedTargetRequired500AndAnonymous422Rejections() throws Exception {
        Map<String, Object> xiezmDelete = analyticsPayload(
            "analytics-xiezm-delete-500",
            "xiezm",
            "XieZM",
            "analytics.semantic",
            "SEMANTIC_MODEL_DELETE",
            "删除语义模型",
            "DELETE",
            "SEMANTIC",
            "FAILED",
            "DELETE",
            "/api/semantic/models",
            "10.10.9.4",
            "10.88.9.4",
            "删除语义模型",
            "INTERNAL_ERROR: 服务内部处理失败 (HTTP 500)",
            500
        );
        mockMvc
            .perform(
                post("/api/audit-events")
                    .header("X-DTS-Service", "dts-analytics")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(xiezmDelete))
            )
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.status").value("INTERNAL_ERROR"));

        Map<String, Object> anonymousFailed = analyticsPayload(
            "analytics-anonymous-422",
            "anonymous",
            "anonymous",
            "analytics.screen",
            "SCREEN_CREATE",
            "新增大屏",
            "CREATE",
            "SCREEN",
            "FAILED",
            "POST",
            "/api/screen",
            "10.10.9.5",
            "10.88.9.5",
            "新增大屏",
            "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)",
            401
        );
        mockMvc
            .perform(
                post("/api/audit-events")
                    .header("X-DTS-Service", "dts-analytics")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(anonymousFailed))
            )
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.status").value("REJECTED_NON_USER_ACTOR"));

        Map<String, Object> unauthenticatedSuccess = analyticsPayload(
            "analytics-unauthenticated-success-422",
            "unauthenticated",
            "未认证请求",
            "analytics.screen",
            "SCREEN_CREATE",
            "新增大屏",
            "CREATE",
            "SCREEN",
            "SUCCESS",
            "POST",
            "/api/screen",
            "10.10.9.6",
            "10.88.9.6",
            "新增大屏",
            null,
            200
        );
        mockMvc
            .perform(
                post("/api/audit-events")
                    .header("X-DTS-Service", "dts-analytics")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(unauthenticatedSuccess))
            )
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.status").value("REJECTED_NON_USER_ACTOR"));
    }

    private void postAndExpect(String service, Map<String, Object> body, int expectedStatus, String expectedResultStatus)
        throws Exception {
        mockMvc
            .perform(
                post("/api/audit-events")
                    .header("X-DTS-Service", service)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(body))
            )
            .andExpect(status().is(expectedStatus))
            .andExpect(jsonPath("$.status").value(expectedResultStatus))
            .andExpect(jsonPath("$.eventId").value(String.valueOf(body.get("eventId"))));
    }

    private void seedCatalog(
        String sourceSystem,
        String moduleKey,
        String moduleName,
        String actionCode,
        String operationName,
        String operationKind,
        String resourceType,
        boolean allowEmptyTargets
    ) {
        AuditActionCatalogEntry entry = new AuditActionCatalogEntry();
        entry.setSourceSystem(sourceSystem);
        entry.setActionCode(actionCode);
        entry.setModuleKey(moduleKey);
        entry.setModuleName(moduleName);
        entry.setOperationCode(actionCode);
        entry.setOperationName(operationName);
        entry.setOperationKind(operationKind);
        entry.setResourceType(resourceType);
        entry.setAllowEmptyTargets(allowEmptyTargets);
        entry.setEnabled(true);
        catalogEntries.put(
            sourceSystem.toLowerCase(Locale.ROOT) + "|" + actionCode.toUpperCase(Locale.ROOT),
            entry
        );
    }

    private static Map<String, Object> analyticsPayload(
        String eventId,
        String actor,
        String actorName,
        String module,
        String actionCode,
        String action,
        String operationType,
        String resourceType,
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
        body.put("producer", "dts-analytics");
        body.put("sourceSystem", "analytics");
        body.put("occurredAt", "2026-12-06T09:15:00Z");
        body.put("actor", actor);
        body.put("actorName", actorName);
        body.put("module", module);
        body.put("buttonCode", actionCode);
        body.put("operationCode", actionCode);
        body.put("operationName", action);
        body.put("summary", action);
        body.put("action", action);
        body.put("operationType", operationType);
        body.put("operationTypeCode", operationType);
        body.put("resourceType", resourceType);
        body.put("targetTable", resourceType);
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
        body.put("latencyMs", 6);
        return body;
    }

    private static Map<String, Object> platformGovernancePolicyPayload(
        String eventId,
        String actor,
        String result,
        int httpStatus,
        String errorReason
    ) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("actionCode", "MODELING_GOVERNANCE_POLICY_UPDATE");
        metadata.put("httpStatus", httpStatus);
        metadata.put("targetIp", "10.88.1.20");
        metadata.put("sourceIp", "10.10.1.20");
        metadata.put("affectedFeature", "修改模型发布治理策略");
        if (errorReason != null) {
            metadata.put("errorReason", errorReason);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", eventId);
        body.put("producer", "dts-platform");
        body.put("sourceSystem", "platform");
        body.put("occurredAt", "2026-12-06T09:15:00Z");
        body.put("actor", actor);
        body.put("module", "platform.modeling");
        body.put("action", "修改模型发布治理策略");
        body.put("summary", "修改模型发布治理策略");
        body.put("operationType", "UPDATE");
        body.put("operationTypeCode", "UPDATE");
        body.put("resourceType", "model_governance_policy");
        body.put("targetTable", "model_governance_policy");
        body.put("result", result);
        body.put("httpMethod", "PUT");
        body.put("requestUri", "/api/internal/modeling/governance-policy");
        body.put("clientIp", "10.10.1.20");
        body.put("targetIp", "10.88.1.20");
        body.put("affectedFeature", "修改模型发布治理策略");
        if (errorReason != null) {
            body.put("errorReason", errorReason);
        }
        body.put("httpStatus", httpStatus);
        body.put("buttonCode", "MODELING_GOVERNANCE_POLICY_UPDATE");
        body.put("operationCode", "MODELING_GOVERNANCE_POLICY_UPDATE");
        body.put("metadata", metadata);
        return body;
    }
}
