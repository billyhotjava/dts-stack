package com.yuzhi.dts.platform.domain.security;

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
@Table(name = "security_sensitive_rule")
public class SecuritySensitiveRule implements Serializable {

    @Id
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "code", length = 64, nullable = false, unique = true)
    private String code;

    @Column(name = "name", length = 128, nullable = false)
    private String name;

    @Column(name = "category", length = 64, nullable = false)
    private String category;

    @Column(name = "column_name_pattern", length = 512)
    private String columnNamePattern;

    @Column(name = "value_regex", length = 512)
    private String valueRegex;

    @Column(name = "data_level", length = 32, nullable = false)
    private String dataLevel = "INTERNAL";

    @Column(name = "default_masking_strategy", length = 64, nullable = false)
    private String defaultMaskingStrategy = "PARTIAL";

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = Boolean.TRUE;

    @Column(name = "description", length = 512)
    private String description;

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
        if (enabled == null) enabled = Boolean.TRUE;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getColumnNamePattern() { return columnNamePattern; }
    public void setColumnNamePattern(String columnNamePattern) { this.columnNamePattern = columnNamePattern; }
    public String getValueRegex() { return valueRegex; }
    public void setValueRegex(String valueRegex) { this.valueRegex = valueRegex; }
    public String getDataLevel() { return dataLevel; }
    public void setDataLevel(String dataLevel) { this.dataLevel = dataLevel; }
    public String getDefaultMaskingStrategy() { return defaultMaskingStrategy; }
    public void setDefaultMaskingStrategy(String defaultMaskingStrategy) { this.defaultMaskingStrategy = defaultMaskingStrategy; }
    public Boolean getEnabled() { return enabled; }
    public void setEnabled(Boolean enabled) { this.enabled = enabled; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
