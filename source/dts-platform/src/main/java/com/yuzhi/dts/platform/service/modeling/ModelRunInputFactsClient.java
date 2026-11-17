package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.config.DtsIngestionProperties;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.governance.DefaultLakeDatasetGuard;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.SourceBatch;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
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
    @Autowired(required = false)
    private DefaultLakeDatasetGuard defaultLake;

    public ModelRunInputFactsClient(RestTemplateBuilder builder, DtsIngestionProperties properties) {
        this.http = builder.connectTimeout(Duration.ofSeconds(3)).readTimeout(Duration.ofSeconds(5)).build();
        this.properties = properties;
    }

    public InputFact read(SourceBatch expected, String environment) {
        return requireCommitted(fetch(expected.ingestionTaskId()), expected, environment, resolveDefaultLakeId());
    }

    public InputFact latest(java.util.UUID sourceBindingId, String version, long taskId, String environment) {
        var document = fetch(taskId);
        var attempt = document == null ? null : document.path("lastCommittedBatch").path("execution");
        if (attempt == null || !attempt.path("id").isIntegralNumber() || attempt.path("id").longValue() < 1
            || !attempt.path("batchId").isTextual()) throw conflict("此接入任务尚无可读取的已提交批次");
        var expected = new SourceBatch(sourceBindingId, version, taskId, attempt.path("batchId").textValue(), attempt.path("id").longValue(), null);
        return requireCommitted(document, expected, environment, resolveDefaultLakeId());
    }

    private UUID resolveDefaultLakeId() {
        return defaultLake == null ? null : defaultLake.currentDefaultLakeSourceId().orElse(null);
    }

    private JsonNode fetch(long taskId) {
        if (taskId < 1) throw ModelRunPlanContract.invalid("请选择有效的接入任务");
        if (!properties.isEnabled() || properties.getBaseUrl() == null || properties.getBaseUrl().isBlank()) {
            throw unavailable("接入事实服务尚未配置");
        }
        var headers = new HttpHeaders();
        headers.set("X-DTS-Service", properties.getServiceName());
        if (properties.getServiceToken() != null && !properties.getServiceToken().isBlank()) {
            headers.set("X-DTS-Service-Token", properties.getServiceToken());
        }
        SecurityUtils.getCurrentUserLogin()
            .filter(StringUtils::hasText)
            .map(String::trim)
            .ifPresent(user -> headers.set("X-DTS-User", user));
        List<String> roles = SecurityUtils.getCurrentUserAuthorities()
            .stream()
            .filter(StringUtils::hasText)
            .map(String::trim)
            .distinct()
            .toList();
        if (!roles.isEmpty()) {
            headers.set("X-DTS-Roles", String.join(",", roles));
        }
        var uri = UriComponentsBuilder.fromUriString(properties.getBaseUrl())
            .path("/api/ingestion/tasks/{taskId}/facts").buildAndExpand(taskId).toUri();
        try {
            return http.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class).getBody();
        } catch (HttpClientErrorException.Forbidden forbidden) {
            var translated = new ModelSpecException("MODEL_RUN_INPUT_FACTS_FORBIDDEN", "当前账号无权读取该接入任务的提交事实", ModelSpecException.Kind.FORBIDDEN);
            translated.initCause(forbidden);
            throw translated;
        } catch (HttpClientErrorException.NotFound missing) {
            var translated = new ModelSpecException("MODEL_RUN_INPUT_TASK_NOT_FOUND", "所选接入任务不存在", ModelSpecException.Kind.UNPROCESSABLE);
            translated.initCause(missing);
            throw translated;
        } catch (RestClientException failure) {
            var translated = unavailable("无法读取接入提交事实，请稍后重新生成运行计划");
            translated.initCause(failure);
            throw translated;
        }
    }

    static InputFact requireCommitted(JsonNode facts, SourceBatch expected, String environment) {
        return requireCommitted(facts, expected, environment, null);
    }

    static InputFact requireCommitted(JsonNode facts, SourceBatch expected, String environment, java.util.UUID defaultLakeDataSourceId) {
        if (facts == null || !facts.path("schemaVersion").isIntegralNumber()
            || facts.path("schemaVersion").intValue() != 1
            || !facts.path("taskId").isIntegralNumber()
            || facts.path("taskId").longValue() != expected.ingestionTaskId()) {
            throw unavailable("接入提交事实版本或任务身份不匹配");
        }
        JsonNode committed = facts.path("lastCommittedBatch");
        JsonNode execution = committed.path("execution");
        JsonNode target = committed.path("target");
        if (!"KNOWN".equals(committed.path("referenceStatus").asText())
            || !"success".equalsIgnoreCase(execution.path("status").asText())
            || !execution.path("id").isIntegralNumber() || execution.path("id").longValue() != expected.executionId()
            || !Objects.equals(expected.batchId(), execution.path("batchId").textValue())
            || !execution.path("rowsWritten").isIntegralNumber() || !execution.path("rowsWritten").canConvertToLong()
            || execution.path("rowsWritten").longValue() < 0) {
            throw conflict("所选批次未提交、已被替换或缺少提交行数，请重新选择输入批次");
        }
        String targetEnvironment = text(target, "environment");
        if (targetEnvironment != null && !targetEnvironment.equals(environment)) {
            throw conflict("接入批次与运行环境不一致");
        }
        String rawTable = text(target, "tableName");
        JsonNode targetTables = committed.path("targetTables");
        if (rawTable == null && targetTables.isArray()) {
            if (targetTables.size() > 1) {
                throw new ModelSpecException("MODEL_RUN_INPUT_MULTI_TABLE_UNSUPPORTED",
                    "该接入任务包含多张目标表，缺少单表行数回执；请使用单表接入任务固定模型输入批次",
                    ModelSpecException.Kind.CONFLICT);
            }
            if (targetTables.size() == 1) {
                JsonNode only = targetTables.get(0);
                rawTable = text(only, "qualifiedName");
                if (rawTable == null) rawTable = text(only, "name");
            }
        }
        if (rawTable == null) {
            throw unavailable("接入批次缺少目标或提交时间信息");
        }
        String schema = text(target, "schemaName");
        String table = rawTable;
        int dot = rawTable.indexOf('.');
        if (dot > 0 && dot < rawTable.length() - 1) {
            schema = unquote(rawTable.substring(0, dot));
            table = unquote(rawTable.substring(dot + 1));
        } else {
            schema = schema == null ? "public" : unquote(schema);
            table = unquote(rawTable);
        }
        ModelRunPlanContract.identifier(schema);
        ModelRunPlanContract.identifier(table);
        String ended = required(execution, "endTime");
        String dataSourceId = text(target, "dataSourceId");
        if (dataSourceId == null && defaultLakeDataSourceId != null) {
            dataSourceId = defaultLakeDataSourceId.toString();
        }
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
