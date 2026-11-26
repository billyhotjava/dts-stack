package com.yuzhi.dts.admin.service.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClientResponseException;

class KeycloakAdminRestClientDepartmentRepairTest {

    private static final String USER_URL = "http://keycloak.test/admin/realms/dts/users/stable-id";
    private static final String TOKEN = "test-token";

    private MockRestServiceServer server;
    private KeycloakAdminRestClient client;

    @BeforeEach
    void setUp() {
        MockServerRestTemplateCustomizer customizer = new MockServerRestTemplateCustomizer();
        client = new KeycloakAdminRestClient(
            "http://keycloak.test/realms/dts",
            new RestTemplateBuilder().additionalCustomizers(customizer),
            new ObjectMapper()
        );
        server = customizer.getServer();
    }

    @Test
    void readsOneStableUserWithoutLookingUpRolesOrUsername() {
        server.expect(requestTo(USER_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("""
                {"id":"stable-id","username":"staff","attributes":{"dept_code":["D02"]}}
                """, MediaType.APPLICATION_JSON));

        assertThat(client.findByIdStrict("stable-id", TOKEN))
            .get()
            .extracting(KeycloakUserDTO::getUsername)
            .isEqualTo("staff");
        server.verify();
    }

    @Test
    void distinguishesMissingUserFromRemoteAuthenticationFailure() {
        server.expect(requestTo(USER_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(USER_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThat(client.findByIdStrict("stable-id", TOKEN)).isEmpty();
        assertThatThrownBy(() -> client.findByIdStrict("stable-id", TOKEN))
            .isInstanceOfSatisfying(RestClientResponseException.class, exception ->
                assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        server.verify();
    }

    @Test
    void rejectsAResponseForAnotherStableUser() {
        server.expect(requestTo(USER_URL))
            .andRespond(withSuccess("""
                {"id":"unexpected-id","username":"staff"}
                """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.findByIdStrict("stable-id", TOKEN)).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void sendsTheIdentityFieldsWithoutAccountStatusAndExposesAnUncertainResponseWithoutRetrying() {
        // Keycloak 26 clears the email when it is missing from the PUT body; the status must stay untouched.
        server.expect(requestTo(USER_URL))
            .andExpect(method(HttpMethod.PUT))
            .andExpect(content().json("""
                {"username":"staff","email":"staff@example.test","emailVerified":true,
                 "attributes":{"dept_code":["D02"],"custom_attribute":["keep-me"]}}
                """, JsonCompareMode.STRICT))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        KeycloakUserDTO current = new KeycloakUserDTO();
        current.setId("stable-id");
        current.setUsername("staff");
        current.setEmail("staff@example.test");
        current.setEmailVerified(true);
        current.setEnabled(false);

        assertThatThrownBy(() -> client.replaceUserAttributes(
            current, Map.of("dept_code", List.of("D02"), "custom_attribute", List.of("keep-me")), TOKEN
        )).isInstanceOfSatisfying(RestClientResponseException.class, exception ->
            assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
        server.verify();
    }

    @Test
    void strictGroupReadPreservesTheFailureStatus() {
        server.expect(requestTo(USER_URL + "/groups?briefRepresentation=false"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> client.listUserGroupsStrict("stable-id", TOKEN))
            .isInstanceOfSatisfying(RestClientResponseException.class, exception ->
                assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        server.verify();
    }
}
