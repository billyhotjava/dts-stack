package com.yuzhi.dts.platform.domain.modeling;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
    name = "metadata_standard_basis_document",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uk_ms_basis_doc_target_att",
            columnNames = { "standard_type", "target_standard_id", "basis_attachment_id" }
        )
    }
)
public class MetadataStandardBasisDocument implements Serializable {

    public static final String STANDARD_TYPE_ELEMENT = "ELEMENT";
    public static final String STANDARD_TYPE_CODE_SET = "CODE_SET";

    public static UUID deterministicCodeSetId(String codeTypeId) {
        return UUID.nameUUIDFromBytes(("CODE_SET:" + codeTypeId.trim()).getBytes(StandardCharsets.UTF_8));
    }

    @Id
    @GeneratedValue
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "standard_type", length = 32, nullable = false)
    private String standardType = STANDARD_TYPE_ELEMENT;

    @Column(name = "target_standard_id", columnDefinition = "uuid", nullable = false)
    private UUID targetStandardId;

    @Column(name = "target_standard_key", length = 128)
    private String targetStandardKey;

    @Column(name = "document_standard_id", columnDefinition = "uuid", nullable = false)
    private UUID documentStandardId;

    @Column(name = "basis_attachment_id", columnDefinition = "uuid", nullable = false)
    private UUID basisAttachmentId;

    @Column(name = "basis_version", length = 32)
    private String basisVersion;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_date", nullable = false)
    private Instant createdDate = Instant.now();

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getStandardType() {
        return standardType;
    }

    public void setStandardType(String standardType) {
        this.standardType = standardType;
    }

    public UUID getTargetStandardId() {
        return targetStandardId;
    }

    public void setTargetStandardId(UUID targetStandardId) {
        this.targetStandardId = targetStandardId;
    }

    public String getTargetStandardKey() {
        return targetStandardKey;
    }

    public void setTargetStandardKey(String targetStandardKey) {
        this.targetStandardKey = targetStandardKey;
    }

    public UUID getDocumentStandardId() {
        return documentStandardId;
    }

    public void setDocumentStandardId(UUID documentStandardId) {
        this.documentStandardId = documentStandardId;
    }

    public UUID getBasisAttachmentId() {
        return basisAttachmentId;
    }

    public void setBasisAttachmentId(UUID basisAttachmentId) {
        this.basisAttachmentId = basisAttachmentId;
    }

    public String getBasisVersion() {
        return basisVersion;
    }

    public void setBasisVersion(String basisVersion) {
        this.basisVersion = basisVersion;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
    }

    public Instant getCreatedDate() {
        return createdDate;
    }

    public void setCreatedDate(Instant createdDate) {
        this.createdDate = createdDate;
    }
}
