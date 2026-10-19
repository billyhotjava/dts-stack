package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.InspectArchiveResponse;
import com.yuzhi.dts.platform.service.modeling.imports.preview.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelImportBackgroundTaskPort.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.proof.ModelSpecImportInspectionProofCodec;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.util.*;
import org.junit.jupiter.api.Test;

class ModelImportBackgroundTaskAdapterTest {
    @Test void backgroundInspectionCannotSucceedWithoutRecoverableServerStaging() {
        var inspection = mock(ModelImportArchiveInspection.class);
        var plans = mock(ModelSpecPlanWriteAccessPort.class); when(plans.canMaintain(eq("t"), any(), eq("alice"))).thenReturn(true);
        var actors = mock(WarehousePlanActorProvider.class); when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        var response = mock(InspectArchiveResponse.class); when(inspection.inspect(any())).thenReturn(response);
        var adapter = new ModelImportBackgroundTaskAdapter(new ObjectMapper(), inspection, mock(ModelSpecImportPreviewService.class),
            mock(ModelSpecImportInspectionProofCodec.class), mock(ModelSpecImportPreviewAdmissionGate.class), mock(ModelSpecImportPreviewAudit.class), plans, actors, "t");
        assertThatThrownBy(() -> adapter.execute(TaskKind.INSPECT, UUID.randomUUID(), new ObjectMapper().createObjectNode(), new byte[]{1}))
            .isInstanceOfSatisfying(ModelSpecImportPreviewException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_IMPORT_JOB_STAGING_UNAVAILABLE"));
        verify(inspection).inspect(any(ModelImportUploadedArchive.class));
    }

    @Test void persistedPreviewsReloadTheStagedPackageInsteadOfStoringIt() throws Exception {
        UUID plan = UUID.randomUUID(), staged = UUID.randomUUID(), run = UUID.randomUUID();
        var mapper = new ObjectMapper();
        var plans = mock(ModelSpecPlanWriteAccessPort.class); when(plans.canMaintain(eq("t"), eq(plan), eq("alice"))).thenReturn(true);
        var actors = mock(WarehousePlanActorProvider.class); when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        var previews = mock(ModelSpecImportPreviewService.class);
        var response = mock(ModelSpecImportPreviewContract.PreviewResponse.class); when(response.runId()).thenReturn(run);
        when(previews.preview(any())).thenReturn(response);
        var gate = mock(ModelSpecImportPreviewAdmissionGate.class); when(gate.enter()).thenReturn(mock(ModelSpecImportPreviewAdmissionGate.Admission.class));
        var staging = mock(ModelSpecImportPackageStaging.class);
        var stagedPackage = mapper.readTree("{\"schemaVersion\":\"1\"}"); when(staging.load(staged)).thenReturn(stagedPackage);
        var adapter = new ModelImportBackgroundTaskAdapter(mapper, mock(ModelImportArchiveInspection.class), previews,
            mock(ModelSpecImportInspectionProofCodec.class), gate, mock(ModelSpecImportPreviewAudit.class), plans, actors, "t");
        adapter.setPackageStaging(staging);
        var input = mapper.createObjectNode();
        input.set("request", mapper.readTree("{\"stagedPackageId\":\"" + staged + "\",\"context\":{\"planId\":\"" + plan + "\"}}"));

        assertThat(adapter.execute(TaskKind.PREVIEW, plan, input, null).referenceId()).isEqualTo(run);
        verify(previews).preview(argThat(request -> stagedPackage.equals(request.modelPackage()) && staged.equals(request.stagedPackageId())));
    }
}
