package com.yuzhi.dts.platform.domain.filling;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "fill_task")
public class FillTask implements Serializable {

    @Id
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "form_id", columnDefinition = "uuid", nullable = false)
    private UUID formId;

    @Column(name = "form_version")
    private Integer formVersion;

    @Column(name = "fields_snapshot_json", columnDefinition = "text")
    private String fieldsSnapshotJson;

    @Column(name = "target_mode_snapshot", length = 16, nullable = false)
    private String targetModeSnapshot = "CREATE";

    @Column(name = "target_source_id_snapshot")
    private UUID targetSourceIdSnapshot;

    @Column(name = "target_schema_snapshot", length = 128)
    private String targetSchemaSnapshot;

    @Column(name = "target_table_snapshot", length = 128)
    private String targetTableSnapshot;

    @Column(name = "title", length = 256, nullable = false)
    private String title;

    @Column(name = "period_key", length = 64)
    private String periodKey;

    @Column(name = "assignee_login", length = 64)
    private String assigneeLogin;

    @Column(name = "assignee_dept", length = 64)
    private String assigneeDept;

    @Column(name = "due_at")
    private Instant dueAt;

    @Column(name = "status", length = 32, nullable = false)
    private String status = "OPEN";

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (id == null) id = UUID.randomUUID();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (status == null || status.isBlank()) status = "OPEN";
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getFormId() { return formId; }
    public void setFormId(UUID formId) { this.formId = formId; }
    public Integer getFormVersion() { return formVersion; }
    public void setFormVersion(Integer formVersion) { this.formVersion = formVersion; }
    public String getFieldsSnapshotJson() { return fieldsSnapshotJson; }
    public void setFieldsSnapshotJson(String fieldsSnapshotJson) { this.fieldsSnapshotJson = fieldsSnapshotJson; }
    public String getTargetModeSnapshot() { return targetModeSnapshot; }
    public void setTargetModeSnapshot(String value) { this.targetModeSnapshot = value; }
    public UUID getTargetSourceIdSnapshot() { return targetSourceIdSnapshot; }
    public void setTargetSourceIdSnapshot(UUID value) { this.targetSourceIdSnapshot = value; }
    public String getTargetSchemaSnapshot() { return targetSchemaSnapshot; }
    public void setTargetSchemaSnapshot(String targetSchemaSnapshot) { this.targetSchemaSnapshot = targetSchemaSnapshot; }
    public String getTargetTableSnapshot() { return targetTableSnapshot; }
    public void setTargetTableSnapshot(String targetTableSnapshot) { this.targetTableSnapshot = targetTableSnapshot; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getPeriodKey() { return periodKey; }
    public void setPeriodKey(String periodKey) { this.periodKey = periodKey; }
    public String getAssigneeLogin() { return assigneeLogin; }
    public void setAssigneeLogin(String assigneeLogin) { this.assigneeLogin = assigneeLogin; }
    public String getAssigneeDept() { return assigneeDept; }
    public void setAssigneeDept(String assigneeDept) { this.assigneeDept = assigneeDept; }
    public Instant getDueAt() { return dueAt; }
    public void setDueAt(Instant dueAt) { this.dueAt = dueAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
