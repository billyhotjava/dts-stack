package com.yuzhi.dts.platform.service.modeling;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Bounded typed steps inside ModelImplementation.settings; no storage, IO or SQL parser. */
public final class ModelTransformPipeline {
    static final int MAX_NODES = 64;
    static final int MAX_FIELDS = 200;
    static final int MAX_SQL_CHARACTERS = 1_000_000;
    private static final Pattern ID = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");
    private static final Set<String> LEGACY_KEYS = Set.of("casts", "fieldExpressions", "filters", "joins",
        "groupBy", "aggregations", "deduplication", "deduplicateBy", "dedupBy");
    enum Kind { SOURCE, BASELINE, MAP, FILTER, DEDUP, JOIN, AGGREGATE, UNION, WINDOW, SORT, SPLIT, TARGET }
    record Field(String name, String dataType) {}
    record Node(String id, Kind kind, List<String> inputs, Map<String, Object> config) {}
    record Plan(List<Node> nodes, String output, Map<String, List<Field>> fields) {
        Node node(String id) { return nodes.stream().filter(n -> n.id().equals(id)).findFirst().orElseThrow(); }
    }
    private ModelTransformPipeline() {}
    public record DeclaredField(String name, String dataType) {}
    public record StepSchema(String id, String kind, List<String> inputs, List<DeclaredField> fields) {}
    public record Inspection(int schemaVersion, String output, List<StepSchema> nodes,
        int maxNodes, int maxFields, String schemaOrigin) {}

    public static Inspection inspect(Object raw, int inputCount, List<ModelSpecContract.ModelField> expected) {
        Plan plan = read(raw);
        validateSourceCoverage(plan, inputCount);
        validateOutput(plan, expected.stream().map(field ->
            new ModelSpecCompilerProjection.CompilerField(field.name(), field.dataType(), field.nullable())).toList());
        return inspection(plan);
    }

    public static Inspection inspectStep(Object raw, int inputCount, String selectedStep) {
        Plan plan = readStep(raw, selectedStep);
        validateSourceCoverage(plan, inputCount, false);
        return inspection(plan);
    }

    private static Inspection inspection(Plan plan) {
        return new Inspection(1, plan.output(), plan.nodes().stream().map(node -> new StepSchema(node.id(), node.kind().name(),
            node.inputs(), plan.fields().get(node.id()).stream().map(field -> new DeclaredField(field.name(), field.dataType())).toList())).toList(),
            MAX_NODES, MAX_FIELDS, "DECLARED");
    }


    static void validateSettings(Map<String, Object> settings) {
        if (!settings.containsKey("pipeline")) return;
        if (settings.keySet().stream().anyMatch(LEGACY_KEYS::contains)) throw error("MIXED_CONFIGURATION", "pipeline");
        read(settings.get("pipeline"));
    }

    static Plan read(Object raw) {
        return read(raw, false);
    }

    /** The selected node and its actual ancestors can be checked while unrelated draft branches are incomplete. */
    static Plan readStep(Object raw, String selectedStep) {
        literalBudget(raw, 0, new int[]{0, 0});
        String selected = identifier(selectedStep, "selectedStep");
        Map<String, Object> root = object(raw, Set.of("version", "nodes", "output"), "pipeline");
        Map<String, Map<String, Object>> available = new TreeMap<>();
        for (Object item : list(root.get("nodes"), 1, MAX_NODES, "nodes")) {
            Map<String, Object> node = object(item, Set.of("id", "kind", "inputs", "config"), "nodes");
            String id = identifier(node.get("id"), "id");
            if (available.putIfAbsent(id, node) != null) throw error("DUPLICATE_ID", id);
        }
        List<Object> needed = new ArrayList<>();
        collectStep(selected, available, new HashSet<>(), new HashSet<>(), needed);
        Map<String, Object> scoped = new LinkedHashMap<>();
        scoped.put("version", root.get("version")); scoped.put("nodes", needed); scoped.put("output", selected);
        return read(scoped, true);
    }

    private static void collectStep(String id, Map<String, Map<String, Object>> available, Set<String> active,
        Set<String> complete, List<Object> result) {
        if (complete.contains(id)) return;
        if (!active.add(id)) throw error("CYCLE", id);
        Map<String, Object> node = available.get(id);
        if (node == null) throw error("STEP_REFERENCE", id);
        for (Object input : list(node.get("inputs"), 0, 8, id + ".inputs")) {
            collectStep(identifier(input, id + ".inputs"), available, active, complete, result);
        }
        active.remove(id); complete.add(id); result.add(node);
    }

    private static Plan read(Object raw, boolean intermediateOutput) {
        literalBudget(raw, 0, new int[]{0, 0});
        Map<String, Object> root = object(raw, Set.of("version", "nodes", "output"), "pipeline");
        if (!(root.get("version") instanceof Number version) || version.doubleValue() != 1) throw error("VERSION", "pipeline");
        String output = identifier(root.get("output"), "output");
        Map<String, Node> nodes = new TreeMap<>();
        int declaredFields = 0;
        for (Object item : list(root.get("nodes"), 1, MAX_NODES, "nodes")) {
            Map<String, Object> value = object(item, Set.of("id", "kind", "inputs", "config"), "nodes");
            String id = identifier(value.get("id"), "id");
            if (id.length() > 48) throw error("STEP_ID_LENGTH", id);
            String kindName = text(value.get("kind"), id + ".kind");
            if (!Set.of("SOURCE", "BASELINE", "MAP", "FILTER", "DEDUP", "JOIN", "AGGREGATE", "UNION", "WINDOW", "SORT", "SPLIT", "TARGET").contains(kindName)) {
                throw error("KIND_UNSUPPORTED", id);
            }
            Kind kind = Kind.valueOf(kindName);
            List<String> inputs = list(value.get("inputs"), 0, 8, id + ".inputs").stream()
                .map(v -> identifier(v, id + ".inputs")).toList();
            if (!(value.get("config") instanceof Map<?, ?> config)) throw error("CONFIGURATION", id);
            @SuppressWarnings("unchecked") Map<String, Object> typedConfig = (Map<String, Object>) config;
            Node node = new Node(id, kind, inputs, java.util.Collections.unmodifiableMap(new LinkedHashMap<>(typedConfig)));
            if (nodes.putIfAbsent(id, node) != null) throw error("DUPLICATE_ID", id);
            for (String key : List.of("fields", "aggregations", "columns")) {
                Object entries = config.get(key);
                if (entries instanceof List<?> values) declaredFields += values.size();
            }
            if (declaredFields > 2000) throw error("FIELD_BUDGET", id);
        }
        if (!nodes.containsKey(output) || !intermediateOutput && (nodes.get(output).kind() != Kind.TARGET ||
            nodes.values().stream().filter(n -> n.kind() == Kind.TARGET).count() != 1)) {
            throw error("SINGLE_OUTPUT_REQUIRED", output);
        }
        List<Node> ordered = new ArrayList<>();
        Set<String> active = new HashSet<>(), complete = new HashSet<>();
        for (Node node : nodes.values()) visit(node, nodes, active, complete, ordered);
        Map<String, List<Field>> fields = new LinkedHashMap<>();
        int expressionNodes = 0;
        for (Node node : ordered) {
            validateArity(node);
            List<Field> result = infer(node, fields);
            if (result.isEmpty() || result.size() > MAX_FIELDS ||
                result.stream().map(Field::name).distinct().count() != result.size()) throw error("OUTPUT_FIELDS", node.id());
            fields.put(node.id(), List.copyOf(result));
            if (node.kind() == Kind.MAP) {
                for (Object item : (List<?>) node.config().get("fields")) {
                    expressionNodes += expressionSize(((Map<?, ?>) item).get("expression"));
                }
                if (expressionNodes > 4096) throw error("EXPRESSION_BUDGET", node.id());
            }
        }
        return new Plan(List.copyOf(ordered), output, Map.copyOf(fields));
    }

    static void validateSourceCoverage(Plan plan, int inputCount) {
        validateSourceCoverage(plan, inputCount, true);
    }

    private static void validateSourceCoverage(Plan plan, int inputCount, boolean requireAll) {
        Set<Integer> used = new HashSet<>();
        for (Node node : plan.nodes()) if (node.kind() == Kind.SOURCE) {
            int index = integer(node.config().get("inputIndex"), 0, 199, node.id() + ".inputIndex");
            if (index >= inputCount) throw error("INPUT_UNKNOWN", node.id());
            used.add(index);
        }
        for (Node node : plan.nodes()) if (node.kind() == Kind.BASELINE) {
            @SuppressWarnings("unchecked") Map<String, Object> settings = (Map<String, Object>) node.config().get("settings");
            List<?> joins = settings.get("joins") instanceof List<?> rows ? rows : List.of();
            if (joins.size() != inputCount - 1) throw error("BASELINE_JOIN_COVERAGE", node.id());
            Set<Integer> joined = new HashSet<>();
            for (Object item : joins) {
                Map<?, ?> row = (Map<?, ?>) item;
                int index = ((Number) row.get("inputIndex")).intValue();
                String left = (String) row.get("leftField"), right = (String) row.get("rightField");
                if (index < 1 || index >= inputCount || !joined.add(index) || !right.startsWith("src_" + index + ".") ||
                    !left.matches("src_[0-9]+\\.[A-Za-z_][A-Za-z0-9_]*") ||
                    Integer.parseInt(left.substring(4, left.indexOf('.'))) >= index) throw error("BASELINE_JOIN_COVERAGE", node.id());
            }
            for (int index = 0; index < inputCount; index++) used.add(index);
        }
        if (requireAll && used.size() != inputCount) throw error("INPUT_COVERAGE", "pipeline");
    }

    static void validateOutput(Plan plan, List<ModelSpecCompilerProjection.CompilerField> expected) {
        Map<String, String> actual = fieldMap(plan.fields().get(plan.output()));
        if (expected.size() != actual.size()) throw error("TARGET_FIELDS", plan.output());
        for (var field : expected) {
            String type = actual.get(field.name());
            if (type == null || !compatible(type, physical(field.dataType()))) throw error("TARGET_TYPE", plan.output() + "." + field.name());
        }
    }

    private static void visit(Node node, Map<String, Node> nodes, Set<String> active, Set<String> complete, List<Node> ordered) {
        if (complete.contains(node.id())) return;
        if (!active.add(node.id())) throw error("CYCLE", node.id());
        for (String input : node.inputs()) {
            Node parent = nodes.get(input);
            if (parent == null || parent.kind() == Kind.TARGET) throw error("STEP_REFERENCE", node.id() + "." + input);
            visit(parent, nodes, active, complete, ordered);
        }
        active.remove(node.id()); complete.add(node.id()); ordered.add(node);
    }

    private static void validateArity(Node node) {
        int count = node.inputs().size();
        boolean valid = switch (node.kind()) {
            case SOURCE, BASELINE -> count == 0;
            case JOIN -> count == 2;
            case UNION -> count >= 2 && count <= 8;
            default -> count == 1;
        };
        if (!valid) throw error("INPUT_ARITY", node.id());
    }

    private static List<Field> infer(Node node, Map<String, List<Field>> available) {
        String path = node.id();
        Map<String, Object> config = node.config();
        List<Field> input = node.inputs().isEmpty() ? List.of() : available.get(node.inputs().getFirst());
        Map<String, String> known = fieldMap(input);
        return switch (node.kind()) {
            case BASELINE -> {
                object(config, Set.of("settings", "fieldMappings", "fields"), path);
                if (!(config.get("settings") instanceof Map<?, ?> rawSettings) || !LEGACY_KEYS.containsAll(rawSettings.keySet())) {
                    throw error("BASELINE_SETTINGS", path);
                }
                @SuppressWarnings("unchecked") Map<String, Object> settings = (Map<String, Object>) rawSettings;
                ModelImplementationSettingsContract.validate(settings);
                List<Field> result = new ArrayList<>();
                for (Object item : list(config.get("fields"), 1, MAX_FIELDS, path)) {
                    var field = object(item, Set.of("name", "dataType"), path);
                    result.add(new Field(identifier(field.get("name"), path), physical(text(field.get("dataType"), path))));
                }
                Set<String> mapped = new HashSet<>();
                for (Object item : list(config.get("fieldMappings"), 0, MAX_FIELDS, path)) {
                    var mapping = object(item, Set.of("sourceField", "targetField"), path);
                    String target = identifier(mapping.get("targetField"), path);
                    new ModelLifecycleContract.FieldMapping(text(mapping.get("sourceField"), path), target);
                    if (!mapped.add(target) || result.stream().noneMatch(f -> f.name().equals(target))) throw error("BASELINE_MAPPING", path);
                }
                var expressions = ModelFieldExpressionSupport.expressions(settings);
                if (ModelFieldExpressionSupport.unknownTarget(settings, result.stream().map(Field::name).toList()) != null ||
                    ModelDeduplicationSettings.unknownField(settings, result.stream().map(Field::name).toList()) != null) throw error("BASELINE_FIELD", path);
                var mappings = ((List<?>) config.get("fieldMappings")).stream().map(item -> (Map<?, ?>) item)
                    .map(mapping -> new ModelLifecycleContract.FieldMapping((String) mapping.get("sourceField"), (String) mapping.get("targetField"))).toList();
                var dateIssue = ModelDateTextParser.targetIssue(expressions, fieldMap(result), settings.get("casts"), mappings);
                var decimalIssue = ModelDecimalTextParser.targetIssue(expressions, fieldMap(result), settings.get("casts"), mappings);
                var timestampIssue = ModelTimestampTextParser.targetIssue(expressions, fieldMap(result), settings.get("casts"), mappings);
                if (dateIssue != null || decimalIssue != null || timestampIssue != null) throw error("BASELINE_PARSER_TYPE", path);
                var referenceIssue = ModelReferenceCodeMapping.targetIssue(expressions, fieldMap(result), settings.get("casts"), mappings);
                if (referenceIssue != null) throw error("REFERENCE_CODE_TARGET_TEXT", path + "." + referenceIssue.targetField());
                yield result;
            }
            case SOURCE -> {
                object(config, Set.of("inputIndex", "fields"), path);
                integer(config.get("inputIndex"), 0, 199, path);
                List<Field> result = new ArrayList<>();
                for (Object item : list(config.get("fields"), 1, MAX_FIELDS, path + ".fields")) {
                    var field = object(item, Set.of("name", "sourceField", "dataType"), path);
                    identifier(field.get("sourceField"), path + ".sourceField");
                    result.add(new Field(identifier(field.get("name"), path), physical(text(field.get("dataType"), path))));
                }
                yield result;
            }
            case MAP -> {
                object(config, Set.of("fields"), path);
                List<Field> result = new ArrayList<>();
                List<Map<String, Object>> bindings = new ArrayList<>();
                List<ModelLifecycleContract.FieldMapping> mappings = new ArrayList<>();
                for (Object item : list(config.get("fields"), 1, MAX_FIELDS, path + ".fields")) {
                    var field = object(item, Set.of("name", "sourceField", "dataType", "expression"), path);
                    String name = identifier(field.get("name"), path);
                    String source = identifier(field.get("sourceField"), path);
                    requireField(known, source, path);
                    result.add(new Field(name, physical(text(field.get("dataType"), path))));
                    bindings.add(Map.of("targetField", name, "expression", field.get("expression")));
                    mappings.add(new ModelLifecycleContract.FieldMapping(source, name));
                }
                var settings = Map.<String, Object>of("fieldExpressions", Map.of("version", 1, "fields", bindings));
                var expressions = ModelFieldExpressionSupport.expressions(settings);
                var types = fieldMap(result);
                var dateIssue = ModelDateTextParser.targetIssue(expressions, types, null, mappings);
                var decimalIssue = ModelDecimalTextParser.targetIssue(expressions, types, null, mappings);
                var timestampIssue = ModelTimestampTextParser.targetIssue(expressions, types, null, mappings);
                if (timestampIssue != null) throw error("TIMESTAMP_TARGET_TYPE", path + "." + timestampIssue.targetField());
                if (dateIssue != null) throw error("DATE_TARGET_TYPE", path + "." + dateIssue.targetField());
                if (decimalIssue != null) throw error("DECIMAL_TARGET_TYPE", path + "." + decimalIssue.targetField());
                var referenceIssue = ModelReferenceCodeMapping.targetIssue(expressions, types, null, mappings);
                if (referenceIssue != null) throw error("REFERENCE_CODE_TARGET_TEXT", path + "." + referenceIssue.targetField());
                yield result;
            }
            case FILTER -> {
                object(config, Set.of("filters"), path);
                ModelImplementationSettingsContract.validate(Map.of("filters", config.get("filters")));
                for (Object item : list(config.get("filters"), 1, 64, path)) {
                    String name = identifier(((Map<?, ?>) item).get("field"), path);
                    String type = requireField(known, name, path);
                    Map<?, ?> filter = (Map<?, ?>) item;
                    String operator = (String) filter.get("operator");
                    if (!Set.of("IS_NULL", "IS_NOT_NULL").contains(operator)) {
                        String expected = numeric(type) ? "NUMBER" : switch (type) {
                            case "text" -> "STRING"; case "date" -> "DATE";
                            case "boolean" -> "BOOLEAN"; case "timestamp without time zone" -> "TIMESTAMP";
                            default -> "";
                        };
                        if (!expected.equals(filter.get("valueType"))) throw error("FILTER_TYPE", path + "." + name);
                        if ("TIMESTAMP".equals(expected)) {
                            Object value = filter.get("value");
                            List<?> values = value instanceof List<?> entries ? entries : List.of(value);
                            if (values.stream().anyMatch(v -> v instanceof String text && text.matches(".*(?:[zZ]|[+-][0-9]{2}:[0-9]{2})$"))) {
                                throw error("FILTER_LOCAL_TIMESTAMP_REQUIRED", path + "." + name);
                            }
                        }
                    }
                    try {
                        ModelImplementationSqlRenderer.renderFilter("input", operator,
                            (String) filter.get("valueType"), filter.get("value"));
                    } catch (ModelingDbtCompiler.CompileException invalidLiteral) {
                        var failure = error("FILTER_LITERAL", path + "." + name);
                        failure.initCause(invalidLiteral);
                        throw failure;
                    }
                }
                yield input;
            }
            case DEDUP -> {
                object(config, Set.of("partitionBy", "orderBy", "tieBreakers"), path);
                List<String> partition = names(config.get("partitionBy"), 1, path);
                partition.forEach(f -> requireField(known, f, path));
                Map<String, Object> settings = Map.of("deduplicateBy", partition,
                    "deduplication", Map.of("orderBy", config.get("orderBy"), "tieBreakers", config.get("tieBreakers")));
                if (ModelDeduplicationSettings.unknownField(settings, new ArrayList<>(known.keySet())) != null) throw error("DEDUP_FIELD", path);
                yield input;
            }
            case JOIN -> join(node, available);
            case AGGREGATE -> {
                object(config, Set.of("groupBy", "aggregations"), path);
                List<Field> result = new ArrayList<>();
                for (String name : names(config.get("groupBy"), 0, path)) {
                    result.add(new Field(name, requireField(known, name, path)));
                }
                for (Object item : list(config.get("aggregations"), 1, MAX_FIELDS, path)) {
                    var aggregate = object(item, Set.of("name", "function", "sourceField"), path);
                    String name = identifier(aggregate.get("name"), path);
                    String function = text(aggregate.get("function"), path);
                    String source = text(aggregate.get("sourceField"), path);
                    String type = "*".equals(source) && "COUNT".equals(function) ? "integer" : requireField(known, source, path);
                    result.add(new Field(name, aggregateType(function, type, path)));
                }
                yield result;
            }
            case UNION -> union(node, available);
            case WINDOW -> {
                object(config, Set.of("partitionBy", "orderBy", "tieBreakers", "frame", "columns"), path);
                names(config.get("partitionBy"), 0, path).forEach(f -> requireField(known, f, path));
                order(config.get("orderBy"), known, path);
                List<String> ties = names(config.get("tieBreakers"), 0, path);
                ties.forEach(f -> requireField(known, f, path));
                if (!Set.of("RUNNING_ROWS", "WHOLE_PARTITION").contains(config.get("frame"))) throw error("WINDOW_FRAME", path);
                List<Field> result = new ArrayList<>(input);
                for (Object item : list(config.get("columns"), 1, 32, path)) {
                    var column = object(item, Set.of("name", "function", "sourceField"), path);
                    String name = identifier(column.get("name"), path);
                    String function = text(column.get("function"), path);
                    String type;
                    if (Set.of("ROW_NUMBER", "RANK", "DENSE_RANK").contains(function)) {
                        if (!"".equals(column.get("sourceField"))) throw error("WINDOW_ARGUMENT", path);
                        if ("ROW_NUMBER".equals(function) && ties.isEmpty()) throw error("WINDOW_STABLE_ORDER_REQUIRED", path);
                        type = "bigint";
                    } else if (Set.of("SUM", "AVG").contains(function)) {
                        type = aggregateType(function, requireField(known, text(column.get("sourceField"), path), path), path);
                    } else throw error("WINDOW_FUNCTION", path);
                    result.add(new Field(name, type));
                }
                yield result;
            }
            case SORT -> {
                if (!Set.of("orderBy", "limit").containsAll(config.keySet()) || !config.containsKey("orderBy")) {
                    throw error("SORT_CONFIGURATION", path);
                }
                order(config.get("orderBy"), known, path);
                if (config.get("limit") != null) {
                    integer(config.get("limit"), 1, 1_000_000, path + ".limit");
                }
                yield input;
            }
            case SPLIT -> split(config, input, known, path);
            case TARGET -> {
                object(config, Set.of("fields"), path);
                yield names(config.get("fields"), 1, path).stream().map(n -> new Field(n, requireField(known, n, path))).toList();
            }
        };
    }

    private static List<Field> split(Map<String, Object> config, List<Field> input, Map<String, String> known, String path) {
        String mode = config.get("mode") instanceof String m ? m : "COLUMN_SPLIT";
        if ("COLUMN_SPLIT".equals(mode)) {
            String sourceField = identifier(config.get("sourceField"), path + ".sourceField");
            requireField(known, sourceField, path);
            String delimiter = text(config.get("delimiter"), path + ".delimiter");
            if (delimiter.length() > 16) throw error("SPLIT_DELIMITER", path);
            List<String> targets = names(config.get("targets"), 1, path + ".targets");
            if (targets.size() > 16) throw error("SPLIT_TARGETS", path);
            boolean keepSource = !Boolean.FALSE.equals(config.get("keepSource"));
            List<Field> result = new ArrayList<>();
            for (Field f : input) {
                if (keepSource || !f.name().equals(sourceField)) result.add(f);
            }
            for (String t : targets) {
                result.add(new Field(t, "text"));
            }
            return result;
        }
        if ("BRANCH_SPLIT".equals(mode)) {
            List<?> branches = list(config.get("branches"), 1, 8, path + ".branches");
            Set<String> keys = new LinkedHashSet<>();
            for (Object item : branches) {
                var branch = object(item, Set.of("key", "filters"), path + ".branches");
                String key = identifier(branch.get("key"), path + ".branches.key");
                if (!keys.add(key)) throw error("SPLIT_DUPLICATE_BRANCH", path + "." + key);
                ModelImplementationSettingsContract.validate(Map.of("filters", branch.get("filters")));
                for (Object fItem : list(branch.get("filters"), 1, 16, path + "." + key)) {
                    Map<?, ?> filter = (Map<?, ?>) fItem;
                    String fname = identifier(filter.get("field"), path);
                    requireField(known, fname, path);
                    ModelImplementationSqlRenderer.renderFilter(
                        "input",
                        (String) filter.get("operator"),
                        (String) filter.get("valueType"),
                        filter.get("value")
                    );
                }
            }
            String selected = config.get("selectedBranch") instanceof String s ? s.trim() : keys.iterator().next();
            if (!"ELSE".equals(selected) && !keys.contains(selected)) {
                throw error("SPLIT_SELECTED_BRANCH", path);
            }
            return input;
        }
        throw error("SPLIT_MODE", path);
    }

    private static List<Field> join(Node node, Map<String, List<Field>> available) {
        String path = node.id();
        var config = object(node.config(), Set.of("type", "conditions", "fields"), path);
        if (!Set.of("INNER", "LEFT").contains(config.get("type"))) throw error("JOIN_TYPE", path);
        var left = fieldMap(available.get(node.inputs().get(0)));
        var right = fieldMap(available.get(node.inputs().get(1)));
        for (Object item : list(config.get("conditions"), 1, 16, path)) {
            var condition = object(item, Set.of("leftField", "rightField"), path);
            String leftType = requireField(left, identifier(condition.get("leftField"), path), path);
            String rightType = requireField(right, identifier(condition.get("rightField"), path), path);
            if (!compatible(leftType, rightType)) throw error("JOIN_KEY_TYPE", path);
        }
        List<Field> result = new ArrayList<>();
        for (Object item : list(config.get("fields"), 1, MAX_FIELDS, path)) {
            var field = object(item, Set.of("name", "side", "field"), path);
            if (!Set.of("LEFT", "RIGHT").contains(field.get("side"))) throw error("JOIN_SIDE", path);
            String type = requireField("LEFT".equals(field.get("side")) ? left : right,
                identifier(field.get("field"), path), path);
            result.add(new Field(identifier(field.get("name"), path), type));
        }
        return result;
    }

    private static List<Field> union(Node node, Map<String, List<Field>> available) {
        String path = node.id();
        var config = object(node.config(), Set.of("all", "missingFields"), path);
        if (!(config.get("all") instanceof Boolean) || !Set.of("REJECT", "NULL").contains(config.get("missingFields"))) {
            throw error("UNION_CONFIGURATION", path);
        }
        Map<String, String> result = new LinkedHashMap<>();
        Set<String> first = fieldMap(available.get(node.inputs().getFirst())).keySet();
        for (String input : node.inputs()) {
            var fields = fieldMap(available.get(input));
            if ("REJECT".equals(config.get("missingFields")) && !first.equals(fields.keySet())) throw error("UNION_MISSING_FIELD", path);
            fields.forEach((name, type) -> {
                if (result.containsKey(name) && !compatible(result.get(name), type)) throw error("UNION_TYPE", path + "." + name);
                result.merge(name, type, (a, b) -> a.equals(b) ? a : "numeric");
            });
        }
        return result.entrySet().stream().map(e -> new Field(e.getKey(), e.getValue())).toList();
    }

    static String aggregateType(String function, String sourceType, String path) {
        return switch (function) {
            case "COUNT", "COUNT_DISTINCT" -> "bigint";
            case "SUM" -> {
                if (!numeric(sourceType)) throw error("AGGREGATION_TYPE", path);
                yield sourceType.equals("integer") ? "bigint" : "numeric";
            }
            case "AVG" -> {
                if (!numeric(sourceType)) throw error("AGGREGATION_TYPE", path);
                yield "numeric";
            }
            case "MIN", "MAX" -> {
                if (!numeric(sourceType) && !Set.of("text", "date", "timestamp without time zone", "timestamp with time zone").contains(sourceType)) {
                    throw error("AGGREGATION_TYPE", path);
                }
                yield sourceType;
            }
            default -> throw error("AGGREGATION_FUNCTION", path);
        };
    }

    static List<Map<String, Object>> order(Object raw, Map<String, String> fields, String path) {
        List<Map<String, Object>> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object item : list(raw, 1, 8, path + ".orderBy")) {
            var value = object(item, Set.of("field", "direction", "nulls"), path);
            String field = identifier(value.get("field"), path);
            requireField(fields, field, path);
            if (!seen.add(field) || !Set.of("ASC", "DESC").contains(value.get("direction")) ||
                !Set.of("FIRST", "LAST").contains(value.get("nulls"))) throw error("ORDER", path);
            result.add(value);
        }
        return List.copyOf(result);
    }

    static Map<String, String> fieldMap(List<Field> fields) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Field field : fields) if (result.putIfAbsent(field.name(), field.dataType()) != null) throw error("DUPLICATE_FIELD", field.name());
        return result;
    }
    static boolean compatible(String left, String right) { return left.equals(right) || (numeric(left) && numeric(right)); }
    private static boolean numeric(String type) { return Set.of("integer", "bigint", "numeric").contains(type) || type.startsWith("numeric("); }
    private static String physical(String value) { return ModelFieldPhysicalTypeContract.requireSupported(value).postgresType(); }
    private static String requireField(Map<String, String> fields, String name, String path) {
        String type = fields.get(name);
        if (type == null) throw error("FIELD_UNKNOWN", path + "." + name);
        return type;
    }
    static List<String> names(Object raw, int minimum, String path) {
        List<String> values = list(raw, minimum, MAX_FIELDS, path).stream().map(v -> identifier(v, path)).toList();
        if (new HashSet<>(values).size() != values.size()) throw error("DUPLICATE_FIELD", path);
        return values;
    }
    static int integer(Object raw, int minimum, int maximum, String path) {
        if (!(raw instanceof Number value) || value.doubleValue() != value.intValue() ||
            value.intValue() < minimum || value.intValue() > maximum) throw error("INTEGER", path);
        return value.intValue();
    }
    static String identifier(Object raw, String path) {
        String value = text(raw, path);
        if (!ID.matcher(value).matches()) throw error("IDENTIFIER", path);
        return value;
    }
    static String text(Object raw, String path) {
        if (!(raw instanceof String value)) throw error("TEXT", path);
        return value;
    }
    static List<?> list(Object raw, int minimum, int maximum, String path) {
        if (!(raw instanceof List<?> values) || values.size() < minimum || values.size() > maximum) throw error("LIST_BUDGET", path);
        return values;
    }
    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object raw, Set<String> keys, String path) {
        if (!(raw instanceof Map<?, ?> value) || !keys.equals(value.keySet())) throw error("SHAPE", path);
        return (Map<String, Object>) value;
    }
    private static void literalBudget(Object value, int depth, int[] budget) {
        if (depth > 32 || ++budget[0] > 50000) throw error("CONFIGURATION_BUDGET", "pipeline");
        if (value instanceof String text) {
            budget[1] += text.length();
            if (text.length() > ModelReferenceCodeMapping.MAX_LITERAL_LENGTH || budget[1] > 2_000_000 || text.contains("{{") || text.contains("{%") || text.contains("{#") || text.indexOf('\0') >= 0) {
                throw error("LITERAL_BUDGET_OR_TEMPLATE", "pipeline");
            }
            // Large literals are allowed only when they are a validated, bounded reference snapshot.
            if (text.length() > 4096) ModelReferenceCodeMapping.read(text);
        } else if (value instanceof Map<?, ?> values) {
            values.forEach((key, item) -> { literalBudget(key, depth + 1, budget); literalBudget(item, depth + 1, budget); });
        } else if (value instanceof List<?> values) {
            values.forEach(item -> literalBudget(item, depth + 1, budget));
        } else if (!(value instanceof Number) && !(value instanceof Boolean)) throw error("VALUE", "pipeline");
    }

    private static int expressionSize(Object raw) {
        Map<?, ?> value = (Map<?, ?>) raw;
        if (!"CALL".equals(value.get("kind"))) return 1;
        List<?> arguments = (List<?>) value.get("arguments");
        return 1 + expressionSize(arguments.getFirst()) + (arguments.size() == 2 ? 1 : 0);
    }
    static ModelingDbtCompiler.CompileException error(String reason, String path) {
        return new ModelingDbtCompiler.CompileException("IMPLEMENTATION_PIPELINE_" + reason + ":" + path);
    }
}
