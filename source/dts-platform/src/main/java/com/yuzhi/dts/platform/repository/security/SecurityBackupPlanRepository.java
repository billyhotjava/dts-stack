package com.yuzhi.dts.platform.repository.security;

import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface SecurityBackupPlanRepository extends JpaRepository<SecurityBackupPlan, UUID> {
    /**
     * Claims a due scheduled run by moving last_triggered_at forward only if it still holds the value the
     * caller read, so a plan is dispatched by exactly one poller even when several instances poll at once.
     */
    @Transactional
    @Modifying
    @Query("update SecurityBackupPlan p set p.lastTriggeredAt = :claimedAt where p.id = :id and p.lastTriggeredAt = :expected")
    int claimScheduledRun(@Param("id") UUID id, @Param("expected") Instant expected, @Param("claimedAt") Instant claimedAt);

    @Transactional
    @Modifying
    @Query("update SecurityBackupPlan p set p.lastTriggeredAt = :claimedAt where p.id = :id and p.lastTriggeredAt is null")
    int claimFirstScheduledRun(@Param("id") UUID id, @Param("claimedAt") Instant claimedAt);
}
