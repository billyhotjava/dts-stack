package com.yuzhi.dts.platform.service.governance;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * SQL 模板渲染引擎：将包含 {{param}} 占位符的 SQL 模板渲染为可执行 SQL，带安全校验。
 *
 * 占位符格式：{{paramName}} 或 {{paramName:modifier}}
 */
@Component
public class SqlTemplateRenderer {

    public static final String DIALECT_POSTGRESQL = "POSTGRESQL";
    public static final String DIALECT_INCEPTOR = "INCEPTOR";

    // 标识符白名单正则（表名、列名只允许字母数字下划线点）
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_.]*$");
    // 模板占位符正则
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(\\w+)(?::(\\w+))?\\}\\}");

    private static final Map<String, String> POSTGRESQL_BUILTIN_SQL = Map.of(
        "NOT_NULL",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '字段不能为空' AS fail_reason FROM {{table}} WHERE {{column}} IS NULL OR TRIM(CAST({{column}} AS text)) = ''",
        "ENUM_CHECK",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '值不在允许范围内' AS fail_reason FROM {{table}} WHERE {{column}} IS NOT NULL AND TRIM(CAST({{column}} AS text)) != '' AND CAST({{column}} AS text) NOT IN ({{allowed_values:csv}})",
        "DATE_FORMAT",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '日期格式不符合要求' AS fail_reason FROM {{table}} WHERE {{column}} IS NOT NULL AND TRIM(CAST({{column}} AS text)) != '' AND CAST({{column}} AS text) !~ '{{pattern}}'",
        "NUMERIC_RANGE",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '数值超出范围 [{{min}}, {{max}}]' AS fail_reason FROM {{table}} WHERE {{column}} IS NOT NULL AND TRIM(CAST({{column}} AS text)) != '' AND (CAST({{column}} AS text) !~ '^-?[0-9]+(\\.[0-9]+)?$' OR CAST({{column}} AS numeric) NOT BETWEEN {{min}} AND {{max}})",
        "UNIQUE_CHECK",
        "SELECT t.id, '{{column}}' AS fail_column, t.{{column}} AS actual_value, '存在重复值' AS fail_reason FROM {{table}} t INNER JOIN (SELECT {{column}} FROM {{table}} GROUP BY {{column}} HAVING COUNT(*) > 1) dup ON t.{{column}} = dup.{{column}}",
        "REGEX_MATCH",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '不匹配正则: {{pattern}}' AS fail_reason FROM {{table}} WHERE {{column}} IS NOT NULL AND TRIM(CAST({{column}} AS text)) != '' AND CAST({{column}} AS text) !~ '{{pattern}}'",
        "AGGREGATE_THRESHOLD",
        "SELECT 0 AS id, '{{column}}' AS fail_column, ROUND(CASE WHEN '{{metric}}' = 'dup_rate' THEN (COUNT({{column}}) - COUNT(DISTINCT {{column}})) ELSE COUNT(CASE WHEN {{column}} IS NULL OR TRIM(CAST({{column}} AS text)) = '' THEN 1 END) END * 100.0 / NULLIF(COUNT(*), 0), 2) AS actual_value, '{{metric}} 超过阈值 {{threshold}}%' AS fail_reason FROM {{table}} HAVING CASE WHEN '{{metric}}' = 'dup_rate' THEN (COUNT({{column}}) - COUNT(DISTINCT {{column}})) ELSE COUNT(CASE WHEN {{column}} IS NULL OR TRIM(CAST({{column}} AS text)) = '' THEN 1 END) END * 100.0 / NULLIF(COUNT(*), 0) > {{threshold}}"
    );

    private static final Map<String, String> INCEPTOR_BUILTIN_SQL = Map.of(
        "NOT_NULL",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '字段不能为空' AS fail_reason FROM {{table}} WHERE {{column}} IS NULL OR TRIM(CAST({{column}} AS STRING)) = ''",
        "ENUM_CHECK",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '值不在允许范围内' AS fail_reason FROM {{table}} WHERE {{column}} IS NOT NULL AND TRIM(CAST({{column}} AS STRING)) != '' AND {{column}} NOT IN ({{allowed_values:csv}})",
        "DATE_FORMAT",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '日期格式不符合要求' AS fail_reason FROM {{table}} WHERE {{column}} IS NOT NULL AND TRIM(CAST({{column}} AS STRING)) != '' AND NOT (CAST({{column}} AS STRING) RLIKE '{{pattern}}')",
        "NUMERIC_RANGE",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '数值超出范围 [{{min}}, {{max}}]' AS fail_reason FROM {{table}} WHERE {{column}} IS NOT NULL AND {{column}} NOT BETWEEN {{min}} AND {{max}}",
        "UNIQUE_CHECK",
        "SELECT t.id, '{{column}}' AS fail_column, t.{{column}} AS actual_value, '存在重复值' AS fail_reason FROM {{table}} t INNER JOIN (SELECT {{column}} FROM {{table}} GROUP BY {{column}} HAVING COUNT(*) > 1) dup ON t.{{column}} = dup.{{column}}",
        "REGEX_MATCH",
        "SELECT id, '{{column}}' AS fail_column, {{column}} AS actual_value, '不匹配正则: {{pattern}}' AS fail_reason FROM {{table}} WHERE {{column}} IS NOT NULL AND TRIM(CAST({{column}} AS STRING)) != '' AND NOT (CAST({{column}} AS STRING) RLIKE '{{pattern}}')",
        "AGGREGATE_THRESHOLD",
        "SELECT 0 AS id, '{{column}}' AS fail_column, ROUND(CASE WHEN '{{metric}}' = 'dup_rate' THEN (COUNT({{column}}) - COUNT(DISTINCT {{column}})) ELSE COUNT(CASE WHEN {{column}} IS NULL OR TRIM(CAST({{column}} AS STRING)) = '' THEN 1 END) END * 100.0 / NULLIF(COUNT(*), 0), 2) AS actual_value, '{{metric}} 超过阈值 {{threshold}}%' AS fail_reason FROM {{table}} HAVING CASE WHEN '{{metric}}' = 'dup_rate' THEN (COUNT({{column}}) - COUNT(DISTINCT {{column}})) ELSE COUNT(CASE WHEN {{column}} IS NULL OR TRIM(CAST({{column}} AS STRING)) = '' THEN 1 END) END * 100.0 / NULLIF(COUNT(*), 0) > {{threshold}}"
    );

    public static String normalizeDialect(String rawDialect) {
        if (!StringUtils.hasText(rawDialect)) {
            return null;
        }
        String normalized = rawDialect.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "POSTGRES", "POSTGRESQL", "PG" -> DIALECT_POSTGRESQL;
            case "INCEPTOR", "HIVE" -> DIALECT_INCEPTOR;
            default -> null;
        };
    }

    public String adaptTemplateSql(
        String templateCode,
        String sqlTemplate,
        String currentDialect,
        String targetDialect
    ) {
        String normalizedTarget = normalizeDialect(targetDialect);
        if (normalizedTarget == null || !StringUtils.hasText(templateCode)) {
            return sqlTemplate;
        }
        String normalizedCurrent = normalizeDialect(currentDialect);
        if (Objects.equals(normalizedCurrent, normalizedTarget) && StringUtils.hasText(sqlTemplate)) {
            return sqlTemplate;
        }
        String code = templateCode.trim().toUpperCase(Locale.ROOT);
        Map<String, String> dialectSqlMap = DIALECT_INCEPTOR.equals(normalizedTarget)
            ? INCEPTOR_BUILTIN_SQL
            : POSTGRESQL_BUILTIN_SQL;
        String adapted = dialectSqlMap.get(code);
        return adapted != null ? adapted : sqlTemplate;
    }

    public String render(
        String templateCode,
        String sqlTemplate,
        Map<String, Object> params,
        List<Map<String, Object>> paramSchema,
        String targetDialect
    ) {
        return render(templateCode, sqlTemplate, params, paramSchema, null, targetDialect);
    }

    public String render(
        String templateCode,
        String sqlTemplate,
        Map<String, Object> params,
        List<Map<String, Object>> paramSchema,
        String currentDialect,
        String targetDialect
    ) {
        String adaptedSql = adaptTemplateSql(templateCode, sqlTemplate, currentDialect, targetDialect);
        return render(adaptedSql, params, paramSchema);
    }

    /**
     * 渲染 SQL 模板
     * @param sqlTemplate SQL 模板字符串
     * @param params      用户填写的参数
     * @param paramSchema 参数 schema 定义（List of Map，每个 Map 包含 name/type/required）
     * @return 渲染后的 SQL
     * @throws IllegalArgumentException 参数校验失败
     */
    public String render(String sqlTemplate, Map<String, Object> params,
                         List<Map<String, Object>> paramSchema) {
        if (!StringUtils.hasText(sqlTemplate)) {
            throw new IllegalArgumentException("SQL 模板不能为空");
        }
        List<Map<String, Object>> schema = paramSchema != null ? paramSchema : Collections.emptyList();
        Map<String, Object> effectiveParams = new HashMap<>();
        if (params != null) {
            effectiveParams.putAll(params);
        }
        for (Map<String, Object> def : schema) {
            String name = String.valueOf(def.get("name"));
            if (!StringUtils.hasText(toString(effectiveParams.get(name))) && def.containsKey("default")) {
                effectiveParams.put(name, def.get("default"));
            }
        }

        // 1. 校验必填参数
        for (Map<String, Object> def : schema) {
            String name = String.valueOf(def.get("name"));
            boolean required = Boolean.TRUE.equals(def.get("required"));
            if (required && !StringUtils.hasText(toString(effectiveParams.get(name)))) {
                String label = toString(def.getOrDefault("label", name));
                throw new IllegalArgumentException("参数 [" + label + "] 不能为空");
            }
        }

        // 2. 按类型校验并构建类型映射
        Map<String, String> typeMap = new HashMap<>();
        for (Map<String, Object> def : schema) {
            typeMap.put(String.valueOf(def.get("name")), toString(def.getOrDefault("type", "text")));
        }

        // 3. 替换占位符
        Matcher matcher = PLACEHOLDER.matcher(sqlTemplate);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String paramName = matcher.group(1);
            String modifier = matcher.group(2); // 可能为 null
            String rawValue = toString(effectiveParams.get(paramName));
            String paramType = typeMap.getOrDefault(paramName, "text");
            String replacement = renderParam(paramName, rawValue, paramType, modifier);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private String renderParam(String name, String value, String type, String modifier) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return switch (type) {
            case "table_select" -> {
                validateIdentifier(name, value);
                yield value;
            }
            case "column_select" -> {
                validateIdentifier(name, value);
                yield value;
            }
            case "number" -> {
                validateNumber(name, value);
                yield value;
            }
            case "text_array", "csv" -> renderCsv(value);
            case "sql_editor" -> value; // 自定义 SQL 直接透传
            default -> {
                // text 类型：如果 modifier 是 csv，做 CSV 渲染
                if ("csv".equals(modifier)) {
                    yield renderCsv(value);
                }
                // 普通文本占位符用于模板中的字符串字面量，必须转义单引号。
                yield escapeSql(value);
            }
        };
    }

    // 标识符校验（表名/列名）
    private void validateIdentifier(String paramName, String value) {
        if (!SAFE_IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(
                "参数 [" + paramName + "] 包含非法字符: " + value + "（只允许字母、数字、下划线和点）");
        }
    }

    // 数值校验
    private void validateNumber(String paramName, String value) {
        try {
            Double.parseDouble(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("参数 [" + paramName + "] 必须是数字: " + value);
        }
    }

    // CSV 渲染：逗号分隔的值列表 → 'val1','val2','val3'
    private String renderCsv(String value) {
        String[] parts = value.split(",");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(",");
            sb.append("'").append(escapeSql(parts[i].trim())).append("'");
        }
        return sb.toString();
    }

    // SQL 字符串转义（防注入）
    private String escapeSql(String value) {
        return value.replace("'", "''");
    }

    private String toString(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }
}
