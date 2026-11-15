package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.IngestionAccessContractService;
import com.yuzhi.dts.ingestion.service.IngestionTaskService;
import com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowService;
import com.yuzhi.dts.ingestion.service.etl.rollback.RollbackRecoveryService;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import jakarta.persistence.OptimisticLockException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.data.domain.PageRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

@Component
public class AirflowExecutionSyncService {

    private static final Logger LOG = LoggerFactory.getLogger(AirflowExecutionSyncService.class);
    private static final int MAX_FAILURE_MSG_LEN = 4000;

    private final IngestionExecutionRepository executionRepository;
    private final IngestionTaskRepository taskRepository;
    private final AirflowClient airflowClient;
    private final AirflowProperties properties;
    private final IngestionSettingsService settingsService;
    private final PlatformInfraClient platformInfraClient;
    private final IncrementalSyncService incrementalSyncService;
    private final AuditService auditService;
    private final TransactionTemplate executionTransactions;
    private long pollAfterId;
    private long pollThroughId;
    private IngestionAccessContractService accessContractService;
    private IngestionTaskService ingestionTaskService;
    private RollbackRecoveryService rollbackRecoveryService;

    @Autowired
    private AtomicModelRefreshService atomicRefresh;
    private PostIngestionQualityWorkflowService postIngestionQualityWorkflowService;

    public AirflowExecutionSyncService(
        IngestionExecutionRepository executionRepository,
        IngestionTaskRepository taskRepository,
        AirflowClient airflowClient,
        AirflowProperties properties,
        IngestionSettingsService settingsService,
        PlatformInfraClient platformInfraClient,
        IncrementalSyncService incrementalSyncService,
        AuditService auditService,
        PlatformTransactionManager transactionManager
    ) {
        this.executionRepository = executionRepository;
        this.taskRepository = taskRepository;
        this.airflowClient = airflowClient;
        this.properties = properties;
        this.settingsService = settingsService;
        this.platformInfraClient = platformInfraClient;
        this.incrementalSyncService = incrementalSyncService;
        this.auditService = auditService;
        this.executionTransactions = new TransactionTemplate(transactionManager);
        this.executionTransactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Autowired
    void setAccessContractService(IngestionAccessContractService accessContractService) {
        this.accessContractService = accessContractService;
    }

    @Autowired
    void setIngestionTaskService(@Lazy IngestionTaskService ingestionTaskService) {
        this.ingestionTaskService = ingestionTaskService;
    }

    @Autowired
    void setRollbackRecoveryService(@Lazy RollbackRecoveryService rollbackRecoveryService) {
        this.rollbackRecoveryService = rollbackRecoveryService;
    }

    @Autowired
    void setPostIngestionQualityWorkflowService(
        PostIngestionQualityWorkflowService postIngestionQualityWorkflowService
    ) {
        this.postIngestionQualityWorkflowService = postIngestionQualityWorkflowService;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void recoverStaleExecutions() {
        reconcileAdmissionDags();
        long thresholdMinutes = properties.getStaleExecutionThresholdMinutes() != null
            ? properties.getStaleExecutionThresholdMinutes() : 60L;
        Instant cutoff = Instant.now().minus(Duration.ofMinutes(thresholdMinutes));

        List<IngestionExecution> staleExecutions = executionRepository.findByStatusesIgnoreCase(
            List.of("running", "preparing")
        );

        int recovered = 0;
        for (IngestionExecution execution : staleExecutions) {
            try {
                Instant referenceTime = execution.getStartTime() != null
                    ? execution.getStartTime() : execution.getCreatedAt();
                if (referenceTime != null && referenceTime.isAfter(cutoff)) {
                    continue; // not stale yet
                }

                IngestionTask canonicalTask = execution.getTask();
                IngestionTask task = materializeExecutionTask(execution, canonicalTask);
                boolean resolvedFromAirflow = false;

                if (task != null && Boolean.TRUE.equals(task.getAirflowEnabled())) {
                    String dagId = StringUtils.hasText(execution.getAirflowDagId())
                        ? execution.getAirflowDagId()
                        : task.getAirflowDagId();
                    String dagRunId = execution.getExecutionId();
                    if (StringUtils.hasText(dagId) && StringUtils.hasText(dagRunId)) {
                        try {
                            AirflowClient.DagRunLookupResult dagRunLookup = airflowClient.getDagRunLookup(dagId, dagRunId);
                            Map<String, Object> dagRun = dagRunLookup.dagRun();
                            if (dagRunLookup.found()) {
                                String state = toText(dagRun.get("state"));
                                if (StringUtils.hasText(state)) {
                                    String normalized = state.trim().toLowerCase(Locale.ROOT);
                                    if ("success".equals(normalized)) {
                                        markExecution(execution, task, "success", null, dagId, dagRunId);
                                        LOG.warn("[recovery] execution {} recovered from Airflow as success", execution.getId());
                                        resolvedFromAirflow = true;
                                    } else if ("failed".equals(normalized) || "error".equals(normalized)) {
                                        String failureMessage = resolveAirflowFailureMessage(dagId, dagRunId, state);
                                        markExecution(execution, task, "failed", failureMessage, dagId, dagRunId);
                                        LOG.warn("[recovery] execution {} recovered from Airflow as failed", execution.getId());
                                        resolvedFromAirflow = true;
                                    }
                                }
                            } else if (dagRunLookup.notFound()) {
                                String failureMessage = resolveMissingDagRunMessage(dagId, dagRunId, dagRunLookup.message());
                                markExecution(execution, task, "failed", failureMessage, dagId, dagRunId);
                                LOG.warn("[recovery] execution {} recovered from Airflow as missing dag run", execution.getId());
                                resolvedFromAirflow = true;
                            }
                        } catch (Exception airflowEx) {
                            LOG.warn("[recovery] execution {} failed to query Airflow: {}", execution.getId(), airflowEx.getMessage());
                        }
                    }
                }

                if (!resolvedFromAirflow) {
                    execution.setStatus("failed");
                    execution.setEndTime(Instant.now());
                    execution.setErrorMessage("执行状态在服务重启后无法恢复，已标记为失败");
                    execution.setFailureCategory("RUNTIME");
                    execution.setFailureAdvice(ExecutionFailureClassifier.advice("RUNTIME"));
                    try {
                        executionRepository.save(execution);
                    } catch (OptimisticLockException ole) {
                        LOG.warn("[recovery] optimistic lock conflict on execution {} — skipping", execution.getId());
                        continue;
                    }

                    if (canonicalTask != null) {
                        canonicalTask.setLastExecutionStatus("failed");
                        taskRepository.save(canonicalTask);
                    }
                    LOG.warn("[recovery] execution {} marked as failed (zombie recovery)", execution.getId());
                }
                recovered++;
            } catch (Exception ex) {
                LOG.warn("[recovery] failed to recover execution {}: {}", execution.getId(), ex.getMessage(), ex);
            }
        }
        if (recovered > 0) {
            LOG.warn("[recovery] recovered {} stale execution(s) on startup", recovered);
        } else if (!staleExecutions.isEmpty()) {
            LOG.info("[recovery] found {} in-progress execution(s) but none exceeded stale threshold of {} minutes",
                staleExecutions.size(), thresholdMinutes);
        }
    }

    @Scheduled(fixedDelayString = "${dts.airflow.execution-poll-interval-ms:15000}")
    public void syncRunningExecutions() {
        reconcileAdmissionDags();
        IngestionSettingsService.SettingsSnapshot settings = settingsService.getSettings(IngestionSettingsService.SERVICE_AIRFLOW);
        if (!settings.getBoolean("executionPollEnabled", properties.isExecutionPollEnabled())) {
            return;
        }
        int batchSize = settings.getInteger("executionPollBatchSize", properties.getExecutionPollBatchSize());
        if (batchSize <= 0) {
            return;
        }
        if (pollAfterId >= pollThroughId) {
            pollAfterId = 0;
            pollThroughId = executionRepository.findMaxRunningExecutionId();
        }
        List<IngestionExecution> batch = executionRepository.findRunningPollBatch(
            pollAfterId, pollThroughId, PageRequest.of(0, batchSize)
        );
        if (batch.isEmpty()) {
            pollAfterId = pollThroughId;
            return;
        }
        int connectivityErrors = 0;
        for (IngestionExecution candidate : batch) {
            if (connectivityErrors >= 3) {
                LOG.warn("[airflow-sync] stopping poll after {} consecutive connectivity errors", connectivityErrors);
                break;
            }
            // Advance only over visited records. New arrivals wait for the next bounded sweep.
            pollAfterId = candidate.getId();
            try {
                IngestionTask task = materializeExecutionTask(candidate, candidate.getTask());
                if (task == null || !Boolean.TRUE.equals(task.getAirflowEnabled())) {
                    continue;
                }
                String dagId = StringUtils.hasText(candidate.getAirflowDagId())
                    ? candidate.getAirflowDagId() : task.getAirflowDagId();
                String runId = candidate.getExecutionId();
                if (!StringUtils.hasText(dagId) || !StringUtils.hasText(runId) || runId.startsWith("preparing-")) {
                    continue;
                }
                AirflowClient.DagRunLookupResult lookup = airflowClient.getDagRunLookup(dagId, runId);
                if (lookup.statusCode() < 0 || lookup.statusCode() >= 500) {
                    connectivityErrors++;
                    continue;
                }
                connectivityErrors = 0;
                TerminalObservation observation = observeTerminalState(candidate, dagId, runId, lookup);
                if (observation == null) {
                    continue;
                }
                executionTransactions.executeWithoutResult(transaction -> {
                    IngestionExecution current = executionRepository.findByIdForUpdate(candidate.getId()).orElse(null);
                    if (current == null || !"running".equalsIgnoreCase(current.getStatus())) {
                        return;
                    }
                    IngestionTask currentTask = materializeExecutionTask(current, current.getTask());
                    String currentDag = StringUtils.hasText(current.getAirflowDagId())
                        ? current.getAirflowDagId() : currentTask.getAirflowDagId();
                    if (!Boolean.TRUE.equals(currentTask.getAirflowEnabled())
                        || !Objects.equals(runId, current.getExecutionId()) || !Objects.equals(dagId, currentDag)) {
                        return;
                    }
                    applyObservedExecution(current, currentTask, observation.status(), observation.message(),
                        dagId, runId, observation.statistics());
                });
            } catch (RuntimeException failure) {
                // The transaction has ended here, including commit-time JPA failures. Other records can still converge.
                LOG.warn("event=execution_sync_failed execution={} cause={}", candidate.getId(),
                    failure.getClass().getSimpleName(), failure);
            }
        }
    }

    private record TerminalObservation(String status, String message, AddaxRunStatistics statistics) {}

    private TerminalObservation observeTerminalState(
        IngestionExecution execution, String dagId, String runId, AirflowClient.DagRunLookupResult lookup
    ) {
        if (!lookup.found()) {
            return lookup.notFound() && shouldFailMissingDagRun(execution)
                ? new TerminalObservation("failed", resolveMissingDagRunMessage(dagId, runId, lookup.message()), null)
                : null;
        }
        String state = normalize(toText(lookup.dagRun().get("state")));
        if ("success".equals(state)) {
            return new TerminalObservation("success", null, resolveAddaxStatistics(dagId, runId));
        }
        if ("failed".equals(state) || "error".equals(state)) {
            return new TerminalObservation("failed", resolveAirflowFailureMessage(dagId, runId, state),
                resolveAddaxStatistics(dagId, runId));
        }
        return null;
    }

    /**
     * The preparing phase runs in an in-memory background thread. If that thread dies (service
     * restart, executor rejection, a rolled-back transaction) the execution would stay "preparing"
     * forever, because startup recovery only sees executions already past the threshold at boot.
     * Converge such orphans to failed once they exceed the stale threshold (S10DC-175).
     */
    @Scheduled(fixedDelayString = "${dts.ingestion.preparing-timeout-sweep-interval-ms:60000}")
    @Transactional
    public void sweepStalePreparingExecutions() {
        expireStalePreparingExecutions();
    }

    int expireStalePreparingExecutions() {
        long thresholdMinutes = properties.getStaleExecutionThresholdMinutes() != null
            ? properties.getStaleExecutionThresholdMinutes() : 60L;
        Instant now = Instant.now();
        Instant cutoff = now.minus(Duration.ofMinutes(Math.max(1L, thresholdMinutes)));
        List<IngestionExecution> preparing = executionRepository.findByStatusWithTask("preparing");
        int expired = 0;
        for (IngestionExecution execution : preparing) {
            Instant createdAt = execution.getCreatedAt() != null ? execution.getCreatedAt() : execution.getStartTime();
            if (createdAt == null || createdAt.isAfter(cutoff)) {
                continue;
            }
            String message = "执行准备阶段超过 " + thresholdMinutes + " 分钟未进入运行（后台准备线程已中断），已自动标记为失败";
            if (execution.getStartTime() == null) {
                execution.setStartTime(createdAt);
            }
            execution.setStatus("failed");
            execution.setEndTime(now);
            execution.setErrorMessage(message);
            execution.setFailureCategory(ExecutionFailureClassifier.CATEGORY_RUNTIME);
            execution.setFailureAdvice(ExecutionFailureClassifier.advice(ExecutionFailureClassifier.CATEGORY_RUNTIME));
            try {
                executionRepository.save(execution);
            } catch (OptimisticLockException ole) {
                LOG.warn("[preparing-timeout] optimistic lock conflict on execution {} — skipping", execution.getId());
                continue;
            }
            IngestionTask canonicalTask = execution.getTask();
            if (canonicalTask != null) {
                if ("preparing".equalsIgnoreCase(canonicalTask.getLastExecutionStatus())) {
                    canonicalTask.setLastExecutionStatus("failed");
                    taskRepository.save(canonicalTask);
                }
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("taskId", canonicalTask.getId());
                meta.put("executionId", execution.getId());
                meta.put("failureCategory", ExecutionFailureClassifier.CATEGORY_RUNTIME);
                meta.put("error", message);
                auditService.auditAction("INGESTION_TASK_EXECUTE", AuditStage.FAIL, canonicalTask.getName(), meta);
            }
            expired++;
            LOG.warn("[preparing-timeout] execution {} stuck in preparing since {}, marked failed", execution.getId(), createdAt);
        }
        return expired;
    }

    private void reconcileAdmissionDags() {
        if (ingestionTaskService != null) {
            ingestionTaskService.reconcileAdmissionDagDeployments();
        }
    }

    private void markExecution(
        IngestionExecution execution,
        IngestionTask task,
        String status,
        String errorMessage,
        String dagId,
        String dagRunId
    ) {
        applyObservedExecution(execution, task, status, errorMessage, dagId, dagRunId,
            ("success".equalsIgnoreCase(status) || "failed".equalsIgnoreCase(status))
                ? resolveAddaxStatistics(dagId, dagRunId) : null);
    }

    private void applyObservedExecution(
        IngestionExecution execution, IngestionTask task, String status, String errorMessage,
        String dagId, String dagRunId, AddaxRunStatistics statistics
    ) {
        if ("cancelled".equalsIgnoreCase(execution.getStatus()) || "cancel_requested".equalsIgnoreCase(execution.getStatus())) {
            // Only the cancellation observer can confirm container exit and target commit facts.
            return;
        }
        // Read latest-attempt ownership before dirtying the entity: this query must not force an early flush.
        boolean hasNewerExecution = executionRepository.existsByTaskIdAndIdGreaterThan(execution.getTask().getId(), execution.getId());
        boolean targetAlreadyCommitted = false;
        if (AtomicModelRefreshPlan.required(task)) {
            try {
                var target = atomicRefresh.observeCommit(task, execution);
                if (target.state() == AtomicModelRefreshService.CommitState.UNKNOWN) {
                    retainUnconfirmedRefresh(execution);
                    return;
                }
                if (target.state() == AtomicModelRefreshService.CommitState.COMMITTED) {
                    targetAlreadyCommitted = true;
                    LOG.info("event=model_refresh_commit_recovered execution={} rows={} source=target_marker",
                        execution.getId(), target.rowsWritten());
                    status = "success";
                    errorMessage = null;
                    execution.setRowsRead(target.rowsWritten());
                    execution.setRowsWritten(target.rowsWritten());
                    execution.setRowsFailed(0L);
                }
            } catch (Exception failure) {
                LOG.warn("event=model_refresh_observation_failed execution={} cause={}",
                    execution.getId(), failure.getClass().getSimpleName());
                retainUnconfirmedRefresh(execution);
                return;
            }
        }
        if (status.equalsIgnoreCase(execution.getStatus())) {
            return;
        }
        if (!targetAlreadyCommitted && ("success".equalsIgnoreCase(status) || "failed".equalsIgnoreCase(status))) {
            if (statistics != null) {
                execution.setRowsRead(statistics.totalRecords());
                execution.setRowsWritten(statistics.writtenRecords());
                execution.setRowsFailed(statistics.errorRecords());
                // S10DC-168: Addax exits 0 even when rows were rejected as dirty data; never report that as success.
                if ("success".equalsIgnoreCase(status) && statistics.hasRejectedRecords()) {
                    status = "failed";
                    errorMessage = statistics.rejectedRecordsMessage();
                    LOG.warn(
                        "[airflow] execution {} rejected {} of {} record(s); marking failed",
                        execution.getId(),
                        statistics.errorRecords(),
                        statistics.totalRecords()
                    );
                }
            }
        }
        if (!"success".equalsIgnoreCase(status) && AtomicModelRefreshPlan.required(task)) {
            execution.setRowsWritten(0L); // Accepted scratch rows were never committed to the model table.
            if ("failed".equalsIgnoreCase(status))
                errorMessage = "暂存阶段：" + (StringUtils.hasText(errorMessage) ? errorMessage : "接入未完成")
                    + " 本批次未提交到模型表，原数据已保留。";
        }
        if ("success".equalsIgnoreCase(status) && AtomicModelRefreshPlan.required(task) && !targetAlreadyCommitted) {
            try {
                atomicRefresh.commit(task, execution);
            } catch (Exception failure) {
                LOG.warn("event=model_refresh_commit_failed execution={} cause={}", execution.getId(), failure.getClass().getSimpleName());
                // A lost target COMMIT response is not evidence of rollback.
                final AtomicModelRefreshService.CommitObservation target;
                try {
                    target = atomicRefresh.observeCommit(task, execution);
                } catch (Exception observationFailure) {
                    LOG.warn("event=model_refresh_recovery_observation_failed execution={} cause={}",
                        execution.getId(), observationFailure.getClass().getSimpleName());
                    retainUnconfirmedRefresh(execution);
                    return;
                }
                if (target.state() == AtomicModelRefreshService.CommitState.UNKNOWN) {
                    retainUnconfirmedRefresh(execution);
                    return;
                }
                if (target.state() == AtomicModelRefreshService.CommitState.COMMITTED) {
                    LOG.info("event=model_refresh_commit_recovered execution={} rows={} source=lost_commit_response",
                        execution.getId(), target.rowsWritten());
                    execution.setRowsRead(target.rowsWritten());
                    execution.setRowsWritten(target.rowsWritten());
                    execution.setRowsFailed(0L);
                    errorMessage = null;
                } else {
                    status = "failed";
                    execution.setRowsWritten(0L);
                    errorMessage = "MODEL_REFRESH_NOT_COMMITTED：本批次未提交到模型表，原数据已保留，请查看执行日志。";
                }
            }
        }
        execution.setStatus(status);
        execution.setEndTime(Instant.now());
        IngestionExecutionLineageSnapshot.applyIfMissing(execution, task);
        if (StringUtils.hasText(errorMessage)) {
            String normalizedMessage = truncate(errorMessage, MAX_FAILURE_MSG_LEN);
            execution.setErrorMessage(normalizedMessage);
            String category = ExecutionFailureClassifier.classify(normalizedMessage);
            execution.setFailureCategory(category);
            execution.setFailureAdvice(ExecutionFailureClassifier.advice(category));
        } else {
            execution.setErrorMessage(null);
            execution.setFailureCategory(null);
            execution.setFailureAdvice(null);
        }
        if (
            "success".equalsIgnoreCase(status) &&
            StringUtils.hasText(execution.getQualityPolicyRef()) &&
            !StringUtils.hasText(execution.getQualityWorkflowId()) &&
            !StringUtils.hasText(execution.getQualityWorkflowStatus())
        ) {
            execution.setQualityWorkflowStatus("PENDING");
            execution.setQualityWorkflowNextRetryAt(Instant.now());
        }
        try {
            executionRepository.save(execution);
        } catch (OptimisticLockException ole) {
            LOG.warn("[airflow] optimistic lock conflict on execution {} — skipping (concurrent update)", execution.getId());
            return;
        }

        IngestionTask canonicalTask = execution.getTask() != null ? execution.getTask() : task;
        if (!hasNewerExecution) {
            canonicalTask.setLastExecutionStatus(status);
            if ("success".equalsIgnoreCase(status)) canonicalTask.setLastExecutedAt(execution.getEndTime());
            taskRepository.save(canonicalTask);
        }
        cleanModelRefreshStageAfterCommit(task, execution);
        LOG.info("[airflow] synced execution {} status={}", execution.getId(), status);
        try {
            boolean lineageSynced = platformInfraClient.syncIngestionExecutionLineage(task, execution);
            if (!lineageSynced) {
                auditService.auditAction(
                    "INGESTION_LINEAGE_SYNC",
                    AuditStage.FAIL,
                    task.getName(),
                    lineageFailureMeta(task, execution, "platform-sync-returned-false")
                );
            }
        } catch (Exception ex) {
            LOG.warn("[airflow] failed to sync execution lineage task={} execution={}: {}", task.getId(), execution.getId(), ex.getMessage());
            auditService.auditAction(
                "INGESTION_LINEAGE_SYNC",
                AuditStage.FAIL,
                task.getName(),
                lineageFailureMeta(task, execution, ex.getMessage())
            );
        }
        if ("success".equalsIgnoreCase(status)) {
            incrementalSyncService.updateCheckpointOnSuccess(task, execution);
            if (rollbackRecoveryService != null) {
                rollbackRecoveryService.recordSuccessfulRevalidation(task, execution);
            }
            triggerPostIngestionQualityCheck(task, execution);
            return;
        }

        // 补齐失败审计（启动阶段成功后，最终失败需要单独审计记录）
        if ("failed".equalsIgnoreCase(status)) {
            String message = toText(execution.getErrorMessage());
            String category = ExecutionFailureClassifier.classify(message);
            String advice = ExecutionFailureClassifier.advice(category);
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("taskId", task.getId());
            meta.put("executionId", execution.getId());
            meta.put("dagId", dagId);
            meta.put("dagRunId", dagRunId);
            meta.put("failureCategory", category);
            meta.put("failureAdvice", advice);
            if (StringUtils.hasText(message)) {
                meta.put("error", message);
            }
            auditService.auditAction("INGESTION_TASK_EXECUTE", AuditStage.FAIL, task.getName(), meta);
        }
    }

    private void retainUnconfirmedRefresh(IngestionExecution execution) {
        execution.setEndTime(null);
        execution.setErrorMessage("MODEL_REFRESH_COMMIT_UNCONFIRMED：本批次是否已生效尚未确认，系统将继续核查；请检查原目标与暂存记录。");
        execution.setFailureCategory("COMMIT_UNCONFIRMED");
        execution.setFailureAdvice("核对原执行的目标提交标记，确认前不要清理暂存记录或重新替换目标数据。");
        executionRepository.save(execution);
    }

    private void cleanModelRefreshStageAfterCommit(IngestionTask task, IngestionExecution execution) {
        if (!AtomicModelRefreshPlan.required(task)) return;
        Runnable cleanup = () -> {
            try {
                atomicRefresh.cleanup(task, execution.getId());
            } catch (Exception failure) {
                LOG.warn("event=model_refresh_stage_cleanup_failed execution={} cause={}",
                    execution.getId(), failure.getClass().getSimpleName());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { cleanup.run(); }
            });
        } else {
            cleanup.run();
        }
    }

    private IngestionTask materializeExecutionTask(IngestionExecution execution, IngestionTask canonicalTask) {
        if (canonicalTask == null || accessContractService == null) {
            return canonicalTask;
        }
        return accessContractService.materializeExecutionTask(canonicalTask, execution.getTaskRevisionId());
    }

    private Map<String, Object> lineageFailureMeta(IngestionTask task, IngestionExecution execution, String reason) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("taskId", task != null ? task.getId() : null);
        meta.put("taskName", task != null ? task.getName() : null);
        meta.put("executionId", execution != null ? execution.getId() : null);
        meta.put("batchId", execution != null ? execution.getBatchId() : null);
        meta.put("status", execution != null ? execution.getStatus() : null);
        if (StringUtils.hasText(reason)) meta.put("reason", reason);
        return meta;
    }

    private String resolveAirflowFailureMessage(String dagId, String dagRunId, String dagState) {
        String state = StringUtils.hasText(dagState) ? dagState.trim() : "failed";
        List<Map<String, Object>> instances = airflowClient.listTaskInstances(dagId, dagRunId).orElse(List.of());
        if (instances.isEmpty()) {
            return "Airflow state: " + state;
        }

        List<Map<String, Object>> failed = new ArrayList<>();
        for (Map<String, Object> instance : instances) {
            String taskState = normalize(toText(instance.get("state")));
            if ("failed".equals(taskState) || "error".equals(taskState) || "upstream_failed".equals(taskState)) {
                failed.add(instance);
            }
        }
        List<Map<String, Object>> candidates = failed.isEmpty() ? instances : failed;
        List<String> details = new ArrayList<>();
        int maxTasks = Math.min(3, candidates.size());
        for (int i = 0; i < maxTasks; i++) {
            Map<String, Object> instance = candidates.get(i);
            String taskId = toText(firstNonNull(instance.get("task_id"), instance.get("taskId")));
            if (!StringUtils.hasText(taskId)) {
                continue;
            }
            String taskState = toText(instance.get("state"));
            Integer hintTry = resolveTryNumber(instance);
            String excerpt = null;
            for (Integer candidateTry : resolveTryCandidates(hintTry)) {
                String logText = airflowClient.getTaskLog(dagId, dagRunId, taskId, candidateTry).orElse(null);
                excerpt = extractFailureExcerpt(logText);
                if (StringUtils.hasText(excerpt)) {
                    break;
                }
            }
            if (StringUtils.hasText(excerpt)) {
                details.add("task=" + taskId + " state=" + taskState + " msg=" + excerpt);
            } else {
                details.add("task=" + taskId + " state=" + taskState);
            }
        }
        if (details.isEmpty()) {
            return "Airflow state: " + state;
        }
        return truncate("Airflow state: " + state + "; " + String.join(" | ", details), MAX_FAILURE_MSG_LEN);
    }

    /**
     * Reads record statistics from the Addax task logs of a finished DAG run. Returns null when the
     * run printed no Addax statistics (non-Addax DAGs, missing logs) so callers keep prior values.
     */
    private AddaxRunStatistics resolveAddaxStatistics(String dagId, String dagRunId) {
        if (!StringUtils.hasText(dagId) || !StringUtils.hasText(dagRunId)) {
            return null;
        }
        try {
            List<Map<String, Object>> instances = airflowClient.listTaskInstances(dagId, dagRunId).orElse(List.of());
            List<AddaxRunStatistics> parsed = new ArrayList<>();
            for (Map<String, Object> instance : instances) {
                if (instance == null) {
                    continue;
                }
                String taskId = toText(firstNonNull(instance.get("task_id"), instance.get("taskId")));
                if (!StringUtils.hasText(taskId)) {
                    continue;
                }
                for (Integer candidateTry : resolveTryCandidates(resolveTryNumber(instance))) {
                    String logText = airflowClient.getTaskLog(dagId, dagRunId, taskId, candidateTry).orElse(null);
                    var statistics = AddaxRunStatistics.parse(logText);
                    if (statistics.isPresent()) {
                        parsed.add(statistics.get());
                        break;
                    }
                    if (StringUtils.hasText(logText)) {
                        break;
                    }
                }
            }
            return AddaxRunStatistics.combine(parsed).orElse(null);
        } catch (RuntimeException ex) {
            LOG.warn("[airflow] failed to read Addax statistics dag={} run={}: {}", dagId, dagRunId, ex.getMessage());
            return null;
        }
    }

    private boolean shouldFailMissingDagRun(IngestionExecution execution) {
        long graceSeconds = properties.getDagNotFoundRetryWaitSeconds() == null
            ? 120L
            : Math.max(30L, properties.getDagNotFoundRetryWaitSeconds().longValue());
        Instant referenceTime = execution.getStartTime() != null ? execution.getStartTime() : execution.getCreatedAt();
        if (referenceTime == null) {
            return true;
        }
        return referenceTime.isBefore(Instant.now().minusSeconds(graceSeconds));
    }

    private String resolveMissingDagRunMessage(String dagId, String dagRunId, String detail) {
        StringBuilder message = new StringBuilder("Airflow DAGRun not found: dag=");
        message.append(dagId).append(", run=").append(dagRunId);
        String normalizedDetail = normalizeDetail(detail);
        if (StringUtils.hasText(normalizedDetail)) {
            message.append("; detail=").append(normalizedDetail);
        }
        return truncate(message.toString(), MAX_FAILURE_MSG_LEN);
    }

    private List<Integer> resolveTryCandidates(Integer hintTry) {
        LinkedHashSet<Integer> ordered = new LinkedHashSet<>();
        if (hintTry != null && hintTry > 0) {
            ordered.add(hintTry);
            if (hintTry > 1) {
                ordered.add(hintTry - 1);
            }
        }
        ordered.add(1);
        return new ArrayList<>(ordered);
    }

    private Integer resolveTryNumber(Map<String, Object> instance) {
        return firstInteger(instance.get("try_number"), instance.get("tryNumber"), instance.get("try"));
    }

    private Integer firstInteger(Object... values) {
        if (values == null) {
            return null;
        }
        for (Object value : values) {
            Integer parsed = toInteger(value);
            if (parsed != null && parsed > 0) {
                return parsed;
            }
        }
        return null;
    }

    private Integer toInteger(Object value) {
        if (value == null) {
            return null;
        }
        try {
            if (value instanceof Number number) {
                return number.intValue();
            }
            String text = value.toString().trim();
            if (!StringUtils.hasText(text)) {
                return null;
            }
            return Integer.parseInt(text);
        } catch (Exception ex) {
            return null;
        }
    }

    private Object firstNonNull(Object... values) {
        if (values == null) {
            return null;
        }
        for (Object value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private String extractFailureExcerpt(String logText) {
        if (!StringUtils.hasText(logText)) {
            return null;
        }
        String normalized = logText.replaceAll("\\u001B\\[[;\\d]*[ -/]*[@-~]", "").replace("\r", "");
        String[] lines = normalized.split("\\n");
        if (lines.length == 0) {
            return null;
        }

        int focusIndex = -1;
        for (int i = lines.length - 1; i >= 0; i--) {
            String lower = normalize(lines[i]);
            if (containsAny(lower, "error", "exception", "traceback", "failed", "denied", "not found", "cannot", "sqlstate")) {
                focusIndex = i;
                break;
            }
        }

        int from;
        int to;
        if (focusIndex >= 0) {
            from = Math.max(0, focusIndex - 3);
            to = Math.min(lines.length, focusIndex + 9);
        } else {
            from = Math.max(0, lines.length - 20);
            to = lines.length;
        }

        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            String line = lines[i] == null ? "" : lines[i].trim();
            if (!StringUtils.hasText(line)) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(" ");
            }
            sb.append(line);
        }
        String excerpt = sb.toString().trim();
        return StringUtils.hasText(excerpt) ? truncate(excerpt, 1200) : null;
    }

    private boolean containsAny(String text, String... markers) {
        if (!StringUtils.hasText(text) || markers == null) {
            return false;
        }
        for (String marker : markers) {
            if (StringUtils.hasText(marker) && text.contains(marker.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private String normalize(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeDetail(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return truncate(value.replaceAll("\\s+", " ").trim(), 512);
    }

    private String truncate(String value, int maxLen) {
        if (!StringUtils.hasText(value) || maxLen <= 0) {
            return value;
        }
        if (value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen - 3) + "...";
    }

    private String toText(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return StringUtils.hasText(text) ? text : null;
    }

    /**
     * After a successful ingestion, trigger the official platform quality workflow.
     * The success transaction first persists PENDING; dispatch runs only after commit,
     * and the retry scheduler recovers a process stop between those two steps.
     */
    private void triggerPostIngestionQualityCheck(IngestionTask task, IngestionExecution execution) {
        if (task == null) {
            return;
        }
        String qualityPolicyRef = execution == null ? null : execution.getQualityPolicyRef();
        if (!StringUtils.hasText(qualityPolicyRef)) {
            LOG.debug("[quality] no official qualityPolicyRef bound for task={}, skipping post-ingestion quality", task.getId());
            return;
        }
        if (execution == null || execution.getId() == null) {
            LOG.warn("event=post_ingestion_quality_workflow_not_registered taskId={} reason=execution_id_missing", task.getId());
            return;
        }
        Long executionId = execution.getId();
        Long taskId = task.getId();
        Runnable dispatch = () -> triggerPostIngestionQualityCheckNow(taskId, executionId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch.run();
                }
            });
            return;
        }
        dispatch.run();
    }

    private void triggerPostIngestionQualityCheckNow(Long taskId, Long executionId) {
        try {
            postIngestionQualityWorkflowService.trigger(executionId);
        } catch (RuntimeException ex) {
            LOG.warn(
                "event=post_ingestion_quality_workflow_registration_failed taskId={} executionId={} errorType={}",
                taskId,
                executionId,
                ex.getClass().getSimpleName()
            );
        }
    }
}
