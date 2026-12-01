package com.yuzhi.dts.platform.service.services;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.domain.service.SvcApiMetricHourly;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiMetricHourlyRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetIdentity;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetKey;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import com.yuzhi.dts.platform.service.catalog.CodeAssetLifecycleMapper;
import com.yuzhi.dts.platform.service.catalog.CodeAssetGrantWriter;
import com.yuzhi.dts.platform.service.catalog.CatalogConsumerClassificationService;
import com.yuzhi.dts.platform.service.catalog.CatalogConsumerClassificationService.DeriveCommand;
import com.yuzhi.dts.platform.service.catalog.CatalogConsumerClassificationService.SubjectRef;
import com.yuzhi.dts.platform.service.services.dto.*;
import jakarta.persistence.EntityNotFoundException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@Transactional(readOnly = true)
public class ApiCatalogService {

    private static final Logger LOG = LoggerFactory.getLogger(ApiCatalogService.class);

    /** Sprint110 F6: the only external address of a data API, served by dts-dataservice. */
    public static final String DATA_API_PATH_PREFIX = "/openapi/data/v1/";

    /** A published data API as offered to dts-dataservice for granting to external applications. */
    /** Same shape as the dataservice data-API code, limited to 64 characters. */
    static final Pattern API_CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{1,63}$");

    public record PublishedApi(
        String code,
        String name,
        String classification,
        String description,
        UUID productId,
        String productCode,
        boolean allowWrite
    ) {
        public PublishedApi(String code, String name, String classification, String description, UUID productId, String productCode) {
            this(code, name, classification, description, productId, productCode, false);
        }
    }

    private final SvcApiRepository apiRepository;
    private final SvcApiMetricHourlyRepository metricRepository;
    private final CatalogDatasetRepository datasetRepository;
    private final ObjectMapper objectMapper;
    private final CodeAssetGrantWriter codeAssetGrantWriter;
    private final CatalogConsumerClassificationService consumerClassificationService;
    private final CatalogTableSchemaRepository tableSchemaRepository;
    private final CatalogColumnSchemaRepository columnSchemaRepository;

    public ApiCatalogService(
        SvcApiRepository apiRepository,
        SvcApiMetricHourlyRepository metricRepository,
        CatalogDatasetRepository datasetRepository,
        ObjectMapper objectMapper,
        CodeAssetGrantWriter codeAssetGrantWriter
    ) {
        this(apiRepository, metricRepository, datasetRepository, objectMapper, codeAssetGrantWriter, null, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ApiCatalogService(
        SvcApiRepository apiRepository,
        SvcApiMetricHourlyRepository metricRepository,
        CatalogDatasetRepository datasetRepository,
        ObjectMapper objectMapper,
        CodeAssetGrantWriter codeAssetGrantWriter,
        CatalogConsumerClassificationService consumerClassificationService,
        CatalogTableSchemaRepository tableSchemaRepository,
        CatalogColumnSchemaRepository columnSchemaRepository
    ) {
        this.apiRepository = apiRepository;
        this.metricRepository = metricRepository;
        this.datasetRepository = datasetRepository;
        this.objectMapper = objectMapper;
        this.codeAssetGrantWriter = codeAssetGrantWriter;
        this.consumerClassificationService = consumerClassificationService;
        this.tableSchemaRepository = tableSchemaRepository;
        this.columnSchemaRepository = columnSchemaRepository;
    }

    public List<ApiServiceSummaryDto> list(String keyword, String method, String status) {
        Stream<SvcApi> stream = apiRepository.findAll().stream();

        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim().toLowerCase(Locale.ROOT);
            stream = stream.filter(api -> matchesKeyword(api, kw));
        }
        if (StringUtils.hasText(method) && !"all".equalsIgnoreCase(method)) {
            stream = stream.filter(api -> method.equalsIgnoreCase(StringUtils.trimAllWhitespace(api.getMethod())));
        }
        if (StringUtils.hasText(status) && !"all".equalsIgnoreCase(status)) {
            stream = stream.filter(api -> status.equalsIgnoreCase(StringUtils.trimAllWhitespace(api.getStatus())));
        }

        Instant since = Instant.now().minus(24, ChronoUnit.HOURS);

        return stream
            .sorted(Comparator.comparing(SvcApi::getName, Comparator.nullsLast(String::compareToIgnoreCase)))
            .map(api -> toSummary(api, since))
            .collect(Collectors.toList());
    }

    public ApiServiceDetailDto detail(UUID id) {
        SvcApi api = apiRepository.findById(id).orElseThrow(() -> new EntityNotFoundException("API not found"));
        Instant since = Instant.now().minus(24, ChronoUnit.HOURS);
        return toDetail(api, since);
    }

    public List<PublishedApi> publishedApis() {
        return apiRepository
            .findAll()
            .stream()
            .filter(api -> "PUBLISHED".equalsIgnoreCase(StringUtils.trimAllWhitespace(api.getStatus())))
            .sorted(Comparator.comparing(SvcApi::getCode, String.CASE_INSENSITIVE_ORDER))
            .map(api -> new PublishedApi(
                api.getCode(),
                api.getName(),
                levelCode(api.getClassification()),
                api.getDescription(),
                api.getProductId(),
                api.getProductCode(),
                Boolean.TRUE.equals(api.getAllowWrite())
            ))
            .toList();
    }

    public ApiMetricsDto metrics(UUID id) {
        SvcApi api = apiRepository.findById(id).orElseThrow(() -> new EntityNotFoundException("API not found"));
        List<SvcApiMetricHourly> metrics = metricRepository.findTop48ByApiIdOrderByBucketStartDesc(id);
        metrics.sort(Comparator.comparing(SvcApiMetricHourly::getBucketStart));

        List<ApiMetricsDto.SeriesPoint> series = metrics
            .stream()
            .map(m -> new ApiMetricsDto.SeriesPoint(
                m.getBucketStart().toEpochMilli(),
                m.getCallCount() != null ? m.getCallCount() : 0,
                m.getQpsPeak() != null ? m.getQpsPeak() : 0
            ))
            .toList();

        Instant since = Instant.now().minus(24, ChronoUnit.HOURS);
        long totalCalls = metricRepository.sumCallsSince(id, since);
        String minLevel = parsePolicy(api.getPolicyJson()).minLevel();
        if (!StringUtils.hasText(minLevel)) {
            minLevel = StringUtils.hasText(api.getClassification()) ? api.getClassification() : "未知";
        }

        ApiMetricsDto.DistributionSlice slice = new ApiMetricsDto.DistributionSlice(minLevel, totalCalls);

        return new ApiMetricsDto(series, List.of(slice), List.of());
    }

    @Transactional
    public ApiServiceDetailDto publish(UUID id, String version, String username) {
        SvcApi api = apiRepository.findById(id).orElseThrow(() -> new EntityNotFoundException("API not found"));
        if (api.getProductId() != null) throw new IllegalArgumentException("请从所属数据产品发布此接口");
        publishDefinition(api, version, username);
        return toDetail(api, Instant.now().minus(24, ChronoUnit.HOURS));
    }

    private void publishDefinition(SvcApi api, String version, String username) {
        if (api.getDatasetId() == null || parseFields(api.getResponseSchemaJson()).isEmpty()) {
            throw new IllegalStateException("发布前须绑定数据集并有返回字段");
        }
        requireDerivedClassification(api, api.getClassification());
        String resolvedVersion = StringUtils.hasText(version) ? version : nextVersion(api.getLatestVersion());
        api.setLatestVersion(resolvedVersion);
        api.setStatus("PUBLISHED");
        api.setLastPublishedAt(Instant.now());
        api.setLastModifiedBy(username);
        SvcApi saved = apiRepository.save(api);
        syncCodeAssetGrant(saved, username);
    }

    @Transactional
    public ApiServiceDetailDto create(ApiServiceUpsertRequest request, String username) {
        if (request == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        String code = org.apache.commons.lang3.StringUtils.trimToNull(request.code());
        if (!StringUtils.hasText(code)) {
            throw new IllegalArgumentException("API编码不能为空");
        }
        if (!API_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("API编码格式不正确：字母或数字开头，可含下划线、点和短横线，2～64 位");
        }
        apiRepository.findFirstByCodeIgnoreCase(code).ifPresent(existing -> {
            throw new IllegalArgumentException("API编码已被「" + existing.getName() + "」使用");
        });
        SvcApi api = new SvcApi();
        applyUpsert(api, request, username, request.classification());
        api.setStatus("DRAFT");
        SvcApi saved = apiRepository.save(api);
        syncCodeAssetGrant(saved, username);
        return toDetail(api, Instant.now().minus(24, ChronoUnit.HOURS));
    }

    @Transactional
    public ApiServiceDetailDto update(UUID id, ApiServiceUpsertRequest request, String username) {
        if (id == null) {
            throw new IllegalArgumentException("ID不能为空");
        }
        if (request == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        SvcApi api = apiRepository.findById(id).orElseThrow(() -> new EntityNotFoundException("API not found"));
        String code = org.apache.commons.lang3.StringUtils.trimToNull(request.code());
        // The code is the external address and the grant key of external apps; changing it would break callers.
        if (code != null && !code.equals(api.getCode())) {
            throw new IllegalArgumentException("API编码创建后不能修改；如需新编码，请新建 API 并下线原 API");
        }
        if (api.getProductId() != null && (!Objects.equals(api.getDatasetId(), request.datasetId()) || request.responseSchema() != null)) {
            throw new IllegalArgumentException("请在所属数据产品中调整成员和对外字段");
        }
        if (api.getProductId() != null && request.classification() != null && !Objects.equals(levelCode(request.classification()), levelCode(api.getClassification()))) {
            throw new IllegalArgumentException("请在所属数据产品中调整发布密级");
        }
        applyUpsert(api, request, username, api.getProductId() == null ? request.classification() : api.getClassification());
        SvcApi saved = apiRepository.save(api);
        syncCodeAssetGrant(saved, username);
        return toDetail(api, Instant.now().minus(24, ChronoUnit.HOURS));
    }

    @Transactional
    public ApiServiceDetailDto disable(UUID id, String username) {
        SvcApi api = apiRepository.findById(id).orElseThrow(() -> new EntityNotFoundException("API not found"));
        api.setStatus("DISABLED");
        api.setLastModifiedBy(username);
        SvcApi saved = apiRepository.save(api);
        syncCodeAssetGrant(saved, username);
        return toDetail(api, Instant.now().minus(24, ChronoUnit.HOURS));
    }

    @Transactional
    public void publishMember(SvcApi api, ApiServiceUpsertRequest request, String actor) {
        applyUpsert(api, request, actor, request.classification());
        publishDefinition(api, null, actor);
    }

    private void syncCodeAssetGrant(SvcApi api, String username) {
        if (codeAssetGrantWriter == null || api == null || api.getId() == null) {
            return;
        }
        String naturalKey = StringUtils.hasText(api.getCode()) ? api.getCode().trim() : api.getId().toString();
        CatalogAssetIdentity identity = new CatalogAssetIdentity(
            CatalogAssetType.API_SERVICE,
            CatalogAssetKey.codeAsset(CatalogAssetType.API_SERVICE, "default", naturalKey),
            api.getId().toString(),
            "api-service:" + naturalKey
        );
        codeAssetGrantWriter.upsertCodeAsset(
            identity,
            "PLATFORM",
            StringUtils.hasText(username) ? username : "dts-platform",
            api.getClassification(),
            CodeAssetLifecycleMapper.fromApiServiceStatus(api.getStatus())
        );
    }

    private void applyUpsert(SvcApi api, ApiServiceUpsertRequest request, String username, String classification) {
        UUID previousDatasetId = api.getDatasetId();
        if (StringUtils.hasText(request.code())) {
            api.setCode(request.code().trim());
        }
        if (StringUtils.hasText(request.name())) {
            api.setName(request.name().trim());
        }
        // Sprint110 F6: callers reach every data API the same way through dts-dataservice; limits live on the
        // external application (D4), so method, path and per-API limits are no longer configurable.
        api.setMethod("POST");
        api.setPath(dataApiPath(api.getCode()));
        api.setQpsLimit(null);
        api.setDailyLimit(null);
        api.setDescription(StringUtils.hasText(request.description()) ? request.description().trim() : null);
        api.setTags(StringUtils.hasText(request.tags()) ? request.tags().trim() : null);
        api.setClassification(StringUtils.hasText(classification) ? classification.trim().toUpperCase(Locale.ROOT) : api.getClassification());

        UUID datasetId = request.datasetId();
        if (datasetId != null) {
            api.setDatasetId(datasetId);
            CatalogDataset dataset = datasetRepository.findById(datasetId).orElse(null);
            if (dataset != null) {
                api.setDatasetName(dataset.getName());
                if (!StringUtils.hasText(api.getClassification()) && StringUtils.hasText(dataset.getClassification())) {
                    api.setClassification(dataset.getClassification());
                }
            }
        } else {
            api.setDatasetId(null);
            api.setDatasetName(null);
        }
        if (api.getDatasetId() != null) {
            requireDerivedClassification(api, classification);
        }

        if (request.policy() != null) {
            api.setPolicyJson(serializeNullable(request.policy()));
        }
        if (request.requestSchema() != null) {
            api.setRequestSchemaJson(serializeNullable(request.requestSchema()));
        }
        if (request.responseSchema() != null) {
            api.setResponseSchemaJson(serializeNullable(request.responseSchema()));
        } else if (api.getDatasetId() != null && (!Objects.equals(previousDatasetId, api.getDatasetId()) || parseFields(api.getResponseSchemaJson()).isEmpty())) {
            // The form does not edit fields: keep what is there, default to the dataset's columns otherwise.
            api.setResponseSchemaJson(serializeNullable(datasetColumns(api.getDatasetId())));
        }

        if (request.allowWrite() != null) {
            api.setAllowWrite(request.allowWrite());
        }
        if (request.writePrimaryKey() != null) {
            api.setWritePrimaryKey(StringUtils.hasText(request.writePrimaryKey()) ? request.writePrimaryKey().trim() : null);
        }
        if (request.writableColumns() != null) {
            List<String> cleanCols = request.writableColumns().stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
            api.setWritableColumnsJson(serializeNullable(cleanCols));
        }

        if (!StringUtils.hasText(api.getCreatedBy())) {
            api.setCreatedBy(username);
        }
        api.setLastModifiedBy(username);
    }

    private List<ApiFieldDto> datasetColumns(UUID datasetId) {
        if (tableSchemaRepository == null || columnSchemaRepository == null) {
            return List.of();
        }
        CatalogDataset dataset = datasetRepository.findById(datasetId).orElse(null);
        if (dataset == null) {
            return List.of();
        }
        List<CatalogTableSchema> tables = tableSchemaRepository.findByDataset(dataset);
        if (tables.isEmpty()) {
            return List.of();
        }
        return columnSchemaRepository
            .findByTableIn(tables)
            .stream()
            .filter(column -> StringUtils.hasText(column.getName()))
            .map(column -> new ApiFieldDto(column.getName().trim(), column.getDataType(), false, column.getComment()))
            .toList();
    }

    /** PUBLIC / INTERNAL / SECRET / CONFIDENTIAL, or null when the API has no (recognised) level. */
    private static String levelCode(String classification) {
        DataLevel level = DataLevel.normalize(classification);
        return level == null ? null : level.classification();
    }

    public static String dataApiPath(String code) {
        return DATA_API_PATH_PREFIX + (code == null ? "" : code.trim());
    }

    private void requireDerivedClassification(SvcApi api, String manualFloor) {
        if (consumerClassificationService == null) {
            return;
        }
        if (api.getDatasetId() == null) {
            throw new IllegalStateException("API publication requires a bound dataset classification source");
        }
        CatalogDataset dataset = datasetRepository
            .findById(api.getDatasetId())
            .orElseThrow(() -> new IllegalStateException("API dataset does not exist"));
        var result = consumerClassificationService.derive(
            new DeriveCommand(
                "API",
                CatalogAssetKey.codeAsset(CatalogAssetType.API_SERVICE, "default", api.getCode()),
                manualFloor,
                List.of(new SubjectRef("ASSET", CatalogAssetKey.dataset(dataset))),
                "svc-api:" + api.getCode()
            )
        );
        api.setClassification(result.effectiveLevel());
    }

    private void requireCurrentClassification(SvcApi api) {
        if (consumerClassificationService == null) {
            return;
        }
        consumerClassificationService.requireCurrentConsumer(
            "API",
            CatalogAssetKey.codeAsset(CatalogAssetType.API_SERVICE, "default", api.getCode())
        );
    }

    private String serializeNullable(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON序列化失败：" + e.getMessage(), e);
        }
    }

    private boolean matchesKeyword(SvcApi api, String kw) {
        return Stream
            .of(api.getName(), api.getCode(), api.getDatasetName(), api.getPath())
            .filter(Objects::nonNull)
            .map(v -> v.toLowerCase(Locale.ROOT))
            .anyMatch(v -> v.contains(kw));
    }

    private ApiServiceSummaryDto toSummary(SvcApi api, Instant since) {
        List<SvcApiMetricHourly> metrics = metricRepository.findTop48ByApiIdOrderByBucketStartDesc(api.getId());
        long recentCalls = metricRepository.sumCallsSince(api.getId(), since);
        List<Integer> sparkline = metrics
            .stream()
            .limit(12)
            .map(m -> m.getCallCount() != null ? clampToInt(m.getCallCount()) : 0)
            .collect(Collectors.toCollection(ArrayList::new));
        // reverse to chronological order for sparkline
        java.util.Collections.reverse(sparkline);
        int qps = api.getCurrentQps() != null ? api.getCurrentQps() : 0;
        return new ApiServiceSummaryDto(
            api.getId(),
            api.getCode(),
            api.getName(),
            api.getDatasetId() != null ? api.getDatasetId().toString() : null,
            api.getDatasetName(),
            api.getMethod(),
            dataApiPath(api.getCode()),
            api.getClassification(),
            qps,
            api.getQpsLimit() != null ? api.getQpsLimit() : 0,
            api.getDailyLimit() != null ? api.getDailyLimit() : 0,
            api.getStatus(),
            recentCalls,
            sparkline
        );
    }

    private ApiServiceDetailDto toDetail(SvcApi api, Instant since) {
        int qps = api.getCurrentQps() != null ? api.getCurrentQps() : 0;
        int qpsLimit = api.getQpsLimit() != null ? api.getQpsLimit() : 0;
        int dailyLimit = api.getDailyLimit() != null ? api.getDailyLimit() : 0;
        long calls = metricRepository.sumCallsSince(api.getId(), since);
        long masked = metricRepository.sumMaskedSince(api.getId(), since);
        long denies = metricRepository.sumDeniesSince(api.getId(), since);

        int remaining = dailyLimit > 0 ? (int) Math.max(dailyLimit - calls, 0) : dailyLimit;

        return new ApiServiceDetailDto(
            api.getId(),
            api.getCode(),
            api.getName(),
            api.getDatasetId() != null ? api.getDatasetId().toString() : null,
            api.getDatasetName(),
            api.getMethod(),
            dataApiPath(api.getCode()),
            api.getClassification(),
            qps,
            qpsLimit,
            dailyLimit,
            api.getStatus(),
            parsePolicy(api.getPolicyJson()),
            parseFields(api.getRequestSchemaJson()),
            parseFields(api.getResponseSchemaJson()),
            new ApiQuotaDto(qpsLimit, dailyLimit, remaining),
            new ApiAuditStatsDto(calls, masked, denies),
            api.getLatestVersion(),
            api.getLastPublishedAt(),
            api.getDescription(),
            Boolean.TRUE.equals(api.getAllowWrite()),
            api.getWritePrimaryKey(),
            parseStringList(api.getWritableColumnsJson())
        );
    }

    private List<String> parseStringList(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.isArray()) {
                return List.of();
            }
            List<String> list = new ArrayList<>();
            for (JsonNode item : node) {
                String value = item.asText(null);
                if (StringUtils.hasText(value)) {
                    list.add(value.trim());
                }
            }
            return list;
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    private List<ApiFieldDto> parseFields(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.isArray()) {
                return List.of();
            }
            List<ApiFieldDto> list = new ArrayList<>();
            for (JsonNode item : node) {
                String name = textValue(item, "name");
                if (!StringUtils.hasText(name)) {
                    continue;
                }
                String type = textValue(item, "type");
                boolean masked = item.path("masked").asBoolean(false);
                String description = textValue(item, "description");
                list.add(new ApiFieldDto(name, type, masked, description));
            }
            return list;
        } catch (JsonProcessingException e) {
            LOG.warn("Failed to parse schema json: {}", e.getMessage());
            return List.of();
        }
    }

    private ApiPolicyDto parsePolicy(String json) {
        if (!StringUtils.hasText(json)) {
            return new ApiPolicyDto(null, List.of(), null);
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            String minLevel = textValue(node, "minLevel");
            List<String> masked = new ArrayList<>();
            JsonNode maskedNode = node.path("maskedColumns");
            if (maskedNode.isArray()) {
                maskedNode.forEach(m -> {
                    String value = m.asText(null);
                    if (StringUtils.hasText(value)) {
                        masked.add(value);
                    }
                });
            }
            String rowFilter = textValue(node, "rowFilter");
            return new ApiPolicyDto(minLevel, masked, rowFilter);
        } catch (JsonProcessingException e) {
            LOG.warn("Failed to parse policy json: {}", e.getMessage());
            return new ApiPolicyDto(null, List.of(), null);
        }
    }

    private int clampToInt(long value) {
        if (value > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (value < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) value;
    }

    private String textValue(JsonNode node, String field) {
        JsonNode child = node.path(field);
        return child.isMissingNode() || child.isNull() ? null : child.asText(null);
    }

    private String nextVersion(String current) {
        if (!StringUtils.hasText(current)) {
            return "v1";
        }
        String trimmed = current.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("v")) {
            try {
                int num = Integer.parseInt(trimmed.substring(1));
                return "v" + (num + 1);
            } catch (NumberFormatException ignored) {
                // fallthrough
            }
        }
        return current + ".1";
    }
}
