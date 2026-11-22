package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

final class FileSourceColumnNames {

    private static final Pattern TARGET_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private FileSourceColumnNames() {}

    static Set<String> reservedTechnicalNames() {
        return new LinkedHashSet<>(
            java.util.List.of(
                DtsOdsTechnicalColumns.SOURCE_SYSTEM,
                DtsOdsTechnicalColumns.SOURCE_TABLE,
                DtsOdsTechnicalColumns.IMPORT_TIME,
                DtsOdsTechnicalColumns.BATCH_ID,
                DtsOdsTechnicalColumns.EXECUTION_ID,
                DtsOdsTechnicalColumns.TASK_ID,
                DtsOdsTechnicalColumns.SOURCE_FILE,
                DtsOdsTechnicalColumns.SOURCE_SHEET,
                DtsOdsTechnicalColumns.FILE_HASH,
                DtsOdsTechnicalColumns.ROW_NUMBER
            )
        );
    }

    static String resolveName(JsonNode column) {
        if (column == null || column.isNull()) {
            return "";
        }
        String name = column.has("safeName") ? column.get("safeName").asText("") : "";
        if (!StringUtils.hasText(name)) {
            name = column.has("name") ? column.get("name").asText("") : "";
        }
        if (!StringUtils.hasText(name)) {
            name = column.has("label") ? column.get("label").asText("") : "";
        }
        return name;
    }

    static String resolveName(Map<String, Object> column) {
        if (column == null) {
            return "";
        }
        String name = normalizeText(column.get("safeName"));
        if (!StringUtils.hasText(name)) {
            name = normalizeText(column.get("name"));
        }
        if (!StringUtils.hasText(name)) {
            name = normalizeText(column.get("label"));
        }
        return name;
    }

    /**
     * Same rule as the access wizard (fileTargetSchemaMapping.validateFileTargetColumns): target field
     * names are unquoted SQL identifiers, unique ignoring case. The DDL quotes every name, so without
     * this check a name such as {@code dept_name"} lands as a column no model can read.
     * Returns null when every name is valid.
     */
    static String describeInvalidTargetNames(List<String> names) {
        List<String> invalid = new ArrayList<>();
        List<String> duplicates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String raw : names) {
            String name = raw == null ? "" : raw.trim();
            if (!TARGET_IDENTIFIER.matcher(name).matches()) {
                invalid.add(name.isEmpty() ? "（空）" : name);
            } else if (!seen.add(name.toLowerCase(Locale.ROOT))) {
                duplicates.add(name);
            }
        }
        List<String> problems = new ArrayList<>();
        if (!invalid.isEmpty()) {
            problems.add("目标字段名只能包含字母、数字和下划线，且不能以数字开头：" + String.join("、", invalid));
        }
        if (!duplicates.isEmpty()) {
            problems.add("目标字段名不能重复：" + String.join("、", duplicates));
        }
        return problems.isEmpty() ? null : String.join("；", problems);
    }

    static List<String> targetNames(JsonNode fileColumns) {
        List<String> names = new ArrayList<>();
        if (fileColumns != null && fileColumns.isArray()) {
            fileColumns.forEach(column -> names.add(resolveName(column)));
        }
        return names;
    }

    @SuppressWarnings("unchecked")
    static List<String> targetNames(List<?> fileColumns) {
        List<String> names = new ArrayList<>();
        if (fileColumns != null) {
            for (Object column : fileColumns) {
                if (column instanceof Map<?, ?> map) {
                    names.add(resolveName((Map<String, Object>) map));
                }
            }
        }
        return names;
    }

    static List<String> protectedWriterTargetNames(List<?> fileColumns, Object rawPrefix, Object rawSuffix) {
        String prefix = Objects.toString(normalizeText(rawPrefix), "");
        String suffix = Objects.toString(normalizeText(rawSuffix), "");
        List<String> names = new ArrayList<>();
        for (String name : targetNames(fileColumns)) {
            if (!StringUtils.hasText(name)) {
                throw new IllegalArgumentException("MODEL_INGESTION_FILE_COLUMN_REQUIRED");
            }
            names.add(prefix + name + suffix);
        }
        return names;
    }

    static List<String> managedWriterTargetNames(List<?> fileColumns, Object rawPrefix, Object rawSuffix, boolean autoId) {
        Set<String> usedNames = reservedTechnicalNames();
        if (autoId) usedNames.add("id");
        return protectedWriterTargetNames(fileColumns, rawPrefix, rawSuffix).stream()
            .map(name -> uniqueColumnName(name, usedNames))
            .toList();
    }

    static String uniqueColumnName(String rawName, Set<String> usedNames) {
        if (!StringUtils.hasText(rawName)) {
            return "";
        }
        String base = rawName.trim().toLowerCase(Locale.ROOT);
        String candidate = base;
        int suffix = 2;
        while (!usedNames.add(candidate)) {
            candidate = base + "_" + suffix;
            suffix++;
        }
        return candidate;
    }

    private static String normalizeText(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }
}
