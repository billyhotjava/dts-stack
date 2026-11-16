package com.yuzhi.dts.platform.service.modeling;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Bounded text expressions inside the canonical dbt compiler. INPUT uses the existing field mapping. */
final class ModelFieldExpressionSupport {
    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final List<FunctionDefinition> FUNCTIONS = List.of(
        new FunctionDefinition("TRIM", "去除两端空格", 1, List.of()),
        new FunctionDefinition("EMPTY_TO_NULL", "空字符串转空值", 1, List.of()),
        new FunctionDefinition("UPPER", "转大写", 1, List.of()),
        new FunctionDefinition("LOWER", "转小写", 1, List.of()),
        new FunctionDefinition("COALESCE", "空值填入指定文本", 2, List.of()),
        new FunctionDefinition(ModelDateTextParser.FUNCTION, "日期文本解析", 2, ModelDateTextParser.formats()),
        new FunctionDefinition(ModelDecimalTextParser.FUNCTION, "金额文本解析", 2, ModelDecimalTextParser.formats()),
        new FunctionDefinition(ModelTimestampTextParser.FUNCTION, "日期时间文本解析", 2, ModelTimestampTextParser.formats()),
        new FunctionDefinition(ModelReferenceCodeMapping.FUNCTION, "参考码表映射", 2, List.of())
    );
    private ModelFieldExpressionSupport() {}
    public record FunctionDefinition(String code, String label, int argumentCount, List<String> formatOptions) {
        public FunctionDefinition {
            formatOptions = List.copyOf(formatOptions);
        }
    }
    static List<FunctionDefinition> functions() { return FUNCTIONS; }

    static void validate(Map<String, Object> settings) {
        if (!settings.containsKey("fieldExpressions")) return;
        if (settings.containsKey("aggregations")) fail("AGGREGATION_UNSUPPORTED", "fields");
        Object raw = settings.get("fieldExpressions");
        if (!(raw instanceof Map<?, ?> config) || !config.keySet().equals(Set.of("version", "fields"))) fail("INVALID", "fields");
        Map<?, ?> config = (Map<?, ?>) raw;
        if (!(config.get("version") instanceof Number v) || v.doubleValue() != 1) fail("VERSION_UNSUPPORTED", "version");
        if (!(config.get("fields") instanceof List<?> fields) || fields.isEmpty() || fields.size() > 200) fail("BUDGET", "fields");
        Set<String> targets = new HashSet<>();
        int[] expressionBudget = new int[]{0, 0};
        for (Object item : (List<?>) config.get("fields")) {
            if (!(item instanceof Map<?, ?> binding) || !binding.keySet().equals(Set.of("targetField", "expression"))) fail("INVALID", "fields");
            Map<?, ?> binding = (Map<?, ?>) item;
            if (!(binding.get("targetField") instanceof String target) || !IDENTIFIER.matcher(target).matches() || !targets.add(target)) fail("TARGET_INVALID", "fields");
            expressionBudget[0] = 0;
            validateNode(binding.get("expression"), 0, expressionBudget, binding.get("targetField").toString());
        }
    }

    private static void validateNode(Object raw, int depth, int[] count, String path) {
        if (depth > 8 || ++count[0] > 64) fail("BUDGET", path);
        if (!(raw instanceof Map<?, ?>)) fail("INVALID", path);
        Map<?, ?> node = (Map<?, ?>) raw;
        if ("INPUT".equals(node.get("kind")) && node.keySet().equals(Set.of("kind"))) return;
        if (!"CALL".equals(node.get("kind")) || !node.keySet().equals(Set.of("kind", "function", "arguments"))) fail("INVALID", path);
        FunctionDefinition function = FUNCTIONS.stream().filter(f -> f.code().equals(node.get("function"))).findFirst().orElse(null);
        if (function == null) fail("FUNCTION_UNSUPPORTED", path);
        if (!(node.get("arguments") instanceof List<?> args) || args.size() != function.argumentCount()) fail("ARGUMENTS_INVALID", path);
        List<?> args = (List<?>) node.get("arguments");
        validateNode(args.get(0), depth + 1, count, path + ".input");
        if (function.argumentCount() == 2) {
            if (++count[0] > 64 || !(args.get(1) instanceof Map<?, ?> literal) || !literal.keySet().equals(Set.of("kind", "value")) ||
                !"LITERAL".equals(literal.get("kind")) || !(literal.get("value") instanceof String text)
                || text.length() > (ModelReferenceCodeMapping.FUNCTION.equals(function.code()) ? ModelReferenceCodeMapping.MAX_LITERAL_LENGTH : 1024) ||
                text.indexOf('\0') >= 0 || text.contains("{{") || text.contains("{%") || text.contains("{#")) fail("LITERAL_INVALID", path + ".default");
            count[1] += ((String) ((Map<?, ?>) args.get(1)).get("value")).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (count[1] > 2_000_000) fail("BUDGET", path);
            if (ModelReferenceCodeMapping.FUNCTION.equals(function.code())) {
                ModelReferenceCodeMapping.read((String) ((Map<?, ?>) args.get(1)).get("value"));
            }
            if (ModelDateTextParser.FUNCTION.equals(function.code()) &&
                !ModelDateTextParser.supports((String) ((Map<?, ?>) args.get(1)).get("value"))) {
                fail("DATE_FORMAT_UNSUPPORTED", path + ".format");
            }
            if (ModelDecimalTextParser.FUNCTION.equals(function.code()) &&
                !ModelDecimalTextParser.supports((String) ((Map<?, ?>) args.get(1)).get("value"))) {
                fail("DECIMAL_FORMAT_UNSUPPORTED", path + ".format");
            }
            if (ModelTimestampTextParser.FUNCTION.equals(function.code()) &&
                !ModelTimestampTextParser.supports((String) ((Map<?, ?>) args.get(1)).get("value"))) {
                fail("TIMESTAMP_FORMAT_UNSUPPORTED", path + ".format");
            }
        }
    }

    static String unknownTarget(Map<String, Object> settings, List<String> fields) {
        for (String target : expressions(settings).keySet()) if (!fields.contains(target)) return target;
        return null;
    }

    static Map<String, Object> expressions(Map<String, Object> settings) {
        validate(settings);
        Object config = settings.get("fieldExpressions");
        if (config == null) return Map.of();
        Map<String, Object> result = new TreeMap<>();
        for (Object item : (List<?>) ((Map<?, ?>) config).get("fields")) {
            Map<?, ?> binding = (Map<?, ?>) item;
            result.put((String) binding.get("targetField"), binding.get("expression"));
        }
        return result;
    }

    static String render(Object raw, String mappedSource, String targetType) {
        Map<?, ?> node = (Map<?, ?>) raw;
        if ("INPUT".equals(node.get("kind"))) return "cast(" + mappedSource + " as text)";
        List<?> args = (List<?>) node.get("arguments");
        String value = render(args.get(0), mappedSource, targetType);
        return switch ((String) node.get("function")) {
            case "TRIM" -> "trim(" + value + ")";
            case "EMPTY_TO_NULL" -> "nullif(" + value + ", '')";
            case "UPPER" -> "upper(" + value + ")";
            case "LOWER" -> "lower(" + value + ")";
            case ModelReferenceCodeMapping.FUNCTION -> ModelReferenceCodeMapping.render(value,
                (String) ((Map<?, ?>) args.get(1)).get("value"), targetType);
            case ModelTimestampTextParser.FUNCTION -> requireParsed(value,
                rawValue -> ModelTimestampTextParser.render(rawValue,(String)((Map<?,?>)args.get(1)).get("value")),"TIMESTAMP");
            case ModelDateTextParser.FUNCTION -> requireParsed(value,
                rawValue -> ModelDateTextParser.render(rawValue,(String)((Map<?,?>)args.get(1)).get("value")),"DATE");
            case ModelDecimalTextParser.FUNCTION -> requireParsed(value,
                rawValue -> ModelDecimalTextParser.render(rawValue,(String)((Map<?,?>)args.get(1)).get("value"),targetType),"DECIMAL");
            case "COALESCE" -> "coalesce(" + value + ", E'" + ((String) ((Map<?, ?>) args.get(1)).get("value")).replace("\\", "\\\\").replace("'", "''") + "')";
            default -> throw new IllegalArgumentException("IMPLEMENTATION_FIELD_EXPRESSION_FUNCTION_UNSUPPORTED");
        };
    }

    /** NULL remains a normal input; a non-NULL value that cannot be parsed must not become a successful NULL result. */
    private static String requireParsed(String input,java.util.function.Function<String,String> parser,String kind) {
        String raw="__dts_expression_input.value";
        return "(select __dts_expression_parse.value from (select "+input+" as value offset 0) __dts_expression_input"
            +" cross join lateral (select "+parser.apply(raw)+" as value offset 0) __dts_expression_parse"
            +" where case when "+raw+" is not null and __dts_expression_parse.value is null"
            // Depend on the input length so PostgreSQL cannot fold the failing cast before CASE chooses its branch.
            +" then ('DTS_PARSE_"+kind+"_INVALID_' || char_length(cast("+raw+" as text))::text)::boolean else true end)";
    }

    private static void fail(String reason, String path) {
        throw new ModelingDbtCompiler.CompileException("IMPLEMENTATION_FIELD_EXPRESSION_" + reason + ":" + path);
    }
}
