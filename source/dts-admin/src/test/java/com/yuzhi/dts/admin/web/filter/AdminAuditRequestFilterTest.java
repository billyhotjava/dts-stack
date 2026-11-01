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
