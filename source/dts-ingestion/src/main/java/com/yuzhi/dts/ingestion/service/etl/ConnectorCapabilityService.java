package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionConnectorCapability;
import com.yuzhi.dts.ingestion.repository.IngestionConnectorCapabilityRepository;
import com.yuzhi.dts.ingestion.service.dto.IngestionConnectorCapabilityDTO;
import com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes;
import com.yuzhi.dts.ingestion.service.etl.api.ApiSourceContracts;
import com.yuzhi.dts.ingestion.service.etl.mq.KafkaSourceConnector;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@Transactional
public class ConnectorCapabilityService {

    public static final String STRATEGY_FULL_REFRESH = "FULL_REFRESH";
    public static final String STRATEGY_INCREMENTAL_APPEND = "INCREMENTAL_APPEND";
    public static final String STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY = "INCREMENTAL_UPDATE_BOUNDED_REPLAY";

    public static final String CATEGORY_JDBC = "JDBC";
    public static final String CATEGORY_API = "API";
    public static final String CATEGORY_FILE = "FILE";
    public static final String CATEGORY_KAFKA = "KAFKA";

    public record SyncStrategyCapability(
        String strategy,
        boolean supported,
        String label,
        List<String> requires,
        String boundaryNote
    ) {}

    public record ConnectorSyncStrategyProfile(
        String category,
        String connectorType,
        List<String> supportedSyncStrategies,
        List<SyncStrategyCapability> strategies
    ) {}

    private static final Map<String, String> CAPABILITY_TO_SYNC_MODE = Map.of(
        "FULL",
        "full_refresh",
        "INCREMENTAL",
        "incremental",
        "REALTIME",
        "realtime",
        "CDC",
        "cdc",
        "BACKFILL",
        "backfill"
    );

    private static final Map<String, ConnectorSyncStrategyProfile> SYNC_STRATEGY_MATRIX = buildSyncStrategyMatrix();

    private final IngestionConnectorCapabilityRepository repository;
    private final ObjectMapper objectMapper;

    public ConnectorCapabilityService(IngestionConnectorCapabilityRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public List<IngestionConnectorCapabilityDTO> listEnabled() {
        return repository.findByEnabledTrueOrderByConnectorTypeAsc().stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public Optional<IngestionConnectorCapabilityDTO> getByConnectorType(String connectorType) {
        if (!StringUtils.hasText(connectorType)) {
            return Optional.empty();
        }
        return repository.findByConnectorTypeIgnoreCase(normalizeConnectorType(connectorType)).map(this::toDto);
    }

    public void ensureDefaults() {
        seedConnector(
            "addax",
            List.of("FULL", "INCREMENTAL", "REALTIME"),
            "6.3.0",
            addaxConnectorConstraints()
        );
        seedConnector(
            KafkaSourceConnector.CONNECTOR_TYPE,
            List.of("REALTIME", "INCREMENTAL"),
            KafkaSourceConnector.CONTRACT_VERSION,
            kafkaConnectorConstraints()
        );
        seedConnector(
            "file",
            List.of("FULL"),
            "1.1.0",
            fileConnectorConstraints()
        );
        seedConnector(
            ApiConnectorTypes.CONNECTOR_TYPE,
            List.of("FULL", "INCREMENTAL"),
            "contract-1",
            apiConnectorConstraints()
        );
        repository.findByConnectorTypeIgnoreCase("airbyte").ifPresent(legacy -> {
            if (Boolean.TRUE.equals(legacy.getEnabled())) {
                legacy.setEnabled(Boolean.FALSE);
                repository.save(legacy);
            }
        });
    }

    @Transactional(readOnly = true)
    public Map<String, ConnectorSyncStrategyProfile> getSyncStrategyMatrix() {
        return SYNC_STRATEGY_MATRIX;
    }

    @Transactional(readOnly = true)
    public ConnectorSyncStrategyProfile resolveSyncStrategyProfile(String connectorOrCategory) {
        String category = resolveConnectorCategory(connectorOrCategory);
        return SYNC_STRATEGY_MATRIX.getOrDefault(category, SYNC_STRATEGY_MATRIX.get(CATEGORY_JDBC));
    }

    @Transactional(readOnly = true)
    public List<String> resolveSupportedSyncStrategies(String connectorOrCategory) {
        ConnectorSyncStrategyProfile defaultProfile = resolveSyncStrategyProfile(connectorOrCategory);
        Optional<IngestionConnectorCapabilityDTO> dto = getByConnectorType(defaultProfile.connectorType());
        if (dto.isPresent()) {
            List<String> fromContract = extractStrategiesFromContract(dto.orElseThrow().constraints());
            if (!fromContract.isEmpty()) {
                return fromContract;
            }
        }
        return defaultProfile.supportedSyncStrategies();
    }

    @Transactional(readOnly = true)
    public List<String> resolveSupportedSyncModes(String connectorType) {
        String normalizedConnectorType = normalizeConnectorType(connectorType);
        Optional<IngestionConnectorCapabilityDTO> dto = getByConnectorType(normalizedConnectorType);
        if (dto.isPresent()) {
            IngestionConnectorCapabilityDTO resolved = dto.orElseThrow();
            List<String> fromContract = extractModesFromContract(resolved.constraints());
            if (!fromContract.isEmpty()) {
                return fromContract;
            }
            List<String> fromCapabilities = extractModesFromCapabilities(resolved.capabilities());
            if (!fromCapabilities.isEmpty()) {
                return fromCapabilities;
            }
        }
        return defaultSupportedModes(normalizedConnectorType);
    }

    @Transactional(readOnly = true)
    public String resolveFallbackSyncMode(String connectorType) {
        String normalizedConnectorType = normalizeConnectorType(connectorType);
        Optional<IngestionConnectorCapabilityDTO> dto = getByConnectorType(normalizedConnectorType);
        if (dto.isPresent()) {
            String fromContract = normalizeSyncMode(readString(dto.orElseThrow().constraints(), "fallbackSyncMode"));
            if (StringUtils.hasText(fromContract)) {
                return fromContract;
            }
        }
        List<String> supported = resolveSupportedSyncModes(normalizedConnectorType);
        return supported.isEmpty() ? "full_refresh" : supported.get(0);
    }

    @Transactional(readOnly = true)
    public void validateSyncModeOrThrow(String connectorType, String syncMode) {
        String normalizedMode = normalizeSyncMode(syncMode);
        List<String> supported = resolveSupportedSyncModes(connectorType);
        if (!supported.contains(normalizedMode)) {
            String label = StringUtils.hasText(connectorType) ? connectorType : "unknown";
            throw new IllegalArgumentException(
                "连接器 " + label + " 不支持同步模式 " + normalizedMode + "，支持模式: " + String.join(", ", supported)
            );
        }
    }

    public String normalizeSyncMode(String syncMode) {
        String value = syncMode == null ? null : syncMode.trim().toLowerCase(Locale.ROOT);
        if (!StringUtils.hasText(value)) {
            return "full_refresh";
        }
        return switch (value) {
            case "full", "full_refresh", "fullrefresh" -> "full_refresh";
            case "incremental", "incr", "delta" -> "incremental";
            case "realtime", "real_time", "micro_batch", "streaming", "kafka_stream" -> "realtime";
            case "cdc" -> "cdc";
            case "backfill", "history_backfill", "historical_backfill" -> "backfill";
            default -> value;
        };
    }

    private void seedConnector(String connectorType, List<String> capabilities, String version, Map<String, Object> constraints) {
        IngestionConnectorCapability entity = repository
            .findByConnectorTypeIgnoreCase(connectorType)
            .orElseGet(IngestionConnectorCapability::new);
        entity.setConnectorType(connectorType.toLowerCase(Locale.ROOT));
        entity.setCapabilities(toArrayNode(capabilities));
        entity.setConnectorVersion(version);
        entity.setConstraintsJson(objectMapper.valueToTree(constraints));
        entity.setEnabled(Boolean.TRUE);
        repository.save(entity);
    }

    private Map<String, Object> addaxConnectorConstraints() {
        Map<String, Object> constraints = new LinkedHashMap<>();
        constraints.put("contractVersion", "1.1.0");
        constraints.put("connectorCategory", CATEGORY_JDBC);
        constraints.put("supportsFile", true);
        constraints.put("supportsJdbc", true);
        constraints.put("supportsCdc", false);
        constraints.put("supportsRealtime", true);
        constraints.put("realtimeEngine", "db_micro_batch");
        constraints.put("fallbackSyncMode", "full_refresh");
        constraints.put(
            "syncModes",
            Map.of(
                "full_refresh",
                Map.of("enabled", true, "label", "全量同步"),
                "incremental",
                Map.of("enabled", true, "label", "增量同步", "requires", List.of("incrementalColumn")),
                "realtime",
                Map.of("enabled", true, "label", "实时微批同步(JDBC)", "requires", List.of("incrementalColumn")),
                "cdc",
                Map.of("enabled", false, "label", "日志CDC(未启用)"),
                "backfill",
                Map.of("enabled", false, "label", "历史回灌")
            )
        );
        attachSyncStrategyContract(constraints, SYNC_STRATEGY_MATRIX.get(CATEGORY_JDBC));
        return constraints;
    }

    private Map<String, Object> kafkaConnectorConstraints() {
        Map<String, Object> constraints = new LinkedHashMap<>();
        constraints.put("contractVersion", KafkaSourceConnector.CONTRACT_VERSION);
        constraints.put("connectorCategory", CATEGORY_KAFKA);
        constraints.put("supportsFile", false);
        constraints.put("supportsJdbc", false);
        constraints.put("supportsMq", true);
        constraints.put("supportsCdc", false);
        constraints.put("supportsRealtime", true);
        constraints.put("supportsBusinessKeyUpsert", true);
        constraints.put("supportsSsl", true);
        constraints.put("realtimeEngine", "kafka_stream");
        constraints.put("fallbackSyncMode", "realtime");
        constraints.put(
            "syncModes",
            Map.of(
                "realtime",
                Map.of("enabled", true, "label", "Kafka 实时微批流同步", "requires", List.of("bootstrapServers", "topic")),
                "incremental",
                Map.of("enabled", true, "label", "按 Offset 增量拉取", "requires", List.of("bootstrapServers", "topic")),
                "full_refresh",
                Map.of("enabled", false, "label", "全量同步"),
                "cdc",
                Map.of("enabled", false, "label", "日志CDC(未启用)")
            )
        );
        attachSyncStrategyContract(constraints, SYNC_STRATEGY_MATRIX.get(CATEGORY_KAFKA));
        return constraints;
    }

    private Map<String, Object> fileConnectorConstraints() {
        Map<String, Object> constraints = new LinkedHashMap<>();
        constraints.put("contractVersion", "1.1.0");
        constraints.put("connectorCategory", CATEGORY_FILE);
        constraints.put("supportsFile", true);
        constraints.put("supportsJdbc", false);
        constraints.put("supportsCdc", false);
        constraints.put("supportsRealtime", false);
        constraints.put("supportedExtensions", List.of("xlsx", "xls", "csv", "json", "jsonl", "ndjson", "log", "txt"));
        constraints.put("fallbackSyncMode", "full_refresh");
        constraints.put(
            "syncModes",
            Map.of(
                "full_refresh",
                Map.of("enabled", true, "label", "全量同步"),
                "incremental",
                Map.of("enabled", false, "label", "增量同步"),
                "realtime",
                Map.of("enabled", false, "label", "实时同步"),
                "backfill",
                Map.of("enabled", false, "label", "历史回灌")
            )
        );
        attachSyncStrategyContract(constraints, SYNC_STRATEGY_MATRIX.get(CATEGORY_FILE));
        return constraints;
    }

    private Map<String, Object> apiConnectorConstraints() {
        Map<String, Object> constraints = new LinkedHashMap<>();
        constraints.put("contractVersion", ApiSourceContracts.CONTRACT_VERSION);
        constraints.put("connectorCategory", CATEGORY_API);
        constraints.put("supportsFile", false);
        constraints.put("supportsJdbc", false);
        constraints.put("supportsApi", true);
        constraints.put("supportsCdc", false);
        constraints.put("supportsSchemaPreview", true);
        constraints.put("supportsCursorCheckpoint", true);
        constraints.put("supportsRateLimit", true);
        constraints.put("supportsBusinessKeyUpsert", true);
        constraints.put("defaultReaderType", ApiConnectorTypes.DEFAULT_READER_TYPE);
        constraints.put("odsLanding", ApiSourceContracts.odsLandingDescriptor());
        constraints.put("authProviders", apiAuthProviderConstraints());
        constraints.put(
            "features",
            Map.of(
                "pagination",
                List.of("page", "offset", "nextToken", "nextUrl"),
                "schemaDiscovery",
                List.of("jsonRecordPath", "sampleInference"),
                "errorClasses",
                List.of("AUTH", "HTTP_4XX", "HTTP_5XX", "RATE_LIMIT", "TIMEOUT", "PARSE", "PAGINATION", "SCHEMA_DRIFT")
            )
        );
        constraints.put("fallbackSyncMode", "full_refresh");
        constraints.put(
            "syncModes",
            Map.of(
                "full_refresh",
                Map.of("enabled", true, "label", "全量同步"),
                "incremental",
                Map.of("enabled", true, "label", "增量同步", "requires", List.of("cursor")),
                "cdc",
                Map.of("enabled", false, "label", "实时同步(CDC)"),
                "backfill",
                Map.of("enabled", false, "label", "历史回灌")
            )
        );
        attachSyncStrategyContract(constraints, SYNC_STRATEGY_MATRIX.get(CATEGORY_API));
        return constraints;
    }

    private void attachSyncStrategyContract(Map<String, Object> constraints, ConnectorSyncStrategyProfile profile) {
        if (profile == null) {
            return;
        }
        constraints.put("supportedSyncStrategies", profile.supportedSyncStrategies());
        Map<String, Object> strategyMap = new LinkedHashMap<>();
        for (SyncStrategyCapability capability : profile.strategies()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("supported", capability.supported());
            entry.put("label", capability.label());
            entry.put("requires", capability.requires());
            entry.put("boundaryNote", capability.boundaryNote());
            strategyMap.put(capability.strategy(), entry);
        }
        constraints.put("syncStrategies", strategyMap);
    }

    private static Map<String, ConnectorSyncStrategyProfile> buildSyncStrategyMatrix() {
        Map<String, ConnectorSyncStrategyProfile> matrix = new LinkedHashMap<>();
        matrix.put(
            CATEGORY_JDBC,
            new ConnectorSyncStrategyProfile(
                CATEGORY_JDBC,
                "addax",
                List.of(
                    STRATEGY_FULL_REFRESH,
                    STRATEGY_INCREMENTAL_APPEND,
                    STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
                ),
                List.of(
                    new SyncStrategyCapability(
                        STRATEGY_FULL_REFRESH,
                        true,
                        "全量覆盖刷新",
                        List.of(),
                        "支持源表全量重刷并覆盖目标 ODS 表，适用于无稳定增量水位列或需要周期全量校验的表。"
                    ),
                    new SyncStrategyCapability(
                        STRATEGY_INCREMENTAL_APPEND,
                        true,
                        "水位增量追加",
                        List.of("incrementalColumn"),
                        "支持按单调时间/数值水位列增量追加；无主键表结合 _dts_row_hash 幂等去重，PostgreSQL 支持同水位服务端游标单快照流式分块排空，其他方言同水位超单批上限时显式转 ERROR。"
                    ),
                    new SyncStrategyCapability(
                        STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY,
                        true,
                        "有界回看增量更新",
                        List.of("incrementalColumn", "primaryKeyColumn", "lookbackSeconds"),
                        "支持同水位及迟提交更新的幂等 Upsert（ON CONFLICT DO UPDATE），须配置真实业务主键与有界回看窗口（lookbackSeconds / numericLookback），不推断源端物理删除。"
                    )
                )
            )
        );
        matrix.put(
            CATEGORY_API,
            new ConnectorSyncStrategyProfile(
                CATEGORY_API,
                ApiConnectorTypes.CONNECTOR_TYPE,
                List.of(
                    STRATEGY_FULL_REFRESH,
                    STRATEGY_INCREMENTAL_APPEND,
                    STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
                ),
                List.of(
                    new SyncStrategyCapability(
                        STRATEGY_FULL_REFRESH,
                        true,
                        "全量分页快照刷新",
                        List.of(),
                        "支持按分页/全量快照拉取完整接口数据并覆盖目标 ODS 表。"
                    ),
                    new SyncStrategyCapability(
                        STRATEGY_INCREMENTAL_APPEND,
                        true,
                        "游标增量追加",
                        List.of("cursor"),
                        "支持基于接口游标或时间参数（cursor）的增量追加拉取，依赖上游接口提供稳定游标推进语义。"
                    ),
                    new SyncStrategyCapability(
                        STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY,
                        true,
                        "业务主键增量更新 (Upsert)",
                        List.of("cursor", "businessKeyFields"),
                        "支持在配置业务主键字段（businessKeyFields / primaryKeyFields）且写入方式设为 upsert 时按 (_dts_source_resource, _dts_business_key) 执行幂等增量更新（ON CONFLICT DO UPDATE）；未配置业务主键时默认按记录哈希追加去重，不推断源端物理删除。"
                    )
                )
            )
        );
        matrix.put(
            CATEGORY_FILE,
            new ConnectorSyncStrategyProfile(
                CATEGORY_FILE,
                "file",
                List.of(STRATEGY_FULL_REFRESH, STRATEGY_INCREMENTAL_APPEND),
                List.of(
                    new SyncStrategyCapability(
                        STRATEGY_FULL_REFRESH,
                        true,
                        "整文件全量覆盖导入",
                        List.of(),
                        "支持 Excel/CSV/JSON/日志等文件的整批全量覆盖导入目标 ODS 表。"
                    ),
                    new SyncStrategyCapability(
                        STRATEGY_INCREMENTAL_APPEND,
                        true,
                        "按文件批次增量追加",
                        List.of("fileBatch"),
                        "仅支持按上传文件/批次粒度追加落地（file-batch append），不支持表内行级水位过滤；调度层 syncMode 仍统一使用 full_refresh 语义。"
                    ),
                    new SyncStrategyCapability(
                        STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY,
                        false,
                        "有界回看增量更新",
                        List.of(),
                        "文件源不支持行级水位增量更新与回看 Upsert，历史行修改须通过整文件重传全量刷新或在下游模型层按业务主键合并。"
                    )
                )
            )
        );
        matrix.put(
            CATEGORY_KAFKA,
            new ConnectorSyncStrategyProfile(
                CATEGORY_KAFKA,
                KafkaSourceConnector.CONNECTOR_TYPE,
                List.of(
                    STRATEGY_INCREMENTAL_APPEND,
                    STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
                ),
                List.of(
                    new SyncStrategyCapability(
                        STRATEGY_FULL_REFRESH,
                        false,
                        "全量刷新",
                        List.of(),
                        "Kafka 消息流为按分区 Offset 连续消费模式，不支持全量截断刷新目标 ODS 表。"
                    ),
                    new SyncStrategyCapability(
                        STRATEGY_INCREMENTAL_APPEND,
                        true,
                        "按 Offset 实时/增量追加",
                        List.of("bootstrapServers", "topic"),
                        "支持按分区 Offset 持续微批拉取并追加写入 ODS，断点续传依赖消费组已提交 Offset。"
                    ),
                    new SyncStrategyCapability(
                        STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY,
                        true,
                        "业务主键增量更新 (Upsert)",
                        List.of("bootstrapServers", "topic", "primaryKeyColumns"),
                        "支持在配置业务主键列（primaryKeyColumns）时基于唯一索引执行幂等 Upsert（ON CONFLICT DO UPDATE）覆盖最新消息状态；未配置 primaryKeyColumns 时默认按 (_mq_topic, _mq_partition, _mq_offset) 幂等追加去重，不推断源端删除。"
                    )
                )
            )
        );
        return Collections.unmodifiableMap(matrix);
    }

    private String resolveConnectorCategory(String connectorOrCategory) {
        if (!StringUtils.hasText(connectorOrCategory)) {
            return CATEGORY_JDBC;
        }
        String normalized = connectorOrCategory.trim().toUpperCase(Locale.ROOT);
        if (CATEGORY_JDBC.equals(normalized) || "ADDAX".equals(normalized) || "DB_MICRO_BATCH".equals(normalized)) {
            return CATEGORY_JDBC;
        }
        if (CATEGORY_API.equals(normalized) || ApiConnectorTypes.isApiSourceType(connectorOrCategory)) {
            return CATEGORY_API;
        }
        if (CATEGORY_FILE.equals(normalized) || "LOCAL_FILE".equals(normalized) || "EXCEL".equals(normalized)
            || "CSV".equals(normalized) || "JSON".equals(normalized)) {
            return CATEGORY_FILE;
        }
        if (CATEGORY_KAFKA.equals(normalized) || KafkaSourceConnector.isKafkaSourceType(connectorOrCategory)
            || "KAFKA_STREAM".equals(normalized)) {
            return CATEGORY_KAFKA;
        }
        String connectorType = normalizeConnectorType(connectorOrCategory);
        if ("file".equals(connectorType)) {
            return CATEGORY_FILE;
        }
        if (ApiConnectorTypes.CONNECTOR_TYPE.equals(connectorType)) {
            return CATEGORY_API;
        }
        if (KafkaSourceConnector.CONNECTOR_TYPE.equals(connectorType)) {
            return CATEGORY_KAFKA;
        }
        return CATEGORY_JDBC;
    }

    private List<String> extractStrategiesFromContract(Map<String, Object> constraints) {
        if (constraints == null || constraints.isEmpty()) {
            return List.of();
        }
        Object raw = constraints.get("supportedSyncStrategies");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (Object item : list) {
            if (item != null && StringUtils.hasText(String.valueOf(item))) {
                result.add(String.valueOf(item).trim().toUpperCase(Locale.ROOT));
            }
        }
        return List.copyOf(result);
    }

    private List<Map<String, Object>> apiAuthProviderConstraints() {
        return List.of(
            Map.of("id", "none", "enabled", true),
            Map.of("id", "apiKey", "enabled", true),
            Map.of("id", "bearerToken", "enabled", true),
            Map.of("id", "basic", "enabled", true),
            Map.of("id", "oauth2ClientCredentials", "enabled", true),
            Map.of("id", "jwtLogin", "enabled", true),
            Map.of("id", "customSignature", "enabled", false),
            Map.of("id", "mtls", "enabled", false)
        );
    }

    private IngestionConnectorCapabilityDTO toDto(IngestionConnectorCapability entity) {
        return new IngestionConnectorCapabilityDTO(
            entity.getConnectorType(),
            readCapabilities(entity.getCapabilities()),
            entity.getConnectorVersion(),
            readObject(entity.getConstraintsJson()),
            Boolean.TRUE.equals(entity.getEnabled()),
            entity.getUpdatedAt()
        );
    }

    private ArrayNode toArrayNode(List<String> values) {
        ArrayNode node = objectMapper.createArrayNode();
        if (values == null) {
            return node;
        }
        Set<String> dedup = new java.util.LinkedHashSet<>();
        for (String value : values) {
            if (!StringUtils.hasText(value)) {
                continue;
            }
            dedup.add(value.trim().toUpperCase(Locale.ROOT));
        }
        dedup.forEach(node::add);
        return node;
    }

    private List<String> readCapabilities(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                String text = item == null ? null : item.asText(null);
                if (StringUtils.hasText(text)) {
                    out.add(text.trim().toUpperCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    private Map<String, Object> readObject(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return Map.of();
        }
        ObjectNode objectNode = (ObjectNode) node;
        Map<String, Object> result = new LinkedHashMap<>();
        objectNode.fields().forEachRemaining(entry -> {
            JsonNode value = entry.getValue();
            result.put(entry.getKey(), objectMapper.convertValue(value, Object.class));
        });
        return result;
    }

    private String normalizeConnectorType(String connectorType) {
        if (!StringUtils.hasText(connectorType)) {
            return "addax";
        }
        String normalized = connectorType.trim().toLowerCase(Locale.ROOT);
        if (KafkaSourceConnector.isKafkaSourceType(normalized)) {
            return KafkaSourceConnector.CONNECTOR_TYPE;
        }
        String apiType = ApiConnectorTypes.normalizeConnectorType(normalized);
        return StringUtils.hasText(apiType) ? apiType : normalized;
    }

    private List<String> extractModesFromContract(Map<String, Object> constraints) {
        if (constraints == null || constraints.isEmpty()) {
            return List.of();
        }
        Object syncModes = constraints.get("syncModes");
        if (!(syncModes instanceof Map<?, ?> map)) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String mode = normalizeSyncMode(entry.getKey() == null ? null : entry.getKey().toString());
            if (!StringUtils.hasText(mode)) {
                continue;
            }
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> modeCfg) {
                Object enabled = modeCfg.get("enabled");
                if (enabled instanceof Boolean b && !b) {
                    continue;
                }
                if (enabled instanceof String text && "false".equalsIgnoreCase(text.trim())) {
                    continue;
                }
            }
            result.add(mode);
        }
        return List.copyOf(result);
    }

    private List<String> extractModesFromCapabilities(List<String> capabilities) {
        if (capabilities == null || capabilities.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String capability : capabilities) {
            String key = StringUtils.hasText(capability) ? capability.trim().toUpperCase(Locale.ROOT) : null;
            String mode = key == null ? null : CAPABILITY_TO_SYNC_MODE.get(key);
            if (StringUtils.hasText(mode)) {
                result.add(mode);
            }
        }
        return List.copyOf(result);
    }

    private List<String> defaultSupportedModes(String connectorType) {
        String normalized = normalizeConnectorType(connectorType);
        if ("file".equals(normalized)) {
            return List.of("full_refresh");
        }
        if (KafkaSourceConnector.CONNECTOR_TYPE.equals(normalized)) {
            return List.of("realtime", "incremental");
        }
        if (ApiConnectorTypes.CONNECTOR_TYPE.equals(normalized)) {
            return List.of("full_refresh", "incremental");
        }
        return List.of("full_refresh", "incremental", "realtime");
    }

    private String readString(Map<String, Object> map, String key) {
        if (map == null || map.isEmpty() || !StringUtils.hasText(key)) {
            return null;
        }
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return StringUtils.hasText(text) ? text : null;
    }
}
