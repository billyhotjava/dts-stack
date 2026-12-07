package com.yuzhi.dts.platform.repository.modeling;

import java.time.Instant;
import java.util.UUID;

/**
 * Lightweight attachment metadata projection avoiding loading encrypted binary blobs ({@code cipher_blob}/{@code iv}).
 */
public interface DataStandardAttachmentSummaryProjection {
    UUID getId();
    UUID getStandardId();
    String getStandardCode();
    String getStandardName();
    String getStandardDomain();
    String getVersion();
    String getFileName();
    String getContentType();
    long getFileSize();
    String getSha256();
    String getKeyVersion();
    Instant getCreatedDate();
    String getCreatedBy();
    String getApprovalStatus();
    UUID getSupersedesAttachmentId();
    String getChangeReason();
    String getSubmittedBy();
    Instant getSubmittedAt();
    String getApprovedBy();
    Instant getApprovedAt();
    String getApprovalComment();
}
