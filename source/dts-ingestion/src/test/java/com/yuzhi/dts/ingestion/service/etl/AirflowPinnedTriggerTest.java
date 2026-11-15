package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AirflowPinnedTriggerTest {
    AirflowClient client;
    AirflowAdapter adapter;
    final String runId = "ingestion_execution_42";
    final Map<String, Object> conf = Map.of("ingestion_execution_id", 42L);
    final AirflowAdapter.AirflowRequest request = new AirflowAdapter.AirflowRequest(true, "execution-dag", null, null, null);

    @BeforeEach
    void setUp() {
        client = mock(AirflowClient.class);
        var settings = mock(IngestionSettingsService.class);
        when(settings.getSettings(IngestionSettingsService.SERVICE_AIRFLOW)).thenReturn(
            new IngestionSettingsService.SettingsSnapshot(Map.of("enabled", true, "dagReadyWaitSeconds", 0,
                "dagTriggerRetrySeconds", 0, "dagNotFoundRetryWaitSeconds", 0)));
        when(settings.getSettings(IngestionSettingsService.SERVICE_ADDAX)).thenReturn(
            new IngestionSettingsService.SettingsSnapshot(Map.of("enabled", false)));
        adapter = new AirflowAdapter(client, new AirflowProperties(), new AddaxProperties(), settings);
    }

    @Test
    void postsThePersistedRuntimeIdAlongsideTheOriginalConf() {
        when(client.triggerDag("execution-dag", Map.of("conf", conf, "dag_run_id", runId)))
            .thenReturn(new AirflowClient.TriggerResult(true, 201, null, Map.of("dag_run_id", runId)));
        assertThat(adapter.triggerIfRequested(request, conf, true, runId)).containsEntry("status", "triggered");
        verify(client).triggerDag("execution-dag", Map.of("conf", conf, "dag_run_id", runId));
    }

    @Test
    void conflictReattachesToTheSameExistingRunWithoutAnotherPost() {
        when(client.triggerDag(anyString(), anyMap())).thenReturn(new AirflowClient.TriggerResult(false, 409, "already exists", null));
        when(client.getDagRunLookup("execution-dag", runId)).thenReturn(
            AirflowClient.DagRunLookupResult.found(200, Map.of("dag_run_id", runId, "state", "running")));
        assertThat(adapter.triggerIfRequested(request, conf, true, runId)).containsEntry("status", "triggered");
        verify(client, times(1)).triggerDag(anyString(), anyMap());
    }

    @Test
    void aLostPostResponseCanBeConfirmedUsingTheSavedRunId() {
        when(client.triggerDag(anyString(), anyMap())).thenReturn(new AirflowClient.TriggerResult(false, -1, "timeout", null));
        when(client.getDagRunLookup("execution-dag", runId)).thenReturn(
            AirflowClient.DagRunLookupResult.found(200, Map.of("dag_run_id", runId, "state", "success")));
        assertThat(adapter.triggerIfRequested(request, conf, true, runId)).containsEntry("status", "triggered");
        verify(client, times(1)).triggerDag(anyString(), anyMap());
    }

    @Test
    void anUnknownPostResultStaysUnconfirmedInsteadOfReleasingTheExecution() {
        when(client.triggerDag(anyString(), anyMap())).thenReturn(new AirflowClient.TriggerResult(false, -1, "timeout", null));
        when(client.getDagRunLookup("execution-dag", runId)).thenReturn(AirflowClient.DagRunLookupResult.notFound(404, "not yet visible"));
        assertThat(adapter.triggerIfRequested(request, conf, true, runId))
            .containsEntry("status", "unconfirmed").containsEntry("code", "AIRFLOW_TRIGGER_UNCONFIRMED");
        verify(client, times(1)).triggerDag(anyString(), anyMap());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {408, 500, 502, 503, 504})
    void timeoutOrServerFailureCannotBeTreatedAsAConfirmedRejection(int status) {
        when(client.triggerDag(anyString(), anyMap())).thenReturn(new AirflowClient.TriggerResult(false, status, "uncertain", null));
        when(client.getDagRunLookup("execution-dag", runId)).thenReturn(AirflowClient.DagRunLookupResult.error(503, "lookup unavailable"));
        assertThat(adapter.triggerIfRequested(request, conf, true, runId))
            .containsEntry("status", "unconfirmed").containsEntry("code", "AIRFLOW_TRIGGER_UNCONFIRMED");
        verify(client, times(1)).triggerDag(anyString(), anyMap());
    }

    @Test
    void anExplicitPermissionRejectionDoesNotPretendThatARunExists() {
        when(client.triggerDag(anyString(), anyMap())).thenReturn(new AirflowClient.TriggerResult(false, 403, "forbidden", null));
        assertThat(adapter.triggerIfRequested(request, conf, true, runId)).containsEntry("status", "failed");
        verify(client, never()).getDagRunLookup(anyString(), anyString());
    }
}
