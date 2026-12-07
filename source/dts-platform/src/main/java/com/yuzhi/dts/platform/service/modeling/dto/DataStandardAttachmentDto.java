package com.yuzhi.dts.platform.service.modeling.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class DataStandardAttachmentDto {

    private UUID id;
    private String fileName;
    private String contentType;
    private long fileSize;
    private String sha256;
    private String keyVersion;
    private String version;
    private Instant createdDate;
    private String createdBy;
    private UUID standardId;
    private String standardCode;
    private String standardName;
    private String standardDomain;
    private String format;
    private String approvalStatus;
    private UUID supersedesAttachmentId;
    private String changeReason;
    private String submittedBy;
    private Instant submittedAt;
    private String approvedBy;
    private Instant approvedAt;
    private String approvalComment;
    private UUID pendingAttachmentId;
    private String pendingApprovalStatus;
    private String pendingVersion;
    private String pendingSubmittedBy;
    private Integer versionCount;
    private List<DocumentReferencedElementDto> referencedElements;
    private List<DocumentReferencedCodeSetDto> referencedCodeSets;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public long getFileSize() {
        return fileSize;
    }

    public void setFileSize(long fileSize) {
        this.fileSize = fileSize;
    }

    public String getSha256() {
        return sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256;
    }

    public String getKeyVersion() {
        return keyVersion;
    }

    public void setKeyVersion(String keyVersion) {
        this.keyVersion = keyVersion;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public Instant getCreatedDate() {
        return createdDate;
    }

    public void setCreatedDate(Instant createdDate) {
        this.createdDate = createdDate;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
    }

    public UUID getStandardId() {
        return standardId;
    }

    public void setStandardId(UUID standardId) {
        this.standardId = standardId;
    }

    public String getApprovalStatus() {
        return approvalStatus;
    }

    public void setApprovalStatus(String approvalStatus) {
        this.approvalStatus = approvalStatus;
    }

    public UUID getSupersedesAttachmentId() {
        return supersedesAttachmentId;
    }

    public void setSupersedesAttachmentId(UUID supersedesAttachmentId) {
        this.supersedesAttachmentId = supersedesAttachmentId;
    }

    public String getChangeReason() {
        return changeReason;
    }

    public void setChangeReason(String changeReason) {
        this.changeReason = changeReason;
    }

    public String getSubmittedBy() {
        return submittedBy;
    }

    public void setSubmittedBy(String submittedBy) {
        this.submittedBy = submittedBy;
    }

    public Instant getSubmittedAt() {
        return submittedAt;
    }

    public void setSubmittedAt(Instant submittedAt) {
        this.submittedAt = submittedAt;
    }

    public String getApprovedBy() {
        return approvedBy;
    }

    public void setApprovedBy(String approvedBy) {
        this.approvedBy = approvedBy;
    }

    public Instant getApprovedAt() {
        return approvedAt;
    }

    public void setApprovedAt(Instant approvedAt) {
        this.approvedAt = approvedAt;
    }

    public String getApprovalComment() {
        return approvalComment;
    }

    public void setApprovalComment(String approvalComment) {
        this.approvalComment = approvalComment;
    }

    public String getStandardCode() {
        return standardCode;
    }

    public void setStandardCode(String standardCode) {
        this.standardCode = standardCode;
    }

    public String getStandardName() {
        return standardName;
    }

    public void setStandardName(String standardName) {
        this.standardName = standardName;
    }

    public String getStandardDomain() {
        return standardDomain;
    }

    public void setStandardDomain(String standardDomain) {
        this.standardDomain = standardDomain;
    }

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public UUID getPendingAttachmentId() {
        return pendingAttachmentId;
    }

    public void setPendingAttachmentId(UUID pendingAttachmentId) {
        this.pendingAttachmentId = pendingAttachmentId;
    }

    public String getPendingApprovalStatus() {
        return pendingApprovalStatus;
    }

    public void setPendingApprovalStatus(String pendingApprovalStatus) {
        this.pendingApprovalStatus = pendingApprovalStatus;
    }

    public String getPendingVersion() {
        return pendingVersion;
    }

    public void setPendingVersion(String pendingVersion) {
        this.pendingVersion = pendingVersion;
    }

    public String getPendingSubmittedBy() {
        return pendingSubmittedBy;
    }

    public void setPendingSubmittedBy(String pendingSubmittedBy) {
        this.pendingSubmittedBy = pendingSubmittedBy;
    }

    public Integer getVersionCount() {
        return versionCount;
    }

    public void setVersionCount(Integer versionCount) {
        this.versionCount = versionCount;
    }

    public List<DocumentReferencedElementDto> getReferencedElements() {
        return referencedElements;
    }

    public void setReferencedElements(List<DocumentReferencedElementDto> referencedElements) {
        this.referencedElements = referencedElements;
    }

    public List<DocumentReferencedCodeSetDto> getReferencedCodeSets() {
        return referencedCodeSets;
    }

    public void setReferencedCodeSets(List<DocumentReferencedCodeSetDto> referencedCodeSets) {
        this.referencedCodeSets = referencedCodeSets;
    }
}

