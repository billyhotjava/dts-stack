package com.yuzhi.dts.mdm.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class MdmBusinessRecord {

    private MdmBusinessRecord() {}

    public enum RecordStatus {
        ACTIVE,
        RETIRED,
    }

    public enum Operation {
        UPSERT,
        RETIRE,
        RESTORE,
    }

    public record Actor(
        String id,
        boolean edit,
        boolean review,
        boolean publish,
        String maxDataLevel,
        String departmentCode,
        boolean institutionWide
    ) {}

    public record RecordPage(List<RecordSummary> items, long total, int page, int size) {}

    public record RecordSummary(
        UUID id,
        String businessKey,
        String ownerDepartmentCode,
        String classification,
        Integer currentVersion,
        RecordStatus recordStatus,
        Integer workflowVersion,
        Status workflowStatus
    ) {}

    public record RecordDetail(
        UUID id,
        String businessKey,
        String ownerDepartmentCode,
        Integer currentVersion,
        RecordStatus recordStatus,
        List<Version> versions,
        String actorId
    ) {}

    public record Version(
        UUID recordId,
        int version,
        long revision,
        Status status,
        Operation operation,
        int definitionVersion,
        String classification,
        JsonNode values,
        String authorId,
        String reviewerId,
        String publisherId,
        String reviewComment,
        Instant createdAt,
        Instant updatedAt,
        Instant submittedAt,
        Instant reviewedAt,
        Instant publishedAt,
        Integer baseVersion,
        Integer targetVersion,
        String changeComment
    ) {
        public Version withoutWorkflowParticipants() {
            return new Version(
                recordId, version, revision, status, operation, definitionVersion, classification, values,
                null, null, null, null, createdAt, updatedAt, submittedAt, reviewedAt, publishedAt, baseVersion, targetVersion, null
            );
        }
    }
}
