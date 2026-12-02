package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.security.policy.PersonnelLevel;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter.AssetRelationship;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter.OwnerAsset;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter.OwnerQueryFilter;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService.AssetPage;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService.AssetQuery;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService.AssetSummary;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetSemanticsContract.StatusAxes;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetStatusViewService.ModelRef;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetStatusViewService.ServingSync;
import com.yuzhi.dts.platform.service.catalog.dto.AssetRef;
import com.yuzhi.dts.platform.service.catalog.dto.CatalogTagDto;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.lang.reflect.Array;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Read-only, SQL-pushed-down aggregation of the current enterprise warehouse asset owners. */
@Service
public class CatalogUnifiedAssetDirectoryService {

    private static final Logger LOG = LoggerFactory.getLogger(CatalogUnifiedAssetDirectoryService.class);

    static final int MAX_DEEP_PAGE_WINDOW = 20_000;
    private static final int MAX_PAGE_SIZE = 200;
    private static final Duration ROOT_DEPT_CACHE_TTL = Duration.ofMinutes(5);
    private static final Set<CatalogAssetType> SUPPORTED_TYPES = Set.copyOf(
        EnumSet.of(
            CatalogAssetType.DATASET,
            CatalogAssetType.SEMANTIC_MODEL,
            CatalogAssetType.GOV_INDICATOR,
            CatalogAssetType.BI_DATASET,
            CatalogAssetType.SCREEN,
            CatalogAssetType.DATA_PRODUCT,
            CatalogAssetType.API_SERVICE
        )
    );
    private static final Comparator<UnifiedAssetSummary> UNIFIED_ASSET_COMPARATOR =
        Comparator.comparing(UnifiedAssetSummary::updatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(UnifiedAssetSummary::displayName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
            .thenComparing(UnifiedAssetSummary::catalogIdentity);

    private final CatalogAssetPortalService datasetService;
    private final CatalogAssetDirectoryReadAdapter readAdapter;
    private final CatalogAssetTagService tagService;
    private final CatalogAssetDirectoryVisibilityPolicy visibilityPolicy;
    @Nullable
    private final AccessChecker accessChecker;
    @Nullable
    private final OrganizationVisibilityService organizationVisibilityService;
    @Nullable
    private final AdminDirectoryGateway adminDirectoryGateway;
    private final AtomicReference<RootDeptCache> rootDeptCacheRef = new AtomicReference<>();

    public CatalogUnifiedAssetDirectoryService(
        CatalogAssetPortalService datasetService,
        CatalogAssetDirectoryReadAdapter readAdapter,
        CatalogAssetTagService tagService,
        CatalogAssetDirectoryVisibilityPolicy visibilityPolicy
    ) {
        this(datasetService, readAdapter, tagService, visibilityPolicy, null, null, null);
    }

    @Autowired
    public CatalogUnifiedAssetDirectoryService(
        CatalogAssetPortalService datasetService,
        CatalogAssetDirectoryReadAdapter readAdapter,
        CatalogAssetTagService tagService,
        CatalogAssetDirectoryVisibilityPolicy visibilityPolicy,
        @Nullable AccessChecker accessChecker,
        @Nullable OrganizationVisibilityService organizationVisibilityService,
        @Nullable AdminDirectoryGateway adminDirectoryGateway
    ) {
        this.datasetService = datasetService;
        this.readAdapter = readAdapter;
        this.tagService = tagService;
        this.visibilityPolicy = visibilityPolicy;
        this.accessChecker = accessChecker;
        this.organizationVisibilityService = organizationVisibilityService;
        this.adminDirectoryGateway = adminDirectoryGateway;
    }

    public UnifiedAssetPage list(AssetQuery query, String requestedFamily, String activeDept) {
        AssetQuery safeQuery = query == null ? AssetQuery.unscoped() : query;
        validatePage(safeQuery.page(), safeQuery.size());
        List<UUID> normalizedTagIds = normalizeTagIds(safeQuery.tagIds());
        Set<CatalogAssetType> requestedTypes = requestedTypes(requestedFamily);
        boolean includeDatasets = requestedTypes.contains(CatalogAssetType.DATASET);
        Set<CatalogAssetType> ownerTypes = EnumSet.copyOf(requestedTypes);
        ownerTypes.remove(CatalogAssetType.DATASET);

        if (hasDatasetOnlyFilter(safeQuery) || hasOwnerIncompatibleOperationalFilter(safeQuery)) {
            ownerTypes.clear();
        }

        if (!includeDatasets && ownerTypes.isEmpty()) {
            return emptyPage(0L, safeQuery.page(), safeQuery.size());
        }
        if (includeDatasets && ownerTypes.isEmpty()) {
            return listSingleFamilyDatasets(safeQuery, normalizedTagIds, activeDept);
        }
        if (!includeDatasets && ownerTypes.size() == 1) {
            CatalogAssetType singleOwnerFamily = ownerTypes.iterator().next();
            return listSingleFamilyOwner(singleOwnerFamily, safeQuery, normalizedTagIds, activeDept);
        }
        return listMultiFamily(includeDatasets, ownerTypes, safeQuery, normalizedTagIds, activeDept);
    }

    private UnifiedAssetPage listSingleFamilyDatasets(
        AssetQuery query,
        List<UUID> normalizedTagIds,
        String activeDept
    ) {
        AssetQuery effectiveQuery = datasetQuery(query, normalizedTagIds, query.page(), query.size());
        AssetPage page = datasetService.listAssets(effectiveQuery, activeDept);
        if (page == null || page.content() == null || page.content().isEmpty()) {
            long total = page == null ? 0L : Math.max(0L, page.total());
            return emptyPage(total, query.page(), query.size());
        }
        List<UnifiedAssetSummary> mapped = page.content().stream().map(this::fromDataset).toList();
        List<UnifiedAssetSummary> hydrated = hydrate(mapped);
        return new UnifiedAssetPage(
            hydrated,
            Math.max(0L, page.total()),
            query.page(),
            query.size(),
            hydrated.size(),
            "dts-owner-aggregation"
        );
    }

    private UnifiedAssetPage listSingleFamilyOwner(
        CatalogAssetType family,
        AssetQuery query,
        List<UUID> normalizedTagIds,
        String activeDept
    ) {
        VisibilityPushdown visibility = resolveVisibilityPushdown(activeDept);
        OwnerQueryFilter filter = buildOwnerFilter(family, query, normalizedTagIds, visibility);
        if (filter == null) {
            return emptyPage(0L, query.page(), query.size());
        }
        long total = Math.max(0L, readAdapter.count(family, filter));
        long offset = (long) query.page() * query.size();
        if (total == 0L || offset >= total) {
            return emptyPage(total, query.page(), query.size());
        }
        List<OwnerAsset> rawPage = readAdapter.loadPage(family, filter, offset, query.size());
        List<OwnerAsset> safeRows = rawPage == null ? List.of() : rawPage;
        List<UnifiedAssetSummary> visiblePage = filterOwnerCandidates(safeRows, query, filter, activeDept);
        int rejected = safeRows.size() - visiblePage.size();
        long effectiveTotal = rejected == 0 ? total : Math.max(visiblePage.size(), total - rejected);
        List<UnifiedAssetSummary> hydrated = hydrate(visiblePage);
        return new UnifiedAssetPage(
            hydrated,
            effectiveTotal,
            query.page(),
            query.size(),
            hydrated.size(),
            "dts-owner-aggregation"
        );
    }

    private UnifiedAssetPage listMultiFamily(
        boolean includeDatasets,
        Set<CatalogAssetType> ownerTypes,
        AssetQuery query,
        List<UUID> normalizedTagIds,
        String activeDept
    ) {
        long offset = (long) query.page() * query.size();
        long windowEnd = offset + query.size();
        if (windowEnd > MAX_DEEP_PAGE_WINDOW) {
            throw new ResponseStatusException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "跨资产家族深度翻页超出窗口上限（" + MAX_DEEP_PAGE_WINDOW + "），请缩小筛选条件或选择具体的资产家族"
            );
        }
        int perFamilyLimit = (int) windowEnd;
        VisibilityPushdown visibility = resolveVisibilityPushdown(activeDept);

        List<FamilyPlan> ownerPlans = new ArrayList<>(ownerTypes.size());
        long ownerTotal = 0L;
        for (CatalogAssetType family : ownerTypes) {
            OwnerQueryFilter filter = buildOwnerFilter(family, query, normalizedTagIds, visibility);
            if (filter == null) {
                continue;
            }
            long familyCount = Math.max(0L, readAdapter.count(family, filter));
            if (familyCount > 0L) {
                ownerPlans.add(new FamilyPlan(family, filter, familyCount));
                ownerTotal += familyCount;
            }
        }

        DatasetWindow datasetWindow = includeDatasets
            ? loadDatasetWindow(query, normalizedTagIds, activeDept, perFamilyLimit)
            : DatasetWindow.empty();
        long datasetTotal = datasetWindow.total();
        long initialTotal = datasetTotal + ownerTotal;
        if (initialTotal == 0L || offset >= initialTotal) {
            return emptyPage(initialTotal, query.page(), query.size());
        }

        List<List<UnifiedAssetSummary>> familyLists = new ArrayList<>(ownerPlans.size() + 1);
        if (!datasetWindow.items().isEmpty()) {
            familyLists.add(datasetWindow.items());
        }

        long effectiveOwnerTotal = 0L;
        for (FamilyPlan plan : ownerPlans) {
            List<OwnerAsset> rawRows = readAdapter.loadPage(plan.family(), plan.filter(), perFamilyLimit);
            List<OwnerAsset> safeRows = rawRows == null ? List.of() : rawRows;
            List<UnifiedAssetSummary> accepted = filterOwnerCandidates(safeRows, query, plan.filter(), activeDept);
            int rejected = safeRows.size() - accepted.size();
            long effectiveFamilyTotal = rejected == 0
                ? plan.count()
                : Math.max(accepted.size(), plan.count() - rejected);
            effectiveOwnerTotal += effectiveFamilyTotal;
            if (!accepted.isEmpty()) {
                familyLists.add(accepted);
            }
        }

        long effectiveTotal = datasetTotal + effectiveOwnerTotal;
        if (effectiveTotal == 0L || offset >= effectiveTotal) {
            return emptyPage(effectiveTotal, query.page(), query.size());
        }
        List<UnifiedAssetSummary> pageSlice = kWayMergeSlice(familyLists, (int) offset, query.size());
        List<UnifiedAssetSummary> hydrated = hydrate(pageSlice);
        return new UnifiedAssetPage(
            hydrated,
            effectiveTotal,
            query.page(),
            query.size(),
            hydrated.size(),
            "dts-owner-aggregation"
        );
    }

    private DatasetWindow loadDatasetWindow(
        AssetQuery query,
        List<UUID> normalizedTagIds,
        String activeDept,
        int maxRows
    ) {
        if (maxRows <= 0) {
            return DatasetWindow.empty();
        }
        int batchSize = Math.min(maxRows, MAX_PAGE_SIZE);
        int maxScanPages = Math.max(10, (maxRows / batchSize) + 10);
        Map<String, UnifiedAssetSummary> collected = new LinkedHashMap<>();
        long reportedTotal = 0L;
        for (int scanPage = 0; scanPage < maxScanPages && collected.size() < maxRows; scanPage++) {
            AssetPage page = datasetService.listAssets(
                datasetQuery(query, normalizedTagIds, scanPage, batchSize),
                activeDept
            );
            if (page == null) {
                break;
            }
            if (scanPage == 0) {
                reportedTotal = Math.max(0L, page.total());
            }
            List<AssetSummary> content = page.content();
            if (content == null || content.isEmpty() || page.returned() == 0) {
                break;
            }
            int addedThisPage = 0;
            for (AssetSummary asset : content) {
                if (collected.size() >= maxRows) {
                    break;
                }
                UnifiedAssetSummary mapped = fromDataset(asset);
                if (collected.putIfAbsent(mapped.catalogIdentity(), mapped) == null) {
                    addedThisPage++;
                }
            }
            if (addedThisPage == 0) {
                break;
            }
            if (collected.size() >= maxRows) {
                break;
            }
            if ((long) (scanPage + 1) * batchSize >= reportedTotal && collected.size() >= reportedTotal) {
                break;
            }
        }
        List<UnifiedAssetSummary> items = List.copyOf(collected.values());
        return new DatasetWindow(items, Math.max(reportedTotal, items.size()));
    }

    private List<UnifiedAssetSummary> kWayMergeSlice(
        List<List<UnifiedAssetSummary>> familyLists,
        int offset,
        int size
    ) {
        int windowEnd = offset + size;
        PriorityQueue<MergeCursor> heap = new PriorityQueue<>(
            Comparator.comparing(MergeCursor::current, UNIFIED_ASSET_COMPARATOR)
        );
        for (List<UnifiedAssetSummary> familyList : familyLists) {
            if (familyList != null && !familyList.isEmpty()) {
                List<UnifiedAssetSummary> sorted = new ArrayList<>(familyList);
                sorted.sort(UNIFIED_ASSET_COMPARATOR);
                heap.offer(new MergeCursor(sorted, 0));
            }
        }
        List<UnifiedAssetSummary> pageSlice = new ArrayList<>(size);
        int seen = 0;
        while (!heap.isEmpty() && seen < windowEnd) {
            MergeCursor cursor = heap.poll();
            if (seen >= offset) {
                pageSlice.add(cursor.current());
            }
            seen++;
            int nextIndex = cursor.index() + 1;
            if (nextIndex < cursor.items().size()) {
                heap.offer(new MergeCursor(cursor.items(), nextIndex));
            }
        }
        return pageSlice;
    }

    @Nullable
    private OwnerQueryFilter buildOwnerFilter(
        CatalogAssetType family,
        AssetQuery query,
        List<UUID> normalizedTagIds,
        VisibilityPushdown visibility
    ) {
        OwnerQueryFilter baseFilter = new OwnerQueryFilter(
            query.keyword(),
            query.domainId(),
            query.domainUnassigned(),
            query.classification(),
            query.unclassified(),
            query.warehouseLayer(),
            query.ownerDept(),
            query.governanceStatus(),
            query.qualityStatus(),
            visibility.restricted(),
            visibility.departmentPrivileged(),
            visibility.disallowedClassifications(),
            visibility.activeDept(),
            visibility.rootDepts(),
            null,
            List.of()
        );
        if (isFamilyImpossible(family, baseFilter)) {
            return null;
        }
        if (normalizedTagIds.isEmpty()) {
            return baseFilter;
        }
        Optional<Set<String>> taggedKeys = readAdapter.findTaggedAssetKeys(family, normalizedTagIds);
        if (taggedKeys != null && taggedKeys.isPresent()) {
            Set<String> resolved = taggedKeys.orElseThrow();
            if (resolved.isEmpty()) {
                return null;
            }
            return baseFilter.withTagFilter(resolved, normalizedTagIds);
        }
        return baseFilter.withTagFilter(null, normalizedTagIds);
    }

    private boolean isFamilyImpossible(CatalogAssetType family, OwnerQueryFilter filter) {
        if (filter.visibilityRestricted() && !filter.departmentPrivileged()) {
            return true;
        }
        boolean hasClassification = family != CatalogAssetType.SEMANTIC_MODEL && family != CatalogAssetType.BI_DATASET;
        boolean hasDomain = family == CatalogAssetType.SEMANTIC_MODEL || family == CatalogAssetType.GOV_INDICATOR;
        boolean hasWarehouseLayer = family == CatalogAssetType.SEMANTIC_MODEL || family == CatalogAssetType.GOV_INDICATOR;
        boolean hasOwnerDept = family != CatalogAssetType.SEMANTIC_MODEL && family != CatalogAssetType.API_SERVICE;

        if (filter.visibilityRestricted() && !hasClassification) {
            return true;
        }
        if (filter.domainId() != null && (filter.domainUnassigned() || !hasDomain)) {
            return true;
        }
        if (Boolean.TRUE.equals(filter.unclassified()) && (filter.classification() != null || filter.visibilityRestricted())) {
            return true;
        }
        if (filter.classification() != null && !hasClassification) {
            return true;
        }
        if (filter.warehouseLayer() != null && !hasWarehouseLayer) {
            return true;
        }
        if (filter.ownerDept() != null && !hasOwnerDept) {
            return true;
        }
        if (filter.governanceStatus() != null) {
            String expectedGov = filter.governanceStatus().toUpperCase(Locale.ROOT);
            if (!"GOVERNED".equals(expectedGov) && !"INCOMPLETE".equals(expectedGov)) {
                return true;
            }
            if (family == CatalogAssetType.SCREEN && !"GOVERNED".equals(expectedGov)) {
                return true;
            }
        }
        if (filter.qualityStatus() != null) {
            String expectedQuality = filter.qualityStatus().toUpperCase(Locale.ROOT);
            if (family == CatalogAssetType.GOV_INDICATOR) {
                if (
                    !"PASSED".equals(expectedQuality) &&
                    !"FAILED".equals(expectedQuality) &&
                    !"UNKNOWN".equals(expectedQuality)
                ) {
                    return true;
                }
            } else if (!"UNKNOWN".equals(expectedQuality)) {
                return true;
            }
        }
        return false;
    }

    private List<UnifiedAssetSummary> filterOwnerCandidates(
        List<OwnerAsset> rawRows,
        AssetQuery query,
        OwnerQueryFilter filter,
        String activeDept
    ) {
        if (rawRows == null || rawRows.isEmpty()) {
            return List.of();
        }
        Set<String> expectedTagKeys = filter.tagAssetKeys();
        List<UnifiedAssetSummary> accepted = new ArrayList<>(rawRows.size());
        for (OwnerAsset asset : rawRows) {
            if (asset == null) {
                continue;
            }
            if (!visibilityPolicy.canRead(asset, activeDept)) {
                continue;
            }
            if (!matchesOwnerFilters(asset, query)) {
                continue;
            }
            if (expectedTagKeys != null && !expectedTagKeys.contains(asset.assetKey())) {
                continue;
            }
            accepted.add(fromOwner(asset));
        }
        return accepted;
    }

    private VisibilityPushdown resolveVisibilityPushdown(String activeDept) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            // Unauthenticated unit test context with mocked visibilityPolicy:
            // keep SQL unrestricted and enforce visibilityPolicy.canRead in memory.
            return VisibilityPushdown.unrestricted();
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES)) {
            return VisibilityPushdown.unrestricted();
        }
        boolean departmentPrivileged = SecurityUtils.hasCurrentUserAnyOfAuthorities(
            AuthoritiesConstants.DEPARTMENT_PRIVILEGED_ROLES
        );
        if (!departmentPrivileged) {
            return VisibilityPushdown.denyAll();
        }
        Set<String> disallowedClassifications = resolveDisallowedClassificationTokens(authentication);
        Set<String> rootDepts = resolveRootDepartmentKeys();
        return new VisibilityPushdown(true, true, disallowedClassifications, activeDept, rootDepts);
    }

    private Set<String> resolveDisallowedClassificationTokens(Authentication authentication) {
        int maxAllowedRank = resolveMaxAllowedDataRank(authentication);
        LinkedHashSet<String> disallowed = new LinkedHashSet<>();
        for (DataLevel level : DataLevel.values()) {
            if (level.rank() > maxAllowedRank) {
                for (String token : level.tokens()) {
                    if (StringUtils.hasText(token)) {
                        disallowed.add(token.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_'));
                    }
                }
            }
        }
        return Set.copyOf(disallowed);
    }

    private int resolveMaxAllowedDataRank(Authentication authentication) {
        if (accessChecker != null) {
            List<DataLevel> allowed = accessChecker.resolveAllowedDataLevels();
            if (allowed != null && !allowed.isEmpty()) {
                return allowed.stream().mapToInt(DataLevel::rank).max().orElse(-1);
            }
        }
        PersonnelLevel personnel = extractPersonnelLevel(authentication);
        if (personnel != null) {
            return personnel.rank();
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities("ROLE_CONFIDENTIAL", "ROLE_TOP_SECRET")) {
            return DataLevel.DATA_CONFIDENTIAL.rank();
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities("ROLE_SECRET")) {
            return DataLevel.DATA_SECRET.rank();
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities("ROLE_INTERNAL")) {
            return DataLevel.DATA_INTERNAL.rank();
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities("ROLE_PUBLIC")) {
            return DataLevel.DATA_PUBLIC.rank();
        }
        return DataLevel.DATA_INTERNAL.rank();
    }

    @Nullable
    private PersonnelLevel extractPersonnelLevel(Authentication authentication) {
        try {
            if (authentication instanceof JwtAuthenticationToken token) {
                Map<String, Object> claims = token.getToken().getClaims();
                String value = firstClaimText(
                    claims.get("personnel_level"),
                    claims.get("person_security_level"),
                    claims.get("person_ssecurity_level")
                );
                if (value != null) {
                    return PersonnelLevel.normalize(value);
                }
            } else if (authentication.getPrincipal() instanceof OAuth2AuthenticatedPrincipal principal) {
                String value = firstClaimText(
                    principal.getAttribute("personnel_level"),
                    principal.getAttribute("person_security_level"),
                    principal.getAttribute("person_ssecurity_level")
                );
                if (value != null) {
                    return PersonnelLevel.normalize(value);
                }
            }
        } catch (RuntimeException ignored) {
            // Fall through to role-based clearance resolution.
        }
        return null;
    }

    @Nullable
    private String firstClaimText(Object... candidates) {
        for (Object raw : candidates) {
            Object flattened = flattenClaimValue(raw);
            if (flattened != null) {
                String text = flattened.toString();
                if (StringUtils.hasText(text)) {
                    return text.trim();
                }
            }
        }
        return null;
    }

    @Nullable
    private Object flattenClaimValue(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Collection<?> collection) {
            return collection.stream().filter(Objects::nonNull).findFirst().orElse(null);
        }
        if (raw.getClass().isArray()) {
            int len = Array.getLength(raw);
            for (int i = 0; i < len; i++) {
                Object element = Array.get(raw, i);
                if (element != null) {
                    return element;
                }
            }
            return null;
        }
        return raw;
    }

    private Set<String> resolveRootDepartmentKeys() {
        if (adminDirectoryGateway == null && organizationVisibilityService == null) {
            return Set.of();
        }
        Instant now = Instant.now();
        RootDeptCache cached = rootDeptCacheRef.get();
        if (cached != null && !now.isAfter(cached.expiresAt())) {
            return cached.rootKeys();
        }
        Set<String> keys = new HashSet<>();
        if (adminDirectoryGateway != null) {
            try {
                collectRootKeys(adminDirectoryGateway.fetchOrgTreeReadOnly(), keys);
            } catch (RuntimeException ex) {
                LOG.debug("Failed to load org tree for directory visibility pushdown: {}", ex.getMessage());
            }
        }
        if (organizationVisibilityService != null) {
            try {
                organizationVisibilityService.resolveDefaultRootDept().ifPresent(keys::add);
            } catch (RuntimeException ex) {
                LOG.debug("Failed to resolve default root department: {}", ex.getMessage());
            }
        }
        Set<String> immutableKeys = Set.copyOf(keys);
        rootDeptCacheRef.set(new RootDeptCache(immutableKeys, now.plus(ROOT_DEPT_CACHE_TTL)));
        return immutableKeys;
    }

    private void collectRootKeys(List<OrgNode> nodes, Set<String> sink) {
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        List<OrgNode> flattened = new ArrayList<>();
        flattenOrganizations(nodes, flattened);
        for (OrgNode node : flattened) {
            boolean isRoot = Boolean.TRUE.equals(node.getIsRoot()) || node.getParentId() == null;
            if (!isRoot) {
                continue;
            }
            if (StringUtils.hasText(node.getDeptCode())) {
                sink.add(node.getDeptCode().trim());
            }
            if (node.getId() != null) {
                String id = node.getId().toString().trim();
                if (!id.isEmpty()) {
                    sink.add(id);
                }
            }
            if (StringUtils.hasText(node.getName())) {
                String legacyName = node.getName().trim();
                long matches = flattened
                    .stream()
                    .filter(candidate ->
                        (candidate.getName() != null && legacyName.equals(candidate.getName().trim())) ||
                        (candidate.getDeptCode() != null && legacyName.equals(candidate.getDeptCode().trim())) ||
                        (candidate.getId() != null && legacyName.equals(candidate.getId().toString()))
                    )
                    .map(candidate -> candidate.getId() == null ? candidate.getDeptCode() : candidate.getId().toString())
                    .distinct()
                    .count();
                if (matches == 1L) {
                    sink.add(legacyName);
                }
            }
        }
    }

    private void flattenOrganizations(List<OrgNode> nodes, List<OrgNode> sink) {
        if (nodes == null) {
            return;
        }
        for (OrgNode node : nodes) {
            if (node == null) {
                continue;
            }
            sink.add(node);
            flattenOrganizations(node.getChildren(), sink);
        }
    }

    private AssetQuery datasetQuery(AssetQuery query, List<UUID> tagIds, int page, int size) {
        return new AssetQuery(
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
            tagIds,
            page,
            size,
            query.unclassified(),
            query.stale(),
            query.eligibility(),
            query.servingStatus(),
            query.qualityStatus()
        );
    }

    private List<UUID> normalizeTagIds(List<UUID> tagIds) {
        if (tagIds == null || tagIds.isEmpty()) {
            return List.of();
        }
        if (tagIds.stream().anyMatch(Objects::isNull)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签不能为空");
        }
        Set<UUID> unique = new LinkedHashSet<>(tagIds);
        if (unique.size() > CatalogAssetTagService.MAX_SEARCH_TAG_IDS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "精确标签筛选最多支持 50 个不同标签");
        }
        return List.copyOf(unique);
    }

    private boolean matchesOwnerFilters(OwnerAsset asset, AssetQuery query) {
        if (hasDatasetOnlyFilter(query) || hasOwnerIncompatibleOperationalFilter(query)) {
            return false;
        }
        if (!matchesKeyword(asset, query.keyword())) {
            return false;
        }
        if (query.domainId() != null && !query.domainId().equals(asset.domainId())) {
            return false;
        }
        if (query.domainUnassigned() && asset.domainId() != null) {
            return false;
        }
        if (Boolean.TRUE.equals(query.unclassified()) && StringUtils.hasText(asset.classification())) {
            return false;
        }
        return matches(query.classification(), asset.classification()) &&
        matches(query.warehouseLayer(), asset.warehouseLayer()) &&
        matches(query.ownerDept(), asset.ownerDept()) &&
        matches(query.governanceStatus(), asset.governanceStatus()) &&
        matches(query.qualityStatus(), asset.qualityStatus());
    }

    private boolean hasDatasetOnlyFilter(AssetQuery query) {
        return StringUtils.hasText(query.type()) ||
        StringUtils.hasText(query.database()) ||
        StringUtils.hasText(query.schema()) ||
        StringUtils.hasText(query.syncStatus()) ||
        StringUtils.hasText(query.matchStatus()) ||
        Boolean.TRUE.equals(query.stale());
    }

    private boolean hasOwnerIncompatibleOperationalFilter(AssetQuery query) {
        return !matches(query.eligibility(), "CONDITIONAL") || !matches(query.servingStatus(), "NOT_APPLICABLE");
    }

    private boolean matchesKeyword(OwnerAsset asset, String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return true;
        }
        String needle = keyword.trim().toLowerCase(Locale.ROOT);
        return Stream.of(
            asset.displayName(),
            asset.description(),
            asset.assetKey(),
            asset.subtype(),
            asset.service()
        )
            .filter(StringUtils::hasText)
            .map(value -> value.toLowerCase(Locale.ROOT))
            .anyMatch(value -> value.contains(needle));
    }

    private boolean matches(String expected, String actual) {
        return !StringUtils.hasText(expected) ||
        (StringUtils.hasText(actual) && expected.trim().equalsIgnoreCase(actual.trim()));
    }

    private List<UnifiedAssetSummary> hydrate(List<UnifiedAssetSummary> pageItems) {
        if (pageItems.isEmpty()) {
            return List.of();
        }
        List<AssetRef> refs = pageItems.stream().map(this::ref).toList();
        Map<AssetRef, List<CatalogTagDto>> tags = tagService.listAssetTags(refs);
        Map<AssetRef, List<AssetRelationship>> relationships = readAdapter.loadRelationships(refs);
        Map<AssetRef, List<CatalogTagDto>> safeTags = tags == null ? Map.of() : tags;
        Map<AssetRef, List<AssetRelationship>> safeRelationships = relationships == null ? Map.of() : relationships;
        return pageItems
            .stream()
            .map(item -> item.withHydration(
                safeTags.getOrDefault(ref(item), List.of()),
                safeRelationships.getOrDefault(ref(item), List.of())
            ))
            .toList();
    }

    private UnifiedAssetPage emptyPage(long total, int page, int size) {
        return new UnifiedAssetPage(List.of(), Math.max(0L, total), page, size, 0, "dts-owner-aggregation");
    }

    private UnifiedAssetSummary fromDataset(AssetSummary asset) {
        CatalogAssetType type = CatalogAssetType.DATASET;
        String assetKey = StringUtils.hasText(asset.assetKey()) ? asset.assetKey() : asset.fqn();
        return new UnifiedAssetSummary(
            asset.id(),
            type,
            assetKey,
            identity(type, assetKey),
            type.name(),
            null,
            asset.displayName(),
            asset.description(),
            asset.type(),
            asset.service(),
            asset.database(),
            asset.schema(),
            asset.table(),
            asset.domainId(),
            asset.classification(),
            asset.warehouseLayer(),
            asset.owner(),
            asset.ownerDept(),
            asset.lifecycleStatus(),
            asset.governanceStatus(),
            asset.statusAxes(),
            asset.consumptionEligibility(),
            asset.eligibilityReasons(),
            asset.modelRefs(),
            asset.servingSync(),
            asset.qualityStatus(),
            firstInstant(asset.projectionUpdatedAt(), asset.lastSyncedAt()),
            asset.assetTags(),
            List.of(),
            "/catalog/datasets/" + asset.id()
        );
    }

    private UnifiedAssetSummary fromOwner(OwnerAsset asset) {
        return new UnifiedAssetSummary(
            asset.resourceId(),
            asset.assetType(),
            asset.assetKey(),
            identity(asset.assetType(), asset.assetKey()),
            asset.assetType().name(),
            asset.subtype(),
            asset.displayName(),
            asset.description(),
            null,
            asset.service(),
            null,
            null,
            null,
            asset.domainId(),
            asset.classification(),
            asset.warehouseLayer(),
            asset.owner(),
            asset.ownerDept(),
            asset.lifecycleStatus(),
            asset.governanceStatus(),
            null,
            "CONDITIONAL",
            List.of("OWNER_FACT_ONLY"),
            List.of(),
            new ServingSync("NOT_APPLICABLE", 0, null, null, asset.updatedAt()),
            StringUtils.hasText(asset.qualityStatus()) ? asset.qualityStatus() : "UNKNOWN",
            asset.updatedAt(),
            List.of(),
            List.of(),
            asset.detailRoute()
        );
    }

    private Set<CatalogAssetType> requestedTypes(String requestedFamily) {
        if (!StringUtils.hasText(requestedFamily) || "ALL".equalsIgnoreCase(requestedFamily.trim())) {
            return EnumSet.copyOf(SUPPORTED_TYPES);
        }
        CatalogAssetType type;
        try {
            type = CatalogAssetType.from(requestedFamily);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的资产家族：" + requestedFamily);
        }
        if (!SUPPORTED_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "本目录暂不支持该资产家族：" + type.name());
        }
        return EnumSet.of(type);
    }

    private void validatePage(int page, int size) {
        if (page < 0 || page > 100_000 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分页参数无效：page >= 0，size 为 1 到 200");
        }
    }

    private AssetRef ref(UnifiedAssetSummary asset) {
        return new AssetRef(asset.assetType().name(), asset.assetKey());
    }

    private String identity(CatalogAssetType type, String assetKey) {
        return type.name() + "\u0000" + assetKey;
    }

    private Instant firstInstant(Instant... values) {
        for (Instant value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private record FamilyPlan(CatalogAssetType family, OwnerQueryFilter filter, long count) {}

    private record DatasetWindow(List<UnifiedAssetSummary> items, long total) {
        static DatasetWindow empty() {
            return new DatasetWindow(List.of(), 0L);
        }
    }

    private record MergeCursor(List<UnifiedAssetSummary> items, int index) {
        UnifiedAssetSummary current() {
            return items.get(index);
        }
    }

    private record VisibilityPushdown(
        boolean restricted,
        boolean departmentPrivileged,
        Set<String> disallowedClassifications,
        String activeDept,
        Set<String> rootDepts
    ) {
        static VisibilityPushdown unrestricted() {
            return new VisibilityPushdown(false, false, Set.of(), null, Set.of());
        }

        static VisibilityPushdown denyAll() {
            return new VisibilityPushdown(true, false, Set.of(), null, Set.of());
        }
    }

    private record RootDeptCache(Set<String> rootKeys, Instant expiresAt) {}

    public record UnifiedAssetPage(
        List<UnifiedAssetSummary> content,
        long total,
        int page,
        int size,
        int returned,
        String metadataSource
    ) {}

    public record UnifiedAssetSummary(
        UUID id,
        CatalogAssetType assetType,
        String assetKey,
        String catalogIdentity,
        String assetFamily,
        String subtype,
        String displayName,
        String description,
        String type,
        String service,
        String database,
        String schema,
        String table,
        UUID domainId,
        String classification,
        String warehouseLayer,
        String owner,
        String ownerDept,
        String lifecycleStatus,
        String governanceStatus,
        StatusAxes statusAxes,
        String consumptionEligibility,
        List<String> eligibilityReasons,
        List<ModelRef> modelRefs,
        ServingSync servingSync,
        String qualityStatus,
        Instant updatedAt,
        List<CatalogTagDto> assetTags,
        List<AssetRelationship> relationships,
        String detailRoute
    ) {
        public UnifiedAssetSummary {
            eligibilityReasons = eligibilityReasons == null ? List.of() : List.copyOf(eligibilityReasons);
            modelRefs = modelRefs == null ? List.of() : List.copyOf(modelRefs);
            assetTags = assetTags == null ? List.of() : List.copyOf(assetTags);
            relationships = relationships == null ? List.of() : List.copyOf(relationships);
            qualityStatus = StringUtils.hasText(qualityStatus) ? qualityStatus : "UNKNOWN";
        }

        UnifiedAssetSummary withHydration(List<CatalogTagDto> tags, List<AssetRelationship> relatedAssets) {
            return new UnifiedAssetSummary(
                id,
                assetType,
                assetKey,
                catalogIdentity,
                assetFamily,
                subtype,
                displayName,
                description,
                type,
                service,
                database,
                schema,
                table,
                domainId,
                classification,
                warehouseLayer,
                owner,
                ownerDept,
                lifecycleStatus,
                governanceStatus,
                statusAxes,
                consumptionEligibility,
                eligibilityReasons,
                modelRefs,
                servingSync,
                qualityStatus,
                updatedAt,
                tags,
                relatedAssets,
                detailRoute
            );
        }
    }
}
