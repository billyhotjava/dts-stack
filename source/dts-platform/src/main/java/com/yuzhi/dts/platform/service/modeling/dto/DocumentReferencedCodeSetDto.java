package com.yuzhi.dts.platform.service.modeling.dto;

import java.util.UUID;

/**
 * Reverse reference summary of a Public Reference Code Set ({@code std_code_directory})
 * that cites a Standard Document Attachment as its normative basis.
 */
public class DocumentReferencedCodeSetDto {

    private String codeTypeId;
    private String codeTypeCode;
    private String codeTypeName;
    private String bizCatalog;
    private Integer status;
    private String version;
    private UUID basisAttachmentId;
    private String basisVersion;
    private String currentVersion;
    private boolean outdated;

    public String getCodeTypeId() {
        return codeTypeId;
    }

    public void setCodeTypeId(String codeTypeId) {
        this.codeTypeId = codeTypeId;
    }

    public String getCodeTypeCode() {
        return codeTypeCode;
    }

    public void setCodeTypeCode(String codeTypeCode) {
        this.codeTypeCode = codeTypeCode;
    }

    public String getCodeTypeName() {
        return codeTypeName;
    }

    public void setCodeTypeName(String codeTypeName) {
        this.codeTypeName = codeTypeName;
    }

    public String getBizCatalog() {
        return bizCatalog;
    }

    public void setBizCatalog(String bizCatalog) {
        this.bizCatalog = bizCatalog;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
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

    public String getCurrentVersion() {
        return currentVersion;
    }

    public void setCurrentVersion(String currentVersion) {
        this.currentVersion = currentVersion;
    }

    public boolean isOutdated() {
        return outdated;
    }

    public void setOutdated(boolean outdated) {
        this.outdated = outdated;
    }
}
