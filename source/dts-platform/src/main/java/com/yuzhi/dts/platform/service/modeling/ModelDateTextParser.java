package com.yuzhi.dts.platform.service.modeling;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict YMD text normalization inside the existing compiler. No connection or row access. */
final class ModelDateTextParser {
    static final String FUNCTION = "PARSE_DATE";
    private static final List<String> FORMATS = List.of("AUTO_YMD", "YYYY-MM-DD", "YYYY/MM/DD", "YYYYMMDD");
    private static final Set<String> TARGET_TYPES = Set.of("text", "date", "timestamp without time zone");
    private static final Set<String> CAST_TYPES = Set.of("string", "date", "timestamp");
    private ModelDateTextParser() {}

    static boolean supports(String format) { return FORMATS.contains(format); }
    static List<String> formats() { return FORMATS; }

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
            if (type == null) return new TypeIssue("IMPLEMENTATION_FIELD_EXPRESSION_DATE_TARGET_TYPE_REQUIRED", field);
            if (!TARGET_TYPES.contains(ModelFieldPhysicalTypeContract.requireSupported(type).postgresType())) {
                return new TypeIssue("IMPLEMENTATION_FIELD_EXPRESSION_DATE_TARGET_TYPE_UNSUPPORTED", field);
            }
            if (configuredCasts == null) continue;
            if (!(configuredCasts instanceof Map<?, ?> casts)) {
                return new TypeIssue("IMPLEMENTATION_FIELD_EXPRESSION_DATE_TARGET_TYPE_UNSUPPORTED", field);
            }
            Object cast = casts.get(field);
            if (cast == null) {
                String source = mappings.stream().filter(mapping -> mapping.targetField().equals(field))
                    .map(ModelLifecycleContract.FieldMapping::sourceField).findFirst().orElse(field);
                cast = casts.get(source);
            }
            if (cast != null && !CAST_TYPES.contains(cast.toString().toLowerCase(java.util.Locale.ROOT))) {
                return new TypeIssue("IMPLEMENTATION_FIELD_EXPRESSION_DATE_TARGET_TYPE_UNSUPPORTED", field);
            }
        }
        return null;
    }

    static String render(String input, String format) {
        String value = "__dts_date_input.value";
        String dash = "char_length(" + value + ") = 10 and " + value + " ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$'";
        String slash = "char_length(" + value + ") = 10 and " + value + " ~ '^[0-9]{4}/[0-9]{2}/[0-9]{2}$'";
        String digits = "char_length(" + value + ") = 8 and " + value + " ~ '^[0-9]{8}$'";
        String match = switch (format) {
            case "YYYY-MM-DD" -> dash;
            case "YYYY/MM/DD" -> slash;
            case "YYYYMMDD" -> digits;
            case "AUTO_YMD" -> "(" + dash + ") or (" + slash + ") or (" + digits + ")";
            default -> throw new IllegalArgumentException("Unsupported date text format");
        };
        String compact = "replace(replace(" + value + ", '-', ''), '/', '')";
        String calendar = "year_value between 1 and 9999 and month_value between 1 and 12"
            + " and day_value between 1 and case"
            + " when month_value in (4, 6, 9, 11) then 30"
            + " when month_value = 2 then case"
            + " when year_value % 400 = 0 or (year_value % 4 = 0 and year_value % 100 <> 0) then 29 else 28 end"
            + " else 31 end";
        String normalized = "substring(" + compact + " from 1 for 4) || '-' || substring(" + compact
            + " from 5 for 2) || '-' || substring(" + compact + " from 7 for 2)";
        return "(select case when (" + match + ") then"
            + " (select case when " + calendar + " then " + normalized + " else null end"
            + " from (values (cast(substring(" + compact + " from 1 for 4) as integer),"
            + " cast(substring(" + compact + " from 5 for 2) as integer),"
            + " cast(substring(" + compact + " from 7 for 2) as integer)))"
            + " as __dts_date_parts(year_value, month_value, day_value))"
            // OFFSET 0 keeps PostgreSQL from duplicating nested input expressions during subquery pull-up.
            // This scalar optimization fence is not a data scan or execution budget.
            + " else null end from (select btrim(" + input + ") as value offset 0) as __dts_date_input)";
    }
}
