package com.yuzhi.dts.mdm.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

public final class MdmObjectDefinition {

    private MdmObjectDefinition() {}

    public enum DataType {
        STRING,
        BOOLEAN,
        DATE,
        INTEGER,
        DECIMAL,
    }

    public enum Reference {
        ORGANIZATION,
        PERSON,
    }

    public enum Status {
        DRAFT,
        IN_REVIEW,
        APPROVED,
        REJECTED,
        PUBLISHED,
        SUPERSEDED,
    }

    public enum RuleType {
        REQUIRED_WHEN,
        COMPARE,
        UNIQUE_WHEN,
    }

    public enum Operator {
        LT,
        LE,
        EQ,
        GE,
        GT,
        IN,
        NOT_EMPTY,
    }

    public record Field(
        String code,
        String label,
        DataType dataType,
        Integer maxLength,
        Boolean required,
        Reference reference,
        List<String> allowedValues,
        String description,
        Integer precision,
        Integer scale,
        String minValue,
        String maxValue,
        String pattern
    ) {

        public Field(String code, String label, DataType dataType, Integer maxLength, Boolean required, Reference reference,
                     List<String> allowedValues, String description) {
            this(code, label, dataType, maxLength, required, reference, allowedValues, description, null, null, null, null, null);
        }
    }

    public record Condition(String field, Operator op, List<JsonNode> values) {}

    public record Rule(RuleType type, String field, Condition when, String left, Operator op, String right, String message) {}

    public record CodeRule(String prefix, Integer serialWidth) {

        @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
        public static CodeRule fromJson(@JsonProperty("prefix") JsonNode prefix, @JsonProperty("serialWidth") JsonNode serialWidth) {
            String textPrefix = prefix != null && prefix.isTextual() ? prefix.textValue() : null;
            Integer width = serialWidth != null && serialWidth.isIntegralNumber() && serialWidth.canConvertToInt()
                ? serialWidth.intValue() : null;
            return new CodeRule(textPrefix, width);
        }
    }

    public record Definition(
        String name,
        String description,
        String businessKey,
        String ownerDepartmentField,
        String classificationField,
        String minimumClassification,
        List<Field> fields,
        List<Rule> rules,
        @JsonInclude(JsonInclude.Include.NON_NULL) CodeRule codeRule
    ) {

        public Definition {
            if (rules == null) rules = List.of();
        }

        public Definition(
            String name, String description, String businessKey, String ownerDepartmentField, String classificationField,
            String minimumClassification, List<Field> fields, List<Rule> rules
        ) {
            this(name, description, businessKey, ownerDepartmentField, classificationField, minimumClassification, fields, rules, null);
        }
    }

    public record Version(
        int version,
        long revision,
        Status status,
        Definition definition,
        String authorId,
        String reviewerId,
        String publisherId,
        String reviewComment,
        Instant createdAt,
        Instant updatedAt,
        Instant submittedAt,
        Instant reviewedAt,
        Instant publishedAt
    ) {
        public Version forPublishedView() {
            return new Version(version, revision, status, definition, null, null, null, null, createdAt, updatedAt, submittedAt, reviewedAt, publishedAt);
        }
    }

    public record Catalog(String objectCode, String domainCode, Integer currentVersion, List<Version> versions) {}

    public record ObjectSummary(String objectCode, String domainCode, String name, Integer currentVersion, Definition definition) {}
}
