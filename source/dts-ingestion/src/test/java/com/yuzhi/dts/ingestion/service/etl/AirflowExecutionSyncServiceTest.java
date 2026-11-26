package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.lenient;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowService;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(MockitoExtension.class)
class AirflowExecutionSyncServiceTest {
    private final com.yuzhi.dts.ingestion.service.IngestionLineageDeliveryStore lineageDeliveryStore =
        org.mockito.Mockito.mock(com.yuzhi.dts.ingestion.service.IngestionLineageDeliveryStore.class);

    @Mock
    private IngestionExecutionRepository executionRepository;

    @Mock
    private IngestionTaskRepository taskRepository;

    @Mock
    private AirflowClient airflowClient;

    @Mock
    private IngestionSettingsService settingsService;

    @Mock
    private PlatformInfraClient platformInfraClient;

    @Mock
    private IncrementalSyncService incrementalSyncService;

    @Mock
    private AuditService auditService;

    @Mock
    private PostIngestionQualityWorkflowService postIngestionQualityWorkflowService;

    @Mock private AtomicModelRefreshService atomicRefresh;
    private AirflowExecutionSyncService syncService;

    @BeforeEach
    void setUp() {
        var transactionManager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        lenient().when(transactionManager.getTransaction(any()))
            .thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
        AirflowProperties airflowProperties = new AirflowProperties();
        syncService = new AirflowExecutionSyncService(
            executionRepository,
            taskRepository,
            airflowClient,
            airflowProperties,
            settingsService,
            lineageDeliveryStore,
            incrementalSyncService,
            auditService,
            transactionManager
        );
        org.springframework.test.util.ReflectionTestUtils.setField(syncService, "atomicRefresh", atomicRefresh);
        org.springframework.test.util.ReflectionTestUtils.setField(syncService, "controlScheduler",
            mock(org.springframework.scheduling.TaskScheduler.class));
        org.springframework.test.util.ReflectionTestUtils.setField(syncService, "runtimeScheduler",
            mock(org.springframework.scheduling.TaskScheduler.class));
        org.springframework.test.util.ReflectionTestUtils.setField(syncService, "runtimeControl", mock(IngestionRuntimeControl.class));
        org.mockito.Mockito
            .lenient()
            .when(settingsService.getSettings(IngestionSettingsService.SERVICE_AIRFLOW))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of("executionPollEnabled", true, "executionPollBatchSize", 20)));
        lenient().when(executionRepository.save(any(IngestionExecution.class))).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(taskRepository.save(any(IngestionTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void aRejectedModelRefreshNeverCommitsItsAcceptedScratchRows() throws Exception {
        var task = task(50L,"model-refresh","dag-refresh");
        task.setSyncMode("full_refresh");task.setSourceType("csv");
        var config=new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();config.putObject("modelTarget").put("schemaVersion",1);task.setDestinationConfig(config);
        var execution = runningExecution(501L,"manual__refresh",task);
        when(atomicRefresh.observeCommit(task, execution)).thenReturn(new AtomicModelRefreshService.CommitObservation(
            AtomicModelRefreshService.CommitState.NOT_COMMITTED, null));
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-refresh","manual__refresh"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200,Map.of("state","success")));
        when(airflowClient.listTaskInstances("dag-refresh","manual__refresh"))
            .thenReturn(Optional.of(List.of(Map.of("task_id","load","state","success","try_number",1))));
        when(airflowClient.getTaskLog("dag-refresh","manual__refresh","load",1))
            .thenReturn(Optional.of("Number of rec : 10\nFailed record : 1"));
        syncService.syncRunningExecutions();
        assertThat(execution.getStatus()).isEqualTo("failed");
        assertThat(execution.getRowsWritten()).isZero();
        assertThat(execution.getRowsFailed()).isEqualTo(1);
        assertThat(execution.getErrorMessage()).contains("暂存阶段","原数据已保留");
        verify(atomicRefresh,never()).commit(any(),any());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "FILE_TARGET_SOURCE_CONFIRMATION_REQUIRED：目标表已有历史数据，请先确认数据来源。|数据来源|RUNTIME_ERROR",
        "FILE_BATCH_ALREADY_IMPORTED: 本文件已由其他接入任务写入。|数据来源|RUNTIME_ERROR",
        "MODEL_INGESTION_FILE_TARGET_AUTO_ID_REQUIRED：目标表的 id 无法自动生成。|自增|MODEL_TARGET_ERROR"
    })
    void reportsWhyAnAcceptedFileWasNotCommitted(String reason, String expectedAdvice, String expectedCategory) throws Exception {
        var task = task(50L, "model-refresh", "dag-refresh");
        task.setSyncMode("full_refresh");
        task.setSourceType("csv");
        var config = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        config.putObject("modelTarget").put("schemaVersion", 1);
        task.setDestinationConfig(config);
        var execution = runningExecution(501L, "manual__refresh", task);
        when(atomicRefresh.observeCommit(task, execution)).thenReturn(new AtomicModelRefreshService.CommitObservation(
            AtomicModelRefreshService.CommitState.NOT_COMMITTED, null));
        doThrow(new IllegalStateException(reason)).when(atomicRefresh).commit(task, execution);
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-refresh", "manual__refresh"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success")));
        stubAddaxTaskLog("dag-refresh", "manual__refresh", AddaxRunStatisticsTest.CLEAN_RUN_LOG);

        syncService.syncRunningExecutions();

        assertThat(execution.getStatus()).isEqualTo("failed");
        assertThat(execution.getRowsWritten()).isZero();
        assertThat(execution.getErrorMessage()).isEqualTo(reason + " 原表和原数据已保留。");
        assertThat(execution.getFailureCategory()).isEqualTo(expectedCategory);
        assertThat(execution.getFailureAdvice()).contains(expectedAdvice);
        verify(incrementalSyncService, never()).updateCheckpointOnSuccess(any(), any());
    }

    @Test
    void shouldMarkFailureWithDetailedMessageAndAudit() {
        IngestionTask task = task(10L, "task-demo", "dag-demo");
        IngestionExecution execution = runningExecution(101L, "manual__001", task);
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-demo", "manual__001"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200, Map.of("state", "failed")));

        Map<String, Object> taskInstance = new LinkedHashMap<>();
        taskInstance.put("task_id", "addax_ods_demo");
        taskInstance.put("state", "failed");
        taskInstance.put("try_number", 1);
        when(airflowClient.listTaskInstances("dag-demo", "manual__001")).thenReturn(Optional.of(List.of(taskInstance)));
        when(airflowClient.getTaskLog("dag-demo", "manual__001", "addax_ods_demo", 1))
            .thenReturn(Optional.of("java.lang.RuntimeException: permission denied for table ods_demo"));

        syncService.syncRunningExecutions();

        ArgumentCaptor<IngestionExecution> executionCaptor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository).save(executionCaptor.capture());
        IngestionExecution savedExecution = executionCaptor.getValue();
        assertThat(savedExecution.getStatus()).isEqualTo("failed");
        assertThat(savedExecution.getErrorMessage()).contains("permission denied");
        assertThat(savedExecution.getFailureCategory()).isEqualTo(ExecutionFailureClassifier.CATEGORY_PERMISSION);
        assertThat(savedExecution.getFailureAdvice()).isEqualTo(ExecutionFailureClassifier.advice(ExecutionFailureClassifier.CATEGORY_PERMISSION));

        ArgumentCaptor<Map<String, Object>> metaCaptor = ArgumentCaptor.forClass(Map.class);
        verify(auditService).auditAction(
            eq("INGESTION_TASK_EXECUTE"),
            eq(AuditStage.FAIL),
            eq("task-demo"),
            metaCaptor.capture()
        );
        assertThat(metaCaptor.getValue()).containsEntry("failureCategory", ExecutionFailureClassifier.CATEGORY_PERMISSION);
        verify(lineageDeliveryStore, never()).enqueue(any());
        verify(incrementalSyncService, never()).updateCheckpointOnSuccess(any(), any());
    }

    @Test
    void keepsTheFileRowAndColumnInTheFailureSummaryAfterTheExecutorTraceback() {
        IngestionTask task = task(10L, "budget", "dag-budget");
        IngestionExecution execution = runningExecution(101L, "manual__budget", task);
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-budget", "manual__budget"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200, Map.of("state", "failed")));
        when(airflowClient.listTaskInstances("dag-budget", "manual__budget"))
            .thenReturn(Optional.of(List.of(Map.of("task_id", "addax_budget", "state", "failed", "try_number", 1))));
        when(airflowClient.getTaskLog("dag-budget", "manual__budget", "addax_budget", 1)).thenReturn(Optional.of("""
            AddaxException: FILE_TARGET_WRITE_REJECTED：原始记录31无法写入目标（目标列「budget_content」类型 varchar(500)，实际字符数 1000）；本批未提交
            Traceback (most recent call last):
              File "taskinstance.py", line 30, in execute
                result = operator.execute(context)
              File "ingestion_operator.py", line 40, in execute
                return self._run_image()
            DockerContainerFailedException: Docker container failed
            """));

        syncService.syncRunningExecutions();

        assertThat(execution.getStatus()).isEqualTo("failed");
        assertThat(execution.getErrorMessage()).contains("原始记录31", "budget_content", "varchar(500)", "实际字符数 1000")
            .doesNotContain("DockerContainerFailedException");
    }

    @Test
    void shouldUpdateCheckpointWhenDagSucceeded() {
        IngestionTask task = task(20L, "task-success", "dag-success");
        IngestionExecution execution = runningExecution(202L, "manual__002", task);
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-success", "manual__002"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success")));

        syncService.syncRunningExecutions();

        verify(lineageDeliveryStore).enqueue(execution);
        verify(incrementalSyncService).updateCheckpointOnSuccess(any(IngestionTask.class), any(IngestionExecution.class));
        verify(auditService, never()).auditAction(eq("INGESTION_TASK_EXECUTE"), eq(AuditStage.FAIL), any(), any());
    }

    @Test
    void shouldPersistPendingAndDispatchOfficialQualityWorkflowAfterCommit() {
        IngestionTask task = task(21L, "task-quality", "dag-quality");
        task.setQualityPreCheckEnabled(true);
        IngestionExecution execution = runningExecution(203L, "manual__quality", task);
        execution.setQualityPolicyRef("dataset:00000000-0000-0000-0000-000000000021");
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-quality", "manual__quality"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success")));


        TransactionSynchronizationManager.initSynchronization();
        List<TransactionSynchronization> synchronizations;
        try {
            syncService.syncRunningExecutions();
            synchronizations = TransactionSynchronizationManager.getSynchronizations();
            verify(postIngestionQualityWorkflowService, never()).trigger(203L);
            assertThat(execution.getQualityWorkflowStatus()).isEqualTo("PENDING");
            assertThat(execution.getQualityWorkflowNextRetryAt()).isNotNull();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertThat(synchronizations).isEmpty();
        synchronizations.forEach(TransactionSynchronization::afterCommit);
        verify(postIngestionQualityWorkflowService, never()).trigger(203L);
        when(executionRepository.findDueQualityWorkflowRetries(any(), any())).thenReturn(List.of(execution));
        new com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowRetryScheduler(
            executionRepository, postIngestionQualityWorkflowService).retryDueWorkflows();
        verify(postIngestionQualityWorkflowService).trigger(203L);
    }

    @Test
    void shouldNotTreatSourceConnectionAsQualityDataset() {
        IngestionTask task = task(22L, "task-no-policy", "dag-no-policy");
        task.setSourceDataSourceId(java.util.UUID.fromString("00000000-0000-0000-0000-000000000022"));
        IngestionExecution execution = runningExecution(204L, "manual__no_policy", task);
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-no-policy", "manual__no_policy"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success")));

        syncService.syncRunningExecutions();

        verify(platformInfraClient, never()).triggerQualityRun(any(), any());
        verify(postIngestionQualityWorkflowService, never()).trigger(any());
    }

    @Test
    void shouldMarkExecutionFailedWhenDagRunIsMissingBeyondGraceWindow() {
        IngestionTask task = task(30L, "task-missing", "dag-missing");
        IngestionExecution execution = runningExecution(303L, "manual__404", task);
        execution.setStartTime(Instant.now().minusSeconds(10 * 60));

        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-missing", "manual__404"))
            .thenReturn(AirflowClient.DagRunLookupResult.notFound(404, "DAGRun not found"));

        syncService.syncRunningExecutions();

        ArgumentCaptor<IngestionExecution> executionCaptor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository).save(executionCaptor.capture());
        IngestionExecution savedExecution = executionCaptor.getValue();
        assertThat(savedExecution.getStatus()).isEqualTo("failed");
        assertThat(savedExecution.getErrorMessage()).contains("DAGRun not found");
        assertThat(savedExecution.getErrorMessage()).contains("dag-missing");
        assertThat(savedExecution.getErrorMessage()).contains("manual__404");
        verify(incrementalSyncService, never()).updateCheckpointOnSuccess(any(), any());
    }

    @Test
    void recoverStaleExecutions_shouldFailStaleInternalApiExecutionWithoutAirflowLookup() {
        IngestionTask task = task(40L, "api-task", null);
        task.setAirflowEnabled(false);
        IngestionExecution execution = runningExecution(404L, "api-batch-1", task);
        execution.setStartTime(Instant.now().minusSeconds(2 * 60 * 60));

        syncService.recoverStaleExecutions();

        // Restart schedules the owner reconciliation; it cannot infer API failure from missing Airflow.
        assertThat(execution.getStatus()).isEqualTo("running");
        verify(executionRepository, never()).save(any());
        verify(airflowClient, never()).getDagRunLookup(any(), any());
    }

    @Test
    void s10dc168_shouldNotReportSuccessWhenAddaxRejectedDirtyRecords() {
        IngestionTask task = task(30L, "node-plan-import", "dag-dirty");
        IngestionExecution execution = runningExecution(303L, "manual__dirty", task);
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-dirty", "manual__dirty"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success")));
        stubAddaxTaskLog("dag-dirty", "manual__dirty", AddaxRunStatisticsTest.DIRTY_RUN_LOG);

        syncService.syncRunningExecutions();

        ArgumentCaptor<IngestionExecution> executionCaptor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository).save(executionCaptor.capture());
        IngestionExecution saved = executionCaptor.getValue();
        assertThat(saved.getStatus()).isEqualTo("failed");
        assertThat(saved.getRowsRead()).isEqualTo(14L);
        assertThat(saved.getRowsWritten()).isEqualTo(6L);
        assertThat(saved.getRowsFailed()).isEqualTo(8L);
        assertThat(saved.getFailureCategory()).isEqualTo(ExecutionFailureClassifier.CATEGORY_DATA_QUALITY);
        assertThat(saved.getFailureAdvice()).isEqualTo(ExecutionFailureClassifier.advice(ExecutionFailureClassifier.CATEGORY_DATA_QUALITY));
        assertThat(saved.getErrorMessage())
            .contains("脏数据", "读取 14 行", "写入 6 行", "拒绝 8 行")
            .contains("Failed to convert the column {\"byteSize\":0,\"rawData\":\"\",\"type\":\"STRING\"}to Date type.");
        assertThat(task.getLastExecutionStatus()).isEqualTo("failed");
        verify(incrementalSyncService, never()).updateCheckpointOnSuccess(any(), any());
        verify(auditService).auditAction(eq("INGESTION_TASK_EXECUTE"), eq(AuditStage.FAIL), eq("node-plan-import"), any());
    }

    @Test
    void s10dc168_shouldRecordExecutorCountsForCleanSuccess() {
        IngestionTask task = task(31L, "node-plan-import", "dag-clean");
        IngestionExecution execution = runningExecution(304L, "manual__clean", task);
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-clean", "manual__clean"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success")));
        stubAddaxTaskLog("dag-clean", "manual__clean", AddaxRunStatisticsTest.CLEAN_RUN_LOG);

        syncService.syncRunningExecutions();

        assertThat(execution.getStatus()).isEqualTo("success");
        assertThat(execution.getRowsRead()).isEqualTo(14L);
        assertThat(execution.getRowsWritten()).isEqualTo(14L);
        assertThat(execution.getRowsFailed()).isZero();
        assertThat(execution.getErrorMessage()).isNull();
        verify(incrementalSyncService).updateCheckpointOnSuccess(any(IngestionTask.class), any(IngestionExecution.class));
    }

    @Test
    void s10dc168_shouldKeepCountsUnknownWhenExecutorPrintedNoStatistics() {
        IngestionTask task = task(32L, "api-task", "dag-api");
        IngestionExecution execution = runningExecution(305L, "manual__api", task);
        pollBatch(execution);
        when(airflowClient.getDagRunLookup("dag-api", "manual__api"))
            .thenReturn(AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success")));
        stubAddaxTaskLog("dag-api", "manual__api", "INFO - API landing finished");

        syncService.syncRunningExecutions();

        assertThat(execution.getStatus()).isEqualTo("success");
        assertThat(execution.getRowsRead()).isNull();
        assertThat(execution.getRowsWritten()).isNull();
        assertThat(execution.getRowsFailed()).isNull();
    }

    private void pollBatch(IngestionExecution execution) {
        when(executionRepository.findMaxRunningExecutionId()).thenReturn(execution.getId());
        when(executionRepository.findRunningPollBatch(eq(0L), eq(execution.getId()), any()))
            .thenReturn(List.of(execution));
        when(executionRepository.findByIdForUpdate(execution.getId())).thenReturn(Optional.of(execution));
    }

    private void stubAddaxTaskLog(String dagId, String runId, String log) {
        Map<String, Object> taskInstance = new LinkedHashMap<>();
        taskInstance.put("task_id", "addax_ods_pjm_node_plan_import");
        taskInstance.put("state", "success");
        taskInstance.put("try_number", 1);
        when(airflowClient.listTaskInstances(dagId, runId)).thenReturn(Optional.of(List.of(taskInstance)));
        when(airflowClient.getTaskLog(dagId, runId, "addax_ods_pjm_node_plan_import", 1)).thenReturn(Optional.of(log));
    }

    @Test
    void shouldExpireOrphanPreparingExecutionsPastStaleThreshold() {
        IngestionTask task = task(30L, "task-orphan", "dag-orphan");
        task.setLastExecutionStatus("preparing");
        IngestionExecution orphan = runningExecution(301L, "preparing-722734ca", task);
        orphan.setStatus("preparing");
        orphan.setCreatedAt(Instant.now().minus(java.time.Duration.ofHours(2)));
        IngestionExecution fresh = runningExecution(302L, "preparing-fresh001", task);
        fresh.setStatus("preparing");
        fresh.setCreatedAt(Instant.now().minus(java.time.Duration.ofMinutes(2)));
        orphan.setPreparationClaimRequired(true);
        orphan.setStartTime(null);
        when(executionRepository.findMaxPreparingExecutionId()).thenReturn(302L);
        when(executionRepository.findStalePreparing(any(), eq(0L), eq(302L), any())).thenReturn(List.of(orphan));
        when(executionRepository.findByIdForUpdate(301L)).thenReturn(Optional.of(orphan));

        int expired = syncService.expireStalePreparingExecutions();

        assertThat(expired).isEqualTo(1);
        assertThat(orphan.getStatus()).isEqualTo("failed");
        assertThat(orphan.getEndTime()).isNotNull();
        assertThat(orphan.getStartTime()).isNull();
        assertThat(orphan.getErrorMessage()).contains("执行准备等待");
        assertThat(orphan.getFailureCategory()).isEqualTo(ExecutionFailureClassifier.CATEGORY_RUNTIME);
        assertThat(task.getLastExecutionStatus()).isEqualTo("failed");
        assertThat(fresh.getStatus()).isEqualTo("preparing");
        verify(executionRepository).save(orphan);
        verify(executionRepository, never()).save(fresh);
        verify(airflowClient, never()).getDagRunLookup(any(), any());
    }

    private IngestionTask task(Long id, String name, String dagId) {
        IngestionTask task = new IngestionTask();
        task.setId(id);
        task.setName(name);
        task.setAirflowEnabled(true);
        task.setAirflowDagId(dagId);
        return task;
    }

    private IngestionExecution runningExecution(Long id, String runId, IngestionTask task) {
        IngestionExecution execution = new IngestionExecution();
        execution.setId(id);
        execution.setTask(task);
        execution.setExecutionId(runId);
        execution.setStatus("running");
        return execution;
    }
}
