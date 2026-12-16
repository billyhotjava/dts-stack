package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ResAssetTargetResourceTest {
    @Test
    void requiresExactSourceAndTableAndReadableBoundTable() {
        var assets = mock(CatalogAssetPortalService.class);
        var sources = mock(CatalogSourceReferenceReadPort.class);
        var tables = mock(CatalogTableSchemaRepository.class);
        var datasets = mock(CatalogDatasetRepository.class);
        var departments = mock(CurrentUserDeptResolver.class);
        var access = mock(IngestionAccessDecisionService.class);
        var ingestion = mock(IngestionServiceClient.class);
        var resource = new ResAssetTargetResource(assets, sources, tables, datasets, departments, access, ingestion);
        var id = UUID.randomUUID();
        var source = UUID.randomUUID();
        var datasetId = UUID.randomUUID();
        var asset = mock(CatalogAssetPortalService.AssetSummary.class);
        when(asset.legacyDatasetId()).thenReturn(datasetId);
        when(asset.schema()).thenReturn("project");
        when(asset.table()).thenReturn("series");
        when(departments.resolveEffectiveActiveDept("A")).thenReturn("B");
        when(assets.getAsset(id,"B")).thenReturn(new CatalogAssetPortalService.AssetDetail(asset,List.of(),null,null));
        var dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setHiveDatabase("another");
        dataset.setHiveTable("series");
        dataset.setEnabled(true);
        dataset.setSourceId(source);
        when(datasets.findById(datasetId)).thenReturn(Optional.of(dataset));
        assertThat(resource.target(id,null,"A").getData()).isEmpty();
        verifyNoInteractions(access, ingestion);
        dataset.setHiveDatabase("project");
        when(access.canAccessResTable(source, "project.series", false)).thenReturn(true);
        when(ingestion.resCases(Map.of("targetDataSourceId",source.toString())))
            .thenReturn(ApiResponses.ok(Map.of("projects",List.of(Map.of("table","other.series")))))
            .thenReturn(ApiResponses.ok(Map.of("projects",List.of(Map.of("table","project.series")))));
        assertThat(resource.target(id,null,"A").getData()).isEmpty();
        verify(access).requireDataSourceAccess(source,true);
        assertThat(resource.target(id,null,"A").getData())
            .containsExactlyInAnyOrderEntriesOf(Map.of("sourceId",source.toString(),"table","project.series"));
        when(access.canAccessResTable(source, "project.series", false)).thenReturn(false);
        assertThat(resource.target(id,null,"A").getData()).isEmpty();
        when(sources.resolveTable(id,"B")).thenReturn(CatalogSourceReferenceReadPort.SourceSnapshot.forbidden());
        assertThat(resource.target(null,id,"A").getData()).isEmpty();
        verifyNoInteractions(tables);
    }
}
