package com.yuzhi.dts.platform.service.modeling.dto;

import java.util.UUID;

public class DocumentReferencedElementDto {

    private UUID elementId;
    private String fieldNameCn;
    private String fieldNameEn;
    private String domain;
    private String status;
    private Integer elementVersion;
    private UUID basisAttachmentId;
    private String basisVersion;
    private String currentVersion;
    private boolean outdated;

    public UUID getElementId() {
        return elementId;
    }

    public void setElementId(UUID elementId) {
        this.elementId = elementId;
    }

    public String getFieldNameCn() {
        return fieldNameCn;
    }

    public void setFieldNameCn(String fieldNameCn) {
        this.fieldNameCn = fieldNameCn;
    }

    public String getFieldNameEn() {
        return fieldNameEn;
    }

    public void setFieldNameEn(String fieldNameEn) {
        this.fieldNameEn = fieldNameEn;
    }

    public String getDomain() {
        return domain;
    }

    public void setDomain(String domain) {
        this.domain = domain;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getElementVersion() {
        return elementVersion;
    }

    public void setElementVersion(Integer elementVersion) {
        this.elementVersion = elementVersion;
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
