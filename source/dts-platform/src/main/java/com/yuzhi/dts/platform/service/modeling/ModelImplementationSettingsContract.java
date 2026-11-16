package com.yuzhi.dts.platform.service.modeling;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.regex.Pattern;

/** Shared validation of the existing implementation settings, without IO or execution. */
final class ModelImplementationSettingsContract {
    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Pattern PHYSICAL_NAME = Pattern.compile("^[a-z][a-z0-9_]{0,62}$");
    private static final Pattern SOURCE_FIELD = Pattern.compile("^(?:src_([0-9]+)\\.)?[A-Za-z_][A-Za-z0-9_]*$");
    private static final Set<String> CAST_TYPES = Set.of("string", "integer", "bigint", "decimal", "date", "timestamp", "boolean");
    static final Set<String> KEYS = Set.of(
        "casts",
        "fieldExpressions",
        "pipeline",
        "relationshipIntents",
        "deduplicateBy",
        "deduplication",
        "dedupBy",
        "joins",
		"filters",
		"groupBy",
		"aggregations",
        "targetPhysicalName",
        "loadStrategy",
        "partitionFields",
        "retentionDays"
    );
    private static final Set<String> LOAD_STRATEGIES = Set.of("FULL", "INCREMENTAL", "SNAPSHOT");
	private static final Set<String> JOIN_TYPES = Set.of("INNER", "LEFT");
    private static final Set<String> JOIN_KEYS = Set.of("inputIndex", "type", "leftField", "rightField");
	private static final Set<String> FILTER_KEYS = Set.of("field", "operator", "valueType", "value");
	private static final Set<String> FILTER_OPERATORS = Set.of(
		"EQ", "NE", "GT", "GTE", "LT", "LTE", "IN", "NOT_IN", "IS_NULL", "IS_NOT_NULL", "BETWEEN"
	);
	private static final Set<String> FILTER_VALUE_TYPES = Set.of("STRING", "NUMBER", "BOOLEAN", "DATE", "TIMESTAMP");
	private static final Set<String> AGGREGATION_KEYS = Set.of("targetField", "function", "sourceField", "distinct");
	private static final Set<String> AGGREGATION_FUNCTIONS = Set.of("SUM", "COUNT", "MIN", "MAX", "AVG", "COUNT_DISTINCT");

    private ModelImplementationSettingsContract() {}
    static void validate(Map<String, Object> settings) {
        if (!KEYS.containsAll(settings.keySet())) {
            throw new IllegalArgumentException("settings contains an unsupported key");
        }
        ModelRelationshipIntent.read(settings);
        Object casts = settings.get("casts");
        if (casts != null) {
            if (!(casts instanceof Map<?, ?> values)) throw new IllegalArgumentException("casts must be an object");
            for (Map.Entry<?, ?> entry : values.entrySet()) {
                String field = entry.getKey() == null ? null : entry.getKey().toString();
                String type = entry.getValue() == null ? null : entry.getValue().toString().toLowerCase();
                requiredIdentifier(field, "casts field");
                if (!CAST_TYPES.contains(type)) throw new IllegalArgumentException("casts type is not allowed");
            }
        }
        validateIdentifierList(settings.get("deduplicateBy"), "deduplicateBy");
        validateIdentifierList(settings.get("dedupBy"), "dedupBy");
        validateIdentifierList(settings.get("partitionFields"), "partitionFields", true);
        validateJoinShape(settings.get("joins"));
		validateFilterShape(settings.get("filters"));
		validateIdentifierList(settings.get("groupBy"), "groupBy", true);
		validateAggregationShape(settings.get("aggregations"));
		validateAggregationCoverage(settings);
        Object targetPhysicalName = settings.get("targetPhysicalName");
        if (
            targetPhysicalName != null &&
            (!(targetPhysicalName instanceof String name) || !PHYSICAL_NAME.matcher(name).matches())
        ) {
            throw new IllegalArgumentException("targetPhysicalName must use lower-case snake_case");
        }
        Object loadStrategy = settings.get("loadStrategy");
        if (
            loadStrategy != null &&
            (!(loadStrategy instanceof String strategy) || !LOAD_STRATEGIES.contains(strategy))
        ) {
            throw new IllegalArgumentException("loadStrategy is not allowed");
        }
        Object retentionDays = settings.get("retentionDays");
        if (
            retentionDays != null &&
            (!(retentionDays instanceof Number days) ||
                days.longValue() != days.doubleValue() ||
                days.longValue() < 0 ||
                days.longValue() > 36_000)
        ) {
            throw new IllegalArgumentException("retentionDays must be between 0 and 36000");
        }
        ModelTransformPipeline.validateSettings(settings);
        ModelDeduplicationSettings.validate(settings);
        ModelFieldExpressionSupport.validate(settings);
    }

    private static void validateJoinShape(Object value) {
        if (value == null) return;
        if (!(value instanceof List<?> joins)) throw new IllegalArgumentException("joins must be a list");
        for (Object item : joins) {
            if (!(item instanceof Map<?, ?> join) || !JOIN_KEYS.equals(join.keySet())) {
                throw new IllegalArgumentException("each join must contain only inputIndex, type, leftField and rightField");
            }
            Object rawIndex = join.get("inputIndex");
            if (!(rawIndex instanceof Number number) || number.doubleValue() != number.intValue() || number.intValue() < 1) {
                throw new IllegalArgumentException("join inputIndex must be a positive integer");
            }
            String type = requiredText(join.get("type") == null ? null : join.get("type").toString(), "join type").toUpperCase();
            if (!JOIN_TYPES.contains(type)) throw new IllegalArgumentException("join type is not allowed");
            requiredSourceField(join.get("leftField") == null ? null : join.get("leftField").toString(), "join leftField");
            requiredSourceField(join.get("rightField") == null ? null : join.get("rightField").toString(), "join rightField");
        }
    }

	private static void validateFilterShape(Object value) {
		if (value == null) return;
		if (!(value instanceof List<?> filters) || filters.isEmpty()) {
			throw new IllegalArgumentException("filters must be a non-empty list");
		}
		for (Object item : filters) {
			if (!(item instanceof Map<?, ?> filter) || !FILTER_KEYS.equals(filter.keySet())) {
				throw new IllegalArgumentException("each filter must contain only field, operator, valueType and value");
			}
			requiredSourceField(textValue(filter.get("field")), "filter field");
			String operator = requiredText(textValue(filter.get("operator")), "filter operator").toUpperCase();
			if (!FILTER_OPERATORS.contains(operator)) throw new IllegalArgumentException("filter operator is not allowed");
			String valueType = requiredText(textValue(filter.get("valueType")), "filter valueType").toUpperCase();
			if (!FILTER_VALUE_TYPES.contains(valueType)) throw new IllegalArgumentException("filter valueType is not allowed");
			validateFilterValue(operator, valueType, filter.get("value"));
		}
	}

	private static void validateFilterValue(String operator, String valueType, Object value) {
		if ("IS_NULL".equals(operator) || "IS_NOT_NULL".equals(operator)) return;
		if ("IN".equals(operator) || "NOT_IN".equals(operator)) {
			if (!(value instanceof List<?> values) || values.isEmpty()) {
				throw new IllegalArgumentException("filter list value must be non-empty");
			}
			values.forEach(item -> validateFilterScalar(valueType, item));
			return;
		}
		if ("BETWEEN".equals(operator)) {
			if (!(value instanceof List<?> values) || values.size() != 2) {
				throw new IllegalArgumentException("filter BETWEEN value must contain two items");
			}
			values.forEach(item -> validateFilterScalar(valueType, item));
			return;
		}
		if (value instanceof List<?>) throw new IllegalArgumentException("filter scalar value is required");
		validateFilterScalar(valueType, value);
	}

	private static void validateFilterScalar(String valueType, Object value) {
		boolean valid = switch (valueType) {
			case "STRING", "DATE", "TIMESTAMP" -> value instanceof String text && !text.isBlank();
            case "NUMBER" -> value instanceof Number || value instanceof String text &&
                text.length() <= 1024 && text.matches("^[+-]?[0-9]+([.][0-9]+)?$");
			case "BOOLEAN" -> value instanceof Boolean;
			default -> false;
		};
		if (!valid) throw new IllegalArgumentException("filter value does not match valueType");
	}

	private static void validateAggregationShape(Object value) {
		if (value == null) return;
		if (!(value instanceof List<?> aggregations) || aggregations.isEmpty()) {
			throw new IllegalArgumentException("aggregations must be a non-empty list");
		}
		Set<String> targets = new LinkedHashSet<>();
		for (Object item : aggregations) {
			if (!(item instanceof Map<?, ?> aggregation) || !AGGREGATION_KEYS.equals(aggregation.keySet())) {
				throw new IllegalArgumentException(
					"each aggregation must contain only targetField, function, sourceField and distinct"
				);
			}
			String targetField = requiredIdentifier(textValue(aggregation.get("targetField")), "aggregation targetField");
			if (!targets.add(targetField)) throw new IllegalArgumentException("aggregation targetField must be unique");
			String function = requiredText(textValue(aggregation.get("function")), "aggregation function").toUpperCase();
			if (!AGGREGATION_FUNCTIONS.contains(function)) {
				throw new IllegalArgumentException("aggregation function is not allowed");
			}
			requiredSourceField(textValue(aggregation.get("sourceField")), "aggregation sourceField");
			if (!(aggregation.get("distinct") instanceof Boolean distinct)) {
				throw new IllegalArgumentException("aggregation distinct must be boolean");
			}
			if (distinct && !"COUNT".equals(function)) {
				throw new IllegalArgumentException("aggregation distinct is allowed only for COUNT");
			}
		}
	}

	private static void validateAggregationCoverage(Map<String, Object> settings) {
		boolean grouped = settings.containsKey("groupBy");
		boolean aggregated = settings.containsKey("aggregations");
		if (grouped && !aggregated) {
			throw new IllegalArgumentException("groupBy requires aggregations");
		}
		if (aggregated && (settings.containsKey("deduplicateBy") || settings.containsKey("dedupBy"))) {
			throw new IllegalArgumentException("aggregation and deduplication cannot be combined");
		}
		if (!aggregated) return;
		Set<String> groupBy = new LinkedHashSet<>((List<String>) settings.getOrDefault("groupBy", List.of()));
		for (Object item : (List<?>) settings.get("aggregations")) {
			String target = textValue(((Map<?, ?>) item).get("targetField"));
			if (groupBy.contains(target)) {
				throw new IllegalArgumentException("aggregation targetField cannot also be in groupBy");
			}
		}
	}

	private static String textValue(Object value) {
		return value == null ? null : value.toString();
	}

    private static String requiredText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
    private static String requiredIdentifier(String value, String name) {
        String result = requiredText(value, name);
        if (!IDENTIFIER.matcher(result).matches()) throw new IllegalArgumentException(name + " must be a SQL identifier");
        return result;
    }
    private static String requiredSourceField(String value, String name) {
        String result = requiredText(value, name);
        if (!SOURCE_FIELD.matcher(result).matches()) throw new IllegalArgumentException(name + " must be a SQL identifier or a system source alias plus identifier");
        return result;
    }
    private static void validateIdentifierList(Object value, String name) { validateIdentifierList(value, name, false); }
    private static void validateIdentifierList(Object value, String name, boolean allowEmpty) {
        if (value == null) return;
        if (!(value instanceof List<?> values) || (!allowEmpty && values.isEmpty())) throw new IllegalArgumentException(name + " must be a " + (allowEmpty ? "list" : "non-empty list"));
        for (Object item : values) requiredIdentifier(item == null ? null : item.toString(), name);
    }
}
