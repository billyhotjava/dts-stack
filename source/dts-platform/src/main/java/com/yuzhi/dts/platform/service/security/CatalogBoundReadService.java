package com.yuzhi.dts.platform.service.security;

import static com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator.boundIdentifier;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator;
import com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator.BoundRead;
import com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator.BoundRelation;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class CatalogBoundReadService {

    private final CatalogDatasetRepository datasets;
    private final InfraDataSourceRepository sources;
    private final AccessChecker accessChecker;
    private final DatasetDataAccessApprovalService approvals;
    private final DatasetRowColumnPolicyEvaluator policies;
    private final QueryGateway gateway;

    public CatalogBoundReadService(
        CatalogDatasetRepository datasets,
        InfraDataSourceRepository sources,
        AccessChecker accessChecker,
        DatasetDataAccessApprovalService approvals,
        DatasetRowColumnPolicyEvaluator policies,
        QueryGateway gateway
    ) {
        this.datasets = datasets;
        this.sources = sources;
        this.accessChecker = accessChecker;
        this.approvals = approvals;
        this.policies = policies;
        this.gateway = gateway;
    }

    public ReadResult execute(String sql, @Nullable UUID datasetId, @Nullable String activeDept, int limit) {
        CatalogDataset declared = datasetId == null ? null : datasets.findById(datasetId)
            .filter(dataset -> matchesSource(dataset.getSourceId(), dataset))
            .orElseThrow(CatalogBoundReadService::accessDenied);
        BoundRead query = QualitySqlScopeValidator.parseBoundRead(sql);
        if (query.relations().isEmpty()) {
            throw new IllegalArgumentException("查询必须引用已登记的物理数据资产");
        }
        List<List<CatalogDataset>> candidates = query.relations().stream()
            .map(relation -> resolveCandidates(relation.table(), declared))
            .toList();
        UUID sourceId = findSource(candidates);
        InfraDataSource source = sources.findById(sourceId)
            .filter(item -> "POSTGRESQL".equalsIgnoreCase(item.getType()) && "ACTIVE".equalsIgnoreCase(item.getStatus()))
            .orElseThrow(() -> new IllegalArgumentException("查询须绑定到已启用的 PostgreSQL 数据源"));
        List<CatalogDataset> boundDatasets = candidates.stream()
            .map(assets -> uniqueDataset(assets, source.getId()))
            .toList();
        if (datasetId != null && boundDatasets.stream().noneMatch(dataset -> datasetId.equals(dataset.getId()))) {
            throw accessDenied();
        }

        Map<UUID, Map<String, String>> masksByDataset = new LinkedHashMap<>();
        for (CatalogDataset dataset : boundDatasets) {
            if (masksByDataset.containsKey(dataset.getId())) {
                continue;
            }
            if (!accessChecker.canRead(dataset)) {
                throw accessDenied();
            }
            DatasetDataAccessApprovalService.Decision approval = approvals.checkDataAccess(
                dataset, DatasetDataAccessApprovalService.DataAction.QUERY, activeDept
            );
            if (!approval.allowed()) {
                throw new Rejected(approval.code(), approval.message());
            }
            masksByDataset.put(dataset.getId(), policies.evaluate(dataset, activeDept).maskingStrategies());
        }
        Map<String, String> masks = masksByDataset.values().stream()
            .filter(strategies -> !strategies.isEmpty())
            .findFirst()
            .orElse(Map.of());
        if (!masks.isEmpty()) {
            requireSafeMaskedProjection(query, masks.keySet());
        }
        for (int index = 0; index < query.relations().size(); index++) {
            bindScan(query.relations().get(index), boundDatasets.get(index), activeDept);
        }
        ReadResult result = ReadResult.from(gateway.executeDataset(query.select().toString(), sourceId, List.of(), limit));
        if (!masks.isEmpty()) {
            maskResult(result.rows(), masks);
        }
        return result;
    }

    /** Bind a full input query to a single warehouse before an authorized model can persist its results. */
    public MaterializationRead bindMaterialization(
        String sql, UUID sourceId, @Nullable String activeDept, String targetLevel, String targetDept
    ) {
        BoundRead query = QualitySqlScopeValidator.parseBoundRead(sql);
        if (query.relations().isEmpty()) {
            throw new IllegalArgumentException("加工写入必须读取已登记的物理数据资产");
        }
        Map<UUID, CatalogDataset> bound = new LinkedHashMap<>();
        for (BoundRelation relation : query.relations()) {
            CatalogDataset dataset = uniqueDataset(resolveCandidates(relation.table(), null), sourceId);
            if (bound.putIfAbsent(dataset.getId(), dataset) == null) {
                var decision = approvals.checkDataAccess(dataset, DatasetDataAccessApprovalService.DataAction.QUERY, activeDept);
                if (!accessChecker.canRead(dataset) || !decision.allowed()) {
                    throw accessDenied();
                }
                if (!policies.evaluate(dataset, activeDept).maskingStrategies().isEmpty()) {
                    throw new IllegalArgumentException("存在列脱敏规则的数据资产须经专门的加工发布审批");
                }
            }
            String raw = "SELECT * FROM " + relation.table().getFullyQualifiedName();
            String guarded = policies.rewriteSql(raw, dataset, activeDept);
            List<String> destinationFilters = new ArrayList<>(2);
            policies.resolveDataLevelPredicate(dataset, null, targetLevel).ifPresent(destinationFilters::add);
            policies.resolveDeptPredicate(dataset, null, targetDept, false).ifPresent(destinationFilters::add);
            if (!destinationFilters.isEmpty()) {
                guarded = "SELECT * FROM (" + guarded + ") AS dts_publication_scope WHERE " + String.join(" AND ", destinationFilters);
            }
            if (!raw.equals(guarded)) {
                replaceScan(relation, guarded);
            }
        }
        return new MaterializationRead(query.select().toString(), List.copyOf(bound.values()));
    }

    public record MaterializationRead(String sql, List<CatalogDataset> datasets) {}

    private List<CatalogDataset> resolveCandidates(Table table, @Nullable CatalogDataset declared) {
        String tableName = boundIdentifier(table.getName());
        String schema = boundIdentifier(table.getSchemaName());
        if (schema == null) {
            if (declared == null || !tableName.equals(declared.getHiveTable()) || !stableSchema(declared.getHiveDatabase())) {
                throw new IllegalArgumentException("物理表必须使用 schema.table，或引用当前数据集的表名");
            }
            schema = declared.getHiveDatabase();
        }
        if (!stableSchema(schema)) {
            throw new IllegalArgumentException("查询必须引用具有固定模式的物理数据资产");
        }
        final String schemaName = schema;
        return datasets.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(schemaName, tableName).stream()
            .filter(dataset -> matchesSource(declared == null ? dataset.getSourceId() : declared.getSourceId(), dataset))
            .filter(dataset -> schemaName.equals(dataset.getHiveDatabase()) && tableName.equals(dataset.getHiveTable()))
            .toList();
    }

    private static UUID findSource(List<List<CatalogDataset>> candidates) {
        Set<UUID> common = new LinkedHashSet<>(candidates.getFirst().stream().map(CatalogDataset::getSourceId).toList());
        for (List<CatalogDataset> assets : candidates) {
            common.retainAll(assets.stream().map(CatalogDataset::getSourceId).toList());
        }
        if (common.size() != 1) {
            throw new IllegalArgumentException("查询引用的资产未登记或无法绑定到唯一数据源");
        }
        return common.iterator().next();
    }

    private static CatalogDataset uniqueDataset(List<CatalogDataset> candidates, UUID sourceId) {
        List<CatalogDataset> matching = candidates.stream().filter(dataset -> sourceId.equals(dataset.getSourceId())).toList();
        if (matching.size() != 1) {
            throw new IllegalArgumentException("物理表对应多个启用的目录资产");
        }
        return matching.getFirst();
    }

    private static boolean matchesSource(@Nullable UUID sourceId, CatalogDataset dataset) {
        return sourceId != null && sourceId.equals(dataset.getSourceId()) && Boolean.TRUE.equals(dataset.getEnabled());
    }

    private static boolean stableSchema(String schema) {
        if (schema == null || !schema.matches("[A-Za-z_][A-Za-z0-9_$]{0,62}")) {
            return false;
        }
        String lower = schema.toLowerCase(Locale.ROOT);
        return !lower.equals("pg_temp") && !lower.startsWith("pg_temp_");
    }

    private void bindScan(BoundRelation relation, CatalogDataset dataset, String activeDept) {
        Table table = relation.table();
        if (table.getSchemaName() == null) {
            table.setSchemaName('"' + dataset.getHiveDatabase() + '"');
        }
        String raw = "SELECT * FROM " + table.getFullyQualifiedName();
        String guarded = policies.rewriteSql(raw, dataset, activeDept);
        if (!raw.equals(guarded)) {
            replaceScan(relation, guarded);
        }
    }

    private static void replaceScan(BoundRelation relation, String guarded) {
        ParenthesedSelect projected = new ParenthesedSelect();
        try {
            projected.setSelect((Select) CCJSqlParserUtil.parse(guarded));
        } catch (JSQLParserException failure) {
            throw new IllegalStateException("无法应用物理资产的行访问策略", failure);
        }
        Table table = relation.table();
        projected.setAlias(table.getAlias() == null ? new Alias(table.getName()) : table.getAlias());
        relation.replace().accept(projected);
    }

    private static void requireSafeMaskedProjection(BoundRead query, Set<String> maskedColumns) {
        if (!(query.select() instanceof PlainSelect select) || query.relations().size() != 1 ||
            !(select.getFromItem() instanceof Table table) || (select.getJoins() != null && !select.getJoins().isEmpty()) ||
            (select.getWithItemsList() != null && !select.getWithItemsList().isEmpty()) ||
            select.getWhere() != null || select.getDistinct() != null || select.getGroupBy() != null ||
            select.getHaving() != null || select.getQualify() != null || select.getTop() != null || select.getFetch() != null ||
            (select.getLimit() != null && (!(select.getLimit().getRowCount() instanceof LongValue) ||
                (select.getLimit().getOffset() != null && !(select.getLimit().getOffset() instanceof LongValue)))) ||
            (select.getOffset() != null && !(select.getOffset().getOffset() instanceof LongValue)) ||
            (table.getAlias() != null && table.getAlias().getAliasColumns() != null && !table.getAlias().getAliasColumns().isEmpty())) {
            throw maskingShapeRejected();
        }
        String rowAlias = boundIdentifier(table.getAlias() == null ? table.getName() : table.getAlias().getName());
        for (var item : select.getSelectItems()) {
            Expression expression = item.getExpression();
            boolean direct = expression instanceof Column column && isDirectColumn(column, rowAlias);
            boolean wildcard = expression instanceof AllColumns all &&
                (all.getExceptColumns() == null || all.getExceptColumns().isEmpty()) &&
                (all.getReplaceExpressions() == null || all.getReplaceExpressions().isEmpty());
            if (item.getAlias() != null || (!direct && !wildcard)) {
                throw maskingShapeRejected();
            }
        }
        if (select.getOrderByElements() != null) {
            for (var order : select.getOrderByElements()) {
                if (!(order.getExpression() instanceof Column column) || !isDirectColumn(column, rowAlias) ||
                    maskedColumns.stream().anyMatch(name -> name.equalsIgnoreCase(boundIdentifier(column.getColumnName())))) {
                    throw maskingShapeRejected();
                }
            }
        }
    }

    private static boolean isDirectColumn(Column column, String rowAlias) {
        String name = boundIdentifier(column.getColumnName());
        return name != null && (column.getTable() != null || !name.equals(rowAlias));
    }

    private static IllegalArgumentException maskingShapeRejected() {
        return new IllegalArgumentException("有脱敏规则的资产仅支持单表直接选列和非脱敏列排序");
    }

    private static void maskResult(List<Map<String, Object>> rows, Map<String, String> masks) {
        Map<String, String> strategies = new LinkedHashMap<>();
        masks.forEach((column, strategy) -> strategies.merge(
            column.trim().toLowerCase(Locale.ROOT), strategy, (left, right) -> left.equals(right) ? left : "REDACT"
        ));
        for (Map<String, Object> row : rows) {
            row.replaceAll((column, value) -> MaskingFunctions.apply(value, strategies.get(column.trim().toLowerCase(Locale.ROOT))));
        }
    }

    private static Rejected accessDenied() {
        return new Rejected("FORBIDDEN", "无权查询该数据资产");
    }

    public static final class Rejected extends IllegalArgumentException {
        private final String code;

        Rejected(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public record ReadResult(
        Map<String, Object> payload,
        List<String> headers,
        List<Map<String, Object>> rows
    ) {
        @SuppressWarnings("unchecked")
        private static ReadResult from(Map<String, Object> raw) {
            Map<String, Object> payload = new LinkedHashMap<>(raw);
            List<String> headers = (List<String>) payload.get("headers");
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Map<String, Object> row : (List<Map<String, Object>>) payload.get("rows")) {
                rows.add(new LinkedHashMap<>(row));
            }
            payload.put("rows", rows);
            return new ReadResult(payload, headers, rows);
        }
    }
}
