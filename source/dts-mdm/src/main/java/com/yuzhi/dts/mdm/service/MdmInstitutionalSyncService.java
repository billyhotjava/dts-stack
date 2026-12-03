package com.yuzhi.dts.mdm.service;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard;
import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard.MdmStatusSignal;
import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard.OrgSyncDecision;
import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard.PersonSyncDecision;
import com.yuzhi.dts.mdm.domain.MdmChangeLogEntry;
import com.yuzhi.dts.mdm.domain.MdmOrganization;
import com.yuzhi.dts.mdm.domain.MdmPerson;
import com.yuzhi.dts.mdm.domain.MdmPersonImportDetail;
import com.yuzhi.dts.mdm.repository.MdmChangeLogRepository;
import com.yuzhi.dts.mdm.repository.MdmOrganizationRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonImportDetailRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Institutional MDM batch push/ingest handler (S3/T01 + S3/T02).
 *
 * <p>Applies organizations first, then persons, records raw import details in
 * {@code mdm_person_import_detail}, strictly enforces {@link MaintenanceAuthorityGuard}, and appends
 * monotonic {@code mdm_change_log} entries atomically.</p>
 */
@Service
public class MdmInstitutionalSyncService {

    private final MdmOrganizationRepository organizationRepository;
    private final MdmPersonRepository personRepository;
    private final MdmPersonImportDetailRepository importDetailRepository;
    private final MdmChangeLogRepository changeLogRepository;
    private final Clock clock;

    public MdmInstitutionalSyncService(
        MdmOrganizationRepository organizationRepository,
        MdmPersonRepository personRepository,
        MdmPersonImportDetailRepository importDetailRepository,
        MdmChangeLogRepository changeLogRepository,
        Clock clock
    ) {
        this.organizationRepository = organizationRepository;
        this.personRepository = personRepository;
        this.importDetailRepository = importDetailRepository;
        this.changeLogRepository = changeLogRepository;
        this.clock = clock;
    }

    public record MdmSyncRequest(String batchId, List<MdmOrgSyncItem> orgs, List<MdmPersonSyncItem> persons) {}

    public record MdmOrgSyncItem(
        String deptCode,
        String parentCode,
        String deptName,
        String shortName,
        String orgCode,
        String diepId,
        String type,
        Object status,
        String sort
    ) {}

    public record MdmPersonSyncItem(
        String userCode,
        String account,
        String userName,
        String deptCode,
        String orgCode,
        String diepId,
        String title,
        String sort,
        String email,
        String phone,
        Object securityLevel,
        Object status,
        Object partnerCodes,
        Map<String, Object> rawAttributes
    ) {}

    public record SyncOutcomeItem(String entityType, String entityCode, String outcome, String reason) {}

    public record MdmSyncReport(
        String batchId,
        int orgsApplied,
        int orgsSkippedProtected,
        int orgsInvalid,
        int personsApplied,
        int personsSkippedProtected,
        int personsInvalid,
        long latestChangeSeq,
        List<SyncOutcomeItem> outcomes
    ) {}

    @Transactional
    public MdmSyncReport syncBatch(MdmSyncRequest request) {
        if (request == null) {
            throw MdmApiException.badRequest("PARAM_INVALID", "同步请求不能为空");
        }
        String batchId = isBlank(request.batchId())
            ? "mdm-sync-" + UUID.randomUUID().toString().substring(0, 8)
            : request.batchId().trim();
        Instant now = clock.instant();
        List<SyncOutcomeItem> outcomes = new ArrayList<>();

        int orgsApplied = 0;
        int orgsSkippedProtected = 0;
        int orgsInvalid = 0;
        if (request.orgs() != null) {
            for (MdmOrgSyncItem item : parentsFirst(request.orgs())) {
                if (item == null || isBlank(item.deptCode()) || isBlank(item.deptName())) {
                    orgsInvalid++;
                    outcomes.add(
                        new SyncOutcomeItem(
                            MdmChangeLogEntry.ENTITY_DEPT,
                            item == null ? "" : text(item.deptCode()),
                            "INVALID",
                            "DEPT_CODE_OR_NAME_MISSING"
                        )
                    );
                    continue;
                }
                String deptCode = item.deptCode().trim();
                MdmOrganization existing = organizationRepository.findByDeptCodeIgnoreCase(deptCode).orElse(null);
                MdmStatusSignal signal = MaintenanceAuthorityGuard.parseMdmStatus(item.status());
                OrgSyncDecision decision = MaintenanceAuthorityGuard.resolveOrgSync(existing, signal);
                if (!decision.canOverwriteFields()) {
                    orgsSkippedProtected++;
                    outcomes.add(new SyncOutcomeItem(MdmChangeLogEntry.ENTITY_DEPT, existing.deptCode(), "SKIPPED_PROTECTED", decision.reason()));
                    continue;
                }

                String rawParent = item.parentCode() == null ? null : item.parentCode().trim();
                String resolvedParent = resolveParentDeptCode(rawParent);
                String mdmParent = rawParent; // "" means MDM top-level, preserved faithfully for Open-MDM export.
                MdmOrganization saved;
                if (existing == null) {
                    saved = organizationRepository.insert(
                        new MdmOrganization(
                            null,
                            deptCode,
                            resolvedParent,
                            mdmParent,
                            item.deptName().trim(),
                            trimToNull(item.shortName()),
                            trimToNull(item.orgCode()),
                            trimToNull(item.diepId()),
                            isBlank(item.type()) ? OpenMdmExportService.DEPT_TYPE : item.type().trim(),
                            decision.nextSourceType(),
                            decision.nextMaintenanceOwner(),
                            decision.nextEnabled(),
                            trimToNull(item.sort()),
                            null,
                            null,
                            null,
                            null,
                            now,
                            now
                        )
                    );
                } else {
                    saved = organizationRepository.update(
                        new MdmOrganization(
                            existing.id(),
                            existing.deptCode(),
                            rawParent != null ? resolvedParent : existing.parentDeptCode(),
                            mdmParent != null ? mdmParent : existing.mdmParentCode(),
                            item.deptName().trim(),
                            item.shortName() != null ? trimToNull(item.shortName()) : existing.shortName(),
                            item.orgCode() != null ? trimToNull(item.orgCode()) : existing.orgCode(),
                            item.diepId() != null ? trimToNull(item.diepId()) : existing.diepId(),
                            !isBlank(item.type()) ? item.type().trim() : existing.mdmType(),
                            decision.nextSourceType(),
                            decision.nextMaintenanceOwner(),
                            decision.nextEnabled(),
                            item.sort() != null ? trimToNull(item.sort()) : existing.sortOrder(),
                            existing.dataLevel(),
                            existing.contact(),
                            existing.phone(),
                            existing.description(),
                            existing.createdAt(),
                            now
                        )
                    );
                }
                String changeType = !saved.enabled() ? MdmChangeLogEntry.CHANGE_DISABLE : MdmChangeLogEntry.CHANGE_UPSERT;
                changeLogRepository.append(MdmChangeLogEntry.ENTITY_DEPT, saved.deptCode(), changeType, saved.toStateMap(), now);
                orgsApplied++;
                outcomes.add(new SyncOutcomeItem(MdmChangeLogEntry.ENTITY_DEPT, saved.deptCode(), "APPLIED", decision.reason()));
            }
        }

        int personsApplied = 0;
        int personsSkippedProtected = 0;
        int personsInvalid = 0;
        if (request.persons() != null) {
            for (MdmPersonSyncItem item : request.persons()) {
                if (item == null || isBlank(item.userCode()) || isBlank(item.userName())) {
                    personsInvalid++;
                    outcomes.add(
                        new SyncOutcomeItem(
                            MdmChangeLogEntry.ENTITY_PERSON,
                            item == null ? "" : text(item.userCode()),
                            "INVALID",
                            "USER_CODE_OR_NAME_MISSING"
                        )
                    );
                    continue;
                }
                String personCode = item.userCode().trim();
                String rawSecurityLevel = item.securityLevel() == null ? null : trimToNull(String.valueOf(item.securityLevel()));
                String partnerCodes = trimToNull(OpenMdmExportService.partnerCodes(item.partnerCodes()));
                String canonicalDeptCode = resolveCanonicalDeptCode(trimToNull(item.deptCode()));

                // Always store institutional raw import detail snapshot (audit & Open-MDM enrichment).
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("userCode", personCode);
                payload.put("userName", item.userName().trim());
                if (canonicalDeptCode != null) payload.put("deptCode", canonicalDeptCode);
                if (item.orgCode() != null) payload.put("orgCode", item.orgCode().trim());
                if (item.diepId() != null) payload.put("diepId", item.diepId().trim());
                if (item.sort() != null) payload.put("sort", item.sort().trim());
                if (rawSecurityLevel != null) payload.put("securityLevel", rawSecurityLevel);
                if (item.status() != null) payload.put("status", item.status());
                if (partnerCodes != null) payload.put("partnerCodes", partnerCodes);

                Map<String, Object> attrs = new LinkedHashMap<>();
                if (item.rawAttributes() != null) {
                    attrs.putAll(item.rawAttributes());
                }
                if (rawSecurityLevel != null) attrs.putIfAbsent("securityLevel", rawSecurityLevel);
                if (item.orgCode() != null) attrs.putIfAbsent("orgCode", item.orgCode().trim());
                if (partnerCodes != null) attrs.putIfAbsent("partnerCodes", partnerCodes);

                importDetailRepository.insert(
                    new MdmPersonImportDetail(
                        null,
                        batchId,
                        personCode,
                        trimToNull(item.diepId()),
                        canonicalDeptCode,
                        trimToNull(item.sort()),
                        rawSecurityLevel,
                        partnerCodes,
                        MaintenanceAuthorityGuard.SOURCE_MDM,
                        payload,
                        attrs,
                        now
                    )
                );

                MdmPerson existing = personRepository.findByPersonCode(personCode).orElse(null);
                MdmStatusSignal signal = MaintenanceAuthorityGuard.parseMdmStatus(item.status());
                PersonSyncDecision decision = MaintenanceAuthorityGuard.resolvePersonSync(existing, signal);
                if (!decision.canOverwriteFields()) {
                    personsSkippedProtected++;
                    outcomes.add(
                        new SyncOutcomeItem(MdmChangeLogEntry.ENTITY_PERSON, existing.personCode(), "SKIPPED_PROTECTED", decision.reason())
                    );
                    continue;
                }

                String normalizedSecLevel = rawSecurityLevel != null
                    ? SecurityLevelCatalog.normalizePersonnelCodeOrDefault(rawSecurityLevel)
                    : (existing != null ? existing.securityLevel() : SecurityLevelCatalog.DEFAULT_PERSONNEL_SECURITY_LEVEL.code());

                String candidateAccount = trimToNull(item.account());
                String resolvedAccount = existing != null ? existing.account() : null;
                if (candidateAccount != null) {
                    Optional<MdmPerson> accountOwner = personRepository.findByAccountIgnoreCase(candidateAccount);
                    if (accountOwner.isEmpty() || (existing != null && accountOwner.get().id().equals(existing.id()))) {
                        resolvedAccount = candidateAccount;
                    }
                }

                MdmPerson saved;
                if (existing == null) {
                    saved = personRepository.insert(
                        new MdmPerson(
                            null,
                            personCode,
                            resolvedAccount,
                            item.userName().trim(),
                            canonicalDeptCode,
                            trimToNull(item.orgCode()),
                            trimToNull(item.diepId()),
                            trimToNull(item.title()),
                            trimToNull(item.sort()),
                            trimToNull(item.email()),
                            trimToNull(item.phone()),
                            normalizedSecLevel,
                            rawSecurityLevel,
                            partnerCodes,
                            decision.nextSourceType(),
                            decision.nextMaintenanceOwner(),
                            decision.nextMdmEnabled(),
                            decision.nextStatus(),
                            now,
                            now
                        )
                    );
                } else {
                    saved = personRepository.update(
                        new MdmPerson(
                            existing.id(),
                            existing.personCode(),
                            resolvedAccount,
                            item.userName().trim(),
                            canonicalDeptCode != null ? canonicalDeptCode : existing.deptCode(),
                            item.orgCode() != null ? trimToNull(item.orgCode()) : existing.orgCode(),
                            item.diepId() != null ? trimToNull(item.diepId()) : existing.diepId(),
                            item.title() != null ? trimToNull(item.title()) : existing.title(),
                            item.sort() != null ? trimToNull(item.sort()) : existing.grade(),
                            item.email() != null ? trimToNull(item.email()) : existing.email(),
                            item.phone() != null ? trimToNull(item.phone()) : existing.phone(),
                            normalizedSecLevel,
                            rawSecurityLevel != null ? rawSecurityLevel : existing.rawMdmSecurityLevel(),
                            partnerCodes != null ? partnerCodes : existing.partnerCodes(),
                            decision.nextSourceType(),
                            decision.nextMaintenanceOwner(),
                            decision.nextMdmEnabled(),
                            decision.nextStatus(),
                            existing.createdAt(),
                            now
                        )
                    );
                }
                String changeType = saved.status() == 0 ? MdmChangeLogEntry.CHANGE_DISABLE : MdmChangeLogEntry.CHANGE_UPSERT;
                changeLogRepository.append(MdmChangeLogEntry.ENTITY_PERSON, saved.personCode(), changeType, saved.toStateMap(), now);
                personsApplied++;
                outcomes.add(new SyncOutcomeItem(MdmChangeLogEntry.ENTITY_PERSON, saved.personCode(), "APPLIED", decision.reason()));
            }
        }

        return new MdmSyncReport(
            batchId,
            orgsApplied,
            orgsSkippedProtected,
            orgsInvalid,
            personsApplied,
            personsSkippedProtected,
            personsInvalid,
            changeLogRepository.latestSeq(),
            outcomes
        );
    }

    private static List<MdmOrgSyncItem> parentsFirst(List<MdmOrgSyncItem> items) {
        Map<String, Integer> firstDepartmentIndex = new HashMap<>();
        for (int index = 0; index < items.size(); index++) {
            MdmOrgSyncItem item = items.get(index);
            if (item != null && !isBlank(item.deptCode()) && !isBlank(item.deptName())) {
                firstDepartmentIndex.putIfAbsent(item.deptCode().trim().toUpperCase(Locale.ROOT), index);
            }
        }

        List<MdmOrgSyncItem> ordered = new ArrayList<>(items.size());
        BitSet visited = new BitSet(items.size());
        ArrayDeque<Integer> ancestors = new ArrayDeque<>();
        for (int index = 0; index < items.size(); index++) {
            Integer current = index;
            // Follow only in-batch dependencies. An iterative walk also handles deep hierarchies.
            while (current != null && !visited.get(current)) {
                visited.set(current);
                ancestors.push(current);
                MdmOrgSyncItem item = items.get(current);
                current = item == null || isBlank(item.parentCode()) ? null
                    : firstDepartmentIndex.get(item.parentCode().trim().toUpperCase(Locale.ROOT));
            }
            while (!ancestors.isEmpty()) {
                ordered.add(items.get(ancestors.pop()));
            }
        }
        return ordered;
    }

    private String resolveParentDeptCode(String rawParent) {
        if (rawParent == null || rawParent.isBlank()) {
            return null;
        }
        return organizationRepository.findByDeptCodeIgnoreCase(rawParent).map(MdmOrganization::deptCode).orElse(rawParent.trim());
    }

    private String resolveCanonicalDeptCode(String deptCode) {
        if (deptCode == null) {
            return null;
        }
        return organizationRepository.findByDeptCodeIgnoreCase(deptCode).map(MdmOrganization::deptCode).orElse(deptCode);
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

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
