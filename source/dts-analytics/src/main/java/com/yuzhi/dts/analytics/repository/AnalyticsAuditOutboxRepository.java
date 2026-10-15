package com.yuzhi.dts.analytics.repository;

import com.yuzhi.dts.analytics.domain.AnalyticsAuditOutboxEvent;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface AnalyticsAuditOutboxRepository extends JpaRepository<AnalyticsAuditOutboxEvent, UUID> {

    Optional<AnalyticsAuditOutboxEvent> findByEventId(String eventId);

    List<AnalyticsAuditOutboxEvent> findTop50ByStatusInAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
        Collection<String> statuses,
        Instant nextAttemptAt
    );

    long countByStatus(String status);

    Optional<AnalyticsAuditOutboxEvent> findFirstByStatusInOrderByCreatedAtAsc(Collection<String> statuses);

    @Modifying
    @Transactional
    @Query("delete from AnalyticsAuditOutboxEvent e where e.status = 'SENT' and e.sentAt < :cutoff")
    int purgeSentBefore(@Param("cutoff") Instant cutoff);
}
