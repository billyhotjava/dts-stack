package com.yuzhi.dts.platform.repository.ops;

import com.yuzhi.dts.platform.domain.ops.OpsAlertEvent;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface OpsAlertEventRepository extends JpaRepository<OpsAlertEvent, UUID> {
    List<OpsAlertEvent> findAllByOrderByOccurredAtDesc(Pageable pageable);

    boolean existsByRuleIdAndStatus(UUID ruleId, String status);

    List<OpsAlertEvent> findByRuleIdAndStatusIn(UUID ruleId, Collection<String> statuses);
}
