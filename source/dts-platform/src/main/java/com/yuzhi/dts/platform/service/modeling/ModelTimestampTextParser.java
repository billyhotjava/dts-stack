package com.yuzhi.dts.platform.service.modeling;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict text parsing; offset-bearing and local timestamps cannot silently change timezone semantics. */
final class ModelTimestampTextParser {
    static final String FUNCTION = "PARSE_TIMESTAMP";
    private static final List<String> FORMATS = List.of("LOCAL_ISO", "LOCAL_SLASH", "ISO_OFFSET");
    private ModelTimestampTextParser() {}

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
            Map<?, ?> node = (Map<?, ?>) entry.getValue();
            while ("CALL".equals(node.get("kind"))) {
                List<?> args = (List<?>) node.get("arguments");
                if (FUNCTION.equals(node.get("function"))) {
                    String format = (String) ((Map<?, ?>) args.get(1)).get("value");
                    String field = entry.getKey();
                    String declaredType = fieldTypes.get(field);
                    if (declaredType == null) return issue("REQUIRED", field);
                    String type = ModelFieldPhysicalTypeContract.requireSupported(declaredType).postgresType();
                    boolean offset = "ISO_OFFSET".equals(format);
                    if (!"text".equals(type) &&
                        !(offset ? "timestamp with time zone" : "timestamp without time zone").equals(type)) {
                        return issue("UNSUPPORTED", field);
                    }
                    if (configuredCasts != null) {
                        if (!(configuredCasts instanceof Map<?, ?> casts)) return issue("UNSUPPORTED", field);
                        Object cast = casts.get(field);
                        if (cast == null) {
                            String source = mappings.stream().filter(mapping -> mapping.targetField().equals(field))
                                .map(ModelLifecycleContract.FieldMapping::sourceField).findFirst().orElse(field);
                            cast = casts.get(source);
                        }
                        Set<String> allowed = offset ? Set.of("string") : Set.of("string", "timestamp");
                        if (cast != null && !allowed.contains(cast.toString().toLowerCase(java.util.Locale.ROOT))) {
                            return issue("UNSUPPORTED", field);
                        }
                    }
                }
                node = (Map<?, ?>) args.getFirst();
            }
        }
        return null;
    }

    private static TypeIssue issue(String reason, String field) {
        return new TypeIssue("IMPLEMENTATION_FIELD_EXPRESSION_TIMESTAMP_TARGET_TYPE_" + reason, field);
    }

    static String render(String input, String format) {
        if (!supports(format)) throw new IllegalArgumentException("Unsupported timestamp text format");
        String value = "__dts_timestamp_input.value";
        String separator = "LOCAL_SLASH".equals(format) ? "/" : "-";
        String pattern = "^[0-9]{4}" + separator + "[0-9]{2}" + separator
            + "[0-9]{2}[ T][0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,6})?";
        if ("ISO_OFFSET".equals(format)) {
            pattern += "(Z|[+-](0[0-9]|1[0-3]):[0-5][0-9]|[+-]14:00)";
        }
        pattern += "$";
        String date = ModelDateTextParser.render("substring(" + value + " from 1 for 10)",
            "LOCAL_SLASH".equals(format) ? "YYYY/MM/DD" : "YYYY-MM-DD");
        String validTime = "cast(substring(" + value + " from 12 for 2) as integer) between 0 and 23"
            + " and cast(substring(" + value + " from 15 for 2) as integer) between 0 and 59"
            + " and cast(substring(" + value + " from 18 for 2) as integer) between 0 and 59";
        String suffix = "ISO_OFFSET".equals(format)
            ? "case when right(" + value + ", 1)='Z' then substring(" + value
                + " from 12 for char_length(" + value + ")-12) || '+00:00' else substring(" + value + " from 12) end"
            : "substring(" + value + " from 12)";
        return "(select case when char_length(" + value + ") between 19 and 32 and " + value + " !~ '[[:cntrl:]]' and " + value + " ~ '"
            + pattern + "' then (select case when normalized_date is not null and " + validTime
            + " then normalized_date || ' ' || " + suffix + " else null end"
            + " from (select " + date + " as normalized_date offset 0) as __dts_timestamp_date)"
            // Prevent repeated evaluation of composed INPUT expressions; this is not a scan budget.
            + " else null end from (select btrim(" + input + ") as value offset 0) as __dts_timestamp_input)";
    }
}
