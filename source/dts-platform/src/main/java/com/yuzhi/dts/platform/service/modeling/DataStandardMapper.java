package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardAttachment;
import com.yuzhi.dts.platform.domain.modeling.DataStandardVersion;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentSummaryProjection;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardAttachmentDto;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardDto;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardVersionDto;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

final class DataStandardMapper {

    private DataStandardMapper() {}

    static DataStandardDto toDto(DataStandard entity) {
        DataStandardDto dto = new DataStandardDto();
        dto.setId(entity.getId());
        dto.setCode(entity.getCode());
        dto.setName(entity.getName());
        dto.setDomain(entity.getDomain());
        dto.setScope(entity.getScope());
        dto.setStatus(entity.getStatus());
        dto.setSecurityLevel(entity.getSecurityLevel());
        dto.setOwner(entity.getOwner());
        dto.setTags(splitTags(entity.getTags()));
        dto.setCurrentVersion(entity.getCurrentVersion());
        dto.setVersionNotes(entity.getVersionNotes());
        dto.setDescription(entity.getDescription());
        dto.setDataType(entity.getDataType());
        dto.setNullable(entity.getNullable());
        dto.setCodeSet(entity.getCodeSet());
        dto.setReviewCycle(entity.getReviewCycle());
        dto.setLastReviewAt(entity.getLastReviewAt());
        dto.setCreatedDate(entity.getCreatedDate());
        dto.setCreatedBy(entity.getCreatedBy());
        dto.setLastModifiedDate(entity.getLastModifiedDate());
        dto.setLastModifiedBy(entity.getLastModifiedBy());
        return dto;
    }

    static DataStandardVersionDto toDto(DataStandardVersion entity) {
        DataStandardVersionDto dto = new DataStandardVersionDto();
        dto.setId(entity.getId());
        dto.setVersion(entity.getVersion());
        dto.setStatus(entity.getStatus());
        dto.setChangeSummary(entity.getChangeSummary());
        dto.setSnapshotJson(entity.getSnapshotJson());
        dto.setReleasedAt(entity.getReleasedAt());
        dto.setCreatedDate(entity.getCreatedDate());
        dto.setCreatedBy(entity.getCreatedBy());
        return dto;
    }

    static DataStandardAttachmentDto toDto(DataStandardAttachment entity) {
        DataStandardAttachmentDto dto = new DataStandardAttachmentDto();
        dto.setId(entity.getId());
        if (entity.getStandard() != null) {
            dto.setStandardId(entity.getStandard().getId());
            dto.setStandardCode(entity.getStandard().getCode());
            dto.setStandardName(entity.getStandard().getName());
            dto.setStandardDomain(entity.getStandard().getDomain());
        }
        dto.setFileName(entity.getFileName());
        dto.setFormat(extractFormat(entity.getFileName()));
        dto.setContentType(entity.getContentType());
        dto.setFileSize(entity.getFileSize());
        dto.setSha256(entity.getSha256());
        dto.setKeyVersion(entity.getKeyVersion());
        dto.setVersion(entity.getVersion());
        dto.setCreatedDate(entity.getCreatedDate());
        dto.setCreatedBy(entity.getCreatedBy());
        dto.setApprovalStatus(entity.getApprovalStatus());
        dto.setSupersedesAttachmentId(entity.getSupersedesAttachmentId());
        dto.setChangeReason(entity.getChangeReason());
        dto.setSubmittedBy(entity.getSubmittedBy());
        dto.setSubmittedAt(entity.getSubmittedAt());
        dto.setApprovedBy(entity.getApprovedBy());
        dto.setApprovedAt(entity.getApprovedAt());
        dto.setApprovalComment(entity.getApprovalComment());
        return dto;
    }

    static DataStandardAttachmentDto toDto(DataStandardAttachmentSummaryProjection row) {
        DataStandardAttachmentDto dto = new DataStandardAttachmentDto();
        dto.setId(row.getId());
        dto.setStandardId(row.getStandardId());
        dto.setStandardCode(row.getStandardCode());
        dto.setStandardName(row.getStandardName());
        dto.setStandardDomain(row.getStandardDomain());
        dto.setFileName(row.getFileName());
        dto.setFormat(extractFormat(row.getFileName()));
        dto.setContentType(row.getContentType());
        dto.setFileSize(row.getFileSize());
        dto.setSha256(row.getSha256());
        dto.setKeyVersion(row.getKeyVersion());
        dto.setVersion(row.getVersion());
        dto.setCreatedDate(row.getCreatedDate());
        dto.setCreatedBy(row.getCreatedBy());
        dto.setApprovalStatus(row.getApprovalStatus());
        dto.setSupersedesAttachmentId(row.getSupersedesAttachmentId());
        dto.setChangeReason(row.getChangeReason());
        dto.setSubmittedBy(row.getSubmittedBy());
        dto.setSubmittedAt(row.getSubmittedAt());
        dto.setApprovedBy(row.getApprovedBy());
        dto.setApprovedAt(row.getApprovedAt());
        dto.setApprovalComment(row.getApprovalComment());
        return dto;
    }

    static String extractFormat(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).trim().toUpperCase(Locale.ROOT);
    }

    static String joinTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return null;
        }
        return tags
            .stream()
            .filter(Objects::nonNull)
            .map(tag -> tag.trim().toLowerCase(Locale.ROOT))
            .filter(tag -> !tag.isBlank())
            .distinct()
            .collect(Collectors.joining(","));
    }

    static List<String> splitTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return Collections.emptyList();
        }
        return Arrays
            .stream(raw.split(","))
            .map(String::trim)
            .filter(tag -> !tag.isBlank())
            .collect(Collectors.toList());
    }
}
