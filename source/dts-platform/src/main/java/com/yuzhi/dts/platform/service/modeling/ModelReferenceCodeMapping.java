package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.governance.ReferenceCodeService.ModelingMappingSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.codec.digest.DigestUtils;

/** Frozen governance mappings inside the existing expression IR; SQL uses literals and never reads a live code table. */
public final class ModelReferenceCodeMapping {
    public static final String FUNCTION = "MAP_REFERENCE_CODE";
    public static final int MAX_LITERAL_LENGTH = 262_144;
    private static final ObjectMapper JSON = new ObjectMapper();
    private ModelReferenceCodeMapping() {}

    public record Value(String sourceCode, String standardCode) {}
    public record Snapshot(String codeTypeId, String codeTypeCode, String version, String sourceSystem,
        String checksum, List<Value> values) {
        public Snapshot { values = List.copyOf(values); }
    }
    public record Rule(Snapshot snapshot, String unmatched, String missing) {}
    public record TypeIssue(String code, String targetField) {}

    public static Snapshot snapshot(ModelingMappingSnapshot owner) {
        List<Value> values = owner.values().stream().map(value -> new Value(value.sourceCode(), value.standardCode()))
            .sorted(Comparator.comparing(Value::sourceCode)).toList();
        String checksum = checksum(owner.codeTypeId(), owner.codeTypeCode(), owner.version(), owner.sourceSystem(), values);
        return new Snapshot(owner.codeTypeId(), owner.codeTypeCode(), owner.version(), owner.sourceSystem(), checksum, values);
    }

    static Rule read(String literal) {
        if (literal == null || literal.length() > MAX_LITERAL_LENGTH) throw invalid("BUDGET");
        JsonNode root;
        try {
            root = JSON.readTree(literal);
        } catch (JsonProcessingException failure) {
            var translated = invalid("INVALID_JSON"); translated.initCause(failure); throw translated;
        }
        keys(root, Set.of("snapshot", "unmatched", "missing"));
        String unmatched = text(root, "unmatched", 10), missing = text(root, "missing", 10);
        if (!Set.of("FAIL", "NULL").contains(unmatched) || !Set.of("FAIL", "NULL").contains(missing)) throw invalid("POLICY");
        JsonNode ref = root.get("snapshot");
        keys(ref, Set.of("codeTypeId", "codeTypeCode", "version", "sourceSystem", "checksum", "values"));
        String id = text(ref, "codeTypeId", 64), code = text(ref, "codeTypeCode", 64), version = text(ref, "version", 32);
        String system = text(ref, "sourceSystem", 64), checksum = text(ref, "checksum", 64);
        if (!id.matches("[A-Za-z0-9_.:-]{1,64}") || !code.matches("[A-Za-z0-9_.:-]{1,64}")
            || !checksum.matches("[a-f0-9]{64}")) throw invalid("REFERENCE");
        JsonNode rows = ref.get("values");
        if (!rows.isArray() || rows.isEmpty() || rows.size() > 1000) throw invalid("BUDGET");
        List<Value> values = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode row : rows) {
            keys(row, Set.of("sourceCode", "standardCode"));
            String source = text(row, "sourceCode", 64), target = text(row, "standardCode", 64);
            if (!source.matches("[A-Za-z0-9_.:/+-]{1,64}") || !target.matches("[A-Za-z0-9_.:/+-]{1,64}")
                || !seen.add(source)) throw invalid("KEY_CONFLICT");
            values.add(new Value(source, target));
        }
        values.sort(Comparator.comparing(Value::sourceCode));
        if (!checksum.equals(checksum(id, code, version, system, values))) throw invalid("CHECKSUM");
        return new Rule(new Snapshot(id, code, version, system, checksum, values), unmatched, missing);
    }

    static String render(String input, String literal, String targetType) {
        if (!textType(targetType)) throw invalid("TARGET_TEXT_REQUIRED");
        Rule rule = read(literal);
        if (!fits(rule.snapshot(), targetType)) throw invalid("TARGET_LENGTH");
        String value = "__dts_reference_input.value";
        StringBuilder sql = new StringBuilder("(select case when ").append(value).append(" is null then ")
            .append("FAIL".equals(rule.missing()) ? rejected(value, "MISSING") : "null::text");
        for (Value row : rule.snapshot().values()) {
            sql.append(" when ").append(value).append(" = '").append(row.sourceCode())
                .append("' then '").append(row.standardCode()).append("'");
        }
        return sql.append(" else ").append("FAIL".equals(rule.unmatched()) ? rejected(value, "UNMATCHED") : "null::text")
            .append(" end from (select cast(").append(input).append(" as text) as value offset 0) __dts_reference_input)").toString();
    }

    private static String rejected(String input, String reason) {
        return "cast(('DTS_REFERENCE_CODE_" + reason + "_' || coalesce(char_length(" + input + "),0)::text)::boolean as text)";
    }

    static TypeIssue targetIssue(Map<String, Object> expressions, Map<String, String> types, Object casts,
        List<ModelLifecycleContract.FieldMapping> mappings) {
        for (var entry : expressions.entrySet()) {
            if (!contains(entry.getValue())) continue;
            String name = entry.getKey();
            String source = mappings.stream().filter(mapping -> name.equals(mapping.targetField()))
                .map(ModelLifecycleContract.FieldMapping::sourceField).findFirst().orElse(name);
            Object cast = casts instanceof Map<?, ?> configured ? configured.containsKey(name) ? configured.get(name) : configured.get(source) : null;
            if (!textType(types.get(name)) || cast != null && !"string".equals(cast)) {
                return new TypeIssue("IMPLEMENTATION_REFERENCE_CODE_TARGET_TEXT_REQUIRED", name);
            }
            List<Snapshot> references = new ArrayList<>(); collectNode(entry.getValue(), references);
            if (references.stream().anyMatch(snapshot -> !fits(snapshot, types.get(name)))) {
                return new TypeIssue("IMPLEMENTATION_REFERENCE_CODE_TARGET_LENGTH", name);
            }
        }
        return null;
    }

    private static boolean textType(String type) {
        return type != null && type.trim().toLowerCase(java.util.Locale.ROOT)
            .matches("(?:string|text|varchar(?:\\s*\\(\\s*[0-9]+\\s*\\))?|character varying(?:\\s*\\(\\s*[0-9]+\\s*\\))?)");
    }

    private static boolean fits(Snapshot snapshot, String type) {
        var length = java.util.regex.Pattern.compile("\\(\\s*([0-9]+)\\s*\\)").matcher(type);
        if (!length.find()) return true;
        int required = snapshot.values().stream().mapToInt(value -> value.standardCode().length()).max().orElseThrow();
        return new java.math.BigInteger(length.group(1)).compareTo(java.math.BigInteger.valueOf(required)) >= 0;
    }

    static List<Snapshot> snapshots(Map<String, Object> settings) {
        List<Snapshot> result = new ArrayList<>();
        collectSettings(settings, result);
        return result.stream().distinct().toList();
    }

    private static void collectSettings(Map<?, ?> settings, List<Snapshot> result) {
        if (settings.get("fieldExpressions") instanceof Map<?, ?> fields && fields.get("fields") instanceof List<?> bindings) {
            for (Object item : bindings) if (item instanceof Map<?, ?> binding) collectNode(binding.get("expression"), result);
        }
        if (settings.get("pipeline") instanceof Map<?, ?> pipeline && pipeline.get("nodes") instanceof List<?> nodes) {
            for (Object raw : nodes) {
                if (!(raw instanceof Map<?, ?> node) || !(node.get("config") instanceof Map<?, ?> config)) continue;
                if ("BASELINE".equals(node.get("kind")) && config.get("settings") instanceof Map<?, ?> baseline) collectSettings(baseline, result);
                if ("MAP".equals(node.get("kind")) && config.get("fields") instanceof List<?> fields) {
                    for (Object item : fields) if (item instanceof Map<?, ?> field) collectNode(field.get("expression"), result);
                }
            }
        }
    }

    private static void collectNode(Object raw, List<Snapshot> result) {
        if (!(raw instanceof Map<?, ?> node) || !"CALL".equals(node.get("kind")) || !(node.get("arguments") instanceof List<?> args)) return;
        if (FUNCTION.equals(node.get("function")) && args.size() == 2 && args.get(1) instanceof Map<?, ?> literal) {
            result.add(read((String) literal.get("value")).snapshot());
        }
        if (!args.isEmpty()) collectNode(args.getFirst(), result);
    }

    private static boolean contains(Object raw) {
        if (!(raw instanceof Map<?, ?> node)) return false;
        return FUNCTION.equals(node.get("function")) || node.get("arguments") instanceof List<?> arguments
            && !arguments.isEmpty() && contains(arguments.getFirst());
    }

    private static String checksum(String id, String code, String version, String sourceSystem, List<Value> values) {
        try {
            return DigestUtils.sha256Hex(JSON.writeValueAsBytes(List.of("model-reference-code-v1", id, code, version, sourceSystem, values)));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot encode a reference code snapshot", failure);
        }
    }
    private static String text(JsonNode node, String name, int max) {
        JsonNode value = node.get(name);
        if (value == null || !value.isTextual() || value.textValue().isBlank() || value.textValue().length() > max
            || value.textValue().indexOf('\0') >= 0) throw invalid("REFERENCE");
        return value.textValue();
    }
    private static void keys(JsonNode node, Set<String> keys) {
        if (node == null || !node.isObject() || node.size() != keys.size()) throw invalid("SHAPE");
        node.fieldNames().forEachRemaining(key -> { if (!keys.contains(key)) throw invalid("SHAPE"); });
    }
    private static ModelingDbtCompiler.CompileException invalid(String reason) {
        return new ModelingDbtCompiler.CompileException("IMPLEMENTATION_REFERENCE_CODE_" + reason);
    }
}
