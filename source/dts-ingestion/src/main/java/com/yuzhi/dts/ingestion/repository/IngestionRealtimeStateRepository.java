package com.yuzhi.dts.ingestion.repository;

import com.yuzhi.dts.ingestion.domain.IngestionRealtimeState;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface IngestionRealtimeStateRepository extends JpaRepository<IngestionRealtimeState, Long> {

    Optional<IngestionRealtimeState> findByTaskId(Long taskId);

    List<IngestionRealtimeState> findByStatusIgnoreCaseOrderByTaskIdAsc(String status);

    List<IngestionRealtimeState> findAllByOrderByTaskIdAsc();
}
