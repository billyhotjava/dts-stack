package com.yuzhi.dts.platform.service.modeling.dto;

import java.util.UUID;

public class BasisDocumentRefDto {

    private UUID documentStandardId;
    private String documentStandardCode;
    private String documentStandardName;
    private String documentDomain;
    private UUID attachmentId;
    private String fileName;
    private String basisVersion;
    private UUID currentAttachmentId;
    private String currentFileName;
    private String currentVersion;
    private boolean outdated;
    private boolean archived;

    public UUID getDocumentStandardId() {
        return documentStandardId;
    }

    public void setDocumentStandardId(UUID documentStandardId) {
        this.documentStandardId = documentStandardId;
    }

    public String getDocumentStandardCode() {
        return documentStandardCode;
    }

    public void setDocumentStandardCode(String documentStandardCode) {
        this.documentStandardCode = documentStandardCode;
    }

    public String getDocumentStandardName() {
        return documentStandardName;
    }

    public void setDocumentStandardName(String documentStandardName) {
        this.documentStandardName = documentStandardName;
    }

    public String getDocumentDomain() {
        return documentDomain;
    }

    public void setDocumentDomain(String documentDomain) {
        this.documentDomain = documentDomain;
    }

    public UUID getAttachmentId() {
        return attachmentId;
    }

    public void setAttachmentId(UUID attachmentId) {
        this.attachmentId = attachmentId;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getBasisVersion() {
        return basisVersion;
    }

    public void setBasisVersion(String basisVersion) {
        this.basisVersion = basisVersion;
    }

    public UUID getCurrentAttachmentId() {
        return currentAttachmentId;
    }

    public void setCurrentAttachmentId(UUID currentAttachmentId) {
        this.currentAttachmentId = currentAttachmentId;
    }

    public String getCurrentFileName() {
        return currentFileName;
    }

    public void setCurrentFileName(String currentFileName) {
        this.currentFileName = currentFileName;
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

    public boolean isArchived() {
        return archived;
    }

    public void setArchived(boolean archived) {
        this.archived = archived;
    }
}
