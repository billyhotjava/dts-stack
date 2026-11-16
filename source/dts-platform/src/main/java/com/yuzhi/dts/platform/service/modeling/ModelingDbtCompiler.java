package com.yuzhi.dts.platform.service.modeling;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Deterministic compiler from the modeling contract to dbt project artifacts. */
public final class ModelingDbtCompiler {

    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Pattern SOURCE_FIELD = Pattern.compile("^src_[0-9]+\\.[A-Za-z_][A-Za-z0-9_]*$");
    private static final Map<String, String> POSTGRES_CAST_TYPES = Map.of(
        "string",
        "text",
        "integer",
        "integer",
        "bigint",
        "bigint",
        "decimal",
        "numeric",
        "date",
        "date",
        "timestamp",
        "timestamp",
        "boolean",
        "boolean"
    );
    private ModelingDbtCompiler() {}

    public record CompiledArtifacts(String outputDirectory, Map<String, String> files) {}

    public static final class CompileException extends IllegalArgumentException {

        public CompileException(String message) {
            super(message);
        }
    }

    public static CompiledArtifacts compile(ModelingCompilerContract.CompilerModel model) {
        validate(model);
        String name = model.name().trim();
        String layer = model.layer().name().toLowerCase();
        String outputDirectory = "models/" + layer + "/" + name + "/v" + model.revision();
        List<String> columns = selectedColumns(model);
        String sql = renderSql(model, columns);
        String schema = renderSchema(model, columns);
        String tests = renderTests(model);
        String docs = renderDocs(model, columns);
        return new CompiledArtifacts(
            outputDirectory,
            Map.of(
                name + ".sql", sql,
                name + ".yml", schema,
                name + ".tests.yml", tests,
                name + ".md", docs
            )
        );
    }

    /**
     * Compiles the ordinary designer mode through a system-managed ephemeral STG node. The
     * projection is revision-bound, so changing an implementation input cannot silently replay
     * an older set of mappings or settings.
     */
    public static CompiledArtifacts compile(ModelSpecCompilerProjection.ImplementationProjection projection) {
        if (projection == null) throw new CompileException("MODEL_IMPLEMENTATION_REQUIRED");
        ModelingCompilerContract.CompilerModel model = projection.model();
        validate(model, projection.inputMode() != ModelLifecycleContract.InputMode.GENERATED);
        if (model.implementationMode() != ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED) {
            throw new CompileException("DBT_MANAGED_ARTIFACT_REQUIRED");
        }
        String name = implementationResourceName(projection.dbtUniqueId());
        String layer = model.layer().name().toLowerCase();
        String outputDirectory = "models/" + layer + "/" + name + "/v" + model.revision() + "/i" + projection.implementationRevision();
        List<String> columns = selectedColumns(model);
        validateGrainKeyContract(
            projection,
            projection.typedFields().stream().map(ModelSpecCompilerProjection.CompilerField::name).collect(Collectors.toSet())
        );
        Map<String, ValidatedField> fieldTypes =
            validateTypedFields(projection, columns);
        ModelImplementationExecutionPlanner.ExecutionPlan executionPlan =
            validateImplementationProjection(projection);
        String stgName = "stg_" + name;
        Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put(stgName + ".sql", ModelImplementationSqlRenderer.renderEphemeralStg(projection, columns));
        files.put(name + ".sql", renderModelSql(projection, columns, fieldTypes, stgName, executionPlan));
        files.put(name + ".yml", renderSchema(model, columns, fieldTypes, name, true, projection));
        return new CompiledArtifacts(outputDirectory, Map.copyOf(files));
    }

    private static void validate(ModelingCompilerContract.CompilerModel model) {
        validate(model, true);
    }

    private static void validate(ModelingCompilerContract.CompilerModel model, boolean sourceRequired) {
        if (model == null) throw new CompileException("MODEL_REQUIRED");
        if (isBlank(model.name())) throw new CompileException("MODEL_NAME_REQUIRED");
        if (model.revision() < 1) throw new CompileException("REVISION_INVALID");
        if (model.grain() == null || isBlank(model.grain().statement()) || model.grain().keys() == null ||
            (model.modelType() == ModelingCompilerContract.ModelType.DIMENSION && model.grain().keys().stream().noneMatch(ModelingDbtCompiler::notBlank))) {
            throw new CompileException("GRAIN_REQUIRED");
        }
        if (model.grain().keys().stream().anyMatch(key -> !identifier(key)) || hasDuplicates(model.grain().keys())) {
            throw new CompileException("MODEL_IMPLEMENTATION_GRAIN_KEY_INVALID");
        }
        if (sourceRequired && (model.sourceRefs() == null || model.sourceRefs().isEmpty())) throw new CompileException("SOURCE_REQUIRED");
        if (model.sourceRefs() == null) return;
        for (ModelingCompilerContract.SourceRef source : model.sourceRefs()) {
            if (source == null || isBlank(source.ref()) || source.layer() == null) throw new CompileException("SOURCE_REFERENCE_INVALID");
            if (model.layer() != ModelingCompilerContract.Layer.ODS && source.layer().ordinal() > model.layer().ordinal()) {
                throw new CompileException("SOURCE_LAYER_INVALID");
            }
        }
    }

    private static List<String> selectedColumns(ModelingCompilerContract.CompilerModel model) {
        Set<String> columns = new LinkedHashSet<>();
        addNonBlank(columns, model.grain().keys());
        if (model.standardBindings() != null) {
            addNonBlank(columns, model.standardBindings().stream().filter(Objects::nonNull).map(ModelingCompilerContract.StandardBinding::fieldName).toList());
        }
        addNonBlank(columns, model.dimensions());
        addNonBlank(columns, model.metrics());
        return List.copyOf(columns);
    }

    private static String renderSql(ModelingCompilerContract.CompilerModel model, List<String> columns) {
        String sources = model.sourceRefs().stream().map(ModelingDbtCompiler::renderSource).collect(Collectors.joining("\n"));
        String select = columns.stream().map(column -> "    " + column).collect(Collectors.joining(",\n"));
        String from = model.sourceRefs().get(0).kind().equalsIgnoreCase("DBT_MODEL")
            ? "from {{ ref('" + model.sourceRefs().get(0).ref() + "') }}"
            : "from {{ source('" + sourceNamespace(model.sourceRefs().get(0)) + "', '" + sourceName(model.sourceRefs().get(0)) + "') }}";
        return "-- generated by DTS modeling compiler, revision " + model.revision() + "\n" + sources + "\nselect\n" + select + "\n" + from + "\n";
    }

    private static String renderModelSql(
        ModelSpecCompilerProjection.ImplementationProjection projection,
        List<String> columns,
        Map<String, ValidatedField> fieldTypes,
        String stgName,
        ModelImplementationExecutionPlanner.ExecutionPlan executionPlan
    ) {
        ModelingCompilerContract.CompilerModel model = projection.model();
        String select = columns
            .stream()
            .map(column ->
                "    " +
                ModelImplementationSqlRenderer.castToPostgresType(column, fieldTypes.get(column).type().postgresType()) +
                " as " +
                column
            )
            .collect(Collectors.joining(",\n"));
        String uniqueKey = executionPlan.uniqueKey()
            .stream()
            .map(value -> "'" + jinjaString(value) + "'")
            .collect(Collectors.joining(",", "[", "]"));
        StringBuilder config = new StringBuilder("{{ config(materialized='")
            .append(ModelSchemaOnlySupport.isSchemaOnly(projection.inputMode(), projection.inputs()) ? "dts_schema_only" : executionPlan.effectiveMaterialization())
            .append("', alias='")
            .append(jinjaString(executionPlan.targetIdentifier()))
            .append("'");
        if (ModelSchemaOnlySupport.isSchemaOnly(projection.inputMode(), projection.inputs())) {
            config.append(ModelSchemaOnlySupport.columnConfig(projection));
        }
        if ("incremental".equals(executionPlan.effectiveMaterialization())) {
            config.append(", unique_key=").append(uniqueKey);
        }
        config.append(", meta={")
            .append("'tenantId':'").append(jinjaString(projection.tenantId())).append("',")
            .append("'planId':'").append(jinjaString(projection.planId())).append("',")
            .append("'modelSpecId':'").append(model.id()).append("',")
            .append("'revision':").append(model.revision()).append(",")
            .append("'modelRevision':").append(model.revision()).append(",")
            .append("'modelChecksum':'").append(projection.modelChecksum()).append("',")
            .append("'implementationRevision':").append(projection.implementationRevision()).append(",")
            .append("'implementationChecksum':'").append(projection.implementationChecksum()).append("',")
            .append("'layer':'").append(model.layer().name()).append("',")
            .append("'targetIdentifier':'").append(jinjaString(executionPlan.targetIdentifier())).append("',")
            .append("'loadStrategy':'")
            .append(jinjaString(text(projection.settings().get("loadStrategy")).toUpperCase()))
            .append("'");
		if (projection.dependencyChecksum() != null) {
			config.append(",'dependencyChecksum':'").append(projection.dependencyChecksum()).append("'");
		}
        Object retentionDays = projection.settings().get("retentionDays");
        if (retentionDays instanceof Number days) config.append(",'retentionDays':").append(days.longValue());
        config.append("}) }}\n");
        return config + "-- generated by DTS modeling compiler, revision " + model.revision() + "\nselect\n"
            + select + "\nfrom {{ ref('" + stgName + "') }}\n";
    }

    private static String text(Object value) { return value == null ? "" : value.toString().trim(); }

    private static String jinjaString(String value) {
        return value.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static Map<String, ValidatedField> validateTypedFields(
        ModelSpecCompilerProjection.ImplementationProjection projection,
        List<String> columns
    ) {
        if (
            projection.typedFields() == null ||
            projection.typedFields().isEmpty()
        ) {
            throw new CompileException(
                "MODEL_IMPLEMENTATION_FIELD_TYPE_REQUIRED"
            );
        }
        Map<String, ValidatedField> fields =
            new java.util.LinkedHashMap<>();
        for (
            ModelSpecCompilerProjection.CompilerField field
            : projection.typedFields()
        ) {
            if (field == null || !identifier(field.name())) {
                throw new CompileException(
                    "MODEL_IMPLEMENTATION_FIELD_TYPE_COVERAGE_INVALID"
                );
            }
            ModelFieldPhysicalTypeContract.TypeDescriptor type;
            try {
                type = ModelFieldPhysicalTypeContract.requireSupported(
                    field.dataType()
                );
            } catch (IllegalArgumentException unsupported) {
                throw new CompileException(
                    "MODEL_IMPLEMENTATION_FIELD_TYPE_UNSUPPORTED"
                );
            }
            if (
                fields.putIfAbsent(
                    field.name(),
                    new ValidatedField(field, type)
                ) !=
                null
            ) {
                throw new CompileException(
                    "MODEL_IMPLEMENTATION_FIELD_TYPE_COVERAGE_INVALID"
                );
            }
        }
        if (
            fields.size() != columns.size() ||
            !fields.keySet().containsAll(columns)
        ) {
            throw new CompileException(
                "MODEL_IMPLEMENTATION_FIELD_TYPE_COVERAGE_INVALID"
            );
        }
        return Map.copyOf(fields);
    }

    private static ModelImplementationExecutionPlanner.ExecutionPlan validateImplementationProjection(
        ModelSpecCompilerProjection.ImplementationProjection projection
    ) {
        ModelImplementationExecutionPlanner.ValidationResult execution =
            ModelImplementationExecutionPlanner.plan(
                projection.keyFields(),
                projection.settings(),
                projection.materialization(),
                projection.dbtUniqueId(),
                ModelImplementationExecutionPlanner.DEFAULT_ADAPTER
            );
        if (!execution.valid()) throw new CompileException(execution.code());
        for (ModelLifecycleContract.FieldMapping mapping : projection.fieldMappings()) {
            if (
                mapping == null ||
                !(identifier(mapping.sourceField()) || SOURCE_FIELD.matcher(mapping.sourceField()).matches()) ||
                !identifier(mapping.targetField())
            ) {
                throw new CompileException("IMPLEMENTATION_MAPPING_INVALID");
            }
        }
        Object casts = projection.settings().get("casts");
        if (casts != null) {
            if (!(casts instanceof Map<?, ?> values)) throw new CompileException("IMPLEMENTATION_CAST_INVALID");
            for (Map.Entry<?, ?> entry : values.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || !identifier(entry.getKey().toString()) || !POSTGRES_CAST_TYPES.containsKey(entry.getValue().toString().toLowerCase())) {
                    throw new CompileException("IMPLEMENTATION_CAST_INVALID");
                }
            }
        }
        validateIdentifierSetting(projection.settings(), "deduplicateBy");
        validateIdentifierSetting(projection.settings(), "dedupBy");
        return execution.executionPlan();
    }

    private static void validateGrainKeyContract(
        ModelSpecCompilerProjection.ImplementationProjection projection,
        Set<String> fieldNames
    ) {
        List<String> grainKeys = projection.model().grain().keys();
        List<String> keyFields = projection.keyFields();
        if (grainKeys.stream().anyMatch(key -> !identifier(key)) || hasDuplicates(grainKeys)) {
            throw new CompileException("MODEL_IMPLEMENTATION_GRAIN_KEY_INVALID");
        }
        if (keyFields.stream().anyMatch(key -> !identifier(key)) || hasDuplicates(keyFields)) {
            throw new CompileException("MODEL_IMPLEMENTATION_KEY_FIELD_INVALID");
        }
        if (!fieldNames.containsAll(grainKeys) || !fieldNames.containsAll(keyFields)) {
            throw new CompileException("MODEL_IMPLEMENTATION_KEY_FIELD_UNKNOWN");
        }
        if (!new LinkedHashSet<>(grainKeys).equals(new LinkedHashSet<>(keyFields))) {
            throw new CompileException("MODEL_IMPLEMENTATION_GRAIN_KEY_MISMATCH");
        }
    }

    private static void validateIdentifierSetting(Map<String, Object> settings, String key) {
        Object value = settings.get(key);
        if (value == null) return;
        if (!(value instanceof List<?> values) || values.isEmpty() || values.stream().anyMatch(item -> item == null || !identifier(item.toString()))) {
            throw new CompileException("IMPLEMENTATION_SETTING_INVALID");
        }
    }

    private static boolean identifier(String value) {
        return value != null && IDENTIFIER.matcher(value).matches();
    }

    private static String implementationResourceName(String dbtUniqueId) {
        String[] parts = dbtUniqueId == null ? new String[0] : dbtUniqueId.trim().split("\\.", -1);
        if (parts.length != 3 || !"model".equals(parts[0]) || !identifier(parts[1]) || !identifier(parts[2])) {
            throw new CompileException("IMPLEMENTATION_DBT_UNIQUE_ID_INVALID");
        }
        return parts[2];
    }

    private static String renderSource(ModelingCompilerContract.SourceRef source) {
        if (source.kind().equalsIgnoreCase("DBT_MODEL")) return "-- source: ref(" + source.ref() + ")";
        return "-- source: " + source.ref();
    }

    private static String renderSchema(ModelingCompilerContract.CompilerModel model, List<String> columns) {
        return renderSchema(model, columns, model.name());
    }

    private static String renderSchema(ModelingCompilerContract.CompilerModel model, List<String> columns, String resourceName) {
        return renderSchema(model, columns, resourceName, false);
    }

    private static String renderRunnableSchema(
        ModelingCompilerContract.CompilerModel model,
        List<String> columns,
        Map<String, ValidatedField> fieldTypes,
        String resourceName
    ) {
        return renderSchema(
            model,
            columns,
            fieldTypes,
            resourceName,
            true
        );
    }

    private static String renderSchema(
        ModelingCompilerContract.CompilerModel model,
        List<String> columns,
        String resourceName,
        boolean includeModelTests
    ) {
        return renderSchema(
            model,
            columns,
            Map.of(),
            resourceName,
            includeModelTests
        );
    }

    private static String renderSchema(
        ModelingCompilerContract.CompilerModel model,
        List<String> columns,
        Map<String, ValidatedField> fieldTypes,
        String resourceName,
        boolean includeModelTests
    ) {
        return renderSchema(model,columns,fieldTypes,resourceName,includeModelTests,null);
    }

    private static String renderSchema(
        ModelingCompilerContract.CompilerModel model,List<String> columns,Map<String,ValidatedField> fieldTypes,
        String resourceName,boolean includeModelTests,ModelSpecCompilerProjection.ImplementationProjection projection
    ) {
        var relationships=projection==null ? List.<ModelRelationshipIntent.Intent>of() : ModelRelationshipIntent.read(projection.settings());
        StringBuilder yaml = new StringBuilder("version: 2\nmodels:\n  - name: ")
            .append(resourceName)
            .append("\n    description: \"")
            .append(escape(model.grain().statement()))
            .append("\"\n");
        if (includeModelTests) {
            yaml.append("    config:\n      contract:\n        enforced: true\n");
            appendUniqueTest(yaml, model.grain().keys());
        }
        yaml.append("    columns:\n");
        for (String column : columns) {
            // Generated contracts have no field-level business description.  A placeholder here
            // is later projected back into the ModelSpec and would overwrite an authored display name.
            yaml.append("      - name: ").append(column).append("\n");
            String standard = model.standardBindings() == null
                ? null
                : model.standardBindings().stream()
                    .filter(binding -> binding != null && column.equals(binding.fieldName()))
                    .map(ModelingCompilerContract.StandardBinding::standardElementId)
                    .filter(ModelingDbtCompiler::notBlank)
                    .findFirst()
                    .orElse(null);
            ValidatedField fieldType =
                fieldTypes.get(column);
            if (fieldType != null) {
                yaml.append("        data_type: ").append(fieldType.type().postgresType()).append("\n");
            }
            if (fieldType != null || standard != null) {
                yaml.append("        meta:\n");
                if (fieldType != null) {
                    yaml
                        .append("          dts_logical_data_type: \"")
                        .append(escape(fieldType.type().logicalType()))
                        .append("\"\n")
                        .append("          dts_expected_physical_type: \"")
                        .append(escape(fieldType.type().postgresType()))
                        .append("\"\n")
                        .append("          dts_nullable: ")
                        .append(fieldType.field().nullable())
                        .append("\n");
                }
                if (standard != null) {
                    yaml.append("          dts_standard_element_id: \"").append(escape(standard)).append("\"\n");
                }
            }
            yaml.append(ModelRelationshipIntent.columnTests(relationships,projection==null ? List.of() : projection.inputs(),column,
                model.grain().keys().stream().anyMatch(key -> column.equals(key))));
        }
        return yaml.toString();
    }

    private static String renderTests(ModelingCompilerContract.CompilerModel model) {
        return renderTests(model, model.name());
    }

    private static String renderTests(ModelingCompilerContract.CompilerModel model, String resourceName) {
        List<String> keys = model.grain().keys().stream().filter(ModelingDbtCompiler::notBlank).toList();
        if (keys.isEmpty()) return "version: 2\nmodels: []\n";
        StringBuilder yaml = new StringBuilder("version: 2\nmodels:\n  - name: ").append(resourceName).append("\n");
        appendUniqueTest(yaml, keys);
        yaml.append("    columns:\n");
        for (String key : keys) {
            yaml.append("      - name: ").append(key).append("\n        tests:\n          - not_null\n");
        }
        return yaml.toString();
    }

    private static void appendUniqueTest(StringBuilder yaml, List<String> keys) {
        if (keys.isEmpty()) return;
        yaml.append("    tests:\n");
        if (keys.size() == 1) {
            yaml.append("      - unique:\n          column_name: ").append(keys.get(0)).append("\n");
            return;
        }
        yaml.append("      - dts_unique_combination:\n          combination_of_columns:\n");
        for (String key : keys) yaml.append("            - ").append(key).append("\n");
    }

    private static String renderDocs(ModelingCompilerContract.CompilerModel model, List<String> columns) {
        return "# " + model.name() + "\n\n- 分层：" + model.layer() + "\n- 模型类型：" + model.modelType() + "\n- 业务粒度：" + model.grain().statement() + "\n- 字段：" + String.join(", ", columns) + "\n";
    }

    private static String sourceNamespace(ModelingCompilerContract.SourceRef source) {
        String ref = source.ref();
        int separator = ref.indexOf('.');
        return separator > 0 ? ref.substring(0, separator) : "ods";
    }

    private static String sourceName(ModelingCompilerContract.SourceRef source) {
        String ref = source.ref();
        int separator = ref.indexOf('.');
        return separator > 0 ? ref.substring(separator + 1) : ref;
    }

    private static void addNonBlank(Set<String> target, List<String> values) {
        if (values != null) values.stream().filter(ModelingDbtCompiler::notBlank).map(String::trim).forEach(target::add);
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static boolean notBlank(String value) {
        return !isBlank(value);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean hasDuplicates(List<String> values) {
        return new LinkedHashSet<>(values).size() != values.size();
    }

    private record ValidatedField(
        ModelSpecCompilerProjection.CompilerField field,
        ModelFieldPhysicalTypeContract.TypeDescriptor type
    ) {}
}
