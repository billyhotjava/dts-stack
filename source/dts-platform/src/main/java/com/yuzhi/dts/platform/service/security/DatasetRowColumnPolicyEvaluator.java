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
import java.util.stream.Collectors;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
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
        PolicySnapshot snapshot = evaluate(dataset, null);
        if (snapshot.bypassed()) {
            return new CatalogMaskingService.Context(true, Map.of(), List.of());
        }
        if (!snapshot.maskingStrategies().isEmpty()) {
            return new CatalogMaskingService.Context(false, snapshot.maskingStrategies(), snapshot.maskedColumns());
        }
        if (catalogMaskingService != null) {
            return catalogMaskingService.resolveContext(dataset, headers);
        }
        return new CatalogMaskingService.Context(false, Map.of(), List.of());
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
     * Parse referenced physical tables from SQL (read-only State-Pull) and resolve governed
     * {@link CatalogDataset}s. System/metadata catalog queries return an empty list.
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
            if (st == null || isSystemTable(st.schema(), st.table())) {
                continue;
            }
            lookupDataset(datasetRepository, datasourceId, st.schema(), st.table())
                .filter(ds -> !Boolean.FALSE.equals(ds.getEnabled()))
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
        if (datasourceId != null) {
            List<CatalogDataset> bySource = datasetRepository.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(datasourceId, table);
            if (bySource != null && !bySource.isEmpty()) {
                if (schema != null) {
                    Optional<CatalogDataset> schemaMatch = bySource
                        .stream()
                        .filter(ds -> ds.getHiveDatabase() != null && ds.getHiveDatabase().trim().equalsIgnoreCase(schema))
                        .findFirst();
                    if (schemaMatch.isPresent()) {
                        return schemaMatch;
                    }
                } else if (bySource.size() == 1) {
                    return Optional.of(bySource.get(0));
                }
            }
        }
        if (schema != null) {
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
        if (parts.isEmpty()) {
            return null;
        }
        if (parts.size() == 1) {
            return new SchemaTable(defaultSchema, parts.get(0));
        }
        String table = parts.get(parts.size() - 1);
        String schema = parts.get(parts.size() - 2);
        return new SchemaTable(schema, table);
    }

    private boolean isSystemTable(@Nullable String schema, String table) {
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

    private record SchemaTable(@Nullable String schema, String table) {}
}
