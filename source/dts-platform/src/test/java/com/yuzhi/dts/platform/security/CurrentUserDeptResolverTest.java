package com.yuzhi.dts.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.web.rest.ForwardAuthResource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

/**
 * Unit tests for S2 {@link CurrentUserDeptResolver}, {@link SecurityUtils#getCurrentUserDept()},
 * and {@link ForwardAuthResource} X-DTS-Dept-Code verification (F4-TC08~TC11).
 */
class CurrentUserDeptResolverTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("F4-TC08: ForwardAuth 经目录校验后仅输出有效标准编码，重号冲突与未知/停用编码输出空字符串（fail-closed）")
    void forwardAuthEmitsCanonicalCodeAndFailsClosedOnCollisionUnknownOrDisabled() {
        AdminDirectoryGateway dir = mock(AdminDirectoryGateway.class);
        OrgNode finance = orgNode(20L, "D02", "财务部", false, false);
        OrgNode colliding = orgNode(30L, "20", "二十所", false, false);
        OrgNode planning = orgNode(40L, "D04", "规划部", false, false);
        OrgNode disabled = orgNode(50L, "D05", "停用部", false, true);
        when(dir.fetchOrgTreeReadOnly()).thenReturn(List.of(finance, colliding, planning, disabled));

        SessionDepartmentValidator validator = new SessionDepartmentValidator(dir);
        CurrentUserDeptResolver resolver = new CurrentUserDeptResolver(validator);
        ForwardAuthResource forwardAuth = new ForwardAuthResource("https://platform.example.com", resolver);

        // Canonical code -> passes through
        var authCanonical = jwtAuth("alice", "D04", AuthoritiesConstants.DEPT_DATA_OWNER);
        SecurityContextHolder.getContext().setAuthentication(authCanonical);
        var respCanonical = forwardAuth.forwardAuth(authCanonical, new MockHttpServletRequest("GET", "/api/forward-auth"));
        assertThat(respCanonical.getHeaders().getFirst("X-DTS-Dept-Code")).isEqualTo("D04");
        assertThat(respCanonical.getHeaders().getFirst("X-DTS-Dept")).isEmpty();
        assertThat(respCanonical.getHeaders().getFirst("X-DTS-Personnel-Level")).isEmpty();
        assertThat(respCanonical.getHeaders().getFirst("X-DTS-Classification")).isEmpty();

        // Unambiguous legacy numeric ID ("40") -> normalized to canonical "D04"
        var authLegacy = jwtAuth("alice", "40", AuthoritiesConstants.DEPT_DATA_OWNER);
        SecurityContextHolder.getContext().setAuthentication(authLegacy);
        var respLegacy = forwardAuth.forwardAuth(authLegacy, new MockHttpServletRequest("GET", "/api/forward-auth"));
        assertThat(respLegacy.getHeaders().getFirst("X-DTS-Dept-Code")).isEqualTo("D04");

        // Ambiguous collision ("20" = finance.id & colliding.deptCode) -> fail-closed ""
        var authCollision = jwtAuth("charlie", "20", AuthoritiesConstants.DEPT_DATA_OWNER);
        SecurityContextHolder.getContext().setAuthentication(authCollision);
        var respCollision = forwardAuth.forwardAuth(authCollision, new MockHttpServletRequest("GET", "/api/forward-auth"));
        assertThat(respCollision.getHeaders().getFirst("X-DTS-Dept-Code")).isEmpty();

        // Disabled department -> fail-closed ""
        var authDisabled = jwtAuth("dave", "D05", AuthoritiesConstants.DEPT_DATA_OWNER);
        SecurityContextHolder.getContext().setAuthentication(authDisabled);
        var respDisabled = forwardAuth.forwardAuth(authDisabled, new MockHttpServletRequest("GET", "/api/forward-auth"));
        assertThat(respDisabled.getHeaders().getFirst("X-DTS-Dept-Code")).isEmpty();

        // Unknown department -> fail-closed ""
        var authUnknown = jwtAuth("eve", "UNKNOWN999", AuthoritiesConstants.DEPT_DATA_OWNER);
        SecurityContextHolder.getContext().setAuthentication(authUnknown);
        var respUnknown = forwardAuth.forwardAuth(authUnknown, new MockHttpServletRequest("GET", "/api/forward-auth"));
        assertThat(respUnknown.getHeaders().getFirst("X-DTS-Dept-Code")).isEmpty();
    }

    @Test
    @DisplayName("F4-TC09 / TC10: 非所级用户忽略伪造 X-Active-Dept 头；业务写入口对未知部门返回 422 DEPT_CODE_UNKNOWN，重号返回 409")
    void preventsHeaderSpoofingAndValidatesWritableDepartments() {
        AdminDirectoryGateway dir = mock(AdminDirectoryGateway.class);
        OrgNode finance = orgNode(20L, "D02", "财务部", false, false);
        OrgNode colliding = orgNode(30L, "20", "二十所", false, false);
        OrgNode planning = orgNode(40L, "D04", "规划部", false, false);
        when(dir.fetchOrgTreeReadOnly()).thenReturn(List.of(finance, colliding, planning));

        CurrentUserDeptResolver resolver = new CurrentUserDeptResolver(new SessionDepartmentValidator(dir));

        // Non-privileged user spoofing X-Active-Dept="D02" still gets own dept "D04"
        SecurityContextHolder.getContext().setAuthentication(jwtAuth("alice", "40", AuthoritiesConstants.DEPT_DATA_OWNER));
        assertThat(SecurityUtils.getCurrentUserDept()).contains("40");
        assertThat(resolver.resolveEffectiveActiveDept("D02")).isEqualTo("D04");

        // Institute leader can switch to valid dept "D02"
        SecurityContextHolder.getContext().setAuthentication(jwtAuth("leader", "D04", AuthoritiesConstants.INST_LEADER));
        assertThat(resolver.resolveEffectiveActiveDept("D02")).isEqualTo("D02");

        // Downstream writable validation (R39 / F4-TC10)
        assertThat(resolver.requireValidWritableDept("40")).isEqualTo("D04");
        assertThatThrownBy(() -> resolver.requireValidWritableDept("NO_SUCH_DEPT"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> {
                ResponseStatusException rse = (ResponseStatusException) ex;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                assertThat(rse.getReason()).contains(SessionDepartmentValidator.ERR_UNKNOWN);
            });

        assertThatThrownBy(() -> resolver.requireValidWritableDept("20"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> {
                ResponseStatusException rse = (ResponseStatusException) ex;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(rse.getReason()).contains(SessionDepartmentValidator.ERR_AMBIGUOUS_COLLISION);
            });
    }

    private static JwtAuthenticationToken jwtAuth(String username, String deptCode, String role) {
        Jwt jwt = new Jwt(
            "tok-" + username,
            Instant.now(),
            Instant.now().plusSeconds(300),
            Map.of("alg", "none"),
            Map.of("preferred_username", username, "sub", "sub-" + username, "dept_code", deptCode, "roles", List.of(role))
        );
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(role)), username);
    }

    private static OrgNode orgNode(Long id, String deptCode, String name, boolean isRoot, boolean disabled) {
        OrgNode n = new OrgNode();
        n.setId(id);
        n.setDeptCode(deptCode);
        n.setName(name);
        n.setIsRoot(isRoot);
        n.setDisabled(disabled);
        n.setStatus(disabled ? "0" : "1");
        return n;
    }
}
