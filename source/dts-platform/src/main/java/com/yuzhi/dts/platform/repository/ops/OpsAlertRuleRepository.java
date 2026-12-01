package com.yuzhi.dts.platform.repository.ops;

import com.yuzhi.dts.platform.domain.ops.OpsAlertRule;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface OpsAlertRuleRepository extends JpaRepository<OpsAlertRule, UUID> {
    List<OpsAlertRule> findByEnabledTrueOrderByUpdatedAtDesc();

    List<OpsAlertRule> findAllByOrderByUpdatedAtDesc();
}
