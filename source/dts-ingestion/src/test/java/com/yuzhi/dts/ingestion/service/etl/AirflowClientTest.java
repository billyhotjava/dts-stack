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
    @Test
    void historyReadsUseStableIdOrderAndTheFrozenLogicalDateUpperBound() throws Exception {
        var through=java.time.Instant.parse("2026-11-16T00:00:00Z");
        server.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/api/v1/dags/orders/dagRuns");
            var params=org.springframework.web.util.UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams();
            assertThat(params.getFirst("limit")).isEqualTo("20");
            assertThat(params.getFirst("offset")).isEqualTo("20");
            assertThat(params.getFirst("order_by")).isEqualTo("id");
            assertThat(org.springframework.web.util.UriUtils.decode(params.getFirst("execution_date_lte"),java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo(through.toString());
        }).andExpect(method(HttpMethod.GET)).andRespond(
            org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess(
                "{\"dag_runs\":[{\"dag_id\":\"orders\",\"dag_run_id\":\"native-run-21\"}],\"total_entries\":21}",
                org.springframework.http.MediaType.APPLICATION_JSON));
        var result=client.listDagRunsForHistory("orders",20,20,through).orElseThrow();
        assertThat(result.totalEntries()).isEqualTo(21);
        assertThat(result.runs()).hasSize(1);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints={401,500})
    void failedHistoryRequestCannotBeConvertedIntoAnEmptySuccessfulPage(int status) {
        server.expect(request -> assertThat(request.getURI().getPath()).endsWith("/dags/orders/dagRuns"))
            .andRespond(withStatus(HttpStatus.valueOf(status)).body("deliberate external failure body"));
        assertThatThrownBy(() -> client.listDagRunsForHistory("orders",0,20,java.time.Instant.now()))
            .isInstanceOf(org.springframework.web.client.HttpStatusCodeException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings={"wrong-dag","oversized-page","missing-total","duplicate-run"})
    void invalidHistoryResponsesCannotAdvanceTheBackgroundCursor(String defect) throws Exception {
        var runs=new java.util.ArrayList<Map<String,Object>>();
        int count="oversized-page".equals(defect) ? 21 : ("duplicate-run".equals(defect) ? 2 : 1);
        for (int i=0;i<count;i++) runs.add(Map.of("dag_id","wrong-dag".equals(defect) ? "unrelated-source" : "orders","dag_run_id","duplicate-run".equals(defect) ? "same-run" : "run-"+i));
        var body=new java.util.LinkedHashMap<String,Object>();
        body.put("dag_runs",runs);
        if (!"missing-total".equals(defect)) body.put("total_entries",count);
        server.expect(request -> assertThat(request.getURI().getPath()).endsWith("/dags/orders/dagRuns"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess(
                new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(body),org.springframework.http.MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.listDagRunsForHistory("orders",0,20,java.time.Instant.now()))
            .isInstanceOf(IllegalStateException.class).hasMessageStartingWith("AIRFLOW_HISTORY_");
        server.verify();
    }

    @Test
    void disabledHistoryConnectionIsReportedAsNotConfiguredWithoutAnHttpCall() {
        when(settingsService.getSettings(IngestionSettingsService.SERVICE_AIRFLOW))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of("enabled",false)));
        assertThat(client.listDagRunsForHistory("orders",0,20,java.time.Instant.now())).isEmpty();
        server.verify();
    }

}
