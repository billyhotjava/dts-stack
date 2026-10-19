package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceNode;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.util.TablesNamesFinder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Source columns a package declares against the platform table they are bound to (S106 F3-T03).
 *
 * <p>A declared column the platform no longer has blocks the model only when the model's own SQL, or the SQL of
 * its technical path (staging nodes), names it and no other upstream of the model provides a column of that name;
 * otherwise the model would fail only at build time. Tables whose columns were not harvested, or that hold only
 * technical columns (API-landed ODS), cannot be checked and are skipped. Differing declared types are warnings.
 */
final class ModelImportSourceColumnCheck {

    private static final Pattern SOURCE = Pattern.compile(
        "(?is)\\{\\{\\s*source\\s*\\(\\s*['\"]([A-Za-z_][A-Za-z0-9_$]*)['\"]\\s*,\\s*['\"]([A-Za-z_][A-Za-z0-9_$]*)['\"]\\s*\\)\\s*}}"
    );
    private static final Pattern CONFIG = Pattern.compile("(?is)\\{\\{\\s*config\\s*\\(.*?\\)\\s*}}");
    private static final Pattern REF = Pattern.compile(
        "(?is)\\{\\{\\s*ref\\s*\\(\\s*(?:['\"][A-Za-z_][A-Za-z0-9_$]*['\"]\\s*,\\s*)?['\"]([A-Za-z_][A-Za-z0-9_$]*)['\"]\\s*\\)\\s*}}"
    );
    private static final Pattern JINJA_BLOCK = Pattern.compile("(?s)\\{%.*?%}|\\{#.*?#}");
    private static final Pattern JINJA_EXPRESSION = Pattern.compile("(?s)\\{\\{.*?}}");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final String TECHNICAL_PREFIX = "_dts_";

    record PlatformColumn(String name, String dataType) {}

    record Finding(boolean blocking, String code, String sourceNodeId, String sourceName, List<String> columns) {}

    private ModelImportSourceColumnCheck() {}

    static List<Finding> check(
        Map<String, UUID> sourceTables,
        Map<String, SourceNode> sources,
        Map<UUID, List<PlatformColumn>> platformColumns,
        Collection<String> sqlTexts,
        Set<String> upstreamModelColumns
    ) {
        // Most imports have no schema drift. Parse SQL lazily only when a declared column is absent.
        java.util.concurrent.atomic.AtomicReference<List<ReadColumn>> referenced = new java.util.concurrent.atomic.AtomicReference<>();
        List<Finding> findings = new ArrayList<>();
        sourceTables.forEach((sourceNodeId, tableId) -> {
            SourceNode source = sources.get(sourceNodeId);
            Set<String> otherUpstreamColumns = new TreeSet<>(upstreamModelColumns);
            sourceTables.keySet().stream().filter(other -> !other.equals(sourceNodeId)).map(sources::get).forEach(other -> {
                if (other != null && other.columns() != null) other.columns().forEach(column -> otherUpstreamColumns.add(lower(column.name())));
            });
            List<PlatformColumn> platform = platformColumns.getOrDefault(tableId, List.of());
            if (source == null || source.columns() == null || source.columns().isEmpty() || platform.isEmpty()) return;
            if (platform.stream().allMatch(column -> lower(column.name()).startsWith(TECHNICAL_PREFIX))) return;
            Map<String, String> platformTypes = new LinkedHashMap<>();
            platform.forEach(column -> platformTypes.putIfAbsent(lower(column.name()), normalizedType(column.dataType())));
            Set<String> missing = new TreeSet<>();
            Set<String> typeChanged = new TreeSet<>();
            for (Column column : source.columns()) {
                String name = lower(column.name());
                if (name.isEmpty()) continue;
                if (!platformTypes.containsKey(name)) {
                    if (referenced.get() == null) referenced.set(readColumns(sqlTexts));
                    if (readsMissingColumn(referenced.get(), name, sourceNodeId, source, sourceTables, sources, otherUpstreamColumns)) missing.add(name);
                    continue;
                }
                String declared = normalizedType(column.dataType());
                String actual = platformTypes.get(name);
                if (declared != null && actual != null && !declared.equals(actual)) typeChanged.add(name + "（" + declared + " → " + actual + "）");
            }
            String label = source.name() == null ? sourceNodeId : source.name();
            if (!missing.isEmpty()) {
                findings.add(new Finding(true, "MODEL_IMPORT_SOURCE_COLUMN_MISSING", sourceNodeId, label, List.copyOf(missing)));
            }
            if (!typeChanged.isEmpty()) {
                findings.add(new Finding(false, "MODEL_IMPORT_SOURCE_COLUMN_TYPE_CHANGED", sourceNodeId, label, List.copyOf(typeChanged)));
            }
        });
        return List.copyOf(findings);
    }

    private record ReadColumn(String name, String relation, boolean qualified) {}

    private static boolean readsMissingColumn(
        List<ReadColumn> references, String column, String sourceId, SourceNode source,
        Map<String, UUID> tables, Map<String, SourceNode> sources, Set<String> otherColumns
    ) {
        String sourceName = identifier(source.name());
        if (!sourceName.contains(".")) {
            String[] parts = sourceId.split("\\.");
            if (parts.length >= 2) sourceName = parts[parts.length - 2] + "." + parts[parts.length - 1];
        }
        String leaf = leaf(sourceName);
        boolean uniqueLeaf = tables.keySet().stream().filter(id -> !id.equals(sourceId))
            .map(sources::get).filter(java.util.Objects::nonNull)
            .noneMatch(other -> leaf(identifier(other.name())).equals(leaf));
        for (ReadColumn reference : references) {
            if (!reference.name().equals(column)) continue;
            if (!reference.qualified()) {
                if (!otherColumns.contains(column)) return true;
            } else if (reference.relation().equals(sourceName) || reference.relation().endsWith("." + sourceName)
                || (uniqueLeaf && !reference.relation().contains(".") && reference.relation().equals(leaf))) {
                return true;
            }
        }
        return false;
    }

    private static List<ReadColumn> readColumns(Collection<String> sqlTexts) {
        List<ReadColumn> result = new ArrayList<>();
        boolean parsedAny = false;
        for (String sql : new java.util.LinkedHashSet<>(sqlTexts)) {
            if (sql == null || sql.isBlank()) continue;
            try {
                var statement = CCJSqlParserUtil.parse(withoutJinja(sql), parser -> parser.withTimeOut(2_000).withAllowComplexParsing(true));
                ReadFinder finder = new ReadFinder();
                finder.getTables(statement);
                result.addAll(finder.columns);
                parsedAny = true;
            } catch (Exception unparseable) {
                // Raw SQL is analysed alongside compiled SQL; one unparsable variant is expected and skipped.
            }
        }
        if (parsedAny) return result;
        // Nothing could be analysed: treat every identifier as an unqualified read rather than silently passing.
        List<ReadColumn> scanned = new ArrayList<>();
        for (String sql : sqlTexts) {
            if (sql == null) continue;
            String code = JINJA_BLOCK.matcher(sql).replaceAll(" ")
                .replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("--[^\\n]*", " ").replaceAll("'(?:[^']|'')*'", " ");
            Matcher matcher = IDENTIFIER.matcher(code);
            while (matcher.find()) scanned.add(new ReadColumn(matcher.group().toLowerCase(Locale.ROOT), "", false));
        }
        return scanned;
    }

    /** dbt Jinja reduced to plain SQL: sources and refs keep their relation names, other templating is neutralised. */
    static String withoutJinja(String sql) {
        String resolved = SOURCE.matcher(sql).replaceAll("$1.$2");
        resolved = CONFIG.matcher(resolved).replaceAll(" ");
        resolved = REF.matcher(resolved).replaceAll("$1");
        resolved = JINJA_BLOCK.matcher(resolved).replaceAll(" ");
        return JINJA_EXPRESSION.matcher(resolved).replaceAll("dts_jinja_expression");
    }

    /** Use the project's SQL AST engine, retaining select scopes so a nested alias cannot shadow another source. */
    private static final class ReadFinder extends TablesNamesFinder<Void> {
        private final Deque<Map<String, String>> scopes = new ArrayDeque<>();
        private final List<ReadColumn> columns = new ArrayList<>();
        private Set<String> outputAliases = Set.of();

        @Override
        public <S> Void visit(PlainSelect select, S context) {
            Map<String, String> relations = new LinkedHashMap<>();
            relation(relations, select.getFromItem());
            if (select.getJoins() != null) select.getJoins().forEach(join -> relation(relations, join.getRightItem()));
            scopes.push(relations);
            Set<String> parentAliases = outputAliases;
            outputAliases = Set.of();
            try {
                Void result = super.visit(select, context);
                Set<String> projected = new TreeSet<>();
                if (select.getSelectItems() != null) select.getSelectItems().forEach(item -> {
                    if (item.getAlias() != null) projected.add(identifier(item.getAlias().getName()));
                    else if (item.getExpression() instanceof net.sf.jsqlparser.schema.Column column) projected.add(identifier(column.getColumnName()));
                });
                outputAliases = projected;
                // TablesNamesFinder omits these tails. They read input columns or refer to projected aliases.
                if (select.getGroupBy() != null && select.getGroupBy().getGroupByExpressionList() != null) {
                    select.getGroupBy().getGroupByExpressionList().forEach(value -> {
                        if (value instanceof net.sf.jsqlparser.expression.Expression expression) expression.accept(this, context);
                    });
                }
                if (select.getOrderByElements() != null) select.getOrderByElements().forEach(order -> order.getExpression().accept(this, context));
                return result;
            } finally {
                outputAliases = parentAliases;
                scopes.pop();
            }
        }

        @Override
        public <S> Void visit(net.sf.jsqlparser.schema.Column column, S context) {
            String qualifier = column.getTable() == null ? "" : identifier(column.getTable().getFullyQualifiedName());
            if (qualifier.isEmpty() && outputAliases.contains(identifier(column.getColumnName()))) return null;
            String relation = "";
            if (!qualifier.isEmpty()) {
                for (Map<String, String> scope : scopes) {
                    if (scope.containsKey(qualifier)) { relation = scope.get(qualifier); break; }
                }
            }
            columns.add(new ReadColumn(identifier(column.getColumnName()), relation, !qualifier.isEmpty()));
            return null;
        }

        private static void relation(Map<String, String> scope, FromItem item) {
            if (item == null) return;
            String relation = item instanceof Table table ? identifier(table.getFullyQualifiedName()) : "";
            if (!relation.isEmpty()) {
                scope.put(relation, relation);
                String leaf = leaf(relation);
                scope.merge(leaf, relation, (left, right) -> left.equals(right) ? left : "");
            }
            if (item.getAlias() != null) scope.put(identifier(item.getAlias().getName()), relation);
        }
    }

    private static String identifier(String value) {
        return lower(value).replace("\"", "").replace("`", "").replace("[", "").replace("]", "");
    }

    private static String leaf(String value) {
        return value.substring(value.lastIndexOf('.') + 1);
    }

    /** Type names compared without length, precision or case: varchar(64) and VARCHAR are the same type here. */
    static String normalizedType(String type) {
        if (type == null || type.isBlank()) return null;
        String base = type.trim().toLowerCase(Locale.ROOT).replaceAll("\\(.*\\)", "").trim();
        return switch (base) {
            case "character varying", "varchar", "text", "string" -> "text";
            case "int", "integer", "int4" -> "integer";
            case "bigint", "int8" -> "bigint";
            case "numeric", "decimal" -> "numeric";
            case "timestamp", "timestamp without time zone" -> "timestamp";
            case "timestamptz", "timestamp with time zone" -> "timestamptz";
            case "bool", "boolean" -> "boolean";
            default -> base;
        };
    }

    private static String lower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
