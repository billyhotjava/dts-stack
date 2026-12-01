package com.yuzhi.dts.platform.repository.filling;

import com.yuzhi.dts.platform.domain.filling.FillTask;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface FillTaskRepository extends JpaRepository<FillTask, UUID> {
    List<FillTask> findAllByOrderByCreatedAtDesc();

    List<FillTask> findByFormIdOrderByCreatedAtDesc(UUID formId);
}
