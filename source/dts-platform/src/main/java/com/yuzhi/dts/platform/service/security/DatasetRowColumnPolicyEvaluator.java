package com.yuzhi.dts.platform.service.security;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMaskingRule;
import com.yuzhi.dts.platform.domain.catalog.CatalogRowFilterRule;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.security.policy.DataLevelSqlHelper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.LateralSubSelect;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SelectVisitor;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Single authoritative stateless evaluator (State-Pull) for dataset-level row filters,
 * department / data-level guards, and column masking policies across all query/export channels.
 */
@Service
public class DatasetRowColumnPolicyEvaluator {

    private static final Logger LOG = LoggerFactory.getLogger(DatasetRowColumnPolicyEvaluator.class);

    private static final Set<String> PRIVILEGED_ROLES = Set.of(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES);
    private static final Set<String> SYSTEM_SCHEMAS = Set.of(
        "information_schema",
        "pg_catalog",
        "pg_toast",
        "sys",
        "mysql",
        "performance_schema",
        "system"
    );

    private static final Pattern IDENTIFIER_SANITIZE = Pattern.compile("[^a-zA-Z0-9_]");
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern SELECT_CLAUSE_PATTERN = Pattern.compile("(?is)^\\s*select\\s+(.*?)\\s+from\\s+", Pattern.DOTALL);
    private static final Pattern GROUP_BY_PATTERN = Pattern.compile(
        "(?is)\\bgroup\\s+by\\s+(.*?)(?=\\border\\s+by\\b|\\blimit\\b|\\bhaving\\b|\\bunion\\b|$)",
        Pattern.DOTALL
    );
    private static final Pattern AGGREGATE_CALL_PATTERN = Pattern.compile(
        "(?is)\\b(count|sum|avg|min|max|string_agg|array_agg|group_concat)\\s*\\("
    );
    private static final Pattern OUTER_WHERE_TAIL_PATTERN = Pattern.compile(
        "(?is)^\\s+[A-Za-z_][A-Za-z0-9_]*\\s+where\\s+.+$"
    );
    private static final Pattern TOP_LEVEL_TAIL_CLAUSE = Pattern.compile(
        "(?is)\\b(order\\s+by|limit|offset|union|intersect|except|group\\s+by|having)\\b"
    );
    private static final Pattern FALLBACK_TABLE_PATTERN = Pattern.compile(
        "(?is)\\b(?:from|join)\\s+([`\"\\[\\]A-Za-z0-9_.]+)"
    );
    private static final Pattern WITH_CTE_PATTERN = Pattern.compile("(?is)^\\s*with\\b");
    private static final Pattern SHA256_HEX_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern TOKENIZED_PATTERN = Pattern.compile("^TK-[0-9a-f]{16}$");

    private final CatalogRowFilterRuleRepository rowFilterRuleRepository;
    private final CatalogMaskingRuleRepository maskingRuleRepository;
    private final SecuritySqlRewriter securitySqlRewriter;
    private final CatalogMaskingService catalogMaskingService;
    private final DatasetSecurityMetadataResolver metadataResolver;
    private final DatasetSqlBuilder datasetSqlBuilder;
    private final AccessChecker accessChecker;

    public record PolicySnapshot(
        List<String> rowPredicates,
        List<String> maskedColumns,
        Map<String, String> maskingStrategies,
        boolean bypassed
    ) {
        public static final PolicySnapshot EMPTY = new PolicySnapshot(List.of(), List.of(), Map.of(), false);
    }

    @Autowired
    public DatasetRowColumnPolicyEvaluator(
        @Nullable CatalogRowFilterRuleRepository rowFilterRuleRepository,
        @Nullable CatalogMaskingRuleRepository maskingRuleRepository,
        @Nullable SecuritySqlRewriter securitySqlRewriter,
        @Nullable CatalogMaskingService catalogMaskingService,
        @Nullable DatasetSecurityMetadataResolver metadataResolver,
        @Nullable DatasetSqlBuilder datasetSqlBuilder,
        @Nullable AccessChecker accessChecker
    ) {
        this.rowFilterRuleRepository = rowFilterRuleRepository;
        this.maskingRuleRepository = maskingRuleRepository;
        this.securitySqlRewriter = securitySqlRewriter;
        this.catalogMaskingService = catalogMaskingService;
        this.metadataResolver = metadataResolver;
        this.datasetSqlBuilder = datasetSqlBuilder;
        this.accessChecker = accessChecker;
    }

    /**
     * Evaluate effective row/column security policy for the current authenticated user context.
     */
    public PolicySnapshot evaluate(@Nullable CatalogDataset dataset, @Nullable String activeDept) {
        Collection<String> userRoles = SecurityUtils.getCurrentUserAuthorities();
        boolean privilegedBypass = isPrivilegedBypass(userRoles);
        String effectiveDept = resolveEffectiveDept(activeDept);
        String maxDataLevel = resolveCurrentMaxDataLevel();
        return evaluate(dataset, userRoles, effectiveDept, maxDataLevel, privilegedBypass);
    }

    /**
     * Evaluate effective row/column security policy for an explicit principal/role/dept/level context.
     */
    public PolicySnapshot evaluate(
        @Nullable CatalogDataset dataset,
        @Nullable Collection<String> userRoles,
        @Nullable String activeDept,
        @Nullable String maxDataLevel
    ) {
        return evaluate(dataset, userRoles, activeDept, maxDataLevel, isPrivilegedBypass(userRoles));
    }

    /**
     * Authoritative stateless policy evaluation combining data-level, department, row-filter,
     * and column-masking rules with consistent privileged-role bypass semantics.
     */
    public PolicySnapshot evaluate(
        @Nullable CatalogDataset dataset,
        @Nullable Collection<String> userRoles,
        @Nullable String activeDept,
        @Nullable String maxDataLevel,
        boolean privilegedBypass
    ) {
        if (dataset == null) {
            return new PolicySnapshot(List.of(), List.of(), Map.of(), privilegedBypass);
        }

        Set<String> rowPredicates = new LinkedHashSet<>();
        resolveDataLevelPredicate(dataset, null, maxDataLevel).ifPresent(rowPredicates::add);
        resolveDeptPredicate(dataset, null, activeDept, privilegedBypass).ifPresent(rowPredicates::add);
        rowPredicates.addAll(resolveRowFilterPredicates(dataset, userRoles, privilegedBypass));

        Map<String, String> strategies = new LinkedHashMap<>();
        if (!privilegedBypass && maskingRuleRepository != null) {
            List<CatalogMaskingRule> rules = maskingRuleRepository.findByDataset(dataset);
            if (rules != null) {
                for (CatalogMaskingRule rule : rules) {
                    if (rule == null || !StringUtils.hasText(rule.getColumn())) {
                        continue;
                    }
                    String col = rule.getColumn().trim();
                    strategies.put(col, normalizeRuleFunction(rule.getFunction()));
                }
            }
        }

        List<String> maskedColumns = privilegedBypass ? List.of() : List.copyOf(strategies.keySet());
        Map<String, String> maskingStrategies = privilegedBypass
            ? Map.of()
            : Collections.unmodifiableMap(strategies);

        return new PolicySnapshot(
            List.copyOf(rowPredicates),
            maskedColumns,
            maskingStrategies,
            privilegedBypass
        );
    }

    /**
     * Rewrite SQL to enforce data-level/dept security guards (when present on dataset metadata)
     * plus all applicable {@link CatalogRowFilterRule} predicates.
     */
    public String rewriteSql(String sql, @Nullable CatalogDataset dataset, @Nullable String activeDept) {
        return rewriteSqlInternal(sql, dataset, activeDept, false);
    }

    /**
     * Strict variant that always delegates through {@link SecuritySqlRewriter#guard} (failing closed
     * when mandatory security metadata columns are missing) and additionally enforces
     * {@link CatalogRowFilterRule} predicates.
     */
    public String rewriteSqlStrict(String sql, @Nullable CatalogDataset dataset, @Nullable String activeDept) {
        return rewriteSqlInternal(sql, dataset, activeDept, true);
    }

    /**
     * Rewrite SQL across one or more governed datasets. Single-dataset calls delegate directly to
     * {@link #rewriteSql(String, CatalogDataset, String)}; multi-dataset queries isolate each physical
     * table scan into {@code (SELECT * FROM &lt;table&gt; WHERE &lt;predicates&gt;) &lt;alias&gt;} so
     * subsequent datasets never lose inner projections or introduce ambiguous guard columns.
     */
    public String rewriteSql(
        String sql,
        @Nullable Collection<CatalogDataset> datasets,
        @Nullable String activeDept
    ) {
        if (!StringUtils.hasText(sql)) {
            return sql;
        }
        String sanitizedSql = stripTrailingSemicolon(sql);
        List<CatalogDataset> uniqueDatasets = deduplicateDatasets(datasets);
        if (uniqueDatasets.isEmpty()) {
            return sanitizedSql;
        }
        if (uniqueDatasets.size() == 1) {
            return rewriteSql(sanitizedSql, uniqueDatasets.get(0), activeDept);
        }
        return rewriteMultiDatasetSql(sanitizedSql, uniqueDatasets, activeDept);
    }

    private String rewriteSqlInternal(
        String sql,
        @Nullable CatalogDataset dataset,
        @Nullable String activeDept,
        boolean strictGuard
    ) {
        if (!StringUtils.hasText(sql)) {
            return sql;
        }
        String sanitizedSql = stripTrailingSemicolon(sql);
        if (dataset == null) {
            return sanitizedSql;
        }

        Collection<String> currentRoles = SecurityUtils.getCurrentUserAuthorities();
        boolean privilegedBypass = isPrivilegedBypass(currentRoles);
        String effectiveDept = resolveEffectiveDept(activeDept);
        if (WITH_CTE_PATTERN.matcher(sanitizedSql).find()) {
            return rewriteCteSql(sanitizedSql, dataset, effectiveDept, currentRoles, privilegedBypass, strictGuard);
        }
        List<String> rowFilterPredicates = resolveRowFilterPredicates(dataset, currentRoles, privilegedBypass);

        String preppedSql = sanitizedSql;
        if (!rowFilterPredicates.isEmpty()) {
            preppedSql = ensureRowFilterColumnsProjected(preppedSql, rowFilterPredicates, dataset);
        }

        boolean hasDataLevelColumn = metadataResolver != null && metadataResolver.findDataLevelColumn(dataset).isPresent();
        boolean hasDeptColumn = metadataResolver != null && metadataResolver.findDeptColumn(dataset).isPresent();

        if (strictGuard && securitySqlRewriter != null) {
            String guarded = securitySqlRewriter.guard(preppedSql, dataset, effectiveDept);
            return appendOrWrapPredicates(guarded, dataset, rowFilterPredicates);
        }

        if (securitySqlRewriter != null && hasDataLevelColumn && (privilegedBypass || hasDeptColumn)) {
            String guarded = securitySqlRewriter.guard(preppedSql, dataset, effectiveDept);
            return appendOrWrapPredicates(guarded, dataset, rowFilterPredicates);
        }

        String alias = resolveAlias(dataset);
        List<String> predicates = new ArrayList<>();

        if (hasDataLevelColumn) {
            if (accessChecker != null) {
                List<DataLevel> allowedLevels = accessChecker.resolveAllowedDataLevels();
                if (allowedLevels == null || allowedLevels.isEmpty()) {
                    throw new SecurityGuardException("当前账号未配置可访问的数据密级，无法执行查询");
                }
            }
            String dataLevelCol = metadataResolver.findDataLevelColumn(dataset).orElseThrow();
            preppedSql = ensureColumnProjected(preppedSql, dataLevelCol, dataset);
            Optional<String> levelPred = datasetSqlBuilder != null
                ? datasetSqlBuilder.resolveDataLevelPredicate(dataset, alias)
                : resolveDataLevelPredicate(dataset, alias, resolveCurrentMaxDataLevel());
            if (levelPred.isEmpty()) {
                throw new SecurityGuardException("无法生成数据密级过滤条件，无法执行查询");
            }
            predicates.add(levelPred.orElseThrow());
        }

        if (!privilegedBypass && hasDeptColumn) {
            if (!StringUtils.hasText(effectiveDept)) {
                throw new SecurityGuardException("当前账号未配置所属部门，无法执行查询");
            }
            String deptCol = metadataResolver.findDeptColumn(dataset).orElseThrow();
            preppedSql = ensureColumnProjected(preppedSql, deptCol, dataset);
            Optional<String> deptPred = resolveDeptPredicate(dataset, alias, effectiveDept, false);
            if (deptPred.isEmpty()) {
                throw new SecurityGuardException("无法生成部门过滤条件，无法执行查询");
            }
            predicates.add(deptPred.orElseThrow());
        }

        for (String expr : rowFilterPredicates) {
            predicates.add("(" + expr + ")");
        }

        if (predicates.isEmpty()) {
            return sanitizedSql;
        }
        return "SELECT * FROM (" + preppedSql + ") " + alias + " WHERE " + String.join(" AND ", predicates);
    }

    /**
     * Apply configured column masking to result rows by delegating to {@link CatalogMaskingService}
     * using the evaluated {@link PolicySnapshot}.
     */
    public void applyMasking(
        @Nullable CatalogDataset dataset,
        @Nullable List<String> headers,
        @Nullable List<Map<String, Object>> rows
    ) {
        if (dataset == null || rows == null || rows.isEmpty()) {
            return;
        }
        PolicySnapshot snapshot = evaluate(dataset, null);
        if (snapshot.bypassed() || snapshot.maskingStrategies().isEmpty()) {
            return;
        }
        CatalogMaskingService.Context ctx = new CatalogMaskingService.Context(
            false,
            snapshot.maskingStrategies(),
            snapshot.maskedColumns()
        );
        applyMasking(ctx, headers, rows);
    }

    /**
     * Apply a resolved {@link PolicySnapshot} cleanly to result rows.
     */
    public void applyMasking(
        @Nullable PolicySnapshot snapshot,
        @Nullable List<String> headers,
        @Nullable List<Map<String, Object>> rows
    ) {
        if (snapshot == null || snapshot.bypassed() || snapshot.maskingStrategies().isEmpty() || rows == null || rows.isEmpty()) {
            return;
        }
        CatalogMaskingService.Context ctx = new CatalogMaskingService.Context(
            false,
            snapshot.maskingStrategies(),
            snapshot.maskedColumns()
        );
        applyMasking(ctx, headers, rows);
    }

    /**
     * Apply a resolved masking context cleanly via {@link CatalogMaskingService}.
     */
    public void applyMasking(
        @Nullable CatalogMaskingService.Context ctx,
        @Nullable List<String> headers,
        @Nullable List<Map<String, Object>> rows
    ) {
        if (ctx == null || ctx.bypass() || rows == null || rows.isEmpty()) {
            return;
        }
        if (ctx.columnStrategies() == null || ctx.columnStrategies().isEmpty()) {
            return;
        }
        List<String> effectiveHeaders = resolveHeaders(headers, rows);
        ensureMutableRows(rows);
        if (catalogMaskingService != null) {
            catalogMaskingService.applyMasking(ctx, effectiveHeaders, rows);
            return;
        }
        applyMaskingDirect(ctx.columnStrategies(), effectiveHeaders, rows);
    }

    /**
     * Resolve masking context using evaluated explicit rules, falling back to
     * {@link CatalogMaskingService}'s heuristic masking only when no explicit rules exist
     * and the caller is not privileged.
     */
    public CatalogMaskingService.Context resolveMaskingContextWithFallback(
        @Nullable CatalogDataset dataset,
        @Nullable List<String> headers
    ) {
        return resolveMaskingContextWithFallback(null, dataset, headers);
    }

    /**
     * Projection-aware variant of {@link #resolveMaskingContextWithFallback(CatalogDataset, List)}
     * that binds explicit masking rules to actual SQL projection output headers (aliases / duplicates)
     * and fails closed on non-direct expressions over masked columns.
     */
    public CatalogMaskingService.Context resolveMaskingContextWithFallback(
        @Nullable String sql,
        @Nullable CatalogDataset dataset,
        @Nullable List<String> headers
    ) {
        PolicySnapshot snapshot = evaluate(dataset, null);
        if (snapshot.bypassed()) {
            return new CatalogMaskingService.Context(true, Map.of(), List.of());
        }
        if (!snapshot.maskingStrategies().isEmpty()) {
            if (StringUtils.hasText(sql) && dataset != null) {
                PolicySnapshot resolved = resolveProjectionPolicy(sql, List.of(dataset), headers, null);
                return new CatalogMaskingService.Context(false, resolved.maskingStrategies(), resolved.maskedColumns());
            }
            return new CatalogMaskingService.Context(false, snapshot.maskingStrategies(), snapshot.maskedColumns());
        }
        if (catalogMaskingService != null) {
            return catalogMaskingService.resolveContext(dataset, headers);
        }
        return new CatalogMaskingService.Context(false, Map.of(), List.of());
    }

    /**
     * Validate that SQL projections do not obfuscate masked columns via functions or unparseable SQL
     * whenever any referenced dataset has active masking rules.
     */
    public void validateMaskedProjection(
        @Nullable String sql,
        @Nullable Collection<CatalogDataset> datasets,
        @Nullable String activeDept
    ) {
        resolveProjectionPolicy(sql, datasets, null, activeDept);
    }

    /**
     * Resolve effective masking policy bound to actual output headers (handling column aliases,
     * CTE/subquery projections, and disambiguated duplicate headers such as {@code phone_1}).
     * Fails closed with {@link SecurityGuardException} when active masking rules exist and SQL
     * cannot be parsed or uses opaque expressions referencing masked columns.
     */
    public PolicySnapshot resolveProjectionPolicy(
        @Nullable String sql,
        @Nullable Collection<CatalogDataset> datasets,
        @Nullable List<String> resultHeaders,
        @Nullable String activeDept
    ) {
        List<CatalogDataset> uniqueDatasets = deduplicateDatasets(datasets);
        if (uniqueDatasets.isEmpty()) {
            return PolicySnapshot.EMPTY;
        }
        List<PolicySnapshot> snapshots = new ArrayList<>(uniqueDatasets.size());
        Map<CatalogDataset, PolicySnapshot> byDataset = new IdentityHashMap<>();
        for (CatalogDataset ds : uniqueDatasets) {
            PolicySnapshot snap = evaluate(ds, activeDept);
            snapshots.add(snap);
            byDataset.put(ds, snap);
        }
        PolicySnapshot merged = mergePolicySnapshots(snapshots);
        if (merged.bypassed() || merged.maskingStrategies().isEmpty()) {
            return merged;
        }
        if (!StringUtils.hasText(sql)) {
            throw new SecurityGuardException("存在生效列脱敏规则时缺少可解析的查询 SQL，拒绝放行");
        }
        String sanitizedSql = stripTrailingSemicolon(sql);
        Statement statement;
        try {
            statement = CCJSqlParserUtil.parse(sanitizedSql, parser ->
                parser.withTimeOut(2_000).withAllowComplexParsing(true)
            );
        } catch (Exception ex) {
            throw new SecurityGuardException("存在生效列脱敏规则时 SQL 无法解析，拒绝执行或导出");
        }
        if (!(statement instanceof Select rootSelect)) {
            throw new SecurityGuardException("存在生效列脱敏规则时仅支持只读 SELECT 查询");
        }

        ProjectionAnalysis analysis = analyzeSelect(rootSelect, Map.of(), uniqueDatasets, byDataset, merged);
        Map<String, String> boundStrategies = bindProjectionStrategies(analysis, resultHeaders, merged);
        return new PolicySnapshot(
            merged.rowPredicates(),
            List.copyOf(boundStrategies.keySet()),
            Collections.unmodifiableMap(boundStrategies),
            false
        );
    }

    /**
     * Apply masking to a single row for export streams without double-hashing or double-tokenizing
     * values that were already masked at query-execution persistence time.
     */
    public void applyMaskingIdempotent(
        @Nullable PolicySnapshot snapshot,
        @Nullable List<String> headers,
        @Nullable Map<String, Object> row
    ) {
        if (snapshot == null || snapshot.bypassed() || snapshot.maskingStrategies().isEmpty() || row == null || row.isEmpty()) {
            return;
        }
        Map<String, String> effectiveStrategies = new LinkedHashMap<>();
        Map<String, String> actualHeaders = buildHeaderLookup(headers, row);
        for (Map.Entry<String, String> entry : snapshot.maskingStrategies().entrySet()) {
            String column = entry.getKey();
            String strategy = entry.getValue();
            if (!StringUtils.hasText(column) || !StringUtils.hasText(strategy)) {
                continue;
            }
            String actualKey = actualHeaders.getOrDefault(column.trim().toLowerCase(Locale.ROOT), column.trim());
            if (!row.containsKey(actualKey)) {
                continue;
            }
            Object original = row.get(actualKey);
            if (isAlreadyMaskedNonIdempotent(original, strategy)) {
                continue;
            }
            effectiveStrategies.put(actualKey, strategy);
        }
        if (effectiveStrategies.isEmpty()) {
            return;
        }
        CatalogMaskingService.Context ctx = new CatalogMaskingService.Context(
            false,
            effectiveStrategies,
            List.copyOf(effectiveStrategies.keySet())
        );
        List<Map<String, Object>> single = new ArrayList<>(1);
        single.add(row);
        applyMasking(ctx, headers, single);
    }

    /**
     * Resolve applicable {@link CatalogRowFilterRule} SQL expressions for a dataset and role set.
     */
    public List<String> resolveRowFilterPredicates(
        @Nullable CatalogDataset dataset,
        @Nullable Collection<String> userRoles,
        boolean privilegedBypass
    ) {
        if (dataset == null || privilegedBypass || rowFilterRuleRepository == null) {
            return List.of();
        }
        List<CatalogRowFilterRule> rules = rowFilterRuleRepository.findByDataset(dataset);
        if (rules == null || rules.isEmpty()) {
            return List.of();
        }
        Set<String> predicates = new LinkedHashSet<>();
        for (CatalogRowFilterRule rule : rules) {
            if (rule == null || !rolesMatch(rule.getRoles(), userRoles)) {
                continue;
            }
            String safe = sanitizePredicate(rule.getExpression());
            if (safe != null) {
                predicates.add(safe);
            }
        }
        return List.copyOf(predicates);
    }

    /**
     * Build data-level row predicate for a dataset and caller max data level, if the dataset has a data-level column.
     */
    public Optional<String> resolveDataLevelPredicate(
        @Nullable CatalogDataset dataset,
        @Nullable String tableAlias,
        @Nullable String maxDataLevel
    ) {
        if (dataset == null || !StringUtils.hasText(maxDataLevel) || metadataResolver == null) {
            return Optional.empty();
        }
        DataLevel maxLevel = DataLevel.normalize(maxDataLevel);
        if (maxLevel == null) {
            return Optional.empty();
        }
        List<DataLevel> allowedLevels = Arrays
            .stream(DataLevel.values())
            .filter(level -> level.rank() <= maxLevel.rank())
            .sorted(Comparator.comparingInt(DataLevel::rank))
            .toList();
        Optional<DatasetSecurityMetadataResolver.ResolvedColumn> columnOpt = metadataResolver.findDataLevelColumnInfo(dataset);
        if (columnOpt.isEmpty() || !StringUtils.hasText(columnOpt.orElseThrow().name())) {
            return Optional.empty();
        }
        DatasetSecurityMetadataResolver.ResolvedColumn columnInfo = columnOpt.orElseThrow();
        String quoted = quoteColumn(dataset, columnInfo.name());
        String expr = StringUtils.hasText(tableAlias) ? tableAlias.trim() + "." + quoted : quoted;
        return Optional.ofNullable(DataLevelSqlHelper.buildPredicate(expr, allowedLevels, columnInfo.numeric()));
    }

    /**
     * Build department row predicate for a dataset when caller is non-privileged and an active dept is available.
     */
    public Optional<String> resolveDeptPredicate(
        @Nullable CatalogDataset dataset,
        @Nullable String tableAlias,
        @Nullable String activeDept,
        boolean privilegedBypass
    ) {
        if (dataset == null || privilegedBypass || !StringUtils.hasText(activeDept)) {
            return Optional.empty();
        }
        if (datasetSqlBuilder != null) {
            return datasetSqlBuilder.resolveDeptPredicate(dataset, tableAlias, activeDept);
        }
        if (metadataResolver == null) {
            return Optional.empty();
        }
        Optional<String> deptColumnOpt = metadataResolver.findDeptColumn(dataset);
        if (deptColumnOpt.isEmpty() || !StringUtils.hasText(deptColumnOpt.orElseThrow())) {
            return Optional.empty();
        }
        String quoted = quoteColumn(dataset, deptColumnOpt.orElseThrow());
        String expr = StringUtils.hasText(tableAlias) ? tableAlias.trim() + "." + quoted : quoted;
        String escaped = activeDept.trim().replace("'", "''").toUpperCase(Locale.ROOT);
        return Optional.of("UPPER(TRIM(" + expr + ")) = '" + escaped + "'");
    }

    /**
     * Assert that a SQL query executed in the context of a bound dataset does not reference
     * dynamic table functions, lateral subqueries, system tables, uncatalogued tables, or
     * other governed datasets outside {@code boundDataset}.
     */
    public void assertSqlScopedToDataset(
        String sql,
        @Nullable CatalogDataset boundDataset,
        @Nullable CatalogDatasetRepository datasetRepository
    ) {
        if (boundDataset == null || !StringUtils.hasText(sql)) {
            return;
        }
        String cleaned = stripTrailingSemicolon(sql);
        if (!StringUtils.hasText(cleaned)) {
            return;
        }
        Statement statement;
        try {
            statement = CCJSqlParserUtil.parse(cleaned, parser ->
                parser.withTimeOut(2_000).withAllowComplexParsing(true)
            );
        } catch (Exception ex) {
            throw new SecurityGuardException("SQL 无法解析，禁止在当前数据集范围外执行");
        }
        if (!(statement instanceof Select)) {
            throw new SecurityGuardException("当前数据集查询仅允许单条只读 SELECT 查询");
        }

        TablesNamesFinder<Void> scopeFinder = new TablesNamesFinder<>() {
            @Override
            public <S> Void visit(TableFunction tableFunction, S context) {
                throw new SecurityGuardException("当前数据集查询不允许使用表函数");
            }

            @Override
            public <S> Void visit(LateralSubSelect lateralSubSelect, S context) {
                throw new SecurityGuardException("当前数据集查询不允许使用 LATERAL 子查询");
            }
        };
        Set<String> tableRefs = new LinkedHashSet<>();
        Set<String> foundTables = scopeFinder.getTables(statement);
        if (foundTables != null) {
            tableRefs.addAll(foundTables);
        }
        if (tableRefs.isEmpty()) {
            return;
        }

        if (datasetRepository != null) {
            List<CatalogDataset> referenced = resolveReferencedDatasets(
                cleaned,
                boundDataset.getSourceId(),
                boundDataset.getHiveDatabase(),
                datasetRepository
            );
            for (CatalogDataset ref : referenced) {
                if (!isSameDataset(ref, boundDataset)) {
                    throw new SecurityGuardException("当前查询仅允许访问绑定的数据集，禁止跨表访问其他受控资产");
                }
            }
        }

        String defaultSchema = trimToNull(boundDataset.getHiveDatabase());
        for (String rawRef : tableRefs) {
            SchemaTable st = parseSchemaTable(rawRef, defaultSchema);
            if (st == null) {
                throw new SecurityGuardException("查询引用了无法识别的表: " + rawRef);
            }
            if (isSystemTable(st.catalog(), st.schema(), st.table())) {
                throw new SecurityGuardException("当前数据集查询不允许访问系统表: " + rawRef);
            }
            if (!tableMatchesDataset(st, boundDataset)) {
                throw new SecurityGuardException("查询引用了未登记或超出当前数据集范围的表: " + rawRef);
            }
        }
    }

    /**
     * Merge policy snapshots across multiple datasets for multi-table export masking.
     */
    public PolicySnapshot mergePolicySnapshots(@Nullable Collection<PolicySnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return PolicySnapshot.EMPTY;
        }
        Set<String> rowPredicates = new LinkedHashSet<>();
        Map<String, String> mergedStrategies = new LinkedHashMap<>();
        Map<String, String> lowerToKey = new LinkedHashMap<>();
        boolean anyNonBypassed = false;
        for (PolicySnapshot snap : snapshots) {
            if (snap == null) {
                continue;
            }
            if (!snap.bypassed()) {
                anyNonBypassed = true;
            }
            if (snap.rowPredicates() != null) {
                rowPredicates.addAll(snap.rowPredicates());
            }
            if (!snap.bypassed() && snap.maskingStrategies() != null) {
                for (Map.Entry<String, String> entry : snap.maskingStrategies().entrySet()) {
                    if (!StringUtils.hasText(entry.getKey()) || !StringUtils.hasText(entry.getValue())) {
                        continue;
                    }
                    String col = entry.getKey().trim();
                    String strategy = entry.getValue().trim();
                    String lower = col.toLowerCase(Locale.ROOT);
                    String existingKey = lowerToKey.get(lower);
                    if (existingKey == null) {
                        lowerToKey.put(lower, col);
                        mergedStrategies.put(col, strategy);
                    } else {
                        String prev = mergedStrategies.get(existingKey);
                        if (prev != null && !prev.equalsIgnoreCase(strategy)) {
                            mergedStrategies.put(existingKey, "REDACT");
                        }
                    }
                }
            }
        }
        boolean bypassed = !anyNonBypassed;
        return new PolicySnapshot(
            List.copyOf(rowPredicates),
            List.copyOf(mergedStrategies.keySet()),
            Collections.unmodifiableMap(mergedStrategies),
            bypassed
        );
    }

    /**
     * Parse referenced physical tables from SQL (read-only State-Pull) and resolve governed
     * {@link CatalogDataset}s (including disabled assets so callers can enforce denial).
     * System/metadata catalog queries return an empty list.
     */
    public List<CatalogDataset> resolveReferencedDatasets(
        @Nullable String sql,
        @Nullable UUID datasourceId,
        @Nullable String defaultSchema,
        @Nullable CatalogDatasetRepository datasetRepository
    ) {
        if (!StringUtils.hasText(sql) || datasetRepository == null) {
            return List.of();
        }
        Set<String> tableRefs = extractReferencedTableNames(sql);
        if (tableRefs.isEmpty()) {
            return List.of();
        }
        Map<UUID, CatalogDataset> resolved = new LinkedHashMap<>();
        String fallbackSchema = trimToNull(defaultSchema);
        for (String rawRef : tableRefs) {
            SchemaTable st = parseSchemaTable(rawRef, fallbackSchema);
            if (st == null || isSystemTable(st.catalog(), st.schema(), st.table())) {
                continue;
            }
            lookupDataset(datasetRepository, datasourceId, st.schema(), st.table())
                .ifPresent(ds -> {
                    UUID key = ds.getId() != null ? ds.getId() : UUID.randomUUID();
                    resolved.putIfAbsent(key, ds);
                });
        }
        return List.copyOf(resolved.values());
    }

    public static boolean isCurrentUserPrivilegedBypass() {
        return isPrivilegedBypass(SecurityUtils.getCurrentUserAuthorities());
    }

    public static boolean isPrivilegedBypass(@Nullable Collection<String> userRoles) {
        if (userRoles == null || userRoles.isEmpty()) {
            return false;
        }
        for (String role : userRoles) {
            String normalized = normalizeRole(role);
            if (normalized != null && PRIVILEGED_ROLES.contains(normalized)) {
                return true;
            }
        }
        return false;
    }

    public static boolean rolesMatch(@Nullable String rolesCsv, @Nullable Collection<String> userRoles) {
        if (!StringUtils.hasText(rolesCsv)) {
            return true;
        }
        if (userRoles == null || userRoles.isEmpty()) {
            return false;
        }
        Set<String> normalizedUserRoles = userRoles
            .stream()
            .map(DatasetRowColumnPolicyEvaluator::normalizeRole)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (normalizedUserRoles.isEmpty()) {
            return false;
        }
        for (String part : rolesCsv.split(",")) {
            String role = normalizeRole(part);
            if (role != null && normalizedUserRoles.contains(role)) {
                return true;
            }
        }
        return false;
    }

    public static String sanitizePredicate(@Nullable String expression) {
        if (!StringUtils.hasText(expression)) {
            return null;
        }
        String trimmed = expression.trim();
        if (trimmed.contains(";") || trimmed.contains("--") || trimmed.contains("/*") || trimmed.contains("*/")) {
            return null;
        }
        return trimmed;
    }

    public static boolean safeIdentifier(@Nullable String value) {
        return value != null && SAFE_IDENTIFIER.matcher(value).matches();
    }

    public static String normalizeRole(@Nullable String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("ROLE_") ? upper : "ROLE_" + upper;
    }

    public static String normalizeRuleFunction(@Nullable String function) {
        if (!StringUtils.hasText(function)) {
            return "PARTIAL";
        }
        return function.trim().toUpperCase(Locale.ROOT);
    }

    private Optional<CatalogDataset> lookupDataset(
        CatalogDatasetRepository datasetRepository,
        @Nullable UUID datasourceId,
        @Nullable String schema,
        String table
    ) {
        if (datasourceId != null) {
            List<CatalogDataset> bySource = datasetRepository.findBySourceIdAndHiveTableIgnoreCase(datasourceId, table);
            if (bySource == null || bySource.isEmpty()) {
                bySource = datasetRepository.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(datasourceId, table);
            }
            if (bySource != null && !bySource.isEmpty()) {
                if (schema != null) {
                    List<CatalogDataset> schemaMatches = bySource
                        .stream()
                        .filter(ds -> ds.getHiveDatabase() != null && ds.getHiveDatabase().trim().equalsIgnoreCase(schema))
                        .toList();
                    if (!schemaMatches.isEmpty()) {
                        return selectPreferredDataset(schemaMatches);
                    }
                } else {
                    if (bySource.size() == 1) {
                        return Optional.of(bySource.get(0));
                    }
                    List<CatalogDataset> nonDisabled = bySource
                        .stream()
                        .filter(ds -> !Boolean.FALSE.equals(ds.getEnabled()))
                        .toList();
                    if (nonDisabled.size() == 1) {
                        return Optional.of(nonDisabled.get(0));
                    }
                    long distinctSchemas = bySource
                        .stream()
                        .map(ds -> trimToNull(ds.getHiveDatabase()))
                        .map(s -> s == null ? "" : s.toLowerCase(Locale.ROOT))
                        .distinct()
                        .count();
                    if (distinctSchemas <= 1 || nonDisabled.isEmpty()) {
                        return selectPreferredDataset(bySource);
                    }
                }
            }
        }
        if (datasourceId != null && schema != null) {
            Optional<CatalogDataset> exact = datasetRepository.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(
                datasourceId,
                schema,
                table
            );
            if (exact.isPresent()) {
                return exact;
            }
        }
        if (schema != null) {
            List<CatalogDataset> bySchemaTableList = datasetRepository.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(schema, table);
            if (bySchemaTableList != null && !bySchemaTableList.isEmpty()) {
                return selectPreferredDataset(bySchemaTableList);
            }
            Optional<CatalogDataset> bySchemaTable = datasetRepository.findFirstByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(schema, table);
            if (bySchemaTable.isPresent()) {
                return bySchemaTable;
            }
        }
        Optional<CatalogDataset> byTable = datasetRepository.findFirstByHiveTableIgnoreCase(table);
        if (byTable.isPresent()) {
            CatalogDataset candidate = byTable.orElseThrow();
            String candidateSchema = trimToNull(candidate.getHiveDatabase());
            if (schema == null || candidateSchema == null || candidateSchema.equalsIgnoreCase(schema)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private Optional<CatalogDataset> selectPreferredDataset(List<CatalogDataset> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        for (CatalogDataset ds : candidates) {
            if (ds != null && Boolean.TRUE.equals(ds.getEnabled())) {
                return Optional.of(ds);
            }
        }
        for (CatalogDataset ds : candidates) {
            if (ds != null && !Boolean.FALSE.equals(ds.getEnabled())) {
                return Optional.of(ds);
            }
        }
        for (CatalogDataset ds : candidates) {
            if (ds != null) {
                return Optional.of(ds);
            }
        }
        return Optional.empty();
    }

    private Set<String> extractReferencedTableNames(String sql) {
        String cleaned = stripTrailingSemicolon(sql);
        if (!StringUtils.hasText(cleaned)) {
            return Set.of();
        }
        try {
            Statement statement = CCJSqlParserUtil.parse(cleaned, parser ->
                parser.withTimeOut(2_000).withAllowComplexParsing(true)
            );
            TablesNamesFinder<Void> finder = new TablesNamesFinder<>();
            Set<String> tables = finder.getTables(statement);
            if (tables != null) {
                return new LinkedHashSet<>(tables);
            }
            return Set.of();
        } catch (Exception ex) {
            LOG.debug("JSqlParser failed to extract table names, falling back to regex: {}", ex.getMessage());
            return extractTablesFallback(cleaned);
        }
    }

    private Set<String> extractTablesFallback(String sql) {
        String scrubbed = sql
            .replaceAll("(?s)/\\*.*?\\*/", " ")
            .replaceAll("--[^\\n]*", " ")
            .replaceAll("'(?:[^']|'')*'", "''");
        Set<String> tables = new LinkedHashSet<>();
        Matcher matcher = FALLBACK_TABLE_PATTERN.matcher(scrubbed);
        while (matcher.find()) {
            String candidate = matcher.group(1);
            if (StringUtils.hasText(candidate) && !candidate.startsWith("(")) {
                tables.add(candidate.trim());
            }
        }
        return tables;
    }

    private SchemaTable parseSchemaTable(String rawRef, @Nullable String defaultSchema) {
        if (!StringUtils.hasText(rawRef)) {
            return null;
        }
        String[] rawParts = rawRef.trim().split("\\.");
        List<String> parts = new ArrayList<>(rawParts.length);
        for (String part : rawParts) {
            String cleaned = stripQuotes(part);
            if (StringUtils.hasText(cleaned)) {
                parts.add(cleaned);
            }
        }
        if (parts.isEmpty() || parts.size() > 3) {
            return null;
        }
        if (parts.size() == 1) {
            return new SchemaTable(null, defaultSchema, parts.get(0));
        }
        if (parts.size() == 2) {
            return new SchemaTable(null, parts.get(0), parts.get(1));
        }
        return new SchemaTable(parts.get(0), parts.get(1), parts.get(2));
    }

    private boolean isSystemTable(@Nullable String catalog, @Nullable String schema, String table) {
        if (catalog != null && SYSTEM_SCHEMAS.contains(catalog.toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (schema != null && SYSTEM_SCHEMAS.contains(schema.toLowerCase(Locale.ROOT))) {
            return true;
        }
        String lowerTable = table.toLowerCase(Locale.ROOT);
        return (schema == null || "pg_catalog".equalsIgnoreCase(schema)) && lowerTable.startsWith("pg_");
    }

    private String stripQuotes(String identifier) {
        if (identifier == null) {
            return "";
        }
        String s = identifier.trim();
        while (
            s.length() >= 2 &&
            ((s.startsWith("\"") && s.endsWith("\"")) ||
                (s.startsWith("`") && s.endsWith("`")) ||
                (s.startsWith("[") && s.endsWith("]")))
        ) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private String appendOrWrapPredicates(String guardedSql, CatalogDataset dataset, List<String> rowFilterPredicates) {
        if (rowFilterPredicates == null || rowFilterPredicates.isEmpty()) {
            return guardedSql;
        }
        String sanitized = stripTrailingSemicolon(guardedSql);
        String joined = rowFilterPredicates.stream().map(expr -> "(" + expr + ")").collect(Collectors.joining(" AND "));
        if (canAppendToOuterSubselectWhere(sanitized)) {
            return sanitized + " AND " + joined;
        }
        String alias = resolveAlias(dataset);
        return "SELECT * FROM (" + sanitized + ") " + alias + " WHERE " + joined;
    }

    private boolean canAppendToOuterSubselectWhere(String sql) {
        if (!StringUtils.hasText(sql)) {
            return false;
        }
        String upper = sql.toUpperCase(Locale.ROOT);
        if (!upper.startsWith("SELECT * FROM (")) {
            return false;
        }
        int openParen = sql.indexOf('(');
        if (openParen < 0) {
            return false;
        }
        int closeParen = findMatchingParen(sql, openParen);
        if (closeParen < 0 || closeParen + 1 >= sql.length()) {
            return false;
        }
        String tail = sql.substring(closeParen + 1);
        if (!OUTER_WHERE_TAIL_PATTERN.matcher(tail).matches()) {
            return false;
        }
        String tailWithoutLiterals = tail.replaceAll("'(?:[^']|'')*'", "''");
        return !TOP_LEVEL_TAIL_CLAUSE.matcher(tailWithoutLiterals).find();
    }

    private int findMatchingParen(String sql, int openIndex) {
        int depth = 0;
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        for (int i = openIndex; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (inSingleQuote) {
                if (c == '\'') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        inSingleQuote = false;
                    }
                }
                continue;
            }
            if (inDoubleQuote) {
                if (c == '"') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '"') {
                        i++;
                    } else {
                        inDoubleQuote = false;
                    }
                }
                continue;
            }
            if (c == '\'') {
                inSingleQuote = true;
            } else if (c == '"') {
                inDoubleQuote = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private String ensureRowFilterColumnsProjected(String sql, List<String> predicates, CatalogDataset dataset) {
        Set<String> columns = new LinkedHashSet<>();
        for (String predicate : predicates) {
            columns.addAll(extractColumnsFromPredicate(predicate));
        }
        String current = sql;
        for (String column : columns) {
            current = ensureColumnProjected(current, column, dataset);
        }
        return current;
    }

    private Set<String> extractColumnsFromPredicate(String predicate) {
        if (!StringUtils.hasText(predicate)) {
            return Set.of();
        }
        Set<String> cols = new LinkedHashSet<>();
        try {
            Expression expr = CCJSqlParserUtil.parseCondExpression(predicate);
            expr.accept(
                new ExpressionVisitorAdapter<Void>() {
                    @Override
                    public <S> Void visit(Column column, S context) {
                        if (column != null && StringUtils.hasText(column.getColumnName())) {
                            String name = stripQuotes(column.getColumnName());
                            if (safeIdentifier(name)) {
                                cols.add(name);
                            }
                        }
                        return null;
                    }
                },
                null
            );
        } catch (Exception ex) {
            LOG.debug("Unable to parse row filter expression '{}' for column projection: {}", predicate, ex.getMessage());
        }
        return cols;
    }

    private String ensureColumnProjected(String sql, String columnName, CatalogDataset dataset) {
        if (!StringUtils.hasText(sql) || !StringUtils.hasText(columnName)) {
            return sql;
        }
        Matcher matcher = SELECT_CLAUSE_PATTERN.matcher(sql);
        if (!matcher.find()) {
            return sql;
        }
        String selectBody = matcher.group(1);
        if (containsWildcard(selectBody) || containsColumnReference(selectBody, columnName, dataset)) {
            return sql;
        }
        boolean hasGroupBy = GROUP_BY_PATTERN.matcher(sql).find();
        if (!hasGroupBy && AGGREGATE_CALL_PATTERN.matcher(selectBody).find()) {
            return sql;
        }
        String quoted = quoteColumn(dataset, columnName);
        String appended = selectBody.trim().isEmpty() ? quoted : selectBody + ", " + quoted;
        String rebuilt = sql.substring(0, matcher.start(1)) + appended + sql.substring(matcher.end(1));
        if (hasGroupBy) {
            rebuilt = ensureGroupByContains(rebuilt, columnName, dataset);
        }
        return rebuilt;
    }

    private String ensureGroupByContains(String sql, String columnName, CatalogDataset dataset) {
        Matcher matcher = GROUP_BY_PATTERN.matcher(sql);
        if (!matcher.find()) {
            return sql;
        }
        String groupBody = matcher.group(1);
        if (containsColumnReference(groupBody, columnName, dataset)) {
            return sql;
        }
        String quoted = quoteColumn(dataset, columnName);
        String trimmed = groupBody.trim();
        String appended = trimmed.isEmpty() ? quoted : trimmed + ", " + quoted;
        return sql.substring(0, matcher.start(1)) + appended + sql.substring(matcher.end(1));
    }

    private boolean containsWildcard(String selectBody) {
        if (!StringUtils.hasText(selectBody)) {
            return false;
        }
        int index = selectBody.indexOf('*');
        while (index >= 0) {
            int previous = index - 1;
            while (previous >= 0 && Character.isWhitespace(selectBody.charAt(previous))) {
                previous--;
            }
            if (previous < 0 || selectBody.charAt(previous) != '(') {
                return true;
            }
            index = selectBody.indexOf('*', index + 1);
        }
        return false;
    }

    private boolean containsColumnReference(String fragment, String columnName, CatalogDataset dataset) {
        if (!StringUtils.hasText(fragment) || !StringUtils.hasText(columnName)) {
            return false;
        }
        String normalizedFragment = normalizeSqlFragment(fragment);
        if (normalizedFragment.contains(normalizeSqlFragment(columnName))) {
            return true;
        }
        return normalizedFragment.contains(normalizeSqlFragment(quoteColumn(dataset, columnName)));
    }

    private String normalizeSqlFragment(String text) {
        if (text == null) {
            return "";
        }
        return text
            .replace("`", "")
            .replace("\"", "")
            .replace("[", "")
            .replace("]", "")
            .replace("(", "")
            .replace(")", "")
            .replace(".", "")
            .replace(",", "")
            .replace("\n", "")
            .replace("\r", "")
            .replace("\t", "")
            .replace(" ", "")
            .toLowerCase(Locale.ROOT);
    }

    private String quoteColumn(CatalogDataset dataset, String columnName) {
        if (datasetSqlBuilder != null) {
            return datasetSqlBuilder.quoteColumn(dataset, columnName);
        }
        String trimmed = columnName.trim();
        if (dataset != null && StringUtils.hasText(dataset.getType())) {
            String type = dataset.getType().trim().toUpperCase(Locale.ROOT);
            if ("POSTGRES".equals(type) || "POSTGRESQL".equals(type)) {
                return "\"" + trimmed.replace("\"", "\"\"") + "\"";
            }
        }
        return "`" + trimmed.replace("`", "``") + "`";
    }

    private String resolveAlias(CatalogDataset dataset) {
        String base = dataset != null ? dataset.getHiveTable() : null;
        if (!StringUtils.hasText(base) && dataset != null) {
            base = dataset.getName();
        }
        if (!StringUtils.hasText(base) && dataset != null && dataset.getId() != null) {
            base = dataset.getId().toString();
        }
        if (!StringUtils.hasText(base)) {
            base = "policy_guard";
        }
        String normalized = IDENTIFIER_SANITIZE.matcher(base).replaceAll("_").toLowerCase(Locale.ROOT);
        if (normalized.isBlank()) {
            normalized = "policy_guard";
        }
        if (!Character.isLetter(normalized.charAt(0))) {
            normalized = "pg_" + normalized;
        }
        if (dataset != null && dataset.getId() != null) {
            String suffix = Integer.toHexString(Math.abs(dataset.getId().hashCode()));
            normalized = normalized + "_" + suffix;
        }
        return normalized;
    }

    private String resolveEffectiveDept(@Nullable String activeDept) {
        if (StringUtils.hasText(activeDept)) {
            return activeDept.trim();
        }
        return SecurityUtils.getCurrentUserDept().orElse(null);
    }

    private String resolveCurrentMaxDataLevel() {
        if (accessChecker == null) {
            return null;
        }
        List<DataLevel> allowed = accessChecker.resolveAllowedDataLevels();
        if (allowed != null && !allowed.isEmpty()) {
            return allowed
                .stream()
                .filter(Objects::nonNull)
                .max(Comparator.comparingInt(DataLevel::rank))
                .map(DataLevel::name)
                .orElse(null);
        }
        DataLevel highest = accessChecker.resolveHighestDataLevel();
        return highest != null ? highest.name() : null;
    }

    private List<String> resolveHeaders(@Nullable List<String> headers, List<Map<String, Object>> rows) {
        if (headers != null && !headers.isEmpty()) {
            return headers;
        }
        for (Map<String, Object> row : rows) {
            if (row != null && !row.isEmpty()) {
                return new ArrayList<>(row.keySet());
            }
        }
        return List.of();
    }

    private void ensureMutableRows(List<Map<String, Object>> rows) {
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            if (row != null && !(row instanceof java.util.HashMap)) {
                rows.set(i, new LinkedHashMap<>(row));
            }
        }
    }

    private void applyMaskingDirect(Map<String, String> strategies, List<String> headers, List<Map<String, Object>> rows) {
        Map<String, String> headerMap = new LinkedHashMap<>();
        if (headers != null) {
            for (String h : headers) {
                if (StringUtils.hasText(h)) {
                    headerMap.putIfAbsent(h.trim().toLowerCase(Locale.ROOT), h);
                }
            }
        }
        for (Map<String, Object> row : rows) {
            if (row == null || row.isEmpty()) {
                continue;
            }
            for (Map.Entry<String, String> entry : strategies.entrySet()) {
                String col = entry.getKey();
                if (!StringUtils.hasText(col)) {
                    continue;
                }
                String actual = headerMap.getOrDefault(col.trim().toLowerCase(Locale.ROOT), col);
                if (!row.containsKey(actual)) {
                    continue;
                }
                row.put(actual, MaskingFunctions.apply(row.get(actual), entry.getValue()));
            }
        }
    }

    private Map<String, String> buildHeaderLookup(@Nullable List<String> headers, Map<String, Object> row) {
        Map<String, String> lookup = new LinkedHashMap<>();
        if (headers != null) {
            for (String h : headers) {
                if (StringUtils.hasText(h)) {
                    lookup.putIfAbsent(h.trim().toLowerCase(Locale.ROOT), h);
                }
            }
        }
        for (String key : row.keySet()) {
            if (StringUtils.hasText(key)) {
                lookup.putIfAbsent(key.trim().toLowerCase(Locale.ROOT), key);
            }
        }
        return lookup;
    }

    private boolean isAlreadyMaskedNonIdempotent(@Nullable Object value, String strategy) {
        if (value == null) {
            return true;
        }
        String mode = strategy.trim().toUpperCase(Locale.ROOT);
        String text = String.valueOf(value);
        return switch (mode) {
            case "HASH", "CUSTOM" -> SHA256_HEX_PATTERN.matcher(text).matches();
            case "TOKENIZE" -> TOKENIZED_PATTERN.matcher(text).matches();
            default -> false;
        };
    }

    private String rewriteCteSql(
        String sanitizedSql,
        CatalogDataset dataset,
        @Nullable String effectiveDept,
        @Nullable Collection<String> currentRoles,
        boolean privilegedBypass,
        boolean strictGuard
    ) {
        List<String> ctePredicates = buildInlineScanPredicates(dataset, effectiveDept, currentRoles, privilegedBypass, strictGuard);
        if (ctePredicates.isEmpty()) {
            return sanitizedSql;
        }

        Statement parsed;
        try {
            parsed = CCJSqlParserUtil.parse(sanitizedSql, parser ->
                parser.withTimeOut(2_000).withAllowComplexParsing(true)
            );
        } catch (Exception ex) {
            throw new SecurityGuardException("CTE SQL 无法解析，拒绝执行未受保护查询");
        }
        if (!(parsed instanceof Select select)) {
            throw new SecurityGuardException("CTE SQL 仅支持只读 SELECT 查询");
        }

        List<CteTableTarget> targets = collectCteTableTargets(select, dataset);
        if (targets.isEmpty()) {
            throw new SecurityGuardException("CTE 查询中未匹配到受控数据集表，拒绝放行未受保护查询");
        }
        String predicateSql = String.join(" AND ", ctePredicates);
        for (CteTableTarget target : targets) {
            wrapTableScanWithPredicates(target.table(), target.replace(), predicateSql, "无法构造 CTE 行级安全过滤子查询");
        }
        return select.toString();
    }

    private String rewriteMultiDatasetSql(
        String sanitizedSql,
        List<CatalogDataset> datasets,
        @Nullable String activeDept
    ) {
        Collection<String> currentRoles = SecurityUtils.getCurrentUserAuthorities();
        boolean privilegedBypass = isPrivilegedBypass(currentRoles);
        String effectiveDept = resolveEffectiveDept(activeDept);

        Map<CatalogDataset, List<String>> predicatesByDataset = new IdentityHashMap<>();
        boolean anyPredicates = false;
        for (CatalogDataset ds : datasets) {
            List<String> preds = buildInlineScanPredicates(ds, effectiveDept, currentRoles, privilegedBypass, false);
            predicatesByDataset.put(ds, preds);
            if (!preds.isEmpty()) {
                anyPredicates = true;
            }
        }
        if (!anyPredicates) {
            return sanitizedSql;
        }

        Statement parsed;
        try {
            parsed = CCJSqlParserUtil.parse(sanitizedSql, parser ->
                parser.withTimeOut(2_000).withAllowComplexParsing(true)
            );
        } catch (Exception ex) {
            throw new SecurityGuardException("多表 SQL 无法解析，拒绝执行未受保护查询");
        }
        if (!(parsed instanceof Select select)) {
            throw new SecurityGuardException("多表 SQL 仅支持只读 SELECT 查询");
        }

        List<MultiTableTarget> targets = collectMultiTableTargets(select, datasets, predicatesByDataset);
        if (targets.isEmpty()) {
            throw new SecurityGuardException("多表查询中未匹配到受控数据集表，拒绝放行未受保护查询");
        }
        for (MultiTableTarget target : targets) {
            String predicateSql = String.join(" AND ", target.predicates());
            wrapTableScanWithPredicates(target.table(), target.replace(), predicateSql, "无法构造多表行级安全过滤子查询");
        }
        return select.toString();
    }

    private List<String> buildInlineScanPredicates(
        CatalogDataset dataset,
        @Nullable String effectiveDept,
        @Nullable Collection<String> currentRoles,
        boolean privilegedBypass,
        boolean strictGuard
    ) {
        boolean hasDataLevelColumn = metadataResolver != null && metadataResolver.findDataLevelColumn(dataset).isPresent();
        boolean hasDeptColumn = metadataResolver != null && metadataResolver.findDeptColumn(dataset).isPresent();
        List<String> rowFilterPredicates = resolveRowFilterPredicates(dataset, currentRoles, privilegedBypass);

        List<String> predicates = new ArrayList<>();
        if (strictGuard || hasDataLevelColumn) {
            if (accessChecker != null) {
                List<DataLevel> allowedLevels = accessChecker.resolveAllowedDataLevels();
                if (allowedLevels == null || allowedLevels.isEmpty()) {
                    throw new SecurityGuardException("当前账号未配置可访问的数据密级，无法执行查询");
                }
            }
            if (!hasDataLevelColumn) {
                if (strictGuard) {
                    throw new SecurityGuardException("数据集缺少数据密级字段，无法执行查询");
                }
            } else {
                Optional<String> levelPred = datasetSqlBuilder != null
                    ? datasetSqlBuilder.resolveDataLevelPredicate(dataset, null)
                    : resolveDataLevelPredicate(dataset, null, resolveCurrentMaxDataLevel());
                if (levelPred.isEmpty()) {
                    throw new SecurityGuardException("无法生成数据密级过滤条件，无法执行查询");
                }
                predicates.add(levelPred.orElseThrow());
            }
        }

        if (!privilegedBypass && (strictGuard || hasDeptColumn)) {
            if (!StringUtils.hasText(effectiveDept)) {
                throw new SecurityGuardException("当前账号未配置所属部门，无法执行查询");
            }
            if (!hasDeptColumn) {
                if (strictGuard) {
                    throw new SecurityGuardException("数据集缺少部门字段，无法执行查询");
                }
            } else {
                Optional<String> deptPred = resolveDeptPredicate(dataset, null, effectiveDept, false);
                if (deptPred.isEmpty()) {
                    throw new SecurityGuardException("无法生成部门过滤条件，无法执行查询");
                }
                predicates.add(deptPred.orElseThrow());
            }
        }

        for (String expr : rowFilterPredicates) {
            predicates.add("(" + expr + ")");
        }
        return predicates;
    }

    private void wrapTableScanWithPredicates(
        Table table,
        Consumer<FromItem> replace,
        String predicateSql,
        String errorMessage
    ) {
        String guardedScanSql = "SELECT * FROM " + table.getFullyQualifiedName() + " WHERE " + predicateSql;
        ParenthesedSelect wrapped = new ParenthesedSelect();
        try {
            wrapped.setSelect((Select) CCJSqlParserUtil.parse(guardedScanSql));
        } catch (Exception ex) {
            throw new SecurityGuardException(errorMessage);
        }
        wrapped.setAlias(table.getAlias() == null ? new Alias(table.getName()) : table.getAlias());
        replace.accept(wrapped);
    }

    private List<CteTableTarget> collectCteTableTargets(Select rootSelect, CatalogDataset dataset) {
        List<CteTableTarget> targets = new ArrayList<>();
        Map<Table, Consumer<FromItem>> relationLocations = new IdentityHashMap<>();
        Set<Table> confirmed = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<WithItem<?>> visitedCtes = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> visibleCtes = new HashSet<>();

        TablesNamesFinder<Void> collector = new TablesNamesFinder<>() {
            @Override
            public <S> Void visit(PlainSelect select, S context) {
                recordLocations(select.getFromItem(), select::setFromItem, select.getJoins());
                return super.visit(select, context);
            }

            @Override
            public <S> Void visit(ParenthesedFromItem fromItem, S context) {
                recordLocations(fromItem.getFromItem(), fromItem::setFromItem, fromItem.getJoins());
                return super.visit(fromItem, context);
            }

            @Override
            public <S> Void visit(WithItem<?> item, S context) {
                if (!visitedCtes.add(item)) {
                    return null;
                }
                if (item.getSelect() == null) {
                    throw new SecurityGuardException("CTE 查询包含不支持的非 SELECT WITH 子句");
                }
                String cteAlias = trimToNull(stripQuotes(item.getAliasName()));
                if (item.isRecursive() && cteAlias != null) {
                    visibleCtes.add(cteAlias.toLowerCase(Locale.ROOT));
                }
                item.getSelect().accept((SelectVisitor<Void>) this, context);
                if (cteAlias != null) {
                    visibleCtes.add(cteAlias.toLowerCase(Locale.ROOT));
                }
                return null;
            }

            @Override
            public <S> Void visit(Table table, S context) {
                String rawTable = stripQuotes(table.getName());
                String rawSchema = trimToNull(stripQuotes(table.getSchemaName()));
                String rawCatalog = trimToNull(stripQuotes(table.getDatabaseName()));
                if (
                    rawCatalog == null &&
                    rawSchema == null &&
                    StringUtils.hasText(rawTable) &&
                    visibleCtes.contains(rawTable.toLowerCase(Locale.ROOT))
                ) {
                    return null;
                }
                SchemaTable st = parseSchemaTable(table.getFullyQualifiedName(), null);
                if (st != null && tableMatchesDataset(st, dataset)) {
                    Consumer<FromItem> replace = relationLocations.get(table);
                    if (replace == null) {
                        throw new SecurityGuardException("CTE 查询包含不支持的表引用写法");
                    }
                    if (confirmed.add(table)) {
                        targets.add(new CteTableTarget(table, replace));
                    }
                }
                return super.visit(table, context);
            }

            @Override
            public <S> Void visit(TableFunction tableFunction, S context) {
                throw new SecurityGuardException("当前数据集查询不允许使用表函数");
            }

            @Override
            public <S> Void visit(LateralSubSelect lateralSubSelect, S context) {
                throw new SecurityGuardException("当前数据集查询不允许使用 LATERAL 子查询");
            }

            private void recordLocations(FromItem from, Consumer<FromItem> replace, List<Join> joins) {
                if (from instanceof Table table) {
                    relationLocations.put(table, replace);
                }
                if (joins != null) {
                    for (Join join : joins) {
                        if (join.getRightItem() instanceof Table table) {
                            relationLocations.put(table, join::setRightItem);
                        }
                    }
                }
            }
        };
        collector.getTables((Statement) rootSelect);
        return targets;
    }

    private List<MultiTableTarget> collectMultiTableTargets(
        Select rootSelect,
        List<CatalogDataset> datasets,
        Map<CatalogDataset, List<String>> predicatesByDataset
    ) {
        List<MultiTableTarget> targets = new ArrayList<>();
        Map<Table, Consumer<FromItem>> relationLocations = new IdentityHashMap<>();
        Set<Table> confirmed = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<WithItem<?>> visitedCtes = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> visibleCtes = new HashSet<>();

        TablesNamesFinder<Void> collector = new TablesNamesFinder<>() {
            @Override
            public <S> Void visit(PlainSelect select, S context) {
                recordLocations(select.getFromItem(), select::setFromItem, select.getJoins());
                return super.visit(select, context);
            }

            @Override
            public <S> Void visit(ParenthesedFromItem fromItem, S context) {
                recordLocations(fromItem.getFromItem(), fromItem::setFromItem, fromItem.getJoins());
                return super.visit(fromItem, context);
            }

            @Override
            public <S> Void visit(WithItem<?> item, S context) {
                if (!visitedCtes.add(item)) {
                    return null;
                }
                if (item.getSelect() == null) {
                    throw new SecurityGuardException("多表查询包含不支持的非 SELECT WITH 子句");
                }
                String cteAlias = trimToNull(stripQuotes(item.getAliasName()));
                if (item.isRecursive() && cteAlias != null) {
                    visibleCtes.add(cteAlias.toLowerCase(Locale.ROOT));
                }
                item.getSelect().accept((SelectVisitor<Void>) this, context);
                if (cteAlias != null) {
                    visibleCtes.add(cteAlias.toLowerCase(Locale.ROOT));
                }
                return null;
            }

            @Override
            public <S> Void visit(Table table, S context) {
                String rawTable = stripQuotes(table.getName());
                String rawSchema = trimToNull(stripQuotes(table.getSchemaName()));
                String rawCatalog = trimToNull(stripQuotes(table.getDatabaseName()));
                if (
                    rawCatalog == null &&
                    rawSchema == null &&
                    StringUtils.hasText(rawTable) &&
                    visibleCtes.contains(rawTable.toLowerCase(Locale.ROOT))
                ) {
                    return null;
                }
                List<CatalogDataset> matched = findMatchingDatasetsForTable(table, datasets);
                Set<String> combinedPredicates = new LinkedHashSet<>();
                for (CatalogDataset ds : matched) {
                    List<String> dsPreds = predicatesByDataset.get(ds);
                    if (dsPreds != null) {
                        combinedPredicates.addAll(dsPreds);
                    }
                }
                if (!combinedPredicates.isEmpty()) {
                    Consumer<FromItem> replace = relationLocations.get(table);
                    if (replace == null) {
                        throw new SecurityGuardException("多表查询包含不支持的表引用写法");
                    }
                    if (confirmed.add(table)) {
                        targets.add(new MultiTableTarget(table, replace, List.copyOf(combinedPredicates)));
                    }
                }
                return super.visit(table, context);
            }

            @Override
            public <S> Void visit(TableFunction tableFunction, S context) {
                throw new SecurityGuardException("当前数据集查询不允许使用表函数");
            }

            @Override
            public <S> Void visit(LateralSubSelect lateralSubSelect, S context) {
                throw new SecurityGuardException("当前数据集查询不允许使用 LATERAL 子查询");
            }

            private void recordLocations(FromItem from, Consumer<FromItem> replace, List<Join> joins) {
                if (from instanceof Table table) {
                    relationLocations.put(table, replace);
                }
                if (joins != null) {
                    for (Join join : joins) {
                        if (join.getRightItem() instanceof Table table) {
                            relationLocations.put(table, join::setRightItem);
                        }
                    }
                }
            }
        };
        collector.getTables((Statement) rootSelect);
        return targets;
    }

    private List<CatalogDataset> deduplicateDatasets(@Nullable Collection<CatalogDataset> datasets) {
        if (datasets == null || datasets.isEmpty()) {
            return List.of();
        }
        List<CatalogDataset> result = new ArrayList<>(datasets.size());
        Set<UUID> seenIds = new HashSet<>();
        Set<CatalogDataset> seenRefs = Collections.newSetFromMap(new IdentityHashMap<>());
        for (CatalogDataset ds : datasets) {
            if (ds == null) {
                continue;
            }
            if (ds.getId() != null) {
                if (seenIds.add(ds.getId())) {
                    result.add(ds);
                }
            } else if (seenRefs.add(ds)) {
                result.add(ds);
            }
        }
        return result;
    }

    private List<CatalogDataset> findMatchingDatasetsForTable(Table table, List<CatalogDataset> datasets) {
        SchemaTable st = parseSchemaTable(table.getFullyQualifiedName(), null);
        if (st == null) {
            return List.of();
        }
        List<CatalogDataset> matched = new ArrayList<>();
        for (CatalogDataset ds : datasets) {
            if (tableMatchesDataset(st, ds)) {
                matched.add(ds);
            }
        }
        return matched;
    }

    private ProjectionAnalysis analyzeSelect(
        Select select,
        Map<String, List<ProjectedColumn>> outerCtes,
        List<CatalogDataset> datasets,
        Map<CatalogDataset, PolicySnapshot> snapshotsByDataset,
        PolicySnapshot mergedSnapshot
    ) {
        Map<String, List<ProjectedColumn>> localCtes = new LinkedHashMap<>(outerCtes);
        if (select.getWithItemsList() != null) {
            for (WithItem<?> withItem : select.getWithItemsList()) {
                if (withItem.getSelect() == null) {
                    throw new SecurityGuardException("存在生效列脱敏规则时不支持非 SELECT WITH 子句");
                }
                String cteName = trimToNull(stripQuotes(withItem.getAliasName()));
                if (withItem.isRecursive() && cteName != null) {
                    // Pre-register recursive CTE anchor before evaluating recursive branch
                    localCtes.putIfAbsent(cteName.toLowerCase(Locale.ROOT), List.of());
                }
                ProjectionAnalysis cteAnalysis = analyzeSelect(
                    withItem.getSelect(),
                    localCtes,
                    datasets,
                    snapshotsByDataset,
                    mergedSnapshot
                );
                List<ProjectedColumn> cteCols = applyColumnAliasList(
                    cteAnalysis.columns(),
                    withItem.getWithItemList()
                );
                if (cteName != null) {
                    localCtes.put(cteName.toLowerCase(Locale.ROOT), cteCols);
                }
            }
        }

        if (select instanceof ParenthesedSelect ps) {
            if (ps.getSelect() == null) {
                throw new SecurityGuardException("存在生效列脱敏规则时不支持空子查询");
            }
            ProjectionAnalysis inner = analyzeSelect(ps.getSelect(), localCtes, datasets, snapshotsByDataset, mergedSnapshot);
            if (ps.getAlias() != null && ps.getAlias().getAliasColumns() != null && !ps.getAlias().getAliasColumns().isEmpty()) {
                List<ProjectedColumn> renamed = applyAliasColumns(inner.columns(), ps.getAlias().getAliasColumns());
                return new ProjectionAnalysis(renamed, inner.sourceCount());
            }
            return inner;
        }

        if (select instanceof SetOperationList setOp) {
            List<Select> branches = setOp.getSelects();
            if (branches == null || branches.isEmpty()) {
                throw new SecurityGuardException("存在生效列脱敏规则时不支持空的集合查询");
            }
            List<ProjectionAnalysis> analyzedBranches = new ArrayList<>(branches.size());
            for (Select branch : branches) {
                ProjectionAnalysis branchAnalysis = analyzeSelect(
                    branch,
                    localCtes,
                    datasets,
                    snapshotsByDataset,
                    mergedSnapshot
                );
                if (branchAnalysis.columns().stream().anyMatch(ProjectedColumn::wildcard)) {
                    throw new SecurityGuardException("存在生效列脱敏规则时禁止在 UNION/集合查询中使用通配符 *");
                }
                analyzedBranches.add(branchAnalysis);
            }
            int colCount = analyzedBranches.get(0).columns().size();
            for (ProjectionAnalysis ba : analyzedBranches) {
                if (ba.columns().size() != colCount) {
                    throw new SecurityGuardException("集合查询各分支列数不一致，无法验证列脱敏策略");
                }
            }
            List<ProjectedColumn> mergedCols = new ArrayList<>(colCount);
            int maxSources = analyzedBranches.stream().mapToInt(ProjectionAnalysis::sourceCount).max().orElse(1);
            for (int i = 0; i < colCount; i++) {
                ProjectedColumn first = analyzedBranches.get(0).columns().get(i);
                String combinedStrategy = first.maskingStrategy();
                for (int b = 1; b < analyzedBranches.size(); b++) {
                    combinedStrategy = mergeStrategy(combinedStrategy, analyzedBranches.get(b).columns().get(i).maskingStrategy());
                }
                mergedCols.add(new ProjectedColumn(first.outputName(), false, combinedStrategy, Map.of()));
            }
            return new ProjectionAnalysis(mergedCols, maxSources);
        }

        if (!(select instanceof PlainSelect plainSelect)) {
            throw new SecurityGuardException("存在生效列脱敏规则时不支持当前 SELECT 语句类型");
        }

        List<FromSource> sources = new ArrayList<>();
        collectFromSources(
            plainSelect.getFromItem(),
            plainSelect.getJoins(),
            localCtes,
            datasets,
            snapshotsByDataset,
            mergedSnapshot,
            sources
        );

        List<SelectItem<?>> selectItems = plainSelect.getSelectItems();
        if (selectItems == null || selectItems.isEmpty()) {
            throw new SecurityGuardException("存在生效列脱敏规则时缺少可验证的 SELECT 投影列");
        }

        List<ProjectedColumn> projected = new ArrayList<>(selectItems.size());
        for (SelectItem<?> item : selectItems) {
            Expression expr = item.getExpression();
            if (expr instanceof AllColumns allCols) {
                if (allCols.getReplaceExpressions() != null) {
                    for (SelectItem<?> replaceItem : allCols.getReplaceExpressions()) {
                        if (replaceItem != null && replaceItem.getExpression() != null) {
                            rejectMaskedExpression(
                                replaceItem.getExpression(),
                                sources,
                                localCtes,
                                datasets,
                                snapshotsByDataset,
                                mergedSnapshot
                            );
                        }
                    }
                }
                if (allCols instanceof AllTableColumns atc) {
                    FromSource targetSource = findFromSourceByTable(atc.getTable(), sources);
                    if (
                        targetSource != null &&
                        targetSource.projectedColumns() != null &&
                        targetSource.projectedColumns().stream().noneMatch(ProjectedColumn::wildcard)
                    ) {
                        projected.addAll(targetSource.projectedColumns());
                    } else {
                        Map<String, String> wildcardStrategies = targetSource != null
                            ? collectSourceStrategies(targetSource, mergedSnapshot)
                            : mergedSnapshot.maskingStrategies();
                        projected.add(new ProjectedColumn(null, true, null, wildcardStrategies));
                    }
                } else {
                    if (
                        sources.size() == 1 &&
                        sources.get(0).projectedColumns() != null &&
                        sources.get(0).projectedColumns().stream().noneMatch(ProjectedColumn::wildcard)
                    ) {
                        projected.addAll(sources.get(0).projectedColumns());
                    } else {
                        Map<String, String> allWildcardStrategies = new LinkedHashMap<>();
                        if (sources.isEmpty()) {
                            mergeStrategyMap(allWildcardStrategies, mergedSnapshot.maskingStrategies());
                        } else {
                            for (FromSource src : sources) {
                                mergeStrategyMap(allWildcardStrategies, collectSourceStrategies(src, mergedSnapshot));
                            }
                        }
                        projected.add(new ProjectedColumn(null, true, null, allWildcardStrategies));
                    }
                }
            } else if (expr instanceof Column col) {
                String strategy = resolveColumnStrategy(col, sources, mergedSnapshot);
                String outName = item.getAlias() != null ? trimToNull(stripQuotes(item.getAlias().getName())) : null;
                if (outName == null) {
                    outName = stripQuotes(col.getColumnName());
                }
                projected.add(new ProjectedColumn(outName, false, strategy, Map.of()));
            } else if (expr != null) {
                rejectMaskedExpression(expr, sources, localCtes, datasets, snapshotsByDataset, mergedSnapshot);
                String outName = item.getAlias() != null
                    ? trimToNull(stripQuotes(item.getAlias().getName()))
                    : expr.toString();
                projected.add(new ProjectedColumn(outName, false, null, Map.of()));
            }
        }
        return new ProjectionAnalysis(projected, Math.max(1, sources.size()));
    }

    private void collectFromSources(
        @Nullable FromItem fromItem,
        @Nullable List<Join> joins,
        Map<String, List<ProjectedColumn>> localCtes,
        List<CatalogDataset> datasets,
        Map<CatalogDataset, PolicySnapshot> snapshotsByDataset,
        PolicySnapshot mergedSnapshot,
        List<FromSource> out
    ) {
        if (fromItem != null) {
            addFromItem(fromItem, localCtes, datasets, snapshotsByDataset, mergedSnapshot, out);
        }
        if (joins != null) {
            for (Join join : joins) {
                if (join != null && join.getRightItem() != null) {
                    addFromItem(join.getRightItem(), localCtes, datasets, snapshotsByDataset, mergedSnapshot, out);
                }
            }
        }
    }

    private void addFromItem(
        FromItem item,
        Map<String, List<ProjectedColumn>> localCtes,
        List<CatalogDataset> datasets,
        Map<CatalogDataset, PolicySnapshot> snapshotsByDataset,
        PolicySnapshot mergedSnapshot,
        List<FromSource> out
    ) {
        if (item instanceof TableFunction || item instanceof LateralSubSelect) {
            throw new SecurityGuardException("存在生效列脱敏规则时不支持表函数或 LATERAL 子查询");
        }
        if (item instanceof ParenthesedFromItem pfi) {
            collectFromSources(
                pfi.getFromItem(),
                pfi.getJoins(),
                localCtes,
                datasets,
                snapshotsByDataset,
                mergedSnapshot,
                out
            );
            return;
        }
        if (item instanceof ParenthesedSelect ps) {
            if (ps.getSelect() == null) {
                throw new SecurityGuardException("存在生效列脱敏规则时不支持空子查询");
            }
            ProjectionAnalysis sub = analyzeSelect(ps.getSelect(), localCtes, datasets, snapshotsByDataset, mergedSnapshot);
            List<ProjectedColumn> subCols = (ps.getAlias() != null && ps.getAlias().getAliasColumns() != null && !ps.getAlias().getAliasColumns().isEmpty())
                ? applyAliasColumns(sub.columns(), ps.getAlias().getAliasColumns())
                : sub.columns();
            Set<String> aliases = new LinkedHashSet<>();
            if (ps.getAlias() != null && StringUtils.hasText(stripQuotes(ps.getAlias().getName()))) {
                aliases.add(stripQuotes(ps.getAlias().getName()).toLowerCase(Locale.ROOT));
            }
            out.add(new FromSource(aliases, Map.of(), subCols));
            return;
        }
        if (item instanceof Table table) {
            String rawTable = stripQuotes(table.getName());
            String rawSchema = trimToNull(stripQuotes(table.getSchemaName()));
            String rawCatalog = trimToNull(stripQuotes(table.getDatabaseName()));
            Set<String> aliases = new LinkedHashSet<>();
            if (table.getAlias() != null && StringUtils.hasText(stripQuotes(table.getAlias().getName()))) {
                aliases.add(stripQuotes(table.getAlias().getName()).toLowerCase(Locale.ROOT));
            } else if (StringUtils.hasText(rawTable)) {
                aliases.add(rawTable.toLowerCase(Locale.ROOT));
            }
            if (StringUtils.hasText(rawTable)) {
                aliases.add(rawTable.toLowerCase(Locale.ROOT));
            }
            if (rawSchema != null && StringUtils.hasText(rawTable)) {
                aliases.add((rawSchema + "." + rawTable).toLowerCase(Locale.ROOT));
            }
            if (rawCatalog != null && rawSchema != null && StringUtils.hasText(rawTable)) {
                aliases.add((rawCatalog + "." + rawSchema + "." + rawTable).toLowerCase(Locale.ROOT));
            }

            if (rawCatalog == null && rawSchema == null && StringUtils.hasText(rawTable)) {
                List<ProjectedColumn> cteCols = localCtes.get(rawTable.toLowerCase(Locale.ROOT));
                if (cteCols != null) {
                    out.add(new FromSource(aliases, Map.of(), cteCols));
                    return;
                }
            }

            List<CatalogDataset> matched = findMatchingDatasetsForTable(table, datasets);
            Map<String, String> tableStrategies = new LinkedHashMap<>();
            for (CatalogDataset ds : matched) {
                PolicySnapshot snap = snapshotsByDataset.get(ds);
                if (snap != null && !snap.bypassed()) {
                    mergeStrategyMap(tableStrategies, snap.maskingStrategies());
                }
            }
            out.add(new FromSource(aliases, Collections.unmodifiableMap(tableStrategies), null));
            return;
        }
        throw new SecurityGuardException("存在生效列脱敏规则时不支持的 FROM 子句表源类型");
    }

    private void rejectMaskedExpression(
        Expression expr,
        List<FromSource> sources,
        Map<String, List<ProjectedColumn>> localCtes,
        List<CatalogDataset> datasets,
        Map<CatalogDataset, PolicySnapshot> snapshotsByDataset,
        PolicySnapshot mergedSnapshot
    ) {
        expr.accept(
            new ExpressionVisitorAdapter<Void>() {
                @Override
                public <S> Void visit(Column column, S context) {
                    String strategy = resolveColumnStrategy(column, sources, mergedSnapshot);
                    if (strategy != null) {
                        throw new SecurityGuardException(
                            "存在生效列脱敏规则时禁止对脱敏列使用函数或表达式: " + stripQuotes(column.getColumnName())
                        );
                    }
                    return null;
                }

                @Override
                public <S> Void visit(ParenthesedSelect subSelect, S context) {
                    checkSubSelect(subSelect);
                    return null;
                }

                @Override
                public <S> Void visit(Select subSelect, S context) {
                    checkSubSelect(subSelect);
                    return null;
                }

                private void checkSubSelect(@Nullable Select subSelect) {
                    if (subSelect == null) {
                        return;
                    }
                    ProjectionAnalysis sub = analyzeSelect(
                        subSelect,
                        localCtes,
                        datasets,
                        snapshotsByDataset,
                        mergedSnapshot
                    );
                    for (ProjectedColumn pc : sub.columns()) {
                        if (pc.maskingStrategy() != null || (pc.wildcard() && !pc.wildcardStrategies().isEmpty())) {
                            throw new SecurityGuardException("存在生效列脱敏规则时禁止通过子查询表达式引用脱敏列");
                        }
                    }
                }
            },
            null
        );
    }

    @Nullable
    private String resolveColumnStrategy(Column col, List<FromSource> sources, PolicySnapshot mergedSnapshot) {
        String colName = trimToNull(stripQuotes(col.getColumnName()));
        if (colName == null) {
            return null;
        }
        String lowerCol = colName.toLowerCase(Locale.ROOT);
        Table qualifierTable = col.getTable();
        if (qualifierTable != null) {
            FromSource matched = findFromSourceByTable(qualifierTable, sources);
            if (matched != null) {
                return lookupStrategyInSource(matched, lowerCol);
            }
            return lookupStrategyIgnoreCase(mergedSnapshot.maskingStrategies(), lowerCol);
        }

        if (sources.isEmpty()) {
            return lookupStrategyIgnoreCase(mergedSnapshot.maskingStrategies(), lowerCol);
        }
        String resolved = null;
        for (FromSource src : sources) {
            resolved = mergeStrategy(resolved, lookupStrategyInSource(src, lowerCol));
        }
        return resolved;
    }

    @Nullable
    private FromSource findFromSourceByTable(@Nullable Table table, List<FromSource> sources) {
        if (table == null || sources.isEmpty()) {
            return null;
        }
        String fqn = trimToNull(stripQuotes(table.getFullyQualifiedName()));
        String name = trimToNull(stripQuotes(table.getName()));
        String schema = trimToNull(stripQuotes(table.getSchemaName()));
        String qualifiedName = (schema != null && name != null) ? (schema + "." + name) : null;
        for (String candidate : new String[] { fqn, qualifiedName, name }) {
            if (candidate == null) {
                continue;
            }
            String lower = candidate.toLowerCase(Locale.ROOT);
            for (FromSource src : sources) {
                if (src.aliases().contains(lower)) {
                    return src;
                }
            }
        }
        return null;
    }

    @Nullable
    private String lookupStrategyInSource(FromSource src, String lowerCol) {
        if (src.projectedColumns() != null) {
            String found = null;
            boolean concreteMatched = false;
            for (ProjectedColumn pc : src.projectedColumns()) {
                if (!pc.wildcard() && pc.outputName() != null && pc.outputName().equalsIgnoreCase(lowerCol)) {
                    concreteMatched = true;
                    found = mergeStrategy(found, pc.maskingStrategy());
                }
            }
            if (concreteMatched) {
                return found;
            }
            for (ProjectedColumn pc : src.projectedColumns()) {
                if (pc.wildcard()) {
                    found = mergeStrategy(found, lookupStrategyIgnoreCase(pc.wildcardStrategies(), lowerCol));
                }
            }
            return found;
        }
        return lookupStrategyIgnoreCase(src.tableStrategies(), lowerCol);
    }

    private Map<String, String> collectSourceStrategies(@Nullable FromSource src, PolicySnapshot mergedSnapshot) {
        if (src == null) {
            return mergedSnapshot.maskingStrategies();
        }
        if (src.projectedColumns() != null) {
            Map<String, String> out = new LinkedHashMap<>();
            for (ProjectedColumn pc : src.projectedColumns()) {
                if (pc.wildcard()) {
                    mergeStrategyMap(out, pc.wildcardStrategies());
                } else if (pc.outputName() != null && pc.maskingStrategy() != null) {
                    mergeStrategyEntry(out, pc.outputName(), pc.maskingStrategy());
                }
            }
            return out;
        }
        return src.tableStrategies();
    }

    private Map<String, String> bindProjectionStrategies(
        ProjectionAnalysis analysis,
        @Nullable List<String> resultHeaders,
        PolicySnapshot mergedSnapshot
    ) {
        List<ProjectedColumn> projected = analysis.columns();
        boolean hasWildcard = projected.stream().anyMatch(ProjectedColumn::wildcard);
        Map<String, String> bound = new LinkedHashMap<>();

        if (!hasWildcard) {
            if (resultHeaders != null && !resultHeaders.isEmpty()) {
                if (resultHeaders.size() == projected.size()) {
                    for (int i = 0; i < projected.size(); i++) {
                        String strategy = projected.get(i).maskingStrategy();
                        String header = resultHeaders.get(i);
                        if (strategy != null && StringUtils.hasText(header)) {
                            mergeStrategyEntry(bound, header.trim(), strategy);
                        }
                    }
                    return bound;
                }
                Set<Integer> matchedIndices = new HashSet<>();
                for (int i = 0; i < projected.size(); i++) {
                    ProjectedColumn pc = projected.get(i);
                    if (pc.maskingStrategy() == null) {
                        continue;
                    }
                    String outName = pc.outputName();
                    if (i < resultHeaders.size() && headerMatchesProjectedName(resultHeaders.get(i), outName)) {
                        mergeStrategyEntry(bound, resultHeaders.get(i).trim(), pc.maskingStrategy());
                        matchedIndices.add(i);
                    } else {
                        for (int h = 0; h < resultHeaders.size(); h++) {
                            if (matchedIndices.contains(h)) {
                                continue;
                            }
                            if (headerMatchesProjectedName(resultHeaders.get(h), outName)) {
                                mergeStrategyEntry(bound, resultHeaders.get(h).trim(), pc.maskingStrategy());
                                matchedIndices.add(h);
                                break;
                            }
                        }
                    }
                    if (StringUtils.hasText(outName)) {
                        mergeStrategyEntry(bound, outName.trim(), pc.maskingStrategy());
                    }
                }
                return bound;
            }
            for (ProjectedColumn pc : projected) {
                if (pc.maskingStrategy() != null && StringUtils.hasText(pc.outputName())) {
                    mergeStrategyEntry(bound, pc.outputName().trim(), pc.maskingStrategy());
                }
            }
            return bound;
        }

        // Wildcard projection (* or t.*)
        Map<String, String> wildcardBase = new LinkedHashMap<>();
        for (ProjectedColumn pc : projected) {
            if (pc.wildcard()) {
                mergeStrategyMap(wildcardBase, pc.wildcardStrategies());
            } else if (pc.maskingStrategy() != null && StringUtils.hasText(pc.outputName())) {
                mergeStrategyEntry(bound, pc.outputName().trim(), pc.maskingStrategy());
            }
        }
        if (wildcardBase.isEmpty() && bound.isEmpty()) {
            mergeStrategyMap(wildcardBase, mergedSnapshot.maskingStrategies());
        }
        mergeStrategyMap(bound, wildcardBase);

        if (resultHeaders != null && !resultHeaders.isEmpty() && analysis.sourceCount() > 1 && !wildcardBase.isEmpty()) {
            for (String header : resultHeaders) {
                if (!StringUtils.hasText(header)) {
                    continue;
                }
                String trimmedHeader = header.trim();
                for (Map.Entry<String, String> entry : wildcardBase.entrySet()) {
                    if (isDisambiguatedDuplicateHeader(trimmedHeader, entry.getKey())) {
                        mergeStrategyEntry(bound, trimmedHeader, entry.getValue());
                    }
                }
            }
        }
        return bound;
    }

    private List<ProjectedColumn> applyColumnAliasList(
        List<ProjectedColumn> cols,
        @Nullable List<SelectItem<?>> withItemList
    ) {
        if (withItemList == null || withItemList.isEmpty() || cols.stream().anyMatch(ProjectedColumn::wildcard)) {
            return cols;
        }
        List<ProjectedColumn> renamed = new ArrayList<>(cols.size());
        for (int i = 0; i < cols.size(); i++) {
            ProjectedColumn pc = cols.get(i);
            String aliasName = i < withItemList.size() && withItemList.get(i) != null
                ? trimToNull(stripQuotes(withItemList.get(i).toString()))
                : null;
            renamed.add(
                new ProjectedColumn(
                    aliasName != null ? aliasName : pc.outputName(),
                    pc.wildcard(),
                    pc.maskingStrategy(),
                    pc.wildcardStrategies()
                )
            );
        }
        return renamed;
    }

    private List<ProjectedColumn> applyAliasColumns(
        List<ProjectedColumn> cols,
        List<Alias.AliasColumn> aliasColumns
    ) {
        if (aliasColumns.isEmpty() || cols.stream().anyMatch(ProjectedColumn::wildcard)) {
            return cols;
        }
        List<ProjectedColumn> renamed = new ArrayList<>(cols.size());
        for (int i = 0; i < cols.size(); i++) {
            ProjectedColumn pc = cols.get(i);
            String aliasName = i < aliasColumns.size() && aliasColumns.get(i) != null
                ? trimToNull(stripQuotes(aliasColumns.get(i).name))
                : null;
            renamed.add(
                new ProjectedColumn(
                    aliasName != null ? aliasName : pc.outputName(),
                    pc.wildcard(),
                    pc.maskingStrategy(),
                    pc.wildcardStrategies()
                )
            );
        }
        return renamed;
    }

    private boolean headerMatchesProjectedName(@Nullable String header, @Nullable String projectedName) {
        if (!StringUtils.hasText(header) || !StringUtils.hasText(projectedName)) {
            return false;
        }
        String h = header.trim();
        String p = projectedName.trim();
        return h.equalsIgnoreCase(p) || isDisambiguatedDuplicateHeader(h, p);
    }

    private boolean isDisambiguatedDuplicateHeader(String header, String baseColumn) {
        if (header.length() <= baseColumn.length() + 1) {
            return false;
        }
        String prefix = header.substring(0, baseColumn.length());
        if (!prefix.equalsIgnoreCase(baseColumn) || header.charAt(baseColumn.length()) != '_') {
            return false;
        }
        for (int i = baseColumn.length() + 1; i < header.length(); i++) {
            if (!Character.isDigit(header.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    private String lookupStrategyIgnoreCase(Map<String, String> map, String lowerCol) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getKey().trim().toLowerCase(Locale.ROOT).equals(lowerCol)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private void mergeStrategyMap(Map<String, String> target, @Nullable Map<String, String> incoming) {
        if (incoming == null || incoming.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : incoming.entrySet()) {
            if (StringUtils.hasText(entry.getKey()) && StringUtils.hasText(entry.getValue())) {
                mergeStrategyEntry(target, entry.getKey().trim(), entry.getValue().trim());
            }
        }
    }

    private void mergeStrategyEntry(Map<String, String> target, String key, String strategy) {
        String existingKey = null;
        for (String candidate : target.keySet()) {
            if (candidate.equalsIgnoreCase(key)) {
                existingKey = candidate;
                break;
            }
        }
        if (existingKey == null) {
            target.put(key, strategy);
            return;
        }
        String prev = target.get(existingKey);
        String combined = mergeStrategy(prev, strategy);
        if (combined != null) {
            target.put(existingKey, combined);
        }
    }

    @Nullable
    private String mergeStrategy(@Nullable String left, @Nullable String right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left.equalsIgnoreCase(right) ? left : "REDACT";
    }

    private boolean isSameDataset(CatalogDataset left, CatalogDataset right) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        if (left.getId() != null && right.getId() != null) {
            return Objects.equals(left.getId(), right.getId());
        }
        return false;
    }

    private boolean tableMatchesDataset(SchemaTable st, CatalogDataset dataset) {
        if (st == null || dataset == null || !StringUtils.hasText(st.table())) {
            return false;
        }
        String targetTable = trimToNull(dataset.getHiveTable());
        if (targetTable == null) {
            targetTable = trimToNull(dataset.getName());
        }
        if (targetTable == null || !targetTable.equalsIgnoreCase(st.table())) {
            return false;
        }
        String targetCatalog = trimToNull(dataset.getTrinoCatalog());
        if (st.catalog() != null) {
            if (targetCatalog == null || !targetCatalog.equalsIgnoreCase(st.catalog())) {
                return false;
            }
        }
        String targetSchema = trimToNull(dataset.getHiveDatabase());
        if (st.schema() != null) {
            if (targetSchema == null || !targetSchema.equalsIgnoreCase(st.schema())) {
                return false;
            }
        }
        return true;
    }

    private static String stripTrailingSemicolon(String sql) {
        String candidate = sql.trim();
        while (candidate.endsWith(";")) {
            candidate = candidate.substring(0, candidate.length() - 1).trim();
        }
        return candidate;
    }

    private static String trimToNull(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record SchemaTable(@Nullable String catalog, @Nullable String schema, String table) {}

    private record CteTableTarget(Table table, Consumer<FromItem> replace) {}

    private record MultiTableTarget(Table table, Consumer<FromItem> replace, List<String> predicates) {}

    private record ProjectedColumn(
        @Nullable String outputName,
        boolean wildcard,
        @Nullable String maskingStrategy,
        Map<String, String> wildcardStrategies
    ) {}

    private record FromSource(
        Set<String> aliases,
        Map<String, String> tableStrategies,
        @Nullable List<ProjectedColumn> projectedColumns
    ) {}

    private record ProjectionAnalysis(List<ProjectedColumn> columns, int sourceCount) {}
}
