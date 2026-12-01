package com.yuzhi.dts.mdm.service;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.mdm.domain.MaintenanceAuthorityGuard;
import com.yuzhi.dts.mdm.domain.MdmChangeLogEntry;
import com.yuzhi.dts.mdm.domain.MdmMigrationRowLog;
import com.yuzhi.dts.mdm.domain.MdmOrganization;
import com.yuzhi.dts.mdm.domain.MdmPerson;
import com.yuzhi.dts.mdm.domain.MdmPersonImportDetail;
import com.yuzhi.dts.mdm.repository.MdmChangeLogRepository;
import com.yuzhi.dts.mdm.repository.MdmMigrationRowLogRepository;
import com.yuzhi.dts.mdm.repository.MdmOrganizationRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonImportDetailRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stock migration from {@code dts_admin} into {@code dts_mdm}, field-level reconciliation, and safe
 * row-level rollback (S5/T01).
 *
 * <p>Rollback inspects every migrated row individually: rows unmodified since migration are reverted
 * (deleted if inserted, or restored to {@code original_state_json} if updated), whereas rows modified
 * by business afterward are left untouched and explicitly reported as {@code SKIPPED_MODIFIED}.</p>
 */
@Service
public class MdmStockMigrationService {

    private final MdmOrganizationRepository organizationRepository;
    private final MdmPersonRepository personRepository;
    private final MdmPersonImportDetailRepository importDetailRepository;
    private final MdmChangeLogRepository changeLogRepository;
    private final MdmMigrationRowLogRepository migrationRowLogRepository;
    private final Clock clock;

    public MdmStockMigrationService(
        MdmOrganizationRepository organizationRepository,
        MdmPersonRepository personRepository,
        MdmPersonImportDetailRepository importDetailRepository,
        MdmChangeLogRepository changeLogRepository,
        MdmMigrationRowLogRepository migrationRowLogRepository,
        Clock clock
    ) {
        this.organizationRepository = organizationRepository;
        this.personRepository = personRepository;
        this.importDetailRepository = importDetailRepository;
        this.changeLogRepository = changeLogRepository;
        this.migrationRowLogRepository = migrationRowLogRepository;
        this.clock = clock;
    }

    public record MigrationOrgInput(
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
        Instant createdAt,
        Instant updatedAt
    ) {}

    public record MigrationPersonInput(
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
        Integer status,
        Instant createdAt,
        Instant updatedAt
    ) {}

    public record MigrationImportDetailInput(
        String personCode,
        String externalId,
        String deptCode,
        String grade,
        String rawSecurityLevel,
        String partnerCodes,
        String sourceType,
        Map<String, Object> payload,
        Map<String, Object> attributes,
        Instant importedAt
    ) {}

    public record MigrationImportRequest(
        String batchId,
        boolean dryRun,
        List<MigrationOrgInput> orgs,
        List<MigrationPersonInput> persons,
        List<MigrationImportDetailInput> importDetails
    ) {}

    public record MigrationConflict(String entityType, String entityCode, String reason) {}

    public record MigrationImportReport(
        String batchId,
        boolean dryRun,
        boolean applied,
        int orgsInserted,
        int orgsUpdated,
        int personsInserted,
        int personsUpdated,
        int importDetailsInserted,
        List<MigrationConflict> conflicts
    ) {}

    public record ReconcileRequest(List<MigrationOrgInput> expectedOrgs, List<MigrationPersonInput> expectedPersons) {}

    public record ReconcileDiff(String entityType, String entityCode, String field, Object expected, Object actual) {}

    public record ReconcileReport(
        boolean matched,
        int expectedOrgCount,
        int actualOrgCount,
        int expectedPersonCount,
        int actualPersonCount,
        List<ReconcileDiff> diffs
    ) {}

    public record RollbackRequest(String batchId, boolean dryRun) {}

    public record RollbackItemOutcome(String entityType, String entityCode, String outcome, String reason) {}

    public record RollbackReport(
        String batchId,
        boolean dryRun,
        int totalLogged,
        int rolledBack,
        int skippedModified,
        List<RollbackItemOutcome> items
    ) {}

    @Transactional
    public MigrationImportReport importStock(MigrationImportRequest request) {
        if (request == null) {
            throw MdmApiException.badRequest("PARAM_INVALID", "迁移请求体不能为空");
        }
        String batchId = isBlank(request.batchId())
            ? "migrate-" + UUID.randomUUID().toString().substring(0, 8)
            : request.batchId().trim();
        List<MigrationOrgInput> orgInputs = request.orgs() == null ? List.of() : request.orgs();
        List<MigrationPersonInput> personInputs = request.persons() == null ? List.of() : request.persons();
        List<MigrationImportDetailInput> detailInputs = request.importDetails() == null ? List.of() : request.importDetails();

        List<MigrationConflict> conflicts = new ArrayList<>();
        Set<String> seenDeptLower = new HashSet<>();
        Map<String, String> payloadCanonicalDept = new HashMap<>();
        int orgsInserted = 0;
        int orgsUpdated = 0;

        for (MigrationOrgInput org : orgInputs) {
            if (org == null || isBlank(org.deptCode()) || isBlank(org.deptName())) {
                conflicts.add(
                    new MigrationConflict(
                        MdmChangeLogEntry.ENTITY_DEPT,
                        org == null ? "" : text(org.deptCode()),
                        "DEPT_CODE_OR_NAME_MISSING"
                    )
                );
                continue;
            }
            String code = org.deptCode().trim();
            String lower = code.toLowerCase(Locale.ROOT);
            if (!seenDeptLower.add(lower)) {
                conflicts.add(new MigrationConflict(MdmChangeLogEntry.ENTITY_DEPT, code, "DUPLICATE_DEPT_CODE_IN_BATCH"));
                continue;
            }
            Optional<MdmOrganization> existing = organizationRepository.findByDeptCodeIgnoreCase(code);
            payloadCanonicalDept.put(lower, existing.map(MdmOrganization::deptCode).orElse(code));
            if (existing.isPresent()) {
                orgsUpdated++;
            } else {
                orgsInserted++;
            }
        }

        Set<String> seenPersonCode = new HashSet<>();
        Set<String> seenAccountLower = new HashSet<>();
        int personsInserted = 0;
        int personsUpdated = 0;

        for (MigrationPersonInput person : personInputs) {
            if (person == null || isBlank(person.personCode()) || isBlank(person.fullName())) {
                conflicts.add(
                    new MigrationConflict(
                        MdmChangeLogEntry.ENTITY_PERSON,
                        person == null ? "" : text(person.personCode()),
                        "PERSON_CODE_OR_NAME_MISSING"
                    )
                );
                continue;
            }
            String personCode = person.personCode().trim();
            if (!seenPersonCode.add(personCode)) {
                conflicts.add(new MigrationConflict(MdmChangeLogEntry.ENTITY_PERSON, personCode, "DUPLICATE_PERSON_CODE_IN_BATCH"));
                continue;
            }
            Optional<MdmPerson> existing = personRepository.findByPersonCode(personCode);
            String account = trimToNull(person.account());
            if (account != null) {
                String accountLower = account.toLowerCase(Locale.ROOT);
                if (!seenAccountLower.add(accountLower)) {
                    conflicts.add(new MigrationConflict(MdmChangeLogEntry.ENTITY_PERSON, personCode, "DUPLICATE_ACCOUNT_IN_BATCH:" + account));
                    continue;
                }
                Optional<MdmPerson> byAccount = personRepository.findByAccountIgnoreCase(account);
                if (byAccount.isPresent() && (existing.isEmpty() || !byAccount.get().id().equals(existing.get().id()))) {
                    conflicts.add(
                        new MigrationConflict(
                            MdmChangeLogEntry.ENTITY_PERSON,
                            personCode,
                            "ACCOUNT_CONFLICT_WITH_EXISTING_PERSON:" + byAccount.get().personCode()
                        )
                    );
                    continue;
                }
            }
            if (existing.isPresent()) {
                personsUpdated++;
            } else {
                personsInserted++;
            }
        }

        if (request.dryRun() || !conflicts.isEmpty()) {
            return new MigrationImportReport(
                batchId,
                request.dryRun(),
                false,
                orgsInserted,
                orgsUpdated,
                personsInserted,
                personsUpdated,
                detailInputs.size(),
                conflicts
            );
        }

        Instant now = clock.instant();
        for (MigrationOrgInput input : orgInputs) {
            String code = input.deptCode().trim();
            Optional<MdmOrganization> existingOpt = organizationRepository.findByDeptCodeIgnoreCase(code);
            Map<String, Object> originalState = existingOpt.map(MdmOrganization::toStateMap).orElse(null);
            String parentDeptCode = canonicalizeDept(trimToNull(input.parentDeptCode()), payloadCanonicalDept);
            String sourceType = MaintenanceAuthorityGuard.normalizeSourceType(input.sourceType(), MaintenanceAuthorityGuard.SOURCE_MDM);
            String defaultOwner = MaintenanceAuthorityGuard.SOURCE_LOCAL.equals(sourceType)
                ? MaintenanceAuthorityGuard.OWNER_LOCAL
                : MaintenanceAuthorityGuard.OWNER_MDM;
            String owner = MaintenanceAuthorityGuard.normalizeOwner(input.maintenanceOwner(), defaultOwner);
            boolean enabled = input.enabled() == null || input.enabled();

            MdmOrganization saved;
            String action;
            if (existingOpt.isEmpty()) {
                action = MdmMigrationRowLog.ACTION_INSERT;
                saved = organizationRepository.insert(
                    new MdmOrganization(
                        null,
                        code,
                        parentDeptCode,
                        input.mdmParentCode() == null ? null : input.mdmParentCode().trim(),
                        input.deptName().trim(),
                        trimToNull(input.shortName()),
                        trimToNull(input.orgCode()),
                        trimToNull(input.diepId()),
                        isBlank(input.mdmType()) ? OpenMdmExportService.DEPT_TYPE : input.mdmType().trim(),
                        sourceType,
                        owner,
                        enabled,
                        trimToNull(input.sortOrder()),
                        trimToNull(input.dataLevel()),
                        trimToNull(input.contact()),
                        trimToNull(input.phone()),
                        trimToNull(input.description()),
                        input.createdAt() != null ? input.createdAt() : now,
                        input.updatedAt() != null ? input.updatedAt() : now
                    )
                );
            } else {
                action = MdmMigrationRowLog.ACTION_UPDATE;
                MdmOrganization existing = existingOpt.get();
                saved = organizationRepository.update(
                    new MdmOrganization(
                        existing.id(),
                        existing.deptCode(),
                        parentDeptCode,
                        input.mdmParentCode() == null ? null : input.mdmParentCode().trim(),
                        input.deptName().trim(),
                        trimToNull(input.shortName()),
                        trimToNull(input.orgCode()),
                        trimToNull(input.diepId()),
                        isBlank(input.mdmType()) ? OpenMdmExportService.DEPT_TYPE : input.mdmType().trim(),
                        sourceType,
                        owner,
                        enabled,
                        trimToNull(input.sortOrder()),
                        trimToNull(input.dataLevel()),
                        trimToNull(input.contact()),
                        trimToNull(input.phone()),
                        trimToNull(input.description()),
                        existing.createdAt(),
                        input.updatedAt() != null ? input.updatedAt() : now
                    )
                );
            }
            migrationRowLogRepository.upsertRowLog(
                batchId,
                MdmChangeLogEntry.ENTITY_DEPT,
                saved.deptCode(),
                action,
                originalState,
                saved.toStateMap(),
                now
            );
            String changeType = saved.enabled() ? MdmChangeLogEntry.CHANGE_UPSERT : MdmChangeLogEntry.CHANGE_DISABLE;
            changeLogRepository.append(MdmChangeLogEntry.ENTITY_DEPT, saved.deptCode(), changeType, saved.toStateMap(), now);
        }

        for (MigrationPersonInput input : personInputs) {
            String personCode = input.personCode().trim();
            Optional<MdmPerson> existingOpt = personRepository.findByPersonCode(personCode);
            Map<String, Object> originalState = existingOpt.map(MdmPerson::toStateMap).orElse(null);
            String deptCode = canonicalizeDept(trimToNull(input.deptCode()), payloadCanonicalDept);
            String sourceType = MaintenanceAuthorityGuard.normalizeSourceType(input.sourceType(), MaintenanceAuthorityGuard.SOURCE_MDM);
            String defaultOwner = MaintenanceAuthorityGuard.SOURCE_LOCAL.equals(sourceType)
                ? MaintenanceAuthorityGuard.OWNER_LOCAL
                : MaintenanceAuthorityGuard.OWNER_MDM;
            String owner = MaintenanceAuthorityGuard.normalizeOwner(input.maintenanceOwner(), defaultOwner);
            int mdmEnabled = input.mdmEnabled() == null ? 1 : (input.mdmEnabled() == 0 ? 0 : 1);
            int status = input.status() == null ? mdmEnabled : (input.status() == 0 ? 0 : 1);
            String securityLevel = SecurityLevelCatalog.normalizePersonnelCodeOrDefault(input.securityLevel());

            MdmPerson saved;
            String action;
            if (existingOpt.isEmpty()) {
                action = MdmMigrationRowLog.ACTION_INSERT;
                saved = personRepository.insert(
                    new MdmPerson(
                        null,
                        personCode,
                        trimToNull(input.account()),
                        input.fullName().trim(),
                        deptCode,
                        trimToNull(input.orgCode()),
                        trimToNull(input.diepId()),
                        trimToNull(input.title()),
                        trimToNull(input.grade()),
                        trimToNull(input.email()),
                        trimToNull(input.phone()),
                        securityLevel,
                        trimToNull(input.rawMdmSecurityLevel()),
                        trimToNull(input.partnerCodes()),
                        sourceType,
                        owner,
                        mdmEnabled,
                        status,
                        input.createdAt() != null ? input.createdAt() : now,
                        input.updatedAt() != null ? input.updatedAt() : now
                    )
                );
            } else {
                action = MdmMigrationRowLog.ACTION_UPDATE;
                MdmPerson existing = existingOpt.get();
                saved = personRepository.update(
                    new MdmPerson(
                        existing.id(),
                        existing.personCode(),
                        trimToNull(input.account()),
                        input.fullName().trim(),
                        deptCode,
                        trimToNull(input.orgCode()),
                        trimToNull(input.diepId()),
                        trimToNull(input.title()),
                        trimToNull(input.grade()),
                        trimToNull(input.email()),
                        trimToNull(input.phone()),
                        securityLevel,
                        trimToNull(input.rawMdmSecurityLevel()),
                        trimToNull(input.partnerCodes()),
                        sourceType,
                        owner,
                        mdmEnabled,
                        status,
                        existing.createdAt(),
                        input.updatedAt() != null ? input.updatedAt() : now
                    )
                );
            }
            migrationRowLogRepository.upsertRowLog(
                batchId,
                MdmChangeLogEntry.ENTITY_PERSON,
                saved.personCode(),
                action,
                originalState,
                saved.toStateMap(),
                now
            );
            String changeType = saved.status() == 0 ? MdmChangeLogEntry.CHANGE_DISABLE : MdmChangeLogEntry.CHANGE_UPSERT;
            changeLogRepository.append(MdmChangeLogEntry.ENTITY_PERSON, saved.personCode(), changeType, saved.toStateMap(), now);
        }

        int detailsInserted = 0;
        for (MigrationImportDetailInput detail : detailInputs) {
            if (detail == null || isBlank(detail.personCode())) {
                continue;
            }
            importDetailRepository.insert(
                new MdmPersonImportDetail(
                    null,
                    batchId,
                    detail.personCode().trim(),
                    trimToNull(detail.externalId()),
                    canonicalizeDept(trimToNull(detail.deptCode()), payloadCanonicalDept),
                    trimToNull(detail.grade()),
                    trimToNull(detail.rawSecurityLevel()),
                    trimToNull(detail.partnerCodes()),
                    MaintenanceAuthorityGuard.normalizeSourceType(detail.sourceType(), MaintenanceAuthorityGuard.SOURCE_MDM),
                    detail.payload() == null ? Map.of() : detail.payload(),
                    detail.attributes() == null ? Map.of() : detail.attributes(),
                    detail.importedAt() != null ? detail.importedAt() : now
                )
            );
            detailsInserted++;
        }

        return new MigrationImportReport(
            batchId,
            false,
            true,
            orgsInserted,
            orgsUpdated,
            personsInserted,
            personsUpdated,
            detailsInserted,
            List.of()
        );
    }

    @Transactional(readOnly = true)
    public ReconcileReport reconcile(ReconcileRequest request) {
        if (request == null) {
            throw MdmApiException.badRequest("PARAM_INVALID", "对账请求体不能为空");
        }
        List<MigrationOrgInput> expectedOrgs = request.expectedOrgs() == null ? List.of() : request.expectedOrgs();
        List<MigrationPersonInput> expectedPersons = request.expectedPersons() == null ? List.of() : request.expectedPersons();
        List<MdmOrganization> actualOrgs = organizationRepository.findAllOrderedById();
        List<MdmPerson> actualPersons = personRepository.findAllOrderedById();

        List<ReconcileDiff> diffs = new ArrayList<>();

        Map<String, MdmOrganization> actualOrgByLower = new LinkedHashMap<>();
        for (MdmOrganization org : actualOrgs) {
            actualOrgByLower.put(org.deptCode().toLowerCase(Locale.ROOT), org);
        }
        Set<String> expectedOrgLower = new HashSet<>();
        for (MigrationOrgInput expected : expectedOrgs) {
            if (expected == null || isBlank(expected.deptCode())) {
                continue;
            }
            String lower = expected.deptCode().trim().toLowerCase(Locale.ROOT);
            expectedOrgLower.add(lower);
            MdmOrganization actual = actualOrgByLower.get(lower);
            if (actual == null) {
                diffs.add(new ReconcileDiff(MdmChangeLogEntry.ENTITY_DEPT, expected.deptCode().trim(), "ROW", "PRESENT", "MISSING"));
                continue;
            }
            compareField(diffs, MdmChangeLogEntry.ENTITY_DEPT, actual.deptCode(), "deptName", trimToNull(expected.deptName()), actual.deptName());
            compareIgnoreCase(
                diffs,
                MdmChangeLogEntry.ENTITY_DEPT,
                actual.deptCode(),
                "parentDeptCode",
                trimToNull(expected.parentDeptCode()),
                actual.parentDeptCode()
            );
            compareField(diffs, MdmChangeLogEntry.ENTITY_DEPT, actual.deptCode(), "orgCode", trimToNull(expected.orgCode()), actual.orgCode());
            boolean expectedEnabled = expected.enabled() == null || expected.enabled();
            compareField(diffs, MdmChangeLogEntry.ENTITY_DEPT, actual.deptCode(), "enabled", expectedEnabled, actual.enabled());
        }
        for (MdmOrganization actual : actualOrgs) {
            if (!expectedOrgLower.contains(actual.deptCode().toLowerCase(Locale.ROOT))) {
                diffs.add(new ReconcileDiff(MdmChangeLogEntry.ENTITY_DEPT, actual.deptCode(), "ROW", "ABSENT", "EXTRA"));
            }
        }

        Map<String, MdmPerson> actualPersonByCode = new LinkedHashMap<>();
        for (MdmPerson person : actualPersons) {
            actualPersonByCode.put(person.personCode(), person);
        }
        Set<String> expectedPersonCodes = new HashSet<>();
        for (MigrationPersonInput expected : expectedPersons) {
            if (expected == null || isBlank(expected.personCode())) {
                continue;
            }
            String code = expected.personCode().trim();
            expectedPersonCodes.add(code);
            MdmPerson actual = actualPersonByCode.get(code);
            if (actual == null) {
                diffs.add(new ReconcileDiff(MdmChangeLogEntry.ENTITY_PERSON, code, "ROW", "PRESENT", "MISSING"));
                continue;
            }
            compareField(diffs, MdmChangeLogEntry.ENTITY_PERSON, code, "fullName", trimToNull(expected.fullName()), actual.fullName());
            compareIgnoreCase(diffs, MdmChangeLogEntry.ENTITY_PERSON, code, "account", trimToNull(expected.account()), actual.account());
            compareIgnoreCase(diffs, MdmChangeLogEntry.ENTITY_PERSON, code, "deptCode", trimToNull(expected.deptCode()), actual.deptCode());
            String expectedSec = SecurityLevelCatalog.normalizePersonnelCodeOrDefault(expected.securityLevel());
            compareField(diffs, MdmChangeLogEntry.ENTITY_PERSON, code, "securityLevel", expectedSec, actual.securityLevel());
            int expectedMdmEnabled = expected.mdmEnabled() == null ? 1 : (expected.mdmEnabled() == 0 ? 0 : 1);
            int expectedStatus = expected.status() == null ? expectedMdmEnabled : (expected.status() == 0 ? 0 : 1);
            compareField(diffs, MdmChangeLogEntry.ENTITY_PERSON, code, "mdmEnabled", expectedMdmEnabled, actual.mdmEnabled());
            compareField(diffs, MdmChangeLogEntry.ENTITY_PERSON, code, "status", expectedStatus, actual.status());
        }
        for (MdmPerson actual : actualPersons) {
            if (!expectedPersonCodes.contains(actual.personCode())) {
                diffs.add(new ReconcileDiff(MdmChangeLogEntry.ENTITY_PERSON, actual.personCode(), "ROW", "ABSENT", "EXTRA"));
            }
        }

        return new ReconcileReport(
            diffs.isEmpty(),
            expectedOrgs.size(),
            actualOrgs.size(),
            expectedPersons.size(),
            actualPersons.size(),
            diffs
        );
    }

    @Transactional
    public RollbackReport rollback(RollbackRequest request) {
        if (request == null || isBlank(request.batchId())) {
            throw MdmApiException.badRequest("BATCH_ID_REQUIRED", "回退必须指定 batchId");
        }
        String batchId = request.batchId().trim();
        List<MdmMigrationRowLog> applied = new ArrayList<>(migrationRowLogRepository.findAppliedByBatchId(batchId));
        // Rollback PERSON before DEPT (reverse dependency order), then descending log id.
        applied.sort(
            Comparator.comparingInt((MdmMigrationRowLog row) -> MdmChangeLogEntry.ENTITY_PERSON.equals(row.entityType()) ? 0 : 1)
                .thenComparing(Comparator.comparingLong(MdmMigrationRowLog::id).reversed())
        );

        Instant now = clock.instant();
        int rolledBack = 0;
        int skippedModified = 0;
        List<RollbackItemOutcome> outcomes = new ArrayList<>();

        for (MdmMigrationRowLog row : applied) {
            if (MdmChangeLogEntry.ENTITY_PERSON.equals(row.entityType())) {
                RollbackItemOutcome outcome = rollbackPersonRow(row, request.dryRun(), now);
                outcomes.add(outcome);
                if (MdmMigrationRowLog.STATUS_ROLLED_BACK.equals(outcome.outcome())) {
                    rolledBack++;
                } else {
                    skippedModified++;
                }
            } else if (MdmChangeLogEntry.ENTITY_DEPT.equals(row.entityType())) {
                RollbackItemOutcome outcome = rollbackOrgRow(row, request.dryRun(), now);
                outcomes.add(outcome);
                if (MdmMigrationRowLog.STATUS_ROLLED_BACK.equals(outcome.outcome())) {
                    rolledBack++;
                } else {
                    skippedModified++;
                }
            }
        }

        if (!request.dryRun() && skippedModified == 0 && rolledBack > 0) {
            importDetailRepository.deleteByBatchId(batchId);
        }

        return new RollbackReport(batchId, request.dryRun(), applied.size(), rolledBack, skippedModified, outcomes);
    }

    private RollbackItemOutcome rollbackPersonRow(MdmMigrationRowLog row, boolean dryRun, Instant now) {
        Optional<MdmPerson> currentOpt = personRepository.findByPersonCode(row.entityCode());
        if (currentOpt.isEmpty()) {
            if (!dryRun) {
                migrationRowLogRepository.markStatus(row.id(), MdmMigrationRowLog.STATUS_SKIPPED_MODIFIED, null);
            }
            return new RollbackItemOutcome(row.entityType(), row.entityCode(), MdmMigrationRowLog.STATUS_SKIPPED_MODIFIED, "ROW_ALREADY_DELETED");
        }
        MdmPerson current = currentOpt.get();
        if (!Objects.equals(current.toStateMap(), row.migratedState())) {
            if (!dryRun) {
                migrationRowLogRepository.markStatus(row.id(), MdmMigrationRowLog.STATUS_SKIPPED_MODIFIED, null);
            }
            return new RollbackItemOutcome(
                row.entityType(),
                row.entityCode(),
                MdmMigrationRowLog.STATUS_SKIPPED_MODIFIED,
                "MODIFIED_AFTER_MIGRATION"
            );
        }
        if (!dryRun) {
            if (row.originalState() == null) {
                personRepository.deleteByPersonCode(current.personCode());
                changeLogRepository.append(
                    MdmChangeLogEntry.ENTITY_PERSON,
                    current.personCode(),
                    MdmChangeLogEntry.CHANGE_DELETE,
                    Map.of("personCode", current.personCode(), "rollbackBatchId", row.batchId()),
                    now
                );
            } else {
                MdmPerson restored = restorePersonFromState(current, row.originalState(), now);
                personRepository.update(restored);
                changeLogRepository.append(
                    MdmChangeLogEntry.ENTITY_PERSON,
                    restored.personCode(),
                    MdmChangeLogEntry.CHANGE_UPSERT,
                    restored.toStateMap(),
                    now
                );
            }
            migrationRowLogRepository.markStatus(row.id(), MdmMigrationRowLog.STATUS_ROLLED_BACK, now);
        }
        return new RollbackItemOutcome(
            row.entityType(),
            row.entityCode(),
            MdmMigrationRowLog.STATUS_ROLLED_BACK,
            row.originalState() == null ? "DELETED_INSERTED_ROW" : "RESTORED_PREVIOUS_STATE"
        );
    }

    private RollbackItemOutcome rollbackOrgRow(MdmMigrationRowLog row, boolean dryRun, Instant now) {
        Optional<MdmOrganization> currentOpt = organizationRepository.findByDeptCodeIgnoreCase(row.entityCode());
        if (currentOpt.isEmpty()) {
            if (!dryRun) {
                migrationRowLogRepository.markStatus(row.id(), MdmMigrationRowLog.STATUS_SKIPPED_MODIFIED, null);
            }
            return new RollbackItemOutcome(row.entityType(), row.entityCode(), MdmMigrationRowLog.STATUS_SKIPPED_MODIFIED, "ROW_ALREADY_DELETED");
        }
        MdmOrganization current = currentOpt.get();
        if (!Objects.equals(current.toStateMap(), row.migratedState())) {
            if (!dryRun) {
                migrationRowLogRepository.markStatus(row.id(), MdmMigrationRowLog.STATUS_SKIPPED_MODIFIED, null);
            }
            return new RollbackItemOutcome(
                row.entityType(),
                row.entityCode(),
                MdmMigrationRowLog.STATUS_SKIPPED_MODIFIED,
                "MODIFIED_AFTER_MIGRATION"
            );
        }
        if (!dryRun) {
            if (row.originalState() == null) {
                organizationRepository.deleteByDeptCodeIgnoreCase(current.deptCode());
                changeLogRepository.append(
                    MdmChangeLogEntry.ENTITY_DEPT,
                    current.deptCode(),
                    MdmChangeLogEntry.CHANGE_DELETE,
                    Map.of("deptCode", current.deptCode(), "rollbackBatchId", row.batchId()),
                    now
                );
            } else {
                MdmOrganization restored = restoreOrgFromState(current, row.originalState(), now);
                organizationRepository.update(restored);
                changeLogRepository.append(
                    MdmChangeLogEntry.ENTITY_DEPT,
                    restored.deptCode(),
                    MdmChangeLogEntry.CHANGE_UPSERT,
                    restored.toStateMap(),
                    now
                );
            }
            migrationRowLogRepository.markStatus(row.id(), MdmMigrationRowLog.STATUS_ROLLED_BACK, now);
        }
        return new RollbackItemOutcome(
            row.entityType(),
            row.entityCode(),
            MdmMigrationRowLog.STATUS_ROLLED_BACK,
            row.originalState() == null ? "DELETED_INSERTED_ROW" : "RESTORED_PREVIOUS_STATE"
        );
    }

    private static MdmOrganization restoreOrgFromState(MdmOrganization current, Map<String, Object> state, Instant now) {
        return new MdmOrganization(
            current.id(),
            current.deptCode(),
            asString(state.get("parentDeptCode")),
            asString(state.get("mdmParentCode")),
            asString(state.get("deptName")),
            asString(state.get("shortName")),
            asString(state.get("orgCode")),
            asString(state.get("diepId")),
            asString(state.get("mdmType")),
            asString(state.get("sourceType")),
            asString(state.get("maintenanceOwner")),
            Boolean.TRUE.equals(state.get("enabled")),
            asString(state.get("sortOrder")),
            asString(state.get("dataLevel")),
            asString(state.get("contact")),
            asString(state.get("phone")),
            asString(state.get("description")),
            current.createdAt(),
            now
        );
    }

    private static MdmPerson restorePersonFromState(MdmPerson current, Map<String, Object> state, Instant now) {
        return new MdmPerson(
            current.id(),
            current.personCode(),
            asString(state.get("account")),
            asString(state.get("fullName")),
            asString(state.get("deptCode")),
            asString(state.get("orgCode")),
            asString(state.get("diepId")),
            asString(state.get("title")),
            asString(state.get("grade")),
            asString(state.get("email")),
            asString(state.get("phone")),
            asString(state.get("securityLevel")),
            asString(state.get("rawMdmSecurityLevel")),
            asString(state.get("partnerCodes")),
            asString(state.get("sourceType")),
            asString(state.get("maintenanceOwner")),
            asInt(state.get("mdmEnabled"), 1),
            asInt(state.get("status"), 1),
            current.createdAt(),
            now
        );
    }

    private String canonicalizeDept(String deptCode, Map<String, String> payloadCanonicalDept) {
        if (deptCode == null) {
            return null;
        }
        String lower = deptCode.toLowerCase(Locale.ROOT);
        if (payloadCanonicalDept.containsKey(lower)) {
            return payloadCanonicalDept.get(lower);
        }
        return organizationRepository.findByDeptCodeIgnoreCase(deptCode).map(MdmOrganization::deptCode).orElse(deptCode);
    }

    private static void compareField(
        List<ReconcileDiff> diffs,
        String entityType,
        String code,
        String field,
        Object expected,
        Object actual
    ) {
        if (!Objects.equals(expected, actual)) {
            diffs.add(new ReconcileDiff(entityType, code, field, expected, actual));
        }
    }

    private static void compareIgnoreCase(
        List<ReconcileDiff> diffs,
        String entityType,
        String code,
        String field,
        String expected,
        String actual
    ) {
        if (expected == null && actual == null) {
            return;
        }
        if (expected == null || actual == null || !expected.equalsIgnoreCase(actual)) {
            diffs.add(new ReconcileDiff(entityType, code, field, expected, actual));
        }
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int asInt(Object value, int fallback) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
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
