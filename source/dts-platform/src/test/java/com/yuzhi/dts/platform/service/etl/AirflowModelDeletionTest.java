package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AirflowProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpServerErrorException;

class AirflowModelDeletionTest {
    private AirflowClient client;
    private MockRestServiceServer server;
    private static final String URL="http://airflow:8080/api/v1/dags/dts_plan_test";
    @BeforeEach void setup() {
        var properties=new AirflowProperties();properties.setBaseUrl("http://airflow:8080");properties.setEnabled(true);
        var customizer=new MockServerRestTemplateCustomizer();
        client=new AirflowClient(new RestTemplateBuilder(customizer),properties,new ObjectMapper());server=customizer.getServer();
    }
    @Test void requiresConfirmedPauseBeforeDeletion() {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.PATCH))
            .andRespond(withSuccess("{\"is_paused\":false}",MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.pauseDagForDeletion("dts_plan_test")).isInstanceOf(IllegalStateException.class);
        server.verify();
    }
    @Test void absentDagAndAlreadyDeletedMetadataAreIdempotent() {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.PATCH)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.DELETE)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        client.pauseDagForDeletion("dts_plan_test");client.deleteDagMetadata("dts_plan_test");server.verify();
    }
    @Test void outageCannotMasqueradeAsAnAbsentDag() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThatThrownBy(() -> client.pauseDagForDeletion("dts_plan_test")).isInstanceOf(HttpServerErrorException.class);
        server.verify();
    }
}
