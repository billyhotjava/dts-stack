package com.yuzhi.dts.platform.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.preview.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.*;
import com.yuzhi.dts.platform.service.modeling.imports.proof.ModelSpecImportInspectionProofCodec;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class ModelImportBackgroundTaskAdapter implements ModelImportBackgroundTaskPort {
    private final ObjectMapper mapper;
    private final ModelImportArchiveInspection inspection;
    private final ModelSpecImportPreviewService previews;
    private final ModelSpecImportInspectionProofCodec proofs;
    private final ModelSpecImportPreviewAdmissionGate admission;
    private final ModelSpecImportPreviewAudit audit;
    private final ModelSpecPlanWriteAccessPort plans;
    private final WarehousePlanActorProvider actors;
    private final String tenant;

    public ModelImportBackgroundTaskAdapter(ObjectMapper mapper, ModelImportArchiveInspection inspection,
        ModelSpecImportPreviewService previews, ModelSpecImportInspectionProofCodec proofs, ModelSpecImportPreviewAdmissionGate admission,
        ModelSpecImportPreviewAudit audit, ModelSpecPlanWriteAccessPort plans, WarehousePlanActorProvider actors,
        @org.springframework.beans.factory.annotation.Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.mapper = mapper; this.inspection = inspection; this.previews = previews; this.proofs = proofs;
        this.admission = admission; this.audit = audit; this.plans = plans; this.actors = actors; this.tenant = tenant;
    }

    private ModelSpecImportPackageStaging packageStaging;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPackageStaging(ModelSpecImportPackageStaging packageStaging) {
        this.packageStaging = packageStaging;
    }

    public Result execute(TaskKind kind, UUID planId, JsonNode input, byte[] archive) {
        var actor = actors.currentActor();
        if (actor == null || !plans.canMaintain(tenant, planId, actor.ownerId())) {
            throw new ModelSpecImportPreviewException("MODEL_IMPORT_PLAN_NOT_FOUND", "目标规划不存在或权限已变更", Kind.NOT_FOUND, java.util.Map.of());
        }
        if (kind == TaskKind.INSPECT) {
            var response = inspection.inspect(new ModelImportUploadedArchive(archive));
            if (response.stagedPackageId() == null) throw new ModelSpecImportPreviewException(
                "MODEL_IMPORT_JOB_STAGING_UNAVAILABLE", "检查后的包无法暂存，请稍后重试或联系管理员", Kind.UNPROCESSABLE, java.util.Map.of());
            return new Result(response.stagedPackageId(), mapper.valueToTree(response));
        }
        PreviewRequest request;
        try { request = mapper.treeToValue(input.path("request"), PreviewRequest.class); }
        catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalArgumentException("Invalid persisted preview input", invalid); }
        if (request.context() == null || !planId.equals(request.context().planId())) {
            throw new ModelSpecImportPreviewException("MODEL_IMPORT_JOB_PLAN_MISMATCH", "预览请求与作业规划不一致", Kind.BAD_REQUEST, java.util.Map.of());
        }
        if ((request.modelPackage() == null || request.modelPackage().isNull()) && request.stagedPackageId() != null) {
            // Persisted JSON null becomes NullNode. Reload staging as the initiator before verifying the proof.
            if (packageStaging == null) throw new IllegalStateException("Model import package staging is not configured");
            request = request.withStagedPackage(packageStaging.load(request.stagedPackageId()));
        }
        proofs.verify(request.inspectionProof(), request.modelPackage());
        try (var permit = admission.enter()) {
            permit.admitPlan(planId);
            return new Result(previews.preview(request).runId(), null);
        } catch (RuntimeException failure) {
            audit.rejected(ModelSpecImportPreviewAudit.PREVIEW_ACTION, code(failure), "preview",
                input.path("correlationId").asText(null), null, null);
            throw failure;
        }
    }
    private static String code(RuntimeException failure) {
        try { Object code = failure.getClass().getMethod("code").invoke(failure); return code instanceof String text ? text : "MODEL_IMPORT_PREVIEW_FAILED"; }
        catch (ReflectiveOperationException ignored) { return "MODEL_IMPORT_PREVIEW_FAILED"; }
    }
}
