package com.yuzhi.dts.platform.service.modeling;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Explicit row selection order; shares the existing ModelImplementation settings and revision. */
final class ModelDeduplicationSettings {
    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private ModelDeduplicationSettings() {}

    static void validate(Map<String, Object> settings) {
        Object value = settings.get("deduplication");
        if (value == null) return;
        Object keys = settings.containsKey("deduplicateBy") ? settings.get("deduplicateBy") : settings.get("dedupBy");
        if (!(keys instanceof List<?> fields) || fields.isEmpty() || settings.containsKey("aggregations")) fail("KEYS_REQUIRED");
        if (!(value instanceof Map<?, ?> rule) || !rule.keySet().equals(Set.of("orderBy", "tieBreakers"))) fail("INVALID");
        Map<?, ?> rule = (Map<?, ?>) value;
        Object rawOrder = rule.get("orderBy"), rawTies = rule.get("tieBreakers");
        if (!(rawOrder instanceof List<?> order) || order.isEmpty() || order.size() > 8) fail("ORDER_REQUIRED");
        if (!(rawTies instanceof List<?> ties) || ties.isEmpty() || ties.size() > 8) fail("TIE_BREAKER_REQUIRED");
        Set<String> seen = new HashSet<>();
        for (Object item : (List<?>) rawOrder) {
            if (!(item instanceof Map<?, ?> row) || !row.keySet().equals(Set.of("field", "direction", "nulls"))) fail("ORDER_INVALID");
            Map<?, ?> row = (Map<?, ?>) item;
            String field = field(row.get("field"));
            if (!seen.add(field) || !(row.get("direction") instanceof String direction && Set.of("ASC", "DESC").contains(direction)) || !(row.get("nulls") instanceof String nulls && Set.of("FIRST", "LAST").contains(nulls))) fail("ORDER_INVALID");
        }
        for (Object item : (List<?>) rawTies) {
            String field = field(item);
            if (!seen.add(field) || ((List<?>) keys).contains(field)) fail("TIE_BREAKER_INVALID");
        }
    }

    static String unknownField(Map<String, Object> settings, List<String> outputFields) {
        validate(settings);
        if (!(settings.get("deduplication") instanceof Map<?, ?> rule)) return null;
        List<?> keys = (List<?>) settings.getOrDefault("deduplicateBy", settings.get("dedupBy"));
        for (Object key : keys) if (!outputFields.contains(key)) return key.toString();
        for (Object row : (List<?>) rule.get("orderBy")) {
            String field = (String) ((Map<?, ?>) row).get("field");
            if (!outputFields.contains(field)) return field;
        }
        for (Object field : (List<?>) rule.get("tieBreakers")) if (!outputFields.contains(field)) return field.toString();
        return null;
    }

    static String orderSql(Map<String, Object> settings, List<String> outputFields) {
        validate(settings);
        if (unknownField(settings, outputFields) != null) fail("FIELD_UNKNOWN");
        Object value = settings.get("deduplication");
        if (value == null) return null; // Existing revisions retain their original behavior.
        Map<?, ?> rule = (Map<?, ?>) value;
        List<String> result = new ArrayList<>();
        for (Object item : (List<?>) rule.get("orderBy")) {
            Map<?, ?> row = (Map<?, ?>) item;
            String field = field(row.get("field"));
            if (!outputFields.contains(field)) fail("FIELD_UNKNOWN");
            result.add(field + " " + row.get("direction").toString().toLowerCase(Locale.ROOT) + " nulls " + row.get("nulls").toString().toLowerCase(Locale.ROOT));
        }
        for (Object item : (List<?>) rule.get("tieBreakers")) {
            String field = field(item);
            if (!outputFields.contains(field)) fail("FIELD_UNKNOWN");
            result.add(field + " asc nulls last");
        }
        return String.join(", ", result);
    }

    private static String field(Object value) {
        if (!(value instanceof String text) || !IDENTIFIER.matcher(text).matches()) fail("FIELD_INVALID");
        return (String) value;
    }
    private static void fail(String reason) {
        throw new ModelingDbtCompiler.CompileException("IMPLEMENTATION_DEDUPLICATION_" + reason);
    }
}
