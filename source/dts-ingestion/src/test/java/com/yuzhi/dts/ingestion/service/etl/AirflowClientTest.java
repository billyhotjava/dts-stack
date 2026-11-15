package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

@ExtendWith(MockitoExtension.class)
class AirflowClientTest {

    @Mock
    private IngestionSettingsService settingsService;

    private AirflowClient client;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        AirflowProperties properties = new AirflowProperties();
        properties.setEnabled(true);
        properties.setBaseUrl("http://airflow.example");
        properties.setApiPath("/api/v1");
        when(settingsService.getSettings(IngestionSettingsService.SERVICE_AIRFLOW))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of()));
        client = new AirflowClient(new RestTemplateBuilder(), properties, settingsService);
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        server = MockRestServiceServer.createServer(restTemplate);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void authenticationFailureCannotBeReportedAsDagRegistrationTimeout(int status) {
        server.expect(requestTo("http://airflow.example/api/v1/dags/orders"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withStatus(HttpStatus.valueOf(status)).body("password=fixture-secret"));

        assertThatThrownBy(() -> client.waitForDag("orders", Duration.ZERO, Duration.ZERO))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith("AIRFLOW_ACCESS_DENIED:")
            .hasCauseInstanceOf(org.springframework.web.client.HttpStatusCodeException.class)
            .message().doesNotContain("fixture-secret", "password", "TIMEOUT");
        server.verify();
    }

    @Test
    void anUnparsedDagStillReturnsNotReady() {
        server.expect(requestTo("http://airflow.example/api/v1/dags/orders"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client.waitForDag("orders", Duration.ZERO, Duration.ZERO)).isFalse();
        server.verify();
    }

    @Test
    void aRegisteredDagStillReturnsReady() {
        server.expect(requestTo("http://airflow.example/api/v1/dags/orders"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withStatus(HttpStatus.OK));

        assertThat(client.waitForDag("orders", Duration.ZERO, Duration.ZERO)).isTrue();
        server.verify();
    }

    @Test
    void strictDagLifecycleExceptionsMustNotExposeExternalResponseBody() {
        server.expect(requestTo("http://airflow.example/api/v1/dags/orders"))
            .andExpect(method(HttpMethod.DELETE))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("{\"token\":\"secret-token\"}"));

        assertThatThrownBy(() -> client.deleteDagStrict("orders"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("AIRFLOW_DAG_DELETE_HTTP_FAILED: status=500")
            .message()
            .doesNotContain("secret-token", "token");
        server.verify();
    }

    @Test
    void setDagPausedRetriesWhenAirflowHasNotParsedTheFreshlyPublishedDag() {
        server.expect(requestTo("http://airflow.example/api/v1/dags/ingestion_revision_45_task_12_revision_45"))
            .andExpect(method(HttpMethod.PATCH))
            .andRespond(withStatus(HttpStatus.NOT_FOUND).body("{\"detail\":\"Dag not found\"}"));
        server.expect(requestTo("http://airflow.example/api/v1/dags/ingestion_revision_45_task_12_revision_45"))
            .andExpect(method(HttpMethod.PATCH))
            .andRespond(withStatus(HttpStatus.OK));

        client.setDagPausedStrict("ingestion_revision_45_task_12_revision_45", false);

        server.verify();
    }

    @Test
    void setDagPausedFailsImmediatelyOnNonNotFoundErrors() {
        server.expect(requestTo("http://airflow.example/api/v1/dags/orders"))
            .andExpect(method(HttpMethod.PATCH))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> client.setDagPausedStrict("orders", true))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("AIRFLOW_DAG_STATE_UPDATE_HTTP_FAILED: status=403");
        server.verify();
    }

    @Test
    void triggerFailureMustReturnStableMessageInsteadOfExternalResponseBody() {
        server.expect(requestTo("http://airflow.example/api/v1/dags/orders/dagRuns"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("client_secret=line-secret"));

        AirflowClient.TriggerResult result = client.triggerDag("orders", Map.of("conf", Map.of()));

        assertThat(result.success()).isFalse();
        assertThat(result.message()).isEqualTo("Airflow DAG 触发失败");
        assertThat(result.message()).doesNotContain("line-secret", "client_secret");
        server.verify();
    }

    @Test
    void taskStopTargetsExactlyOneRunAndDisablesEveryExpansionAndDryRun() {
        server.expect(requestTo("http://airflow.example/api/v1/dags/orders/updateTaskInstancesState"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content().json("""
                {"task_id":"writer_a","dag_run_id":"manual__2026-11-16T00:00:00Z",
                 "new_state":"failed","dry_run":false,"include_upstream":false,"include_downstream":false,
                 "include_future":false,"include_past":false}
                """, true))
            .andRespond(withStatus(HttpStatus.OK).contentType(org.springframework.http.MediaType.APPLICATION_JSON).body("{}"));
        client.failTaskInstanceStrict("orders", "manual__2026-11-16T00:00:00Z", "writer_a");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 500})
    void taskStopFailurePropagatesToCancellationCommandBoundary(int status) {
        server.expect(requestTo("http://airflow.example/api/v1/dags/orders/updateTaskInstancesState"))
            .andExpect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.valueOf(status)));
        assertThatThrownBy(() -> client.failTaskInstanceStrict("orders", "run-one", "writer"))
            .isInstanceOf(org.springframework.web.client.HttpStatusCodeException.class);
        server.verify();
    }

    @Test
    void taskStopRejectsMissingIdentityBeforeAnyHttpRequest() {
        assertThatThrownBy(() -> client.failTaskInstanceStrict("orders", "", "writer"))
            .hasMessage("AIRFLOW_TASK_STOP_NOT_CONFIGURED");
        server.verify();
    }
}
