package com.yuzhi.dts.platform.service.governance.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class IssueTicketDto {

    private UUID id;
    private String sourceType;
    private UUID sourceId;
    private UUID datasetId;
    private String title;
    private String summary;
    private String status;
    private String severity;
    private String priority;
    private String dataLevel;
    private String ownerDept;
    private String assignedTo;
    private Instant assignedAt;
    private Instant dueAt;
    private Instant resolvedAt;
    private String resolution;
    private Boolean overdue;
    private Long overdueDurationMs;
    private Long handlingDurationMs;
    private String owner;
    private List<String> tags;
    private Instant createdDate;
    private String createdBy;
    private Instant lastModifiedDate;
    private String lastModifiedBy;
    private List<IssueActionDto> actions;
    private QualityRunSummaryDto runSummary;
    private String datasetOwner;
    private Boolean canClaim;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        this.sourceType = sourceType;
    }

    public UUID getSourceId() {
        return sourceId;
    }

    public void setSourceId(UUID sourceId) {
        this.sourceId = sourceId;
    }

    public UUID getDatasetId() {
        return datasetId;
    }

    public void setDatasetId(UUID datasetId) {
        this.datasetId = datasetId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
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

    public String getPriority() {
        return priority;
    }

    public void setPriority(String priority) {
        this.priority = priority;
    }

    public String getDataLevel() {
        return dataLevel;
    }

    public void setDataLevel(String dataLevel) {
        this.dataLevel = dataLevel;
    }

    public String getOwnerDept() {
        return ownerDept;
    }

    public void setOwnerDept(String ownerDept) {
        this.ownerDept = ownerDept;
    }

    public String getAssignedTo() {
        return assignedTo;
    }

    public void setAssignedTo(String assignedTo) {
        this.assignedTo = assignedTo;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }

    public void setAssignedAt(Instant assignedAt) {
        this.assignedAt = assignedAt;
    }

    public Instant getDueAt() {
        return dueAt;
    }

    public void setDueAt(Instant dueAt) {
        this.dueAt = dueAt;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public void setResolvedAt(Instant resolvedAt) {
        this.resolvedAt = resolvedAt;
    }

    public String getResolution() {
        return resolution;
    }

    public void setResolution(String resolution) {
        this.resolution = resolution;
    }

    public Boolean getOverdue() {
        return overdue;
    }

    public void setOverdue(Boolean overdue) {
        this.overdue = overdue;
    }

    public Long getOverdueDurationMs() {
        return overdueDurationMs;
    }

    public void setOverdueDurationMs(Long overdueDurationMs) {
        this.overdueDurationMs = overdueDurationMs;
    }

    public Long getHandlingDurationMs() {
        return handlingDurationMs;
    }

    public void setHandlingDurationMs(Long handlingDurationMs) {
        this.handlingDurationMs = handlingDurationMs;
    }

    public String getOwner() {
        return owner;
    }

    public void setOwner(String owner) {
        this.owner = owner;
    }

    public List<String> getTags() {
        return tags;
    }

    public void setTags(List<String> tags) {
        this.tags = tags;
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

    public Instant getLastModifiedDate() {
        return lastModifiedDate;
    }

    public void setLastModifiedDate(Instant lastModifiedDate) {
        this.lastModifiedDate = lastModifiedDate;
    }

    public String getLastModifiedBy() {
        return lastModifiedBy;
    }

    public void setLastModifiedBy(String lastModifiedBy) {
        this.lastModifiedBy = lastModifiedBy;
    }

    public List<IssueActionDto> getActions() {
        return actions;
    }

    public void setActions(List<IssueActionDto> actions) {
        this.actions = actions;
    }

    public QualityRunSummaryDto getRunSummary() {
        return runSummary;
    }

    public void setRunSummary(QualityRunSummaryDto runSummary) {
        this.runSummary = runSummary;
    }

    public String getDatasetOwner() {
        return datasetOwner;
    }

    public void setDatasetOwner(String datasetOwner) {
        this.datasetOwner = datasetOwner;
    }

    public Boolean getCanClaim() {
        return canClaim;
    }

    public void setCanClaim(Boolean canClaim) {
        this.canClaim = canClaim;
    }
}
