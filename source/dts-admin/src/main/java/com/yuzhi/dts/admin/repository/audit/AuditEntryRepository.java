package com.yuzhi.dts.admin.repository.audit;

import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface AuditEntryRepository extends JpaRepository<AuditEntry, Long>, JpaSpecificationExecutor<AuditEntry> {
    Optional<AuditEntry> findByIngestProducerAndIngestEventId(String ingestProducer, String ingestEventId);

    @Query("select distinct lower(e.moduleKey) from AuditEntry e where e.moduleKey is not null and e.moduleKey <> '' order by lower(e.moduleKey)")
    List<String> findDistinctModuleKeys();

    @EntityGraph(attributePaths = { "targets", "details" })
    @Query("select e from AuditEntry e where e.id = :id")
    Optional<AuditEntry> findDetailedById(@Param("id") Long id);

    /**
     * Delete audit_entry_target rows whose parent entry is older than the cutoff.
     * Limits deleted child rows directly so every batch advances without waiting for parent deletion.
     */
    @Transactional
    @Modifying
    @Query(
        value = "DELETE FROM audit_entry_target WHERE id IN " +
                "(SELECT t.id FROM audit_entry_target t JOIN audit_entry e ON e.id = t.entry_id " +
                "WHERE e.occurred_at < :cutoff ORDER BY t.id LIMIT :limit)",
        nativeQuery = true
    )
    int deleteTargetsByCutoff(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    /**
     * Delete audit_entry_detail rows whose parent entry is older than the cutoff.
     */
    @Transactional
    @Modifying
    @Query(
        value = "DELETE FROM audit_entry_detail WHERE id IN " +
                "(SELECT d.id FROM audit_entry_detail d JOIN audit_entry e ON e.id = d.entry_id " +
                "WHERE e.occurred_at < :cutoff ORDER BY d.id LIMIT :limit)",
        nativeQuery = true
    )
    int deleteDetailsByCutoff(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    /**
     * Delete audit_entry rows older than the cutoff, limited by batch size.
     * Must be called AFTER child rows (targets, details) have been removed.
     */
    @Transactional
    @Modifying
    @Query(
        value = "DELETE FROM audit_entry WHERE id IN " +
                "(SELECT id FROM audit_entry WHERE occurred_at < :cutoff LIMIT :limit)",
        nativeQuery = true
    )
    int deleteEntriesByCutoff(@Param("cutoff") Instant cutoff, @Param("limit") int limit);
}
