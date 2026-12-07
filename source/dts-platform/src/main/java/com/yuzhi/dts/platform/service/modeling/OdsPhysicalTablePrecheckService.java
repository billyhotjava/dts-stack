package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateColumn;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Read-only pre-build and pre-run check for physical ODS tables referenced by downstream models (F3/S16/T02).
 * Never executes DDL, never locks ODS tables, allows widened column types and extra columns added by ingestion,
 * and distinguishes warehouse query failures from missing physical tables.
 */
@Service
public class OdsPhysicalTablePrecheckService {

    private static final int INSPECTION_BATCH_SIZE = 100;
    private static final Pattern QUALIFIED_COL = Pattern.compile("\\b([A-Za-z_][A-Za-z0-9_]*)\\.([A-Za-z_][A-Za-z0-9_]*)\\b");
    private static final Pattern SELECT_STAR = Pattern.compile("\\bselect\\s+(?:[A-Za-z_][A-Za-z0-9_]*\\.)?\\*", Pattern.CASE_INSENSITIVE);
    private static final Pattern REF_PATTERN = Pattern.compile(
        "ref\\s*\\(\\s*(?:['\"]([^'\"]+)['\"]\\s*,\\s*)?['\"]([^'\"]+)['\"]\\s*\\)",
        Pattern.CASE_INSENSITIVE
    );

    private final OdsTargetSchemaInspector schemaInspector;
    private final OdsTemplateService templateService;

    @Autowired
    public OdsPhysicalTablePrecheckService(
        OdsTargetSchemaInspector schemaInspector,
        OdsTemplateService templateService
    ) {
        this.schemaInspector = schemaInspector;
        this.templateService = templateService;
    }

    public record ColumnIssue(
        String tableName,
        String columnName,
        String issueKind,
        String expectedType,
        String actualType,
        String message
    ) {}

    record MissingInputColumns(String tableName, List<String> columns) {}

    List<MissingInputColumns> missingRunColumns(String tenantId, Collection<ModelRunPlanContract.InputFact> inputs,
        Collection<String> downstreamSqls) {
        if (inputs.isEmpty()) return List.of();
        var templates = templateService.findByTableNames(tenantId, inputs.stream()
            .map(ModelRunPlanContract.InputFact::tableName).collect(Collectors.toSet()));
        var bySchema = inputs.stream().distinct().filter(input -> {
            var template = templates.get(input.tableName());
            return template != null && input.schemaName().equals(template.schemaName());
        }).collect(Collectors.groupingBy(ModelRunPlanContract.InputFact::schemaName, LinkedHashMap::new, Collectors.toList()));

        List<MissingInputColumns> missing = new ArrayList<>();
        bySchema.forEach((schema, schemaInputs) -> {
            List<String> names = schemaInputs.stream().map(ModelRunPlanContract.InputFact::tableName).distinct().toList();
            Map<String, OdsTargetSchemaInspector.Observation> observations = new LinkedHashMap<>();
            for (int offset = 0; offset < names.size(); offset += INSPECTION_BATCH_SIZE) {
                observations.putAll(schemaInspector.inspect(names.subList(offset, Math.min(offset + INSPECTION_BATCH_SIZE, names.size())), schema));
            }
            for (var input : schemaInputs) {
                var table = observations.get(input.tableName());
                if (table == null || !table.structure().exists() || table.dataSourceId() == null
                    || !table.dataSourceId().toString().equals(input.dataSourceId())) continue;
                var actual = table.structure().columns().stream().map(OdsSchemaDiff.Column::name).collect(Collectors.toSet());
                var columns = resolveUsedColumns(input.tableName(), templates.get(input.tableName()), downstreamSqls).stream()
                    .map(OdsTemplateColumn::name).filter(column -> !actual.contains(column)).toList();
                if (!columns.isEmpty()) missing.add(new MissingInputColumns(schema + "." + input.tableName(), columns));
            }
        });
        return missing.stream().distinct().toList();
    }

    public record TableCheckResult(
        String tableName,
        boolean exists,
        boolean passed,
        String statusCode,
        String message,
        List<ColumnIssue> columnIssues
    ) {
        public TableCheckResult {
            columnIssues = columnIssues == null ? List.of() : List.copyOf(columnIssues);
        }
    }

    public record PrecheckReport(
        boolean passed,
        boolean queryFailed,
        String errorCode,
        String message,
        List<TableCheckResult> tables
    ) {
        public PrecheckReport {
            tables = tables == null ? List.of() : List.copyOf(tables);
        }
    }

    /**
     * Checks all referenced ODS tables used by downstream model SQLs.
     *
     * @param tenantId current tenant
     * @param downstreamSqls downstream SQL contents (e.g. stg_*.sql)
     * @param explicitOdsTables optional explicit list of ODS table names (if empty, extracted from refs matching templates)
     */
    public PrecheckReport checkDownstreamReferences(
        String tenantId,
        Collection<String> downstreamSqls,
        Collection<String> explicitOdsTables
    ) {
        Set<String> candidateRefs = new LinkedHashSet<>();
        if (explicitOdsTables != null) {
            explicitOdsTables.stream()
                .filter(StringUtils::hasText)
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .forEach(candidateRefs::add);
        }
        if (downstreamSqls != null) {
            for (String sql : downstreamSqls) {
                candidateRefs.addAll(extractRefNames(sql));
            }
        }
        if (candidateRefs.isEmpty()) {
            return new PrecheckReport(true, false, null, "未引用 ODS 物理表，无需检查", List.of());
        }

        Map<String, OdsTemplateView> templates = templateService.findByTableNames(tenantId, candidateRefs);
        Set<String> tablesToInspect = new LinkedHashSet<>(templates.keySet());
        if (explicitOdsTables != null) {
            explicitOdsTables.stream()
                .filter(StringUtils::hasText)
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .forEach(tablesToInspect::add);
        }
        if (tablesToInspect.isEmpty()) {
            return new PrecheckReport(true, false, null, "未命中 ODS 模板表", List.of());
        }

        var tableNames = List.copyOf(tablesToInspect);
        Map<String, OdsTargetSchemaInspector.Observation> observed = new LinkedHashMap<>();
        try {
            for (int offset = 0; offset < tableNames.size(); offset += INSPECTION_BATCH_SIZE) {
                int end = Math.min(offset + INSPECTION_BATCH_SIZE, tableNames.size());
                observed.putAll(schemaInspector.inspect(tableNames.subList(offset, end)));
            }
        } catch (RuntimeException ex) {
            return new PrecheckReport(
                false,
                true,
                "ODS_WAREHOUSE_QUERY_FAILED",
                "无法连接目标数仓查询 ODS 物理表结构，请检查数据湖连接后再试（未修改任何 ODS 表）",
                List.of()
            );
        }

        List<TableCheckResult> results = new ArrayList<>();
        boolean allPassed = true;
        for (String tableName : tablesToInspect) {
            OdsTargetSchemaInspector.Observation obs = observed.get(tableName);
            if (obs == null || obs.structure() == null || !obs.structure().exists()) {
                allPassed = false;
                results.add(new TableCheckResult(
                    tableName,
                    false,
                    false,
                    "ODS_PHYSICAL_TABLE_MISSING",
                    "ODS 物理表 " + tableName + " 不存在，请先在数据集成中按模板建表并落库",
                    List.of()
                ));
                continue;
            }
            OdsTemplateView template = templates.get(tableName);
            List<OdsTemplateColumn> expectedColumns = resolveUsedColumns(tableName, template, downstreamSqls);
            Map<String, OdsSchemaDiff.Column> actualByName = new LinkedHashMap<>();
            for (OdsSchemaDiff.Column col : obs.structure().columns()) {
                actualByName.put(col.name().toLowerCase(Locale.ROOT), col);
            }
            List<ColumnIssue> issues = new ArrayList<>();
            for (OdsTemplateColumn expected : expectedColumns) {
                String colName = expected.name().toLowerCase(Locale.ROOT);
                OdsSchemaDiff.Column actual = actualByName.get(colName);
                if (actual == null) {
                    issues.add(new ColumnIssue(
                        tableName,
                        colName,
                        "COLUMN_MISSING",
                        expected.dataType(),
                        null,
                        "缺少下游使用的字段 " + tableName + "." + colName + "（期望类型 " + expected.dataType() + "）"
                    ));
                    continue;
                }
                String expectedType = expected.dataType();
                String declaredType = OdsTemplateService.canonicalTypeForCompare(expectedType);
                // Legacy templates could declare unbounded text without describing the original table's width.
                boolean legacyText = "LEGACY_MIGRATION".equals(template.sourceOrigin())
                    && StringUtils.hasText(expectedType)
                    && ("text".equals(declaredType) || "varchar".equals(declaredType))
                    && ModelFieldPhysicalTypeContract.postgresTypesMatch(expectedType, actual.dataType());
                if (StringUtils.hasText(expectedType)
                    && !legacyText
                    && !OdsTemplateService.isTypeCompatibleOrWider(expectedType, actual.dataType())) {
                    issues.add(new ColumnIssue(
                        tableName,
                        colName,
                        "COLUMN_TYPE_INCOMPATIBLE",
                        expected.dataType(),
                        actual.dataType(),
                        "字段 " + tableName + "." + colName + " 类型不兼容（期望 " + expected.dataType() + " 或更宽类型，实际 " + actual.dataType() + "）"
                    ));
                }
            }
            if (!issues.isEmpty()) {
                allPassed = false;
                results.add(new TableCheckResult(
                    tableName,
                    true,
                    false,
                    "ODS_PHYSICAL_COLUMNS_INCOMPATIBLE",
                    "ODS 物理表 " + tableName + " 存在缺失或不兼容字段，请到数据集成中按模板补齐字段",
                    issues
                ));
            } else {
                results.add(new TableCheckResult(
                    tableName,
                    true,
                    true,
                    "OK",
                    "ODS 物理表 " + tableName + " 检查通过",
                    List.of()
                ));
            }
        }
        String summaryMessage = allPassed
            ? "ODS 物理表只读检查通过"
            : "部分 ODS 物理表缺失或字段不兼容，请到数据集成处理后再构建或跑数";
        return new PrecheckReport(
            allPassed,
            false,
            allPassed ? null : "ODS_PHYSICAL_PRECHECK_FAILED",
            summaryMessage,
            results
        );
    }

    /**
     * Determines which columns of {@code tableName} are actually used by downstream SQLs.
     * If downstream SQL references specific columns via alias/qualifier, checks those;
     * if it uses {@code SELECT *} or no specific SQL was supplied, checks template columns.
     */
    static List<OdsTemplateColumn> resolveUsedColumns(
        String tableName,
        OdsTemplateView template,
        Collection<String> downstreamSqls
    ) {
        if (template == null || template.columns().isEmpty()) {
            return List.of();
        }
        if (downstreamSqls == null || downstreamSqls.isEmpty()) {
            return template.columns();
        }
        Map<String, OdsTemplateColumn> templateCols = new LinkedHashMap<>();
        for (OdsTemplateColumn c : template.columns()) {
            templateCols.put(c.name().toLowerCase(Locale.ROOT), c);
        }
        Set<String> referencedCols = new LinkedHashSet<>();
        boolean foundSpecificSql = false;
        boolean usesStar = false;
        for (String sql : downstreamSqls) {
            if (!StringUtils.hasText(sql)) continue;
            if (!extractRefNames(sql).contains(tableName.toLowerCase(Locale.ROOT))) continue;
            foundSpecificSql = true;
            if (SELECT_STAR.matcher(sql).find()) {
                usesStar = true;
            }
            Matcher m = QUALIFIED_COL.matcher(sql);
            while (m.find()) {
                String col = m.group(2).toLowerCase(Locale.ROOT);
                if (templateCols.containsKey(col)) {
                    referencedCols.add(col);
                }
            }
        }
        if (!foundSpecificSql || usesStar || referencedCols.isEmpty()) {
            return template.columns();
        }
        List<OdsTemplateColumn> used = new ArrayList<>(referencedCols.size());
        for (String col : referencedCols) {
            used.add(templateCols.get(col));
        }
        return used;
    }

    static Set<String> extractRefNames(String sql) {
        if (!StringUtils.hasText(sql)) return Set.of();
        Set<String> refs = new LinkedHashSet<>();
        Matcher matcher = REF_PATTERN.matcher(sql);
        while (matcher.find()) {
            String name = matcher.group(2);
            if (StringUtils.hasText(name)) {
                refs.add(name.trim().toLowerCase(Locale.ROOT));
            }
        }
        return refs;
    }
}
