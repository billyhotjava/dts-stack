package com.yuzhi.dts.ingestion.service.etl.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionMqCheckpoint;
import com.yuzhi.dts.ingestion.repository.IngestionMqCheckpointRepository;
import com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.config.SslConfigs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class KafkaIngestionServiceUnitTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private IngestionMqCheckpointRepository checkpointRepository;
    private ManagedOdsTableWriter odsTableWriter;
    private PlatformInfraClient platformInfraClient;
    private PlatformTransactionManager transactionManager;
    private Consumer<String, String> mockConsumer;
    private KafkaIngestionService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        checkpointRepository = mock(IngestionMqCheckpointRepository.class);
        odsTableWriter = mock(ManagedOdsTableWriter.class);
        platformInfraClient = mock(PlatformInfraClient.class);
        transactionManager = mock(PlatformTransactionManager.class);
        mockConsumer = mock(Consumer.class);
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(odsTableWriter.parseAndValidateTarget(any())).thenAnswer(inv -> {
            String raw = inv.getArgument(0, String.class);
            String[] parts = raw.split("\\.", 2);
            return parts.length == 2
                ? new ManagedOdsTableWriter.TableRef(parts[0], parts[1])
                : new ManagedOdsTableWriter.TableRef("public", raw);
        });
        when(odsTableWriter.sanitizeColumnName(any(), any(Integer.class), any())).thenAnswer(inv ->
            inv.getArgument(0, String.class).trim().toLowerCase()
        );
        service = new KafkaIngestionService(
            checkpointRepository,
            odsTableWriter,
            platformInfraClient,
            objectMapper
        ) {
            @Override
            Consumer<String, String> createConsumer(Properties props) {
                return mockConsumer;
            }
        };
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

    @Test
    @SuppressWarnings("unchecked")
    void pullBatchUsesDefaultOffsetDoNothingWhenPrimaryKeyColumnsEmpty() throws Exception {
        TopicPartition tp = new TopicPartition("orders", 0);
        when(checkpointRepository.findByTaskIdAndTopicOrderByPartitionIdAsc(101L, "orders")).thenReturn(List.of());
        when(checkpointRepository.findByTaskIdAndTopicAndPartitionId(101L, "orders", 0)).thenReturn(Optional.empty());
        when(mockConsumer.partitionsFor(eq("orders"), any(Duration.class)))
            .thenReturn(List.of(new PartitionInfo("orders", 0, null, null, null)));
        ConsumerRecords<String, String> batch = new ConsumerRecords<>(
            Map.of(
                tp,
                List.of(
                    new ConsumerRecord<>("orders", 0, 10L, "k1", "{\"order_id\":\"O-1\",\"status\":\"NEW\"}"),
                    new ConsumerRecord<>("orders", 0, 11L, "k1", "{\"order_id\":\"O-1\",\"status\":\"PAID\"}")
                )
            )
        );
        when(mockConsumer.poll(any(Duration.class))).thenReturn(batch).thenReturn(ConsumerRecords.empty());
        when(odsTableWriter.writeRows(any(), eq("ods.orders"), anyList(), anyList(), eq(false), anyList(), any()))
            .thenReturn(2L);

        KafkaIngestionService.KafkaPullResult result = service.pullBatch(
            new KafkaIngestionService.KafkaPullRequest(
                101L,
                new KafkaIngestionService.KafkaConnectionConfig(
                    null, "kafka:9092", "orders", "g1", "PLAINTEXT", null, null, null, "earliest", 1000
                ),
                "ods.orders",
                null,
                100,
                1000,
                "JSON"
            )
        );

        assertThat(result.success()).isTrue();
        assertThat(result.fetchedRows()).isEqualTo(2L);
        assertThat(result.writtenRows()).isEqualTo(2L);

        ArgumentCaptor<List<String>> conflictCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<List<List<Object>>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        verify(odsTableWriter).writeRows(
            any(),
            eq("ods.orders"),
            anyList(),
            rowsCaptor.capture(),
            eq(false),
            conflictCaptor.capture(),
            eq(ManagedOdsTableWriter.ConflictMode.DO_NOTHING)
        );
        assertThat(conflictCaptor.getValue()).containsExactly("_mq_topic", "_mq_partition", "_mq_offset");
        assertThat(rowsCaptor.getValue()).hasSize(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void pullBatchUsesBusinessKeyDoUpdateUpsertAndDeduplicatesWithinBatchWhenPrimaryKeyColumnsConfigured() throws Exception {
        TopicPartition tp = new TopicPartition("orders", 0);
        when(checkpointRepository.findByTaskIdAndTopicOrderByPartitionIdAsc(102L, "orders")).thenReturn(List.of());
        when(checkpointRepository.findByTaskIdAndTopicAndPartitionId(102L, "orders", 0)).thenReturn(Optional.empty());
        when(mockConsumer.partitionsFor(eq("orders"), any(Duration.class)))
            .thenReturn(List.of(new PartitionInfo("orders", 0, null, null, null)));
        ConsumerRecords<String, String> batch = new ConsumerRecords<>(
            Map.of(
                tp,
                List.of(
                    new ConsumerRecord<>("orders", 0, 10L, "k1", "{\"tenant_id\":\"T1\",\"order_id\":\"O-1\",\"status\":\"NEW\"}"),
                    new ConsumerRecord<>("orders", 0, 11L, "k1", "{\"tenant_id\":\"T1\",\"order_id\":\"O-1\",\"status\":\"PAID\"}"),
                    new ConsumerRecord<>("orders", 0, 12L, "k2", "{\"tenant_id\":\"T1\",\"order_id\":\"O-2\",\"status\":\"NEW\"}")
                )
            )
        );
        when(mockConsumer.poll(any(Duration.class))).thenReturn(batch).thenReturn(ConsumerRecords.empty());
        when(odsTableWriter.writeRows(any(), eq("ods.orders"), anyList(), anyList(), eq(false), anyList(), any()))
            .thenReturn(2L);

        KafkaIngestionService.KafkaPullResult result = service.pullBatch(
            new KafkaIngestionService.KafkaPullRequest(
                102L,
                new KafkaIngestionService.KafkaConnectionConfig(
                    null, "kafka:9092", "orders", "g1", "PLAINTEXT", null, null, null, "earliest", 1000
                ),
                "ods.orders",
                null,
                100,
                1000,
                "JSON",
                List.of("tenant_id, order_id")
            )
        );

        assertThat(result.success()).isTrue();
        assertThat(result.fetchedRows()).isEqualTo(3L);
        assertThat(result.writtenRows()).isEqualTo(2L);

        ArgumentCaptor<List<String>> conflictCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<List<List<Object>>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        verify(odsTableWriter).writeRows(
            any(),
            eq("ods.orders"),
            anyList(),
            rowsCaptor.capture(),
            eq(false),
            conflictCaptor.capture(),
            eq(ManagedOdsTableWriter.ConflictMode.DO_UPDATE)
        );
        assertThat(conflictCaptor.getValue()).containsExactly("tenant_id", "order_id");
        // Within-batch duplicate for (T1, O-1) collapsed keeping latest offset 11 (status=PAID)
        assertThat(rowsCaptor.getValue()).hasSize(2);
        assertThat(rowsCaptor.getValue().get(0)).contains("T1", "O-1", "PAID", 11L);
        assertThat(rowsCaptor.getValue().get(1)).contains("T1", "O-2", "NEW", 12L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void pullBatchFallsBackToOffsetDoNothingWhenConfiguredPrimaryKeyMissingFromSchema() throws Exception {
        TopicPartition tp = new TopicPartition("orders", 0);
        when(checkpointRepository.findByTaskIdAndTopicOrderByPartitionIdAsc(103L, "orders")).thenReturn(List.of());
        when(checkpointRepository.findByTaskIdAndTopicAndPartitionId(103L, "orders", 0)).thenReturn(Optional.empty());
        when(mockConsumer.partitionsFor(eq("orders"), any(Duration.class)))
            .thenReturn(List.of(new PartitionInfo("orders", 0, null, null, null)));
        ConsumerRecords<String, String> batch = new ConsumerRecords<>(
            Map.of(
                tp,
                List.of(new ConsumerRecord<>("orders", 0, 20L, "k1", "{\"order_id\":\"O-1\"}"))
            )
        );
        when(mockConsumer.poll(any(Duration.class))).thenReturn(batch).thenReturn(ConsumerRecords.empty());
        when(odsTableWriter.writeRows(any(), eq("ods.orders"), anyList(), anyList(), anyBoolean(), anyList(), any()))
            .thenReturn(1L);

        KafkaIngestionService.KafkaPullResult result = service.pullBatch(
            new KafkaIngestionService.KafkaPullRequest(
                103L,
                new KafkaIngestionService.KafkaConnectionConfig(
                    null, "kafka:9092", "orders", "g1", "PLAINTEXT", null, null, null, "earliest", 1000
                ),
                "ods.orders",
                null,
                100,
                1000,
                "JSON",
                List.of("non_existent_pk")
            )
        );

        assertThat(result.success()).isTrue();
        ArgumentCaptor<List<String>> conflictCaptor = ArgumentCaptor.forClass(List.class);
        verify(odsTableWriter).writeRows(
            any(),
            eq("ods.orders"),
            anyList(),
            anyList(),
            eq(false),
            conflictCaptor.capture(),
            eq(ManagedOdsTableWriter.ConflictMode.DO_NOTHING)
        );
        assertThat(conflictCaptor.getValue()).containsExactly("_mq_topic", "_mq_partition", "_mq_offset");
    }

    @Test
    void buildConsumerAndAdminPropertiesPassThroughSslTruststoreAndKeystoreForSslAndSaslSslOnly() {
        KafkaIngestionService.KafkaConnectionConfig saslSsl = new KafkaIngestionService.KafkaConnectionConfig(
            null,
            "kafka-ssl:9093",
            "orders",
            "g-ssl",
            "SASL_SSL",
            "SCRAM-SHA-256",
            "alice",
            "s3cr3t",
            "earliest",
            5000,
            "/etc/kafka/truststore.jks",
            "trust-pass",
            "/etc/kafka/keystore.jks",
            "key-store-pass",
            "key-pass",
            ""
        );
        Properties consumerProps = service.buildConsumerProperties(saslSsl, 200, 5000, "g-ssl");
        assertThat(consumerProps.getProperty(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG)).isEqualTo("SASL_SSL");
        assertThat(consumerProps.getProperty(SaslConfigs.SASL_MECHANISM)).isEqualTo("SCRAM-SHA-256");
        assertThat(consumerProps.getProperty(SaslConfigs.SASL_JAAS_CONFIG)).contains("ScramLoginModule");
        assertThat(consumerProps.getProperty(SslConfigs.SSL_TRUSTSTORE_LOCATION_CONFIG)).isEqualTo("/etc/kafka/truststore.jks");
        assertThat(consumerProps.getProperty(SslConfigs.SSL_TRUSTSTORE_PASSWORD_CONFIG)).isEqualTo("trust-pass");
        assertThat(consumerProps.getProperty(SslConfigs.SSL_KEYSTORE_LOCATION_CONFIG)).isEqualTo("/etc/kafka/keystore.jks");
        assertThat(consumerProps.getProperty(SslConfigs.SSL_KEYSTORE_PASSWORD_CONFIG)).isEqualTo("key-store-pass");
        assertThat(consumerProps.getProperty(SslConfigs.SSL_KEY_PASSWORD_CONFIG)).isEqualTo("key-pass");
        assertThat(consumerProps.getProperty(SslConfigs.SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG)).isEqualTo("");

        Properties adminProps = service.buildAdminProperties(saslSsl, 5000);
        assertThat(adminProps.getProperty(SslConfigs.SSL_TRUSTSTORE_LOCATION_CONFIG)).isEqualTo("/etc/kafka/truststore.jks");
        assertThat(adminProps.getProperty(SslConfigs.SSL_KEYSTORE_LOCATION_CONFIG)).isEqualTo("/etc/kafka/keystore.jks");

        KafkaIngestionService.KafkaConnectionConfig sslOnly = new KafkaIngestionService.KafkaConnectionConfig(
            null,
            "kafka-ssl:9093",
            "orders",
            "g-ssl",
            "SSL",
            null,
            null,
            null,
            "earliest",
            5000,
            "/etc/kafka/ca.jks",
            "ca-pass",
            null,
            null,
            null,
            "https"
        );
        Properties sslProps = service.buildConsumerProperties(sslOnly, 100, 3000, "g-ssl");
        assertThat(sslProps.getProperty(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG)).isEqualTo("SSL");
        assertThat(sslProps.getProperty(SslConfigs.SSL_TRUSTSTORE_LOCATION_CONFIG)).isEqualTo("/etc/kafka/ca.jks");
        assertThat(sslProps.getProperty(SslConfigs.SSL_TRUSTSTORE_PASSWORD_CONFIG)).isEqualTo("ca-pass");
        assertThat(sslProps.getProperty(SslConfigs.SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG)).isEqualTo("https");
        assertThat(sslProps.containsKey(SslConfigs.SSL_KEYSTORE_LOCATION_CONFIG)).isFalse();

        KafkaIngestionService.KafkaConnectionConfig plaintext = new KafkaIngestionService.KafkaConnectionConfig(
            null,
            "kafka:9092",
            "orders",
            "g-plain",
            "PLAINTEXT",
            null,
            null,
            null,
            "earliest",
            5000,
            "/etc/kafka/ignored.jks",
            "ignored",
            null,
            null,
            null,
            "https"
        );
        Properties plainProps = service.buildConsumerProperties(plaintext, 100, 3000, "g-plain");
        assertThat(plainProps.containsKey(SslConfigs.SSL_TRUSTSTORE_LOCATION_CONFIG)).isFalse();
        assertThat(plainProps.containsKey(SslConfigs.SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG)).isFalse();
    }

    @Test
    void pullBatchResolvesSslPropertiesAndPrimaryKeysFromManagedDataSource() throws Exception {
        UUID sourceId = UUID.randomUUID();
        PlatformInfraClient.DataSourceDetail detail = new PlatformInfraClient.DataSourceDetail(
            sourceId,
            "kafka-ssl-src",
            "kafka",
            "kafka-ssl:9093",
            "alice",
            null,
            null,
            Map.of(
                "bootstrapServers", "kafka-ssl:9093",
                "topic", "orders",
                "securityProtocol", "SASL_SSL",
                "saslMechanism", "PLAIN",
                "sslTruststoreLocation", "/certs/trust.jks",
                "sslKeystoreLocation", "/certs/key.jks",
                "primaryKeyColumns", "order_id"
            ),
            Map.of(
                "saslPassword", "p1",
                "sslTruststorePassword", "tp1",
                "sslKeystorePassword", "kp1",
                "sslKeyPassword", "pk1"
            ),
            "ACTIVE"
        );
        when(platformInfraClient.fetchDataSourceDetail(sourceId)).thenReturn(detail);

        Properties[] capturedProps = new Properties[1];
        KafkaIngestionService inspectingService = new KafkaIngestionService(
            checkpointRepository,
            odsTableWriter,
            platformInfraClient,
            objectMapper
        ) {
            @Override
            Consumer<String, String> createConsumer(Properties props) {
                capturedProps[0] = props;
                return mockConsumer;
            }
        };
        inspectingService.setTransactionManager(transactionManager);

        TopicPartition tp = new TopicPartition("orders", 0);
        when(checkpointRepository.findByTaskIdAndTopicOrderByPartitionIdAsc(104L, "orders")).thenReturn(List.of());
        when(checkpointRepository.findByTaskIdAndTopicAndPartitionId(104L, "orders", 0)).thenReturn(Optional.empty());
        when(mockConsumer.partitionsFor(eq("orders"), any(Duration.class)))
            .thenReturn(List.of(new PartitionInfo("orders", 0, null, null, null)));
        ConsumerRecords<String, String> batch = new ConsumerRecords<>(
            Map.of(tp, List.of(new ConsumerRecord<>("orders", 0, 1L, "k1", "{\"order_id\":\"O-9\",\"amt\":10}")))
        );
        when(mockConsumer.poll(any(Duration.class))).thenReturn(batch).thenReturn(ConsumerRecords.empty());
        when(odsTableWriter.writeRows(any(), eq("ods.orders"), anyList(), anyList(), eq(false), anyList(), any()))
            .thenReturn(1L);

        KafkaIngestionService.KafkaPullResult res = inspectingService.pullBatch(
            new KafkaIngestionService.KafkaPullRequest(
                104L,
                new KafkaIngestionService.KafkaConnectionConfig(
                    sourceId, null, null, null, null, null, null, null, "earliest", 2000
                ),
                "ods.orders",
                null,
                50,
                2000,
                "JSON"
            )
        );

        assertThat(res.success()).isTrue();
        assertThat(capturedProps[0].getProperty(SslConfigs.SSL_TRUSTSTORE_LOCATION_CONFIG)).isEqualTo("/certs/trust.jks");
        assertThat(capturedProps[0].getProperty(SslConfigs.SSL_TRUSTSTORE_PASSWORD_CONFIG)).isEqualTo("tp1");
        assertThat(capturedProps[0].getProperty(SslConfigs.SSL_KEYSTORE_LOCATION_CONFIG)).isEqualTo("/certs/key.jks");
        assertThat(capturedProps[0].getProperty(SslConfigs.SSL_KEYSTORE_PASSWORD_CONFIG)).isEqualTo("kp1");
        assertThat(capturedProps[0].getProperty(SslConfigs.SSL_KEY_PASSWORD_CONFIG)).isEqualTo("pk1");
        verify(odsTableWriter).writeRows(
            any(),
            eq("ods.orders"),
            anyList(),
            anyList(),
            eq(false),
            eq(List.of("order_id")),
            eq(ManagedOdsTableWriter.ConflictMode.DO_UPDATE)
        );
    }
}
