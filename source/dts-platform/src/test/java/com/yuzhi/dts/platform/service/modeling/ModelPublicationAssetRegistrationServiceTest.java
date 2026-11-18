package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository.PublicationEntryEvidence;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository.PublishedModelBinding;
import com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository.*;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.serving.CatalogModelServingService;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ModelPublicationAssetRegistrationServiceTest {
    private final ObjectMapper mapper = mock(ObjectMapper.class);
    private final ModelAssetRegistrationTaskRepository tasks = mock(ModelAssetRegistrationTaskRepository.class);
    private final ModelRegistrationTargetService targets = mock(ModelRegistrationTargetService.class);
    private final CandidatePublicationRepository publications = mock(CandidatePublicationRepository.class);
    private final CatalogModelServingService serving = mock(CatalogModelServingService.class);
    private final ModelPublicationAssetObservationAdapter observations = mock(ModelPublicationAssetObservationAdapter.class);
    private final ModelPublicationAssetRegistrationService service =
        new ModelPublicationAssetRegistrationService(mapper, tasks, targets, publications, serving, observations);
    private final UUID candidateId = UUID.randomUUID(), planId = UUID.randomUUID(), modelId = UUID.randomUUID(),
        releaseId = UUID.randomUUID(), assetId = UUID.randomUUID();
    private final Instant at = Instant.parse("2026-11-16T05:00:00Z");
    private final CandidateView candidate = mock(CandidateView.class);
    private final ModelSpecView model = mock(ModelSpecView.class);
    private final ImplementationView implementation = mock(ImplementationView.class);
    private final LifecycleEventView release = mock(LifecycleEventView.class);
    private final PublicationEntryEvidence evidence = mock(PublicationEntryEvidence.class);
    private final ModelPublicationAssetRegistrationService.Publication unit =
        new ModelPublicationAssetRegistrationService.Publication(evidence, model, implementation, release);

    private ModelPublicationAssetRegistrationService.Payload payload() {
        when(candidate.id()).thenReturn(candidateId);
        when(candidate.tenantId()).thenReturn("tenant");
        when(candidate.planId()).thenReturn(planId);
        when(candidate.environment()).thenReturn("prod");
        when(candidate.version()).thenReturn(10);
        when(model.id()).thenReturn(modelId);
        when(release.id()).thenReturn(releaseId);
        return new ModelPublicationAssetRegistrationService.Payload(1, candidate, "publisher", List.of(unit), at);
    }

    @Test void queuesTheFixedPublicationWithoutCallingTheCatalog() throws Exception {
        payload();
        when(mapper.writeValueAsString(any())).thenReturn("{\"schemaVersion\":1}");
        service.enqueue(candidate, "publisher", List.of(unit), at);
        var captured = ArgumentCaptor.forClass(ModelPublicationAssetRegistrationService.Payload.class);
        verify(mapper).writeValueAsString(captured.capture());
        assertThat(captured.getValue().candidate()).isSameAs(candidate);
        assertThat(captured.getValue().units()).containsExactly(unit);
        assertThat(captured.getValue().actorId()).isEqualTo("publisher");
        verify(tasks).enqueuePublication("tenant", candidateId, 10, planId, "prod", "{\"schemaVersion\":1}", at);
        verifyNoInteractions(targets, publications, serving, observations);
    }

    @Test void registersAndProjectsOnlyTheStoredModelAndImplementation() {
        var payload = payload();
        var target = mock(ModelExecutionTargetCatalogResolver.ResolvedCatalogTarget.class);
        when(publications.isLatestPublication(candidate, List.of(releaseId))).thenReturn(true);
        when(targets.forPublication(candidate, evidence)).thenReturn(target);
        var binding = new PublishedModelBinding(modelId, releaseId, 2, "model.project.budget",
            "budget", "a".repeat(64), "b".repeat(64), assetId);
        when(publications.registerModel(candidate, target, evidence, model, release, "publisher", at)).thenReturn(binding);
        service.register(payload);
        var order = inOrder(publications, targets, observations, serving);
        order.verify(publications).isLatestPublication(candidate, List.of(releaseId));
        order.verify(targets).forPublication(candidate, evidence);
        order.verify(publications).registerModel(candidate, target, evidence, model, release, "publisher", at);
        order.verify(observations).observePublishedAsset(candidate, target, evidence, model, binding, at);
        order.verify(serving).projectLatestPublication(candidate, model, implementation, target, assetId);
        order.verify(serving).promoteSuccessfulServing(candidate, model, implementation, target, assetId);
    }

    @Test void supersededOrWithdrawnVersionCannotTouchTheCatalog() {
        var payload = payload();
        assertThatThrownBy(() -> service.register(payload))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, error ->
                assertThat(error.code()).isEqualTo("MODEL_ASSET_PUBLICATION_SUPERSEDED"));
        verifyNoInteractions(targets, observations, serving);
        verify(publications, never()).registerModel(any(), any(), any(), any(), any(), anyString(), any());
    }

    @Test void aTaskCannotConsumeAnotherTenantsPublicationSnapshot() throws Exception {
        var payload = payload();
        when(mapper.readValue("fixed", ModelPublicationAssetRegistrationService.Payload.class)).thenReturn(payload);
        var task = new TaskView(UUID.randomUUID(), "other-tenant", candidateId, 10, planId, "prod",
            State.PENDING, 0, null, null, at, null, at, com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository.RegistrationPhase.PHYSICAL_DISCOVERY);
        assertThatThrownBy(() -> service.read(task, "fixed")).hasMessageContaining("does not match its task");
        verifyNoInteractions(targets, publications, serving, observations);
    }

    @Test void publicationScopeAndPayloadAreBoundedBeforeEnqueue() throws Exception {
        payload();
        assertThatThrownBy(() -> service.enqueue(candidate, "publisher", Collections.nCopies(201, unit), at))
            .isInstanceOf(IllegalArgumentException.class);
        when(mapper.writeValueAsString(any())).thenReturn("x".repeat(8 * 1024 * 1024 + 1));
        assertThatThrownBy(() -> service.enqueue(candidate, "publisher", List.of(unit), at))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("8 MiB");
        verifyNoInteractions(tasks, targets, publications, serving, observations);
    }
}
