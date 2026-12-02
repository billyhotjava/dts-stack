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
import com.yuzhi.dts.admin.web.rest.api.ResultStatus;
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
            .containsEntry("readbackVerified", true)
            .containsEntry("compliant", false)
            .containsKey("nonCompliantReasons")
            .containsKey("baselinePolicy");
        @SuppressWarnings("unchecked")
        List<String> reasons = (List<String>) policy.get("nonCompliantReasons");
        assertThat(reasons).isNotEmpty();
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
            .containsEntry("readbackVerified", true)
            .containsEntry("compliant", true);
        @SuppressWarnings("unchecked")
        List<String> updatedReasons = (List<String>) updated.get("nonCompliantReasons");
        assertThat(updatedReasons).isEmpty();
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
            .containsEntry("readbackVerified", true)
            .containsEntry("compliant", true)
            .containsEntry("failureFactor", 5)
            .containsEntry("bruteForceProtected", true);
        @SuppressWarnings("unchecked")
        List<String> reasons = (List<String>) response.getBody().getData().get("nonCompliantReasons");
        assertThat(reasons).isEmpty();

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

    @Test
    void complianceRejectsWeakPasswordNumericThresholdsAndMissingPasswordHistory() {
        Map<String, Object> lengthOne = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        lengthOne.put(
            "passwordPolicy",
            "length(1) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(lengthOne)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(lengthOne))
            .anyMatch(reason -> reason.contains("length"));

        Map<String, Object> lengthEight = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        lengthEight.put(
            "passwordPolicy",
            "length(8) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(lengthEight)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(lengthEight))
            .anyMatch(reason -> reason.contains("length"));

        Map<String, Object> nonNumericLength = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        nonNumericLength.put(
            "passwordPolicy",
            "length(abc) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(nonNumericLength)).isFalse();

        Map<String, Object> missingPasswordHistory = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        missingPasswordHistory.put(
            "passwordPolicy",
            "length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and notUsername"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(missingPasswordHistory)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(missingPasswordHistory))
            .anyMatch(reason -> reason.contains("passwordHistory"));

        Map<String, Object> weakPasswordHistory = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        weakPasswordHistory.put(
            "passwordPolicy",
            "length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(3) and notUsername"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(weakPasswordHistory)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(weakPasswordHistory))
            .anyMatch(reason -> reason.contains("passwordHistory"));

        Map<String, Object> zeroUpperCase = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        zeroUpperCase.put(
            "passwordPolicy",
            "length(10) and upperCase(0) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(zeroUpperCase)).isFalse();

        Map<String, Object> unparameterizedDigits = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        unparameterizedDigits.put(
            "passwordPolicy",
            "length(10) and upperCase(1) and lowerCase(1) and digits and specialChars(1) and passwordHistory(5) and notUsername"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(unparameterizedDigits)).isFalse();

        Map<String, Object> spoofedNotUsername = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        spoofedNotUsername.put(
            "passwordPolicy",
            "length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and fake_notUsername"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(spoofedNotUsername)).isFalse();

        Map<String, Object> disabledNotUsername = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        disabledNotUsername.put(
            "passwordPolicy",
            "length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername(false)"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(disabledNotUsername)).isFalse();

        Map<String, Object> duplicateWeakerLength = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        duplicateWeakerLength.put(
            "passwordPolicy",
            "length(10) and length(4) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(duplicateWeakerLength)).isFalse();

        Map<String, Object> stricterPolicy = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        stricterPolicy.put(
            "passwordPolicy",
            "length(12) and upperCase(2) and lowerCase(2) and digits(2) and specialChars(2) and passwordHistory(8) and notUsername(undefined)"
        );
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(stricterPolicy)).isTrue();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(stricterPolicy)).isEmpty();
    }

    @Test
    void complianceRejectsMissingOrWeakBruteForceFieldsAndPermanentLockout() {
        Map<String, Object> smallWaitIncrement = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        smallWaitIncrement.put("waitIncrementSeconds", 60);
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(smallWaitIncrement)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(smallWaitIncrement))
            .anyMatch(reason -> reason.contains("waitIncrementSeconds"));

        Map<String, Object> missingWaitIncrement = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        missingWaitIncrement.remove("waitIncrementSeconds");
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(missingWaitIncrement)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(missingWaitIncrement))
            .anyMatch(reason -> reason.contains("waitIncrementSeconds"));

        Map<String, Object> smallMaxFailureWait = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        smallMaxFailureWait.put("maxFailureWaitSeconds", 900);
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(smallMaxFailureWait)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(smallMaxFailureWait))
            .anyMatch(reason -> reason.contains("maxFailureWaitSeconds"));

        Map<String, Object> missingMaxFailureWait = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        missingMaxFailureWait.remove("maxFailureWaitSeconds");
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(missingMaxFailureWait)).isFalse();

        Map<String, Object> smallMaxDelta = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        smallMaxDelta.put("maxDeltaTimeSeconds", 3600);
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(smallMaxDelta)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(smallMaxDelta))
            .anyMatch(reason -> reason.contains("maxDeltaTimeSeconds"));

        Map<String, Object> missingMaxDelta = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        missingMaxDelta.remove("maxDeltaTimeSeconds");
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(missingMaxDelta)).isFalse();

        Map<String, Object> permanentLockoutTrue = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        permanentLockoutTrue.put("permanentLockout", true);
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(permanentLockoutTrue)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(permanentLockoutTrue))
            .anyMatch(reason -> reason.contains("permanentLockout"));

        Map<String, Object> missingPermanentLockout = new LinkedHashMap<>(KeycloakAdminRestClient.baselineSecurityPolicy());
        missingPermanentLockout.remove("permanentLockout");
        assertThat(KeycloakAdminRestClient.isRealmSecurityPolicyCompliant(missingPermanentLockout)).isFalse();
        assertThat(KeycloakAdminRestClient.evaluateRealmSecurityPolicyNonCompliantReasons(missingPermanentLockout))
            .anyMatch(reason -> reason.contains("permanentLockout"));

        String missingPermanentLockoutJson = """
            {
              "realm": "S10",
              "passwordPolicy": "length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername",
              "bruteForceProtected": true,
              "failureFactor": 5,
              "waitIncrementSeconds": 900,
              "maxFailureWaitSeconds": 1800,
              "maxDeltaTimeSeconds": 43200
            }
            """;
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(missingPermanentLockoutJson, MediaType.APPLICATION_JSON));

        Map<String, Object> readback = restClient.getRealmSecurityPolicy(TOKEN);
        assertThat(readback)
            .containsEntry("readbackVerified", true)
            .containsEntry("compliant", false)
            .containsEntry("permanentLockout", null);
        @SuppressWarnings("unchecked")
        List<String> readbackReasons = (List<String>) readback.get("nonCompliantReasons");
        assertThat(readbackReasons).anyMatch(reason -> reason.contains("permanentLockout"));
        server.verify();
    }

    @Test
    void fullBaselineReadbackReturnsVerifiedCompliantWithEmptyReasons() {
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer " + TOKEN))
            .andRespond(withSuccess(HARDENED_REALM_JSON, MediaType.APPLICATION_JSON));

        ResponseEntity<ApiResponse<Map<String, Object>>> response = resource.getRealmSecurityPolicy();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getData())
            .containsEntry("realm", "S10")
            .containsEntry("readbackVerified", true)
            .containsEntry("compliant", true)
            .containsEntry("permanentLockout", false)
            .containsEntry("waitIncrementSeconds", 900)
            .containsEntry("maxFailureWaitSeconds", 1800)
            .containsEntry("maxDeltaTimeSeconds", 43200);
        @SuppressWarnings("unchecked")
        List<String> reasons = (List<String>) response.getBody().getData().get("nonCompliantReasons");
        assertThat(reasons).isEmpty();
        server.verify();
    }

    @Test
    void getRealmSecurityPolicyFailsClosedWhenKeycloakReturnsErrorOrEmptyPayload() {
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        Map<String, Object> failedPolicy = restClient.getRealmSecurityPolicy(TOKEN);
        assertThat(failedPolicy)
            .containsEntry("readbackVerified", false)
            .containsEntry("compliant", false);
        @SuppressWarnings("unchecked")
        List<String> failedReasons = (List<String>) failedPolicy.get("nonCompliantReasons");
        assertThat(failedReasons).isNotEmpty();
        server.verify();

        server.reset();
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        Map<String, Object> emptyPolicy = restClient.getRealmSecurityPolicy(TOKEN);
        assertThat(emptyPolicy)
            .containsEntry("readbackVerified", false)
            .containsEntry("compliant", false);
        @SuppressWarnings("unchecked")
        List<String> emptyReasons = (List<String>) emptyPolicy.get("nonCompliantReasons");
        assertThat(emptyReasons).isNotEmpty();
        server.verify();
    }

    @Test
    void updateRealmSecurityPolicyThrowsWhenPostPutReadbackIsEmptyInsteadOfFallingBack() {
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(UNHARDENED_REALM_JSON, MediaType.APPLICATION_JSON));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.PUT))
            .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> restClient.updateRealmSecurityPolicy(KeycloakAdminRestClient.baselineSecurityPolicy(), TOKEN))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("读回验证失败");
        server.verify();
    }

    @Test
    void apiUpdateWhenPostPutReadbackFailsReturnsErrorAndRecordsFailedAuditNeverSuccess() {
        // 1) Pre-update audit snapshot read
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(UNHARDENED_REALM_JSON, MediaType.APPLICATION_JSON));
        // 2) Read-modify-write GET -> PUT -> failing readback GET
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(UNHARDENED_REALM_JSON, MediaType.APPLICATION_JSON));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.PUT))
            .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server
            .expect(requestTo(REALM_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        ResponseEntity<ApiResponse<Map<String, Object>>> response = resource.updateRealmSecurityPolicy(
            Map.of("useBaseline", true),
            new MockHttpServletRequest("PUT", "/api/keycloak/realm/security-policy")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(ResultStatus.ERROR);
        assertThat(response.getBody().getData()).isNull();
        assertThat(response.getBody().getMessage()).contains("读回验证失败");

        ArgumentCaptor<AuditActionRequest> captor = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(auditV2Service).record(captor.capture());
        AuditActionRequest audited = captor.getValue();
        assertThat(audited.buttonCode()).isEqualTo("KEYCLOAK_REALM_SECURITY_POLICY_UPDATE");
        assertThat(audited.result()).isEqualTo(AuditResultStatus.FAILED);
        assertThat(audited.result()).isNotEqualTo(AuditResultStatus.SUCCESS);
        assertThat(audited.errorMessage()).contains("读回验证失败");
        server.verify();
    }
}
