package com.yuzhi.dts.admin.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;

/**
 * Row-level migration and atomic rollback journal for department code unification (V225-F5 / F10 S3).
 */
@Entity
@Table(name = "admin_dept_migration_row_log")
public class AdminDeptMigrationRowLog implements Serializable {

    public static final String STATUS_MIGRATED = "MIGRATED";
    public static final String STATUS_ROLLED_BACK = "ROLLED_BACK";
    public static final String STATUS_SKIPPED_MODIFIED = "SKIPPED_MODIFIED";
    public static final String STATUS_CONFLICT = "CONFLICT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_id", nullable = false, length = 64)
    private String batchId;

    @Column(name = "table_name", nullable = false, length = 128)
    private String tableName;

    @Column(name = "row_pk", nullable = false, length = 128)
    private String rowPk;

    @Column(name = "original_values_json", nullable = false, columnDefinition = "TEXT")
    private String originalValuesJson;

    @Column(name = "target_values_json", nullable = false, columnDefinition = "TEXT")
    private String targetValuesJson;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "detail", length = 1000)
    private String detail;

    @Column(name = "migrated_at", nullable = false)
    private Instant migratedAt = Instant.now();

    @Column(name = "rolled_back_at")
    private Instant rolledBackAt;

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

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    public String getRowPk() {
        return rowPk;
    }

    public void setRowPk(String rowPk) {
        this.rowPk = rowPk;
    }

    public String getOriginalValuesJson() {
        return originalValuesJson;
    }

    public void setOriginalValuesJson(String originalValuesJson) {
        this.originalValuesJson = originalValuesJson;
    }

    public String getTargetValuesJson() {
        return targetValuesJson;
    }

    public void setTargetValuesJson(String targetValuesJson) {
        this.targetValuesJson = targetValuesJson;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public Instant getMigratedAt() {
        return migratedAt;
    }

    public void setMigratedAt(Instant migratedAt) {
        this.migratedAt = migratedAt;
    }

    public Instant getRolledBackAt() {
        return rolledBackAt;
    }

    public void setRolledBackAt(Instant rolledBackAt) {
        this.rolledBackAt = rolledBackAt;
    }
}
