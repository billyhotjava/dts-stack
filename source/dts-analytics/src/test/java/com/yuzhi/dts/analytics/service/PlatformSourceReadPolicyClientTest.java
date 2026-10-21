package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.config.AnalyticsOutboundPlatformProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class PlatformSourceReadPolicyClientTest {
    private PlatformPermissionClient client;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        var properties = new AnalyticsOutboundPlatformProperties();
        properties.setBaseUrl("http://platform.test");
        properties.setServiceName("dts-analytics");
        properties.setServiceToken("policy-fixture");
        client = new PlatformPermissionClient(new RestTemplateBuilder(), new ObjectMapper(), properties, 1000, 1000, 0, 0, 100);
        server = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(client, "restTemplate")).build();
    }

    @Test
    void sendsCallerSourceIdentityAndReadActionToTheExistingVersionedPolicyEndpoint() {
        server.expect(requestTo("http://platform.test/api/internal/v1/asset-permission/policy"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-DTS-Service", "dts-analytics"))
            .andExpect(header("X-DTS-Service-Token", "policy-fixture"))
            .andExpect(content().json("""
                {"username":"xiezm","userRoles":["ROLE_INST_DATA_OWNER"],"userDeptCode":"INFO",
                 "userClassification":"CONFIDENTIAL","assetClassification":"SECRET","action":"READ",
                 "asset":{"type":"DATASET","id":"source-key","key":"source-key"}}
                """, false))
            .andRespond(withSuccess("{\"applyRls\":true,\"predicates\":[],\"maskedColumns\":[],\"policySource\":\"platform-permission\"}", MediaType.APPLICATION_JSON));
        assertThat(read().authorized()).isTrue();
        server.verify();
    }

    @Test
    void preservesRowAndMaskingRestrictionsForTheCaller() {
        server.expect(anything()).andRespond(withSuccess(
            "{\"applyRls\":true,\"predicates\":[\"dept = 'INFO'\"],\"maskedColumns\":[\"owner\"]}", MediaType.APPLICATION_JSON));
        var result = read();
        assertThat(result.predicates()).containsExactly("dept = 'INFO'");
        assertThat(result.maskedColumns()).containsExactly("owner");
    }

    @Test
    void rejectedRequestsRemainDenied() {
        server.expect(anything()).andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThat(read().status()).isEqualTo("DENIED");
    }

    @Test
    void providerOutagesCannotProduceAnUnrestrictedPolicy() {
        server.expect(anything()).andRespond(withServerError());
        var result = read();
        assertThat(result.authorized()).isFalse();
        assertThat(result.status()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void malformedSuccessfulResponsesFailClosed() {
        server.expect(anything()).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        assertThat(read().authorized()).isFalse();
    }

    @Test
    void anEmptyResponseDoesNotGrantReadAccess() {
        server.expect(anything()).andRespond(withNoContent());
        assertThat(read().authorized()).isFalse();
    }

    @Test
    void invalidJsonDoesNotFallBackToUnrestrictedAccess() {
        server.expect(anything()).andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));
        assertThat(read().status()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void malformedRestrictionListsDoNotBecomeEmptyPolicies() {
        server.expect(anything()).andRespond(withSuccess(
            "{\"applyRls\":true,\"predicates\":\"invalid\",\"maskedColumns\":[]}", MediaType.APPLICATION_JSON));
        assertThat(read().authorized()).isFalse();
    }

    @Test
    void omittedMaskingListsDoNotBecomeUnrestrictedPolicies() {
        server.expect(anything()).andRespond(withSuccess(
            "{\"applyRls\":true,\"predicates\":[]}", MediaType.APPLICATION_JSON));
        assertThat(read().authorized()).isFalse();
    }

    private PlatformPermissionClient.SourcePolicy read() {
        return client.sourceReadPolicy("xiezm", "ROLE_INST_DATA_OWNER", "INFO", "CONFIDENTIAL", "source-key", "SECRET");
    }
}
