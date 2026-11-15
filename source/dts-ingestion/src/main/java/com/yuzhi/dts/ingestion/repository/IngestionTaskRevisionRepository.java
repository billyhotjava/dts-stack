package com.yuzhi.dts.ingestion.repository;

import com.yuzhi.dts.ingestion.domain.IngestionTaskRevision;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface IngestionTaskRevisionRepository extends JpaRepository<IngestionTaskRevision, Long> {
    Optional<IngestionTaskRevision> findFirstByTaskIdAndStateOrderByRevisionNumberDesc(Long taskId, String state);

    Optional<IngestionTaskRevision> findFirstByTaskIdOrderByRevisionNumberDesc(Long taskId);

    @Query("select r.task.id from IngestionTaskRevision r where r.id = :revisionId")
    Optional<Long> findTaskIdById(@Param("revisionId") Long revisionId);

    List<IngestionTaskRevision> findAllByTaskIdOrderByRevisionNumberDesc(Long taskId);

    List<IngestionTaskRevision> findAllByTaskIdInOrderByTaskIdAscRevisionNumberDesc(Collection<Long> taskIds);

    List<IngestionTaskRevision> findTop50ByDagDeploymentStatusInOrderByDagDeploymentUpdatedAtAsc(Collection<String> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from IngestionTaskRevision r where r.task.id = :taskId order by r.revisionNumber desc")
    List<IngestionTaskRevision> findAllByTaskIdForUpdate(@Param("taskId") Long taskId);

    @Query("select coalesce(max(r.revisionNumber), 0) from IngestionTaskRevision r where r.task.id = :taskId")
    Integer findMaxRevisionNumber(@Param("taskId") Long taskId);
    @Query("""
        select coalesce(max(r.id),0) from IngestionTaskRevision r where r.state<>:legacyState
            and r.runtimeSnapshot is not null and r.runtimeSnapshotIv is not null
        """)
    long findMaxHistoryRevisionId(@Param("legacyState") String legacyState);

    @Query("""
        select r from IngestionTaskRevision r join fetch r.task
         where r.id>:afterId and r.id<=:throughId and r.state<>:legacyState
           and r.runtimeSnapshot is not null and r.runtimeSnapshotIv is not null order by r.id
        """)
    List<IngestionTaskRevision> findHistoryBatch(@Param("afterId") long afterId,
        @Param("throughId") long throughId, @Param("legacyState") String legacyState,
        org.springframework.data.domain.Pageable pageable);

}
