package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogEntry;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogPage;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogQuery;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.EntryKind;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogQueryService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ModelWorkbenchCatalogResourceTest {

    @Mock
    private ModelWorkbenchCatalogQueryService service;

    private ModelWorkbenchCatalogResource resource;

    @BeforeEach
    void setUp() {
        resource = new ModelWorkbenchCatalogResource(service, "default");
    }

    @Test
    void passesSortParamAndReturnsUpdatedAtOnCatalogEntries() {
        UUID planId = UUID.randomUUID();
        UUID domainId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        Instant updatedAt = Instant.parse("2026-11-28T10:15:30Z");
        CatalogEntry entry = new CatalogEntry(
            EntryKind.MODEL_SPEC,
            modelId,
            "项目付款汇总",
            "dws_project_payment",
            planId,
            domainId,
            "SUMMARY",
            "DWS",
            "PUBLISHED",
            3,
            updatedAt
        );
        when(service.query(eq("default"), org.mockito.ArgumentMatchers.any()))
            .thenReturn(new CatalogPage(List.of(entry), 1, 0, 10, 1));

        ApiResponse<CatalogPage> response = resource.list(
            0,
            10,
            "payment",
            planId,
            domainId,
            "SUMMARY",
            Layer.DWS,
            "READY",
            ModelWorkbenchCatalogContract.SORT_UPDATED_AT_DESC
        );

        assertThat(response.getData().content()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(modelId);
            assertThat(item.updatedAt()).isEqualTo(updatedAt);
        });
        ArgumentCaptor<CatalogQuery> queryCaptor = ArgumentCaptor.forClass(CatalogQuery.class);
        verify(service).query(eq("default"), queryCaptor.capture());
        assertThat(queryCaptor.getValue()).isEqualTo(
            new CatalogQuery(
                0,
                10,
                "payment",
                planId,
                domainId,
                "SUMMARY",
                Layer.DWS,
                "READY",
                ModelWorkbenchCatalogContract.SORT_UPDATED_AT_DESC
            )
        );
    }
}
