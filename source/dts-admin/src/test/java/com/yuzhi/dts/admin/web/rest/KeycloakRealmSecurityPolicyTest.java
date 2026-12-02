package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.AdminRoleAssignmentRepository;
import com.yuzhi.dts.admin.repository.AdminRoleMemberRepository;
import com.yuzhi.dts.admin.security.AuthoritiesConstants;
import com.yuzhi.dts.admin.security.TriadAccountRegistry;
import com.yuzhi.dts.admin.security.session.AdminSessionRegistry;
import com.yuzhi.dts.admin.service.audit.AuditActionRequest;
import com.yuzhi.dts.admin.service.audit.AuditOperationKind;
import com.yuzhi.dts.admin.service.audit.AuditResultStatus;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.inmemory.InMemoryStores;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminRestClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import com.yuzhi.dts.admin.service.user.AdminUserService;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.client.MockRestServiceServer;

class KeycloakRealmSecurityPolicyTest {

    private static final String ISSUER_URI = "http://keycloak.test/realms/S10";
    private static final String REALM_URL = "http://keycloak.test/admin/realms/S10";
    private static final String TOKEN = "admin-service-token";

    private static final String UNHARDENED_REALM_JSON = """
        {
          "id": "realm-uuid-001",
          "realm": "S10",
          "displayName": "S10 Production Realm",
          "enabled": true,
          "sslRequired": "none",
          "ssoSessionIdleTimeout": 1800,
          "browserFlow": "browser",
          "attributes": {"customKey": "keep-me"},
          "passwordPolicy": "",
          "bruteForceProtected": false,
          "permanentLockout": false,
          "failureFactor": 30,
          "waitIncrementSeconds": 60,
          "maxFailureWaitSeconds": 900,
          "maxDeltaTimeSeconds": 43200
        }
        """;

    private static final String HARDENED_REALM_JSON = """
        {
          "id": "realm-uuid-001",
          "realm": "S10",
          "displayName": "S10 Production Realm",
          "enabled": true,
          "sslRequired": "none",
          "ssoSessionIdleTimeout": 1800,
          "browserFlow": "browser",
          "attributes": {"customKey": "keep-me"},
          "passwordPolicy": "length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername",
          "bruteForceProtected": true,
          "permanentLockout": false,
          "failureFactor": 5,
          "waitIncrementSeconds": 900,
          "maxFailureWaitSeconds": 1800,
          "maxDeltaTimeSeconds": 43200
        }
        """;

    private MockRestServiceServer server;
    private KeycloakAdminRestClient restClient;
    private KeycloakAuthService keycloakAuthService;
    private AuditV2Service auditV2Service;
    private KeycloakApiResource resource;

    @BeforeEach
    void setUp() {
        MockServerRestTemplateCustomizer customizer = new MockServerRestTemplateCustomizer();
        restClient = new KeycloakAdminRestClient(
            ISSUER_URI,
            new RestTemplateBuilder().additionalCustomizers(customizer),
            new ObjectMapper()
        );
        server = customizer.getServer();

        keycloakAuthService = mock(KeycloakAuthService.class);
        when(keycloakAuthService.obtainClientCredentialsToken(any(), any()))
            .thenReturn(new KeycloakAuthService.TokenResponse(TOKEN, null, 300L, null, "Bearer", null, null, null));

        auditV2Service = mock(AuditV2Service.class);
        resource = new KeycloakApiResource(
            new InMemoryStores(),
            auditV2Service,
            keycloakAuthService,
            restClient,
            mock(AdminUserService.class),
            mock(AdminRoleAssignmentRepository.class),
            mock(AdminRoleMemberRepository.class),
            mock(AdminSessionRegistry.class),
            mock(AdminKeycloakUserRepository.class),
            mock(TriadAccountRegistry.class)
        );

        SecurityContextHolder
            .getContext()
            .setAuthentication(
                new UsernamePasswordAuthenticationToken(
                    "sysadmin",
                    null,
                    List.of(new SimpleGrantedAuthority(AuthoritiesConstants.SYS_ADMIN))
                )
            );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void complianceEvaluationDistinguishesCompliantAndNonCompliantPolicies() {
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(KeycloakAdminRestClient.baselineSecurityPolicy()))
            .isTrue();

        Map<String, Object> legacyUnhardened = new LinkedHashMap<>();
        legacyUnhardened.put("passwordPolicy", "");
        legacyUnhardened.put("bruteForceProtected", false);
        legacyUnhardened.put("failureFactor", 30);
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(legacyUnhardened)).isFalse();

        Map<String, Object> weakFailureFactor = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        weakFailureFactor.put("failureFactor", 6);
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(weakFailureFactor)).isFalse();

        Map<String, Object> bruteForceDisabled = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        bruteForceDisabled.put("bruteForceProtected", false);
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(bruteForceDisabled)).isFalse();

        Map<String, Object> missingNotUsername = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        missingNotUsername.put(
            "passwordPolicy",
            "length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1)"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(missingNotUsername)).isFalse();

        Map<String, Object> missingSpecialChars = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        missingSpecialChars.put("passwordPolicy", "length(10) and upperCase(1) and lowerCase(1) and digits(1) and notUsername");
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(missingSpecialChars)).isFalse();
    }

    @Test
    void getRealmSecurityPolicyReturnsComplianceAndBaselineComparison() {
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer " + TOKEN))
            .andRespond(withSuccess(UNHARDENED_REALM_JSON, MediaType.APPLICATION_JSON));

        Map<String, Object> policy = restClient.getRealmSecurityPolicy(TOKEN);

        assertThat(policy)
            .containsEntry("realm", "S10")
            .containsEntry("passwordPolicy", "")
            .containsEntry("bruteForceProtected", false)
            .containsEntry("failureFactor", 30)
            .containsEntry("maxDeltaTimeSeconds", 43200)
            .containsEntry("compliant", false)
            .containsKey("baselinePolicy");
        @SuppressWarnings("unchecked")
        Map<String, Object> baseline = (Map<String, Object>) policy.get("baselinePolicy");
        assertThat(baseline)
            .containsEntry("passwordPolicy", KeycloakAdminRestClient.BASELINE_PASSWORD_POLICY)
            .containsEntry("bruteForceProtected", true)
            .containsEntry("permanentLockout", false)
            .containsEntry("failureFactor", 5)
            .containsEntry("waitIncrementSeconds", 900)
            .containsEntry("maxFailureWaitSeconds", 1800)
            .containsEntry("maxDeltaTimeSeconds", 43200);
        server.verify();
    }

    @Test
    void updateRealmSecurityPolicyPreservesExistingRealmFieldsAndFiltersWhitelist() {
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(UNHARDENED_REALM_JSON, MediaType.APPLICATION_JSON));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.PUT))
            .andExpect(header("Authorization", "Bearer " + TOKEN))
            .andExpect(jsonPath("$.id").value("realm-uuid-001"))
            .andExpect(jsonPath("$.realm").value("S10"))
            .andExpect(jsonPath("$.displayName").value("S10 Production Realm"))
            .andExpect(jsonPath("$.enabled").value(true))
            .andExpect(jsonPath("$.sslRequired").value("none"))
            .andExpect(jsonPath("$.ssoSessionIdleTimeout").value(1800))
            .andExpect(jsonPath("$.browserFlow").value("browser"))
            .andExpect(jsonPath("$.attributes.customKey").value("keep-me"))
            .andExpect(jsonPath("$.passwordPolicy").value(KeycloakAdminRestClient.BASELINE_PASSWORD_POLICY))
            .andExpect(jsonPath("$.bruteForceProtected").value(true))
            .andExpect(jsonPath("$.permanentLockout").value(false))
            .andExpect(jsonPath("$.failureFactor").value(5))
            .andExpect(jsonPath("$.waitIncrementSeconds").value(900))
            .andExpect(jsonPath("$.maxFailureWaitSeconds").value(1800))
            .andExpect(jsonPath("$.maxDeltaTimeSeconds").value(43200))
            .andExpect(jsonPath("$.unauthorizedField").doesNotExist())
            .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(HARDENED_REALM_JSON, MediaType.APPLICATION_JSON));

        Map<String, Object> patch = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        patch.put("displayName", "TAMPERED_REALM_NAME");
        patch.put("enabled", false);
        patch.put("unauthorizedField", "should-be-dropped");

        Map<String, Object> updated = restClient.updateRealmSecurityPolicy(patch, TOKEN);

        assertThat(updated)
            .containsEntry("realm", "S10")
            .containsEntry("bruteForceProtected", true)
            .containsEntry("failureFactor", 5)
            .containsEntry("waitIncrementSeconds", 900)
            .containsEntry("maxFailureWaitSeconds", 1800)
            .containsEntry("maxDeltaTimeSeconds", 43200)
            .containsEntry("compliant", true);
        server.verify();
    }

    @Test
    void apiUpdateWithEmptyBodyAppliesBaselineAndRecordsAuditWithBeforeAndAfter() {
        // 1) Pre-update read for audit before-snapshot
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(UNHARDENED_REALM_JSON, MediaType.APPLICATION_JSON));
        // 2) Client read-modify-write GET -> PUT -> GET
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(UNHARDENED_REALM_JSON, MediaType.APPLICATION_JSON));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.PUT))
            .andExpect(jsonPath("$.passwordPolicy").value(KeycloakAdminRestClient.BASELINE_PASSWORD_POLICY))
            .andExpect(jsonPath("$.bruteForceProtected").value(true))
            .andExpect(jsonPath("$.failureFactor").value(5))
            .andExpect(jsonPath("$.waitIncrementSeconds").value(900))
            .andExpect(jsonPath("$.maxFailureWaitSeconds").value(1800))
            .andExpect(jsonPath("$.maxDeltaTimeSeconds").value(43200))
            .andExpect(jsonPath("$.ssoSessionIdleTimeout").value(1800))
            .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(HARDENED_REALM_JSON, MediaType.APPLICATION_JSON));

        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/keycloak/realm/security-policy");
        ResponseEntity<ApiResponse<Map<String, Object>>> response = resource.updateRealmSecurityPolicy(null, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getData())
            .containsEntry("compliant", true)
            .containsEntry("failureFactor", 5)
            .containsEntry("bruteForceProtected", true);

        ArgumentCaptor<AuditActionRequest> captor = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(auditV2Service).record(captor.capture());
        AuditActionRequest audited = captor.getValue();
        assertThat(audited.buttonCode()).isEqualTo("KEYCLOAK_REALM_SECURITY_POLICY_UPDATE");
        assertThat(audited.actorId()).isEqualTo("sysadmin");
        assertThat(audited.result()).isEqualTo(AuditResultStatus.SUCCESS);
        assertThat(audited.operationKindOverride()).isEqualTo(AuditOperationKind.UPDATE);
        assertThat(audited.moduleKeyOverride()).isEqualTo("system-admin");
        assertThat(audited.targets()).isNotEmpty();
        assertThat(audited.changeSnapshot()).isNotNull();
        assertThat(audited.changeSnapshot().getBefore()).containsEntry("compliant", false).containsEntry("failureFactor", 30);
        assertThat(audited.changeSnapshot().getAfter()).containsEntry("compliant", true).containsEntry("failureFactor", 5);
        server.verify();
    }

    @Test
    void apiUpdateWithUseBaselineTrueAppliesBaselinePolicy() {
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(UNHARDENED_REALM_JSON, MediaType.APPLICATION_JSON));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(UNHARDENED_REALM_JSON, MediaType.APPLICATION_JSON));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.PUT))
            .andExpect(jsonPath("$.failureFactor").value(5))
            .andExpect(jsonPath("$.useBaseline").doesNotExist())
            .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(HARDENED_REALM_JSON, MediaType.APPLICATION_JSON));

        ResponseEntity<ApiResponse<Map<String, Object>>> response = resource.updateRealmSecurityPolicy(
            Map.of("useBaseline", true),
            new MockHttpServletRequest("PUT", "/api/keycloak/realm/security-policy")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getData()).containsEntry("compliant", true);
        server.verify();
    }

    @Test
    void apiUpdateRejectsInvalidThresholdsWithBadRequestWithoutCallingKeycloak() {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/keycloak/realm/security-policy");

        assertThat(resource.updateRealmSecurityPolicy(Map.of("failureFactor", 0), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resource.updateRealmSecurityPolicy(Map.of("failureFactor", 99), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resource.updateRealmSecurityPolicy(Map.of("failureFactor", 21), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resource.updateRealmSecurityPolicy(Map.of("waitIncrementSeconds", 59), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resource.updateRealmSecurityPolicy(Map.of("maxFailureWaitSeconds", 86401), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resource.updateRealmSecurityPolicy(Map.of("maxDeltaTimeSeconds", 10), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resource.updateRealmSecurityPolicy(Map.of("bruteForceProtected", "not-bool"), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resource.updateRealmSecurityPolicy(Map.of("useBaseline", false), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThatThrownBy(() -> KeycloakAdminRestClient.sanitizeSecurityPolicyPatch(Map.of("failureFactor", 0)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeycloakAdminRestClient.sanitizeSecurityPolicyPatch(Map.of("failureFactor", 99)))
            .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(auditV2Service);
        server.verify();
    }

    @Test
    void updateEndpointRequiresSysAdminOrAuthAdminAuthority() throws NoSuchMethodException {
        Method method = KeycloakApiResource.class.getMethod(
            "updateRealmSecurityPolicy",
            Map.class,
            HttpServletRequest.class
        );
        PreAuthorize guard = method.getAnnotation(PreAuthorize.class);
        assertThat(guard).isNotNull();
        assertThat(guard.value())
            .contains(AuthoritiesConstants.SYS_ADMIN)
            .contains(AuthoritiesConstants.AUTH_ADMIN)
            .doesNotContain(AuthoritiesConstants.AUDITOR_ADMIN);
    }
}
