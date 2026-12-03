package com.yuzhi.dts.ingestion.service.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/**
 * DTO for {@link com.yuzhi.dts.ingestion.domain.IngestionExecution}
 */
public class IngestionExecutionDTO {

    private Long id;

    private Long taskId;

    private String taskName;

    private String executionId;

    private Long taskRevisionId;

    private Integer revisionNumber;

    private String effectiveConfigChecksum;

    private String qualityPolicyRef;

    private java.util.UUID targetDatasetId;

    private String qualityRunId;

    private String qualityWorkflowId;

    private String qualityWorkflowStatus;

    private int qualityWorkflowAttemptCount;

    private Instant qualityWorkflowNextRetryAt;

    private String qualityWorkflowError;

    private String airflowDagId;

    private String batchId;

    private String status;

    private Instant startTime;

    private Instant endTime;

    private Long rowsRead;

    private Long rowsWritten;

    private Long rowsFailed;

    private String errorMessage;

    private String failureCategory;

    private String failureAdvice;

    private String logPath;

    private String replaceMode;

    private String triggerMode;

    private Instant backfillWindowStart;

    private Instant backfillWindowEnd;

    private String backfillColumn;

    private String droppedTables;

    private JsonNode sourceTables;

    private JsonNode targetTables;

    private boolean fileSource;

    private Boolean resourceReserved;

    private Instant preparationStartedAt;

    private Long queueWaitSeconds;

    private Long parentExecutionId;

    private int retryCount;

    private int maxRetries;

    private Instant createdAt;

    public Long getId() {
        return id;
    }

    public Long getTaskRevisionId() {
        return taskRevisionId;
    }

    public void setTaskRevisionId(Long taskRevisionId) {
        this.taskRevisionId = taskRevisionId;
    }

    public boolean isFileSource() { return fileSource; }

    public void setFileSource(boolean fileSource) { this.fileSource = fileSource; }

    public Boolean getResourceReserved() { return resourceReserved; }

    public void setResourceReserved(Boolean resourceReserved) { this.resourceReserved = resourceReserved; }

    public Instant getPreparationStartedAt() { return preparationStartedAt; }

    public void setPreparationStartedAt(Instant preparationStartedAt) { this.preparationStartedAt = preparationStartedAt; }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getTaskId() {
        return taskId;
    }

    public void setTaskId(Long taskId) {
        this.taskId = taskId;
    }

    public String getTaskName() {
        return taskName;
    }

    public void setTaskName(String taskName) {
        this.taskName = taskName;
    }

    public String getExecutionId() {
        return executionId;
    }

    public void setExecutionId(String executionId) {
        this.executionId = executionId;
    }

    public Integer getRevisionNumber() {
        return revisionNumber;
    }

    public void setRevisionNumber(Integer revisionNumber) {
        this.revisionNumber = revisionNumber;
    }

    public String getEffectiveConfigChecksum() {
        return effectiveConfigChecksum;
    }

    public void setEffectiveConfigChecksum(String effectiveConfigChecksum) {
        this.effectiveConfigChecksum = effectiveConfigChecksum;
    }

    public String getQualityPolicyRef() {
        return qualityPolicyRef;
    }

    public void setQualityPolicyRef(String qualityPolicyRef) {
        this.qualityPolicyRef = qualityPolicyRef;
    }

    public java.util.UUID getTargetDatasetId() {
        return targetDatasetId;
    }

    public void setTargetDatasetId(java.util.UUID targetDatasetId) {
        this.targetDatasetId = targetDatasetId;
    }

    public String getQualityRunId() {
        return qualityRunId;
    }

    public void setQualityRunId(String qualityRunId) {
        this.qualityRunId = qualityRunId;
    }

    public String getQualityWorkflowId() {
        return qualityWorkflowId;
    }

    public void setQualityWorkflowId(String qualityWorkflowId) {
        this.qualityWorkflowId = qualityWorkflowId;
    }

    public String getQualityWorkflowStatus() {
        return qualityWorkflowStatus;
    }

    public void setQualityWorkflowStatus(String qualityWorkflowStatus) {
        this.qualityWorkflowStatus = qualityWorkflowStatus;
    }

    public int getQualityWorkflowAttemptCount() {
        return qualityWorkflowAttemptCount;
    }

    public void setQualityWorkflowAttemptCount(int qualityWorkflowAttemptCount) {
        this.qualityWorkflowAttemptCount = qualityWorkflowAttemptCount;
    }

    public Instant getQualityWorkflowNextRetryAt() {
        return qualityWorkflowNextRetryAt;
    }

    public void setQualityWorkflowNextRetryAt(Instant qualityWorkflowNextRetryAt) {
        this.qualityWorkflowNextRetryAt = qualityWorkflowNextRetryAt;
    }

    public String getQualityWorkflowError() {
        return qualityWorkflowError;
    }

    public void setQualityWorkflowError(String qualityWorkflowError) {
        this.qualityWorkflowError = qualityWorkflowError;
    }

    public String getAirflowDagId() {
        return airflowDagId;
    }

    public void setAirflowDagId(String airflowDagId) {
        this.airflowDagId = airflowDagId;
    }

    public String getBatchId() {
        return batchId;
    }

    public void setBatchId(String batchId) {
        this.batchId = batchId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Instant getStartTime() {
        return startTime;
    }

    public void setStartTime(Instant startTime) {
        this.startTime = startTime;
    }

    public Instant getEndTime() {
        return endTime;
    }

    public void setEndTime(Instant endTime) {
        this.endTime = endTime;
    }

    public Long getRowsRead() {
        return rowsRead;
    }

    public void setRowsRead(Long rowsRead) {
        this.rowsRead = rowsRead;
    }

    public Long getRowsWritten() {
        return rowsWritten;
    }

    public void setRowsWritten(Long rowsWritten) {
        this.rowsWritten = rowsWritten;
    }

    public Long getRowsFailed() {
        return rowsFailed;
    }

    public void setRowsFailed(Long rowsFailed) {
        this.rowsFailed = rowsFailed;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public String getFailureCategory() {
        return failureCategory;
    }

    public void setFailureCategory(String failureCategory) {
        this.failureCategory = failureCategory;
    }

    public String getFailureAdvice() {
        return failureAdvice;
    }

    public void setFailureAdvice(String failureAdvice) {
        this.failureAdvice = failureAdvice;
    }

    public String getLogPath() {
        return logPath;
    }

    public void setLogPath(String logPath) {
        this.logPath = logPath;
    }

    public String getReplaceMode() {
        return replaceMode;
    }

    public void setReplaceMode(String replaceMode) {
        this.replaceMode = replaceMode;
    }

    public String getDroppedTables() {
        return droppedTables;
    }

    public void setDroppedTables(String droppedTables) {
        this.droppedTables = droppedTables;
    }

    public JsonNode getSourceTables() {
        return sourceTables;
    }

    public void setSourceTables(JsonNode sourceTables) {
        this.sourceTables = sourceTables;
    }

    public JsonNode getTargetTables() {
        return targetTables;
    }

    public void setTargetTables(JsonNode targetTables) {
        this.targetTables = targetTables;
    }

    public String getTriggerMode() {
        return triggerMode;
    }

    public void setTriggerMode(String triggerMode) {
        this.triggerMode = triggerMode;
    }

    public Instant getBackfillWindowStart() {
        return backfillWindowStart;
    }

    public void setBackfillWindowStart(Instant backfillWindowStart) {
        this.backfillWindowStart = backfillWindowStart;
    }

    public Instant getBackfillWindowEnd() {
        return backfillWindowEnd;
    }

    public void setBackfillWindowEnd(Instant backfillWindowEnd) {
        this.backfillWindowEnd = backfillWindowEnd;
    }

    public String getBackfillColumn() {
        return backfillColumn;
    }

    public void setBackfillColumn(String backfillColumn) {
        this.backfillColumn = backfillColumn;
    }

    public Long getQueueWaitSeconds() {
        return queueWaitSeconds;
    }

    public void setQueueWaitSeconds(Long queueWaitSeconds) {
        this.queueWaitSeconds = queueWaitSeconds;
    }

    public Long getParentExecutionId() {
        return parentExecutionId;
    }

    public void setParentExecutionId(Long parentExecutionId) {
        this.parentExecutionId = parentExecutionId;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public void setRetryCount(int retryCount) {
        this.retryCount = retryCount;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    @Override
    public String toString() {
        return "IngestionExecutionDTO{" +
            "id=" + id +
            ", taskId=" + taskId +
            ", executionId='" + executionId + '\'' +
            ", batchId='" + batchId + '\'' +
            ", status='" + status + '\'' +
            '}';
    }
}
