package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtCompatibilityEvaluator;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.InspectArchiveResponse;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.ImportProjectionCompatibility;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionReportProjector;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageDisplayProjection;
import com.yuzhi.dts.platform.service.modeling.imports.proof.ModelSpecImportInspectionProofCodec;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPackageStaging;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftCorrelation;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/** The existing inspection, proof and audit pipeline shared by synchronous and asynchronous uploads. */
@Component
public class ModelImportArchiveInspection {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ModelImportArchiveInspection.class);
    private final DbtModelArchiveInspectService archiveInspectService;
    private final DbtCompatibilityEvaluator compatibilityEvaluator;
    private final ModelSpecImportInspectionProofCodec inspectionProofCodec;
    private final ModelSpecImportPackageStaging packageStaging;
    private final ModelSpecImportPreviewAdmissionGate admissionGate;
    private final ModelSpecImportPreviewAudit audit;
    private final DbtArchiveInspectionReportProjector inspectionReportProjector = new DbtArchiveInspectionReportProjector();

    public ModelImportArchiveInspection(DbtModelArchiveInspectService inspector, DbtCompatibilityEvaluator evaluator,
        ModelSpecImportInspectionProofCodec proof, ModelSpecImportPackageStaging staging,
        ModelSpecImportPreviewAdmissionGate admission, ModelSpecImportPreviewAudit audit) {
        this.archiveInspectService = inspector; this.compatibilityEvaluator = evaluator; this.inspectionProofCodec = proof;
        this.packageStaging = staging; this.admissionGate = admission; this.audit = audit;
    }

    public InspectArchiveResponse inspect(MultipartFile archive) {
        String requestCorrelationId = DbtImplementationDraftCorrelation.currentOrCreate();
        String packageChecksum = null;
        InspectArchiveResponse response;
        try (ModelSpecImportPreviewAdmissionGate.Admission admission = admissionGate.enter()) {
            var modelPackage = archiveInspectService.inspect(archive);
            packageChecksum = modelPackage == null ? null : modelPackage.packageChecksum();
            var compatibility = compatibilityEvaluator.evaluate(modelPackage);
            var report = inspectionReportProjector.project(modelPackage, compatibility);
            if (compatibility.importProjection() == ImportProjectionCompatibility.BLOCKED) {
                throw new ModelSpecImportPreviewException(
                    "MODEL_IMPORT_PROJECTION_BLOCKED",
                    "The inspected dbt archive cannot be projected into an importable model",
                    com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind.UNPROCESSABLE,
                    compatibility.issues()
                );
            }
            var issuedProof = inspectionProofCodec.issue(modelPackage);
            UUID stagedPackageId = stage(modelPackage, issuedProof.proofExpiresAt());
            // A staged package is authoritative server-side; the browser only renders it (S106 F4-T04).
            response = new InspectArchiveResponse(
                stagedPackageId == null ? modelPackage : ModelPackageDisplayProjection.withoutSqlText(modelPackage),
                compatibility,
                report,
                issuedProof.inspectionProof(),
                issuedProof.proofExpiresAt(),
                stagedPackageId
            );
        } catch (RuntimeException exception) {
            audit.rejected(
                ModelSpecImportPreviewAudit.INSPECT_ACTION,
                errorCode(exception, "MODEL_IMPORT_INSPECT_FAILED"),
                "inspect",
                requestCorrelationId,
                null,
                packageChecksum
            );
            throw exception;
        }
        audit.inspectSuccess(response, archive == null ? 0 : archive.getSize(), requestCorrelationId);
        return response;
    }
    private UUID stage(com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage modelPackage, java.time.Instant expiresAt) {
        if (packageStaging == null) return null;
        try { return packageStaging.stage(modelPackage, expiresAt); }
        catch (RuntimeException failure) {
            LOG.warn("event=model_import_package_staging_failed failureType={}", failure.getClass().getSimpleName());
            return null;
        }
    }
    private static String errorCode(RuntimeException failure, String fallback) {
        try { Object code = failure.getClass().getMethod("code").invoke(failure); return code instanceof String text ? text : fallback; }
        catch (ReflectiveOperationException ignored) { return fallback; }
    }
}
