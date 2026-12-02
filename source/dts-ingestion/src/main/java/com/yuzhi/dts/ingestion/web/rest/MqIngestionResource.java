package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for Kafka message queue connectivity tests, message preview,
 * micro-batch ODS landing, and checkpoint inspection.
 */
@RestController
@RequestMapping("/api/ingestion/mq")
public class MqIngestionResource {

    private static final String INFRA_MAINTAINER_EXPRESSION =
        "hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)";

    private final KafkaIngestionService kafkaIngestionService;

    public MqIngestionResource(KafkaIngestionService kafkaIngestionService) {
        this.kafkaIngestionService = kafkaIngestionService;
    }

    public record MqTestRequest(
        UUID sourceDataSourceId,
        String bootstrapServers,
        String topic,
        String securityProtocol,
        String saslMechanism,
        String saslUsername,
        String saslPassword,
        Integer timeoutMs,
        String sslTruststoreLocation,
        String sslTruststorePassword,
        String sslKeystoreLocation,
        String sslKeystorePassword,
        String sslKeyPassword,
        String sslEndpointIdentificationAlgorithm
    ) {
        public MqTestRequest(
            UUID sourceDataSourceId,
            String bootstrapServers,
            String topic,
            String securityProtocol,
            String saslMechanism,
            String saslUsername,
            String saslPassword,
            Integer timeoutMs
        ) {
            this(sourceDataSourceId, bootstrapServers, topic, securityProtocol, saslMechanism, saslUsername, saslPassword, timeoutMs, null, null, null, null, null, null);
        }
    }

    public record MqPreviewRequest(
        UUID sourceDataSourceId,
        String bootstrapServers,
        String topic,
        String consumerGroup,
        String securityProtocol,
        String saslMechanism,
        String saslUsername,
        String saslPassword,
        String autoOffsetReset,
        Integer limit,
        Integer timeoutMs,
        String sslTruststoreLocation,
        String sslTruststorePassword,
        String sslKeystoreLocation,
        String sslKeystorePassword,
        String sslKeyPassword,
        String sslEndpointIdentificationAlgorithm
    ) {
        public MqPreviewRequest(
            UUID sourceDataSourceId,
            String bootstrapServers,
            String topic,
            String consumerGroup,
            String securityProtocol,
            String saslMechanism,
            String saslUsername,
            String saslPassword,
            String autoOffsetReset,
            Integer limit,
            Integer timeoutMs
        ) {
            this(sourceDataSourceId, bootstrapServers, topic, consumerGroup, securityProtocol, saslMechanism, saslUsername, saslPassword, autoOffsetReset, limit, timeoutMs, null, null, null, null, null, null);
        }
    }

    public record MqPullRequest(
        Long taskId,
        UUID sourceDataSourceId,
        String bootstrapServers,
        String topic,
        String consumerGroup,
        String securityProtocol,
        String saslMechanism,
        String saslUsername,
        String saslPassword,
        String autoOffsetReset,
        String targetTable,
        UUID targetDataSourceId,
        Integer maxBatchSize,
        Integer pollTimeoutMs,
        String dataFormat,
        List<String> primaryKeyColumns,
        String sslTruststoreLocation,
        String sslTruststorePassword,
        String sslKeystoreLocation,
        String sslKeystorePassword,
        String sslKeyPassword,
        String sslEndpointIdentificationAlgorithm
    ) {
        public MqPullRequest(
            Long taskId,
            UUID sourceDataSourceId,
            String bootstrapServers,
            String topic,
            String consumerGroup,
            String securityProtocol,
            String saslMechanism,
            String saslUsername,
            String saslPassword,
            String autoOffsetReset,
            String targetTable,
            UUID targetDataSourceId,
            Integer maxBatchSize,
            Integer pollTimeoutMs,
            String dataFormat
        ) {
            this(taskId, sourceDataSourceId, bootstrapServers, topic, consumerGroup, securityProtocol, saslMechanism, saslUsername, saslPassword, autoOffsetReset, targetTable, targetDataSourceId, maxBatchSize, pollTimeoutMs, dataFormat, null, null, null, null, null, null, null);
        }
    }

    @PostMapping("/test")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<KafkaIngestionService.KafkaTestResult> testConnection(@RequestBody MqTestRequest request) {
        KafkaIngestionService.KafkaConnectionConfig cfg = request == null
            ? null
            : new KafkaIngestionService.KafkaConnectionConfig(
                request.sourceDataSourceId(),
                request.bootstrapServers(),
                request.topic(),
                null,
                request.securityProtocol(),
                request.saslMechanism(),
                request.saslUsername(),
                request.saslPassword(),
                null,
                request.timeoutMs(),
                request.sslTruststoreLocation(),
                request.sslTruststorePassword(),
                request.sslKeystoreLocation(),
                request.sslKeystorePassword(),
                request.sslKeyPassword(),
                request.sslEndpointIdentificationAlgorithm()
            );
        return ResponseEntity.ok(kafkaIngestionService.testConnection(cfg));
    }

    @PostMapping("/preview")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<KafkaIngestionService.KafkaPreviewResult> previewMessages(@RequestBody MqPreviewRequest request) {
        KafkaIngestionService.KafkaConnectionConfig cfg = request == null
            ? null
            : new KafkaIngestionService.KafkaConnectionConfig(
                request.sourceDataSourceId(),
                request.bootstrapServers(),
                request.topic(),
                request.consumerGroup(),
                request.securityProtocol(),
                request.saslMechanism(),
                request.saslUsername(),
                request.saslPassword(),
                request.autoOffsetReset(),
                request.timeoutMs(),
                request.sslTruststoreLocation(),
                request.sslTruststorePassword(),
                request.sslKeystoreLocation(),
                request.sslKeystorePassword(),
                request.sslKeyPassword(),
                request.sslEndpointIdentificationAlgorithm()
            );
        return ResponseEntity.ok(kafkaIngestionService.previewMessages(cfg, request == null ? null : request.limit()));
    }

    @PostMapping("/pull")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<KafkaIngestionService.KafkaPullResult> pullBatch(@RequestBody MqPullRequest request) {
        KafkaIngestionService.KafkaPullRequest pull = request == null
            ? null
            : new KafkaIngestionService.KafkaPullRequest(
                request.taskId(),
                new KafkaIngestionService.KafkaConnectionConfig(
                    request.sourceDataSourceId(),
                    request.bootstrapServers(),
                    request.topic(),
                    request.consumerGroup(),
                    request.securityProtocol(),
                    request.saslMechanism(),
                    request.saslUsername(),
                    request.saslPassword(),
                    request.autoOffsetReset(),
                    request.pollTimeoutMs(),
                    request.sslTruststoreLocation(),
                    request.sslTruststorePassword(),
                    request.sslKeystoreLocation(),
                    request.sslKeystorePassword(),
                    request.sslKeyPassword(),
                    request.sslEndpointIdentificationAlgorithm()
                ),
                request.targetTable(),
                request.targetDataSourceId(),
                request.maxBatchSize(),
                request.pollTimeoutMs(),
                request.dataFormat(),
                request.primaryKeyColumns()
            );
        return ResponseEntity.ok(kafkaIngestionService.pullBatch(pull));
    }

    @GetMapping("/checkpoints/{taskId}")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<List<KafkaIngestionService.MqCheckpointDTO>> listCheckpoints(@PathVariable Long taskId) {
        return ResponseEntity.ok(kafkaIngestionService.getCheckpoints(taskId));
    }
}
