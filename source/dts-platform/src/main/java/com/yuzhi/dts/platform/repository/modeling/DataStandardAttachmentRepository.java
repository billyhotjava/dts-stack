package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardAttachment;
import jakarta.persistence.LockModeType;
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
}
