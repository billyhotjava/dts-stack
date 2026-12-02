package com.yuzhi.dts.platform.service.services;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogRowFilterRule;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.security.policy.DataLevelSqlHelper;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.security.CatalogMaskingService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.service.security.DatasetSecurityMetadataResolver;
import com.yuzhi.dts.platform.service.security.DatasetSqlBuilder;
import com.yuzhi.dts.platform.service.services.dto.ApiFieldDto;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class SvcApiQueryService {

    private static final int LIMIT_DEFAULT = 100;
    private static final int LIMIT_MAX = 5000;
    private static final int PREVIEW_LIMIT = 10;
    private static final int BATCH_MAX = 50;
    private static final int FILTER_VALUES_MAX = 50;
    private static final Set<String> WRITABLE_JDBC_TYPES = Set.of(
        "POSTGRES",
        "POSTGRESQL",
        "PG",
        "MYSQL",
        "MARIADB",
        "ORACLE",
        "DM",
        "DAMENG",
        "SQLSERVER",
        "MSSQL",
        "KINGBASE",
        "OPENGAUSS",
        "GAUSSDB",
        "JDBC",
        "H2"
    );

    private static final List<String> EXTERNAL_CONSUMER_ROLES = List.of(
        AuthoritiesConstants.SERVICE_INTERNAL,
        AuthoritiesConstants.USER,
        AuthoritiesConstants.EMPLOYEE,
        AuthoritiesConstants.DEPT_DATA_OWNER,
        AuthoritiesConstants.DEPT_LEADER,
        "ROLE_DATA_CONSUMER",
        "ROLE_ANALYST",
        "ROLE_EXTERNAL_APP"
    );

    private final SvcApiRepository apiRepository;
    private final CatalogDatasetRepository datasetRepository;
    private final DatasetSecurityMetadataResolver metadataResolver;
    private final DatasetSqlBuilder datasetSqlBuilder;
    private final QueryGateway queryGateway;
    private final CatalogMaskingService maskingService;
    private final SvcApiMetricService metricService;
    private final ObjectMapper objectMapper;
    private final InfraDataSourceRepository infraDataSourceRepository;
    private final JdbcSqlExecutor jdbcSqlExecutor;
    private final DatasetRowColumnPolicyEvaluator policyEvaluator;
    private final CatalogRowFilterRuleRepository rowFilterRuleRepository;

    public record QueryResult(UUID apiId, Map<String, Object> payload, int maskedColumns) {}

    private record PreparedWriteStatement(
        String sql,
        List<Object> params,
        @Nullable String pkExistsSql,
        @Nullable Object pkValue,
        boolean guardedByLevelOnly
    ) {}

    public SvcApiQueryService(
        SvcApiRepository apiRepository,
        CatalogDatasetRepository datasetRepository,
        DatasetSecurityMetadataResolver metadataResolver,
        DatasetSqlBuilder datasetSqlBuilder,
        QueryGateway queryGateway,
        CatalogMaskingService maskingService,
        SvcApiMetricService metricService,
        ObjectMapper objectMapper
    ) {
        this(
            apiRepository,
            datasetRepository,
            metadataResolver,
            datasetSqlBuilder,
            queryGateway,
            maskingService,
            metricService,
            objectMapper,
            null,
            null,
            null,
            null
        );
    }

    public SvcApiQueryService(
        SvcApiRepository apiRepository,
        CatalogDatasetRepository datasetRepository,
        DatasetSecurityMetadataResolver metadataResolver,
        DatasetSqlBuilder datasetSqlBuilder,
        QueryGateway queryGateway,
        CatalogMaskingService maskingService,
        SvcApiMetricService metricService,
        ObjectMapper objectMapper,
        @Nullable InfraDataSourceRepository infraDataSourceRepository,
        @Nullable JdbcSqlExecutor jdbcSqlExecutor
    ) {
        this(
            apiRepository,
            datasetRepository,
            metadataResolver,
            datasetSqlBuilder,
            queryGateway,
            maskingService,
            metricService,
            objectMapper,
            infraDataSourceRepository,
            jdbcSqlExecutor,
            null,
            null
        );
    }

    public SvcApiQueryService(
        SvcApiRepository apiRepository,
        CatalogDatasetRepository datasetRepository,
        DatasetSecurityMetadataResolver metadataResolver,
        DatasetSqlBuilder datasetSqlBuilder,
        QueryGateway queryGateway,
        CatalogMaskingService maskingService,
        SvcApiMetricService metricService,
        ObjectMapper objectMapper,
        @Nullable InfraDataSourceRepository infraDataSourceRepository,
        @Nullable JdbcSqlExecutor jdbcSqlExecutor,
        @Nullable DatasetRowColumnPolicyEvaluator policyEvaluator
    ) {
        this(
            apiRepository,
            datasetRepository,
            metadataResolver,
            datasetSqlBuilder,
            queryGateway,
            maskingService,
            metricService,
            objectMapper,
            infraDataSourceRepository,
            jdbcSqlExecutor,
            policyEvaluator,
            null
        );
    }

    @Autowired
    public SvcApiQueryService(
        SvcApiRepository apiRepository,
        CatalogDatasetRepository datasetRepository,
        DatasetSecurityMetadataResolver metadataResolver,
        DatasetSqlBuilder datasetSqlBuilder,
        QueryGateway queryGateway,
        CatalogMaskingService maskingService,
        SvcApiMetricService metricService,
        ObjectMapper objectMapper,
        @Nullable InfraDataSourceRepository infraDataSourceRepository,
        @Nullable JdbcSqlExecutor jdbcSqlExecutor,
        @Nullable DatasetRowColumnPolicyEvaluator policyEvaluator,
        @Nullable CatalogRowFilterRuleRepository rowFilterRuleRepository
    ) {
        this.apiRepository = apiRepository;
        this.datasetRepository = datasetRepository;
        this.metadataResolver = metadataResolver;
        this.datasetSqlBuilder = datasetSqlBuilder;
        this.queryGateway = queryGateway;
        this.maskingService = maskingService;
        this.metricService = metricService;
        this.objectMapper = objectMapper;
        this.infraDataSourceRepository = infraDataSourceRepository;
        this.jdbcSqlExecutor = jdbcSqlExecutor;
        this.policyEvaluator = policyEvaluator;
        this.rowFilterRuleRepository = rowFilterRuleRepository;
    }

    /**
     * External call forwarded by dts-dataservice (Sprint110 F6). Authentication, IP allowlist, grants and rate limits are
     * enforced there; this only runs published APIs and counts the call on the API's hourly metrics.
     */
    @Transactional
    public QueryResult query(String apiCode, Map<String, Object> request, DataApiCaller caller) {
        return query(apiCode, request, caller, null);
    }

    @Transactional
    public QueryResult query(String apiCode, Map<String, Object> request, DataApiCaller caller, @Nullable String activeDept) {
        SvcApi api = apiRepository
            .findFirstByCodeIgnoreCase(apiCode)
            .filter(SvcApiQueryService::isPublished)
            .orElseThrow(DataApiQueryException::notFound);
        QueryResult result = execute(api, request, caller, LIMIT_MAX, activeDept);
        metricService.recordCall(api.getId(), result.maskedColumns(), false);
        return result;
    }

    /** Management-page preview: real rows for any status, first {@value #PREVIEW_LIMIT} only, not counted. */
    @Transactional(readOnly = true)
    public QueryResult preview(UUID apiId, Map<String, Object> request, DataApiCaller caller) {
        return preview(apiId, request, caller, null);
    }

    @Transactional(readOnly = true)
    public QueryResult preview(UUID apiId, Map<String, Object> request, DataApiCaller caller, @Nullable String activeDept) {
        SvcApi api = apiRepository.findById(apiId).orElseThrow(DataApiQueryException::notFound);
        return execute(api, request, caller, PREVIEW_LIMIT, activeDept);
    }

    @Transactional
    public Map<String, Object> batchQuery(String apiCode, List<Map<String, Object>> batch, DataApiCaller caller) {
        if (batch == null) {
            batch = List.of();
        }
        if (batch.size() > BATCH_MAX) {
            throw DataApiQueryException.badRequest("批量查询条数超过限制：" + BATCH_MAX);
        }
        List<Map<String, Object>> results = new ArrayList<>();
        int maskedSum = 0;
        for (int i = 0; i < batch.size(); i++) {
            QueryResult qr = query(apiCode, batch.get(i), caller);
            maskedSum += qr.maskedColumns();
            results.add(Map.of("index", i, "data", qr.payload()));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("count", results.size());
        payload.put("maskedColumns", maskedSum);
        payload.put("results", results);
        return payload;
    }

    @Transactional
    public Map<String, Object> write(String apiCode, Map<String, Object> body, DataApiCaller caller) {
        SvcApi api = apiRepository
            .findFirstByCodeIgnoreCase(apiCode)
            .filter(SvcApiQueryService::isPublished)
            .orElseThrow(DataApiQueryException::notFound);
        if (!Boolean.TRUE.equals(api.getAllowWrite())) {
            throw DataApiQueryException.writeNotAllowed("该数据接口未开启写入权限");
        }
        requireLevelWithin(api, caller);
        if (api.getDatasetId() == null) {
            throw DataApiQueryException.notReady("接口未绑定数据集");
        }
        CatalogDataset dataset = datasetRepository
            .findById(api.getDatasetId())
            .orElseThrow(() -> DataApiQueryException.notReady("接口绑定的数据集不存在"));
        InfraDataSource targetDataSource = resolveWritableDataSource(dataset);

        Set<String> writableCols = parseWritableColumns(api.getWritableColumnsJson());
        if (writableCols.isEmpty()) {
            throw DataApiQueryException.notReady("接口未配置可写入字段白名单");
        }
        String pk = trimToNull(api.getWritePrimaryKey());
        if (pk != null) {
            ensureSafeIdentifier(pk);
        }

        Map<String, Object> req = body != null ? body : Map.of();
        String mode = req.get("mode") != null ? String.valueOf(req.get("mode")).trim().toUpperCase(Locale.ROOT) : "INSERT";
        if (!"INSERT".equals(mode) && !"UPDATE".equals(mode)) {
            throw DataApiQueryException.badRequest("mode 仅支持 INSERT 或 UPDATE");
        }
        if ("UPDATE".equals(mode) && pk == null) {
            throw DataApiQueryException.notReady("UPDATE 写入须配置 writePrimaryKey 主键列");
        }

        List<Map<String, Object>> rows = extractWriteRows(req);
        if (rows.isEmpty()) {
            throw DataApiQueryException.badRequest("写入数据 row / rows 不能为空");
        }
        if (rows.size() > 200) {
            throw DataApiQueryException.badRequest("单次写入最多 200 行");
        }

        DatasetSecurityMetadataResolver.ResolvedColumn dataLevelCol =
            caller != null && caller.maxLevel() != null && metadataResolver != null
                ? metadataResolver.findDataLevelColumnInfo(dataset).orElse(null)
                : null;
        String dataLevelGuard = null;
        if (dataLevelCol != null && StringUtils.hasText(dataLevelCol.name())) {
            String levelExpr = datasetSqlBuilder.quoteColumn(dataset, dataLevelCol.name());
            List<DataLevel> allowed = Arrays
                .stream(DataLevel.values())
                .filter(level -> level.rank() <= caller.maxLevel().rank())
                .toList();
            String levelPredicate = DataLevelSqlHelper.buildPredicate(levelExpr, allowed, dataLevelCol.numeric());
            if (!StringUtils.hasText(levelPredicate)) {
                throw new IllegalStateException("无法生成数据密级过滤条件");
            }
            dataLevelGuard = "(" + levelExpr + " IS NULL OR " + levelPredicate + ")";
        }
        List<String> updateRowFilterPredicates = "UPDATE".equals(mode)
            ? resolveEffectiveRowFilterPredicates(dataset, caller)
            : List.of();
        List<String> updateGuards = new ArrayList<>();
        if (dataLevelGuard != null) {
            updateGuards.add(dataLevelGuard);
        }
        for (String rowFilterExpr : updateRowFilterPredicates) {
            updateGuards.add("(" + rowFilterExpr + ")");
        }
        boolean guardedByLevelOnly = dataLevelGuard != null && updateRowFilterPredicates.isEmpty();

        String tableRef = qualifyDatasetTable(dataset);
        List<PreparedWriteStatement> statements = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            if (row == null || row.isEmpty()) {
                throw DataApiQueryException.badRequest("写入行不能为空对象");
            }
            if (dataLevelCol != null && StringUtils.hasText(dataLevelCol.name())) {
                for (Map.Entry<String, Object> e : row.entrySet()) {
                    if (e.getKey() != null && dataLevelCol.name().equalsIgnoreCase(e.getKey().trim()) && e.getValue() != null) {
                        DataLevel targetLevel = DataLevel.normalize(String.valueOf(e.getValue()));
                        if (targetLevel != null && targetLevel.rank() > caller.maxLevel().rank()) {
                            throw DataApiQueryException.levelNotAllowed();
                        }
                    }
                }
            }
            if ("INSERT".equals(mode)) {
                List<String> cols = new ArrayList<>();
                List<Object> params = new ArrayList<>();
                for (Map.Entry<String, Object> e : row.entrySet()) {
                    String col = trimToNull(e.getKey());
                    if (col == null || !writableCols.contains(col)) {
                        throw DataApiQueryException.badRequest("字段不在可写白名单内：" + e.getKey());
                    }
                    ensureSafeIdentifier(col);
                    cols.add(datasetSqlBuilder.quoteColumn(dataset, col));
                    params.add(e.getValue());
                }
                if (cols.isEmpty()) {
                    throw DataApiQueryException.badRequest("没有可写入的有效字段");
                }
                String placeholders = String.join(", ", java.util.Collections.nCopies(cols.size(), "?"));
                String sql = "INSERT INTO " + tableRef + " (" + String.join(", ", cols) + ") VALUES (" + placeholders + ")";
                statements.add(new PreparedWriteStatement(sql, params, null, null, false));
            } else {
                Object pkValue = row.get(pk);
                if (pkValue == null || String.valueOf(pkValue).isBlank()) {
                    throw DataApiQueryException.badRequest("UPDATE 写入必须提供主键字段：" + pk);
                }
                List<String> sets = new ArrayList<>();
                List<Object> params = new ArrayList<>();
                for (Map.Entry<String, Object> e : row.entrySet()) {
                    String col = trimToNull(e.getKey());
                    if (col == null) continue;
                    if (col.equals(pk)) continue;
                    if (!writableCols.contains(col)) {
                        throw DataApiQueryException.badRequest("字段不在可写白名单内：" + col);
                    }
                    ensureSafeIdentifier(col);
                    sets.add(datasetSqlBuilder.quoteColumn(dataset, col) + " = ?");
                    params.add(e.getValue());
                }
                if (sets.isEmpty()) {
                    throw DataApiQueryException.badRequest("UPDATE 至少需要一个非主键可写字段");
                }
                params.add(pkValue);
                String quotedPk = datasetSqlBuilder.quoteColumn(dataset, pk);
                StringBuilder where = new StringBuilder(quotedPk).append(" = ?");
                for (String guard : updateGuards) {
                    where.append(" AND ").append(guard);
                }
                String sql = "UPDATE " + tableRef + " SET " + String.join(", ", sets) + " WHERE " + where;
                String pkExistsSql = updateGuards.isEmpty() ? null : ("SELECT 1 FROM " + tableRef + " WHERE " + quotedPk + " = ?");
                statements.add(new PreparedWriteStatement(sql, params, pkExistsSql, pkValue, guardedByLevelOnly));
            }
        }

        int affectedTotal = executeWriteStatements(targetDataSource, statements);

        metricService.recordCall(api.getId(), 0, false);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", api.getCode());
        resp.put("mode", mode);
        resp.put("affectedRows", affectedTotal);
        resp.put("datasourceId", targetDataSource.getId() != null ? targetDataSource.getId().toString() : null);
        return resp;
    }

    private InfraDataSource resolveWritableDataSource(CatalogDataset dataset) {
        if (dataset.getSourceId() == null) {
            throw DataApiQueryException.notReady("数据集未绑定目标数据源，拒绝写入");
        }
        if (infraDataSourceRepository == null || jdbcSqlExecutor == null) {
            throw DataApiQueryException.notReady("目标数据源写入执行器未初始化");
        }
        InfraDataSource ds = infraDataSourceRepository
            .findById(dataset.getSourceId())
            .orElseThrow(() -> DataApiQueryException.notReady("数据集绑定的目标数据源不存在"));
        if (!"ACTIVE".equalsIgnoreCase(trimToNull(ds.getStatus()))) {
            throw DataApiQueryException.notReady("数据集绑定的目标数据源未启用");
        }
        String jdbcUrl = trimToNull(ds.getJdbcUrl());
        if (jdbcUrl == null || !jdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:")) {
            throw DataApiQueryException.notReady("数据集绑定的目标数据源缺少可用的 JDBC 连接");
        }
        String dsType = trimToNull(ds.getType());
        if (dsType != null && !WRITABLE_JDBC_TYPES.contains(dsType.toUpperCase(Locale.ROOT))) {
            throw DataApiQueryException.notReady("目标数据源类型不支持受控写入：" + dsType);
        }
        return ds;
    }

    private int executeWriteStatements(InfraDataSource targetDataSource, List<PreparedWriteStatement> statements) {
        try (Connection conn = jdbcSqlExecutor.getConnection(targetDataSource)) {
            boolean originalAutoCommit = conn.getAutoCommit();
            if (originalAutoCommit) {
                conn.setAutoCommit(false);
            }
            int affectedTotal = 0;
            boolean committed = false;
            try {
                for (PreparedWriteStatement stmt : statements) {
                    try (PreparedStatement ps = conn.prepareStatement(stmt.sql())) {
                        List<Object> params = stmt.params();
                        for (int i = 0; i < params.size(); i++) {
                            ps.setObject(i + 1, params.get(i));
                        }
                        int updated = ps.executeUpdate();
                        if (updated == 0 && stmt.pkExistsSql() != null && pkRowExists(conn, stmt.pkExistsSql(), stmt.pkValue())) {
                            throw stmt.guardedByLevelOnly()
                                ? DataApiQueryException.levelNotAllowed()
                                : DataApiQueryException.writeNotAllowed("目标数据行受密级或行过滤策略保护，禁止更新");
                        }
                        affectedTotal += updated;
                    }
                }
                if (originalAutoCommit) {
                    conn.commit();
                }
                committed = true;
                return affectedTotal;
            } catch (SQLException ex) {
                if (originalAutoCommit && !committed) {
                    try {
                        conn.rollback();
                    } catch (SQLException ignored) {}
                }
                throw DataApiQueryException.notReady("目标数据源写入执行失败：" + ex.getMessage());
            } catch (RuntimeException ex) {
                if (originalAutoCommit && !committed) {
                    try {
                        conn.rollback();
                    } catch (SQLException ignored) {}
                }
                throw ex;
            } finally {
                if (originalAutoCommit) {
                    try {
                        conn.setAutoCommit(true);
                    } catch (SQLException ignored) {}
                }
            }
        } catch (DataApiQueryException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw DataApiQueryException.notReady("无法连接目标数据源执行写入：" + ex.getMessage());
        }
    }

    private boolean pkRowExists(Connection conn, String pkExistsSql, Object pkValue) throws SQLException {
        try (PreparedStatement checkPs = conn.prepareStatement(pkExistsSql)) {
            checkPs.setObject(1, pkValue);
            try (ResultSet rs = checkPs.executeQuery()) {
                return rs != null && rs.next();
            }
        }
    }

    private Set<String> parseWritableColumns(String json) {
        if (!StringUtils.hasText(json)) {
            return Set.of();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.isArray()) return Set.of();
            Set<String> cols = new LinkedHashSet<>();
            for (JsonNode item : node) {
                String c = item.asText(null);
                if (StringUtils.hasText(c)) {
                    cols.add(c.trim());
                }
            }
            return cols;
        } catch (Exception ex) {
            return Set.of();
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractWriteRows(Map<String, Object> req) {
        Object rowsObj = req.get("rows");
        if (rowsObj instanceof List<?> list) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m)) {
                    throw DataApiQueryException.badRequest("rows 中每条记录必须是对象");
                }
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getKey() != null) copy.put(String.valueOf(e.getKey()), e.getValue());
                }
                out.add(copy);
            }
            return out;
        }
        Object rowObj = req.get("row");
        if (rowObj instanceof Map<?, ?> m) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getKey() != null) copy.put(String.valueOf(e.getKey()), e.getValue());
            }
            return List.of(copy);
        }
        return List.of();
    }

    private QueryResult execute(
        SvcApi api,
        Map<String, Object> request,
        DataApiCaller caller,
        int limitCap,
        @Nullable String activeDept
    ) {
        if (api.getDatasetId() == null) {
            throw DataApiQueryException.notReady("接口未绑定数据集");
        }
        CatalogDataset dataset = datasetRepository
            .findById(api.getDatasetId())
            .orElseThrow(() -> DataApiQueryException.notReady("接口绑定的数据集不存在"));
        requireLevelWithin(api, caller);
        List<ApiFieldDto> fields = parseFields(api.getResponseSchemaJson());
        if (fields.isEmpty()) {
            throw DataApiQueryException.notReady("接口未配置返回字段");
        }
        Set<String> allowedColumns = new LinkedHashSet<>();
        for (ApiFieldDto f : fields) {
            if (f != null && StringUtils.hasText(f.name())) {
                allowedColumns.add(f.name().trim());
            }
        }
        Map<String, Object> params = extractParams(request);
        int limit = extractInt(request, "limit", extractInt(request, "rowLimit", LIMIT_DEFAULT));
        int offset = extractInt(request, "offset", 0);
        int safeLimit = Math.max(1, Math.min(limit, limitCap));
        int safeOffset = Math.max(0, offset);
        List<Object> bindings = new ArrayList<>();
        int fetchLimit = api.getSortColumn() == null ? safeLimit : safeLimit + 1;
        String effectiveDept = StringUtils.hasText(activeDept)
            ? activeDept.trim()
            : SecurityUtils.getCurrentUserDept().orElse(null);
        String sql = buildSelectSql(
            dataset,
            caller,
            effectiveDept,
            fields,
            allowedColumns,
            params,
            fetchLimit,
            safeOffset,
            request,
            api.getSortColumn(),
            bindings
        );
        Map<String, Object> result = queryGateway.executeDataset(sql, dataset.getSourceId(), bindings, fetchLimit);
        List<String> headers = asStringList(result.get("headers"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rawRows = result.get("rows") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
        boolean hasMore = rawRows.size() > safeLimit;
        if (hasMore) rawRows = rawRows.subList(0, safeLimit);
        CatalogMaskingService.Context maskingCtx = policyEvaluator != null
            ? policyEvaluator.resolveMaskingContextWithFallback(dataset, headers)
            : maskingService.resolveContext(dataset, headers);
        if (api.getSortColumn() != null && maskingCtx != null && maskingCtx.maskedColumns().stream().anyMatch(api.getSortColumn()::equalsIgnoreCase)) {
            throw DataApiQueryException.notReady("脱敏字段不能用于翻页");
        }
        List<Map<String, Object>> rows = toMutableRows(rawRows);
        if (policyEvaluator != null) {
            policyEvaluator.applyMasking(maskingCtx, headers, rows);
        } else {
            maskingService.applyMasking(maskingCtx, headers, rows);
        }
        int maskedColumns = maskingCtx != null && maskingCtx.maskedColumns() != null ? maskingCtx.maskedColumns().size() : 0;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", api.getCode());
        payload.put("name", api.getName());
        if (api.getSortColumn() != null && hasMore) {
            Object cursor = rows.getLast().get(api.getSortColumn());
            if (cursor == null) throw DataApiQueryException.notReady("翻页字段出现空值，请检查产品发布配置");
            boolean withZone = fields.stream().anyMatch(f -> api.getSortColumn().equals(f.name()) && "timestamptz".equalsIgnoreCase(f.type()));
            payload.put("nextAfter", withZone && cursor instanceof java.sql.Timestamp time ? time.toInstant().toString() : cursor.toString());
        }
        payload.put("headers", headers);
        payload.put("rows", rows);
        payload.put("rowCount", (long) rows.size());
        payload.put("maskedColumns", maskingCtx != null ? maskingCtx.maskedColumns() : List.of());
        return new QueryResult(api.getId(), payload, maskedColumns);
    }

    private List<Map<String, Object>> toMutableRows(List<Map<String, Object>> rawRows) {
        if (rawRows == null || rawRows.isEmpty()) {
            return new ArrayList<>();
        }
        List<Map<String, Object>> mutable = new ArrayList<>(rawRows.size());
        for (Map<String, Object> row : rawRows) {
            mutable.add(row == null ? new LinkedHashMap<>() : new LinkedHashMap<>(row));
        }
        return mutable;
    }

    private static boolean isPublished(SvcApi api) {
        return "PUBLISHED".equalsIgnoreCase(StringUtils.trimAllWhitespace(api.getStatus()));
    }

    /** D1: only checked when the caller has a highest level; an API without a level is not blocked. */
    private void requireLevelWithin(SvcApi api, DataApiCaller caller) {
        if (caller.maxLevel() == null) {
            return;
        }
        DataLevel apiLevel = DataLevel.normalize(api.getClassification());
        if (apiLevel != null && apiLevel.rank() > caller.maxLevel().rank()) {
            throw DataApiQueryException.levelNotAllowed();
        }
    }

    private String buildSelectSql(
        CatalogDataset dataset,
        DataApiCaller caller,
        @Nullable String effectiveDept,
        List<ApiFieldDto> fields,
        Set<String> allowedColumns,
        Map<String, Object> params,
        int limit,
        int offset,
        Map<String, Object> request,
        String sortColumn,
        List<Object> bindings
    ) {
        String alias = "t";
        String from = qualifyDatasetTable(dataset);

        List<String> projections = new ArrayList<>();
        for (ApiFieldDto f : fields) {
            String name = f != null ? org.apache.commons.lang3.StringUtils.trimToNull(f.name()) : null;
            if (!StringUtils.hasText(name)) continue;
            ensureSafeIdentifier(name);
            projections.add(alias + "." + datasetSqlBuilder.quoteColumn(dataset, name));
        }
        if (projections.isEmpty()) {
            throw DataApiQueryException.notReady("接口未配置可用的返回字段");
        }

        List<String> predicates = new ArrayList<>();

        // Row level filter only when the caller has a highest level and the dataset carries a data-level column (D1).
        if (caller.maxLevel() != null) {
            metadataResolver
                .findDataLevelColumnInfo(dataset)
                .ifPresent(info -> {
                    String expr = alias + "." + datasetSqlBuilder.quoteColumn(dataset, info.name());
                    List<DataLevel> allowed = Arrays
                        .stream(DataLevel.values())
                        .filter(level -> level.rank() <= caller.maxLevel().rank())
                        .toList();
                    String predicate = DataLevelSqlHelper.buildPredicate(expr, allowed, info.numeric());
                    if (!StringUtils.hasText(predicate)) {
                        throw new IllegalStateException("无法生成数据密级过滤条件");
                    }
                    predicates.add(predicate);
                });
        }

        // Unified CatalogRowFilterRule and optional dept predicates via DatasetRowColumnPolicyEvaluator.
        if (policyEvaluator != null) {
            Collection<String> userRoles = SecurityUtils.getCurrentUserAuthorities();
            boolean privilegedBypass = DatasetRowColumnPolicyEvaluator.isPrivilegedBypass(userRoles);
            policyEvaluator
                .resolveDeptPredicate(dataset, alias, effectiveDept, privilegedBypass)
                .ifPresent(predicates::add);
        }
        for (String rowFilterExpr : resolveEffectiveRowFilterPredicates(dataset, caller)) {
            predicates.add("(" + rowFilterExpr + ")");
        }

        // User filters
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            String key = org.apache.commons.lang3.StringUtils.trimToNull(entry.getKey());
            if (!StringUtils.hasText(key)) continue;
            if (!allowedColumns.contains(key)) {
                continue;
            }
            ensureSafeIdentifier(key);
            String expr = alias + "." + datasetSqlBuilder.quoteColumn(dataset, key);
            String predicate = buildParamPredicate(expr, entry.getValue(), bindings);
            if (StringUtils.hasText(predicate)) {
                predicates.add(predicate);
            }
        }

        Object after = request == null ? null : request.get("after");
        String cursorExpr = null;
        if (sortColumn != null) {
            if (!allowedColumns.contains(sortColumn)) throw DataApiQueryException.notReady("翻页字段未发布");
            if (offset != 0 || (request != null && request.containsKey("sorted"))) {
                throw DataApiQueryException.badRequest("产品接口按发布字段翻页，请使用 after");
            }
            ensureSafeIdentifier(sortColumn);
            cursorExpr = alias + "." + datasetSqlBuilder.quoteColumn(dataset, sortColumn);
            if (after != null) {
                predicates.add(cursorExpr + " > ?");
                bindings.add(scalar(after));
            }
        } else if (after != null) {
            throw DataApiQueryException.badRequest("接口未配置翻页字段");
        }
        StringBuilder sql = new StringBuilder("SELECT ").append(String.join(", ", projections)).append(" FROM ").append(from).append(" ").append(alias);
        if (!predicates.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", predicates));
        }

        if (cursorExpr != null) sql.append(" ORDER BY ").append(cursorExpr).append(" ASC");
        else appendSorting(sql, dataset, allowedColumns, request, alias);

        if (offset > 0) {
            sql.append(" OFFSET ").append(offset);
        }
        sql.append(" LIMIT ").append(limit);
        return sql.toString();
    }

    private List<String> resolveEffectiveRowFilterPredicates(CatalogDataset dataset, @Nullable DataApiCaller caller) {
        if (dataset == null) {
            return List.of();
        }
        Collection<String> userRoles = SecurityUtils.getCurrentUserAuthorities();
        boolean privilegedBypass = DatasetRowColumnPolicyEvaluator.isPrivilegedBypass(userRoles);
        if (privilegedBypass) {
            return List.of();
        }
        boolean internalServiceCall = isInternalServiceOrExternalCall(userRoles, caller);
        Set<String> merged = new LinkedHashSet<>();

        if (policyEvaluator != null) {
            Collection<String> evalRoles = internalServiceCall ? expandInternalServiceRoles(userRoles) : userRoles;
            for (String expr : policyEvaluator.resolveRowFilterPredicates(dataset, evalRoles, false)) {
                if (StringUtils.hasText(expr)) {
                    merged.add(expr);
                }
            }
        }

        if (internalServiceCall && rowFilterRuleRepository != null) {
            List<CatalogRowFilterRule> rules = rowFilterRuleRepository.findByDataset(dataset);
            if (rules != null) {
                for (CatalogRowFilterRule rule : rules) {
                    if (rule == null || !appliesToExternalConsumer(rule.getRoles())) {
                        continue;
                    }
                    String safe = DatasetRowColumnPolicyEvaluator.sanitizePredicate(rule.getExpression());
                    if (safe != null) {
                        merged.add(safe);
                    }
                }
            }
        }
        return List.copyOf(merged);
    }

    private static boolean isInternalServiceOrExternalCall(
        @Nullable Collection<String> userRoles,
        @Nullable DataApiCaller caller
    ) {
        if (userRoles != null) {
            for (String role : userRoles) {
                String normalized = DatasetRowColumnPolicyEvaluator.normalizeRole(role);
                if (AuthoritiesConstants.SERVICE_INTERNAL.equalsIgnoreCase(normalized)) {
                    return true;
                }
            }
        }
        return caller != null && StringUtils.hasText(caller.appCode()) && (userRoles == null || userRoles.isEmpty());
    }

    private static Collection<String> expandInternalServiceRoles(@Nullable Collection<String> userRoles) {
        Set<String> expanded = new LinkedHashSet<>();
        if (userRoles != null) {
            expanded.addAll(userRoles);
        }
        expanded.addAll(EXTERNAL_CONSUMER_ROLES);
        return expanded;
    }

    private static boolean appliesToExternalConsumer(@Nullable String rolesCsv) {
        if (!StringUtils.hasText(rolesCsv)) {
            return true;
        }
        for (String part : rolesCsv.split(",")) {
            String normalized = DatasetRowColumnPolicyEvaluator.normalizeRole(part);
            if (normalized != null && !DatasetRowColumnPolicyEvaluator.isPrivilegedBypass(List.of(normalized))) {
                return true;
            }
        }
        return false;
    }

    private void appendSorting(StringBuilder sql, CatalogDataset dataset, Set<String> allowedColumns, Map<String, Object> request, String alias) {
        Object sorted = request != null ? request.get("sorted") : null;
        if (!(sorted instanceof List<?> list) || list.isEmpty()) {
            return;
        }
        List<String> orders = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) continue;
            Object field = m.get("field");
            if (field == null) field = m.get("fieldName");
            if (field == null) field = m.get("column");
            String name = field != null ? org.apache.commons.lang3.StringUtils.trimToNull(String.valueOf(field)) : null;
            if (!StringUtils.hasText(name) || !allowedColumns.contains(name)) continue;
            ensureSafeIdentifier(name);
            String dir = m.get("direction") != null ? String.valueOf(m.get("direction")) : (m.get("order") != null ? String.valueOf(m.get("order")) : "ASC");
            String upper = dir.trim().toUpperCase(Locale.ROOT);
            String normalized = "DESC".equals(upper) ? "DESC" : "ASC";
            orders.add(alias + "." + datasetSqlBuilder.quoteColumn(dataset, name) + " " + normalized);
        }
        if (!orders.isEmpty()) {
            sql.append(" ORDER BY ").append(String.join(", ", orders));
        }
    }

    private String buildParamPredicate(String column, Object value, List<Object> bindings) {
        if (value == null) return column + " IS NULL";
        if (value instanceof List<?> values) {
            if (values.size() > FILTER_VALUES_MAX) throw DataApiQueryException.badRequest("筛选值不能超过 " + FILTER_VALUES_MAX + " 个");
            List<String> placeholders = new ArrayList<>();
            for (Object item : values) {
                if (item != null) {
                    bindings.add(scalar(item));
                    placeholders.add("?");
                }
            }
            return placeholders.isEmpty() ? "1 = 0" : column + " IN (" + String.join(", ", placeholders) + ")";
        }
        bindings.add(scalar(value));
        return column + " = ?";
    }

    private Object scalar(Object value) {
        if (value instanceof String || value instanceof Number || value instanceof Boolean) return value;
        throw DataApiQueryException.badRequest("查询值须为文本、数字或布尔值");
    }

    private Map<String, Object> extractParams(Map<String, Object> request) {
        if (request == null) {
            return Map.of();
        }
        Object filters = request.get("filters");
        if (filters instanceof Map<?, ?> m) {
            return toStringObjectMap(m);
        }
        Object params = request.get("params");
        if (params instanceof Map<?, ?> m) {
            return toStringObjectMap(m);
        }
        return Map.of();
    }

    private Map<String, Object> toStringObjectMap(Map<?, ?> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet()) {
            if (e.getKey() == null) continue;
            String k = String.valueOf(e.getKey());
            out.put(k, e.getValue());
        }
        return out;
    }

    private int extractInt(Map<String, Object> request, String key, int defaultValue) {
        if (request == null || key == null) return defaultValue;
        Object v = request.get(key);
        if (v instanceof Number n) return n.intValue();
        if (v != null) {
            String s = String.valueOf(v).trim();
            if (!s.isEmpty() && s.chars().allMatch(Character::isDigit)) {
                try {
                    return Integer.parseInt(s);
                } catch (Exception ignored) {}
            }
        }
        return defaultValue;
    }

    private List<String> asStringList(Object raw) {
        if (raw instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (item == null) continue;
                out.add(String.valueOf(item));
            }
            return out;
        }
        return List.of();
    }

    private void ensureSafeIdentifier(String identifier) {
        String text = identifier != null ? identifier.trim() : "";
        if (text.isEmpty() || text.length() > 128) {
            throw DataApiQueryException.badRequest("字段名不合法");
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ';' || c == '\'' || c == '"' || c == '`' || c == '\n' || c == '\r' || c == '\t') {
                throw DataApiQueryException.badRequest("字段名不合法");
            }
        }
    }

    private List<ApiFieldDto> parseFields(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.isArray()) {
                return List.of();
            }
            List<ApiFieldDto> list = new ArrayList<>();
            for (JsonNode item : node) {
                String name = textValue(item, "name");
                if (!StringUtils.hasText(name)) continue;
                String type = textValue(item, "type");
                boolean masked = item.path("masked").asBoolean(false);
                String description = textValue(item, "description");
                list.add(new ApiFieldDto(name, type, masked, description));
            }
            return list;
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    private String textValue(JsonNode node, String field) {
        JsonNode child = node.path(field);
        return child.isMissingNode() || child.isNull() ? null : child.asText(null);
    }

    private String qualifyDatasetTable(CatalogDataset dataset) {
        if (dataset == null) {
            throw new IllegalArgumentException("dataset must not be null");
        }
        String schema = trimToNull(dataset.getHiveDatabase());
        String table = trimToNull(dataset.getHiveTable());
        if (table == null) {
            table = trimToNull(dataset.getName());
        }
        if (table == null) {
            throw DataApiQueryException.notReady("数据集未配置表名");
        }
        String tableName = datasetSqlBuilder.quoteColumn(dataset, table);
        if (schema != null) {
            return datasetSqlBuilder.quoteColumn(dataset, schema) + "." + tableName;
        }
        return tableName;
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
