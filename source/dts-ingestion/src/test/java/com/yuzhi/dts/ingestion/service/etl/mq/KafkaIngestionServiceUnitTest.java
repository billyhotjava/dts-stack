package com.yuzhi.dts.ingestion.service.etl.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionMqCheckpoint;
import com.yuzhi.dts.ingestion.repository.IngestionMqCheckpointRepository;
import com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class KafkaIngestionServiceUnitTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private IngestionMqCheckpointRepository checkpointRepository;
    private PlatformTransactionManager transactionManager;
    private KafkaIngestionService service;

    @BeforeEach
    void setUp() {
        checkpointRepository = mock(IngestionMqCheckpointRepository.class);
        transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new KafkaIngestionService(
            checkpointRepository,
            mock(ManagedOdsTableWriter.class),
            mock(PlatformInfraClient.class),
            objectMapper
        );
        service.setTransactionManager(transactionManager);
    }

    @Test
    void pullBatchRejectsMissingTaskIdCleanly() {
        KafkaIngestionService.KafkaPullResult result = service.pullBatch(
            new KafkaIngestionService.KafkaPullRequest(
                null,
                new KafkaIngestionService.KafkaConnectionConfig(null, "kafka:9092", "orders", "g1", "PLAINTEXT", null, null, null, "latest", 1000),
                "public.ods_orders",
                null,
                100,
                1000,
                "JSON"
            )
        );
        assertThat(result.success()).isFalse();
        assertThat(result.errorCode()).isEqualTo("KAFKA_CONFIG_INVALID");
        assertThat(result.errorSummary()).contains("taskId");
    }

    @Test
    void recordCheckpointErrorWithoutPriorCheckpointStoresNegativeSentinelAndNeverOverridesLatest() {
        when(checkpointRepository.findByTaskIdAndTopicOrderByPartitionIdAsc(77L, "events")).thenReturn(List.of());
        when(checkpointRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordCheckpointError(77L, "events", "Broker timeout");

        ArgumentCaptor<IngestionMqCheckpoint> savedCaptor = ArgumentCaptor.forClass(IngestionMqCheckpoint.class);
        verify(checkpointRepository).save(savedCaptor.capture());
        verify(transactionManager).commit(any());

        IngestionMqCheckpoint saved = savedCaptor.getValue();
        assertThat(saved.getCommittedOffset()).isEqualTo(-1L);
        assertThat(saved.getLastErrorSummary()).isEqualTo("Broker timeout");

        // Subsequent loadSavedOffsets must ignore sentinel -1L so autoOffsetReset="latest" stays intact.
        when(checkpointRepository.findByTaskIdAndTopicOrderByPartitionIdAsc(77L, "events")).thenReturn(List.of(saved));
        assertThat(service.loadSavedOffsets(77L, "events")).isEmpty();
    }

    @Test
    void recordCheckpointErrorPreservesExistingCommittedOffset() {
        IngestionMqCheckpoint existing = new IngestionMqCheckpoint();
        existing.setTaskId(78L);
        existing.setTopic("events");
        existing.setPartitionId(0);
        existing.setCommittedOffset(42L);
        when(checkpointRepository.findByTaskIdAndTopicOrderByPartitionIdAsc(78L, "events")).thenReturn(List.of(existing));

        service.recordCheckpointError(78L, "events", "Transient write failure");

        assertThat(existing.getCommittedOffset()).isEqualTo(42L);
        assertThat(existing.getLastErrorSummary()).isEqualTo("Transient write failure");
        verify(checkpointRepository).save(existing);
        verify(transactionManager).commit(any());
    }

    @Test
    void commitOffsetsRunsInsideTransactionTemplate() {
        when(checkpointRepository.findByTaskIdAndTopicAndPartitionId(79L, "orders", 0)).thenReturn(Optional.empty());
        when(checkpointRepository.findByTaskIdAndTopicAndPartitionId(79L, "orders", 1)).thenReturn(Optional.empty());

        service.commitOffsets(79L, "orders", Map.of(0, 15L, 1, 20L), null);

        verify(transactionManager).getTransaction(any());
        verify(transactionManager).commit(any());
        verify(checkpointRepository, org.mockito.Mockito.times(2)).save(any());
    }

    @Test
    void kafkaJsonColumnTypeInferenceMapsNestedObjectsAndArraysToJsonb() throws Exception {
        assertThat(KafkaIngestionService.inferJsonColumnSqlType(objectMapper.readTree("{\"k\":\"v\"}"))).isEqualTo("JSONB");
        assertThat(KafkaIngestionService.inferJsonColumnSqlType(objectMapper.readTree("[1,2,3]"))).isEqualTo("JSONB");
        assertThat(KafkaIngestionService.inferJsonColumnSqlType(objectMapper.readTree("42"))).isEqualTo("BIGINT");
        assertThat(KafkaIngestionService.inferJsonColumnSqlType(objectMapper.readTree("12.5"))).isEqualTo("DOUBLE PRECISION");
        assertThat(KafkaIngestionService.inferJsonColumnSqlType(objectMapper.readTree("true"))).isEqualTo("BOOLEAN");
        assertThat(KafkaIngestionService.inferJsonColumnSqlType(objectMapper.readTree("\"abc\""))).isEqualTo("TEXT");

        assertThat(KafkaIngestionService.mergeSqlTypes("BIGINT", "DOUBLE PRECISION")).isEqualTo("DOUBLE PRECISION");
        assertThat(KafkaIngestionService.mergeSqlTypes("JSONB", "JSONB")).isEqualTo("JSONB");
        assertThat(KafkaIngestionService.mergeSqlTypes("JSONB", "TEXT")).isEqualTo("TEXT");
    }
}
