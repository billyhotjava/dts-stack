package com.yuzhi.dts.platform.service.modeling.imports.classification;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.service.modeling.ModelClassificationPublishGate;
import com.yuzhi.dts.platform.service.modeling.ModelClassificationPublishGate.SourceClassification;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PlanSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanAuthorizationGuard;
import java.util.*;
import org.junit.jupiter.api.Test;

class ModelImportSourceClassificationServiceTest {
    private final ModelSpecImportPreviewRepository plans=mock(ModelSpecImportPreviewRepository.class);
    private final WarehousePlanAuthorizationGuard guard=mock(WarehousePlanAuthorizationGuard.class);
    private final WarehousePlanActorProvider actors=mock(WarehousePlanActorProvider.class);
    private final ModelClassificationPublishGate classifications=mock(ModelClassificationPublishGate.class);
    private final ModelImportSourceClassificationService service=new ModelImportSourceClassificationService(plans,guard,actors,classifications,"tenant");
    private final UUID planId=UUID.randomUUID(),bindingId=UUID.randomUUID();
    private final PlanSnapshot plan=mock(PlanSnapshot.class);
    private final WarehousePlanActor actor=new WarehousePlanActor("user","dept");
    private void plan() {
        when(plans.findPlan("tenant",planId)).thenReturn(Optional.of(plan));
        when(actors.currentActor()).thenReturn(actor);
    }
    @Test void authorizesThePlanBeforeReadingAnySourceAndDeduplicatesTheBatch() {
        plan();
        var evidence=new SourceClassification(bindingId,"v1","subject","SECRET",List.of());
        when(classifications.sourceClassification("tenant",planId,bindingId)).thenReturn(evidence);
        assertThat(service.inspect(planId,List.of(bindingId,bindingId))).containsExactly(evidence);
        var order=inOrder(guard,classifications);
        order.verify(guard).requirePlanRead(plan.header(),actor);
        order.verify(classifications).sourceClassification("tenant",planId,bindingId);
        verifyNoMoreInteractions(classifications);
    }
    @Test void unauthorizedPlanCannotReadEvenOneClassification() {
        plan();
        var header = plan.header();
        doThrow(new IllegalStateException("denied")).when(guard).requirePlanRead(header,actor);
        assertThatThrownBy(() -> service.inspect(planId,List.of(bindingId))).hasMessage("denied");
        verifyNoInteractions(classifications);
    }
    @Test void missingPlanCannotReadAClassification() {
        when(plans.findPlan("tenant",planId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.inspect(planId,List.of(bindingId))).isInstanceOf(ModelSpecImportPreviewException.class);
        verifyNoInteractions(guard,actors,classifications);
    }
    @Test void rejectsOversizedOrMalformedBatchesBeforeDatabaseAccess() {
        for(List<UUID> ids:List.of(Collections.nCopies(201,bindingId),Arrays.asList(bindingId,null))) {
            assertThatThrownBy(() -> service.inspect(planId,ids)).isInstanceOf(ModelSpecImportPreviewException.class);
        }
        verifyNoInteractions(plans,guard,actors,classifications);
    }
}
