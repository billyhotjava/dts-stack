package com.yuzhi.dts.platform.service.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.infra.InfraExternalRunLog;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.infra.InfraExternalRunLogRepository;
import com.yuzhi.dts.platform.repository.ops.OpsBackfillRequestRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class OpsServiceInstanceMonitoringTest {
    private InfraExternalRunLogRepository runLogs;
    private AirflowClient airflow;
    private OpsBackfillRequestRepository backfills;
    private OpsService service;

    @BeforeEach
    void setUp() {
        runLogs = mock(InfraExternalRunLogRepository.class);
        airflow = mock(AirflowClient.class);
        backfills = mock(OpsBackfillRequestRepository.class);
        service = new OpsService(runLogs, mock(GovQualityRunRepository.class),
            mock(WarehousePlanOperationsReadPort.class), backfills, airflow,
            new ObjectMapper(), mock(ModelingIdentityService.class));
    }

    @Test
    void instanceListCountsAnIngestionExecutionOnceAndKeepsItsDagAndLogIdentity() {
        String dag = "ingestion_revision_2_execution_13_task_13";
        var ingestion = run("INGESTION_TASK", "预算接入", "manual__one", "SUCCESS",
            "{\"airflowDagId\":\"" + dag + "\",\"taskId\":13,\"executionDbId\":42}");
        var duplicate = run("AIRFLOW_DAG", dag, "manual__one", "SUCCESS", "{\"dagId\":\"" + dag + "\"}");
        var unrelated = run("AIRFLOW_DAG", "other_dag", "manual__one", "SUCCESS", "{\"dagId\":\"other_dag\"}");
        var placeholder = run("INGESTION_TASK", "预算接入", "preparing-42", "PREPARING", "{}");
        when(runLogs.findTop200ByOrderByStartedAtDesc()).thenReturn(List.of(duplicate, ingestion, unrelated, placeholder));

        var rows = service.listInstances(null, null, null, 200);

        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst()).containsEntry("artifactName", "预算接入")
            .containsEntry("dagId", dag).containsEntry("ingestionTaskId", 13).containsEntry("executionId", 42);
        assertThat(rows.getLast()).containsEntry("artifactName", "other_dag");
    }

    @Test
    void statusFilterUsesTheSameSuccessAndFailureFamiliesAsTheOverview() {
        when(runLogs.findTop200ByOrderByStartedAtDesc()).thenReturn(List.of(
            run("DBT_RUN", "one", "one", "SUCCESS", "{}"),
            run("DBT_RUN", "two", "two", "SUCCEEDED", "{}"),
            run("DBT_RUN", "three", "three", "ERROR", "{}"),
            run("DBT_RUN", "four", "four", "FAILED", "{}")
        ));

        assertThat(service.listInstances(null, "SUCCESS", null, 200)).hasSize(2);
        assertThat(service.listInstances(null, "FAILED", null, 200)).hasSize(2);
    }

    @Test
    void modelProcessingFilterIncludesManagedDagsAndLegacyDbtRuns() {
        when(runLogs.findTop200ByOrderByStartedAtDesc()).thenReturn(List.of(
            run("AIRFLOW_DAG", "recompute", "recompute", "SUCCESS", "{\"dagId\":\"dts_plan_example\"}"),
            run("AIRFLOW_DAG", "build", "build", "SUCCESS", "{\"dagId\":\"dts_release_build_postgres_primary\"}"),
            run("DBT_RUN", "legacy", "legacy", "SUCCESS", "{}"),
            run("AIRFLOW_DAG", "other", "other", "SUCCESS", "{\"dagId\":\"other_dag\"}")
        ));

        assertThat(service.listInstances("DBT_RUN", null, null, 200))
            .extracting(row -> row.get("externalRunId")).containsExactly("recompute", "build", "legacy");
        assertThat(service.listInstances("AIRFLOW_DAG", null, null, 200))
            .extracting(row -> row.get("externalRunId")).containsExactly("other");
    }

    @Test
    void controlledModelDagsCannotBeTriggeredThroughTheGenericBackfillPayload() {
        for (String dag : List.of("dts_release_build_postgres_primary", "dts_plan_example")) {
            assertThatThrownBy(() -> service.createBackfill("operator", dag,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 2), "reprocess"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("调度计划");
        }
        verify(airflow, never()).triggerDag(any(), any());
        verify(backfills, never()).save(any());
    }

    private static InfraExternalRunLog run(String entry, String name, String runId, String status, String metrics) {
        var row = new InfraExternalRunLog();
        row.setId(UUID.randomUUID());
        row.setEntryKey(entry);
        row.setArtifactName(name);
        row.setExternalRunId(runId);
        row.setStatus(status);
        row.setStartedAt(Instant.parse("2026-10-17T10:00:00Z"));
        row.setMetricsJson(metrics);
        return row;
    }
}
