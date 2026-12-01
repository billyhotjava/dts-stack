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
@Table(name = "workbench_requirement_feedback")
public class WorkbenchRequirementFeedback implements Serializable {

    @Id
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "title", length = 256, nullable = false)
    private String title;

    @Column(name = "category", length = 32, nullable = false)
    private String category = "OTHER";

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "status", length = 32, nullable = false)
    private String status = "SUBMITTED";

    @Column(name = "submitter_login", length = 64, nullable = false)
    private String submitterLogin;

    @Column(name = "submitter_dept", length = 64)
    private String submitterDept;

    @Column(name = "reply_comment", columnDefinition = "text")
    private String replyComment;

    @Column(name = "handled_by", length = 64)
    private String handledBy;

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
        if (category == null || category.isBlank()) category = "OTHER";
        if (status == null || status.isBlank()) status = "SUBMITTED";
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

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getSubmitterLogin() {
        return submitterLogin;
    }

    public void setSubmitterLogin(String submitterLogin) {
        this.submitterLogin = submitterLogin;
    }

    public String getSubmitterDept() {
        return submitterDept;
    }

    public void setSubmitterDept(String submitterDept) {
        this.submitterDept = submitterDept;
    }

    public String getReplyComment() {
        return replyComment;
    }

    public void setReplyComment(String replyComment) {
        this.replyComment = replyComment;
    }

    public String getHandledBy() {
        return handledBy;
    }

    public void setHandledBy(String handledBy) {
        this.handledBy = handledBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
