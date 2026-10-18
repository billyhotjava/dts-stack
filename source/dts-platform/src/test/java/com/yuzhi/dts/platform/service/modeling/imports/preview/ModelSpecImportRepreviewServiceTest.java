package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPayloadCodec;
import com.yuzhi.dts.platform.service.modeling.imports.proof.ModelSpecImportInspectionProofCodec;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.FieldResolution;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PlanSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.StoredRun;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.StoredRepreviewInput;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanAuthorizationGuard;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ModelSpecImportRepreviewServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ModelSpecImportPreviewRepository repository = mock(ModelSpecImportPreviewRepository.class);
    private final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    private final WarehousePlanAuthorizationGuard guard = mock(WarehousePlanAuthorizationGuard.class);
    private final UUID runId = UUID.randomUUID();
    private final UUID planId = UUID.randomUUID();
    private ModelSpecImportPreviewService service;
    private ModelSpecImportInspectionProofCodec proofs;

    @BeforeEach
    void setUp() {
        service = new ModelSpecImportPreviewService(repository, null, null, actors, guard, mapper, null, null,
            new ModelSpecImportApplyPayloadCodec(mapper), "tenant", Clock.systemUTC());
        var properties = new ModelMaterializationProperties();
        properties.setRuntimeSpecSigningKey("s106-repreview-test-key-only-0123456789");
        proofs = new ModelSpecImportInspectionProofCodec(properties, actors, "tenant");
        ReflectionTestUtils.setField(service, "inspectionProofCodec", proofs);
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        var run = mock(StoredRun.class); when(run.planId()).thenReturn(planId);
        when(repository.findRun("tenant", runId)).thenReturn(Optional.of(run));
        when(repository.findPlan("tenant", planId)).thenReturn(Optional.of(mock(PlanSnapshot.class)));
    }

    @Test
    void restoresMappingsAndOverridesAndReissuesARealActorBoundProof() {
        var modelPackage = ModelPackageFixtures.validPackage();
        String id = modelPackage.models().getFirst().dbtUniqueId();
        var settings = mapper.createObjectNode();
        var context = settings.putObject("context"); context.put("planId", planId.toString());
        context.putObject("domainMappings").put("domain-key", "domain-target");
        context.putObject("sourceMappings").put("source-key", "source-binding");
        context.putObject("keyMappings").putObject("BUSINESS_PROCESS").put("process-key", "process-target");
        settings.putArray("selectedUniqueIds").add(id);
        settings.putArray("semanticOverrides").addObject().put("modelUniqueId", id).put("businessName", "客户确认名称");
        settings.putArray("fieldResolutions").addObject().put("dbtUniqueId", id).put("path", "businessDefinition").put("resolution", "ACCEPT_INCOMING");
        when(repository.findRepreviewInput("tenant", runId)).thenReturn(Optional.of(new StoredRepreviewInput(mapper.valueToTree(modelPackage), settings)));
        var restored = service.repreviewRequest(runId, List.of(new FieldResolution(id, "businessName", "ACCEPT_INCOMING")));
        assertThat(restored.context().domainMappings()).containsEntry("domain-key", "domain-target");
        assertThat(restored.context().sourceMappings()).containsEntry("source-key", "source-binding");
        assertThat(restored.context().keyMappings().get("BUSINESS_PROCESS")).containsEntry("process-key", "process-target");
        assertThat(restored.semanticOverrides().getFirst().businessName()).isEqualTo("客户确认名称");
        assertThat(restored.fieldResolutions()).hasSize(2);
        assertThat(restored.repreviewRunId()).isNull();
        proofs.verify(restored.inspectionProof(), restored.modelPackage());
        var order = inOrder(guard, repository);
        order.verify(guard).requirePlanMaintenance(any(), any());
        order.verify(repository).findRepreviewInput("tenant", runId);
    }

    @Test
    void deniesAccessBeforeLoadingTheStoredPackage() {
        doThrow(new ModelSpecException("MODEL_SPEC_FORBIDDEN", "denied", ModelSpecException.Kind.FORBIDDEN))
            .when(guard).requirePlanMaintenance(any(), any());
        assertThatThrownBy(() -> service.repreviewRequest(runId, List.of())).isInstanceOf(ModelSpecException.class);
        verify(repository, never()).findRepreviewInput(any(), any());
    }

    @Test
    void expiredOrLegacyInputsGiveAnExplicitRecoveryAction() {
        when(repository.findRepreviewInput("tenant", runId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.repreviewRequest(runId, List.of())).isInstanceOfSatisfying(ModelSpecImportPreviewException.class,
            error -> assertThat(error.code()).isEqualTo("MODEL_IMPORT_PREVIEW_EXPIRED"));
        when(repository.findRepreviewInput("tenant", runId)).thenReturn(Optional.of(new StoredRepreviewInput(mapper.createObjectNode(), null)));
        assertThatThrownBy(() -> service.repreviewRequest(runId, List.of())).isInstanceOfSatisfying(ModelSpecImportPreviewException.class,
            error -> assertThat(error.code()).isEqualTo("MODEL_IMPORT_REPREVIEW_CONTEXT_UNAVAILABLE"));
    }
}
