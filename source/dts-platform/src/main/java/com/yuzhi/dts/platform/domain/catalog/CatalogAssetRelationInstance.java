package com.yuzhi.dts.platform.domain.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
    name = "catalog_asset_relation_instance",
    uniqueConstraints = @UniqueConstraint(
        name = "uk_catalog_asset_rel_inst",
        columnNames = { "relation_code", "source_asset_id", "target_asset_id" }
    )
)
public class CatalogAssetRelationInstance implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "relation_code", nullable = false, length = 64)
    private String relationCode;

    @Column(name = "source_asset_id", nullable = false, columnDefinition = "uuid")
    private UUID sourceAssetId;

    @Column(name = "target_asset_id", nullable = false, columnDefinition = "uuid")
    private UUID targetAssetId;

    @Column(name = "source_type_code", length = 64)
    private String sourceTypeCode;

    @Column(name = "target_type_code", length = 64)
    private String targetTypeCode;

    @Column(name = "properties_json", columnDefinition = "text")
    private String propertiesJson;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (this.id == null) {
            this.id = UUID.randomUUID();
        }
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getRelationCode() {
        return relationCode;
    }

    public void setRelationCode(String relationCode) {
        this.relationCode = relationCode;
    }

    public UUID getSourceAssetId() {
        return sourceAssetId;
    }

    public void setSourceAssetId(UUID sourceAssetId) {
        this.sourceAssetId = sourceAssetId;
    }

    public UUID getTargetAssetId() {
        return targetAssetId;
    }

    public void setTargetAssetId(UUID targetAssetId) {
        this.targetAssetId = targetAssetId;
    }

    public String getSourceTypeCode() {
        return sourceTypeCode;
    }

    public void setSourceTypeCode(String sourceTypeCode) {
        this.sourceTypeCode = sourceTypeCode;
    }

    public String getTargetTypeCode() {
        return targetTypeCode;
    }

    public void setTargetTypeCode(String targetTypeCode) {
        this.targetTypeCode = targetTypeCode;
    }

    public String getPropertiesJson() {
        return propertiesJson;
    }

    public void setPropertiesJson(String propertiesJson) {
        this.propertiesJson = propertiesJson;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
