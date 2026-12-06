package com.yuzhi.dts.platform.service.governance;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovCleansingFunction;
import com.yuzhi.dts.platform.domain.governance.GovDataEditLog;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.domain.governance.GovRuleVersion;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovCleansingFunctionRepository;
import com.yuzhi.dts.platform.repository.governance.GovDataEditLogRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleVersionRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import jakarta.persistence.EntityNotFoundException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.lang.Nullable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Rule-matched data cleansing model selection, read-only preview, and controlled transactional execution
 * for managed {@code ods_*} datasets (GAP-33, 2.3.2.2-8).
 */
@Service
public class QualityRuleCleansingService {

    private static final Logger log = LoggerFactory.getLogger(QualityRuleCleansingService.class);

    public static final int DEFAULT_SAMPLE_LIMIT = 20;
    public static final int MAX_SAMPLE_LIMIT = 50;

    private static final String ODS_PREFIX = "ods_";
    private static final String OUTPUT_PREFIX = "dwd_";
    private static final String OUTPUT_SUFFIX = "_cleansed";
    private static final int MAX_IDENTIFIER_LENGTH = 63;
    private static final String TRIM_INVISIBLE_CODE = "TRIM_INVISIBLE";
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{([A-Za-z0-9_]+)\\}\\}");
    private static final Pattern LEGACY_DOUBLE_ESCAPED_UTF8_NBSP = Pattern.compile("(?i)\\\\\\\\xc2\\\\\\\\xa0");
    private static final Pattern LEGACY_SINGLE_ESCAPED_UTF8_NBSP = Pattern.compile("(?i)\\\\xc2\\\\xa0");
    private static final Pattern FORBIDDEN_SQL_KEYWORDS = Pattern.compile(
        "(?i)\\b(INSERT|UPDATE|DELETE|DROP|TRUNCATE|ALTER|CREATE|GRANT|REVOKE|COPY|EXEC|EXECUTE|CALL|UNION|INTO|SELECT|PG_READ_FILE|PG_WRITE_FILE|LO_IMPORT|LO_EXPORT)\\b"
    );
    private static final Set<String> SYSTEM_SCHEMAS = Set.of(
        "pg_catalog",
        "information_schema",
        "pg_toast",
        "pg_temp",
        "sys",
        "system",
        "mysql",
        "performance_schema",
        "master",
        "msdb",
        "tempdb",
        "model",
        "admin",
        "dts_admin",
        "keycloak"
    );
    private static final Set<String> PROTECTED_SYSTEM_COLUMNS = Set.of(
        "id",
        "source_system",
        "import_time",
        "_quality_blocked",
        "_quality_checked_at"
    );
    private static final Set<String> LOCAL_PG_DATASET_TYPES = Set.of(
        "jdbc",
        "postgres",
        "postgresql",
        "pg"
    );
    private static final Set<String> POSTGRES_EXPLICIT_TYPES = Set.of("postgres", "postgresql", "pg", "jdbc:postgresql");
    private static final String COLUMN_SCHEMA_QUERY =
        "SELECT lower(column_name), lower(data_type) FROM information_schema.columns " +
        "WHERE lower(table_schema) = ? AND lower(table_name) = ? ORDER BY ordinal_position";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final GovCleansingFunctionRepository functionRepository;
    private final GovQualityRunRepository runRepository;
    private final GovRuleVersionRepository ruleVersionRepository;
    private final GovRuleBindingRepository ruleBindingRepository;
    private final GovDataEditLogRepository editLogRepository;
    private final CatalogDatasetRepository datasetRepository;
    private final InfraDataSourceRepository dataSourceRepository;
    private final QualityRunService qualityRunService;
    private final AccessChecker accessChecker;
    private final QualityEffectiveDepartmentResolver departmentResolver;
    private final JdbcSqlExecutor jdbcSqlExecutor;
    @Nullable
    private final DataSource defaultDataSource;
    private final GovernanceProperties governanceProperties;
    private final ObjectMapper objectMapper;

    @Autowired
    public QualityRuleCleansingService(
        GovCleansingFunctionRepository functionRepository,
        GovQualityRunRepository runRepository,
        GovRuleVersionRepository ruleVersionRepository,
        GovRuleBindingRepository ruleBindingRepository,
        GovDataEditLogRepository editLogRepository,
        CatalogDatasetRepository datasetRepository,
        InfraDataSourceRepository dataSourceRepository,
        QualityRunService qualityRunService,
        AccessChecker accessChecker,
        QualityEffectiveDepartmentResolver departmentResolver,
        JdbcSqlExecutor jdbcSqlExecutor,
        @Nullable DataSource defaultDataSource,
        GovernanceProperties governanceProperties,
        ObjectMapper objectMapper
    ) {
        this.functionRepository = functionRepository;
        this.runRepository = runRepository;
        this.ruleVersionRepository = ruleVersionRepository;
        this.ruleBindingRepository = ruleBindingRepository;
        this.editLogRepository = editLogRepository;
        this.datasetRepository = datasetRepository;
        this.dataSourceRepository = dataSourceRepository;
        this.qualityRunService = qualityRunService;
        this.accessChecker = accessChecker;
        this.departmentResolver = departmentResolver;
        this.jdbcSqlExecutor = jdbcSqlExecutor;
        this.defaultDataSource = defaultDataSource;
        this.governanceProperties = governanceProperties;
        this.objectMapper = objectMapper;
    }

    // ---- Exception & DTO types ----------------------------------------------

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public static class InvalidCleansingRequestException extends IllegalArgumentException {

        public InvalidCleansingRequestException(String message) {
            super(message);
        }
    }

    public record CleansingFunctionDto(
        UUID id,
        String code,
        String name,
        String category,
        String targetType,
        String template,
        String expression,
        List<String> requiredParams,
        boolean parameterless,
        String description,
        Integer displayOrder,
        Boolean builtin
    ) {}

    public record CleansingRequest(
        List<String> functionCodes,
        List<UUID> functionIds,
        List<String> targetColumns,
        Map<String, Object> params,
        Integer sampleLimit,
        String previewChecksum,
        String reason,
        boolean rebuildFromOds
    ) {
        public CleansingRequest(
            List<String> functionCodes,
            List<UUID> functionIds,
            List<String> targetColumns,
            Map<String, Object> params,
            Integer sampleLimit,
            String previewChecksum,
            String reason
        ) {
            this(functionCodes, functionIds, targetColumns, params, sampleLimit, previewChecksum, reason, false);
        }

        public static CleansingRequest empty() {
            return new CleansingRequest(List.of(), List.of(), List.of(), Map.of(), DEFAULT_SAMPLE_LIMIT, null, null, false);
        }

        public int effectiveSampleLimit() {
            int raw = sampleLimit != null ? sampleLimit : DEFAULT_SAMPLE_LIMIT;
            return Math.max(1, Math.min(MAX_SAMPLE_LIMIT, raw));
        }

        public boolean hasExplicitFunctions() {
            return (functionCodes != null && !functionCodes.isEmpty()) || (functionIds != null && !functionIds.isEmpty());
        }

        public static CleansingRequest fromMap(@Nullable Map<String, Object> body) {
            if (body == null || body.isEmpty()) {
                return empty();
            }
            List<String> codes = new ArrayList<>();
            collectUpperStrings(body.get("functionCodes"), codes);
            collectUpperStrings(body.get("functionCode"), codes);
            collectUpperStrings(body.get("cleansingFunctions"), codes);
            collectUpperStrings(body.get("cleansingFunctionCode"), codes);
            collectUpperStrings(body.get("cleansingModel"), codes);

            List<UUID> ids = new ArrayList<>();
            collectUuids(body.get("functionIds"), ids);
            collectUuids(body.get("functionId"), ids);

            List<String> columns = new ArrayList<>();
            collectRawStrings(body.get("targetColumns"), columns);
            collectRawStrings(body.get("targetColumn"), columns);
            collectRawStrings(body.get("columns"), columns);
            collectRawStrings(body.get("column"), columns);
            collectRawStrings(body.get("columnName"), columns);
            collectRawStrings(body.get("fieldRefs"), columns);

            Map<String, Object> params = new LinkedHashMap<>();
            Object rawParams = body.get("params");
            if (rawParams instanceof Map<?, ?> map) {
                map.forEach((k, v) -> {
                    if (k != null && StringUtils.hasText(String.valueOf(k))) {
                        params.put(String.valueOf(k).trim(), v);
                    }
                });
            }
            copyFallbackParam(body, params, "default_value");
            copyFallbackParam(body, params, "defaultValue");
            copyFallbackParam(body, params, "target");
            copyFallbackParam(body, params, "aliases");

            Integer limit = parseInteger(body.get("sampleLimit"));
            if (limit == null) {
                limit = parseInteger(body.get("limit"));
            }

            String checksum = firstNonBlankText(body.get("previewChecksum"), body.get("checksum"));
            String reason = firstNonBlankText(body.get("reason"), body.get("editReason"));
            boolean rebuildFromOds = parseBoolean(body.get("rebuildFromOds"));

            return new CleansingRequest(
                List.copyOf(new LinkedHashSet<>(codes)),
                List.copyOf(new LinkedHashSet<>(ids)),
                List.copyOf(new LinkedHashSet<>(columns)),
                Collections.unmodifiableMap(params),
                limit != null ? limit : DEFAULT_SAMPLE_LIMIT,
                checksum,
                reason,
                rebuildFromOds
            );
        }
    }

    public record ColumnCleansingStep(
        String column,
        String renderedExpression,
        List<GovCleansingFunction> models
    ) {}

    public record CleansingPlan(
        boolean matched,
        String status,
        String reason,
        String matchSource,
        GovQualityRun run,
        CatalogDataset dataset,
        String targetTable,
        List<String> targetColumns,
        List<GovCleansingFunction> models,
        List<ColumnCleansingStep> steps,
        String previewChecksum,
        boolean rebuildFromOds
    ) {
        public CleansingPlan(
            boolean matched,
            String status,
            String reason,
            String matchSource,
            GovQualityRun run,
            CatalogDataset dataset,
            String targetTable,
            List<String> targetColumns,
            List<GovCleansingFunction> models,
            List<ColumnCleansingStep> steps,
            String previewChecksum
        ) {
            this(matched, status, reason, matchSource, run, dataset, targetTable, targetColumns, models, steps, previewChecksum, false);
        }
    }

    private enum OutputTableState {
        REBUILD_REQUIRED,
        POPULATE_AND_UPDATE,
        INCREMENTAL_UPDATE
    }

    private record ColumnSchema(String name, String dataType) {}

    private record CleansingExecutionOutcome(long updatedRows, String cleansingMode) {}

    private record TargetTable(String schema, String table, String qualifiedName) {}

    private record MatchedModels(List<GovCleansingFunction> functions, String matchSource) {}

    // ---- Public API ---------------------------------------------------------

    /**
     * Returns all enabled cleansing functions/models for catalog inspection.
     */
    @Transactional(readOnly = true)
    public List<CleansingFunctionDto> listCleansingFunctions() {
        List<GovCleansingFunction> enabled = functionRepository.findByEnabledTrueOrderByDisplayOrderAsc();
        if (enabled == null || enabled.isEmpty()) {
            return List.of();
        }
        return enabled.stream().filter(Objects::nonNull).map(this::toFunctionDto).toList();
    }

    /**
     * Resolves the cleansing plan for a quality run without executing any SQL.
     */
    @Transactional(readOnly = true)
    public CleansingPlan matchCleansingPlan(UUID runId, @Nullable CleansingRequest request) {
        return matchCleansingPlan(runId, request, null, false);
    }

    /**
     * Resolves the cleansing plan for a quality run with explicit department context.
     */
    @Transactional(readOnly = true)
    public CleansingPlan matchCleansingPlan(
        UUID runId,
        @Nullable CleansingRequest request,
        @Nullable String activeDept
    ) {
        return matchCleansingPlan(runId, request, activeDept, false);
    }

    /**
     * Executes a read-only preview of matching cleansing models and computes a deterministic SHA-256 checksum.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> preview(UUID runId, @Nullable Map<String, Object> body, String actor) {
        return preview(runId, body, actor, null);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> preview(
        UUID runId,
        @Nullable Map<String, Object> body,
        String actor,
        @Nullable String activeDept
    ) {
        CleansingRequest request = CleansingRequest.fromMap(body);
        CleansingPlan plan = matchCleansingPlan(runId, request, activeDept, false);
        if (!plan.matched()) {
            return buildUnmatchedResponse(plan, false);
        }

        int sampleLimit = request.effectiveSampleLimit();
        long affectedRows = 0L;
        List<Map<String, Object>> samples = new ArrayList<>();
        String outputTable = cleansedOutputTable(plan.targetTable());
        String cleansingMode;

        try (Connection conn = openTargetConnection(plan.dataset())) {
            configureReadOnlySafe(conn);
            OutputTableState outputState = plan.rebuildFromOds()
                ? OutputTableState.REBUILD_REQUIRED
                : inspectOutputTableState(conn, parseTargetTable(plan.targetTable()), outputTable);
            boolean incremental = !plan.rebuildFromOds() && outputState == OutputTableState.INCREMENTAL_UPDATE;
            String previewSourceTable = incremental ? outputTable : plan.targetTable();
            cleansingMode = incremental ? "INCREMENTAL" : "REBUILD";

            for (ColumnCleansingStep step : plan.steps()) {
                String countSql = buildPreviewCountSql(previewSourceTable, step.column(), step.renderedExpression());
                long stepCount = executeCountQuery(conn, countSql);
                affectedRows += stepCount;

                int remaining = sampleLimit - samples.size();
                if (stepCount > 0 && remaining > 0) {
                    String sampleSql = buildPreviewSampleSql(
                        previewSourceTable,
                        step.column(),
                        step.renderedExpression(),
                        remaining
                    );
                    samples.addAll(executeSampleQuery(conn, sampleSql, step.column(), remaining));
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("数据清洗预览 SQL 执行失败: " + ex.getMessage(), ex);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("matched", Boolean.TRUE);
        response.put("status", "PREVIEWED");
        response.put("runId", plan.run().getId().toString());
        response.put("datasetId", plan.dataset().getId().toString());
        response.put("targetTable", plan.targetTable());
        response.put("outputTable", outputTable);
        response.put("cleansingMode", cleansingMode);
        response.put("rebuildFromOds", plan.rebuildFromOds());
        response.put("targetColumns", plan.targetColumns());
        response.put("matchSource", plan.matchSource());
        response.put("appliedModels", buildAppliedModelsPayload(plan));
        response.put("affectedRows", affectedRows);
        response.put("samples", samples);
        response.put("previewChecksum", plan.previewChecksum());
        return response;
    }

    /**
     * Executes rule-matched cleansing transactionally: the bound managed {@code ods_*} table is copied
     * into its processing-layer table {@code dwd_*_cleansed}, the models are applied to that copy, and
     * the ODS table is left unchanged. Also records {@link GovDataEditLog}, and marks {@code run.setCleansingApplied(Boolean.TRUE)}.
     */
    @Transactional
    public Map<String, Object> execute(UUID runId, @Nullable Map<String, Object> body, String actor) {
        return execute(runId, body, actor, null);
    }

    @Transactional
    public Map<String, Object> execute(
        UUID runId,
        @Nullable Map<String, Object> body,
        String actor,
        @Nullable String activeDept
    ) {
        CleansingRequest request = CleansingRequest.fromMap(body);
        CleansingPlan plan = matchCleansingPlan(runId, request, activeDept, false);
        if (!plan.matched()) {
            return buildUnmatchedResponse(plan, true);
        }

        if (!StringUtils.hasText(request.previewChecksum())) {
            throw new InvalidCleansingRequestException("执行数据清洗前必须先完成只读预览并提交有效的 previewChecksum");
        }
        if (!request.previewChecksum().equalsIgnoreCase(plan.previewChecksum())) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "清洗预览校验和不匹配，请重新预览确认后再执行"
            );
        }

        return executePlan(plan, actor, request.reason());
    }

    /**
     * Opt-in auto-trigger cleansing: only runs when feature toggle is enabled and the rule matches
     * safe parameterless cleansing model(s).
     */
    @Transactional
    public Map<String, Object> autoCleanseIfEnabled(UUID runId, String actor) {
        return autoCleanseIfEligible(runId, actor, null);
    }

    @Transactional
    public Map<String, Object> autoCleanseIfEligible(UUID runId, String actor) {
        return autoCleanseIfEligible(runId, actor, null);
    }

    @Transactional
    public Map<String, Object> autoCleanseIfEligible(UUID runId, String actor, @Nullable String activeDept) {
        if (
            governanceProperties == null ||
            governanceProperties.getQuality() == null ||
            !governanceProperties.getQuality().isAutoCleanseEnabled()
        ) {
            Map<String, Object> disabled = new LinkedHashMap<>();
            disabled.put("matched", Boolean.FALSE);
            disabled.put("status", "DISABLED");
            disabled.put("reason", "auto-cleanse-disabled");
            if (runId != null) {
                disabled.put("runId", runId.toString());
            }
            disabled.put("updatedRows", 0L);
            disabled.put("affectedRows", 0L);
            disabled.put("appliedModels", List.of());
            return disabled;
        }

        CleansingPlan plan = matchCleansingPlan(runId, CleansingRequest.empty(), activeDept, true);
        if (!plan.matched()) {
            return buildUnmatchedResponse(plan, true);
        }
        return executePlan(plan, actor, "质量规则自动触发清洗");
    }

    // ---- Internal Planning & Matching ---------------------------------------

    private CleansingPlan matchCleansingPlan(
        UUID runId,
        @Nullable CleansingRequest incomingRequest,
        @Nullable String activeDept,
        boolean parameterlessOnly
    ) {
        if (runId == null) {
            throw new InvalidCleansingRequestException("runId 不能为空");
        }
        CleansingRequest request = incomingRequest != null ? incomingRequest : CleansingRequest.empty();

        // State-Pull step 1: verify run readability via QualityRunService
        qualityRunService.assertRunReadable(runId, activeDept);

        // State-Pull step 2: load run, rule, version, and bound dataset
        GovQualityRun run = runRepository
            .findById(runId)
            .orElseThrow(() -> new EntityNotFoundException("质量运行记录不存在: " + runId));

        GovRule rule = run.getRule();
        GovRuleVersion version = run.getRuleVersion();
        if (rule == null && version != null) {
            rule = version.getRule();
        }
        if (version == null && rule != null) {
            version = rule.getLatestVersion();
            if (version == null && rule.getId() != null && ruleVersionRepository != null) {
                version = ruleVersionRepository
                    .findFirstByRuleIdAndStatusOrderByVersionDesc(rule.getId(), "PUBLISHED")
                    .orElse(null);
            }
        }

        UUID datasetId = run.getDatasetId();
        if (datasetId == null && rule != null) {
            datasetId = rule.getDatasetId();
        }
        if (datasetId == null) {
            throw new AccessDeniedException("质量运行未绑定可授权的数据资产");
        }
        UUID resolvedDatasetId = datasetId;
        CatalogDataset dataset = datasetRepository
            .findById(resolvedDatasetId)
            .orElseThrow(() -> new EntityNotFoundException("关联数据资产不存在: " + resolvedDatasetId));

        // Security fence: UPDATE permission + department scope (fail-closed 403)
        assertUpdateAuthorized(dataset, activeDept);

        // Safety fence: managed ods_* table only, no system schemas (400)
        TargetTable targetTable = resolveAndValidateOdsTable(dataset);

        // Load enabled cleansing model whitelist
        List<GovCleansingFunction> enabledFunctions = functionRepository.findByEnabledTrueOrderByDisplayOrderAsc();
        Map<String, GovCleansingFunction> byCode = new LinkedHashMap<>();
        Map<UUID, GovCleansingFunction> byId = new LinkedHashMap<>();
        if (enabledFunctions != null) {
            for (GovCleansingFunction fn : enabledFunctions) {
                if (fn == null || !Boolean.TRUE.equals(fn.getEnabled()) || !StringUtils.hasText(fn.getCode())) {
                    continue;
                }
                byCode.put(fn.getCode().trim().toUpperCase(Locale.ROOT), fn);
                if (fn.getId() != null) {
                    byId.put(fn.getId(), fn);
                }
            }
        }

        Map<String, Object> definition = parseDefinition(version);
        Map<String, Object> mergedParams = mergeParameters(definition, request.params());

        // Resolve target columns (request override -> rule definition -> rule binding)
        List<String> targetColumns = resolveTargetColumns(request, definition, run, version, dataset.getId());

        // Resolve cleansing models in strict priority order
        MatchedModels matchedModels = resolveMatchedModels(
            request,
            rule,
            definition,
            mergedParams,
            byCode,
            byId
        );

        if (matchedModels.functions().isEmpty()) {
            return new CleansingPlan(
                false,
                "NO_MATCHING_MODEL",
                "no-matching-cleansing-model",
                "NONE",
                run,
                dataset,
                targetTable.qualifiedName(),
                targetColumns,
                List.of(),
                List.of(),
                null
            );
        }

        if (targetColumns.isEmpty()) {
            if (request.hasExplicitFunctions()) {
                throw new InvalidCleansingRequestException("未指定清洗目标列，且质量规则未绑定有效字段");
            }
            return new CleansingPlan(
                false,
                "NO_MATCHING_MODEL",
                "no-target-column",
                matchedModels.matchSource(),
                run,
                dataset,
                targetTable.qualifiedName(),
                List.of(),
                List.of(),
                List.of(),
                null
            );
        }

        if (parameterlessOnly) {
            boolean hasParameterized = matchedModels
                .functions()
                .stream()
                .anyMatch(fn -> !extractRequiredParams(normalizeBuiltinSqlExpression(fn.getCode(), fn.getSqlExpression())).isEmpty());
            if (hasParameterized) {
                return new CleansingPlan(
                    false,
                    "NO_MATCHING_MODEL",
                    "model-requires-parameters",
                    matchedModels.matchSource(),
                    run,
                    dataset,
                    targetTable.qualifiedName(),
                    targetColumns,
                    List.of(),
                    List.of(),
                    null,
                    request.rebuildFromOds()
                );
            }
        } else if (!request.hasExplicitFunctions()) {
            boolean missingRequiredParam = false;
            for (GovCleansingFunction fn : matchedModels.functions()) {
                String normalizedExpr = normalizeBuiltinSqlExpression(fn.getCode(), fn.getSqlExpression());
                for (String param : extractRequiredParams(normalizedExpr)) {
                    if (!hasNonBlankParam(mergedParams, param)) {
                        missingRequiredParam = true;
                        break;
                    }
                }
                if (missingRequiredParam) {
                    break;
                }
            }
            if (missingRequiredParam) {
                return new CleansingPlan(
                    false,
                    "NO_MATCHING_MODEL",
                    "model-requires-parameters",
                    matchedModels.matchSource(),
                    run,
                    dataset,
                    targetTable.qualifiedName(),
                    targetColumns,
                    List.copyOf(matchedModels.functions()),
                    List.of(),
                    null,
                    request.rebuildFromOds()
                );
            }
        }

        // Render and validate SQL expressions for every target column
        List<ColumnCleansingStep> steps = new ArrayList<>();
        for (String column : targetColumns) {
            String composedExpr = column;
            for (int idx = 0; idx < matchedModels.functions().size(); idx++) {
                GovCleansingFunction fn = matchedModels.functions().get(idx);
                String inputExpr = idx == 0 ? composedExpr : "(" + composedExpr + ")";
                composedExpr = renderExpression(fn, inputExpr, mergedParams);
            }
            steps.add(new ColumnCleansingStep(column, composedExpr, List.copyOf(matchedModels.functions())));
        }

        String checksum = computePlanChecksum(
            run.getId(),
            dataset.getId(),
            targetTable.qualifiedName(),
            steps,
            request.rebuildFromOds()
        );
        return new CleansingPlan(
            true,
            "MATCHED",
            null,
            matchedModels.matchSource(),
            run,
            dataset,
            targetTable.qualifiedName(),
            List.copyOf(targetColumns),
            List.copyOf(matchedModels.functions()),
            List.copyOf(steps),
            checksum,
            request.rebuildFromOds()
        );
    }

    private MatchedModels resolveMatchedModels(
        CleansingRequest request,
        @Nullable GovRule rule,
        Map<String, Object> definition,
        Map<String, Object> mergedParams,
        Map<String, GovCleansingFunction> byCode,
        Map<UUID, GovCleansingFunction> byId
    ) {
        // Priority 1: Explicit functionCodes / functionIds in request (strict whitelist)
        if (request.hasExplicitFunctions()) {
            List<GovCleansingFunction> resolved = new ArrayList<>();
            Set<String> seenCodes = new LinkedHashSet<>();
            for (UUID functionId : request.functionIds()) {
                GovCleansingFunction fn = byId.get(functionId);
                if (fn == null) {
                    throw new InvalidCleansingRequestException("清洗模型不存在或未启用: " + functionId);
                }
                if (seenCodes.add(fn.getCode().trim().toUpperCase(Locale.ROOT))) {
                    resolved.add(fn);
                }
            }
            for (String code : request.functionCodes()) {
                GovCleansingFunction fn = byCode.get(code);
                if (fn == null) {
                    throw new InvalidCleansingRequestException("清洗模型不存在或未启用: " + code);
                }
                if (seenCodes.add(fn.getCode().trim().toUpperCase(Locale.ROOT))) {
                    resolved.add(fn);
                }
            }
            return new MatchedModels(resolved, "EXPLICIT");
        }

        // Priority 2: Rule-bound cleansing models in GovRuleVersion.definition
        List<String> definitionCodes = extractDefinitionFunctionCodes(definition);
        if (!definitionCodes.isEmpty()) {
            List<GovCleansingFunction> resolved = new ArrayList<>();
            Set<String> seenCodes = new LinkedHashSet<>();
            for (String code : definitionCodes) {
                GovCleansingFunction fn = resolveFunctionWithAlias(code, byCode);
                if (fn != null && seenCodes.add(fn.getCode().trim().toUpperCase(Locale.ROOT))) {
                    resolved.add(fn);
                }
            }
            if (!resolved.isEmpty()) {
                return new MatchedModels(resolved, "RULE_DEFINITION");
            }
        }

        // Priority 3: Rule template type mapping
        GovCleansingFunction templateMatched = matchByRuleTemplate(rule, definition, mergedParams, byCode);
        if (templateMatched != null) {
            return new MatchedModels(List.of(templateMatched), "RULE_TEMPLATE");
        }

        return new MatchedModels(List.of(), "NONE");
    }

    @Nullable
    private GovCleansingFunction matchByRuleTemplate(
        @Nullable GovRule rule,
        Map<String, Object> definition,
        Map<String, Object> mergedParams,
        Map<String, GovCleansingFunction> byCode
    ) {
        List<String> typeCandidates = new ArrayList<>();
        addUpperCandidate(typeCandidates, definition.get("templateCode"));
        addUpperCandidate(typeCandidates, definition.get("template"));
        addUpperCandidate(typeCandidates, definition.get("ruleType"));
        addUpperCandidate(typeCandidates, definition.get("type"));
        if (rule != null) {
            addUpperCandidate(typeCandidates, rule.getType());
        }

        for (String candidate : typeCandidates) {
            switch (candidate) {
                case "NOT_NULL", "NULL_CHECK", "COMPLETENESS_NOT_NULL" -> {
                    GovCleansingFunction fn = byCode.get("FILL_DEFAULT");
                    if (fn != null) {
                        return fn;
                    }
                    return null;
                }
                case "TRIM_WHITESPACE", "WHITESPACE", "TRIM_SPACES", "TRIM", "BLANK_CHECK" -> {
                    return firstEnabled(byCode, "TRIM", "TRIM_SPACES", "REMOVE_MERGED_BLANKS");
                }
                case "DATE_FORMAT", "DATE_NORMALIZE" -> {
                    return firstEnabled(byCode, "DATE_NORMALIZE", "NORMALIZE_DATE_CN");
                }
                case "ENUM_CHECK", "ENUM_MAP" -> {
                    GovCleansingFunction fn = byCode.get("ENUM_MAP");
                    if (fn != null) {
                        return fn;
                    }
                    return null;
                }
                case "FORMAT", "REGEX", "REGEX_MATCH" -> {
                    GovCleansingFunction formatMatched = matchFormatRule(rule, definition, byCode);
                    if (formatMatched != null) {
                        return formatMatched;
                    }
                }
                case "STANDARD_DERIVED" -> {
                    if (Boolean.FALSE.equals(definition.get("nullable"))) {
                        GovCleansingFunction fn = byCode.get("FILL_DEFAULT");
                        if (fn != null) {
                            return fn;
                        }
                    }
                }
                default -> {
                    // Direct code match if rule type itself equals an enabled cleansing function code
                    GovCleansingFunction direct = byCode.get(candidate);
                    if (direct != null) {
                        return direct;
                    }
                }
            }
        }
        return null;
    }

    @Nullable
    private GovCleansingFunction matchFormatRule(
        @Nullable GovRule rule,
        Map<String, Object> definition,
        Map<String, GovCleansingFunction> byCode
    ) {
        List<String> hints = new ArrayList<>();
        addUpperCandidate(hints, definition.get("formatType"));
        addUpperCandidate(hints, definition.get("cleansingType"));
        addUpperCandidate(hints, definition.get("subtype"));
        addUpperCandidate(hints, definition.get("format"));
        if (rule != null) {
            addUpperCandidate(hints, rule.getCode());
        }

        for (String hint : hints) {
            GovCleansingFunction direct = resolveFunctionWithAlias(hint, byCode);
            if (direct != null) {
                return direct;
            }
            if (hint.contains("WIDTH") || hint.contains("FULLWIDTH")) {
                GovCleansingFunction fn = byCode.get("NORMALIZE_WIDTH");
                if (fn != null) return fn;
            }
            if (hint.contains("PUNCTUATION")) {
                GovCleansingFunction fn = byCode.get("NORMALIZE_PUNCTUATION");
                if (fn != null) return fn;
            }
            if (hint.contains("INVISIBLE")) {
                GovCleansingFunction fn = byCode.get("TRIM_INVISIBLE");
                if (fn != null) return fn;
            }
            if (hint.contains("WHITESPACE") || hint.contains("TRIM")) {
                GovCleansingFunction fn = firstEnabled(byCode, "TRIM", "TRIM_SPACES", "REMOVE_MERGED_BLANKS");
                if (fn != null) return fn;
            }
            if (hint.contains("DATE")) {
                GovCleansingFunction fn = firstEnabled(byCode, "DATE_NORMALIZE", "NORMALIZE_DATE_CN");
                if (fn != null) return fn;
            }
            if (hint.contains("UNIT")) {
                GovCleansingFunction fn = byCode.get("STRIP_UNIT");
                if (fn != null) return fn;
            }
        }
        return null;
    }

    @Nullable
    private GovCleansingFunction resolveFunctionWithAlias(String rawCode, Map<String, GovCleansingFunction> byCode) {
        if (!StringUtils.hasText(rawCode)) {
            return null;
        }
        String code = rawCode.trim().toUpperCase(Locale.ROOT);
        GovCleansingFunction exact = byCode.get(code);
        if (exact != null) {
            return exact;
        }
        if ("TRIM".equals(code) || "TRIM_WHITESPACE".equals(code) || "WHITESPACE".equals(code)) {
            return firstEnabled(byCode, "TRIM", "TRIM_SPACES", "REMOVE_MERGED_BLANKS");
        }
        if ("TRIM_SPACES".equals(code)) {
            return firstEnabled(byCode, "TRIM_SPACES", "TRIM");
        }
        return null;
    }

    @Nullable
    private GovCleansingFunction firstEnabled(Map<String, GovCleansingFunction> byCode, String... codes) {
        for (String code : codes) {
            GovCleansingFunction fn = byCode.get(code);
            if (fn != null) {
                return fn;
            }
        }
        return null;
    }

    // ---- Security & Safety Fences -------------------------------------------

    private void assertUpdateAuthorized(CatalogDataset dataset, @Nullable String activeDeptHeader) {
        if (dataset == null) {
            throw new AccessDeniedException("缺少目标数据资产，拒绝执行清洗");
        }
        if (accessChecker == null || !accessChecker.canPerform(dataset, AssetAction.UPDATE)) {
            throw new AccessDeniedException("当前账号无权修改该数据资产（缺少 UPDATE 权限）");
        }
        String effectiveDept = departmentResolver != null
            ? departmentResolver.resolve(activeDeptHeader)
            : activeDeptHeader;
        if (!accessChecker.departmentAllowed(dataset, effectiveDept)) {
            throw new AccessDeniedException("当前账号超出目标数据资产的部门作用域");
        }
    }

    private TargetTable resolveAndValidateOdsTable(CatalogDataset dataset) {
        String rawTable = StringUtils.hasText(dataset.getHiveTable()) ? dataset.getHiveTable().trim() : null;
        if (rawTable == null) {
            throw new InvalidCleansingRequestException("数据资产未配置物理表名，无法执行数据清洗");
        }

        String schema;
        String table;
        if (rawTable.contains(".")) {
            String[] parts = rawTable.split("\\.", -1);
            if (parts.length != 2) {
                throw new InvalidCleansingRequestException("数据资产物理表名格式不合法: " + rawTable);
            }
            String embeddedSchema = parts[0].trim();
            table = parts[1].trim();
            String datasetSchema = StringUtils.hasText(dataset.getHiveDatabase())
                ? dataset.getHiveDatabase().trim()
                : null;
            if (datasetSchema != null && !datasetSchema.equalsIgnoreCase(embeddedSchema)) {
                throw new InvalidCleansingRequestException("数据资产库名与表名 Schema 不一致");
            }
            schema = embeddedSchema;
        } else {
            table = rawTable;
            schema = StringUtils.hasText(dataset.getHiveDatabase()) ? dataset.getHiveDatabase().trim() : "public";
        }

        if (!SAFE_IDENTIFIER.matcher(schema).matches()) {
            throw new InvalidCleansingRequestException("数据资产 Schema 名称不合法: " + schema);
        }
        if (!SAFE_IDENTIFIER.matcher(table).matches()) {
            throw new InvalidCleansingRequestException("数据资产表名包含非法字符: " + table);
        }

        String lowerSchema = schema.toLowerCase(Locale.ROOT);
        if (SYSTEM_SCHEMAS.contains(lowerSchema) || lowerSchema.startsWith("pg_")) {
            throw new InvalidCleansingRequestException("禁止对系统 Schema 执行数据清洗: " + schema);
        }

        String lowerTable = table.toLowerCase(Locale.ROOT);
        if (!lowerTable.startsWith(ODS_PREFIX) || lowerTable.length() <= ODS_PREFIX.length()) {
            throw new InvalidCleansingRequestException("仅允许对受管 ods_* 贴源表执行清洗操作，当前表: " + table);
        }

        String qualifiedName = schema + "." + table;
        cleansedOutputTable(qualifiedName);
        return new TargetTable(schema, table, qualifiedName);
    }

    private List<String> resolveTargetColumns(
        CleansingRequest request,
        Map<String, Object> definition,
        GovQualityRun run,
        @Nullable GovRuleVersion version,
        UUID datasetId
    ) {
        if (request.targetColumns() != null && !request.targetColumns().isEmpty()) {
            return validateColumns(request.targetColumns(), true);
        }

        List<String> extracted = new ArrayList<>();
        collectRawStrings(definition.get("targetColumns"), extracted);
        collectRawStrings(definition.get("fieldRefs"), extracted);
        collectRawStrings(definition.get("column"), extracted);
        collectRawStrings(definition.get("columnName"), extracted);
        collectRawStrings(definition.get("columns"), extracted);
        Object defParams = definition.get("params");
        if (defParams instanceof Map<?, ?> map) {
            collectRawStrings(map.get("column"), extracted);
            collectRawStrings(map.get("columns"), extracted);
        }

        if (extracted.isEmpty() && run.getBinding() != null && StringUtils.hasText(run.getBinding().getFieldRefs())) {
            collectRawStrings(run.getBinding().getFieldRefs(), extracted);
        }
        if (extracted.isEmpty() && version != null) {
            Collection<GovRuleBinding> bindings = version.getBindings();
            if ((bindings == null || bindings.isEmpty()) && version.getId() != null && ruleBindingRepository != null) {
                bindings = ruleBindingRepository.findByRuleVersionId(version.getId());
            }
            if (bindings != null) {
                for (GovRuleBinding binding : bindings) {
                    if (
                        binding != null &&
                        (datasetId == null || Objects.equals(datasetId, binding.getDatasetId())) &&
                        StringUtils.hasText(binding.getFieldRefs())
                    ) {
                        collectRawStrings(binding.getFieldRefs(), extracted);
                    }
                }
            }
        }

        return validateColumns(extracted, false);
    }

    private List<String> validateColumns(List<String> rawColumns, boolean explicitRequest) {
        Set<String> valid = new LinkedHashSet<>();
        for (String raw : rawColumns) {
            if (!StringUtils.hasText(raw)) {
                continue;
            }
            String col = raw.trim();
            if (!SAFE_IDENTIFIER.matcher(col).matches()) {
                throw new InvalidCleansingRequestException("目标列名格式不合法: " + col);
            }
            if (PROTECTED_SYSTEM_COLUMNS.contains(col.toLowerCase(Locale.ROOT))) {
                if (explicitRequest) {
                    throw new InvalidCleansingRequestException("禁止对系统保留列执行清洗: " + col);
                }
                continue;
            }
            valid.add(col);
        }
        return List.copyOf(valid);
    }

    // ---- Expression Rendering & SQL Safety ----------------------------------

    private String renderExpression(
        GovCleansingFunction function,
        String columnExpr,
        Map<String, Object> params
    ) {
        String raw = normalizeBuiltinSqlExpression(function.getCode(), function.getSqlExpression());
        assertSafeSqlExpression(function.getCode(), raw);

        List<String> missingParams = new ArrayList<>();
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(raw);
        StringBuilder rendered = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            if ("column".equals(key)) {
                matcher.appendReplacement(rendered, Matcher.quoteReplacement(columnExpr));
                continue;
            }
            Object value = resolveParamValue(params, key);
            if (value == null || (value instanceof String s && !StringUtils.hasText(s))) {
                if (!missingParams.contains(key)) {
                    missingParams.add(key);
                }
                continue;
            }
            boolean insideSingleQuotes = isInsideSingleQuotes(raw, matcher.start(), matcher.end());
            String formatted = formatParameterValue(key, value, insideSingleQuotes);
            matcher.appendReplacement(rendered, Matcher.quoteReplacement(formatted));
        }
        matcher.appendTail(rendered);

        if (!missingParams.isEmpty()) {
            throw new InvalidCleansingRequestException(
                "清洗模型 [" + function.getCode() + "] 缺少必填参数: " + String.join(", ", missingParams)
            );
        }
        return rendered.toString().trim();
    }

    private void assertSafeSqlExpression(String functionCode, @Nullable String rawExpression) {
        if (!StringUtils.hasText(rawExpression)) {
            throw new InvalidCleansingRequestException("清洗模型 [" + functionCode + "] 的 SQL 表达式不能为空");
        }
        if (rawExpression.indexOf('\0') >= 0) {
            throw new InvalidCleansingRequestException("清洗模型 [" + functionCode + "] 包含非法控制字符");
        }
        String stripped = stripSqlStringLiterals(rawExpression);
        if (stripped.contains(";") || stripped.contains("--") || stripped.contains("/*") || stripped.contains("*/")) {
            throw new InvalidCleansingRequestException("清洗模型 [" + functionCode + "] SQL 表达式包含禁止的分隔符或注释");
        }
        if (FORBIDDEN_SQL_KEYWORDS.matcher(stripped).find()) {
            throw new InvalidCleansingRequestException("清洗模型 [" + functionCode + "] SQL 表达式包含禁止的关键字");
        }
    }

    private String formatParameterValue(String key, Object rawValue, boolean insideSingleQuotes) {
        if ("aliases".equals(key)) {
            List<String> items = new ArrayList<>();
            collectRawStrings(rawValue, items);
            if (items.isEmpty()) {
                throw new InvalidCleansingRequestException("清洗参数 aliases 不能为空");
            }
            List<String> quoted = new ArrayList<>();
            for (String item : items) {
                assertNoNullByte(key, item);
                quoted.add("'" + escapeSqlLiteralContent(item) + "'");
            }
            return String.join(", ", quoted);
        }

        if (!insideSingleQuotes && rawValue instanceof Number num) {
            return String.valueOf(num);
        }

        String text = String.valueOf(rawValue);
        assertNoNullByte(key, text);
        String escaped = escapeSqlLiteralContent(text);
        return insideSingleQuotes ? escaped : "'" + escaped + "'";
    }

    private static void assertNoNullByte(String key, String value) {
        if (value.indexOf('\0') >= 0) {
            throw new InvalidCleansingRequestException("清洗参数 [" + key + "] 包含非法空字符");
        }
    }

    private static String escapeSqlLiteralContent(String value) {
        return value.replace("'", "''");
    }

    private static boolean isInsideSingleQuotes(String raw, int start, int end) {
        return start > 0 && end < raw.length() && raw.charAt(start - 1) == '\'' && raw.charAt(end) == '\'';
    }

    private static String stripSqlStringLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        boolean inString = false;
        boolean escapeString = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (!inString) {
                if (ch == '\'') {
                    inString = true;
                    escapeString = i > 0 && (sql.charAt(i - 1) == 'E' || sql.charAt(i - 1) == 'e');
                    out.append("''");
                } else {
                    out.append(ch);
                }
            } else {
                if (escapeString && ch == '\\' && i + 1 < sql.length()) {
                    i++;
                    continue;
                }
                if (ch == '\'') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                        i++;
                        continue;
                    }
                    inString = false;
                    escapeString = false;
                }
            }
        }
        return out.toString();
    }

    // ---- JDBC Connection & Execution ----------------------------------------

    private Connection openTargetConnection(CatalogDataset dataset) throws SQLException {
        if (dataset.getSourceId() != null) {
            InfraDataSource source = dataSourceRepository
                .findById(dataset.getSourceId())
                .orElseThrow(() ->
                    new InvalidCleansingRequestException("数据资产关联的数据源不存在: " + dataset.getSourceId())
                );
            validateExternalPostgresSource(source);
            Connection conn = jdbcSqlExecutor.getConnection(source);
            try {
                validatePostgresDatabase(conn);
                return conn;
            } catch (SQLException | RuntimeException ex) {
                if (conn != null) {
                    try {
                        conn.close();
                    } catch (SQLException closeFailure) {
                        ex.addSuppressed(closeFailure);
                    }
                }
                throw ex;
            }
        }

        validateLocalDataset(dataset);
        Connection conn = defaultDataSource.getConnection();
        try {
            validatePostgresDatabase(conn);
            return conn;
        } catch (SQLException | RuntimeException ex) {
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException closeFailure) {
                    ex.addSuppressed(closeFailure);
                }
            }
            throw ex;
        }
    }

    private void validateExternalPostgresSource(InfraDataSource source) {
        String type = StringUtils.hasText(source.getType()) ? source.getType().trim().toLowerCase(Locale.ROOT) : null;
        String connectorKey = StringUtils.hasText(source.getConnectorKey())
            ? source.getConnectorKey().trim().toLowerCase(Locale.ROOT)
            : null;
        String jdbcUrl = StringUtils.hasText(source.getJdbcUrl())
            ? source.getJdbcUrl().trim().toLowerCase(Locale.ROOT)
            : null;

        if (type != null && !LOCAL_PG_DATASET_TYPES.contains(type)) {
            throw new InvalidCleansingRequestException(
                "数据清洗仅支持 PostgreSQL 数据源，当前数据源类型不支持: " + source.getType()
            );
        }
        if (
            connectorKey != null &&
            !LOCAL_PG_DATASET_TYPES.contains(connectorKey) &&
            !POSTGRES_EXPLICIT_TYPES.contains(connectorKey)
        ) {
            throw new InvalidCleansingRequestException(
                "数据清洗仅支持 PostgreSQL 数据源，当前连接器不支持: " + source.getConnectorKey()
            );
        }
        if (jdbcUrl != null) {
            if (!jdbcUrl.startsWith("jdbc:postgresql:")) {
                throw new InvalidCleansingRequestException(
                    "数据清洗仅支持 PostgreSQL 数据源，当前 JDBC 连接不支持: " + source.getJdbcUrl()
                );
            }
            return;
        }
        boolean explicitPgType = type != null && POSTGRES_EXPLICIT_TYPES.contains(type);
        boolean explicitPgConnector = connectorKey != null && POSTGRES_EXPLICIT_TYPES.contains(connectorKey);
        if (!explicitPgType && !explicitPgConnector) {
            throw new InvalidCleansingRequestException(
                "数据清洗仅支持 PostgreSQL 数据源，缺少有效的 PostgreSQL JDBC 连接配置"
            );
        }
    }

    private void validateLocalDataset(CatalogDataset dataset) {
        String datasetType = StringUtils.hasText(dataset.getType())
            ? dataset.getType().trim().toLowerCase(Locale.ROOT)
            : null;
        if (datasetType != null && !LOCAL_PG_DATASET_TYPES.contains(datasetType)) {
            throw new InvalidCleansingRequestException(
                "未绑定外部数据源的非 PostgreSQL 数据资产不支持直接清洗: " + dataset.getType()
            );
        }
        if (defaultDataSource == null) {
            throw new IllegalStateException("未配置默认平台数据源，无法连接清洗目标");
        }
    }

    private static void validatePostgresDatabase(Connection conn) throws SQLException {
        if (conn == null) {
            throw new InvalidCleansingRequestException("数据清洗目标数据库连接不可用");
        }
        DatabaseMetaData meta = conn.getMetaData();
        if (meta != null && StringUtils.hasText(meta.getDatabaseProductName())) {
            String product = meta.getDatabaseProductName().toLowerCase(Locale.ROOT);
            if (!product.contains("postgres") && !product.contains("h2")) {
                throw new InvalidCleansingRequestException(
                    "目标数据源不是 PostgreSQL，拒绝执行数据清洗: " + meta.getDatabaseProductName()
                );
            }
        }
    }

    private static boolean isPostgresProduct(Connection conn) throws SQLException {
        if (conn == null) {
            return false;
        }
        DatabaseMetaData meta = conn.getMetaData();
        if (meta == null || !StringUtils.hasText(meta.getDatabaseProductName())) {
            return false;
        }
        return meta.getDatabaseProductName().toLowerCase(Locale.ROOT).contains("postgres");
    }

    private Map<String, Object> executePlan(CleansingPlan plan, String actor, @Nullable String customReason) {
        if (plan.dataset().getSourceId() == null) {
            validateLocalDataset(plan.dataset());
            Connection conn = DataSourceUtils.getConnection(defaultDataSource);
            try {
                validatePostgresDatabase(conn);
                if (conn.getAutoCommit()) {
                    throw new IllegalStateException("清洗与台账记录需要使用平台事务");
                }
                CleansingExecutionOutcome outcome = updateTargetRows(conn, plan);
                return recordCleansingResult(plan, outcome, actor, customReason);
            } catch (SQLException ex) {
                throw new IllegalStateException("数据清洗执行 SQL 失败: " + ex.getMessage(), ex);
            } finally {
                DataSourceUtils.releaseConnection(conn, defaultDataSource);
            }
        }

        Map<String, Object> committed = null;
        try (Connection conn = openTargetConnection(plan.dataset())) {
            conn.setAutoCommit(false);
            try {
                CleansingExecutionOutcome outcome = updateTargetRows(conn, plan);
                Map<String, Object> result = recordCleansingResult(plan, outcome, actor, customReason);
                conn.commit();
                committed = result;
            } catch (SQLException | RuntimeException ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackFailure) {
                    ex.addSuppressed(rollbackFailure);
                }
                throw ex;
            }
        } catch (SQLException ex) {
            if (committed == null) {
                throw new IllegalStateException("数据清洗执行 SQL 失败: " + ex.getMessage(), ex);
            }
            log.warn("event=quality_cleansing_connection_close_failed runId={}", plan.run().getId(), ex);
        }
        return committed;
    }

    /**
     * Writes cleansed rows into the processing-layer copy {@code dwd_*_cleansed} without mutating {@code ods_*}.
     * When {@code rebuildFromOds} is false and {@code dwd_*_cleansed} already exists with matching schema and rows,
     * updates {@code dwd_*_cleansed} incrementally so prior cleansed columns from other rules are preserved.
     */
    private CleansingExecutionOutcome updateTargetRows(Connection conn, CleansingPlan plan) throws SQLException {
        String outputTable = cleansedOutputTable(plan.targetTable());
        if (isPostgresProduct(conn)) {
            try (PreparedStatement lockPs = conn.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(?))")) {
                if (lockPs != null) {
                    lockPs.setString(1, outputTable);
                    try (ResultSet ignored = lockPs.executeQuery()) {
                        // Transaction-scoped advisory lock on outputTable prevents concurrent rebuild/update races.
                    }
                }
            }
        }

        OutputTableState state = plan.rebuildFromOds()
            ? OutputTableState.REBUILD_REQUIRED
            : inspectOutputTableState(conn, parseTargetTable(plan.targetTable()), outputTable);

        if (state == OutputTableState.REBUILD_REQUIRED) {
            for (String sql : buildOutputRebuildSql(plan.targetTable(), outputTable)) {
                executeStatement(conn, sql);
            }
        } else if (state == OutputTableState.POPULATE_AND_UPDATE) {
            executeStatement(conn, "INSERT INTO " + outputTable + " SELECT * FROM " + plan.targetTable());
        }

        long updatedRows = 0;
        for (ColumnCleansingStep step : plan.steps()) {
            updatedRows += executeStatement(conn, buildUpdateSql(outputTable, step.column(), step.renderedExpression()));
        }
        String cleansingMode = state == OutputTableState.INCREMENTAL_UPDATE ? "INCREMENTAL" : "REBUILD";
        return new CleansingExecutionOutcome(updatedRows, cleansingMode);
    }

    private OutputTableState inspectOutputTableState(Connection conn, TargetTable odsTable, String outputTable)
        throws SQLException {
        TargetTable out = parseTargetTable(outputTable);
        List<ColumnSchema> odsColumns = loadTableColumns(conn, odsTable.schema(), odsTable.table());
        if (odsColumns == null || odsColumns.isEmpty()) {
            return OutputTableState.REBUILD_REQUIRED;
        }
        List<ColumnSchema> outColumns = loadTableColumns(conn, out.schema(), out.table());
        if (outColumns == null || !odsColumns.equals(outColumns)) {
            return OutputTableState.REBUILD_REQUIRED;
        }
        try (PreparedStatement rowPs = conn.prepareStatement("SELECT 1 FROM " + outputTable + " LIMIT 1")) {
            if (rowPs == null) {
                return OutputTableState.REBUILD_REQUIRED;
            }
            try (ResultSet rs = rowPs.executeQuery()) {
                return (rs != null && rs.next())
                    ? OutputTableState.INCREMENTAL_UPDATE
                    : OutputTableState.POPULATE_AND_UPDATE;
            }
        }
    }

    @Nullable
    private List<ColumnSchema> loadTableColumns(Connection conn, String schema, String table) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(COLUMN_SCHEMA_QUERY)) {
            if (ps == null) {
                return null;
            }
            ps.setString(1, schema.toLowerCase(Locale.ROOT));
            ps.setString(2, table.toLowerCase(Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs == null) {
                    return null;
                }
                List<ColumnSchema> columns = new ArrayList<>();
                while (rs.next()) {
                    String colName = rs.getString(1);
                    String dataType = rs.getString(2);
                    columns.add(
                        new ColumnSchema(
                            colName != null ? colName.trim().toLowerCase(Locale.ROOT) : "",
                            dataType != null ? dataType.trim().toLowerCase(Locale.ROOT) : ""
                        )
                    );
                }
                return columns;
            }
        }
    }

    private static TargetTable parseTargetTable(String qualifiedName) {
        int dot = qualifiedName.indexOf('.');
        String schema = qualifiedName.substring(0, dot);
        String table = qualifiedName.substring(dot + 1);
        return new TargetTable(schema, table, qualifiedName);
    }

    private int executeStatement(Connection conn, String sql) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            applyQueryTimeout(stmt);
            return stmt.executeUpdate(sql);
        }
    }

    private Map<String, Object> recordCleansingResult(
        CleansingPlan plan,
        CleansingExecutionOutcome outcome,
        String actor,
        @Nullable String customReason
    ) {
        long totalUpdatedRows = outcome.updatedRows();
        GovDataEditLog editLog = buildEditLog(plan, outcome, actor, customReason);
        GovDataEditLog savedLog = editLogRepository.save(editLog);
        UUID editLogId = savedLog != null && savedLog.getId() != null ? savedLog.getId() : editLog.getId();

        GovQualityRun run = plan.run();
        run.setCleansingApplied(Boolean.TRUE);
        runRepository.saveAndFlush(run);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("matched", Boolean.TRUE);
        response.put("status", "EXECUTED");
        response.put("runId", run.getId().toString());
        response.put("datasetId", plan.dataset().getId().toString());
        response.put("targetTable", plan.targetTable());
        response.put("outputTable", cleansedOutputTable(plan.targetTable()));
        response.put("cleansingMode", outcome.cleansingMode());
        response.put("rebuildFromOds", plan.rebuildFromOds());
        response.put("targetColumns", plan.targetColumns());
        response.put("matchSource", plan.matchSource());
        response.put("updatedRows", totalUpdatedRows);
        response.put("affectedRows", totalUpdatedRows);
        response.put("appliedModels", buildAppliedModelsPayload(plan));
        response.put("editLogId", editLogId != null ? editLogId.toString() : null);
        response.put("previewChecksum", plan.previewChecksum());
        return response;
    }

    private long executeCountQuery(Connection conn, String countSql) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            applyQueryTimeout(stmt);
            try (ResultSet rs = stmt.executeQuery(countSql)) {
                return rs.next() ? Math.max(0L, rs.getLong(1)) : 0L;
            }
        }
    }

    private List<Map<String, Object>> executeSampleQuery(
        Connection conn,
        String sampleSql,
        String column,
        int limit
    ) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Statement stmt = conn.createStatement()) {
            applyQueryTimeout(stmt);
            try (ResultSet rs = stmt.executeQuery(sampleSql)) {
                while (rs.next() && rows.size() < limit) {
                    Map<String, Object> sample = new LinkedHashMap<>();
                    sample.put("column", column);
                    sample.put("beforeVal", rs.getObject("before_val"));
                    sample.put("afterVal", rs.getObject("after_val"));
                    rows.add(sample);
                }
            }
        }
        return rows;
    }

    private void configureReadOnlySafe(Connection conn) {
        try {
            conn.setReadOnly(true);
        } catch (SQLException ignored) {
            // Driver/mock does not support read-only flag; queries are strictly SELECT.
        }
    }

    private void applyQueryTimeout(Statement stmt) {
        if (governanceProperties == null || governanceProperties.getQuality() == null) {
            return;
        }
        Duration timeout = governanceProperties.getQuality().getTimeout();
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return;
        }
        int seconds = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, timeout.toSeconds()));
        try {
            stmt.setQueryTimeout(seconds);
        } catch (SQLException ignored) {
            // Non-fatal if driver does not support query timeout.
        }
    }

    static String buildPreviewCountSql(String targetTable, String column, String renderedExpr) {
        return "SELECT count(*) FROM " + targetTable + " WHERE (" + renderedExpr + " IS DISTINCT FROM " + column + ")";
    }

    static String buildPreviewSampleSql(String targetTable, String column, String renderedExpr, int sampleLimit) {
        return (
            "SELECT " +
            column +
            " AS before_val, " +
            renderedExpr +
            " AS after_val FROM " +
            targetTable +
            " WHERE (" +
            renderedExpr +
            " IS DISTINCT FROM " +
            column +
            ") LIMIT " +
            sampleLimit
        );
    }

    /** {@code schema.ods_orders} → {@code schema.dwd_orders_cleansed}. */
    static String cleansedOutputTable(String odsTable) {
        int dot = odsTable.indexOf('.');
        String table = odsTable.substring(dot + 1);
        String output = OUTPUT_PREFIX + table.substring(ODS_PREFIX.length()) + OUTPUT_SUFFIX;
        if (output.length() > MAX_IDENTIFIER_LENGTH) {
            throw new InvalidCleansingRequestException(
                "清洗输出表名超过 " + MAX_IDENTIFIER_LENGTH + " 个字符，无法创建加工层表: " + output
            );
        }
        return odsTable.substring(0, dot + 1) + output;
    }

    static List<String> buildOutputRebuildSql(String odsTable, String outputTable) {
        return List.of(
            "DROP TABLE IF EXISTS " + outputTable,
            "CREATE TABLE " + outputTable + " (LIKE " + odsTable + ")",
            "INSERT INTO " + outputTable + " SELECT * FROM " + odsTable
        );
    }

    static String buildUpdateSql(String targetTable, String column, String renderedExpr) {
        return (
            "UPDATE " +
            targetTable +
            " SET " +
            column +
            " = " +
            renderedExpr +
            " WHERE (" +
            renderedExpr +
            " IS DISTINCT FROM " +
            column +
            ")"
        );
    }

    // ---- Audit & Serialization Helpers --------------------------------------

    private GovDataEditLog buildEditLog(
        CleansingPlan plan,
        CleansingExecutionOutcome outcome,
        String actor,
        @Nullable String customReason
    ) {
        long updatedRows = outcome.updatedRows();
        GovDataEditLog logEntry = new GovDataEditLog();
        logEntry.setTableName(truncate(cleansedOutputTable(plan.targetTable()), 200));
        logEntry.setRowId(truncate("RUN:" + plan.run().getId(), 64));
        logEntry.setColumnName(truncate(String.join(",", plan.targetColumns()), 200));
        logEntry.setEditType("CLEANSING");

        List<String> modelCodes = plan.models().stream().map(GovCleansingFunction::getCode).toList();
        String defaultReason =
            "质量规则清洗执行: runId=" + plan.run().getId() + ", models=" + String.join(",", modelCodes);
        logEntry.setEditReason(truncate(StringUtils.hasText(customReason) ? customReason.trim() : defaultReason, 500));
        logEntry.setEditedBy(truncate(StringUtils.hasText(actor) ? actor.trim() : "system", 64));
        logEntry.setEditedAt(Instant.now());

        Map<String, Object> oldMeta = new LinkedHashMap<>();
        oldMeta.put("runId", plan.run().getId().toString());
        oldMeta.put("datasetId", plan.dataset().getId().toString());
        oldMeta.put("sourceTable", plan.targetTable());
        oldMeta.put("matchSource", plan.matchSource());
        oldMeta.put("previewChecksum", plan.previewChecksum());
        logEntry.setOldValue(writeJsonSafe(oldMeta));

        Map<String, Object> newMeta = new LinkedHashMap<>();
        newMeta.put("updatedRows", updatedRows);
        newMeta.put("models", modelCodes);
        newMeta.put("columns", plan.targetColumns());
        newMeta.put("cleansingMode", outcome.cleansingMode());
        newMeta.put("rebuildFromOds", plan.rebuildFromOds());
        logEntry.setNewValue(writeJsonSafe(newMeta));

        return logEntry;
    }

    private Map<String, Object> buildUnmatchedResponse(CleansingPlan plan, boolean forExecute) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("matched", Boolean.FALSE);
        response.put("status", "NO_MATCHING_MODEL");
        if (StringUtils.hasText(plan.reason())) {
            response.put("reason", plan.reason());
        }
        if (StringUtils.hasText(plan.matchSource())) {
            response.put("matchSource", plan.matchSource());
        }
        response.put("runId", plan.run().getId().toString());
        response.put("datasetId", plan.dataset().getId().toString());
        response.put("targetTable", plan.targetTable());
        if (plan.targetColumns() != null && !plan.targetColumns().isEmpty()) {
            response.put("targetColumns", plan.targetColumns());
        }
        response.put("appliedModels", List.of());
        if (plan.models() != null && !plan.models().isEmpty()) {
            Set<String> requiredParams = new LinkedHashSet<>();
            List<Map<String, Object>> recommendedModels = new ArrayList<>();
            for (GovCleansingFunction fn : plan.models()) {
                String normalizedExpr = normalizeBuiltinSqlExpression(fn.getCode(), fn.getSqlExpression());
                List<String> fnParams = extractRequiredParams(normalizedExpr);
                requiredParams.addAll(fnParams);
                Map<String, Object> modelInfo = new LinkedHashMap<>();
                modelInfo.put("id", fn.getId() != null ? fn.getId().toString() : null);
                modelInfo.put("code", fn.getCode());
                modelInfo.put("name", fn.getName());
                modelInfo.put("category", resolveCategory(fn.getCode()));
                modelInfo.put("requiredParams", fnParams);
                recommendedModels.add(modelInfo);
            }
            response.put("requiredParams", List.copyOf(requiredParams));
            response.put("recommendedModels", recommendedModels);
        }
        response.put("affectedRows", 0L);
        if (forExecute) {
            response.put("updatedRows", 0L);
            response.put("editLogId", null);
        } else {
            response.put("samples", List.of());
        }
        response.put("previewChecksum", null);
        return response;
    }

    private List<Map<String, Object>> buildAppliedModelsPayload(CleansingPlan plan) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ColumnCleansingStep step : plan.steps()) {
            for (GovCleansingFunction fn : step.models()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", fn.getId() != null ? fn.getId().toString() : null);
                item.put("code", fn.getCode());
                item.put("name", fn.getName());
                item.put("category", resolveCategory(fn.getCode()));
                item.put("column", step.column());
                item.put("renderedExpression", step.renderedExpression());
                list.add(item);
            }
        }
        return list;
    }

    /**
     * Normalizes known legacy regex defects in historical Liquibase-seeded built-in cleansing
     * expressions without mutating historical changelog checksums.
     *
     * <p>The historical {@code TRIM_INVISIBLE} seed placed UTF-8 byte escapes
     * ({@code \\xc2\\xa0}) inside a PostgreSQL UTF-8 character class, causing PostgreSQL to match
     * {@code U+00C2} ({@code Â}) and {@code U+00A0} (NBSP) as separate code points. Normalizing to
     * {@code \\u00a0} (or {@code \u00a0}) strips Unicode NBSP without corrupting {@code Â}.
     */
    static String normalizeBuiltinSqlExpression(@Nullable String functionCode, @Nullable String rawExpression) {
        if (!StringUtils.hasText(functionCode) || !StringUtils.hasText(rawExpression)) {
            return rawExpression;
        }
        if (!TRIM_INVISIBLE_CODE.equalsIgnoreCase(functionCode.trim())) {
            return rawExpression;
        }
        String normalized = LEGACY_DOUBLE_ESCAPED_UTF8_NBSP
            .matcher(rawExpression)
            .replaceAll(Matcher.quoteReplacement("\\\\" + "u00a0"));
        normalized = LEGACY_SINGLE_ESCAPED_UTF8_NBSP
            .matcher(normalized)
            .replaceAll(Matcher.quoteReplacement("\\" + "u00a0"));
        return normalized;
    }

    private CleansingFunctionDto toFunctionDto(GovCleansingFunction fn) {
        String normalizedExpression = normalizeBuiltinSqlExpression(fn.getCode(), fn.getSqlExpression());
        List<String> requiredParams = extractRequiredParams(normalizedExpression);
        return new CleansingFunctionDto(
            fn.getId(),
            fn.getCode(),
            fn.getName(),
            resolveCategory(fn.getCode()),
            resolveTargetType(fn.getCode()),
            normalizedExpression,
            normalizedExpression,
            requiredParams,
            requiredParams.isEmpty(),
            fn.getDescription(),
            fn.getDisplayOrder(),
            fn.getBuiltin()
        );
    }

    private String computePlanChecksum(
        UUID runId,
        UUID datasetId,
        String targetTable,
        List<ColumnCleansingStep> steps,
        boolean rebuildFromOds
    ) {
        StringBuilder canonical = new StringBuilder();
        canonical
            .append("v1|")
            .append(runId)
            .append('|')
            .append(datasetId)
            .append('|')
            .append(targetTable)
            .append('|');
        for (ColumnCleansingStep step : steps) {
            canonical.append(step.column()).append('=').append(step.renderedExpression()).append(';');
        }
        canonical.append("|rebuild=").append(rebuildFromOds);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("无法生成清洗计划校验和", ex);
        }
    }

    private Map<String, Object> parseDefinition(@Nullable GovRuleVersion version) {
        if (version == null || !StringUtils.hasText(version.getDefinition())) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(version.getDefinition(), MAP_TYPE);
            return parsed != null ? parsed : Map.of();
        } catch (Exception ex) {
            log.debug("Unable to parse GovRuleVersion definition JSON: {}", ex.getMessage());
            return Map.of();
        }
    }

    private List<String> extractDefinitionFunctionCodes(Map<String, Object> definition) {
        List<String> codes = new ArrayList<>();
        collectDefinitionModelField(definition.get("cleansingFunctions"), codes);
        collectDefinitionModelField(definition.get("cleansingFunctionCode"), codes);
        collectDefinitionModelField(definition.get("cleansingFunction"), codes);
        collectDefinitionModelField(definition.get("cleansingModel"), codes);
        return List.copyOf(new LinkedHashSet<>(codes));
    }

    private void collectDefinitionModelField(@Nullable Object value, List<String> out) {
        if (value == null) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            collectUpperStrings(map.get("code"), out);
            collectUpperStrings(map.get("functionCode"), out);
            collectUpperStrings(map.get("functionCodes"), out);
            return;
        }
        collectUpperStrings(value, out);
    }

    private Map<String, Object> mergeParameters(Map<String, Object> definition, Map<String, Object> requestParams) {
        Map<String, Object> merged = new LinkedHashMap<>();
        putParamMap(definition.get("params"), merged);
        putParamMap(definition.get("cleansingParams"), merged);
        if (definition.get("cleansingModel") instanceof Map<?, ?> modelMap) {
            putParamMap(modelMap.get("params"), merged);
        }
        copyFallbackParam(definition, merged, "default_value");
        copyFallbackParam(definition, merged, "defaultValue");
        copyFallbackParam(definition, merged, "target");
        copyFallbackParam(definition, merged, "aliases");

        if (requestParams != null) {
            merged.putAll(requestParams);
        }
        if (!merged.containsKey("default_value") && merged.containsKey("defaultValue")) {
            merged.put("default_value", merged.get("defaultValue"));
        }
        return merged;
    }

    private static void putParamMap(@Nullable Object candidate, Map<String, Object> target) {
        if (candidate instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                if (k != null && StringUtils.hasText(String.valueOf(k)) && v != null) {
                    target.put(String.valueOf(k).trim(), v);
                }
            });
        }
    }

    @Nullable
    private static Object resolveParamValue(Map<String, Object> params, String key) {
        if (params == null || params.isEmpty()) {
            return null;
        }
        Object direct = params.get(key);
        if (direct != null) {
            return direct;
        }
        if ("default_value".equals(key)) {
            return params.get("defaultValue");
        }
        return null;
    }

    private static boolean hasNonBlankParam(Map<String, Object> params, String key) {
        Object val = resolveParamValue(params, key);
        if (val == null) {
            return false;
        }
        if (val instanceof Collection<?> col) {
            return !col.isEmpty();
        }
        return StringUtils.hasText(String.valueOf(val));
    }

    static List<String> extractRequiredParams(@Nullable String sqlExpression) {
        if (!StringUtils.hasText(sqlExpression)) {
            return List.of();
        }
        Set<String> params = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(sqlExpression);
        while (matcher.find()) {
            String name = matcher.group(1);
            if (!"column".equals(name)) {
                params.add(name);
            }
        }
        return List.copyOf(params);
    }

    private static String resolveCategory(@Nullable String code) {
        if (!StringUtils.hasText(code)) {
            return "CUSTOM";
        }
        return switch (code.trim().toUpperCase(Locale.ROOT)) {
            case "TRIM", "TRIM_SPACES", "TRIM_INVISIBLE", "REMOVE_MERGED_BLANKS" -> "WHITESPACE";
            case "NORMALIZE_WIDTH", "NORMALIZE_PUNCTUATION", "STRIP_UNIT" -> "FORMAT";
            case "DATE_NORMALIZE", "NORMALIZE_DATE_CN" -> "DATE";
            case "ENUM_MAP" -> "ENUM";
            case "FILL_DEFAULT" -> "COMPLETENESS";
            default -> "CUSTOM";
        };
    }

    private static String resolveTargetType(@Nullable String code) {
        if (!StringUtils.hasText(code)) {
            return "STRING";
        }
        return switch (code.trim().toUpperCase(Locale.ROOT)) {
            case "DATE_NORMALIZE", "NORMALIZE_DATE_CN" -> "DATE_TEXT";
            case "STRIP_UNIT" -> "NUMERIC_TEXT";
            default -> "STRING";
        };
    }

    private String writeJsonSafe(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private static String truncate(@Nullable String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private static void addUpperCandidate(List<String> target, @Nullable Object value) {
        if (value instanceof String s && StringUtils.hasText(s)) {
            target.add(s.trim().toUpperCase(Locale.ROOT));
        }
    }

    private static void collectUpperStrings(@Nullable Object raw, List<String> target) {
        List<String> items = new ArrayList<>();
        collectRawStrings(raw, items);
        for (String item : items) {
            target.add(item.toUpperCase(Locale.ROOT));
        }
    }

    private static void collectRawStrings(@Nullable Object raw, List<String> target) {
        if (raw == null) {
            return;
        }
        if (raw instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null && StringUtils.hasText(String.valueOf(item))) {
                    target.add(String.valueOf(item).trim());
                }
            }
            return;
        }
        if (raw instanceof String text) {
            if (!StringUtils.hasText(text)) {
                return;
            }
            for (String part : text.split(",")) {
                if (StringUtils.hasText(part)) {
                    target.add(part.trim());
                }
            }
            return;
        }
        String text = String.valueOf(raw).trim();
        if (StringUtils.hasText(text)) {
            target.add(text);
        }
    }

    private static void collectUuids(@Nullable Object raw, List<UUID> target) {
        List<String> items = new ArrayList<>();
        collectRawStrings(raw, items);
        for (String item : items) {
            try {
                target.add(UUID.fromString(item));
            } catch (IllegalArgumentException ex) {
                throw new InvalidCleansingRequestException("functionId 格式不正确: " + item);
            }
        }
    }

    private static void copyFallbackParam(Map<String, Object> source, Map<String, Object> target, String key) {
        if (!target.containsKey(key) && source.containsKey(key) && source.get(key) != null) {
            target.put(key, source.get(key));
        }
    }

    private static boolean parseBoolean(@Nullable Object raw) {
        if (raw instanceof Boolean bool) {
            return bool;
        }
        if (raw instanceof String text && StringUtils.hasText(text)) {
            return "true".equalsIgnoreCase(text.trim());
        }
        return false;
    }

    @Nullable
    private static Integer parseInteger(@Nullable Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw instanceof String text && StringUtils.hasText(text)) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ex) {
                throw new InvalidCleansingRequestException("sampleLimit 格式不正确: " + text);
            }
        }
        return null;
    }

    @Nullable
    private static String firstNonBlankText(@Nullable Object... candidates) {
        for (Object candidate : candidates) {
            if (candidate != null) {
                String text = String.valueOf(candidate).trim();
                if (StringUtils.hasText(text)) {
                    return text;
                }
            }
        }
        return null;
    }
}
