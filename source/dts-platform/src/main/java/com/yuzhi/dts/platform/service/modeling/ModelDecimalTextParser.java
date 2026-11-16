package com.yuzhi.dts.platform.service.modeling;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict bounded decimal text normalization; no rounding, unit conversion or database access. */
final class ModelDecimalTextParser {
    static final String FUNCTION = "PARSE_DECIMAL";
    private static final List<String> FORMATS = List.of("PLAIN", "COMMA_GROUPED");
    private static final Set<String> CAST_TYPES = Set.of("string", "decimal");
    private ModelDecimalTextParser() {}
    static List<String> formats() { return FORMATS; }
    static boolean supports(String format) { return FORMATS.contains(format); }

    static boolean included(Object expression) {
        Map<?, ?> node = (Map<?, ?>) expression;
        while ("CALL".equals(node.get("kind"))) {
            if (FUNCTION.equals(node.get("function"))) return true;
            node = (Map<?, ?>) ((List<?>) node.get("arguments")).getFirst();
        }
        return false;
    }

    record TypeIssue(String code, String targetField) {}

    static TypeIssue targetIssue(Map<String, Object> expressions, Map<String, String> fieldTypes,
        Object configuredCasts, List<ModelLifecycleContract.FieldMapping> mappings) {
        for (var entry : expressions.entrySet()) {
            if (!included(entry.getValue())) continue;
            String field = entry.getKey();
            String type = fieldTypes.get(field);
            if (type == null) return new TypeIssue("IMPLEMENTATION_FIELD_EXPRESSION_DECIMAL_TARGET_TYPE_REQUIRED", field);
            String physical = ModelFieldPhysicalTypeContract.requireSupported(type).postgresType();
            if (!physical.equals("text") && !physical.equals("numeric") && !physical.startsWith("numeric(")) {
                return new TypeIssue("IMPLEMENTATION_FIELD_EXPRESSION_DECIMAL_TARGET_TYPE_UNSUPPORTED", field);
            }
            if (configuredCasts == null) continue;
            if (!(configuredCasts instanceof Map<?, ?> casts)) {
                return new TypeIssue("IMPLEMENTATION_FIELD_EXPRESSION_DECIMAL_TARGET_TYPE_UNSUPPORTED", field);
            }
            Object cast = casts.get(field);
            if (cast == null) {
                String source = mappings.stream().filter(mapping -> mapping.targetField().equals(field))
                    .map(ModelLifecycleContract.FieldMapping::sourceField).findFirst().orElse(field);
                cast = casts.get(source);
            }
            if (cast != null && !CAST_TYPES.contains(cast.toString().toLowerCase(java.util.Locale.ROOT))) {
                return new TypeIssue("IMPLEMENTATION_FIELD_EXPRESSION_DECIMAL_TARGET_TYPE_UNSUPPORTED", field);
            }
        }
        return null;
    }

    static String render(String input, String format, String targetType) {
        String pattern = switch (format) {
            case "PLAIN" -> "^[+-]?[0-9]+([.][0-9]+)?$";
            case "COMMA_GROUPED" -> "^[+-]?([0-9]+|[0-9]{1,3}(,[0-9]{3})+)([.][0-9]+)?$";
            default -> throw new IllegalArgumentException("Unsupported decimal text format");
        };
        String clean = "__dts_decimal_clean.value";
        String wholeDigits = "char_length(ltrim(split_part(ltrim(" + clean + ", '+-'), '.', 1), '0'))";
        String fractionDigits = "char_length(split_part(" + clean + ", '.', 2))";
        String bounds = wholeDigits + " + " + fractionDigits + " <= 38 and " + fractionDigits + " <= 18";
        String physical = ModelFieldPhysicalTypeContract.requireSupported(targetType).postgresType();
        if (physical.startsWith("numeric(")) {
            // The closed physical type contract has already normalized and bounded these integers.
            String[] parts = physical.substring(8, physical.length() - 1).split(",");
            int precision = Integer.parseInt(parts[0]);
            int scale = Integer.parseInt(parts[1]);
            bounds += " and " + wholeDigits + " <= " + (precision - scale) + " and " + fractionDigits + " <= " + scale;
        }
        return "(select case when char_length(__dts_decimal_input.value) between 1 and 256"
            + " and __dts_decimal_input.value ~ '" + pattern + "' then"
            + " (select case when " + bounds + " then cast(cast(" + clean + " as numeric) as text) else null end"
            + " from (select replace(__dts_decimal_input.value, ',', '') as value offset 0) as __dts_decimal_clean)"
            // Scalar projection fences prevent repeated expansion of nested parser input expressions.
            // They do not impose a scan budget or guarantee a bounded production query.
            + " else null end from (select btrim(" + input + ") as value offset 0) as __dts_decimal_input)";
    }
}
