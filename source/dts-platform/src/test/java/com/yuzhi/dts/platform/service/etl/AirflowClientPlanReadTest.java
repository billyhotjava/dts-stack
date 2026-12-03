package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AirflowProperties;
import com.yuzhi.dts.platform.service.etl.AirflowClient.AirflowApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;

class AirflowClientPlanReadTest {

    private static final String DAG = "dts_plan_20000000000000000000000000000002";
    private static final String RUN = "scheduled__2026-07-28T08:00:00+00:00";
    private static final String DAG_RUNS = "http://airflow:8080/api/v1/dags/" + DAG + "/dagRuns";
    private static final String TASKS = DAG_RUNS + "/" + RUN + "/taskInstances";

    private MockRestServiceServer server;
    private AirflowClient client;

    @BeforeEach
    void setUp() {
        var customizer = new MockServerRestTemplateCustomizer();
        var properties = new AirflowProperties();
        properties.setBaseUrl("http://airflow:8080");
        client = new AirflowClient(new RestTemplateBuilder(customizer), properties, new ObjectMapper());
        server = customizer.getServer();
    }

    @Test
    void keepsAnEmptyHistorySeparateFromAnAirflowError() {
        String uri = DAG_RUNS + "?order_by=-execution_date&limit=1";
        server.expect(requestTo(uri)).andRespond(withSuccess("{\"dag_runs\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(uri)).andRespond(withServerError());

        assertThat(client.readDagRuns(DAG, 1).path("dag_runs").isEmpty()).isTrue();
        var failure = catchThrowableOfType(AirflowApiException.class, () -> client.readDagRuns(DAG, 1));
        assertThat(failure.httpStatus().orElseThrow()).isEqualTo(500);
        server.verify();
    }

    @Test
    void readsTheExactStepAttemptAndReportsWhenStepsHaveNotAppeared() {
        server.expect(requestTo(TASKS)).andRespond(withResourceNotFound());
        server.expect(requestTo(TASKS + "/dbt_build/logs/3")).andRespond(withSuccess("step log", MediaType.TEXT_PLAIN));

        assertThat(client.readTaskInstances(DAG, RUN).withArray("task_instances").isEmpty()).isTrue();
        assertThat(client.readTaskInstanceLog(DAG, RUN, "dbt_build", 3)).isEqualTo("step log");
        server.verify();
    }

    @Test
    void readsAStringXcomValueAndSeparatesAMissingEntryFromAnError() {
        String xcom = "http://airflow:8080/api/v1/dags/dts_script_sandbox/dagRuns/dts_script_1/taskInstances/run_script/xcomEntries/return_value";
        server.expect(requestTo(xcom)).andRespond(
            withSuccess("{\"key\":\"return_value\",\"value\":\"{\\\"exitCode\\\":0}\"}", MediaType.APPLICATION_JSON)
        );
        server.expect(requestTo(xcom)).andRespond(withResourceNotFound());
        server.expect(requestTo(xcom)).andRespond(withServerError());

        assertThat(client.getXcomValue("dts_script_sandbox", "dts_script_1", "run_script", "return_value")).contains("{\"exitCode\":0}");
        assertThat(client.getXcomValue("dts_script_sandbox", "dts_script_1", "run_script", "return_value")).isEmpty();
        var failure = catchThrowableOfType(
            AirflowApiException.class,
            () -> client.getXcomValue("dts_script_sandbox", "dts_script_1", "run_script", "return_value")
        );
        assertThat(failure.httpStatus().orElseThrow()).isEqualTo(500);
        server.verify();
    }
}
