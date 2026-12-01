package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenDeptMigrationRecord;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenDeptMigrationRecordRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Legacy published screen department-binding scanner, normalizer, and version rollback engine (V225-F3 / F5/S4/T03).
 *
 * <p>Scans unarchived published screens ({@code analytics_screen} + {@code analytics_screen_version.current_published=true}),
 * classifies every SQL/dataset component binding, normalizes single-value {@code col = {{deptVar}}} predicates and
 * optional {@code [[...]]} wrappers into mandatory multi-value {@code col IN ({{deptVar}})}, preserves layout, title,
 * classification, and existing grants untouched, supports 100% idempotent re-runs, and rolls back cleanly per batch
 * while skipping any screen edited after migration.
 */
@Service
public class ScreenDeptBindingMigrationService {

    private static final String STATUS_PUBLISHED = "PUBLISHED";

    static final Set<String> DEPT_PARAM_NAMES = Set.of(
        "deptid",
        "dept_id",
        "deptcode",
        "dept_code",
        "respdeptcode",
        "resp_dept_code",
        "dept",
        "deptname",
        "dept_name",
        "department",
        "departmentcode",
        "department_code",
        "departmentname",
        "department_name",
        "filterdept",
        "filter_dept",
        "leaddept",
        "lead_dept",
        "respunit",
        "resp_unit",
        "ownerdept",
        "owner_dept",
        "ownerdeptcode",
        "owner_dept_code",
        "orgcode",
        "org_code",
        "orgname",
        "org_name",
        "unitcode",
        "unit_code",
        "unitname",
        "unit_name",
        "researchlab",
        "research_lab"
    );

    private static final Pattern OPTIONAL_BLOCK = Pattern.compile("\\[\\[([\\s\\S]*?)\\]\\]");

    private static final Pattern TEMPLATE_TAG = Pattern.compile(
        "\\{\\{\\s*([A-Za-z0-9_\\-]+)\\s*\\}\\}|\\$\\{\\s*([A-Za-z0-9_\\-]+)\\s*\\}"
    );

    private static final Pattern FROM_OR_JOIN_TABLE = Pattern.compile(
        "(?i)\\b(?:from|join)\\s+(?:[A-Za-z_][A-Za-z0-9_]*\\.)?([A-Za-z_][A-Za-z0-9_]*)"
    );

    private static final Pattern CTE_DEFINITION = Pattern.compile(
        "(?i)(?:\\bwith(?:\\s+recursive)?|,)\\s*([A-Za-z_][A-Za-z0-9_]*)\\s+as\\s*\\("
    );

    private static final Pattern HARDCODED_DEPT_CODE_LITERAL = Pattern.compile(
        "(?i)\\b(?:resp_dept_code|dept_code|department_code|owner_dept_code)\\s*=\\s*'([^']*)'"
    );

    private static final Pattern CLEAN_IN_PREFIX = Pattern.compile(
        "(?is)^([\\s\\S]*?)(?:^|[\\s(])((?:\"?[A-Za-z_][A-Za-z0-9_]*\"?\\.)?\"?[A-Za-z_][A-Za-z0-9_]*\"?)\\s+in\\s*\\(\\s*$"
    );

    private static final Pattern CLEAN_EQ_PREFIX = Pattern.compile(
        "(?is)^([\\s\\S]*?)(?:^|[\\s(])((?:\"?[A-Za-z_][A-Za-z0-9_]*\"?\\.)?\"?[A-Za-z_][A-Za-z0-9_]*\"?)\\s*=\\s*$"
    );

    private static final Pattern ENDS_WITH_OR = Pattern.compile("(?i)(?:^|[\\s(])or\\s*$");
    private static final Pattern ENDS_WITH_NOT = Pattern.compile("(?i)(?:^|[\\s(])not\\s*$");
    private static final Pattern STARTS_WITH_OR = Pattern.compile("(?i)^\\s*or\\b");
    private static final Pattern STARTS_WITH_UNSAFE_RHS = Pattern.compile("^\\s*(?:::|\\|\\||[+\\-*/])");

    private static final Set<String> SQL_NON_COLUMN_KEYWORDS = Set.of(
        "not", "and", "or", "where", "in", "like", "ilike", "is", "between",
        "case", "when", "then", "else", "end", "select", "from", "join", "on", "having"
    );

    private final AnalyticsScreenRepository screenRepository;
    private final AnalyticsScreenVersionRepository screenVersionRepository;
    private final AnalyticsScreenDeptMigrationRecordRepository migrationRecordRepository;
    private final ScreenEditLockService screenEditLockService;
    private final ScreenAuditService screenAuditService;
    private final ObjectMapper objectMapper;

    public ScreenDeptBindingMigrationService(
        AnalyticsScreenRepository screenRepository,
        AnalyticsScreenVersionRepository screenVersionRepository,
        AnalyticsScreenDeptMigrationRecordRepository migrationRecordRepository,
        ScreenEditLockService screenEditLockService,
        ScreenAuditService screenAuditService,
        ObjectMapper objectMapper
    ) {
        this.screenRepository = screenRepository;
        this.screenVersionRepository = screenVersionRepository;
        this.migrationRecordRepository = migrationRecordRepository;
        this.screenEditLockService = screenEditLockService;
        this.screenAuditService = screenAuditService;
        this.objectMapper = objectMapper;
    }

    // ---- Public API ----

    @Transactional(readOnly = true)
    public PreviewResponse preview(PreviewRequest request) {
        List<Long> requestedIds = request == null ? null : request.screenIds();
        Set<String> validDeptCodes = normalizeDeptCodeSet(request == null ? null : request.validDeptCodes());

        List<AnalyticsScreen> screens = loadTargetScreens(requestedIds);
        Map<Long, AnalyticsScreenVersion> publishedByScreenId = loadPublishedVersions(screens);

        List<ScreenMigrationPlan> plans = new ArrayList<>();
        int convertibleScreens = 0;
        int alreadyNormalizedScreens = 0;
        int whitelistedOnlyScreens = 0;
        int conflictScreens = 0;
        int convertibleComponents = 0;
        int alreadyNormalizedComponents = 0;
        int whitelistedPublicComponents = 0;
        int conflictComponents = 0;

        for (AnalyticsScreen screen : screens) {
            AnalyticsScreenVersion published = publishedByScreenId.get(screen.getId());
            if (published == null) {
                continue;
            }
            ScreenMigrationPlan plan = analyzeScreen(screen, published, validDeptCodes);
            plans.add(plan);
            switch (plan.status()) {
                case CONVERTIBLE -> convertibleScreens++;
                case ALREADY_NORMALIZED -> alreadyNormalizedScreens++;
                case WHITELISTED_PUBLIC -> whitelistedOnlyScreens++;
                case CONFLICT -> conflictScreens++;
            }
            convertibleComponents += plan.convertibleCount();
            alreadyNormalizedComponents += plan.alreadyNormalizedCount();
            whitelistedPublicComponents += plan.whitelistedPublicCount();
            conflictComponents += plan.conflictCount();
        }

        return new PreviewResponse(
            plans.size(),
            convertibleScreens,
            alreadyNormalizedScreens,
            whitelistedOnlyScreens,
            conflictScreens,
            convertibleComponents,
            alreadyNormalizedComponents,
            whitelistedPublicComponents,
            conflictComponents,
            conflictScreens > 0,
            List.copyOf(plans)
        );
    }

    @Transactional
    public ApplyResponse apply(ApplyRequest request, Long actorId, String requestId) {
        List<Long> requestedIds = request == null ? null : request.screenIds();
        boolean abortOnConflict = request == null || request.abortOnConflict() == null || request.abortOnConflict();
        Map<Long, Long> expectedPublishedVersions =
            request == null || request.expectedPublishedVersionIds() == null
                ? Map.of()
                : request.expectedPublishedVersionIds();
        Set<String> validDeptCodes = normalizeDeptCodeSet(request == null ? null : request.validDeptCodes());
        String batchId = resolveBatchId(request == null ? null : request.batchId());

        if (migrationRecordRepository.existsByBatchId(batchId)) {
            throw new IllegalArgumentException("Migration batchId already exists: " + batchId);
        }

        List<AnalyticsScreen> screens = loadTargetScreens(requestedIds);
        Map<Long, AnalyticsScreenVersion> publishedByScreenId = loadPublishedVersions(screens);

        List<ScreenMigrationPlan> plans = new ArrayList<>();
        Map<Long, String> preflightConflicts = new LinkedHashMap<>();

        for (AnalyticsScreen screen : screens) {
            AnalyticsScreenVersion published = publishedByScreenId.get(screen.getId());
            if (published == null) {
                continue;
            }
            ScreenMigrationPlan plan = analyzeScreen(screen, published, validDeptCodes);
            plans.add(plan);

            Long expectedVerId = expectedPublishedVersions.get(screen.getId());
            if (expectedVerId != null && !Objects.equals(expectedVerId, published.getId())) {
                preflightConflicts.put(
                    screen.getId(),
                    "CONCURRENT_VERSION_CONFLICT: expected publishedVersionId=" + expectedVerId
                        + " but found " + published.getId()
                );
            } else if (plan.status() == BindingStatus.CONVERTIBLE && screenEditLockService != null && actorId != null) {
                ScreenEditLockService.LockSnapshot lock = screenEditLockService.currentBlockingLock(screen.getId(), actorId);
                if (lock != null) {
                    preflightConflicts.put(
                        screen.getId(),
                        "EDIT_LOCK_CONFLICT: screen is currently locked by another editor"
                    );
                }
            }
        }

        boolean hasAnyConflict = !preflightConflicts.isEmpty()
            || plans.stream().anyMatch(p -> p.status() == BindingStatus.CONFLICT);

        if (abortOnConflict && hasAnyConflict) {
            List<ScreenApplyResult> abortedResults = new ArrayList<>();
            int conflictCount = 0;
            for (ScreenMigrationPlan plan : plans) {
                List<String> conflicts = collectPlanConflicts(plan, preflightConflicts.get(plan.screenId()));
                if (!conflicts.isEmpty()) {
                    conflictCount++;
                    abortedResults.add(new ScreenApplyResult(
                        plan.screenId(),
                        plan.screenName(),
                        "CONFLICT",
                        plan.currentPublishedVersionId(),
                        null,
                        0,
                        conflicts
                    ));
                } else {
                    abortedResults.add(new ScreenApplyResult(
                        plan.screenId(),
                        plan.screenName(),
                        plan.status() == BindingStatus.CONVERTIBLE ? "ABORTED_PENDING" : "UNCHANGED",
                        plan.currentPublishedVersionId(),
                        null,
                        0,
                        List.of()
                    ));
                }
            }
            return new ApplyResponse(
                batchId,
                true,
                0,
                0,
                conflictCount,
                0,
                List.copyOf(abortedResults)
            );
        }

        List<ScreenApplyResult> results = new ArrayList<>();
        int appliedScreens = 0;
        int unchangedScreens = 0;
        int conflictScreens = 0;
        int convertedComponentsTotal = 0;

        for (ScreenMigrationPlan plan : plans) {
            List<String> conflicts = collectPlanConflicts(plan, preflightConflicts.get(plan.screenId()));
            if (!conflicts.isEmpty()) {
                conflictScreens++;
                results.add(new ScreenApplyResult(
                    plan.screenId(),
                    plan.screenName(),
                    "CONFLICT",
                    plan.currentPublishedVersionId(),
                    null,
                    0,
                    conflicts
                ));
                continue;
            }
            if (plan.status() != BindingStatus.CONVERTIBLE) {
                unchangedScreens++;
                results.add(new ScreenApplyResult(
                    plan.screenId(),
                    plan.screenName(),
                    "UNCHANGED",
                    plan.currentPublishedVersionId(),
                    null,
                    0,
                    List.of()
                ));
                continue;
            }

            AnalyticsScreen lockedScreen = screenRepository.findByIdForUpdate(plan.screenId()).orElse(null);
            if (lockedScreen == null || lockedScreen.isArchived()) {
                conflictScreens++;
                results.add(new ScreenApplyResult(
                    plan.screenId(),
                    plan.screenName(),
                    "CONFLICT",
                    plan.currentPublishedVersionId(),
                    null,
                    0,
                    List.of("SCREEN_ARCHIVED_OR_DELETED")
                ));
                continue;
            }

            AnalyticsScreenVersion currentPublished = screenVersionRepository
                .findFirstByScreenIdAndCurrentPublishedTrue(lockedScreen.getId())
                .orElse(null);
            if (currentPublished == null || !Objects.equals(currentPublished.getId(), plan.currentPublishedVersionId())) {
                conflictScreens++;
                results.add(new ScreenApplyResult(
                    plan.screenId(),
                    plan.screenName(),
                    "CONFLICT",
                    currentPublished == null ? null : currentPublished.getId(),
                    null,
                    0,
                    List.of("CONCURRENT_PUBLISH_DETECTED")
                ));
                continue;
            }

            TransformedVersionPayload transformed = transformVersionPayload(currentPublished, validDeptCodes);
            if (transformed.convertedCount() == 0) {
                unchangedScreens++;
                results.add(new ScreenApplyResult(
                    plan.screenId(),
                    plan.screenName(),
                    "UNCHANGED",
                    currentPublished.getId(),
                    null,
                    0,
                    List.of()
                ));
                continue;
            }

            int nextVersionNo = screenVersionRepository
                .findFirstByScreenIdOrderByVersionNoDesc(lockedScreen.getId())
                .map(v -> v.getVersionNo() == null ? 1 : v.getVersionNo() + 1)
                .orElse(1);

            Instant now = Instant.now();
            screenVersionRepository.clearCurrentPublished(lockedScreen.getId());

            AnalyticsScreenVersion migrated = cloneVersionWithUpdatedBindings(
                currentPublished,
                transformed.componentsJson(),
                transformed.pagesJson(),
                nextVersionNo,
                actorId,
                now
            );
            migrated = screenVersionRepository.save(migrated);

            AnalyticsScreenDeptMigrationRecord record = new AnalyticsScreenDeptMigrationRecord();
            record.setBatchId(batchId);
            record.setScreenId(lockedScreen.getId());
            record.setPreviousVersionId(currentPublished.getId());
            record.setMigratedVersionId(migrated.getId());
            record.setPreviousScreenUpdatedAt(truncateToMicros(lockedScreen.getUpdatedAt()));
            record.setStatus(AnalyticsScreenDeptMigrationRecord.STATUS_APPLIED);
            record.setConvertedComponentCount(transformed.convertedCount());
            record.setSummaryJson(writeJsonQuietly(Map.of(
                "previousVersionNo", currentPublished.getVersionNo(),
                "migratedVersionNo", migrated.getVersionNo(),
                "convertedComponents", transformed.convertedCount()
            )));
            record.setAppliedBy(actorId);
            record.setAppliedAt(now);
            migrationRecordRepository.save(record);

            if (screenAuditService != null) {
                screenAuditService.log(
                    lockedScreen.getId(),
                    actorId,
                    "screen.dept_binding_migration.apply",
                    Map.of(
                        "batchId", batchId,
                        "publishedVersionId", currentPublished.getId(),
                        "versionNo", currentPublished.getVersionNo()
                    ),
                    Map.of(
                        "batchId", batchId,
                        "publishedVersionId", migrated.getId(),
                        "versionNo", migrated.getVersionNo(),
                        "convertedComponents", transformed.convertedCount()
                    ),
                    requestId
                );
            }

            appliedScreens++;
            convertedComponentsTotal += transformed.convertedCount();
            results.add(new ScreenApplyResult(
                lockedScreen.getId(),
                lockedScreen.getName(),
                "APPLIED",
                currentPublished.getId(),
                migrated.getId(),
                transformed.convertedCount(),
                List.of()
            ));
        }

        return new ApplyResponse(
            batchId,
            false,
            appliedScreens,
            unchangedScreens,
            conflictScreens,
            convertedComponentsTotal,
            List.copyOf(results)
        );
    }

    @Transactional
    public Optional<RollbackResponse> rollback(RollbackRequest request, Long actorId, String requestId) {
        String batchId = request == null ? null : trimToNull(request.batchId());
        if (batchId == null) {
            throw new IllegalArgumentException("batchId is required");
        }
        List<AnalyticsScreenDeptMigrationRecord> records =
            migrationRecordRepository.findAllByBatchIdOrderByScreenIdAsc(batchId);
        if (records.isEmpty()) {
            return Optional.empty();
        }

        Set<Long> targetIds = request.screenIds() == null || request.screenIds().isEmpty()
            ? null
            : new LinkedHashSet<>(request.screenIds());

        int rolledBackScreens = 0;
        int skippedScreens = 0;
        int alreadyRolledBackScreens = 0;
        List<ScreenRollbackResult> results = new ArrayList<>();

        for (AnalyticsScreenDeptMigrationRecord record : records) {
            if (targetIds != null && !targetIds.contains(record.getScreenId())) {
                continue;
            }
            if (AnalyticsScreenDeptMigrationRecord.STATUS_ROLLED_BACK.equalsIgnoreCase(record.getStatus())) {
                alreadyRolledBackScreens++;
                results.add(new ScreenRollbackResult(
                    record.getScreenId(),
                    "ALREADY_ROLLED_BACK",
                    record.getMigratedVersionId(),
                    record.getPreviousVersionId(),
                    "Record was already rolled back"
                ));
                continue;
            }

            AnalyticsScreen screen = screenRepository.findByIdForUpdate(record.getScreenId()).orElse(null);
            if (screen == null || screen.isArchived()) {
                skippedScreens++;
                results.add(new ScreenRollbackResult(
                    record.getScreenId(),
                    "SKIPPED_SCREEN_UNAVAILABLE",
                    record.getMigratedVersionId(),
                    record.getPreviousVersionId(),
                    "Screen was archived or deleted after migration"
                ));
                continue;
            }

            AnalyticsScreenVersion currentPublished = screenVersionRepository
                .findFirstByScreenIdAndCurrentPublishedTrue(screen.getId())
                .orElse(null);
            if (currentPublished == null || !Objects.equals(currentPublished.getId(), record.getMigratedVersionId())) {
                skippedScreens++;
                results.add(new ScreenRollbackResult(
                    screen.getId(),
                    "SKIPPED_EDITED_AFTER_MIGRATION",
                    currentPublished == null ? null : currentPublished.getId(),
                    record.getPreviousVersionId(),
                    "Current published version changed after migration; skipping rollback to preserve user edits"
                ));
                continue;
            }

            Instant recordedUpdatedAt = truncateToMicros(record.getPreviousScreenUpdatedAt());
            Instant currentUpdatedAt = truncateToMicros(screen.getUpdatedAt());
            if (recordedUpdatedAt != null && currentUpdatedAt != null && currentUpdatedAt.isAfter(recordedUpdatedAt)) {
                skippedScreens++;
                results.add(new ScreenRollbackResult(
                    screen.getId(),
                    "SKIPPED_EDITED_AFTER_MIGRATION",
                    currentPublished.getId(),
                    record.getPreviousVersionId(),
                    "Screen draft was edited after migration; skipping rollback to preserve user edits"
                ));
                continue;
            }

            AnalyticsScreenVersion previousVersion = screenVersionRepository
                .findByIdAndScreenId(record.getPreviousVersionId(), screen.getId())
                .orElse(null);
            if (previousVersion == null) {
                skippedScreens++;
                results.add(new ScreenRollbackResult(
                    screen.getId(),
                    "SKIPPED_PREVIOUS_VERSION_MISSING",
                    currentPublished.getId(),
                    record.getPreviousVersionId(),
                    "Pre-migration screen version no longer exists"
                ));
                continue;
            }

            screenVersionRepository.clearCurrentPublished(screen.getId());
            previousVersion.setCurrentPublished(true);
            screenVersionRepository.save(previousVersion);

            record.setStatus(AnalyticsScreenDeptMigrationRecord.STATUS_ROLLED_BACK);
            record.setRolledBackBy(actorId);
            record.setRolledBackAt(Instant.now());
            migrationRecordRepository.save(record);

            if (screenAuditService != null) {
                screenAuditService.log(
                    screen.getId(),
                    actorId,
                    "screen.dept_binding_migration.rollback",
                    Map.of(
                        "batchId", batchId,
                        "publishedVersionId", currentPublished.getId(),
                        "versionNo", currentPublished.getVersionNo()
                    ),
                    Map.of(
                        "batchId", batchId,
                        "publishedVersionId", previousVersion.getId(),
                        "versionNo", previousVersion.getVersionNo()
                    ),
                    requestId
                );
            }

            rolledBackScreens++;
            results.add(new ScreenRollbackResult(
                screen.getId(),
                "ROLLED_BACK",
                currentPublished.getId(),
                previousVersion.getId(),
                "Restored current_published to pre-migration version"
            ));
        }

        return Optional.of(new RollbackResponse(
            batchId,
            rolledBackScreens,
            skippedScreens,
            alreadyRolledBackScreens,
            List.copyOf(results)
        ));
    }

    @Transactional(readOnly = true)
    public Optional<BatchSummary> getBatch(String batchId) {
        String clean = trimToNull(batchId);
        if (clean == null) {
            return Optional.empty();
        }
        List<AnalyticsScreenDeptMigrationRecord> records =
            migrationRecordRepository.findAllByBatchIdOrderByScreenIdAsc(clean);
        if (records.isEmpty()) {
            return Optional.empty();
        }
        List<BatchRecordView> items = records.stream()
            .map(r -> new BatchRecordView(
                r.getScreenId(),
                r.getPreviousVersionId(),
                r.getMigratedVersionId(),
                r.getStatus(),
                r.getConvertedComponentCount(),
                r.getAppliedBy(),
                r.getAppliedAt(),
                r.getRolledBackBy(),
                r.getRolledBackAt()
            ))
            .toList();
        return Optional.of(new BatchSummary(clean, items.size(), items));
    }

    // ---- Core SQL Analyzer & Normalizer (pure, deterministic, idempotent) ----

    ScreenMigrationPlan analyzeScreen(
        AnalyticsScreen screen,
        AnalyticsScreenVersion published,
        Set<String> validDeptCodes
    ) {
        List<ComponentBindingAnalysis> analyses = new ArrayList<>();
        boolean parseFailed = false;

        if (published.getComponentsJson() != null && !published.getComponentsJson().isBlank()) {
            try {
                JsonNode root = objectMapper.readTree(published.getComponentsJson());
                if (root != null && root.isArray()) {
                    analyzeComponentArray(root, "components", validDeptCodes, analyses);
                }
            } catch (Exception ex) {
                parseFailed = true;
                analyses.add(new ComponentBindingAnalysis(
                    "_componentsJson",
                    "componentsJson",
                    "components",
                    BindingStatus.CONFLICT,
                    List.of(),
                    null,
                    null,
                    "MALFORMED_SCREEN_CONFIG: unable to parse componentsJson"
                ));
            }
        }

        if (published.getPagesJson() != null && !published.getPagesJson().isBlank()) {
            try {
                JsonNode pages = objectMapper.readTree(published.getPagesJson());
                if (pages != null && pages.isArray()) {
                    for (int i = 0; i < pages.size(); i++) {
                        JsonNode page = pages.get(i);
                        if (page != null && page.path("components").isArray()) {
                            analyzeComponentArray(page.path("components"), "pages[" + i + "].components", validDeptCodes, analyses);
                        }
                    }
                }
            } catch (Exception ex) {
                parseFailed = true;
                analyses.add(new ComponentBindingAnalysis(
                    "_pagesJson",
                    "pagesJson",
                    "pages",
                    BindingStatus.CONFLICT,
                    List.of(),
                    null,
                    null,
                    "MALFORMED_SCREEN_CONFIG: unable to parse pagesJson"
                ));
            }
        }

        int convertible = 0;
        int normalized = 0;
        int whitelisted = 0;
        int conflicts = 0;
        for (ComponentBindingAnalysis item : analyses) {
            switch (item.status()) {
                case CONVERTIBLE -> convertible++;
                case ALREADY_NORMALIZED -> normalized++;
                case WHITELISTED_PUBLIC -> whitelisted++;
                case CONFLICT -> conflicts++;
            }
        }

        BindingStatus screenStatus;
        if (parseFailed || conflicts > 0) {
            screenStatus = BindingStatus.CONFLICT;
        } else if (convertible > 0) {
            screenStatus = BindingStatus.CONVERTIBLE;
        } else if (normalized > 0) {
            screenStatus = BindingStatus.ALREADY_NORMALIZED;
        } else {
            screenStatus = BindingStatus.WHITELISTED_PUBLIC;
        }

        return new ScreenMigrationPlan(
            screen.getId(),
            screen.getName(),
            published.getId(),
            published.getVersionNo(),
            screen.getClassification(),
            screenStatus,
            convertible,
            normalized,
            whitelisted,
            conflicts,
            List.copyOf(analyses)
        );
    }

    private void analyzeComponentArray(
        JsonNode array,
        String locationPrefix,
        Set<String> validDeptCodes,
        List<ComponentBindingAnalysis> out
    ) {
        for (JsonNode component : array) {
            if (component == null || !component.isObject()) {
                continue;
            }
            String compId = firstText(component.path("id").asText(null), "<unknown>");
            String compName = firstText(component.path("name").asText(null), compId);

            JsonNode dataSource = component.get("dataSource");
            if (dataSource != null && dataSource.isObject()) {
                analyzeDataSource(compId, compName, locationPrefix, dataSource, validDeptCodes)
                    .ifPresent(out::add);
            }

            JsonNode drillLevels = component.path("drillDown").path("levels");
            if (drillLevels.isArray()) {
                for (int levelIdx = 0; levelIdx < drillLevels.size(); levelIdx++) {
                    JsonNode level = drillLevels.get(levelIdx);
                    if (level != null && level.has("dataSource") && level.get("dataSource").isObject()) {
                        analyzeDataSource(
                            compId + "#drill" + (levelIdx + 1),
                            compName + " (drill " + (levelIdx + 1) + ")",
                            locationPrefix + ".drillDown[" + levelIdx + "]",
                            level.get("dataSource"),
                            validDeptCodes
                        ).ifPresent(out::add);
                    }
                }
            }
        }
    }

    private Optional<ComponentBindingAnalysis> analyzeDataSource(
        String componentId,
        String componentName,
        String location,
        JsonNode dataSource,
        Set<String> validDeptCodes
    ) {
        String sourceType = firstText(
            dataSource.path("sourceType").asText(null),
            dataSource.path("type").asText(null)
        );
        String normalizedType = sourceType == null ? "" : sourceType.trim().toLowerCase(Locale.ROOT);

        if ("dataset".equals(normalizedType)) {
            JsonNode queryBody = dataSource.path("datasetConfig").path("queryBody");
            if (!queryBody.isObject()) {
                return Optional.of(new ComponentBindingAnalysis(
                    componentId,
                    componentName,
                    location,
                    BindingStatus.CONFLICT,
                    List.of(),
                    null,
                    null,
                    "INVALID_DATASET_BINDING: datasetConfig.queryBody missing"
                ));
            }
            return Optional.of(new ComponentBindingAnalysis(
                componentId,
                componentName,
                location,
                BindingStatus.ALREADY_NORMALIZED,
                List.of(),
                null,
                null,
                "Governed dataset binding enforced by AnalysisPolicyPlanner"
            ));
        }

        JsonNode sqlConfig = dataSource.has("sqlConfig") && dataSource.get("sqlConfig").isObject()
            ? dataSource.get("sqlConfig")
            : (dataSource.has("databaseConfig") && dataSource.get("databaseConfig").isObject()
                ? dataSource.get("databaseConfig")
                : null);

        if (sqlConfig == null) {
            // Static / decorative / API component without SQL binding
            return Optional.empty();
        }

        String sql = firstText(sqlConfig.path("query").asText(null));
        String scopeExempt = firstText(dataSource.path("scopeExempt").asText(null));
        SqlAnalysisResult result = analyzeAndNormalizeSql(sql, sqlConfig.get("parameterBindings"), scopeExempt, validDeptCodes);
        return Optional.of(new ComponentBindingAnalysis(
            componentId,
            componentName,
            location,
            result.status(),
            result.deptTags(),
            sql,
            result.convertedSql(),
            result.reason()
        ));
    }

    static SqlAnalysisResult analyzeAndNormalizeSql(
        String sql,
        JsonNode parameterBindings,
        String scopeExempt,
        Set<String> validDeptCodes
    ) {
        if (sql == null || sql.isBlank()) {
            return new SqlAnalysisResult(BindingStatus.CONFLICT, List.of(), null, "EMPTY_SQL: SQL query text is blank");
        }

        Set<String> templateTags = extractTemplateTags(sql);
        Set<String> deptTags = detectDepartmentTags(templateTags, parameterBindings);
        List<String> deptTagList = List.copyOf(deptTags);

        // Optional catalog validation for hardcoded dept defaults or strict dept_code literals
        if (validDeptCodes != null && !validDeptCodes.isEmpty()) {
            String unmappedBinding = findUnmappedDeptDefault(parameterBindings, deptTags, validDeptCodes);
            if (unmappedBinding != null) {
                return new SqlAnalysisResult(
                    BindingStatus.CONFLICT,
                    deptTagList,
                    null,
                    "UNMAPPED_DEPT_REFERENCE: default dept parameter value not in canonical catalog (" + unmappedBinding + ")"
                );
            }
            String unmappedLiteral = findUnmappedDeptCodeLiteral(sql, validDeptCodes);
            if (unmappedLiteral != null) {
                return new SqlAnalysisResult(
                    BindingStatus.CONFLICT,
                    deptTagList,
                    null,
                    "UNMAPPED_DEPT_REFERENCE: hardcoded dept_code literal not in canonical catalog (" + unmappedLiteral + ")"
                );
            }
        }

        // Dictionary exemption verification
        if (scopeExempt != null && ("DICTIONARY".equalsIgnoreCase(scopeExempt) || "DICTIONARYONLY".equalsIgnoreCase(scopeExempt))) {
            if (!isPublicOrDictionaryOnlySql(sql)) {
                return new SqlAnalysisResult(
                    BindingStatus.CONFLICT,
                    deptTagList,
                    null,
                    "INVALID_SCOPE_EXEMPT: scopeExempt=" + scopeExempt + " references non-dictionary business table"
                );
            }
            return new SqlAnalysisResult(
                BindingStatus.WHITELISTED_PUBLIC,
                deptTagList,
                sql,
                "Whitelisted dictionary-only component (" + scopeExempt + ")"
            );
        }

        if (deptTags.isEmpty()) {
            if (isPublicOrDictionaryOnlySql(sql)) {
                return new SqlAnalysisResult(
                    BindingStatus.WHITELISTED_PUBLIC,
                    List.of(),
                    sql,
                    "Whitelisted table-less or dictionary-only query"
                );
            }
            return new SqlAnalysisResult(
                BindingStatus.CONFLICT,
                List.of(),
                null,
                "UNBOUND_DEPT_REFERENCE: business table query has no department parameter binding"
            );
        }

        // Step 1: Validate and unwrap optional [[ ... ]] blocks containing dept tags
        StringBuilder unwrappedBuilder = new StringBuilder(sql.length());
        Matcher optMatcher = OPTIONAL_BLOCK.matcher(sql);
        int cursor = 0;
        boolean unwrappedAny = false;

        while (optMatcher.find()) {
            String blockContent = optMatcher.group(1);
            Set<String> blockTags = extractTemplateTags(blockContent);
            boolean hasDeptTag = blockTags.stream().anyMatch(deptTags::contains);
            boolean hasNonDeptTag = blockTags.stream().anyMatch(t -> !deptTags.contains(t));

            if (hasDeptTag && hasNonDeptTag) {
                return new SqlAnalysisResult(
                    BindingStatus.CONFLICT,
                    deptTagList,
                    null,
                    "MIXED_OPTIONAL_BLOCK: optional block mixes department tag with non-department tag(s)"
                );
            }

            if (hasDeptTag) {
                String trimmedBlock = blockContent.trim();
                if (STARTS_WITH_OR.matcher(trimmedBlock).find()) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "AMBIGUOUS_OR_PREDICATE: optional department predicate starts with OR"
                    );
                }
                unwrappedBuilder.append(sql, cursor, optMatcher.start());
                if (unwrappedBuilder.length() > 0 && !Character.isWhitespace(unwrappedBuilder.charAt(unwrappedBuilder.length() - 1))) {
                    unwrappedBuilder.append(' ');
                }
                unwrappedBuilder.append(trimmedBlock);
                if (optMatcher.end() < sql.length() && !Character.isWhitespace(sql.charAt(optMatcher.end()))) {
                    unwrappedBuilder.append(' ');
                }
                cursor = optMatcher.end();
                unwrappedAny = true;
            }
        }
        unwrappedBuilder.append(sql, cursor, sql.length());
        String workingSql = unwrappedBuilder.toString();

        // Step 2: Inspect every dept tag occurrence and rewrite clean `col = {{tag}}` to `col IN ({{tag}})`
        Matcher tagMatcher = TEMPLATE_TAG.matcher(workingSql);
        StringBuilder finalSql = new StringBuilder(workingSql.length() + 32);
        int rewriteCursor = 0;
        boolean rewroteEquality = false;
        int matchedDeptOccurrences = 0;

        while (tagMatcher.find()) {
            String tagName = firstText(tagMatcher.group(1), tagMatcher.group(2));
            if (tagName == null || !deptTags.contains(tagName)) {
                continue;
            }
            matchedDeptOccurrences++;
            String token = workingSql.substring(tagMatcher.start(), tagMatcher.end());
            String prefix = workingSql.substring(0, tagMatcher.start());
            String suffix = workingSql.substring(tagMatcher.end());

            // Check if already clean `col IN ({{tag}})`
            Matcher inMatch = CLEAN_IN_PREFIX.matcher(prefix);
            if (inMatch.matches() && suffix.matches("(?s)^\\s*\\)[\\s\\S]*")) {
                String matchedCol = inMatch.group(2);
                String bareCol = matchedCol.replace("\"", "").toLowerCase(Locale.ROOT);
                if (SQL_NON_COLUMN_KEYWORDS.contains(bareCol)) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "UNSUPPORTED_DEPT_PREDICATE: invalid or negated IN predicate (" + matchedCol + ") on department tag " + tagName
                    );
                }
                String beforeCol = inMatch.group(1);
                // Ensure not `NOT IN` and not `OR col IN (...)`
                String colAndBefore = prefix.substring(0, inMatch.start(2));
                String betweenColAndIn = prefix.substring(inMatch.end(2));
                if (ENDS_WITH_NOT.matcher(betweenColAndIn).find() || ENDS_WITH_NOT.matcher(colAndBefore).find()) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "UNSUPPORTED_DEPT_PREDICATE: negated NOT IN predicate on department tag " + tagName
                    );
                }
                if (ENDS_WITH_OR.matcher(beforeCol).find() || ENDS_WITH_OR.matcher(colAndBefore).find()) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "AMBIGUOUS_OR_PREDICATE: department IN predicate combined with OR"
                    );
                }
                int closeParenOffset = suffix.indexOf(')');
                String afterCloseParen = suffix.substring(closeParenOffset + 1);
                if (STARTS_WITH_OR.matcher(afterCloseParen).find()) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "AMBIGUOUS_OR_PREDICATE: department IN predicate followed by OR"
                    );
                }
                continue;
            }

            // Check if clean single-value equality `col = {{tag}}`
            Matcher eqMatch = CLEAN_EQ_PREFIX.matcher(prefix);
            if (eqMatch.matches()) {
                String matchedCol = eqMatch.group(2);
                String bareCol = matchedCol.replace("\"", "").toLowerCase(Locale.ROOT);
                if (SQL_NON_COLUMN_KEYWORDS.contains(bareCol)) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "UNSUPPORTED_DEPT_PREDICATE: invalid column expression (" + matchedCol + ") on department tag " + tagName
                    );
                }
                String beforeCol = eqMatch.group(1);
                String colAndBefore = prefix.substring(0, eqMatch.start(2));
                if (ENDS_WITH_OR.matcher(beforeCol).find() || ENDS_WITH_OR.matcher(colAndBefore).find()) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "AMBIGUOUS_OR_PREDICATE: department equality predicate combined with OR"
                    );
                }
                if (STARTS_WITH_OR.matcher(suffix).find()) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "AMBIGUOUS_OR_PREDICATE: department equality predicate followed by OR"
                    );
                }
                if (STARTS_WITH_UNSAFE_RHS.matcher(suffix).find()) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "UNSUPPORTED_DEPT_PREDICATE: department equality has trailing cast/expression operator"
                    );
                }

                // Locate the `=` character immediately after the column
                int eqIdx = prefix.lastIndexOf('=');
                if (eqIdx < rewriteCursor) {
                    return new SqlAnalysisResult(
                        BindingStatus.CONFLICT,
                        deptTagList,
                        null,
                        "UNSUPPORTED_DEPT_PREDICATE: overlapping department expression near " + tagName
                    );
                }
                // Guard against !=, <=, >=, :=
                if (eqIdx > 0) {
                    char prevChar = prefix.charAt(eqIdx - 1);
                    if (prevChar == '!' || prevChar == '<' || prevChar == '>' || prevChar == ':') {
                        return new SqlAnalysisResult(
                            BindingStatus.CONFLICT,
                            deptTagList,
                            null,
                            "UNSUPPORTED_DEPT_PREDICATE: non-equality comparison operator on department tag " + tagName
                        );
                    }
                }

                finalSql.append(workingSql, rewriteCursor, eqIdx);
                finalSql.append("IN (").append(token).append(")");
                rewriteCursor = tagMatcher.end();
                rewroteEquality = true;
                continue;
            }

            return new SqlAnalysisResult(
                BindingStatus.CONFLICT,
                deptTagList,
                null,
                "UNSUPPORTED_DEPT_PREDICATE: ambiguous or unsupported expression for department tag " + tagName
            );
        }

        finalSql.append(workingSql, rewriteCursor, workingSql.length());
        String normalizedSql = finalSql.toString();

        if (matchedDeptOccurrences == 0) {
            return new SqlAnalysisResult(
                BindingStatus.CONFLICT,
                deptTagList,
                null,
                "UNBOUND_DEPT_REFERENCE: department parameter declared but unused in SQL"
            );
        }

        if (unwrappedAny || rewroteEquality) {
            String reason = (rewroteEquality && unwrappedAny)
                ? "Unwrapped optional [[...]] block and converted = {{deptVar}} to IN ({{deptVar}})"
                : (rewroteEquality
                    ? "Converted single-value = {{deptVar}} to multi-value IN ({{deptVar}})"
                    : "Unwrapped optional [[...]] block around IN ({{deptVar}}) so empty parameter cannot bypass scope");
            return new SqlAnalysisResult(BindingStatus.CONVERTIBLE, deptTagList, normalizedSql, reason);
        }

        return new SqlAnalysisResult(
            BindingStatus.ALREADY_NORMALIZED,
            deptTagList,
            sql,
            "Already uses mandatory multi-value IN ({{deptVar}})"
        );
    }

    // ---- Version transformation helpers ----

    private TransformedVersionPayload transformVersionPayload(
        AnalyticsScreenVersion version,
        Set<String> validDeptCodes
    ) {
        int converted = 0;
        String newComponentsJson = version.getComponentsJson();
        if (newComponentsJson != null && !newComponentsJson.isBlank()) {
            try {
                JsonNode root = objectMapper.readTree(newComponentsJson);
                if (root != null && root.isArray()) {
                    ArrayNode copy = root.deepCopy();
                    converted += rewriteComponentArrayInPlace(copy, validDeptCodes);
                    if (converted > 0) {
                        newComponentsJson = objectMapper.writeValueAsString(copy);
                    }
                }
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to rewrite componentsJson for screen " + version.getScreenId(), ex);
            }
        }

        String newPagesJson = version.getPagesJson();
        int pagesConverted = 0;
        if (newPagesJson != null && !newPagesJson.isBlank()) {
            try {
                JsonNode pages = objectMapper.readTree(newPagesJson);
                if (pages != null && pages.isArray()) {
                    ArrayNode pagesCopy = pages.deepCopy();
                    for (JsonNode page : pagesCopy) {
                        if (page != null && page.isObject() && page.path("components").isArray()) {
                            pagesConverted += rewriteComponentArrayInPlace((ArrayNode) page.get("components"), validDeptCodes);
                        }
                    }
                    if (pagesConverted > 0) {
                        newPagesJson = objectMapper.writeValueAsString(pagesCopy);
                    }
                }
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to rewrite pagesJson for screen " + version.getScreenId(), ex);
            }
        }

        return new TransformedVersionPayload(newComponentsJson, newPagesJson, converted + pagesConverted);
    }

    private int rewriteComponentArrayInPlace(ArrayNode array, Set<String> validDeptCodes) {
        int count = 0;
        for (JsonNode comp : array) {
            if (comp == null || !comp.isObject()) {
                continue;
            }
            if (rewriteDataSourceInPlace(comp.get("dataSource"), validDeptCodes)) {
                count++;
            }
            JsonNode levels = comp.path("drillDown").path("levels");
            if (levels.isArray()) {
                for (JsonNode level : levels) {
                    if (level != null && level.isObject() && rewriteDataSourceInPlace(level.get("dataSource"), validDeptCodes)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private boolean rewriteDataSourceInPlace(JsonNode dataSource, Set<String> validDeptCodes) {
        if (dataSource == null || !dataSource.isObject()) {
            return false;
        }
        ObjectNode sqlConfig = dataSource.has("sqlConfig") && dataSource.get("sqlConfig").isObject()
            ? (ObjectNode) dataSource.get("sqlConfig")
            : (dataSource.has("databaseConfig") && dataSource.get("databaseConfig").isObject()
                ? (ObjectNode) dataSource.get("databaseConfig")
                : null);
        if (sqlConfig == null) {
            return false;
        }
        String sql = firstText(sqlConfig.path("query").asText(null));
        String scopeExempt = firstText(dataSource.path("scopeExempt").asText(null));
        SqlAnalysisResult analyzed = analyzeAndNormalizeSql(sql, sqlConfig.get("parameterBindings"), scopeExempt, validDeptCodes);
        if (analyzed.status() == BindingStatus.CONVERTIBLE && analyzed.convertedSql() != null && !analyzed.convertedSql().equals(sql)) {
            sqlConfig.put("query", analyzed.convertedSql());
            return true;
        }
        return false;
    }

    private AnalyticsScreenVersion cloneVersionWithUpdatedBindings(
        AnalyticsScreenVersion source,
        String updatedComponentsJson,
        String updatedPagesJson,
        int nextVersionNo,
        Long actorId,
        Instant publishedAt
    ) {
        AnalyticsScreenVersion copy = new AnalyticsScreenVersion();
        copy.setScreenId(source.getScreenId());
        copy.setVersionNo(nextVersionNo);
        copy.setStatus(STATUS_PUBLISHED);
        copy.setName(source.getName());
        copy.setDescription(source.getDescription());
        copy.setWidth(source.getWidth());
        copy.setHeight(source.getHeight());
        copy.setBackgroundColor(source.getBackgroundColor());
        copy.setBackgroundImage(source.getBackgroundImage());
        copy.setTheme(source.getTheme());
        copy.setComponentsJson(updatedComponentsJson);
        copy.setVariablesJson(source.getVariablesJson());
        copy.setPagesJson(updatedPagesJson);
        copy.setCarouselJson(source.getCarouselJson());
        copy.setV2SpecJson(source.getV2SpecJson());
        copy.setCreatorId(actorId != null ? actorId : source.getCreatorId());
        copy.setCurrentPublished(true);
        copy.setPublishedAt(publishedAt);
        return copy;
    }

    // ---- Internal helpers ----

    private List<AnalyticsScreen> loadTargetScreens(List<Long> screenIds) {
        if (screenIds == null || screenIds.isEmpty()) {
            return screenRepository.findAllByArchivedFalseOrderByIdDesc();
        }
        List<Long> cleanIds = screenIds.stream().filter(Objects::nonNull).distinct().toList();
        if (cleanIds.isEmpty()) {
            return List.of();
        }
        return screenRepository.findAllByIdInAndArchivedFalse(cleanIds);
    }

    private Map<Long, AnalyticsScreenVersion> loadPublishedVersions(List<AnalyticsScreen> screens) {
        if (screens.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = screens.stream().map(AnalyticsScreen::getId).filter(Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, AnalyticsScreenVersion> byScreen = new HashMap<>();
        for (AnalyticsScreenVersion version : screenVersionRepository.findAllByScreenIdInAndCurrentPublishedTrue(ids)) {
            byScreen.merge(
                version.getScreenId(),
                version,
                (a, b) -> (b.getVersionNo() != null && (a.getVersionNo() == null || b.getVersionNo() > a.getVersionNo())) ? b : a
            );
        }
        return byScreen;
    }

    private static List<String> collectPlanConflicts(ScreenMigrationPlan plan, String preflightConflict) {
        List<String> out = new ArrayList<>();
        if (preflightConflict != null) {
            out.add(preflightConflict);
        }
        for (ComponentBindingAnalysis c : plan.components()) {
            if (c.status() == BindingStatus.CONFLICT) {
                out.add(c.componentId() + ": " + c.reason());
            }
        }
        return List.copyOf(out);
    }

    private static Set<String> extractTemplateTags(String sql) {
        Set<String> tags = new LinkedHashSet<>();
        if (sql == null || sql.isBlank()) {
            return tags;
        }
        Matcher m = TEMPLATE_TAG.matcher(sql);
        while (m.find()) {
            String tag = firstText(m.group(1), m.group(2));
            if (tag != null) {
                tags.add(tag);
            }
        }
        return tags;
    }

    private static Set<String> detectDepartmentTags(Set<String> templateTags, JsonNode parameterBindings) {
        Set<String> out = new LinkedHashSet<>();
        for (String tag : templateTags) {
            String normalized = tag.toLowerCase(Locale.ROOT).replace("-", "_");
            if (DEPT_PARAM_NAMES.contains(normalized)) {
                out.add(tag);
            }
        }
        if (parameterBindings != null && parameterBindings.isArray()) {
            for (JsonNode binding : parameterBindings) {
                String name = firstText(binding.path("name").asText(null));
                String variableKey = firstText(binding.path("variableKey").asText(null));
                if (name != null && templateTags.contains(name) && variableKey != null) {
                    String normalizedVar = variableKey.toLowerCase(Locale.ROOT).replace("-", "_");
                    if (DEPT_PARAM_NAMES.contains(normalizedVar)) {
                        out.add(name);
                    }
                }
            }
        }
        return out;
    }

    private static String findUnmappedDeptDefault(
        JsonNode parameterBindings,
        Set<String> deptTags,
        Set<String> validDeptCodes
    ) {
        if (parameterBindings == null || !parameterBindings.isArray()) {
            return null;
        }
        for (JsonNode binding : parameterBindings) {
            String name = firstText(binding.path("name").asText(null));
            if (name != null && deptTags.contains(name)) {
                String defaultValue = firstText(binding.path("value").asText(null));
                if (defaultValue != null && !validDeptCodes.contains(defaultValue)) {
                    return name + "=" + defaultValue;
                }
            }
        }
        return null;
    }

    private static String findUnmappedDeptCodeLiteral(String sql, Set<String> validDeptCodes) {
        Matcher m = HARDCODED_DEPT_CODE_LITERAL.matcher(sql);
        while (m.find()) {
            String literal = trimToNull(m.group(1));
            if (literal != null && !validDeptCodes.contains(literal)) {
                return literal;
            }
        }
        return null;
    }

    private static boolean isPublicOrDictionaryOnlySql(String sql) {
        String masked = maskQuotes(sql);
        Set<String> cteNames = collectCteNames(masked);
        Matcher m = FROM_OR_JOIN_TABLE.matcher(masked);
        boolean foundTable = false;
        while (m.find()) {
            if (isPrecededByDistinctOrExtract(masked, m.start())) {
                continue;
            }
            String table = m.group(1).toLowerCase(Locale.ROOT);
            if (cteNames.contains(table)) {
                continue;
            }
            foundTable = true;
            if (!isDictionaryTableName(table)) {
                return false;
            }
        }
        // True for both table-less constant queries and dictionary-only queries
        return true;
    }

    private static boolean isDictionaryTableName(String lowerTable) {
        return lowerTable.startsWith("dim_") || lowerTable.startsWith("std_") || lowerTable.startsWith("dict_");
    }

    private static Set<String> collectCteNames(String maskedSql) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = CTE_DEFINITION.matcher(maskedSql);
        while (m.find()) {
            String name = trimToNull(m.group(1));
            if (name != null) {
                out.add(name.toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static boolean isPrecededByDistinctOrExtract(String text, int keywordStart) {
        int end = keywordStart;
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        int start = end;
        while (start > 0 && (Character.isLetterOrDigit(text.charAt(start - 1)) || text.charAt(start - 1) == '_')) {
            start--;
        }
        if (end <= start) {
            return false;
        }
        String prev = text.substring(start, end).toLowerCase(Locale.ROOT);
        return "distinct".equals(prev) || "year".equals(prev) || "month".equals(prev) || "day".equals(prev) || "quarter".equals(prev);
    }

    private static String maskQuotes(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (inSingle) {
                if (ch == '\'' && (i + 1 >= sql.length() || sql.charAt(i + 1) != '\'')) {
                    inSingle = false;
                } else if (ch == '\'') {
                    out.append(' ');
                    i++;
                }
                out.append(' ');
            } else if (inDouble) {
                if (ch == '"') {
                    inDouble = false;
                }
                out.append(' ');
            } else if (ch == '\'') {
                inSingle = true;
                out.append(' ');
            } else if (ch == '"') {
                inDouble = true;
                out.append(' ');
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    private static Set<String> normalizeDeptCodeSet(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String item : raw) {
            String trimmed = trimToNull(item);
            if (trimmed != null) {
                out.add(trimmed);
            }
        }
        return Set.copyOf(out);
    }

    private static String resolveBatchId(String requested) {
        String clean = trimToNull(requested);
        if (clean != null) {
            if (clean.length() > 64) {
                throw new IllegalArgumentException("batchId length must be <= 64");
            }
            return clean;
        }
        return "dept-mig-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static Instant truncateToMicros(Instant instant) {
        return instant == null ? null : instant.truncatedTo(ChronoUnit.MICROS);
    }

    private String writeJsonQuietly(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String firstText(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            String clean = trimToNull(v);
            if (clean != null) {
                return clean;
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    // ---- DTOs & Value Types ----

    public enum BindingStatus {
        CONVERTIBLE,
        ALREADY_NORMALIZED,
        WHITELISTED_PUBLIC,
        CONFLICT
    }

    public record PreviewRequest(List<Long> screenIds, Set<String> validDeptCodes) {}

    public record PreviewResponse(
        int totalScreensScanned,
        int convertibleScreens,
        int alreadyNormalizedScreens,
        int whitelistedOnlyScreens,
        int conflictScreens,
        int convertibleComponents,
        int alreadyNormalizedComponents,
        int whitelistedPublicComponents,
        int conflictComponents,
        boolean hasConflicts,
        List<ScreenMigrationPlan> screens
    ) {}

    public record ScreenMigrationPlan(
        Long screenId,
        String screenName,
        Long currentPublishedVersionId,
        Integer currentPublishedVersionNo,
        String classification,
        BindingStatus status,
        int convertibleCount,
        int alreadyNormalizedCount,
        int whitelistedPublicCount,
        int conflictCount,
        List<ComponentBindingAnalysis> components
    ) {}

    public record ComponentBindingAnalysis(
        String componentId,
        String componentName,
        String location,
        BindingStatus status,
        List<String> deptTags,
        String originalSql,
        String convertedSql,
        String reason
    ) {}

    public record ApplyRequest(
        List<Long> screenIds,
        Boolean abortOnConflict,
        Map<Long, Long> expectedPublishedVersionIds,
        Set<String> validDeptCodes,
        String batchId
    ) {}

    public record ApplyResponse(
        String batchId,
        boolean abortedDueToConflict,
        int appliedScreens,
        int unchangedScreens,
        int conflictScreens,
        int convertedComponents,
        List<ScreenApplyResult> results
    ) {}

    public record ScreenApplyResult(
        Long screenId,
        String screenName,
        String status,
        Long previousVersionId,
        Long migratedVersionId,
        int convertedComponents,
        List<String> conflicts
    ) {}

    public record RollbackRequest(String batchId, List<Long> screenIds) {}

    public record RollbackResponse(
        String batchId,
        int rolledBackScreens,
        int skippedScreens,
        int alreadyRolledBackScreens,
        List<ScreenRollbackResult> results
    ) {}

    public record ScreenRollbackResult(
        Long screenId,
        String status,
        Long previousCurrentVersionId,
        Long restoredVersionId,
        String message
    ) {}

    public record BatchSummary(String batchId, int totalRecords, List<BatchRecordView> items) {}

    public record BatchRecordView(
        Long screenId,
        Long previousVersionId,
        Long migratedVersionId,
        String status,
        Integer convertedComponentCount,
        Long appliedBy,
        Instant appliedAt,
        Long rolledBackBy,
        Instant rolledBackAt
    ) {}

    record SqlAnalysisResult(BindingStatus status, List<String> deptTags, String convertedSql, String reason) {}

    private record TransformedVersionPayload(String componentsJson, String pagesJson, int convertedCount) {}
}
