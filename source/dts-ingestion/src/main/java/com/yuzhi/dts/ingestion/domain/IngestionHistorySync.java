package com.yuzhi.dts.ingestion.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;

/** Durable, per-DAG observation progress. It never replaces an execution's business result. */
@Entity
@Table(name = "ingestion_history_sync", uniqueConstraints = @UniqueConstraint(name = "uk_ingestion_history_sync_task_source", columnNames = {"task_id", "source_key"}))
public class IngestionHistorySync {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "task_id", nullable = false)
    private Long taskId;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @org.hibernate.annotations.OnDelete(action = org.hibernate.annotations.OnDeleteAction.CASCADE)
    @JoinColumn(name = "task_id", nullable = false, insertable = false, updatable = false,
        foreignKey = @ForeignKey(name = "fk_ingestion_history_sync_task"))
    private IngestionTask task;
    @Column(name = "source_key", nullable = false, length = 300)
    private String sourceKey;
    @Column(name = "dag_id", length = 250)
    private String dagId;
    @Column(name = "status", nullable = false, length = 32)
    private String status;
    @Column(name = "checked_at", nullable = false)
    private Instant checkedAt;
    @Column(name = "next_offset", nullable = false)
    private int nextOffset;
    @Column(name = "scan_through")
    private Instant scanThrough;
    public Long getTaskId() { return taskId; }
    public String getSourceKey() { return sourceKey; }
    public String getDagId() { return dagId; }
    public String getStatus() { return status; }
    public Instant getCheckedAt() { return checkedAt; }
    public int getNextOffset() { return nextOffset; }
    public Instant getScanThrough() { return scanThrough; }
}
