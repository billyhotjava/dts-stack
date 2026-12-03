package com.yuzhi.dts.ingestion.service.etl.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.ExecutionFailureClassifier;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class ApiIngestionExecutor {

    @FunctionalInterface
    interface PlanRunner {
        ApiIngestionResult run(ExecutionPlan plan, ExecutionContext context) throws Exception;
    }

    public record ExecutionContext(
        Long taskId,
        Long executionId,
        String taskName,
        String batchId,
        IngestionTask task,
        IngestionExecution execution
    ) {}

    @FunctionalInterface
    private interface ControlledPlanRunner {
        ApiIngestionResult run(ExecutionPlan plan, ExecutionContext context, ApiExecutionWorkers.Control control) throws Exception;
    }

    private final ControlledPlanRunner planRunner;
    private final ApiExecutionWorkers workers;
    private final ApiRawLandingService rawLanding;
    private final MeterRegistry meterRegistry;
    private final ApiProperties apiProperties;

    @Autowired
    public ApiIngestionExecutor(
        ApiHttpEngine httpEngine,
        ApiRawLandingService rawLandingService,
        MeterRegistry meterRegistry,
        ApiProperties apiProperties
    ) {
        this.rawLanding = rawLandingService;
        this.meterRegistry = meterRegistry;
        this.apiProperties = java.util.Objects.requireNonNull(apiProperties, "apiProperties");
        this.workers = new ApiExecutionWorkers(apiProperties.getExecutor().getPoolSize());
        this.planRunner = (plan, context, control) -> runHttpPlan(httpEngine, rawLandingService, plan, context, control,
            result -> applyLineageSnapshot(plan, context, result));
    }

    public ApiIngestionExecutor(ApiHttpEngine httpEngine, ApiRawLandingService rawLandingService) {
        this(httpEngine, rawLandingService, null, new ApiProperties());
    }

    ApiIngestionExecutor(ApiHttpEngine httpEngine) {
        this(httpEngine, null, null, new ApiProperties());
    }

    ApiIngestionExecutor(PlanRunner planRunner) {
        this(planRunner, null, new ApiProperties());
    }

    ApiIngestionExecutor(PlanRunner planRunner, MeterRegistry meterRegistry) {
        this(planRunner, meterRegistry, new ApiProperties());
    }

    ApiIngestionExecutor(PlanRunner planRunner, MeterRegistry meterRegistry, ApiProperties apiProperties) {
        this((plan, context, control) -> planRunner.run(plan, context), meterRegistry, apiProperties);
        java.util.Objects.requireNonNull(planRunner, "planRunner");
    }

    private ApiIngestionExecutor(ControlledPlanRunner planRunner, MeterRegistry meterRegistry, ApiProperties apiProperties) {
        this.rawLanding = null;
        this.planRunner = planRunner;
        this.meterRegistry = meterRegistry;
        this.apiProperties = java.util.Objects.requireNonNull(apiProperties, "apiProperties");
        this.workers = new ApiExecutionWorkers(apiProperties.getExecutor().getPoolSize());
    }

    public void requireBulkLoadMode(ExecutionPlan plan, IngestionTask task, String loadMode) {
        rawLanding.requireBulkLoadMode(plan, task, loadMode);
    }

    public ApiIngestionResult execute(ExecutionPlan plan, IngestionTask task, IngestionExecution execution) {
        validate(plan, task, execution);
        Long taskId = task.getId();
        long startNanos = System.nanoTime();
        ExecutionContext context = new ExecutionContext(taskId, execution.getId(), task.getName(), execution.getBatchId(), task, execution);
        ApiIngestionResult resolved;
        try {
            resolved = java.util.Objects.requireNonNull(runWithTimeout(plan, context), "API 入湖执行未返回结果");
        } catch (RuntimeException ex) {
            if (!(ex instanceof ApiCommitUnconfirmedException))
                recordMetrics(plan, context, null, ex, startNanos);
            throw ex;
        } catch (Exception ex) {
            IllegalStateException wrapped = new IllegalStateException("API 入湖执行失败: " + ex.getMessage(), ex);
            recordMetrics(plan, context, null, wrapped, startNanos);
            throw wrapped;
        }
        try {
            applyLineageSnapshot(plan, context, resolved);
            recordMetrics(plan, context, resolved, null, startNanos);
        } catch (RuntimeException postCommitFailure) {
            if (resolved.success())
                throw new ApiCommitUnconfirmedException("API 已完成目标提交，平台执行信息待原批次回执恢复", postCommitFailure);
            throw postCommitFailure;
        }
        return resolved;
    }

    public ApiRawLandingService.CommitObservation observeCommit(IngestionTask task, IngestionExecution execution) throws Exception {
        if (rawLanding == null) throw new IllegalStateException("API_RECEIPT_STORE_UNAVAILABLE");
        return rawLanding.observeCommit(task, execution);
    }

    private ApiIngestionResult runWithTimeout(ExecutionPlan plan, ExecutionContext context) throws Exception {
        return workers.execute(context.taskId(), context.executionId(), apiProperties.getExecutionTimeout(),
            control -> planRunner.run(plan, context, control));
    }

    /** Absence on this process is UNKNOWN, never proof another worker has stopped. */
    public WorkerFact workerFact(long taskId, Long executionId) {
        return workers.observe(taskId, executionId);
    }

    public record WorkerFact(String scope, Long executionId, String phase, java.time.Instant observedAt) {}

    @jakarta.annotation.PreDestroy
    void shutdownWorkers() {
        workers.close();
    }

    private void validate(ExecutionPlan plan, IngestionTask task, IngestionExecution execution) {
        if (plan == null) {
            throw new IllegalArgumentException("API 执行计划不能为空");
        }
        if (!"api-http".equalsIgnoreCase(plan.engine())) {
            throw new IllegalArgumentException("不支持的 API 执行引擎: " + plan.engine());
        }
        if (task == null || task.getId() == null) {
            throw new IllegalArgumentException("API 入湖任务不能为空");
        }
        if (execution == null || execution.getId() == null) {
            throw new IllegalArgumentException("API 执行记录不能为空");
        }
    }

    private static ApiIngestionResult runHttpPlan(
        ApiHttpEngine httpEngine,
        ApiRawLandingService rawLandingService,
        ExecutionPlan plan,
        ExecutionContext context,
        ApiExecutionWorkers.Control control,
        java.util.function.Consumer<ApiIngestionResult> captureLineage
    ) throws Exception {
        java.util.Objects.requireNonNull(httpEngine, "API HTTP 引擎未初始化");
        Map<String, String> checkpoints = rawLandingService != null && !isBackfill(context.execution())
            ? rawLandingService.loadCheckpoints(plan, context.task()) : Map.of();
        ApiPageStatistics statistics = new ApiPageStatistics();
        ApiRawLandingService.LandingResult landing;
        if (rawLandingService == null) {
            httpEngine.execute(plan, context.execution(), checkpoints, page -> {
                control.checkRunning();
                statistics.accept(page);
            });
            landing = new ApiRawLandingService.LandingResult(0L, List.of(), Map.of());
        } else {
            try (ApiRawLandingService.LandingSession session =
                rawLandingService.openSession(plan, context.task(), context.execution(), control, checkpoints)) {
                ApiSnapshotBodyReader snapshot = session.snapshotReader();
                if (snapshot != null) {
                    httpEngine.execute(plan, context.execution(), checkpoints, statistics::accept, (page, body, limit) -> {
                        var counts = session.stageSnapshot(snapshot, page, body, limit);
                        statistics.accept(page, counts.rows(), counts.bytes());
                    });
                } else {
                    httpEngine.execute(plan, context.execution(), checkpoints, page -> {
                        session.accept(page);
                        statistics.accept(page);
                    });
                }
                landing = session.publish(captureLineage);
            }
        }
        Map<String, Object> metrics = statistics.metrics();
        metrics.put("engine", plan.engine());
        metrics.put("taskId", context.taskId());
        metrics.put("executionId", context.executionId());
        metrics.put("rowsWritten", landing.rowsWritten());
        metrics.putAll(landing.metrics());
        return ApiIngestionResult.success(statistics.rowsRead(), landing.rowsWritten(), metrics);
    }

    private static boolean isBackfill(IngestionExecution execution) {
        return execution != null && (execution.getBackfillWindowStart() != null || execution.getBackfillWindowEnd() != null);
    }

    private void recordMetrics(
        ExecutionPlan plan,
        ExecutionContext context,
        ApiIngestionResult result,
        Throwable failure,
        long startNanos
    ) {
        if (meterRegistry == null) {
            return;
        }
        boolean success = failure == null && (result == null || result.success());
        String outcome = success ? "success" : "failed";
        Tags baseTags = metricTags(plan, context, outcome);
        meterRegistry.timer("dts_api_ingestion_duration", baseTags).record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        if (success && result != null) {
            meterRegistry.counter("dts_api_ingestion_records", baseTags).increment(Math.max(0L, valueOrZero(result.rowsRead())));
            meterRegistry.counter("dts_api_ingestion_pages", baseTags)
                .increment(Math.max(0L, metricLong(result.metrics(), "pages", "resources")));
            return;
        }
        String category = failure == null
            ? ExecutionFailureClassifier.classify(result == null ? null : result.errorMessage())
            : failureCategory(failure);
        meterRegistry.counter("dts_api_ingestion_failures", baseTags.and("category", category)).increment();
    }

    private Tags metricTags(ExecutionPlan plan, ExecutionContext context, String outcome) {
        return Tags.of(
            "taskId",
            context.taskId() == null ? "unknown" : context.taskId().toString(),
            "taskName",
            StringUtils.hasText(context.taskName()) ? context.taskName() : "unknown",
            "engine",
            StringUtils.hasText(plan == null ? null : plan.engine()) ? plan.engine() : "unknown",
            "connectorType",
            StringUtils.hasText(plan == null ? null : plan.connectorType()) ? plan.connectorType() : "unknown",
            "outcome",
            outcome
        );
    }

    private String failureCategory(Throwable failure) {
        if (failure instanceof ApiHttpException apiHttpException) {
            return ExecutionFailureClassifier.classify(apiHttpException.getCode() + ": " + apiHttpException.getMessage());
        }
        return ExecutionFailureClassifier.classify(failure == null ? null : failure.getMessage());
    }

    private long valueOrZero(Long value) {
        return value == null ? 0L : value;
    }

    private long metricLong(Map<String, Object> metrics, String... keys) {
        if (metrics == null || keys == null) {
            return 0L;
        }
        for (String key : keys) {
            Object value = metrics.get(key);
            if (value instanceof Number number) {
                return number.longValue();
            }
            if (value != null) {
                try {
                    return Long.parseLong(String.valueOf(value));
                } catch (NumberFormatException ignored) {
                    // try next key
                }
            }
        }
        return 0L;
    }

    private void applyLineageSnapshot(ExecutionPlan plan, ExecutionContext context, ApiIngestionResult result) {
        if (context.execution() == null || result == null || !result.success()) {
            return;
        }
        Map<String, Object> payload = safeMap(plan == null ? null : plan.payload());
        Object rawMappings = payload.get("odsMappings");
        if (!(rawMappings instanceof Iterable<?> mappings)) {
            return;
        }
        ArrayNode sources = JsonNodeFactory.instance.arrayNode();
        ArrayNode targets = JsonNodeFactory.instance.arrayNode();
        String namespace = sourceNamespace(payload, context.task());
        for (Object item : mappings) {
            Map<String, Object> mapping = safeMap(item);
            String source = text(mapping.get("source"));
            String target = text(mapping.get("target"));
            if (StringUtils.hasText(source)) {
                sources.add(apiSourceDataset(source, namespace, payload, context.task(), result));
            }
            ObjectNode targetNode = targetDataset(target, source, plan, context, result);
            if (targetNode != null) {
                targets.add(targetNode);
            }
        }
        if (!sources.isEmpty()) {
            context.execution().setSourceTables(sources);
        }
        if (!targets.isEmpty()) {
            context.execution().setTargetTables(targets);
        }
    }

    private ObjectNode apiSourceDataset(
        String source,
        String namespace,
        Map<String, Object> payload,
        IngestionTask task,
        ApiIngestionResult result
    ) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("role", "source");
        node.put("name", source);
        node.put("namespace", namespace);
        node.put("qualifiedName", namespace + "." + source);
        node.put("sourceType", "api");
        String dataSourceId = text(payload.get("sourceDataSourceId"));
        if (!StringUtils.hasText(dataSourceId) && task != null && task.getSourceDataSourceId() != null) {
            dataSourceId = task.getSourceDataSourceId().toString();
        }
        if (StringUtils.hasText(dataSourceId)) {
            node.put("dataSourceId", dataSourceId);
        }
        Map<String, Object> stats = resourceStats(result, source);
        if (!stats.isEmpty()) {
            putLong(node, "rowsRead", stats.get("rowsRead"));
            putLong(node, "pageCount", stats.get("pageCount"));
            putText(node, "status", stats.get("status"));
            putText(node, "cursorValue", stats.get("cursorValue"));
            putText(node, "endpoint", stats.get("endpoint"));
            putLong(node, "httpStatus", stats.get("httpStatus"));
        } else if (result != null && result.rowsRead() != null) {
            node.put("rowsRead", result.rowsRead());
        }
        return node;
    }

    private ObjectNode targetDataset(
        String target,
        String resourceId,
        ExecutionPlan plan,
        ExecutionContext context,
        ApiIngestionResult result
    ) {
        if (!StringUtils.hasText(target)) {
            return null;
        }
        String namespace = null;
        String name = target;
        int idx = target.lastIndexOf('.');
        if (idx >= 0) {
            namespace = target.substring(0, idx);
            name = target.substring(idx + 1);
        }
        if (!StringUtils.hasText(name)) {
            return null;
        }
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("role", "target");
        node.put("name", name);
        node.put("qualifiedName", target);
        if (StringUtils.hasText(namespace)) {
            node.put("namespace", namespace);
        }
        node.put("sourceType", "api");
        node.put("landingMode", "raw_ods");
        if (StringUtils.hasText(resourceId)) {
            node.put("resourceId", resourceId);
        }
        ApiSourceContracts.ApiLandingPolicy landingPolicy = ApiSourceContracts.defaultLandingPolicy();
        node.put("landingStatus", "SUCCESS");
        node.put("rawRecordColumn", landingPolicy.rawRecordColumn());
        ArrayNode technicalColumns = node.putArray("technicalColumns");
        landingPolicy.technicalColumns().forEach(technicalColumns::add);
        List<Map<String, Object>> fieldSnapshot = landingFieldSnapshot(landingPolicy);
        ArrayNode fieldSnapshotNode = node.putArray("fieldSnapshot");
        for (Map<String, Object> field : fieldSnapshot) {
            ObjectNode fieldNode = fieldSnapshotNode.addObject();
            fieldNode.put("name", text(field.get("name")));
            fieldNode.put("type", text(field.get("type")));
            fieldNode.put("nullable", Boolean.TRUE.equals(field.get("nullable")));
            fieldNode.put("technical", Boolean.TRUE.equals(field.get("technical")));
        }
        node.put("fieldSnapshotChecksum", normalizedChecksum(fieldSnapshot));
        Map<String, Object> stats = resourceStats(result, resourceId);
        putText(node, "cursorValue", stats.get("cursorValue"));
        Long resourceRowsWritten = metricLong(result, resourceId == null ? null : resourceId + ".rowsWritten");
        if (resourceRowsWritten != null) {
            node.put("rowsWritten", resourceRowsWritten);
        } else if (result != null && result.rowsWritten() != null) {
            node.put("rowsWritten", result.rowsWritten());
        }
        String executionId = executionIdentifier(context);
        if (StringUtils.hasText(executionId)) {
            node.put("executionId", executionId);
        }
        String configChecksum = normalizedConfigChecksum(plan);
        if (StringUtils.hasText(configChecksum)) {
            node.put("configChecksum", configChecksum);
        }
        return node;
    }

    private String executionIdentifier(ExecutionContext context) {
        if (context == null) {
            return null;
        }
        String externalExecutionId = context.execution() == null ? null : text(context.execution().getExecutionId());
        return StringUtils.hasText(externalExecutionId)
            ? externalExecutionId
            : context.executionId() == null ? null : context.executionId().toString();
    }

    private Long metricLong(ApiIngestionResult result, String key) {
        if (result == null || result.metrics() == null || !StringUtils.hasText(key)) {
            return null;
        }
        return longObject(result.metrics().get(key));
    }

    private String normalizedConfigChecksum(ExecutionPlan plan) {
        if (plan == null) {
            return null;
        }
        return normalizedChecksum(plan.engine(), plan.connectorType(), plan.contractVersion(), plan.payload(), plan.checkpointPolicy());
    }

    private String normalizedChecksum(Object... values) {
        StringBuilder normalized = new StringBuilder();
        if (values != null) {
            for (Object value : values) {
                appendNormalizedValue(normalized, value);
            }
        }
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(normalized.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private List<Map<String, Object>> landingFieldSnapshot(ApiSourceContracts.ApiLandingPolicy policy) {
        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(Map.of("name", policy.rawRecordColumn(), "type", "jsonb", "nullable", false, "technical", false));
        for (String technicalColumn : policy.technicalColumns()) {
            fields.add(Map.of("name", technicalColumn, "type", "text", "nullable", true, "technical", true));
        }
        return List.copyOf(fields);
    }

    private void appendNormalizedValue(StringBuilder normalized, Object value) {
        if (value == null) {
            normalized.append("null");
        } else if (value instanceof Map<?, ?> map) {
            normalized.append('{');
            map.entrySet()
                .stream()
                .filter(entry -> entry.getKey() != null)
                .sorted(Comparator.comparing(entry -> String.valueOf(entry.getKey())))
                .forEach(entry -> {
                    appendNormalizedValue(normalized, String.valueOf(entry.getKey()));
                    normalized.append(':');
                    appendNormalizedValue(normalized, entry.getValue());
                    normalized.append(';');
                });
            normalized.append('}');
        } else if (value instanceof Iterable<?> items) {
            normalized.append('[');
            for (Object item : items) {
                appendNormalizedValue(normalized, item);
                normalized.append(';');
            }
            normalized.append(']');
        } else if (value instanceof ExecutionPlan.CheckpointPolicy checkpointPolicy) {
            normalized.append("checkpoint(");
            appendNormalizedValue(normalized, checkpointPolicy.type());
            normalized.append(';');
            appendNormalizedValue(normalized, checkpointPolicy.cursorField());
            normalized.append(';');
            appendNormalizedValue(normalized, checkpointPolicy.updateMode());
            normalized.append(')');
        } else {
            normalized.append(value);
        }
        normalized.append('|');
    }

    private String sourceNamespace(Map<String, Object> payload, IngestionTask task) {
        String dataSourceId = text(payload.get("sourceDataSourceId"));
        if (!StringUtils.hasText(dataSourceId) && task != null && task.getSourceDataSourceId() != null) {
            dataSourceId = task.getSourceDataSourceId().toString();
        }
        return StringUtils.hasText(dataSourceId) ? "api:" + dataSourceId : "api";
    }

    private Map<String, Object> resourceStats(ApiIngestionResult result, String resourceId) {
        if (result == null || result.metrics() == null || !StringUtils.hasText(resourceId)) {
            return Map.of();
        }
        Object rawStats = result.metrics().get("resourceStats");
        if (!(rawStats instanceof Iterable<?> stats)) {
            return Map.of();
        }
        for (Object item : stats) {
            Map<String, Object> stat = safeMap(item);
            if (resourceId.equals(text(stat.get("resourceId")))) {
                return stat;
            }
        }
        return Map.of();
    }

    private void putLong(ObjectNode node, String field, Object value) {
        Long resolved = longObject(value);
        if (resolved != null) {
            node.put(field, resolved);
        }
    }

    private void putText(ObjectNode node, String field, Object value) {
        String resolved = text(value);
        if (StringUtils.hasText(resolved)) {
            node.put(field, resolved);
        }
    }

    private static long longValue(Object value) {
        Long resolved = longObject(value);
        return resolved == null ? 0L : resolved;
    }

    private static Long longObject(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Map<String, Object> safeMap(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null) {
                result.put(String.valueOf(key), item);
            }
        });
        return result;
    }

    private static String text(Object value) {
        return value == null || !StringUtils.hasText(String.valueOf(value)) ? null : String.valueOf(value).trim();
    }
}
