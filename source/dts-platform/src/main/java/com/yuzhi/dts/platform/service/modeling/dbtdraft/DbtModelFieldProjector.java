package com.yuzhi.dts.platform.service.modeling.dbtdraft;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldRole;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Projects one statically validated dbt schema contract into canonical ModelSpec fields. */
final class DbtModelFieldProjector {

    private DbtModelFieldProjector() {}

    static List<ModelField> project(ObjectMapper objectMapper, String schema, List<ModelField> existingFields) {
        return project(objectMapper, schema, existingFields, false);
    }

    static List<ModelField> project(ObjectMapper objectMapper, String schema, List<ModelField> existingFields, boolean useDesignDisplayNames) {
        JsonNode root;
        try {
            root = objectMapper.readTree(schema);
        } catch (JsonProcessingException exception) {
            throw invalidSchema("dbt 字段契约投影 JSON 格式无效，请重新校验后重试。");
        }
        List<ModelField> fallback = existingFields == null
            ? List.of()
            : existingFields.stream().filter(java.util.Objects::nonNull).toList();
        JsonNode columns = root == null ? null : root.get("columns");
        if (columns == null || !columns.isArray() || columns.isEmpty()) {
            if (!fallback.isEmpty()) {
                return List.copyOf(fallback);
            }
            throw invalidSchema(
                "当前模型未在 schema.yml 声明强制字段契约（config.contract.enforced: true 且含字段 data_type），且「字段」页尚未定义任何字段，请先补充字段后再提交。"
            );
        }

        Map<String, ModelField> existing = new LinkedHashMap<>();
        for (ModelField field : fallback) {
            if (field.name() != null) existing.put(field.name(), field);
        }
        Set<String> normalizedNames = new LinkedHashSet<>();
        List<ModelField> projected = new ArrayList<>();
        for (JsonNode column : columns) {
            String name = requiredText(column, "name");
            String normalizedName = name.toLowerCase(Locale.ROOT);
            if (!normalizedNames.add(normalizedName)) {
                throw invalidSchema("schema.yml 中存在重复的字段契约声明：" + name);
            }
            ModelField previous = existing.get(name);
            String dataType = optionalText(column, "dataType");
            if (dataType == null) dataType = optionalText(column, "data_type");
            if (dataType == null && previous != null && previous.dataType() != null && !previous.dataType().isBlank()) {
                dataType = previous.dataType().trim();
            }
            if (dataType == null) {
                throw invalidSchema("schema.yml 中字段 " + name + " 缺少 data_type 类型声明。");
            }
            String description = optionalText(column, "description");
            String displayName = previous == null ? null : previous.displayName();
            if (description != null && !(useDesignDisplayNames && displayName != null && !displayName.isBlank())) {
                displayName = description;
            }
            FieldRole role = role(column, previous);
            boolean notNull = hasTest(column.get("tests"), "not_null");
            Boolean nullable = notNull ? Boolean.FALSE : previous == null || previous.nullable() == null
                ? Boolean.TRUE
                : previous.nullable();
            projected.add(
                new ModelField(
                    name,
                    displayName == null ? name : displayName,
                    dataType,
                    nullable,
                    previous == null ? null : previous.sourceFieldRef(),
                    role,
                    previous == null ? null : previous.securityLevel(),
                    previous == null ? null : previous.dimensionAttributeCode(),
                    previous != null && Boolean.TRUE.equals(previous.redundant()),
                    previous == null ? null : previous.redundancySourceRef()
                )
            );
        }
        return List.copyOf(projected);
    }

    /**
     * Visual summary aggregates are measures even when the authoring snapshot still carries an older
     * role. KEY/TIME roles are kept so the grain contract stays consistent.
     */
    static List<ModelField> withAggregateMeasures(List<ModelField> fields, ModelType modelType, Map<String, Object> settings) {
        if (modelType != ModelType.SUMMARY || settings == null || !(settings.get("aggregations") instanceof List<?> aggregations)) {
            return fields;
        }
        Set<String> targets = new LinkedHashSet<>();
        for (Object aggregation : aggregations) {
            if (aggregation instanceof Map<?, ?> item && item.get("targetField") instanceof String target && !target.isBlank()) {
                targets.add(target.trim());
            }
        }
        if (targets.isEmpty()) return fields;
        return fields
            .stream()
            .map(field ->
                field != null && targets.contains(field.name()) && (field.role() == null || field.role() == FieldRole.ATTRIBUTE)
                    ? new ModelField(
                        field.name(),
                        field.displayName(),
                        field.dataType(),
                        field.nullable(),
                        field.sourceFieldRef(),
                        FieldRole.MEASURE,
                        field.securityLevel(),
                        field.dimensionAttributeCode(),
                        field.redundant(),
                        field.redundancySourceRef()
                    )
                    : field
            )
            .toList();
    }

    private static FieldRole role(JsonNode column, ModelField previous) {
        String value = optionalText(column, "role");
        if (value == null) return previous == null || previous.role() == null ? FieldRole.ATTRIBUTE : previous.role();
        try {
            return FieldRole.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw invalidSchema("schema.yml 中包含不支持的字段角色：" + value);
        }
    }

    private static boolean hasTest(JsonNode tests, String expected) {
        if (tests == null || !tests.isArray()) return false;
        String prefix = expected.toLowerCase(Locale.ROOT) + "_";
        for (JsonNode test : tests) {
            if (!test.isTextual()) continue;
            String normalized = test.asText().trim().toLowerCase(Locale.ROOT);
            if (normalized.equals(expected.toLowerCase(Locale.ROOT)) || normalized.startsWith(prefix)) return true;
        }
        return false;
    }

    private static String requiredText(JsonNode node, String field) {
        String value = optionalText(node, field);
        if (value == null) throw invalidSchema("schema.yml 中字段声明缺少必填属性：" + field);
        return value;
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) return null;
        return value.asText().trim();
    }

    private static DbtImplementationDraftContract.DraftException invalidSchema(String message) {
        return DbtImplementationDraftContract.unprocessable("DBT_DRAFT_SCHEMA_INVALID", message);
    }
}
