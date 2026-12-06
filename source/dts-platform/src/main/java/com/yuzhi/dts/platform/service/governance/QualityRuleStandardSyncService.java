package com.yuzhi.dts.platform.service.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.domain.governance.GovRuleVersion;
import com.yuzhi.dts.platform.domain.governance.StdCodeDirectory;
import com.yuzhi.dts.platform.domain.governance.StdCodeValue;
import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleVersionRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeDirectoryRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeValueRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.DepartmentUtils;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.governance.dto.QualityRuleDto;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Pure State-Pull standard-to-quality-rule generation and sync service (v2.2.5 S7/T01).
 * DataStandardService never pushes into Quality; Quality pulls DataStandard state on demand and on schedule.
 */
@Service
@Transactional
public class QualityRuleStandardSyncService {

    private static final Logger log = LoggerFactory.getLogger(QualityRuleStandardSyncService.class);
    private static final Pattern SAFE_IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Set<DataStandardStatus> INACTIVE_STANDARD_STATUSES = Set.of(
        DataStandardStatus.DEPRECATED,
        DataStandardStatus.RETIRED,
        DataStandardStatus.ARCHIVED
    );
    /** Legacy row limit formerly appended to generated SQL; retained only for legacy drift detection. */
    static final int VIOLATION_ROW_LIMIT = QualityDatasetStatementExecutor.MAX_FAILURE_SAMPLES;
    private static final Pattern LEGACY_VIOLATION_LIMIT_SUFFIX = Pattern.compile(
        "(?is)\\bLIMIT\\s+" + VIOLATION_ROW_LIMIT + "\\s*;?\\s*$"
    );

    private final DataStandardRepository standardRepo;
    private final CatalogDatasetRepository datasetRepo;
    private final GovRuleRepository ruleRepo;
    private final GovRuleVersionRepository versionRepo;
    private final GovRuleBindingRepository bindingRepo;
    private final ObjectMapper objectMapper;
    private final StdCodeDirectoryRepository codeDirectoryRepo;
    private final StdCodeValueRepository codeValueRepo;
    @Nullable
    private final QualityDatasetReadGuard datasetReadGuard;
    @Nullable
    private final DefaultLakeDatasetGuard defaultLakeDatasetGuard;
    @Nullable
    private final QualityRulePreflightService preflight;
    @Nullable
    private final QualityEffectiveDepartmentResolver departmentResolver;
    @Nullable
    private final InfraDataSourceRepository infraDataSourceRepo;
    @Nullable
    private final AccessChecker accessChecker;
    @Nullable
    private final OrganizationVisibilityService organizationVisibilityService;

    public QualityRuleStandardSyncService(
        DataStandardRepository standardRepo,
        CatalogDatasetRepository datasetRepo,
        GovRuleRepository ruleRepo,
        GovRuleVersionRepository versionRepo,
        GovRuleBindingRepository bindingRepo,
        ObjectMapper objectMapper
    ) {
        this(standardRepo, datasetRepo, ruleRepo, versionRepo, bindingRepo, objectMapper, null, null);
    }

    public QualityRuleStandardSyncService(
        DataStandardRepository standardRepo,
        CatalogDatasetRepository datasetRepo,
        GovRuleRepository ruleRepo,
        GovRuleVersionRepository versionRepo,
        GovRuleBindingRepository bindingRepo,
        ObjectMapper objectMapper,
        @Nullable StdCodeDirectoryRepository codeDirectoryRepo,
        @Nullable StdCodeValueRepository codeValueRepo
    ) {
        this(
            standardRepo,
            datasetRepo,
            ruleRepo,
            versionRepo,
            bindingRepo,
            objectMapper,
            codeDirectoryRepo,
            codeValueRepo,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
    }

    @Autowired
    public QualityRuleStandardSyncService(
        DataStandardRepository standardRepo,
        CatalogDatasetRepository datasetRepo,
        GovRuleRepository ruleRepo,
        GovRuleVersionRepository versionRepo,
        GovRuleBindingRepository bindingRepo,
        ObjectMapper objectMapper,
        @Nullable StdCodeDirectoryRepository codeDirectoryRepo,
        @Nullable StdCodeValueRepository codeValueRepo,
        @Nullable QualityDatasetReadGuard datasetReadGuard,
        @Nullable DefaultLakeDatasetGuard defaultLakeDatasetGuard,
        @Nullable QualityRulePreflightService preflight,
        @Nullable QualityEffectiveDepartmentResolver departmentResolver,
        @Nullable InfraDataSourceRepository infraDataSourceRepo,
        @Nullable AccessChecker accessChecker,
        @Nullable OrganizationVisibilityService organizationVisibilityService
    ) {
        this.standardRepo = standardRepo;
        this.datasetRepo = datasetRepo;
        this.ruleRepo = ruleRepo;
        this.versionRepo = versionRepo;
        this.bindingRepo = bindingRepo;
        this.objectMapper = objectMapper;
        this.codeDirectoryRepo = codeDirectoryRepo;
        this.codeValueRepo = codeValueRepo;
        this.datasetReadGuard = datasetReadGuard;
        this.defaultLakeDatasetGuard = defaultLakeDatasetGuard;
        this.preflight = preflight;
        this.departmentResolver = departmentResolver;
        this.infraDataSourceRepo = infraDataSourceRepo;
        this.accessChecker = accessChecker;
        this.organizationVisibilityService = organizationVisibilityService;
    }

    public QualityRuleDto generateFromStandard(
        UUID standardId,
        UUID datasetId,
        String columnName,
        Boolean autoSyncStandard,
        Boolean alertEnabled,
        String alertOwnerLogin,
        String actor
    ) {
        return generateFromStandard(
            standardId,
            datasetId,
            columnName,
            autoSyncStandard,
            alertEnabled,
            alertOwnerLogin,
            actor,
            null
        );
    }

    public QualityRuleDto generateFromStandard(
        UUID standardId,
        UUID datasetId,
        String columnName,
        Boolean autoSyncStandard,
        Boolean alertEnabled,
        String alertOwnerLogin,
        String actor,
        @Nullable String activeDeptHeader
    ) {
        if (standardId == null || datasetId == null || !StringUtils.hasText(columnName)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "standardId、datasetId 与 columnName 不能为空");
        }
        String cleanCol = columnName.trim();
        if (!SAFE_IDENT.matcher(cleanCol).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "列名格式不合法：" + cleanCol);
        }
        DataStandard std = standardRepo
            .findById(standardId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据标准不存在"));
        if (isInactiveStandard(std)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数据标准已停用或归档，不可生成质量规则：" + std.getStatus());
        }
        CatalogDataset dataset = datasetReadGuard != null
            ? datasetReadGuard.requireReadable(datasetId, activeDeptHeader)
            : datasetRepo
                .findById(datasetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在"));

        String ownerDept = enforceOwnerDept(dataset, activeDeptHeader);
        String dialect = resolveDatasetDialect(dataset);
        String tableRef = resolveTableRef(dataset, dialect);
        String sql = buildStandardCheckSql(std, tableRef, cleanCol, dialect);
        if (preflight != null) {
            preflight.requireValid(datasetId, Map.of("sql", sql), activeDeptHeader);
        }
        String code = "STD-" + sanitizeCode(std.getCode()) + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);

        GovRule rule = new GovRule();
        rule.setCode(code);
        rule.setName("标准校验：" + std.getName() + " (" + cleanCol + ")");
        rule.setType("STANDARD_DERIVED");
        rule.setCategory(Boolean.FALSE.equals(std.getNullable()) ? "COMPLETENESS" : "CONFORMITY");
        rule.setDescription(buildDescription(std, cleanCol));
        rule.setDatasetId(datasetId);
        rule.setOwner(StringUtils.hasText(std.getOwner()) ? std.getOwner() : actor);
        rule.setOwnerDept(ownerDept);
        rule.setSeverity("HIGH");
        rule.setDataLevel(dataset.getClassification());
        rule.setExecutor(isHiveDialect(dialect) ? "INCEPTOR" : "PG_SQL");
        rule.setEnabled(Boolean.TRUE);
        rule.setTemplate(Boolean.FALSE);
        rule.setSourceStandardId(std.getId());
        rule.setSourceStandardVersion(std.getCurrentVersion());
        rule.setAutoSyncStandard(autoSyncStandard == null || Boolean.TRUE.equals(autoSyncStandard));
        rule.setAlertEnabled(alertEnabled == null || Boolean.TRUE.equals(alertEnabled));
        rule.setAlertOwnerLogin(StringUtils.hasText(alertOwnerLogin) ? alertOwnerLogin.trim() : rule.getOwner());
        rule = ruleRepo.save(rule);

        GovRuleVersion version = new GovRuleVersion();
        version.setRule(rule);
        version.setVersion(1);
        version.setStatus("PUBLISHED");
        version.setDefinition(serializeDefinition(sql, std, cleanCol));
        version.setApprovedBy(actor);
        version.setApprovedAt(Instant.now());
        version.setNotes("由数据标准 " + std.getCode() + " (" + std.getCurrentVersion() + ") 自动生成");
        version = versionRepo.save(version);

        GovRuleBinding binding = new GovRuleBinding();
        binding.setRuleVersion(version);
        binding.setDatasetId(datasetId);
        binding.setScopeType("DATASET");
        binding.setFieldRefs(cleanCol);
        bindingRepo.save(binding);

        rule.setLatestVersion(version);
        rule = ruleRepo.save(rule);
        return GovernanceMapper.toDto(rule);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listStandardDrift() {
        return listStandardDrift(null);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listStandardDrift(@Nullable String activeDeptHeader) {
        String activeDept = resolveActiveDept(activeDeptHeader);
        boolean instituteScope = hasInstituteScope();
        UUID defaultLakeSourceId = resolveDefaultLakeSourceId();
        List<GovRule> linked = ruleRepo
            .findAll()
            .stream()
            .filter(r -> r.getSourceStandardId() != null)
            .filter(r -> isRuleVisible(r, activeDept, instituteScope, defaultLakeSourceId))
            .toList();
        List<Map<String, Object>> result = new ArrayList<>();
        for (GovRule rule : linked) {
            DataStandard std = standardRepo.findById(rule.getSourceStandardId()).orElse(null);
            String currentStdVer = std != null ? std.getCurrentVersion() : null;
            boolean inactive = std == null || isInactiveStandard(std);
            boolean versionChanged = std != null && !Objects.equals(rule.getSourceStandardVersion(), currentStdVer);
            boolean legacyLimitDrifted = !inactive && hasLegacyViolationRowLimit(rule);
            boolean definitionDrifted = false;
            String driftReason = null;
            if (!inactive) {
                try {
                    definitionDrifted = isDefinitionSqlDrifted(rule, std);
                } catch (ResponseStatusException ex) {
                    definitionDrifted = true;
                    driftReason = "CODE_SET_INVALID";
                }
            } else if (Boolean.TRUE.equals(rule.getEnabled())) {
                driftReason = std == null ? "STANDARD_MISSING" : "STANDARD_" + std.getStatus().name();
            }
            if (driftReason == null) {
                if (versionChanged) {
                    driftReason = "VERSION_CHANGED";
                } else if (legacyLimitDrifted) {
                    driftReason = "LEGACY_LIMIT_REMOVED";
                } else if (definitionDrifted) {
                    driftReason = "DEFINITION_CHANGED";
                }
            }
            boolean drifted =
                versionChanged ||
                legacyLimitDrifted ||
                definitionDrifted ||
                (inactive && Boolean.TRUE.equals(rule.getEnabled()));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ruleId", rule.getId());
            m.put("ruleCode", rule.getCode());
            m.put("ruleName", rule.getName());
            m.put("ruleEnabled", Boolean.TRUE.equals(rule.getEnabled()));
            m.put("sourceStandardId", rule.getSourceStandardId());
            m.put("sourceStandardCode", std != null ? std.getCode() : null);
            m.put("sourceStandardName", std != null ? std.getName() : null);
            m.put("standardStatus", std != null && std.getStatus() != null ? std.getStatus().name() : "MISSING");
            m.put("syncedVersion", rule.getSourceStandardVersion());
            m.put("latestStandardVersion", currentStdVer);
            m.put("autoSyncStandard", Boolean.TRUE.equals(rule.getAutoSyncStandard()));
            m.put("legacyLimitDrifted", legacyLimitDrifted);
            m.put("definitionDrifted", definitionDrifted);
            m.put("driftReason", driftReason);
            m.put("drifted", drifted);
            result.add(m);
        }
        return result;
    }

    public Map<String, Object> syncDriftedStandards(UUID targetRuleId, boolean force, String actor) {
        return syncDriftedStandards(targetRuleId, force, actor, null);
    }

    public Map<String, Object> syncDriftedStandards(
        UUID targetRuleId,
        boolean force,
        String actor,
        @Nullable String activeDeptHeader
    ) {
        return syncDriftedStandardsInternal(targetRuleId, force, actor, activeDeptHeader, true);
    }

    private Map<String, Object> syncDriftedStandardsInternal(
        @Nullable UUID targetRuleId,
        boolean force,
        String actor,
        @Nullable String activeDeptHeader,
        boolean applyUserScope
    ) {
        String activeDept = applyUserScope ? resolveActiveDept(activeDeptHeader) : null;
        boolean instituteScope = !applyUserScope || hasInstituteScope();
        UUID defaultLakeSourceId = applyUserScope ? resolveDefaultLakeSourceId() : null;

        List<GovRule> allLinked = ruleRepo
            .findAll()
            .stream()
            .filter(r -> r.getSourceStandardId() != null)
            .filter(r -> targetRuleId == null || targetRuleId.equals(r.getId()))
            .toList();

        if (applyUserScope && accessChecker != null) {
            if (targetRuleId != null) {
                for (GovRule candidate : allLinked) {
                    if (!isRuleVisible(candidate, activeDept, instituteScope, defaultLakeSourceId)) {
                        throw new AccessDeniedException("当前账号无权同步该质量规则");
                    }
                    if (!instituteScope && !hasDepartmentScope()) {
                        throw new AccessDeniedException("当前账号无权维护质量规则");
                    }
                }
            }
            allLinked = allLinked
                .stream()
                .filter(r -> isRuleVisible(r, activeDept, instituteScope, defaultLakeSourceId))
                .toList();
        }
        List<GovRule> candidates = allLinked;

        int checked = 0;
        int updated = 0;
        int drifted = 0;
        int disabled = 0;
        int failed = 0;
        List<Map<String, Object>> details = new ArrayList<>();
        List<Map<String, Object>> failures = new ArrayList<>();

        for (GovRule rule : candidates) {
            checked++;
            DataStandard std = standardRepo.findById(rule.getSourceStandardId()).orElse(null);
            if (std == null || isInactiveStandard(std)) {
                if (Boolean.TRUE.equals(rule.getEnabled())) {
                    drifted++;
                    boolean shouldDisable = force || targetRuleId != null || Boolean.TRUE.equals(rule.getAutoSyncStandard());
                    if (shouldDisable) {
                        archivePublishedVersions(rule, null, actor);
                        String oldVer = rule.getSourceStandardVersion();
                        rule.setEnabled(Boolean.FALSE);
                        if (std != null && StringUtils.hasText(std.getCurrentVersion())) {
                            rule.setSourceStandardVersion(std.getCurrentVersion());
                        }
                        ruleRepo.save(rule);
                        disabled++;
                        updated++;
                        Map<String, Object> detail = new LinkedHashMap<>();
                        detail.put("ruleId", rule.getId().toString());
                        detail.put("ruleCode", rule.getCode());
                        detail.put("standardCode", std != null ? std.getCode() : "");
                        detail.put("fromVersion", oldVer != null ? oldVer : "");
                        detail.put("toVersion", std != null && std.getCurrentVersion() != null ? std.getCurrentVersion() : "");
                        detail.put("action", "DISABLED");
                        detail.put("reason", std == null ? "STANDARD_MISSING" : "STANDARD_" + std.getStatus().name());
                        details.add(detail);
                    }
                }
                continue;
            }
            boolean versionChanged = !Objects.equals(rule.getSourceStandardVersion(), std.getCurrentVersion());
            boolean legacyLimitDrifted = hasLegacyViolationRowLimit(rule);
            boolean definitionDrifted = false;
            boolean codeSetBroken = false;
            try {
                definitionDrifted = isDefinitionSqlDrifted(rule, std);
            } catch (ResponseStatusException ex) {
                definitionDrifted = true;
                codeSetBroken = true;
            }
            boolean ruleDrifted = versionChanged || legacyLimitDrifted || definitionDrifted;
            if (ruleDrifted) drifted++;
            boolean shouldSync = force || (ruleDrifted && (targetRuleId != null || Boolean.TRUE.equals(rule.getAutoSyncStandard())));
            if (!shouldSync) continue;

            CatalogDataset dataset = rule.getDatasetId() != null ? datasetRepo.findById(rule.getDatasetId()).orElse(null) : null;
            String colName = extractColumnName(rule);
            if (dataset == null || !StringUtils.hasText(colName)) continue;

            String dialect = resolveDatasetDialect(dataset);
            String newSql;
            try {
                newSql = buildStandardCheckSql(std, resolveTableRef(dataset, dialect), colName, dialect);
                if (applyUserScope && preflight != null && !codeSetBroken) {
                    preflight.requireValid(dataset.getId(), Map.of("sql", newSql), activeDeptHeader);
                }
            } catch (ResponseStatusException ex) {
                if (targetRuleId != null) {
                    throw ex;
                }
                failed++;
                failures.add(
                    Map.of(
                        "ruleId", rule.getId().toString(),
                        "ruleCode", rule.getCode() != null ? rule.getCode() : "",
                        "standardCode", std.getCode() != null ? std.getCode() : "",
                        "reason", ex.getReason() != null ? ex.getReason() : ex.getMessage()
                    )
                );
                continue;
            }

            int nextVerNo = rule.getLatestVersion() != null && rule.getLatestVersion().getVersion() != null
                ? rule.getLatestVersion().getVersion() + 1
                : 1;

            GovRuleVersion newVer = new GovRuleVersion();
            newVer.setRule(rule);
            newVer.setVersion(nextVerNo);
            newVer.setStatus("PUBLISHED");
            newVer.setDefinition(serializeDefinition(newSql, std, colName));
            newVer.setApprovedBy(actor);
            newVer.setApprovedAt(Instant.now());
            String syncNotes;
            if (versionChanged) {
                syncNotes = "同步数据标准 " + std.getCode() + " 版本 " + rule.getSourceStandardVersion() + " -> " + std.getCurrentVersion();
            } else if (legacyLimitDrifted) {
                syncNotes = "刷新数据标准 " + std.getCode() + " (" + std.getCurrentVersion() + ") 校验定义（移除遗留 LIMIT " + VIOLATION_ROW_LIMIT + "）";
            } else {
                syncNotes = "刷新数据标准 " + std.getCode() + " (" + std.getCurrentVersion() + ") 校验定义（标准属性或码值变更）";
            }
            newVer.setNotes(syncNotes);
            newVer = versionRepo.save(newVer);

            archivePublishedVersions(rule, newVer.getId(), actor);

            GovRuleBinding binding = new GovRuleBinding();
            binding.setRuleVersion(newVer);
            binding.setDatasetId(dataset.getId());
            binding.setScopeType("DATASET");
            binding.setFieldRefs(colName);
            bindingRepo.save(binding);

            String oldVer = rule.getSourceStandardVersion();
            rule.setCategory(Boolean.FALSE.equals(std.getNullable()) ? "COMPLETENESS" : "CONFORMITY");
            rule.setDescription(buildDescription(std, colName));
            rule.setExecutor(isHiveDialect(dialect) ? "INCEPTOR" : "PG_SQL");
            rule.setSourceStandardVersion(std.getCurrentVersion());
            rule.setLatestVersion(newVer);
            ruleRepo.save(rule);
            updated++;

            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("ruleId", rule.getId().toString());
            detail.put("ruleCode", rule.getCode());
            detail.put("standardCode", std.getCode());
            detail.put("fromVersion", oldVer != null ? oldVer : "");
            detail.put("toVersion", std.getCurrentVersion());
            detail.put("newRuleVersion", nextVerNo);
            detail.put("action", "UPDATED");
            if (!versionChanged && legacyLimitDrifted) {
                detail.put("reason", "LEGACY_LIMIT_REMOVED");
            } else if (!versionChanged && definitionDrifted) {
                detail.put("reason", "DEFINITION_CHANGED");
            }
            details.add(detail);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("checked", checked);
        summary.put("drifted", drifted);
        summary.put("updated", updated);
        summary.put("disabled", disabled);
        summary.put("failed", failed);
        summary.put("details", details);
        summary.put("failures", failures);
        return summary;
    }

    @Scheduled(fixedDelayString = "${dts.governance.quality.standard-sync-ms:300000}")
    public void scheduledAutoSync() {
        try {
            syncDriftedStandardsInternal(null, false, "scheduler", null, false);
        } catch (Exception ex) {
            log.debug("Scheduled quality standard auto-sync skipped: {}", ex.getMessage());
        }
    }

    String buildStandardCheckSql(DataStandard std, String tableRef, String colName) {
        return buildStandardCheckSql(std, tableRef, colName, SqlTemplateRenderer.DIALECT_POSTGRESQL);
    }

    String buildStandardCheckSql(DataStandard std, String tableRef, String colName, @Nullable String dialect) {
        boolean hive = isHiveDialect(dialect);
        String quote = hive ? "`" : "\"";
        String castType = hive ? "STRING" : "TEXT";
        String quotedCol = quote + colName + quote;
        List<String> failureConditions = new ArrayList<>();
        if (Boolean.FALSE.equals(std.getNullable())) {
            failureConditions.add("(" + quotedCol + " IS NULL OR TRIM(CAST(" + quotedCol + " AS " + castType + ")) = '')");
        }
        if (StringUtils.hasText(std.getCodeSet())) {
            List<String> allowedValues = resolveCodeSetValues(std.getCodeSet());
            String literals = allowedValues
                .stream()
                .map(v -> "'" + escapeSqlLiteral(v) + "'")
                .reduce((a, b) -> a + ", " + b)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "数据标准关联的码表未配置有效码值：" + std.getCodeSet()));
            failureConditions.add(
                "(" +
                quotedCol +
                " IS NOT NULL AND TRIM(CAST(" +
                quotedCol +
                " AS " +
                castType +
                ")) <> '' AND CAST(" +
                quotedCol +
                " AS " +
                castType +
                ") NOT IN (" +
                literals +
                "))"
            );
        }
        if (failureConditions.isEmpty()) {
            failureConditions.add(quotedCol + " IS NULL");
        }
        String whereClause = String.join(" OR ", failureConditions);
        String failReason = escapeSqlLiteral(buildFailReason(std, colName));
        return (
            "SELECT " +
            quotedCol +
            " AS actual_value, '" +
            colName +
            "' AS fail_column, '" +
            failReason +
            "' AS fail_reason FROM " +
            tableRef +
            " WHERE " +
            whereClause
        );
    }

    boolean isDefinitionSqlDrifted(@Nullable GovRule rule, @Nullable DataStandard std) {
        if (
            rule == null ||
            std == null ||
            isInactiveStandard(std) ||
            !"STANDARD_DERIVED".equalsIgnoreCase(rule.getType()) ||
            rule.getLatestVersion() == null ||
            !StringUtils.hasText(rule.getLatestVersion().getDefinition())
        ) {
            return false;
        }
        String currentSql = extractDefinitionSql(rule.getLatestVersion());
        if (!StringUtils.hasText(currentSql)) {
            return true;
        }
        CatalogDataset dataset = rule.getDatasetId() != null ? datasetRepo.findById(rule.getDatasetId()).orElse(null) : null;
        String colName = extractColumnName(rule);
        if (dataset == null || !StringUtils.hasText(colName)) {
            return false;
        }
        String dialect = resolveDatasetDialect(dataset);
        String expectedSql = buildStandardCheckSql(std, resolveTableRef(dataset, dialect), colName, dialect);
        return !normalizeSql(currentSql).equals(normalizeSql(expectedSql));
    }

    @Nullable
    private String extractDefinitionSql(@Nullable GovRuleVersion version) {
        if (version == null || !StringUtils.hasText(version.getDefinition())) {
            return null;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> def = objectMapper.readValue(version.getDefinition(), Map.class);
            Object rawSql = def != null ? def.get("sql") : null;
            return rawSql instanceof String s ? s : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String normalizeSql(@Nullable String sql) {
        if (!StringUtils.hasText(sql)) {
            return "";
        }
        String trimmed = sql.trim();
        while (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        return trimmed.replaceAll("\\s+", " ");
    }

    private String enforceOwnerDept(CatalogDataset dataset, @Nullable String activeDeptHeader) {
        String datasetDept = trimToNull(dataset.getOwnerDept());
        if (accessChecker == null) {
            return datasetDept;
        }
        if (hasInstituteScope()) {
            return datasetDept != null ? datasetDept : trimToNull(resolveActiveDept(activeDeptHeader));
        }
        if (!hasDepartmentScope()) {
            throw new AccessDeniedException("当前账号无权维护质量规则");
        }
        String effectiveDept = trimToNull(resolveActiveDept(activeDeptHeader));
        if (effectiveDept == null) {
            throw new AccessDeniedException("当前账号未配置所属部门，无法执行该操作");
        }
        if (datasetDept != null && !DepartmentUtils.matches(datasetDept, effectiveDept)) {
            throw new AccessDeniedException("当前账号无权为其他部门数据资产生成质量规则");
        }
        return datasetDept != null ? datasetDept : effectiveDept;
    }

    @Nullable
    private String resolveActiveDept(@Nullable String activeDeptHeader) {
        return departmentResolver != null ? departmentResolver.resolve(activeDeptHeader) : trimToNull(activeDeptHeader);
    }

    @Nullable
    private UUID resolveDefaultLakeSourceId() {
        return defaultLakeDatasetGuard != null ? defaultLakeDatasetGuard.currentDefaultLakeSourceId().orElse(null) : null;
    }

    private boolean isRuleVisible(
        GovRule rule,
        @Nullable String activeDept,
        boolean instituteScope,
        @Nullable UUID defaultLakeSourceId
    ) {
        if (rule == null) {
            return false;
        }
        if (accessChecker == null) {
            return true;
        }
        if (!isOwnerDeptVisible(rule.getOwnerDept(), activeDept, instituteScope)) {
            return false;
        }
        if (rule.getDatasetId() == null) {
            return true;
        }
        return datasetRepo
            .findById(rule.getDatasetId())
            .filter(accessChecker::canRead)
            .filter(ds ->
                defaultLakeDatasetGuard == null ||
                defaultLakeSourceId == null ||
                defaultLakeDatasetGuard.isDefaultLakeDataset(ds, defaultLakeSourceId)
            )
            .filter(ds -> instituteScope || accessChecker.departmentAllowed(ds, activeDept))
            .isPresent();
    }

    private boolean isOwnerDeptVisible(@Nullable String ownerDept, @Nullable String activeDept, boolean instituteScope) {
        String trimmedOwner = trimToNull(ownerDept);
        if (trimmedOwner == null) {
            return true;
        }
        if (instituteScope) {
            return true;
        }
        if (organizationVisibilityService != null && organizationVisibilityService.isRoot(trimmedOwner)) {
            return true;
        }
        if (!StringUtils.hasText(activeDept)) {
            return false;
        }
        return DepartmentUtils.matches(trimmedOwner, activeDept);
    }

    private static boolean hasInstituteScope() {
        return SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES);
    }

    private static boolean hasDepartmentScope() {
        return SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.DEPARTMENT_PRIVILEGED_ROLES);
    }

    String resolveDatasetDialect(CatalogDataset dataset) {
        if (dataset != null && dataset.getSourceId() != null && infraDataSourceRepo != null) {
            InfraDataSource source = infraDataSourceRepo.findById(dataset.getSourceId()).orElse(null);
            if (source != null) {
                String jdbcUrl = source.getJdbcUrl();
                if (StringUtils.hasText(jdbcUrl) && jdbcUrl.trim().toLowerCase(Locale.ROOT).startsWith("jdbc:postgresql:")) {
                    return SqlTemplateRenderer.DIALECT_POSTGRESQL;
                }
                String byType = SqlTemplateRenderer.normalizeDialect(source.getType());
                if (byType != null) {
                    return byType;
                }
                String byKey = SqlTemplateRenderer.normalizeDialect(source.getConnectorKey());
                if (byKey != null) {
                    return byKey;
                }
            }
        }
        String byDatasetType = dataset != null ? SqlTemplateRenderer.normalizeDialect(dataset.getType()) : null;
        return byDatasetType != null ? byDatasetType : SqlTemplateRenderer.DIALECT_POSTGRESQL;
    }

    private static boolean isHiveDialect(@Nullable String dialect) {
        return SqlTemplateRenderer.DIALECT_INCEPTOR.equals(SqlTemplateRenderer.normalizeDialect(dialect));
    }

    @Nullable
    private static String trimToNull(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    boolean hasLegacyViolationRowLimit(GovRule rule) {
        if (
            rule == null ||
            !"STANDARD_DERIVED".equalsIgnoreCase(rule.getType()) ||
            rule.getLatestVersion() == null ||
            !StringUtils.hasText(rule.getLatestVersion().getDefinition())
        ) {
            return false;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> def = objectMapper.readValue(rule.getLatestVersion().getDefinition(), Map.class);
            Object rawSql = def != null ? def.get("sql") : null;
            if (rawSql instanceof String sql && StringUtils.hasText(sql)) {
                return LEGACY_VIOLATION_LIMIT_SUFFIX.matcher(sql).find();
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    private List<String> resolveCodeSetValues(String rawCodeSet) {
        String codeSet = rawCodeSet.trim();
        Set<String> values = new LinkedHashSet<>();

        if (codeDirectoryRepo != null && codeValueRepo != null) {
            Optional<StdCodeDirectory> dir = codeDirectoryRepo.findByCodeTypeCodeIgnoreCase(codeSet);
            if (dir.isEmpty()) {
                dir = codeDirectoryRepo.findById(codeSet);
            }
            if (dir.isPresent()) {
                List<StdCodeValue> rows = codeValueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc(dir.orElseThrow().getCodeTypeId());
                if (rows != null) {
                    for (StdCodeValue row : rows) {
                        if (row != null && StringUtils.hasText(row.getCodeValue())) {
                            values.add(row.getCodeValue().trim());
                        }
                    }
                }
            } else {
                List<StdCodeValue> directRows = codeValueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc(codeSet);
                if (directRows != null) {
                    for (StdCodeValue row : directRows) {
                        if (row != null && StringUtils.hasText(row.getCodeValue())) {
                            values.add(row.getCodeValue().trim());
                        }
                    }
                }
            }
        }

        if (values.isEmpty() && (codeSet.contains(",") || codeSet.contains(";") || codeSet.contains("|"))) {
            for (String token : codeSet.split("[,;|]")) {
                if (StringUtils.hasText(token)) {
                    values.add(token.trim());
                }
            }
        }

        if (values.isEmpty()) {
            if (codeDirectoryRepo != null || codeValueRepo != null) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "数据标准关联的码表 [" + codeSet + "] 不存在或未配置有效码值"
                );
            }
            values.add(codeSet);
        }
        return List.copyOf(values);
    }

    private void archivePublishedVersions(GovRule rule, UUID keepVersionId, String actor) {
        if (rule == null) {
            return;
        }
        Set<UUID> archivedIds = new LinkedHashSet<>();
        if (rule.getId() != null) {
            List<GovRuleVersion> versions = versionRepo.findByRuleIdOrderByVersionDesc(rule.getId());
            if (versions != null) {
                for (GovRuleVersion ver : versions) {
                    if (ver == null || Objects.equals(ver.getId(), keepVersionId)) {
                        continue;
                    }
                    if ("PUBLISHED".equalsIgnoreCase(ver.getStatus())) {
                        ver.setStatus("ARCHIVED");
                        if (StringUtils.hasText(actor)) {
                            ver.setApprovedBy(actor);
                        }
                        ver.setApprovedAt(Instant.now());
                        versionRepo.save(ver);
                        if (ver.getId() != null) {
                            archivedIds.add(ver.getId());
                        }
                    }
                }
            }
        }
        GovRuleVersion latest = rule.getLatestVersion();
        if (
            latest != null &&
            !Objects.equals(latest.getId(), keepVersionId) &&
            (latest.getId() == null || !archivedIds.contains(latest.getId())) &&
            "PUBLISHED".equalsIgnoreCase(latest.getStatus())
        ) {
            latest.setStatus("ARCHIVED");
            if (StringUtils.hasText(actor)) {
                latest.setApprovedBy(actor);
            }
            latest.setApprovedAt(Instant.now());
            versionRepo.save(latest);
        }
    }

    private static boolean isInactiveStandard(DataStandard std) {
        return std != null && std.getStatus() != null && INACTIVE_STANDARD_STATUSES.contains(std.getStatus());
    }

    private static String buildFailReason(DataStandard std, String colName) {
        return "不符合数据标准校验规则";
    }

    private static String escapeSqlLiteral(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    private String serializeDefinition(String sql, DataStandard std, String colName) {
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("sql", sql);
        def.put("column", colName);
        def.put("standardId", std.getId().toString());
        def.put("standardCode", std.getCode());
        def.put("standardVersion", std.getCurrentVersion());
        def.put("nullable", std.getNullable());
        def.put("codeSet", std.getCodeSet());
        def.put("dataType", std.getDataType());
        try {
            return objectMapper.writeValueAsString(def);
        } catch (Exception ex) {
            return "{\"sql\":\"" + sql.replace("\"", "\\\"") + "\"}";
        }
    }

    private String extractColumnName(GovRule rule) {
        if (rule.getLatestVersion() != null) {
            List<GovRuleBinding> bindings = bindingRepo.findByRuleVersionId(rule.getLatestVersion().getId());
            for (GovRuleBinding b : bindings) {
                if (StringUtils.hasText(b.getFieldRefs())) {
                    String first = b.getFieldRefs().split(",")[0].trim();
                    if (SAFE_IDENT.matcher(first).matches()) return first;
                }
            }
            if (StringUtils.hasText(rule.getLatestVersion().getDefinition())) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> def = objectMapper.readValue(rule.getLatestVersion().getDefinition(), Map.class);
                    if (def.get("column") != null) {
                        String c = String.valueOf(def.get("column")).trim();
                        if (SAFE_IDENT.matcher(c).matches()) return c;
                    }
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    String resolveTableRef(CatalogDataset dataset) {
        return resolveTableRef(dataset, SqlTemplateRenderer.DIALECT_POSTGRESQL);
    }

    String resolveTableRef(CatalogDataset dataset, @Nullable String dialect) {
        String quote = isHiveDialect(dialect) ? "`" : "\"";
        String schema = StringUtils.hasText(dataset.getHiveDatabase()) ? dataset.getHiveDatabase().trim() : null;
        String rawTable = StringUtils.hasText(dataset.getHiveTable()) ? dataset.getHiveTable().trim() : dataset.getName();
        if (!StringUtils.hasText(rawTable)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数据集物理表名不能为空");
        }
        String table = rawTable.trim();
        if (table.contains(".")) {
            String[] parts = table.split("\\.", -1);
            if (parts.length != 2 || !SAFE_IDENT.matcher(parts[0].trim()).matches() || !SAFE_IDENT.matcher(parts[1].trim()).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数据集物理表名不合法：" + rawTable);
            }
            if (schema == null) {
                schema = parts[0].trim();
            }
            table = parts[1].trim();
        }
        if (!SAFE_IDENT.matcher(table).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数据集物理表名不合法：" + table);
        }
        if (schema != null) {
            if (!SAFE_IDENT.matcher(schema).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数据集库/模式名不合法：" + schema);
            }
            return quote + schema + quote + "." + quote + table + quote;
        }
        return quote + table + quote;
    }

    private String buildDescription(DataStandard std, String colName) {
        return "关联数据标准 [" + std.getCode() + "] " + std.getName() + " (" + std.getCurrentVersion() + ")，校验字段 " + colName;
    }

    private static String sanitizeCode(String code) {
        if (!StringUtils.hasText(code)) return "RULE";
        String clean = code.replaceAll("[^A-Za-z0-9_]", "").toUpperCase(Locale.ROOT);
        return clean.length() > 24 ? clean.substring(0, 24) : (clean.isEmpty() ? "RULE" : clean);
    }
}
