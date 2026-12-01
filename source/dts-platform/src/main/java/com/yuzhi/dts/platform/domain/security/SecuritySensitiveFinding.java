package com.yuzhi.dts.platform.domain.security;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "security_sensitive_finding")
public class SecuritySensitiveFinding implements Serializable {

    @Id
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "dataset_id", columnDefinition = "uuid", nullable = false)
    private UUID datasetId;

    @Column(name = "dataset_name", length = 256)
    private String datasetName;

    @Column(name = "column_name", length = 128, nullable = false)
    private String columnName;

    @Column(name = "rule_id", columnDefinition = "uuid")
    private UUID ruleId;

    @Column(name = "rule_code", length = 64)
    private String ruleCode;

    @Column(name = "rule_name", length = 128)
    private String ruleName;

    @Column(name = "category", length = 64)
    private String category;

    @Column(name = "confidence", nullable = false)
    private Integer confidence = 80;

    @Column(name = "sample_hits", nullable = false)
    private Integer sampleHits = 0;

    @Column(name = "sample_total", nullable = false)
    private Integer sampleTotal = 0;

    @Column(name = "recommended_strategy", length = 64)
    private String recommendedStrategy;

    @Column(name = "status", length = 32, nullable = false)
    private String status = "DETECTED";

    @Column(name = "scanned_by", length = 64)
    private String scannedBy;

    @Column(name = "scanned_at", nullable = false)
    private Instant scannedAt;

    @Column(name = "confirmed_by", length = 64)
    private String confirmedBy;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @PrePersist
    void onCreate() {
        if (id == null) id = UUID.randomUUID();
        if (scannedAt == null) scannedAt = Instant.now();
        if (status == null || status.isBlank()) status = "DETECTED";
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getDatasetId() { return datasetId; }
    public void setDatasetId(UUID datasetId) { this.datasetId = datasetId; }
    public String getDatasetName() { return datasetName; }
    public void setDatasetName(String datasetName) { this.datasetName = datasetName; }
    public String getColumnName() { return columnName; }
    public void setColumnName(String columnName) { this.columnName = columnName; }
    public UUID getRuleId() { return ruleId; }
    public void setRuleId(UUID ruleId) { this.ruleId = ruleId; }
    public String getRuleCode() { return ruleCode; }
    public void setRuleCode(String ruleCode) { this.ruleCode = ruleCode; }
    public String getRuleName() { return ruleName; }
    public void setRuleName(String ruleName) { this.ruleName = ruleName; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public Integer getConfidence() { return confidence; }
    public void setConfidence(Integer confidence) { this.confidence = confidence; }
    public Integer getSampleHits() { return sampleHits; }
    public void setSampleHits(Integer sampleHits) { this.sampleHits = sampleHits; }
    public Integer getSampleTotal() { return sampleTotal; }
    public void setSampleTotal(Integer sampleTotal) { this.sampleTotal = sampleTotal; }
    public String getRecommendedStrategy() { return recommendedStrategy; }
    public void setRecommendedStrategy(String recommendedStrategy) { this.recommendedStrategy = recommendedStrategy; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getScannedBy() { return scannedBy; }
    public void setScannedBy(String scannedBy) { this.scannedBy = scannedBy; }
    public Instant getScannedAt() { return scannedAt; }
    public void setScannedAt(Instant scannedAt) { this.scannedAt = scannedAt; }
    public String getConfirmedBy() { return confirmedBy; }
    public void setConfirmedBy(String confirmedBy) { this.confirmedBy = confirmedBy; }
    public Instant getConfirmedAt() { return confirmedAt; }
    public void setConfirmedAt(Instant confirmedAt) { this.confirmedAt = confirmedAt; }
}
