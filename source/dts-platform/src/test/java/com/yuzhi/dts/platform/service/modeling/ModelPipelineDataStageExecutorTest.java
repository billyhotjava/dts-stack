package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetRegistrationService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.UpstreamDataset;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.OrchestrationStage;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.StageKind;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.CatalogBoundReadService;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

class ModelPipelineDataStageExecutorTest {

    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final CatalogDatasetRepository datasets = mock(CatalogDatasetRepository.class);
    private final CatalogBoundReadService reads = mock(CatalogBoundReadService.class);

    private final ModelPipelineDataStageExecutor service = new ModelPipelineDataStageExecutor(models, null, null,
        datasets, null, null, null, null, null, null, null, null, reads, null, null, null, null);

    @Test
    void springWiresTheAuthoritativeAccessServiceAlongsideThePlanAdapter() {
        ModelSpecAccessService accessService = mock(ModelSpecAccessService.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("modelSpecAccessService", accessService);
            context.register(ModelSpecPlanWriteAccessAdapter.class, ModelPipelineDataStageExecutor.class);
            for (Class<?> type : List.of(
                ModelSpecApplicationService.class, ModelLifecycleRepository.class, CatalogDatasetRepository.class,
                CatalogAssetRegistrationService.class, CatalogClassificationService.class,
                CatalogRowFilterRuleRepository.class, CatalogMaskingRuleRepository.class, DatasetRowColumnPolicyEvaluator.class,
                AccessChecker.class, CurrentUserDeptResolver.class, DatasetDataAccessApprovalService.class,
                CatalogBoundReadService.class, ModelMaterializationProperties.class, DbtTargetConnectionFactory.class,
                InfraDataSourceRepository.class, ModelPipelineWarehouseWriter.class
            )) {
                registerMock(context, type);
            }
            context.refresh();

            assertThat(context.getBeansOfType(ModelSpecWriteAccessPort.class)).hasSize(2);
            assertThat(ReflectionTestUtils.getField(context.getBean(ModelPipelineDataStageExecutor.class), "modelAccess"))
                .isSameAs(accessService);
        }
    }

    private static <T> void registerMock(AnnotationConfigApplicationContext context, Class<T> type) {
        context.getBeanFactory().registerSingleton(type.getName(), mock(type));
    }

    @Test
    void usesTheApprovedPhysicalAssetAndBatchWhenPreviewingKnownStageOutput() {
        UUID modelId = UUID.randomUUID();
        when(models.get("default", modelId)).thenReturn(mock(ModelSpecContract.ModelSpecView.class));
        CatalogDataset asset = registeredAsset();
        when(datasets.findById(asset.getId())).thenReturn(Optional.of(asset));
        var stage = new OrchestrationStage("summary", StageKind.SQL_MODEL, List.of("load"),
            "select id from \"dts_stage_load\"", List.of("id"), null, null, null);
        var preview = new CatalogBoundReadService.ReadResult(Map.of(), List.of("id"), List.of(Map.of("id", 3)));
        when(reads.execute(anyString(), eq(asset.getId()), eq("D1"), eq(25))).thenReturn(preview);

        assertThat(service.preview("default", modelId, stage,
            Map.of("load", new UpstreamDataset(asset.getId(), "batch-21", 9L, 3L)), "D1", 25)).isEqualTo(preview);
        var sql = ArgumentCaptor.forClass(String.class);
        verify(reads).execute(sql.capture(), eq(asset.getId()), eq("D1"), eq(25));
        assertThat(sql.getValue()).contains("\"ods\".\"orders\"", "\"_dts_task_id\"", "\"_dts_batch_id\"",
            "'9'", "'batch-21'", "\"dts_stage_load\"");
    }

    @Test
    void acceptsOnlyTheExactApprovedExecutionAndDoesNotGuessAnUnregisteredOutput() {
        CatalogDataset asset = registeredAsset();
        when(datasets.findById(asset.getId())).thenReturn(Optional.of(asset));
        var receipt = Map.<String, Object>of("taskId", 9L, "id", 21L, "taskRevisionId", 7L, "status", "success",
            "targetDatasetId", asset.getId().toString(), "batchId", "batch-21", "rowsWritten", 3L);

        assertThat(service.resolveCommittedIngestionOutput(9L, 21L, 7L, receipt, "ods", "orders"))
            .contains(new UpstreamDataset(asset.getId(), "batch-21", 9L, 3L));
        assertThat(service.resolveCommittedIngestionOutput(9L, 21L, 7L, receipt, "ods", "other")).isEmpty();
        assertThatThrownBy(() -> service.resolveCommittedIngestionOutput(9L, 21L, 8L, receipt, "ods", "orders"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("成功回执");
    }

    private static CatalogDataset registeredAsset() {
        var dataset = new CatalogDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setSourceId(UUID.randomUUID());
        dataset.setHiveDatabase("ods");
        dataset.setHiveTable("orders");
        return dataset;
    }
}
