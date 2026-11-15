package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ModelIngestionTargetDeploymentTest {
    @Test
    void savedBindingUsesTheDeployedRevisionAfterModelAndImplementationDraftsChange() {
        var f = new Fixture();
        assertThat(f.service.validateForExecution("tenant", f.binding)).isEqualTo(f.binding);
        verify(f.snapshots).revision("tenant", new ModelSpecContract.ModelRevisionRef(f.id, 1));
    }

    @Test
    void selectingAModelWithANewerDraftResolvesItsAlreadyDeployedTable() {
        var f = new Fixture();
        assertThat(f.service.resolveForUser("tenant", "writer", f.id, "dev")).isEqualTo(f.binding);
    }

    @Test
    void legacyBindingWithoutPhysicalPinsKeepsItsOriginalShape() {
        var f = new Fixture();
        var legacy = f.binding.withoutPhysicalPin();
        assertThat(f.service.validateForExecution("tenant", legacy)).isEqualTo(legacy);
    }

    @Test
    void aReplacedPhysicalObjectIsRejectedBeforeWriting() {
        var f = new Fixture();
        when(f.table.objectId()).thenReturn(102L);
        f.reject("MODEL_INGESTION_TARGET_STALE");
    }

    @Test
    void aChangedPhysicalStructureIsRejectedBeforeWriting() {
        var f = new Fixture();
        when(f.observation.fingerprint()).thenReturn("changed");
        f.reject("MODEL_INGESTION_TARGET_STALE");
    }

    @Test
    void aNewPhysicalGenerationRequiresAnExplicitRebind() {
        var f = new Fixture();
        when(f.registration.physicalVersion()).thenReturn(UUID.randomUUID());
        f.reject("MODEL_INGESTION_TARGET_STALE");
    }

    @Test
    void aMissingPhysicalTableProducesAnActionableConflict() {
        var f = new Fixture();
        when(f.schemas.inspect(List.of("orders"))).thenReturn(Map.of());
        f.reject("MODEL_INGESTION_TARGET_STALE");
    }

    @Test
    void aPinnedBindingCannotFallBackToAnUnregisteredTarget() {
        var f = new Fixture();
        when(f.registry.targets(f.source, "warehouse", "ods", List.of("orders"))).thenReturn(List.of());
        f.reject("MODEL_INGESTION_TARGET_STALE");
    }

    @Test
    void anActiveRebuildStillBlocksTheHistoricalBinding() {
        var f = new Fixture();
        when(f.rebuilds.active("tenant", f.id)).thenReturn(true);
        f.reject("ODS_TARGET_REBUILDING");
        verifyNoInteractions(f.evidence);
    }

    @Test
    void archivingTheCurrentModelStillBlocksItsHistoricalBinding() {
        var f = new Fixture();
        when(f.current.status()).thenReturn(ModelSpecContract.ModelStatus.ARCHIVED);
        f.reject("MODEL_INGESTION_TARGET_ARCHIVED");
        verifyNoInteractions(f.evidence);
    }

    @Test
    void aHistoricalSnapshotWithTheWrongChecksumCannotSupplyColumns() {
        var f = new Fixture();
        when(f.deployed.checksum()).thenReturn("different");
        f.reject("MODEL_INGESTION_TARGET_STALE");
    }

    @Test
    void aMissingDeployedColumnCannotBeBorrowedFromTheNewDraft() {
        var f = new Fixture();
        when(f.physical.actualColumns()).thenReturn(List.of(
            new PhysicalRelationInspector.PhysicalColumn(1, "id", "bigint", false)));
        f.reject("MODEL_INGESTION_TARGET_STALE");
    }

    @Test
    void revokedBindingPermissionStillStopsSelectionBeforeReadingDeploymentFacts() {
        var f = new Fixture();
        when(f.access.ingestionBindable("tenant", List.of(f.id), "writer")).thenReturn(Set.of());
        assertThatThrownBy(() -> f.service.resolveForUser("tenant", "writer", f.id, "dev"))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                error -> assertThat(error.code()).isEqualTo("MODEL_INGESTION_TARGET_FORBIDDEN"));
        verifyNoInteractions(f.evidence);
    }

    @Test
    void invalidatedDeploymentEvidenceIsNotReplacedWithTheLatestDraft() {
        var f = new Fixture();
        var failure = new ModelReleaseCandidateException("MODEL_RELEASE_CURRENT_PHYSICAL_OBSERVATION_REQUIRED",
            "缺少有效建表记录", ModelReleaseCandidateException.Kind.UNPROCESSABLE);
        when(f.evidence.requireCurrentForModel(f.candidate, f.id, false)).thenThrow(failure);
        assertThatThrownBy(() -> f.service.validateForExecution("tenant", f.binding)).isSameAs(failure);
    }

    private static final class Fixture {
        final UUID id = UUID.randomUUID(), plan = UUID.randomUUID(), source = UUID.randomUUID();
        final UUID candidateId = UUID.randomUUID(), run = UUID.randomUUID(), generation = UUID.randomUUID();
        final ModelSpecReader snapshots = mock(ModelSpecReader.class);
        final ModelSpecContract.ModelSpecView current = mock(ModelSpecContract.ModelSpecView.class);
        final ModelSpecContract.ModelSpecView deployed = mock(ModelSpecContract.ModelSpecView.class);
        final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
        final ModelReleaseCandidateContract.CandidateView candidate = mock(ModelReleaseCandidateContract.CandidateView.class);
        final CandidatePublicationEvidenceRepository evidence = mock(CandidatePublicationEvidenceRepository.class);
        final CandidatePublicationEvidenceRepository.PublicationEntryEvidence physical =
            mock(CandidatePublicationEvidenceRepository.PublicationEntryEvidence.class);
        final OdsPreparationRepository registry = mock(OdsPreparationRepository.class);
        final OdsPreparationRepository.Target registration = mock(OdsPreparationRepository.Target.class);
        final OdsTargetSchemaInspector schemas = mock(OdsTargetSchemaInspector.class);
        final OdsTargetSchemaInspector.Observation observation = mock(OdsTargetSchemaInspector.Observation.class);
        final OdsSchemaDiff.Table table = mock(OdsSchemaDiff.Table.class);
        final OdsRebuildRepository rebuilds = mock(OdsRebuildRepository.class);
        final ModelIngestionTargetService service;
        final ModelIngestionTargetService.Target binding;

        Fixture() {
            when(current.id()).thenReturn(id);
            when(current.planId()).thenReturn(plan);
            when(current.modelType()).thenReturn(ModelSpecContract.ModelType.SOURCE);
            when(current.layer()).thenReturn(ModelSpecContract.Layer.ODS);
            when(current.revision()).thenReturn(2);
            when(current.checksum()).thenReturn("draft-model");
            when(snapshots.get("tenant", id)).thenReturn(current);
            when(snapshots.revision("tenant", new ModelSpecContract.ModelRevisionRef(id, 1))).thenReturn(deployed);
            when(deployed.id()).thenReturn(id);
            when(deployed.planId()).thenReturn(plan);
            when(deployed.modelType()).thenReturn(ModelSpecContract.ModelType.SOURCE);
            when(deployed.layer()).thenReturn(ModelSpecContract.Layer.ODS);
            when(deployed.revision()).thenReturn(1);
            when(deployed.checksum()).thenReturn("deployed-model");
            var key = mock(ModelSpecContract.ModelField.class);
            when(key.name()).thenReturn("id");
            when(key.role()).thenReturn(ModelSpecContract.FieldRole.KEY);
            var title = mock(ModelSpecContract.ModelField.class);
            when(title.name()).thenReturn("title");
            when(deployed.fields()).thenReturn(List.of(key, title));
            var implementations = mock(ModelLifecycleRepository.class);
            var implementation = mock(ModelLifecycleContract.ImplementationView.class);
            when(implementation.revision()).thenReturn(2);
            when(implementation.modelChecksum()).thenReturn("draft-model");
            when(implementation.implementationRevision()).thenReturn(9);
            when(implementation.implementationChecksum()).thenReturn("draft-implementation");
            when(implementations.findImplementation("tenant", id)).thenReturn(Optional.of(implementation));
            var candidates = mock(ModelReleaseCandidateRepository.class);
            var entry = mock(ModelReleaseCandidateContract.EntryView.class);
            when(entry.modelSpecId()).thenReturn(id);
            when(entry.revision()).thenReturn(1);
            when(entry.checksum()).thenReturn("deployed-model");
            when(candidate.id()).thenReturn(candidateId);
            when(candidate.planId()).thenReturn(plan);
            when(candidate.environment()).thenReturn("dev");
            when(candidate.executionTargetKey()).thenReturn("postgres-primary");
            when(candidate.entries()).thenReturn(List.of(entry));
            when(candidates.find("tenant", candidateId)).thenReturn(Optional.of(candidate));
            when(candidates.findLatestForIngestionTarget("tenant", plan, id, "dev")).thenReturn(Optional.of(candidate));
            when(access.ingestionBindable("tenant", List.of(id), "writer")).thenReturn(Set.of(id));
            when(physical.modelSpecId()).thenReturn(id);
            when(physical.modelRevision()).thenReturn(1);
            when(physical.modelChecksum()).thenReturn("deployed-model");
            when(physical.implementationRevision()).thenReturn(3);
            when(physical.implementationChecksum()).thenReturn("deployed-implementation");
            when(physical.relationType()).thenReturn(PhysicalRelationInspector.ExpectedRelationType.TABLE);
            when(physical.pipelineRunGroupId()).thenReturn(run);
            when(physical.databaseName()).thenReturn("warehouse");
            when(physical.schemaName()).thenReturn("ods");
            when(physical.identifier()).thenReturn("orders");
            when(physical.actualColumns()).thenReturn(List.of(
                new PhysicalRelationInspector.PhysicalColumn(1, "id", "bigint", false),
                new PhysicalRelationInspector.PhysicalColumn(2, "title", "character varying(120)", true)));
            when(evidence.requireCurrentForModel(candidate, id, false)).thenReturn(physical);
            var targets = mock(ModelExecutionTargetCatalogResolver.class);
            when(targets.resolve(candidate)).thenReturn(
                new ModelExecutionTargetCatalogResolver.ResolvedCatalogTarget("postgres-primary", source, "postgres"));
            when(registration.tenantId()).thenReturn("tenant");
            when(registration.modelId()).thenReturn(id);
            when(registration.executionTargetKey()).thenReturn("postgres-primary");
            when(registration.objectId()).thenReturn(101L);
            when(registration.fingerprint()).thenReturn("fingerprint");
            when(registration.physicalVersion()).thenReturn(generation);
            when(registry.targets(source, "warehouse", "ods", List.of("orders"))).thenReturn(List.of(registration));
            when(table.objectId()).thenReturn(101L);
            when(observation.structure()).thenReturn(table);
            when(observation.fingerprint()).thenReturn("fingerprint");
            when(schemas.inspect(List.of("orders"))).thenReturn(Map.of("orders", observation));
            service = new ModelIngestionTargetService(mock(ModelSpecApplicationService.class), implementations,
                candidates, evidence, targets, access);
            ReflectionTestUtils.setField(service, "snapshots", snapshots);
            ReflectionTestUtils.setField(service, "odsTargets", registry);
            ReflectionTestUtils.setField(service, "schemas", schemas);
            ReflectionTestUtils.setField(service, "rebuilds", rebuilds);
            binding = new ModelIngestionTargetService.Target(1, id, 1, "deployed-model", 3,
                "deployed-implementation", "dev", candidateId, run, source, "warehouse", "ods", "orders",
                List.of(new ModelIngestionTargetService.Column("id", "bigint", false, true),
                    new ModelIngestionTargetService.Column("title", "varchar(120)", true, false)),
                101L, generation);
        }

        void reject(String code) {
            assertThatThrownBy(() -> service.validateForExecution("tenant", binding))
                .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                    error -> assertThat(error.code()).isEqualTo(code));
        }
    }
}
