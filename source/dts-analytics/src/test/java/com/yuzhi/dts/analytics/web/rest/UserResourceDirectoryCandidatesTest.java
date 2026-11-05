package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.config.DtsAdminProperties;
import com.yuzhi.dts.analytics.config.PlatformAuthProperties;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.GroupService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpServerErrorException;

class UserResourceDirectoryCandidatesTest {
    private final AnalyticsSessionService sessions = mock(AnalyticsSessionService.class);
    private final AnalyticsUserRepository users = mock(AnalyticsUserRepository.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private UserResource resource;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        var customizer = new MockServerRestTemplateCustomizer();
        var admin = new DtsAdminProperties();
        admin.setBaseUrl("http://directory.test");
        var auth = new PlatformAuthProperties(true, true, "platform.local", List.of(), false, null, 2000);
        resource = new UserResource(sessions, users, mock(GroupService.class), mock(PasswordEncoder.class),
                new RestTemplateBuilder(customizer), new ObjectMapper(), auth, admin);
        server = customizer.getServer();
        when(sessions.resolveUser(request)).thenReturn(Optional.of(localUser(1L, "caller@platform.local", true)));
        when(users.findAll()).thenReturn(List.of());
    }

    @Test
    void availableRosterExcludesStaleLocalAccounts() {
        var available = localUser(10L, "alice@example.com", true);
        when(users.findAll()).thenReturn(List.of(available, localUser(20L, "former@example.com", true)));
        when(users.findByEmailIgnoreCase("alice@example.com")).thenReturn(Optional.of(available));
        expectRoster("""
                {"code":0,"data":[{"username":"alice","email":"alice@example.com","displayName":"Alice"}]}
                """);

        assertThat(search()).containsExactly(Map.of("id", 10L, "email", "alice@example.com", "common_name", "Alice"));
        server.verify();
    }

    @Test
    void emptyRosterDoesNotFallBackToLocalUsers() {
        when(users.findAll()).thenReturn(List.of(localUser(20L, "former@example.com", true)));
        expectRoster("{\"code\":0,\"data\":[]}");

        assertThat(search()).isEmpty();
        verify(users, never()).save(any());
        server.verify();
    }

    @Test
    void directoryFailurePropagatesInsteadOfReturningStaleCandidates() {
        when(users.findAll()).thenReturn(List.of(localUser(20L, "former@example.com", true)));
        server.expect(requestTo(startsWith("http://directory.test/api/platform/directory/users?")))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> resource.search("", request)).isInstanceOf(HttpServerErrorException.class);
        server.verify();
    }

    @Test
    void inactiveAnalyticsAccountIsNotOfferedForNewSharing() {
        when(users.findByEmailIgnoreCase("alice@example.com"))
                .thenReturn(Optional.of(localUser(10L, "alice@example.com", false)));
        expectRoster("""
                {"code":0,"data":[{"username":"alice","email":"alice@example.com","displayName":"Alice"}]}
                """);

        assertThat(search()).isEmpty();
        server.verify();
    }

    @Test
    void availableCandidateKeepsItsNumericAclId() {
        when(users.findByEmailIgnoreCase("alice@example.com"))
                .thenReturn(Optional.of(localUser(10L, "alice@example.com", true)));
        server.expect(requestTo(startsWith("http://directory.test/api/platform/directory/users?")))
                .andExpect(queryParam("availableOnly", "true"))
                .andRespond(withSuccess("""
                        {"code":0,"data":[{"username":"alice","email":"alice@example.com","displayName":"Alice"},
                        {"username":"alice","email":"alice@example.com","displayName":"Alice"}]}
                        """, MediaType.APPLICATION_JSON));

        var results = search();
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().get("id")).isEqualTo(10L);
        verify(users, never()).save(any());
        server.verify();
    }

    @Test
    void unauthenticatedSearchDoesNotReadDirectory() {
        when(sessions.resolveUser(request)).thenReturn(Optional.empty());
        assertThat(resource.search("", request).getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(users);
        server.verify();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"null", "{\"code\":0,\"data\":{}}"})
    void invalidRosterResponseIsNotReportedAsNoAvailablePeople(String response) {
        expectRoster(response);
        assertThatThrownBy(() -> resource.search("", request)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("candidate response");
        server.verify();
    }

    @Test
    void realDirectoryIdRetainsTheExistingLoginIdentity() {
        var existing = localUser(10L, "keycloak-alice-id@platform.local", true);
        existing.setPlatformUsername("alice");
        when(users.findByEmailIgnoreCase("keycloak-alice-id@platform.local")).thenReturn(Optional.of(existing));
        expectRoster("""
                {"code":0,"data":[{"id":"keycloak-alice-id","username":"alice","displayName":"Alice"}]}
                """);

        assertThat(search()).containsExactly(Map.of("id", 10L, "email", "keycloak-alice-id@platform.local",
                "common_name", "Alice"));
        verify(users, never()).save(any());
        server.verify();
    }

    @Test
    void sharingBeforeFirstLoginUsesTheSameIdentityAsTrustedLogin() {
        Map<String, AnalyticsUser> stored = new java.util.HashMap<>();
        when(users.findByEmailIgnoreCase(any())).thenAnswer(call -> Optional.ofNullable(stored.get(call.getArgument(0))));
        when(users.save(any())).thenAnswer(call -> {
            AnalyticsUser user = call.getArgument(0);
            if (user.getId() == null) user.setId(50L + stored.size());
            stored.put(user.getEmail(), user);
            return user;
        });
        expectRoster("""
                {"code":0,"data":[{"id":"keycloak-alice-id","username":"alice","displayName":"Alice"}]}
                """);

        var selected = search();
        var trustedRequest = new MockHttpServletRequest();
        trustedRequest.setSecure(true);
        trustedRequest.setScheme("https");
        trustedRequest.addHeader("X-Forwarded-Proto", "https");
        trustedRequest.addHeader("X-Forwarded-Host", "bi.test.yuzhicloud.com");
        trustedRequest.addHeader("X-DTS-User", "alice");
        trustedRequest.addHeader("X-DTS-User-Id", "keycloak-alice-id");
        trustedRequest.addHeader("X-DTS-Display-Name", "Alice");
        var trusted = new com.yuzhi.dts.analytics.service.PlatformTrustedUserService(
                new PlatformAuthProperties(true, true, "platform.local", List.of(), false, null, 2000),
                users, mock(GroupService.class), mock(PasswordEncoder.class));
        var loggedIn = trusted.resolveOrProvision(trustedRequest).orElseThrow();

        assertThat(selected).hasSize(1);
        assertThat(selected.getFirst().get("id")).isEqualTo(loggedIn.getId());
        assertThat(stored).hasSize(1);
        assertThat(loggedIn.getPlatformUsername()).isEqualTo("alice");
        server.verify();
    }

    private void expectRoster(String body) {
        server.expect(requestTo(startsWith("http://directory.test/api/platform/directory/users?")))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private static AnalyticsUser localUser(long id, String email, boolean active) {
        var user = new AnalyticsUser();
        user.setId(id);
        user.setEmail(email);
        user.setFirstName("Alice");
        user.setLastName("");
        user.setActive(active);
        return user;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> search() {
        return (List<Map<String, Object>>) resource.search("", request).getBody();
    }

}
