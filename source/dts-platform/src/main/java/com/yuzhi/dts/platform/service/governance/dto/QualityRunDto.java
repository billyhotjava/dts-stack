package com.yuzhi.dts.platform.service.governance.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class QualityRunDto {

    private com.yuzhi.dts.platform.service.governance.QualityExecutionOutcome outcome;
    public com.yuzhi.dts.platform.service.governance.QualityExecutionOutcome getOutcome() { return outcome; }
    public void setOutcome(com.yuzhi.dts.platform.service.governance.QualityExecutionOutcome outcome) { this.outcome = outcome; }
    private UUID id;
    private UUID ruleId;
    private UUID ruleVersionId;
    private UUID bindingId;
    private UUID datasetId;
    private UUID jobId;
    private String triggerType;
    private String triggerRef;
    private String status;
    private String severity;
    private String dataLevel;
    private Instant scheduledAt;
    private Instant startedAt;
    private Instant finishedAt;
    private Long durationMs;
    private String message;
    private String inputParamsJson;
    private String errorCategory;
    private Integer rowsTotal;
    private Integer failingRowCount;
    private String metricsJson;
    private List<QualityMetricDto> metrics;
    private Instant createdDate;
    private String createdBy;
    private String alertStatus;
    private String alertOwnerLogin;
    private Instant alertRecoveredAt;
    private Boolean cleansingApplied;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getRuleId() {
        return ruleId;
    }

    public void setRuleId(UUID ruleId) {
        this.ruleId = ruleId;
    }

    public UUID getRuleVersionId() {
        return ruleVersionId;
    }

    public void setRuleVersionId(UUID ruleVersionId) {
        this.ruleVersionId = ruleVersionId;
    }

    public UUID getBindingId() {
        return bindingId;
    }

    public void setBindingId(UUID bindingId) {
        this.bindingId = bindingId;
    }

    public UUID getDatasetId() {
        return datasetId;
    }

    public void setDatasetId(UUID datasetId) {
        this.datasetId = datasetId;
    }

    public UUID getJobId() {
        return jobId;
    }

    public void setJobId(UUID jobId) {
        this.jobId = jobId;
    }

    public String getTriggerType() {
        return triggerType;
    }

    public void setTriggerType(String triggerType) {
        this.triggerType = triggerType;
    }

    public String getTriggerRef() {
        return triggerRef;
    }

    public void setTriggerRef(String triggerRef) {
        this.triggerRef = triggerRef;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getSeverity() {
        return severity;
    }

    public void setSeverity(String severity) {
        this.severity = severity;
    }

    public String getDataLevel() {
        return dataLevel;
    }

    public void setDataLevel(String dataLevel) {
        this.dataLevel = dataLevel;
    }

    public Instant getScheduledAt() {
        return scheduledAt;
    }

    public void setScheduledAt(Instant scheduledAt) {
        this.scheduledAt = scheduledAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(Instant startedAt) {
        this.startedAt = startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public void setFinishedAt(Instant finishedAt) {
        this.finishedAt = finishedAt;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    public void setDurationMs(Long durationMs) {
        this.durationMs = durationMs;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getInputParamsJson() {
        return inputParamsJson;
    }

    public void setInputParamsJson(String inputParamsJson) {
        this.inputParamsJson = inputParamsJson;
    }

    public String getErrorCategory() {
        return errorCategory;
    }

    public void setErrorCategory(String errorCategory) {
        this.errorCategory = errorCategory;
    }

    public Integer getRowsTotal() {
        return rowsTotal;
    }

    public void setRowsTotal(Integer rowsTotal) {
        this.rowsTotal = rowsTotal;
    }

    public Integer getFailingRowCount() {
        return failingRowCount;
    }

    public void setFailingRowCount(Integer failingRowCount) {
        this.failingRowCount = failingRowCount;
    }

    public String getMetricsJson() {
        return metricsJson;
    }

    public void setMetricsJson(String metricsJson) {
        this.metricsJson = metricsJson;
    }

    public List<QualityMetricDto> getMetrics() {
        return metrics;
    }

    public void setMetrics(List<QualityMetricDto> metrics) {
        this.metrics = metrics;
    }

    public Instant getCreatedDate() {
        return createdDate;
    }

    public void setCreatedDate(Instant createdDate) {
        this.createdDate = createdDate;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
    }

    public String getAlertStatus() { return alertStatus; }
    public void setAlertStatus(String alertStatus) { this.alertStatus = alertStatus; }
    public String getAlertOwnerLogin() { return alertOwnerLogin; }
    public void setAlertOwnerLogin(String alertOwnerLogin) { this.alertOwnerLogin = alertOwnerLogin; }
    public Instant getAlertRecoveredAt() { return alertRecoveredAt; }
    public void setAlertRecoveredAt(Instant alertRecoveredAt) { this.alertRecoveredAt = alertRecoveredAt; }
    public Boolean getCleansingApplied() { return cleansingApplied; }
    public void setCleansingApplied(Boolean cleansingApplied) { this.cleansingApplied = cleansingApplied; }
}
