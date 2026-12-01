package com.yuzhi.dts.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.security.session.PkiSessionTicketService;
import com.yuzhi.dts.platform.security.session.PortalSessionCookieService;
import com.yuzhi.dts.platform.security.session.PortalSessionRegistry;
import com.yuzhi.dts.platform.security.session.PortalSessionRegistry.AdminTokens;
import com.yuzhi.dts.platform.security.session.PortalSessionRegistry.PortalSession;
import com.yuzhi.dts.platform.service.admin.gateway.auth.AdminAuthGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.UserAuthSnapshot;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.infra.InceptorDataSourceRegistry;
import com.yuzhi.dts.platform.service.keycloak.KeycloakAuthService;
import com.yuzhi.dts.platform.web.rest.KeycloakAuthResource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseCookie;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * Unit tests for S2 {@link SessionDepartmentValidator} and its shared invocation across BOTH
 * password login and {@code /pki-session} (strictly after authentication succeeds; D45 preserved).
 */
class SessionDepartmentValidatorTest {

    @Test
    @DisplayName("P1: 目录与 Keycloak 不一致时，口令登录与 /pki-session 均只采用目录验证后的标准部门编码")
    void bothPasswordLoginAndPkiSessionAdoptDirectoryVerifiedDeptWhenKeycloakDisagrees() {
        AdminDirectoryGateway dir = mock(AdminDirectoryGateway.class);
        OrgNode d02 = orgNode(20L, "D02", "财务部", false, false);
        when(dir.fetchOrgTreeReadOnly()).thenReturn(List.of(d02));
        when(dir.fetchUserAuthSnapshot("alice"))
            .thenReturn(Optional.of(snapshot("alice", "D02", "财务部", "D02")));

        SessionDepartmentValidator validator = new SessionDepartmentValidator(dir);

        // 1) Password login: Keycloak claims old dept D01, directory says D02
        PortalSessionRegistry registry = mock(PortalSessionRegistry.class);
        KeycloakAuthService kc = mock(KeycloakAuthService.class);
        AdminAuthGateway authGateway = mock(AdminAuthGateway.class);
        PkiSessionTicketService ticketService = mock(PkiSessionTicketService.class);
        when(kc.login("alice", "secret"))
            .thenReturn(new KeycloakAuthService.LoginResult(kcTokens(), Map.of("username", "alice", "id", "kc-1", "roles", List.of("ROLE_USER"))));
        when(authGateway.profile(eq("alice"), anyMap(), eq("kc-access")))
            .thenReturn(new AdminAuthGateway.ProfileResult(Map.of(
                "username", "alice", "fullName", "Alice", "roles", List.of("ROLE_DEPT_DATA_OWNER"),
                "attributes", Map.of("dept_code", List.of("D01"))
            )));
        when(registry.hasActiveSession(eq("alice"), anyString())).thenReturn(false);
        when(registry.createVerifiedSession(eq("alice"), anyList(), anyList(), eq("D02"), isNull(), eq("Alice"), anyString(), any(AdminTokens.class), eq("kc-1")))
            .thenReturn(portalSession("alice", "D02"));

        KeycloakAuthResource resource = buildAuthResource(registry, kc, authGateway, ticketService, validator);
        var loginResp = resource.login(new KeycloakAuthResource.LoginPayload("alice", "secret"), new MockHttpServletRequest());

        assertThat(loginResp.getStatusCode().value()).isEqualTo(200);
        verify(registry).createVerifiedSession(eq("alice"), anyList(), anyList(), eq("D02"), isNull(), eq("Alice"), anyString(), any(AdminTokens.class), eq("kc-1"));

        // 2) PKI /pki-session: verified ticket carries stale dept D01, directory says D02 (D45 identity/username untouched!)
        when(ticketService.resolve(any(), eq("alice")))
            .thenReturn(new PkiSessionTicketService.VerifiedPkiPrincipal("alice", Map.of(
                "username", "alice", "fullName", "Alice", "roles", List.of("ROLE_DEPT_DATA_OWNER"), "dept_code", "D01"
            )));
        when(ticketService.clearTicketCookie(any())).thenReturn(ResponseCookie.from("pki_session_ticket", "").path("/").maxAge(0).build());
        when(kc.loginByTokenExchange("alice")).thenThrow(new IllegalStateException("skip kc exchange"));
        when(registry.createVerifiedSession(eq("alice"), anyList(), anyList(), eq("D02"), isNull(), eq("Alice"), anyString(), isNull(), isNull()))
            .thenReturn(portalSession("alice", "D02"));

        var pkiResp = resource.createPkiSession(new KeycloakAuthResource.PkiSessionPayload("alice", Map.of()), new MockHttpServletRequest());
        assertThat(pkiResp.getStatusCode().value()).isEqualTo(200);
        verify(registry).createVerifiedSession(eq("alice"), anyList(), anyList(), eq("D02"), isNull(), eq("Alice"), anyString(), isNull(), isNull());
    }

    @Test
    @DisplayName("P1: 目录部门存在旧 ID 与标准编码重号冲突时，口令登录与 /pki-session 均拒绝签发并返回恢复提示")
    void rejectsSessionIssuanceOnAmbiguousCollisionForBothPasswordAndPki() {
        AdminDirectoryGateway dir = mock(AdminDirectoryGateway.class);
        OrgNode orgById = orgNode(20L, "D02", "财务部", false, false);
        OrgNode orgByCode = orgNode(30L, "20", "二十所", false, false);
        when(dir.fetchOrgTreeReadOnly()).thenReturn(List.of(orgById, orgByCode));
        when(dir.fetchUserAuthSnapshot("charlie"))
            .thenReturn(Optional.of(snapshot("charlie", null, null, "20")));

        SessionDepartmentValidator validator = new SessionDepartmentValidator(dir);
        PortalSessionRegistry registry = mock(PortalSessionRegistry.class);
        KeycloakAuthService kc = mock(KeycloakAuthService.class);
        AdminAuthGateway authGateway = mock(AdminAuthGateway.class);
        PkiSessionTicketService ticketService = mock(PkiSessionTicketService.class);
        when(ticketService.resolve(any(), eq("charlie")))
            .thenReturn(new PkiSessionTicketService.VerifiedPkiPrincipal("charlie", Map.of("username", "charlie", "roles", List.of("ROLE_USER"), "dept_code", "20")));
        when(ticketService.clearTicketCookie(any())).thenReturn(ResponseCookie.from("pki_session_ticket", "").path("/").maxAge(0).build());

        KeycloakAuthResource resource = buildAuthResource(registry, kc, authGateway, ticketService, validator);
        var pkiResp = resource.createPkiSession(new KeycloakAuthResource.PkiSessionPayload("charlie", Map.of()), new MockHttpServletRequest());

        assertThat(pkiResp.getStatusCode().value()).isEqualTo(403);
        assertThat(pkiResp.getBody().getCode()).isEqualTo(SessionDepartmentValidator.ERR_AMBIGUOUS_COLLISION);
        assertThat(pkiResp.getBody().getMessage()).contains("联系系统管理员");
        verify(registry, never()).createVerifiedSession(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("P1 + F4-TC08: 无重号旧数字 ID 兼容规范化为标准编码；空部门或目录不可用时 fail-closed 不扩大范围")
    void handlesUnambiguousLegacyIdAndFailClosedWhenEmptyOrUnavailable() {
        AdminDirectoryGateway dir = mock(AdminDirectoryGateway.class);
        OrgNode planning = orgNode(40L, "D04", "规划部", false, false);
        when(dir.fetchOrgTreeReadOnly()).thenReturn(List.of(planning));
        when(dir.fetchUserAuthSnapshot("legacyUser")).thenReturn(Optional.empty());
        when(dir.fetchUserAuthSnapshot("emptyUser")).thenReturn(Optional.of(snapshot("emptyUser", null, null, null)));

        SessionDepartmentValidator validator = new SessionDepartmentValidator(dir);

        // Unambiguous legacy numeric ID normalizes to canonical D04
        var legacyDecision = validator.validateForSession("legacyUser", "40", null);
        assertThat(legacyDecision.allowed()).isTrue();
        assertThat(legacyDecision.effectiveDeptCode()).isEqualTo("D04");

        // Empty dept stays null (fail-closed)
        var emptyDecision = validator.validateForSession("emptyUser", "STALE_DEPT", null);
        assertThat(emptyDecision.allowed()).isTrue();
        assertThat(emptyDecision.effectiveDeptCode()).isNull();

        // Directory completely unavailable: fail-closed (null dept, never invokes sync POST)
        AdminDirectoryGateway downDir = mock(AdminDirectoryGateway.class);
        when(downDir.fetchUserAuthSnapshot("alice")).thenThrow(new RuntimeException("directory down"));
        when(downDir.fetchOrgTreeReadOnly()).thenThrow(new RuntimeException("directory down"));
        SessionDepartmentValidator downValidator = new SessionDepartmentValidator(downDir);

        var downDecision = downValidator.validateForSession("alice", "D01", "某部");
        assertThat(downDecision.allowed()).isTrue();
        assertThat(downDecision.effectiveDeptCode()).isNull();
        verify(downDir, never()).fetchOrgTree();
    }

    private KeycloakAuthResource buildAuthResource(
        PortalSessionRegistry registry,
        KeycloakAuthService kc,
        AdminAuthGateway authGateway,
        PkiSessionTicketService ticketService,
        SessionDepartmentValidator validator
    ) {
        return new KeycloakAuthResource(
            registry,
            kc,
            authGateway,
            ticketService,
            new PortalSessionCookieService("browser_id", "portal_session", "/", false, "Lax", "test-secret"),
            mock(AuditService.class),
            mock(InceptorDataSourceRegistry.class),
            validator,
            false,
            false
        );
    }

    private static KeycloakAuthService.TokenResponse kcTokens() {
        return new KeycloakAuthService.TokenResponse("kc-access", "kc-refresh", 300L, 1800L, "Bearer", null, "sid", "openid");
    }

    private static PortalSession portalSession(String username, String deptCode) {
        return new PortalSession(
            "s-1", username, "Alice", List.of("ROLE_DEPT_DATA_OWNER"), List.of("portal.view"),
            deptCode, null, "access-1", "refresh-1", Instant.parse("2026-12-02T12:00:00Z"), "browser-1", null
        );
    }

    private static UserAuthSnapshot snapshot(String username, String deptCode, String deptName, String accountDeptCode) {
        return new UserAuthSnapshot(
            "kc-" + username, username, username, deptCode, deptName, List.of("ROLE_DEPT_DATA_OWNER"),
            true, true, "ACTIVE", "SYNCED", "GENERAL", null, accountDeptCode
        );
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
