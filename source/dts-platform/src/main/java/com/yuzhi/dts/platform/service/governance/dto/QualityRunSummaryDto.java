package com.yuzhi.dts.platform.service.governance.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Safe, read-only summary of a quality run attached to an issue ticket (never contains SQL, row data, or credentials). */
public class QualityRunSummaryDto {

    private UUID runId;
    private UUID ruleId;
    private String ruleName;
    private UUID bindingId;
    private UUID datasetId;
    private String datasetName;
    private String status;
    private String triggerType;
    private String errorCategory;
    private Integer rowsTotal;
    private Integer failingRowCount;
    private BigDecimal passRate;
    private String alertStatus;
    private String alertOwnerLogin;
    private String statisticsStatus;
    private String executionOutcome;
    private Instant startedAt;
    private Instant finishedAt;
    private String message;

    public UUID getRunId() {
        return runId;
    }

    public void setRunId(UUID runId) {
        this.runId = runId;
    }

    public UUID getRuleId() {
        return ruleId;
    }

    public void setRuleId(UUID ruleId) {
        this.ruleId = ruleId;
    }

    public String getRuleName() {
        return ruleName;
    }

    public void setRuleName(String ruleName) {
        this.ruleName = ruleName;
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

    public String getDatasetName() {
        return datasetName;
    }

    public void setDatasetName(String datasetName) {
        this.datasetName = datasetName;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getTriggerType() {
        return triggerType;
    }

    public void setTriggerType(String triggerType) {
        this.triggerType = triggerType;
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

    public BigDecimal getPassRate() {
        return passRate;
    }

    public void setPassRate(BigDecimal passRate) {
        this.passRate = passRate;
    }

    public String getAlertStatus() {
        return alertStatus;
    }

    public void setAlertStatus(String alertStatus) {
        this.alertStatus = alertStatus;
    }

    public String getAlertOwnerLogin() {
        return alertOwnerLogin;
    }

    public void setAlertOwnerLogin(String alertOwnerLogin) {
        this.alertOwnerLogin = alertOwnerLogin;
    }

    public String getStatisticsStatus() {
        return statisticsStatus;
    }

    public void setStatisticsStatus(String statisticsStatus) {
        this.statisticsStatus = statisticsStatus;
    }

    public String getExecutionOutcome() {
        return executionOutcome;
    }

    public void setExecutionOutcome(String executionOutcome) {
        this.executionOutcome = executionOutcome;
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

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
