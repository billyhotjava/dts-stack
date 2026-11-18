package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelCatalogOutputEvidenceService;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CatalogModelOutputQueryServiceTest {
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final ModelModuleFactsRepository facts = mock(ModelModuleFactsRepository.class);
    private final CatalogDatasetRepository datasets = mock(CatalogDatasetRepository.class);
    private final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
    private final ModelMaterializationProperties properties = new ModelMaterializationProperties();
    private final ModelReleaseCandidateRepository candidates = mock(ModelReleaseCandidateRepository.class);
    private final ModelAssetRegistrationTaskRepository tasks = mock(ModelAssetRegistrationTaskRepository.class);
    private final CatalogModelOutputQueryService service =
        new CatalogModelOutputQueryService(
            new ModelCatalogOutputEvidenceService(models, facts, access, properties, candidates, tasks), datasets);
    private final UUID modelId = UUID.randomUUID(), planId = UUID.randomUUID(), sourceId = UUID.randomUUID();
    private final UUID observationId = UUID.randomUUID();
    private final UUID candidateId = UUID.randomUUID(), runGroup = UUID.randomUUID(), datasetId = UUID.randomUUID();
    private final ModelRef modelRef = new ModelRef(modelId, 2, "model-hash");
    private final ImplementationRef impl = new ImplementationRef(UUID.randomUUID(), 3, "impl-hash", "DBT_MANAGED");
    private final Scope scope = new Scope(modelRef, "prod", properties.getExecutionTargetKey(), null);

    @BeforeEach
    void model() {
        var model = mock(ModelSpecView.class);
        when(model.id()).thenReturn(modelId);
        when(model.planId()).thenReturn(planId);
        when(model.revision()).thenReturn(2);
        when(model.checksum()).thenReturn("model-hash");
        when(models.get("tenant", modelId)).thenReturn(model);
    }

    @Test
    void verifiedPhysicalIdentityFindsTheAssetWithoutALegacyCandidate() {
        observe(null, PhysicalTarget.observed("tenant", "prod", "postgres", sourceId, "warehouse", "dwd", "orders", 42L), impl);
        dataset(sourceId);

        var result = service.current("tenant", "reader", modelId, "prod", null);

        assertThat(result.state()).isEqualTo(CatalogModelOutputQueryService.OutputState.REGISTERED);
        assertThat(result.datasetId()).isEqualTo(datasetId);
        verifyNoInteractions(candidates, tasks);
    }

    @Test
    void outdatedImplementationDoesNotExposeAnExistingAssetOrRegistrationAction() {
        var result = service.current("tenant", "editor", modelId, "prod", candidateId);

        assertThat(result.state()).isEqualTo(CatalogModelOutputQueryService.OutputState.UNVERIFIED);
        assertThat(result.datasetId()).isNull();
        assertThat(result.registration()).isNull();
        verifyNoInteractions(datasets, candidates, tasks);
    }

    @Test
    void historicalAssetUsesOnlyTheObservedBuildAndThePinnedModel() {
        observe(candidateId, null, impl);
        candidate();
        var result = service.current("tenant", "reader", modelId, "prod", candidateId);
        assertThat(result.state()).isEqualTo(CatalogModelOutputQueryService.OutputState.IDENTITY_UNAVAILABLE);
        assertThat(result.registration()).isNull();
        verifyNoInteractions(datasets);
    }

    @Test
    void commandPinsTheObservationDisplayedToTheActor() {
        observe(candidateId, PhysicalTarget.observed("tenant", "prod", "postgres", sourceId, "warehouse", "dwd", "orders", 42L), impl);
        var candidate = candidate();
        when(candidate.status()).thenReturn(DeliveryStatus.BUILT);
        when(access.canEdit("tenant", modelId, "editor")).thenReturn(true);
        when(access.canMaintain("tenant", planId, "editor")).thenReturn(true);
        var result = service.current("tenant", "editor", modelId, "prod", candidateId);
        assertThat(result.registration().observationId()).isEqualTo(observationId);
        assertThat(result.state()).isEqualTo(CatalogModelOutputQueryService.OutputState.UNREGISTERED);
    }

    @Test
    void failedRegistrationOnTheCurrentBuildRetainsItsRetryAndError() {
        observe(candidateId, PhysicalTarget.observed("tenant", "prod", "postgres", sourceId, "warehouse", "dwd", "orders", 42L), impl);
        candidate();
        var task = mock(ModelAssetRegistrationTaskRepository.TaskView.class);
        UUID taskId = UUID.randomUUID();
        when(task.id()).thenReturn(taskId);
        when(task.state()).thenReturn(ModelAssetRegistrationTaskRepository.State.FAILED);
        when(task.lastErrorMessage()).thenReturn("登记失败");
        when(tasks.findByCandidate("tenant", candidateId)).thenReturn(Optional.of(task));
        when(access.canEdit("tenant", modelId, "editor")).thenReturn(true);
        when(access.canMaintain("tenant", planId, "editor")).thenReturn(true);
        var output = service.current("tenant", "editor", modelId, "prod", null);
        assertThat(output.task().id()).isEqualTo(taskId);
        assertThat(output.task().errorMessage()).isEqualTo("登记失败");
        assertThat(output.task().canRetry()).isTrue();
        assertThat(output.registration()).isNull();
    }

    @Test
    void historicalOperationalOutputWithoutSourceIdentityCannotAttachANameMatchedAsset() {
        observe(null, null, impl);

        var result = service.current("tenant", "editor", modelId, "prod", null);

        assertThat(result.state()).isEqualTo(CatalogModelOutputQueryService.OutputState.IDENTITY_UNAVAILABLE);
        assertThat(result.datasetId()).isNull();
        assertThat(result.registration()).isNull();
        verifyNoInteractions(datasets, candidates, tasks);
    }

    private void observe(UUID deploymentId, PhysicalTarget physical, ImplementationRef implementation) {
        when(facts.currentOutput("tenant", scope)).thenReturn(Optional.of(new Structure(observationId, deploymentId,
            runGroup, modelRef, implementation, physical, "TABLE", true, true, true, "columns", null, Instant.now(), null)));
    }

    private void dataset(UUID source) {
        var dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setSourceId(source);
        when(datasets.findUniqueByPhysicalLocator(source, "dwd", "orders")).thenReturn(Optional.of(dataset));
    }

    private CandidateView candidate() {
        var candidate = mock(CandidateView.class);
        var entry = mock(EntryView.class);
        when(entry.modelSpecId()).thenReturn(modelId);
        when(entry.revision()).thenReturn(modelRef.revision());
        when(entry.checksum()).thenReturn(modelRef.checksum());
        when(candidate.id()).thenReturn(candidateId);
        when(candidate.planId()).thenReturn(planId);
        when(candidate.environment()).thenReturn(scope.environment());
        when(candidate.executionTargetKey()).thenReturn(scope.executionTargetKey());
        when(candidate.status()).thenReturn(DeliveryStatus.PUBLISHED);
        when(candidate.entries()).thenReturn(List.of(entry));
        when(candidates.find("tenant", candidateId)).thenReturn(Optional.of(candidate));
        return candidate;
    }
}
