package com.yuzhi.dts.platform.domain.workbench;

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
@Table(name = "workbench_external_todo")
public class WorkbenchExternalTodo implements Serializable {

    @Id
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "source_system", length = 64, nullable = false)
    private String sourceSystem;

    @Column(name = "external_task_id", length = 128, nullable = false)
    private String externalTaskId;

    @Column(name = "title", length = 256, nullable = false)
    private String title;

    @Column(name = "assignee_login", length = 64, nullable = false)
    private String assigneeLogin;

    @Column(name = "assignee_dept", length = 64)
    private String assigneeDept;

    @Column(name = "status", length = 32, nullable = false)
    private String status = "OPEN";

    @Column(name = "external_url", length = 1024)
    private String externalUrl;

    @Column(name = "due_at")
    private Instant dueAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        if (id == null) id = UUID.randomUUID();
        if (updatedAt == null) updatedAt = Instant.now();
        if (status == null || status.isBlank()) status = "OPEN";
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getSourceSystem() {
        return sourceSystem;
    }

    public void setSourceSystem(String sourceSystem) {
        this.sourceSystem = sourceSystem;
    }

    public String getExternalTaskId() {
        return externalTaskId;
    }

    public void setExternalTaskId(String externalTaskId) {
        this.externalTaskId = externalTaskId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getAssigneeLogin() {
        return assigneeLogin;
    }

    public void setAssigneeLogin(String assigneeLogin) {
        this.assigneeLogin = assigneeLogin;
    }

    public String getAssigneeDept() {
        return assigneeDept;
    }

    public void setAssigneeDept(String assigneeDept) {
        this.assigneeDept = assigneeDept;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getExternalUrl() {
        return externalUrl;
    }

    public void setExternalUrl(String externalUrl) {
        this.externalUrl = externalUrl;
    }

    public Instant getDueAt() {
        return dueAt;
    }

    public void setDueAt(Instant dueAt) {
        this.dueAt = dueAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
