package com.yuzhi.dts.mdm.domain;

import java.time.Instant;
import java.util.List;

public final class MdmObjectDefinition {

    public static final String PROJECT_ARCHIVE = "PROJECT_ARCHIVE";
    public static final String PROJECT_DOMAIN = "Domain_Prj";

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

    public record Field(
        String code,
        String label,
        DataType dataType,
        Integer maxLength,
        Boolean required,
        Reference reference,
        List<String> allowedValues,
        String description
    ) {}

    public record Definition(String name, String description, String businessKey, List<Field> fields, String minimumClassification) {

        public Definition(String name, String description, String businessKey, List<Field> fields) {
            this(name, description, businessKey, fields, null);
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
