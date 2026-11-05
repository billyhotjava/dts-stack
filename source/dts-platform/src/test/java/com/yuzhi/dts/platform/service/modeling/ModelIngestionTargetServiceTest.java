package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.repository.modeling.*;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelIngestionTargetServiceTest {
    @Test
    void executionCannotResolveAcrossEnvironmentsWhenTheBindingOmitsItsEnvironment() {
        var models = mock(ModelSpecApplicationService.class);
        var candidates = mock(ModelReleaseCandidateRepository.class);
        var service = new ModelIngestionTargetService(models, mock(ModelLifecycleRepository.class), candidates,
            mock(CandidatePublicationEvidenceRepository.class), mock(ModelExecutionTargetCatalogResolver.class), mock(ModelSpecPlanWriteAccessPort.class));
        var target = new ModelIngestionTargetService.Target(1, UUID.randomUUID(), 1, "model", 1, "implementation", null,
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "warehouse", "ods", "orders", List.of());
        assertThatThrownBy(() -> service.validateForExecution("tenant", target))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                error -> assertThat(error.code()).isEqualTo("MODEL_INGESTION_TARGET_INVALID"));
        verifyNoInteractions(models, candidates);
    }
    @Test
    void resolvesExactModelCandidateWithoutThePlanWorkbenchTwoRowLimit() {
        var models = mock(ModelSpecApplicationService.class);
        var model = mock(ModelSpecContract.ModelSpecView.class);
        var implementation = mock(ModelLifecycleContract.ImplementationView.class);
        var candidate = mock(ModelReleaseCandidateContract.CandidateView.class);
        var entry = mock(ModelReleaseCandidateContract.EntryView.class);
        var physical = mock(CandidatePublicationEvidenceRepository.PublicationEntryEvidence.class);
        var implementations = mock(ModelLifecycleRepository.class);
        var candidates = mock(ModelReleaseCandidateRepository.class);
        var evidence = mock(CandidatePublicationEvidenceRepository.class);
        var targets = mock(ModelExecutionTargetCatalogResolver.class);
        var target = mock(ModelExecutionTargetCatalogResolver.ResolvedCatalogTarget.class);
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        var id = UUID.randomUUID(); var plan = UUID.randomUUID(); var implementationId = UUID.randomUUID();
        when(models.get("tenant", id)).thenReturn(model);
        when(model.planId()).thenReturn(plan); when(model.modelType()).thenReturn(ModelSpecContract.ModelType.SOURCE);
        when(model.layer()).thenReturn(ModelSpecContract.Layer.ODS); when(model.revision()).thenReturn(3);
        when(model.checksum()).thenReturn("model-checksum"); when(model.fields()).thenReturn(List.of());
        when(access.canMaintain("tenant", plan, "writer")).thenReturn(true);
        when(access.canEdit("tenant", id, "writer")).thenReturn(true);
        when(implementations.findImplementation("tenant", id)).thenReturn(java.util.Optional.of(implementation));
        when(implementation.id()).thenReturn(implementationId); when(implementation.revision()).thenReturn(3);
        when(implementation.modelChecksum()).thenReturn("model-checksum");
        when(implementation.implementationRevision()).thenReturn(2); when(implementation.implementationChecksum()).thenReturn("implementation-checksum");
        when(candidates.findLatestForIngestionTarget("tenant", plan, id, 3, "model-checksum", implementationId, 2,
            "implementation-checksum", "dev")).thenReturn(java.util.Optional.of(candidate));
        when(candidate.planId()).thenReturn(plan); when(candidate.environment()).thenReturn("dev");
        when(candidate.entries()).thenReturn(List.of(entry)); when(entry.modelSpecId()).thenReturn(id);
        when(entry.revision()).thenReturn(3); when(entry.checksum()).thenReturn("model-checksum");
        when(entry.implementationId()).thenReturn(implementationId);
        when(evidence.requireCurrentForModel(candidate, id, false)).thenReturn(physical);
        when(physical.modelSpecId()).thenReturn(id); when(physical.implementationRevision()).thenReturn(2);
        when(physical.implementationChecksum()).thenReturn("implementation-checksum");
        when(physical.relationType()).thenReturn(PhysicalRelationInspector.ExpectedRelationType.TABLE);
        when(physical.identifier()).thenReturn("orders"); when(targets.resolve(candidate)).thenReturn(target);
        var service = new ModelIngestionTargetService(models, implementations, candidates, evidence, targets, access);
        assertThat(service.resolveForUser("tenant", "writer", id, "dev").tableName()).isEqualTo("orders");
        verify(candidates, never()).listForWorkbench(anyString(), any());
        when(physical.implementationRevision()).thenReturn(1);
        assertThatThrownBy(() -> service.resolveForUser("tenant", "writer", id, "dev"))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                error -> assertThat(error.code()).isEqualTo("MODEL_INGESTION_TARGET_STALE"));
    }
    @Test
    void checksPlanPermissionBeforeResolvingAnIngestionTarget() {
        var models = mock(ModelSpecApplicationService.class);
        var model = mock(ModelSpecContract.ModelSpecView.class);
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        var candidates = mock(ModelReleaseCandidateRepository.class);
        var id = UUID.randomUUID(); var plan = UUID.randomUUID();
        when(models.get("tenant", id)).thenReturn(model); when(model.planId()).thenReturn(plan);
        var service = new ModelIngestionTargetService(models, mock(ModelLifecycleRepository.class), candidates,
            mock(CandidatePublicationEvidenceRepository.class), mock(ModelExecutionTargetCatalogResolver.class), access);
        assertThatThrownBy(() -> service.resolveForUser("tenant", "reader", id, "dev"))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, error -> assertThat(error.code()).isEqualTo("MODEL_INGESTION_TARGET_FORBIDDEN"));
        verifyNoInteractions(candidates);
    }
    @Test
    void refusesNonOdsModelsAndNeverRewritesTheirTarget() {
        var models = mock(ModelSpecApplicationService.class);
        var model = mock(ModelSpecContract.ModelSpecView.class); var id = UUID.randomUUID();
        when(models.get("tenant", id)).thenReturn(model); when(model.modelType()).thenReturn(ModelSpecContract.ModelType.FACT);
        var candidates = mock(ModelReleaseCandidateRepository.class);
        var service = new ModelIngestionTargetService(models, mock(ModelLifecycleRepository.class), candidates,
            mock(CandidatePublicationEvidenceRepository.class), mock(ModelExecutionTargetCatalogResolver.class), mock(ModelSpecPlanWriteAccessPort.class));
        var snapshots = mock(ModelSpecReader.class);
        when(snapshots.get("tenant",id)).thenReturn(model);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"snapshots",snapshots);
        var target = new ModelIngestionTargetService.Target(1, id, 1, "a".repeat(64), 1, "b".repeat(64), "dev", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "warehouse", "ods", "orders", List.of());
        assertThatThrownBy(() -> service.validateForExecution("tenant", target))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, error -> assertThat(error.code()).isEqualTo("MODEL_INGESTION_TARGET_REQUIRES_ODS"));
        verifyNoInteractions(candidates);
    }

    @Test
    void executionKeepsTheBoundStructureCandidateWhenANewerTrialUsesTheSameTable() {
        var fixture = new BoundTargetFixture();
        var laterTrial = fixture.candidate(UUID.randomUUID());
        when(fixture.candidates.findLatestForModelCurrentRevision("tenant", fixture.plan, fixture.id, 3,
            "model-checksum", "dev")).thenReturn(java.util.Optional.of(laterTrial));

        assertThat(fixture.service.validateForExecution("tenant", fixture.binding)).isEqualTo(fixture.binding);
        verify(fixture.candidates).find("tenant", fixture.boundCandidateId);
    }

    @Test
    void executionCannotReplaceAMissingBoundCandidateWithTheLatestCandidate() {
        var fixture = new BoundTargetFixture();
        when(fixture.candidates.find("tenant", fixture.boundCandidateId)).thenReturn(java.util.Optional.empty());

        assertThatThrownBy(() -> fixture.service.validateForExecution("tenant", fixture.binding))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                error -> assertThat(error.kind()).isEqualTo(ModelReleaseCandidateException.Kind.CONFLICT));
    }

    @Test
    void executionRejectsAnArchivedModelEvenWhenAllSavedBindingPinsStillMatch() {
        var fixture = new BoundTargetFixture();
        assertThat(fixture.service.validateForExecution("tenant", fixture.binding)).isEqualTo(fixture.binding);
        when(fixture.model.status()).thenReturn(ModelSpecContract.ModelStatus.ARCHIVED);
        clearInvocations(fixture.candidates);

        assertThatThrownBy(() -> fixture.service.validateForExecution("tenant", fixture.binding))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                error -> assertThat(error.code()).isEqualTo("MODEL_INGESTION_TARGET_ARCHIVED"));
        verifyNoInteractions(fixture.candidates);
    }

    /** The physical table and model pins are unchanged; only a later release identity differs. */
    private static final class BoundTargetFixture {
        final UUID id = UUID.randomUUID();
        final UUID plan = UUID.randomUUID();
        final UUID implementationId = UUID.randomUUID();
        final UUID boundCandidateId = UUID.randomUUID();
        final UUID runGroup = UUID.randomUUID();
        final UUID sourceId = UUID.randomUUID();
        final ModelReleaseCandidateRepository candidates = mock(ModelReleaseCandidateRepository.class);
        final ModelSpecContract.ModelSpecView model = mock(ModelSpecContract.ModelSpecView.class);
        final ModelIngestionTargetService service;
        final ModelIngestionTargetService.Target binding;

        BoundTargetFixture() {
            var models = mock(ModelSpecApplicationService.class);
            var snapshots = mock(ModelSpecReader.class);
            var implementation = mock(ModelLifecycleContract.ImplementationView.class);
            var implementations = mock(ModelLifecycleRepository.class);
            var evidence = mock(CandidatePublicationEvidenceRepository.class);
            var physical = mock(CandidatePublicationEvidenceRepository.PublicationEntryEvidence.class);
            var targets = mock(ModelExecutionTargetCatalogResolver.class);
            var target = mock(ModelExecutionTargetCatalogResolver.ResolvedCatalogTarget.class);
            when(model.id()).thenReturn(id);
            when(model.planId()).thenReturn(plan);
            when(model.modelType()).thenReturn(ModelSpecContract.ModelType.SOURCE);
            when(model.layer()).thenReturn(ModelSpecContract.Layer.ODS);
            when(model.revision()).thenReturn(3);
            when(model.checksum()).thenReturn("model-checksum");
            when(model.fields()).thenReturn(List.of());
            when(snapshots.get("tenant", id)).thenReturn(model);
            when(implementation.id()).thenReturn(implementationId);
            when(implementation.revision()).thenReturn(3);
            when(implementation.modelChecksum()).thenReturn("model-checksum");
            when(implementation.implementationRevision()).thenReturn(2);
            when(implementation.implementationChecksum()).thenReturn("implementation-checksum");
            when(implementations.findImplementation("tenant", id)).thenReturn(java.util.Optional.of(implementation));
            var bound = candidate(boundCandidateId);
            when(candidates.find("tenant", boundCandidateId)).thenReturn(java.util.Optional.of(bound));
            when(candidates.findLatestForModelCurrentRevision("tenant", plan, id, 3, "model-checksum", "dev"))
                .thenReturn(java.util.Optional.of(bound));
            when(physical.modelSpecId()).thenReturn(id);
            when(physical.implementationRevision()).thenReturn(2);
            when(physical.implementationChecksum()).thenReturn("implementation-checksum");
            when(physical.relationType()).thenReturn(PhysicalRelationInspector.ExpectedRelationType.TABLE);
            when(physical.pipelineRunGroupId()).thenReturn(runGroup);
            when(physical.databaseName()).thenReturn("warehouse");
            when(physical.schemaName()).thenReturn("ods");
            when(physical.identifier()).thenReturn("orders");
            when(evidence.requireCurrentForModel(any(ModelReleaseCandidateContract.CandidateView.class), eq(id), eq(false)))
                .thenReturn(physical);
            when(target.sourceId()).thenReturn(sourceId);
            when(targets.resolve(any(ModelReleaseCandidateContract.CandidateView.class))).thenReturn(target);
            service = new ModelIngestionTargetService(models, implementations, candidates, evidence, targets,
                mock(ModelSpecPlanWriteAccessPort.class));
            org.springframework.test.util.ReflectionTestUtils.setField(service, "snapshots", snapshots);
            binding = new ModelIngestionTargetService.Target(1, id, 3, "model-checksum", 2,
                "implementation-checksum", "dev", boundCandidateId, runGroup, sourceId,
                "warehouse", "ods", "orders", List.of());
        }

        ModelReleaseCandidateContract.CandidateView candidate(UUID candidateId) {
            var candidate = mock(ModelReleaseCandidateContract.CandidateView.class);
            var entry = mock(ModelReleaseCandidateContract.EntryView.class);
            when(candidate.id()).thenReturn(candidateId);
            when(candidate.tenantId()).thenReturn("tenant");
            when(candidate.planId()).thenReturn(plan);
            when(candidate.environment()).thenReturn("dev");
            when(candidate.executionTargetKey()).thenReturn("postgres-primary");
            when(entry.modelSpecId()).thenReturn(id);
            when(entry.revision()).thenReturn(3);
            when(entry.checksum()).thenReturn("model-checksum");
            when(entry.implementationId()).thenReturn(implementationId);
            when(candidate.entries()).thenReturn(List.of(entry));
            return candidate;
        }
    }
}
