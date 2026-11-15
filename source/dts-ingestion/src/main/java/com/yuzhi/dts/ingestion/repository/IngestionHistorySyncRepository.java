package com.yuzhi.dts.ingestion.repository;

import com.yuzhi.dts.ingestion.domain.IngestionHistorySync;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IngestionHistorySyncRepository extends JpaRepository<IngestionHistorySync, Long> {
    Optional<IngestionHistorySync> findByTaskIdAndSourceKey(Long taskId, String sourceKey);

    interface Summary {
        Long getSources();
        Long getFailed();
        Long getScanning();
        Long getUnconfigured();
        Long getUnbound();
        Long getPaused();
        Instant getCheckedAt();
    }

    @Query(value = """
        select count(*) as sources, count(*) filter (where status='FAILED') as failed,
               count(*) filter (where status='SCANNING') as scanning,
               count(*) filter (where status='NOT_CONFIGURED') as unconfigured,
               count(*) filter (where status='RUNTIME_BINDING_REQUIRED') as unbound,
               count(*) filter (where status='SOURCE_DISABLED') as paused,
               max(checked_at) as "checkedAt"
          from ingestion_history_sync where task_id=:taskId
        """, nativeQuery = true)
    Summary summarize(@Param("taskId") Long taskId);

    @Modifying
    @Query(value = """
        insert into ingestion_history_sync(task_id,source_key,dag_id,status,checked_at,next_offset,scan_through)
        values (:taskId,:sourceKey,:dagId,:status,:checkedAt,:nextOffset,:scanThrough)
        on conflict(task_id,source_key) do update set dag_id=excluded.dag_id,status=excluded.status,checked_at=excluded.checked_at,
            next_offset=excluded.next_offset,scan_through=excluded.scan_through
        """, nativeQuery = true)
    int recordPage(@Param("taskId") Long taskId, @Param("sourceKey") String sourceKey, @Param("dagId") String dagId,
        @Param("status") String status, @Param("checkedAt") Instant checkedAt,
        @Param("nextOffset") int nextOffset, @Param("scanThrough") Instant scanThrough);

    @Modifying
    @Query(value = """
        insert into ingestion_history_sync(task_id,source_key,dag_id,status,checked_at,next_offset)
        values (:taskId,:sourceKey,:dagId,:status,:checkedAt,0)
        on conflict(task_id,source_key) do update set
            dag_id=coalesce(excluded.dag_id,ingestion_history_sync.dag_id),status=excluded.status,checked_at=excluded.checked_at
        """, nativeQuery = true)
    int recordUnavailable(@Param("taskId") Long taskId, @Param("sourceKey") String sourceKey, @Param("dagId") String dagId,
        @Param("status") String status, @Param("checkedAt") Instant checkedAt);
}
