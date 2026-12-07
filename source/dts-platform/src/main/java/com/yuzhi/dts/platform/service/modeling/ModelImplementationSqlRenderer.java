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

import com.yuzhi.dts.platform.service.modeling.ModelingDbtCompiler.CompileException;

/** SQL rendering inside the canonical compiler; no separate parser, state or executor. */
final class ModelImplementationSqlRenderer {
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
	private static final Set<String> JOIN_TYPES = Set.of("INNER", "LEFT");
	private static final Set<String> FILTER_OPERATORS = Set.of(
		"EQ", "NE", "GT", "GTE", "LT", "LTE", "IN", "NOT_IN", "IS_NULL", "IS_NOT_NULL", "BETWEEN"
	);
	private static final Set<String> FILTER_VALUE_TYPES = Set.of("STRING", "NUMBER", "BOOLEAN", "DATE", "TIMESTAMP");
	private static final Set<String> AGGREGATION_FUNCTIONS = Set.of("SUM", "COUNT", "MIN", "MAX", "AVG", "COUNT_DISTINCT");
    private static final Set<String> DATE_DIMENSION_CONFIG_KEYS = Set.of("start", "end", "startYear", "endYear");
    private static final long DATE_DIMENSION_MAX_DAYS = 73_200;
    private static final Map<String, String> DATE_DIMENSION_EXPRESSIONS = Map.of(
        "date_key",
        "to_char(day_value, 'YYYYMMDD')::integer",
        "full_date",
        "day_value::date",
        "year_no",
        "extract(year from day_value)::integer",
        "quarter_no",
        "extract(quarter from day_value)::integer",
        "month_no",
        "extract(month from day_value)::integer",
        "iso_week_no",
        "extract(week from day_value)::integer",
        "is_workday",
        "extract(isodow from day_value)::integer between 1 and 5"
    );

    private ModelImplementationSqlRenderer() {}
    static String renderEphemeralStg(ModelSpecCompilerProjection.ImplementationProjection projection, List<String> columns) {
        if (projection.settings().containsKey("pipeline")) {
            Object rawPipeline = projection.settings().get("pipeline");
            boolean sourceFreeOrchestration =
                ModelImplementationInputPolicy.isPipelineOrchestration(projection.inputMode(), projection.inputs()) &&
                ModelTransformPipeline.isOrchestrationPipeline(rawPipeline);
            if ((projection.inputMode() == ModelLifecycleContract.InputMode.GENERATED && !sourceFreeOrchestration) ||
                ModelSchemaOnlySupport.isSchemaOnly(projection.inputMode(), projection.inputs()) || !projection.fieldMappings().isEmpty()) {
                throw ModelTransformPipeline.error("INPUT_CONFIGURATION", "pipeline");
            }
            ModelTransformPipeline.validateSettings(projection.settings());
            return ModelTransformPipelineSqlRenderer.render(projection, columns);
        }
        ModelFieldExpressionSupport.validate(projection.settings());
        if (projection.settings().containsKey("fieldExpressions") && projection.inputMode() == ModelLifecycleContract.InputMode.GENERATED) {
            throw new CompileException("IMPLEMENTATION_FIELD_EXPRESSION_GENERATED_UNSUPPORTED");
        }
        if (ModelSchemaOnlySupport.isSchemaOnly(projection.inputMode(), projection.inputs())) {
            return "{{ config(materialized='ephemeral') }}\nselect " + projection.typedFields().stream()
                .map(field -> "cast(null as " + ModelFieldPhysicalTypeContract.requireSupported(field.dataType()).postgresType() + ") as " + field.name())
                .collect(Collectors.joining(", ")) + " where false\n";
        }
        ModelingCompilerContract.CompilerModel model = projection.model();
        Map<String, String> mappings = mappingsByTarget(projection.fieldMappings());
        if (model.sourceRefs() != null && model.sourceRefs().size() > 1) {
            validateMultiSourceMappings(columns, mappings);
        }
        Map<String, String> casts = casts(projection.settings());
		List<ModelingCompilerContract.SourceRef> sources = projection.inputMode() == ModelLifecycleContract.InputMode.GENERATED
			? List.of()
			: requireImplementationSources(model);
		Map<String, AggregationSpec> aggregations = aggregations(
			projection.settings(),
			columns,
			mappings,
			sources.size()
		);
        Map<String, Object> expressions = ModelFieldExpressionSupport.expressions(projection.settings());
        if (ModelFieldExpressionSupport.unknownTarget(projection.settings(), columns) != null) {
            throw new CompileException("IMPLEMENTATION_FIELD_EXPRESSION_TARGET_UNKNOWN");
        }
        Map<String, String> fieldTypes = new java.util.HashMap<>();
        projection.typedFields().forEach(field -> fieldTypes.put(field.name(), field.dataType()));
        var dateTypeIssue = ModelDateTextParser.targetIssue(expressions, fieldTypes, projection.settings().get("casts"), projection.fieldMappings());
        if (dateTypeIssue != null) throw new CompileException(dateTypeIssue.code() + ":" + dateTypeIssue.targetField());
        var timestampTypeIssue = ModelTimestampTextParser.targetIssue(expressions, fieldTypes, projection.settings().get("casts"), projection.fieldMappings());
        if (timestampTypeIssue != null) throw new CompileException(timestampTypeIssue.code() + ":" + timestampTypeIssue.targetField());
        var decimalTypeIssue = ModelDecimalTextParser.targetIssue(expressions, fieldTypes, projection.settings().get("casts"), projection.fieldMappings());
        if (decimalTypeIssue != null) throw new CompileException(decimalTypeIssue.code() + ":" + decimalTypeIssue.targetField());
        var referenceTypeIssue = ModelReferenceCodeMapping.targetIssue(expressions, fieldTypes, projection.settings().get("casts"), projection.fieldMappings());
        if (referenceTypeIssue != null) throw new CompileException(referenceTypeIssue.code() + ":" + referenceTypeIssue.targetField());
        String select = columns
			.stream()
			.map(column -> expressions.containsKey(column)
                ? renderCleanedColumn(column, expressions.get(column), mappings, casts, sources.size(), fieldTypes.get(column))
                : renderProjectedColumn(column, mappings, casts, aggregations))
			.collect(Collectors.joining(",\n"));
        StringBuilder sql = new StringBuilder("{{ config(materialized='ephemeral') }}\nwith ");
        if (projection.inputMode() == ModelLifecycleContract.InputMode.GENERATED) {
			if (!aggregations.isEmpty() || projection.settings().containsKey("filters")) {
				throw new CompileException("GENERATED_TRANSFORM_SETTING_NOT_ALLOWED");
			}
            sql.append(renderDateDimensionInput(projection, columns))
                .append(",\ntransformed as (\n    select\n")
                .append(select)
                .append("\n    from generated_input");
        } else {
            for (int index = 0; index < sources.size(); index++) {
                if (index > 0) sql.append(",\n");
                sql.append("source_").append(index).append(" as (\n    select *\n    ")
                    .append(sourceFrom(sources.get(index))).append("\n)");
            }
            sql.append(",\ntransformed as (\n    select\n").append(select).append("\n    from source_0 src_0");
            for (JoinSpec join : joins(projection.settings(), sources.size())) {
                sql.append("\n    ").append(join.sqlType()).append(" source_").append(join.inputIndex())
                    .append(" src_").append(join.inputIndex()).append(" on ")
                    .append(join.leftField()).append(" = ").append(join.rightField());
            }
			List<String> filters = filters(projection.settings(), mappings, sources.size());
			if (!filters.isEmpty()) {
				sql.append("\n    where ").append(String.join("\n      and ", filters));
			}
			if (!aggregations.isEmpty()) {
				List<String> groupBy = groupByExpressions(projection.settings(), columns, mappings, casts);
				if (!groupBy.isEmpty()) sql.append("\n    group by ").append(String.join(", ", groupBy));
			}
        }
        sql.append("\n)");
        List<String> dedupBy = settingValues(projection.settings(), "deduplicateBy");
        if (dedupBy.isEmpty()) dedupBy = settingValues(projection.settings(), "dedupBy");
        if (dedupBy.isEmpty()) {
            return sql.append("\nselect\n").append(columns.stream().map(column -> "    " + column).collect(Collectors.joining(",\n"))).append("\nfrom transformed\n").toString();
        }
        String partition = String.join(", ", dedupBy);
        String order = ModelDeduplicationSettings.orderSql(projection.settings(), columns);
        String rankedInput="transformed";
        if(order!=null) {
            var tuple=ModelDeduplicationSettings.orderedTuple(dedupBy,(Map<?,?>)projection.settings().get("deduplication"));
            sql.append(",\n__dts_order_checked as (\n").append(ModelDeduplicationSettings.uniqueOrderInput(
                "transformed",columns,tuple,"DEDUP")).append("\n)");
            rankedInput="__dts_order_checked";
        }
        return sql.append(",\nranked as (\n    select transformed.*, row_number() over (partition by ")
            .append(partition).append(" order by ").append(order == null ? partition : order)
            .append(") as __dts_row_number\n    from ").append(rankedInput)
            .append("transformed".equals(rankedInput)?"\n)\nselect\n":" transformed\n)\nselect\n")
            .append(columns.stream().map(column -> "    " + column).collect(Collectors.joining(",\n")))
            .append("\nfrom ranked\nwhere __dts_row_number = 1\n").toString();
    }

    private static String renderDateDimensionInput(
        ModelSpecCompilerProjection.ImplementationProjection projection,
        List<String> columns
    ) {
        if (
            projection.inputs().size() != 1 ||
            !(projection.inputs().get(0) instanceof ModelLifecycleContract.GeneratedInput input) ||
            !ModelImplementationInputPolicy.DATE_DIMENSION_GENERATOR.equals(input.generatorType())
        ) {
            throw new CompileException("DATE_DIMENSION_INPUT_INVALID");
        }
        if (!projection.fieldMappings().isEmpty()) {
            throw new CompileException("DATE_DIMENSION_MAPPING_NOT_ALLOWED");
        }
        if (!DATE_DIMENSION_EXPRESSIONS.keySet().containsAll(columns)) {
            throw new CompileException("DATE_DIMENSION_FIELD_UNSUPPORTED");
        }
        DateRange range = dateDimensionRange(input.config());
        String generatedColumns = columns
            .stream()
            .map(column -> "        " + DATE_DIMENSION_EXPRESSIONS.get(column) + " as " + column)
            .collect(Collectors.joining(",\n"));
        return "generated_input as (\n    select\n" +
            generatedColumns +
            "\n    from generate_series(\n        " +
            range.startExpression() +
            ",\n        " +
            range.endExpression() +
            ",\n        interval '1 day'\n    ) as calendar(day_value)\n)";
    }

    private static DateRange dateDimensionRange(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        if (!DATE_DIMENSION_CONFIG_KEYS.containsAll(values.keySet())) {
            throw new CompileException("DATE_DIMENSION_CONFIG_INVALID");
        }
        LocalDate startDate = configuredDate(values, "start");
        LocalDate endDate = configuredDate(values, "end");
        Integer startYear = configuredYear(values, "startYear");
        Integer endYear = configuredYear(values, "endYear");
        if ((startDate != null && startYear != null) || (endDate != null && endYear != null)) {
            throw new CompileException("DATE_DIMENSION_CONFIG_INVALID");
        }
        if (startDate == null && startYear != null) startDate = LocalDate.of(startYear, 1, 1);
        if (endDate == null && endYear != null) endDate = LocalDate.of(endYear, 12, 31);
        if (startDate != null && endDate == null) {
            if (startDate.getYear() == 9999) throw new CompileException("DATE_DIMENSION_CONFIG_INVALID");
            endDate = LocalDate.of(startDate.getYear() + 1, 12, 31);
        }
        if (startDate != null && endDate != null) {
            long days = ChronoUnit.DAYS.between(startDate, endDate);
            if (days < 0 || days > DATE_DIMENSION_MAX_DAYS) {
                throw new CompileException("DATE_DIMENSION_CONFIG_INVALID");
            }
        }
        String startExpression = startDate == null
            ? "date_trunc('year', current_date)::date"
            : "date '" + startDate + "'";
        String endExpression = endDate == null
            ? "(date_trunc('year', current_date) + interval '2 years - 1 day')::date"
            : "date '" + endDate + "'";
        return new DateRange(startExpression, endExpression);
    }

    private static LocalDate configuredDate(Map<String, Object> config, String key) {
        Object value = config.get(key);
        if (value == null) return null;
        if (!(value instanceof String text) || !text.matches("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")) {
            throw new CompileException("DATE_DIMENSION_CONFIG_INVALID");
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeException invalid) {
            throw new CompileException("DATE_DIMENSION_CONFIG_INVALID");
        }
    }

    private static Integer configuredYear(Map<String, Object> config, String key) {
        Object value = config.get(key);
        if (value == null) return null;
        if (!(value instanceof Number number)) throw new CompileException("DATE_DIMENSION_CONFIG_INVALID");
        int year = number.intValue();
        if (number.doubleValue() != year || year < 1 || year > 9999) {
            throw new CompileException("DATE_DIMENSION_CONFIG_INVALID");
        }
        return year;
    }

    private record DateRange(String startExpression, String endExpression) {}

    static String sourceFrom(ModelingCompilerContract.SourceRef source) {
        return source.kind().equalsIgnoreCase("DBT_MODEL")
            ? "from {{ ref('" + source.ref() + "') }}"
            : "from {{ source('" + sourceNamespace(source) + "', '" + sourceName(source) + "') }}";
    }

    private static List<ModelingCompilerContract.SourceRef> requireImplementationSources(ModelingCompilerContract.CompilerModel model) {
        if (model.sourceRefs() == null || model.sourceRefs().isEmpty()) throw new CompileException("SOURCE_REQUIRED");
        return model.sourceRefs();
    }

    private static void validateMultiSourceMappings(List<String> columns, Map<String, String> mappings) {
        if (!mappings.keySet().containsAll(columns)) throw new CompileException("MULTI_SOURCE_MAPPING_REQUIRED");
        if (columns.stream().map(mappings::get).anyMatch(value -> value == null || !SOURCE_FIELD.matcher(value).matches())) {
            throw new CompileException("MULTI_SOURCE_MAPPING_MUST_BE_QUALIFIED");
        }
    }

    private static List<JoinSpec> joins(Map<String, Object> settings, int sourceCount) {
        Object value = settings.get("joins");
        if (sourceCount == 1) {
            if (value instanceof List<?> values && !values.isEmpty()) throw new CompileException("SINGLE_SOURCE_JOIN_NOT_ALLOWED");
            return List.of();
        }
        if (!(value instanceof List<?> values) || values.size() != sourceCount - 1) {
            throw new CompileException("IMPLEMENTATION_JOIN_REQUIRED");
        }
        List<JoinSpec> joins = new java.util.ArrayList<>();
        for (Object item : values) {
            if (!(item instanceof Map<?, ?> raw)) throw new CompileException("IMPLEMENTATION_JOIN_INVALID");
            Object rawIndex = raw.get("inputIndex");
            if (!(rawIndex instanceof Number number) || number.doubleValue() != number.intValue()) {
                throw new CompileException("IMPLEMENTATION_JOIN_INVALID");
            }
            int inputIndex = number.intValue();
            String type = text(raw.get("type")).toUpperCase();
            String leftField = text(raw.get("leftField"));
            String rightField = text(raw.get("rightField"));
            if (
                inputIndex < 1 ||
                inputIndex >= sourceCount ||
                !JOIN_TYPES.contains(type) ||
                !SOURCE_FIELD.matcher(leftField).matches() ||
                !SOURCE_FIELD.matcher(rightField).matches() ||
                sourceIndex(leftField) >= inputIndex ||
                sourceIndex(rightField) != inputIndex
            ) {
                throw new CompileException("IMPLEMENTATION_JOIN_INVALID");
            }
            joins.add(new JoinSpec(inputIndex, type, leftField, rightField));
        }
        joins.sort(java.util.Comparator.comparingInt(JoinSpec::inputIndex));
        for (int index = 1; index < sourceCount; index++) {
            if (joins.get(index - 1).inputIndex() != index) throw new CompileException("IMPLEMENTATION_JOIN_COVERAGE_INVALID");
        }
        return List.copyOf(joins);
    }

    private static int sourceIndex(String value) {
        int dot = value.indexOf('.');
        return Integer.parseInt(value.substring(4, dot));
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    private record JoinSpec(int inputIndex, String type, String leftField, String rightField) {
        String sqlType() {
			return type + " JOIN";
        }
    }

    private static Map<String, String> mappingsByTarget(List<ModelLifecycleContract.FieldMapping> mappings) {
        Map<String, String> result = new TreeMap<>();
        for (ModelLifecycleContract.FieldMapping mapping : mappings) result.putIfAbsent(mapping.targetField(), mapping.sourceField());
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> casts(Map<String, Object> settings) {
        Object value = settings.get("casts");
        if (!(value instanceof Map<?, ?> values)) return Map.of();
        Map<String, String> result = new TreeMap<>();
        for (Map.Entry<?, ?> entry : values.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && !entry.getKey().toString().isBlank() && !entry.getValue().toString().isBlank()) {
                result.put(entry.getKey().toString(), entry.getValue().toString().toLowerCase());
            }
        }
        return result;
    }

    private static String renderCleanedColumn(String column, Object expression, Map<String, String> mappings,
        Map<String, String> casts, int sourceCount, String targetType) {
        String source = sourceExpression(column, mappings, sourceCount, "IMPLEMENTATION_FIELD_EXPRESSION_SOURCE_INVALID");
        String renderedSource = (ModelDateTextParser.included(expression) || ModelDecimalTextParser.included(expression) || ModelTimestampTextParser.included(expression)) && IDENTIFIER.matcher(source).matches()
            ? "src_0." + source : source;
        String sql = ModelFieldExpressionSupport.render(expression, renderedSource, targetType);
        String cast = casts.getOrDefault(column, casts.get(source));
        if (cast != null) sql = castExpression(sql, cast);
        return "        " + sql + " as " + column;
    }

    private static String renderMappedColumn(String column, Map<String, String> mappings, Map<String, String> casts) {
		String expression = mappedExpression(column, mappings, casts);
		return "        " + expression + (expression.equals(column) ? "" : " as " + column);
	}

	private static String mappedExpression(String column, Map<String, String> mappings, Map<String, String> casts) {
		String expression = mappings.getOrDefault(column, column);
        String type = casts.get(column);
        if (type == null) type = casts.get(expression);
        if (type != null) expression = castExpression(expression, type);
		return expression;
    }

    /**
     * Source text columns often carry "" (or spaces) for a missing value, which PostgreSQL rejects when
     * casting to a date, number or boolean. Those are treated as NULL; text targets keep the value as is.
     */
    private static String castExpression(String expression, String type) {
        return castToPostgresType(expression, POSTGRES_CAST_TYPES.get(type));
    }

    static String castToPostgresType(String expression, String target) {
        if ("text".equals(target)) return "cast(" + expression + " as text)";
        return "cast(nullif(trim(cast(" + expression + " as text)), '') as " + target + ")";
    }

	private static String renderProjectedColumn(
		String column,
		Map<String, String> mappings,
		Map<String, String> casts,
		Map<String, AggregationSpec> aggregations
	) {
		AggregationSpec aggregation = aggregations.get(column);
		if (aggregation == null) return renderMappedColumn(column, mappings, casts);
		String expression = aggregation.sqlExpression();
		String cast = casts.get(column);
		if (cast != null) expression = "cast(" + expression + " as " + POSTGRES_CAST_TYPES.get(cast) + ")";
		return "        " + expression + " as " + column;
	}

	private static List<String> filters(Map<String, Object> settings, Map<String, String> mappings, int sourceCount) {
		Object value = settings.get("filters");
		if (value == null) return List.of();
		if (!(value instanceof List<?> values) || values.isEmpty()) throw new CompileException("IMPLEMENTATION_FILTER_INVALID");
		List<String> result = new java.util.ArrayList<>();
		for (Object item : values) {
			if (!(item instanceof Map<?, ?> filter)) throw new CompileException("IMPLEMENTATION_FILTER_INVALID");
			String field = sourceExpression(text(filter.get("field")), mappings, sourceCount, "IMPLEMENTATION_FILTER_INVALID");
			String operator = text(filter.get("operator")).toUpperCase();
			String valueType = text(filter.get("valueType")).toUpperCase();
			if (!FILTER_OPERATORS.contains(operator) || !FILTER_VALUE_TYPES.contains(valueType)) {
				throw new CompileException("IMPLEMENTATION_FILTER_INVALID");
			}
			result.add(renderFilter(field, operator, valueType, filter.get("value")));
		}
		return List.copyOf(result);
	}

	static String renderFilter(String field, String operator, String valueType, Object value) {
		return switch (operator) {
			case "IS_NULL" -> field + " is null";
			case "IS_NOT_NULL" -> field + " is not null";
			case "IN", "NOT_IN" -> {
				if (!(value instanceof List<?> values) || values.isEmpty()) throw new CompileException("IMPLEMENTATION_FILTER_INVALID");
				yield field + ("IN".equals(operator) ? " in (" : " not in (") + values
					.stream()
					.map(item -> sqlLiteral(valueType, item))
					.collect(Collectors.joining(", ")) + ")";
			}
			case "BETWEEN" -> {
				if (!(value instanceof List<?> values) || values.size() != 2) throw new CompileException("IMPLEMENTATION_FILTER_INVALID");
				yield field + " between " + sqlLiteral(valueType, values.get(0)) + " and " + sqlLiteral(valueType, values.get(1));
			}
			default -> field + " " + switch (operator) {
				case "EQ" -> "=";
				case "NE" -> "<>";
				case "GT" -> ">";
				case "GTE" -> ">=";
				case "LT" -> "<";
				case "LTE" -> "<=";
				default -> throw new CompileException("IMPLEMENTATION_FILTER_INVALID");
			} + " " + sqlLiteral(valueType, value);
		};
	}

	private static String sqlLiteral(String valueType, Object value) {
		try {
			return switch (valueType) {
				case "STRING" -> quote(requireTextValue(value));
				case "NUMBER" -> {
                    String decimal = value instanceof Number number ? number.toString() : value instanceof String text ? text : null;
                    if (decimal == null || decimal.length() > 1024 ||
                        value instanceof String && !decimal.matches("^[+-]?[0-9]+([.][0-9]+)?$")) {
                        throw new CompileException("IMPLEMENTATION_FILTER_VALUE_INVALID");
                    }
                    BigDecimal parsed = new BigDecimal(decimal);
                    if ((long) parsed.precision() - Math.min(0, parsed.scale()) > 4096 || parsed.scale() > 4096) {
                        throw new CompileException("IMPLEMENTATION_FILTER_VALUE_INVALID");
                    }
                    yield parsed.stripTrailingZeros().toPlainString();
				}
				case "BOOLEAN" -> {
					if (!(value instanceof Boolean bool)) throw new CompileException("IMPLEMENTATION_FILTER_VALUE_INVALID");
					yield Boolean.toString(bool);
				}
                case "DATE" -> {
                    LocalDate date = LocalDate.parse(requireTextValue(value));
                    if (date.getYear() < 1 || date.getYear() > 9999) throw new CompileException("IMPLEMENTATION_FILTER_VALUE_INVALID");
                    yield "date " + quote(date.toString());
                }
				case "TIMESTAMP" -> "cast(" + quote(validTimestamp(requireTextValue(value))) + " as timestamp)";
				default -> throw new CompileException("IMPLEMENTATION_FILTER_VALUE_INVALID");
			};
        } catch (DateTimeException | NumberFormatException invalid) {
            var failure = new CompileException("IMPLEMENTATION_FILTER_VALUE_INVALID");
            failure.initCause(invalid);
            throw failure;
        }
	}

	private static String requireTextValue(Object value) {
		if (!(value instanceof String text) || text.isBlank()) throw new CompileException("IMPLEMENTATION_FILTER_VALUE_INVALID");
		return text;
	}

	private static String validTimestamp(String value) {
		try {
			return OffsetDateTime.parse(value).toInstant().toString();
		} catch (DateTimeException ignored) {
			try {
				return Instant.parse(value).toString();
			} catch (DateTimeException alsoIgnored) {
				return LocalDateTime.parse(value).toString();
			}
		}
	}

	private static String quote(String value) {
        if (value.contains("{{") || value.contains("{%") || value.contains("{#") || value.indexOf('\0') >= 0) {
            throw new CompileException("IMPLEMENTATION_FILTER_VALUE_INVALID");
        }
        if (value.indexOf('\\') >= 0) return "E'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
        return "'" + value.replace("'", "''") + "'";
	}

	private static Map<String, AggregationSpec> aggregations(
		Map<String, Object> settings,
		List<String> columns,
		Map<String, String> mappings,
		int sourceCount
	) {
		Object value = settings.get("aggregations");
		List<String> groupBy = settingValues(settings, "groupBy");
		if (value == null && groupBy.isEmpty()) return Map.of();
		if (!(value instanceof List<?> values) || values.isEmpty()) {
			throw new CompileException("IMPLEMENTATION_AGGREGATION_INVALID");
		}
		Set<String> output = new LinkedHashSet<>(columns);
		if (groupBy.stream().anyMatch(field -> !output.contains(field))) {
			throw new CompileException("IMPLEMENTATION_GROUP_BY_INVALID");
		}
		Map<String, AggregationSpec> result = new TreeMap<>();
		for (Object item : values) {
			if (!(item instanceof Map<?, ?> raw)) throw new CompileException("IMPLEMENTATION_AGGREGATION_INVALID");
			String target = text(raw.get("targetField"));
			String function = text(raw.get("function")).toUpperCase();
			String source = sourceExpression(text(raw.get("sourceField")), mappings, sourceCount, "IMPLEMENTATION_AGGREGATION_INVALID");
			Object rawDistinct = raw.get("distinct");
			if (
				!identifier(target) ||
				!output.contains(target) ||
				groupBy.contains(target) ||
				!AGGREGATION_FUNCTIONS.contains(function) ||
				!(rawDistinct instanceof Boolean distinct) ||
				(distinct && !"COUNT".equals(function)) ||
				result.putIfAbsent(target, new AggregationSpec(function, source, distinct)) != null
			) {
				throw new CompileException("IMPLEMENTATION_AGGREGATION_INVALID");
			}
		}
		if (output.stream().anyMatch(field -> !groupBy.contains(field) && !result.containsKey(field))) {
			throw new CompileException("IMPLEMENTATION_AGGREGATION_COVERAGE_INVALID");
		}
		return Map.copyOf(result);
	}

	private static List<String> groupByExpressions(
		Map<String, Object> settings,
		List<String> columns,
		Map<String, String> mappings,
		Map<String, String> casts
	) {
		Set<String> requested = new LinkedHashSet<>(settingValues(settings, "groupBy"));
		return columns.stream().filter(requested::contains).map(column -> mappedExpression(column, mappings, casts)).toList();
	}

	private static String sourceExpression(
		String value,
		Map<String, String> mappings,
		int sourceCount,
		String errorCode
	) {
		String expression = mappings.getOrDefault(value, value);
		if (identifier(expression)) return expression;
		if (!SOURCE_FIELD.matcher(expression).matches() || sourceIndex(expression) >= sourceCount) {
			throw new CompileException(errorCode);
		}
		return expression;
	}

	private record AggregationSpec(String function, String sourceField, boolean distinct) {
		String sqlExpression() {
			if ("COUNT_DISTINCT".equals(function) || distinct) return "count(distinct " + sourceField + ")";
			return function.toLowerCase() + "(" + sourceField + ")";
		}
	}

    private static List<String> settingValues(Map<String, Object> settings, String key) {
        Object value = settings.get(key);
        if (!(value instanceof List<?> values)) return List.of();
        return values.stream().filter(Objects::nonNull).map(Object::toString).map(String::trim).filter(ModelImplementationSqlRenderer::notBlank).toList();
    }

    private static boolean identifier(String value) { return value != null && IDENTIFIER.matcher(value).matches(); }
    private static boolean notBlank(String value) { return value != null && !value.isBlank(); }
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

}
