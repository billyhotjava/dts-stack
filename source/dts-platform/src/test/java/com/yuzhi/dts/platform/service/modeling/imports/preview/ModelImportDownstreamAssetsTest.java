package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.catalog.*;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter.*;
import com.yuzhi.dts.platform.service.catalog.dto.AssetRef;
import java.util.*;
import org.junit.jupiter.api.Test;

class ModelImportDownstreamAssetsTest {
    private final CatalogAssetDirectoryReadAdapter directory = mock(CatalogAssetDirectoryReadAdapter.class);
    private final CatalogAssetDirectoryVisibilityPolicy visibility = mock(CatalogAssetDirectoryVisibilityPolicy.class);
    private final ModelImportDownstreamAssets service = new ModelImportDownstreamAssets(directory, visibility, new ObjectMapper());

    @Test void followsPublishedDatasetsAndScreensAndNeverReturnsHiddenNames() {
        UUID model = UUID.randomUUID();
        var dataset = asset(CatalogAssetType.BI_DATASET, "dataset-1", "hidden-name", "PUBLISHED");
        var screen = asset(CatalogAssetType.SCREEN, "screen-1", "visible-screen", "ONLINE");
        when(directory.load(anySet())).thenReturn(List.of(dataset, screen));
        when(directory.loadRelationships(anyList())).thenReturn(Map.of(
            new AssetRef("BI_DATASET", "dataset-1"), List.of(new AssetRelationship("DERIVED_FROM", "OUTGOING", "SEMANTIC_MODEL", CatalogAssetKey.semanticModel(model.toString()), null, null)),
            new AssetRef("SCREEN", "screen-1"), List.of(new AssetRelationship("VISUALIZES", "OUTGOING", "BI_DATASET", "dataset-1", null, null))));
        when(visibility.canRead(screen, "dept")).thenReturn(true);
        var result = service.lookup("dept").inspect(model);
        assertThat(result.path("assetTotal").asInt()).isEqualTo(2);
        assertThat(result.path("hiddenAssets").asInt()).isEqualTo(1);
        assertThat(result.path("assets").size()).isEqualTo(1);
        assertThat(result.toString()).contains("visible-screen").doesNotContain("hidden-name");
    }
    @Test void aFailedSharedSnapshotCannotBecomeAFalseZeroForTheNextModel() {
        when(directory.load(anySet())).thenThrow(new IllegalStateException("unavailable"));
        var lookup = service.lookup("dept");
        assertThat(lookup.inspect(UUID.randomUUID()).path("assetCheck").asText()).isEqualTo("UNAVAILABLE");
        assertThat(lookup.inspect(UUID.randomUUID()).path("assetCheck").asText()).isEqualTo("UNAVAILABLE");
        verify(directory, times(1)).load(anySet());
    }
    @Test void aTruncatedDirectoryIsExplicitlyIncomplete() {
        var asset = asset(CatalogAssetType.BI_DATASET, "dataset-1", "visible", "PUBLISHED");
        when(directory.load(anySet())).thenReturn(Collections.nCopies(5001, asset));
        var result = service.lookup("dept").inspect(UUID.randomUUID());
        assertThat(result.path("assetCheck").asText()).isEqualTo("INCOMPLETE");
        assertThat(result.has("assetTotal")).isFalse();
    }
    private static OwnerAsset asset(CatalogAssetType type, String key, String name, String status) {
        return new OwnerAsset(UUID.randomUUID(), type, key, name, null, null, null, null, null, null, null, null,
            status, null, null, null, "/assets");
    }
}
