package com.yuzhi.dts.platform.service.modeling;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
class ModelDataRegistrationServiceTest {
    @Test
    void rejectsAStaleModelBeforeRegisteringOrPublishingAnything() {
        var models=mock(ModelSpecApplicationService.class); var candidates=mock(ModelReleaseCandidateRepository.class);
        var access=mock(ModelSpecPlanWriteAccessPort.class); var registration=mock(CandidateQualityAssetRegistrationService.class);
        UUID id=UUID.randomUUID(), plan=UUID.randomUUID(); var model=mock(ModelSpecContract.ModelSpecView.class);
        when(model.planId()).thenReturn(plan); when(model.revision()).thenReturn(4); when(models.get("tenant", id)).thenReturn(model);
        when(access.canMaintain("tenant", plan, "actor")).thenReturn(true);
        var service=new ModelDataRegistrationService(models, candidates, access, registration);
        assertThatThrownBy(() -> service.register("tenant", "actor", id, new ModelDataRegistrationService.Command(UUID.randomUUID(), 1, 3, "a".repeat(64), UUID.randomUUID())))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, error -> assertThat(error.code()).isEqualTo("MODEL_DATA_REGISTRATION_STALE"));
        verifyNoInteractions(registration, candidates);
    }

    @Test
    void registersTheRequestedModelWithoutCompletingABatchTask() {
        var models = mock(ModelSpecApplicationService.class);
        var candidates = mock(ModelReleaseCandidateRepository.class);
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        var registration = mock(CandidateQualityAssetRegistrationService.class);
        UUID observationId = UUID.randomUUID(), id = UUID.randomUUID(), plan = UUID.randomUUID(), batchId = UUID.randomUUID(), datasetId = UUID.randomUUID();
        var model = mock(ModelSpecContract.ModelSpecView.class);
        when(model.planId()).thenReturn(plan);
        when(model.revision()).thenReturn(4);
        when(model.checksum()).thenReturn("checksum");
        when(models.get("tenant", id)).thenReturn(model);
        when(access.canMaintain("tenant", plan, "actor")).thenReturn(true);
        var batch = mock(ModelReleaseCandidateContract.CandidateView.class);
        var entry = mock(ModelReleaseCandidateContract.EntryView.class);
        when(entry.modelSpecId()).thenReturn(id);
        when(entry.revision()).thenReturn(4);
        when(entry.checksum()).thenReturn("checksum");
        when(batch.entries()).thenReturn(List.of(entry, mock(ModelReleaseCandidateContract.EntryView.class)));
        when(batch.planId()).thenReturn(plan);
        when(batch.version()).thenReturn(3);
        when(candidates.find("tenant", batchId)).thenReturn(Optional.of(batch));
        when(registration.ensureRegisteredForModel(batch, id, observationId)).thenReturn(List.of(datasetId));

        var service = new ModelDataRegistrationService(models, candidates, access, registration);
        assertThatThrownBy(() -> service.register("tenant", "actor", id,
            new ModelDataRegistrationService.Command(batchId, 3, 4, "checksum", null)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, e -> assertThat(e.code()).isEqualTo("MODEL_DATA_REGISTRATION_STALE"));
        verifyNoInteractions(registration);
        assertThat(service.register("tenant", "actor", id,
            new ModelDataRegistrationService.Command(batchId, 3, 4, "checksum", observationId))).containsExactly(datasetId);
        verify(access).requireOperation("tenant", List.of(id), "actor");
        verify(registration).ensureRegisteredForModel(batch, id, observationId);
        verifyNoMoreInteractions(registration);
    }
}
