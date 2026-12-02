package com.yuzhi.dts.admin.web.filter;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.admin.service.audit.*;
import com.yuzhi.dts.admin.web.rest.AdminAuditResponseAdvice;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.ServletException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class AdminAuditRequestFilterTest {
    private AuditV2Service audit;
    private SimpleMeterRegistry metrics;
    private AdminAuditRequestFilter filter;

    @BeforeEach
    void prepare() {
        audit = mock(AuditV2Service.class);
        metrics = new SimpleMeterRegistry();
        filter = new AdminAuditRequestFilter(audit, metrics);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("sysadmin", "unused",
            List.of(new SimpleGrantedAuthority("ROLE_SYS_ADMIN"))));
    }

    @AfterEach
    void clean() { SecurityContextHolder.clearContext(); metrics.close(); }

    @ParameterizedTest
    @CsvSource({
        "/api/admin/users,ADMIN_USER_LIST", "/api/admin/roles,ADMIN_ROLE_LIST",
        "/api/admin/roles/INST_DATA_OWNER/members,ADMIN_ROLE_MEMBER_VIEW",
        "/api/admin/ops/configs/feature.enabled,OPS_CONFIG_DETAIL_VIEW",
        "/api/admin/infra/data-lakes/test-logs,ADMIN_DATA_SOURCE_TEST_LOG_LIST",
        "/api/admin/infra/data-lakes/jdbc-drivers,ADMIN_JDBC_DRIVER_LIST",
        "/api/admin/infra/model-governance-policy,ADMIN_MODEL_GOVERNANCE_POLICY_VIEW",
        "/api/master-data/personnel/batches,ADMIN_PERSONNEL_BATCH_LIST",
        "/api/master-data/personnel/profiles,ADMIN_PERSONNEL_PROFILE_LIST",
        "/api/audit-entries/16082,ADMIN_AUDIT_LOG_VIEW"
    })
    void reviewedQueriesCannotBeSilencedByCaller(String uri, String code) throws Exception {
        var request = new MockHttpServletRequest("GET", uri);
        request.addHeader("X-Audit-Silent", "true");
        request.addParameter("auditSilent", "true");
        request.addParameter("password", "must-never-enter-audit");
        request.addParameter("page", "3");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
        var event = recorded();
        assertThat(event.buttonCode()).isEqualTo(code);
        assertThat(event.actorId()).isEqualTo("sysadmin");
        assertThat(event.result()).isEqualTo(AuditResultStatus.SUCCESS);
        assertThat(event.metadata().toString()).doesNotContain("must-never-enter-audit", "auditSilent");
        assertThat(event.metadata()).containsEntry("query", java.util.Map.of("page", "3"));
    }

    @ParameterizedTest
    @CsvSource({"PUT,/api/admin/ops/configs/missing,400", "POST,/api/workflows/templates,400",
        "PUT,/api/admin/infra/model-governance-policy,400", "GET,/api/admin/ops/configs,403",
        "POST,/api/admin/infra/data-lakes,400", "DELETE,/api/audit-entries,405",
        "POST,/api/master-data/personnel/import/api,400", "POST,/api/master-data/personnel/import/excel,400",
        "POST,/api/master-data/personnel/import/manual,400"})
    void rejectedOperationsAreRecordedWithTheirRealResult(String method, String uri, int status) throws Exception {
        filter.doFilter(new MockHttpServletRequest(method, uri), new MockHttpServletResponse(),
            (req, res) -> ((jakarta.servlet.http.HttpServletResponse)res).setStatus(status));
        assertThat(recorded().result()).isEqualTo(AuditResultStatus.FAILED);
        assertThat(recorded().metadata()).containsEntry("httpStatus", status);
        if (uri.startsWith("/api/master-data/personnel/import/")) {
            assertThat(recorded().targets()).as("a rejected import has no created batch ID").isEmpty();
        }
    }

    @Test
    void domainAcknowledgementPreventsDuplicateSuccessfulEvents() throws Exception {
        var request = new MockHttpServletRequest("PUT", "/api/admin/ops/configs/timeout");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) ->
            req.setAttribute(AdminAuditRequestState.RECORDED_RESULT, "SUCCESS"));
        verifyNoInteractions(audit);
    }

    @Test
    void failedResponseIsNotHiddenByAnEarlierSuccessEvent() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/admin/ops/configs");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            req.setAttribute(AdminAuditRequestState.RECORDED_RESULT, "SUCCESS");
            ((jakarta.servlet.http.HttpServletResponse)res).setStatus(403);
        });
        assertThat(recorded().result()).isEqualTo(AuditResultStatus.FAILED);
    }

    @Test
    void unhandledFailureIsAuditedAndTheOriginalExceptionSurvives() {
        var failure = new ServletException("not included in audit");
        assertThatThrownBy(() -> filter.doFilter(new MockHttpServletRequest("POST", "/api/workflows/templates"),
            new MockHttpServletResponse(), (req, res) -> { throw failure; })).isSameAs(failure);
        assertThat(recorded().metadata()).containsEntry("httpStatus", 500);
    }

    @Test
    void businessErrorWithHttp200IsNotMisreportedAsSuccess() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new RejectedController()).setControllerAdvice(new AdminAuditResponseAdvice())
            .addFilters(filter).build();
        mvc.perform(get("/api/workflows/templates/00000000-0000-0000-0000-000000000000")).andExpect(status().isOk());
        assertThat(recorded().result()).isEqualTo(AuditResultStatus.FAILED);
    }

    @Test
    void recordingFailureIsObservableWithoutHidingBusinessResult() throws Exception {
        when(audit.record(any())).thenThrow(new IllegalStateException("database unavailable"));
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/admin/users"), response, (req, res) -> {});
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("X-DTS-Audit-Status")).isEqualTo("unavailable");
        assertThat(metrics.get("dts.admin.audit.record.failure").counter().count()).isEqualTo(1);
    }

    @Test
    void backgroundIdentityAndServiceIngestEndpointsAreNotAuditedAsUserOperations() throws Exception {
        filter.doFilter(new MockHttpServletRequest("GET", "/api/admin/whoami"), new MockHttpServletResponse(), (req, res) -> {});
        filter.doFilter(new MockHttpServletRequest("POST", "/api/audit-events"), new MockHttpServletResponse(), (req, res) -> {});
        verifyNoInteractions(audit);
    }

    @Test
    void uncatalogued404And405EmitStructuredAuditEvents() throws Exception {
        var req404 = new MockHttpServletRequest("GET", "/api/admin/nonexistent-route");
        req404.setRemoteAddr("10.20.30.40");
        req404.setLocalAddr("10.88.0.21");
        filter.doFilter(req404, new MockHttpServletResponse(),
            (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(404));
        var event404 = recorded();
        assertThat(event404.result()).isEqualTo(AuditResultStatus.FAILED);
        assertThat(event404.clientIp()).isEqualTo("10.20.30.40");
        assertThat(event404.targetIp()).isEqualTo("10.88.0.21");
        assertThat(event404.affectedFeature()).contains("/api/admin/nonexistent-route");
        assertThat(event404.errorMessage()).contains("UNKNOWN_ROUTE");
        assertThat(event404.metadata()).containsEntry("httpStatus", 404).containsEntry("errorCode", "UNKNOWN_ROUTE");

        reset(audit);
        var req405 = new MockHttpServletRequest("DELETE", "/api/admin/users");
        req405.addHeader("X-Forwarded-For", "10.20.30.41");
        req405.setLocalAddr("10.88.0.22");
        filter.doFilter(req405, new MockHttpServletResponse(),
            (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(405));
        var event405 = recorded();
        assertThat(event405.result()).isEqualTo(AuditResultStatus.FAILED);
        assertThat(event405.clientIp()).isEqualTo("10.20.30.41");
        assertThat(event405.targetIp()).isEqualTo("10.88.0.22");
        assertThat(event405.affectedFeature()).contains("/api/admin/users");
        assertThat(event405.errorMessage()).contains("METHOD_NOT_ALLOWED");
        assertThat(event405.metadata()).containsEntry("httpStatus", 405).containsEntry("errorCode", "METHOD_NOT_ALLOWED");
    }

    @Test
    void unauthenticated401And503AndUncaught500EmitStructuredAuditEvents() throws Exception {
        SecurityContextHolder.clearContext();

        var req401 = new MockHttpServletRequest("GET", "/api/admin/users");
        req401.setRemoteAddr("10.20.30.50");
        req401.setLocalAddr("10.88.0.30");
        filter.doFilter(req401, new MockHttpServletResponse(),
            (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(401));
        var event401 = recorded();
        assertThat(event401.actorId()).isEqualTo("anonymous");
        assertThat(event401.result()).isEqualTo(AuditResultStatus.FAILED);
        assertThat(event401.clientIp()).isEqualTo("10.20.30.50");
        assertThat(event401.targetIp()).isEqualTo("10.88.0.30");
        assertThat(event401.affectedFeature()).isNotBlank();
        assertThat(event401.errorMessage()).contains("UNAUTHENTICATED");
        assertThat(event401.metadata()).containsEntry("httpStatus", 401).containsEntry("errorCode", "UNAUTHENTICATED");

        reset(audit);
        var req503 = new MockHttpServletRequest("GET", "/api/admin/uncatalogued-health");
        req503.setRemoteAddr("10.20.30.51");
        req503.setLocalAddr("10.88.0.31");
        filter.doFilter(req503, new MockHttpServletResponse(),
            (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(503));
        var event503 = recorded();
        assertThat(event503.actorId()).isEqualTo("anonymous");
        assertThat(event503.result()).isEqualTo(AuditResultStatus.FAILED);
        assertThat(event503.clientIp()).isEqualTo("10.20.30.51");
        assertThat(event503.targetIp()).isEqualTo("10.88.0.31");
        assertThat(event503.affectedFeature()).contains("/api/admin/uncatalogued-health");
        assertThat(event503.errorMessage()).contains("INTERNAL_ERROR");
        assertThat(event503.metadata()).containsEntry("httpStatus", 503).containsEntry("errorCode", "INTERNAL_ERROR");

        reset(audit);
        var req500 = new MockHttpServletRequest("POST", "/api/admin/uncatalogued-boom");
        req500.setRemoteAddr("10.20.30.52");
        req500.setLocalAddr("10.88.0.32");
        var boom = new IllegalStateException("sensitive internal stack message");
        assertThatThrownBy(() -> filter.doFilter(req500, new MockHttpServletResponse(), (req, res) -> { throw boom; }))
            .isSameAs(boom);
        var event500 = recorded();
        assertThat(event500.actorId()).isEqualTo("anonymous");
        assertThat(event500.result()).isEqualTo(AuditResultStatus.FAILED);
        assertThat(event500.clientIp()).isEqualTo("10.20.30.52");
        assertThat(event500.targetIp()).isEqualTo("10.88.0.32");
        assertThat(event500.affectedFeature()).contains("/api/admin/uncatalogued-boom");
        assertThat(event500.errorMessage()).contains("INTERNAL_ERROR").doesNotContain("sensitive internal stack message");
        assertThat(event500.metadata()).containsEntry("httpStatus", 500).containsEntry("errorCode", "INTERNAL_ERROR");
    }

    @Test
    void staticAssetsAndHealthProbesAreExcludedFromAdminAuditFilter() throws Exception {
        for (String uri : List.of("/management/health", "/management/health/liveness", "/actuator/prometheus", "/assets/main.js", "/static/logo.png")) {
            filter.doFilter(new MockHttpServletRequest("GET", uri), new MockHttpServletResponse(),
                (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(404));
        }
        verifyNoInteractions(audit);
    }

    private AuditActionRequest recorded() {
        var captor = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(audit).record(captor.capture());
        return captor.getValue();
    }

    @RestController
    static class RejectedController {
        @GetMapping("/api/workflows/templates/{id}")
        ApiResponse<Void> rejected() { return ApiResponse.error("not found"); }
    }
}
