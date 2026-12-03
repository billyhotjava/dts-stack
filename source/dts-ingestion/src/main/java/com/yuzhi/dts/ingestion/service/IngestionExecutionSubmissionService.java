package com.yuzhi.dts.ingestion.service;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO;
import com.yuzhi.dts.ingestion.service.mapper.IngestionExecutionMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** Persistent idempotency facade for execution commands. */
@Service
public class IngestionExecutionSubmissionService {

    private final IngestionExecutionRepository executionRepository;
    private final IngestionExecutionMapper executionMapper;
    private final IngestionTaskService taskService;

    public IngestionExecutionSubmissionService(
        IngestionExecutionRepository executionRepository,
        IngestionExecutionMapper executionMapper,
        IngestionTaskService taskService
    ) {
        this.executionRepository = executionRepository;
        this.executionMapper = executionMapper;
        this.taskService = taskService;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public IngestionExecutionDTO submit(Long taskId, String idempotencyKey) {
        return submitCommandInternal(taskId, idempotencyKey).execution();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SubmissionResult submitCommand(Long taskId, String idempotencyKey) {
        return submitCommandInternal(taskId, idempotencyKey);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SubmissionResult submitBulkLoadCommand(
        Long taskId, String idempotencyKey, IngestionTaskService.BulkLoadExpectation expectation
    ) {
        IngestionTaskService.BulkLoadExpectation.requireValid(expectation);
        return submitCommandInternal(taskId, idempotencyKey, "bulk-load",
            batchId -> taskService.executeCheckedBulkLoad(taskId, expectation, batchId), execution -> {
                IngestionExecutionDTO existing = owned(taskId, execution);
                taskService.requireMatchingBulkLoadExecution(execution, expectation);
                return existing;
            });
    }

    private SubmissionResult submitCommandInternal(Long taskId, String idempotencyKey) {
        return submitCommandInternal(taskId, idempotencyKey, "task",
            batchId -> taskService.executeWithBatchId(taskId, batchId), execution -> owned(taskId, execution));
    }

    private SubmissionResult submitCommandInternal(Long taskId, String idempotencyKey, String operation,
                                                     Function<String, IngestionExecutionDTO> submit,
                                                     Function<IngestionExecution, IngestionExecutionDTO> replay) {
        if (taskId == null) {
            throw new IllegalArgumentException("Task id is required");
        }
        String batchId = commandBatchId(taskId, idempotencyKey, operation);
        Optional<IngestionExecution> existing = executionRepository.findByBatchIdWithTask(batchId);
        if (existing.isPresent()) {
            return new SubmissionResult(replay.apply(existing.orElseThrow()), true);
        }
        try {
            return new SubmissionResult(submit.apply(batchId), false);
        } catch (DataIntegrityViolationException duplicate) {
            return executionRepository.findByBatchIdWithTask(batchId)
                .map(execution -> new SubmissionResult(replay.apply(execution), true))
                .orElseThrow(() -> duplicate);
        } catch (IllegalStateException serializedConflict) {
            // Task-level concurrency is checked under a row lock. A duplicate
            // request can therefore observe the committed winner as "already
            // running" before reaching the unique index; return that winner.
            return executionRepository.findByBatchIdWithTask(batchId)
                .map(execution -> new SubmissionResult(replay.apply(execution), true))
                .orElseThrow(() -> serializedConflict);
        }
    }

    public record SubmissionResult(IngestionExecutionDTO execution, boolean replayed) {}

    private IngestionExecutionDTO owned(Long taskId, IngestionExecution execution) {
        if (execution.getTask() == null || !taskId.equals(execution.getTask().getId())) {
            throw new IllegalStateException("IDEMPOTENCY_KEY_CONFLICT");
        }
        return executionMapper.toDto(execution);
    }

    private String commandBatchId(Long taskId, String idempotencyKey, String operation) {
        if (!StringUtils.hasText(idempotencyKey) || idempotencyKey.trim().length() > 256) {
            throw new IllegalArgumentException("IDEMPOTENCY_KEY_INVALID");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(idempotencyKey.trim().getBytes(StandardCharsets.UTF_8));
            return "idem-" + operation + "-" + taskId + "-" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
