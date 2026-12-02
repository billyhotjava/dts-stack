package com.yuzhi.dts.platform.repository.filling;

import com.yuzhi.dts.platform.domain.filling.FillSubmission;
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
public interface FillSubmissionRepository extends JpaRepository<FillSubmission, UUID> {
    List<FillSubmission> findAllByOrderByUpdatedAtDesc();

    List<FillSubmission> findByTaskIdOrderByUpdatedAtDesc(UUID taskId);

    List<FillSubmission> findByFormIdOrderByUpdatedAtDesc(UUID formId);

    Optional<FillSubmission> findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(UUID taskId, String submitterLogin);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select submission from FillSubmission submission where submission.id = :id")
    Optional<FillSubmission> findByIdForUpdate(@Param("id") UUID id);
}
