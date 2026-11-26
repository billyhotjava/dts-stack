package com.yuzhi.dts.ingestion.service.infra;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionSchemaSnapshot;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionSchemaSnapshotRepository;
import com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class PlatformInfraClient {

    private static final Logger LOG = LoggerFactory.getLogger(PlatformInfraClient.class);
    private static final String SERVICE_HEADER = "X-DTS-Service";
    private static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";

    private final RestTemplate restTemplate;
    private final IngestionSettingsService settingsService;
    private final ObjectMapper objectMapper;
    private final IngestionOutboundPlatformProperties outboundProps;
    private final IngestionSchemaSnapshotRepository schemaSnapshotRepository;

    public PlatformInfraClient(
        RestTemplateBuilder builder,
        IngestionSettingsService settingsService,
        ObjectMapper objectMapper,
        IngestionOutboundPlatformProperties outboundProps,
        IngestionSchemaSnapshotRepository schemaSnapshotRepository
    ) {
        this.restTemplate = builder.setConnectTimeout(Duration.ofSeconds(5)).setReadTimeout(Duration.ofSeconds(10)).build();
        this.settingsService = settingsService;
        this.objectMapper = objectMapper;
        this.outboundProps = outboundProps;
        this.schemaSnapshotRepository = schemaSnapshotRepository;
    }

    /** A successful empty set means all requested model heads are absent. Transport/contract failures propagate. */
    public java.util.Set<UUID> existingModelIds(java.util.Collection<UUID> ids) {
        HttpHeaders headers=new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        JsonNode body=restTemplate.exchange(buildUri("/internal/modeling/model-specs/existence"),HttpMethod.POST,
            new HttpEntity<>(Map.of("modelSpecIds",ids),headers),JsonNode.class).getBody();
        if (body==null || body.path("status").asInt(-1)!=200 || !body.path("data").isArray()) {
            throw new IllegalStateException("MODEL_EXISTENCE_RESPONSE_INVALID");
        }
        var existing=new java.util.HashSet<UUID>();
        for (JsonNode value : body.path("data")) {
            UUID id=UUID.fromString(value.asText());
            if (!ids.contains(id)) throw new IllegalStateException("MODEL_EXISTENCE_SCOPE_INVALID");
            existing.add(id);
        }
        return existing;
    }

    public void removeDeletedTaskLineageReceipt(long taskId) {
        HttpHeaders headers=new HttpHeaders();
        applyServiceHeaders(headers);
        restTemplate.exchange(buildUri("/catalog/lineage/ingestion-tasks/"+taskId+"/receipt"),HttpMethod.DELETE,
            new HttpEntity<>(headers),Void.class);
    }

    private volatile CachedDefaultLake cachedDefaultLake;

    private record CachedDefaultLake(String dataSourceId, Instant fetchedAt) {}

    public record TargetPolicyQuery(String database, String schema, String table, Long objectId) {
        public TargetPolicyQuery(String database, String schema, String table) {
            this(database, schema, table, null);
        }
    }

    public record DownstreamModelRef(String modelName, String layer, String ownerDept) {
        public DownstreamModelRef(String modelName, String layer) {
            this(modelName, layer, null);
        }
    }

    public record TargetStructurePolicyItem(
        String database,
        String schema,
        String table,
        String category,
        boolean ingestionAllowed,
        boolean structureMutationAllowed,
        List<DownstreamModelRef> downstreamModels,
        boolean managedStg,
        Boolean modelOwnedOds
    ) {
        public TargetStructurePolicyItem(
            String database,
            String schema,
            String table,
            String category,
            boolean ingestionAllowed,
            boolean structureMutationAllowed,
            List<DownstreamModelRef> downstreamModels
        ) {
            this(database, schema, table, category, ingestionAllowed, structureMutationAllowed, downstreamModels, false, null);
        }

        public TargetStructurePolicyItem(
            String database,
            String schema,
            String table,
            String category,
            boolean ingestionAllowed,
            boolean structureMutationAllowed,
            List<DownstreamModelRef> downstreamModels,
            boolean managedStg
        ) {
            this(database, schema, table, category, ingestionAllowed, structureMutationAllowed, downstreamModels, managedStg, null);
        }

        public boolean isModelDerived() {
            return "MODEL_DERIVED".equalsIgnoreCase(category) || !ingestionAllowed;
        }
    }

    public record TargetStructurePolicyResult(
        boolean platformReachable,
        Map<String, TargetStructurePolicyItem> items
    ) {
        public static TargetStructurePolicyResult unreachable() {
            return new TargetStructurePolicyResult(false, Map.of());
        }

        public TargetStructurePolicyItem find(String schema, String table) {
            if (items == null || items.isEmpty() || !StringUtils.hasText(table)) {
                return null;
            }
            String effectiveSchema = StringUtils.hasText(schema) ? schema.trim().toLowerCase(java.util.Locale.ROOT) : "public";
            String normalizedTable = table.trim().toLowerCase(java.util.Locale.ROOT);
            TargetStructurePolicyItem exact = items.get(effectiveSchema + "." + normalizedTable);
            if (exact != null) {
                return exact;
            }
            TargetStructurePolicyItem legacy = items.get(normalizedTable);
            if (legacy != null) return legacy;
            return items.values().stream()
                .filter(item -> effectiveSchema.equalsIgnoreCase(item.schema()) && normalizedTable.equalsIgnoreCase(item.table()))
                .findFirst().orElse(null);
        }

        public TargetStructurePolicyItem findExact(String database, String schema, String table) {
            if (items == null || !StringUtils.hasText(database) || schema == null || table == null) return null;
            TargetStructurePolicyItem exact = items.get(policyKey(database, schema, table));
            if (exact != null) return exact;
            return items.values().stream()
                .filter(item -> database.equals(item.database()) && schema.equals(item.schema()) && table.equals(item.table()))
                .findFirst().orElse(null);
        }
    }

    /**
     * Read-only target structure policy lookup against dts-platform.
     * Never throws on platform unavailability; callers receive platformReachable=false so ingestion is not blocked.
     */
    public TargetStructurePolicyResult inspectTargetStructurePolicy(
        UUID dataSourceId,
        List<TargetPolicyQuery> targets,
        Long taskId
    ) {
        if (targets == null || targets.isEmpty()) {
            return new TargetStructurePolicyResult(true, Map.of());
        }
        Map<String, TargetStructurePolicyItem> aggregated = new LinkedHashMap<>();
        boolean verifyObjectIds = targets.stream().anyMatch(query -> query.objectId() != null);
        int batchSize = 500;
        for (int start = 0; start < targets.size(); start += batchSize) {
            List<TargetPolicyQuery> batch = targets.subList(start, Math.min(start + batchSize, targets.size()));
            var payload = objectMapper.createObjectNode();
            if (dataSourceId != null) {
                payload.put("dataSourceId", dataSourceId.toString());
            }
            if (taskId != null) {
                payload.put("taskId", taskId);
            }
            var array = payload.putArray("targets");
            Map<String, Long> expectedObjectIds = verifyObjectIds ? new LinkedHashMap<>() : null;
            for (TargetPolicyQuery query : batch) {
                String database = StringUtils.hasText(query.database()) ? query.database().trim() : "default";
                String schema = StringUtils.hasText(query.schema()) ? query.schema().trim() : "public";
                String table = query.table().trim();
                var item = array.addObject();
                item.put("database", database);
                item.put("schema", schema);
                item.put("table", table);
                if (query.objectId() != null) item.put("objectId", query.objectId());
                if (expectedObjectIds != null) expectedObjectIds.put(policyKey(database, schema, table), query.objectId());
            }
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            applyServiceHeaders(headers);
            try {
                ResponseEntity<JsonNode> response = restTemplate.exchange(
                    buildUri("/internal/modeling/ingestion-targets/structure-policy"),
                    HttpMethod.POST,
                    new HttpEntity<>(payload, headers),
                    JsonNode.class
                );
                if (response.getStatusCode().is4xxClientError()) {
                    throw new IllegalStateException(
                        "INGESTION_TARGET_POLICY_REJECTED：平台拒绝目标表策略校验（HTTP " + response.getStatusCode().value() + "）"
                    );
                }
                JsonNode body = response.getBody();
                if (!response.getStatusCode().is2xxSuccessful() || body == null) {
                    return TargetStructurePolicyResult.unreachable();
                }
                JsonNode data = body.has("data") ? body.get("data") : body;
                if (data == null || data.isNull()) {
                    return TargetStructurePolicyResult.unreachable();
                }
                parsePolicyData(data, batch, expectedObjectIds, aggregated);
            } catch (HttpStatusCodeException ex) {
                if (ex.getStatusCode().is4xxClientError()) {
                    throw new IllegalStateException(
                        "INGESTION_TARGET_POLICY_REJECTED：平台拒绝目标表策略校验（HTTP " + ex.getStatusCode().value() + "）",
                        ex
                    );
                }
                LOG.warn("Platform target structure policy unavailable (HTTP {}): {}", ex.getStatusCode().value(), ex.getMessage());
                return TargetStructurePolicyResult.unreachable();
            } catch (IllegalStateException ex) {
                if (ex.getMessage() != null && ex.getMessage().startsWith("INGESTION_TARGET_POLICY_REJECTED")) {
                    throw ex;
                }
                LOG.warn("Platform target structure policy unavailable: {}", ex.getMessage());
                return TargetStructurePolicyResult.unreachable();
            } catch (Exception ex) {
                LOG.warn("Platform target structure policy unavailable: {}", ex.getMessage());
                return TargetStructurePolicyResult.unreachable();
            }
        }
        return new TargetStructurePolicyResult(true, Map.copyOf(aggregated));
    }

    private void parsePolicyData(
        JsonNode data,
        List<TargetPolicyQuery> batch,
        Map<String, Long> expectedObjectIds,
        Map<String, TargetStructurePolicyItem> out
    ) {
        JsonNode itemsNode = data.isArray() ? data : data.path("items");
        if (itemsNode != null && itemsNode.isArray() && !itemsNode.isEmpty()) {
            for (JsonNode item : itemsNode) {
                if (item == null || !item.isObject()) continue;
                String db = item.path("database").textValue();
                String schema = item.path("schema").textValue();
                String table = item.path("table").textValue();
                boolean explicitIdentity = StringUtils.hasText(db) && StringUtils.hasText(schema) && StringUtils.hasText(table);
                if (!explicitIdentity) {
                    db = firstNonBlank(text(item.get("database")), text(item.get("databaseName")));
                    schema = firstNonBlank(text(item.get("schema")), text(item.get("schemaName")));
                    table = firstNonBlank(text(item.get("table")), text(item.get("tableName")));
                }
                if (!StringUtils.hasText(table)) continue;
                if (!StringUtils.hasText(schema)) schema = "public";
                String key = policyKey(db, schema, table);
                boolean hasOwnershipEvidence = explicitIdentity && (expectedObjectIds == null
                    || (expectedObjectIds.containsKey(key) && samePolicyObjectId(item.path("objectId"), expectedObjectIds.get(key))));
                JsonNode managedStg = item.path("managedStg");
                JsonNode modelOwnedOds = item.path("modelOwnedOds");
                TargetStructurePolicyItem parsed = parseSinglePolicyItem(
                    item,
                    db,
                    schema,
                    table,
                    hasOwnershipEvidence && managedStg.isBoolean() && managedStg.booleanValue(),
                    hasOwnershipEvidence && modelOwnedOds.isBoolean() ? modelOwnedOds.booleanValue() : null
                );
                out.put(key, parsed);
            }
            return;
        }
        // Single-item top-level response (or legacy structure-policy format)
        for (TargetPolicyQuery query : batch) {
            String schema = StringUtils.hasText(query.schema()) ? query.schema().trim() : "public";
            String table = query.table().trim();
            TargetStructurePolicyItem parsed = parseSinglePolicyItem(data, null, schema, table, false, null);
            out.put(policyKey(null, schema, table), parsed);
        }
    }

    private static String policyKey(String database, String schema, String table) {
        return (database == null ? "-1:" : database.length() + ":" + database) + schema + "." + table;
    }

    private static boolean samePolicyObjectId(JsonNode actual, Long expected) {
        // The current policy explicitly emits null for STG views. A missing field comes from an older policy.
        return expected == null
            ? actual.isNull()
            : actual.isIntegralNumber() && actual.canConvertToLong() && actual.longValue() == expected;
    }

    private TargetStructurePolicyItem parseSinglePolicyItem(
        JsonNode node,
        String database,
        String schema,
        String table,
        boolean managedStg,
        Boolean modelOwnedOds
    ) {
        String category = text(node.get("category"));
        boolean hasCategory = StringUtils.hasText(category);
        boolean ingestionAllowed;
        if (node.has("ingestionAllowed") && node.get("ingestionAllowed").isBoolean()) {
            ingestionAllowed = node.get("ingestionAllowed").asBoolean();
        } else if (hasCategory) {
            ingestionAllowed = !"MODEL_DERIVED".equalsIgnoreCase(category);
        } else {
            // Legacy platform without category field only flagged ODS ownership; do not reject as MODEL_DERIVED.
            ingestionAllowed = true;
        }
        boolean structureMutationAllowed = node.has("structureMutationAllowed") && node.get("structureMutationAllowed").isBoolean()
            ? node.get("structureMutationAllowed").asBoolean()
            : ingestionAllowed;
        if (!hasCategory) {
            category = ingestionAllowed ? "INGESTION_ALLOWED" : "MODEL_DERIVED";
        }
        List<DownstreamModelRef> downstream = new ArrayList<>();
        JsonNode modelsNode = node.path("downstreamModels");
        if (modelsNode.isArray()) {
            for (JsonNode m : modelsNode) {
                if (m == null || !m.isObject()) continue;
                String modelName = firstNonBlank(text(m.get("modelName")), text(m.get("name")));
                if (!StringUtils.hasText(modelName)) continue;
                String ownerDept = firstNonBlank(text(m.get("ownerDept")), text(m.get("ownerDepartmentId")));
                downstream.add(new DownstreamModelRef(modelName, text(m.get("layer")), ownerDept));
            }
        }
        return new TargetStructurePolicyItem(
            database,
            schema,
            table,
            category,
            ingestionAllowed,
            structureMutationAllowed,
            List.copyOf(downstream),
            managedStg,
            modelOwnedOds
        );
    }

    /** Fetch the current ODS template definition from dts-platform. */
    public JsonNode fetchOdsTemplate(String codeOrTableName) {
        return fetchOdsTemplate(codeOrTableName, null);
    }

    /** Fetch a registered ODS template by ID, code or table name, optionally at a specific revision. */
    public JsonNode fetchOdsTemplate(String codeOrTableName, Integer revision) {
        if (!StringUtils.hasText(codeOrTableName)) {
            return null;
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        applyServiceHeaders(headers);
        try {
            URI uri = buildUri("/internal/modeling/ods-templates/" + codeOrTableName.trim());
            if (revision != null) {
                uri = UriComponentsBuilder.fromUri(uri).queryParam("revision", revision).build(true).toUri();
            }
            ResponseEntity<JsonNode> response = restTemplate.exchange(
                uri,
                HttpMethod.GET,
                new HttpEntity<>(headers),
                JsonNode.class
            );
            JsonNode body = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful() || body == null) {
                return null;
            }
            return body.has("data") ? body.get("data") : body;
        } catch (Exception ex) {
            LOG.warn("Failed to fetch ODS template {}: {}", codeOrTableName, ex.getMessage());
            return null;
        }
    }

    /** Resolves the platform's default target lake dataSourceId (cached 60s when non-blank). Never swallows settings errors. */
    public String resolveDefaultLakeDataSourceId() {
        CachedDefaultLake cached = this.cachedDefaultLake;
        Instant now = Instant.now();
        if (cached != null && StringUtils.hasText(cached.dataSourceId())
            && Duration.between(cached.fetchedAt(), now).toSeconds() < 60) {
            return cached.dataSourceId();
        }
        String resolved = null;
        if (settingsService != null) {
            try {
                var dbt = settingsService.getSettings(IngestionSettingsService.SERVICE_DBT);
                if (dbt != null) {
                    resolved = firstNonBlank(
                        dbt.getString("targetDataSourceId", null),
                        dbt.getString("dataSourceId", null)
                    );
                }
                if (!StringUtils.hasText(resolved)) {
                    var platformSettings = settingsService.getSettings(IngestionSettingsService.SERVICE_PLATFORM);
                    if (platformSettings != null) {
                        resolved = firstNonBlank(
                            platformSettings.getString("defaultTargetDataSourceId", null),
                            platformSettings.getString("defaultLakeDataSourceId", null)
                        );
                    }
                }
            } catch (Exception ex) {
                throw new IllegalStateException("DEFAULT_LAKE_RESOLUTION_FAILED：解析默认入湖数据源失败: " + ex.getMessage(), ex);
            }
        }
        if (StringUtils.hasText(resolved)) {
            this.cachedDefaultLake = new CachedDefaultLake(resolved.trim(), now);
            return resolved.trim();
        }
        return null;
    }

    public void requireUnmanagedModelTargets(JsonNode targets) {
        if (!structurePolicy(targets).path("structureMutationAllowed").asBoolean(false)) throw managedTarget(targets);
    }

    /** A positive OID grants this existing task compatible DML only. Null permits ordinary source provisioning. */
    public Long compatibleWriteObjectId(JsonNode targets) {
        var policy = structurePolicy(targets);
        if (policy.path("structureMutationAllowed").asBoolean(false)) return null;
        long oid = policy.path("compatibleWriteObjectId").asLong(-1);
        if (oid <= 0) throw managedTarget(targets);
        return oid;
    }

    private JsonNode structurePolicy(JsonNode targets) {
        HttpHeaders headers=new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        var response=restTemplate.exchange(buildUri("/internal/modeling/ingestion-targets/structure-policy"),HttpMethod.POST,
            new HttpEntity<>(targets,headers),JsonNode.class);
        JsonNode body=response.getBody();
        if (!response.getStatusCode().is2xxSuccessful() || body==null || !body.path("data").path("structureMutationAllowed").isBoolean())
            throw new IllegalStateException("MODEL_INGESTION_TARGET_POLICY_UNAVAILABLE");
        return body.path("data");
    }

    private static IllegalStateException managedTarget(JsonNode targets) {
        return new IllegalStateException("MODEL_INGESTION_MANAGED_TARGET_REQUIRES_BINDING：目标表 " + targetNames(targets) +
                " 已登记为模型贴源表，请在任务中绑定该模型，或改用未被模型使用的新表名；接入任务不能自行变更其结构");
    }

    private static String targetNames(JsonNode request) {
        List<String> names = new ArrayList<>();
        for (JsonNode target : request.path("targets")) {
            names.add(target.path("schema").asText() + "." + target.path("table").asText());
        }
        return String.join("、", names);
    }

    /** The platform refused a saved model binding; carries the platform's reason code and its plain message. */
    public static final class ModelTargetRejectedException extends IllegalStateException {
        private final String code;
        private final String reason;
        public ModelTargetRejectedException(String code, String reason) {
            super(code + "：" + reason);
            this.code = code;
            this.reason = reason;
        }
        public String code() { return code; }
        public String reason() { return reason; }
    }

    public void validateModelIngestionTarget(JsonNode target) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        ResponseEntity<JsonNode> response;
        try {
            response = restTemplate.exchange(buildUri("/internal/modeling/ingestion-targets/validate"), HttpMethod.POST,
                new HttpEntity<>(target, headers), JsonNode.class);
        } catch (HttpStatusCodeException ex) {
            throw modelTargetFailure(ex);
        }
        JsonNode body = response.getBody();
        if (!response.getStatusCode().is2xxSuccessful() || body == null || !target.equals(body.get("data"))) {
            throw new ModelTargetRejectedException("MODEL_INGESTION_TARGET_STALE", "模型目标已变化，请重新绑定");
        }
    }

    public JsonNode resolveCurrentModelIngestionTarget(JsonNode currentTarget) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        ResponseEntity<JsonNode> response;
        try {
            response = restTemplate.exchange(buildUri("/internal/modeling/ingestion-targets/resolve-current"), HttpMethod.POST,
                new HttpEntity<>(currentTarget, headers), JsonNode.class);
        } catch (HttpStatusCodeException ex) {
            throw modelTargetFailure(ex);
        }
        JsonNode body = response.getBody();
        if (!response.getStatusCode().is2xxSuccessful() || body == null || !body.path("data").isObject()) {
            throw new ModelTargetRejectedException("MODEL_INGESTION_TARGET_STALE", "模型目标已变化，请重新绑定");
        }
        return body.get("data");
    }

    /**
     * A 4xx answer is the platform's decision about this binding (deleted, stale, not built...): pass its reason on
     * as a model-target failure that is not retried. Anything else means the check itself could not run.
     */
    private IllegalStateException modelTargetFailure(HttpStatusCodeException ex) {
        if (!ex.getStatusCode().is4xxClientError()) {
            LOG.warn("Model ingestion target validation unavailable status={}", ex.getStatusCode().value());
            return new IllegalStateException("MODEL_INGESTION_TARGET_VALIDATOR_UNAVAILABLE：平台暂时无法核对模型目标，请稍后重试");
        }
        String code = null;
        String message = null;
        try {
            JsonNode body = objectMapper.readTree(ex.getResponseBodyAsString());
            if (body != null) {
                code = StringUtils.hasText(body.path("code").asText(null)) ? body.path("code").asText().trim() : null;
                message = StringUtils.hasText(body.path("message").asText(null)) ? body.path("message").asText().trim() : null;
            }
        } catch (Exception ignored) {
            // An unreadable body still yields a plain, non-retried rejection below.
        }
        if (code == null || !code.matches("[A-Z][A-Z0-9_]{2,80}")) code = "MODEL_INGESTION_TARGET_REJECTED";
        if (message == null) message = "平台拒绝了任务绑定的模型目标，请编辑任务重新选择模型表";
        return new ModelTargetRejectedException(code, message);
    }

    public DataSourceDetail fetchDataSourceDetail(UUID id) {
        if (id == null) {
            throw new IllegalArgumentException("dataSourceId不能为空");
        }
        URI uri = buildUri("/infra/data-sources/" + id + "/runtime-detail");
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        try {
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), Map.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException("平台返回异常状态: " + response.getStatusCode().value());
            }
            Map<String, Object> body = response.getBody() == null ? Map.of() : new LinkedHashMap<>(response.getBody());
            Object data = body.get("data");
            if (data == null) {
                throw new IllegalStateException("平台未返回数据源详情");
            }
            return objectMapper.convertValue(data, DataSourceDetail.class);
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Platform data source fetch failed status={} body={}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new IllegalStateException("获取平台数据源失败: " + ex.getStatusCode().value());
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("获取平台数据源失败: " + ex.getMessage(), ex);
        }
    }

    public void completeRollbackInvalidation(Map<String, Object> payload) {
        URI uri = buildUri("/internal/rollback-invalidation/completions");
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        try {
            ResponseEntity<Map> response = restTemplate.exchange(
                uri,
                HttpMethod.POST,
                new HttpEntity<>(payload, headers),
                Map.class
            );
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new RollbackCompletionDeliveryException(response.getStatusCode().value(), "unexpected response");
            }
        } catch (HttpStatusCodeException ex) {
            throw new RollbackCompletionDeliveryException(
                ex.getStatusCode().value(),
                ex.getResponseBodyAsString()
            );
        } catch (RollbackCompletionDeliveryException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new RollbackCompletionDeliveryException(0, ex.getMessage());
        }
    }

    /**
     * Call dts-platform governance pre-check endpoint to run quality rules
     * against a staging table.
     *
     * @param stagingTableName the staging table name in PostgreSQL
     * @param datasetId        the dataset UUID whose rule bindings to apply
     * @param totalRows        total number of rows in the staging table
     * @return pre-check result map with totalRows, passedRows, failedRows, errorsByRule
     */
    public Map<String, Object> preCheckStagingData(String stagingTableName, UUID datasetId, int totalRows) {
        URI uri = buildUri("/governance/quality/pre-check");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stagingTableName", stagingTableName);
        payload.put("datasetId", datasetId);
        payload.put("totalRows", totalRows);

        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        try {
            ResponseEntity<Map> response = restTemplate.exchange(
                uri, HttpMethod.POST, new HttpEntity<>(payload, headers), Map.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException("平台预检返回异常状态: " + response.getStatusCode().value());
            }
            Map<String, Object> body = response.getBody() == null ? Map.of() : new LinkedHashMap<>(response.getBody());
            Object data = body.get("data");
            if (data instanceof Map<?, ?> map) {
                return castMap(map);
            }
            return body;
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Platform pre-check failed status={} body={}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new IllegalStateException("质量预检调用失败: " + ex.getStatusCode().value());
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("质量预检调用失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * Trigger a quality run on the platform for the given dataset.
     * Used as a post-ingestion step to automatically run cleansing + quality checks
     * after data has been successfully loaded.
     *
     * @param datasetId   the dataset UUID to run quality checks against
     * @param triggerType the trigger type (e.g. "INGESTION")
     */
    public void triggerQualityRun(UUID datasetId, String triggerType) {
        if (datasetId == null) {
            LOG.debug("No datasetId provided — skipping quality run trigger");
            return;
        }
        URI uri = buildUri("/governance/quality/runs");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("datasetId", datasetId);
        payload.put("triggerType", StringUtils.hasText(triggerType) ? triggerType.trim() : "INGESTION");

        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        try {
            ResponseEntity<Map> response = restTemplate.exchange(
                uri, HttpMethod.POST, new HttpEntity<>(payload, headers), Map.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException("平台质量检测触发返回异常状态: " + response.getStatusCode().value());
            }
            LOG.info("Quality run triggered for datasetId={} triggerType={}", datasetId, triggerType);
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Platform quality run trigger failed status={} body={}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new IllegalStateException("质量检测触发失败: " + ex.getStatusCode().value());
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("质量检测触发失败: " + ex.getMessage(), ex);
        }
    }

    /** Trigger the official quality bindings referenced by dataset:&lt;uuid&gt;. */
    public String triggerQualityRunByPolicyRef(String qualityPolicyRef, String triggerType) {
        return triggerQualityRunByPolicyRef(qualityPolicyRef, triggerType, null);
    }

    /** Trigger one idempotent post-ingestion quality workflow for the given ingestion execution. */
    public String triggerQualityRunByPolicyRef(
        String qualityPolicyRef,
        String triggerType,
        String ingestionExecutionRef
    ) {
        return triggerQualityWorkflowByPolicyRef(qualityPolicyRef, triggerType, ingestionExecutionRef).qualityRunId();
    }

    /** Trigger one workflow and return both the aggregate workflow and representative rule-run identities. */
    public QualityWorkflowReceipt triggerQualityWorkflowByPolicyRef(
        String qualityPolicyRef,
        String triggerType,
        String ingestionExecutionRef
    ) {
        UUID datasetId = com.yuzhi.dts.ingestion.service.IngestionAccessContractService.parseQualityDatasetRef(qualityPolicyRef);
        URI uri = buildUri("/governance/quality/runs");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("datasetId", datasetId);
        payload.put("triggerType", StringUtils.hasText(triggerType) ? triggerType.trim() : "INGESTION");

        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (StringUtils.hasText(ingestionExecutionRef)) {
            String normalizedRef = ingestionExecutionRef.trim();
            headers.set("Idempotency-Key", "ingestion-quality:" + datasetId + ":" + normalizedRef);
            headers.set("X-Quality-Trigger-Ref", "ingestion:" + normalizedRef);
        }
        applyServiceHeaders(headers);
        ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.POST, new HttpEntity<>(payload, headers), Map.class);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new IllegalStateException("平台质量检测触发返回异常状态: " + response.getStatusCode().value());
        }
        String qualityRunId = firstQualityRunId(response.getBody());
        String workflowId = StringUtils.hasText(response.getHeaders().getFirst("X-Quality-Workflow-Id"))
            ? response.getHeaders().getFirst("X-Quality-Workflow-Id").trim()
            : firstQualityWorkflowId(response.getBody());
        LOG.info(
            "Quality workflow triggered for qualityPolicyRef={} triggerType={} workflowId={} qualityRunId={}",
            qualityPolicyRef,
            triggerType,
            workflowId,
            qualityRunId
        );
        return new QualityWorkflowReceipt(workflowId, qualityRunId);
    }

    private String firstQualityRunId(Map<?, ?> responseBody) {
        if (responseBody == null) {
            return null;
        }
        Object payload = responseBody.containsKey("data") ? responseBody.get("data") : responseBody;
        if (payload instanceof List<?> runs && !runs.isEmpty() && runs.get(0) instanceof Map<?, ?> first) {
            Object id = first.get("id");
            return id == null ? null : id.toString();
        }
        if (payload instanceof Map<?, ?> map) {
            Object id = map.get("id");
            return id == null ? null : id.toString();
        }
        return null;
    }

    private String firstQualityWorkflowId(Map<?, ?> responseBody) {
        if (responseBody == null) {
            return null;
        }
        Object payload = responseBody.containsKey("data") ? responseBody.get("data") : responseBody;
        if (payload instanceof List<?> runs && !runs.isEmpty() && runs.get(0) instanceof Map<?, ?> first) {
            Object jobId = first.get("jobId");
            return jobId == null ? null : jobId.toString();
        }
        return null;
    }

    public record QualityWorkflowReceipt(String workflowId, String qualityRunId) {}

    public boolean syncIngestionExecutionLineage(IngestionTask task, IngestionExecution execution) {
        if (task == null || execution == null) {
            return false;
        }
        boolean apiTask = ApiConnectorTypes.isApiSourceType(task.getSourceType());
        boolean managedFile = task.getSourceConfig() != null && task.getSourceConfig().path("_fileLanding").isObject();
        if (apiTask && (!hasSuccessfulLanding(execution) || !hasCompleteApiLandingEvidence(task, execution))) {
            return false;
        }
        URI uri = buildUri("/catalog/lineage/ingestion-executions");
        Map<String, Object> taskPayload = new LinkedHashMap<>();
        taskPayload.put("id", task.getId());
        taskPayload.put("name", task.getName());
        taskPayload.put("sourceType", task.getSourceType());
        taskPayload.put("sourceDataSourceId", task.getSourceDataSourceId() == null ? null : task.getSourceDataSourceId().toString());
        taskPayload.put("destinationType", task.getDestinationType());
        taskPayload.put("destinationConfig", task.getDestinationConfig());
        taskPayload.put("tableMapping", task.getTableMapping());
        if (managedFile) {
            // Only carry the persisted landing identity/field mapping; never paths, credentials or file content.
            var safeSource = objectMapper.createObjectNode();
            var safeLanding = objectMapper.createObjectNode();
            JsonNode configuredLanding = task.getSourceConfig().path("_fileLanding");
            for (String key : List.of("targetTable", "referenceDataSourceId")) {
                if (configuredLanding.hasNonNull(key)) {
                    safeLanding.set(key, configuredLanding.get(key));
                }
            }
            var columns = objectMapper.createArrayNode();
            for (JsonNode configuredColumn : configuredLanding.path("columns")) {
                var column = objectMapper.createObjectNode();
                for (String key : List.of("name", "label", "sourceName")) {
                    if (configuredColumn.hasNonNull(key)) {
                        column.set(key, configuredColumn.get(key));
                    }
                }
                columns.add(column);
            }
            safeLanding.set("columns", columns);
            safeSource.set("_fileLanding", safeLanding);
            for (String key : List.of("_originalName", "_fileId")) {
                if (task.getSourceConfig().hasNonNull(key)) {
                    safeSource.set(key, task.getSourceConfig().get(key));
                }
            }
            taskPayload.put("sourceConfig", safeSource);
        }
        // Landing provenance (S10DC-169): the platform gives the landed table the sealed classification
        // and the task creator as initial owner when the catalog harvests it.
        taskPayload.put("createdBy", task.getCreatedBy());
        if (task.getClassificationSeal() != null && !task.getClassificationSeal().isNull()) {
            taskPayload.put("classificationSeal", task.getClassificationSeal());
        }
        if (task.getFieldClassifications() != null && !task.getFieldClassifications().isNull()) {
            taskPayload.put("fieldClassifications", task.getFieldClassifications());
        }
        if (apiTask) {
            taskPayload.put("sourceKind", "API");
            taskPayload.put("taskRevision", task.getLastModifiedDate() == null ? null : task.getLastModifiedDate().toString());
        }

        Map<String, Object> executionPayload = new LinkedHashMap<>();
        executionPayload.put("id", execution.getId());
        executionPayload.put("executionSequence", execution.getId());
        executionPayload.put("createdAt", execution.getCreatedAt().toString());
        executionPayload.put("executionId", firstNonBlank(execution.getExecutionId(), execution.getId() == null ? null : execution.getId().toString()));
        executionPayload.put("batchId", execution.getBatchId());
        executionPayload.put("status", execution.getStatus());
        executionPayload.put("startTime", execution.getStartTime() == null ? null : execution.getStartTime().toString());
        executionPayload.put("endTime", execution.getEndTime() == null ? null : execution.getEndTime().toString());
        executionPayload.put("sourceTables", execution.getSourceTables());
        if (hasSuccessfulLanding(execution)) {
            executionPayload.put("targetTables", execution.getTargetTables());
        }
        executionPayload.put("rowsRead", execution.getRowsRead());
        executionPayload.put("rowsWritten", execution.getRowsWritten());
        List<Map<String, Object>> schemaSnapshots = schemaSnapshotEvidence(execution);
        if (!schemaSnapshots.isEmpty()) {
            executionPayload.put("schemaSnapshots", schemaSnapshots);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("task", taskPayload);
        payload.put("execution", executionPayload);
        payload.values().removeIf(value -> value == null);

        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.POST, new HttpEntity<>(payload, headers), Map.class);
        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null
            || !(response.getBody().get("data") instanceof Map<?, ?> data) || !Boolean.TRUE.equals(data.get("synced"))) {
            throw new IllegalStateException("平台未确认原执行的目录登记");
        }
        return true;
    }

    private List<Map<String, Object>> schemaSnapshotEvidence(IngestionExecution execution) {
        if (execution == null || execution.getId() == null) {
            return List.of();
        }
        return schemaSnapshotRepository.findByExecution_IdOrderByCreatedDateDesc(execution.getId())
            .stream().map(this::toSchemaSnapshotEvidence).toList();
    }

    private Map<String, Object> toSchemaSnapshotEvidence(IngestionSchemaSnapshot snapshot) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("sourceSchema", snapshot.getSourceSchema());
        evidence.put("sourceTable", snapshot.getSourceTable());
        evidence.put("odsSchema", snapshot.getOdsSchema());
        evidence.put("odsTable", snapshot.getOdsTable());
        evidence.put("schemaFingerprint", snapshot.getSchemaFingerprint());
        evidence.values().removeIf(value -> value == null);
        return evidence;
    }

    public boolean emitIngestionOpenLineageEvent(IngestionTask task, IngestionExecution execution) {
        if (task == null || task.getId() == null || !hasSuccessfulLanding(execution) || execution.getId() == null || execution.getEndTime() == null) {
            return false;
        }
        List<Map<String, Object>> inputs = openLineageDatasets(execution.getSourceTables(), execution.getRowsRead(), "rowsRead");
        List<Map<String, Object>> outputs = openLineageDatasets(execution.getTargetTables(), execution.getRowsWritten(), "rowsWritten");
        if (inputs.isEmpty() || outputs.isEmpty()) {
            return false;
        }
        URI uri = buildUri("/internal/lineage/openlineage");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventType", openLineageEventType(execution.getStatus()));
        payload.put("eventTime", openLineageEventTime(execution).toString());
        payload.put("producer", "dts-ingestion");
        payload.put("run", Map.of("runId", openLineageRunId(execution)));
        payload.put("job", Map.of("namespace", "dts-ingestion", "name", openLineageJobName(task)));
        payload.put("inputs", inputs);
        payload.put("outputs", outputs);
        Map<String, Object> ingestionFacet = new LinkedHashMap<>();
        ingestionFacet.put("_producer", "dts-ingestion");
        ingestionFacet.put("taskId", task.getId() == null ? null : task.getId().toString());
        ingestionFacet.put("executionId", execution.getId() == null ? null : execution.getId().toString());
        ingestionFacet.put("taskName", task.getName());
        ingestionFacet.put("sourceType", task.getSourceType());
        ingestionFacet.put("jobType", ApiConnectorTypes.isApiSourceType(task.getSourceType()) ? "API_TASK" : "ADDAX_TASK");
        ingestionFacet.put("createdAt", execution.getCreatedAt().toString());
        ingestionFacet.put("batchId", execution.getBatchId());
        ingestionFacet.put("rowsRead", execution.getRowsRead());
        ingestionFacet.put("rowsWritten", execution.getRowsWritten());
        payload.put("facets", Map.of("dtsIngestion", ingestionFacet));

        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        applyServiceHeaders(headers);
        ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.POST, new HttpEntity<>(payload, headers), Map.class);
        Map<?, ?> result = response.getBody();
        if (!response.getStatusCode().is2xxSuccessful() || result == null
            || !openLineageRunId(execution).equals(result.get("runId"))
            || (!"SUPERSEDED".equals(result.get("deliveryStatus")) && !StringUtils.hasText(result.get("jobId") == null ? null : result.get("jobId").toString()))) {
            throw new IllegalStateException("平台未确认原执行的运行血缘事件");
        }
        return true;
    }

    private boolean hasSuccessfulLanding(IngestionExecution execution) {
        return execution != null && "success".equalsIgnoreCase(execution.getStatus());
    }

    private boolean hasCompleteApiLandingEvidence(IngestionTask task, IngestionExecution execution) {
        if (
            task == null ||
            task.getId() == null ||
            task.getSourceDataSourceId() == null ||
            task.getLastModifiedDate() == null ||
            execution == null ||
            execution.getId() == null ||
            execution.getEndTime() == null
        ) {
            return false;
        }
        String executionId = firstNonBlank(execution.getExecutionId(), execution.getId().toString());
        JsonNode targets = execution.getTargetTables();
        if (!StringUtils.hasText(executionId) || targets == null || !targets.isArray() || targets.isEmpty()) {
            return false;
        }
        for (JsonNode target : targets) {
            if (
                target == null ||
                !target.isObject() ||
                !StringUtils.hasText(text(target.get("resourceId"))) ||
                !StringUtils.hasText(text(target.get("qualifiedName"))) ||
                !executionId.equals(text(target.get("executionId"))) ||
                !"SUCCESS".equalsIgnoreCase(text(target.get("landingStatus"))) ||
                !StringUtils.hasText(text(target.get("configChecksum"))) ||
                !StringUtils.hasText(text(target.get("fieldSnapshotChecksum"))) ||
                !target.has("rowsWritten") ||
                !target.get("rowsWritten").canConvertToLong()
            ) {
                return false;
            }
        }
        return true;
    }

    private void applyServiceHeaders(HttpHeaders headers) {
        headers.set(SERVICE_HEADER, resolveServiceName());
        String token = resolveServiceToken();
        if (StringUtils.hasText(token)) {
            headers.set(SERVICE_TOKEN_HEADER, token);
        }
    }

    private String resolveServiceName() {
        return StringUtils.hasText(outboundProps.getServiceName()) ? outboundProps.getServiceName().trim() : "dts-ingestion";
    }

    private String resolveServiceToken() {
        return StringUtils.hasText(outboundProps.getServiceToken())
            ? outboundProps.getServiceToken().trim()
            : null;
    }

    private List<Map<String, Object>> openLineageDatasets(JsonNode datasets, Long rowCount, String rowField) {
        if (datasets == null || !datasets.isArray() || datasets.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (JsonNode dataset : datasets) {
            if (dataset == null || !dataset.isObject()) {
                continue;
            }
            String name = text(dataset.get("name"));
            if (!StringUtils.hasText(name)) {
                continue;
            }
            Map<String, Object> rowFacet = new LinkedHashMap<>();
            rowFacet.put("_producer", "dts-ingestion");
            rowFacet.put("rowCount", rowCount == null ? 0L : rowCount);
            rowFacet.put(rowField, rowCount == null ? 0L : rowCount);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("namespace", firstNonBlank(text(dataset.get("namespace")), "api"));
            item.put("name", name);
            item.put("facets", Map.of("rowCount", rowFacet));
            result.add(item);
        }
        return List.copyOf(result);
    }

    private String openLineageEventType(String status) {
        if ("failed".equalsIgnoreCase(status) || "fail".equalsIgnoreCase(status)) {
            return "FAIL";
        }
        if ("running".equalsIgnoreCase(status)) {
            return "START";
        }
        return "COMPLETE";
    }

    private Instant openLineageEventTime(IngestionExecution execution) {
        return execution.getEndTime();
    }

    private String openLineageRunId(IngestionExecution execution) {
        if (StringUtils.hasText(execution.getExecutionId())) {
            return execution.getExecutionId();
        }
        return execution.getId().toString();
    }

    private String openLineageJobName(IngestionTask task) {
        return "ingestion-task-" + task.getId();
    }

    private String firstNonBlank(String first, String fallback) {
        return StringUtils.hasText(first) ? first : fallback;
    }

    private String text(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return StringUtils.hasText(node.asText()) ? node.asText().trim() : null;
    }

    private URI buildUri(String path) {
        String baseUrl = outboundProps.getBaseUrl();
        String apiPath = outboundProps.getApiPath();
        if (!StringUtils.hasText(baseUrl)) {
            baseUrl = "http://dts-platform:8081";
        }
        if (!StringUtils.hasText(apiPath)) {
            apiPath = "/api";
        }
        return UriComponentsBuilder.fromHttpUrl(baseUrl.trim())
            .path(apiPath)
            .path(path)
            .build(true)
            .toUri();
    }

    private Map<String, Object> castMap(Map<?, ?> raw) {
        return objectMapper.convertValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
    }

    public record DataSourceDetail(
        UUID id,
        String name,
        String type,
        String jdbcUrl,
        String username,
        String description,
        String ownerDept,
        Map<String, Object> props,
        Map<String, Object> secrets,
        String status
    ) {}

    public static final class RollbackCompletionDeliveryException extends RuntimeException {

        private final int statusCode;

        public RollbackCompletionDeliveryException(int statusCode, String message) {
            super("ROLLBACK_COMPLETION_DELIVERY_FAILED status=" + statusCode + " detail=" + message);
            this.statusCode = statusCode;
        }

        public int statusCode() {
            return statusCode;
        }
    }
}
