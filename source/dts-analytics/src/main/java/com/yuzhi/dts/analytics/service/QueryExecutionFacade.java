package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.service.analysis.AnalysisForbiddenException;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
public class QueryExecutionFacade {
    private static final Logger log = LoggerFactory.getLogger(QueryExecutionFacade.class);
    private static final int MAX_SQL_LENGTH = 100_000;
    private static final int DEFAULT_NATIVE_AUTOFIX_RETRIES = 1;
    private static final Pattern TEMPLATE_TAG_PATTERN = Pattern.compile("\\{\\{\\s*[^}]+\\s*\\}\\}|\\$\\{\\s*[^}]+\\s*\\}");
    private static final Pattern BROKEN_COMMA_BEFORE_CLAUSE_PATTERN =
            Pattern.compile(
                    ",\\s*(from|where|group\\s+by|order\\s+by|having|limit|offset|union|join)\\b",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern DUPLICATE_COMMA_PATTERN = Pattern.compile(",\\s*,+");
    private static final Pattern COMMA_BEFORE_CLOSE_PAREN_PATTERN = Pattern.compile(",\\s*\\)");
    private static final Pattern TRAILING_SQL_DELIMITER_PATTERN = Pattern.compile("\\s*[;；]+\\s*$");
    private static final Pattern TRAILING_COMMA_PATTERN = Pattern.compile(",\\s*$");
    private static final Set<String> FROM_CLAUSE_TERMINATORS = Set.of(
            "WHERE",
            "GROUP",
            "HAVING",
            "WINDOW",
            "ORDER",
            "LIMIT",
            "OFFSET",
            "FETCH",
            "FOR",
            "UNION",
            "INTERSECT",
            "EXCEPT",
            "INTO",
            "SET",
            "VALUES",
            "SELECT",
            "QUALIFY",
            "CLUSTER",
            "DISTRIBUTE",
            "SORT");
    private static final Set<String> SET_OPERATORS = Set.of("UNION", "INTERSECT", "EXCEPT");
    private static final Set<String> SYSTEM_SCHEMAS = Set.of(
            "information_schema",
            "pg_catalog",
            "pg_toast",
            "pg_temp",
            "sys",
            "mysql",
            "performance_schema",
            "system");
    private static final Set<String> FUNCTION_FROM_KEYWORDS = Set.of(
            "extract",
            "substring",
            "trim",
            "overlay",
            "position");
    private static final List<String> DANGEROUS_SQL_KEYWORDS = List.of(
            " insert ",
            " update ",
            " delete ",
            " drop ",
            " truncate ",
            " alter ",
            " create ",
            " merge ",
            " grant ",
            " revoke ",
            " call ",
            " execute ");

    private final DatasetQueryService datasetQueryService;
    private final MbqlToSqlService mbqlToSqlService;
    private final NativeQueryTemplateService nativeQueryTemplateService;
    private final ScreenComplianceService screenComplianceService;
    private final PlatformPermissionClient platformPermissionClient;
    private final AnalyticsDatabaseRepository databaseRepository;
    private final boolean platformSourceEnabled;

    @FunctionalInterface
    public interface ExecutionAttemptListener {
        void onAttempt(ExecutionAttempt attempt);
    }

    public QueryExecutionFacade(
            DatasetQueryService datasetQueryService,
            MbqlToSqlService mbqlToSqlService,
            NativeQueryTemplateService nativeQueryTemplateService,
            ScreenComplianceService screenComplianceService) {
        this(
                datasetQueryService,
                mbqlToSqlService,
                nativeQueryTemplateService,
                screenComplianceService,
                null,
                null,
                false);
    }

    @Autowired
    public QueryExecutionFacade(
            DatasetQueryService datasetQueryService,
            MbqlToSqlService mbqlToSqlService,
            NativeQueryTemplateService nativeQueryTemplateService,
            ScreenComplianceService screenComplianceService,
            @Nullable PlatformPermissionClient platformPermissionClient,
            @Nullable AnalyticsDatabaseRepository databaseRepository,
            @Value("${dts.analytics.screen-permission.platform-source-enabled:true}") boolean platformSourceEnabled) {
        this.datasetQueryService = datasetQueryService;
        this.mbqlToSqlService = mbqlToSqlService;
        this.nativeQueryTemplateService = nativeQueryTemplateService;
        this.screenComplianceService = screenComplianceService;
        this.platformPermissionClient = platformPermissionClient;
        this.databaseRepository = databaseRepository;
        this.platformSourceEnabled = platformSourceEnabled;
    }

    public PreparedQuery prepare(
            JsonNode datasetQuery,
            JsonNode requestBody,
            JsonNode mbqlOverride,
            DatasetQueryService.DatasetConstraints constraints) {
        if (datasetQuery == null || !datasetQuery.isObject()) {
            throw new IllegalArgumentException("Invalid saved dataset_query");
        }

        DatasetQueryService.DatasetConstraints safeConstraints =
                constraints == null ? DatasetQueryService.DatasetConstraints.defaults() : constraints;

        String type = datasetQuery.path("type").asText(null);
        if (type == null || type.isBlank()) {
            if (datasetQuery.has("native")) {
                type = "native";
            } else if (datasetQuery.has("query")) {
                type = "query";
            }
        }
        long databaseId = datasetQuery.path("database").asLong(0);
        if (databaseId <= 0) {
            throw new IllegalArgumentException("dataset_query.database is required");
        }

        if ("native".equalsIgnoreCase(type)) {
            String sql = datasetQuery.path("native").path("query").asText(null);
            if (sql == null || sql.isBlank()) {
                throw new IllegalArgumentException("dataset_query.native.query is required");
            }

            List<Object> bindings = List.of();
            JsonNode parametersNode = requestBody == null ? null : requestBody.get("parameters");
            if (parametersNode != null && !parametersNode.isNull() && !parametersNode.isMissingNode()) {
                nativeQueryTemplateService.validateParameterWhitelist(sql, parametersNode);
                if (sql.contains("{{") || sql.contains("${")) {
                    NativeQueryTemplateService.RenderedQuery rendered =
                            nativeQueryTemplateService.render(sql, parametersNode);
                    sql = rendered.sql();
                    bindings = rendered.bindings();
                }
            }
            if (hasUnresolvedTemplateTag(sql)) {
                throw new IllegalArgumentException("Missing required SQL template parameters");
            }
            validateNativeSql(sql);
            return new PreparedQuery(databaseId, "native", sql, bindings, null, safeConstraints);
        }

        if ("query".equalsIgnoreCase(type)) {
            JsonNode mbql = mbqlOverride != null ? mbqlOverride : datasetQuery.get("query");
            MbqlToSqlService.TranslationResult translated =
                    mbqlToSqlService.translateSelect(databaseId, mbql, safeConstraints);
            return new PreparedQuery(
                    databaseId,
                    "query",
                    translated.sql(),
                    translated.bindings(),
                    mbql,
                    safeConstraints);
        }

        throw new IllegalArgumentException("Only native and query (MBQL) queries are supported");
    }

    private static void validateNativeSql(String sql) {
        NativeSqlSafety safety = checkNativeSqlSafety(sql);
        String normalized = safety.normalizedSql();
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("SQL is empty after normalization");
        }
        if (safety.tooLong()) {
            throw new IllegalArgumentException("SQL is too long");
        }
        if (!safety.readOnlySql()) {
            throw new IllegalArgumentException("Only SELECT/WITH read-only SQL is allowed");
        }
        if (safety.multipleStatements()) {
            throw new IllegalArgumentException("Multiple SQL statements are not allowed");
        }
        if (safety.dangerousKeywordMatched()) {
            throw new IllegalArgumentException("Dangerous SQL statement is blocked");
        }
    }

    static NativeSqlSafety checkNativeSqlSafety(String sql) {
        String normalized = normalizeSql(sql);
        if (normalized.isBlank()) {
            return new NativeSqlSafety(normalized, false, false, false, false);
        }
        if (normalized.length() > MAX_SQL_LENGTH) {
            return new NativeSqlSafety(normalized, true, false, false, false);
        }
        if (!isReadOnlySql(normalized)) {
            return new NativeSqlSafety(normalized, false, false, false, false);
        }
        if (hasMultipleStatements(normalized)) {
            return new NativeSqlSafety(normalized, false, true, true, false);
        }
        for (String keyword : DANGEROUS_SQL_KEYWORDS) {
            if (normalized.contains(keyword)) {
                return new NativeSqlSafety(normalized, false, true, false, true);
            }
        }
        return new NativeSqlSafety(normalized, false, true, false, false);
    }

    private static String normalizeSql(String sql) {
        String normalized = stripSqlLiteralsAndComments(sql).trim().toLowerCase(Locale.ROOT);
        // Normalize whitespace and keep boundary spaces for safer keyword contains checks.
        normalized = normalized.replaceAll("\\s+", " ");
        return " " + normalized + " ";
    }

    /**
     * Remove SQL comments and string/identifier literals before security keyword checks.
     * This avoids false positives such as "drop" inside a text literal.
     */
    private static String stripSqlLiteralsAndComments(String sql) {
        String text = sql == null ? "" : sql;
        StringBuilder out = new StringBuilder(text.length());
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;

        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            char next = i + 1 < text.length() ? text.charAt(i + 1) : '\0';

            if (inLineComment) {
                if (ch == '\n' || ch == '\r') {
                    inLineComment = false;
                    out.append(' ');
                }
                continue;
            }
            if (inBlockComment) {
                if (ch == '*' && next == '/') {
                    inBlockComment = false;
                    i += 1;
                    out.append(' ');
                }
                continue;
            }
            if (inSingleQuote) {
                if (ch == '\'' && next == '\'') {
                    i += 1;
                    continue;
                }
                if (ch == '\'') {
                    inSingleQuote = false;
                    out.append(' ');
                }
                continue;
            }
            if (inDoubleQuote) {
                if (ch == '"' && next == '"') {
                    i += 1;
                    continue;
                }
                if (ch == '"') {
                    inDoubleQuote = false;
                    out.append(' ');
                }
                continue;
            }

            if (ch == '-' && next == '-') {
                inLineComment = true;
                i += 1;
                out.append(' ');
                continue;
            }
            if (ch == '/' && next == '*') {
                inBlockComment = true;
                i += 1;
                out.append(' ');
                continue;
            }
            if (ch == '\'') {
                inSingleQuote = true;
                out.append(' ');
                continue;
            }
            if (ch == '"') {
                inDoubleQuote = true;
                out.append(' ');
                continue;
            }
            out.append(ch);
        }
        return out.toString();
    }

    private static boolean isReadOnlySql(String normalized) {
        // normalized has boundary spaces from normalizeSql.
        return normalized.startsWith(" select ") || normalized.startsWith(" with ");
    }

    private static boolean hasMultipleStatements(String normalized) {
        // Allow at most one trailing semicolon.
        int first = normalized.indexOf(';');
        if (first < 0) {
            return false;
        }
        int last = normalized.lastIndexOf(';');
        if (first != last) {
            return true;
        }
        String tail = normalized.substring(first + 1).trim();
        return !tail.isEmpty();
    }

    private static boolean hasUnresolvedTemplateTag(String sql) {
        if (sql == null || sql.isBlank()) {
            return false;
        }
        return TEMPLATE_TAG_PATTERN.matcher(sql).find();
    }

    public DatasetQueryService.DatasetResult executeRaw(PreparedQuery prepared) throws SQLException {
        return datasetQueryService.runNative(
                prepared.databaseId(), prepared.sql(), prepared.constraints(), prepared.bindings());
    }

    public DatasetQueryService.DatasetResult executeWithCompliance(PreparedQuery prepared) throws SQLException {
        int retries = prepared != null && "native".equalsIgnoreCase(prepared.type()) ? DEFAULT_NATIVE_AUTOFIX_RETRIES : 0;
        return executeWithCompliance(prepared, retries, null);
    }

    public DatasetQueryService.DatasetResult executeWithCompliance(
            PreparedQuery prepared, @Nullable PolicyContext policyContext) throws SQLException {
        PreparedQuery effective = prepared == null ? null : prepared.withPolicyContext(policyContext);
        return executeWithCompliance(effective);
    }

    public DatasetQueryService.DatasetResult executeWithCompliance(
            PreparedQuery prepared, ExecutionAttemptListener listener) throws SQLException {
        int retries = prepared != null && "native".equalsIgnoreCase(prepared.type()) ? DEFAULT_NATIVE_AUTOFIX_RETRIES : 0;
        return executeWithCompliance(prepared, retries, listener);
    }

    public ExecutionOutcome executeWithComplianceOutcome(PreparedQuery prepared) throws SQLException {
        List<ExecutionAttempt> attempts = new ArrayList<>();
        DatasetQueryService.DatasetResult result = executeWithCompliance(prepared, attempts::add);
        return new ExecutionOutcome(result, List.copyOf(attempts));
    }

    DatasetQueryService.DatasetResult executeWithCompliance(PreparedQuery prepared, int maxAutoFixRetries)
            throws SQLException {
        return executeWithCompliance(prepared, maxAutoFixRetries, null);
    }

    DatasetQueryService.DatasetResult executeWithCompliance(
            PreparedQuery prepared, int maxAutoFixRetries, ExecutionAttemptListener listener)
            throws SQLException {
        if (prepared == null) {
            throw new IllegalArgumentException("prepared query is required");
        }
        PolicyContext effectivePolicyContext = resolvePolicyContext(prepared);
        PlatformPermissionClient.SourcePolicy sourcePolicy = resolveSourcePolicy(prepared, effectivePolicyContext);
        boolean shouldWrapRowPredicates = sourcePolicy != null
                && sourcePolicy.authorized()
                && !sourcePolicy.bypassed()
                && sourcePolicy.applyRls()
                && !sourcePolicy.predicates().isEmpty()
                && (effectivePolicyContext == null || !effectivePolicyContext.predicatesAlreadyApplied());

        int retries = Math.max(0, maxAutoFixRetries);
        PreparedQuery current = prepared;
        SQLException lastError = null;
        ExecutionAttemptListener safeListener = listener == null ? attempt -> {} : listener;
        boolean currentFromAutoFix = false;

        for (int attempt = 0; attempt <= retries; attempt++) {
            long attemptStartedNanos = System.nanoTime();
            PreparedQuery executable = shouldWrapRowPredicates
                    ? withRowPredicates(current, sourcePolicy.predicates())
                    : current;
            try {
                DatasetQueryService.DatasetResult rawResult = executeRaw(executable);
                DatasetQueryService.DatasetResult result = screenComplianceService == null
                        ? rawResult
                        : screenComplianceService.applyMasking(rawResult, sourcePolicy);
                safeListener.onAttempt(new ExecutionAttempt(
                        attempt + 1,
                        executable.sql(),
                        true,
                        currentFromAutoFix,
                        null,
                        null,
                        null,
                        false,
                        (System.nanoTime() - attemptStartedNanos) / 1_000_000));
                return result;
            } catch (SQLException ex) {
                lastError = ex;
                String errorMessage = rootCauseMessage(ex);
                String errorCategory = classifySqlErrorCategory(errorMessage);
                if (attempt >= retries) {
                    safeListener.onAttempt(new ExecutionAttempt(
                            attempt + 1,
                            executable.sql(),
                            false,
                            currentFromAutoFix,
                            errorCategory,
                            errorMessage,
                            null,
                            false,
                            (System.nanoTime() - attemptStartedNanos) / 1_000_000));
                    throw ex;
                }
                PreparedQuery rewritten = tryAutoFixRetry(current, ex);
                String rewrittenSqlForAttempt = rewritten == null
                        ? null
                        : (shouldWrapRowPredicates ? applyRowPredicates(rewritten.sql(), sourcePolicy.predicates()) : rewritten.sql());
                safeListener.onAttempt(new ExecutionAttempt(
                        attempt + 1,
                        executable.sql(),
                        false,
                        currentFromAutoFix,
                        errorCategory,
                        errorMessage,
                        rewrittenSqlForAttempt,
                        rewritten != null,
                        (System.nanoTime() - attemptStartedNanos) / 1_000_000));
                if (rewritten == null) {
                    throw ex;
                }
                log.warn(
                        "[analytics] auto-fix retry {}/{} on db={}, reason={}, sql={}",
                        attempt + 1,
                        retries,
                        current.databaseId(),
                        rootCauseMessage(ex),
                        current.sql());
                current = rewritten;
                currentFromAutoFix = true;
            }
        }

        if (lastError != null) {
            throw lastError;
        }
        throw new SQLException("Query execution failed");
    }

    public boolean isPlatformSourceEnabled() {
        return platformSourceEnabled;
    }

    public PlatformPermissionClient.SourcePolicy resolveLiveSourcePolicy(PreparedQuery prepared) {
        if (prepared == null) {
            throw new IllegalArgumentException("prepared query is required");
        }
        PolicyContext effectivePolicyContext = resolvePolicyContext(prepared);
        return resolveSourcePolicy(prepared, effectivePolicyContext);
    }

    public static String sourcePolicyDigest(@Nullable PlatformPermissionClient.SourcePolicy policy) {
        if (policy == null) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(policy.authorized()).append('|')
                .append(policy.status() == null ? "" : policy.status()).append('|')
                .append(policy.bypassed()).append('|')
                .append(policy.applyRls()).append('|')
                .append(String.join(";", policy.predicates())).append('|')
                .append(String.join(",", policy.maskedColumns())).append('|');
        TreeMap<String, String> sortedStrategies = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        sortedStrategies.putAll(policy.maskingStrategies());
        for (Map.Entry<String, String> entry : sortedStrategies.entrySet()) {
            sb.append(entry.getKey()).append('=').append(entry.getValue()).append(',');
        }
        return sb.toString();
    }

    public DatasetQueryService.DatasetResult applyCompliance(DatasetQueryService.DatasetResult result) {
        return screenComplianceService.applyMasking(result);
    }

    public static String applyRowPredicates(String sql, List<String> predicates) {
        if (sql == null || sql.isBlank() || predicates == null || predicates.isEmpty()) {
            return sql;
        }
        List<String> safePredicates = new ArrayList<>();
        for (String predicate : predicates) {
            String safe = sanitizePredicate(predicate);
            if (safe != null) {
                safePredicates.add("(" + safe + ")");
            }
        }
        if (safePredicates.isEmpty()) {
            return sql;
        }
        List<SqlToken> tokens = tokenizeSql(sql);
        int lastIdx = tokens.size() - 1;
        while (lastIdx >= 0 && tokens.get(lastIdx).kind() == TokenKind.SEMICOLON) {
            lastIdx--;
        }
        if (lastIdx < 0) {
            return sql;
        }
        List<SqlToken> activeTokens = tokens.subList(0, lastIdx + 1);
        String cleaned = sql.substring(0, activeTokens.get(lastIdx).end()).trim();
        if (cleaned.isBlank() || !isReadOnlySql(normalizeSql(cleaned))) {
            return sql;
        }

        String predicateSql = String.join(" AND ", safePredicates);
        String directInjected = tryInjectWhereIntoSimpleSelect(cleaned, activeTokens, predicateSql);
        if (directInjected != null) {
            return directInjected;
        }
        return "SELECT * FROM (" + cleaned + "\n) _dts_rls WHERE " + predicateSql;
    }

    private static String tryInjectWhereIntoSimpleSelect(
            String cleaned, List<SqlToken> tokens, String predicateSql) {
        List<SqlToken> topTokens = new ArrayList<>();
        for (SqlToken token : tokens) {
            if (token.depth() == 0 && token.kind() != TokenKind.SEMICOLON) {
                topTokens.add(token);
            }
        }
        if (topTokens.isEmpty() || topTokens.get(0).kind() != TokenKind.WORD
                || !"SELECT".equals(topTokens.get(0).upper())) {
            return null;
        }

        int fromIdx = -1;
        int whereIdx = -1;
        int postWhereIdx = -1;

        for (int i = 1; i < topTokens.size(); i++) {
            SqlToken token = topTokens.get(i);
            if (token.kind() != TokenKind.WORD) {
                continue;
            }
            String upper = token.upper();
            if (SET_OPERATORS.contains(upper)) {
                return null;
            }
            if (fromIdx < 0) {
                if ("FROM".equals(upper)) {
                    fromIdx = i;
                }
                continue;
            }
            if (whereIdx < 0 && "WHERE".equals(upper)) {
                whereIdx = i;
                continue;
            }
            if (postWhereIdx < 0 && isPostWhereClauseStart(topTokens, i)) {
                postWhereIdx = i;
            }
        }

        if (fromIdx < 0) {
            return null;
        }

        int insertPos = postWhereIdx >= 0 ? topTokens.get(postWhereIdx).start() : cleaned.length();
        if (whereIdx >= 0) {
            if (postWhereIdx >= 0 && whereIdx > postWhereIdx) {
                return null;
            }
            SqlToken whereToken = topTokens.get(whereIdx);
            String beforeWhere = cleaned.substring(0, whereToken.start()).trim();
            String existingCondition = cleaned.substring(whereToken.end(), insertPos).trim();
            if (existingCondition.isEmpty()) {
                return null;
            }
            String suffix = cleaned.substring(insertPos).trim();
            return beforeWhere + " WHERE (" + existingCondition + ") AND " + predicateSql
                    + (suffix.isEmpty() ? "" : " " + suffix);
        }

        String prefix = cleaned.substring(0, insertPos).trim();
        String suffix = cleaned.substring(insertPos).trim();
        return prefix + " WHERE " + predicateSql + (suffix.isEmpty() ? "" : " " + suffix);
    }

    private static boolean isPostWhereClauseStart(List<SqlToken> topTokens, int index) {
        String upper = topTokens.get(index).upper();
        if ("HAVING".equals(upper)
                || "WINDOW".equals(upper)
                || "LIMIT".equals(upper)
                || "OFFSET".equals(upper)
                || "FETCH".equals(upper)
                || "FOR".equals(upper)
                || "QUALIFY".equals(upper)) {
            return true;
        }
        if (("GROUP".equals(upper) || "ORDER".equals(upper)) && index + 1 < topTokens.size()) {
            SqlToken next = topTokens.get(index + 1);
            return next.kind() == TokenKind.WORD && "BY".equals(next.upper());
        }
        return false;
    }

    private PreparedQuery withRowPredicates(PreparedQuery query, List<String> predicates) {
        if (predicates != null) {
            for (String predicate : predicates) {
                if (hasText(predicate) && sanitizePredicate(predicate) == null) {
                    throw new AnalysisForbiddenException("Unsafe RLS predicate rejected");
                }
            }
        }
        String rewritten = applyRowPredicates(query.sql(), predicates);
        if (rewritten.equals(query.sql())) {
            return query;
        }
        return new PreparedQuery(
                query.databaseId(),
                query.type(),
                rewritten,
                query.bindings(),
                query.mbql(),
                query.constraints(),
                query.policyContext());
    }

    private PolicyContext resolvePolicyContext(PreparedQuery prepared) {
        PolicyContext existing = prepared.policyContext();
        HttpServletRequest request = currentHttpRequest();
        if (existing != null) {
            if (hasText(existing.username()) || request == null) {
                return existing;
            }
            String reqUser = trimToNull(request.getHeader("X-DTS-User"));
            if (reqUser == null) {
                return existing;
            }
            PlatformContext platform = PlatformContext.from(request);
            return new PolicyContext(
                    reqUser,
                    hasText(existing.roles()) ? existing.roles() : platform.roles(),
                    hasText(existing.deptCode()) ? existing.deptCode() : platform.dept(),
                    hasText(existing.userClassification()) ? existing.userClassification() : platform.classification(),
                    existing.explicitDatasetId(),
                    existing.assetClassification(),
                    existing.preResolvedPolicy(),
                    existing.predicatesAlreadyApplied());
        }
        if (request == null) {
            return null;
        }
        String reqUser = trimToNull(request.getHeader("X-DTS-User"));
        if (reqUser == null) {
            return null;
        }
        PlatformContext platform = PlatformContext.from(request);
        return new PolicyContext(reqUser, platform.roles(), platform.dept(), platform.classification());
    }

    private PlatformPermissionClient.SourcePolicy resolveSourcePolicy(
            PreparedQuery prepared, @Nullable PolicyContext ctx) {
        if (ctx != null && ctx.preResolvedPolicy() != null) {
            PlatformPermissionClient.SourcePolicy pre = ctx.preResolvedPolicy();
            if ("DENIED".equals(pre.status()) || (platformSourceEnabled && !pre.authorized())) {
                throw new AnalysisForbiddenException(
                        "Access denied by platform dataset policy (status=" + pre.status() + ")");
            }
            return pre;
        }
        if (!platformSourceEnabled) {
            return null;
        }
        if (platformPermissionClient == null) {
            throw new AnalysisForbiddenException("Platform dataset policy client is unavailable");
        }
        if (ctx == null || !hasText(ctx.username())) {
            throw new AnalysisForbiddenException(
                    "Authenticated platform user is required for dataset policy evaluation");
        }

        if (hasText(ctx.explicitDatasetId())) {
            PlatformPermissionClient.SourcePolicy policy = platformPermissionClient.sourceReadPolicy(
                    ctx.username(),
                    ctx.roles(),
                    ctx.deptCode(),
                    ctx.userClassification(),
                    ctx.explicitDatasetId().trim(),
                    ctx.assetClassification());
            if (policy == null || !policy.authorized()) {
                throw new AnalysisForbiddenException(
                        "Access denied by platform dataset policy for "
                                + ctx.explicitDatasetId().trim()
                                + " (status=" + (policy == null ? "NULL" : policy.status()) + ")");
            }
            return policy;
        }

        List<TableRef> tableRefs = extractPhysicalTables(prepared.sql());
        if (tableRefs.isEmpty()) {
            return null;
        }

        UUID platformSourceId = resolvePlatformSourceId(prepared.databaseId());
        List<PlatformPermissionClient.SourcePolicy> authorizedPolicies = new ArrayList<>();
        for (TableRef ref : tableRefs) {
            PlatformPermissionClient.SourcePolicy policy = pullPolicyForTable(ctx, platformSourceId, ref);
            if (policy == null || !policy.authorized()) {
                throw new AnalysisForbiddenException(
                        "Access denied by platform dataset policy for table "
                                + ref.table()
                                + " (status=" + (policy == null ? "NULL" : policy.status()) + ")");
            }
            authorizedPolicies.add(policy);
        }

        if (authorizedPolicies.size() == 1) {
            return authorizedPolicies.get(0);
        }
        return mergePolicies(authorizedPolicies);
    }

    private PlatformPermissionClient.SourcePolicy pullPolicyForTable(
            PolicyContext ctx, @Nullable UUID platformSourceId, TableRef ref) {
        if (platformSourceId != null && hasText(ref.schema())) {
            String canonicalKey = "source:" + platformSourceId
                    + "/schema:" + normalizeAssetSegment(ref.schema())
                    + "/table:" + normalizeAssetSegment(ref.table());
            PlatformPermissionClient.SourcePolicy policy = platformPermissionClient.sourceReadPolicy(
                    ctx.username(),
                    ctx.roles(),
                    ctx.deptCode(),
                    ctx.userClassification(),
                    canonicalKey,
                    ctx.assetClassification());
            if (policy != null && !"NOT_RESOLVED".equals(policy.status())) {
                return policy;
            }
        }
        return platformPermissionClient.sourceReadPolicy(
                ctx.username(),
                ctx.roles(),
                ctx.deptCode(),
                ctx.userClassification(),
                ref.table(),
                ctx.assetClassification());
    }

    private static PlatformPermissionClient.SourcePolicy mergePolicies(
            List<PlatformPermissionClient.SourcePolicy> policies) {
        boolean allBypassed = true;
        boolean applyRls = false;
        Set<String> predicates = new LinkedHashSet<>();
        Set<String> maskedColumns = new LinkedHashSet<>();
        Map<String, String> maskingStrategies = new LinkedHashMap<>();

        for (PlatformPermissionClient.SourcePolicy policy : policies) {
            if (policy == null || !policy.authorized()) {
                continue;
            }
            if (!policy.bypassed()) {
                allBypassed = false;
                if (policy.applyRls()) {
                    applyRls = true;
                    predicates.addAll(policy.predicates());
                }
                maskedColumns.addAll(policy.maskedColumns());
                maskingStrategies.putAll(policy.maskingStrategies());
            }
        }
        return new PlatformPermissionClient.SourcePolicy(
                true,
                applyRls,
                List.copyOf(predicates),
                List.copyOf(maskedColumns),
                Collections.unmodifiableMap(maskingStrategies),
                allBypassed,
                "platform-merged",
                "READY");
    }

    private UUID resolvePlatformSourceId(long databaseId) {
        if (databaseRepository == null || databaseId <= 0) {
            return null;
        }
        try {
            return databaseRepository.findById(databaseId)
                    .map(AnalyticsDatabase::getPlatformDataSourceId)
                    .orElse(null);
        } catch (RuntimeException ex) {
            log.debug("Failed to resolve platformDataSourceId for database {}: {}", databaseId, ex.getMessage());
            return null;
        }
    }

    private static HttpServletRequest currentHttpRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest();
        }
        return null;
    }

    static List<TableRef> extractPhysicalTables(String sql) {
        if (sql == null || sql.isBlank()) {
            return List.of();
        }
        List<SqlToken> tokens = tokenizeSql(sql);
        if (tokens.isEmpty()) {
            return List.of();
        }
        Set<String> cteNames = extractCteNames(tokens);
        Set<TableRef> tables = new LinkedHashSet<>();
        Deque<Boolean> funcFromStack = new ArrayDeque<>();
        Deque<Integer> fromClauseDepths = new ArrayDeque<>();

        int i = 0;
        while (i < tokens.size()) {
            SqlToken token = tokens.get(i);
            switch (token.kind()) {
                case LPAREN -> {
                    boolean isFuncFrom = i > 0
                            && tokens.get(i - 1).kind() == TokenKind.WORD
                            && FUNCTION_FROM_KEYWORDS.contains(tokens.get(i - 1).text().toLowerCase(Locale.ROOT));
                    funcFromStack.push(isFuncFrom);
                    i++;
                }
                case RPAREN -> {
                    while (!fromClauseDepths.isEmpty() && fromClauseDepths.peek() > token.depth()) {
                        fromClauseDepths.pop();
                    }
                    if (!funcFromStack.isEmpty()) {
                        funcFromStack.pop();
                    }
                    i++;
                }
                case SEMICOLON -> {
                    fromClauseDepths.clear();
                    i++;
                }
                case COMMA -> {
                    if (!fromClauseDepths.isEmpty() && fromClauseDepths.peek() == token.depth()) {
                        i = consumeTableFactor(tokens, i + 1, cteNames, tables, funcFromStack, fromClauseDepths);
                    } else {
                        i++;
                    }
                }
                case WORD -> {
                    String upper = token.upper();
                    if ("FROM".equals(upper)) {
                        if (!funcFromStack.isEmpty() && Boolean.TRUE.equals(funcFromStack.peek())) {
                            i++;
                        } else {
                            if (fromClauseDepths.isEmpty() || fromClauseDepths.peek() != token.depth()) {
                                fromClauseDepths.push(token.depth());
                            }
                            i = consumeTableFactor(tokens, i + 1, cteNames, tables, funcFromStack, fromClauseDepths);
                        }
                    } else if ("JOIN".equals(upper) || "STRAIGHT_JOIN".equals(upper)) {
                        i = consumeTableFactor(tokens, i + 1, cteNames, tables, funcFromStack, fromClauseDepths);
                    } else if (FROM_CLAUSE_TERMINATORS.contains(upper)) {
                        while (!fromClauseDepths.isEmpty() && fromClauseDepths.peek() == token.depth()) {
                            fromClauseDepths.pop();
                        }
                        i++;
                    } else {
                        i++;
                    }
                }
                default -> i++;
            }
        }
        return List.copyOf(tables);
    }

    private static int consumeTableFactor(
            List<SqlToken> tokens,
            int index,
            Set<String> cteNames,
            Set<TableRef> tables,
            Deque<Boolean> funcFromStack,
            Deque<Integer> fromClauseDepths) {
        int i = index;
        while (i < tokens.size()
                && tokens.get(i).kind() == TokenKind.WORD
                && ("ONLY".equals(tokens.get(i).upper()) || "LATERAL".equals(tokens.get(i).upper()))) {
            i++;
        }
        if (i >= tokens.size()) {
            return i;
        }
        SqlToken current = tokens.get(i);
        if (current.kind() == TokenKind.LPAREN) {
            funcFromStack.push(false);
            int innerIdx = i + 1;
            if (innerIdx < tokens.size()) {
                SqlToken inner = tokens.get(innerIdx);
                boolean isSubquery = inner.kind() == TokenKind.WORD
                        && ("SELECT".equals(inner.upper())
                                || "WITH".equals(inner.upper())
                                || "VALUES".equals(inner.upper()));
                if (!isSubquery) {
                    int innerDepth = current.depth() + 1;
                    if (fromClauseDepths.isEmpty() || fromClauseDepths.peek() != innerDepth) {
                        fromClauseDepths.push(innerDepth);
                    }
                    return consumeTableFactor(tokens, innerIdx, cteNames, tables, funcFromStack, fromClauseDepths);
                }
            }
            return innerIdx;
        }
        if (!isIdentifierToken(current)) {
            return i;
        }

        List<String> parts = new ArrayList<>(3);
        parts.add(current.text());
        int cursor = i + 1;
        while (cursor + 1 < tokens.size()
                && tokens.get(cursor).kind() == TokenKind.DOT
                && isIdentifierToken(tokens.get(cursor + 1))) {
            parts.add(tokens.get(cursor + 1).text());
            cursor += 2;
        }

        // Table-valued function call like unnest(...), generate_series(...), TABLE(...)
        if (cursor < tokens.size() && tokens.get(cursor).kind() == TokenKind.LPAREN) {
            return cursor;
        }

        TableRef ref = buildTableRef(parts);
        if (ref != null
                && !(ref.schema() == null && cteNames.contains(ref.table().toLowerCase(Locale.ROOT)))
                && !isSystemTable(ref.schema(), ref.table())) {
            tables.add(ref);
        }
        return cursor;
    }

    private static Set<String> extractCteNames(List<SqlToken> tokens) {
        Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < tokens.size(); i++) {
            SqlToken token = tokens.get(i);
            if (token.kind() != TokenKind.WORD || !"WITH".equals(token.upper())) {
                continue;
            }
            int cursor = i + 1;
            if (cursor < tokens.size()
                    && tokens.get(cursor).kind() == TokenKind.WORD
                    && "RECURSIVE".equals(tokens.get(cursor).upper())) {
                cursor++;
            }
            while (cursor < tokens.size()) {
                SqlToken nameTok = tokens.get(cursor);
                if (!isIdentifierToken(nameTok)) {
                    break;
                }
                int afterName = cursor + 1;
                // Optional CTE column list: cte_name (col1, col2)
                if (afterName < tokens.size() && tokens.get(afterName).kind() == TokenKind.LPAREN) {
                    afterName = skipParenthesized(tokens, afterName);
                }
                if (afterName >= tokens.size()
                        || tokens.get(afterName).kind() != TokenKind.WORD
                        || !"AS".equals(tokens.get(afterName).upper())) {
                    break;
                }
                int afterAs = afterName + 1;
                if (afterAs < tokens.size()
                        && tokens.get(afterAs).kind() == TokenKind.WORD
                        && "NOT".equals(tokens.get(afterAs).upper())) {
                    afterAs++;
                }
                if (afterAs < tokens.size()
                        && tokens.get(afterAs).kind() == TokenKind.WORD
                        && "MATERIALIZED".equals(tokens.get(afterAs).upper())) {
                    afterAs++;
                }
                if (afterAs >= tokens.size() || tokens.get(afterAs).kind() != TokenKind.LPAREN) {
                    break;
                }
                if (hasText(nameTok.text())) {
                    names.add(nameTok.text().trim().toLowerCase(Locale.ROOT));
                }
                cursor = skipParenthesized(tokens, afterAs);
                if (cursor < tokens.size() && tokens.get(cursor).kind() == TokenKind.COMMA) {
                    cursor++;
                } else {
                    break;
                }
            }
        }
        return names;
    }

    private static int skipParenthesized(List<SqlToken> tokens, int openParenIndex) {
        int targetDepth = tokens.get(openParenIndex).depth();
        int i = openParenIndex + 1;
        while (i < tokens.size()) {
            SqlToken tok = tokens.get(i);
            if (tok.kind() == TokenKind.RPAREN && tok.depth() == targetDepth) {
                return i + 1;
            }
            i++;
        }
        return tokens.size();
    }

    private static List<SqlToken> tokenizeSql(String sql) {
        List<SqlToken> tokens = new ArrayList<>();
        int len = sql.length();
        int depth = 0;
        int i = 0;
        while (i < len) {
            char ch = sql.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            // Line comment --
            if (ch == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            // Block comment /* ... */
            if (ch == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = (i + 1 < len) ? i + 2 : len;
                continue;
            }
            // Single-quoted string literal
            if (ch == '\'') {
                int start = i++;
                while (i < len) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                tokens.add(new SqlToken(TokenKind.STRING, sql.substring(start, i), "", start, i, depth));
                continue;
            }
            // PostgreSQL dollar-quoted string $tag$...$tag$
            if (ch == '$') {
                int tagEnd = matchDollarQuoteTagEnd(sql, i);
                if (tagEnd > i) {
                    int start = i;
                    String tag = sql.substring(i, tagEnd);
                    int closeIdx = sql.indexOf(tag, tagEnd);
                    i = closeIdx >= 0 ? closeIdx + tag.length() : len;
                    tokens.add(new SqlToken(TokenKind.STRING, sql.substring(start, i), "", start, i, depth));
                    continue;
                }
            }
            // Double-quoted identifier
            if (ch == '"') {
                int start = i++;
                StringBuilder unquoted = new StringBuilder();
                while (i < len) {
                    char c = sql.charAt(i);
                    if (c == '"') {
                        if (i + 1 < len && sql.charAt(i + 1) == '"') {
                            unquoted.append('"');
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    unquoted.append(c);
                    i++;
                }
                String value = unquoted.toString().trim();
                tokens.add(new SqlToken(TokenKind.QUOTED_IDENT, value, value.toUpperCase(Locale.ROOT), start, i, depth));
                continue;
            }
            // Backtick-quoted identifier
            if (ch == '`') {
                int start = i++;
                StringBuilder unquoted = new StringBuilder();
                while (i < len) {
                    char c = sql.charAt(i);
                    if (c == '`') {
                        if (i + 1 < len && sql.charAt(i + 1) == '`') {
                            unquoted.append('`');
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    unquoted.append(c);
                    i++;
                }
                String value = unquoted.toString().trim();
                tokens.add(new SqlToken(TokenKind.QUOTED_IDENT, value, value.toUpperCase(Locale.ROOT), start, i, depth));
                continue;
            }
            // Bracket-quoted identifier [name]
            if (ch == '[') {
                int start = i++;
                StringBuilder unquoted = new StringBuilder();
                while (i < len && sql.charAt(i) != ']') {
                    unquoted.append(sql.charAt(i));
                    i++;
                }
                if (i < len) {
                    i++;
                }
                String value = unquoted.toString().trim();
                tokens.add(new SqlToken(TokenKind.QUOTED_IDENT, value, value.toUpperCase(Locale.ROOT), start, i, depth));
                continue;
            }
            if (ch == '(') {
                tokens.add(new SqlToken(TokenKind.LPAREN, "(", "(", i, i + 1, depth));
                depth++;
                i++;
                continue;
            }
            if (ch == ')') {
                if (depth > 0) {
                    depth--;
                }
                tokens.add(new SqlToken(TokenKind.RPAREN, ")", ")", i, i + 1, depth));
                i++;
                continue;
            }
            if (ch == ',') {
                tokens.add(new SqlToken(TokenKind.COMMA, ",", ",", i, i + 1, depth));
                i++;
                continue;
            }
            if (ch == '.') {
                tokens.add(new SqlToken(TokenKind.DOT, ".", ".", i, i + 1, depth));
                i++;
                continue;
            }
            if (ch == ';' || ch == '；') {
                tokens.add(new SqlToken(TokenKind.SEMICOLON, ";", ";", i, i + 1, depth));
                i++;
                continue;
            }
            if (Character.isLetter(ch) || ch == '_') {
                int start = i++;
                while (i < len && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
                    i++;
                }
                String word = sql.substring(start, i);
                tokens.add(new SqlToken(TokenKind.WORD, word, word.toUpperCase(Locale.ROOT), start, i, depth));
                continue;
            }
            String sym = sql.substring(i, i + 1);
            tokens.add(new SqlToken(TokenKind.OTHER, sym, sym, i, i + 1, depth));
            i++;
        }
        return tokens;
    }

    private static int matchDollarQuoteTagEnd(String sql, int start) {
        int len = sql.length();
        int i = start + 1;
        if (i < len && sql.charAt(i) == '$') {
            return i + 1;
        }
        if (i < len && (Character.isLetter(sql.charAt(i)) || sql.charAt(i) == '_')) {
            i++;
            while (i < len && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
                i++;
            }
            if (i < len && sql.charAt(i) == '$') {
                return i + 1;
            }
        }
        return -1;
    }

    private static boolean isIdentifierToken(SqlToken token) {
        return token.kind() == TokenKind.WORD || token.kind() == TokenKind.QUOTED_IDENT;
    }

    private static TableRef buildTableRef(List<String> rawParts) {
        List<String> parts = new ArrayList<>(rawParts.size());
        for (String part : rawParts) {
            if (hasText(part)) {
                parts.add(part.trim());
            }
        }
        if (parts.isEmpty()) {
            return null;
        }
        if (parts.size() == 1) {
            return new TableRef(null, parts.get(0));
        }
        String table = parts.get(parts.size() - 1);
        String schema = parts.get(parts.size() - 2);
        return new TableRef(schema, table);
    }

    private static boolean isSystemTable(@Nullable String schema, String table) {
        if (schema != null && SYSTEM_SCHEMAS.contains(schema.toLowerCase(Locale.ROOT))) {
            return true;
        }
        String lowerTable = table.toLowerCase(Locale.ROOT);
        return (schema == null || "pg_catalog".equalsIgnoreCase(schema)) && lowerTable.startsWith("pg_");
    }

    private enum TokenKind {
        WORD,
        QUOTED_IDENT,
        STRING,
        LPAREN,
        RPAREN,
        COMMA,
        DOT,
        SEMICOLON,
        OTHER
    }

    private record SqlToken(TokenKind kind, String text, String upper, int start, int end, int depth) {}

    private static String sanitizePredicate(@Nullable String expression) {
        if (!hasText(expression)) {
            return null;
        }
        String trimmed = expression.trim();
        if (trimmed.contains(";") || trimmed.contains("--") || trimmed.contains("/*") || trimmed.contains("*/")) {
            return null;
        }
        return trimmed;
    }

    private static String normalizeAssetSegment(String value) {
        return value.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_.:-]+", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
    }

    private static boolean hasText(@Nullable String value) {
        return value != null && !value.isBlank();
    }

    private static String trimToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private PreparedQuery tryAutoFixRetry(PreparedQuery prepared, SQLException error) {
        if (prepared == null || !"native".equalsIgnoreCase(prepared.type())) {
            return null;
        }
        String sql = prepared.sql();
        if (sql == null || sql.isBlank()) {
            return null;
        }
        String message = rootCauseMessage(error).toLowerCase(Locale.ROOT);
        if (!isRetryableSqlSyntaxError(message)) {
            return null;
        }

        String rewrittenSql = normalizeSqlForAutoFix(sql);
        if (rewrittenSql.equals(sql)) {
            return null;
        }
        try {
            validateNativeSql(rewrittenSql);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        return new PreparedQuery(
                prepared.databaseId(),
                prepared.type(),
                rewrittenSql,
                prepared.bindings(),
                prepared.mbql(),
                prepared.constraints(),
                prepared.policyContext());
    }

    private static boolean isRetryableSqlSyntaxError(String errorMessage) {
        if (errorMessage == null || errorMessage.isBlank()) {
            return false;
        }
        return errorMessage.contains("syntax error")
                || errorMessage.contains("parse error")
                || errorMessage.contains("mismatched input")
                || errorMessage.contains("at or near")
                || errorMessage.contains("unterminated");
    }

    private static String normalizeSqlForAutoFix(String sql) {
        String out = sql
                .replace('，', ',')
                .replace('；', ';')
                .replace('（', '(')
                .replace('）', ')');
        String previous;
        do {
            previous = out;
            out = BROKEN_COMMA_BEFORE_CLAUSE_PATTERN.matcher(out).replaceAll(" $1");
            out = DUPLICATE_COMMA_PATTERN.matcher(out).replaceAll(", ");
            out = COMMA_BEFORE_CLOSE_PAREN_PATTERN.matcher(out).replaceAll(")");
        } while (!out.equals(previous));
        out = TRAILING_COMMA_PATTERN.matcher(out).replaceAll("");
        out = TRAILING_SQL_DELIMITER_PATTERN.matcher(out).replaceAll("");
        out = out.replaceAll("\\s+", " ").trim();
        return out;
    }

    private static String rootCauseMessage(Throwable error) {
        if (error == null) {
            return "Unknown error";
        }
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        if (message == null || message.isBlank()) {
            message = error.getMessage();
        }
        return (message == null || message.isBlank()) ? current.getClass().getSimpleName() : message;
    }

    private static String classifySqlErrorCategory(String errorMessage) {
        if (errorMessage == null || errorMessage.isBlank()) {
            return "runtime";
        }
        String message = errorMessage.toLowerCase(Locale.ROOT);
        if (message.contains("syntax error")
                || message.contains("parse error")
                || message.contains("mismatched input")
                || message.contains("at or near")
                || message.contains("unterminated")) {
            return "syntax";
        }
        if (message.contains("permission")
                || message.contains("not authorized")
                || message.contains("access denied")
                || message.contains("forbidden")) {
            return "permission";
        }
        if (message.contains("relation")
                || message.contains("column")
                || message.contains("table")
                || message.contains("schema")
                || message.contains("does not exist")
                || message.contains("unknown")) {
            return "schema";
        }
        if (message.contains("timeout") || message.contains("timed out")) {
            return "timeout";
        }
        if (message.contains("connection refused")
                || message.contains("connect")
                || message.contains("connection")
                || message.contains("unreachable")
                || message.contains("refused")) {
            return "connection";
        }
        return "runtime";
    }

    public record PolicyContext(
            String username,
            String roles,
            String deptCode,
            String userClassification,
            String explicitDatasetId,
            String assetClassification,
            @Nullable PlatformPermissionClient.SourcePolicy preResolvedPolicy,
            boolean predicatesAlreadyApplied) {
        public PolicyContext(
                String username,
                String roles,
                String deptCode,
                String userClassification,
                String explicitDatasetId,
                String assetClassification) {
            this(username, roles, deptCode, userClassification, explicitDatasetId, assetClassification, null, false);
        }

        public PolicyContext(
                String username,
                String roles,
                String deptCode,
                String userClassification) {
            this(username, roles, deptCode, userClassification, null, null, null, false);
        }
    }

    public record PreparedQuery(
            long databaseId,
            String type,
            String sql,
            List<Object> bindings,
            JsonNode mbql,
            DatasetQueryService.DatasetConstraints constraints,
            @Nullable PolicyContext policyContext) {
        public PreparedQuery(
                long databaseId,
                String type,
                String sql,
                List<Object> bindings,
                JsonNode mbql,
                DatasetQueryService.DatasetConstraints constraints) {
            this(databaseId, type, sql, bindings, mbql, constraints, null);
        }

        public PreparedQuery withPolicyContext(@Nullable PolicyContext ctx) {
            return new PreparedQuery(databaseId, type, sql, bindings, mbql, constraints, ctx);
        }
    }

    record TableRef(@Nullable String schema, String table) {}

    public record ExecutionAttempt(
            int attemptNo,
            String sql,
            boolean success,
            boolean fromAutoFix,
            String errorCategory,
            String errorMessage,
            String rewrittenSql,
            boolean retryPlanned,
            long durationMs) {}

    public record ExecutionOutcome(DatasetQueryService.DatasetResult result, List<ExecutionAttempt> attempts) {}

    record NativeSqlSafety(
            String normalizedSql,
            boolean tooLong,
            boolean readOnlySql,
            boolean multipleStatements,
            boolean dangerousKeywordMatched) {}
}
