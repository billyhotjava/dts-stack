package com.yuzhi.dts.platform.service.modeling;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Renders validated steps into the existing model's ephemeral staging SQL, never physical per-step models. */
final class ModelTransformPipelineSqlRenderer {
    static final String TRACE_COLUMN="__dts_preview_source_refs";
    private ModelTransformPipelineSqlRenderer() {}

    static String render(ModelSpecCompilerProjection.ImplementationProjection projection, List<String> columns) {
        ModelTransformPipeline.Plan plan = ModelTransformPipeline.read(projection.settings().get("pipeline"));
        int sourceCount = ModelImplementationInputPolicy.isPipelineOrchestration(projection.inputMode(), projection.inputs())
            ? 0
            : projection.inputs().size();
        ModelTransformPipeline.validateSourceCoverage(plan, sourceCount);
        ModelTransformPipeline.validateOutput(plan, projection.typedFields());
        return render(projection, plan, plan.output(), columns);
    }

    static String render(ModelSpecCompilerProjection.ImplementationProjection projection, ModelTransformPipeline.Plan plan,
        String selectedStep, List<String> columns) {
        return render(projection,plan,selectedStep,columns,false);
    }

    static String renderPreview(ModelSpecCompilerProjection.ImplementationProjection projection,ModelTransformPipeline.Plan plan,
        String selectedStep,List<String> columns) {
        if(plan.fields().values().stream().flatMap(List::stream).anyMatch(field -> TRACE_COLUMN.equals(field.name()))) {
            throw ModelTransformPipeline.error("PREVIEW_RESERVED_FIELD",selectedStep);
        }
        return render(projection,plan,selectedStep,columns,true);
    }

    private static String render(ModelSpecCompilerProjection.ImplementationProjection projection,ModelTransformPipeline.Plan plan,
        String selectedStep,List<String> columns,boolean trace) {
        Set<String> needed = new HashSet<>();
        collect(plan, selectedStep, needed);
        StringBuilder sql = new StringBuilder("{{ config(materialized='ephemeral') }}\nwith ");
        boolean first = true;
        for (var node : plan.nodes()) {
            if (!needed.contains(node.id())) continue;
            String body = body(projection, plan, node,trace);
            if (sql.length() + body.length() > ModelTransformPipeline.MAX_SQL_CHARACTERS) {
                throw ModelTransformPipeline.error("SQL_BUDGET", node.id());
            }
            if (!first) sql.append(",\n");
            sql.append(cte(node.id())).append(" as (\n").append(body).append("\n)");
            first = false;
        }
        return sql.append("\nselect ").append(columns.stream().map(ModelTransformPipelineSqlRenderer::quote)
            .collect(Collectors.joining(", "))).append(trace?", "+quote(TRACE_COLUMN):"").append("\nfrom ").append(cte(selectedStep)).append("\n").toString();
    }

    private static void collect(ModelTransformPipeline.Plan plan, String id, Set<String> needed) {
        if (!needed.add(id)) return;
        plan.node(id).inputs().forEach(input -> collect(plan, input, needed));
    }

    private static String body(ModelSpecCompilerProjection.ImplementationProjection projection,
        ModelTransformPipeline.Plan plan, ModelTransformPipeline.Node node,boolean trace) {
        var config = node.config();
        String input = node.inputs().isEmpty() ? "" : cte(node.inputs().getFirst());
        return switch (node.kind()) {
            case BASELINE -> {
                @SuppressWarnings("unchecked") Map<String, Object> settings = (Map<String, Object>) config.get("settings");
                var fields = plan.fields().get(node.id());
                var mappings = rows(config, "fieldMappings").stream().map(mapping ->
                    new ModelLifecycleContract.FieldMapping((String) mapping.get("sourceField"), (String) mapping.get("targetField"))).toList();
                var oldProjection = new ModelSpecCompilerProjection.ImplementationProjection(projection.model(), projection.tenantId(),
                    projection.modelChecksum(), projection.implementationRevision(), projection.implementationChecksum(), projection.dbtUniqueId(),
                    projection.inputMode(), projection.inputs(), mappings, settings, projection.materialization(),
                    fields.stream().map(field -> new ModelSpecCompilerProjection.CompilerField(field.name(), field.dataType(), true)).toList());
                String staging = ModelImplementationSqlRenderer.renderEphemeralStg(oldProjection, fields.stream().map(ModelTransformPipeline.Field::name).toList());
                String header = "{{ config(materialized='ephemeral') }}\n";
                if (!staging.startsWith(header)) throw ModelTransformPipeline.error("BASELINE_ARTIFACT", node.id());
                String values = fields.stream().map(field -> ModelImplementationSqlRenderer.castToPostgresType(
                    "baseline." + quote(field.name()), field.dataType()) + " as " + quote(field.name())).collect(Collectors.joining(", "));
                yield "select " + values + (trace?", '[]'::jsonb as "+quote(TRACE_COLUMN):"")+"\nfrom (\n" + staging.substring(header.length()) + ") baseline";
            }
            case SOURCE -> {
                int index = ((Number) config.get("inputIndex")).intValue();
                String fields = rows(config, "fields").stream().map(field ->
                    "src." + quote((String) field.get("sourceField")) + " as " + quote((String) field.get("name")))
                    .collect(Collectors.joining(", "));
                yield "select " + fields + traceColumn(trace,"src")+"\n" + ModelImplementationSqlRenderer.sourceFrom(projection.model().sourceRefs().get(index)) + " src";
            }
            case MAP -> {
                List<String> values = new ArrayList<>();
                int characters = 0;
                for (var field : rows(config, "fields")) {
                    String type = ModelFieldPhysicalTypeContract.requireSupported((String) field.get("dataType")).postgresType();
                    String value = ModelFieldExpressionSupport.render(field.get("expression"),
                        "i." + quote((String) field.get("sourceField")), type);
                    String column = ModelImplementationSqlRenderer.castToPostgresType(value, type) + " as " + quote((String) field.get("name"));
                    characters += column.length();
                    if (characters > ModelTransformPipeline.MAX_SQL_CHARACTERS) throw ModelTransformPipeline.error("SQL_BUDGET", node.id());
                    values.add(column);
                }
                yield "select " + String.join(",\n", values) + traceColumn(trace,"i")+"\nfrom " + input + " i";
            }
            case FILTER -> {
                String conditions = rows(config, "filters").stream().map(filter ->
                    ModelImplementationSqlRenderer.renderFilter("i." + quote((String) filter.get("field")),
                        (String) filter.get("operator"), (String) filter.get("valueType"), filter.get("value")))
                    .collect(Collectors.joining("\n  and "));
                yield "select " + selections(plan.fields().get(node.id()), "i") + traceColumn(trace,"i")+"\nfrom " + input + " i\nwhere " + conditions;
            }
            case DEDUP -> {
                List<String> names = plan.fields().get(node.id()).stream().map(ModelTransformPipeline.Field::name).toList();
                String rankName = "__dts_pipeline_rank";
                while (names.contains(rankName)) rankName += "_";
                String partition = ((List<?>) config.get("partitionBy")).stream().map(v -> "i." + quote((String) v))
                    .collect(Collectors.joining(", "));
                String order = ordering(config, true);
                var guardedFields=new ArrayList<String>(names);
                if(trace) guardedFields.add(TRACE_COLUMN);
                String guarded=ModelDeduplicationSettings.uniqueOrderInput(input,guardedFields,
                    ModelDeduplicationSettings.orderedTuple((List<?>)config.get("partitionBy"),config),"DEDUP");
                yield "select " + selections(plan.fields().get(node.id()), "ranked") + traceColumn(trace,"ranked")+"\nfrom (select i.*, row_number() over (partition by "
                    + partition + " order by " + order + ") as " + quote(rankName) + "\nfrom (" + guarded + ") i) ranked\nwhere ranked."
                    + quote(rankName) + " = 1";
            }
            case JOIN -> {
                String values = rows(config, "fields").stream().map(field ->
                    ("LEFT".equals(field.get("side")) ? "l." : "r.") + quote((String) field.get("field")) + " as " +
                    quote((String) field.get("name"))).collect(Collectors.joining(", "));
                String conditions = rows(config, "conditions").stream().map(condition ->
                    "l." + quote((String) condition.get("leftField")) + " = r." + quote((String) condition.get("rightField")))
                    .collect(Collectors.joining(" and "));
                String references=trace?", (coalesce(l."+quote(TRACE_COLUMN)+",'[]'::jsonb) || coalesce(r."+quote(TRACE_COLUMN)+",'[]'::jsonb)) as "+quote(TRACE_COLUMN):"";
                yield "select " + values + references+"\nfrom " + cte(node.inputs().get(0)) + " l\n" + config.get("type") + " join "
                    + cte(node.inputs().get(1)) + " r on " + conditions;
            }
            case AGGREGATE -> {
                List<String> groups = ((List<?>) config.get("groupBy")).stream().map(v -> "i." + quote((String) v)).toList();
                List<String> values = new ArrayList<>(groups);
                for (var aggregate : rows(config, "aggregations")) {
                    values.add(aggregate((String) aggregate.get("function"), (String) aggregate.get("sourceField")) +
                        " as " + quote((String) aggregate.get("name")));
                }
                yield "select " + String.join(", ", values) + (trace?", '[]'::jsonb as "+quote(TRACE_COLUMN):"")+"\nfrom " + input + " i" +
                    (groups.isEmpty() ? "" : "\ngroup by " + String.join(", ", groups));
            }
            case UNION -> {
                List<String> branches = new ArrayList<>();
                for (String branch : node.inputs()) {
                    var available = ModelTransformPipeline.fieldMap(plan.fields().get(branch));
                    String values = plan.fields().get(node.id()).stream().map(field ->
                        (available.containsKey(field.name()) ? "cast(i." + quote(field.name()) + " as " + field.dataType() + ")"
                            : "cast(null as " + field.dataType() + ")") + " as " + quote(field.name())).collect(Collectors.joining(", "));
                    String references=trace?(Boolean.TRUE.equals(config.get("all"))?traceColumn(true,"i"):", '[]'::jsonb as "+quote(TRACE_COLUMN)):"";
                    branches.add("select " + values + references+" from " + cte(branch) + " i");
                }
                yield String.join(Boolean.TRUE.equals(config.get("all")) ? "\nunion all\n" : "\nunion\n", branches);
            }
            case WINDOW -> {
                boolean stable=rows(config,"columns").stream().anyMatch(column -> "ROW_NUMBER".equals(column.get("function"))
                    || (Set.of("SUM","AVG").contains(column.get("function")) && "RUNNING_ROWS".equals(config.get("frame"))));
                String windowInput=input;
                if(stable) {
                    var names=new ArrayList<>(plan.fields().get(node.inputs().getFirst()).stream().map(ModelTransformPipeline.Field::name).toList());
                    if(trace) names.add(TRACE_COLUMN);
                    windowInput="("+ModelDeduplicationSettings.uniqueOrderInput(input,names,
                        ModelDeduplicationSettings.orderedTuple((List<?>)config.get("partitionBy"),config),"WINDOW")+")";
                }
                String partition = ((List<?>) config.get("partitionBy")).stream().map(v -> "i." + quote((String) v))
                    .collect(Collectors.joining(", "));
                List<String> values = new ArrayList<>();
                values.add(selections(plan.fields().get(node.inputs().getFirst()), "i"));
                for (var column : rows(config, "columns")) {
                    String function = (String) column.get("function");
                    boolean ranking = Set.of("ROW_NUMBER", "RANK", "DENSE_RANK").contains(function);
                    String call = ranking ? function.toLowerCase(java.util.Locale.ROOT) + "()"
                        : aggregate(function, (String) column.get("sourceField"));
                    String order = ordering(config, !"RANK".equals(function) && !"DENSE_RANK".equals(function));
                    String frame = ranking ? "" : "RUNNING_ROWS".equals(config.get("frame"))
                        ? " rows between unbounded preceding and current row"
                        : " rows between unbounded preceding and unbounded following";
                    values.add(call + " over (" + (partition.isEmpty() ? "" : "partition by " + partition + " ") +
                        "order by " + order + frame + ") as " + quote((String) column.get("name")));
                }
                yield "select " + String.join(", ", values) + traceColumn(trace,"i")+"\nfrom " + windowInput + " i";
            }
            case SORT -> {
                String order = ordering(config, false);
                Object lim = config.get("limit");
                String limitClause = lim instanceof Number n ? "\nlimit " + n.intValue() : "";
                yield "select " + selections(plan.fields().get(node.id()), "i") + traceColumn(trace, "i")
                    + "\nfrom " + input + " i\norder by " + order + limitClause;
            }
            case SPLIT -> {
                String mode = config.get("mode") instanceof String m ? m : "COLUMN_SPLIT";
                if ("COLUMN_SPLIT".equals(mode)) {
                    String src = (String) config.get("sourceField");
                    String delim = String.valueOf(config.get("delimiter")).replace("'", "''");
                    @SuppressWarnings("unchecked") List<String> targets = (List<String>) config.get("targets");
                    boolean keepSource = !Boolean.FALSE.equals(config.get("keepSource"));
                    List<String> cols = new ArrayList<>();
                    for (var f : plan.fields().get(node.inputs().getFirst())) {
                        if (keepSource || !f.name().equals(src)) {
                            cols.add("i." + quote(f.name()) + " as " + quote(f.name()));
                        }
                    }
                    for (int idx = 0; idx < targets.size(); idx++) {
                        cols.add("nullif(split_part(cast(i." + quote(src) + " as text), '" + delim + "', " + (idx + 1) + "), '') as " + quote(targets.get(idx)));
                    }
                    yield "select " + String.join(", ", cols) + traceColumn(trace, "i") + "\nfrom " + input + " i";
                }
                List<Map<String, Object>> branches = rows(config, "branches");
                String selected = config.get("selectedBranch") instanceof String s && !s.isBlank()
                    ? s.trim()
                    : String.valueOf(branches.getFirst().get("key"));
                String whereClause;
                if ("ELSE".equals(selected)) {
                    List<String> allBranchConds = new ArrayList<>();
                    for (var b : branches) {
                        allBranchConds.add("(" + renderFilters(rows(b, "filters")) + ")");
                    }
                    whereClause = "not (" + String.join(" or ", allBranchConds) + ")";
                } else {
                    Map<String, Object> targetBranch = branches.stream()
                        .filter(b -> selected.equals(b.get("key")))
                        .findFirst()
                        .orElseThrow();
                    whereClause = renderFilters(rows(targetBranch, "filters"));
                }
                yield "select " + selections(plan.fields().get(node.id()), "i") + traceColumn(trace, "i")
                    + "\nfrom " + input + " i\nwhere " + whereClause;
            }
            case TARGET -> "select " + selections(plan.fields().get(node.id()), "i") + traceColumn(trace,"i")+"\nfrom " + input + " i";
            case QUERY -> {
                String querySql = ModelTransformPipeline.validatedReadOnlyQuerySql(config.get("sql"), node.id());
                var queryFields = plan.fields().get(node.id());
                if (queryFields == null || queryFields.isEmpty()) {
                    yield trace
                        ? "select q.*, '[]'::jsonb as " + quote(TRACE_COLUMN) + "\nfrom (\n" + querySql + "\n) q"
                        : querySql;
                }
                yield "select " + selections(queryFields, "q")
                    + (trace ? ", '[]'::jsonb as " + quote(TRACE_COLUMN) : "")
                    + "\nfrom (\n" + querySql + "\n) q";
            }
            case SCRIPT, BULK_LOAD -> throw ModelTransformPipeline.error("NON_SQL_STAGE_REQUIRES_ORCHESTRATION", node.id());
        };
    }

    private static String renderFilters(List<Map<String, Object>> filters) {
        return filters.stream().map(filter ->
            ModelImplementationSqlRenderer.renderFilter(
                "i." + quote((String) filter.get("field")),
                (String) filter.get("operator"),
                (String) filter.get("valueType"),
                filter.get("value")
            )
        ).collect(Collectors.joining(" and "));
    }

    private static String traceColumn(boolean trace,String alias) { return trace?", "+alias+"."+quote(TRACE_COLUMN):""; }

    private static String aggregate(String function, String source) {
        String argument = "*".equals(source) ? "*" : "i." + quote(source);
        return "COUNT_DISTINCT".equals(function) ? "count(distinct " + argument + ")" :
            function.toLowerCase(java.util.Locale.ROOT) + "(" + argument + ")";
    }
    private static String ordering(Map<String, Object> config, boolean withTies) {
        List<String> values = new ArrayList<>();
        for (var row : rows(config, "orderBy")) {
            values.add("i." + quote((String) row.get("field")) + " " + row.get("direction") + " nulls " + row.get("nulls"));
        }
        if (withTies) for (Object tie : (List<?>) config.get("tieBreakers")) values.add("i." + quote((String) tie) + " asc nulls last");
        return String.join(", ", values);
    }
    private static String selections(List<ModelTransformPipeline.Field> fields, String alias) {
        return fields.stream().map(field -> alias + "." + quote(field.name())).collect(Collectors.joining(", "));
    }
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> config, String key) {
        return (List<Map<String, Object>>) config.get(key);
    }
    static String quote(String identifier) { return "\"" + identifier + "\""; }
    private static String cte(String stepId) { return quote("dts_step_" + stepId); }
}
