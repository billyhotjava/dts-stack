package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository.*;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class ModelAssetRegistrationAttemptServiceTest {
    final ModelAssetRegistrationTaskRepository tasks = mock(ModelAssetRegistrationTaskRepository.class);
    final ModelReleaseCandidateRepository candidates = mock(ModelReleaseCandidateRepository.class);
    final CandidateQualityAssetRegistrationService registration = mock(CandidateQualityAssetRegistrationService.class);
    final ModelingExecutionAuthorization authorization = mock(ModelingExecutionAuthorization.class);
    final ModelPublicationAssetRegistrationService publicationRegistration = mock(ModelPublicationAssetRegistrationService.class);
    final ModelAssetRegistrationAttemptService service = new ModelAssetRegistrationAttemptService(tasks, candidates, registration, authorization, publicationRegistration);
    final TaskView task = new TaskView(UUID.randomUUID(), "tenant", UUID.randomUUID(), 6, UUID.randomUUID(), "prod", State.PENDING, 0, null, null, Instant.now(), null, Instant.now(), com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository.RegistrationPhase.PHYSICAL_DISCOVERY);

    @Test void staleAttemptCannotReadOrWriteAssets() {
        service.register(task, 1);
        var order = inOrder(candidates, tasks);
        order.verify(candidates).lockPlanForCandidate("tenant", task.planId());
        order.verify(tasks).lockAttempt(task, 1);
        verifyNoInteractions(registration, authorization, publicationRegistration);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = DeliveryStatus.class, names = {"BUILT", "QUALITY_PASSED"})
    void successfulRegistrationUsesTheBuildInitiatorAndClosesTheSameAttempt(DeliveryStatus status) {
        var candidate = mock(CandidateView.class);
        var identity = mock(ModelingIdentityService.Scope.class);
        when(tasks.lockAttempt(task, 1)).thenReturn(true);
        when(tasks.findBuildInitiatorVersion("tenant", task.candidateId(), 6)).thenReturn(Optional.of(5));
        when(candidates.find("tenant", task.candidateId())).thenReturn(Optional.of(candidate));
        when(candidate.status()).thenReturn(status);
        when(authorization.candidate("tenant", task.candidateId(), 5, "BUILDING")).thenReturn(identity);
        when(tasks.markSucceeded(eq(task), eq(1), any())).thenReturn(true);
        service.register(task, 1);
        var order = inOrder(registration, tasks, identity);
        order.verify(tasks).lockAttempt(task, 1);
        order.verify(tasks).findBuildInitiatorVersion("tenant", task.candidateId(), 6);
        order.verify(registration).ensureRegistered(candidate);
        order.verify(tasks).markSucceeded(eq(task), eq(1), any());
        order.verify(identity).close();
    }
    @Test void publicationConsumesItsFixedPayloadWithoutTakingTheModelingPlanLock() {
        UUID modelId = UUID.randomUUID();
        var model = mock(ModelSpecContract.ModelSpecView.class);
        when(model.id()).thenReturn(modelId);
        var payload = new ModelPublicationAssetRegistrationService.Payload(1, mock(CandidateView.class), "publisher",
            List.of(new ModelPublicationAssetRegistrationService.Publication(null, model, null, null)), Instant.now());
        when(tasks.publicationPayload(task)).thenReturn(Optional.of("fixed"));
        when(tasks.lockAttempt(task, 1)).thenReturn(true);
        when(publicationRegistration.read(task, "fixed")).thenReturn(payload);
        when(tasks.lockPublicationScope(task)).thenReturn(true);
        var identity = mock(ModelingIdentityService.Scope.class);
        when(authorization.actor("tenant", "publisher", List.of(modelId))).thenReturn(identity);
        when(tasks.markSucceeded(eq(task), eq(1), any())).thenReturn(true);
        service.register(task, 1);
        var order = inOrder(tasks, publicationRegistration, identity);
        order.verify(tasks).lockPublicationScope(task);
        order.verify(tasks).lockAttempt(task, 1);
        order.verify(publicationRegistration).register(payload);
        order.verify(tasks).markSucceeded(eq(task), eq(1), any());
        order.verify(identity).close();
        verifyNoInteractions(candidates, registration);
    }

    @Test void busyPublicationWaitsWithoutConsumingItsRegistrationAttempt() {
        when(tasks.publicationPayload(task)).thenReturn(Optional.of("fixed"));
        service.register(task, 1);
        verify(tasks).deferBusyPublication(eq(task), eq(1), any());
        verify(tasks, never()).lockAttempt(any(), anyInt());
        verify(tasks, never()).markSucceeded(any(), anyInt(), any());
        verifyNoInteractions(candidates, registration, publicationRegistration, authorization);
    }

    @Test void missingInitiatorCannotRegister() {
        var candidate = mock(CandidateView.class);
        when(tasks.lockAttempt(task, 1)).thenReturn(true);
        when(candidates.find("tenant", task.candidateId())).thenReturn(Optional.of(candidate));
        when(candidate.status()).thenReturn(DeliveryStatus.BUILT);
        assertThatThrownBy(() -> service.register(task, 1)).isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(registration, authorization, publicationRegistration);
    }
}
