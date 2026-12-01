package com.yuzhi.dts.analytics.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;

/**
 * Reversible batch record for legacy screen department-binding normalization (F5/S4/T03).
 */
@Entity
@Table(name = "analytics_screen_dept_migration_record")
public class AnalyticsScreenDeptMigrationRecord implements Serializable {

    public static final String STATUS_APPLIED = "APPLIED";
    public static final String STATUS_ROLLED_BACK = "ROLLED_BACK";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "batch_id", nullable = false, length = 64)
    private String batchId;

    @Column(name = "screen_id", nullable = false)
    private Long screenId;

    @Column(name = "previous_version_id", nullable = false)
    private Long previousVersionId;

    @Column(name = "migrated_version_id", nullable = false)
    private Long migratedVersionId;

    @Column(name = "previous_screen_updated_at")
    private Instant previousScreenUpdatedAt;

    @Column(name = "status", nullable = false, length = 32)
    private String status = STATUS_APPLIED;

    @Column(name = "converted_component_count", nullable = false)
    private Integer convertedComponentCount = 0;

    @Column(name = "summary_json", columnDefinition = "text")
    private String summaryJson;

    @Column(name = "applied_by")
    private Long appliedBy;

    @Column(name = "applied_at", nullable = false)
    private Instant appliedAt;

    @Column(name = "rolled_back_by")
    private Long rolledBackBy;

    @Column(name = "rolled_back_at")
    private Instant rolledBackAt;

    @PrePersist
    void onCreate() {
        if (appliedAt == null) {
            appliedAt = Instant.now();
        }
        if (status == null || status.isBlank()) {
            status = STATUS_APPLIED;
        }
        if (convertedComponentCount == null) {
            convertedComponentCount = 0;
        }
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getBatchId() {
        return batchId;
    }

    public void setBatchId(String batchId) {
        this.batchId = batchId;
    }

    public Long getScreenId() {
        return screenId;
    }

    public void setScreenId(Long screenId) {
        this.screenId = screenId;
    }

    public Long getPreviousVersionId() {
        return previousVersionId;
    }

    public void setPreviousVersionId(Long previousVersionId) {
        this.previousVersionId = previousVersionId;
    }

    public Long getMigratedVersionId() {
        return migratedVersionId;
    }

    public void setMigratedVersionId(Long migratedVersionId) {
        this.migratedVersionId = migratedVersionId;
    }

    public Instant getPreviousScreenUpdatedAt() {
        return previousScreenUpdatedAt;
    }

    public void setPreviousScreenUpdatedAt(Instant previousScreenUpdatedAt) {
        this.previousScreenUpdatedAt = previousScreenUpdatedAt;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getConvertedComponentCount() {
        return convertedComponentCount;
    }

    public void setConvertedComponentCount(Integer convertedComponentCount) {
        this.convertedComponentCount = convertedComponentCount;
    }

    public String getSummaryJson() {
        return summaryJson;
    }

    public void setSummaryJson(String summaryJson) {
        this.summaryJson = summaryJson;
    }

    public Long getAppliedBy() {
        return appliedBy;
    }

    public void setAppliedBy(Long appliedBy) {
        this.appliedBy = appliedBy;
    }

    public Instant getAppliedAt() {
        return appliedAt;
    }

    public void setAppliedAt(Instant appliedAt) {
        this.appliedAt = appliedAt;
    }

    public Long getRolledBackBy() {
        return rolledBackBy;
    }

    public void setRolledBackBy(Long rolledBackBy) {
        this.rolledBackBy = rolledBackBy;
    }

    public Instant getRolledBackAt() {
        return rolledBackAt;
    }

    public void setRolledBackAt(Instant rolledBackAt) {
        this.rolledBackAt = rolledBackAt;
    }
}
