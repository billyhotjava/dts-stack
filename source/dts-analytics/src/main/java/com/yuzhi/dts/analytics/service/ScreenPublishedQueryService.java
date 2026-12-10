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

    private static final Set<String> STRICT_CODE_COLUMNS = Set.of(
        "dept_code",
        "resp_dept_code",
        "dept_id",
        "department_code",
        "org_code",
        "unit_code",
        "owner_dept_code"
    );

    private static final Set<String> KNOWN_DEPT_COLUMNS = Set.of(
        "dept_code",
        "resp_dept_code",
        "dept_id",
        "dept",
        "dept_name",
        "department",
        "department_code",
        "department_name",
        "lead_dept",
        "resp_unit",
        "owner_dept",
        "owner_dept_code",
        "org_code",
        "org_name",
        "unit_code",
        "unit_name",
        "research_lab"
    );

    private static final Map<String, String> KNOWN_TABLE_DEPT_COLUMN = Map.ofEntries(
        Map.entry("biz_dwd_project_node_v2", "dept"),
        Map.entry("ods_project_subject_domain_v2", "dept"),
        Map.entry("biz_dwd_project_node_enriched", "dept"),
        Map.entry("biz_dws_risk_monthly_v2", "dept"),
        Map.entry("biz_dwd_risk_info_v2", "dept"),
        Map.entry("biz_dws_quality_monthly_v2", "dept"),
        Map.entry("biz_dwd_quality_issue_v2", "dept"),
        Map.entry("biz_ads_eqp_tracking_board", "resp_unit"),
        Map.entry("biz_dwd_eqp_milestone", "resp_unit"),
        Map.entry("biz_dwd_eqp_payment", "resp_unit"),
        Map.entry("biz_ads_eqp_risk_board", "lead_dept"),
        Map.entry("biz_dws_eqp_risk_monthly", "lead_dept"),
        Map.entry("biz_ads_patent_board", "department_name"),
        Map.entry("biz_dws_patent_monthly", "department_name"),
        Map.entry("biz_dwd_budget", "dept_name"),
        Map.entry("biz_dwd_budget_v2", "research_lab"),
        Map.entry("biz_ads_research_fund_department", "dept_name")
    );

    private static final Map<String, BridgeDeptScope> KNOWN_TABLE_BRIDGE_DEPT_SCOPE = Map.of(
        "biz_ads_research_fund_status",
        new BridgeDeptScope("research_fund_id", "public.biz_ads_research_fund_department", "research_fund_id", "dept_name"),
        "biz_dwd_research_fund",
        new BridgeDeptScope("research_fund_id", "public.biz_ads_research_fund_department", "research_fund_id", "dept_name")
    );

    private static final Pattern TEMPLATE_TAG =
        Pattern.compile("\\{\\{\\s*([A-Za-z0-9_\\-]+)\\s*\\}\\}|\\$\\{\\s*([A-Za-z0-9_\\-]+)\\s*\\}");

    private static final Pattern FROM_OR_JOIN_TABLE_ALIAS = Pattern.compile(
        "(?i)\\b(from|join)\\s+((?:[A-Za-z_][A-Za-z0-9_]*\\.)?([A-Za-z_][A-Za-z0-9_]*))(?:\\s+(?:as\\s+)?([A-Za-z_][A-Za-z0-9_]*))?"
    );

    private static final Pattern CTE_DEFINITION = Pattern.compile(
        "(?i)(?:\\bwith(?:\\s+recursive)?|,)\\s*([A-Za-z_][A-Za-z0-9_]*)\\s+as\\s*\\("
    );

    private static final Set<String> SQL_CLAUSE_KEYWORDS = Set.of(
        "where", "group", "order", "having", "limit", "offset", "join", "left", "right", "inner", "full", "cross", "union", "on", "using", "natural", "lateral"
    );

    private static final Pattern QUALIFIED_DEPT_REF = Pattern.compile(
        "(?i)\\b([A-Za-z_][A-Za-z0-9_]*)\\.(dept_code|resp_dept_code|dept_id|dept_name|dept|department_code|department_name|department|lead_dept|resp_unit|owner_dept_code|owner_dept|org_code|org_name|unit_code|unit_name|research_lab)\\b"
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
            constraints,
            isDepartmentFilterDropdown(componentNode)
        );
        if (preparedComponent.rejection() != null) {
            return preparedComponent.rejection();
        }

        QueryExecutionFacade.PreparedQuery prepared = preparedComponent.preparedQuery();
        boolean effectiveSkipCache = skipCache || shouldSkipCache(dataSource);
        String contractChecksum = "screen-published:" + screen.getId() + ":v" + publishedVersion.getVersionNo() + ":" + componentId;
        AnalysisQueryGateway.GatewayExecution gatewayExecution = analysisQueryGateway.executePreparedWithPolicy(
            actor,
            prepared,
            AnalysisRequestContext.from(request),
            contractChecksum,
            constraints.maxResults(),
            scope.policyVersion(),
            effectiveSkipCache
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
        return prepareScopedComponentQuery(
            dataSource,
            publishedVersion,
            requestParameters,
            globalVariables,
            scope,
            constraints,
            false
        );
    }

    PreparedComponentSql prepareScopedComponentQuery(
        JsonNode dataSource,
        AnalyticsScreenVersion publishedVersion,
        JsonNode requestParameters,
        JsonNode globalVariables,
        ScreenDataScope scope,
        DatasetQueryService.DatasetConstraints constraints,
        boolean departmentFilterDropdown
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
        long databaseId = resolvePublishedDatabaseId(sqlConfig, publishedVersion);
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
            String allScopeTemplate = sqlTemplate;
            for (String deptTag : deptTags) {
                if (stringifySingleParam(filteredParams.get(deptTag)) == null) {
                    allScopeTemplate = neutralizeUnselectedDeptPredicateForAllScope(allScopeTemplate, deptTag);
                    filteredParams.remove(deptTag);
                }
            }
            ObjectNode paramsNode = toObjectNode(filteredParams);
            NativeQueryTemplateService.RenderedQuery rendered = nativeQueryTemplateService.render(allScopeTemplate, paramsNode);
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
        String requestedGlobalDept = departmentFilterDropdown ? null : extractRequestedGlobalDept(globalVariables);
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
            // Table-less constant / clock query (e.g. SELECT CURRENT_DATE or UNION ALL static options)
            return PreparedComponentSql.ready(base);
        }
        Set<String> cteNames = collectCteNames(sql);
        String scopeExempt = firstText(dataSource.path("scopeExempt").asText(null));
        if (isTopLevelDictionaryTableOnly(sql, cteNames)
            || ("DICTIONARY".equalsIgnoreCase(scopeExempt) && isDictionaryOnlySql(sql, cteNames))) {
            return PreparedComponentSql.ready(base);
        }

        DetectedDeptColumn deptColumn = detectDeptColumn(sql, dataSource, cteNames);
        if (deptColumn != null) {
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
                    deptColumn.buildPredicate(placeholders),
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

        PreparedComponentSql subqueryScoped =
            tryRewriteKnownBaseTablesInSubqueries(base, sql, scope, requestedDept, cteNames);
        if (subqueryScoped != null) {
            return subqueryScoped;
        }

        return PreparedComponentSql.rejected(
            PublishedQueryOutcome.error(
                HttpStatus.FORBIDDEN,
                "SEC_SCOPE_COLUMN_UNRESOLVED",
                "组件查询未声明部门范围字段，已拒绝跨部门读取"
            )
        );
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

    private static boolean hasTopLevelUnion(String topLevelMasked) {
        return Pattern.compile("\\bunion\\b").matcher(topLevelMasked).find();
    }

    private static boolean hasTopLevelDerivedFrom(String sql) {
        String quotesMasked = maskQuotesOnly(sql);
        int depth = 0;
        for (int i = 0; i < quotesMasked.length(); i++) {
            char ch = quotesMasked.charAt(i);
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0 && (ch == 'f' || ch == 'F') && i + 4 <= quotesMasked.length()) {
                boolean prevBoundary = i == 0 || !Character.isLetterOrDigit(quotesMasked.charAt(i - 1)) && quotesMasked.charAt(i - 1) != '_';
                String word = quotesMasked.substring(i, i + 4);
                boolean nextBoundary = i + 4 == quotesMasked.length()
                    || (!Character.isLetterOrDigit(quotesMasked.charAt(i + 4)) && quotesMasked.charAt(i + 4) != '_');
                if (prevBoundary && nextBoundary && "from".equalsIgnoreCase(word)) {
                    int j = i + 4;
                    while (j < quotesMasked.length() && Character.isWhitespace(quotesMasked.charAt(j))) {
                        j++;
                    }
                    if (j < quotesMasked.length() && quotesMasked.charAt(j) == '(') {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static String maskQuotesOnly(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        boolean singleQuote = false;
        boolean doubleQuote = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (singleQuote) {
                if (ch == '\'' && (i + 1 >= sql.length() || sql.charAt(i + 1) != '\'')) {
                    singleQuote = false;
                } else if (ch == '\'') {
                    out.append(' ');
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
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    /**
     * Masks string/identifier quotes AND non-query parenthesized expressions (such as
     * {@code EXTRACT(YEAR FROM d.col)} or {@code TRIM(BOTH ' ' FROM x)}), while keeping
     * subquery blocks {@code (SELECT ...)} / {@code (WITH ...)} intact for table scanning.
     */
    private static String maskQuotesAndScalarParens(String sql) {
        String quotesMasked = maskQuotesOnly(sql);
        StringBuilder out = new StringBuilder(quotesMasked);
        java.util.ArrayDeque<Boolean> parenIsSubquery = new java.util.ArrayDeque<>();
        int scalarDepth = 0;
        for (int i = 0; i < out.length(); i++) {
            char ch = out.charAt(i);
            if (ch == '(') {
                boolean isSubquery = scalarDepth == 0 && startsWithSelectOrWith(out, i + 1);
                parenIsSubquery.push(isSubquery);
                if (!isSubquery) {
                    scalarDepth++;
                    out.setCharAt(i, ' ');
                }
            } else if (ch == ')') {
                boolean wasSubquery = parenIsSubquery.isEmpty() || parenIsSubquery.pop();
                if (!wasSubquery) {
                    scalarDepth = Math.max(0, scalarDepth - 1);
                    out.setCharAt(i, ' ');
                }
            } else if (scalarDepth > 0) {
                out.setCharAt(i, ' ');
            }
        }
        return out.toString();
    }

    private static boolean startsWithSelectOrWith(CharSequence text, int startIdx) {
        int i = startIdx;
        while (i < text.length() && (Character.isWhitespace(text.charAt(i)) || text.charAt(i) == '(')) {
            i++;
        }
        if (i + 6 <= text.length() && "select".equalsIgnoreCase(text.subSequence(i, i + 6).toString())) {
            return i + 6 == text.length() || !Character.isLetterOrDigit(text.charAt(i + 6)) && text.charAt(i + 6) != '_';
        }
        if (i + 4 <= text.length() && "with".equalsIgnoreCase(text.subSequence(i, i + 4).toString())) {
            return i + 4 == text.length() || !Character.isLetterOrDigit(text.charAt(i + 4)) && text.charAt(i + 4) != '_';
        }
        return false;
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
                    out.append(' ');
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

    private static Set<String> collectCteNames(String sql) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = CTE_DEFINITION.matcher(maskQuotesOnly(sql));
        while (m.find()) {
            String cte = firstText(m.group(1));
            if (cte != null) {
                out.add(cte.toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static boolean isPrecededByDistinct(String text, int keywordStart) {
        int end = keywordStart;
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        int start = end;
        while (start > 0 && (Character.isLetterOrDigit(text.charAt(start - 1)) || text.charAt(start - 1) == '_')) {
            start--;
        }
        return end > start && "distinct".equalsIgnoreCase(text.substring(start, end));
    }

    private DetectedDeptColumn detectDeptColumn(String sql, JsonNode dataSource, Set<String> cteNames) {
        String topLevelMasked = maskQuotesAndParens(sql);
        boolean topUnion = hasTopLevelUnion(topLevelMasked);
        boolean topDerived = hasTopLevelDerivedFrom(sql);

        String explicitField = firstText(dataSource.path("securityField").asText(null));
        if (explicitField != null && explicitField.matches("[A-Za-z_][A-Za-z0-9_.]*")) {
            String bare = explicitField.contains(".")
                ? explicitField.substring(explicitField.lastIndexOf('.') + 1)
                : explicitField;
            return new DetectedDeptColumn(
                explicitField,
                STRICT_CODE_COLUMNS.contains(bare.toLowerCase(Locale.ROOT)),
                !topUnion && !topDerived
            );
        }

        if (topUnion || topDerived) {
            return null;
        }

        boolean topReferencesCte = false;
        Matcher tableMatcher = FROM_OR_JOIN_TABLE_ALIAS.matcher(topLevelMasked);
        while (tableMatcher.find()) {
            if (isPrecededByDistinct(topLevelMasked, tableMatcher.start())) {
                continue;
            }
            String table = tableMatcher.group(3).toLowerCase(Locale.ROOT);
            if (cteNames.contains(table)) {
                topReferencesCte = true;
                continue;
            }
            String origAlias = tableMatcher.group(4) == null
                ? null
                : sql.substring(tableMatcher.start(4), tableMatcher.end(4));
            if (origAlias != null && SQL_CLAUSE_KEYWORDS.contains(origAlias.toLowerCase(Locale.ROOT))) {
                origAlias = null;
            }
            BridgeDeptScope bridgeScope = KNOWN_TABLE_BRIDGE_DEPT_SCOPE.get(table);
            if (bridgeScope != null) {
                return new DetectedDeptColumn(
                    null,
                    STRICT_CODE_COLUMNS.contains(bridgeScope.bridgeDeptColumn()),
                    true,
                    bridgeScope,
                    origAlias
                );
            }
            String knownCol = KNOWN_TABLE_DEPT_COLUMN.get(table);
            if (knownCol != null) {
                String expr = (origAlias != null && !origAlias.isBlank()) ? origAlias + "." + knownCol : knownCol;
                return new DetectedDeptColumn(expr, STRICT_CODE_COLUMNS.contains(knownCol), true);
            }
        }

        if (topReferencesCte) {
            return null;
        }

        Matcher qualified = QUALIFIED_DEPT_REF.matcher(topLevelMasked);
        if (qualified.find()) {
            String origAlias = sql.substring(qualified.start(1), qualified.end(1));
            String origCol = sql.substring(qualified.start(2), qualified.end(2));
            return new DetectedDeptColumn(
                origAlias + "." + origCol,
                STRICT_CODE_COLUMNS.contains(origCol.toLowerCase(Locale.ROOT)),
                true
            );
        }

        for (String col : KNOWN_DEPT_COLUMNS) {
            if (Pattern.compile("(?i)\\b" + Pattern.quote(col) + "\\b").matcher(topLevelMasked).find()) {
                return new DetectedDeptColumn(col, STRICT_CODE_COLUMNS.contains(col), true);
            }
        }
        return null;
    }

    private PreparedComponentSql tryRewriteKnownBaseTablesInSubqueries(
        QueryExecutionFacade.PreparedQuery base,
        String sql,
        ScreenDataScope scope,
        String requestedDept,
        Set<String> cteNames
    ) {
        String scanText = maskQuotesAndScalarParens(sql);
        Matcher m = FROM_OR_JOIN_TABLE_ALIAS.matcher(scanText);
        record TableMatch(
            int start,
            int end,
            String keyword,
            String fullTable,
            String bareTable,
            String alias,
            String deptCol,
            BridgeDeptScope bridgeScope
        ) {}
        List<TableMatch> matches = new ArrayList<>();
        while (m.find()) {
            if (isPrecededByDistinct(scanText, m.start())) {
                continue;
            }
            String bareLower = m.group(3).toLowerCase(Locale.ROOT);
            if (cteNames.contains(bareLower) || isDictionaryTableName(bareLower)) {
                continue;
            }
            BridgeDeptScope bridgeScope = KNOWN_TABLE_BRIDGE_DEPT_SCOPE.get(bareLower);
            String deptCol = KNOWN_TABLE_DEPT_COLUMN.get(bareLower);
            if (bridgeScope == null && deptCol == null) {
                // Unknown physical table without declared department column: fail closed
                return null;
            }
            String keyword = sql.substring(m.start(1), m.end(1));
            String fullTable = sql.substring(m.start(2), m.end(2));
            String bareOrig = sql.substring(m.start(3), m.end(3));
            String rawAlias = m.group(4) == null ? null : sql.substring(m.start(4), m.end(4));
            int matchEnd = m.end();
            if (rawAlias != null && SQL_CLAUSE_KEYWORDS.contains(rawAlias.toLowerCase(Locale.ROOT))) {
                matchEnd = m.end(2);
                rawAlias = null;
            }
            matches.add(new TableMatch(m.start(), matchEnd, keyword, fullTable, bareOrig, rawAlias, deptCol, bridgeScope));
        }
        if (matches.isEmpty()) {
            return null;
        }

        List<Object> safeExisting = base.bindings() == null ? List.of() : base.bindings();
        List<Object> mergedBindings = new ArrayList<>();
        StringBuilder rewritten = new StringBuilder(sql.length() + matches.size() * 96);
        int cursor = 0;
        int bindingCursor = 0;

        for (TableMatch tm : matches) {
            String segment = sql.substring(cursor, tm.start());
            int segPlaceholders = countPlaceholdersOutsideQuotes(segment);
            int nextBindingCursor = Math.min(bindingCursor + segPlaceholders, safeExisting.size());
            mergedBindings.addAll(safeExisting.subList(bindingCursor, nextBindingCursor));
            bindingCursor = nextBindingCursor;

            String effectiveDeptCol = tm.bridgeScope() != null ? tm.bridgeScope().bridgeDeptColumn() : tm.deptCol();
            boolean strictCodeOnly = STRICT_CODE_COLUMNS.contains(effectiveDeptCol.toLowerCase(Locale.ROOT));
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
            String placeholders = String.join(", ", java.util.Collections.nCopies(effectiveValues.size(), "?"));
            String effectiveAlias = (tm.alias() != null && !tm.alias().isBlank()) ? tm.alias() : tm.bareTable();

            if (tm.bridgeScope() != null) {
                BridgeDeptScope bridge = tm.bridgeScope();
                rewritten.append(segment)
                    .append(tm.keyword())
                    .append(" (SELECT * FROM ")
                    .append(tm.fullTable())
                    .append(" _dts_base WHERE EXISTS (SELECT 1 FROM ")
                    .append(bridge.bridgeTable())
                    .append(" _dts_dept WHERE _dts_dept.")
                    .append(bridge.bridgeKeyColumn())
                    .append(" = _dts_base.")
                    .append(bridge.keyColumn())
                    .append(" AND _dts_dept.")
                    .append(bridge.bridgeDeptColumn())
                    .append(" IN (")
                    .append(placeholders)
                    .append("))) ")
                    .append(effectiveAlias);
            } else {
                rewritten.append(segment)
                    .append(tm.keyword())
                    .append(" (SELECT * FROM ")
                    .append(tm.fullTable())
                    .append(" WHERE ")
                    .append(tm.deptCol())
                    .append(" IN (")
                    .append(placeholders)
                    .append(")) ")
                    .append(effectiveAlias);
            }
            mergedBindings.addAll(effectiveValues);
            cursor = tm.end();
        }

        rewritten.append(sql.substring(cursor));
        if (bindingCursor < safeExisting.size()) {
            mergedBindings.addAll(safeExisting.subList(bindingCursor, safeExisting.size()));
        }

        return PreparedComponentSql.ready(new QueryExecutionFacade.PreparedQuery(
            base.databaseId(),
            "native",
            rewritten.toString(),
            List.copyOf(mergedBindings),
            null,
            base.constraints()
        ));
    }

    private static boolean isTopLevelDictionaryTableOnly(String sql, Set<String> cteNames) {
        if (hasTopLevelDerivedFrom(sql)) {
            return false;
        }
        String topLevelMasked = maskQuotesAndParens(sql);
        if (hasTopLevelUnion(topLevelMasked)) {
            return false;
        }
        Matcher m = FROM_OR_JOIN_TABLE_ALIAS.matcher(topLevelMasked);
        boolean found = false;
        while (m.find()) {
            if (isPrecededByDistinct(topLevelMasked, m.start())) {
                continue;
            }
            String table = m.group(3).toLowerCase(Locale.ROOT);
            if (cteNames.contains(table) || !isDictionaryTableName(table)) {
                return false;
            }
            found = true;
        }
        return found;
    }

    private static boolean isDictionaryOnlySql(String sql, Set<String> cteNames) {
        String scanText = maskQuotesAndScalarParens(sql);
        Matcher m = FROM_OR_JOIN_TABLE_ALIAS.matcher(scanText);
        boolean found = false;
        while (m.find()) {
            if (isPrecededByDistinct(scanText, m.start())) {
                continue;
            }
            String table = m.group(3).toLowerCase(Locale.ROOT);
            if (cteNames.contains(table)) {
                continue;
            }
            if (!isDictionaryTableName(table)) {
                return false;
            }
            found = true;
        }
        return found;
    }

    private static boolean isDictionaryTableName(String lowerTable) {
        return lowerTable.startsWith("dim_") || lowerTable.startsWith("std_") || lowerTable.startsWith("dict_");
    }

    private long resolvePublishedDatabaseId(JsonNode sqlConfig, AnalyticsScreenVersion publishedVersion) {
        long direct = sqlConfig.path("databaseId").asLong(sqlConfig.path("connectionId").asLong(0));
        if (direct > 0) {
            return direct;
        }
        String rawDb = firstText(sqlConfig.path("databaseId").asText(null), sqlConfig.path("connectionId").asText(null));
        if (rawDb == null || !rawDb.toUpperCase(Locale.ROOT).contains("DATABASE_ID") || publishedVersion == null) {
            return 0;
        }
        Set<Long> siblingDbIds = new LinkedHashSet<>();
        collectComponentDatabaseIds(publishedVersion.getComponentsJson(), siblingDbIds);
        if (siblingDbIds.size() == 1) {
            return siblingDbIds.iterator().next();
        }
        return 0;
    }

    private void collectComponentDatabaseIds(String componentsJson, Set<Long> out) {
        if (componentsJson == null || componentsJson.isBlank()) {
            return;
        }
        try {
            JsonNode arr = objectMapper.readTree(componentsJson);
            if (arr != null && arr.isArray()) {
                for (JsonNode item : arr) {
                    JsonNode ds = item == null ? null : item.get("dataSource");
                    JsonNode sc = ds != null && ds.has("sqlConfig") ? ds.get("sqlConfig")
                        : (ds != null ? ds.get("databaseConfig") : null);
                    if (sc != null && sc.isObject()) {
                        long id = sc.path("databaseId").asLong(sc.path("connectionId").asLong(0));
                        if (id > 0) {
                            out.add(id);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // ignore malformed JSON
        }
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

    /**
     * Only invoked for verified {@code scope=ALL} viewers when no department filter was selected.
     * Neutralizes mandatory (non-optional) {@code col IN ({{deptTag}})} / {@code col = {{deptTag}}}
     * predicates to {@code 1 = 1} while preserving optional {@code [[...]]} blocks for standard template handling.
     */
    static String neutralizeUnselectedDeptPredicateForAllScope(String sqlTemplate, String tagName) {
        if (sqlTemplate == null || sqlTemplate.isBlank()) {
            return sqlTemplate;
        }
        String quoted = Pattern.quote(tagName);
        Pattern predicate = Pattern.compile(
            "(?i)(?:\"?[A-Za-z_][A-Za-z0-9_]*\"?\\.)?\"?[A-Za-z_][A-Za-z0-9_]*\"?\\s*"
                + "(?:in\\s*\\(\\s*(?:\\{\\{\\s*" + quoted + "\\s*\\}\\}|\\$\\{\\s*" + quoted + "\\s*\\})\\s*\\)"
                + "|=\\s*(?:\\{\\{\\s*" + quoted + "\\s*\\}\\}|\\$\\{\\s*" + quoted + "\\s*\\}))"
        );
        Pattern optionalBlock = Pattern.compile("\\[\\[[\\s\\S]*?\\]\\]");
        Matcher opt = optionalBlock.matcher(sqlTemplate);
        StringBuilder out = new StringBuilder(sqlTemplate.length());
        int cursor = 0;
        while (opt.find()) {
            String outside = sqlTemplate.substring(cursor, opt.start());
            out.append(predicate.matcher(outside).replaceAll("1 = 1"));
            out.append(sqlTemplate, opt.start(), opt.end());
            cursor = opt.end();
        }
        String tail = sqlTemplate.substring(cursor);
        out.append(predicate.matcher(tail).replaceAll("1 = 1"));
        return out.toString();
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

    private static boolean shouldSkipCache(JsonNode dataSource) {
        if (dataSource == null || !dataSource.isObject()) {
            return false;
        }
        JsonNode sqlConfig = dataSource.has("sqlConfig") && dataSource.get("sqlConfig").isObject()
            ? dataSource.get("sqlConfig")
            : dataSource.get("databaseConfig");
        return sqlConfig != null && sqlConfig.isObject() && sqlConfig.path("skipCache").asBoolean(false);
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

    private static boolean isDepartmentFilterDropdown(JsonNode componentNode) {
        if (componentNode == null || !componentNode.isObject()) {
            return false;
        }
        String type = firstText(componentNode.path("type").asText(null));
        if (!"filter-select".equalsIgnoreCase(type)) {
            return false;
        }
        String variableKey = firstText(componentNode.path("config").path("variableKey").asText(null));
        if (variableKey == null) {
            return false;
        }
        return DEPT_PARAM_NAMES.contains(variableKey.toLowerCase(Locale.ROOT).replace("-", "_"));
    }

    private record BridgeDeptScope(
        String keyColumn,
        String bridgeTable,
        String bridgeKeyColumn,
        String bridgeDeptColumn
    ) {}

    private record DetectedDeptColumn(
        String expression,
        boolean strictCodeOnly,
        boolean injectInWhere,
        BridgeDeptScope bridge,
        String tableAlias
    ) {
        DetectedDeptColumn(String expression, boolean strictCodeOnly, boolean injectInWhere) {
            this(expression, strictCodeOnly, injectInWhere, null, null);
        }

        String buildPredicate(String placeholders) {
            if (bridge != null) {
                String keyExpr = (tableAlias != null && !tableAlias.isBlank())
                    ? tableAlias + "." + bridge.keyColumn()
                    : bridge.keyColumn();
                return "EXISTS (SELECT 1 FROM " + bridge.bridgeTable()
                    + " _dts_dept WHERE _dts_dept." + bridge.bridgeKeyColumn() + " = " + keyExpr
                    + " AND _dts_dept." + bridge.bridgeDeptColumn() + " IN (" + placeholders + "))";
            }
            return expression + " IN (" + placeholders + ")";
        }
    }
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
