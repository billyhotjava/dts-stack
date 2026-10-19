package com.yuzhi.dts.platform.service.modeling.imports.classification;

import com.yuzhi.dts.platform.service.modeling.ModelClassificationPublishGate;
import com.yuzhi.dts.platform.service.modeling.ModelClassificationPublishGate.SourceClassification;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanAuthorizationGuard;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Batch read of import source classifications. Never writes a seal or grants publication admission. */
@Service
@Transactional(readOnly = true)
public class ModelImportSourceClassificationService {
    private final ModelSpecImportPreviewRepository plans;
    private final WarehousePlanAuthorizationGuard authorization;
    private final WarehousePlanActorProvider actors;
    private final ModelClassificationPublishGate classifications;
    private final String tenantId;

    public ModelImportSourceClassificationService(
        ModelSpecImportPreviewRepository plans, WarehousePlanAuthorizationGuard authorization,
        WarehousePlanActorProvider actors, ModelClassificationPublishGate classifications,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenantId
    ) {
        this.plans = plans;
        this.authorization = authorization;
        this.actors = actors;
        this.classifications = classifications;
        this.tenantId = tenantId;
    }

    public List<SourceClassification> inspect(UUID planId, List<UUID> bindingIds) {
        if (planId == null || bindingIds == null || bindingIds.size() > 200 || bindingIds.stream().anyMatch(java.util.Objects::isNull)) {
            throw new ModelSpecImportPreviewException(
                "MODEL_IMPORT_REQUEST_INVALID", "planId and at most 200 non-null source binding IDs are required", Kind.BAD_REQUEST, null);
        }
        var plan = plans.findPlan(tenantId, planId).orElseThrow(() ->
            new ModelSpecImportPreviewException("MODEL_IMPORT_PREVIEW_NOT_FOUND", "Model import plan was not found", Kind.NOT_FOUND, null));
        authorization.requirePlanRead(plan.header(), actors.currentActor());
        return bindingIds.stream().distinct().map(id -> classifications.sourceClassification(tenantId, planId, id)).toList();
    }
}
