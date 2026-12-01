package com.yuzhi.dts.ingestion.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;

@Entity
@Table(
    name = "ingestion_mq_checkpoint",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uk_ingestion_mq_checkpoint_ttp",
            columnNames = { "task_id", "topic", "partition_id" }
        )
    }
)
public class IngestionMqCheckpoint {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @Column(name = "task_id", nullable = false)
    private Long taskId;

    @NotNull
    @Size(max = 256)
    @Column(name = "topic", nullable = false, length = 256)
    private String topic;

    @NotNull
    @Column(name = "partition_id", nullable = false)
    private Integer partitionId;

    @NotNull
    @Column(name = "committed_offset", nullable = false)
    private Long committedOffset = 0L;

    @Size(max = 1000)
    @Column(name = "last_error_summary", length = 1000)
    private String lastErrorSummary;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    public void prePersist() {
        updatedAt = Instant.now();
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getTaskId() {
        return taskId;
    }

    public void setTaskId(Long taskId) {
        this.taskId = taskId;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public Integer getPartitionId() {
        return partitionId;
    }

    public void setPartitionId(Integer partitionId) {
        this.partitionId = partitionId;
    }

    public Long getCommittedOffset() {
        return committedOffset;
    }

    public void setCommittedOffset(Long committedOffset) {
        this.committedOffset = committedOffset;
    }

    public String getLastErrorSummary() {
        return lastErrorSummary;
    }

    public void setLastErrorSummary(String lastErrorSummary) {
        this.lastErrorSummary = lastErrorSummary;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
