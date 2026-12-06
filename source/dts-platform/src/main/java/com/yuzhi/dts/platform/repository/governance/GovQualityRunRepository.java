package com.yuzhi.dts.platform.repository.governance;

import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface GovQualityRunRepository extends JpaRepository<GovQualityRun, UUID> {
    List<GovQualityRun> findByDatasetId(UUID datasetId, Pageable pageable);
    List<GovQualityRun> findByRuleId(UUID ruleId, Pageable pageable);
    List<GovQualityRun> findByRuleIdAndAlertStatus(UUID ruleId, String alertStatus);
    List<GovQualityRun> findByRuleIdAndDatasetIdAndAlertStatus(UUID ruleId, UUID datasetId, String alertStatus);
    long countByDatasetId(UUID datasetId);
    List<GovQualityRun> findByCreatedDateAfterOrderByCreatedDateAsc(Instant since);
    Optional<GovQualityRun> findFirstByDatasetIdOrderByCreatedDateDesc(UUID datasetId);
    long countByRuleIdAndCreatedDateAfter(UUID ruleId, Instant since);

    List<GovQualityRun> findTop100ByStatusOrderByCreatedDateDesc(String status);

    @Query("select r from GovQualityRun r where upper(coalesce(r.triggerType, '')) <> 'DRY_RUN' order by r.createdDate desc")
    List<GovQualityRun> findLatestNonDryRuns(Pageable pageable);

    long countByDatasetIdNotIn(java.util.Collection<UUID> datasetIds);

    List<GovQualityRun> findByDatasetIdNotIn(java.util.Collection<UUID> datasetIds, Pageable pageable);

    List<GovQualityRun> findByDatasetIdAndFinishedAtAfterOrderByFinishedAtAsc(UUID datasetId, Instant since);

    List<GovQualityRun> findByTriggerRefOrderByCreatedDateAsc(String triggerRef);

    List<GovQualityRun> findByTriggerRefStartingWithOrderByCreatedDateAsc(String triggerRefPrefix);

    @EntityGraph(attributePaths = { "rule", "ruleVersion", "binding" })
    List<GovQualityRun> findByJobIdOrderByCreatedDateAsc(UUID jobId);
}
