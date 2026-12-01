package com.yuzhi.dts.mdm.service;

import com.yuzhi.dts.mdm.config.MdmProperties;
import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard;
import com.yuzhi.dts.mdm.domain.MdmChangeLogEntry;
import com.yuzhi.dts.mdm.domain.MdmOrganization;
import com.yuzhi.dts.mdm.repository.MdmChangeLogRepository;
import com.yuzhi.dts.mdm.repository.MdmOrganizationRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MdmOrganizationService {

    private final MdmOrganizationRepository organizationRepository;
    private final MdmChangeLogRepository changeLogRepository;
    private final MdmProperties properties;
    private final Clock clock;

    public MdmOrganizationService(
        MdmOrganizationRepository organizationRepository,
        MdmChangeLogRepository changeLogRepository,
        MdmProperties properties,
        Clock clock
    ) {
        this.organizationRepository = organizationRepository;
        this.changeLogRepository = changeLogRepository;
        this.properties = properties;
        this.clock = clock;
    }

    public record CreateOrgRequest(
        String deptCode,
        String parentDeptCode,
        String mdmParentCode,
        String deptName,
        String shortName,
        String orgCode,
        String diepId,
        String mdmType,
        String sourceType,
        String maintenanceOwner,
        Boolean enabled,
        String sortOrder,
        String dataLevel,
        String contact,
        String phone,
        String description,
        Boolean enforceLocalPrefix
    ) {}

    public record UpdateOrgRequest(
        String parentDeptCode,
        String mdmParentCode,
        String deptName,
        String shortName,
        String orgCode,
        String diepId,
        String mdmType,
        String maintenanceOwner,
        Boolean enabled,
        String sortOrder,
        String dataLevel,
        String contact,
        String phone,
        String description
    ) {}

    @Transactional(readOnly = true)
    public List<MdmOrganization> list(Boolean enabled, String parentDeptCode, String keyword) {
        return organizationRepository.search(enabled, parentDeptCode, keyword);
    }

    @Transactional(readOnly = true)
    public MdmOrganization getByDeptCode(String deptCode) {
        return organizationRepository
            .findByDeptCodeIgnoreCase(deptCode)
            .orElseThrow(() -> MdmApiException.notFound("ORG_NOT_FOUND", "部门不存在: " + deptCode));
    }

    @Transactional
    public MdmOrganization create(CreateOrgRequest request) {
        if (request == null || isBlank(request.deptName())) {
            throw MdmApiException.badRequest("DEPT_NAME_REQUIRED", "部门名称不能为空");
        }
        String sourceType = MaintenanceAuthorityGuard.normalizeSourceType(
            request.sourceType(),
            MaintenanceAuthorityGuard.SOURCE_LOCAL
        );
        String defaultOwner = MaintenanceAuthorityGuard.SOURCE_MDM.equals(sourceType)
            ? MaintenanceAuthorityGuard.OWNER_MDM
            : MaintenanceAuthorityGuard.OWNER_LOCAL;
        String maintenanceOwner = MaintenanceAuthorityGuard.normalizeOwner(request.maintenanceOwner(), defaultOwner);

        String deptCode;
        if (MaintenanceAuthorityGuard.SOURCE_LOCAL.equals(sourceType)) {
            boolean enforcePrefix = Boolean.TRUE.equals(request.enforceLocalPrefix());
            deptCode = MaintenanceAuthorityGuard.applyLocalPrefixIfRequested(
                request.deptCode(),
                properties.getLocalDeptPrefix(),
                enforcePrefix
            );
        } else {
            deptCode = trimToNull(request.deptCode());
            if (deptCode == null) {
                throw MdmApiException.badRequest("DEPT_CODE_REQUIRED", "MDM 部门编码不能为空");
            }
        }

        if (organizationRepository.findByDeptCodeIgnoreCase(deptCode).isPresent()) {
            throw MdmApiException.conflict("DEPT_CODE_DUPLICATE", "部门编码全局唯一，已存在: " + deptCode);
        }

        String parentDeptCode = resolveCanonicalParent(trimToNull(request.parentDeptCode()), deptCode);
        boolean enabled = request.enabled() == null || request.enabled();
        Instant now = clock.instant();
        MdmOrganization inserted = organizationRepository.insert(
            new MdmOrganization(
                null,
                deptCode,
                parentDeptCode,
                request.mdmParentCode() == null ? null : request.mdmParentCode().trim(),
                request.deptName().trim(),
                trimToNull(request.shortName()),
                trimToNull(request.orgCode()),
                trimToNull(request.diepId()),
                isBlank(request.mdmType()) ? OpenMdmExportService.DEPT_TYPE : request.mdmType().trim(),
                sourceType,
                maintenanceOwner,
                enabled,
                trimToNull(request.sortOrder()),
                trimToNull(request.dataLevel()),
                trimToNull(request.contact()),
                trimToNull(request.phone()),
                trimToNull(request.description()),
                now,
                now
            )
        );
        String changeType = enabled ? MdmChangeLogEntry.CHANGE_UPSERT : MdmChangeLogEntry.CHANGE_DISABLE;
        changeLogRepository.append(MdmChangeLogEntry.ENTITY_DEPT, inserted.deptCode(), changeType, inserted.toStateMap(), now);
        return inserted;
    }

    @Transactional
    public MdmOrganization update(String deptCode, UpdateOrgRequest request) {
        if (request == null) {
            throw MdmApiException.badRequest("PARAM_INVALID", "更新内容不能为空");
        }
        MdmOrganization existing = getByDeptCode(deptCode);
        String nextParent = request.parentDeptCode() != null
            ? resolveCanonicalParent(trimToNull(request.parentDeptCode()), existing.deptCode())
            : existing.parentDeptCode();
        String nextDeptName = request.deptName() != null ? trimToNull(request.deptName()) : existing.deptName();
        if (nextDeptName == null) {
            throw MdmApiException.badRequest("DEPT_NAME_REQUIRED", "部门名称不能为空");
        }
        boolean nextEnabled = request.enabled() != null ? request.enabled() : existing.enabled();
        String nextOwner = request.maintenanceOwner() != null
            ? MaintenanceAuthorityGuard.normalizeOwner(request.maintenanceOwner(), existing.maintenanceOwner())
            : existing.maintenanceOwner();

        Instant now = clock.instant();
        MdmOrganization updated = organizationRepository.update(
            new MdmOrganization(
                existing.id(),
                existing.deptCode(),
                nextParent,
                request.mdmParentCode() != null ? request.mdmParentCode().trim() : existing.mdmParentCode(),
                nextDeptName,
                request.shortName() != null ? trimToNull(request.shortName()) : existing.shortName(),
                request.orgCode() != null ? trimToNull(request.orgCode()) : existing.orgCode(),
                request.diepId() != null ? trimToNull(request.diepId()) : existing.diepId(),
                request.mdmType() != null && !request.mdmType().isBlank() ? request.mdmType().trim() : existing.mdmType(),
                existing.sourceType(),
                nextOwner,
                nextEnabled,
                request.sortOrder() != null ? trimToNull(request.sortOrder()) : existing.sortOrder(),
                request.dataLevel() != null ? trimToNull(request.dataLevel()) : existing.dataLevel(),
                request.contact() != null ? trimToNull(request.contact()) : existing.contact(),
                request.phone() != null ? trimToNull(request.phone()) : existing.phone(),
                request.description() != null ? trimToNull(request.description()) : existing.description(),
                existing.createdAt(),
                now
            )
        );
        String changeType = (!nextEnabled && existing.enabled()) ? MdmChangeLogEntry.CHANGE_DISABLE : MdmChangeLogEntry.CHANGE_UPSERT;
        changeLogRepository.append(MdmChangeLogEntry.ENTITY_DEPT, updated.deptCode(), changeType, updated.toStateMap(), now);
        return updated;
    }

    /** Resolves parentDeptCode to the canonical stored casing when parent exists; blocks self-parenting. */
    private String resolveCanonicalParent(String parentDeptCode, String selfDeptCode) {
        if (parentDeptCode == null) {
            return null;
        }
        if (parentDeptCode.equalsIgnoreCase(selfDeptCode)) {
            throw MdmApiException.badRequest("INVALID_PARENT_DEPT", "部门的上级不能指向自身");
        }
        Optional<MdmOrganization> parent = organizationRepository.findByDeptCodeIgnoreCase(parentDeptCode);
        return parent.map(MdmOrganization::deptCode).orElse(parentDeptCode);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
