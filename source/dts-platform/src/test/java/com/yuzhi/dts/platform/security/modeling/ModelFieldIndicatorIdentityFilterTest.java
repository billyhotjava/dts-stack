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
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;

class ModelFieldIndicatorIdentityFilterTest {

    private static final String DRAFT_PATH = "/api/governance/indicators/model-field-drafts";
    private static final String INDICATOR_ID = "/60000000-0000-0000-0000-000000000132";
    private final AdminDirectoryGateway directory = mock(AdminDirectoryGateway.class);
    private final ModelSpecAccessService access = mock(ModelSpecAccessService.class);
    private final ModelingPermissionAudit audit = mock(ModelingPermissionAudit.class);
    private final ModelingIdentityFilter filter = new ModelingIdentityFilter(
        new ModelingIdentityService(directory), new ObjectMapper(), audit, access
    );

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        ModelingIdentity.set(null);
    }

    @ParameterizedTest
    @CsvSource({ "POST,'',false", "PUT,/60000000-0000-0000-0000-000000000132,false", "POST,'',true", "PUT,/60000000-0000-0000-0000-000000000132,true" })
    void draftSaveEstablishesCurrentDirectoryIdentityAndRestoresPortalContext(String method, String suffix, boolean contextPath)
        throws Exception {
        authenticate(true);
        var previous = SecurityContextHolder.getContext();
        var user = user(List.of("ROLE_DEPT_DATA_OWNER"), true);
        when(directory.currentModelingUser("stable-id")).thenReturn(user);
        var response = new MockHttpServletResponse();
        var reached = new AtomicBoolean();
        String path = DRAFT_PATH + suffix;
        var request = new MockHttpServletRequest(method, (contextPath ? "/platform" : "") + path);
        if (contextPath) request.setContextPath("/platform");

        filter.doFilter(request, response, (req, reply) -> {
            reached.set(true);
            // ModelSpecApplicationService.revision calls this identity check before reading the source model.
            assertThat(ModelingIdentity.current()).isEqualTo(user);
            assertThat(ModelingIdentity.department("dept-a")).isTrue();
            assertThat(ModelingIdentity.department("dept-b")).isFalse();
            assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting("authority").containsExactly("ROLE_DEPT_DATA_OWNER");
        });

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(reached).isTrue();
        verify(directory).currentModelingUser("stable-id");
        verify(access).requirePathRead(path);
        assertThat(ModelingIdentity.optional()).isEmpty();
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @ParameterizedTest
    @CsvSource({ "POST,''", "PUT,/60000000-0000-0000-0000-000000000132" })
    void oldSessionsCannotReachDraftWrites(String method, String suffix) throws Exception {
        authenticate(false);
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, DRAFT_PATH + suffix), response,
            (req, reply) -> { throw new AssertionError("old session must not save a draft"); });
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("MODELING_REAUTHENTICATION_REQUIRED");
        verifyNoInteractions(directory, access);
        verify(audit).denied(null, "MODELING_IDENTITY_DENIED", null, "MODELING_REAUTHENTICATION_REQUIRED");
    }

    @ParameterizedTest
    @CsvSource({ "POST,''", "PUT,/60000000-0000-0000-0000-000000000132" })
    void revokedModelingRoleCannotReuseStalePortalRole(String method, String suffix) throws Exception {
        authenticate(true);
        when(directory.currentModelingUser("stable-id")).thenReturn(user(List.of("ROLE_EMPLOYEE"), true));
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, DRAFT_PATH + suffix), response,
            (req, reply) -> { throw new AssertionError("revoked role must not save a draft"); });
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("MODELING_ROLE_REQUIRED");
        verifyNoInteractions(access);
    }

    @ParameterizedTest
    @CsvSource({ "false,401,MODELING_IDENTITY_INACTIVE", "true,503,MODELING_IDENTITY_UNAVAILABLE" })
    void disabledUserOrUnavailableDirectoryFailsClosed(boolean unavailable, int status, String code) throws Exception {
        authenticate(true);
        if (unavailable) when(directory.currentModelingUser("stable-id")).thenThrow(new IllegalStateException("directory unavailable"));
        else when(directory.currentModelingUser("stable-id")).thenReturn(user(List.of("ROLE_DEPT_DATA_OWNER"), false));
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", DRAFT_PATH), response,
            (req, reply) -> { throw new AssertionError("invalid identity must not save a draft"); });
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentAsString()).contains(code);
        verifyNoInteractions(access);
        assertThat(ModelingIdentity.optional()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({ "POST,''", "PUT,/60000000-0000-0000-0000-000000000132" })
    void sourceModelVisibilityFailureIsPreservedAndIdentityIsCleared(String method, String suffix) throws Exception {
        authenticate(true);
        var previous = SecurityContextHolder.getContext();
        when(directory.currentModelingUser("stable-id")).thenReturn(user(List.of("ROLE_DEPT_DATA_OWNER"), true));
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, DRAFT_PATH + suffix), response, (req, reply) -> {
            assertThat(ModelingIdentity.current().id()).isEqualTo("stable-id");
            throw new ModelSpecException("MODEL_SPEC_NOT_FOUND", "模型不存在或不可见", ModelSpecException.Kind.NOT_FOUND);
        });
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentAsString()).contains("MODEL_SPEC_NOT_FOUND");
        assertThat(ModelingIdentity.optional()).isEmpty();
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @ParameterizedTest
    @CsvSource({ "POST,''", "PUT,/60000000-0000-0000-0000-000000000132" })
    void failingSaveCannotLeakIdentityIntoNextRequest(String method, String suffix) {
        authenticate(true);
        var previous = SecurityContextHolder.getContext();
        when(directory.currentModelingUser("stable-id")).thenReturn(user(List.of("ROLE_DEPT_DATA_OWNER"), true));
        var failure = new ServletException("save failed");
        assertThatThrownBy(() -> filter.doFilter(new MockHttpServletRequest(method, DRAFT_PATH + suffix),
            new MockHttpServletResponse(), (req, reply) -> {
                assertThat(ModelingIdentity.current().id()).isEqualTo("stable-id");
                throw failure;
            })).isSameAs(failure);
        assertThat(ModelingIdentity.optional()).isEmpty();
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @ParameterizedTest
    @CsvSource({ "/api/governance/indicators", "/api/governance/indicators/60000000-0000-0000-0000-000000000132", "/api/governance/indicators/model-field-drafts-extra", "/api/catalog/datasets", "/api/modeling-extra" })
    void unrelatedAndSimilarPrefixRoutesKeepPortalIdentity(String path) throws Exception {
        authenticate(false);
        var response = new MockHttpServletResponse();
        var reached = new AtomicBoolean();
        filter.doFilter(new MockHttpServletRequest("GET", path), response, (req, reply) -> {
            reached.set(true);
            assertThat(ModelingIdentity.optional()).isEmpty();
        });
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(reached).isTrue();
        verifyNoInteractions(directory, access);
    }

    private ModelingUser user(List<String> roles, boolean enabled) {
        return new ModelingUser("stable-id", "alice", "Alice", "dept-a", "甲", roles, enabled, "GENERAL");
    }

    private void authenticate(boolean stableId) {
        var roles = List.of(new SimpleGrantedAuthority("ROLE_INST_DATA_OWNER"));
        Map<String, Object> attributes = stableId
            ? Map.of("sub", "old-subject", "directory_user_id", "stable-id") : Map.of("sub", "old-subject");
        var principal = new DefaultOAuth2AuthenticatedPrincipal("alice", attributes, roles);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, roles));
    }
}
