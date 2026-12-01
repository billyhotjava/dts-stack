package com.yuzhi.dts.platform.repository.filling;

import com.yuzhi.dts.platform.domain.filling.FillSubmission;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface FillSubmissionRepository extends JpaRepository<FillSubmission, UUID> {
    List<FillSubmission> findAllByOrderByUpdatedAtDesc();

    List<FillSubmission> findByTaskIdOrderByUpdatedAtDesc(UUID taskId);

    List<FillSubmission> findByFormIdOrderByUpdatedAtDesc(UUID formId);

    Optional<FillSubmission> findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(UUID taskId, String submitterLogin);
}
