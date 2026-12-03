package com.yuzhi.dts.platform.service.development;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AirflowProperties;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.DbtDagService;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AirflowScriptExecutionRunnerTest {

    private static final UUID RUN_ID = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
    private static final String DAG = "dts_script_sandbox";
    private static final String DAG_RUN = "dts_script_0f8fad5bd9cb469fa16570867728950e";

    private AirflowClient airflow;
    private AirflowProperties properties;
    private DbtDagService dags;
    private AirflowScriptExecutionRunner runner;

    @BeforeEach
    void setUp() {
        airflow = mock(AirflowClient.class);
        properties = new AirflowProperties();
        dags = mock(DbtDagService.class);
        when(dags.ensureScriptSandboxDag()).thenReturn(DAG);
        runner = new AirflowScriptExecutionRunner(
            airflow, properties, dags, new ObjectMapper(), Duration.ofMillis(1), Duration.ofMillis(50), Duration.ofMillis(50)
        );
    }

    private static ScriptExecutionRunner.ExecutionRequest request(String type, String content) {
        return new ScriptExecutionRunner.ExecutionRequest(RUN_ID, type, content, 60, 65536, 512, 60, 64, true, null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void submitsTheScriptToTheSandboxDagAndMapsTheTaskResult() throws Exception {
        when(airflow.getDag(DAG)).thenReturn(Optional.empty(), Optional.of(Map.of("dag_id", DAG)));
        when(airflow.getDagRun(DAG, DAG_RUN)).thenReturn(Optional.of(Map.of("state", "running")), Optional.of(Map.of("state", "success")));
        when(airflow.getXcomValue(DAG, DAG_RUN, "run_script", "return_value"))
            .thenReturn(Optional.of("{\"exitCode\":3,\"timedOut\":false,\"stdout\":\"你好\\n\",\"stderr\":\"err\\n\"}"));

        var result = runner.execute(request("python", "print('你好')"));

        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.timedOut()).isFalse();
        assertThat(result.stdout()).isEqualTo("你好\n");
        assertThat(result.stderr()).isEqualTo("err\n");
        assertThat(result.isolationMode()).isEqualTo(AirflowScriptExecutionRunner.MODE_AIRFLOW_CONTAINER_SANDBOX);

        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(airflow).triggerDag(eq(DAG), payload.capture());
        assertThat(payload.getValue()).containsEntry("dag_run_id", DAG_RUN);
        Map<String, Object> conf = (Map<String, Object>) payload.getValue().get("conf");
        assertThat(conf)
            .containsEntry("runId", RUN_ID.toString())
            .containsEntry("scriptType", "PYTHON")
            .containsEntry("timeoutSeconds", 60)
            .containsEntry("maxOutputBytes", 65536)
            .containsEntry("maxMemoryMb", 512)
            .containsEntry("maxProcesses", 64);
        assertThat(new String(Base64.getDecoder().decode((String) conf.get("scriptB64")), StandardCharsets.UTF_8))
            .isEqualTo("print('你好')");
    }

    @Test
    void reportsTheEngineUnavailableWhenAirflowIsDisabledOrTheDagIsNeverLoaded() {
        properties.setEnabled(false);
        assertThatThrownBy(() -> runner.execute(request("SHELL", "echo hi")))
            .isInstanceOf(SandboxedScriptExecutionRunner.SandboxUnavailableException.class)
            .hasMessageContaining("Airflow");

        properties.setEnabled(true);
        when(airflow.getDag(DAG)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> runner.execute(request("SHELL", "echo hi")))
            .isInstanceOf(SandboxedScriptExecutionRunner.SandboxUnavailableException.class)
            .hasMessageContaining(DAG);
        verify(airflow, never()).triggerDag(anyString(), anyMap());
    }

    @Test
    void failsWithoutReadingAResultWhenTheSandboxTaskFails() {
        when(airflow.getDag(DAG)).thenReturn(Optional.of(Map.of("dag_id", DAG)));
        when(airflow.getDagRun(DAG, DAG_RUN)).thenReturn(Optional.of(Map.of("state", "failed")));

        assertThatThrownBy(() -> runner.execute(request("SHELL", "echo hi")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("state=failed");
        verify(airflow, never()).getXcomValue(any(), any(), any(), any());
    }

    @Test
    void stopsWaitingWhenTheRunOutlivesTheTimeoutBudget() {
        when(airflow.getDag(DAG)).thenReturn(Optional.of(Map.of("dag_id", DAG)));
        when(airflow.getDagRun(DAG, DAG_RUN)).thenReturn(Optional.of(Map.of("state", "running")));
        var shortRun = new ScriptExecutionRunner.ExecutionRequest(RUN_ID, "SHELL", "sleep 1", 0, 1024, 512, 0, 64, true, null);

        assertThatThrownBy(() -> runner.execute(shortRun))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("未结束");
    }

    @Test
    void rejectsScriptsThatCannotBePassedToTheSandboxContainer() {
        String oversized = "x".repeat(AirflowScriptExecutionRunner.MAX_SCRIPT_BASE64_LENGTH);
        assertThatThrownBy(() -> runner.execute(request("PYTHON", oversized)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> runner.execute(request("SQL", "select 1")))
            .isInstanceOf(IllegalArgumentException.class);
        verify(dags, never()).ensureScriptSandboxDag();
    }
}
