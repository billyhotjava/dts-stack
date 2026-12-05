package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogAssetExtension;
import com.yuzhi.dts.platform.domain.catalog.CatalogAssetMapping;
import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.domain.catalog.OpenMetadataAssetCache;
import com.yuzhi.dts.platform.domain.catalog.OpenMetadataColumnCache;
import com.yuzhi.dts.platform.domain.catalog.OpenMetadataLineageCache;
import com.yuzhi.dts.platform.repository.catalog.CatalogAssetExtensionRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogAssetMappingRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDomainRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.OpenMetadataAssetCacheRepository;
import com.yuzhi.dts.platform.repository.catalog.OpenMetadataColumnCacheRepository;
import com.yuzhi.dts.platform.repository.catalog.OpenMetadataLineageCacheRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.catalog.dto.AssetRef;
import com.yuzhi.dts.platform.service.catalog.dto.CatalogTagDto;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetSemanticsContract.GovernanceReadiness;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetSemanticsContract.StatusAxes;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetStatusViewService.AssetDeliveryStatus;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetStatusViewService.ModelRef;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetStatusViewService.ServingSync;
import com.yuzhi.dts.platform.service.openmetadata.OpenMetadataProfileData;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class CatalogAssetPortalService {

    static final long MAX_TAG_FILTER_CANDIDATES = 5_000;
    private static final int TAG_FILTER_DB_PAGE_SIZE = 500;
    private static final long MAX_TAG_FILTER_EXACT_COUNT_SCAN = 50_000L;

    /**
     * 概览统计的内存聚合扫描上限。批量元数据加载消除逐行查询后，与标签筛选候选上限同档。
     * 达到该上限即视为截断，与 total 的精确性无关。
     */
    static final int ASSET_STATS_SCAN_CAP = 5_000;


    /** 页码上限，避免 page * size 转 int 时溢出为负 */
    private static final int MAX_PAGE_INDEX = 100_000;

    /**
     * 可见性折算的固定取样窗口。
     *
     * <p>可见性判定无法下推到 SQL，因此 total 必须由「原始总数 − 不可见行数」估算。
     * 关键在于这个估算必须与当前页码无关：早先按当前页测量隐藏行，导致每翻一页 total 就变，
     * 分页器页数随之跳变（第 1 页显示 6 页、第 4 页显示 5 页、再看又变 4 页）。
     * 固定窗口使同一查询在任何页码下得到同一个 total。
     */
    private static final int VISIBILITY_SAMPLE_WINDOW = 200;

    /**
     * legacy 可见性无法完全下推到 SQL；按有界批次扫描后再分页，避免不可见原始行占用页面槽位。
     * 本地常规规模只需一次查询，超过批次时继续顺序扫描，不产生逐资产查询。
     */
    private static final int LEGACY_VISIBILITY_BATCH_SIZE = 5_000;

    private enum VisibilityScope {
        CONSUMER,
        GOVERNANCE_INTAKE,
    }

    private final OpenMetadataAssetCacheRepository assetRepository;
    private final OpenMetadataColumnCacheRepository columnRepository;
    private final OpenMetadataLineageCacheRepository lineageRepository;
    private final CatalogAssetExtensionRepository extensionRepository;
    private final CatalogAssetMappingRepository mappingRepository;
    private final CatalogDatasetRepository datasetRepository;
    private final CatalogDomainRepository domainRepository;
    private final CatalogTableSchemaRepository tableSchemaRepository;
    private final CatalogColumnSchemaRepository catalogColumnSchemaRepository;
    private final AccessChecker accessChecker;
    private final CatalogClassificationService classificationService;
    private final CatalogAssetTagService assetTagService;
    private final CatalogAssetRegistrationService assetRegistrationService;
    private final CatalogAssetStatusViewService assetStatusViewService;

    @Autowired
    private CatalogOwnerDirectory ownerDirectory;
    @Autowired
    private GovernanceProperties governanceProperties = new GovernanceProperties();

    public CatalogAssetPortalService(
        OpenMetadataAssetCacheRepository assetRepository,
        OpenMetadataColumnCacheRepository columnRepository,
        OpenMetadataLineageCacheRepository lineageRepository,
        CatalogAssetExtensionRepository extensionRepository,
        CatalogAssetMappingRepository mappingRepository,
        CatalogDatasetRepository datasetRepository,
        CatalogDomainRepository domainRepository,
        CatalogTableSchemaRepository tableSchemaRepository,
        CatalogColumnSchemaRepository catalogColumnSchemaRepository,
        AccessChecker accessChecker,
        CatalogClassificationService classificationService,
        CatalogAssetTagService assetTagService,
        CatalogAssetRegistrationService assetRegistrationService
    ) {
        this(
            assetRepository,
            columnRepository,
            lineageRepository,
            extensionRepository,
            mappingRepository,
            datasetRepository,
            domainRepository,
            tableSchemaRepository,
            catalogColumnSchemaRepository,
            accessChecker,
            classificationService,
            assetTagService,
            assetRegistrationService,
            null
        );
    }

    @Autowired
    public CatalogAssetPortalService(
        OpenMetadataAssetCacheRepository assetRepository,
        OpenMetadataColumnCacheRepository columnRepository,
        OpenMetadataLineageCacheRepository lineageRepository,
        CatalogAssetExtensionRepository extensionRepository,
        CatalogAssetMappingRepository mappingRepository,
        CatalogDatasetRepository datasetRepository,
        CatalogDomainRepository domainRepository,
        CatalogTableSchemaRepository tableSchemaRepository,
        CatalogColumnSchemaRepository catalogColumnSchemaRepository,
        AccessChecker accessChecker,
        CatalogClassificationService classificationService,
        CatalogAssetTagService assetTagService,
        CatalogAssetRegistrationService assetRegistrationService,
        @Nullable CatalogAssetStatusViewService assetStatusViewService
    ) {
        this.assetRepository = assetRepository;
        this.columnRepository = columnRepository;
        this.lineageRepository = lineageRepository;
        this.extensionRepository = extensionRepository;
        this.mappingRepository = mappingRepository;
        this.datasetRepository = datasetRepository;
        this.domainRepository = domainRepository;
        this.tableSchemaRepository = tableSchemaRepository;
        this.catalogColumnSchemaRepository = catalogColumnSchemaRepository;
        this.accessChecker = accessChecker;
        this.classificationService = classificationService;
        this.assetTagService = assetTagService;
        this.assetRegistrationService = assetRegistrationService;
        this.assetStatusViewService = assetStatusViewService;
    }

    /**
     * 主题域范围导航所需的域级统计（全局范围，不加任何筛选）。
     *
     * <p>可见性与 {@link #listAssets} 同源——禁止为此另写一套 SQL 聚合：
     * canRead 依赖扩展/映射/legacy 三方解析、显式授权与 JWT 人员密级回退链，
     * 在 SQL 中重写必然与台账口径漂移。
     */
    public CatalogAssetOverviewAggregator.AssetOverview domainStats(String activeDept) {
        return overview(AssetQuery.unscoped(), activeDept);
    }

    /** 资产概览聚合（地图页数据源）：内部翻页复用 listAssets，可见性规则单一来源。 */
    public CatalogAssetOverviewAggregator.AssetOverview overview(AssetQuery query, String activeDept) {
        final int scanPageSize = 200;
        final int scanMaxPages = ASSET_STATS_SCAN_CAP / scanPageSize;
        List<AssetSummary> rows = new ArrayList<>();
        long total = 0;
        boolean exhausted = false;
        for (int page = 0; page < scanMaxPages; page++) {
            AssetPage result = listAssets(
                new AssetQuery(
                    query.keyword(),
                    query.service(),
                    query.type(),
                    query.database(),
                    query.schema(),
                    query.syncStatus(),
                    query.classification(),
                    query.warehouseLayer(),
                    query.ownerDept(),
                    query.governanceStatus(),
                    query.matchStatus(),
                    query.domainId(),
                    query.domainUnassigned(),
                    page,
                    scanPageSize
                ),
                activeDept
            );
            rows.addAll(result.content());
            total = result.total();
            // AssetPage.total is a visibility estimate, not a paging cursor. It can equal the
            // first 200-row window while later visible rows still exist, so only an empty page
            // proves that the combined ledger has been exhausted.
            if (result.content().isEmpty()) {
                exhausted = true;
                break;
            }
        }
        // 截断 = 循环用尽页数预算却仍未走完数据。
        // 不能用 rows.size() >= 上限 判定：可见性会让每页不足 scanPageSize，
        // 25 页可能只扫到 4500 行就耗尽预算，此时统计确实不完整却会被判为完整。
        boolean truncated = !exhausted;
        return CatalogAssetOverviewAggregator.aggregate(rows, rows.size(), truncated);
    }

    /**
     * OpenMetadata 侧的可见资产总数。
     *
     * <p>当前页恰好落在取样窗口内时直接复用已取到的行，避免多打一次查询；否则单独取一次窗口。
     * 无论走哪条路，同一查询在任何页码下得到的结果都相同。
     */
    private long estimateVisibleOpenMetadataTotal(
        AssetQuery query,
        String activeDept,
        long rawTotal,
        int page,
        int fetchedOnPage,
        int visibleOnPage,
        VisibilityScope visibilityScope
    ) {
        if (rawTotal <= 0) {
            return 0;
        }
        // 首页且已覆盖整个取样窗口时，直接用手头的数据，不再多查一次
        if (page == 0 && fetchedOnPage >= Math.min(rawTotal, VISIBILITY_SAMPLE_WINDOW)) {
            return scaleVisible(visibleOnPage, fetchedOnPage, rawTotal);
        }
        int sampleSize = (int) Math.min(rawTotal, VISIBILITY_SAMPLE_WINDOW);
        var sample = assetRepository.findAll(
            buildSpec(query),
            PageRequest.of(0, sampleSize, Sort.by(Sort.Direction.DESC, "lastSyncedAt").and(Sort.by("fqn").ascending()))
        );
        CandidateMetadata metadata = loadCandidateMetadata(sample.getContent());
        long visible = sample
            .getContent()
            .stream()
            .filter(asset -> {
                CatalogAssetExtension extension = metadata.extensionsByAssetId().get(asset.getId());
                CatalogAssetMapping mapping = metadata.mappingsByFqn().get(normalizedFqn(asset.getFqn()));
                CatalogDataset legacy = metadata.legacyById().get(resolveLegacyDatasetId(extension, mapping));
                return isVisible(extension, legacy, activeDept, visibilityScope);
            })
            .count();
        return scaleVisible(visible, sample.getNumberOfElements(), rawTotal);
    }

    /** 把窗口内观测到的可见比例放大到全量；窗口覆盖全部数据时即为精确值。 */
    private long scaleVisible(long visibleInSample, int sampleSize, long rawTotal) {
        if (sampleSize <= 0) {
            return 0;
        }
        if (rawTotal <= sampleSize) {
            return visibleInSample;
        }
        return Math.round((double) visibleInSample / sampleSize * rawTotal);
    }

    public AssetPage listAssets(AssetQuery query, String activeDept) {
        if (!query.tagIds().isEmpty() || query.hasOperationalFilters()) {
            return listAssetsByTags(query, activeDept);
        }
        return listAssetsWithoutTagFilter(query, activeDept, VisibilityScope.CONSUMER);
    }

    public AssetPage listGovernanceIntakeAssets(AssetQuery query, String activeDept) {
        if (!query.tagIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "治理待办入口不支持标签筛选");
        }
        return listAssetsWithoutTagFilter(query, activeDept, VisibilityScope.GOVERNANCE_INTAKE);
    }

    private AssetPage listAssetsWithoutTagFilter(AssetQuery query, String activeDept, VisibilityScope visibilityScope) {
        // 钳制页码：page * size 之后要转 int，未加约束的大页码会溢出为负数，
        // 进而让下游 Stream.skip(负数) 抛 IllegalArgumentException 变成 500
        int page = Math.min(Math.max(0, query.page()), MAX_PAGE_INDEX);
        int size = Math.max(1, Math.min(query.size(), 200));
        var pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "lastSyncedAt").and(Sort.by("fqn").ascending()));
        var pageData = assetRepository.findAll(buildSpec(query), pageable);
        // 批量预载扩展/映射/legacy，避免逐行 findFirstByOmAsset + findFirstByFqnIgnoreCase 的 N+1；
        // 可见性判定仍逐行走 canRead，规则不变。
        CandidateMetadata candidateMetadata = loadCandidateMetadata(pageData.getContent());
        List<AssetSummary> items = new ArrayList<>();
        List<UUID> visibleLegacyIds = new ArrayList<>();
        for (OpenMetadataAssetCache asset : pageData.getContent()) {
            CatalogAssetExtension extension = candidateMetadata.extensionsByAssetId().get(asset.getId());
            CatalogAssetMapping mapping = candidateMetadata.mappingsByFqn().get(normalizedFqn(asset.getFqn()));
            CatalogDataset legacy = candidateMetadata.legacyById().get(resolveLegacyDatasetId(extension, mapping));
            if (!isVisible(extension, legacy, activeDept, visibilityScope)) {
                continue;
            }
            items.add(toSummary(asset, extension, mapping, legacy));
            if (legacy != null && legacy.getId() != null) {
                visibleLegacyIds.add(legacy.getId());
            }
        }
        int openMetadataReturned = items.size();
        // legacy 排在 OpenMetadata 之后组成同一个逻辑列表，其偏移量必须以「未过滤的」
        // OpenMetadata 总数为边界：该值是纯 DB count，逐页恒定。若改用「减去本页隐藏行」
        // 的近似值，边界会逐页漂移，翻页时出现重复或漏行。
        long openMetadataSlots = pageData.getTotalElements();
        int legacyOffset = (int) Math.max(0, (long) page * size - openMetadataSlots);
        // limit 必须与 offset 用同一条边界。若改用「本页还差几行」（size - 已取 OM 行数）去填满页面，
        // 一旦有 OM 行被可见性隐藏，本页就会借走后面页仍会再发一次的 legacy 行，造成重复。
        // 宁可让落在 OM 区间内的页短一些——有行被隐藏时本来就会短。
        long wanted = (long) (page + 1) * size - openMetadataSlots;
        int legacyLimit = (int) Math.max(0, Math.min(size, wanted));
        AssetPage legacyPage = listLegacyAssets(query, activeDept, legacyOffset, legacyLimit, visibleLegacyIds, visibilityScope);
        if (!legacyPage.content().isEmpty()) {
            items.addAll(legacyPage.content());
        }
        items = hydrateAssetSummaries(items);
        long openMetadataTotal = estimateVisibleOpenMetadataTotal(
            query,
            activeDept,
            pageData.getTotalElements(),
            page,
            pageData.getNumberOfElements(),
            openMetadataReturned,
            visibilityScope
        );
        long total = openMetadataTotal + legacyPage.total();
        String source = openMetadataReturned > 0 && legacyPage.returned() > 0
            ? "openmetadata-cache+dts-catalog"
            : openMetadataReturned > 0 ? "openmetadata-cache" : "dts-catalog";
        return new AssetPage(items, total, page, size, items.size(), source);
    }

    private AssetPage listAssetsByTags(AssetQuery query, String activeDept) {
        int page = Math.min(Math.max(0, query.page()), MAX_PAGE_INDEX);
        int size = Math.max(1, Math.min(query.size(), 200));
        Specification<OpenMetadataAssetCache> openMetadataSpec = buildSpec(query);
        Specification<CatalogDataset> legacySpec = buildLegacySpec(query);
        long openMetadataCandidates = assetRepository.count(openMetadataSpec);
        long legacyCandidates = datasetRepository.count(legacySpec);
        if (
            openMetadataCandidates > MAX_TAG_FILTER_CANDIDATES ||
            legacyCandidates > MAX_TAG_FILTER_CANDIDATES - openMetadataCandidates
        ) {
            return listAssetsByTagsPaged(
                query,
                activeDept,
                page,
                size,
                openMetadataSpec,
                legacySpec,
                openMetadataCandidates,
                legacyCandidates
            );
        }
        var openMetadataSort = Sort.by(Sort.Direction.DESC, "lastSyncedAt")
            .and(Sort.by("fqn").ascending())
            .and(Sort.by("id").ascending());
        var legacySort = Sort.by(Sort.Direction.DESC, "lastModifiedDate")
            .and(Sort.by(Sort.Direction.DESC, "createdDate"))
            .and(Sort.by("id").ascending());
        List<OpenMetadataAssetCache> openMetadataAssets = assetRepository.findAll(openMetadataSpec, openMetadataSort);
        List<CatalogDataset> legacyAssets = datasetRepository.findAll(legacySpec, legacySort);
        CandidateMetadata candidateMetadata = loadCandidateMetadata(openMetadataAssets);
        Map<String, AssetSummary> candidates = new LinkedHashMap<>();
        for (OpenMetadataAssetCache asset : openMetadataAssets) {
            CatalogAssetExtension extension = candidateMetadata.extensionsByAssetId().get(asset.getId());
            CatalogAssetMapping mapping = candidateMetadata.mappingsByFqn().get(normalizedFqn(asset.getFqn()));
            CatalogDataset legacy = candidateMetadata.legacyById().get(resolveLegacyDatasetId(extension, mapping));
            if (!canRead(extension, legacy, activeDept)) {
                continue;
            }
            AssetSummary summary = toSummary(asset, extension, mapping, legacy);
            candidates.putIfAbsent(assetIdentity(summary), summary);
        }
        for (CatalogDataset dataset : legacyAssets) {
            if (!canRead(null, dataset, activeDept)) {
                continue;
            }
            AssetSummary summary = toLegacySummary(dataset);
            candidates.putIfAbsent(assetIdentity(summary), summary);
        }
        if (!query.tagIds().isEmpty()) {
            Set<String> matchingAssetKeys =
                assetTagService.findMatchingAssetKeysWithin(
                    "DATASET",
                    candidates
                        .values()
                        .stream()
                        .map(AssetSummary::assetKey)
                        .toList(),
                    query.tagIds()
                );
            if (matchingAssetKeys.isEmpty()) {
                return new AssetPage(
                    List.of(),
                    0,
                    page,
                    size,
                    0,
                    "openmetadata-cache+dts-catalog"
                );
            }
            candidates.values().removeIf(summary -> !matchingAssetKeys.contains(summary.assetKey()));
        }

        List<AssetSummary> filtered = new ArrayList<>(hydrateAssetStatus(new ArrayList<>(candidates.values())));
        filtered.removeIf(summary -> !matchesOperationalFilters(summary, query));
        filtered.sort(assetSummaryComparator());
        long offset = (long) page * size;
        int fromIndex = offset >= filtered.size() ? filtered.size() : (int) offset;
        int toIndex = Math.min(fromIndex + size, filtered.size());
        List<AssetSummary> content = hydrateAssetTags(filtered.subList(fromIndex, toIndex));
        return new AssetPage(
            content,
            filtered.size(),
            page,
            size,
            content.size(),
            resolveMetadataSource(content)
        );
    }

    private AssetPage listAssetsByTagsPaged(
        AssetQuery query,
        String activeDept,
        int page,
        int size,
        Specification<OpenMetadataAssetCache> openMetadataSpec,
        Specification<CatalogDataset> legacySpec,
        long openMetadataCandidates,
        long legacyCandidates
    ) {
        Sort openMetadataSort = Sort.by(
            Sort.Order.desc("lastSyncedAt").nullsLast(),
            Sort.Order.asc("fqn"),
            Sort.Order.asc("id")
        );
        Sort legacySort = Sort.by(
            Sort.Order.desc("lastModifiedDate").nullsLast(),
            Sort.Order.desc("createdDate").nullsLast(),
            Sort.Order.asc("id")
        );
        Comparator<AssetSummary> comparator = assetSummaryComparator();
        Set<UUID> seenLegacyIds = new HashSet<>();

        PagedCandidateCursor omCursor = new PagedCandidateCursor(
            openMetadataCandidates > 0,
            batchPage -> fetchOpenMetadataFilteredBatch(
                openMetadataSpec,
                PageRequest.of(batchPage, TAG_FILTER_DB_PAGE_SIZE, openMetadataSort),
                query,
                activeDept,
                seenLegacyIds,
                comparator
            )
        );
        PagedCandidateCursor legacyCursor = new PagedCandidateCursor(
            legacyCandidates > 0,
            batchPage -> fetchLegacyFilteredBatch(
                legacySpec,
                PageRequest.of(batchPage, TAG_FILTER_DB_PAGE_SIZE, legacySort),
                query,
                activeDept,
                seenLegacyIds,
                comparator
            )
        );

        long requestedOffset = (long) page * size;
        long requestedEnd = requestedOffset + size;
        long matchedTotal = 0L;
        long totalRawCandidates = openMetadataCandidates + legacyCandidates;
        List<AssetSummary> content = new ArrayList<>(size);
        Set<String> seenIdentities = (openMetadataCandidates > 0 && legacyCandidates > 0) ? new HashSet<>() : null;

        while (omCursor.hasNext() || legacyCursor.hasNext()) {
            AssetSummary next;
            if (!legacyCursor.hasNext()) {
                next = omCursor.poll();
            } else if (!omCursor.hasNext()) {
                next = legacyCursor.poll();
            } else {
                next = comparator.compare(omCursor.peek(), legacyCursor.peek()) <= 0
                    ? omCursor.poll()
                    : legacyCursor.poll();
            }
            if (seenIdentities != null && !seenIdentities.add(assetIdentity(next))) {
                continue;
            }
            if (matchedTotal >= requestedOffset && matchedTotal < requestedEnd) {
                content.add(next);
            }
            matchedTotal++;

            long totalScannedRaw = omCursor.scannedRaw() + legacyCursor.scannedRaw();
            if (
                (matchedTotal >= requestedEnd || requestedOffset >= totalRawCandidates) &&
                totalScannedRaw >= MAX_TAG_FILTER_EXACT_COUNT_SCAN &&
                (omCursor.hasMorePages() || legacyCursor.hasMorePages())
            ) {
                long exactMatchedSoFar = matchedTotal + omCursor.bufferedCount() + legacyCursor.bufferedCount();
                long remainingRaw = Math.max(0L, totalRawCandidates - totalScannedRaw);
                matchedTotal = exactMatchedSoFar + Math.round((double) exactMatchedSoFar / totalScannedRaw * remainingRaw);
                break;
            }
        }

        if (!query.hasOperationalFilters() && !content.isEmpty()) {
            content = hydrateAssetStatus(content);
        }
        content = hydrateAssetTags(content);
        return new AssetPage(
            content,
            matchedTotal,
            page,
            size,
            content.size(),
            resolveMetadataSource(content)
        );
    }

    private FilteredBatch fetchOpenMetadataFilteredBatch(
        Specification<OpenMetadataAssetCache> spec,
        PageRequest pageable,
        AssetQuery query,
        String activeDept,
        Set<UUID> seenLegacyIds,
        Comparator<AssetSummary> comparator
    ) {
        Page<OpenMetadataAssetCache> rawPage = assetRepository.findAll(spec, pageable);
        if (rawPage == null || !rawPage.hasContent()) {
            return FilteredBatch.EXHAUSTED;
        }
        List<OpenMetadataAssetCache> batch = rawPage.getContent();
        CandidateMetadata candidateMetadata = loadCandidateMetadata(batch);
        List<AssetSummary> visible = new ArrayList<>(batch.size());
        for (OpenMetadataAssetCache asset : batch) {
            CatalogAssetExtension extension = candidateMetadata.extensionsByAssetId().get(asset.getId());
            CatalogAssetMapping mapping = candidateMetadata.mappingsByFqn().get(normalizedFqn(asset.getFqn()));
            CatalogDataset legacy = candidateMetadata.legacyById().get(resolveLegacyDatasetId(extension, mapping));
            if (!canRead(extension, legacy, activeDept)) {
                continue;
            }
            if (legacy != null && legacy.getId() != null) {
                seenLegacyIds.add(legacy.getId());
            }
            visible.add(toSummary(asset, extension, mapping, legacy));
        }
        List<AssetSummary> filtered = filterBatchByTagsAndStatus(visible, query, comparator);
        return new FilteredBatch(filtered, batch.size(), rawPage.hasNext());
    }

    private FilteredBatch fetchLegacyFilteredBatch(
        Specification<CatalogDataset> spec,
        PageRequest pageable,
        AssetQuery query,
        String activeDept,
        Set<UUID> seenLegacyIds,
        Comparator<AssetSummary> comparator
    ) {
        Page<CatalogDataset> rawPage = datasetRepository.findAll(spec, pageable);
        if (rawPage == null || !rawPage.hasContent()) {
            return FilteredBatch.EXHAUSTED;
        }
        List<CatalogDataset> batch = rawPage.getContent();
        List<AssetSummary> visible = new ArrayList<>(batch.size());
        for (CatalogDataset dataset : batch) {
            if (dataset.getId() != null && seenLegacyIds.contains(dataset.getId())) {
                continue;
            }
            if (!canRead(null, dataset, activeDept)) {
                continue;
            }
            visible.add(toLegacySummary(dataset));
        }
        List<AssetSummary> filtered = filterBatchByTagsAndStatus(visible, query, comparator);
        return new FilteredBatch(filtered, batch.size(), rawPage.hasNext());
    }

    private List<AssetSummary> filterBatchByTagsAndStatus(
        List<AssetSummary> visible,
        AssetQuery query,
        Comparator<AssetSummary> comparator
    ) {
        if (visible.isEmpty()) {
            return List.of();
        }
        List<AssetSummary> matched = visible;
        if (!query.tagIds().isEmpty()) {
            Set<String> matchingAssetKeys = assetTagService.findMatchingAssetKeysWithin(
                "DATASET",
                visible.stream().map(AssetSummary::assetKey).toList(),
                query.tagIds()
            );
            if (matchingAssetKeys == null || matchingAssetKeys.isEmpty()) {
                return List.of();
            }
            matched = visible.stream().filter(summary -> matchingAssetKeys.contains(summary.assetKey())).toList();
            if (matched.isEmpty()) {
                return List.of();
            }
        }
        if (query.hasOperationalFilters()) {
            matched = hydrateAssetStatus(matched)
                .stream()
                .filter(summary -> matchesOperationalFilters(summary, query))
                .toList();
            if (matched.isEmpty()) {
                return List.of();
            }
        }
        List<AssetSummary> sorted = new ArrayList<>(matched);
        sorted.sort(comparator);
        return sorted;
    }

    private record FilteredBatch(List<AssetSummary> items, int rawCount, boolean hasNext) {
        static final FilteredBatch EXHAUSTED = new FilteredBatch(List.of(), 0, false);
    }

    private static final class PagedCandidateCursor {

        private final java.util.function.IntFunction<FilteredBatch> pageFetcher;
        private final Deque<AssetSummary> buffer = new ArrayDeque<>();
        private int nextPage;
        private boolean exhausted;
        private long scannedRaw;

        private PagedCandidateCursor(boolean enabled, java.util.function.IntFunction<FilteredBatch> pageFetcher) {
            this.exhausted = !enabled;
            this.pageFetcher = pageFetcher;
        }

        private boolean hasNext() {
            fillIfNeeded();
            return !buffer.isEmpty();
        }

        private AssetSummary peek() {
            fillIfNeeded();
            return buffer.peekFirst();
        }

        private AssetSummary poll() {
            fillIfNeeded();
            return buffer.pollFirst();
        }

        private long scannedRaw() {
            return scannedRaw;
        }

        private boolean hasMorePages() {
            return !exhausted;
        }

        private int bufferedCount() {
            return buffer.size();
        }

        private void fillIfNeeded() {
            while (buffer.isEmpty() && !exhausted) {
                FilteredBatch batch = pageFetcher.apply(nextPage++);
                scannedRaw += batch.rawCount();
                if (!batch.items().isEmpty()) {
                    buffer.addAll(batch.items());
                }
                if (!batch.hasNext() || batch.rawCount() == 0) {
                    exhausted = true;
                }
            }
        }
    }

    private CandidateMetadata loadCandidateMetadata(List<OpenMetadataAssetCache> assets) {
        Map<UUID, CatalogAssetExtension> extensionsByAssetId = new LinkedHashMap<>();
        for (CatalogAssetExtension extension : assets.isEmpty() ? List.<CatalogAssetExtension>of() : extensionRepository.findByOmAssetIn(assets)) {
            if (extension != null && extension.getOmAsset() != null && extension.getOmAsset().getId() != null) {
                extensionsByAssetId.putIfAbsent(extension.getOmAsset().getId(), extension);
            }
        }

        Set<String> candidateFqns = new LinkedHashSet<>();
        assets.stream().map(OpenMetadataAssetCache::getFqn).map(this::normalizedFqn).filter(StringUtils::hasText).forEach(candidateFqns::add);
        Map<String, CatalogAssetMapping> mappingsByFqn = new LinkedHashMap<>();
        for (
            CatalogAssetMapping mapping : candidateFqns.isEmpty()
                ? List.<CatalogAssetMapping>of()
                : mappingRepository.findByNormalizedFqnIn(candidateFqns)
        ) {
            String normalized = mapping == null ? null : normalizedFqn(mapping.getFqn());
            if (StringUtils.hasText(normalized) && candidateFqns.contains(normalized)) {
                mappingsByFqn.putIfAbsent(normalized, mapping);
            }
        }

        Set<UUID> legacyIds = new LinkedHashSet<>();
        extensionsByAssetId.values().stream().map(CatalogAssetExtension::getLegacyDatasetId).filter(java.util.Objects::nonNull).forEach(legacyIds::add);
        mappingsByFqn.values().stream().map(CatalogAssetMapping::getLegacyDatasetId).filter(java.util.Objects::nonNull).forEach(legacyIds::add);
        Map<UUID, CatalogDataset> legacyById = new LinkedHashMap<>();
        if (!legacyIds.isEmpty()) {
            datasetRepository.findAllById(legacyIds).forEach(dataset -> legacyById.put(dataset.getId(), dataset));
        }
        return new CandidateMetadata(extensionsByAssetId, mappingsByFqn, legacyById);
    }

    private UUID resolveLegacyDatasetId(CatalogAssetExtension extension, CatalogAssetMapping mapping) {
        if (extension != null && extension.getLegacyDatasetId() != null) {
            return extension.getLegacyDatasetId();
        }
        return mapping == null ? null : mapping.getLegacyDatasetId();
    }

    private String normalizedFqn(String fqn) {
        return StringUtils.hasText(fqn) ? fqn.trim().toLowerCase(Locale.ROOT) : null;
    }

    private Comparator<AssetSummary> assetSummaryComparator() {
        return Comparator
            .comparing(
                AssetSummary::lastSyncedAt,
                Comparator.nullsLast(Comparator.reverseOrder())
            )
            .thenComparing(AssetSummary::assetKey, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
            .thenComparing(summary -> summary.id() == null ? "" : summary.id().toString());
    }

    private record CandidateMetadata(
        Map<UUID, CatalogAssetExtension> extensionsByAssetId,
        Map<String, CatalogAssetMapping> mappingsByFqn,
        Map<UUID, CatalogDataset> legacyById
    ) {}

    /**
     * 取 legacy 目录中位于组合列表 {@code offset} 之后的至多 {@code limit} 行。
     *
     * <p>legacy 与 OpenMetadata 是两个独立数据源，拼成一个逻辑列表时必须按组合偏移量取数。
     * 历史实现沿用 OpenMetadata 的页码，导致 OpenMetadata 占满首页时 legacy 行永远取不到。
     * 可见性过滤在查询之后进行，因此 skip 必须作用于「已过滤」的行，而不是原始行。
     */
    private AssetPage listLegacyAssets(
        AssetQuery query,
        String activeDept,
        int offset,
        int limit,
        List<UUID> excludedIds,
        VisibilityScope visibilityScope
    ) {
        Sort sort = Sort.by(Sort.Direction.DESC, "lastModifiedDate").and(Sort.by(Sort.Direction.DESC, "createdDate"));
        List<CatalogDataset> raw = new ArrayList<>();
        int rawPageNumber = 0;
        Page<CatalogDataset> rawPage;
        do {
            rawPage = datasetRepository.findAll(
                buildLegacySpec(query),
                PageRequest.of(rawPageNumber, LEGACY_VISIBILITY_BATCH_SIZE, sort)
            );
            raw.addAll(rawPage.getContent());
            rawPageNumber++;
        } while (rawPage.hasNext());

        List<CatalogDataset> visible = raw
            .stream()
            .filter(dataset -> dataset.getId() == null || excludedIds == null || !excludedIds.contains(dataset.getId()))
            .filter(dataset -> isVisible(null, dataset, activeDept, visibilityScope))
            .toList();
        List<AssetSummary> items = visible
            .stream()
            .skip(Math.max(0, offset))
            .limit(Math.max(0, limit))
            .map(this::toLegacySummary)
            .toList();
        return new AssetPage(items, visible.size(), 0, LEGACY_VISIBILITY_BATCH_SIZE, items.size(), "dts-catalog");
    }

    public Optional<AssetSummary> findVisibleAsset(UUID id, String activeDept) {
        try {
            return Optional.of(getAsset(id, activeDept).asset());
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode() != HttpStatus.NOT_FOUND) throw ex;
            return Optional.empty();
        }
    }

    public AssetDetail getAsset(UUID id, String activeDept) {
        Optional<OpenMetadataAssetCache> assetOptional = assetRepository.findById(id);
        if (assetOptional.isEmpty()) {
            CatalogDataset legacy = datasetRepository
                .findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
            boolean consumerReadable = canRead(null, legacy, activeDept);
            if (
                !consumerReadable &&
                (!isCatalogMaintainer() || !isVisible(null, legacy, activeDept, VisibilityScope.GOVERNANCE_INTAKE))
            ) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在或无权访问");
            }
            AssetSummary summary = hydrateAssetSummaries(List.of(toLegacySummary(legacy))).get(0);
            return new AssetDetail(summary, List.of(), null, null);
        }
        OpenMetadataAssetCache asset = assetOptional.orElseThrow();
        CatalogAssetExtension extension = extensionRepository.findFirstByOmAsset(asset).orElse(null);
        CatalogAssetMapping mapping = mappingRepository.findFirstByFqnIgnoreCase(asset.getFqn()).orElse(null);
        CatalogDataset legacy = resolveContractLegacy(extension, mapping);
        boolean consumerReadable = canRead(extension, legacy, activeDept);
        if (
            !consumerReadable &&
            (!isCatalogMaintainer() || !isVisible(extension, legacy, activeDept, VisibilityScope.GOVERNANCE_INTAKE))
        ) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在或无权访问");
        }
        AssetSummary summary = hydrateAssetSummaries(List.of(toSummary(asset, extension, mapping, legacy))).get(0);
        if (!consumerReadable) {
            return new AssetDetail(summary, List.of(), null, null);
        }
        List<ColumnSummary> columns = columnRepository.findByAssetOrderByOrdinalPositionAsc(asset).stream().map(this::toColumn).toList();
        return new AssetDetail(summary, columns, OpenMetadataProfileData.metadataJson(asset.getRawJson()),
            OpenMetadataProfileData.profileJson(asset.getProfileJson()));
    }

    boolean canAccessMetamodelAsset(UUID id, String activeDept, boolean edit) {
        Optional<OpenMetadataAssetCache> cached = assetRepository.findById(id);
        CatalogAssetExtension extension = null;
        CatalogDataset legacy;
        if (cached.isPresent()) {
            OpenMetadataAssetCache asset = cached.orElseThrow();
            extension = extensionRepository.findFirstByOmAsset(asset).orElse(null);
            CatalogAssetMapping mapping = mappingRepository.findFirstByFqnIgnoreCase(asset.getFqn()).orElse(null);
            legacy = resolveContractLegacy(extension, mapping);
        } else {
            legacy = datasetRepository.findById(id).orElse(null);
        }
        return (cached.isPresent() || legacy != null) && canRead(extension, legacy, activeDept)
            && (!edit || (canMaintainGovernance(extension, legacy, activeDept)
                && (legacy == null || accessChecker.canPerform(legacy, AssetAction.UPDATE))));
    }

    public CatalogAssetContract getAssetContract(UUID id, String activeDept) {
        Optional<OpenMetadataAssetCache> assetOptional = assetRepository.findById(id);
        if (assetOptional.isPresent()) {
            OpenMetadataAssetCache asset = assetOptional.orElseThrow();
            CatalogAssetExtension extension = extensionRepository.findFirstByOmAsset(asset).orElse(null);
            CatalogAssetMapping mapping = mappingRepository.findFirstByFqnIgnoreCase(asset.getFqn()).orElse(null);
            CatalogDataset legacy = resolveContractLegacy(extension, mapping);
            requireContractReadable(extension, legacy, activeDept);
            return CatalogAssetContractMapper.fromOpenMetadata(asset, extension, mapping, legacy);
        }

        CatalogDataset legacy = datasetRepository.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
        requireContractReadable(null, legacy, activeDept);
        return CatalogAssetContractMapper.fromLegacy(legacy);
    }

    /** Reason code returned when a governance maintainer opens a contract before the asset is classified. */
    public static final String CONTRACT_PENDING_CLASSIFICATION = "ASSET_CONTRACT_PENDING_CLASSIFICATION";

    /**
     * Contracts expose the readable schema, so they keep the consumer gate. The three outcomes are now
     * distinguishable (S10DC-169): unknown id -> 404 "资产不存在"; an asset the caller already sees in the
     * governance intake but which is not classified/readable yet -> 403 with
     * {@link #CONTRACT_PENDING_CLASSIFICATION}; anything else stays masked as 404 so that ids of assets
     * the caller cannot see are not confirmed.
     */
    private void requireContractReadable(CatalogAssetExtension extension, CatalogDataset legacy, String activeDept) {
        if (canRead(extension, legacy, activeDept)) {
            return;
        }
        if (isCatalogMaintainer() && isVisible(extension, legacy, activeDept, VisibilityScope.GOVERNANCE_INTAKE)) {
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                CONTRACT_PENDING_CLASSIFICATION + ": 资产尚未完成定级，治理视图仅展示资产概要；完成密级与归属部门设置后可查看资产合同和字段契约"
            );
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在或无权访问");
    }

    public CatalogAssetSchemaContract getAssetSchemaContract(UUID id, String activeDept) {
        Optional<OpenMetadataAssetCache> assetOptional = assetRepository.findById(id);
        if (assetOptional.isPresent()) {
            OpenMetadataAssetCache asset = assetOptional.orElseThrow();
            CatalogAssetExtension extension = extensionRepository.findFirstByOmAsset(asset).orElse(null);
            CatalogAssetMapping mapping = mappingRepository.findFirstByFqnIgnoreCase(asset.getFqn()).orElse(null);
            CatalogDataset legacy = resolveContractLegacy(extension, mapping);
            requireContractReadable(extension, legacy, activeDept);
            CatalogAssetContract contract = CatalogAssetContractMapper.fromOpenMetadata(asset, extension, mapping, legacy);
            List<OpenMetadataColumnCache> columns = columnRepository.findByAssetOrderByOrdinalPositionAsc(asset);
            if (!columns.isEmpty() || legacy == null) {
                return CatalogAssetSchemaContractMapper.fromOpenMetadata(contract, columns);
            }
            return buildLegacySchemaContract(contract, legacy);
        }

        CatalogDataset legacy = datasetRepository.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
        requireContractReadable(null, legacy, activeDept);
        return buildLegacySchemaContract(CatalogAssetContractMapper.fromLegacy(legacy), legacy);
    }

    public GovernanceGapReport governanceGaps(AssetQuery query, String activeDept) {
        AssetPage page = listAssets(query, activeDept);
        List<GovernanceGapAsset> content = new ArrayList<>();
        Map<String, Long> severityCounts = new LinkedHashMap<>();
        Map<String, Long> gapCounts = new LinkedHashMap<>();
        long inspected = 0;
        long skipped = 0;
        for (AssetSummary summary : page.content()) {
            try {
                CatalogAssetContract asset = getAssetContract(summary.id(), activeDept);
                CatalogAssetSchemaContract schema = getAssetSchemaContract(summary.id(), activeDept);
                CatalogGovernanceGapEvaluation evaluation = CatalogGovernanceGapEvaluator.evaluate(asset, schema, hasLineageEvidence(asset));
                inspected++;
                increment(severityCounts, evaluation.severity());
                for (String gap : evaluation.blockingGaps()) {
                    increment(gapCounts, "blocking:" + gap);
                }
                for (String gap : evaluation.warningGaps()) {
                    increment(gapCounts, "warning:" + gap);
                }
                if (!"READY".equals(evaluation.severity())) {
                    content.add(
                        new GovernanceGapAsset(
                            asset.id(),
                            asset.displayName(),
                            asset.fqn(),
                            asset.assetKey(),
                            asset.grantAssetType(),
                            asset.grantAssetId(),
                            asset.lifecycleStatus(),
                            asset.governanceStatus(),
                            evaluation.severity(),
                            evaluation.blockingGaps(),
                            evaluation.warningGaps(),
                            asset.metadataSource()
                        )
                    );
                }
            } catch (ResponseStatusException ex) {
                if (HttpStatus.NOT_FOUND.equals(ex.getStatusCode()) || HttpStatus.FORBIDDEN.equals(ex.getStatusCode())) {
                    skipped++;
                    continue;
                }
                throw ex;
            }
        }
        return new GovernanceGapReport(
            content,
            severityCounts,
            gapCounts,
            inspected,
            skipped,
            page.total(),
            page.page(),
            page.size(),
            page.metadataSource()
        );
    }

    public CatalogLineageFailureReport lineageFailures(AssetQuery query, String activeDept) {
        return CatalogLineageFailureReportBuilder.fromGovernanceGapReport(governanceGaps(query, activeDept));
    }

    @Transactional
    public AssetDetail updateGovernance(UUID id, GovernanceUpdate update, String activeDept) {
        Optional<OpenMetadataAssetCache> assetOptional = assetRepository.findById(id);
        if (assetOptional.isEmpty()) {
            return updateLegacyGovernance(id, update, activeDept);
        }
        OpenMetadataAssetCache asset = assetOptional.orElseThrow();
        CatalogAssetExtension extension = extensionRepository.findFirstByOmAsset(asset).orElseGet(CatalogAssetExtension::new);
        CatalogAssetMapping mapping = mappingRepository.findFirstByFqnIgnoreCase(asset.getFqn()).orElse(null);
        CatalogDataset legacy = resolveContractLegacy(extension, mapping);
        if (!canMaintainGovernance(extension, legacy, activeDept)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在或无权访问");
        }
        boolean lifecycleWritable = allowGovernanceLifecycleWrite(
            update,
            extension.getLifecycleStatus() == null && legacy != null ? legacy.getLifecycleStatus() : extension.getLifecycleStatus(),
            extension.getEnabled() == null && legacy != null ? legacy.getEnabled() : extension.getEnabled()
        );
        extension.setOmAsset(asset);
        CatalogOwnerDirectory.Assignment ownership = resolveGovernanceOwnership(update,
            CatalogAssetContractMapper.businessOwner(asset, extension, legacy),
            CatalogAssetContractMapper.ownerDepartment(extension, legacy), activeDept);
        if (ownership != null) {
            extension.setBusinessOwner(ownership.owner());
            extension.setOwnerDept(ownership.department());
            extension.setOwnershipOverridden(true);
        }
        if (update != null) {
            if (update.domainId() != null) {
                extension.setDomainId(update.domainId());
            }
            if (update.classification() != null) {
                CatalogAssetContract contract = CatalogAssetContractMapper.fromOpenMetadata(asset, extension, mapping, legacy);
                extension.setClassification(
                    sealGovernanceClassification(
                        id,
                        contract,
                        update.classification(),
                        extension.getClassification(),
                        legacy != null ? legacy.getClassification() : null
                    )
                );
            }
            if (update.warehouseLayer() != null) {
                extension.setWarehouseLayer(normalize(update.warehouseLayer()));
            }
            if (lifecycleWritable && update.lifecycleStatus() != null) {
                extension.setLifecycleStatus(normalize(update.lifecycleStatus()));
            }
            if (lifecycleWritable && update.enabled() != null) {
                extension.setEnabled(update.enabled());
            }
            if (update.securityPolicyRefs() != null) {
                extension.setSecurityPolicyRefs(blankToNull(update.securityPolicyRefs()));
            }
        }
        if (legacy != null) {
            extension.setLegacyDatasetId(legacy.getId());
        }
        extension.setGovernanceStatus(resolveGovernanceStatus(extension));
        extensionRepository.save(extension);
        AssetSummary summary = hydrateAssetSummaries(List.of(toSummary(asset, extension, mapping, legacy))).get(0);
        synchronizeGovernanceProjection(summary);
        if (!canRead(extension, legacy, activeDept)) {
            return new AssetDetail(summary, List.of(), null, null);
        }
        List<ColumnSummary> columns = columnRepository.findByAssetOrderByOrdinalPositionAsc(asset).stream().map(this::toColumn).toList();
        return new AssetDetail(summary, columns, OpenMetadataProfileData.metadataJson(asset.getRawJson()),
            OpenMetadataProfileData.profileJson(asset.getProfileJson()));
    }

    private AssetDetail updateLegacyGovernance(UUID id, GovernanceUpdate update, String activeDept) {
        CatalogDataset legacy = datasetRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
        if (!canMaintainGovernance(null, legacy, activeDept)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在或无权访问");
        }
        boolean lifecycleWritable = allowGovernanceLifecycleWrite(update, legacy.getLifecycleStatus(), legacy.getEnabled());
        CatalogOwnerDirectory.Assignment ownership = resolveGovernanceOwnership(update, legacy.getOwner(), legacy.getOwnerDept(), activeDept);
        if (ownership != null) {
            legacy.setOwner(ownership.owner());
            legacy.setOwnerDept(ownership.department());
        }
        if (update != null) {
            if (update.securityPolicyRefs() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该资产的安全策略请在资产治理页维护");
            }
            if (update.domainId() != null) {
                legacy.setDomain(
                    domainRepository
                        .findById(update.domainId())
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "目标主题域不存在"))
                );
            }
            if (update.classification() != null) {
                CatalogAssetContract contract = CatalogAssetContractMapper.fromLegacy(legacy);
                legacy.setClassification(
                    sealGovernanceClassification(id, contract, update.classification(), legacy.getClassification())
                );
            }
            if (update.warehouseLayer() != null) {
                legacy.setWarehouseLayer(normalize(update.warehouseLayer()));
            }
            if (lifecycleWritable && update.lifecycleStatus() != null) {
                legacy.setLifecycleStatus(normalize(update.lifecycleStatus()));
            }
            if (lifecycleWritable && update.enabled() != null) {
                legacy.setEnabled(update.enabled());
            }
        }
        CatalogDataset saved = datasetRepository.save(legacy);
        AssetSummary summary = hydrateAssetSummaries(List.of(toLegacySummary(saved))).get(0);
        synchronizeGovernanceProjection(summary);
        return new AssetDetail(summary, List.of(), null, null);
    }

    private boolean allowGovernanceLifecycleWrite(GovernanceUpdate update, String currentStatus, Boolean currentEnabled) {
        if (governanceProperties.isRelaxed()) {
            return true;
        }
        if (update != null && (
            (update.lifecycleStatus() != null && !Objects.equals(normalize(update.lifecycleStatus()), normalize(currentStatus))) ||
            (update.enabled() != null && !update.enabled().equals(currentEnabled))
        )) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "请通过数据资产生命周期审批变更状态");
        }
        return false;
    }

    private void synchronizeGovernanceProjection(AssetSummary summary) {
        if (summary == null || !"DATASET".equals(summary.assetType()) || !StringUtils.hasText(summary.assetKey())) {
            return;
        }
        GovernanceReadiness readiness = "GOVERNED".equals(summary.governanceStatus())
            ? GovernanceReadiness.GOVERNED
            : summary.domainId() == null ? GovernanceReadiness.UNASSIGNED : GovernanceReadiness.INCOMPLETE;
        assetRegistrationService.updateGovernance(
            CatalogAssetType.DATASET,
            summary.assetKey(),
            summary.domainId(),
            readiness
        );
    }

    @org.springframework.beans.factory.annotation.Autowired
    private CatalogClassificationWriteLock classificationWriteLock;
    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.service.modeling.ModelingPermissionAudit permissionAudit;

    private String sealGovernanceClassification(
        UUID resourceId,
        CatalogAssetContract contract,
        String requestedClassification,
        String... currentClassifications
    ) {
        String candidate = SecurityLevelCatalog.normalizeDataCode(requestedClassification);
        if (!StringUtils.hasText(candidate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "资产密级无效");
        }
        classificationWriteLock.lock("ASSET", contract.assetKey());
        String current = highestKnownClassification(currentClassifications);
        rejectClassificationDowngrade(resourceId, current, candidate);
        String sealedClassification = classificationService
            .resolve("ASSET", contract.assetKey())
            .map(CatalogClassificationSnapshot::getEffectiveLevel)
            .orElse(null);
        rejectClassificationDowngrade(resourceId, highestKnownClassification(current, sealedClassification), candidate);
        String originRef = "catalog-assets-v2:" + resourceId;
        String evidenceJson =
            "{\"assetId\":\"" + resourceId + "\",\"classification\":\"" + candidate + "\"}";
        try {
            CatalogClassificationSnapshot snapshot = classificationService.sealOrRaise(
                new CatalogClassificationService.SealCommand(
                    "ASSET",
                    contract.assetKey(),
                    contract.assetType(),
                    null,
                    null,
                    candidate,
                    List.of(),
                    "MANUAL_FLOOR",
                    originRef,
                    DigestUtils.sha256Hex(originRef + ":" + candidate),
                    evidenceJson
                )
            );
            String effective = SecurityLevelCatalog.normalizeDataCode(snapshot.getEffectiveLevel());
            if (!StringUtils.hasText(effective)) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "密级封存结果无效");
            }
            return effective;
        } catch (CatalogClassificationException exception) {
            HttpStatus status = "CLASSIFICATION_DOWNGRADE_FORBIDDEN".equals(exception.getCode())
                ? HttpStatus.CONFLICT
                : HttpStatus.UNPROCESSABLE_ENTITY;
            throw new ResponseStatusException(status, exception.getMessage(), exception);
        }
    }

    private String highestKnownClassification(String... classifications) {
        String highest = null;
        if (classifications == null) {
            return null;
        }
        for (String classification : classifications) {
            if (!StringUtils.hasText(classification)) {
                continue;
            }
            String normalized = SecurityLevelCatalog.normalizeDataCode(classification);
            if (!StringUtils.hasText(normalized)) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "现有资产密级无法识别，禁止变更");
            }
            highest = SecurityLevelCatalog.maxDataCode(highest, normalized);
        }
        return highest;
    }

    private void rejectClassificationDowngrade(UUID resourceId, String current, String candidate) {
        if (StringUtils.hasText(current) && SecurityLevelCatalog.isDataDowngrade(current, candidate)) {
            permissionAudit.denied(com.yuzhi.dts.platform.security.SecurityUtils.getCurrentUserId().orElse("unknown"), "CATALOG_CLASSIFICATION_DOWNGRADE_REJECTED", resourceId.toString(), "CLASSIFICATION_DOWNGRADE_FORBIDDEN");
            throw new com.yuzhi.dts.platform.security.modeling.ModelingIdentityException(409, "CLASSIFICATION_DOWNGRADE_FORBIDDEN", "资产密级只能调高，不能降低");
        }
    }

    public LineageView getLineage(UUID id, String activeDept) {
        OpenMetadataAssetCache asset = assetRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
        CatalogAssetExtension extension = extensionRepository.findFirstByOmAsset(asset).orElse(null);
        CatalogAssetMapping mapping = mappingRepository.findFirstByFqnIgnoreCase(asset.getFqn()).orElse(null);
        CatalogDataset legacy = extension != null && extension.getLegacyDatasetId() != null
            ? datasetRepository.findById(extension.getLegacyDatasetId()).orElse(null)
            : null;
        if (!canRead(extension, legacy, activeDept)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在或无权访问");
        }
        List<OpenMetadataLineageCache> cached = lineageRepository.findByFromOmEntityIdOrToOmEntityIdOrFromFqnIgnoreCaseOrToFqnIgnoreCase(
            asset.getOmEntityId(),
            asset.getOmEntityId(),
            asset.getFqn(),
            asset.getFqn()
        );
        Map<String, LineageNode> nodes = new LinkedHashMap<>();
        nodes.put(asset.getFqn(), new LineageNode(asset.getFqn(), asset.getOmEntityId(), asset.getDisplayName(), asset.getFqn(), "ROOT"));
        List<LineageEdge> edges = new ArrayList<>();
        for (OpenMetadataLineageCache edge : cached) {
            if (edge == null || !StringUtils.hasText(edge.getFromFqn()) || !StringUtils.hasText(edge.getToFqn())) {
                continue;
            }
            nodes.putIfAbsent(
                edge.getFromFqn(),
                new LineageNode(edge.getFromFqn(), edge.getFromOmEntityId(), edge.getFromFqn(), edge.getFromFqn(), "TABLE")
            );
            nodes.putIfAbsent(
                edge.getToFqn(),
                new LineageNode(edge.getToFqn(), edge.getToOmEntityId(), edge.getToFqn(), edge.getToFqn(), "TABLE")
            );
            edges.add(new LineageEdge(edge.getId(), edge.getFromFqn(), edge.getToFqn(), edge.getSource(), edge.getEdgeType(), edge.getLastSyncedAt()));
        }
        return new LineageView(asset.getId(), asset.getFqn(), new ArrayList<>(nodes.values()), edges, "openmetadata-cache");
    }

    public MappingDiagnostics diagnostics() {
        long assetCount = assetRepository.count();
        long extensionCount = extensionRepository.count();
        List<CatalogAssetMapping> mappings = mappingRepository.findAll();
        long matched = mappings.stream().filter(item -> "MATCHED".equalsIgnoreCase(item.getMatchStatus())).count();
        long unmatched = mappings.stream().filter(item -> "UNMATCHED".equalsIgnoreCase(item.getMatchStatus())).count();
        long manualReview = mappings.stream().filter(item -> "MANUAL_REVIEW".equalsIgnoreCase(item.getMatchStatus())).count();
        List<MappingIssue> issues = mappings
            .stream()
            .filter(item -> !"MATCHED".equalsIgnoreCase(item.getMatchStatus()))
            .limit(100)
            .map(item -> new MappingIssue(item.getFqn(), item.getMatchStatus(), item.getMatchReason(), item.getConfidence()))
            .toList();
        return new MappingDiagnostics(assetCount, extensionCount, mappings.size(), matched, unmatched, manualReview, issues);
    }

    private Specification<OpenMetadataAssetCache> buildSpec(AssetQuery query) {
        return (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (StringUtils.hasText(query.keyword())) {
                String like = "%" + query.keyword().trim().toLowerCase() + "%";
                predicates.add(
                    cb.or(
                        cb.like(cb.lower(root.get("fqn")), like),
                        cb.like(cb.lower(root.get("tableName")), like),
                        cb.like(cb.lower(root.get("displayName")), like),
                        cb.like(cb.lower(root.get("description")), like)
                    )
                );
            }
            if (StringUtils.hasText(query.service())) {
                predicates.add(cb.equal(cb.lower(root.get("serviceName")), query.service().trim().toLowerCase()));
            }
            if (StringUtils.hasText(query.type())) {
                predicates.add(cb.equal(cb.upper(root.get("sourceType")), query.type().trim().toUpperCase()));
            }
            if (StringUtils.hasText(query.database())) {
                predicates.add(cb.equal(cb.lower(root.get("databaseName")), query.database().trim().toLowerCase()));
            }
            if (StringUtils.hasText(query.schema())) {
                predicates.add(cb.equal(cb.lower(root.get("schemaName")), query.schema().trim().toLowerCase()));
            }
            if (StringUtils.hasText(query.syncStatus())) {
                predicates.add(cb.equal(cb.upper(root.get("syncStatus")), query.syncStatus().trim().toUpperCase()));
            }
            if (
                StringUtils.hasText(query.classification()) ||
                StringUtils.hasText(query.warehouseLayer()) ||
                StringUtils.hasText(query.ownerDept()) ||
                StringUtils.hasText(query.governanceStatus()) ||
                query.domainId() != null ||
                query.domainUnassigned()
            ) {
                var extensionSubquery = cq.subquery(UUID.class);
                var extensionRoot = extensionSubquery.from(CatalogAssetExtension.class);
                List<Predicate> extensionPredicates = new ArrayList<>();
                extensionPredicates.add(cb.equal(extensionRoot.get("omAsset").get("id"), root.get("id")));
                if (StringUtils.hasText(query.classification())) {
                    extensionPredicates.add(
                        cb.equal(cb.upper(extensionRoot.get("classification")), query.classification().trim().toUpperCase())
                    );
                }
                if (StringUtils.hasText(query.warehouseLayer())) {
                    extensionPredicates.add(
                        cb.equal(cb.upper(extensionRoot.get("warehouseLayer")), query.warehouseLayer().trim().toUpperCase())
                    );
                }
                if (query.domainId() != null) {
                    extensionPredicates.add(cb.equal(extensionRoot.get("domainId"), query.domainId()));
                }
                if (query.domainUnassigned()) {
                    extensionPredicates.add(cb.isNull(extensionRoot.get("domainId")));
                }
                if (StringUtils.hasText(query.ownerDept())) {
                    extensionPredicates.add(cb.equal(extensionRoot.get("ownerDept"), query.ownerDept().trim()));
                }
                if (StringUtils.hasText(query.governanceStatus())) {
                    extensionPredicates.add(
                        cb.equal(cb.upper(extensionRoot.get("governanceStatus")), query.governanceStatus().trim().toUpperCase())
                    );
                }
                extensionSubquery.select(extensionRoot.get("id")).where(extensionPredicates.toArray(Predicate[]::new));
                predicates.add(cb.exists(extensionSubquery));
            }
            if (StringUtils.hasText(query.matchStatus())) {
                var mappingSubquery = cq.subquery(UUID.class);
                var mappingRoot = mappingSubquery.from(CatalogAssetMapping.class);
                mappingSubquery
                    .select(mappingRoot.get("id"))
                    .where(
                        cb.and(
                            cb.equal(cb.lower(mappingRoot.get("fqn")), cb.lower(root.get("fqn"))),
                            cb.equal(cb.upper(mappingRoot.get("matchStatus")), query.matchStatus().trim().toUpperCase())
                        )
                    );
                predicates.add(cb.exists(mappingSubquery));
            }
            return predicates.isEmpty() ? cb.conjunction() : cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    private Specification<CatalogDataset> buildLegacySpec(AssetQuery query) {
        return (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.or(cb.isNull(root.get("enabled")), cb.isTrue(root.get("enabled"))));
            // 排除已被 OpenMetadata 资产关联的 legacy 数据集。这类数据集会以 OM 行的身份出现，
            // 且 CatalogAssetContractMapper 让 OM 行沿用 legacy 的 assetKey——再作为 legacy 行
            // 发一次就是同一资产的重复，且跨页去重无从做起（visibleLegacyIds 只在单页内有效）。
            // 可见性无损失：OM 行的 canRead 在 legacy 非空时走的正是同一套 legacy 判定。
            if (cq != null) {
                Subquery<UUID> linkedByExtension = cq.subquery(UUID.class);
                Root<CatalogAssetExtension> extensionRoot = linkedByExtension.from(CatalogAssetExtension.class);
                linkedByExtension.select(extensionRoot.get("legacyDatasetId"));
                linkedByExtension.where(cb.equal(extensionRoot.get("legacyDatasetId"), root.get("id")));
                predicates.add(cb.not(cb.exists(linkedByExtension)));

                Subquery<UUID> linkedByMapping = cq.subquery(UUID.class);
                Root<CatalogAssetMapping> mappingRoot = linkedByMapping.from(CatalogAssetMapping.class);
                linkedByMapping.select(mappingRoot.get("legacyDatasetId"));
                linkedByMapping.where(cb.equal(mappingRoot.get("legacyDatasetId"), root.get("id")));
                predicates.add(cb.not(cb.exists(linkedByMapping)));
            }
            if (query.domainUnassigned()) {
                predicates.add(cb.isNull(root.get("domain").get("id")));
            } else if (query.domainId() != null) {
                predicates.add(cb.equal(root.get("domain").get("id"), query.domainId()));
            }
            if (StringUtils.hasText(query.keyword())) {
                String like = "%" + query.keyword().trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(
                    cb.or(
                        cb.like(cb.lower(root.get("name")), like),
                        cb.like(cb.lower(root.get("owner")), like),
                        cb.like(cb.lower(root.get("ownerDept")), like),
                        cb.like(cb.lower(root.get("tags")), like),
                        cb.like(cb.lower(root.get("description")), like),
                        cb.like(cb.lower(root.get("hiveDatabase")), like),
                        cb.like(cb.lower(root.get("hiveTable")), like)
                    )
                );
            }
            if (StringUtils.hasText(query.type())) {
                predicates.add(cb.equal(cb.lower(root.get("type")), query.type().trim().toLowerCase(Locale.ROOT)));
            }
            if (StringUtils.hasText(query.database())) {
                predicates.add(cb.equal(cb.lower(root.get("hiveDatabase")), query.database().trim().toLowerCase(Locale.ROOT)));
            }
            if (StringUtils.hasText(query.schema())) {
                predicates.add(cb.equal(cb.lower(root.get("hiveDatabase")), query.schema().trim().toLowerCase(Locale.ROOT)));
            }
            if (StringUtils.hasText(query.classification())) {
                predicates.add(cb.equal(cb.lower(root.get("classification")), query.classification().trim().toLowerCase(Locale.ROOT)));
            }
            if (StringUtils.hasText(query.warehouseLayer())) {
                predicates.add(cb.equal(cb.lower(root.get("warehouseLayer")), query.warehouseLayer().trim().toLowerCase(Locale.ROOT)));
            }
            if (StringUtils.hasText(query.ownerDept())) {
                predicates.add(cb.equal(cb.lower(root.get("ownerDept")), query.ownerDept().trim().toLowerCase(Locale.ROOT)));
            }
            if (StringUtils.hasText(query.governanceStatus())) {
                String expected = query.governanceStatus().trim().toUpperCase(Locale.ROOT);
                if ("GOVERNED".equals(expected)) {
                    predicates.add(cb.isNotNull(root.get("classification")));
                    predicates.add(cb.isNotNull(root.get("domain").get("id")));
                } else if ("PENDING_CLASSIFICATION".equals(expected)) {
                    predicates.add(cb.or(cb.isNull(root.get("classification")), cb.equal(root.get("classification"), "")));
                } else if ("PENDING_DOMAIN".equals(expected)) {
                    predicates.add(cb.isNull(root.get("domain").get("id")));
                } else if ("DISABLED".equals(expected)) {
                    predicates.clear();
                    predicates.add(cb.isFalse(root.get("enabled")));
                }
            }
            if (StringUtils.hasText(query.matchStatus())) {
                String expected = query.matchStatus().trim().toUpperCase(Locale.ROOT);
                if (!"DTS_NATIVE".equals(expected) && !"MATCHED".equals(expected)) {
                    predicates.add(cb.disjunction());
                }
            }
            return predicates.isEmpty() ? cb.conjunction() : cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    private boolean canRead(CatalogAssetExtension extension, CatalogDataset legacy, String activeDept) {
        if (isSuperAdmin()) {
            return true;
        }
        if (extension == null && legacy == null) {
            return false;
        }
        if (
            (extension != null && Boolean.FALSE.equals(extension.getEnabled())) ||
            (legacy != null && Boolean.FALSE.equals(legacy.getEnabled()))
        ) {
            return false;
        }
        String subjectKey = classificationSubjectKey(extension, legacy);
        String sealedClassification = StringUtils.hasText(subjectKey)
            ? classificationService.resolve("ASSET", subjectKey).map(CatalogClassificationSnapshot::getEffectiveLevel).orElse(null)
            : null;
        if (extension == null && legacy != null && !StringUtils.hasText(sealedClassification)) {
            return accessChecker.canRead(legacy) && catalogDepartmentAllowed(legacy, activeDept, false);
        }
        CatalogDataset effective = new CatalogDataset();
        effective.setId(legacy != null ? legacy.getId() : null);
        effective.setName(legacy != null ? legacy.getName() : "openmetadata-asset");
        effective.setEnabled(
            (extension == null || !Boolean.FALSE.equals(extension.getEnabled())) &&
            (legacy == null || !Boolean.FALSE.equals(legacy.getEnabled()))
        );
        effective.setClassification(
            highestReadableClassification(
                extension != null ? extension.getClassification() : null,
                legacy != null ? legacy.getClassification() : null,
                sealedClassification
            )
        );
        effective.setOwnerDept(
            CatalogAssetContractMapper.ownerDepartment(extension, legacy)
        );
        return accessChecker.canRead(effective) && catalogDepartmentAllowed(effective, activeDept, false);
    }

    private String classificationSubjectKey(CatalogAssetExtension extension, CatalogDataset legacy) {
        if (legacy != null) {
            return CatalogAssetContractMapper.fromLegacy(legacy).assetKey();
        }
        if (extension != null && extension.getOmAsset() != null) {
            return CatalogAssetContractMapper.fromOpenMetadata(extension.getOmAsset(), extension, null, null).assetKey();
        }
        return null;
    }

    private String highestReadableClassification(String... classifications) {
        String highest = null;
        if (classifications == null) {
            return null;
        }
        for (String classification : classifications) {
            if (!StringUtils.hasText(classification)) {
                continue;
            }
            String normalized = SecurityLevelCatalog.normalizeDataCode(classification);
            if (!StringUtils.hasText(normalized)) {
                return null;
            }
            highest = SecurityLevelCatalog.maxDataCode(highest, normalized);
        }
        return highest;
    }

    private boolean canMaintainGovernance(CatalogAssetExtension extension, CatalogDataset legacy, String activeDept) {
        if (!isCatalogMaintainer()) {
            return false;
        }
        if (isInstitutePrivileged()) {
            return true;
        }
        String ownerDept = CatalogAssetContractMapper.ownerDepartment(extension, legacy);
        if (!StringUtils.hasText(ownerDept)) {
            return false;
        }
        CatalogDataset effective = new CatalogDataset();
        effective.setName("openmetadata-governance-maintenance");
        effective.setEnabled(Boolean.TRUE);
        effective.setOwnerDept(ownerDept);
        return catalogDepartmentAllowed(effective, activeDept, true);
    }

    /** Normalize unique aliases before applying the unchanged access policy. */
    private boolean catalogDepartmentAllowed(CatalogDataset dataset, String activeDept, boolean exact) {
        if (ownerDirectory == null || isInstitutePrivileged() || isSuperAdmin() ||
            !StringUtils.hasText(dataset.getOwnerDept()) || !StringUtils.hasText(activeDept)) {
            return exact ? accessChecker.departmentAllowedExact(dataset, activeDept) : accessChecker.departmentAllowed(dataset, activeDept);
        }
        try {
            CatalogDataset normalized = new CatalogDataset();
            normalized.setId(dataset.getId());
            normalized.setOwnerDept(ownerDirectory.department(dataset.getOwnerDept()));
            String context = ownerDirectory.department(activeDept);
            return exact ? accessChecker.departmentAllowedExact(normalized, context) : accessChecker.departmentAllowed(normalized, context);
        } catch (ResponseStatusException invalid) {
            if (invalid.getStatusCode().value() == 422) return false;
            throw invalid;
        }
    }

    private CatalogOwnerDirectory.Assignment resolveGovernanceOwnership(
        GovernanceUpdate update, String currentOwner, String currentDepartment, String activeDept
    ) {
        if (update == null || (update.businessOwner() == null && update.ownerDept() == null)) return null;
        String nextOwner = update.businessOwner() == null ? blankToNull(currentOwner) : blankToNull(update.businessOwner());
        String nextDepartment = update.ownerDept() == null ? blankToNull(currentDepartment) : blankToNull(update.ownerDept());
        if (java.util.Objects.equals(nextOwner, blankToNull(currentOwner)) &&
            java.util.Objects.equals(nextDepartment, blankToNull(currentDepartment)) &&
            !(update.businessOwner() != null && update.businessOwner().isBlank())) return null;
        if (ownerDirectory == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "人员及部门目录暂不可用");
        CatalogOwnerDirectory.Assignment assignment = ownerDirectory.assignment(nextOwner, nextDepartment);
        validateGovernanceOwnerAssignment(assignment.department(), activeDept);
        return assignment;
    }

    private void validateGovernanceOwnerAssignment(String ownerDept, String activeDept) {
        if (isInstitutePrivileged()) {
            return;
        }
        String proposedOwnerDept = blankToNull(ownerDept);
        if (!StringUtils.hasText(proposedOwnerDept)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "部门维护者不能清空资产责任部门");
        }
        CatalogDataset proposed = new CatalogDataset();
        proposed.setName("openmetadata-governance-owner-assignment");
        proposed.setEnabled(Boolean.TRUE);
        proposed.setOwnerDept(proposedOwnerDept);
        if (!catalogDepartmentAllowed(proposed, activeDept, true)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "部门维护者只能设置当前部门为资产责任部门");
        }
    }

    private boolean isVisible(
        CatalogAssetExtension extension,
        CatalogDataset legacy,
        String activeDept,
        VisibilityScope visibilityScope
    ) {
        if (VisibilityScope.CONSUMER.equals(visibilityScope)) {
            return canRead(extension, legacy, activeDept);
        }
        if (legacy != null && (extension == null || !extension.isOwnershipOverridden())) {
            if (StringUtils.hasText(legacy.getClassification())) {
                return canRead(extension, legacy, activeDept);
            }
            if (!StringUtils.hasText(legacy.getOwnerDept())) {
                return isInstitutePrivileged();
            }
            return !Boolean.FALSE.equals(legacy.getEnabled()) && catalogDepartmentAllowed(legacy, activeDept, true);
        }
        if (extension != null && Boolean.FALSE.equals(extension.getEnabled())) {
            return false;
        }
        if (extension != null && StringUtils.hasText(extension.getClassification())) {
            return canRead(extension, legacy, activeDept);
        }
        if (extension == null || !StringUtils.hasText(extension.getOwnerDept())) {
            return isInstitutePrivileged();
        }
        CatalogDataset synthetic = new CatalogDataset();
        synthetic.setName("openmetadata-governance-intake");
        synthetic.setEnabled(Boolean.TRUE);
        synthetic.setOwnerDept(extension.getOwnerDept());
        return catalogDepartmentAllowed(synthetic, activeDept, true);
    }

    private boolean isCatalogMaintainer() {
        return SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.CATALOG_MAINTAINERS);
    }

    private boolean isInstitutePrivileged() {
        return SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES);
    }

    private boolean isSuperAdmin() {
        return SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.OP_ADMIN, AuthoritiesConstants.ADMIN) ||
            SecurityUtils.isOpAdminAccount();
    }

    private AssetSummary toSummary(
        OpenMetadataAssetCache asset,
        CatalogAssetExtension extension,
        CatalogAssetMapping mapping,
        CatalogDataset legacy
    ) {
        CatalogAssetContract contract = CatalogAssetContractMapper.fromOpenMetadata(asset, extension, mapping, legacy);
        String governanceStatus = extension != null ? extension.getGovernanceStatus() : "PENDING_GOVERNANCE";
        String matchStatus = mapping != null ? mapping.getMatchStatus() : "UNMATCHED";
        return new AssetSummary(
            asset.getId(),
            asset.getOmEntityId(),
            asset.getFqn(),
            asset.getSourceType(),
            asset.getServiceName(),
            asset.getDatabaseName(),
            asset.getSchemaName(),
            asset.getTableName(),
            asset.getDisplayName(),
            firstNonBlank(extension != null ? extension.getClassification() : null, legacy != null ? legacy.getClassification() : null),
            firstNonBlank(extension != null ? extension.getWarehouseLayer() : null, legacy != null ? legacy.getWarehouseLayer() : null),
            contract.ownerDept(),
            contract.owner(),
            extension != null ? extension.getDomainId() : (legacy != null && legacy.getDomain() != null ? legacy.getDomain().getId() : null),
            firstNonBlank(extension != null ? extension.getLifecycleStatus() : null, legacy != null ? legacy.getLifecycleStatus() : null),
            firstNonBlank(asset.getDescription(), legacy != null ? legacy.getDescription() : null),
            governanceStatus,
            matchStatus,
            mapping != null ? mapping.getMatchReason() : null,
            contract.legacyDatasetId(),
            extension != null ? extension.getSecurityPolicyRefs() : null,
            asset.getColumnCount(),
            asset.getSyncStatus(),
            asset.getSyncMessage(),
            asset.getLastSyncedAt(),
            "openmetadata-cache",
            contract.assetType(),
            contract.assetKey(),
            List.of()
        );
    }

    private AssetSummary toLegacySummary(CatalogDataset dataset) {
        CatalogAssetContract contract = CatalogAssetContractMapper.fromLegacy(dataset);
        UUID domainId = dataset.getDomain() != null ? dataset.getDomain().getId() : null;
        String governanceStatus = resolveLegacyGovernanceStatus(dataset);
        return new AssetSummary(
            dataset.getId(),
            null,
            buildLegacyFqn(dataset),
            normalizeType(dataset.getType()),
            null,
            dataset.getHiveDatabase(),
            dataset.getHiveDatabase(),
            dataset.getHiveTable(),
            firstNonBlank(dataset.getName(), dataset.getHiveTable()),
            dataset.getClassification(),
            dataset.getWarehouseLayer(),
            dataset.getOwnerDept(),
            dataset.getOwner(),
            domainId,
            dataset.getLifecycleStatus(),
            dataset.getDescription(),
            governanceStatus,
            "DTS_NATIVE",
            "DTS原生资产，尚未与OpenMetadata缓存合并",
            dataset.getId(),
            null,
            null,
            firstNonBlank(dataset.getHarvestStatus(), Boolean.FALSE.equals(dataset.getEnabled()) ? "DISABLED" : "SYNCED"),
            null,
            dataset.getLastModifiedDate() != null ? dataset.getLastModifiedDate() : dataset.getCreatedDate(),
            "dts-catalog",
            contract.assetType(),
            contract.assetKey(),
            List.of()
        );
    }

    private List<AssetSummary> hydrateAssetTags(List<AssetSummary> summaries) {
        if (summaries == null || summaries.isEmpty()) {
            return List.of();
        }
        List<AssetRef> refs = summaries.stream().map(summary -> new AssetRef(summary.assetType(), summary.assetKey())).toList();
        Map<AssetRef, List<CatalogTagDto>> tagsByAsset = assetTagService.listAssetTags(refs);
        return summaries
            .stream()
            .map(summary -> {
                AssetRef ref = new AssetRef(summary.assetType(), summary.assetKey());
                return summary.withAssetTags(tagsByAsset.getOrDefault(ref, List.of()));
            })
            .toList();
    }

    private List<AssetSummary> hydrateAssetSummaries(List<AssetSummary> summaries) {
        return hydrateAssetStatus(hydrateAssetTags(summaries));
    }

    private List<AssetSummary> hydrateAssetStatus(List<AssetSummary> summaries) {
        if (summaries == null || summaries.isEmpty()) {
            return List.of();
        }
        List<AssetRef> refs = summaries
            .stream()
            .filter(summary -> StringUtils.hasText(summary.assetType()) && StringUtils.hasText(summary.assetKey()))
            .map(summary -> new AssetRef(summary.assetType(), summary.assetKey()))
            .toList();
        Map<AssetRef, AssetDeliveryStatus> statuses = assetStatusViewService == null
            ? Map.of()
            : assetStatusViewService.read(refs);
        return summaries
            .stream()
            .map(summary -> {
                AssetRef ref = StringUtils.hasText(summary.assetType()) && StringUtils.hasText(summary.assetKey())
                    ? new AssetRef(summary.assetType().trim().toUpperCase(Locale.ROOT), summary.assetKey().trim())
                    : null;
                AssetDeliveryStatus status = ref == null
                    ? AssetDeliveryStatus.missing("ASSET_IDENTITY_INCOMPLETE")
                    : statuses.getOrDefault(ref, AssetDeliveryStatus.missing("ASSET_SEMANTICS_MISSING"));
                return summary.withDeliveryStatus(status);
            })
            .toList();
    }

    private boolean matchesOperationalFilters(AssetSummary summary, AssetQuery query) {
        return matchesFilter(query.eligibility(), summary.consumptionEligibility()) &&
            matchesFilter(query.servingStatus(), summary.servingSync() == null ? null : summary.servingSync().status()) &&
            matchesFilter(query.qualityStatus(), summary.qualityStatus());
    }

    private boolean matchesFilter(String expected, String actual) {
        return !StringUtils.hasText(expected) ||
            (StringUtils.hasText(actual) && expected.trim().equalsIgnoreCase(actual.trim()));
    }

    private String assetIdentity(AssetSummary summary) {
        return summary.assetType() + "\u0000" + summary.assetKey();
    }

    private String resolveMetadataSource(List<AssetSummary> summaries) {
        Set<String> sources = new LinkedHashSet<>();
        summaries.stream().map(AssetSummary::metadataSource).filter(StringUtils::hasText).forEach(sources::add);
        if (sources.size() > 1) {
            return "openmetadata-cache+dts-catalog";
        }
        return sources.stream().findFirst().orElse("openmetadata-cache+dts-catalog");
    }

    private String buildLegacyFqn(CatalogDataset dataset) {
        String database = blankToNull(dataset.getHiveDatabase());
        String table = blankToNull(dataset.getHiveTable());
        if (database != null && table != null) {
            return database + "." + table;
        }
        return firstNonBlank(table, dataset.getName(), dataset.getId() != null ? dataset.getId().toString() : null);
    }

    private String normalizeType(String value) {
        String text = blankToNull(value);
        return text == null ? "DATASET" : text.toUpperCase(Locale.ROOT);
    }

    private String resolveLegacyGovernanceStatus(CatalogDataset dataset) {
        return CatalogAssetGovernancePolicy.resolveGovernanceStatus(dataset);
    }

    private CatalogDataset resolveContractLegacy(CatalogAssetExtension extension, CatalogAssetMapping mapping) {
        UUID legacyDatasetId = extension != null ? extension.getLegacyDatasetId() : null;
        if (legacyDatasetId == null && mapping != null) {
            legacyDatasetId = mapping.getLegacyDatasetId();
        }
        return legacyDatasetId == null ? null : datasetRepository.findById(legacyDatasetId).orElse(null);
    }

    private CatalogAssetSchemaContract buildLegacySchemaContract(CatalogAssetContract contract, CatalogDataset dataset) {
        CatalogTableSchema table = resolveLegacyTable(dataset);
        if (table == null) {
            return CatalogAssetSchemaContractMapper.fromLegacy(contract, List.of());
        }
        List<CatalogColumnSchema> columns = catalogColumnSchemaRepository.findByTable(table);
        return CatalogAssetSchemaContractMapper.fromLegacy(contract, columns);
    }

    private CatalogTableSchema resolveLegacyTable(CatalogDataset dataset) {
        List<CatalogTableSchema> tables = tableSchemaRepository.findByDataset(dataset);
        if (tables.isEmpty()) {
            return null;
        }
        String hiveTable = blankToNull(dataset.getHiveTable());
        if (hiveTable != null) {
            return tables
                .stream()
                .filter(table -> table != null && hiveTable.equalsIgnoreCase(blankToNull(table.getName())))
                .findFirst()
                .orElse(tables.get(0));
        }
        return tables.get(0);
    }

    private boolean hasLineageEvidence(CatalogAssetContract asset) {
        if (asset == null || (!StringUtils.hasText(asset.omEntityId()) && !StringUtils.hasText(asset.fqn()))) {
            return false;
        }
        return !lineageRepository
            .findByFromOmEntityIdOrToOmEntityIdOrFromFqnIgnoreCaseOrToFqnIgnoreCase(
                asset.omEntityId(),
                asset.omEntityId(),
                asset.fqn(),
                asset.fqn()
            )
            .isEmpty();
    }

    private void increment(Map<String, Long> counts, String key) {
        if (StringUtils.hasText(key)) {
            counts.merge(key, 1L, Long::sum);
        }
    }

    private ColumnSummary toColumn(OpenMetadataColumnCache column) {
        return new ColumnSummary(
            column.getId(),
            column.getOmColumnFqn(),
            column.getName(),
            column.getDataType(),
            column.getDescription(),
            column.getOrdinalPosition(),
            column.getTagsJson(),
            OpenMetadataProfileData.profileJson(column.getProfileJson())
        );
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private String resolveGovernanceStatus(CatalogAssetExtension extension) {
        if (extension == null || Boolean.FALSE.equals(extension.getEnabled())) {
            return "DISABLED";
        }
        if (!StringUtils.hasText(extension.getBusinessOwner()) && !StringUtils.hasText(extension.getOwnerDept())) {
            return "PENDING_CLAIM";
        }
        if (!StringUtils.hasText(extension.getClassification())) {
            return "PENDING_CLASSIFICATION";
        }
        if (extension.getDomainId() == null) {
            return "PENDING_DOMAIN";
        }
        return "GOVERNED";
    }

    private String normalize(String value) {
        String text = blankToNull(value);
        return text == null ? null : text.toUpperCase();
    }

    private String blankToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    public record AssetQuery(
        String keyword,
        String service,
        String type,
        String database,
        String schema,
        String syncStatus,
        String classification,
        String warehouseLayer,
        String ownerDept,
        String governanceStatus,
        String matchStatus,
        UUID domainId,
        boolean domainUnassigned,
        List<UUID> tagIds,
        int page,
        int size,
        Boolean unclassified,
        Boolean stale,
        String eligibility,
        String servingStatus,
        String qualityStatus
    ) {
        public AssetQuery {
            tagIds = tagIds == null ? List.of() : List.copyOf(tagIds);
        }

        /** 无任何筛选的全局查询，用于概览统计。 */
        public static AssetQuery unscoped() {
            return new AssetQuery(null, null, null, null, null, null, null, null, null, null, null, null, false, List.of(), 0, 200, null, null, null, null, null);
        }

        public boolean hasOperationalFilters() {
            return StringUtils.hasText(eligibility) || StringUtils.hasText(servingStatus) || StringUtils.hasText(qualityStatus);
        }

        public AssetQuery(
            String keyword,
            String service,
            String type,
            String database,
            String schema,
            String syncStatus,
            String classification,
            String warehouseLayer,
            String ownerDept,
            String governanceStatus,
            String matchStatus,
            UUID domainId,
            boolean domainUnassigned,
            List<UUID> tagIds,
            int page,
            int size,
            Boolean unclassified,
            Boolean stale
        ) {
            this(
                keyword,
                service,
                type,
                database,
                schema,
                syncStatus,
                classification,
                warehouseLayer,
                ownerDept,
                governanceStatus,
                matchStatus,
                domainId,
                domainUnassigned,
                tagIds,
                page,
                size,
                unclassified,
                stale,
                null,
                null,
                null
            );
        }

        public AssetQuery(
            String keyword,
            String service,
            String type,
            String database,
            String schema,
            String syncStatus,
            String classification,
            String warehouseLayer,
            String ownerDept,
            String governanceStatus,
            String matchStatus,
            UUID domainId,
            boolean domainUnassigned,
            int page,
            int size
        ) {
            this(
                keyword,
                service,
                type,
                database,
                schema,
                syncStatus,
                classification,
                warehouseLayer,
                ownerDept,
                governanceStatus,
                matchStatus,
                domainId,
                domainUnassigned,
                List.of(),
                page,
                size,
                null,
                null,
                null,
                null,
                null
            );
        }
    }

    public record AssetPage(List<AssetSummary> content, long total, int page, int size, int returned, String metadataSource) {}

    public record AssetSummary(
        UUID id,
        String omEntityId,
        String fqn,
        String type,
        String service,
        String database,
        String schema,
        String table,
        String displayName,
        String classification,
        String warehouseLayer,
        String ownerDept,
        String owner,
        UUID domainId,
        String lifecycleStatus,
        String description,
        String governanceStatus,
        String matchStatus,
        String matchReason,
        UUID legacyDatasetId,
        String securityPolicyRefs,
        Integer columnCount,
        String syncStatus,
        String syncMessage,
        java.time.Instant lastSyncedAt,
        String metadataSource,
        String assetType,
        String assetKey,
        List<CatalogTagDto> assetTags,
        StatusAxes statusAxes,
        String consumptionEligibility,
        List<String> eligibilityReasons,
        java.time.Instant projectionUpdatedAt,
        List<ModelRef> modelRefs,
        ServingSync servingSync,
        String qualityStatus
    ) {
        public AssetSummary {
            assetTags = assetTags == null ? List.of() : List.copyOf(assetTags);
            consumptionEligibility = StringUtils.hasText(consumptionEligibility) ? consumptionEligibility : "CONDITIONAL";
            eligibilityReasons = eligibilityReasons == null ? List.of() : List.copyOf(eligibilityReasons);
            modelRefs = modelRefs == null ? List.of() : List.copyOf(modelRefs);
            servingSync = servingSync == null ? new ServingSync("NOT_APPLICABLE", 0, null, null, null) : servingSync;
            qualityStatus = StringUtils.hasText(qualityStatus) ? qualityStatus : "UNKNOWN";
        }

        public AssetSummary(
            UUID id,
            String omEntityId,
            String fqn,
            String type,
            String service,
            String database,
            String schema,
            String table,
            String displayName,
            String classification,
            String warehouseLayer,
            String ownerDept,
            String owner,
            UUID domainId,
            String lifecycleStatus,
            String description,
            String governanceStatus,
            String matchStatus,
            String matchReason,
            UUID legacyDatasetId,
            String securityPolicyRefs,
            Integer columnCount,
            String syncStatus,
            String syncMessage,
            java.time.Instant lastSyncedAt,
            String metadataSource,
            String assetType,
            String assetKey,
            List<CatalogTagDto> assetTags
        ) {
            this(
                id,
                omEntityId,
                fqn,
                type,
                service,
                database,
                schema,
                table,
                displayName,
                classification,
                warehouseLayer,
                ownerDept,
                owner,
                domainId,
                lifecycleStatus,
                description,
                governanceStatus,
                matchStatus,
                matchReason,
                legacyDatasetId,
                securityPolicyRefs,
                columnCount,
                syncStatus,
                syncMessage,
                lastSyncedAt,
                metadataSource,
                assetType,
                assetKey,
                assetTags,
                null,
                "CONDITIONAL",
                List.of("ASSET_SEMANTICS_MISSING"),
                null,
                List.of(),
                new ServingSync("NOT_APPLICABLE", 0, null, null, null),
                "UNKNOWN"
            );
        }

        public AssetSummary(
            UUID id,
            String omEntityId,
            String fqn,
            String type,
            String service,
            String database,
            String schema,
            String table,
            String displayName,
            String classification,
            String warehouseLayer,
            String ownerDept,
            String owner,
            UUID domainId,
            String lifecycleStatus,
            String description,
            String governanceStatus,
            String matchStatus,
            String matchReason,
            UUID legacyDatasetId,
            String securityPolicyRefs,
            Integer columnCount,
            String syncStatus,
            String syncMessage,
            java.time.Instant lastSyncedAt,
            String metadataSource
        ) {
            this(
                id,
                omEntityId,
                fqn,
                type,
                service,
                database,
                schema,
                table,
                displayName,
                classification,
                warehouseLayer,
                ownerDept,
                owner,
                domainId,
                lifecycleStatus,
                description,
                governanceStatus,
                matchStatus,
                matchReason,
                legacyDatasetId,
                securityPolicyRefs,
                columnCount,
                syncStatus,
                syncMessage,
                lastSyncedAt,
                metadataSource,
                "DATASET",
                null,
                List.of()
            );
        }

        public AssetSummary withAssetTags(List<CatalogTagDto> tags) {
            return new AssetSummary(
                id,
                omEntityId,
                fqn,
                type,
                service,
                database,
                schema,
                table,
                displayName,
                classification,
                warehouseLayer,
                ownerDept,
                owner,
                domainId,
                lifecycleStatus,
                description,
                governanceStatus,
                matchStatus,
                matchReason,
                legacyDatasetId,
                securityPolicyRefs,
                columnCount,
                syncStatus,
                syncMessage,
                lastSyncedAt,
                metadataSource,
                assetType,
                assetKey,
                tags,
                statusAxes,
                consumptionEligibility,
                eligibilityReasons,
                projectionUpdatedAt,
                modelRefs,
                servingSync,
                qualityStatus
            );
        }

        public AssetSummary withDeliveryStatus(AssetDeliveryStatus status) {
            AssetDeliveryStatus resolved = status == null
                ? AssetDeliveryStatus.missing("ASSET_SEMANTICS_MISSING")
                : status;
            return new AssetSummary(
                id,
                omEntityId,
                fqn,
                type,
                service,
                database,
                schema,
                table,
                displayName,
                classification,
                warehouseLayer,
                ownerDept,
                owner,
                domainId,
                lifecycleStatus,
                description,
                governanceStatus,
                matchStatus,
                matchReason,
                legacyDatasetId,
                securityPolicyRefs,
                columnCount,
                syncStatus,
                syncMessage,
                lastSyncedAt,
                metadataSource,
                assetType,
                assetKey,
                assetTags,
                resolved.statusAxes(),
                resolved.consumptionEligibility(),
                resolved.eligibilityReasons(),
                resolved.projectionUpdatedAt(),
                resolved.modelRefs(),
                resolved.servingSync(),
                resolved.qualityStatus()
            );
        }
    }

    public record ColumnSummary(
        UUID id,
        String omColumnFqn,
        String name,
        String dataType,
        String description,
        Integer ordinalPosition,
        String tagsJson,
        String profileJson
    ) {}

    public record AssetDetail(AssetSummary asset, List<ColumnSummary> columns, String rawJson, String profileJson) {}

    public record GovernanceGapAsset(
        UUID id,
        String displayName,
        String fqn,
        String assetKey,
        String grantAssetType,
        String grantAssetId,
        String lifecycleStatus,
        String governanceStatus,
        String severity,
        List<String> blockingGaps,
        List<String> warningGaps,
        String metadataSource
    ) {}

    public record GovernanceGapReport(
        List<GovernanceGapAsset> content,
        Map<String, Long> severityCounts,
        Map<String, Long> gapCounts,
        long inspected,
        long skipped,
        long totalCandidates,
        int page,
        int size,
        String metadataSource
    ) {}

    public record GovernanceUpdate(
        UUID domainId,
        String classification,
        String warehouseLayer,
        String ownerDept,
        String businessOwner,
        String lifecycleStatus,
        Boolean enabled,
        String securityPolicyRefs
    ) {}

    public record LineageNode(String id, String omEntityId, String name, String fqn, String kind) {}

    public record LineageEdge(
        UUID id,
        String fromFqn,
        String toFqn,
        String source,
        String edgeType,
        java.time.Instant lastSyncedAt
    ) {}

    public record LineageView(
        UUID assetId,
        String fqn,
        List<LineageNode> nodes,
        List<LineageEdge> edges,
        String metadataSource
    ) {}

    public record MappingIssue(String fqn, String matchStatus, String matchReason, Integer confidence) {}

    public record MappingDiagnostics(
        long assetCount,
        long extensionCount,
        long mappingCount,
        long matchedCount,
        long unmatchedCount,
        long manualReviewCount,
        List<MappingIssue> issues
    ) {}
}
