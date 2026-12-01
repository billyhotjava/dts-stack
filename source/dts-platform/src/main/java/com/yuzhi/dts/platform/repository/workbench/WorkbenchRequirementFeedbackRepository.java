package com.yuzhi.dts.platform.repository.workbench;

import com.yuzhi.dts.platform.domain.workbench.WorkbenchRequirementFeedback;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface WorkbenchRequirementFeedbackRepository extends JpaRepository<WorkbenchRequirementFeedback, UUID> {
    List<WorkbenchRequirementFeedback> findBySubmitterLoginOrderByUpdatedAtDesc(String submitterLogin, Pageable pageable);

    List<WorkbenchRequirementFeedback> findAllByOrderByUpdatedAtDesc(Pageable pageable);
}
