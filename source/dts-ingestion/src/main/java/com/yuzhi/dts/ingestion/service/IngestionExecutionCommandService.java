package com.yuzhi.dts.ingestion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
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
    private final TransactionTemplate transactions;

    public IngestionExecutionCommandService(
        IngestionExecutionRepository executionRepository,
        IngestionExecutionMapper executionMapper,
        AirflowClient airflowClient,
        IngestionRuntimeControl runtimeControl,
        PlatformTransactionManager transactionManager
    ) {
        this.executionRepository = executionRepository;
        this.executionMapper = executionMapper;
        this.airflowClient = airflowClient;
        this.runtimeControl = runtimeControl;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(readOnly = true)
    public IngestionExecutionDTO get(Long taskId, Long executionId) {
        return executionMapper.toDto(requireOwnedExecution(taskId, executionId, false));
    }

    public IngestionExecutionDTO cancel(Long taskId, Long executionId) {
        CancellationWork work = transactions.execute(tx -> requestCancellation(taskId, executionId));
        if (!"cancel_requested".equals(normalize(work.response().getStatus()))) return work.response();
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
            return reconcile(work);
        } catch (RuntimeException failure) {
            // This is the API command boundary. Intent is already durable; expose the
            // unconfirmed signal without silently changing it into cancellation success.
            LOG.warn("event=ingestion_cancel_unconfirmed execution={} error_type={}",
                executionId, failure.getClass().getSimpleName());
            return savePendingReason(work, "CANCEL_SIGNAL_UNCONFIRMED：取消请求已保留，暂时无法确认数据写入已停止，可重新请求取消并查看日志。");
        }
    }

    /** Scheduled observers use the same proof path without issuing another external signal. */
    public IngestionExecutionDTO reconcileCancellation(Long taskId, Long executionId) {
        CancellationWork work = transactions.execute(tx -> {
            IngestionExecution current = requireOwnedExecution(taskId, executionId, true);
            return work(current);
        });
        if (!"cancel_requested".equals(normalize(work.response().getStatus()))) return work.response();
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
        requireSnapshotIdentity(work);
        if (work.snapshot() == null)
            return savePendingReason(work, "CANCEL_STOP_PROOF_REQUIRED：取消请求已提交，尚未确认数据写入停止，请联系运维核查本次运行。");
        if (!runtimeControl.stopped(work.snapshot()))
            return savePendingReason(work, "CANCEL_WAITING_FOR_RUNTIME_STOP：取消请求已提交，等待所有写入进程停止。");
        if (work.snapshot().path("requiresCommitRecovery").asBoolean(false))
            return savePendingReason(work, "MODEL_REFRESH_COMMIT_RECONCILIATION_REQUIRED：数据写入已停止，仍需核对本批次是否已生效，请联系运维核查。");
        return transactions.execute(tx -> {
            IngestionExecution current = requireOwnedExecution(work.taskId(), work.executionId(), true);
            if (samePendingRun(current, work)) {
                current.setStatus("cancelled");
                current.setEndTime(Instant.now());
                current.setErrorMessage(null);
                current.setFailureCategory(null);
                current.setFailureAdvice(null);
                executionRepository.save(current);
            }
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
