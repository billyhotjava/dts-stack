package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomainAccessPolicy;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomainLifecycleStatus;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDomainRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;
import tech.jhipster.web.rest.errors.ProblemDetailWithCause.ProblemDetailWithCauseBuilder;

@Service
public class CatalogDomainCommandService {

    private final CatalogDomainRepository domainRepository;
    private final CatalogDatasetRepository datasetRepository;
    private final AuditService auditService;
    private final CatalogDomainVisibilityService visibilityService;
    private final ArchitectureDictionaryWriteGuard writeGuard;

    public CatalogDomainCommandService(
        CatalogDomainRepository domainRepository,
        CatalogDatasetRepository datasetRepository,
        AuditService auditService,
        CatalogDomainVisibilityService visibilityService,
        ArchitectureDictionaryWriteGuard writeGuard
    ) {
        this.domainRepository = domainRepository;
        this.datasetRepository = datasetRepository;
        this.auditService = auditService;
        this.visibilityService = visibilityService;
        this.writeGuard = writeGuard;
    }

    @Transactional
    public CatalogDomain create(CatalogDomain domain) {
        writeGuard.requireWriteAccess();
        if (domain.getId() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "New catalog domain must not include id");
        }
        if (domain.getLifecycleStatus() == null) {
            domain.setLifecycleStatus(CatalogDomainLifecycleStatus.ACTIVE);
        }
        if (domain.getAccessPolicy() == null) {
            domain.setAccessPolicy(CatalogDomainAccessPolicy.PUBLIC);
        }
        domain.setParent(resolveVisibleParent(domain.getParent()));
        String code = normalizedCode(domain.getCode());
        if (code != null) {
            domainRepository.lockDomainCodeWrites();
            requireAvailableCode(code, null);
        }
        domain.setCode(code);
        CatalogDomain saved = domainRepository.save(domain);
        requireMaintainAccess(saved);
        auditService.auditActionStrict("CATALOG_DOMAIN_CREATE", AuditStage.SUCCESS, saved.getId().toString(), null);
        return saved;
    }

    @Transactional
    public CatalogDomain update(UUID id, CatalogDomain patch, boolean fillMissingCode) {
        writeGuard.requireWriteAccess();
        // Take the lock before reading the current code so concurrent fills cannot both see it as missing.
        domainRepository.lockDomainCodeWrites();
        CatalogDomain existing = domainRepository.findById(id).orElseThrow();
        boolean restrictedBeforeUpdate = existing.getAccessPolicy() == CatalogDomainAccessPolicy.RESTRICTED;
        if (restrictedBeforeUpdate) {
            requireMaintainAccess(existing);
        }
        CatalogDomain resolvedParent = resolveVisibleParent(patch.getParent());
        String previousCode = normalizedCode(existing.getCode());
        String code = normalizedCode(patch.getCode());
        if (fillMissingCode && previousCode != null) {
            throw codeConflict("CATALOG_DOMAIN_CODE_ALREADY_SET", "数据域编码已设置，请刷新后再编辑");
        }
        if (fillMissingCode && code == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写数据域编码");
        }
        if (code != null && !code.equals(previousCode)) {
            requireAvailableCode(code, id);
        }
        CatalogDomain existingParent = existing.getParent();
        if (
            fillMissingCode &&
            resolvedParent == null &&
            existingParent != null &&
            visibilityService.findVisibleById(existingParent.getId()).isEmpty()
        ) {
            // The editor cannot submit a parent it cannot see.
            resolvedParent = existingParent;
        }
        existing.setName(patch.getName());
        existing.setCode(code);
        existing.setOwner(patch.getOwner());
        existing.setDescription(patch.getDescription());
        if (patch.getLifecycleStatus() != null) {
            existing.setLifecycleStatus(patch.getLifecycleStatus());
        }
        if (patch.getAccessPolicy() != null) {
            existing.setAccessPolicy(patch.getAccessPolicy());
        }
        existing.setParent(resolvedParent);
        if (!restrictedBeforeUpdate) {
            requireMaintainAccess(existing);
        }
        CatalogDomain saved = domainRepository.save(existing);
        auditService.auditActionStrict("CATALOG_DOMAIN_UPDATE", AuditStage.SUCCESS, id.toString(), null);
        return saved;
    }

    private static String normalizedCode(String code) {
        return code == null || code.isBlank() ? null : code.strip();
    }

    private void requireAvailableCode(String code, UUID id) {
        if (domainRepository.findIdsByNormalizedCode(code).stream().anyMatch(existingId -> !existingId.equals(id))) {
            throw codeConflict("CATALOG_DOMAIN_CODE_CONFLICT", "数据域编码已存在，请使用其他编码");
        }
    }

    private static ErrorResponseException codeConflict(String code, String detail) {
        return new ErrorResponseException(
            HttpStatus.CONFLICT,
            ProblemDetailWithCauseBuilder.instance()
                .withStatus(HttpStatus.CONFLICT.value())
                .withDetail(detail)
                .withProperty("code", code)
                .build(),
            null
        );
    }

    @Transactional
    public void delete(UUID id) {
        writeGuard.requireWriteAccess();
        CatalogDomain domain = domainRepository.findByIdForDeletion(id).orElseThrow();
        requireMaintainAccess(domain);
        if (domainRepository.existsByParentId(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Catalog domain has child domains and cannot be deleted");
        }
        long datasets = datasetRepository.countByDomain(domain);
        if (datasets > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该数据域仍关联 " + datasets + " 个数据集，请先调整资产归属后再删除");
        }
        domainRepository.deleteById(id);
        auditService.auditActionStrict("CATALOG_DOMAIN_DELETE", AuditStage.SUCCESS, id.toString(), null);
    }

    @Transactional
    public CatalogDomain move(UUID id, Object newParentId) {
        writeGuard.requireWriteAccess();
        domainRepository.lockDomainCodeWrites();
        CatalogDomain domain = domainRepository.findById(id).orElseThrow();
        requireMaintainAccess(domain);
        if (newParentId == null || String.valueOf(newParentId).isBlank()) {
            domain.setParent(null);
        } else {
            UUID parentId;
            try {
                parentId = UUID.fromString(String.valueOf(newParentId));
            } catch (IllegalArgumentException exception) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid catalog domain parent", exception);
            }
            domain.setParent(resolveVisibleParent(parentId));
        }
        CatalogDomain saved = domainRepository.save(domain);
        auditService.auditActionStrict("CATALOG_DOMAIN_MOVE", AuditStage.SUCCESS, id.toString(), null);
        return saved;
    }

    private CatalogDomain resolveVisibleParent(CatalogDomain parent) {
        return parent == null || parent.getId() == null ? null : resolveVisibleParent(parent.getId());
    }

    private CatalogDomain resolveVisibleParent(UUID parentId) {
        return visibilityService
            .findVisibleById(parentId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Catalog domain parent not found"));
    }

    private void requireMaintainAccess(CatalogDomain domain) {
        if (domain.getAccessPolicy() == CatalogDomainAccessPolicy.RESTRICTED && !visibilityService.canMaintain(domain)) {
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "Restricted catalog domain requires EDIT or MANAGE access"
            );
        }
    }
}
