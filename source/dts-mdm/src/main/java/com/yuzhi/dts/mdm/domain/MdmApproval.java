package com.yuzhi.dts.mdm.domain;

import java.time.Instant;
import java.util.UUID;

/** Approval tickets opened when a definition or record version is submitted for review. */
public final class MdmApproval {

    private MdmApproval() {}

    public enum SubjectType {
        DEFINITION,
        RECORD,
    }

    public enum Provider {
        AUTO,
        BUILTIN,
        EXTERNAL,
    }

    public enum TicketStatus {
        PENDING,
        APPROVED,
        REJECTED,
    }

    public enum Decision {
        APPROVE,
        REJECT,
    }

    /** The submitted version a ticket decides on. {@code recordId} is null for definitions. */
    public record Subject(SubjectType type, UUID domainId, String objectCode, UUID recordId, int version) {
        public static Subject definition(UUID domainId, String objectCode, int version) {
            return new Subject(SubjectType.DEFINITION, domainId, objectCode, null, version);
        }

        public static Subject record(UUID domainId, String objectCode, UUID recordId, int version) {
            return new Subject(SubjectType.RECORD, domainId, objectCode, recordId, version);
        }
    }

    public record Ticket(
        UUID id,
        SubjectType subjectType,
        UUID domainId,
        String objectCode,
        String objectName,
        UUID recordId,
        String businessKey,
        int version,
        long submittedRevision,
        Provider provider,
        TicketStatus status,
        String submitterId,
        String decidedBy,
        String decisionComment,
        String externalRef,
        Instant createdAt,
        Instant decidedAt
    ) {}

    public record ExternalPage(java.util.List<Ticket> items, String nextCursor, boolean hasMore) {}
}
