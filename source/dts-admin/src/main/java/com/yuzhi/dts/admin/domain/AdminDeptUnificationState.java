package com.yuzhi.dts.admin.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;

/**
 * Tracks platform-wide department code unification state ({@code DEPT_CODE_UNIFIED}):
 * {@code COMPAT} -> {@code MIGRATING} -> {@code COMPLETE}.
 */
@Entity
@Table(name = "admin_dept_unification_state")
public class AdminDeptUnificationState implements Serializable {

    public static final long SINGLETON_ID = 1L;

    @Id
    @Column(name = "id", nullable = false)
    private Long id = SINGLETON_ID;

    @Column(name = "unification_mode", nullable = false, length = 32)
    private String unificationMode = "COMPAT";

    @Column(name = "last_batch_id", length = 64)
    private String lastBatchId;

    @Column(name = "operator", length = 128)
    private String operator;

    @Column(name = "notes", length = 1000)
    private String notes;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUnificationMode() {
        return unificationMode;
    }

    public void setUnificationMode(String unificationMode) {
        this.unificationMode = unificationMode;
    }

    public String getLastBatchId() {
        return lastBatchId;
    }

    public void setLastBatchId(String lastBatchId) {
        this.lastBatchId = lastBatchId;
    }

    public String getOperator() {
        return operator;
    }

    public void setOperator(String operator) {
        this.operator = operator;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
