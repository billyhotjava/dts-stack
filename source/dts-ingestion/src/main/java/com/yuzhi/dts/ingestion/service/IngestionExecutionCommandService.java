package com.yuzhi.dts.ingestion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.AtomicModelRefreshService;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO;
import com.yuzhi.dts.ingestion.service.etl.AirflowClient;
import com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeControl;
import com.yuzhi.dts.ingestion.service.mapper.IngestionExecutionMapper;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/** Task-scoped commands: persist intent, signal outside the transaction, then reconcile proof. */
@Service
public class IngestionExecutionCommandService {
    private static final Logger LOG = LoggerFactory.getLogger(IngestionExecutionCommandService.class);
    private final IngestionExecutionRepository executionRepository;
    private final IngestionExecutionMapper executionMapper;
    private final AirflowClient airflowClient;
    private final IngestionRuntimeControl runtimeControl;
    private final AtomicModelRefreshService atomicRefresh;
    private final IngestionAccessContractService accessContracts;
    private final TransactionTemplate transactions;

    public IngestionExecutionCommandService(
        IngestionExecutionRepository executionRepository,
        IngestionExecutionMapper executionMapper,
        AirflowClient airflowClient,
        IngestionRuntimeControl runtimeControl,
        AtomicModelRefreshService atomicRefresh,
        IngestionAccessContractService accessContracts,
        PlatformTransactionManager transactionManager
    ) {
        this.executionRepository = executionRepository;
        this.executionMapper = executionMapper;
        this.airflowClient = airflowClient;
        this.runtimeControl = runtimeControl;
        this.atomicRefresh = atomicRefresh;
        this.accessContracts = accessContracts;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(readOnly = true)
    public IngestionExecutionDTO get(Long taskId, Long executionId) {
        return executionMapper.toDto(requireOwnedExecution(taskId, executionId, false));
    }

    /** A parent may cancel only its own immutable submission, including after the child run ID changes. */
    public IngestionExecutionDTO cancelSubmission(Long taskId, Long executionId, Long revisionId,
        String checksum, String dagId, String runId) {
        IngestionExecutionDTO current = transactions.execute(tx -> {
            IngestionExecution execution = requireOwnedExecution(taskId, executionId, false);
            if (!Objects.equals(revisionId, execution.getTaskRevisionId())
                || !Objects.equals(checksum, execution.getEffectiveConfigChecksum())
                || !Objects.equals(dagId, execution.getSubmissionDagId())
                || !Objects.equals(runId, execution.getSubmissionRunId()))
                throw new IllegalArgumentException("SUBMISSION_IDENTITY_MISMATCH");
            return executionMapper.toDto(execution);
        });
        if (java.util.Set.of("success", "failed", "cancelled").contains(normalize(current.getStatus()))) return current;
        LOG.info("event=ingestion_submission_cancel_requested task={} execution={} revision={} submission_dag={} submission_run={}",
            taskId, executionId, revisionId, dagId, runId);
        return cancel(taskId, executionId);
    }

    public IngestionExecutionDTO cancel(Long taskId, Long executionId) {
        CancellationWork work = transactions.execute(tx -> requestCancellation(taskId, executionId));
        if (!"cancel_requested".equals(normalize(work.response().getStatus()))) return work.response();
        // Native API workers read this durable intent; their target session lease supplies stop/commit proof.
        if (work.snapshot() != null && work.snapshot().path("apiCommitReceiptVersion").asInt() == 1)
            return work.response();
        boolean signalUnconfirmed = false;
        try {
            requireSnapshotIdentity(work);
            if (work.snapshot() != null) runtimeControl.requestCancellation(work.snapshot());
            if (StringUtils.hasText(work.dagId()) && StringUtils.hasText(work.runId())
                && !work.runId().startsWith("preparing-") && !work.runId().startsWith("api-")) {
                if (work.snapshot() != null) {
                    for (String task : runtimeControl.writers(work.snapshot()))
                        airflowClient.failTaskInstanceStrict(work.dagId(), work.runId(), task);
                }
                airflowClient.setDagRunStateStrict(work.dagId(), work.runId(), "failed");
            }
        } catch (RuntimeException failure) {
            // The cancellation intent is durable; a signal failure cannot hide a target commit.
            signalUnconfirmed = true;
            LOG.warn("event=ingestion_cancel_unconfirmed execution={} error_type={}",
                executionId, failure.getClass().getSimpleName());
        }
        IngestionExecutionDTO result = reconcileCancellation(taskId, executionId);
        if (signalUnconfirmed && "cancel_requested".equals(normalize(result.getStatus()))
            && (result.getErrorMessage() == null || !result.getErrorMessage().startsWith("MODEL_REFRESH_COMMIT_UNCONFIRMED"))) {
            return savePendingReason(work, "CANCEL_SIGNAL_UNCONFIRMED：取消请求已保留，暂时无法确认数据写入已停止，可重新请求取消并查看日志。");
        }
        return result;
    }

    /** Scheduled observers use the same proof path without issuing another external signal. */
    public IngestionExecutionDTO reconcileCancellation(Long taskId, Long executionId) {
        CancellationWork work = transactions.execute(tx -> {
            IngestionExecution current = requireOwnedExecution(taskId, executionId, true);
            return work(current);
        });
        if (!"cancel_requested".equals(normalize(work.response().getStatus()))) return work.response();
        // Native API workers read this durable intent; their target session lease supplies stop/commit proof.
        if (work.snapshot() != null && work.snapshot().path("apiCommitReceiptVersion").asInt() == 1)
            return work.response();
        try {
            return reconcile(work);
        } catch (RuntimeException failure) {
            LOG.warn("event=ingestion_cancel_observation_failed execution={} error_type={}",
                executionId, failure.getClass().getSimpleName());
            return savePendingReason(work, "CANCEL_STOP_PROOF_UNCONFIRMED：暂时无法确认数据写入已停止，系统将继续核查。");
        }
    }

    private CancellationWork requestCancellation(Long taskId, Long executionId) {
        IngestionExecution execution = requireOwnedExecution(taskId, executionId, true);
        String status = normalize(execution.getStatus());
        if ("cancelled".equals(status)) return work(execution);
        if (("preparing".equals(status) || "pending".equals(status))
            && Boolean.TRUE.equals(execution.getPreparationClaimRequired())
            && execution.getPreparationClaimId() == null) {
            execution.setStatus("cancelled");
            execution.setEndTime(Instant.now());
            execution.setErrorMessage(null);
            execution.setFailureCategory(null);
            execution.setFailureAdvice(null);
            if (!executionRepository.existsLaterAttempt(taskId, executionId))
                execution.getTask().setLastExecutionStatus("cancelled");
            executionRepository.save(execution);
            return work(execution);
        }
        if (!java.util.List.of("preparing", "pending", "running", "queued", "cancel_requested").contains(status))
            throw new IllegalStateException("TASK_EXECUTION_NOT_CANCELLABLE");
        execution.setStatus("cancel_requested");
        executionRepository.save(execution);
        return work(execution);
    }

    private IngestionExecutionDTO reconcile(CancellationWork work) {
        boolean stopped = false;
        String stopReason = "CANCEL_STOP_PROOF_REQUIRED：取消请求已提交，尚未确认数据写入停止，请联系运维核查本次运行。";
        try {
            requireSnapshotIdentity(work);
            if (work.snapshot() != null) {
                stopped = runtimeControl.stopped(work.snapshot());
                stopReason = "CANCEL_WAITING_FOR_RUNTIME_STOP：取消请求已提交，等待所有写入进程停止。";
            }
        } catch (RuntimeException failure) {
            LOG.warn("event=ingestion_cancel_stop_observation_failed execution={} error_type={}",
                work.executionId(), failure.getClass().getSimpleName());
            stopReason = "CANCEL_STOP_PROOF_UNCONFIRMED：暂时无法确认数据写入已停止，系统将继续核查。";
        }
        final boolean stopConfirmed = stopped;
        final String pendingStopReason = stopReason;
        return transactions.execute(tx -> {
            IngestionExecution current = requireOwnedExecution(work.taskId(), work.executionId(), true);
            if (!samePendingRun(current, work)) return executionMapper.toDto(current);
            IngestionTask runtimeTask = accessContracts.materializeExecutionTask(current.getTask(), current.getTaskRevisionId());
            if (!atomicRefresh.requiresCommitRecovery(runtimeTask, current)) {
                if (stopConfirmed) {
                    current.setStatus("cancelled");
                    current.setEndTime(Instant.now());
                    current.setErrorMessage(null);
                    current.setFailureCategory(null);
                    current.setFailureAdvice(null);
                    if (!executionRepository.existsLaterAttempt(work.taskId(), current.getId()))
                        current.getTask().setLastExecutionStatus("cancelled");
                } else {
                    current.setErrorMessage(pendingStopReason);
                }
                return executionMapper.toDto(executionRepository.save(current));
            }
            boolean hasNewerExecution = executionRepository.existsLaterAttempt(work.taskId(), current.getId());
            final AtomicModelRefreshService.CommitObservation target;
            try {
                target = atomicRefresh.observeCommit(runtimeTask, current);
            } catch (Exception failure) {
                LOG.warn("event=cancel_target_observation_failed execution={} error_type={}",
                    current.getId(), failure.getClass().getSimpleName());
                current.setErrorMessage("MODEL_REFRESH_COMMIT_UNCONFIRMED：暂时无法核对本批次是否已生效，请保留暂存记录并核查日志。");
                current.setFailureCategory("COMMIT_UNCONFIRMED");
                current.setFailureAdvice("请保留本次运行的暂存记录，由系统继续核查批次提交结果。");
                return executionMapper.toDto(executionRepository.save(current));
            }
            if (target.state() == AtomicModelRefreshService.CommitState.UNKNOWN) {
                current.setErrorMessage("MODEL_REFRESH_COMMIT_UNCONFIRMED：缺少本批次提交证据，继续等待核查。");
                current.setFailureCategory("COMMIT_UNCONFIRMED");
                current.setFailureAdvice("请保留本次运行的暂存记录，由系统继续核查批次提交结果。");
                return executionMapper.toDto(executionRepository.save(current));
            }
            boolean committed = target.state() == AtomicModelRefreshService.CommitState.COMMITTED;
            if (!committed && !stopConfirmed) {
                current.setFailureCategory(null);
                current.setFailureAdvice(null);
                current.setErrorMessage(pendingStopReason);
                return executionMapper.toDto(executionRepository.save(current));
            }
            current.setStatus(committed ? "success" : "cancelled");
            current.setEndTime(Instant.now());
            current.setRowsWritten(committed ? target.rowsWritten() : 0L);
            if (committed) {
                LOG.info("event=model_refresh_commit_recovered execution={} rows={} source=cancel_reconciliation",
                    current.getId(), target.rowsWritten());
                atomicRefresh.recordRecreatedSchema(runtimeTask, current);
                current.setRowsRead(target.rowsWritten());
                current.setRowsFailed(0L);
                if (StringUtils.hasText(current.getQualityPolicyRef()) && !StringUtils.hasText(current.getQualityWorkflowId())
                    && !StringUtils.hasText(current.getQualityWorkflowStatus())) {
                    current.setQualityWorkflowStatus("PENDING");
                    current.setQualityWorkflowNextRetryAt(Instant.now());
                }
            }
            current.setErrorMessage(null);
            current.setFailureCategory(null);
            current.setFailureAdvice(null);
            executionRepository.save(current);
            if (!hasNewerExecution) {
                current.getTask().setLastExecutionStatus(current.getStatus());
                if (committed) current.getTask().setLastExecutedAt(current.getEndTime());
            }
            if (stopConfirmed) TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    try {
                        atomicRefresh.cleanup(runtimeTask, current.getId());
                    } catch (Exception cleanupFailure) {
                        // Publication/cancellation is committed. Preserve that result and its identifiable stage.
                        LOG.warn("event=cancel_stage_cleanup_failed execution={} error_type={}",
                            current.getId(), cleanupFailure.getClass().getSimpleName());
                    }
                }
            });
            return executionMapper.toDto(current);
        });
    }

    private IngestionExecutionDTO savePendingReason(CancellationWork work, String message) {
        return transactions.execute(tx -> {
            IngestionExecution current = requireOwnedExecution(work.taskId(), work.executionId(), true);
            if (samePendingRun(current, work)) {
                current.setErrorMessage(message);
                executionRepository.save(current);
            }
            return executionMapper.toDto(current);
        });
    }

    private void requireSnapshotIdentity(CancellationWork work) {
        if (work.snapshot() != null && (!Objects.equals(work.dagId(), work.snapshot().path("dagId").asText())
            || !Objects.equals(work.runId(), work.snapshot().path("runId").asText())))
            throw new IllegalStateException("RUNTIME_CONTROL_IDENTITY");
    }

    private boolean samePendingRun(IngestionExecution current, CancellationWork work) {
        return "cancel_requested".equals(normalize(current.getStatus()))
            && Objects.equals(current.getExecutionId(), work.runId())
            && Objects.equals(current.getAirflowDagId(), work.dagId())
            && Objects.equals(current.getRuntimeControlSnapshot(), work.snapshot());
    }

    private CancellationWork work(IngestionExecution execution) {
        return new CancellationWork(execution.getTask().getId(), execution.getId(), execution.getAirflowDagId(),
            execution.getExecutionId(), execution.getRuntimeControlSnapshot() == null ? null : execution.getRuntimeControlSnapshot().deepCopy(),
            executionMapper.toDto(execution));
    }

    private record CancellationWork(Long taskId, Long executionId, String dagId, String runId,
        JsonNode snapshot, IngestionExecutionDTO response) {}

    private IngestionExecution requireOwnedExecution(Long taskId, Long executionId, boolean lock) {
        if (taskId == null || executionId == null) throw new IllegalArgumentException("执行实例不存在");
        IngestionExecution execution = (lock
            ? executionRepository.findByIdForUpdate(executionId)
            : executionRepository.findById(executionId))
            .orElseThrow(() -> new IllegalArgumentException("执行实例不存在"));
        if (execution.getTask() == null || !taskId.equals(execution.getTask().getId()))
            throw new IllegalArgumentException("执行实例不存在");
        return execution;
    }

    private String normalize(String status) {
        return status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
    }
}
