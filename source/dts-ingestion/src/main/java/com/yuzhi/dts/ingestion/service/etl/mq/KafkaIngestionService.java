package com.yuzhi.dts.ingestion.service.etl.mq;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionMqCheckpoint;
import com.yuzhi.dts.ingestion.repository.IngestionMqCheckpointRepository;
import com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import com.yuzhi.dts.ingestion.service.security.IngestionSensitiveConfigSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.DescribeTopicsOptions;
import org.apache.kafka.clients.admin.ListTopicsOptions;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.config.SslConfigs;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * Lightweight Kafka connector service providing broker connectivity tests,
 * message sampling preview, and idempotent micro-batch ODS landing with DB checkpoints.
 */
@Service
public class KafkaIngestionService {

    private static final Logger LOG = LoggerFactory.getLogger(KafkaIngestionService.class);
    private static final int DEFAULT_TIMEOUT_MS = 5_000;
    private static final int MIN_TIMEOUT_MS = 500;
    private static final int MAX_TIMEOUT_MS = 30_000;
    private static final int DEFAULT_PREVIEW_LIMIT = 10;
    private static final int MAX_PREVIEW_LIMIT = 100;
    private static final int DEFAULT_BATCH_SIZE = 500;
    private static final int MAX_BATCH_SIZE = 10_000;
    private static final int MAX_TOPICS_LISTED = 100;

    private final IngestionMqCheckpointRepository checkpointRepository;
    private final ManagedOdsTableWriter odsTableWriter;
    private final PlatformInfraClient platformInfraClient;
    private final ObjectMapper objectMapper;
    private TransactionTemplate txTemplate;

    @Autowired
    public KafkaIngestionService(
        IngestionMqCheckpointRepository checkpointRepository,
        ManagedOdsTableWriter odsTableWriter,
        PlatformInfraClient platformInfraClient,
        ObjectMapper objectMapper
    ) {
        this.checkpointRepository = checkpointRepository;
        this.odsTableWriter = odsTableWriter;
        this.platformInfraClient = platformInfraClient;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    @Autowired(required = false)
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.txTemplate = transactionManager == null ? null : new TransactionTemplate(transactionManager);
    }

    public record KafkaConnectionConfig(
        UUID sourceDataSourceId,
        String bootstrapServers,
        String topic,
        String consumerGroup,
        String securityProtocol,
        String saslMechanism,
        String saslUsername,
        String saslPassword,
        String autoOffsetReset,
        Integer timeoutMs,
        String sslTruststoreLocation,
        String sslTruststorePassword,
        String sslKeystoreLocation,
        String sslKeystorePassword,
        String sslKeyPassword,
        String sslEndpointIdentificationAlgorithm
    ) {
        public KafkaConnectionConfig(
            UUID sourceDataSourceId,
            String bootstrapServers,
            String topic,
            String consumerGroup,
            String securityProtocol,
            String saslMechanism,
            String saslUsername,
            String saslPassword,
            String autoOffsetReset,
            Integer timeoutMs
        ) {
            this(
                sourceDataSourceId,
                bootstrapServers,
                topic,
                consumerGroup,
                securityProtocol,
                saslMechanism,
                saslUsername,
                saslPassword,
                autoOffsetReset,
                timeoutMs,
                null,
                null,
                null,
                null,
                null,
                null
            );
        }
    }

    public record KafkaTestResult(
        boolean connected,
        String bootstrapServers,
        List<String> topics,
        boolean topicExists,
        Integer partitionCount,
        long elapsedMs,
        String message,
        String errorCode
    ) {}

    public record KafkaPreviewMessage(
        String topic,
        int partition,
        long offset,
        long timestamp,
        String key,
        Object parsedPayload,
        String rawValue,
        boolean validJson
    ) {}

    public record KafkaPreviewResult(
        boolean success,
        String topic,
        int partitionCount,
        int messageCount,
        List<String> inferredColumns,
        List<KafkaPreviewMessage> messages,
        long elapsedMs,
        String message,
        String errorCode
    ) {}

    public record KafkaPullRequest(
        Long taskId,
        KafkaConnectionConfig connection,
        String targetTable,
        UUID targetDataSourceId,
        Integer maxBatchSize,
        Integer pollTimeoutMs,
        String dataFormat,
        List<String> primaryKeyColumns
    ) {
        public KafkaPullRequest(
            Long taskId,
            KafkaConnectionConfig connection,
            String targetTable,
            UUID targetDataSourceId,
            Integer maxBatchSize,
            Integer pollTimeoutMs,
            String dataFormat
        ) {
            this(taskId, connection, targetTable, targetDataSourceId, maxBatchSize, pollTimeoutMs, dataFormat, null);
        }
    }

    public record KafkaPullResult(
        boolean success,
        Long taskId,
        String topic,
        String targetTable,
        long fetchedRows,
        long writtenRows,
        int errorRows,
        Map<Integer, Long> committedOffsets,
        long elapsedMs,
        String errorSummary,
        String errorCode
    ) {}

    public record MqCheckpointDTO(
        Long id,
        Long taskId,
        String topic,
        Integer partitionId,
        Long committedOffset,
        String lastErrorSummary,
        Instant updatedAt
    ) {}

    public KafkaTestResult testConnection(KafkaConnectionConfig rawConfig) {
        Instant startedAt = Instant.now();
        KafkaConnectionConfig config;
        try {
            config = resolveConnection(rawConfig);
        } catch (IllegalArgumentException ex) {
            return new KafkaTestResult(
                false,
                rawConfig == null ? null : rawConfig.bootstrapServers(),
                List.of(),
                false,
                null,
                elapsedMs(startedAt),
                safeError(ex.getMessage()),
                "KAFKA_CONFIG_INVALID"
            );
        }

        int timeoutMs = clampTimeout(config.timeoutMs());
        Properties props = buildAdminProperties(config, timeoutMs);
        try (AdminClient admin = AdminClient.create(props)) {
            Set<String> allTopics = admin.listTopics(new ListTopicsOptions().timeoutMs(timeoutMs))
                .names()
                .get(timeoutMs, TimeUnit.MILLISECONDS);
            List<String> sortedTopics = allTopics.stream()
                .filter(name -> name != null && !name.startsWith("__"))
                .sorted()
                .limit(MAX_TOPICS_LISTED)
                .toList();

            boolean topicExists = false;
            Integer partitionCount = null;
            if (StringUtils.hasText(config.topic())) {
                String topicName = config.topic().trim();
                topicExists = allTopics.contains(topicName);
                if (topicExists) {
                    Map<String, TopicDescription> descriptions = admin
                        .describeTopics(List.of(topicName), new DescribeTopicsOptions().timeoutMs(timeoutMs))
                        .allTopicNames()
                        .get(timeoutMs, TimeUnit.MILLISECONDS);
                    TopicDescription desc = descriptions.get(topicName);
                    if (desc != null && desc.partitions() != null) {
                        partitionCount = desc.partitions().size();
                    }
                }
            }
            String message = StringUtils.hasText(config.topic())
                ? (topicExists
                    ? "Kafka 连通正常，Topic 存在（分区数: " + partitionCount + "）"
                    : "Kafka 集群连通正常，但未找到 Topic: " + config.topic().trim())
                : "Kafka 集群连通正常，发现 " + sortedTopics.size() + " 个 Topic";
            return new KafkaTestResult(
                true,
                config.bootstrapServers(),
                sortedTopics,
                topicExists,
                partitionCount,
                elapsedMs(startedAt),
                message,
                null
            );
        } catch (TimeoutException ex) {
            LOG.warn("Kafka connectivity test timed out: brokers={}", config.bootstrapServers());
            return new KafkaTestResult(
                false,
                config.bootstrapServers(),
                List.of(),
                false,
                null,
                elapsedMs(startedAt),
                "连接 Kafka Broker 超时（" + timeoutMs + "ms），请检查地址、端口及网络连通性",
                "KAFKA_TIMEOUT"
            );
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
            LOG.warn("Kafka connectivity test failed: brokers={}, error={}", config.bootstrapServers(), safeError(cause.getMessage()));
            return new KafkaTestResult(
                false,
                config.bootstrapServers(),
                List.of(),
                false,
                null,
                elapsedMs(startedAt),
                "Kafka 连通测试失败: " + safeError(cause.getMessage()),
                classifyKafkaError(cause)
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new KafkaTestResult(
                false,
                config.bootstrapServers(),
                List.of(),
                false,
                null,
                elapsedMs(startedAt),
                "Kafka 连通测试被中断",
                "KAFKA_INTERRUPTED"
            );
        } catch (Exception ex) {
            LOG.warn("Kafka connectivity test error: brokers={}, error={}", config.bootstrapServers(), safeError(ex.getMessage()));
            return new KafkaTestResult(
                false,
                config.bootstrapServers(),
                List.of(),
                false,
                null,
                elapsedMs(startedAt),
                "Kafka 连通测试异常: " + safeError(ex.getMessage()),
                classifyKafkaError(ex)
            );
        }
    }

    public KafkaPreviewResult previewMessages(KafkaConnectionConfig rawConfig, Integer requestedLimit) {
        Instant startedAt = Instant.now();
        KafkaConnectionConfig config;
        try {
            config = resolveConnection(rawConfig);
            if (!StringUtils.hasText(config.topic())) {
                throw new IllegalArgumentException("预览消息必须指定 Kafka Topic");
            }
        } catch (IllegalArgumentException ex) {
            return new KafkaPreviewResult(
                false,
                rawConfig == null ? null : rawConfig.topic(),
                0,
                0,
                List.of(),
                List.of(),
                elapsedMs(startedAt),
                safeError(ex.getMessage()),
                "KAFKA_CONFIG_INVALID"
            );
        }

        int limit = clampLimit(requestedLimit, DEFAULT_PREVIEW_LIMIT, MAX_PREVIEW_LIMIT);
        int timeoutMs = clampTimeout(config.timeoutMs());
        String topic = config.topic().trim();
        Properties props = buildConsumerProperties(config, limit, timeoutMs, "dts-preview-" + UUID.randomUUID().toString().substring(0, 8));

        try (Consumer<String, String> consumer = createConsumer(props)) {
            List<PartitionInfo> partitionInfos = consumer.partitionsFor(topic, Duration.ofMillis(timeoutMs));
            if (partitionInfos == null || partitionInfos.isEmpty()) {
                return new KafkaPreviewResult(
                    false,
                    topic,
                    0,
                    0,
                    List.of(),
                    List.of(),
                    elapsedMs(startedAt),
                    "未找到 Topic 或暂无可用分区: " + topic,
                    "KAFKA_TOPIC_NOT_FOUND"
                );
            }

            List<TopicPartition> partitions = partitionInfos.stream()
                .map(p -> new TopicPartition(topic, p.partition()))
                .toList();
            consumer.assign(partitions);

            Map<TopicPartition, Long> beginning = consumer.beginningOffsets(partitions, Duration.ofMillis(timeoutMs));
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions, Duration.ofMillis(timeoutMs));
            boolean hasAnyData = false;
            for (TopicPartition tp : partitions) {
                long beginOffset = beginning.getOrDefault(tp, 0L);
                long endOffset = end.getOrDefault(tp, beginOffset);
                if (endOffset > beginOffset) {
                    hasAnyData = true;
                    long seekOffset = "earliest".equalsIgnoreCase(config.autoOffsetReset())
                        ? beginOffset
                        : Math.max(beginOffset, endOffset - limit);
                    consumer.seek(tp, seekOffset);
                } else {
                    consumer.seek(tp, endOffset);
                }
            }

            if (!hasAnyData) {
                return new KafkaPreviewResult(
                    true,
                    topic,
                    partitions.size(),
                    0,
                    List.of("_mq_topic", "_mq_partition", "_mq_offset"),
                    List.of(),
                    elapsedMs(startedAt),
                    "Topic 连通正常，当前暂无消息",
                    null
                );
            }

            List<KafkaPreviewMessage> messages = new ArrayList<>();
            LinkedHashSet<String> columns = new LinkedHashSet<>();
            long deadline = System.currentTimeMillis() + timeoutMs;
            int emptyPolls = 0;
            while (messages.size() < limit && System.currentTimeMillis() < deadline && emptyPolls < 2) {
                long remaining = Math.max(200L, Math.min(1500L, deadline - System.currentTimeMillis()));
                ConsumerRecords<String, String> polled = consumer.poll(Duration.ofMillis(remaining));
                if (polled.isEmpty()) {
                    emptyPolls++;
                    continue;
                }
                for (ConsumerRecord<String, String> record : polled) {
                    if (messages.size() >= limit) {
                        break;
                    }
                    Object parsed = null;
                    boolean validJson = false;
                    if (StringUtils.hasText(record.value())) {
                        try {
                            JsonNode node = objectMapper.readTree(record.value());
                            if (node != null && node.isObject()) {
                                validJson = true;
                                parsed = objectMapper.convertValue(node, Map.class);
                                Iterator<String> names = node.fieldNames();
                                while (names.hasNext()) {
                                    columns.add(names.next());
                                }
                            }
                        } catch (Exception ignored) {
                            // Non-JSON payload stays as rawValue.
                        }
                    }
                    messages.add(new KafkaPreviewMessage(
                        record.topic(),
                        record.partition(),
                        record.offset(),
                        record.timestamp(),
                        record.key(),
                        parsed,
                        record.value(),
                        validJson
                    ));
                }
            }

            columns.add("_mq_topic");
            columns.add("_mq_partition");
            columns.add("_mq_offset");
            return new KafkaPreviewResult(
                true,
                topic,
                partitions.size(),
                messages.size(),
                List.copyOf(columns),
                messages,
                elapsedMs(startedAt),
                "成功预览 " + messages.size() + " 条消息",
                null
            );
        } catch (Exception ex) {
            LOG.warn("Kafka preview failed: topic={}, error={}", topic, safeError(ex.getMessage()));
            return new KafkaPreviewResult(
                false,
                topic,
                0,
                0,
                List.of(),
                List.of(),
                elapsedMs(startedAt),
                "Kafka 消息预览失败: " + safeError(ex.getMessage()),
                classifyKafkaError(ex)
            );
        }
    }

    /**
     * Pulls one micro-batch from Kafka starting at persisted checkpoints in {@code ingestion_mq_checkpoint},
     * lands parsed JSON/raw rows idempotently into the target ODS table (with {@code _mq_topic, _mq_partition, _mq_offset}),
     * and commits the new partition offsets.
     */
    public KafkaPullResult pullBatch(KafkaPullRequest request) {
        Instant startedAt = Instant.now();
        if (request == null || request.taskId() == null) {
            return new KafkaPullResult(
                false,
                null,
                null,
                null,
                0,
                0,
                0,
                Map.of(),
                elapsedMs(startedAt),
                "taskId 不能为空",
                "KAFKA_CONFIG_INVALID"
            );
        }
        ResolvedConnection resolved;
        KafkaConnectionConfig config;
        ManagedOdsTableWriter.TableRef targetRef;
        try {
            resolved = resolveConnectionWithMetadata(request.connection());
            config = resolved.config();
            if (!StringUtils.hasText(config.topic())) {
                throw new IllegalArgumentException("Kafka Topic 不能为空");
            }
            targetRef = odsTableWriter.parseAndValidateTarget(request.targetTable());
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return new KafkaPullResult(
                false,
                request.taskId(),
                request.connection() == null ? null : request.connection().topic(),
                request.targetTable(),
                0,
                0,
                0,
                Map.of(),
                elapsedMs(startedAt),
                safeError(ex.getMessage()),
                "KAFKA_CONFIG_INVALID"
            );
        }

        List<String> requestedPrimaryKeys = parsePrimaryKeyColumns(request.primaryKeyColumns());
        if (requestedPrimaryKeys.isEmpty()) {
            requestedPrimaryKeys = resolved.primaryKeyColumns();
        }

        String topic = config.topic().trim();
        int maxBatchSize = clampLimit(request.maxBatchSize(), DEFAULT_BATCH_SIZE, MAX_BATCH_SIZE);
        int pollTimeoutMs = clampTimeout(request.pollTimeoutMs() != null ? request.pollTimeoutMs() : config.timeoutMs());
        boolean rawMode = "RAW".equalsIgnoreCase(request.dataFormat());

        Map<Integer, Long> savedOffsets = loadSavedOffsets(request.taskId(), topic);
        String groupId = StringUtils.hasText(config.consumerGroup())
            ? config.consumerGroup().trim()
            : "dts-ingestion-task-" + request.taskId();
        Properties props = buildConsumerProperties(config, maxBatchSize, pollTimeoutMs, groupId);

        List<ConsumerRecord<String, String>> fetched = new ArrayList<>();
        Map<Integer, Long> nextOffsets = new TreeMap<>(savedOffsets);

        try (Consumer<String, String> consumer = createConsumer(props)) {
            List<PartitionInfo> partitionInfos = consumer.partitionsFor(topic, Duration.ofMillis(pollTimeoutMs));
            if (partitionInfos == null || partitionInfos.isEmpty()) {
                return new KafkaPullResult(
                    false,
                    request.taskId(),
                    topic,
                    targetRef.displayName(),
                    0,
                    0,
                    0,
                    savedOffsets,
                    elapsedMs(startedAt),
                    "未找到 Kafka Topic 或无可用分区: " + topic,
                    "KAFKA_TOPIC_NOT_FOUND"
                );
            }
            List<TopicPartition> partitions = partitionInfos.stream()
                .map(p -> new TopicPartition(topic, p.partition()))
                .toList();
            consumer.assign(partitions);

            List<TopicPartition> seekBeginning = new ArrayList<>();
            List<TopicPartition> seekEnd = new ArrayList<>();
            for (TopicPartition tp : partitions) {
                Long saved = savedOffsets.get(tp.partition());
                if (saved != null && saved >= 0) {
                    consumer.seek(tp, saved);
                } else if ("latest".equalsIgnoreCase(config.autoOffsetReset())) {
                    seekEnd.add(tp);
                } else {
                    seekBeginning.add(tp);
                }
            }
            if (!seekBeginning.isEmpty()) {
                consumer.seekToBeginning(seekBeginning);
            }
            if (!seekEnd.isEmpty()) {
                consumer.seekToEnd(seekEnd);
            }

            long deadline = System.currentTimeMillis() + pollTimeoutMs;
            int emptyPolls = 0;
            while (fetched.size() < maxBatchSize && System.currentTimeMillis() < deadline && emptyPolls < 2) {
                long remaining = Math.max(200L, Math.min(1500L, deadline - System.currentTimeMillis()));
                ConsumerRecords<String, String> polled = consumer.poll(Duration.ofMillis(remaining));
                if (polled.isEmpty()) {
                    emptyPolls++;
                    continue;
                }
                for (ConsumerRecord<String, String> rec : polled) {
                    fetched.add(rec);
                    nextOffsets.merge(rec.partition(), rec.offset() + 1, Math::max);
                    if (fetched.size() >= maxBatchSize) {
                        break;
                    }
                }
            }
        } catch (Exception ex) {
            String err = "拉取 Kafka 消息失败: " + safeError(ex.getMessage());
            LOG.warn("Kafka pull failed taskId={} topic={} error={}", request.taskId(), topic, err);
            recordCheckpointError(request.taskId(), topic, err);
            return new KafkaPullResult(
                false,
                request.taskId(),
                topic,
                targetRef.displayName(),
                0,
                0,
                0,
                savedOffsets,
                elapsedMs(startedAt),
                err,
                classifyKafkaError(ex)
            );
        }

        if (fetched.isEmpty()) {
            return new KafkaPullResult(
                true,
                request.taskId(),
                topic,
                targetRef.displayName(),
                0,
                0,
                0,
                nextOffsets,
                elapsedMs(startedAt),
                null,
                null
            );
        }

        // Parse records & build unified target schema with MQ metadata columns
        List<Map<String, String>> parsedFields = new ArrayList<>(fetched.size());
        LinkedHashSet<String> rawBizKeys = new LinkedHashSet<>();
        Map<String, String> inferredBizTypes = new LinkedHashMap<>();
        int errorRows = 0;
        for (ConsumerRecord<String, String> rec : fetched) {
            Map<String, String> fields = new LinkedHashMap<>();
            if (!rawMode && StringUtils.hasText(rec.value())) {
                try {
                    JsonNode node = objectMapper.readTree(rec.value());
                    if (node != null && node.isObject()) {
                        Iterator<Map.Entry<String, JsonNode>> it = node.fields();
                        while (it.hasNext()) {
                            Map.Entry<String, JsonNode> entry = it.next();
                            String key = entry.getKey() == null ? "" : entry.getKey().trim();
                            if (!key.isEmpty()) {
                                rawBizKeys.add(key);
                                JsonNode valNode = entry.getValue();
                                fields.put(key, serializeJsonValue(valNode));
                                if (valNode != null && !valNode.isNull() && !valNode.isMissingNode()) {
                                    String observed = inferJsonColumnSqlType(valNode);
                                    inferredBizTypes.merge(key, observed, KafkaIngestionService::mergeSqlTypes);
                                }
                            }
                        }
                    } else {
                        errorRows++;
                    }
                } catch (Exception parseEx) {
                    errorRows++;
                }
            }
            parsedFields.add(fields);
        }

        Set<String> reserved = new LinkedHashSet<>(Set.of(
            "_mq_topic",
            "_mq_partition",
            "_mq_offset",
            "_mq_timestamp",
            "_mq_key",
            "_raw_value",
            "_dts_import_time",
            "_dts_task_id"
        ));
        List<String> bizKeysOrdered = new ArrayList<>(rawBizKeys);
        List<ManagedOdsTableWriter.ColumnDef> columns = new ArrayList<>();
        Map<String, String> rawKeyToSafeColumn = new LinkedHashMap<>();
        for (int i = 0; i < bizKeysOrdered.size(); i++) {
            String bizKey = bizKeysOrdered.get(i);
            String safeCol = odsTableWriter.sanitizeColumnName(bizKey, i, reserved);
            String sqlType = inferredBizTypes.getOrDefault(bizKey, "TEXT");
            columns.add(new ManagedOdsTableWriter.ColumnDef(safeCol, sqlType));
            rawKeyToSafeColumn.put(bizKey.toLowerCase(Locale.ROOT), safeCol);
        }
        columns.add(new ManagedOdsTableWriter.ColumnDef("_mq_topic", "VARCHAR(256)"));
        columns.add(new ManagedOdsTableWriter.ColumnDef("_mq_partition", "INTEGER"));
        columns.add(new ManagedOdsTableWriter.ColumnDef("_mq_offset", "BIGINT"));
        columns.add(new ManagedOdsTableWriter.ColumnDef("_mq_timestamp", "TIMESTAMPTZ"));
        columns.add(new ManagedOdsTableWriter.ColumnDef("_mq_key", "TEXT"));
        columns.add(new ManagedOdsTableWriter.ColumnDef("_raw_value", "TEXT"));
        columns.add(new ManagedOdsTableWriter.ColumnDef("_dts_import_time", "TIMESTAMPTZ"));
        columns.add(new ManagedOdsTableWriter.ColumnDef("_dts_task_id", "VARCHAR(64)"));

        Instant now = Instant.now();
        List<List<Object>> rows = new ArrayList<>(fetched.size());
        for (int i = 0; i < fetched.size(); i++) {
            ConsumerRecord<String, String> rec = fetched.get(i);
            Map<String, String> fields = parsedFields.get(i);
            List<Object> row = new ArrayList<>(columns.size());
            for (String key : bizKeysOrdered) {
                row.add(fields.get(key));
            }
            row.add(rec.topic());
            row.add(rec.partition());
            row.add(rec.offset());
            row.add(rec.timestamp() > 0 ? Instant.ofEpochMilli(rec.timestamp()) : now);
            row.add(rec.key());
            row.add(rec.value());
            row.add(now);
            row.add(String.valueOf(request.taskId()));
            rows.add(row);
        }

        List<String> conflictColumns = List.of("_mq_topic", "_mq_partition", "_mq_offset");
        ManagedOdsTableWriter.ConflictMode conflictMode = ManagedOdsTableWriter.ConflictMode.DO_NOTHING;
        List<List<Object>> rowsToWrite = rows;
        if (!requestedPrimaryKeys.isEmpty()) {
            List<String> matchedPkColumns = resolveMatchingPrimaryKeyColumns(requestedPrimaryKeys, columns, rawKeyToSafeColumn);
            if (matchedPkColumns.size() == requestedPrimaryKeys.size()) {
                conflictColumns = matchedPkColumns;
                conflictMode = ManagedOdsTableWriter.ConflictMode.DO_UPDATE;
                rowsToWrite = deduplicateBatchRowsByPrimaryKey(rows, columns, matchedPkColumns);
            } else {
                LOG.warn(
                    "Kafka primaryKeyColumns {} did not fully match landed columns (matched={}) for taskId={} topic={}; falling back to offset DO_NOTHING",
                    requestedPrimaryKeys,
                    matchedPkColumns,
                    request.taskId(),
                    topic
                );
            }
        }

        String errorSummary = errorRows > 0
            ? errorRows + " 条消息非标准 JSON 对象，已保留原始内容至 _raw_value"
            : null;
        try {
            long written = odsTableWriter.writeRows(
                request.targetDataSourceId(),
                request.targetTable(),
                columns,
                rowsToWrite,
                false,
                conflictColumns,
                conflictMode
            );
            commitOffsets(request.taskId(), topic, nextOffsets, errorSummary);
            return new KafkaPullResult(
                true,
                request.taskId(),
                topic,
                targetRef.displayName(),
                fetched.size(),
                written,
                errorRows,
                Collections.unmodifiableMap(nextOffsets),
                elapsedMs(startedAt),
                errorSummary,
                null
            );
        } catch (Exception ex) {
            String err = "Kafka 微批写入 ODS 失败: " + safeError(ex.getMessage());
            LOG.warn("Kafka ODS landing failed taskId={} topic={} target={} error={}",
                request.taskId(), topic, targetRef.displayName(), err);
            recordCheckpointError(request.taskId(), topic, err);
            return new KafkaPullResult(
                false,
                request.taskId(),
                topic,
                targetRef.displayName(),
                fetched.size(),
                0,
                errorRows,
                savedOffsets,
                elapsedMs(startedAt),
                err,
                "KAFKA_ODS_LANDING_FAILED"
            );
        }
    }

    @Transactional(readOnly = true)
    public List<MqCheckpointDTO> getCheckpoints(Long taskId) {
        if (taskId == null) {
            return List.of();
        }
        return checkpointRepository.findByTaskIdOrderByTopicAscPartitionIdAsc(taskId)
            .stream()
            .map(cp -> new MqCheckpointDTO(
                cp.getId(),
                cp.getTaskId(),
                cp.getTopic(),
                cp.getPartitionId(),
                cp.getCommittedOffset(),
                cp.getLastErrorSummary(),
                cp.getUpdatedAt()
            ))
            .toList();
    }

    Map<Integer, Long> loadSavedOffsets(Long taskId, String topic) {
        Map<Integer, Long> offsets = new TreeMap<>();
        for (IngestionMqCheckpoint cp : checkpointRepository.findByTaskIdAndTopicOrderByPartitionIdAsc(taskId, topic)) {
            if (cp.getPartitionId() != null && cp.getCommittedOffset() != null && cp.getCommittedOffset() >= 0L) {
                offsets.put(cp.getPartitionId(), cp.getCommittedOffset());
            }
        }
        return offsets;
    }

    protected void commitOffsets(Long taskId, String topic, Map<Integer, Long> nextOffsets, String errorSummary) {
        runInTransaction(() -> {
            for (Map.Entry<Integer, Long> entry : nextOffsets.entrySet()) {
                IngestionMqCheckpoint cp = checkpointRepository
                    .findByTaskIdAndTopicAndPartitionId(taskId, topic, entry.getKey())
                    .orElseGet(() -> {
                        IngestionMqCheckpoint created = new IngestionMqCheckpoint();
                        created.setTaskId(taskId);
                        created.setTopic(topic);
                        created.setPartitionId(entry.getKey());
                        return created;
                    });
                cp.setCommittedOffset(entry.getValue());
                cp.setLastErrorSummary(truncate(errorSummary, 980));
                checkpointRepository.save(cp);
            }
        });
    }

    protected void recordCheckpointError(Long taskId, String topic, String errorSummary) {
        runInTransaction(() -> {
            List<IngestionMqCheckpoint> existing = checkpointRepository.findByTaskIdAndTopicOrderByPartitionIdAsc(taskId, topic);
            String trimmed = truncate(errorSummary, 980);
            if (existing.isEmpty()) {
                // Record error observability without fabricating committedOffset=0 that would override autoOffsetReset="latest".
                IngestionMqCheckpoint cp = new IngestionMqCheckpoint();
                cp.setTaskId(taskId);
                cp.setTopic(topic);
                cp.setPartitionId(0);
                cp.setCommittedOffset(-1L);
                cp.setLastErrorSummary(trimmed);
                checkpointRepository.save(cp);
                return;
            }
            for (IngestionMqCheckpoint cp : existing) {
                cp.setLastErrorSummary(trimmed);
                checkpointRepository.save(cp);
            }
        });
    }

    private void runInTransaction(Runnable work) {
        if (txTemplate != null) {
            txTemplate.executeWithoutResult(status -> work.run());
        } else {
            work.run();
        }
    }

    static String inferJsonColumnSqlType(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return "TEXT";
        }
        if (value.isObject() || value.isArray()) {
            return "JSONB";
        }
        if (value.isIntegralNumber()) {
            return "BIGINT";
        }
        if (value.isFloatingPointNumber()) {
            return "DOUBLE PRECISION";
        }
        if (value.isBoolean()) {
            return "BOOLEAN";
        }
        return "TEXT";
    }

    static String mergeSqlTypes(String existing, String next) {
        if (existing == null) {
            return next;
        }
        if (next == null || existing.equals(next)) {
            return existing;
        }
        if (("BIGINT".equals(existing) && "DOUBLE PRECISION".equals(next))
            || ("DOUBLE PRECISION".equals(existing) && "BIGINT".equals(next))) {
            return "DOUBLE PRECISION";
        }
        return "TEXT";
    }

    private record ResolvedConnection(KafkaConnectionConfig config, List<String> primaryKeyColumns) {}

    Consumer<String, String> createConsumer(Properties props) {
        return new KafkaConsumer<>(props);
    }

    static List<String> parsePrimaryKeyColumns(Object raw) {
        if (raw == null) {
            return List.of();
        }
        LinkedHashSet<String> parsed = new LinkedHashSet<>();
        if (raw instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                if (item != null) {
                    appendSplitColumns(String.valueOf(item), parsed);
                }
            }
        } else {
            appendSplitColumns(String.valueOf(raw), parsed);
        }
        return List.copyOf(parsed);
    }

    private static void appendSplitColumns(String text, Set<String> target) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        for (String part : text.split("[,;，\n]+")) {
            String trimmed = part == null ? "" : part.trim();
            if (!trimmed.isEmpty()) {
                target.add(trimmed);
            }
        }
    }

    private List<String> resolveMatchingPrimaryKeyColumns(
        List<String> requestedPrimaryKeys,
        List<ManagedOdsTableWriter.ColumnDef> columns,
        Map<String, String> rawKeyToSafeColumn
    ) {
        if (requestedPrimaryKeys == null || requestedPrimaryKeys.isEmpty() || columns == null || columns.isEmpty()) {
            return List.of();
        }
        Set<String> availableSafe = new LinkedHashSet<>();
        for (ManagedOdsTableWriter.ColumnDef col : columns) {
            if (col != null && StringUtils.hasText(col.name())) {
                availableSafe.add(col.name().trim().toLowerCase(Locale.ROOT));
            }
        }
        LinkedHashSet<String> matched = new LinkedHashSet<>();
        for (String pk : requestedPrimaryKeys) {
            String lower = pk.trim().toLowerCase(Locale.ROOT);
            if (availableSafe.contains(lower)) {
                matched.add(lower);
            } else if (rawKeyToSafeColumn != null && rawKeyToSafeColumn.containsKey(lower)) {
                String safe = rawKeyToSafeColumn.get(lower);
                if (safe != null && availableSafe.contains(safe.toLowerCase(Locale.ROOT))) {
                    matched.add(safe.toLowerCase(Locale.ROOT));
                }
            }
        }
        return List.copyOf(matched);
    }

    private List<List<Object>> deduplicateBatchRowsByPrimaryKey(
        List<List<Object>> rows,
        List<ManagedOdsTableWriter.ColumnDef> columns,
        List<String> pkColumns
    ) {
        if (rows == null || rows.size() <= 1 || pkColumns == null || pkColumns.isEmpty()) {
            return rows;
        }
        Map<String, Integer> colIndexByName = new LinkedHashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            colIndexByName.put(columns.get(i).name().trim().toLowerCase(Locale.ROOT), i);
        }
        int[] pkIndices = new int[pkColumns.size()];
        for (int i = 0; i < pkColumns.size(); i++) {
            Integer idx = colIndexByName.get(pkColumns.get(i).trim().toLowerCase(Locale.ROOT));
            if (idx == null) {
                return rows;
            }
            pkIndices[i] = idx;
        }
        // Keep the latest row in the micro-batch per non-null composite PK tuple so PG ON CONFLICT DO UPDATE is conflict-free.
        LinkedHashMap<List<Object>, Integer> lastIndexByKey = new LinkedHashMap<>();
        for (int r = 0; r < rows.size(); r++) {
            List<Object> row = rows.get(r);
            List<Object> keyTuple = new ArrayList<>(pkIndices.length);
            boolean hasNull = false;
            for (int idx : pkIndices) {
                Object val = idx < row.size() ? row.get(idx) : null;
                if (val == null) {
                    hasNull = true;
                    break;
                }
                keyTuple.add(val);
            }
            if (!hasNull) {
                lastIndexByKey.put(keyTuple, r);
            }
        }
        List<List<Object>> deduped = new ArrayList<>(rows.size());
        for (int r = 0; r < rows.size(); r++) {
            List<Object> row = rows.get(r);
            List<Object> keyTuple = new ArrayList<>(pkIndices.length);
            boolean hasNull = false;
            for (int idx : pkIndices) {
                Object val = idx < row.size() ? row.get(idx) : null;
                if (val == null) {
                    hasNull = true;
                    break;
                }
                keyTuple.add(val);
            }
            if (hasNull || Integer.valueOf(r).equals(lastIndexByKey.get(keyTuple))) {
                deduped.add(row);
            }
        }
        return deduped;
    }

    private KafkaConnectionConfig resolveConnection(KafkaConnectionConfig raw) {
        return resolveConnectionWithMetadata(raw).config();
    }

    private ResolvedConnection resolveConnectionWithMetadata(KafkaConnectionConfig raw) {
        if (raw == null) {
            throw new IllegalArgumentException("Kafka 连接配置不能为空");
        }
        String bootstrapServers = trimOrNull(raw.bootstrapServers());
        String securityProtocol = trimOrNull(raw.securityProtocol());
        String saslMechanism = trimOrNull(raw.saslMechanism());
        String saslUsername = trimOrNull(raw.saslUsername());
        String saslPassword = raw.saslPassword();
        String topic = trimOrNull(raw.topic());
        String consumerGroup = trimOrNull(raw.consumerGroup());
        String sslTruststoreLocation = trimOrNull(raw.sslTruststoreLocation());
        String sslTruststorePassword = raw.sslTruststorePassword();
        String sslKeystoreLocation = trimOrNull(raw.sslKeystoreLocation());
        String sslKeystorePassword = raw.sslKeystorePassword();
        String sslKeyPassword = raw.sslKeyPassword();
        String sslEndpointIdentificationAlgorithm = raw.sslEndpointIdentificationAlgorithm();
        List<String> datasourcePrimaryKeys = List.of();

        if (raw.sourceDataSourceId() != null && platformInfraClient != null) {
            PlatformInfraClient.DataSourceDetail detail = platformInfraClient.fetchDataSourceDetail(raw.sourceDataSourceId());
            Map<String, Object> props = detail.props() == null ? Map.of() : detail.props();
            Map<String, Object> secrets = detail.secrets() == null ? Map.of() : detail.secrets();
            if (!StringUtils.hasText(bootstrapServers)) {
                bootstrapServers = firstText(props, "bootstrapServers", "bootstrap_servers", "brokers", "servers");
                if (!StringUtils.hasText(bootstrapServers) && StringUtils.hasText(detail.jdbcUrl())) {
                    bootstrapServers = detail.jdbcUrl().trim();
                }
            }
            if (!StringUtils.hasText(topic)) {
                topic = firstText(props, "topic", "topicName");
            }
            if (!StringUtils.hasText(consumerGroup)) {
                consumerGroup = firstText(props, "consumerGroup", "groupId");
            }
            if (!StringUtils.hasText(securityProtocol)) {
                securityProtocol = firstText(props, "securityProtocol");
            }
            if (!StringUtils.hasText(saslMechanism)) {
                saslMechanism = firstText(props, "saslMechanism");
            }
            if (!StringUtils.hasText(saslUsername)) {
                saslUsername = StringUtils.hasText(detail.username())
                    ? detail.username().trim()
                    : firstText(props, "saslUsername", "username");
            }
            if (!StringUtils.hasText(saslPassword)) {
                saslPassword = firstText(secrets, "password", "saslPassword");
            }
            if (!StringUtils.hasText(sslTruststoreLocation)) {
                sslTruststoreLocation = firstText(props, "sslTruststoreLocation", "ssl.truststore.location", "truststoreLocation");
            }
            if (!StringUtils.hasText(sslTruststorePassword)) {
                sslTruststorePassword = firstText(secrets, "sslTruststorePassword", "ssl.truststore.password", "truststorePassword");
                if (!StringUtils.hasText(sslTruststorePassword)) {
                    sslTruststorePassword = firstText(props, "sslTruststorePassword", "ssl.truststore.password", "truststorePassword");
                }
            }
            if (!StringUtils.hasText(sslKeystoreLocation)) {
                sslKeystoreLocation = firstText(props, "sslKeystoreLocation", "ssl.keystore.location", "keystoreLocation");
            }
            if (!StringUtils.hasText(sslKeystorePassword)) {
                sslKeystorePassword = firstText(secrets, "sslKeystorePassword", "ssl.keystore.password", "keystorePassword");
                if (!StringUtils.hasText(sslKeystorePassword)) {
                    sslKeystorePassword = firstText(props, "sslKeystorePassword", "ssl.keystore.password", "keystorePassword");
                }
            }
            if (!StringUtils.hasText(sslKeyPassword)) {
                sslKeyPassword = firstText(secrets, "sslKeyPassword", "ssl.key.password", "keyPassword");
                if (!StringUtils.hasText(sslKeyPassword)) {
                    sslKeyPassword = firstText(props, "sslKeyPassword", "ssl.key.password", "keyPassword");
                }
            }
            if (sslEndpointIdentificationAlgorithm == null) {
                Object rawAlgo = props.containsKey("sslEndpointIdentificationAlgorithm")
                    ? props.get("sslEndpointIdentificationAlgorithm")
                    : props.get("ssl.endpoint.identification.algorithm");
                if (rawAlgo != null) {
                    sslEndpointIdentificationAlgorithm = String.valueOf(rawAlgo).trim();
                }
            }
            datasourcePrimaryKeys = parsePrimaryKeyColumns(
                props.containsKey("primaryKeyColumns")
                    ? props.get("primaryKeyColumns")
                    : props.getOrDefault("primaryKey", props.get("businessKeyColumns"))
            );
        }

        if (!StringUtils.hasText(bootstrapServers)) {
            throw new IllegalArgumentException("Kafka bootstrapServers 不能为空");
        }
        return new ResolvedConnection(
            new KafkaConnectionConfig(
                raw.sourceDataSourceId(),
                bootstrapServers,
                topic,
                consumerGroup,
                StringUtils.hasText(securityProtocol) ? securityProtocol : "PLAINTEXT",
                saslMechanism,
                saslUsername,
                saslPassword,
                StringUtils.hasText(raw.autoOffsetReset()) ? raw.autoOffsetReset().trim().toLowerCase(Locale.ROOT) : "earliest",
                raw.timeoutMs(),
                sslTruststoreLocation,
                sslTruststorePassword,
                sslKeystoreLocation,
                sslKeystorePassword,
                sslKeyPassword,
                sslEndpointIdentificationAlgorithm
            ),
            datasourcePrimaryKeys
        );
    }

    Properties buildAdminProperties(KafkaConnectionConfig config, int timeoutMs) {
        Properties props = new Properties();
        props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, config.bootstrapServers());
        props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, timeoutMs);
        props.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, timeoutMs);
        props.put(AdminClientConfig.RETRIES_CONFIG, 0);
        props.put(AdminClientConfig.RECONNECT_BACKOFF_MS_CONFIG, 200);
        props.put(AdminClientConfig.RECONNECT_BACKOFF_MAX_MS_CONFIG, 500);
        applySecurityProperties(props, config);
        return props;
    }

    Properties buildConsumerProperties(KafkaConnectionConfig config, int maxPollRecords, int timeoutMs, String groupId) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, config.bootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest".equalsIgnoreCase(config.autoOffsetReset()) ? "latest" : "earliest");
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, maxPollRecords);
        props.put(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, timeoutMs);
        props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, timeoutMs);
        props.put(ConsumerConfig.RECONNECT_BACKOFF_MS_CONFIG, 200);
        props.put(ConsumerConfig.RECONNECT_BACKOFF_MAX_MS_CONFIG, 500);
        applySecurityProperties(props, config);
        return props;
    }

    private void applySecurityProperties(Properties props, KafkaConnectionConfig config) {
        if (!StringUtils.hasText(config.securityProtocol())) {
            return;
        }
        String protocol = config.securityProtocol().trim().toUpperCase(Locale.ROOT);
        props.put(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, protocol);
        if (protocol.startsWith("SASL") && StringUtils.hasText(config.saslMechanism())) {
            String mechanism = config.saslMechanism().trim().toUpperCase(Locale.ROOT);
            props.put(SaslConfigs.SASL_MECHANISM, mechanism);
            if (StringUtils.hasText(config.saslUsername())) {
                String loginModule = mechanism.startsWith("SCRAM")
                    ? "org.apache.kafka.common.security.scram.ScramLoginModule"
                    : "org.apache.kafka.common.security.plain.PlainLoginModule";
                String user = escapeJaas(config.saslUsername());
                String pass = escapeJaas(config.saslPassword() == null ? "" : config.saslPassword());
                props.put(
                    SaslConfigs.SASL_JAAS_CONFIG,
                    loginModule + " required username=\"" + user + "\" password=\"" + pass + "\";"
                );
            }
        }
        if ("SSL".equals(protocol) || "SASL_SSL".equals(protocol)) {
            if (StringUtils.hasText(config.sslTruststoreLocation())) {
                props.put(SslConfigs.SSL_TRUSTSTORE_LOCATION_CONFIG, config.sslTruststoreLocation().trim());
            }
            if (StringUtils.hasText(config.sslTruststorePassword())) {
                props.put(SslConfigs.SSL_TRUSTSTORE_PASSWORD_CONFIG, config.sslTruststorePassword());
            }
            if (StringUtils.hasText(config.sslKeystoreLocation())) {
                props.put(SslConfigs.SSL_KEYSTORE_LOCATION_CONFIG, config.sslKeystoreLocation().trim());
            }
            if (StringUtils.hasText(config.sslKeystorePassword())) {
                props.put(SslConfigs.SSL_KEYSTORE_PASSWORD_CONFIG, config.sslKeystorePassword());
            }
            if (StringUtils.hasText(config.sslKeyPassword())) {
                props.put(SslConfigs.SSL_KEY_PASSWORD_CONFIG, config.sslKeyPassword());
            }
            if (config.sslEndpointIdentificationAlgorithm() != null) {
                props.put(
                    SslConfigs.SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG,
                    config.sslEndpointIdentificationAlgorithm().trim()
                );
            }
        }
    }

    private String escapeJaas(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private String serializeJsonValue(JsonNode node) throws Exception {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isTextual() || node.isNumber()) {
            return node.asText();
        }
        if (node.isBoolean()) {
            return String.valueOf(node.asBoolean());
        }
        return objectMapper.writeValueAsString(node);
    }

    private String classifyKafkaError(Throwable ex) {
        String name = ex == null ? "" : ex.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        String msg = ex == null || ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
        if (name.contains("authentication") || name.contains("authorization") || msg.contains("sasl") || msg.contains("auth")) {
            return "KAFKA_AUTH_FAILED";
        }
        if (name.contains("timeout") || msg.contains("timed out") || msg.contains("timeout")) {
            return "KAFKA_TIMEOUT";
        }
        if (name.contains("unknowntopic") || msg.contains("unknown topic")) {
            return "KAFKA_TOPIC_NOT_FOUND";
        }
        if (ex instanceof KafkaException) {
            return "KAFKA_BROKER_UNREACHABLE";
        }
        return "KAFKA_ERROR";
    }

    private int clampTimeout(Integer value) {
        if (value == null) {
            return DEFAULT_TIMEOUT_MS;
        }
        return Math.max(MIN_TIMEOUT_MS, Math.min(MAX_TIMEOUT_MS, value));
    }

    private int clampLimit(Integer value, int defaultValue, int maxValue) {
        if (value == null || value < 1) {
            return defaultValue;
        }
        return Math.min(maxValue, value);
    }

    private long elapsedMs(Instant startedAt) {
        return Duration.between(startedAt, Instant.now()).toMillis();
    }

    private String safeError(String msg) {
        if (!StringUtils.hasText(msg)) {
            return "Kafka 服务不可达或返回未知错误";
        }
        return truncate(IngestionSensitiveConfigSupport.sanitizeText(msg), 500);
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }

    private String trimOrNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String firstText(Map<String, Object> map, String... keys) {
        if (map == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null && StringUtils.hasText(String.valueOf(val))) {
                return String.valueOf(val).trim();
            }
        }
        return null;
    }
}
