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
        new FunctionDefinition(ModelTimestampTextParser.FUNCTION, "日期时间文本解析", 2, ModelTimestampTextParser.formats())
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
        for (Object item : (List<?>) config.get("fields")) {
            if (!(item instanceof Map<?, ?> binding) || !binding.keySet().equals(Set.of("targetField", "expression"))) fail("INVALID", "fields");
            Map<?, ?> binding = (Map<?, ?>) item;
            if (!(binding.get("targetField") instanceof String target) || !IDENTIFIER.matcher(target).matches() || !targets.add(target)) fail("TARGET_INVALID", "fields");
            validateNode(binding.get("expression"), 0, new int[]{0}, binding.get("targetField").toString());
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
                !"LITERAL".equals(literal.get("kind")) || !(literal.get("value") instanceof String text) || text.length() > 1024 ||
                text.indexOf('\0') >= 0 || text.contains("{{") || text.contains("{%") || text.contains("{#")) fail("LITERAL_INVALID", path + ".default");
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
            case ModelTimestampTextParser.FUNCTION -> ModelTimestampTextParser.render(value, (String) ((Map<?, ?>) args.get(1)).get("value"));
            case ModelDateTextParser.FUNCTION -> ModelDateTextParser.render(value, (String) ((Map<?, ?>) args.get(1)).get("value"));
            case ModelDecimalTextParser.FUNCTION -> ModelDecimalTextParser.render(value, (String) ((Map<?, ?>) args.get(1)).get("value"), targetType);
            case "COALESCE" -> "coalesce(" + value + ", E'" + ((String) ((Map<?, ?>) args.get(1)).get("value")).replace("\\", "\\\\").replace("'", "''") + "')";
            default -> throw new IllegalArgumentException("IMPLEMENTATION_FIELD_EXPRESSION_FUNCTION_UNSUPPORTED");
        };
    }

    private static void fail(String reason, String path) {
        throw new ModelingDbtCompiler.CompileException("IMPLEMENTATION_FIELD_EXPRESSION_" + reason + ":" + path);
    }
}
