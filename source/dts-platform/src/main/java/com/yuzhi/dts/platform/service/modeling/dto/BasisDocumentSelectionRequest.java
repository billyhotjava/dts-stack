package com.yuzhi.dts.platform.service.modeling.dto;

import java.util.UUID;

public class BasisDocumentSelectionRequest {

    private UUID attachmentId;
    private UUID documentStandardId;
    private String basisVersion;

    public UUID getAttachmentId() {
        return attachmentId;
    }

    public void setAttachmentId(UUID attachmentId) {
        this.attachmentId = attachmentId;
    }

    public UUID getDocumentStandardId() {
        return documentStandardId;
    }

    public void setDocumentStandardId(UUID documentStandardId) {
        this.documentStandardId = documentStandardId;
    }

    public String getBasisVersion() {
        return basisVersion;
    }

    public void setBasisVersion(String basisVersion) {
        this.basisVersion = basisVersion;
    }
}
