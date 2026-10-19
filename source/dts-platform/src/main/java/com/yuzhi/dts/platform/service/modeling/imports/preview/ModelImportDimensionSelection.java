package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewContext;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.SemanticOverride;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import java.util.UUID;

/** Explicit catalog selection reuses the existing tenant/domain CURRENT resolver and immutable reference guard. */
final class ModelImportDimensionSelection {
    private ModelImportDimensionSelection() {}

    static SemanticOverride apply(PackageModel model, SemanticOverride item, PreviewContext context) {
        if (item != null && item.dimensionDefinitionId() != null) return item;
        String key = model.semantics() == null ? null : model.semantics().dimensionDefinitionCode();
        if (key == null || context == null || context.keyMappings() == null) return item;
        var selections = context.keyMappings().get("DIMENSION_DEFINITION");
        String value = selections == null ? null : selections.get(key);
        if (value == null || value.isBlank()) return item;
        UUID selected;
        try { selected = UUID.fromString(value.trim()); }
        catch (IllegalArgumentException exception) {
            throw new ModelSpecImportPreviewException("MODEL_IMPORT_REQUEST_INVALID",
                "维度定义映射必须使用目标定义 id", Kind.BAD_REQUEST, null);
        }
        SemanticOverride prior = item == null
            ? new SemanticOverride(model.dbtUniqueId(), null, null, null, null, null, null, null, null, null) : item;
        return new SemanticOverride(prior.modelUniqueId(), prior.modelType(), prior.layer(), prior.businessName(),
            prior.businessDefinition(), prior.grain(), prior.fieldRoles(), prior.businessKeys(), prior.standardBindings(),
            prior.consumptionScenarios(), prior.businessProcessId(), prior.dataMartId(), prior.subjectDomainId(), prior.domainId(), selected);
    }
}
