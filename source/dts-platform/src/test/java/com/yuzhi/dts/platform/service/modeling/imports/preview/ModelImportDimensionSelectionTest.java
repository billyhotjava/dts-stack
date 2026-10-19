package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.*;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelImportDimensionSelectionTest {
    @Test void explicitItemOverridesAKeyAndAKeyIsNeverMatchedByDisplayName() {
        var model = model(); UUID itemId = UUID.randomUUID(); UUID keyId = UUID.randomUUID();
        var item = new SemanticOverride("model.demo.dim", null, null, null, null, null, null, null, null, null, null, null, null, null, itemId);
        assertThat(ModelImportDimensionSelection.apply(model, item, context(keyId.toString()))).isSameAs(item);
        assertThat(ModelImportDimensionSelection.apply(model, null, context(keyId.toString())).dimensionDefinitionId()).isEqualTo(keyId);
        assertThat(ModelImportDimensionSelection.apply(model, null, context(null))).isNull();
    }
    @Test void rejectsANameWhereAStableTargetIdIsRequired() {
        assertThatThrownBy(() -> ModelImportDimensionSelection.apply(model(), null, context("客户维度")))
            .isInstanceOf(ModelSpecImportPreviewException.class).hasMessageContaining("id");
    }
    private static PackageModel model() {
        var model = mock(PackageModel.class); var semantics = mock(SemanticMetadata.class);
        when(model.dbtUniqueId()).thenReturn("model.demo.dim"); when(model.semantics()).thenReturn(semantics);
        when(semantics.dimensionDefinitionCode()).thenReturn("CUSTOMER"); return model;
    }
    private static PreviewContext context(String id) {
        var context = mock(PreviewContext.class);
        when(context.keyMappings()).thenReturn(id == null ? Map.of() : Map.of("DIMENSION_DEFINITION", Map.of("CUSTOMER", id))); return context;
    }
}
