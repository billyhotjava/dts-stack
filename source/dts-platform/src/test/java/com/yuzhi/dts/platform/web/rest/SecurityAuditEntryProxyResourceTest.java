package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.admin.gateway.audit.AdminAuditGateway;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class SecurityAuditEntryProxyResourceTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listShouldReturnGatewayDataThroughPlatformApi() {
        AdminAuditGateway gateway = mock(AdminAuditGateway.class);
        when(gateway.list(Map.of("page", "1"), "Bearer t")).thenReturn(Map.of("items", 1));

        SecurityAuditEntryProxyResource resource = new SecurityAuditEntryProxyResource(gateway, mock(AuditService.class), null);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer t");

        ApiResponse<Object> response = resource.list(Map.of("page", "1"), request);

        assertThat(response.getData()).isEqualTo(Map.of("items", 1));
        verify(gateway).list(Map.of("page", "1"), "Bearer t");
    }

    @Test
    void exportShouldStreamGatewayCsv() throws IOException {
        AdminAuditGateway gateway = mock(AdminAuditGateway.class);
        when(gateway.export(Map.of("keyword", "alice"), "Bearer t")).thenReturn("a,b\n1,2\n".getBytes());

        SecurityAuditEntryProxyResource resource = new SecurityAuditEntryProxyResource(gateway, mock(AuditService.class), null);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer t");
        MockHttpServletResponse response = new MockHttpServletResponse();

        resource.export(Map.of("keyword", "alice"), request, response);

        assertThat(response.getContentAsString()).isEqualTo("a,b\n1,2\n");
        assertThat(response.getHeader("Content-Disposition")).isEqualTo("attachment; filename=audit-logs.csv");
        verify(gateway).export(Map.of("keyword", "alice"), "Bearer t");
    }

    @Test
    void triadRoleRoutesToFullAuditWithUserBearerAndAllowsDetail() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "auditadmin",
                "n/a",
                List.of(new SimpleGrantedAuthority(AuthoritiesConstants.AUDITOR_ADMIN))
            )
        );
        AdminAuditGateway gateway = mock(AdminAuditGateway.class);
        when(gateway.list(Map.of("page", "0"), "Bearer triad-jwt")).thenReturn(Map.of("content", List.of(), "totalElements", 0));
        when(gateway.get("42", "Bearer triad-jwt")).thenReturn(Map.of("id", 42));

        SecurityAuditEntryProxyResource resource = new SecurityAuditEntryProxyResource(gateway, mock(AuditService.class), null);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer triad-jwt");

        ApiResponse<Object> listRes = resource.list(Map.of("page", "0"), request);
        ApiResponse<Object> detailRes = resource.get("42", request);

        assertThat(listRes.getData()).isEqualTo(Map.of("content", List.of(), "totalElements", 0));
        assertThat(detailRes.getData()).isEqualTo(Map.of("id", 42));
        verify(gateway).list(Map.of("page", "0"), "Bearer triad-jwt");
        verify(gateway).get("42", "Bearer triad-jwt");
    }

    @Test
    void opsPrivilegedRoleRoutesToSanitizedFaultSummaryChannelAndRejectsDetail() throws IOException {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "opadmin",
                "n/a",
                List.of(new SimpleGrantedAuthority(AuthoritiesConstants.OP_ADMIN))
            )
        );
        AdminAuditGateway gateway = mock(AdminAuditGateway.class);
        when(gateway.listOpsErrorLogs(Map.of("keyword", "失败")))
            .thenReturn(Map.of("content", List.of(Map.of("id", 7, "result", "FAILED")), "totalElements", 1));
        when(gateway.exportOpsErrorLogs(Map.of("keyword", "失败"))).thenReturn("id,result\n7,FAILED\n".getBytes());

        SecurityAuditEntryProxyResource resource = new SecurityAuditEntryProxyResource(gateway, mock(AuditService.class), null);
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        ApiResponse<Object> listRes = resource.list(Map.of("keyword", "失败"), request);
        @SuppressWarnings("unchecked")
        Map<String, Object> listData = (Map<String, Object>) listRes.getData();
        assertThat(listData).containsEntry("faultSummaryOnly", true);
        verify(gateway).listOpsErrorLogs(Map.of("keyword", "失败"));

        resource.export(Map.of("keyword", "失败"), request, response);
        assertThat(response.getContentAsString()).isEqualTo("id,result\n7,FAILED\n");
        verify(gateway).exportOpsErrorLogs(Map.of("keyword", "失败"));

        assertThatThrownBy(() -> resource.get("7", request))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }
}
