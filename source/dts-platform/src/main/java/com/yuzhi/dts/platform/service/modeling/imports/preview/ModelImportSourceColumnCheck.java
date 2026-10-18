package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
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
        Set<String> referenced = identifiers(sqlTexts);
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
                    if (referenced.contains(name) && !otherUpstreamColumns.contains(name)) missing.add(name);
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

    /** Identifiers named anywhere in the SQL; string literals and comments are stripped first. */
    static Set<String> identifiers(Collection<String> sqlTexts) {
        Set<String> result = new TreeSet<>();
        for (String sql : sqlTexts) {
            if (sql == null) continue;
            String code = sql
                .replaceAll("(?s)/\\*.*?\\*/", " ")
                .replaceAll("--[^\\n]*", " ")
                .replaceAll("'(?:[^']|'')*'", " ");
            Matcher matcher = IDENTIFIER.matcher(code);
            while (matcher.find()) result.add(matcher.group().toLowerCase(Locale.ROOT));
        }
        return result;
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
