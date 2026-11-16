package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionExecutionInputRepository.Selection;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleCommandReceiptRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.ModelRef;
import com.yuzhi.dts.platform.service.modeling.ModelStructureChangePlanService.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ModelStructureConfirmationServiceTest {
    private final ModelStructureChangePlanService plans=mock(ModelStructureChangePlanService.class);
    private final ModelStructureConfirmationCommitService commits=mock(ModelStructureConfirmationCommitService.class);
    private final ModelLifecycleRepository events=mock(ModelLifecycleRepository.class);
    private final ModelLifecycleCommandReceiptRepository hashes=mock(ModelLifecycleCommandReceiptRepository.class);
    private final ModelSpecApplicationService models=mock(ModelSpecApplicationService.class);
    private final ModelSpecPlanWriteAccessPort access=mock(ModelSpecPlanWriteAccessPort.class);
    private final ReleaseDutyResolver duties=mock(ReleaseDutyResolver.class);
    private final ModelStructureConfirmationService service=new ModelStructureConfirmationService(plans,commits,events,hashes,models,access,duties);
    private final UUID planId=UUID.randomUUID(),modelId=UUID.randomUUID();
    private final String hash="a".repeat(64);
    private final Request request=new Request("prod","warehouse",List.of(new Selection(UUID.randomUUID(),3,"b".repeat(64))));
    private final ModelStructureConfirmationService.Command command=new ModelStructureConfirmationService.Command(modelId,request,hash,"confirm-once","已核对该目标由本模型负责维护",true);

    @BeforeEach void authorize() {
        when(duties.currentDuties()).thenReturn(Set.of(DeliveryActorRole.RELEASE_OPERATOR));
        when(access.canMaintain("t",planId,"operator")).thenReturn(true);
        var model=mock(ModelSpecContract.ModelSpecView.class);when(model.planId()).thenReturn(planId);when(models.get("t",modelId)).thenReturn(model);
        when(hashes.payloadHash(any())).thenReturn(hash);
        when(events.findEvent("t",modelId,EventType.STRUCTURE_CONFIRMATION,command.idempotencyKey())).thenReturn(Optional.empty());
    }

    @Test void replayReturnsTheRecordedConfirmationBeforeAnyWarehouseProbe() {
        var event=mock(LifecycleEventView.class);UUID id=UUID.randomUUID();
        when(event.id()).thenReturn(id);when(event.modelSpecId()).thenReturn(modelId);when(event.details()).thenReturn(Map.of("payloadHash",hash));
        when(events.findEvent("t",modelId,EventType.STRUCTURE_CONFIRMATION,command.idempotencyKey())).thenReturn(Optional.of(event));
        var result=service.confirm("t","operator",planId,command);
        assertThat(result.confirmationId()).isEqualTo(id);assertThat(result.replayed()).isTrue();
        verifyNoInteractions(plans,commits);
    }

    @Test void aReusedCommandKeyDoesNotSilentlyAcceptDifferentConfirmationEvidence() {
        var event=mock(LifecycleEventView.class);when(event.details()).thenReturn(Map.of("payloadHash","different"));
        when(events.findEvent("t",modelId,EventType.STRUCTURE_CONFIRMATION,command.idempotencyKey())).thenReturn(Optional.of(event));
        assertThatThrownBy(()->service.confirm("t","operator",planId,command)).isInstanceOf(ModelSpecException.class)
            .extracting("code").isEqualTo("MODEL_STRUCTURE_CONFIRMATION_KEY_REUSED");
        verifyNoInteractions(plans,commits);
    }

    @Test void theCurrentObservationMustStillMatchTheReviewedPlanBeforeRecordingOwnership() {
        when(plans.preview("t","operator",planId,request)).thenReturn(new Plan(1,planId,"prod","warehouse","c".repeat(64),Instant.now(),Instant.now().plusSeconds(300),true,List.of()));
        assertThatThrownBy(()->service.confirm("t","operator",planId,command)).isInstanceOf(ModelSpecException.class)
            .extracting("code").isEqualTo("MODEL_STRUCTURE_CONFIRMATION_STALE");
        verifyNoInteractions(commits);
    }

    @Test void anUnownedOrChangedObjectCannotBeAdoptedJustByAcknowledgingTheCheckbox() {
        Entry entry=entry(false);
        when(plans.preview("t","operator",planId,request)).thenReturn(preview(entry));
        assertThatThrownBy(()->service.confirm("t","operator",planId,command)).isInstanceOf(ModelSpecException.class);
        verifyNoInteractions(commits);
    }

    @Test void onlyTheAuthorizedConfirmedObservedEntryIsCommitted() {
        Entry entry=entry(true);Plan preview=preview(entry);var expected=new ModelStructureConfirmationService.Result(UUID.randomUUID(),modelId,false);
        when(plans.preview("t","operator",planId,request)).thenReturn(preview);
        when(commits.commit("t","operator",planId,command,preview,entry,hash)).thenReturn(expected);
        assertThat(service.confirm("t","operator",planId,command)).isSameAs(expected);
        verify(commits).commit("t","operator",planId,command,preview,entry,hash);
    }

    @Test void readAccessAloneCannotConfirmOwnership() {
        when(duties.currentDuties()).thenReturn(Set.of());
        assertThatThrownBy(()->service.confirm("t","operator",planId,command)).isInstanceOf(ModelSpecException.class)
            .extracting("code").isEqualTo("MODEL_STRUCTURE_CONFIRMATION_FORBIDDEN");
        verifyNoInteractions(plans,commits);
    }

    private Entry entry(boolean allowed) {
        Entry entry=mock(Entry.class);when(entry.definition()).thenReturn(new ModelRef(modelId,2,"d".repeat(64)));
        when(entry.canConfirmOwnership()).thenReturn(allowed);return entry;
    }
    private Plan preview(Entry entry) { return new Plan(1,planId,"prod","warehouse",hash,Instant.now(),Instant.now().plusSeconds(300),true,List.of(entry)); }
}
