package com.yuzhi.dts.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.UserAuthSnapshot;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayHeaders;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTransport;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

class DeptUnificationStrictModeTest {

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("F5/S3-S4: AdminDirectoryGateway.fetchDeptUnificationMode 拉取模式、短TTL缓存且不可达时优雅降级为 COMPAT")
    void gatewayPullsCachesAndDegradesDeptUnificationMode() {
        PlatformOutboundAdminProperties props = new PlatformOutboundAdminProperties();
        props.setBaseUrl("http://dts-admin.test:8081");
        props.setApiPath("/api");
        props.setAdminApiPath("/api/admin");
        props.setServiceToken("svc-tok");
        props.setServiceName("dts-platform");

        AdminGatewayTransport transport = new AdminGatewayTransport(
            new RestTemplateBuilder(),
            props,
            new AdminGatewayHeaders(props)
        );
        AdminDirectoryGateway gateway = new AdminDirectoryGateway(transport, props);
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(transport, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();

        // 1) Returns COMPLETE (dts-admin contract {"mode":"COMPLETE"}) and caches within TTL (single HTTP call)
        server
            .expect(requestTo("http://dts-admin.test:8081/api/platform/directory/unification-mode"))
            .andExpect(method(GET))
            .andRespond(withSuccess("{\"status\":\"SUCCESS\",\"data\":{\"mode\":\"COMPLETE\"}}", MediaType.APPLICATION_JSON));

        assertThat(gateway.fetchDeptUnificationMode()).isEqualTo("COMPLETE");
        assertThat(gateway.fetchDeptUnificationMode()).isEqualTo("COMPLETE");
        server.verify();

        // 2) Evict cache + upstream unreachable -> degrades gracefully to COMPAT
        gateway.evictDeptUnificationModeCache();
        server.reset();
        server
            .expect(requestTo("http://dts-admin.test:8081/api/platform/directory/unification-mode"))
            .andExpect(method(GET))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(gateway.fetchDeptUnificationMode()).isEqualTo("COMPAT");
        server.verify();

        // 3) Test override takes precedence
        gateway.setDeptUnificationModeOverride("COMPLETE");
        assertThat(gateway.fetchDeptUnificationMode()).isEqualTo("COMPLETE");
    }

    @Test
    @DisplayName("F5/S3-S4: COMPAT 兼容旧 orgId；COMPLETE 严格模式拒绝旧 orgId，但保留合法纯数字标准 deptCode 与字母数字 deptCode")
    void compatVsCompleteStrictModeRejectsLegacyOrgIdButPreservesNumericCanonicalDeptCode() {
        AdminDirectoryGateway dir = mock(AdminDirectoryGateway.class);
        OrgNode planning = orgNode(40L, "D04", "规划部", false);
        OrgNode numericLab = orgNode(55L, "1001", "科研一室", false);
        OrgNode selfNumericLab = orgNode(1002L, "1002", "科研二室", false);
        OrgNode unmigrated = orgNode(60L, "60", "未迁移部门", true);
        when(dir.fetchOrgTreeReadOnly()).thenReturn(List.of(planning, numericLab, selfNumericLab, unmigrated));
        when(dir.fetchUserAuthSnapshot("legacyUser")).thenReturn(Optional.empty());
        when(dir.fetchUserAuthSnapshot("snapshotLegacyUser"))
            .thenReturn(Optional.of(snapshot("snapshotLegacyUser", "40", "规划部", "40")));
        when(dir.fetchUserAuthSnapshot("numericDeptUser"))
            .thenReturn(Optional.of(snapshot("numericDeptUser", "1001", "科研一室", "1001")));

        SessionDepartmentValidator validator = new SessionDepartmentValidator(dir);
        CurrentUserDeptResolver resolver = new CurrentUserDeptResolver(validator);

        // === COMPAT mode ===
        when(dir.fetchDeptUnificationMode()).thenReturn("COMPAT");
        assertThat(validator.isStrictCompleteMode()).isFalse();
        assertThat(validator.validateDepartmentCode("40").canonicalCode()).isEqualTo("D04");
        assertThat(validator.validateDepartmentCode("55").canonicalCode()).isEqualTo("1001");
        assertThat(validator.validateDepartmentCode("1001").canonicalCode()).isEqualTo("1001");
        assertThat(validator.validateDepartmentCode("D04").canonicalCode()).isEqualTo("D04");
        assertThat(validator.validateForSession("legacyUser", "40", null).effectiveDeptCode()).isEqualTo("D04");
        assertThat(resolver.resolveDeptFromAuthentication(jwtAuth("alice", "40", AuthoritiesConstants.DEPT_DATA_OWNER))).contains("D04");
        assertThat(resolver.requireValidWritableDept("40")).isEqualTo("D04");

        // === COMPLETE (strict) mode ===
        when(dir.fetchDeptUnificationMode()).thenReturn("COMPLETE");
        assertThat(validator.isStrictCompleteMode()).isTrue();

        // 1) Legacy numeric orgId ("40", "55") and unmigrated backfilled ("60") MUST BE REJECTED
        assertThat(validator.validateDepartmentCode("40").isResolved()).isFalse();
        assertThat(validator.validateDepartmentCode("40").status()).isEqualTo(SessionDepartmentValidator.CodeResolutionStatus.NOT_FOUND);
        assertThat(validator.validateDepartmentCode("55").isResolved()).isFalse();
        assertThat(validator.validateDepartmentCode("60").isResolved()).isFalse();

        assertThat(validator.validateForSession("legacyUser", "40", null).allowed()).isFalse();
        assertThat(validator.validateForSession("snapshotLegacyUser", "40", null).allowed()).isFalse();

        assertThat(resolver.resolveDeptFromAuthentication(jwtAuth("alice", "40", AuthoritiesConstants.DEPT_DATA_OWNER))).isEmpty();
        assertThat(resolver.resolveDeptFromAuthentication(jwtAuth("alice", "55", AuthoritiesConstants.DEPT_DATA_OWNER))).isEmpty();
        assertThat(resolver.resolveDeptFromAuthentication(jwtAuth("alice", "60", AuthoritiesConstants.DEPT_DATA_OWNER))).isEmpty();

        SecurityContextHolder.getContext().setAuthentication(jwtAuth("leader", "D04", AuthoritiesConstants.INST_LEADER));
        assertThat(resolver.resolveEffectiveActiveDept("40")).isNull();

        assertThatThrownBy(() -> resolver.requireValidWritableDept("40"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                assertThat(ex.getReason()).contains(SessionDepartmentValidator.ERR_UNKNOWN);
            });

        // 2) Legitimate numeric canonical deptCode ("1001", "1002") MUST PASS in COMPLETE mode
        assertThat(validator.validateDepartmentCode("1001").isResolved()).isTrue();
        assertThat(validator.validateDepartmentCode("1001").canonicalCode()).isEqualTo("1001");
        assertThat(validator.validateDepartmentCode("1002").isResolved()).isTrue();
        assertThat(validator.validateDepartmentCode("1002").canonicalCode()).isEqualTo("1002");

        var numericSession = validator.validateForSession("numericDeptUser", "1001", null);
        assertThat(numericSession.allowed()).isTrue();
        assertThat(numericSession.effectiveDeptCode()).isEqualTo("1001");

        assertThat(resolver.resolveDeptFromAuthentication(jwtAuth("bob", "1001", AuthoritiesConstants.DEPT_DATA_OWNER))).contains("1001");
        assertThat(resolver.resolveDeptFromAuthentication(jwtAuth("bob", "1002", AuthoritiesConstants.DEPT_DATA_OWNER))).contains("1002");
        assertThat(resolver.resolveEffectiveActiveDept("1001")).isEqualTo("1001");
        assertThat(resolver.requireValidWritableDept("1001")).isEqualTo("1001");
        assertThat(resolver.requireValidWritableDept("1002")).isEqualTo("1002");

        // 3) Regular alphanumeric canonical deptCode ("D04") MUST PASS in COMPLETE mode
        assertThat(validator.validateDepartmentCode("D04").isResolved()).isTrue();
        assertThat(validator.validateDepartmentCode("D04").canonicalCode()).isEqualTo("D04");
        assertThat(resolver.resolveDeptFromAuthentication(jwtAuth("alice", "D04", AuthoritiesConstants.DEPT_DATA_OWNER))).contains("D04");
        assertThat(resolver.resolveEffectiveActiveDept("D04")).isEqualTo("D04");
        assertThat(resolver.requireValidWritableDept("D04")).isEqualTo("D04");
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

    private static UserAuthSnapshot snapshot(String username, String deptCode, String deptName, String accountDeptCode) {
        return new UserAuthSnapshot(
            "kc-" + username, username, username, deptCode, deptName, List.of(AuthoritiesConstants.DEPT_DATA_OWNER),
            true, true, "ACTIVE", "SYNCED", "GENERAL", null, accountDeptCode
        );
    }

    private static OrgNode orgNode(Long id, String deptCode, String name, boolean backfilled) {
        OrgNode n = new OrgNode();
        n.setId(id);
        n.setDeptCode(deptCode);
        n.setName(name);
        n.setIsRoot(false);
        n.setDisabled(false);
        n.setStatus("1");
        n.setDeptCodeBackfilled(backfilled);
        return n;
    }
}
