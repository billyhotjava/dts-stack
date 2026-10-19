package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.ModelOwnershipSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PlanSnapshot;

final class ModelImportDownstreamSummary {
    private ModelImportDownstreamSummary() {}

    static ObjectNode append(ObjectNode summary, ModelOwnershipSnapshot current, PlanSnapshot plan,
        ModelSpecImportPreviewRepository repository, String tenantId, ModelImportDownstreamAssets.Lookup assets) {
        if (summary == null || current == null) return summary;
        boolean breaking = summary.path("fieldsRemoved").size() > 0 || summary.path("fieldTypesChanged").size() > 0;
        if (!breaking) return summary;
        var downstream = repository.findDownstreamModels(tenantId, current.modelSpecId());
        ObjectNode assetImpact = assets == null ? null : assets.inspect(current.modelSpecId());
        if (downstream.isEmpty() && assetImpact == null) return summary;
        ObjectNode impact = summary.putObject("downstream");
        var inPlan = impact.putArray("models");
        int elsewhere = 0;
        for (var model : downstream) {
            if (!plan.id().equals(model.planId())) { elsewhere++; continue; }
            if (inPlan.size() >= 50) continue;
            ObjectNode entry = inPlan.addObject();
            entry.put("modelSpecId", model.modelSpecId().toString());
            entry.put("name", model.name());
            entry.put("status", model.status());
        }
        impact.put("total", downstream.size());
        impact.put("otherPlans", elsewhere);
        impact.put("modelsTruncated", downstream.size() >= 201);
        if (assetImpact != null) impact.setAll(assetImpact);
        return summary;
    }
}
