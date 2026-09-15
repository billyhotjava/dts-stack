package com.yuzhi.dts.admin.service.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class KeycloakAdminStrictLookupTest {

    private KeycloakAdminRestClient client;
    private MockRestServiceServer server;
    private static final String QUERY = "http://localhost/admin/realms/test/users?username=alice&exact=true";

    @BeforeEach
    void prepareClient() {
        client = new KeycloakAdminRestClient("http://localhost/realms/test", new RestTemplateBuilder(), new ObjectMapper());
        server = MockRestServiceServer.createServer((RestTemplate) ReflectionTestUtils.getField(client, "restTemplate"));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 503})
    void httpFailureIsNotAnAbsentUser(int status) {
        server.expect(requestTo(QUERY)).andRespond(withStatus(HttpStatus.valueOf(status)));
        assertThatThrownBy(() -> client.findByUsernameStrict("alice", "test-token"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("查询 Keycloak 用户失败");
        server.verify();
    }

    @Test
    void malformedResponseIsNotAnAbsentUser() {
        server.expect(requestTo(QUERY)).andRespond(withSuccess("not-json", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.findByUsernameStrict("alice", "test-token"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("查询 Keycloak 用户失败");
        server.verify();
    }

    @Test
    void emptySearchIsAnAbsentUser() {
        server.expect(requestTo(QUERY)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        assertThat(client.findByUsernameStrict("alice", "test-token")).isEmpty();
        server.verify();
    }

    @Test
    void matchingSearchPreservesTheExistingIdentity() {
        server.expect(requestTo(QUERY)).andRespond(withSuccess("[{\"id\":\"kc-existing\",\"username\":\"alice\"}]", MediaType.APPLICATION_JSON));
        assertThat(client.findByUsernameStrict("alice", "test-token").orElseThrow().getId()).isEqualTo("kc-existing");
        server.verify();
    }
}
