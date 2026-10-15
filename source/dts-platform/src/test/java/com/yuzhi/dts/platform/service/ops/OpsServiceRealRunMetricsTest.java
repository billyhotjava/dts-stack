package com.yuzhi.dts.platform.service.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.infra.InfraExternalRunLog;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.infra.InfraExternalRunLogRepository;
import com.yuzhi.dts.platform.repository.ops.OpsBackfillRequestRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** S10DC-175: 运行概览 totals, success rate and retry rate count real runs only. */
class OpsServiceRealRunMetricsTest {

    private static final String DAG_ID = "ingestion_revision_2_execution_1_task_1";
    private static final String DAG_RUN_ID = "manual__2026-10-15T03:24:34.296331+00:00";
    private static final UUID TASK_ARTIFACT = UUID.nameUUIDFromBytes("ingestion-task:1".getBytes());

    private InfraExternalRunLogRepository runLogs;
    private OpsService service;
    private Instant base;

    @BeforeEach
    void setUp() {
        runLogs = mock(InfraExternalRunLogRepository.class);
        GovQualityRunRepository qualityRuns = mock(GovQualityRunRepository.class);
        when(qualityRuns.findTop100ByStatusOrderByCreatedDateDesc("FAILED")).thenReturn(List.of());
        ModelingIdentityService identities = mock(ModelingIdentityService.class);
        when(identities.asCurrentUser(any(), any())).thenReturn(List.of());
        service = new OpsService(
            runLogs,
            qualityRuns,
            mock(WarehousePlanOperationsReadPort.class),
            mock(OpsBackfillRequestRepository.class),
            mock(AirflowClient.class),
            new ObjectMapper(),
            identities
        );
        base = Instant.now().minus(Duration.ofHours(1));
    }

    /** The three rows reported in S10DC-175 for a single manual execution. */
    private List<InfraExternalRunLog> bugScenarioRows() {
        InfraExternalRunLog dagRun = run(
            ExternalRunLogService.ENTRY_AIRFLOW,
            DAG_ID,
            DAG_RUN_ID,
            "SUCCESS",
            base.plusSeconds(6),
            base.plusSeconds(14),
            "{\"dagId\":\"" + DAG_ID + "\"}"
        );
        InfraExternalRunLog orphanPlaceholder = run(
            ExternalRunLogService.ENTRY_INGESTION,
            "项目节点计划导入-1014",
            "preparing-722734ca",
            "PREPARING",
            base,
            null,
            "{\"taskId\":1}"
        );
        InfraExternalRunLog ingestionRun = run(
            ExternalRunLogService.ENTRY_INGESTION,
            "项目节点计划导入-1014",
            DAG_RUN_ID,
            "SUCCESS",
            base,
            base.plusSeconds(20),
            "{\"taskId\":1,\"executionDbId\":1,\"airflowDagId\":\"" + DAG_ID + "\",\"retryCount\":0}"
        );
        return new ArrayList<>(List.of(dagRun, orphanPlaceholder, ingestionRun));
    }

    @Test
    void overviewCountsOneManualExecutionOnce() {
        List<InfraExternalRunLog> finished = bugScenarioRows().stream().filter(row -> row.getFinishedAt() != null).toList();
        when(runLogs.findByFinishedAtGreaterThanEqualAndFinishedAtLessThan(any(), any())).thenReturn(finished);
        when(runLogs.findByStatusInAndFinishedAtIsNull(any())).thenReturn(List.of());

        Map<String, Object> overview = service.overview();

        assertThat(overview.get("totalRuns")).isEqualTo(1L);
        assertThat(overview.get("successRate")).isEqualTo(100.0);
        assertThat(overview.get("running")).isEqualTo(0L);
    }

    @Test
    void overviewDoesNotCountPreparingPlaceholdersOrDuplicatedDagRunsAsRunning() {
        InfraExternalRunLog runningIngestion = run(
            ExternalRunLogService.ENTRY_INGESTION,
            "task",
            "manual__run",
            "RUNNING",
            base,
            null,
            "{\"airflowDagId\":\"dag_a\"}"
        );
        InfraExternalRunLog runningDag = run(ExternalRunLogService.ENTRY_AIRFLOW, "dag_a", "manual__run", "RUNNING", base, null, "{\"dagId\":\"dag_a\"}");
        InfraExternalRunLog otherDag = run(ExternalRunLogService.ENTRY_AIRFLOW, "dag_b", "scheduled__x", "RUNNING", base, null, "{\"dagId\":\"dag_b\"}");
        when(runLogs.findByFinishedAtGreaterThanEqualAndFinishedAtLessThan(any(), any())).thenReturn(List.of());
        when(runLogs.findByStatusInAndFinishedAtIsNull(any())).thenReturn(List.of(runningIngestion, runningDag, otherDag));

        assertThat(service.overview().get("running")).isEqualTo(2L);
    }

    @SuppressWarnings("unchecked")
    @Test
    void devCenterMetricsReportsNoRetryForASingleExecution() {
        when(runLogs.findForMetrics(any(), any(), any(), any(), any(), any())).thenReturn(bugScenarioRows());

        Map<String, Object> summary = (Map<String, Object>) service.devCenterMetrics(7, null, null, null, null, null).get("summary");

        assertThat(summary.get("totalRuns")).isEqualTo(1L);
        assertThat(summary.get("successRuns")).isEqualTo(1L);
        assertThat(summary.get("successRate")).isEqualTo(100.0);
        assertThat(summary.get("retryRuns")).isEqualTo(0L);
        assertThat(summary.get("retryRate")).isEqualTo(0.0);
    }

    @SuppressWarnings("unchecked")
    @Test
    void repeatedIndependentRunsAreNotRetriesButExplicitRetryLineageIs() {
        InfraExternalRunLog first = run(
            ExternalRunLogService.ENTRY_INGESTION,
            "task",
            "manual__1",
            "FAILED",
            base,
            base.plusSeconds(10),
            "{\"executionDbId\":11,\"retryCount\":0}"
        );
        InfraExternalRunLog secondManual = run(
            ExternalRunLogService.ENTRY_INGESTION,
            "task",
            "manual__2",
            "SUCCESS",
            base.plusSeconds(60),
            base.plusSeconds(70),
            "{\"executionDbId\":12,\"retryCount\":0}"
        );
        InfraExternalRunLog retry = run(
            ExternalRunLogService.ENTRY_INGESTION,
            "task",
            "manual__3",
            "SUCCESS",
            base.plusSeconds(120),
            base.plusSeconds(130),
            "{\"executionDbId\":13,\"parentExecutionId\":11,\"retryCount\":1}"
        );
        when(runLogs.findForMetrics(any(), any(), any(), any(), any(), any())).thenReturn(List.of(first, secondManual, retry));

        Map<String, Object> summary = (Map<String, Object>) service.devCenterMetrics(7, null, null, null, null, null).get("summary");

        assertThat(summary.get("totalRuns")).isEqualTo(3L);
        assertThat(summary.get("retryRuns")).isEqualTo(1L);
        assertThat(summary.get("retryRate")).isEqualTo(33.3);
    }

    @Test
    void realRunsKeepDagRunsThatBelongToNoIngestionExecution() {
        InfraExternalRunLog standaloneDag = run(
            ExternalRunLogService.ENTRY_AIRFLOW,
            "dag_other",
            DAG_RUN_ID,
            "SUCCESS",
            base,
            base.plusSeconds(5),
            "{\"dagId\":\"dag_other\"}"
        );
        List<InfraExternalRunLog> rows = bugScenarioRows();
        rows.add(standaloneDag);

        assertThat(service.realRuns(rows))
            .extracting(InfraExternalRunLog::getArtifactName)
            .containsExactlyInAnyOrder("项目节点计划导入-1014", "dag_other");
    }

    private InfraExternalRunLog run(
        String entryKey,
        String artifactName,
        String runId,
        String status,
        Instant startedAt,
        Instant finishedAt,
        String metricsJson
    ) {
        InfraExternalRunLog row = new InfraExternalRunLog();
        row.setId(UUID.randomUUID());
        row.setEntryKey(entryKey);
        row.setArtifactName(artifactName);
        row.setArtifactId(ExternalRunLogService.ENTRY_INGESTION.equals(entryKey) ? TASK_ARTIFACT : null);
        row.setExternalRunId(runId);
        row.setStatus(status);
        row.setStartedAt(startedAt);
        row.setFinishedAt(finishedAt);
        row.setMetricsJson(metricsJson);
        return row;
    }
}
