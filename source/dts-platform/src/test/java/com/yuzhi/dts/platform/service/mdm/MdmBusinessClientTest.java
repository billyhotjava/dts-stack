package com.yuzhi.dts.platform.service.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.mdm.MdmBusinessClient.Scope;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.client.RestClient;

class MdmBusinessClientTest {

    private static final String BASE = "http://dts-mdm:8089";
    private static final String ACTOR = "stable-user-id";
    private static final UUID DOMAIN = UUID.fromString("ff4a9116-432a-424b-a7c3-04183e8cdf41");
    private static final String PATH = BASE + "/api/internal/mdm/v2/business-domains/" + DOMAIN + "/objects";
    private static final Scope READ = new Scope(DOMAIN, ACTOR, "READ", "PUBLIC", null, false);
    private final ObjectMapper mapper = new ObjectMapper();
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final MdmBusinessClient client = new MdmBusinessClient(builder.build(), mapper, BASE + "/", "platform-pair-token");

    @Test
    void callsOnlyTheConfiguredServiceOnTheFixedBusinessPathAndUnwrapsItsEnvelope() {
        String action = "/COST_CENTER/definition/versions/2/approve";
        server.expect(requestTo(PATH + action))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-DTS-Service", "dts-platform"))
            .andExpect(header("X-DTS-Service-Token", "platform-pair-token"))
            .andExpect(header("X-DTS-MDM-Actor", ACTOR))
            .andExpect(header("X-DTS-MDM-Access", "READ,MODEL_REVIEW"))
            .andExpect(header("X-DTS-MDM-Domain-Id", DOMAIN.toString()))
            .andExpect(content().json("{\"revision\":3}"))
            .andRespond(withSuccess("{\"status\":200,\"data\":{\"version\":2,\"status\":\"APPROVED\"}}", MediaType.APPLICATION_JSON));

        var response = client.callBusiness(HttpMethod.POST, action, new Scope(DOMAIN, ACTOR, "READ,MODEL_REVIEW", "SECRET", null, false),
            mapper.createObjectNode().put("revision", 3));
        assertThat(response.path("version").intValue()).isEqualTo(2);
        server.verify();
    }

    @Test
    void preservesKnownBusinessErrorCodesWithSanitizedDetails() {
        server.expect(requestTo(PATH)).andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
            .body("{\"status\":-1,\"code\":\"MDM_OBJECT_SELF_REVIEW\",\"message\":\"internal-data\"}"));
        ErrorResponseException failure = catchThrowableOfType(ErrorResponseException.class,
            () -> client.callBusiness(HttpMethod.GET, "", READ, null));
        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(failure.getBody().getProperties()).containsEntry("code", "MDM_OBJECT_SELF_REVIEW");
        assertThat(failure.getBody().getDetail()).doesNotContain("internal-data");
        server.verify();
    }

    @Test
    void forwardsTheDeclaredValidationMessageAndFieldCode() {
        String path = "/COST_CENTER/records";
        server.expect(requestTo(PATH + path)).andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
            .body("""
                {"status":-1,"code":"MDM_RECORD_INVALID_VALUES","message":" 请填写归口部门 ","data":{"field":"owner_unit"}}
                """));
        ErrorResponseException failure = catchThrowableOfType(ErrorResponseException.class,
            () -> client.callBusiness(HttpMethod.POST, path, READ, null));
        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(failure.getBody().getDetail()).isEqualTo(" 请填写归口部门 ");
        assertThat(failure.getBody().getProperties()).containsEntry("field", "owner_unit");
        server.verify();
    }

    @Test
    void unavailableConnectionAndMalformedServiceResponseNeverLookLikeEmptyData() {
        server.expect(requestTo(PATH)).andRespond(withException(new IOException("internal host down")));
        server.expect(requestTo(PATH)).andRespond(withSuccess("{\"status\":200,\"data\":null}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(PATH)).andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
            .body("{\"status\":-1,\"code\":\"FORBIDDEN\",\"message\":\"bad internal token\"}"));

        for (int request = 0; request < 3; request++) {
            assertUnavailable(client);
        }
        server.verify();
    }

    @Test
    void unavailableConfigurationNeverCallsTheUpstream() {
        assertUnavailable(new MdmBusinessClient(builder.build(), mapper, "", "platform-pair-token"));
        assertUnavailable(new MdmBusinessClient(builder.build(), mapper, BASE, ""));
        assertUnavailable(new MdmBusinessClient(builder.build(), mapper, "http://user:password@dts-mdm:8089", "platform-pair-token"));
        server.verify();
    }

    @Test
    void businessRoutesPreserveQueriesAndUseOnlyTrustedScopeHeaders() {
        String path = PATH + "/COST_CENTER/records?keyword=a%2Bb%26c";
        server.expect(requestTo(path))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-MDM-Domain-Id", DOMAIN.toString()))
            .andExpect(header("X-DTS-MDM-Actor", ACTOR))
            .andExpect(header("X-DTS-MDM-Access", "READ"))
            .andExpect(header("X-DTS-MDM-Max-Data-Level", "SECRET"))
            .andExpect(header("X-DTS-MDM-Department", "DTS-D01"))
            .andExpect(header("X-DTS-MDM-Institute-Wide", "false"))
            .andRespond(withSuccess("{\"status\":200,\"data\":{\"items\":[],\"total\":0}}", MediaType.APPLICATION_JSON));
        var response = client.callBusiness(HttpMethod.GET, "/COST_CENTER/records",
            new Scope(DOMAIN, ACTOR, "READ", "SECRET", "DTS-D01", false), null, Map.of("keyword", "a+b&c"));
        assertThat(response.path("items").isArray()).isTrue();
        server.verify();
    }

    @Test
    void approvalListForwardsOptionalProviderAndReportsMalformedResponsesAsUnavailable() {
        String approvals = BASE + "/api/internal/mdm/v2/business-domains/" + DOMAIN + "/approvals";
        Scope reviewer = new Scope(DOMAIN, ACTOR, "READ,MODEL_REVIEW", "SECRET", null, false);
        server.expect(requestTo(approvals + "?scope=review&provider=BUILTIN"))
            .andExpect(method(HttpMethod.GET)).andExpect(header("X-DTS-MDM-Access", "READ,MODEL_REVIEW"))
            .andRespond(withSuccess("{\"status\":200,\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(approvals + "?scope=mine"))
            .andRespond(withSuccess("{\"status\":200,\"data\":{}}", MediaType.APPLICATION_JSON));

        assertThat(client.approvals(reviewer, "review", "BUILTIN").isEmpty()).isTrue();
        ErrorResponseException failure = catchThrowableOfType(ErrorResponseException.class,
            () -> client.approvals(reviewer, "mine", null));
        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(failure.getBody().getProperties()).containsEntry("code", "MDM_BUSINESS_SERVICE_UNAVAILABLE");
        server.verify();
    }

    private static void assertUnavailable(MdmBusinessClient target) {
        ErrorResponseException failure = catchThrowableOfType(ErrorResponseException.class,
            () -> target.callBusiness(HttpMethod.GET, "", READ, null));
        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(failure.getBody().getProperties()).containsEntry("code", "MDM_BUSINESS_SERVICE_UNAVAILABLE");
        assertThat(failure.getBody().getDetail()).doesNotContain("internal");
    }
}
