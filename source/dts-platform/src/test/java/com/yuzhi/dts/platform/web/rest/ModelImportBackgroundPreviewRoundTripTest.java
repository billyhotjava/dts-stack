package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.preview.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelImportBackgroundTaskPort.TaskKind;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.*;
import com.yuzhi.dts.platform.service.modeling.imports.proof.ModelSpecImportInspectionProofCodec;
import com.yuzhi.dts.platform.service.modeling.imports.proof.ModelSpecImportInspectionProofCodec.InspectionProofException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelImportBackgroundPreviewRoundTripTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID plan = UUID.randomUUID();
    private final UUID staged = UUID.randomUUID();
    private final UUID run = UUID.randomUUID();
    private final ModelSpecImportPreviewService previews = mock(ModelSpecImportPreviewService.class);
    private final ModelSpecImportPackageStaging staging = mock(ModelSpecImportPackageStaging.class);
    private final JsonNode modelPackage = mapper.valueToTree(ModelPackageFixtures.validPackage());
    private final ModelImportBackgroundTaskAdapter adapter;
    private final PreviewRequest persisted;

    ModelImportBackgroundPreviewRoundTripTest() {
        var plans = mock(ModelSpecPlanWriteAccessPort.class);
        when(plans.canMaintain("t", plan, "alice")).thenReturn(true);
        var actors = mock(WarehousePlanActorProvider.class);
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        var properties = new ModelMaterializationProperties();
        properties.setRuntimeSpecSigningKey("round-trip-test-only-signing-key-at-least-32-characters");
        var proofs = new ModelSpecImportInspectionProofCodec(properties, actors, "t");
        var proof = proofs.issue(ModelPackageFixtures.validPackage()).inspectionProof();
        proofs.verify(proof, modelPackage);
        persisted = new PreviewRequest(modelPackage, proof, new PreviewContext(plan, Map.of(), Map.of()),
            List.of(), List.of(), List.of(), staged).withStagedPackage(null);
        var response = mock(PreviewResponse.class);
        when(response.runId()).thenReturn(run);
        when(previews.preview(any())).thenReturn(response);
        var admission = mock(ModelSpecImportPreviewAdmissionGate.class);
        when(admission.enter()).thenReturn(mock(ModelSpecImportPreviewAdmissionGate.Admission.class));
        when(staging.load(staged)).thenReturn(modelPackage);
        adapter = new ModelImportBackgroundTaskAdapter(mapper, mock(ModelImportArchiveInspection.class), previews,
            proofs, admission, mock(ModelSpecImportPreviewAudit.class), plans, actors, "t");
        adapter.setPackageStaging(staging);
    }

    @Test
    void jsonNullPackageReloadsStagingBeforeVerifyingTheRealInspectionProof() throws Exception {
        ObjectNode input = persistedInput();
        assertThat(input.path("request").path("package").isNull()).isTrue();
        assertThat(mapper.treeToValue(input.path("request"), PreviewRequest.class).modelPackage().isNull()).isTrue();

        assertThat(adapter.execute(TaskKind.PREVIEW, plan, input, null).referenceId()).isEqualTo(run);

        verify(staging).load(staged);
        verify(previews).preview(argThat(request -> modelPackage.equals(request.modelPackage())
            && staged.equals(request.stagedPackageId())));
    }

    @Test
    void omittedPackageAlsoReloadsStagingAndVerifiesTheRealInspectionProof() throws Exception {
        ObjectNode input = persistedInput();
        ((ObjectNode) input.path("request")).remove("package");

        assertThat(adapter.execute(TaskKind.PREVIEW, plan, input, null).referenceId()).isEqualTo(run);

        verify(staging).load(staged);
        verify(previews).preview(argThat(request -> modelPackage.equals(request.modelPackage())));
    }

    @Test
    void reloadedPackageStillMustMatchTheSignedInspectionProof() throws Exception {
        ObjectNode tampered = modelPackage.deepCopy();
        tampered.put("packageId", "changed-after-inspection");
        when(staging.load(staged)).thenReturn(tampered);

        assertThatThrownBy(() -> adapter.execute(TaskKind.PREVIEW, plan, persistedInput(), null))
            .isInstanceOfSatisfying(InspectionProofException.class,
                failure -> assertThat(failure.code()).isEqualTo("DBT_IMPORT_INSPECTION_PROOF_INVALID"));

        verify(staging).load(staged);
        verifyNoInteractions(previews);
    }

    private ObjectNode persistedInput() throws Exception {
        ObjectNode input = mapper.createObjectNode();
        input.set("request", mapper.valueToTree(persisted));
        return (ObjectNode) mapper.readTree(mapper.writeValueAsBytes(input));
    }
}
