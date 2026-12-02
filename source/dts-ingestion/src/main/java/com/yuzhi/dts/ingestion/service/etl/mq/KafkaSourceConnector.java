package com.yuzhi.dts.ingestion.service.etl.mq;

import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnector;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * SourceConnector SPI implementation for Kafka message queue sources.
 */
@Component
public class KafkaSourceConnector implements SourceConnector {

    public static final String CONNECTOR_TYPE = "kafka";
    public static final String ENGINE = "kafka-micro-batch";
    public static final String CONTRACT_VERSION = "1.0.0";

    private static final Set<String> SUPPORTED_TYPES = Set.of(
        "kafka",
        "mq",
        "mq_kafka",
        "kafka_stream",
        "kafkareader"
    );
    private static final Set<String> SUPPORTED_SYNC_MODES = Set.of(
        "realtime",
        "real_time",
        "micro_batch",
        "streaming",
        "kafka_stream",
        "incremental",
        "cdc",
        "full_refresh"
    );

    public static boolean isKafkaSourceType(String sourceType) {
        if (!StringUtils.hasText(sourceType)) {
            return false;
        }
        return SUPPORTED_TYPES.contains(sourceType.trim().toLowerCase(Locale.ROOT));
    }

    @Override
    public String connectorType() {
        return CONNECTOR_TYPE;
    }

    @Override
    public boolean supports(SourceConnectorContext context) {
        return context != null && isKafkaSourceType(context.sourceType());
    }

    @Override
    public void validate(SourceConnectorContext context) {
        if (context == null) {
            throw new IllegalArgumentException("Kafka source context 不能为空");
        }
        Map<String, Object> cfg = context.sourceConfig() == null ? Map.of() : context.sourceConfig();
        String bootstrapServers = firstText(cfg, "bootstrapServers", "bootstrap_servers", "brokers");
        if (!StringUtils.hasText(bootstrapServers) && context.sourceDataSourceId() == null) {
            throw new IllegalArgumentException("Kafka 接入需要配置 bootstrapServers 或托管数据源");
        }
        String topic = firstText(cfg, "topic", "topicName");
        if (!StringUtils.hasText(topic) && (context.streams() == null || context.streams().isEmpty())) {
            throw new IllegalArgumentException("Kafka 接入需要配置目标 Topic");
        }
        String syncMode = normalizeSyncMode(context.syncMode());
        if (!SUPPORTED_SYNC_MODES.contains(syncMode)) {
            throw new IllegalArgumentException("Kafka 连接器不支持同步模式: " + context.syncMode());
        }
        Integer maxBatchSize = parsePositiveInt(cfg.get("maxBatchSize"));
        if (maxBatchSize != null && maxBatchSize > 50_000) {
            throw new IllegalArgumentException("Kafka maxBatchSize 不能超过 50000");
        }
        Integer pollTimeoutMs = parsePositiveInt(cfg.get("pollTimeoutMs"));
        if (pollTimeoutMs != null && (pollTimeoutMs < 100 || pollTimeoutMs > 60_000)) {
            throw new IllegalArgumentException("Kafka pollTimeoutMs 需在 100~60000ms 之间");
        }
    }

    @Override
    public ExecutionPlan buildExecutionPlan(SourceConnectorContext context) {
        validate(context);
        Map<String, Object> cfg = context.sourceConfig() == null ? Map.of() : context.sourceConfig();
        String topic = firstText(cfg, "topic", "topicName");
        if (!StringUtils.hasText(topic) && context.streams() != null && !context.streams().isEmpty()) {
            topic = context.streams().get(0);
        }
        String consumerGroup = firstText(cfg, "consumerGroup", "groupId");
        if (!StringUtils.hasText(consumerGroup)) {
            consumerGroup = context.taskId() != null
                ? "dts-ingestion-task-" + context.taskId()
                : "dts-ingestion-consumer";
        }
        String dataFormat = firstText(cfg, "dataFormat", "format");
        if (!StringUtils.hasText(dataFormat)) {
            dataFormat = "JSON";
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        if (context.sourceDataSourceId() != null) {
            payload.put("sourceDataSourceId", context.sourceDataSourceId().toString());
        }
        String bootstrapServers = firstText(cfg, "bootstrapServers", "bootstrap_servers", "brokers");
        if (StringUtils.hasText(bootstrapServers)) {
            payload.put("bootstrapServers", bootstrapServers);
        }
        payload.put("topic", topic);
        payload.put("consumerGroup", consumerGroup);
        payload.put("dataFormat", dataFormat.toUpperCase(Locale.ROOT));
        payload.put("autoOffsetReset", firstText(cfg, "autoOffsetReset") != null ? firstText(cfg, "autoOffsetReset") : "earliest");
        String securityProtocol = firstText(cfg, "securityProtocol");
        if (StringUtils.hasText(securityProtocol)) {
            payload.put("securityProtocol", securityProtocol);
        }
        String saslMechanism = firstText(cfg, "saslMechanism");
        if (StringUtils.hasText(saslMechanism)) {
            payload.put("saslMechanism", saslMechanism);
        }
        String targetTable = firstText(cfg, "targetTable", "odsTable");
        if (StringUtils.hasText(targetTable)) {
            payload.put("targetTable", targetTable);
        }
        Integer maxBatchSize = parsePositiveInt(cfg.get("maxBatchSize"));
        payload.put("maxBatchSize", maxBatchSize != null ? maxBatchSize : 500);
        Integer pollTimeoutMs = parsePositiveInt(cfg.get("pollTimeoutMs"));
        payload.put("pollTimeoutMs", pollTimeoutMs != null ? pollTimeoutMs : 3000);
        payload.put("syncMode", normalizeSyncMode(context.syncMode()));

        return new ExecutionPlan(
            ENGINE,
            CONNECTOR_TYPE,
            CONTRACT_VERSION,
            null,
            payload,
            List.of(),
            new ExecutionPlan.CheckpointPolicy("kafka_offset", "_mq_offset", "micro_batch_commit"),
            Map.of(
                "connectorType", CONNECTOR_TYPE,
                "engine", ENGINE,
                "topic", topic == null ? "" : topic
            )
        );
    }

    private String normalizeSyncMode(String syncMode) {
        if (!StringUtils.hasText(syncMode)) {
            return "realtime";
        }
        return syncMode.trim().toLowerCase(Locale.ROOT);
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

    private Integer parsePositiveInt(Object val) {
        if (val == null) {
            return null;
        }
        try {
            int parsed = val instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(val).trim());
            if (parsed <= 0) {
                throw new IllegalArgumentException("数值参数必须为正整数");
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("数值参数格式无效: " + val, ex);
        }
    }
}
