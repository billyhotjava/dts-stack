package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandardVersion;
import com.yuzhi.dts.platform.service.modeling.dto.MetadataStandardDto;
import com.yuzhi.dts.platform.service.modeling.dto.MetadataStandardVersionDto;
import java.util.Objects;

final class MetadataStandardMapper {

    private MetadataStandardMapper() {}

    static MetadataStandardDto toDto(MetadataStandard entity) {
        MetadataStandardDto dto = new MetadataStandardDto();
        dto.setId(entity.getId());
        dto.setFieldNameCn(entity.getFieldNameCn());
        dto.setFieldNameEn(entity.getFieldNameEn());
        dto.setDataType(entity.getDataType());
        dto.setDataLength(entity.getDataLength());
        dto.setDataPrecision(entity.getDataPrecision());
        dto.setDataScale(entity.getDataScale());
        dto.setNullable(entity.getNullable());
        dto.setDomain(entity.getDomain());
        dto.setDescription(entity.getDescription());
        dto.setSourceSystem(entity.getSourceSystem());
        dto.setCodeSet(entity.getCodeSet());
        dto.setDefaultValue(entity.getDefaultValue());
        dto.setIsPk(entity.getIsPk());
        dto.setSecurityLevel(entity.getSecurityLevel());
        dto.setVersion(entity.getVersion());
        dto.setStatus(Objects.requireNonNullElse(entity.getStatus(), DataStandardStatus.DRAFT));
        dto.setPublishedAt(entity.getPublishedAt());
        dto.setPublishedBy(entity.getPublishedBy());
        dto.setDeprecatedAt(entity.getDeprecatedAt());
        dto.setDeprecatedBy(entity.getDeprecatedBy());
        dto.setArchivedAt(entity.getArchivedAt());
        dto.setArchivedBy(entity.getArchivedBy());
        dto.setStatusReason(entity.getStatusReason());
        dto.setCreatedDate(entity.getCreatedDate());
        dto.setLastModifiedDate(entity.getLastModifiedDate());
        return dto;
    }

    static MetadataStandardVersionDto toVersionDto(MetadataStandardVersion entity) {
        MetadataStandardVersionDto dto = new MetadataStandardVersionDto();
        dto.setId(entity.getId());
        dto.setStandardId(entity.getStandardId());
        dto.setVersion(entity.getVersion());
        dto.setStatus(Objects.requireNonNullElse(entity.getStatus(), DataStandardStatus.DRAFT));
        dto.setActionType(entity.getActionType());
        dto.setChangeSummary(entity.getChangeSummary());
        dto.setFieldNameCn(entity.getFieldNameCn());
        dto.setFieldNameEn(entity.getFieldNameEn());
        dto.setDataType(entity.getDataType());
        dto.setDataLength(entity.getDataLength());
        dto.setDataPrecision(entity.getDataPrecision());
        dto.setDataScale(entity.getDataScale());
        dto.setNullable(entity.getNullable());
        dto.setDomain(entity.getDomain());
        dto.setDescription(entity.getDescription());
        dto.setSourceSystem(entity.getSourceSystem());
        dto.setCodeSet(entity.getCodeSet());
        dto.setDefaultValue(entity.getDefaultValue());
        dto.setIsPk(entity.getIsPk());
        dto.setSecurityLevel(entity.getSecurityLevel());
        dto.setSnapshotBy(entity.getSnapshotBy());
        dto.setSnapshotAt(entity.getSnapshotAt());
        return dto;
    }
}
