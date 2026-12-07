package com.yuzhi.dts.platform.service.modeling;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;

/** Bounded typed steps inside ModelImplementation.settings plus multi-target orchestration DAG compilation. */
public final class ModelTransformPipeline {
    static final int MAX_NODES = 64;
    static final int MAX_FIELDS = 200;
    static final int MAX_SQL_CHARACTERS = 1_000_000;
    private static final int MAX_QUERY_SQL_CHARACTERS = 65_536;
    private static final Pattern ID = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");
    private static final Pattern SAFE_REF_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$");
    private static final Pattern SAFE_QUALIFIED_REF = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}(\\.[A-Za-z_][A-Za-z0-9_]{0,62})?$");
    private static final Pattern READ_ONLY_QUERY_START = Pattern.compile("^(SELECT|WITH)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FORBIDDEN_QUERY_KEYWORDS = Pattern.compile(
        "\\b(INSERT|UPDATE|DELETE|DROP|TRUNCATE|ALTER|CREATE|GRANT|REVOKE|COPY|MERGE|CALL|EXECUTE|VACUUM|LOCK|DO)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Set<String> SINGLE_SQL_KINDS = Set.of(
        "SOURCE", "BASELINE", "MAP", "FILTER", "DEDUP", "JOIN", "AGGREGATE", "UNION", "WINDOW", "SORT", "SPLIT", "TARGET", "QUERY"
    );
    private static final Set<String> ORCHESTRATION_ONLY_KINDS = Set.of("SCRIPT", "BULK_LOAD");
    private static final Set<String> SCRIPT_TYPES = Set.of("PYTHON", "SHELL", "SQL", "SPARK");
    private static final Set<String> BULK_LOAD_MODES = Set.of("FULL", "INCREMENTAL", "APPEND", "OVERWRITE", "UPSERT");
    private static final Set<String> LEGACY_KEYS = Set.of("casts", "fieldExpressions", "filters", "joins",
        "groupBy", "aggregations", "deduplication", "deduplicateBy", "dedupBy");
    public enum Kind {
        SOURCE, BASELINE, MAP, FILTER, DEDUP, JOIN, AGGREGATE, UNION, WINDOW, SORT, SPLIT, TARGET,
        QUERY, SCRIPT, BULK_LOAD
    }
    public enum StageKind { SQL_MODEL, SCRIPT_REF, BULK_LOAD_REF }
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
    public record ScriptReference(
        String scriptId,
        int versionNo,
        String scriptType,
        List<String> upstreamNodeIds,
        Integer timeoutSeconds
    ) {
        public ScriptReference {
            upstreamNodeIds = upstreamNodeIds == null ? List.of() : List.copyOf(upstreamNodeIds);
        }
    }
    public record BulkLoadReference(
        String ingestionTaskId,
        String targetSchema,
        String targetTable,
        String loadMode
    ) {}
    public record TargetSqlArtifact(
        String targetNodeId,
        String targetName,
        String branchKey,
        List<String> fields,
        String sql
    ) {
        public TargetSqlArtifact {
            fields = fields == null ? List.of() : List.copyOf(fields);
        }
    }
    public record OrchestrationStage(
        String stageId,
        StageKind stageKind,
        List<String> upstreamStageIds,
        String sql,
        List<String> outputFields,
        ScriptReference scriptRef,
        BulkLoadReference bulkLoadRef,
        String branchKey
    ) {
        public OrchestrationStage {
            upstreamStageIds = upstreamStageIds == null ? List.of() : List.copyOf(upstreamStageIds);
            outputFields = outputFields == null ? List.of() : List.copyOf(outputFields);
        }
    }
    public record OrchestrationPlan(
        int schemaVersion,
        List<String> sharedStagingCtes,
        List<TargetSqlArtifact> targetArtifacts,
        List<OrchestrationStage> stages
    ) {
        public OrchestrationPlan {
            sharedStagingCtes = sharedStagingCtes == null ? List.of() : List.copyOf(sharedStagingCtes);
            targetArtifacts = targetArtifacts == null ? List.of() : List.copyOf(targetArtifacts);
            stages = stages == null ? List.of() : List.copyOf(stages);
        }
    }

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


    public static boolean isOrchestrationPipeline(Map<String, Object> rawPipeline) {
        if (rawPipeline == null) {
            return false;
        }
        if (rawPipeline.containsKey("outputs")) {
            return true;
        }
        Object rawNodes = rawPipeline.get("nodes");
        if (!(rawNodes instanceof List<?> nodes)) {
            return false;
        }
        int targetCount = 0;
        for (Object item : nodes) {
            if (!(item instanceof Map<?, ?> node)) {
                continue;
            }
            Object rawKind = node.get("kind");
            if (!(rawKind instanceof String kind)) {
                continue;
            }
            if ("SCRIPT".equals(kind) || "BULK_LOAD".equals(kind) || "QUERY".equals(kind)) {
                return true;
            }
            if ("TARGET".equals(kind)) {
                targetCount++;
                if (targetCount >= 2) {
                    return true;
                }
                if (node.get("config") instanceof Map<?, ?> cfg &&
                    (cfg.containsKey("targetSchema") || cfg.containsKey("targetTable") ||
                     cfg.containsKey("branchKey") || cfg.containsKey("branch") || cfg.containsKey("targetName"))) {
                    return true;
                }
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    public static boolean isOrchestrationPipeline(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return false;
        }
        for (Object key : map.keySet()) {
            if (!(key instanceof String)) {
                return false;
            }
        }
        return isOrchestrationPipeline((Map<String, Object>) map);
    }

    /** True when the pipeline contains non-SQL stages or multi-target routing that cannot compile into one dbt SQL model. */
    @SuppressWarnings("unchecked")
    public static boolean requiresMultiStageOrchestration(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return false;
        }
        if (map.containsKey("outputs")) {
            return true;
        }
        Object rawNodes = map.get("nodes");
        if (!(rawNodes instanceof List<?> nodes)) {
            return false;
        }
        int targetCount = 0;
        for (Object item : nodes) {
            if (!(item instanceof Map<?, ?> node)) {
                continue;
            }
            Object rawKind = node.get("kind");
            if (!(rawKind instanceof String kind)) {
                continue;
            }
            if ("SCRIPT".equals(kind) || "BULK_LOAD".equals(kind)) {
                return true;
            }
            if ("TARGET".equals(kind)) {
                targetCount++;
                if (targetCount >= 2) {
                    return true;
                }
                if (node.get("config") instanceof Map<?, ?> cfg &&
                    (cfg.containsKey("targetSchema") || cfg.containsKey("targetTable") ||
                     cfg.containsKey("branchKey") || cfg.containsKey("branch") || cfg.containsKey("targetName"))) {
                    return true;
                }
            }
        }
        return false;
    }

    static void validateOrchestrationSourceCoverage(Map<String, Object> rawPipeline, int inputCount) {
        compileOrchestration(rawPipeline);
        Object rawNodes = rawPipeline.get("nodes");
        if (!(rawNodes instanceof List<?> nodes)) {
            return;
        }
        for (Object item : nodes) {
            if (!(item instanceof Map<?, ?> node)) {
                continue;
            }
            String id = node.get("id") instanceof String s ? s : "step";
            if ("BASELINE".equals(node.get("kind")) && inputCount < 1) {
                throw error("INPUT_UNKNOWN", id);
            }
            if ("SOURCE".equals(node.get("kind")) && node.get("config") instanceof Map<?, ?> config) {
                if (config.containsKey("sourceRef")) {
                    continue;
                }
                int index = integer(config.get("inputIndex"), 0, 199, id + ".inputIndex");
                if (index >= inputCount) {
                    throw error("INPUT_UNKNOWN", id);
                }
            }
        }
    }

    static void validateSettings(Map<String, Object> settings) {
        if (!settings.containsKey("pipeline")) return;
        if (settings.keySet().stream().anyMatch(LEGACY_KEYS::contains)) throw error("MIXED_CONFIGURATION", "pipeline");
        Object rawPipeline = settings.get("pipeline");
        if (isOrchestrationPipeline(rawPipeline)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> orchestrationPipeline = (Map<String, Object>) rawPipeline;
            compileOrchestration(orchestrationPipeline);
            return;
        }
        read(rawPipeline);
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
            if (ORCHESTRATION_ONLY_KINDS.contains(kindName)) {
                throw error("NON_SQL_STAGE_REQUIRES_ORCHESTRATION", id);
            }
            if (!SINGLE_SQL_KINDS.contains(kindName)) {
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
            List<Field> result = infer(node, fields, nodes);
            boolean allowEmptyFields = node.kind() == Kind.QUERY;
            if ((!allowEmptyFields && result.isEmpty()) || result.size() > MAX_FIELDS ||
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
        Node outputNode = plan.node(plan.output());
        boolean undeclaredStageParent =
            outputNode != null &&
            outputNode.kind() == Kind.TARGET &&
            !outputNode.inputs().isEmpty() &&
            plan.node(outputNode.inputs().getFirst()) instanceof Node parent &&
            (parent.kind() == Kind.QUERY || parent.kind() == Kind.SCRIPT || parent.kind() == Kind.BULK_LOAD) &&
            plan.fields().getOrDefault(parent.id(), List.of()).isEmpty();
        for (var field : expected) {
            String type = actual.get(field.name());
            if (type == null || (!undeclaredStageParent && !compatible(type, physical(field.dataType())))) {
                throw error("TARGET_TYPE", plan.output() + "." + field.name());
            }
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
            case QUERY, SCRIPT, BULK_LOAD -> count >= 0 && count <= 8;
            default -> count == 1;
        };
        if (!valid) throw error("INPUT_ARITY", node.id());
    }

    private static List<Field> infer(Node node, Map<String, List<Field>> available, Map<String, Node> nodes) {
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
            case SPLIT -> split(config, input, known, path, false);
            case TARGET -> inferOrchestrationTarget(node, input, nodes);
            case QUERY -> inferQuery(node, input);
            case SCRIPT, BULK_LOAD -> throw error("NON_SQL_STAGE_REQUIRES_ORCHESTRATION", path);
        };
    }

    private static List<Field> split(Map<String, Object> config, List<Field> input, Map<String, String> known, String path, boolean orchestrationMode) {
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
                Map<String, Object> branch;
                if (orchestrationMode) {
                    if (!(item instanceof Map<?, ?> rawBranch) ||
                        !Set.of("key", "filters", "targetNodeId").containsAll(rawBranch.keySet()) ||
                        !rawBranch.containsKey("key") || !rawBranch.containsKey("filters")) {
                        throw error("SHAPE", path + ".branches");
                    }
                    @SuppressWarnings("unchecked") Map<String, Object> typedBranch = (Map<String, Object>) rawBranch;
                    branch = typedBranch;
                    if (branch.containsKey("targetNodeId")) {
                        identifier(branch.get("targetNodeId"), path + ".branches.targetNodeId");
                    }
                } else {
                    branch = object(item, Set.of("key", "filters"), path + ".branches");
                }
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
            if (config.containsKey("selectedBranch") || !orchestrationMode) {
                String selected = config.get("selectedBranch") instanceof String s ? s.trim() : keys.iterator().next();
                if (!"ELSE".equals(selected) && !keys.contains(selected)) {
                    throw error("SPLIT_SELECTED_BRANCH", path);
                }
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

    /**
     * Compiles a multi-target / multi-engine orchestration DAG supporting {@code QUERY}, {@code SCRIPT},
     * {@code BULK_LOAD}, and multi-{@code TARGET} {@code BRANCH_SPLIT} routing without altering single-model dbt contracts.
     */
    public static OrchestrationPlan compileOrchestration(Map<String, Object> rawPipeline) {
        if (rawPipeline == null) {
            throw error("SHAPE", "pipeline");
        }
        literalBudget(rawPipeline, 0, new int[]{0, 0});
        if (!Set.of("version", "nodes", "output", "outputs").containsAll(rawPipeline.keySet()) ||
            !rawPipeline.containsKey("version") || !rawPipeline.containsKey("nodes")) {
            throw error("SHAPE", "pipeline");
        }
        if (!(rawPipeline.get("version") instanceof Number version) || version.doubleValue() != 1) {
            throw error("VERSION", "pipeline");
        }

        Map<String, Node> nodes = new LinkedHashMap<>();
        int declaredFields = 0;
        for (Object item : list(rawPipeline.get("nodes"), 1, MAX_NODES, "nodes")) {
            Map<String, Object> value = object(item, Set.of("id", "kind", "inputs", "config"), "nodes");
            String id = identifier(value.get("id"), "id");
            if (id.length() > 48) throw error("STEP_ID_LENGTH", id);
            String kindName = text(value.get("kind"), id + ".kind");
            if (!SINGLE_SQL_KINDS.contains(kindName) && !ORCHESTRATION_ONLY_KINDS.contains(kindName)) {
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

        if (rawPipeline.containsKey("output")) {
            String output = identifier(rawPipeline.get("output"), "output");
            if (!nodes.containsKey(output)) throw error("STEP_REFERENCE", output);
        }
        if (rawPipeline.containsKey("outputs")) {
            Set<String> seenOutputs = new LinkedHashSet<>();
            for (Object out : list(rawPipeline.get("outputs"), 1, MAX_NODES, "outputs")) {
                String outId = identifier(out, "outputs");
                if (!nodes.containsKey(outId)) throw error("STEP_REFERENCE", outId);
                if (!seenOutputs.add(outId)) throw error("DUPLICATE_ID", outId);
            }
        }

        List<Node> ordered = new ArrayList<>();
        Set<String> active = new HashSet<>();
        Set<String> complete = new HashSet<>();
        for (Node node : nodes.values()) {
            visit(node, nodes, active, complete, ordered);
        }

        Map<String, List<Field>> fields = new LinkedHashMap<>();
        Map<String, ScriptReference> scriptRefs = new LinkedHashMap<>();
        Map<String, BulkLoadReference> bulkLoadRefs = new LinkedHashMap<>();
        int expressionNodes = 0;

        for (Node node : ordered) {
            validateArity(node);
            List<Field> input = firstInputFields(node, fields);
            List<Field> result = switch (node.kind()) {
                case SOURCE -> inferOrchestrationSource(node);
                case QUERY -> inferQuery(node, input);
                case SCRIPT -> {
                    scriptRefs.put(node.id(), parseScriptReference(node));
                    yield inferOptionalStageFields(node, input);
                }
                case BULK_LOAD -> {
                    bulkLoadRefs.put(node.id(), parseBulkLoadReference(node));
                    yield inferOptionalStageFields(node, List.of());
                }
                case SPLIT -> split(node.config(), input, fieldMap(input), node.id(), true);
                case TARGET -> inferOrchestrationTarget(node, input, nodes);
                default -> infer(node, fields, nodes);
            };
            boolean allowEmptyFields = node.kind() == Kind.QUERY || node.kind() == Kind.SCRIPT || node.kind() == Kind.BULK_LOAD;
            if ((!allowEmptyFields && result.isEmpty()) || result.size() > MAX_FIELDS ||
                result.stream().map(Field::name).distinct().count() != result.size()) {
                throw error("OUTPUT_FIELDS", node.id());
            }
            fields.put(node.id(), List.copyOf(result));
            if (node.kind() == Kind.MAP) {
                for (Object item : (List<?>) node.config().get("fields")) {
                    expressionNodes += expressionSize(((Map<?, ?>) item).get("expression"));
                }
                if (expressionNodes > 4096) throw error("EXPRESSION_BUDGET", node.id());
            }
            if (isBranchSplit(node)) {
                validateBranchSplitTargetRefs(node, nodes);
            }
        }

        Map<String, List<String>> consumers = new LinkedHashMap<>();
        for (Node node : ordered) {
            consumers.put(node.id(), new ArrayList<>());
        }
        for (Node node : ordered) {
            for (String inputId : node.inputs()) {
                consumers.get(inputId).add(node.id());
            }
        }

        Set<String> sqlStageSinks = new LinkedHashSet<>();
        for (Node node : ordered) {
            if (isNonSqlKind(node.kind())) {
                continue;
            }
            List<String> nodeConsumers = consumers.get(node.id());
            if (node.kind() == Kind.TARGET ||
                nodeConsumers.isEmpty() ||
                nodeConsumers.stream().anyMatch(c -> isNonSqlKind(nodes.get(c).kind()))) {
                sqlStageSinks.add(node.id());
            }
        }

        Map<String, Set<String>> sqlAncestorsBySink = new LinkedHashMap<>();
        Map<String, Set<String>> upstreamStagesBySink = new LinkedHashMap<>();
        Map<String, Map<String, String>> branchChoicesBySink = new LinkedHashMap<>();

        for (String sinkId : sqlStageSinks) {
            Set<String> sqlAncestors = new LinkedHashSet<>();
            Set<String> upstreamStages = new LinkedHashSet<>();
            collectSqlSegment(sinkId, nodes, sqlAncestors, upstreamStages);
            sqlAncestorsBySink.put(sinkId, sqlAncestors);
            upstreamStagesBySink.put(sinkId, upstreamStages);
            branchChoicesBySink.put(
                sinkId,
                resolveBranchChoicesForSink(nodes.get(sinkId), ordered, sqlAncestors, nodes, consumers)
            );
        }

        Map<String, Integer> sharedSqlUsage = new LinkedHashMap<>();
        for (String sinkId : sqlStageSinks) {
            for (String ancestorId : sqlAncestorsBySink.get(sinkId)) {
                Node ancestor = nodes.get(ancestorId);
                if (ancestor.kind() == Kind.TARGET || isBranchSplit(ancestor)) {
                    continue;
                }
                sharedSqlUsage.merge(ancestorId, 1, Integer::sum);
            }
        }

        List<String> sharedStagingCtes = new ArrayList<>();
        for (Node node : ordered) {
            if (sharedSqlUsage.getOrDefault(node.id(), 0) >= 2) {
                String body = renderOrchestrationNodeBody(node, nodes, fields, Map.of());
                sharedStagingCtes.add(quoteIdentifier("dts_step_" + node.id()) + " as (\n" + body + "\n)");
            }
        }

        List<OrchestrationStage> stages = new ArrayList<>();
        List<TargetSqlArtifact> targetArtifacts = new ArrayList<>();
        for (Node node : ordered) {
            if (node.kind() == Kind.BULK_LOAD) {
                stages.add(
                    new OrchestrationStage(
                        node.id(),
                        StageKind.BULK_LOAD_REF,
                        node.inputs(),
                        null,
                        fieldNames(fields, node.id()),
                        null,
                        bulkLoadRefs.get(node.id()),
                        null
                    )
                );
            } else if (node.kind() == Kind.SCRIPT) {
                stages.add(
                    new OrchestrationStage(
                        node.id(),
                        StageKind.SCRIPT_REF,
                        node.inputs(),
                        null,
                        fieldNames(fields, node.id()),
                        scriptRefs.get(node.id()),
                        null,
                        null
                    )
                );
            } else if (sqlStageSinks.contains(node.id())) {
                Set<String> sqlAncestors = sqlAncestorsBySink.get(node.id());
                Map<String, String> branchChoices = branchChoicesBySink.get(node.id());
                String compiledSql = renderOrchestrationSql(node, ordered, sqlAncestors, branchChoices, fields, nodes);
                Set<String> upstreamSet = upstreamStagesBySink.get(node.id());
                List<String> upstreamStageIds = ordered.stream()
                    .map(Node::id)
                    .filter(upstreamSet::contains)
                    .toList();
                String primaryBranchKey = null;
                for (String choice : branchChoices.values()) {
                    primaryBranchKey = choice;
                }
                List<String> outputFieldNames = fieldNames(fields, node.id());
                stages.add(
                    new OrchestrationStage(
                        node.id(),
                        StageKind.SQL_MODEL,
                        upstreamStageIds,
                        compiledSql,
                        outputFieldNames,
                        null,
                        null,
                        primaryBranchKey
                    )
                );
                if (node.kind() == Kind.TARGET) {
                    targetArtifacts.add(
                        new TargetSqlArtifact(
                            node.id(),
                            resolveTargetName(node),
                            primaryBranchKey,
                            outputFieldNames,
                            compiledSql
                        )
                    );
                }
            }
        }

        return new OrchestrationPlan(1, sharedStagingCtes, targetArtifacts, stages);
    }

    static String validatedReadOnlyQuerySql(Object rawSql, String path) {
        String sql = text(rawSql, path + ".sql").strip();
        if (sql.isEmpty() || sql.length() > MAX_QUERY_SQL_CHARACTERS) {
            throw error("QUERY_READ_ONLY_REQUIRED", path);
        }
        if (sql.contains(";") || sql.contains("{{") || sql.contains("{%") || sql.contains("{#") || sql.indexOf('\0') >= 0) {
            throw error("QUERY_READ_ONLY_REQUIRED", path);
        }
        String sanitized = stripCommentsAndStringLiterals(sql, path);
        if (!READ_ONLY_QUERY_START.matcher(sanitized.stripLeading()).find() ||
            FORBIDDEN_QUERY_KEYWORDS.matcher(sanitized).find()) {
            throw error("QUERY_READ_ONLY_REQUIRED", path);
        }
        try {
            Statements parsed = CCJSqlParserUtil.parseStatements(
                sql,
                parser -> parser.withTimeOut(2_000).withAllowComplexParsing(true)
            );
            if (parsed == null || parsed.size() != 1 || !(parsed.get(0) instanceof Select select)) {
                throw error("QUERY_READ_ONLY_REQUIRED", path);
            }
            if (select instanceof PlainSelect plainSelect) {
                if (plainSelect.getIntoTempTable() != null ||
                    (plainSelect.getIntoTables() != null && !plainSelect.getIntoTables().isEmpty())) {
                    throw error("QUERY_READ_ONLY_REQUIRED", path);
                }
            }
        } catch (ModelingDbtCompiler.CompileException ex) {
            throw ex;
        } catch (Exception ex) {
            var failure = error("QUERY_READ_ONLY_REQUIRED", path);
            failure.initCause(ex);
            throw failure;
        }
        return sql;
    }

    private static String stripCommentsAndStringLiterals(String sql, String path) {
        StringBuilder out = new StringBuilder(sql.length());
        int len = sql.length();
        int i = 0;
        while (i < len) {
            char c = sql.charAt(i);
            if (c == '\'') {
                out.append(' ');
                i++;
                while (i < len) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
            } else if (c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                out.append(' ');
                i += 2;
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                out.append(' ');
                i += 2;
                boolean closed = false;
                while (i + 1 < len) {
                    if (sql.charAt(i) == '*' && sql.charAt(i + 1) == '/') {
                        i += 2;
                        closed = true;
                        break;
                    }
                    i++;
                }
                if (!closed) {
                    throw error("QUERY_READ_ONLY_REQUIRED", path);
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static List<Field> inferQuery(Node node, List<Field> input) {
        String path = node.id();
        Map<String, Object> config = node.config();
        if (!Set.of("sql", "fields").containsAll(config.keySet()) || !config.containsKey("sql")) {
            throw error("QUERY_CONFIGURATION", path);
        }
        validatedReadOnlyQuerySql(config.get("sql"), path);
        if (config.containsKey("fields")) {
            Object rawFields = config.get("fields");
            if (rawFields instanceof List<?> list && list.isEmpty()) {
                return input;
            }
            return parseDeclaredFields(rawFields, path + ".fields");
        }
        return input;
    }

    private static List<Field> inferOptionalStageFields(Node node, List<Field> fallback) {
        Map<String, Object> config = node.config();
        if (config.containsKey("fields")) {
            return parseDeclaredFields(config.get("fields"), node.id() + ".fields");
        }
        return fallback;
    }

    private static List<Field> parseDeclaredFields(Object rawFields, String path) {
        List<Field> result = new ArrayList<>();
        for (Object item : list(rawFields, 1, MAX_FIELDS, path)) {
            var field = object(item, Set.of("name", "dataType"), path);
            result.add(new Field(identifier(field.get("name"), path), physical(text(field.get("dataType"), path))));
        }
        return result;
    }

    private static ScriptReference parseScriptReference(Node node) {
        String path = node.id();
        Map<String, Object> config = node.config();
        if (!Set.of("scriptId", "versionNo", "scriptType", "timeoutSeconds", "parameters", "fields").containsAll(config.keySet()) ||
            !config.containsKey("scriptId") || !config.containsKey("versionNo") || !config.containsKey("scriptType")) {
            throw error("SCRIPT_REFERENCE_INVALID", path);
        }
        if (!(config.get("scriptId") instanceof String rawId)) {
            throw error("SCRIPT_REFERENCE_INVALID", path);
        }
        String scriptId = rawId.trim();
        if (!SAFE_REF_ID.matcher(scriptId).matches()) {
            throw error("SCRIPT_REFERENCE_INVALID", path);
        }
        Object rawVersion = config.get("versionNo");
        if (!(rawVersion instanceof Number vNum) || vNum.doubleValue() != vNum.intValue() ||
            vNum.intValue() < 1 || vNum.intValue() > 100_000) {
            throw error("SCRIPT_REFERENCE_INVALID", path);
        }
        int versionNo = vNum.intValue();
        if (!(config.get("scriptType") instanceof String rawType)) {
            throw error("SCRIPT_REFERENCE_INVALID", path);
        }
        String scriptType = rawType.trim().toUpperCase(Locale.ROOT);
        if (!SCRIPT_TYPES.contains(scriptType)) {
            throw error("SCRIPT_REFERENCE_INVALID", path);
        }
        Integer timeoutSeconds = null;
        if (config.containsKey("timeoutSeconds")) {
            timeoutSeconds = integer(config.get("timeoutSeconds"), 1, 300, path + ".timeoutSeconds");
        }
        if (config.containsKey("parameters") && !(config.get("parameters") instanceof Map<?, ?>)) {
            throw error("SCRIPT_REFERENCE_INVALID", path);
        }
        return new ScriptReference(scriptId, versionNo, scriptType, node.inputs(), timeoutSeconds);
    }

    private static BulkLoadReference parseBulkLoadReference(Node node) {
        String path = node.id();
        Map<String, Object> config = node.config();
        if (!Set.of("ingestionTaskId", "targetSchema", "targetTable", "loadMode", "batchSize", "fields").containsAll(config.keySet()) ||
            !config.containsKey("ingestionTaskId") || !config.containsKey("targetSchema") ||
            !config.containsKey("targetTable") || !config.containsKey("loadMode")) {
            throw error("BULK_LOAD_REFERENCE_INVALID", path);
        }
        Object rawTaskId = config.get("ingestionTaskId");
        String ingestionTaskId;
        if (rawTaskId instanceof Number num && num.doubleValue() == num.longValue() && num.longValue() > 0) {
            ingestionTaskId = Long.toString(num.longValue());
        } else if (rawTaskId instanceof String rawStr && SAFE_REF_ID.matcher(rawStr.trim()).matches()) {
            ingestionTaskId = rawStr.trim();
        } else {
            throw error("BULK_LOAD_REFERENCE_INVALID", path);
        }
        if (!(config.get("targetSchema") instanceof String rawSchema) || !ID.matcher(rawSchema.trim()).matches()) {
            throw error("BULK_LOAD_REFERENCE_INVALID", path);
        }
        if (!(config.get("targetTable") instanceof String rawTable) || !ID.matcher(rawTable.trim()).matches()) {
            throw error("BULK_LOAD_REFERENCE_INVALID", path);
        }
        if (!(config.get("loadMode") instanceof String rawMode)) {
            throw error("BULK_LOAD_REFERENCE_INVALID", path);
        }
        String loadMode = rawMode.trim().toUpperCase(Locale.ROOT);
        if (!BULK_LOAD_MODES.contains(loadMode)) {
            throw error("BULK_LOAD_REFERENCE_INVALID", path);
        }
        if (config.containsKey("batchSize")) {
            integer(config.get("batchSize"), 1, 10_000_000, path + ".batchSize");
        }
        return new BulkLoadReference(ingestionTaskId, rawSchema.trim(), rawTable.trim(), loadMode);
    }

    private static List<Field> inferOrchestrationSource(Node node) {
        String path = node.id();
        Map<String, Object> config = node.config();
        if (!Set.of("inputIndex", "fields", "sourceRef").containsAll(config.keySet()) ||
            !config.containsKey("inputIndex") || !config.containsKey("fields")) {
            throw error("SHAPE", path);
        }
        integer(config.get("inputIndex"), 0, 199, path);
        if (config.containsKey("sourceRef")) {
            String ref = text(config.get("sourceRef"), path + ".sourceRef").trim();
            if (!SAFE_QUALIFIED_REF.matcher(ref).matches()) {
                throw error("SOURCE_REFERENCE_INVALID", path);
            }
        }
        List<Field> result = new ArrayList<>();
        for (Object item : list(config.get("fields"), 1, MAX_FIELDS, path + ".fields")) {
            var field = object(item, Set.of("name", "sourceField", "dataType"), path);
            identifier(field.get("sourceField"), path + ".sourceField");
            result.add(new Field(identifier(field.get("name"), path), physical(text(field.get("dataType"), path))));
        }
        return result;
    }

    private static List<Field> inferOrchestrationTarget(Node node, List<Field> input, Map<String, Node> nodes) {
        String path = node.id();
        Map<String, Object> config = node.config();
        if (!Set.of("fields", "branchKey", "branch", "targetName", "targetSchema", "targetTable").containsAll(config.keySet()) ||
            !config.containsKey("fields")) {
            throw error("SHAPE", path);
        }
        if (config.containsKey("branchKey")) {
            validateBranchKeyText(config.get("branchKey"), path + ".branchKey");
        }
        if (config.containsKey("branch")) {
            validateBranchKeyText(config.get("branch"), path + ".branch");
        }
        if (config.containsKey("targetName")) {
            identifier(config.get("targetName"), path + ".targetName");
        }
        if (config.containsKey("targetSchema")) {
            identifier(config.get("targetSchema"), path + ".targetSchema");
        }
        if (config.containsKey("targetTable")) {
            identifier(config.get("targetTable"), path + ".targetTable");
        }
        List<String> targetFields = names(config.get("fields"), 1, path);
        Map<String, String> known = fieldMap(input);
        Node parent = nodes.get(node.inputs().getFirst());
        boolean parentSchemaOptional = parent != null &&
            (parent.kind() == Kind.SCRIPT || parent.kind() == Kind.BULK_LOAD || parent.kind() == Kind.QUERY) &&
            known.isEmpty();
        List<Field> result = new ArrayList<>();
        for (String fieldName : targetFields) {
            String type = parentSchemaOptional ? known.getOrDefault(fieldName, "text") : requireField(known, fieldName, path);
            result.add(new Field(fieldName, type));
        }
        return result;
    }

    private static void validateBranchKeyText(Object raw, String path) {
        String key = text(raw, path).trim();
        if (!"ELSE".equals(key) && !ID.matcher(key).matches()) {
            throw error("SPLIT_SELECTED_BRANCH", path);
        }
    }

    private static void validateBranchSplitTargetRefs(Node splitNode, Map<String, Node> nodes) {
        @SuppressWarnings("unchecked") List<Map<String, Object>> branches = (List<Map<String, Object>>) splitNode.config().get("branches");
        for (Map<String, Object> branch : branches) {
            if (branch.containsKey("targetNodeId")) {
                String targetId = (String) branch.get("targetNodeId");
                if (!nodes.containsKey(targetId)) {
                    throw error("STEP_REFERENCE", splitNode.id() + "." + targetId);
                }
            }
        }
    }

    private static boolean isNonSqlKind(Kind kind) {
        return kind == Kind.SCRIPT || kind == Kind.BULK_LOAD;
    }

    private static boolean isBranchSplit(Node node) {
        return node.kind() == Kind.SPLIT && "BRANCH_SPLIT".equals(node.config().get("mode"));
    }

    private static List<Field> firstInputFields(Node node, Map<String, List<Field>> fields) {
        if (node.inputs().isEmpty()) {
            return List.of();
        }
        List<Field> upstream = fields.get(node.inputs().getFirst());
        return upstream == null ? List.of() : upstream;
    }

    private static List<String> fieldNames(Map<String, List<Field>> fields, String nodeId) {
        List<Field> nodeFields = fields.get(nodeId);
        if (nodeFields == null || nodeFields.isEmpty()) {
            return List.of();
        }
        return nodeFields.stream().map(Field::name).toList();
    }

    private static void collectSqlSegment(
        String nodeId,
        Map<String, Node> nodes,
        Set<String> sqlAncestors,
        Set<String> upstreamStages
    ) {
        Node node = nodes.get(nodeId);
        if (isNonSqlKind(node.kind())) {
            upstreamStages.add(nodeId);
            return;
        }
        if (!sqlAncestors.add(nodeId)) {
            return;
        }
        for (String inputId : node.inputs()) {
            collectSqlSegment(inputId, nodes, sqlAncestors, upstreamStages);
        }
    }

    private static Map<String, String> resolveBranchChoicesForSink(
        Node sink,
        List<Node> ordered,
        Set<String> sqlAncestors,
        Map<String, Node> nodes,
        Map<String, List<String>> consumers
    ) {
        Map<String, String> choices = new LinkedHashMap<>();
        String explicitOnSink = sink.config().get("branchKey") instanceof String bk
            ? bk.trim()
            : sink.config().get("branch") instanceof String b ? b.trim() : null;

        for (Node candidate : ordered) {
            if (!sqlAncestors.contains(candidate.id()) || !isBranchSplit(candidate)) {
                continue;
            }
            @SuppressWarnings("unchecked") List<Map<String, Object>> branches = (List<Map<String, Object>>) candidate.config().get("branches");
            Set<String> validKeys = new LinkedHashSet<>();
            String matchedByTargetRef = null;
            for (Map<String, Object> branch : branches) {
                String key = ((String) branch.get("key")).trim();
                validKeys.add(key);
                if (branch.get("targetNodeId") instanceof String targetRef &&
                    (sink.id().equals(targetRef) || sqlAncestors.contains(targetRef))) {
                    matchedByTargetRef = key;
                }
            }

            String selected = explicitOnSink;
            if (selected == null && matchedByTargetRef != null) {
                selected = matchedByTargetRef;
            }
            List<String> splitConsumers = consumers.get(candidate.id());
            if (selected == null && candidate.config().get("selectedBranch") instanceof String sb && splitConsumers.size() == 1) {
                selected = sb.trim();
            }
            if (selected == null) {
                int idx = -1;
                for (int i = 0; i < splitConsumers.size(); i++) {
                    if (sqlAncestors.contains(splitConsumers.get(i))) {
                        idx = i;
                        break;
                    }
                }
                if (idx >= 0 && idx < branches.size()) {
                    selected = ((String) branches.get(idx).get("key")).trim();
                } else if (idx == branches.size()) {
                    selected = "ELSE";
                }
            }
            if (selected == null || (!"ELSE".equals(selected) && !validKeys.contains(selected))) {
                throw error("SPLIT_SELECTED_BRANCH", sink.id());
            }
            choices.put(candidate.id(), selected);
        }
        return choices;
    }

    private static String renderOrchestrationSql(
        Node sink,
        List<Node> ordered,
        Set<String> sqlAncestors,
        Map<String, String> branchChoices,
        Map<String, List<Field>> fields,
        Map<String, Node> nodes
    ) {
        StringBuilder sql = new StringBuilder("with ");
        boolean first = true;
        for (Node node : ordered) {
            if (!sqlAncestors.contains(node.id())) {
                continue;
            }
            String body = renderOrchestrationNodeBody(node, nodes, fields, branchChoices);
            if (sql.length() + body.length() > MAX_SQL_CHARACTERS) {
                throw error("SQL_BUDGET", node.id());
            }
            if (!first) {
                sql.append(",\n");
            }
            sql.append(cteNameFor(node.id(), nodes, branchChoices)).append(" as (\n").append(body).append("\n)");
            first = false;
        }
        List<Field> outFields = fields.getOrDefault(sink.id(), List.of());
        String projection = outFields.isEmpty()
            ? "*"
            : outFields.stream().map(f -> quoteIdentifier(f.name())).collect(Collectors.joining(", "));
        return sql.append("\nselect ").append(projection)
            .append("\nfrom ").append(cteNameFor(sink.id(), nodes, branchChoices)).append("\n")
            .toString();
    }

    @SuppressWarnings("unchecked")
    private static String renderOrchestrationNodeBody(
        Node node,
        Map<String, Node> nodes,
        Map<String, List<Field>> fields,
        Map<String, String> branchChoices
    ) {
        Map<String, Object> config = node.config();
        String inputRef = node.inputs().isEmpty() ? "" : cteNameFor(node.inputs().getFirst(), nodes, branchChoices);
        return switch (node.kind()) {
            case SOURCE -> {
                int index = ((Number) config.get("inputIndex")).intValue();
                String relation = config.get("sourceRef") instanceof String ref
                    ? quoteQualifiedRef(ref.trim())
                    : quoteIdentifier("dts_input_" + index);
                List<Map<String, Object>> rows = (List<Map<String, Object>>) config.get("fields");
                String cols = rows.stream()
                    .map(f -> "src." + quoteIdentifier((String) f.get("sourceField")) + " as " + quoteIdentifier((String) f.get("name")))
                    .collect(Collectors.joining(", "));
                yield "select " + cols + "\nfrom " + relation + " src";
            }
            case BASELINE -> {
                String cols = selectAliasFields(fields.get(node.id()), "b");
                yield "select " + cols + "\nfrom " + quoteIdentifier("dts_baseline_" + node.id()) + " b";
            }
            case QUERY -> {
                String querySql = validatedReadOnlyQuerySql(config.get("sql"), node.id());
                List<Field> out = fields.getOrDefault(node.id(), List.of());
                if (out.isEmpty()) {
                    yield querySql;
                }
                yield "select " + selectAliasFields(out, "q") + "\nfrom (\n" + querySql + "\n) q";
            }
            case MAP -> {
                List<String> values = new ArrayList<>();
                for (Map<String, Object> field : (List<Map<String, Object>>) config.get("fields")) {
                    String type = ModelFieldPhysicalTypeContract.requireSupported((String) field.get("dataType")).postgresType();
                    String expr = ModelFieldExpressionSupport.render(
                        field.get("expression"),
                        "i." + quoteIdentifier((String) field.get("sourceField")),
                        type
                    );
                    values.add(ModelImplementationSqlRenderer.castToPostgresType(expr, type) + " as " + quoteIdentifier((String) field.get("name")));
                }
                yield "select " + String.join(",\n", values) + "\nfrom " + inputRef + " i";
            }
            case FILTER -> {
                String conditions = ((List<Map<String, Object>>) config.get("filters")).stream()
                    .map(f -> ModelImplementationSqlRenderer.renderFilter(
                        "i." + quoteIdentifier((String) f.get("field")),
                        (String) f.get("operator"),
                        (String) f.get("valueType"),
                        f.get("value")
                    ))
                    .collect(Collectors.joining("\n  and "));
                yield "select " + selectAliasFields(fields.get(node.id()), "i") + "\nfrom " + inputRef + " i\nwhere " + conditions;
            }
            case DEDUP -> {
                List<String> names = fields.get(node.id()).stream().map(Field::name).toList();
                String rankName = "__dts_pipeline_rank";
                while (names.contains(rankName)) {
                    rankName += "_";
                }
                String partition = ((List<?>) config.get("partitionBy")).stream()
                    .map(v -> "i." + quoteIdentifier((String) v))
                    .collect(Collectors.joining(", "));
                String order = renderOrderClause(config, true);
                yield "select " + selectAliasFields(fields.get(node.id()), "ranked")
                    + "\nfrom (select i.*, row_number() over (partition by " + partition + " order by " + order + ") as "
                    + quoteIdentifier(rankName) + "\nfrom " + inputRef + " i) ranked\nwhere ranked." + quoteIdentifier(rankName) + " = 1";
            }
            case JOIN -> {
                String cols = ((List<Map<String, Object>>) config.get("fields")).stream()
                    .map(f -> ("LEFT".equals(f.get("side")) ? "l." : "r.") + quoteIdentifier((String) f.get("field")) + " as " + quoteIdentifier((String) f.get("name")))
                    .collect(Collectors.joining(", "));
                String conditions = ((List<Map<String, Object>>) config.get("conditions")).stream()
                    .map(c -> "l." + quoteIdentifier((String) c.get("leftField")) + " = r." + quoteIdentifier((String) c.get("rightField")))
                    .collect(Collectors.joining(" and "));
                yield "select " + cols + "\nfrom " + cteNameFor(node.inputs().get(0), nodes, branchChoices) + " l\n"
                    + config.get("type") + " join " + cteNameFor(node.inputs().get(1), nodes, branchChoices) + " r on " + conditions;
            }
            case AGGREGATE -> {
                List<String> groups = ((List<?>) config.get("groupBy")).stream()
                    .map(v -> "i." + quoteIdentifier((String) v))
                    .toList();
                List<String> values = new ArrayList<>(groups);
                for (Map<String, Object> agg : (List<Map<String, Object>>) config.get("aggregations")) {
                    String fn = (String) agg.get("function");
                    String src = (String) agg.get("sourceField");
                    String arg = "*".equals(src) ? "*" : "i." + quoteIdentifier(src);
                    String call = "COUNT_DISTINCT".equals(fn)
                        ? "count(distinct " + arg + ")"
                        : fn.toLowerCase(Locale.ROOT) + "(" + arg + ")";
                    values.add(call + " as " + quoteIdentifier((String) agg.get("name")));
                }
                yield "select " + String.join(", ", values) + "\nfrom " + inputRef + " i"
                    + (groups.isEmpty() ? "" : "\ngroup by " + String.join(", ", groups));
            }
            case UNION -> {
                List<String> branches = new ArrayList<>();
                for (String branch : node.inputs()) {
                    var available = fieldMap(fields.get(branch));
                    String cols = fields.get(node.id()).stream()
                        .map(f -> (available.containsKey(f.name())
                            ? "cast(i." + quoteIdentifier(f.name()) + " as " + f.dataType() + ")"
                            : "cast(null as " + f.dataType() + ")") + " as " + quoteIdentifier(f.name()))
                        .collect(Collectors.joining(", "));
                    branches.add("select " + cols + " from " + cteNameFor(branch, nodes, branchChoices) + " i");
                }
                yield String.join(Boolean.TRUE.equals(config.get("all")) ? "\nunion all\n" : "\nunion\n", branches);
            }
            case WINDOW -> {
                String partition = ((List<?>) config.get("partitionBy")).stream()
                    .map(v -> "i." + quoteIdentifier((String) v))
                    .collect(Collectors.joining(", "));
                List<String> values = new ArrayList<>();
                values.add(selectAliasFields(fields.get(node.inputs().getFirst()), "i"));
                for (Map<String, Object> col : (List<Map<String, Object>>) config.get("columns")) {
                    String fn = (String) col.get("function");
                    boolean ranking = Set.of("ROW_NUMBER", "RANK", "DENSE_RANK").contains(fn);
                    String call = ranking
                        ? fn.toLowerCase(Locale.ROOT) + "()"
                        : fn.toLowerCase(Locale.ROOT) + "(i." + quoteIdentifier((String) col.get("sourceField")) + ")";
                    String order = renderOrderClause(config, !"RANK".equals(fn) && !"DENSE_RANK".equals(fn));
                    String frame = ranking ? "" : "RUNNING_ROWS".equals(config.get("frame"))
                        ? " rows between unbounded preceding and current row"
                        : " rows between unbounded preceding and unbounded following";
                    values.add(call + " over (" + (partition.isEmpty() ? "" : "partition by " + partition + " ")
                        + "order by " + order + frame + ") as " + quoteIdentifier((String) col.get("name")));
                }
                yield "select " + String.join(", ", values) + "\nfrom " + inputRef + " i";
            }
            case SORT -> {
                String order = renderOrderClause(config, false);
                Object lim = config.get("limit");
                String limitClause = lim instanceof Number n ? "\nlimit " + n.intValue() : "";
                yield "select " + selectAliasFields(fields.get(node.id()), "i") + "\nfrom " + inputRef + " i\norder by " + order + limitClause;
            }
            case SPLIT -> {
                String mode = config.get("mode") instanceof String m ? m : "COLUMN_SPLIT";
                if ("COLUMN_SPLIT".equals(mode)) {
                    String src = (String) config.get("sourceField");
                    String delim = String.valueOf(config.get("delimiter")).replace("'", "''");
                    List<String> targets = (List<String>) config.get("targets");
                    boolean keepSource = !Boolean.FALSE.equals(config.get("keepSource"));
                    List<String> cols = new ArrayList<>();
                    for (Field f : fields.get(node.inputs().getFirst())) {
                        if (keepSource || !f.name().equals(src)) {
                            cols.add("i." + quoteIdentifier(f.name()) + " as " + quoteIdentifier(f.name()));
                        }
                    }
                    for (int idx = 0; idx < targets.size(); idx++) {
                        cols.add("nullif(split_part(cast(i." + quoteIdentifier(src) + " as text), '" + delim + "', " + (idx + 1) + "), '') as " + quoteIdentifier(targets.get(idx)));
                    }
                    yield "select " + String.join(", ", cols) + "\nfrom " + inputRef + " i";
                }
                List<Map<String, Object>> branches = (List<Map<String, Object>>) config.get("branches");
                String selected = branchChoices.get(node.id());
                if (selected == null) {
                    selected = config.get("selectedBranch") instanceof String s && !s.isBlank()
                        ? s.trim()
                        : String.valueOf(branches.getFirst().get("key"));
                }
                String whereClause;
                if ("ELSE".equals(selected)) {
                    List<String> allBranchConds = new ArrayList<>();
                    for (Map<String, Object> b : branches) {
                        allBranchConds.add("(" + renderBranchFilters((List<Map<String, Object>>) b.get("filters")) + ")");
                    }
                    whereClause = "not (" + String.join(" or ", allBranchConds) + ")";
                } else {
                    String branchKey = selected;
                    Map<String, Object> targetBranch = branches.stream()
                        .filter(b -> branchKey.equals(b.get("key")))
                        .findFirst()
                        .orElseThrow();
                    whereClause = renderBranchFilters((List<Map<String, Object>>) targetBranch.get("filters"));
                }
                yield "select " + selectAliasFields(fields.get(node.id()), "i") + "\nfrom " + inputRef + " i\nwhere " + whereClause;
            }
            case TARGET -> "select " + selectAliasFields(fields.get(node.id()), "i") + "\nfrom " + inputRef + " i";
            case SCRIPT, BULK_LOAD -> throw error("NON_SQL_STAGE_REQUIRES_ORCHESTRATION", node.id());
        };
    }

    private static String renderBranchFilters(List<Map<String, Object>> filters) {
        return filters.stream()
            .map(f -> ModelImplementationSqlRenderer.renderFilter(
                "i." + quoteIdentifier((String) f.get("field")),
                (String) f.get("operator"),
                (String) f.get("valueType"),
                f.get("value")
            ))
            .collect(Collectors.joining(" and "));
    }

    @SuppressWarnings("unchecked")
    private static String renderOrderClause(Map<String, Object> config, boolean withTies) {
        List<String> values = new ArrayList<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) config.get("orderBy")) {
            values.add("i." + quoteIdentifier((String) row.get("field")) + " " + row.get("direction") + " nulls " + row.get("nulls"));
        }
        if (withTies) {
            for (Object tie : (List<?>) config.get("tieBreakers")) {
                values.add("i." + quoteIdentifier((String) tie) + " asc nulls last");
            }
        }
        return String.join(", ", values);
    }

    private static String resolveTargetName(Node targetNode) {
        Map<String, Object> config = targetNode.config();
        if (config.get("targetSchema") instanceof String schema && config.get("targetTable") instanceof String table) {
            return schema.trim() + "." + table.trim();
        }
        if (config.get("targetTable") instanceof String table) {
            return table.trim();
        }
        if (config.get("targetName") instanceof String name) {
            return name.trim();
        }
        return targetNode.id();
    }

    private static String cteNameFor(String nodeId, Map<String, Node> nodes, Map<String, String> branchChoices) {
        Node node = nodes.get(nodeId);
        if (node != null && isNonSqlKind(node.kind())) {
            return quoteIdentifier("dts_stage_" + nodeId);
        }
        String branchKey = branchChoices.get(nodeId);
        if (branchKey != null && node != null && isBranchSplit(node)) {
            return quoteIdentifier("dts_step_" + nodeId + "__" + branchKey);
        }
        return quoteIdentifier("dts_step_" + nodeId);
    }

    private static String selectAliasFields(List<Field> nodeFields, String alias) {
        return nodeFields.stream()
            .map(f -> alias + "." + quoteIdentifier(f.name()))
            .collect(Collectors.joining(", "));
    }

    private static String quoteQualifiedRef(String ref) {
        int dot = ref.indexOf('.');
        if (dot > 0) {
            return quoteIdentifier(ref.substring(0, dot)) + "." + quoteIdentifier(ref.substring(dot + 1));
        }
        return quoteIdentifier(ref);
    }

    private static String quoteIdentifier(String identifier) {
        return "\"" + identifier + "\"";
    }

    static ModelingDbtCompiler.CompileException error(String reason, String path) {
        return new ModelingDbtCompiler.CompileException("IMPLEMENTATION_PIPELINE_" + reason + ":" + path);
    }
}
