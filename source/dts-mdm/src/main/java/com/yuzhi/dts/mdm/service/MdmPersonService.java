package com.yuzhi.dts.mdm.service;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard;
import com.yuzhi.dts.mdm.domain.MdmChangeLogEntry;
import com.yuzhi.dts.mdm.domain.MdmOrganization;
import com.yuzhi.dts.mdm.domain.MdmPerson;
import com.yuzhi.dts.mdm.repository.MdmChangeLogRepository;
import com.yuzhi.dts.mdm.repository.MdmOrganizationRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MdmPersonService {

    private final MdmPersonRepository personRepository;
    private final MdmOrganizationRepository organizationRepository;
    private final MdmChangeLogRepository changeLogRepository;
    private final Clock clock;

    public MdmPersonService(
        MdmPersonRepository personRepository,
        MdmOrganizationRepository organizationRepository,
        MdmChangeLogRepository changeLogRepository,
        Clock clock
    ) {
        this.personRepository = personRepository;
        this.organizationRepository = organizationRepository;
        this.changeLogRepository = changeLogRepository;
        this.clock = clock;
    }

    public record CreatePersonRequest(
        String personCode,
        String account,
        String fullName,
        String deptCode,
        String orgCode,
        String diepId,
        String title,
        String grade,
        String email,
        String phone,
        String securityLevel,
        String rawMdmSecurityLevel,
        String partnerCodes,
        String sourceType,
        String maintenanceOwner,
        Integer mdmEnabled,
        Integer status
    ) {}

    public record UpdatePersonRequest(
        String account,
        Boolean clearAccount,
        String fullName,
        String deptCode,
        String orgCode,
        String diepId,
        String title,
        String grade,
        String email,
        String phone,
        String securityLevel,
        String rawMdmSecurityLevel,
        String partnerCodes,
        String maintenanceOwner,
        Integer mdmEnabled,
        Integer status
    ) {}

    public record UpdatePersonDepartmentRequest(String account, String personCode, String deptCode) {}

    @Transactional(readOnly = true)
    public List<MdmPerson> list(String deptCode, Integer status, String account, String keyword) {
        return personRepository.search(deptCode, status, account, keyword);
    }

    @Transactional(readOnly = true)
    public MdmPerson getByPersonCode(String personCode) {
        return personRepository
            .findByPersonCode(personCode)
            .orElseThrow(() -> MdmApiException.notFound("PERSON_NOT_FOUND", "人员不存在: " + personCode));
    }

    @Transactional
    public MdmPerson create(CreatePersonRequest request) {
        if (request == null) {
            throw MdmApiException.badRequest("PARAM_INVALID", "请求体不能为空");
        }
        String personCode = trimToNull(request.personCode());
        if (personCode == null) {
            throw MdmApiException.badRequest("PERSON_CODE_REQUIRED", "人员编码 personCode 不能为空");
        }
        String fullName = trimToNull(request.fullName());
        if (fullName == null) {
            throw MdmApiException.badRequest("FULL_NAME_REQUIRED", "人员姓名不能为空");
        }
        if (personRepository.findByPersonCode(personCode).isPresent()) {
            throw MdmApiException.conflict("PERSON_CODE_DUPLICATE", "人员编码已存在: " + personCode);
        }

        String account = trimToNull(request.account());
        if (account != null && personRepository.findByAccountIgnoreCase(account).isPresent()) {
            throw MdmApiException.conflict("ACCOUNT_DUPLICATE", "关联登录账号已绑定其他人员: " + account);
        }

        String canonicalDeptCode = resolveCanonicalDeptCode(trimToNull(request.deptCode()), true);
        String sourceType = MaintenanceAuthorityGuard.normalizeSourceType(
            request.sourceType(),
            MaintenanceAuthorityGuard.SOURCE_LOCAL
        );
        String defaultOwner = MaintenanceAuthorityGuard.SOURCE_MDM.equals(sourceType)
            ? MaintenanceAuthorityGuard.OWNER_MDM
            : MaintenanceAuthorityGuard.OWNER_LOCAL;
        String maintenanceOwner = MaintenanceAuthorityGuard.normalizeOwner(request.maintenanceOwner(), defaultOwner);
        int mdmEnabled = normalizeBinaryFlag(request.mdmEnabled(), 1);
        int status = normalizeBinaryFlag(request.status(), 1);
        String securityLevel = SecurityLevelCatalog.normalizePersonnelCodeOrDefault(request.securityLevel());

        Instant now = clock.instant();
        MdmPerson inserted = personRepository.insert(
            new MdmPerson(
                null,
                personCode,
                account,
                fullName,
                canonicalDeptCode,
                trimToNull(request.orgCode()),
                trimToNull(request.diepId()),
                trimToNull(request.title()),
                trimToNull(request.grade()),
                trimToNull(request.email()),
                trimToNull(request.phone()),
                securityLevel,
                trimToNull(request.rawMdmSecurityLevel()),
                trimToNull(request.partnerCodes()),
                sourceType,
                maintenanceOwner,
                mdmEnabled,
                status,
                now,
                now
            )
        );
        String changeType = status == 0 ? MdmChangeLogEntry.CHANGE_DISABLE : MdmChangeLogEntry.CHANGE_UPSERT;
        changeLogRepository.append(MdmChangeLogEntry.ENTITY_PERSON, inserted.personCode(), changeType, inserted.toStateMap(), now);
        return inserted;
    }

    @Transactional
    public MdmPerson update(String personCode, UpdatePersonRequest request) {
        if (request == null) {
            throw MdmApiException.badRequest("PARAM_INVALID", "更新内容不能为空");
        }
        MdmPerson existing = getByPersonCode(personCode);

        String nextAccount = existing.account();
        if (Boolean.TRUE.equals(request.clearAccount())) {
            nextAccount = null;
        } else if (request.account() != null) {
            nextAccount = trimToNull(request.account());
        }
        if (nextAccount != null) {
            Optional<MdmPerson> ownerOfAccount = personRepository.findByAccountIgnoreCase(nextAccount);
            if (ownerOfAccount.isPresent() && !ownerOfAccount.get().id().equals(existing.id())) {
                throw MdmApiException.conflict("ACCOUNT_DUPLICATE", "关联登录账号已绑定其他人员: " + nextAccount);
            }
        }

        String nextFullName = request.fullName() != null ? trimToNull(request.fullName()) : existing.fullName();
        if (nextFullName == null) {
            throw MdmApiException.badRequest("FULL_NAME_REQUIRED", "人员姓名不能为空");
        }
        String nextDeptCode = request.deptCode() != null
            ? resolveCanonicalDeptCode(trimToNull(request.deptCode()), true)
            : existing.deptCode();
        String nextSecurityLevel = request.securityLevel() != null
            ? SecurityLevelCatalog.normalizePersonnelCodeOrDefault(request.securityLevel())
            : existing.securityLevel();
        String nextOwner = request.maintenanceOwner() != null
            ? MaintenanceAuthorityGuard.normalizeOwner(request.maintenanceOwner(), existing.maintenanceOwner())
            : existing.maintenanceOwner();
        int nextMdmEnabled = request.mdmEnabled() != null
            ? normalizeBinaryFlag(request.mdmEnabled(), existing.mdmEnabled())
            : existing.mdmEnabled();
        int nextStatus = request.status() != null
            ? normalizeBinaryFlag(request.status(), existing.status())
            : existing.status();

        Instant now = clock.instant();
        MdmPerson updated = personRepository.update(
            new MdmPerson(
                existing.id(),
                existing.personCode(),
                nextAccount,
                nextFullName,
                nextDeptCode,
                request.orgCode() != null ? trimToNull(request.orgCode()) : existing.orgCode(),
                request.diepId() != null ? trimToNull(request.diepId()) : existing.diepId(),
                request.title() != null ? trimToNull(request.title()) : existing.title(),
                request.grade() != null ? trimToNull(request.grade()) : existing.grade(),
                request.email() != null ? trimToNull(request.email()) : existing.email(),
                request.phone() != null ? trimToNull(request.phone()) : existing.phone(),
                nextSecurityLevel,
                request.rawMdmSecurityLevel() != null ? trimToNull(request.rawMdmSecurityLevel()) : existing.rawMdmSecurityLevel(),
                request.partnerCodes() != null ? trimToNull(request.partnerCodes()) : existing.partnerCodes(),
                existing.sourceType(),
                nextOwner,
                nextMdmEnabled,
                nextStatus,
                existing.createdAt(),
                now
            )
        );
        String changeType = (nextStatus == 0 && existing.status() == 1) ? MdmChangeLogEntry.CHANGE_DISABLE : MdmChangeLogEntry.CHANGE_UPSERT;
        changeLogRepository.append(MdmChangeLogEntry.ENTITY_PERSON, updated.personCode(), changeType, updated.toStateMap(), now);
        return updated;
    }

    /**
     * Authoritative person department update entry point (F6/S3-S4) supporting lookup by
     * {@code personCode} or fallback by {@code account} (case-insensitive) while enforcing
     * {@link MaintenanceAuthorityGuard} ownership rules.
     */
    @Transactional
    public MdmPerson updateDepartment(UpdatePersonDepartmentRequest request) {
        if (request == null) {
            throw MdmApiException.badRequest("PARAM_INVALID", "调部门请求不能为空");
        }
        String deptCode = trimToNull(request.deptCode());
        if (deptCode == null) {
            throw MdmApiException.badRequest("DEPT_CODE_REQUIRED", "目标部门编码不能为空");
        }
        String personCode = trimToNull(request.personCode());
        String account = trimToNull(request.account());
        if (personCode == null && account == null) {
            throw MdmApiException.badRequest("PERSON_IDENTIFIER_REQUIRED", "人员编码或账号至少提供一项");
        }

        Optional<MdmPerson> found = personCode != null ? personRepository.findByPersonCode(personCode) : Optional.empty();
        if (found.isEmpty() && account != null) {
            found = personRepository.findByAccountIgnoreCase(account);
        }
        MdmPerson existing = found.orElseThrow(() ->
            MdmApiException.notFound("PERSON_NOT_FOUND", "人员不存在: " + (personCode != null ? personCode : account))
        );

        String canonicalDeptCode = resolveCanonicalDeptCode(deptCode, true);
        if (canonicalDeptCode.equalsIgnoreCase(existing.deptCode())) {
            return existing;
        }
        if (
            MaintenanceAuthorityGuard.OWNER_MDM.equalsIgnoreCase(existing.maintenanceOwner()) &&
            existing.mdmEnabled() == 1
        ) {
            throw MdmApiException.conflict(
                "PERSON_DEPT_MANAGED_BY_MDM",
                "该人员由 MDM 主数据维护且处于院级启用状态，禁止手工修改所属部门"
            );
        }

        Instant now = clock.instant();
        MdmPerson updated = personRepository.update(
            new MdmPerson(
                existing.id(),
                existing.personCode(),
                existing.account(),
                existing.fullName(),
                canonicalDeptCode,
                existing.orgCode(),
                existing.diepId(),
                existing.title(),
                existing.grade(),
                existing.email(),
                existing.phone(),
                existing.securityLevel(),
                existing.rawMdmSecurityLevel(),
                existing.partnerCodes(),
                existing.sourceType(),
                existing.maintenanceOwner(),
                existing.mdmEnabled(),
                existing.status(),
                existing.createdAt(),
                now
            )
        );
        changeLogRepository.append(
            MdmChangeLogEntry.ENTITY_PERSON,
            updated.personCode(),
            MdmChangeLogEntry.CHANGE_UPSERT,
            updated.toStateMap(),
            now
        );
        return updated;
    }

    /** Canonicalizes deptCode casing against {@code mdm_organization}; rejects unknown dept when strict. */
    String resolveCanonicalDeptCode(String deptCode, boolean strict) {
        if (deptCode == null) {
            return null;
        }
        Optional<MdmOrganization> org = organizationRepository.findByDeptCodeIgnoreCase(deptCode);
        if (org.isPresent()) {
            return org.get().deptCode();
        }
        if (strict) {
            throw MdmApiException.badRequest("DEPT_NOT_FOUND", "所属部门编码不存在: " + deptCode);
        }
        return deptCode;
    }

    private static int normalizeBinaryFlag(Integer raw, int defaultVal) {
        if (raw == null) {
            return defaultVal;
        }
        return raw == 0 ? 0 : 1;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
