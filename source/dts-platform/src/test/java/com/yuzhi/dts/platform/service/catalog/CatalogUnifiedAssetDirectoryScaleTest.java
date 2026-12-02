package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter.OwnerAsset;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter.OwnerQueryFilter;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService.AssetPage;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService.AssetQuery;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService.AssetSummary;
import com.yuzhi.dts.platform.service.catalog.CatalogUnifiedAssetDirectoryService.UnifiedAssetPage;
import com.yuzhi.dts.platform.service.catalog.CatalogUnifiedAssetDirectoryService.UnifiedAssetSummary;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class CatalogUnifiedAssetDirectoryScaleTest {

    private CatalogAssetPortalService datasetService;
    private CatalogAssetDirectoryReadAdapter readAdapter;
    private CatalogAssetTagService tagService;
    private CatalogAssetDirectoryVisibilityPolicy visibilityPolicy;
    private AccessChecker accessChecker;
    private OrganizationVisibilityService organizationVisibilityService;
    private AdminDirectoryGateway adminDirectoryGateway;
    private CatalogUnifiedAssetDirectoryService service;

    @BeforeEach
    void setUp() {
        datasetService = mock(CatalogAssetPortalService.class);
        readAdapter = mock(CatalogAssetDirectoryReadAdapter.class);
        tagService = mock(CatalogAssetTagService.class);
        visibilityPolicy = mock(CatalogAssetDirectoryVisibilityPolicy.class);
        accessChecker = mock(AccessChecker.class);
        organizationVisibilityService = mock(OrganizationVisibilityService.class);
        adminDirectoryGateway = mock(AdminDirectoryGateway.class);
        service = new CatalogUnifiedAssetDirectoryService(
            datasetService,
            readAdapter,
            tagService,
            visibilityPolicy,
            accessChecker,
            organizationVisibilityService,
            adminDirectoryGateway
        );
        when(visibilityPolicy.canRead(any(), any())).thenReturn(true);
        when(tagService.listAssetTags(anyList())).thenReturn(Map.of());
        when(readAdapter.loadRelationships(anyList())).thenReturn(Map.of());
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void allFamilyQueryOverSixThousandAssetsReturnsAccurateTotalAndHydratesOnlyPageWithout422() {
        Instant base = Instant.parse("2026-10-01T00:00:00Z");
        List<AssetSummary> topDatasets = IntStream
            .range(0, 20)
            .mapToObj(i -> dataset("dataset-" + i, base.plusSeconds(1_000 - i)))
            .toList();
        when(datasetService.listAssets(any(), any()))
            .thenReturn(new AssetPage(topDatasets, 2_500L, 0, 20, 20, "dts-catalog"));

        List<OwnerAsset> topModels = IntStream
            .range(0, 20)
            .mapToObj(i -> owner(CatalogAssetType.SEMANTIC_MODEL, "model-" + i, base.plusSeconds(900 - i)))
            .toList();
        List<OwnerAsset> topIndicators = IntStream
            .range(0, 20)
            .mapToObj(i -> owner(CatalogAssetType.GOV_INDICATOR, "indicator-" + i, base.plusSeconds(800 - i)))
            .toList();
        List<OwnerAsset> topApis = IntStream
            .range(0, 20)
            .mapToObj(i -> owner(CatalogAssetType.API_SERVICE, "api-" + i, base.plusSeconds(2_000 - i)))
            .toList();

        when(readAdapter.count(eq(CatalogAssetType.SEMANTIC_MODEL), any())).thenReturn(4_200L);
        when(readAdapter.count(eq(CatalogAssetType.GOV_INDICATOR), any())).thenReturn(800L);
        when(readAdapter.count(eq(CatalogAssetType.API_SERVICE), any())).thenReturn(500L);
        when(readAdapter.loadPage(eq(CatalogAssetType.SEMANTIC_MODEL), any(), eq(20))).thenReturn(topModels);
        when(readAdapter.loadPage(eq(CatalogAssetType.GOV_INDICATOR), any(), eq(20))).thenReturn(topIndicators);
        when(readAdapter.loadPage(eq(CatalogAssetType.API_SERVICE), any(), eq(20))).thenReturn(topApis);

        UnifiedAssetPage page = service.list(pagedQuery(0, 20), "ALL", null);

        assertThat(page.total()).isEqualTo(8_000L);
        assertThat(page.returned()).isEqualTo(20);
        assertThat(page.content()).hasSize(20);
        assertThat(page.content()).allSatisfy(item -> assertThat(item.assetType()).isEqualTo(CatalogAssetType.API_SERVICE));
        verify(readAdapter, never()).load(any());
        verify(readAdapter).loadPage(eq(CatalogAssetType.SEMANTIC_MODEL), any(), eq(20));
        verify(readAdapter).loadPage(eq(CatalogAssetType.API_SERVICE), any(), eq(20));
        verify(tagService).listAssetTags(org.mockito.ArgumentMatchers.argThat(refs -> refs != null && refs.size() == 20));
        verify(readAdapter).loadRelationships(org.mockito.ArgumentMatchers.argThat(refs -> refs != null && refs.size() == 20));
    }

    @Test
    void laterFamilyApiServiceIsNeverStarvedWhenSemanticModelExceedsFiveThousandRows() {
        Instant oldBase = Instant.parse("2026-01-01T00:00:00Z");
        Instant freshBase = Instant.parse("2026-12-01T00:00:00Z");
        when(datasetService.listAssets(any(), any())).thenReturn(new AssetPage(List.of(), 0L, 0, 5, 0, "dts-catalog"));

        List<OwnerAsset> topModels = IntStream
            .range(0, 5)
            .mapToObj(i -> owner(CatalogAssetType.SEMANTIC_MODEL, "legacy-model-" + i, oldBase.plusSeconds(100 - i)))
            .toList();
        List<OwnerAsset> freshApis = List.of(
            owner(CatalogAssetType.API_SERVICE, "fresh-api-1", freshBase.plusSeconds(30)),
            owner(CatalogAssetType.API_SERVICE, "fresh-api-2", freshBase.plusSeconds(20)),
            owner(CatalogAssetType.API_SERVICE, "fresh-api-3", freshBase.plusSeconds(10))
        );

        when(readAdapter.count(eq(CatalogAssetType.SEMANTIC_MODEL), any())).thenReturn(6_500L);
        when(readAdapter.count(eq(CatalogAssetType.API_SERVICE), any())).thenReturn(3L);
        when(readAdapter.loadPage(eq(CatalogAssetType.SEMANTIC_MODEL), any(), eq(5))).thenReturn(topModels);
        when(readAdapter.loadPage(eq(CatalogAssetType.API_SERVICE), any(), eq(5))).thenReturn(freshApis);

        UnifiedAssetPage page = service.list(pagedQuery(0, 5), "ALL", null);

        assertThat(page.total()).isEqualTo(6_503L);
        assertThat(page.content())
            .extracting(UnifiedAssetSummary::displayName)
            .containsExactly("fresh-api-1", "fresh-api-2", "fresh-api-3", "legacy-model-0", "legacy-model-1");
    }

    @Test
    void allFamilyKWayMergePaginatesDeterministicallyAcrossPagesWithTieBreaking() {
        Instant t1 = Instant.parse("2026-11-10T10:00:00Z");
        Instant t2 = Instant.parse("2026-11-10T09:00:00Z");
        Instant t3 = Instant.parse("2026-11-10T08:00:00Z");

        List<AssetSummary> datasets = List.of(
            dataset("beta-ds", t2),
            dataset("zeta-ds", t3)
        );
        List<OwnerAsset> models = List.of(
            owner(CatalogAssetType.SEMANTIC_MODEL, "alpha-model", t1),
            owner(CatalogAssetType.SEMANTIC_MODEL, "gamma-model", t2),
            owner(CatalogAssetType.SEMANTIC_MODEL, "omega-model", t3)
        );
        List<OwnerAsset> apis = List.of(
            owner(CatalogAssetType.API_SERVICE, "delta-api", t1),
            owner(CatalogAssetType.API_SERVICE, "aardvark-api", t2)
        );

        when(datasetService.listAssets(any(), any())).thenAnswer(invocation -> {
            AssetQuery q = invocation.getArgument(0);
            int from = Math.min(q.page() * q.size(), datasets.size());
            int to = Math.min(from + q.size(), datasets.size());
            List<AssetSummary> slice = datasets.subList(from, to);
            return new AssetPage(slice, datasets.size(), q.page(), q.size(), slice.size(), "dts-catalog");
        });
        when(readAdapter.count(eq(CatalogAssetType.SEMANTIC_MODEL), any())).thenReturn((long) models.size());
        when(readAdapter.count(eq(CatalogAssetType.API_SERVICE), any())).thenReturn((long) apis.size());
        when(readAdapter.loadPage(eq(CatalogAssetType.SEMANTIC_MODEL), any(), anyInt()))
            .thenAnswer(inv -> models.subList(0, Math.min((int) inv.getArgument(2), models.size())));
        when(readAdapter.loadPage(eq(CatalogAssetType.API_SERVICE), any(), anyInt()))
            .thenAnswer(inv -> apis.subList(0, Math.min((int) inv.getArgument(2), apis.size())));

        UnifiedAssetPage p0 = service.list(pagedQuery(0, 3), "ALL", null);
        UnifiedAssetPage p1 = service.list(pagedQuery(1, 3), "ALL", null);
        UnifiedAssetPage p2 = service.list(pagedQuery(2, 3), "ALL", null);

        List<String> allNames = new ArrayList<>();
        p0.content().forEach(item -> allNames.add(item.displayName()));
        p1.content().forEach(item -> allNames.add(item.displayName()));
        p2.content().forEach(item -> allNames.add(item.displayName()));

        assertThat(p0.total()).isEqualTo(7L);
        assertThat(p1.total()).isEqualTo(7L);
        assertThat(p2.total()).isEqualTo(7L);
        assertThat(allNames).containsExactly(
            "alpha-model",   // t1, alpha
            "delta-api",     // t1, delta
            "aardvark-api",  // t2, aardvark
            "beta-ds",       // t2, beta
            "gamma-model",   // t2, gamma
            "omega-model",   // t3, omega
            "zeta-ds"        // t3, zeta
        );
    }

    @Test
    void datasetOnlyFiltersAndDatasetFamilySkipOwnerAdapterCompletely() {
        Instant now = Instant.parse("2026-11-01T00:00:00Z");
        AssetSummary ds = dataset("orders_dwd", now);
        when(datasetService.listAssets(any(), any()))
            .thenReturn(new AssetPage(List.of(ds), 10_000L, 250, 20, 1, "dts-catalog"));

        // 1) ALL with dataset-only filter (type=TABLE) skips readAdapter owner queries completely
        AssetQuery tableOnlyFilter = new AssetQuery(
            null,
            null,
            "TABLE",
            "dwd",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            false,
            List.of(),
            250,
            20,
            null,
            null,
            null,
            null,
            null
        );
        UnifiedAssetPage filteredAll = service.list(tableOnlyFilter, "ALL", null);
        assertThat(filteredAll.total()).isEqualTo(10_000L);
        assertThat(filteredAll.content()).hasSize(1);

        // 2) Single-family DATASET passes page/size straight to datasetService without 5,000 cap
        UnifiedAssetPage datasetOnly = service.list(pagedQuery(250, 20), "DATASET", null);
        assertThat(datasetOnly.total()).isEqualTo(10_000L);
        assertThat(datasetOnly.content()).hasSize(1);

        verify(readAdapter, never()).count(any(), any());
        verify(readAdapter, never()).loadPage(any(), any(), anyInt());
        verify(readAdapter, never()).loadPage(any(), any(), anyLong(), anyInt());
        verify(readAdapter, never()).load(any());
        verify(readAdapter, never()).findTaggedAssetKeys(any(), anyList());

        ArgumentCaptor<AssetQuery> queryCaptor = ArgumentCaptor.forClass(AssetQuery.class);
        verify(datasetService, atLeastOnce()).listAssets(queryCaptor.capture(), any());
        assertThat(queryCaptor.getAllValues()).allSatisfy(q -> {
            assertThat(q.page()).isEqualTo(250);
            assertThat(q.size()).isEqualTo(20);
        });
    }

    @Test
    void keywordDomainAndTagFiltersArePushedDownBeforeCountOrLimit() {
        UUID domainId = UUID.fromString("30000000-0000-0000-0000-000000000099");
        UUID tagId = UUID.fromString("40000000-0000-0000-0000-000000000099");
        OwnerAsset matchedModel = ownerWithDomain(
            CatalogAssetType.SEMANTIC_MODEL,
            "revenue-model",
            domainId,
            Instant.parse("2026-11-15T00:00:00Z")
        );

        when(datasetService.listAssets(any(), any())).thenReturn(new AssetPage(List.of(), 0L, 0, 20, 0, "dts-catalog"));
        when(readAdapter.findTaggedAssetKeys(CatalogAssetType.SEMANTIC_MODEL, List.of(tagId)))
            .thenReturn(Optional.of(Set.of(matchedModel.assetKey())));
        when(readAdapter.findTaggedAssetKeys(CatalogAssetType.GOV_INDICATOR, List.of(tagId)))
            .thenReturn(Optional.of(Set.of()));
        when(readAdapter.count(eq(CatalogAssetType.SEMANTIC_MODEL), any())).thenReturn(1L);
        when(readAdapter.loadPage(eq(CatalogAssetType.SEMANTIC_MODEL), any(), eq(20))).thenReturn(List.of(matchedModel));

        AssetQuery query = new AssetQuery(
            "revenue",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            "GOVERNED",
            null,
            domainId,
            false,
            List.of(tagId),
            0,
            20,
            null,
            null,
            null,
            null,
            null
        );

        UnifiedAssetPage page = service.list(query, "ALL", null);

        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.content()).extracting(UnifiedAssetSummary::displayName).containsExactly("revenue-model");

        // Domain-less families (BI_DATASET, SCREEN, DATA_PRODUCT, API_SERVICE) are skipped before tag or count queries
        verify(readAdapter, never()).count(eq(CatalogAssetType.BI_DATASET), any());
        verify(readAdapter, never()).count(eq(CatalogAssetType.SCREEN), any());
        verify(readAdapter, never()).count(eq(CatalogAssetType.DATA_PRODUCT), any());
        verify(readAdapter, never()).count(eq(CatalogAssetType.API_SERVICE), any());
        // GOV_INDICATOR had 0 tagged keys -> short-circuited before count/loadPage
        verify(readAdapter, never()).count(eq(CatalogAssetType.GOV_INDICATOR), any());

        ArgumentCaptor<OwnerQueryFilter> filterCaptor = ArgumentCaptor.forClass(OwnerQueryFilter.class);
        verify(readAdapter).count(eq(CatalogAssetType.SEMANTIC_MODEL), filterCaptor.capture());
        OwnerQueryFilter pushed = filterCaptor.getValue();
        assertThat(pushed.keyword()).isEqualTo("revenue");
        assertThat(pushed.domainId()).isEqualTo(domainId);
        assertThat(pushed.governanceStatus()).isEqualTo("GOVERNED");
        assertThat(pushed.tagAssetKeys()).containsExactly(matchedModel.assetKey());
        assertThat(pushed.tagIds()).containsExactly(tagId);
    }

    @Test
    void largeTagMatchSetFallsBackToSqlExistsPushdownWithoutFiveThousandCap() {
        UUID tagId = UUID.fromString("50000000-0000-0000-0000-000000000001");
        OwnerAsset taggedApi = owner(CatalogAssetType.API_SERVICE, "tagged-api", Instant.parse("2026-11-18T00:00:00Z"));
        when(readAdapter.findTaggedAssetKeys(CatalogAssetType.API_SERVICE, List.of(tagId)))
            .thenReturn(Optional.empty());
        when(readAdapter.count(eq(CatalogAssetType.API_SERVICE), any())).thenReturn(6_200L);
        when(readAdapter.loadPage(eq(CatalogAssetType.API_SERVICE), any(), eq(0L), eq(20)))
            .thenReturn(List.of(taggedApi));

        AssetQuery query = new AssetQuery(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            false,
            List.of(tagId),
            0,
            20,
            null,
            null,
            null,
            null,
            null
        );

        UnifiedAssetPage page = service.list(query, "API_SERVICE", null);

        assertThat(page.total()).isEqualTo(6_200L);
        assertThat(page.content()).extracting(UnifiedAssetSummary::displayName).containsExactly("tagged-api");
        ArgumentCaptor<OwnerQueryFilter> filterCaptor = ArgumentCaptor.forClass(OwnerQueryFilter.class);
        verify(readAdapter).count(eq(CatalogAssetType.API_SERVICE), filterCaptor.capture());
        assertThat(filterCaptor.getValue().tagAssetKeys()).isNull();
        assertThat(filterCaptor.getValue().tagIds()).containsExactly(tagId);
    }

    @Test
    void nonPrivilegedDepartmentVisibilityIsPushedDownAndStillVerifiedInMemory() {
        authenticate(AuthoritiesConstants.DEPT_DATA_OWNER);
        when(accessChecker.resolveAllowedDataLevels())
            .thenReturn(List.of(DataLevel.DATA_PUBLIC, DataLevel.DATA_INTERNAL));
        OrgNode root = new OrgNode();
        root.setId(1000L);
        root.setDeptCode("ROOT_ORG");
        root.setIsRoot(true);
        when(adminDirectoryGateway.fetchOrgTreeReadOnly()).thenReturn(List.of(root));
        when(organizationVisibilityService.resolveDefaultRootDept()).thenReturn(Optional.of("ROOT_ORG"));
        when(datasetService.listAssets(any(), any())).thenReturn(new AssetPage(List.of(), 0L, 0, 20, 0, "dts-catalog"));

        OwnerAsset indicator = owner(CatalogAssetType.GOV_INDICATOR, "dept-indicator", Instant.parse("2026-11-12T00:00:00Z"));
        when(readAdapter.count(eq(CatalogAssetType.GOV_INDICATOR), any())).thenReturn(1L);
        when(readAdapter.loadPage(eq(CatalogAssetType.GOV_INDICATOR), any(), eq(20))).thenReturn(List.of(indicator));

        UnifiedAssetPage page = service.list(pagedQuery(0, 20), "ALL", "D02");

        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.content()).extracting(UnifiedAssetSummary::displayName).containsExactly("dept-indicator");

        // SEMANTIC_MODEL and BI_DATASET always have null classification -> short-circuited for non-privileged users
        verify(readAdapter, never()).count(eq(CatalogAssetType.SEMANTIC_MODEL), any());
        verify(readAdapter, never()).count(eq(CatalogAssetType.BI_DATASET), any());

        ArgumentCaptor<OwnerQueryFilter> filterCaptor = ArgumentCaptor.forClass(OwnerQueryFilter.class);
        verify(readAdapter).count(eq(CatalogAssetType.GOV_INDICATOR), filterCaptor.capture());
        OwnerQueryFilter pushed = filterCaptor.getValue();
        assertThat(pushed.visibilityRestricted()).isTrue();
        assertThat(pushed.departmentPrivileged()).isTrue();
        assertThat(pushed.visibleActiveDept()).isEqualTo("D02");
        assertThat(pushed.visibleRootDepts()).contains("1000", "ROOT_ORG");
        assertThat(pushed.disallowedClassifications())
            .contains("SECRET", "DATA_SECRET", "CONFIDENTIAL", "DATA_CONFIDENTIAL")
            .doesNotContain("PUBLIC", "DATA_PUBLIC", "INTERNAL", "DATA_INTERNAL");

        // Defense-in-depth in-memory visibility verification still executes on returned candidates
        verify(visibilityPolicy).canRead(indicator, "D02");
    }

    @Test
    void institutePrivilegedUserReceivesUnrestrictedVisibilityPushdown() {
        authenticate(AuthoritiesConstants.INST_DATA_OWNER);
        when(datasetService.listAssets(any(), any())).thenReturn(new AssetPage(List.of(), 0L, 0, 20, 0, "dts-catalog"));
        OwnerAsset model = owner(CatalogAssetType.SEMANTIC_MODEL, "global-model", Instant.parse("2026-11-12T00:00:00Z"));
        when(readAdapter.count(eq(CatalogAssetType.SEMANTIC_MODEL), any())).thenReturn(1L);
        when(readAdapter.loadPage(eq(CatalogAssetType.SEMANTIC_MODEL), any(), eq(20))).thenReturn(List.of(model));

        UnifiedAssetPage page = service.list(pagedQuery(0, 20), "ALL", null);

        assertThat(page.total()).isEqualTo(1L);
        ArgumentCaptor<OwnerQueryFilter> filterCaptor = ArgumentCaptor.forClass(OwnerQueryFilter.class);
        verify(readAdapter).count(eq(CatalogAssetType.SEMANTIC_MODEL), filterCaptor.capture());
        assertThat(filterCaptor.getValue().visibilityRestricted()).isFalse();
    }

    @Test
    void unprivilegedUserWithoutDepartmentRoleShortCircuitsOwnerFamilies() {
        authenticate(AuthoritiesConstants.USER);
        when(datasetService.listAssets(any(), any())).thenReturn(new AssetPage(List.of(), 0L, 0, 20, 0, "dts-catalog"));

        UnifiedAssetPage page = service.list(pagedQuery(0, 20), "ALL", "D01");

        assertThat(page.total()).isZero();
        assertThat(page.content()).isEmpty();
        verify(readAdapter, never()).count(any(), any());
        verify(readAdapter, never()).loadPage(any(), any(), anyInt());
    }

    @Test
    void deepPaginationGuardRejectsOnlyUnreasonableAllFamilyOffsetsWhileAllowingSingleFamily() {
        // Multi-family ALL past MAX_DEEP_PAGE_WINDOW (20,000) returns clean 422 before hitting DB
        assertThatThrownBy(() -> service.list(pagedQuery(1_000, 20), "ALL", null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                assertThat(ex.getReason()).contains("20000");
            });
        verify(readAdapter, never()).count(any(), any());
        verify(datasetService, never()).listAssets(any(), any());

        // Multi-family ALL at exact boundary (page=999, size=20 -> window=20,000) is allowed
        when(datasetService.listAssets(any(), any())).thenReturn(new AssetPage(List.of(), 0L, 0, 200, 0, "dts-catalog"));
        UnifiedAssetPage boundaryPage = service.list(pagedQuery(999, 20), "ALL", null);
        assertThat(boundaryPage.total()).isZero();

        // Single-family owner at offset 20,000 (page=1,000, size=20) uses direct DB LIMIT/OFFSET without 422
        OwnerAsset deepModel = owner(CatalogAssetType.SEMANTIC_MODEL, "deep-model", Instant.parse("2026-11-01T00:00:00Z"));
        when(readAdapter.count(eq(CatalogAssetType.SEMANTIC_MODEL), any())).thenReturn(25_000L);
        when(readAdapter.loadPage(eq(CatalogAssetType.SEMANTIC_MODEL), any(), eq(20_000L), eq(20)))
            .thenReturn(List.of(deepModel));

        UnifiedAssetPage singleDeep = service.list(pagedQuery(1_000, 20), "SEMANTIC_MODEL", null);
        assertThat(singleDeep.total()).isEqualTo(25_000L);
        assertThat(singleDeep.content()).extracting(UnifiedAssetSummary::displayName).containsExactly("deep-model");
    }

    private void authenticate(String authority) {
        SecurityContextHolder
            .getContext()
            .setAuthentication(
                new UsernamePasswordAuthenticationToken(
                    "tester",
                    "n/a",
                    List.of(new SimpleGrantedAuthority(authority))
                )
            );
    }

    private AssetQuery pagedQuery(int page, int size) {
        return new AssetQuery(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            false,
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

    private AssetSummary dataset(String name, Instant updatedAt) {
        UUID id = UUID.nameUUIDFromBytes(("ds-" + name).getBytes(StandardCharsets.UTF_8));
        return new AssetSummary(
            id,
            null,
            "dwd." + name,
            "POSTGRESQL",
            "warehouse",
            "dwd",
            "dwd",
            name,
            name,
            "INTERNAL",
            "DWD",
            "D01",
            "xiezm",
            null,
            "ACTIVE",
            name,
            "GOVERNED",
            "DTS_NATIVE",
            null,
            id,
            null,
            10,
            "SYNCED",
            null,
            updatedAt,
            "dts-catalog",
            "DATASET",
            "source:unknown/schema:dwd/table:" + name,
            List.of()
        );
    }

    private OwnerAsset owner(CatalogAssetType type, String name, Instant updatedAt) {
        return ownerWithDomain(type, name, null, updatedAt);
    }

    private OwnerAsset ownerWithDomain(CatalogAssetType type, String name, UUID domainId, Instant updatedAt) {
        UUID id = UUID.nameUUIDFromBytes((type.name() + "-" + name).getBytes(StandardCharsets.UTF_8));
        String key = switch (type) {
            case SEMANTIC_MODEL -> CatalogAssetKey.semanticModel(id.toString());
            case BI_DATASET -> CatalogAssetKey.biDataset(id);
            case SCREEN -> CatalogAssetKey.screen(name);
            default -> CatalogAssetKey.codeAsset(type, "default", name);
        };
        return new OwnerAsset(
            id,
            type,
            key,
            name,
            name,
            type.name(),
            "service",
            domainId,
            "INTERNAL",
            "DWD",
            "xiezm",
            "D02",
            "PUBLISHED",
            "GOVERNED",
            "UNKNOWN",
            updatedAt,
            "/assets/" + name
        );
    }
}
