package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardAttachment;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface DataStandardAttachmentRepository extends JpaRepository<DataStandardAttachment, UUID> {
    List<DataStandardAttachment> findByStandardOrderByCreatedDateDesc(DataStandard standard);
    Optional<DataStandardAttachment> findByIdAndStandard(UUID id, DataStandard standard);
    List<DataStandardAttachment> findByApprovalStatusStartingWithOrderBySubmittedAtDesc(String prefix);
    boolean existsBySupersedesAttachmentIdAndApprovalStatus(UUID supersedesAttachmentId, String approvalStatus);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from DataStandardAttachment a where a.id = :id")
    Optional<DataStandardAttachment> findByIdForUpdate(@Param("id") UUID id);

    @Query(
        """
        select
            a.id as id,
            s.id as standardId,
            s.code as standardCode,
            s.name as standardName,
            s.domain as standardDomain,
            a.version as version,
            a.fileName as fileName,
            a.contentType as contentType,
            a.fileSize as fileSize,
            a.sha256 as sha256,
            a.keyVersion as keyVersion,
            a.createdDate as createdDate,
            a.createdBy as createdBy,
            a.approvalStatus as approvalStatus,
            a.supersedesAttachmentId as supersedesAttachmentId,
            a.changeReason as changeReason,
            a.submittedBy as submittedBy,
            a.submittedAt as submittedAt,
            a.approvedBy as approvedBy,
            a.approvedAt as approvedAt,
            a.approvalComment as approvalComment
        from DataStandardAttachment a
        join a.standard s
        order by coalesce(a.submittedAt, a.createdDate) desc, a.createdDate desc
        """
    )
    List<DataStandardAttachmentSummaryProjection> findAllSummaryOrderByLatestActivityDesc();

    @Query(
        """
        select
            a.id as id,
            s.id as standardId,
            s.code as standardCode,
            s.name as standardName,
            s.domain as standardDomain,
            a.version as version,
            a.fileName as fileName,
            a.contentType as contentType,
            a.fileSize as fileSize,
            a.sha256 as sha256,
            a.keyVersion as keyVersion,
            a.createdDate as createdDate,
            a.createdBy as createdBy,
            a.approvalStatus as approvalStatus,
            a.supersedesAttachmentId as supersedesAttachmentId,
            a.changeReason as changeReason,
            a.submittedBy as submittedBy,
            a.submittedAt as submittedAt,
            a.approvedBy as approvedBy,
            a.approvedAt as approvedAt,
            a.approvalComment as approvalComment
        from DataStandardAttachment a
        join a.standard s
        where s.id in :standardIds
        order by coalesce(a.submittedAt, a.createdDate) desc, a.createdDate desc
        """
    )
    List<DataStandardAttachmentSummaryProjection> findSummaryByStandardIdIn(@Param("standardIds") Collection<UUID> standardIds);

    @Query(
        """
        select
            a.id as id,
            s.id as standardId,
            s.code as standardCode,
            s.name as standardName,
            s.domain as standardDomain,
            a.version as version,
            a.fileName as fileName,
            a.contentType as contentType,
            a.fileSize as fileSize,
            a.sha256 as sha256,
            a.keyVersion as keyVersion,
            a.createdDate as createdDate,
            a.createdBy as createdBy,
            a.approvalStatus as approvalStatus,
            a.supersedesAttachmentId as supersedesAttachmentId,
            a.changeReason as changeReason,
            a.submittedBy as submittedBy,
            a.submittedAt as submittedAt,
            a.approvedBy as approvedBy,
            a.approvedAt as approvedAt,
            a.approvalComment as approvalComment
        from DataStandardAttachment a
        join a.standard s
        where a.id in :ids
        """
    )
    List<DataStandardAttachmentSummaryProjection> findSummaryByIdIn(@Param("ids") Collection<UUID> ids);
}
