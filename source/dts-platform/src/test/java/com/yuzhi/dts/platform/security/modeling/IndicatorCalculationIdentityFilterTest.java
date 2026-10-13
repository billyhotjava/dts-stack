package com.yuzhi.dts.platform.security.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.modeling.ModelSpecAccessService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelingPermissionAudit;
import jakarta.servlet.ServletException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;

class IndicatorCalculationIdentityFilterTest {
    private final AdminDirectoryGateway directory = mock(AdminDirectoryGateway.class);
    private final ModelSpecAccessService access = mock(ModelSpecAccessService.class);
    private final ModelingIdentityFilter filter = new ModelingIdentityFilter(
        new ModelingIdentityService(directory), new ObjectMapper(), mock(ModelingPermissionAudit.class), access
    );

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        ModelingIdentity.set(null);
    }

    @ParameterizedTest
    @CsvSource({ "calculate,false", "query,false", "calculate,true", "query,true" })
    void executionUsesCurrentDirectoryFactsAndRestoresRequestContext(String action, boolean contextPath) throws Exception {
        authenticate(true);
        var previous = SecurityContextHolder.getContext();
        var user = user(List.of("ROLE_DEPT_DATA_OWNER"), true);
        when(directory.currentModelingUser("stable-id")).thenReturn(user);
        String path = "/api/governance/indicators/" + action;
        var request = new MockHttpServletRequest("POST", (contextPath ? "/platform" : "") + path);
        if (contextPath) request.setContextPath("/platform");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, reply) -> {
            assertThat(ModelingIdentity.current()).isEqualTo(user);
            assertThat(ModelingIdentity.department("dept-a")).isTrue();
            assertThat(ModelingIdentity.department("dept-b")).isFalse();
            assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting("authority").containsExactly("ROLE_DEPT_DATA_OWNER");
        });
        assertThat(response.getStatus()).isEqualTo(200);
        verify(directory).currentModelingUser("stable-id");
        verify(access).requirePathRead(path);
        assertThat(ModelingIdentity.optional()).isEmpty();
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @ParameterizedTest
    @ValueSource(strings = { "calculate", "query" })
    void oldSessionsCannotReachIndicatorExecution(String action) throws Exception {
        authenticate(false);
        var response = new MockHttpServletResponse();
        filter.doFilter(request(action), response, (req, reply) -> { throw new AssertionError("must not execute"); });
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("MODELING_REAUTHENTICATION_REQUIRED");
        verifyNoInteractions(directory, access);
    }

    @ParameterizedTest
    @ValueSource(strings = { "calculate", "query" })
    void revokedRoleCannotReuseStalePortalPrivileges(String action) throws Exception {
        authenticate(true);
        when(directory.currentModelingUser("stable-id")).thenReturn(user(List.of("ROLE_EMPLOYEE"), true));
        var response = new MockHttpServletResponse();
        filter.doFilter(request(action), response, (req, reply) -> { throw new AssertionError("must not execute"); });
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("MODELING_ROLE_REQUIRED");
        verifyNoInteractions(access);
    }

    @ParameterizedTest
    @CsvSource({ "calculate,false,401", "query,false,401", "calculate,true,503", "query,true,503" })
    void disabledUserAndDirectoryOutageFailClosed(String action, boolean unavailable, int status) throws Exception {
        authenticate(true);
        if (unavailable) when(directory.currentModelingUser("stable-id")).thenThrow(new IllegalStateException("unavailable"));
        else when(directory.currentModelingUser("stable-id")).thenReturn(user(List.of("ROLE_DEPT_DATA_OWNER"), false));
        var response = new MockHttpServletResponse();
        filter.doFilter(request(action), response, (req, reply) -> { throw new AssertionError("must not execute"); });
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentAsString()).contains(unavailable ? "MODELING_IDENTITY_UNAVAILABLE" : "MODELING_IDENTITY_INACTIVE");
        verifyNoInteractions(access);
        assertThat(ModelingIdentity.optional()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "calculate", "query" })
    void sourceVisibilityDenialIsPreserved(String action) throws Exception {
        authenticate(true);
        when(directory.currentModelingUser("stable-id")).thenReturn(user(List.of("ROLE_DEPT_DATA_OWNER"), true));
        var response = new MockHttpServletResponse();
        filter.doFilter(request(action), response, (req, reply) -> {
            assertThat(ModelingIdentity.current().id()).isEqualTo("stable-id");
            throw new ModelSpecException("MODEL_SPEC_NOT_FOUND", "不可见", ModelSpecException.Kind.NOT_FOUND);
        });
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentAsString()).contains("MODEL_SPEC_NOT_FOUND");
        assertThat(ModelingIdentity.optional()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "calculate", "query" })
    void exceptionalExecutionRestoresNestedIdentity(String action) {
        authenticate(true);
        var previous = SecurityContextHolder.getContext();
        var outer = new ModelingUser("outer-id", "outer", "Outer", "dept-b", "乙", List.of("ROLE_DEPT_DATA_OWNER"), true, "GENERAL");
        ModelingIdentity.set(outer);
        when(directory.currentModelingUser("stable-id")).thenReturn(user(List.of("ROLE_DEPT_DATA_OWNER"), true));
        var failure = new ServletException("execution failed");
        assertThatThrownBy(() -> filter.doFilter(request(action), new MockHttpServletResponse(), (req, reply) -> {
            assertThat(ModelingIdentity.current().id()).isEqualTo("stable-id");
            throw failure;
        })).isSameAs(failure);
        assertThat(ModelingIdentity.current()).isEqualTo(outer);
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @ParameterizedTest
    @CsvSource({ "GET,calculate", "GET,query", "POST,calculate-extra", "POST,query/other", "GET,60000000-0000-0000-0000-000000000138" })
    void unrelatedRoutesKeepExistingPortalSemantics(String method, String suffix) throws Exception {
        authenticate(false);
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, "/api/governance/indicators/" + suffix), response,
            (req, reply) -> assertThat(ModelingIdentity.optional()).isEmpty());
        assertThat(response.getStatus()).isEqualTo(200);
        verifyNoInteractions(directory, access);
    }

    private MockHttpServletRequest request(String action) {
        return new MockHttpServletRequest("POST", "/api/governance/indicators/" + action);
    }

    private ModelingUser user(List<String> roles, boolean enabled) {
        return new ModelingUser("stable-id", "alice", "Alice", "dept-a", "甲", roles, enabled, "GENERAL");
    }

    private void authenticate(boolean stableId) {
        java.util.Collection<org.springframework.security.core.GrantedAuthority> roles = List.of(new SimpleGrantedAuthority("ROLE_INST_DATA_OWNER"));
        Map<String, Object> attributes = stableId
            ? Map.of("sub", "old-subject", "directory_user_id", "stable-id") : Map.of("sub", "old-subject");
        var principal = new DefaultOAuth2AuthenticatedPrincipal("alice", attributes, roles);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, roles));
    }
}
