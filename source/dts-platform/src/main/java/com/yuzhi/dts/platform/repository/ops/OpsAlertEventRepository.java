package com.yuzhi.dts.platform.repository.ops;

import com.yuzhi.dts.platform.domain.ops.OpsAlertEvent;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface OpsAlertEventRepository extends JpaRepository<OpsAlertEvent, UUID> {
    List<OpsAlertEvent> findAllByOrderByOccurredAtDesc(Pageable pageable);

    @Query(
        """
        select e from OpsAlertEvent e
        where (cast(:status as text) is null or upper(e.status) = :status)
          and (cast(:severity as text) is null or upper(e.severity) = :severity)
          and (cast(:metricType as text) is null or upper(e.metricType) = :metricType)
        order by e.occurredAt desc
        """
    )
    List<OpsAlertEvent> findByFiltersOrderByOccurredAtDesc(
        @Param("status") String status,
        @Param("severity") String severity,
        @Param("metricType") String metricType,
        Pageable pageable
    );

    boolean existsByRuleIdAndStatus(UUID ruleId, String status);

    List<OpsAlertEvent> findByRuleIdAndStatusIn(UUID ruleId, Collection<String> statuses);
}
