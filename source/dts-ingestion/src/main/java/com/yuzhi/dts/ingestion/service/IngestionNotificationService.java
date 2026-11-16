package com.yuzhi.dts.ingestion.service;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
public class IngestionNotificationService {
    private final IngestionExecutionRepository executions;
    private final IngestionLineageDeliveryStore lineage;
    private final PostIngestionQualityWorkflowAttemptStore quality;
    private final AuditService audit;
    private final EntityManager entityManager;

    public IngestionNotificationService(IngestionExecutionRepository executions, IngestionLineageDeliveryStore lineage,
        PostIngestionQualityWorkflowAttemptStore quality, AuditService audit, EntityManager entityManager) {
        this.executions = executions;
        this.lineage = lineage;
        this.quality = quality;
        this.audit = audit;
        this.entityManager = entityManager;
    }

    @Transactional(readOnly = true)
    public Snapshot status(long taskId, long executionId) {
        return snapshot(requireExecution(taskId, executionId));
    }

    @Transactional
    public Snapshot retry(long taskId, long executionId, String kind) {
        var execution = requireExecution(taskId, executionId);
        if (!"success".equalsIgnoreCase(execution.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "接入数据尚未确认成功，不能重试后续处理");
        }
        boolean queued = switch (kind) {
            case "lineage" -> lineage.resume(executionId);
            case "quality" -> quality.resume(executionId);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的后续处理类型");
        };
        if (!queued) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前后续处理无需重试，请刷新状态");
        }
        entityManager.refresh(execution);
        audit.auditAction("INGESTION_NOTIFICATION_RETRY", AuditStage.SUCCESS, Long.toString(executionId),
            Map.of("taskId", taskId, "executionId", executionId, "kind", kind));
        return snapshot(execution);
    }

    private IngestionExecution requireExecution(long taskId, long executionId) {
        var execution = executions.findById(executionId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "执行记录不存在"));
        if (execution.getTask() == null || !Long.valueOf(taskId).equals(execution.getTask().getId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "执行记录不存在");
        }
        return execution;
    }

    private Snapshot snapshot(IngestionExecution execution) {
        boolean committed = "success".equalsIgnoreCase(execution.getStatus());
        var receipt = lineage.status(execution.getId());
        var lineageState = receipt == null
            ? new Outcome("NOT_SCHEDULED", 0, 3, null, null, null, false)
            : new Outcome(receipt.status(), receipt.attemptCount(), receipt.maxAttempts(), receipt.nextAttemptAt(),
                receipt.errorType(), null, committed && retryable(receipt.status()));
        String qualityState = !StringUtils.hasText(execution.getQualityPolicyRef()) ? "NOT_CONFIGURED"
            : StringUtils.hasText(execution.getQualityWorkflowStatus()) ? execution.getQualityWorkflowStatus() : "NOT_SCHEDULED";
        var qualityStateView = new Outcome(qualityState, execution.getQualityWorkflowAttemptCount(),
            execution.getQualityWorkflowMaxAttempts(), execution.getQualityWorkflowNextRetryAt(),
            execution.getQualityWorkflowError(), execution.getQualityWorkflowId(),
            committed && retryable(qualityState) && !StringUtils.hasText(execution.getQualityWorkflowId()));
        return new Snapshot(execution.getId(), execution.getStatus(), lineageState, qualityStateView);
    }

    private boolean retryable(String status) { return "FAILED".equals(status) || "EXHAUSTED".equals(status); }

    public record Outcome(String status, int attemptCount, int maxAttempts, Instant nextAttemptAt,
                          String error, String workflowId, boolean canRetry) {}
    public record Snapshot(long executionId, String dataStatus, Outcome lineage, Outcome quality) {}
}
