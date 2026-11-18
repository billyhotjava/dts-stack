package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.analytics.domain.AnalyticsPublicLink;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService.ScreenDataScope;
import com.yuzhi.dts.analytics.service.analysis.AnalysisQueryGateway;
import com.yuzhi.dts.analytics.service.analysis.AnalysisRequestContext;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Executes component queries for ALL published screens using the server-persisted
 * current_published screen version and enforces viewer department scope (ALL / DEPTS / NONE).
 */
@Service
public class ScreenPublishedQueryService {

    private static final Set<String> DEPT_PARAM_NAMES = Set.of(
        "deptid",
        "dept_id",
        "deptcode",
        "dept_code",
        "dept",
        "department",
        "departmentcode",
        "department_code",
        "respunit",
        "resp_unit",
        "ownerdept",
        "owner_dept",
        "orgcode",
        "org_code",
        "unitcode",
        "unit_code"
    );

    private static final Set<String> STRICT_CODE_COLUMNS = Set.of(
        "dept_code",
        "dept_id",
        "department_code",
        "org_code",
        "unit_code",
        "owner_dept_code"
    );

    private static final Set<String> KNOWN_DEPT_COLUMNS = Set.of(
        "dept_code",
        "dept_id",
        "dept",
        "department",
        "resp_unit",
        "owner_dept",
        "org_code",
        "unit_code"
    );

    private static final Map<String, String> KNOWN_TABLE_DEPT_COLUMN = Map.of(
        "biz_dwd_project_node_v2", "dept",
        "ods_project_subject_domain_v2", "dept",
        "biz_dwd_project_node_enriched", "dept"
    );

    private static final Pattern TEMPLATE_TAG =
        Pattern.compile("\\{\\{\\s*([A-Za-z0-9_\\-]+)\\s*\\}\\}|\\$\\{\\s*([A-Za-z0-9_\\-]+)\\s*\\}");

    private static final Pattern FROM_TABLE_ALIAS = Pattern.compile(
        "(?i)\\bfrom\\s+(?:[A-Za-z_][A-Za-z0-9_]*\\.)?([A-Za-z_][A-Za-z0-9_]*)(?:\\s+(?:as\\s+)?([A-Za-z_][A-Za-z0-9_]*))?"
    );

    private static final Set<String> SQL_CLAUSE_KEYWORDS = Set.of(
        "where", "group", "order", "having", "limit", "offset", "join", "left", "right", "inner", "full", "cross", "union"
    );

    private static final Pattern QUALIFIED_DEPT_REF = Pattern.compile(
        "(?i)\\b([A-Za-z_][A-Za-z0-9_]*)\\.(dept_code|dept_id|dept|department|resp_unit|owner_dept|org_code|unit_code)\\b"
    );

    private final AnalyticsScreenRepository screenRepository;
    private final AnalyticsScreenVersionRepository screenVersionRepository;
    private final PublicLinkService publicLinkService;
    private final ScreenPermissionService screenPermissionService;
    private final ScreenOwnershipService screenOwnershipService;
    private final NativeQueryTemplateService nativeQueryTemplateService;
    private final QueryExecutionFacade queryExecutionFacade;
    private final AnalysisQueryGateway analysisQueryGateway;
    private final ObjectMapper objectMapper;

    public ScreenPublishedQueryService(
        AnalyticsScreenRepository screenRepository,
        AnalyticsScreenVersionRepository screenVersionRepository,
        PublicLinkService publicLinkService,
        ScreenPermissionService screenPermissionService,
        ScreenOwnershipService screenOwnershipService,
        NativeQueryTemplateService nativeQueryTemplateService,
        QueryExecutionFacade queryExecutionFacade,
        AnalysisQueryGateway analysisQueryGateway,
        ObjectMapper objectMapper
    ) {
        this.screenRepository = screenRepository;
        this.screenVersionRepository = screenVersionRepository;
        this.publicLinkService = publicLinkService;
        this.screenPermissionService = screenPermissionService;
        this.screenOwnershipService = screenOwnershipService;
        this.nativeQueryTemplateService = nativeQueryTemplateService;
        this.queryExecutionFacade = queryExecutionFacade;
        this.analysisQueryGateway = analysisQueryGateway;
        this.objectMapper = objectMapper;
    }

    public PublishedQueryOutcome execute(
        AnalyticsUser actor,
        JsonNode requestBody,
        HttpServletRequest request,
        DatasetQueryService.DatasetConstraints constraints,
        boolean skipCache
    ) {
        JsonNode queryContext = requestBody.path("queryContext");
        JsonNode runtimeMeta = queryContext.path("runtimeMeta");
        String componentId = firstText(
            requestBody.path("componentId").asText(null),
            queryContext.path("componentId").asText(null)
        );
        if (componentId == null) {
            return PublishedQueryOutcome.error(HttpStatus.BAD_REQUEST, "REQ_INVALID_ARGUMENT", "componentId is required");
        }

        PlatformContext platformContext = PlatformContext.from(request);
        String publicUuid = firstText(
            requestBody.path("publicScreenUuid").asText(null),
            runtimeMeta.path("publicScreenUuid").asText(null)
        );
        long screenId = requestBody.path("screenId").asLong(runtimeMeta.path("screenId").asLong(0));

        AnalyticsScreen screen;
        if (publicUuid != null) {
            AnalyticsPublicLink link = publicLinkService.findByPublicUuid(publicUuid).orElse(null);
            if (link == null || !PublicLinkService.MODEL_SCREEN.equals(link.getModel())) {
                return PublishedQueryOutcome.error(HttpStatus.NOT_FOUND, "RES_NOT_FOUND", "Public screen link not found");
            }
            if (!publicLinkService.canAccess(
                link,
                platformContext.dept(),
                platformContext.classification(),
                resolveClientIp(request),
                resolveSharePassword(request)
            )) {
                return PublishedQueryOutcome.error(HttpStatus.FORBIDDEN, "SEC_FORBIDDEN", "Public screen link access denied");
            }
            screen = screenRepository.findById(link.getModelId()).orElse(null);
        } else {
            if (screenId <= 0) {
                return PublishedQueryOutcome.error(HttpStatus.BAD_REQUEST, "REQ_INVALID_ARGUMENT", "screenId is required");
            }
            screen = screenRepository.findById(screenId).orElse(null);
        }

        if (screen == null || screen.isArchived()) {
            return PublishedQueryOutcome.error(HttpStatus.NOT_FOUND, "RES_NOT_FOUND", "Screen not found");
        }

        ScreenPermissionService.PermissionSnapshot snapshot =
            screenPermissionService.snapshot(screen, actor, platformContext);
        if (!snapshot.canRead()) {
            return PublishedQueryOutcome.error(HttpStatus.FORBIDDEN, "SEC_FORBIDDEN", "No permission to view this screen");
        }

        ScreenDataScope scope = screenOwnershipService.resolveScreenDataScope(
            screen,
            actor,
            platformContext,
            snapshot.canRead()
        );
        if (scope.authContextStale()) {
            return PublishedQueryOutcome.error(
                HttpStatus.UNAUTHORIZED,
                "SEC_AUTH_CONTEXT_STALE",
                "登录态部门或角色已变更，请重新登录"
            );
        }
        if (!scope.screenReadAllowed() || "NONE".equalsIgnoreCase(scope.scope())) {
            return PublishedQueryOutcome.error(
                HttpStatus.FORBIDDEN,
                "SEC_FORBIDDEN",
                "当前账号在此大屏无可用部门数据范围"
            );
        }

        AnalyticsScreenVersion publishedVersion = screenVersionRepository
            .findFirstByScreenIdAndCurrentPublishedTrue(screen.getId())
            .orElse(null);
        if (publishedVersion == null) {
            return PublishedQueryOutcome.error(HttpStatus.CONFLICT, "SCREEN_NOT_PUBLISHED", "Screen has no published version");
        }

        JsonNode componentNode = findComponentInPublishedVersion(publishedVersion, componentId);
        if (componentNode == null) {
            return PublishedQueryOutcome.error(
                HttpStatus.NOT_FOUND,
                "SCREEN_COMPONENT_NOT_FOUND",
                "Component not found in published screen: " + componentId
            );
        }

        int drillDepth = requestBody.path("drillDepth").asInt(queryContext.path("drillDepth").asInt(0));
        JsonNode dataSource = resolveComponentDataSource(componentNode, drillDepth);
        if (dataSource == null || !dataSource.isObject()) {
            return PublishedQueryOutcome.error(HttpStatus.BAD_REQUEST, "REQ_INVALID_ARGUMENT", "Component has no query dataSource");
        }

        OffsetDateTime startedAt = OffsetDateTime.now();
        long startedMillis = System.currentTimeMillis();

        PreparedComponentSql preparedComponent = prepareScopedComponentQuery(
            dataSource,
            publishedVersion,
            requestBody.get("parameters"),
            queryContext.get("globalVariables"),
            scope,
            constraints
        );
        if (preparedComponent.rejection() != null) {
            return preparedComponent.rejection();
        }

        QueryExecutionFacade.PreparedQuery prepared = preparedComponent.preparedQuery();
        String contractChecksum = "screen-published:" + screen.getId() + ":v" + publishedVersion.getVersionNo() + ":" + componentId;
        AnalysisQueryGateway.GatewayExecution gatewayExecution = analysisQueryGateway.executePreparedWithPolicy(
            actor,
            prepared,
            AnalysisRequestContext.from(request),
            contractChecksum,
            constraints.maxResults(),
            scope.policyVersion(),
            skipCache
        );
        DatasetQueryService.DatasetResult result = gatewayExecution.datasetResult();
        long runningTimeMs = System.currentTimeMillis() - startedMillis;

        Map<String, Object> jsonQuery = new LinkedHashMap<>();
        jsonQuery.put("database", prepared.databaseId());
        jsonQuery.put("type", "screen-component");
        jsonQuery.put("screenId", screen.getId());
        jsonQuery.put("componentId", componentId);
        jsonQuery.put("scope", scope.scope());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rows", result.rows());
        data.put("cols", result.cols());
        data.put("results_timezone", result.resultsTimezone());
        data.put("results_metadata", Map.of("columns", result.resultsMetadataColumns()));
        data.put("insights", null);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("data", data);
        response.put("database_id", prepared.databaseId());
        response.put("started_at", startedAt);
        response.put("json_query", jsonQuery);
        response.put("average_execution_time", null);
        response.put("status", "completed");
        response.put("context", "screen-published");
        response.put("row_count", result.rows().size());
        response.put("running_time", runningTimeMs);
        response.put("cached", gatewayExecution.result().cacheHit());

        return PublishedQueryOutcome.ok(response);
    }

    PreparedComponentSql prepareScopedComponentQuery(
        JsonNode dataSource,
        AnalyticsScreenVersion publishedVersion,
        JsonNode requestParameters,
        JsonNode globalVariables,
        ScreenDataScope scope,
        DatasetQueryService.DatasetConstraints constraints
    ) {
        String sourceType = firstText(
            dataSource.path("sourceType").asText(null),
            dataSource.path("type").asText(null)
        );
        String normalizedSourceType = sourceType == null ? "" : sourceType.trim().toLowerCase(Locale.ROOT);

        if ("dataset".equals(normalizedSourceType)) {
            JsonNode queryBody = dataSource.path("datasetConfig").path("queryBody");
            if (!queryBody.isObject()) {
                return PreparedComponentSql.rejected(
                    PublishedQueryOutcome.error(HttpStatus.BAD_REQUEST, "REQ_INVALID_ARGUMENT", "datasetConfig.queryBody missing")
                );
            }
            ObjectNode reqWithParams = objectMapper.createObjectNode();
            if (requestParameters != null && !requestParameters.isNull()) {
                reqWithParams.set("parameters", requestParameters);
            }
            QueryExecutionFacade.PreparedQuery basePrepared =
                queryExecutionFacade.prepare(queryBody, reqWithParams, null, constraints);
            if ("ALL".equalsIgnoreCase(scope.scope())) {
                return PreparedComponentSql.ready(basePrepared);
            }
            return enforceDeptsOnRenderedSql(basePrepared, dataSource, scope, null);
        }

        JsonNode sqlConfig = dataSource.has("sqlConfig") && dataSource.get("sqlConfig").isObject()
            ? dataSource.get("sqlConfig")
            : dataSource.get("databaseConfig");
        if (sqlConfig == null || !sqlConfig.isObject()) {
            return PreparedComponentSql.rejected(
                PublishedQueryOutcome.error(HttpStatus.BAD_REQUEST, "REQ_INVALID_ARGUMENT", "Component sqlConfig missing")
            );
        }
        long databaseId = sqlConfig.path("databaseId").asLong(sqlConfig.path("connectionId").asLong(0));
        String sqlTemplate = firstText(sqlConfig.path("query").asText(null));
        if (databaseId <= 0 || sqlTemplate == null) {
            return PreparedComponentSql.rejected(
                PublishedQueryOutcome.error(HttpStatus.BAD_REQUEST, "REQ_INVALID_ARGUMENT", "Component SQL or databaseId missing")
            );
        }

        Map<String, Object> paramMap = mergeComponentParameters(sqlConfig.get("parameterBindings"), requestParameters, globalVariables);
        Set<String> templateTags = extractTemplateTags(sqlTemplate);
        // Keep only tags referenced by the SQL template so extra global variables never fail whitelist checks
        Map<String, Object> filteredParams = new LinkedHashMap<>();
        for (String tag : templateTags) {
            if (paramMap.containsKey(tag)) {
                filteredParams.put(tag, paramMap.get(tag));
            }
        }

        Set<String> deptTags = detectDepartmentTags(templateTags, sqlConfig.get("parameterBindings"));

        if ("ALL".equalsIgnoreCase(scope.scope())) {
            ObjectNode paramsNode = toObjectNode(filteredParams);
            NativeQueryTemplateService.RenderedQuery rendered = nativeQueryTemplateService.render(sqlTemplate, paramsNode);
            ObjectNode syntheticDatasetQuery = buildNativeDatasetQuery(databaseId, rendered.sql());
            QueryExecutionFacade.PreparedQuery validated =
                queryExecutionFacade.prepare(syntheticDatasetQuery, null, null, constraints);
            return PreparedComponentSql.ready(new QueryExecutionFacade.PreparedQuery(
                validated.databaseId(),
                validated.type(),
                validated.sql(),
                rendered.bindings(),
                null,
                validated.constraints()
            ));
        }

        // DEPTS scope enforcement
        if (!deptTags.isEmpty()) {
            String rewrittenTemplate = sqlTemplate;
            for (String deptTag : deptTags) {
                boolean strictCodeOnly = isTagBoundToStrictCodeColumn(sqlTemplate, deptTag);
                String requestedDept = stringifySingleParam(filteredParams.get(deptTag));
                List<String> effectiveValues = scope.narrowToRequestedDept(requestedDept, strictCodeOnly);
                if (effectiveValues.isEmpty()) {
                    return PreparedComponentSql.rejected(
                        PublishedQueryOutcome.error(
                            HttpStatus.FORBIDDEN,
                            "SEC_DEPT_OUT_OF_SCOPE",
                            "所选部门不在当前账号允许查看的部门范围内"
                        )
                    );
                }
                rewrittenTemplate = rewriteTagEqualityToIn(rewrittenTemplate, deptTag);
                filteredParams.put(deptTag, effectiveValues);
            }
            ObjectNode paramsNode = toObjectNode(filteredParams);
            NativeQueryTemplateService.RenderedQuery rendered = nativeQueryTemplateService.render(rewrittenTemplate, paramsNode);
            ObjectNode syntheticDatasetQuery = buildNativeDatasetQuery(databaseId, rendered.sql());
            QueryExecutionFacade.PreparedQuery validated =
                queryExecutionFacade.prepare(syntheticDatasetQuery, null, null, constraints);
            return PreparedComponentSql.ready(new QueryExecutionFacade.PreparedQuery(
                validated.databaseId(),
                validated.type(),
                validated.sql(),
                rendered.bindings(),
                null,
                validated.constraints()
            ));
        }

        // Component SQL has no department template tag: render remaining tags first, then enforce department predicate
        ObjectNode paramsNode = toObjectNode(filteredParams);
        NativeQueryTemplateService.RenderedQuery rendered = nativeQueryTemplateService.render(sqlTemplate, paramsNode);
        ObjectNode syntheticDatasetQuery = buildNativeDatasetQuery(databaseId, rendered.sql());
        QueryExecutionFacade.PreparedQuery basePrepared =
            queryExecutionFacade.prepare(syntheticDatasetQuery, null, null, constraints);
        QueryExecutionFacade.PreparedQuery withBindings = new QueryExecutionFacade.PreparedQuery(
            basePrepared.databaseId(),
            basePrepared.type(),
            basePrepared.sql(),
            rendered.bindings(),
            null,
            basePrepared.constraints()
        );
        String requestedGlobalDept = extractRequestedGlobalDept(globalVariables);
        return enforceDeptsOnRenderedSql(withBindings, dataSource, scope, requestedGlobalDept);
    }

    private PreparedComponentSql enforceDeptsOnRenderedSql(
        QueryExecutionFacade.PreparedQuery base,
        JsonNode dataSource,
        ScreenDataScope scope,
        String requestedDept
    ) {
        String sql = stripTrailingSemicolon(base.sql());
        String lowerSql = sql.toLowerCase(Locale.ROOT);
        if (!lowerSql.contains(" from ")) {
            // Table-less constant / clock query (e.g. SELECT CURRENT_DATE)
            return PreparedComponentSql.ready(base);
        }
        String scopeExempt = firstText(dataSource.path("scopeExempt").asText(null));
        if ("DICTIONARY".equalsIgnoreCase(scopeExempt) && isDictionaryOnlySql(lowerSql)) {
            return PreparedComponentSql.ready(base);
        }

        DetectedDeptColumn deptColumn = detectDeptColumn(sql, dataSource);
        if (deptColumn == null) {
            return PreparedComponentSql.rejected(
                PublishedQueryOutcome.error(
                    HttpStatus.FORBIDDEN,
                    "SEC_SCOPE_COLUMN_UNRESOLVED",
                    "组件查询未声明部门范围字段，已拒绝跨部门读取"
                )
            );
        }

        List<String> effectiveValues = scope.narrowToRequestedDept(requestedDept, deptColumn.strictCodeOnly());
        if (effectiveValues.isEmpty()) {
            return PreparedComponentSql.rejected(
                PublishedQueryOutcome.error(
                    HttpStatus.FORBIDDEN,
                    "SEC_DEPT_OUT_OF_SCOPE",
                    "所选部门不在当前账号允许查看的部门范围内"
                )
            );
        }

        String placeholders = String.join(", ", java.util.Collections.nCopies(effectiveValues.size(), "?"));
        String scopedSql;
        List<Object> combinedBindings = new ArrayList<>();
        if (deptColumn.injectInWhere()) {
            ScopedInjection injection = injectTopLevelWherePredicate(
                sql,
                base.bindings(),
                deptColumn.expression() + " IN (" + placeholders + ")",
                effectiveValues
            );
            scopedSql = injection.sql();
            combinedBindings.addAll(injection.bindings());
        } else {
            scopedSql = "SELECT * FROM (" + sql + ") _dts_scoped WHERE _dts_scoped." + deptColumn.expression() + " IN (" + placeholders + ")";
            if (base.bindings() != null) {
                combinedBindings.addAll(base.bindings());
            }
            combinedBindings.addAll(effectiveValues);
        }

        return PreparedComponentSql.ready(new QueryExecutionFacade.PreparedQuery(
            base.databaseId(),
            "native",
            scopedSql,
            List.copyOf(combinedBindings),
            null,
            base.constraints()
        ));
    }

    private ScopedInjection injectTopLevelWherePredicate(
        String sql,
        List<Object> existingBindings,
        String predicateSql,
        List<String> predicateValues
    ) {
        int splitIdx = findTopLevelPostWhereClauseIndex(sql);
        String head = splitIdx >= 0 ? sql.substring(0, splitIdx).trim() : sql.trim();
        String tail = splitIdx >= 0 ? " " + sql.substring(splitIdx).trim() : "";
        boolean hasTopWhere = hasTopLevelWhere(head);

        int headPlaceholders = countPlaceholdersOutsideQuotes(head);
        List<Object> safeExisting = existingBindings == null ? List.of() : existingBindings;
        List<Object> merged = new ArrayList<>();
        int prefixCount = Math.min(headPlaceholders, safeExisting.size());
        merged.addAll(safeExisting.subList(0, prefixCount));
        merged.addAll(predicateValues);
        if (prefixCount < safeExisting.size()) {
            merged.addAll(safeExisting.subList(prefixCount, safeExisting.size()));
        }

        String updatedSql = head + (hasTopWhere ? " AND (" + predicateSql + ")" : " WHERE (" + predicateSql + ")") + tail;
        return new ScopedInjection(updatedSql, List.copyOf(merged));
    }

    private static int findTopLevelPostWhereClauseIndex(String sql) {
        String lower = maskQuotesAndParens(sql);
        Matcher m = Pattern.compile("\\b(group\\s+by|having|order\\s+by|limit|offset)\\b").matcher(lower);
        return m.find() ? m.start() : -1;
    }

    private static boolean hasTopLevelWhere(String sqlHead) {
        String lower = maskQuotesAndParens(sqlHead);
        return Pattern.compile("\\bwhere\\b").matcher(lower).find();
    }

    private static String maskQuotesAndParens(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int depth = 0;
        boolean singleQuote = false;
        boolean doubleQuote = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (singleQuote) {
                if (ch == '\'' && (i + 1 >= sql.length() || sql.charAt(i + 1) != '\'')) {
                    singleQuote = false;
                } else if (ch == '\'') {
                    i++;
                }
                out.append(' ');
                continue;
            }
            if (doubleQuote) {
                if (ch == '"') {
                    doubleQuote = false;
                }
                out.append(' ');
                continue;
            }
            if (ch == '\'') {
                singleQuote = true;
                out.append(' ');
            } else if (ch == '"') {
                doubleQuote = true;
                out.append(' ');
            } else if (ch == '(') {
                depth++;
                out.append(' ');
            } else if (ch == ')') {
                depth = Math.max(0, depth - 1);
                out.append(' ');
            } else if (depth > 0) {
                out.append(' ');
            } else {
                out.append(Character.toLowerCase(ch));
            }
        }
        return out.toString();
    }

    private static int countPlaceholdersOutsideQuotes(String sql) {
        int count = 0;
        boolean singleQuote = false;
        boolean doubleQuote = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (singleQuote) {
                if (ch == '\'' && (i + 1 >= sql.length() || sql.charAt(i + 1) != '\'')) {
                    singleQuote = false;
                } else if (ch == '\'') {
                    i++;
                }
                continue;
            }
            if (doubleQuote) {
                if (ch == '"') {
                    doubleQuote = false;
                }
                continue;
            }
            if (ch == '\'') {
                singleQuote = true;
            } else if (ch == '"') {
                doubleQuote = true;
            } else if (ch == '?') {
                count++;
            }
        }
        return count;
    }

    private DetectedDeptColumn detectDeptColumn(String sql, JsonNode dataSource) {
        String explicitField = firstText(dataSource.path("securityField").asText(null));
        if (explicitField != null && explicitField.matches("[A-Za-z_][A-Za-z0-9_.]*")) {
            String bare = explicitField.contains(".")
                ? explicitField.substring(explicitField.lastIndexOf('.') + 1)
                : explicitField;
            return new DetectedDeptColumn(explicitField, STRICT_CODE_COLUMNS.contains(bare.toLowerCase(Locale.ROOT)), true);
        }

        Matcher qualified = QUALIFIED_DEPT_REF.matcher(sql);
        if (qualified.find()) {
            String alias = qualified.group(1);
            String col = qualified.group(2);
            return new DetectedDeptColumn(alias + "." + col, STRICT_CODE_COLUMNS.contains(col.toLowerCase(Locale.ROOT)), true);
        }

        Matcher tableMatcher = FROM_TABLE_ALIAS.matcher(sql);
        while (tableMatcher.find()) {
            String table = tableMatcher.group(1).toLowerCase(Locale.ROOT);
            String alias = tableMatcher.group(2);
            if (alias != null && SQL_CLAUSE_KEYWORDS.contains(alias.toLowerCase(Locale.ROOT))) {
                alias = null;
            }
            String knownCol = KNOWN_TABLE_DEPT_COLUMN.get(table);
            if (knownCol != null) {
                String expr = (alias != null && !alias.isBlank()) ? alias + "." + knownCol : knownCol;
                return new DetectedDeptColumn(expr, STRICT_CODE_COLUMNS.contains(knownCol), true);
            }
        }

        for (String col : KNOWN_DEPT_COLUMNS) {
            if (Pattern.compile("(?i)\\b" + Pattern.quote(col) + "\\b").matcher(sql).find()) {
                return new DetectedDeptColumn(col, STRICT_CODE_COLUMNS.contains(col), false);
            }
        }
        return null;
    }

    private static boolean isDictionaryOnlySql(String lowerSql) {
        Matcher m = FROM_TABLE_ALIAS.matcher(lowerSql);
        boolean found = false;
        while (m.find()) {
            found = true;
            String table = m.group(1).toLowerCase(Locale.ROOT);
            if (!(table.startsWith("dim_") || table.startsWith("std_") || table.startsWith("dict_"))) {
                return false;
            }
        }
        return found;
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

    private static boolean isTagBoundToStrictCodeColumn(String sqlTemplate, String tagName) {
        Pattern p = Pattern.compile(
            "(?i)\\b([A-Za-z_][A-Za-z0-9_]*)\\s*(?:=|in\\s*\\()\\s*(?:\\{\\{\\s*" + Pattern.quote(tagName)
                + "\\s*\\}\\}|\\$\\{\\s*" + Pattern.quote(tagName) + "\\s*\\})"
        );
        Matcher m = p.matcher(sqlTemplate);
        if (m.find()) {
            return STRICT_CODE_COLUMNS.contains(m.group(1).toLowerCase(Locale.ROOT));
        }
        return STRICT_CODE_COLUMNS.contains(tagName.toLowerCase(Locale.ROOT));
    }

    static String rewriteTagEqualityToIn(String sqlTemplate, String tagName) {
        String quoted = Pattern.quote(tagName);
        String step1 = sqlTemplate.replaceAll(
            "=\\s*\\{\\{\\s*" + quoted + "\\s*\\}\\}",
            "IN ({{" + tagName + "}})"
        );
        return step1.replaceAll(
            "=\\s*\\$\\{\\s*" + quoted + "\\s*\\}",
            "IN (\\${" + tagName + "})"
        );
    }

    private Map<String, Object> mergeComponentParameters(
        JsonNode parameterBindings,
        JsonNode requestParameters,
        JsonNode globalVariables
    ) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (parameterBindings != null && parameterBindings.isArray()) {
            for (JsonNode item : parameterBindings) {
                String name = firstText(item.path("name").asText(null));
                if (name == null) {
                    continue;
                }
                String varKey = firstText(item.path("variableKey").asText(null));
                String fallback = item.path("value").isNull() ? "" : item.path("value").asText("");
                if (varKey != null && globalVariables != null && globalVariables.isObject() && globalVariables.has(varKey)) {
                    merged.put(name, globalVariables.path(varKey).asText(""));
                } else {
                    merged.put(name, fallback);
                }
            }
        }
        if (globalVariables != null && globalVariables.isObject()) {
            globalVariables.fields().forEachRemaining(e -> merged.putIfAbsent(e.getKey(), e.getValue().asText("")));
        }
        if (requestParameters != null && requestParameters.isArray()) {
            for (JsonNode param : requestParameters) {
                String name = firstText(param.path("name").asText(null), param.path("slug").asText(null));
                if (name != null) {
                    JsonNode val = param.get("value");
                    merged.put(name, val == null || val.isNull() ? "" : val.asText(""));
                }
            }
        } else if (requestParameters != null && requestParameters.isObject()) {
            requestParameters.fields().forEachRemaining(e -> {
                JsonNode val = e.getValue();
                merged.put(e.getKey(), val == null || val.isNull() ? "" : val.asText(""));
            });
        }
        return merged;
    }

    private String extractRequestedGlobalDept(JsonNode globalVariables) {
        if (globalVariables == null || !globalVariables.isObject()) {
            return null;
        }
        var fields = globalVariables.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String normalized = entry.getKey().toLowerCase(Locale.ROOT).replace("-", "_");
            if (DEPT_PARAM_NAMES.contains(normalized)) {
                String val = firstText(entry.getValue().asText(null));
                if (val != null) {
                    return val;
                }
            }
        }
        return null;
    }

    private ObjectNode toObjectNode(Map<String, Object> map) {
        ObjectNode node = objectMapper.createObjectNode();
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            Object value = entry.getValue();
            if (value == null) {
                node.putNull(entry.getKey());
            } else if (value instanceof List<?> list) {
                ArrayNode arr = node.putArray(entry.getKey());
                for (Object item : list) {
                    if (item != null) {
                        arr.add(String.valueOf(item));
                    }
                }
            } else {
                node.put(entry.getKey(), String.valueOf(value));
            }
        }
        return node;
    }

    private ObjectNode buildNativeDatasetQuery(long databaseId, String sql) {
        ObjectNode ds = objectMapper.createObjectNode();
        ds.put("database", databaseId);
        ds.put("type", "native");
        ds.putObject("native").put("query", sql);
        return ds;
    }

    private JsonNode findComponentInPublishedVersion(AnalyticsScreenVersion version, String componentId) {
        JsonNode topLevel = findComponentInArrayJson(version.getComponentsJson(), componentId);
        if (topLevel != null) {
            return topLevel;
        }
        String pagesJson = version.getPagesJson();
        if (pagesJson != null && !pagesJson.isBlank()) {
            try {
                JsonNode pages = objectMapper.readTree(pagesJson);
                if (pages != null && pages.isArray()) {
                    for (JsonNode page : pages) {
                        JsonNode inPage = findComponentInNodeArray(page.path("components"), componentId);
                        if (inPage != null) {
                            return inPage;
                        }
                    }
                }
            } catch (Exception ignored) {
                // ignore malformed pagesJson
            }
        }
        return null;
    }

    private JsonNode findComponentInArrayJson(String json, String componentId) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return findComponentInNodeArray(objectMapper.readTree(json), componentId);
        } catch (Exception ignored) {
            return null;
        }
    }

    private JsonNode findComponentInNodeArray(JsonNode array, String componentId) {
        if (array == null || !array.isArray()) {
            return null;
        }
        for (JsonNode item : array) {
            if (item != null && item.isObject() && componentId.equals(item.path("id").asText(null))) {
                return item;
            }
        }
        return null;
    }

    private JsonNode resolveComponentDataSource(JsonNode componentNode, int drillDepth) {
        if (drillDepth > 0) {
            JsonNode levels = componentNode.path("drillDown").path("levels");
            if (levels.isArray() && drillDepth - 1 < levels.size()) {
                JsonNode level = levels.get(drillDepth - 1);
                if (level != null && level.has("dataSource") && level.get("dataSource").isObject()) {
                    return level.get("dataSource");
                }
            }
        }
        return componentNode.get("dataSource");
    }

    private static Set<String> extractTemplateTags(String sql) {
        Set<String> tags = new LinkedHashSet<>();
        Matcher m = TEMPLATE_TAG.matcher(sql == null ? "" : sql);
        while (m.find()) {
            String g1 = firstText(m.group(1));
            String g2 = firstText(m.group(2));
            String tag = g1 != null ? g1 : g2;
            if (tag != null) {
                tags.add(tag);
            }
        }
        return tags;
    }

    private static String stringifySingleParam(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof List<?> list) {
            return list.isEmpty() ? null : firstText(String.valueOf(list.getFirst()));
        }
        return firstText(String.valueOf(value));
    }

    private static String stripTrailingSemicolon(String sql) {
        if (sql == null) {
            return "";
        }
        return sql.replaceAll("\\s*[;；]+\\s*$", "").trim();
    }

    private static String resolveSharePassword(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String header = firstText(request.getHeader("X-DTS-Link-Password"));
        return header != null ? header : firstText(request.getParameter("password"));
    }

    private static String resolveClientIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String forwarded = firstText(request.getHeader("X-Forwarded-For"));
        if (forwarded != null) {
            return forwarded.split(",")[0].trim();
        }
        return firstText(request.getRemoteAddr());
    }

    private static String firstText(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private record DetectedDeptColumn(String expression, boolean strictCodeOnly, boolean injectInWhere) {}
    private record ScopedInjection(String sql, List<Object> bindings) {}

    record PreparedComponentSql(QueryExecutionFacade.PreparedQuery preparedQuery, PublishedQueryOutcome rejection) {
        static PreparedComponentSql ready(QueryExecutionFacade.PreparedQuery query) {
            return new PreparedComponentSql(query, null);
        }

        static PreparedComponentSql rejected(PublishedQueryOutcome rejection) {
            return new PreparedComponentSql(null, rejection);
        }
    }

    public record PublishedQueryOutcome(
        boolean succeeded,
        Map<String, Object> payload,
        HttpStatus errorStatus,
        String errorCode,
        String errorMessage
    ) {
        public static PublishedQueryOutcome ok(Map<String, Object> payload) {
            return new PublishedQueryOutcome(true, payload, HttpStatus.OK, null, null);
        }

        public static PublishedQueryOutcome error(HttpStatus status, String code, String message) {
            return new PublishedQueryOutcome(false, null, status, code, message);
        }
    }
}
