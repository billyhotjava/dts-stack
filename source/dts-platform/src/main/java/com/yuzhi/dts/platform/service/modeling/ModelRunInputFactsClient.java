package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.config.DtsIngestionProperties;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.SourceBatch;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/** F3 consumes the F2-owned facts endpoint without changing F2's client or execution state. */
@Component
public class ModelRunInputFactsClient {
    private final RestTemplate http;
    private final DtsIngestionProperties properties;

    public ModelRunInputFactsClient(RestTemplateBuilder builder, DtsIngestionProperties properties) {
        this.http = builder.connectTimeout(Duration.ofSeconds(3)).readTimeout(Duration.ofSeconds(5)).build();
        this.properties = properties;
    }

    public InputFact read(SourceBatch expected, String environment) {
        return requireCommitted(fetch(expected.ingestionTaskId()), expected, environment);
    }

    public InputFact readForRunPlan(SourceBatch expected, String environment) {
        if (ModelingSystemExecution.active()) return read(expected, environment);
        var uri = ingestionUri("/api/ingestion/tasks/{taskId}/facts/committed-batches/{executionId}")
            .queryParam("environment", environment)
            .buildAndExpand(expected.ingestionTaskId(), expected.executionId()).toUri();
        var document = exchange(uri, HttpMethod.GET, new HttpEntity<>(headers(false)), "所选已提交批次不存在");
        return requireCommitted(document, expected, environment);
    }

    public InputFact latest(UUID sourceBindingId, String version, long taskId, String environment) {
        var document = fetch(taskId);
        var attempt = document == null ? null : document.path("lastCommittedBatch").path("execution");
        if (attempt == null || !attempt.path("id").isIntegralNumber() || attempt.path("id").longValue() < 1
            || !attempt.path("batchId").isTextual()) throw conflict("此接入任务尚无可读取的已提交批次");
        var expected = new SourceBatch(sourceBindingId, version, taskId, attempt.path("batchId").textValue(), attempt.path("id").longValue(), null);
        return requireCommitted(document, expected, environment);
    }

    public record BatchSource(UUID sourceBindingId, String resolvedVersion, String reference) {}

    public Map<UUID, List<InputFact>> committedBatches(UUID dataSourceId, String environment, List<BatchSource> sources) {
        if (sources.isEmpty()) return Map.of();
        Map<Relation, List<BatchSource>> byTarget = new LinkedHashMap<>();
        for (var source : sources) {
            byTarget.computeIfAbsent(relation(source.reference(), null), ignored -> new ArrayList<>()).add(source);
        }
        var request = new BatchSearch(dataSourceId, environment, List.copyOf(byTarget.keySet()));
        var headers = headers(false);
        headers.setContentType(MediaType.APPLICATION_JSON);
        var uri = ingestionUri("/api/ingestion/committed-batches/search").build().toUri();
        var document = exchange(uri, HttpMethod.POST, new HttpEntity<>(request, headers), null);
        if (document == null || !document.isArray() || document.size() > byTarget.size() * 20) {
            throw unavailable("接入服务返回的成功批次清单不完整");
        }
        Map<UUID, List<InputFact>> result = new LinkedHashMap<>();
        for (var row : document) {
            var committed = row.path("committedBatch");
            var execution = committed.path("execution");
            var target = committed.path("target");
            var relation = relation(required(target, "tableName"), required(target, "schemaName"));
            var matchingSources = byTarget.get(relation);
            if (matchingSources == null || !dataSourceId.toString().equals(text(target, "dataSourceId"))
                || !row.path("taskId").isIntegralNumber() || !row.path("taskId").canConvertToLong()
                || !execution.path("id").isIntegralNumber() || !execution.path("id").canConvertToLong()) {
                throw unavailable("接入服务返回了来源不匹配的成功批次");
            }
            for (var source : matchingSources) {
                var batch = new SourceBatch(source.sourceBindingId(), source.resolvedVersion(), row.path("taskId").longValue(),
                    required(execution, "batchId"), execution.path("id").longValue(), null);
                var fact = requireCommittedBatch(committed, batch, environment);
                result.computeIfAbsent(source.sourceBindingId(), ignored -> new ArrayList<>()).add(fact);
            }
        }
        var newestFirst = Comparator.comparing(InputFact::committedAt).thenComparingLong(InputFact::executionId).reversed();
        result.replaceAll((id, batches) -> batches.stream().distinct().sorted(newestFirst).limit(20).toList());
        return Map.copyOf(result);
    }

    private record BatchSearch(UUID dataSourceId, String environment, List<Relation> tables) {}

    private JsonNode fetch(long taskId) {
        if (taskId < 1) throw ModelRunPlanContract.invalid("请选择有效的接入任务");
        boolean system = ModelingSystemExecution.active();
        if (system && !ModelingSystemExecution.permitsInput(taskId)) {
            throw new ModelSpecException("MODEL_RUN_INPUT_FACTS_FORBIDDEN", "接入任务不在已批准的定时运行输入范围内", ModelSpecException.Kind.FORBIDDEN);
        }
        String path = system ? "/internal/modeling/input-facts/{taskId}" : "/api/ingestion/tasks/{taskId}/facts";
        var uri = ingestionUri(path).buildAndExpand(taskId).toUri();
        return exchange(uri, HttpMethod.GET, new HttpEntity<>(headers(system)), "所选接入任务不存在");
    }

    private UriComponentsBuilder ingestionUri(String path) {
        if (!properties.isEnabled() || properties.getBaseUrl() == null || properties.getBaseUrl().isBlank()) {
            throw unavailable("接入事实服务尚未配置");
        }
        return UriComponentsBuilder.fromUriString(properties.getBaseUrl()).path(path);
    }

    private HttpHeaders headers(boolean system) {
        var headers = new HttpHeaders();
        headers.set("X-DTS-Service", properties.getServiceName());
        if (properties.getServiceToken() != null && !properties.getServiceToken().isBlank()) {
            headers.set("X-DTS-Service-Token", properties.getServiceToken());
        }
        if (!system) {
            String user = SecurityUtils.getCurrentUserLogin().filter(StringUtils::hasText).orElse(null);
            if (user == null || user.startsWith("service:")) {
                throw new ModelSpecException("MODEL_RUN_INPUT_FACTS_FORBIDDEN", "读取接入事实需要用户身份或已批准的定时运行授权", ModelSpecException.Kind.FORBIDDEN);
            }
            headers.set("X-DTS-User", user.trim());
            List<String> roles = SecurityUtils.getCurrentUserAuthorities().stream()
                .filter(StringUtils::hasText).map(String::trim).distinct().toList();
            if (!roles.isEmpty()) headers.set("X-DTS-Roles", String.join(",", roles));
            SecurityUtils.getCurrentUserDept().ifPresent(dept -> headers.set("X-DTS-Dept", dept));
        }
        return headers;
    }

    private JsonNode exchange(URI uri, HttpMethod method, HttpEntity<?> entity, String notFoundMessage) {
        try {
            return http.exchange(uri, method, entity, JsonNode.class).getBody();
        } catch (HttpClientErrorException.Forbidden forbidden) {
            var translated = new ModelSpecException("MODEL_RUN_INPUT_FACTS_FORBIDDEN", "当前账号无权读取接入批次的提交事实", ModelSpecException.Kind.FORBIDDEN);
            translated.initCause(forbidden);
            throw translated;
        } catch (HttpClientErrorException.NotFound missing) {
            var translated = notFoundMessage == null
                ? unavailable("接入服务尚未提供成功批次查询，请同步升级接入服务")
                : new ModelSpecException("MODEL_RUN_INPUT_TASK_NOT_FOUND", notFoundMessage, ModelSpecException.Kind.UNPROCESSABLE);
            translated.initCause(missing);
            throw translated;
        } catch (RestClientException failure) {
            var translated = unavailable("无法读取接入提交事实，请稍后重试");
            translated.initCause(failure);
            throw translated;
        }
    }

    static InputFact requireCommitted(JsonNode facts, SourceBatch expected, String environment) {
        if (facts == null || !facts.path("schemaVersion").isIntegralNumber()
            || facts.path("schemaVersion").intValue() != 1
            || !facts.path("taskId").isIntegralNumber()
            || facts.path("taskId").longValue() != expected.ingestionTaskId()) {
            throw unavailable("接入提交事实版本或任务身份不匹配");
        }
        return requireCommittedBatch(facts.path("lastCommittedBatch"), expected, environment);
    }

    private static InputFact requireCommittedBatch(JsonNode committed, SourceBatch expected, String environment) {
        JsonNode execution = committed.path("execution");
        JsonNode target = committed.path("target");
        if (!"KNOWN".equals(committed.path("referenceStatus").asText())
            || !"success".equalsIgnoreCase(execution.path("status").asText())
            || !execution.path("id").isIntegralNumber() || execution.path("id").longValue() != expected.executionId()
            || !Objects.equals(expected.batchId(), execution.path("batchId").textValue())
            || !execution.path("rowsWritten").isIntegralNumber() || !execution.path("rowsWritten").canConvertToLong()
            || execution.path("rowsWritten").longValue() < 0) {
            throw conflict("所选批次未成功提交或回执已失效，请重新选择输入批次");
        }
        String targetEnvironment = text(target, "environment");
        if (targetEnvironment != null && !targetEnvironment.equals(environment)) {
            throw conflict("接入批次与运行环境不一致");
        }
        String rawTable = text(target, "tableName");
        String targetSchema = text(target, "schemaName");
        var receipts = new java.util.LinkedHashSet<Relation>();
        JsonNode targetTables = committed.path("targetTables");
        if (targetTables.isArray()) {
            for (JsonNode receipt : targetTables) {
                String name = receipt.isTextual() ? receipt.textValue() : text(receipt, "qualifiedName");
                if (name == null) name = text(receipt, "name");
                if (name == null) throw unavailable("接入批次的目标表回执不完整");
                receipts.add(relation(name, targetSchema));
            }
        }
        if (receipts.size() > 1) {
            throw new ModelSpecException("MODEL_RUN_INPUT_MULTI_TABLE_UNSUPPORTED",
                "该接入任务包含多张目标表，缺少单表行数回执；请使用单表接入任务固定模型输入批次",
                ModelSpecException.Kind.CONFLICT);
        }
        Relation resolved = rawTable == null ? receipts.stream().findFirst().orElse(null) : relation(rawTable, targetSchema);
        if (resolved == null) throw unavailable("接入批次缺少目标表信息");
        if (!receipts.isEmpty() && !receipts.contains(resolved)) {
            throw unavailable("接入批次的目标表与提交回执不一致");
        }
        String schema = resolved.schema();
        String table = resolved.table();
        String ended = required(execution, "endTime");
        String dataSourceId = text(target, "dataSourceId");
        if (dataSourceId == null) {
            throw unavailable("接入批次缺少目标或提交时间信息");
        }
        String coverage = text(committed, "coverageStatus");
        var coverageStatus = coverage != null && java.util.Set.of("RANGE", "AS_OF", "UNSPECIFIED").contains(coverage)
            ? ModelRunPlanContract.InputCoverage.valueOf(coverage) : ModelRunPlanContract.InputCoverage.UNKNOWN;
        var objectId = target.get("objectId");
        if (objectId != null && !objectId.isNull() && (!objectId.isIntegralNumber() || !objectId.canConvertToLong() || objectId.longValue() < 1)) {
            throw unavailable("接入批次的物理对象身份无效");
        }
        return new InputFact(expected.sourceBindingId(), expected.resolvedVersion(), expected.ingestionTaskId(),
            expected.executionId(), expected.batchId(), execution.path("rowsWritten").longValue(), schema, table,
            dataSourceId, text(target, "physicalVersion"), Instant.parse(ended), coverageStatus,
            objectId == null || objectId.isNull() ? null : objectId.longValue());
    }

    private record Relation(String schema, String table) {}
    private static Relation relation(String raw, String configuredSchema) {
        int dot = raw.indexOf('.');
        String schema = dot > 0 && dot < raw.length() - 1 ? unquote(raw.substring(0, dot))
            : configuredSchema == null ? "public" : unquote(configuredSchema);
        String table = unquote(dot > 0 && dot < raw.length() - 1 ? raw.substring(dot + 1) : raw);
        ModelRunPlanContract.identifier(schema);
        ModelRunPlanContract.identifier(table);
        return new Relation(schema, table);
    }

    private static String unquote(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String text(JsonNode node, String key) {
        var value = node.get(key);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }
    private static String required(JsonNode node, String key) {
        var value = text(node, key);
        if (value == null) throw unavailable("接入批次缺少目标或提交时间信息");
        return value;
    }
    private static ModelSpecException unavailable(String message) {
        return new ModelSpecException("MODEL_RUN_INPUT_FACTS_UNAVAILABLE", message, ModelSpecException.Kind.UNPROCESSABLE);
    }
    private static ModelSpecException conflict(String message) {
        return new ModelSpecException("MODEL_RUN_INPUT_BATCH_CHANGED", message, ModelSpecException.Kind.CONFLICT);
    }
}
