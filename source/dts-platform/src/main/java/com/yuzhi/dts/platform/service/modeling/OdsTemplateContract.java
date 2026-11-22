package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cross-service contract for ODS templates imported from dbt packages or migrated from legacy ODS models (F3/S16/T01).
 */
public final class OdsTemplateContract {

    private static final Pattern VARCHAR_LEN = Pattern.compile(
        "^(?:varchar|character\\s+varying|char|character|bpchar)\\s*\\(\\s*(\\d+)\\s*\\)$",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern NUMERIC_PREC = Pattern.compile(
        "^(?:numeric|decimal)\\s*\\(\\s*(\\d+)(?:\\s*,\\s*(\\d+))?\\s*\\)$",
        Pattern.CASE_INSENSITIVE
    );

    private OdsTemplateContract() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OdsTemplateColumn(
        String name,
        String label,
        String dataType,
        Integer length,
        Integer precision,
        Integer scale,
        boolean nullable,
        boolean primaryKey,
        boolean identity,
        String defaultValue,
        String description
    ) {
        public static OdsTemplateColumn of(
            String name,
            String label,
            String rawDataType,
            boolean nullable,
            boolean primaryKey,
            boolean identity,
            String defaultValue,
            String description
        ) {
            String normalizedType = rawDataType == null ? "text" : rawDataType.trim();
            if (normalizedType.isEmpty()) {
                normalizedType = "text";
            }
            ParsedType parsed = parseType(normalizedType);
            String resolvedLabel = (label != null && !label.isBlank())
                ? label.trim()
                : (description != null && !description.isBlank() ? description.trim() : name);
            return new OdsTemplateColumn(
                name == null ? "" : name.trim().toLowerCase(Locale.ROOT),
                resolvedLabel,
                normalizedType,
                parsed.length(),
                parsed.precision(),
                parsed.scale(),
                nullable,
                primaryKey,
                identity,
                defaultValue == null || defaultValue.isBlank() ? null : defaultValue.trim(),
                description == null || description.isBlank() ? null : description.trim()
            );
        }
    }

    public record ParsedType(Integer length, Integer precision, Integer scale) {}

    public static ParsedType parseType(String rawDataType) {
        if (rawDataType == null || rawDataType.isBlank()) {
            return new ParsedType(null, null, null);
        }
        String trimmed = rawDataType.trim();
        Matcher vc = VARCHAR_LEN.matcher(trimmed);
        if (vc.matches()) {
            try {
                return new ParsedType(Integer.valueOf(vc.group(1)), null, null);
            } catch (NumberFormatException ignored) {
                return new ParsedType(null, null, null);
            }
        }
        Matcher num = NUMERIC_PREC.matcher(trimmed);
        if (num.matches()) {
            try {
                Integer prec = Integer.valueOf(num.group(1));
                Integer sc = num.group(2) == null ? 0 : Integer.valueOf(num.group(2));
                return new ParsedType(null, prec, sc);
            } catch (NumberFormatException ignored) {
                return new ParsedType(null, null, null);
            }
        }
        return new ParsedType(null, null, null);
    }

    public record OdsTemplateView(
        UUID id,
        String code,
        String packageKey,
        String schemaName,
        String tableName,
        String displayName,
        String description,
        UUID domainId,
        String domainCode,
        UUID planId,
        String ownerDept,
        int revision,
        List<OdsTemplateColumn> columns,
        List<String> primaryKeys,
        List<String> tags,
        String sourceOrigin,
        String sourcePackageChecksum,
        String sourcePackageDate,
        Instant updatedAt
    ) {
        public OdsTemplateView {
            columns = columns == null ? List.of() : List.copyOf(columns);
            primaryKeys = primaryKeys == null ? List.of() : List.copyOf(primaryKeys);
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    public record OdsTemplateRevisionView(
        UUID id,
        UUID templateId,
        int revision,
        String contentChecksum,
        String schemaName,
        String tableName,
        String displayName,
        String description,
        List<OdsTemplateColumn> columns,
        List<String> primaryKeys,
        OdsTemplateDiff diff,
        String sourceOrigin,
        String sourcePackageChecksum,
        String sourcePackageDate,
        String createdBy,
        Instant createdAt
    ) {
        public OdsTemplateRevisionView {
            columns = columns == null ? List.of() : List.copyOf(columns);
            primaryKeys = primaryKeys == null ? List.of() : List.copyOf(primaryKeys);
        }
    }

    public record ColumnChange(
        String name,
        String beforeType,
        String afterType,
        Boolean beforeNullable,
        Boolean afterNullable,
        String changeKind
    ) {}

    public record OdsTemplateDiff(
        int fromRevision,
        int toRevision,
        List<OdsTemplateColumn> addedColumns,
        List<ColumnChange> widenedColumns,
        List<OdsTemplateColumn> removedColumns,
        List<ColumnChange> narrowedColumns,
        List<ColumnChange> otherChanges
    ) {
        public OdsTemplateDiff {
            addedColumns = addedColumns == null ? List.of() : List.copyOf(addedColumns);
            widenedColumns = widenedColumns == null ? List.of() : List.copyOf(widenedColumns);
            removedColumns = removedColumns == null ? List.of() : List.copyOf(removedColumns);
            narrowedColumns = narrowedColumns == null ? List.of() : List.copyOf(narrowedColumns);
            otherChanges = otherChanges == null ? List.of() : List.copyOf(otherChanges);
        }

        public boolean hasChanges() {
            return !addedColumns.isEmpty()
                || !widenedColumns.isEmpty()
                || !removedColumns.isEmpty()
                || !narrowedColumns.isEmpty()
                || !otherChanges.isEmpty();
        }
    }

    public record UpsertCommand(
        String tenantId,
        String packageKey,
        String schemaName,
        String tableName,
        String displayName,
        String description,
        UUID domainId,
        String domainCode,
        UUID planId,
        String ownerDept,
        List<OdsTemplateColumn> columns,
        List<String> primaryKeys,
        List<String> tags,
        String sourceOrigin,
        String sourcePackageChecksum,
        String sourcePackageDate,
        String sourceDbtUniqueId,
        String actor
    ) {}

    public record UpsertResult(
        OdsTemplateView template,
        boolean created,
        boolean revisionBumped,
        OdsTemplateDiff diff
    ) {}
}
