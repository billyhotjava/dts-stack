package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataProduct;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataProductMember;
import com.yuzhi.dts.platform.domain.governance.GovIndicatorDefinition;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.repository.catalog.CatalogDataProductMemberRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDataProductRepository;
import com.yuzhi.dts.platform.repository.governance.GovIndicatorDefinitionRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService.AssetDetail;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService.AssetSummary;
import com.yuzhi.dts.platform.service.catalog.CatalogDataProductService.ProductDetail;
import com.yuzhi.dts.platform.service.catalog.CatalogDataProductService.ProductRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Sprint110 F7: data products keep members by asset identity and publish only with at least one member asset. */
class CatalogDataProductServiceTest {

    private static final UUID PRODUCT_ID = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final UUID ASSET_ID = UUID.fromString("30000000-0000-0000-0000-000000000002");
    private static final UUID DATASET_ID = UUID.fromString("30000000-0000-0000-0000-000000000003");
    private static final UUID INDICATOR_ID = UUID.fromString("30000000-0000-0000-0000-000000000004");
    private static final UUID GONE_ID = UUID.fromString("30000000-0000-0000-0000-000000000005");

    private CatalogDataProductRepository products;
    private CatalogDataProductMemberRepository members;
    private CatalogAssetPortalService assets;
    private GovIndicatorDefinitionRepository indicators;
    private SvcApiRepository apis;
    private CatalogDataProductService service;
    private CatalogDataProduct product;
    private final List<CatalogDataProductMember> stored = new ArrayList<>();

    @BeforeEach
    void setUp() {
        products = mock(CatalogDataProductRepository.class);
        members = mock(CatalogDataProductMemberRepository.class);
        assets = mock(CatalogAssetPortalService.class);
        indicators = mock(GovIndicatorDefinitionRepository.class);
        apis = mock(SvcApiRepository.class);
        service = new CatalogDataProductService(products, members, assets, indicators, apis, mock(ProductSharingService.class));

        product = new CatalogDataProduct();
        product.setId(PRODUCT_ID);
        product.setCode("contract_product");
        product.setName("合同数据产品");
        when(products.lockById(PRODUCT_ID)).thenReturn(Optional.of(product));
        when(products.findById(PRODUCT_ID)).thenReturn(Optional.of(product));
        when(products.save(any())).thenAnswer(inv -> {
            CatalogDataProduct saved = inv.getArgument(0);
            if (saved.getId() == null) saved.setId(PRODUCT_ID);
            return saved;
        });
        when(members.saveAll(any())).thenAnswer(inv -> {
            stored.clear();
            inv.<Iterable<CatalogDataProductMember>>getArgument(0).forEach(stored::add);
            return stored;
        });
        when(members.findByProductIdOrderBySortOrderAsc(PRODUCT_ID)).thenAnswer(inv -> List.copyOf(stored));
        when(members.countByProductIdAndAssetTypeNot(eq(PRODUCT_ID), eq("GOV_INDICATOR"))).thenAnswer(inv ->
            stored.stream().filter(m -> !"GOV_INDICATOR".equals(m.getAssetType())).count()
        );

        when(assets.findVisibleAsset(eq(ASSET_ID), any())).thenReturn(Optional.of(asset()));
        when(assets.getAsset(eq(ASSET_ID), any())).thenReturn(new AssetDetail(asset(), List.of(), null, null));
        when(assets.getAsset(eq(GONE_ID), any())).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在或无权访问"));
        GovIndicatorDefinition indicator = new GovIndicatorDefinition();
        indicator.setId(INDICATOR_ID);
        indicator.setCode("CONTRACT_AMOUNT");
        indicator.setName("合同金额");
        indicator.setDataLevel("SECRET");
        when(indicators.findById(INDICATOR_ID)).thenReturn(Optional.of(indicator));
    }

    @Test
    void createStoresMembersByAssetIdentityAndStartsAsDraft() {

        ProductDetail detail = service.create(request("new_product", List.of(ASSET_ID), List.of(INDICATOR_ID), "内部"), null);

        assertThat(detail.product().status()).isEqualTo("DRAFT");
        assertThat(detail.product().classification()).isEqualTo("INTERNAL");
        assertThat(stored).extracting(CatalogDataProductMember::getAssetType).containsExactly("DATASET", "GOV_INDICATOR");
        assertThat(stored.get(0).getAssetKey()).isEqualTo("source:unknown/schema:dws/table:contract");
        assertThat(stored.get(1).getAssetKey()).isEqualTo(
            CatalogAssetKey.codeAsset(CatalogAssetType.GOV_INDICATOR, "default", "CONTRACT_AMOUNT")
        );
        assertThat(detail.memberMaxLevel()).isEqualTo("SECRET");
    }

    @Test
    void levelIsOptionalButMustBeAStandardLevelWhenGiven() {
        ProductDetail detail = service.create(request("no_level", List.of(), List.of(), null), null);
        assertThat(detail.product().classification()).isNull();

        assertThatThrownBy(() -> service.create(request("bad_level", List.of(), List.of(), "绝密以上"), null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode().value()).isEqualTo(400));
    }

    @Test
    void duplicateOrMalformedCodeIsRejected() {
        when(products.existsByCodeIgnoreCase("taken")).thenReturn(true);

        assertThatThrownBy(() -> service.create(request("taken", List.of(), List.of(), null), null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode().value()).isEqualTo(409));
        assertThatThrownBy(() -> service.create(request("有 空格", List.of(), List.of(), null), null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode().value()).isEqualTo(400));
    }

    @Test
    void publishNeedsAtLeastOneMemberAssetOnly() {
        assertThatThrownBy(() -> service.publish(PRODUCT_ID, null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                assertThat(ex.getStatusCode().value()).isEqualTo(409);
                assertThat(ex.getReason()).contains("至少需要一个成员资产");
            });

        service.update(PRODUCT_ID, request(null, List.of(ASSET_ID), List.of(), null), null);
        ProductDetail published = service.publish(PRODUCT_ID, null);

        assertThat(published.product().status()).isEqualTo("PUBLISHED");
        assertThat(published.product().ownerDept()).isNull();
        assertThat(published.indicators()).isEmpty();
    }

    @Test
    void offlineOnlyFromPublishedAndPublishedCannotBeDeleted() {
        assertThatThrownBy(() -> service.offline(PRODUCT_ID, null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode().value()).isEqualTo(409));

        product.setStatus("PUBLISHED");
        assertThatThrownBy(() -> service.delete(PRODUCT_ID))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getReason()).contains("请先下线"));
        verify(members, never()).deleteByProductId(any());

        assertThat(service.offline(PRODUCT_ID, null).product().status()).isEqualTo("OFFLINE");
        service.delete(PRODUCT_ID);
        verify(members).deleteByProductId(PRODUCT_ID);
        verify(products).delete(product);
    }

    @Test
    void publishedProductMustKeepAMemberAsset() {
        stored.add(new CatalogDataProductMember(PRODUCT_ID, "DATASET", "k", ASSET_ID, 0));
        product.setStatus("PUBLISHED");

        assertThatThrownBy(() -> service.update(PRODUCT_ID, request(null, List.of(), List.of(), null), null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void codeCannotChangeAfterCreate() {
        assertThatThrownBy(() -> service.update(PRODUCT_ID, request("renamed", List.of(), List.of(), null), null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getReason()).contains("不能修改"));
    }

    @Test
    void existingMembersAreKeptWithoutResolvingAgain() {
        stored.add(new CatalogDataProductMember(PRODUCT_ID, "DATASET", "stored-key", GONE_ID, 0));

        service.update(PRODUCT_ID, request(null, List.of(GONE_ID, ASSET_ID), List.of(), null), null);

        assertThat(stored).extracting(CatalogDataProductMember::getRefId).containsExactly(GONE_ID, ASSET_ID);
        assertThat(stored.get(0).getAssetKey()).isEqualTo("stored-key");
    }

    @Test
    void newMemberThatCannotBeFoundFailsTheSave() {
        assertThatThrownBy(() -> service.update(PRODUCT_ID, request(null, List.of(GONE_ID), List.of(), null), null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode().value()).isEqualTo(404));
    }

    @Test
    void detailMarksHiddenAssetsUnavailableAndListsApisOfMemberDatasets() {
        stored.add(new CatalogDataProductMember(PRODUCT_ID, "DATASET", "k1", ASSET_ID, 0));
        stored.add(new CatalogDataProductMember(PRODUCT_ID, "DATASET", "k2", GONE_ID, 1));
        SvcApi api = new SvcApi();
        api.setId(UUID.randomUUID());
        api.setCode("contract.subjects");
        api.setName("合同主体");
        api.setStatus("PUBLISHED");
        api.setClassification("内部");
        api.setDatasetId(DATASET_ID);
        when(apis.findByDatasetIdIn(anyCollection())).thenReturn(List.of(api));

        ProductDetail detail = service.detail(PRODUCT_ID, null);

        assertThat(detail.assets()).extracting(CatalogDataProductService.AssetMember::available).containsExactly(true, false);
        assertThat(detail.assets().get(0).name()).isEqualTo("合同表");
        assertThat(detail.apis()).singleElement().satisfies(item -> {
            assertThat(item.externalPath()).isEqualTo("/openapi/data/v1/contract.subjects");
            assertThat(item.classification()).isEqualTo("INTERNAL");
            assertThat(item.datasetName()).isEqualTo("合同表");
        });
    }

    private static ProductRequest request(String code, List<UUID> assetIds, List<UUID> indicatorIds, String level) {
        return new ProductRequest(code, "合同数据产品", null, level, null, null, assetIds, indicatorIds, null);
    }

    private static AssetSummary asset() {
        return new AssetSummary(
            ASSET_ID,
            null,
            "dws.contract",
            "POSTGRES",
            null,
            "dws",
            "dws",
            "contract",
            "合同表",
            "INTERNAL",
            "DWS",
            "D001",
            null,
            null,
            null,
            null,
            "GOVERNED",
            "DTS_NATIVE",
            null,
            DATASET_ID,
            null,
            null,
            "SYNCED",
            null,
            null,
            "dts-catalog",
            "DATASET",
            "source:unknown/schema:dws/table:contract",
            List.of()
        );
    }
}
