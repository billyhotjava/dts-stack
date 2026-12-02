package com.yuzhi.dts.admin.service.dept;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminDeptMigrationRowLog;
import com.yuzhi.dts.admin.domain.AdminDeptUnificationState;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminDeptMigrationRowLogRepository;
import com.yuzhi.dts.admin.repository.AdminDeptUnificationStateRepository;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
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
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * S3 Department Code Unification Service (V225-F5 / F10 S3):
 * <ol>
 *   <li>Read-only inventory &amp; conflict report ({@link #report()}).</li>
 *   <li>Recoverable, idempotent row-logged migration ({@link #migrate(MigrateRequest, String)}).</li>
 *   <li>Row-level atomic rollback ({@link #rollback(String, String)}): restores a row ONLY IF every
 *       migrated field on that row still equals its migrated target value; otherwise skips the ENTIRE
 *       row and marks {@code SKIPPED_MODIFIED}.</li>
 *   <li>Conflict-gated completion ({@link #complete(String)}): requires 0 remaining blocking conflicts
 *       or unmigrated legacy numeric IDs before setting {@code DEPT_CODE_UNIFIED=COMPLETE}.</li>
 * </ol>
 */
@Service
public class DeptCodeUnificationService {

    private static final Logger LOG = LoggerFactory.getLogger(DeptCodeUnificationService.class);
    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {};
    private static final DateTimeFormatter BATCH_TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    public static final String TABLE_ORGANIZATION_NODE = "organization_node";
    public static final String TABLE_ADMIN_KEYCLOAK_USER = "admin_keycloak_user";

    public record ConflictItem(
        String category,
        String severity,
        String tableName,
        String rowPk,
        String fieldName,
        String currentValue,
        String suggestedTarget,
        String reason
    ) {}

    public record ReportSummary(
        int totalOrganizations,
        int totalUsers,
        int missingOrgDeptCodes,
        int invalidOrgDeptCodes,
        int duplicateOrgDeptCodes,
        int numericIdCollisions,
        int convertibleLegacyUserDepts,
        int unknownUserDepts,
        int disabledUserDepts,
        int localUsernameConflicts,
        int mdmDisabledDtsEnabledUsers,
        int blockingConflicts
    ) {}

    public record UnificationReport(
        String unificationMode,
        String lastBatchId,
        Instant updatedAt,
        String operator,
        ReportSummary summary,
        List<ConflictItem> conflicts
    ) {}

    public record MigrateRequest(Boolean dryRun, Boolean backfillMissingLocalCodes, String batchId) {
        public boolean isDryRun() {
            return Boolean.TRUE.equals(dryRun);
        }

        public boolean isBackfillMissingLocalCodes() {
            return backfillMissingLocalCodes == null || Boolean.TRUE.equals(backfillMissingLocalCodes);
        }
    }

    public record MigrationRowOutcome(
        String tableName,
        String rowPk,
        String status,
        Map<String, String> originalValues,
        Map<String, String> targetValues,
        String detail
    ) {}

    public record MigrationResult(
        String batchId,
        boolean dryRun,
        String unificationMode,
        int orgsMigrated,
        int usersMigrated,
        int conflictsSkipped,
        int remainingBlockingConflicts,
        List<MigrationRowOutcome> items
    ) {}

    public record RollbackRowOutcome(
        String tableName,
        String rowPk,
        String status,
        String detail
    ) {}

    public record RollbackResult(
        String batchId,
        String unificationMode,
        int rolledBackCount,
        int skippedModifiedCount,
        int alreadyRolledBackCount,
        int conflictCount,
        List<RollbackRowOutcome> items
    ) {}

    public record CompleteResult(
        String unificationMode,
        Instant completedAt,
        String operator,
        int remainingConflicts
    ) {}

    private final OrganizationRepository organizationRepository;
    private final AdminKeycloakUserRepository userRepository;
    private final AdminDeptUnificationStateRepository stateRepository;
    private final AdminDeptMigrationRowLogRepository rowLogRepository;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<DeptCodeUnificationService> selfProvider;

    public DeptCodeUnificationService(
        OrganizationRepository organizationRepository,
        AdminKeycloakUserRepository userRepository,
        AdminDeptUnificationStateRepository stateRepository,
        AdminDeptMigrationRowLogRepository rowLogRepository,
        ObjectMapper objectMapper
    ) {
        this(organizationRepository, userRepository, stateRepository, rowLogRepository, objectMapper, null);
    }

    @Autowired
    public DeptCodeUnificationService(
        OrganizationRepository organizationRepository,
        AdminKeycloakUserRepository userRepository,
        AdminDeptUnificationStateRepository stateRepository,
        AdminDeptMigrationRowLogRepository rowLogRepository,
        ObjectMapper objectMapper,
        ObjectProvider<DeptCodeUnificationService> selfProvider
    ) {
        this.organizationRepository = organizationRepository;
        this.userRepository = userRepository;
        this.stateRepository = stateRepository;
        this.rowLogRepository = rowLogRepository;
        this.objectMapper = objectMapper;
        this.selfProvider = selfProvider;
    }

    private DeptCodeUnificationService selfProxy() {
        DeptCodeUnificationService proxy = selfProvider == null ? null : selfProvider.getIfAvailable();
        return proxy != null ? proxy : this;
    }

    /**
     * Strictly read-only inventory &amp; conflict scan. Never mutates any database row.
     */
    @Transactional(readOnly = true)
    public UnificationReport report() {
        AdminDeptUnificationState state = loadStateOrDefault();
        List<OrganizationNode> orgs = sortedOrgs();
        List<AdminKeycloakUser> users = sortedUsers();
        return buildReport(state, orgs, users);
    }

    /**
     * Recoverable, idempotent migration entrypoint.
     * Routes {@code dryRun=true} strictly to the read-only preview transaction (zero entity mutation,
     * zero repository saves, zero row-log writes) and {@code dryRun=false} to the write transaction.
     */
    public MigrationResult migrate(MigrateRequest request, String operator) {
        MigrateRequest req = request == null ? new MigrateRequest(true, true, null) : request;
        if (req.isDryRun()) {
            return selfProxy().previewMigrate(req, operator);
        }
        return selfProxy().executeMigrate(req, operator);
    }

    /**
     * Pure read-only dry-run preview. Never calls setters on JPA managed entities, never invokes
     * {@code save()}, and never inserts into {@code admin_dept_migration_row_log}.
     */
    @Transactional(readOnly = true)
    public MigrationResult previewMigrate(MigrateRequest request, String operator) {
        MigrateRequest req = request == null ? new MigrateRequest(true, true, null) : request;
        boolean backfillLocal = req.isBackfillMissingLocalCodes();
        String batchId = resolveBatchId(req);

        List<OrganizationNode> detachedOrgs = cloneOrgsForPreview(sortedOrgs());
        List<AdminKeycloakUser> detachedUsers = cloneUsersForPreview(sortedUsers());
        Set<String> usedLowerCodes = collectUsedLowerCodes(detachedOrgs);

        int orgsMigrated = 0;
        int usersMigrated = 0;
        int conflictsSkipped = 0;
        List<MigrationRowOutcome> outcomes = new ArrayList<>();

        // Phase 1 (preview only on detached clones): Backfill missing local DTS- codes
        if (backfillLocal) {
            for (OrganizationNode org : detachedOrgs) {
                if (org.getId() == null || StringUtils.isNotBlank(org.getDeptCode())) {
                    continue;
                }
                String generated = DepartmentCodePolicy.generateLocalDeptCode(usedLowerCodes);
                usedLowerCodes.add(generated.toLowerCase(Locale.ROOT));

                String parentCodeTarget = resolveParentCodeTarget(org);

                Map<String, String> original = new LinkedHashMap<>();
                original.put("dept_code", org.getDeptCode());
                original.put("parent_code", org.getParentCode());

                Map<String, String> target = new LinkedHashMap<>();
                target.put("dept_code", generated);
                target.put("parent_code", parentCodeTarget);

                // Mutate ONLY the detached clone so preview Phase 2 & postReport reflect simulated backfill
                org.setDeptCode(generated);
                org.setParentCode(parentCodeTarget);

                orgsMigrated++;
                outcomes.add(new MigrationRowOutcome(
                    TABLE_ORGANIZATION_NODE,
                    String.valueOf(org.getId()),
                    AdminDeptMigrationRowLog.STATUS_MIGRATED,
                    original,
                    target,
                    "DRY_RUN: 将回填本地组织编码 " + generated
                ));
            }
        }

        Map<String, List<OrganizationNode>> byLowerCode = new HashMap<>();
        Map<Long, OrganizationNode> byId = new HashMap<>();
        indexOrgs(detachedOrgs, byLowerCode, byId);

        // Phase 2 (preview only on detached clones): Convert unambiguous legacy numeric org IDs
        for (AdminKeycloakUser user : detachedUsers) {
            if (user.getId() == null) {
                continue;
            }
            String rawDept = DepartmentCodePolicy.normalize(user.getDeptCode());
            if (rawDept == null) {
                continue;
            }
            DepartmentAuthorityResolver.ResolutionResult res = DepartmentAuthorityResolver.resolveWithIndex(
                rawDept,
                byLowerCode,
                byId,
                false,
                false
            );
            if (res.isConflict()) {
                conflictsSkipped++;
                Map<String, String> original = new LinkedHashMap<>();
                original.put("dept_code", user.getDeptCode());
                original.put("dept_name", user.getDeptName());
                outcomes.add(new MigrationRowOutcome(
                    TABLE_ADMIN_KEYCLOAK_USER,
                    String.valueOf(user.getId()),
                    AdminDeptMigrationRowLog.STATUS_CONFLICT,
                    original,
                    original,
                    res.errorCode() + ": " + res.message()
                ));
                continue;
            }
            if (res.status() == DepartmentAuthorityResolver.ResolutionStatus.RESOLVED_BY_LEGACY_ID && res.organization() != null) {
                String canonicalCode = DepartmentCodePolicy.normalize(res.canonicalCode());
                String canonicalName = StringUtils.defaultIfBlank(
                    DepartmentCodePolicy.normalize(res.organization().getName()),
                    user.getDeptName()
                );
                if (canonicalCode != null && !Objects.equals(canonicalCode, rawDept)) {
                    Map<String, String> original = new LinkedHashMap<>();
                    original.put("dept_code", user.getDeptCode());
                    original.put("dept_name", user.getDeptName());

                    Map<String, String> target = new LinkedHashMap<>();
                    target.put("dept_code", canonicalCode);
                    target.put("dept_name", canonicalName);

                    user.setDeptCode(canonicalCode);
                    user.setDeptName(canonicalName);

                    usersMigrated++;
                    outcomes.add(new MigrationRowOutcome(
                        TABLE_ADMIN_KEYCLOAK_USER,
                        String.valueOf(user.getId()),
                        AdminDeptMigrationRowLog.STATUS_MIGRATED,
                        original,
                        target,
                        "DRY_RUN: 将转换 " + rawDept + " -> " + canonicalCode
                    ));
                }
            }
        }

        AdminDeptUnificationState state = loadStateOrDefault();
        UnificationReport postReport = buildReport(state, detachedOrgs, detachedUsers);
        int remainingBlocking = postReport.summary().blockingConflicts() + postReport.summary().convertibleLegacyUserDepts();
        return new MigrationResult(
            batchId,
            true,
            state.getUnificationMode(),
            orgsMigrated,
            usersMigrated,
            conflictsSkipped,
            remainingBlocking,
            outcomes
        );
    }

    /**
     * Real transactional migration path with row-level before/after logging.
     */
    @Transactional
    public MigrationResult executeMigrate(MigrateRequest request, String operator) {
        MigrateRequest req = request == null ? new MigrateRequest(false, true, null) : request;
        boolean backfillLocal = req.isBackfillMissingLocalCodes();
        String batchId = resolveBatchId(req);
        String actor = StringUtils.defaultIfBlank(operator, "system");

        userRepository.lockDirectoryWriter();

        List<OrganizationNode> orgs = sortedOrgs();
        List<AdminKeycloakUser> users = sortedUsers();
        Set<String> usedLowerCodes = collectUsedLowerCodes(orgs);

        int orgsMigrated = 0;
        int usersMigrated = 0;
        int conflictsSkipped = 0;
        List<MigrationRowOutcome> outcomes = new ArrayList<>();

        // Phase 1: Backfill missing local DTS- codes on organizations
        if (backfillLocal) {
            for (OrganizationNode org : orgs) {
                if (org.getId() == null || StringUtils.isNotBlank(org.getDeptCode())) {
                    continue;
                }
                String generated = DepartmentCodePolicy.generateLocalDeptCode(usedLowerCodes);
                usedLowerCodes.add(generated.toLowerCase(Locale.ROOT));

                String parentCodeTarget = resolveParentCodeTarget(org);

                Map<String, String> original = new LinkedHashMap<>();
                original.put("dept_code", org.getDeptCode());
                original.put("parent_code", org.getParentCode());

                Map<String, String> target = new LinkedHashMap<>();
                target.put("dept_code", generated);
                target.put("parent_code", parentCodeTarget);

                org.setDeptCode(generated);
                org.setParentCode(parentCodeTarget);
                organizationRepository.save(org);
                saveRowLog(batchId, TABLE_ORGANIZATION_NODE, String.valueOf(org.getId()), original, target,
                    AdminDeptMigrationRowLog.STATUS_MIGRATED, "回填本地组织编码: " + generated);

                orgsMigrated++;
                outcomes.add(new MigrationRowOutcome(
                    TABLE_ORGANIZATION_NODE,
                    String.valueOf(org.getId()),
                    AdminDeptMigrationRowLog.STATUS_MIGRATED,
                    original,
                    target,
                    "已回填本地组织编码 " + generated
                ));
            }
        }

        // Re-index organizations after Phase 1
        Map<String, List<OrganizationNode>> byLowerCode = new HashMap<>();
        Map<Long, OrganizationNode> byId = new HashMap<>();
        indexOrgs(orgs, byLowerCode, byId);

        // Phase 2: Convert unambiguous legacy numeric org IDs on admin_keycloak_user
        for (AdminKeycloakUser user : users) {
            if (user.getId() == null) {
                continue;
            }
            String rawDept = DepartmentCodePolicy.normalize(user.getDeptCode());
            if (rawDept == null) {
                continue;
            }
            DepartmentAuthorityResolver.ResolutionResult res = DepartmentAuthorityResolver.resolveWithIndex(
                rawDept,
                byLowerCode,
                byId,
                false,
                false
            );
            if (res.isConflict()) {
                conflictsSkipped++;
                Map<String, String> original = new LinkedHashMap<>();
                original.put("dept_code", user.getDeptCode());
                original.put("dept_name", user.getDeptName());
                saveRowLog(batchId, TABLE_ADMIN_KEYCLOAK_USER, String.valueOf(user.getId()), original, original,
                    AdminDeptMigrationRowLog.STATUS_CONFLICT, res.errorCode() + ": " + res.message());
                outcomes.add(new MigrationRowOutcome(
                    TABLE_ADMIN_KEYCLOAK_USER,
                    String.valueOf(user.getId()),
                    AdminDeptMigrationRowLog.STATUS_CONFLICT,
                    original,
                    original,
                    res.errorCode() + ": " + res.message()
                ));
                continue;
            }
            if (res.status() == DepartmentAuthorityResolver.ResolutionStatus.RESOLVED_BY_LEGACY_ID && res.organization() != null) {
                String canonicalCode = DepartmentCodePolicy.normalize(res.canonicalCode());
                String canonicalName = StringUtils.defaultIfBlank(
                    DepartmentCodePolicy.normalize(res.organization().getName()),
                    user.getDeptName()
                );
                if (canonicalCode != null && !Objects.equals(canonicalCode, rawDept)) {
                    Map<String, String> original = new LinkedHashMap<>();
                    original.put("dept_code", user.getDeptCode());
                    original.put("dept_name", user.getDeptName());

                    Map<String, String> target = new LinkedHashMap<>();
                    target.put("dept_code", canonicalCode);
                    target.put("dept_name", canonicalName);

                    user.setDeptCode(canonicalCode);
                    user.setDeptName(canonicalName);
                    userRepository.save(user);
                    saveRowLog(batchId, TABLE_ADMIN_KEYCLOAK_USER, String.valueOf(user.getId()), original, target,
                        AdminDeptMigrationRowLog.STATUS_MIGRATED, "旧组织 ID [" + rawDept + "] 转换为标准码 [" + canonicalCode + "]");

                    usersMigrated++;
                    outcomes.add(new MigrationRowOutcome(
                        TABLE_ADMIN_KEYCLOAK_USER,
                        String.valueOf(user.getId()),
                        AdminDeptMigrationRowLog.STATUS_MIGRATED,
                        original,
                        target,
                        "已转换 " + rawDept + " -> " + canonicalCode
                    ));
                }
            }
        }

        AdminDeptUnificationState state = loadStateOrDefault();
        state.setUnificationMode(DepartmentCodePolicy.MODE_MIGRATING);
        state.setLastBatchId(batchId);
        state.setOperator(actor);
        state.setUpdatedAt(Instant.now());
        state.setNotes("batch=" + batchId + " orgs=" + orgsMigrated + " users=" + usersMigrated + " conflicts=" + conflictsSkipped);
        state = stateRepository.save(state);
        LOG.info(
            "[dept-unify] migrate batch={} actor={} orgs={} users={} conflicts={}",
            batchId,
            actor,
            orgsMigrated,
            usersMigrated,
            conflictsSkipped
        );

        UnificationReport postReport = buildReport(state, orgs, users);
        int remainingBlocking = postReport.summary().blockingConflicts() + postReport.summary().convertibleLegacyUserDepts();
        return new MigrationResult(
            batchId,
            false,
            state.getUnificationMode(),
            orgsMigrated,
            usersMigrated,
            conflictsSkipped,
            remainingBlocking,
            outcomes
        );
    }

    private String resolveBatchId(MigrateRequest req) {
        return StringUtils.isNotBlank(req.batchId())
            ? req.batchId().trim()
            : "dept-unify-" + BATCH_TS.format(Instant.now()) + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    private static Set<String> collectUsedLowerCodes(List<OrganizationNode> orgs) {
        Set<String> usedLowerCodes = new HashSet<>();
        for (OrganizationNode org : orgs) {
            String code = DepartmentCodePolicy.normalize(org.getDeptCode());
            if (code != null) {
                usedLowerCodes.add(code.toLowerCase(Locale.ROOT));
            }
        }
        return usedLowerCodes;
    }

    private static String resolveParentCodeTarget(OrganizationNode org) {
        String parentCodeTarget = StringUtils.trimToNull(org.getParentCode());
        if (parentCodeTarget == null && org.getParent() != null && StringUtils.isNotBlank(org.getParent().getDeptCode())) {
            parentCodeTarget = org.getParent().getDeptCode().trim();
        }
        return parentCodeTarget;
    }

    private static void indexOrgs(
        List<OrganizationNode> orgs,
        Map<String, List<OrganizationNode>> byLowerCode,
        Map<Long, OrganizationNode> byId
    ) {
        for (OrganizationNode org : orgs) {
            if (org.getId() != null) {
                byId.put(org.getId(), org);
            }
            String code = DepartmentCodePolicy.normalize(org.getDeptCode());
            if (code != null) {
                byLowerCode.computeIfAbsent(code.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(org);
            }
        }
    }

    private static List<OrganizationNode> cloneOrgsForPreview(List<OrganizationNode> source) {
        Map<Long, OrganizationNode> clonedById = new HashMap<>();
        List<OrganizationNode> clones = new ArrayList<>(source.size());
        for (OrganizationNode org : source) {
            OrganizationNode copy = shallowCopyOrg(org);
            clones.add(copy);
            if (copy.getId() != null) {
                clonedById.put(copy.getId(), copy);
            }
        }
        for (int i = 0; i < source.size(); i++) {
            OrganizationNode origParent = source.get(i).getParent();
            if (origParent != null) {
                OrganizationNode parentCopy = origParent.getId() != null ? clonedById.get(origParent.getId()) : null;
                clones.get(i).setParent(parentCopy != null ? parentCopy : shallowCopyOrg(origParent));
            }
        }
        return clones;
    }

    private static OrganizationNode shallowCopyOrg(OrganizationNode src) {
        OrganizationNode copy = new OrganizationNode();
        copy.setId(src.getId());
        copy.setName(src.getName());
        copy.setDeptCode(src.getDeptCode());
        copy.setParentCode(src.getParentCode());
        copy.setRoot(src.isRoot());
        copy.setStatus(src.getStatus());
        copy.setMdmParentCode(src.getMdmParentCode());
        copy.setOrgCode(src.getOrgCode());
        copy.setMdmType(src.getMdmType());
        return copy;
    }

    private static List<AdminKeycloakUser> cloneUsersForPreview(List<AdminKeycloakUser> source) {
        List<AdminKeycloakUser> clones = new ArrayList<>(source.size());
        for (AdminKeycloakUser u : source) {
            AdminKeycloakUser copy = new AdminKeycloakUser();
            copy.setId(u.getId());
            copy.setKeycloakId(u.getKeycloakId());
            copy.setUsername(u.getUsername());
            copy.setFullName(u.getFullName());
            copy.setDeptCode(u.getDeptCode());
            copy.setDeptName(u.getDeptName());
            copy.setEnabled(u.isEnabled());
            copy.setMdmEnabled(u.getMdmEnabled());
            copy.setSourceSystem(u.getSourceSystem());
            copy.setPersonCode(u.getPersonCode());
            clones.add(copy);
        }
        return clones;
    }

    /**
     * Row-level atomic rollback (P1 rule verbatim):
     * restores a migrated row ONLY IF every migrated field on that row still equals its migrated target value.
     * If ANY migrated field was modified by business afterward, skips the ENTIRE row and marks {@code SKIPPED_MODIFIED}.
     */
    @Transactional
    public RollbackResult rollback(String batchId, String operator) {
        String normalizedBatch = DepartmentCodePolicy.normalize(batchId);
        if (normalizedBatch == null) {
            throw new DepartmentCodeException("BATCH_ID_REQUIRED", HttpStatus.BAD_REQUEST, "回退必须提供 batchId");
        }
        String actor = StringUtils.defaultIfBlank(operator, "system");
        userRepository.lockDirectoryWriter();

        List<AdminDeptMigrationRowLog> logs = rowLogRepository.findByBatchIdOrderByIdDesc(normalizedBatch);
        if (logs == null || logs.isEmpty()) {
            throw new DepartmentCodeException("BATCH_NOT_FOUND", HttpStatus.NOT_FOUND, "未找到迁移批次记录: " + normalizedBatch);
        }

        int rolledBack = 0;
        int skippedModified = 0;
        int alreadyRolledBack = 0;
        int conflicts = 0;
        List<RollbackRowOutcome> items = new ArrayList<>();

        for (AdminDeptMigrationRowLog entry : logs) {
            if (AdminDeptMigrationRowLog.STATUS_ROLLED_BACK.equals(entry.getStatus())) {
                alreadyRolledBack++;
                items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), "该行已完成回退"));
                continue;
            }
            if (!AdminDeptMigrationRowLog.STATUS_MIGRATED.equals(entry.getStatus())) {
                items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
                continue;
            }

            Map<String, String> original = readJsonMap(entry.getOriginalValuesJson());
            Map<String, String> target = readJsonMap(entry.getTargetValuesJson());
            Long pk = parseLong(entry.getRowPk());
            if (pk == null) {
                entry.setStatus(AdminDeptMigrationRowLog.STATUS_SKIPPED_MODIFIED);
                entry.setDetail("无效主键: " + entry.getRowPk());
                rowLogRepository.save(entry);
                skippedModified++;
                items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
                continue;
            }

            if (TABLE_ADMIN_KEYCLOAK_USER.equals(entry.getTableName())) {
                Optional<AdminKeycloakUser> liveOpt = userRepository.findById(pk);
                if (liveOpt.isEmpty()) {
                    entry.setStatus(AdminDeptMigrationRowLog.STATUS_SKIPPED_MODIFIED);
                    entry.setDetail("账号记录已删除，跳过整行回退");
                    rowLogRepository.save(entry);
                    skippedModified++;
                    items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
                    continue;
                }
                AdminKeycloakUser live = liveOpt.orElseThrow();
                Map<String, String> currentValues = new LinkedHashMap<>();
                currentValues.put("dept_code", live.getDeptCode());
                currentValues.put("dept_name", live.getDeptName());

                if (allTargetFieldsEqual(currentValues, original, target.keySet())) {
                    entry.setStatus(AdminDeptMigrationRowLog.STATUS_ROLLED_BACK);
                    entry.setRolledBackAt(Instant.now());
                    entry.setDetail("当前值已等于迁移前原值，视为已恢复");
                    rowLogRepository.save(entry);
                    alreadyRolledBack++;
                    items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
                    continue;
                }
                List<String> modifiedFields = findModifiedFields(currentValues, target);
                if (!modifiedFields.isEmpty()) {
                    // P1 rule: ANY migrated field changed by business -> skip ENTIRE row, never split!
                    entry.setStatus(AdminDeptMigrationRowLog.STATUS_SKIPPED_MODIFIED);
                    entry.setDetail("业务在迁移后修改了字段 " + modifiedFields + "，已按行跳过以防拆分记录");
                    rowLogRepository.save(entry);
                    skippedModified++;
                    items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
                    continue;
                }
                if (target.containsKey("dept_code")) {
                    live.setDeptCode(original.get("dept_code"));
                }
                if (target.containsKey("dept_name")) {
                    live.setDeptName(original.get("dept_name"));
                }
                userRepository.save(live);
                entry.setStatus(AdminDeptMigrationRowLog.STATUS_ROLLED_BACK);
                entry.setRolledBackAt(Instant.now());
                entry.setDetail("已原子恢复全部迁移字段");
                rowLogRepository.save(entry);
                rolledBack++;
                items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
            } else if (TABLE_ORGANIZATION_NODE.equals(entry.getTableName())) {
                Optional<OrganizationNode> liveOpt = organizationRepository.findById(pk);
                if (liveOpt.isEmpty()) {
                    entry.setStatus(AdminDeptMigrationRowLog.STATUS_SKIPPED_MODIFIED);
                    entry.setDetail("组织记录已删除，跳过整行回退");
                    rowLogRepository.save(entry);
                    skippedModified++;
                    items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
                    continue;
                }
                OrganizationNode live = liveOpt.orElseThrow();
                Map<String, String> currentValues = new LinkedHashMap<>();
                currentValues.put("dept_code", live.getDeptCode());
                currentValues.put("parent_code", live.getParentCode());

                if (allTargetFieldsEqual(currentValues, original, target.keySet())) {
                    entry.setStatus(AdminDeptMigrationRowLog.STATUS_ROLLED_BACK);
                    entry.setRolledBackAt(Instant.now());
                    entry.setDetail("当前值已等于迁移前原值，视为已恢复");
                    rowLogRepository.save(entry);
                    alreadyRolledBack++;
                    items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
                    continue;
                }
                List<String> modifiedFields = findModifiedFields(currentValues, target);
                if (!modifiedFields.isEmpty()) {
                    entry.setStatus(AdminDeptMigrationRowLog.STATUS_SKIPPED_MODIFIED);
                    entry.setDetail("业务在迁移后修改了字段 " + modifiedFields + "，已按行跳过以防拆分记录");
                    rowLogRepository.save(entry);
                    skippedModified++;
                    items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
                    continue;
                }
                String restoredCode = original.get("dept_code");
                if (StringUtils.isNotBlank(restoredCode)) {
                    boolean occupied = organizationRepository
                        .findAllByDeptCodeIgnoreCase(restoredCode)
                        .stream()
                        .anyMatch(other -> other != null && !Objects.equals(other.getId(), live.getId()));
                    if (occupied) {
                        entry.setStatus(AdminDeptMigrationRowLog.STATUS_CONFLICT);
                        entry.setDetail("原编码 [" + restoredCode + "] 已被其他组织占用，无法回退");
                        rowLogRepository.save(entry);
                        conflicts++;
                        items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
                        continue;
                    }
                }
                if (target.containsKey("dept_code")) {
                    live.setDeptCode(original.get("dept_code"));
                }
                if (target.containsKey("parent_code")) {
                    live.setParentCode(original.get("parent_code"));
                }
                organizationRepository.save(live);
                entry.setStatus(AdminDeptMigrationRowLog.STATUS_ROLLED_BACK);
                entry.setRolledBackAt(Instant.now());
                entry.setDetail("已原子恢复全部迁移字段");
                rowLogRepository.save(entry);
                rolledBack++;
                items.add(new RollbackRowOutcome(entry.getTableName(), entry.getRowPk(), entry.getStatus(), entry.getDetail()));
            }
        }

        AdminDeptUnificationState state = loadStateOrDefault();
        state.setUnificationMode(DepartmentCodePolicy.MODE_COMPAT);
        state.setOperator(actor);
        state.setUpdatedAt(Instant.now());
        state.setNotes(
            "rollback batch=" + normalizedBatch + " rolledBack=" + rolledBack + " skippedModified=" + skippedModified + " conflicts=" + conflicts
        );
        stateRepository.save(state);
        LOG.info(
            "[dept-unify] rollback batch={} actor={} rolledBack={} skippedModified={} already={} conflicts={}",
            normalizedBatch,
            actor,
            rolledBack,
            skippedModified,
            alreadyRolledBack,
            conflicts
        );
        return new RollbackResult(normalizedBatch, state.getUnificationMode(), rolledBack, skippedModified, alreadyRolledBack, conflicts, items);
    }

    /**
     * Marks {@code DEPT_CODE_UNIFIED=COMPLETE} ONLY IF zero blocking conflicts and zero unmigrated legacy numeric IDs remain.
     */
    @Transactional
    public CompleteResult complete(String operator) {
        String actor = StringUtils.defaultIfBlank(operator, "system");
        userRepository.lockDirectoryWriter();

        AdminDeptUnificationState state = loadStateOrDefault();
        UnificationReport report = buildReport(state, sortedOrgs(), sortedUsers());
        int remaining = report.summary().blockingConflicts() + report.summary().convertibleLegacyUserDepts();
        if (remaining > 0) {
            throw new DepartmentCodeException(
                "DEPT_UNIFICATION_BLOCKED",
                HttpStatus.CONFLICT,
                "仍存在 " + remaining + " 项未解决的部门编码冲突或待转换旧 ID，禁止切换为 COMPLETE"
            );
        }

        Instant now = Instant.now();
        state.setUnificationMode(DepartmentCodePolicy.MODE_COMPLETE);
        state.setOperator(actor);
        state.setUpdatedAt(now);
        state.setNotes("DEPT_CODE_UNIFIED=COMPLETE verified with 0 remaining conflicts");
        stateRepository.save(state);
        LOG.info("[dept-unify] completed by actor={} at={}", actor, now);
        return new CompleteResult(DepartmentCodePolicy.MODE_COMPLETE, now, actor, 0);
    }

    private UnificationReport buildReport(
        AdminDeptUnificationState state,
        List<OrganizationNode> orgs,
        List<AdminKeycloakUser> users
    ) {
        List<ConflictItem> conflicts = new ArrayList<>();
        Map<String, List<OrganizationNode>> byLowerCode = new HashMap<>();
        Map<Long, OrganizationNode> byId = new HashMap<>();

        int missingOrgCodes = 0;
        int invalidOrgCodes = 0;
        int duplicateOrgCodes = 0;
        int numericIdCollisions = 0;
        int convertibleLegacyUserDepts = 0;
        int unknownUserDepts = 0;
        int disabledUserDepts = 0;
        int localUsernameConflicts = 0;
        int mdmDisabledDtsEnabledUsers = 0;

        for (OrganizationNode org : orgs) {
            if (org.getId() != null) {
                byId.put(org.getId(), org);
            }
            String code = DepartmentCodePolicy.normalize(org.getDeptCode());
            if (code == null) {
                missingOrgCodes++;
                boolean parentIsMdm = org.getParent() != null && DepartmentCodePolicy.isStrictlyMdmManaged(org.getParent());
                conflicts.add(new ConflictItem(
                    "MISSING_ORG_DEPT_CODE",
                    "BLOCKING",
                    TABLE_ORGANIZATION_NODE,
                    String.valueOf(org.getId()),
                    "dept_code",
                    null,
                    DepartmentCodePolicy.LOCAL_PREFIX + "*",
                    parentIsMdm
                        ? "组织 [" + org.getName() + "] 缺少标准部门编码（且挂在 MDM 部门下，建议先确认归属再补齐本地编码）"
                        : "组织 [" + org.getName() + "] 缺少标准部门编码，可通过迁移自动生成 DTS- 编码"
                ));
            } else {
                if (!DepartmentCodePolicy.isValidFormat(code)) {
                    invalidOrgCodes++;
                    conflicts.add(new ConflictItem(
                        "INVALID_ORG_DEPT_CODE",
                        "BLOCKING",
                        TABLE_ORGANIZATION_NODE,
                        String.valueOf(org.getId()),
                        "dept_code",
                        code,
                        null,
                        "组织 [" + org.getName() + "] 的部门编码格式非法或超长"
                    ));
                }
                byLowerCode.computeIfAbsent(code.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(org);
            }
        }

        // Global case-insensitive duplicate deptCode check
        for (Map.Entry<String, List<OrganizationNode>> entry : byLowerCode.entrySet()) {
            List<OrganizationNode> group = entry.getValue();
            if (group.size() > 1) {
                for (OrganizationNode dup : group) {
                    duplicateOrgCodes++;
                    conflicts.add(new ConflictItem(
                        "DUPLICATE_ORG_DEPT_CODE",
                        "BLOCKING",
                        TABLE_ORGANIZATION_NODE,
                        String.valueOf(dup.getId()),
                        "dept_code",
                        dup.getDeptCode(),
                        null,
                        "部门编码 [" + dup.getDeptCode() + "] 与其他组织全局重名（含仅大小写不同），共命中 " + group.size() + " 个组织"
                    ));
                }
            }
        }

        // Org-level numeric ID vs deptCode collisions (org A's deptCode == String.valueOf(org B.id))
        for (OrganizationNode org : orgs) {
            String code = DepartmentCodePolicy.normalize(org.getDeptCode());
            if (code != null && DepartmentCodePolicy.isNumericId(code)) {
                OrganizationNode idOwner = byId.get(Long.parseLong(code));
                if (idOwner != null && !Objects.equals(idOwner.getId(), org.getId())) {
                    numericIdCollisions++;
                    conflicts.add(new ConflictItem(
                        "NUMERIC_ID_DEPT_CODE_COLLISION",
                        "BLOCKING",
                        TABLE_ORGANIZATION_NODE,
                        String.valueOf(org.getId()),
                        "dept_code",
                        code,
                        null,
                        "组织 [" + org.getName() + "] 的标准编码 [" + code + "] 与组织 [" + idOwner.getName() + "](id=" + idOwner.getId() + ") 的节点 ID 重号"
                    ));
                }
            }
        }

        // User-level scans
        Map<String, List<AdminKeycloakUser>> usersByLowerUsername = new HashMap<>();
        for (AdminKeycloakUser user : users) {
            String uname = DepartmentCodePolicy.normalize(user.getUsername());
            if (uname != null) {
                usersByLowerUsername.computeIfAbsent(uname.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(user);
            }
            if (user.getMdmEnabled() == 0 && user.isEnabled()) {
                mdmDisabledDtsEnabledUsers++;
                conflicts.add(new ConflictItem(
                    "MDM_DISABLED_DTS_ENABLED",
                    "REVIEW",
                    TABLE_ADMIN_KEYCLOAK_USER,
                    String.valueOf(user.getId()),
                    "mdm_enabled",
                    "mdm_enabled=0,enabled=true",
                    null,
                    "账号 [" + user.getUsername() + "] 院级已停用但 DTS 账号仍启用（D36：部门由 DTS 维护，请复核）"
                ));
            }

            String rawDept = DepartmentCodePolicy.normalize(user.getDeptCode());
            if (rawDept == null) {
                continue;
            }
            DepartmentAuthorityResolver.ResolutionResult res = DepartmentAuthorityResolver.resolveWithIndex(
                rawDept,
                byLowerCode,
                byId,
                false,
                false
            );
            switch (res.status()) {
                case AMBIGUOUS_COLLISION -> {
                    numericIdCollisions++;
                    conflicts.add(new ConflictItem(
                        "NUMERIC_ID_DEPT_CODE_COLLISION",
                        "BLOCKING",
                        TABLE_ADMIN_KEYCLOAK_USER,
                        String.valueOf(user.getId()),
                        "dept_code",
                        rawDept,
                        null,
                        "账号 [" + user.getUsername() + "] 的部门值 [" + rawDept + "] " + res.message()
                    ));
                }
                case DUPLICATE_CODE -> {
                    conflicts.add(new ConflictItem(
                        "DUPLICATE_ORG_DEPT_CODE",
                        "BLOCKING",
                        TABLE_ADMIN_KEYCLOAK_USER,
                        String.valueOf(user.getId()),
                        "dept_code",
                        rawDept,
                        null,
                        "账号 [" + user.getUsername() + "] 的部门编码 [" + rawDept + "] 对应多个重复组织"
                    ));
                }
                case RESOLVED_BY_LEGACY_ID -> {
                    OrganizationNode target = res.organization();
                    String targetCode = target == null ? null : DepartmentCodePolicy.normalize(target.getDeptCode());
                    if (target != null && !Objects.equals(targetCode, rawDept)) {
                        convertibleLegacyUserDepts++;
                        conflicts.add(new ConflictItem(
                            "USER_LEGACY_NUMERIC_DEPT_ID",
                            "CONVERTIBLE",
                            TABLE_ADMIN_KEYCLOAK_USER,
                            String.valueOf(user.getId()),
                            "dept_code",
                            rawDept,
                            targetCode != null ? targetCode : DepartmentCodePolicy.LOCAL_PREFIX + "*",
                            "账号 [" + user.getUsername() + "] 当前使用旧组织 ID [" + rawDept + "]，可无歧义转换至 [" + target.getName() + "]"
                        ));
                    }
                    if (target != null && !DepartmentCodePolicy.isAssignableDepartment(target)) {
                        disabledUserDepts++;
                        conflicts.add(new ConflictItem(
                            "USER_DISABLED_DEPT_CODE",
                            "REVIEW",
                            TABLE_ADMIN_KEYCLOAK_USER,
                            String.valueOf(user.getId()),
                            "dept_code",
                            rawDept,
                            null,
                            "账号 [" + user.getUsername() + "] 指向已停用或根组织 [" + target.getName() + "]"
                        ));
                    }
                }
                case RESOLVED_BY_CODE -> {
                    if (res.organization() != null && !DepartmentCodePolicy.isAssignableDepartment(res.organization())) {
                        disabledUserDepts++;
                        conflicts.add(new ConflictItem(
                            "USER_DISABLED_DEPT_CODE",
                            "REVIEW",
                            TABLE_ADMIN_KEYCLOAK_USER,
                            String.valueOf(user.getId()),
                            "dept_code",
                            rawDept,
                            null,
                            "账号 [" + user.getUsername() + "] 所属部门 [" + res.organization().getName() + "] 已停用或为根节点"
                        ));
                    }
                }
                case NOT_FOUND -> {
                    unknownUserDepts++;
                    conflicts.add(new ConflictItem(
                        "USER_UNKNOWN_DEPT_CODE",
                        "BLOCKING",
                        TABLE_ADMIN_KEYCLOAK_USER,
                        String.valueOf(user.getId()),
                        "dept_code",
                        rawDept,
                        null,
                        "账号 [" + user.getUsername() + "] 的部门值 [" + rawDept + "] 在组织目录中不存在"
                    ));
                }
                default -> {}
            }
        }

        // Local username conflicts (duplicate lower-case usernames or unlinked local-vs-MDM collision)
        for (Map.Entry<String, List<AdminKeycloakUser>> entry : usersByLowerUsername.entrySet()) {
            if (entry.getValue().size() > 1) {
                for (AdminKeycloakUser u : entry.getValue()) {
                    localUsernameConflicts++;
                    conflicts.add(new ConflictItem(
                        "LOCAL_USERNAME_CONFLICT",
                        "BLOCKING",
                        TABLE_ADMIN_KEYCLOAK_USER,
                        String.valueOf(u.getId()),
                        "username",
                        u.getUsername(),
                        null,
                        "存在同名账号冲突（忽略大小写）: " + u.getUsername()
                    ));
                }
            }
        }

        int blockingCount = (int) conflicts.stream().filter(c -> "BLOCKING".equals(c.severity())).count();
        ReportSummary summary = new ReportSummary(
            orgs.size(),
            users.size(),
            missingOrgCodes,
            invalidOrgCodes,
            duplicateOrgCodes,
            numericIdCollisions,
            convertibleLegacyUserDepts,
            unknownUserDepts,
            disabledUserDepts,
            localUsernameConflicts,
            mdmDisabledDtsEnabledUsers,
            blockingCount
        );
        return new UnificationReport(
            state.getUnificationMode(),
            state.getLastBatchId(),
            state.getUpdatedAt(),
            state.getOperator(),
            summary,
            conflicts
        );
    }

    private AdminDeptUnificationState loadStateOrDefault() {
        return stateRepository
            .findById(AdminDeptUnificationState.SINGLETON_ID)
            .orElseGet(() -> {
                AdminDeptUnificationState fresh = new AdminDeptUnificationState();
                fresh.setId(AdminDeptUnificationState.SINGLETON_ID);
                fresh.setUnificationMode(DepartmentCodePolicy.MODE_COMPAT);
                fresh.setOperator("system");
                fresh.setUpdatedAt(Instant.now());
                return fresh;
            });
    }

    private List<OrganizationNode> sortedOrgs() {
        List<OrganizationNode> list = new ArrayList<>(organizationRepository.findAll());
        list.sort(Comparator.comparing(o -> o.getId() == null ? Long.MAX_VALUE : o.getId()));
        return list;
    }

    private List<AdminKeycloakUser> sortedUsers() {
        List<AdminKeycloakUser> list = new ArrayList<>(userRepository.findAll());
        list.sort(Comparator.comparing(u -> u.getId() == null ? Long.MAX_VALUE : u.getId()));
        return list;
    }

    private void saveRowLog(
        String batchId,
        String tableName,
        String rowPk,
        Map<String, String> original,
        Map<String, String> target,
        String status,
        String detail
    ) {
        AdminDeptMigrationRowLog logRow = new AdminDeptMigrationRowLog();
        logRow.setBatchId(batchId);
        logRow.setTableName(tableName);
        logRow.setRowPk(rowPk);
        logRow.setOriginalValuesJson(writeJsonMap(original));
        logRow.setTargetValuesJson(writeJsonMap(target));
        logRow.setStatus(status);
        logRow.setDetail(detail);
        logRow.setMigratedAt(Instant.now());
        rowLogRepository.save(logRow);
    }

    private String writeJsonMap(Map<String, String> map) {
        try {
            return objectMapper.writeValueAsString(map == null ? Map.of() : map);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法序列化迁移行快照", ex);
        }
    }

    private Map<String, String> readJsonMap(String json) {
        if (StringUtils.isBlank(json)) {
            return Map.of();
        }
        try {
            Map<String, String> parsed = objectMapper.readValue(json, STRING_MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法解析迁移行快照 JSON", ex);
        }
    }

    private static List<String> findModifiedFields(Map<String, String> currentValues, Map<String, String> expectedTarget) {
        List<String> modified = new ArrayList<>();
        for (Map.Entry<String, String> entry : expectedTarget.entrySet()) {
            String field = entry.getKey();
            String current = currentValues.get(field);
            String target = entry.getValue();
            if (!Objects.equals(current, target)) {
                modified.add(field);
            }
        }
        return modified;
    }

    private static boolean allTargetFieldsEqual(
        Map<String, String> currentValues,
        Map<String, String> originalValues,
        Set<String> migratedFields
    ) {
        for (String field : migratedFields) {
            if (!Objects.equals(currentValues.get(field), originalValues.get(field))) {
                return false;
            }
        }
        return !migratedFields.isEmpty();
    }

    private static Long parseLong(String value) {
        try {
            return value == null ? null : Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
