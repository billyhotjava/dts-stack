package com.yuzhi.dts.ingestion.repository;

import com.yuzhi.dts.ingestion.domain.IngestionMqCheckpoint;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface IngestionMqCheckpointRepository extends JpaRepository<IngestionMqCheckpoint, Long> {

    List<IngestionMqCheckpoint> findByTaskIdAndTopicOrderByPartitionIdAsc(Long taskId, String topic);

    List<IngestionMqCheckpoint> findByTaskIdOrderByTopicAscPartitionIdAsc(Long taskId);

    Optional<IngestionMqCheckpoint> findByTaskIdAndTopicAndPartitionId(Long taskId, String topic, Integer partitionId);
}
