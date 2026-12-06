package com.yuzhi.dts.platform.web.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AuditProperties;
import com.yuzhi.dts.platform.repository.audit.PlatformAuditOutboxRepository;
import com.yuzhi.dts.platform.service.audit.AuditFlowManager;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService;
import com.yuzhi.dts.platform.service.audit.AuditTenantResolver;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class AuditLoggingFilterTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void shouldRecordAuthenticatedReadFallbackForPageListOperations() throws Exception {
        AuditForwarderService forwarder = mock(AuditForwarderService.class);
        AuditLoggingFilter filter = new AuditLoggingFilter(mockProvider(forwarder), mock(AuditFlowManager.class), false);
        authenticate("opadmin");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/governance/issues");
        request.setQueryString("page=0&size=20");
        request.addParameter("page", "0");
        request.addParameter("size", "20");
        request.addHeader("X-Forwarded-For", "223.86.189.127, 172.19.0.11");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {});

        ArgumentCaptor<AuditForwarderService.PendingAuditEvent> captor = ArgumentCaptor.forClass(
            AuditForwarderService.PendingAuditEvent.class
        );
        verify(forwarder).record(captor.capture());
        AuditForwarderService.PendingAuditEvent event = captor.getValue();
        assertThat(event.actor).isEqualTo("opadmin");
        assertThat(event.httpMethod).isEqualTo("GET");
        assertThat(event.action).contains("查看");
        assertThat(event.clientIp).isEqualTo("223.86.189.127");
        assertThat((java.util.Map<String, Object>) event.payload)
            .containsEntry("queryKeys", List.of("page", "size"))
            .doesNotContainKey("query");
    }

    @Test
    void shouldRecordPriorityExportEvenWhenEndpointIsOtherwiseSupplementary() throws Exception {
        AuditForwarderService forwarder = mock(AuditForwarderService.class);
        AuditLoggingFilter filter = new AuditLoggingFilter(mockProvider(forwarder), mock(AuditFlowManager.class), false);
        authenticate("opadmin");

        AuditForwarderService.PendingAuditEvent event = perform(filter, forwarder, "GET", "/api/catalog/classification-mapping/export");

        assertThat(event.action).isEqualTo("导出密级映射");
        assertThat(event.operationType).isEqualTo("EXPORT");
        assertThat(event.resourceType).isEqualTo("classification-mapping");
    }

    @Test
    void shouldClassifyPriorityWriteOperationsWithChineseActionTypes() throws Exception {
        AuditForwarderService forwarder = mock(AuditForwarderService.class);
        AuditLoggingFilter filter = new AuditLoggingFilter(mockProvider(forwarder), mock(AuditFlowManager.class), false);
        authenticate("opadmin");

        AuditForwarderService.PendingAuditEvent sync = perform(filter, forwarder, "POST", "/api/catalog/sync");
        assertThat(sync.action).isEqualTo("同步同步任务");
        assertThat(sync.operationType).isEqualTo("REFRESH");
        reset(forwarder);

        AuditForwarderService.PendingAuditEvent approve = perform(filter, forwarder, "POST", "/api/catalog/access/tasks/7/approve");
        assertThat(approve.action).isEqualTo("审批数据集访问审批");
        assertThat(approve.operationType).isEqualTo("APPROVE");
        assertThat(approve.resourceId).isEqualTo("7");
        reset(forwarder);

        AuditForwarderService.PendingAuditEvent publish = perform(filter, forwarder, "POST", "/api/governance/indicators/42/publish");
        assertThat(publish.action).isEqualTo("发布指标");
        assertThat(publish.operationType).isEqualTo("PUBLISH");
        assertThat(publish.resourceId).isEqualTo("42");
    }

    @Test
    void shouldKeepSpecificExplorePreviewSemanticBeforeGenericQueryHint() throws Exception {
        AuditForwarderService forwarder = mock(AuditForwarderService.class);
        AuditLoggingFilter filter = new AuditLoggingFilter(mockProvider(forwarder), mock(AuditFlowManager.class), false);
        authenticate("opadmin");

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/explore/query/preview");
        request.setContentType("application/json");
        request.setContent("{\"datasetId\":\"ds-1\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> req.getInputStream().readAllBytes());

        ArgumentCaptor<AuditForwarderService.PendingAuditEvent> captor = ArgumentCaptor.forClass(
            AuditForwarderService.PendingAuditEvent.class
        );
        verify(forwarder).record(captor.capture());
        assertThat(captor.getValue().action).isEqualTo("预览数据集");
        assertThat(captor.getValue().resourceId).isEqualTo("ds-1");
    }

    @Test
    void shouldKeepSupplementaryReadsOutOfFallbackAudit() throws Exception {
        AuditForwarderService forwarder = mock(AuditForwarderService.class);
        AuditLoggingFilter filter = new AuditLoggingFilter(mockProvider(forwarder), mock(AuditFlowManager.class), false);
        authenticate("opadmin");

        for (String uri : List.of(
            "/api/directory/users",
            "/api/forward-auth",
            "/api/menu/tree",
            "/api/infra/screen-fonts",
            "/api/infra/screen-fonts/font-1.woff2",
            "/api/infra/screen-images",
            "/api/catalog/domains/123/asset-stats",
            "/api/catalog/domain/asset-stats",
            "/api/workbench/options"
        )) {
            reset(forwarder);
            MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
            request.setQueryString("keyword=test1");
            request.addParameter("keyword", "test1");

            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});

            verify(forwarder, never()).record(org.mockito.ArgumentMatchers.any(AuditForwarderService.PendingAuditEvent.class));
        }
    }

    @Test
    void authenticatedWriterCannotSuppressFallbackAuditWithClientControlledFlags() throws Exception {
        AuditForwarderService forwarder = mock(AuditForwarderService.class);
        AuditLoggingFilter filter = new AuditLoggingFilter(mockProvider(forwarder), mock(AuditFlowManager.class), false);
        authenticate("opadmin");

        MockHttpServletRequest headerRequest = new MockHttpServletRequest("POST", "/api/modeling/model-specs");
        headerRequest.addHeader("X-Audit-Silent", "true");
        filter.doFilter(headerRequest, new MockHttpServletResponse(), (req, res) -> {});
        verify(forwarder).record(org.mockito.ArgumentMatchers.any(AuditForwarderService.PendingAuditEvent.class));

        reset(forwarder);
        MockHttpServletRequest parameterRequest = new MockHttpServletRequest("DELETE", "/api/modeling/model-specs/model-1");
        parameterRequest.addParameter("auditSilent", "true");
        filter.doFilter(parameterRequest, new MockHttpServletResponse(), (req, res) -> {});
        verify(forwarder).record(org.mockito.ArgumentMatchers.any(AuditForwarderService.PendingAuditEvent.class));
    }

    @Test
    void unauthenticatedFailedApiGetAndMethodMismatchEmitStructuredAuditEvents() throws Exception {
        AuditForwarderService forwarder = mock(AuditForwarderService.class);
        AuditLoggingFilter filter = new AuditLoggingFilter(mockProvider(forwarder), mock(AuditFlowManager.class), false);
        SecurityContextHolder.clearContext();

        // 401 on GET /api/catalog/datasets without authentication
        MockHttpServletRequest req401 = new MockHttpServletRequest("GET", "/api/catalog/datasets");
        req401.setRemoteAddr("10.10.1.10");
        req401.setLocalAddr("10.88.1.10");
        filter.doFilter(req401, new MockHttpServletResponse(), (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(401));
        AuditForwarderService.PendingAuditEvent ev401 = captureSingle(forwarder);
        assertThat(ev401.result).isEqualTo("FAILED");
        assertThat(ev401.actor).isEqualTo("unauthenticated");
        assertThat(ev401.clientIp).isEqualTo("10.10.1.10");
        assertThat(ev401.metadata)
            .containsEntry("sourceIp", "10.10.1.10")
            .containsEntry("targetIp", "10.88.1.10")
            .containsEntry("errorCode", "UNAUTHENTICATED");
        assertThat(String.valueOf(ev401.metadata.get("errorReason"))).contains("UNAUTHENTICATED");
        assertThat(String.valueOf(ev401.metadata.get("affectedFeature"))).isNotBlank();

        // 404 on unauthenticated GET /api/does-not-exist
        reset(forwarder);
        MockHttpServletRequest req404 = new MockHttpServletRequest("GET", "/api/does-not-exist");
        req404.addHeader("X-Forwarded-For", "10.10.1.11");
        req404.setLocalAddr("10.88.1.11");
        filter.doFilter(req404, new MockHttpServletResponse(), (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(404));
        AuditForwarderService.PendingAuditEvent ev404 = captureSingle(forwarder);
        assertThat(ev404.result).isEqualTo("FAILED");
        assertThat(ev404.clientIp).isEqualTo("10.10.1.11");
        assertThat(ev404.metadata)
            .containsEntry("targetIp", "10.88.1.11")
            .containsEntry("errorCode", "UNKNOWN_ROUTE");
        assertThat(String.valueOf(ev404.metadata.get("errorReason"))).contains("UNKNOWN_ROUTE");
        assertThat(String.valueOf(ev404.metadata.get("affectedFeature"))).isNotBlank();

        // 405 on HEAD /api/catalog/datasets (non-GET/POST method)
        reset(forwarder);
        MockHttpServletRequest req405 = new MockHttpServletRequest("HEAD", "/api/catalog/datasets");
        req405.setRemoteAddr("10.10.1.12");
        req405.setLocalAddr("10.88.1.12");
        filter.doFilter(req405, new MockHttpServletResponse(), (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(405));
        AuditForwarderService.PendingAuditEvent ev405 = captureSingle(forwarder);
        assertThat(ev405.result).isEqualTo("FAILED");
        assertThat(ev405.clientIp).isEqualTo("10.10.1.12");
        assertThat(ev405.metadata)
            .containsEntry("targetIp", "10.88.1.12")
            .containsEntry("errorCode", "METHOD_NOT_ALLOWED");
        assertThat(String.valueOf(ev405.metadata.get("errorReason"))).contains("METHOD_NOT_ALLOWED");
        assertThat(String.valueOf(ev405.metadata.get("affectedFeature"))).isNotBlank();

        // 503 on GET /api/ops/metrics/resources
        reset(forwarder);
        MockHttpServletRequest req503 = new MockHttpServletRequest("GET", "/api/ops/metrics/resources");
        req503.setRemoteAddr("10.10.1.13");
        req503.setLocalAddr("10.88.1.13");
        filter.doFilter(req503, new MockHttpServletResponse(), (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(503));
        AuditForwarderService.PendingAuditEvent ev503 = captureSingle(forwarder);
        assertThat(ev503.result).isEqualTo("FAILED");
        assertThat(ev503.clientIp).isEqualTo("10.10.1.13");
        assertThat(ev503.metadata)
            .containsEntry("targetIp", "10.88.1.13")
            .containsEntry("errorCode", "INTERNAL_ERROR");
        assertThat(String.valueOf(ev503.metadata.get("errorReason"))).contains("INTERNAL_ERROR");
        assertThat(String.valueOf(ev503.metadata.get("affectedFeature"))).isNotBlank();
    }

    @Test
    void uncaughtExceptionOnUnauthenticatedApiGetAndErrorDispatchAreAuditedWithoutMessageLeak() throws Exception {
        AuditForwarderService forwarder = mock(AuditForwarderService.class);
        AuditLoggingFilter filter = new AuditLoggingFilter(mockProvider(forwarder), mock(AuditFlowManager.class), false);
        SecurityContextHolder.clearContext();

        MockHttpServletRequest req500 = new MockHttpServletRequest("GET", "/api/catalog/datasets");
        req500.setRemoteAddr("10.10.1.20");
        req500.setLocalAddr("10.88.1.20");
        RuntimeException boom = new IllegalStateException("secret sql credential");
        assertThatThrownBy(() ->
            filter.doFilter(req500, new MockHttpServletResponse(), (req, res) -> {
                throw boom;
            })
        ).isSameAs(boom);

        AuditForwarderService.PendingAuditEvent ev500 = captureSingle(forwarder);
        assertThat(ev500.result).isEqualTo("FAILED");
        assertThat(ev500.actor).isEqualTo("unauthenticated");
        assertThat(ev500.clientIp).isEqualTo("10.10.1.20");
        assertThat(ev500.metadata)
            .containsEntry("targetIp", "10.88.1.20")
            .containsEntry("errorCode", "UNHANDLED_REQUEST_EXCEPTION");
        assertThat(String.valueOf(ev500.metadata.get("errorReason")))
            .contains("UNHANDLED_REQUEST_EXCEPTION")
            .doesNotContain("secret sql credential");
        assertThat(String.valueOf(ev500.payload)).doesNotContain("secret sql credential");

        // Error dispatch to /error carrying original API URI is captured (not skipped)
        reset(forwarder);
        MockHttpServletRequest errDispatch = new MockHttpServletRequest("GET", "/error");
        errDispatch.setDispatcherType(DispatcherType.ERROR);
        errDispatch.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/catalog/datasets");
        errDispatch.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 401);
        errDispatch.setRemoteAddr("10.10.1.21");
        errDispatch.setLocalAddr("10.88.1.21");
        filter.doFilter(errDispatch, new MockHttpServletResponse(), (req, res) -> {});

        AuditForwarderService.PendingAuditEvent evErr = captureSingle(forwarder);
        assertThat(evErr.requestUri).isEqualTo("/api/catalog/datasets");
        assertThat(evErr.result).isEqualTo("FAILED");
        assertThat(evErr.metadata)
            .containsEntry("targetIp", "10.88.1.21")
            .containsEntry("errorCode", "UNAUTHENTICATED");
    }

    @Test
    void unauthenticatedFailedApiEventIsEnqueuedByRealAuditForwarderService() throws Exception {
        PlatformAuditOutboxRepository outbox = mock(PlatformAuditOutboxRepository.class);
        when(outbox.enqueue(any())).thenReturn(UUID.randomUUID());
        AuditProperties props = new AuditProperties();
        props.setEnabled(true);
        props.setTenancyMode(AuditProperties.TenancyMode.SINGLE_TENANT);
        props.setTenantId("gap22-test");
        ObjectMapper mapper = new ObjectMapper();
        AuditForwarderService realForwarder = new AuditForwarderService(props, outbox, mapper, new AuditTenantResolver(props));
        AuditLoggingFilter filter = new AuditLoggingFilter(mockProvider(realForwarder), mock(AuditFlowManager.class), false);
        SecurityContextHolder.clearContext();

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/catalog/datasets");
        request.setRemoteAddr("10.10.1.30");
        request.setLocalAddr("10.88.1.30");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(401));

        ArgumentCaptor<PlatformAuditOutboxRepository.EnqueueCommand> captor = ArgumentCaptor.forClass(
            PlatformAuditOutboxRepository.EnqueueCommand.class
        );
        verify(outbox).enqueue(captor.capture());
        var body = mapper.readTree(captor.getValue().bodyJson());
        assertThat(body.path("actor").asText()).isEqualTo("unauthenticated");
        assertThat(body.path("result").asText()).isEqualTo("FAILED");
        assertThat(body.path("httpStatus").asInt()).isEqualTo(401);
        assertThat(body.path("clientIp").asText()).isEqualTo("10.10.1.30");
        assertThat(body.path("targetIp").asText()).isEqualTo("10.88.1.30");
        assertThat(body.path("errorReason").asText()).contains("UNAUTHENTICATED");
        assertThat(body.path("affectedFeature").asText()).isNotBlank();
    }

    @Test
    void modelingIdentityFilterRejectionIsAuditedOnceWithoutDoubleLogging() throws Exception {
        AuditForwarderService forwarder = mock(AuditForwarderService.class);
        AuditLoggingFilter auditFilter = new AuditLoggingFilter(mockProvider(forwarder), mock(AuditFlowManager.class), false);
        var auditService = new com.yuzhi.dts.platform.service.audit.AuditService(
            mockProvider(forwarder),
            mock(com.yuzhi.dts.common.audit.AuditActionCatalog.class),
            mock(com.yuzhi.dts.platform.security.session.PortalSessionRegistry.class),
            new ObjectMapper(),
            new com.yuzhi.dts.platform.service.audit.OperationTypeNormalizer(),
            mock(com.yuzhi.dts.platform.service.audit.PkiContextEnricher.class)
        );
        var permissionAudit = new com.yuzhi.dts.platform.service.modeling.ModelingPermissionAudit(auditService);
        var directory = mock(com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.class);
        var access = mock(com.yuzhi.dts.platform.service.modeling.ModelSpecAccessService.class);
        var identityFilter = new com.yuzhi.dts.platform.security.modeling.ModelingIdentityFilter(
            new com.yuzhi.dts.platform.security.modeling.ModelingIdentityService(directory),
            new ObjectMapper(),
            permissionAudit,
            access
        );

        // Case 1: unauthenticated / missing directory_user_id on authenticated principal -> 401 recorded once
        authenticate("alice");
        MockHttpServletRequest req401 = new MockHttpServletRequest("POST", "/api/modeling/model-specs");
        req401.setRemoteAddr("10.10.2.10");
        req401.setLocalAddr("10.88.2.10");
        MockHttpServletResponse res401 = new MockHttpServletResponse();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(req401, res401)
        );
        try {
            auditFilter.doFilter(req401, res401, (req, res) ->
                identityFilter.doFilter(req, res, (r, s) -> {
                    throw new AssertionError("Should not reach downstream chain");
                })
            );
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
        assertThat(res401.getStatus()).isEqualTo(401);
        AuditForwarderService.PendingAuditEvent ev401 = captureSingle(forwarder);
        assertThat(ev401.actor).isEqualTo("alice");
        assertThat(ev401.result).isEqualTo("FAILED");
        assertThat(ev401.metadata)
            .containsEntry("httpStatus", 401)
            .containsEntry("targetIp", "10.88.2.10")
            .containsEntry("errorCode", "MODELING_REAUTHENTICATION_REQUIRED");
        assertThat(String.valueOf(ev401.metadata.get("errorReason"))).contains("MODELING_REAUTHENTICATION_REQUIRED");
        assertThat(String.valueOf(ev401.metadata.get("affectedFeature"))).isNotBlank();
    }

    private AuditForwarderService.PendingAuditEvent captureSingle(AuditForwarderService forwarder) {
        ArgumentCaptor<AuditForwarderService.PendingAuditEvent> captor = ArgumentCaptor.forClass(
            AuditForwarderService.PendingAuditEvent.class
        );
        verify(forwarder).record(captor.capture());
        return captor.getValue();
    }

    private AuditForwarderService.PendingAuditEvent perform(
        AuditLoggingFilter filter,
        AuditForwarderService forwarder,
        String method,
        String uri
    ) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.addHeader("X-Forwarded-For", "223.86.189.127, 172.19.0.11");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});

        ArgumentCaptor<AuditForwarderService.PendingAuditEvent> captor = ArgumentCaptor.forClass(
            AuditForwarderService.PendingAuditEvent.class
        );
        verify(forwarder).record(captor.capture());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<AuditForwarderService> mockProvider(AuditForwarderService forwarder) {
        ObjectProvider<AuditForwarderService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(forwarder);
        return provider;
    }

    private void authenticate(String username) {
        SecurityContextHolder
            .getContext()
            .setAuthentication(
                new UsernamePasswordAuthenticationToken(
                    username,
                    "n/a",
                    List.of(new SimpleGrantedAuthority("ROLE_USER"))
                )
            );
    }
}
