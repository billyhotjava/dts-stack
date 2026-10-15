package com.yuzhi.dts.analytics.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.yuzhi.dts.analytics.config.DtsAdminProperties;
import com.yuzhi.dts.analytics.service.audit.AdminAuditIngestClient.Outcome;
import com.yuzhi.dts.analytics.service.audit.AdminAuditIngestClient.SubmissionResult;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class AdminAuditIngestClientTest {

    private static final String EVENT_ID = "analytics-11111111-2222-3333-4444-555555555555";

    @Test
    void recordedAcknowledgementIsDeliveredWithServiceHeaders() {
        AdminAuditIngestClient client = new AdminAuditIngestClient(props(), new RestTemplateBuilder());
        MockRestServiceServer server = bind(client);
        server
            .expect(requestTo("http://admin.test/api/audit-events"))
            .andExpect(method(POST))
            .andExpect(header("X-DTS-Service", "dts-analytics"))
            .andExpect(header("X-DTS-Service-Token", "analytics-secret"))
            .andExpect(jsonPath("$.eventId").value(EVENT_ID))
            .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                .body("{\"status\":\"RECORDED\",\"eventId\":\"" + EVENT_ID + "\"}"));

        SubmissionResult result = client.submit(EVENT_ID, Map.of("eventId", EVENT_ID));

        server.verify();
        assertThat(result.outcome()).isEqualTo(Outcome.RECORDED);
        assertThat(result.delivered()).isTrue();
    }

    @Test
    void duplicateAcknowledgementIsDelivered() {
        assertThat(respond(HttpStatus.OK, "{\"status\":\"DUPLICATE\",\"eventId\":\"" + EVENT_ID + "\"}").outcome())
            .isEqualTo(Outcome.DUPLICATE);
    }

    @Test
    void badRequestIsPermanentSoItIsDeadLetteredNotLooped() {
        SubmissionResult result = respond(HttpStatus.BAD_REQUEST, "");
        assertThat(result.outcome()).isEqualTo(Outcome.PERMANENT);
        assertThat(result.errorCode()).isEqualTo("HTTP_400");
    }

    @Test
    void idempotencyConflictIsPermanent() {
        assertThat(respond(HttpStatus.CONFLICT, "{\"status\":\"IDEMPOTENCY_CONFLICT\",\"eventId\":\"" + EVENT_ID + "\"}").errorCode())
            .isEqualTo("IDEMPOTENCY_CONFLICT");
    }

    @Test
    void unavailableAndUnauthorizedAreRetryable() {
        assertThat(respond(HttpStatus.SERVICE_UNAVAILABLE, "{\"status\":\"TEMPORARILY_UNAVAILABLE\"}").outcome())
            .isEqualTo(Outcome.RETRYABLE);
        assertThat(respond(HttpStatus.UNAUTHORIZED, "").outcome()).isEqualTo(Outcome.RETRYABLE);
    }

    @Test
    void acknowledgementForAnotherEventIsNotTrusted() {
        SubmissionResult result = respond(HttpStatus.CREATED, "{\"status\":\"RECORDED\",\"eventId\":\"other\"}");
        assertThat(result.outcome()).isEqualTo(Outcome.RETRYABLE);
        assertThat(result.errorCode()).isEqualTo("ACK_EVENT_ID_MISMATCH");
    }

    @Test
    void disabledAdminHasNoEndpoint() {
        DtsAdminProperties props = props();
        props.setEnabled(false);
        assertThat(new AdminAuditIngestClient(props, new RestTemplateBuilder()).isEnabled()).isFalse();
    }

    private SubmissionResult respond(HttpStatus status, String body) {
        AdminAuditIngestClient client = new AdminAuditIngestClient(props(), new RestTemplateBuilder());
        MockRestServiceServer server = bind(client);
        server
            .expect(requestTo("http://admin.test/api/audit-events"))
            .andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
        SubmissionResult result = client.submit(EVENT_ID, Map.of("eventId", EVENT_ID));
        server.verify();
        return result;
    }

    private MockRestServiceServer bind(AdminAuditIngestClient client) {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        return MockRestServiceServer.bindTo(restTemplate).build();
    }

    private DtsAdminProperties props() {
        DtsAdminProperties props = new DtsAdminProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://admin.test");
        props.setApiPath("/api");
        props.setServiceName("dts-analytics");
        props.setServiceToken("analytics-secret");
        return props;
    }
}
