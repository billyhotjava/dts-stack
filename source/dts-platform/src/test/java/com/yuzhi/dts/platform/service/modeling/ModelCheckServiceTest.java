package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.modeling.ModelCheckService.CheckCommand;
import com.yuzhi.dts.platform.service.modeling.ModelCheckService.Issue;
import com.yuzhi.dts.platform.service.modeling.ModelCheckService.IssueCategory;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.PlanResolution;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.ResolvedModel;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Blocker;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Preview;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.TargetAction;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.TargetView;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ModelCheckServiceTest {

    private static final String TENANT = "tenant-1";
    private static final String ACTOR = "user-1";
    private static final UUID PLAN = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID DIM = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID DWD = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID DWS = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final String IMPL_CHECKSUM = "a".repeat(64);

    private final ModelReleaseCandidateApplicationService candidates = mock(ModelReleaseCandidateApplicationService.class);
    private final ModelImplementationDependencyService dependencies = mock(ModelImplementationDependencyService.class);
    private final ModelLifecycleService lifecycle = mock(ModelLifecycleService.class);
    private final ModelStructureBuildService structures = mock(ModelStructureBuildService.class);
    private final ModelClassificationPublishGate classifications = mock(ModelClassificationPublishGate.class);
    private ModelCheckService service;

    @BeforeEach
    void setUp() {
        service = new ModelCheckService(candidates, dependencies, lifecycle, structures,
            Clock.fixed(Instant.parse("2026-11-02T00:00:00Z"), ZoneOffset.UTC));
        service.setClassifications(classifications);
        ModelClassificationPublishGate.Decision ready = mock(ModelClassificationPublishGate.Decision.class);
        when(ready.ready()).thenReturn(true);
        when(classifications.evaluate(eq(TENANT), any(), any(Integer.class), any())).thenReturn(ready);
    }

    @Test
    void listsEachProblemWithWhatHasToHappenNext() {
        resolve(node(DIM, "dim_type", ModelStatus.DRAFT), node(DWD, "dwd_patent", ModelStatus.DRAFT), node(DWS, "dws_patent", ModelStatus.DRAFT));
        when(lifecycle.compile(eq(TENANT), eq(ACTOR), eq(DIM), any(), any(), anyString()))
            .thenThrow(new ModelSpecException("MODEL_COMPILE_SQL_INVALID", "字段 code 不存在", ModelSpecException.Kind.UNPROCESSABLE));
        plan(new Blocker("ODS_UPSTREAM_DATA_NOT_READY", DWD, "等待 ODS 表接入数据：ods_patent", Map.of("waitingFor", List.of("ods_patent"))));
        when(structures.inspectTargets(anyList(), anyMap())).thenReturn(List.of(
            new TargetView(DIM, "dim_type", "dim_type", TargetAction.KEEP),
            new TargetView(DWD, "dwd_patent", "dwd_patent", TargetAction.CREATE),
            new TargetView(DWS, "dws_patent", "dws_patent", TargetAction.REBUILD)
        ));
        ModelClassificationPublishGate.Decision missing = mock(ModelClassificationPublishGate.Decision.class);
        when(missing.ready()).thenReturn(false);
        List<ModelClassificationPublishGate.Blocker> classificationBlockers =
            List.of(new ModelClassificationPublishGate.Blocker("CLASSIFICATION_INPUT_REQUIRED", "none", DWS.toString()));
        when(missing.blockers()).thenReturn(classificationBlockers);
        when(classifications.evaluate(eq(TENANT), eq(DWS), any(Integer.class), any())).thenReturn(missing);

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWS, DWD, DIM), null));

        verify(candidates).requireMaintainer(TENANT, ACTOR, PLAN);
        assertThat(result.models()).extracting(ModelCheckService.ModelCheck::modelName)
            .containsExactly("dim_type", "dwd_patent", "dws_patent");
        assertThat(issues(result, DIM)).extracting(Issue::category, Issue::code, Issue::blocking)
            .containsExactly(tuple(IssueCategory.MODEL_CHANGE, "MODEL_COMPILE_SQL_INVALID", true));
        assertThat(issues(result, DIM).getFirst().message()).isEqualTo("编译未通过：字段 code 不存在");
        assertThat(issues(result, DWD)).extracting(Issue::category, Issue::blocking)
            .containsExactly(tuple(IssueCategory.WAIT_DATA, false));
        assertThat(issues(result, DWS)).extracting(Issue::category, Issue::code, Issue::blocking).containsExactly(
            tuple(IssueCategory.TARGET, "TARGET_COLUMNS_CHANGED", false),
            tuple(IssueCategory.BEFORE_PUBLISH, "CLASSIFICATION_INPUT_REQUIRED", false)
        );
        assertThat(result.canBuild()).isFalse();
        assertThat(result.waitingForData()).isTrue();
        assertThat(result.counts()).containsEntry(IssueCategory.MODEL_CHANGE, 1L).containsEntry(IssueCategory.TARGET, 1L)
            .containsEntry(IssueCategory.WAIT_DATA, 1L).containsEntry(IssueCategory.BEFORE_PUBLISH, 1L);
        assertThat(result.checksum()).matches("[0-9a-f]{64}");
    }

    @Test
    void waitingForDataOrPublishingRequirementsDoNotStopTheBuild() {
        resolve(node(DWD, "dwd_patent", ModelStatus.DRAFT));
        plan(new Blocker("ODS_UPSTREAM_DATA_NOT_READY", DWD, "等待", Map.of()));
        when(structures.inspectTargets(anyList(), anyMap())).thenReturn(List.of());

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));

        assertThat(result.canBuild()).isTrue();
        assertThat(result.waitingForData()).isTrue();
    }

    @Test
    void anOdsTargetProblemAndAnUnreadableWarehouseStopTheBuild() {
        resolve(node(DWD, "ods_patent", ModelStatus.DRAFT));
        plan(new Blocker("ODS_TARGET_OWNERSHIP_REQUIRED", DWD, "ODS 目标表需要处理：ODS_TARGET_OWNERSHIP_REQUIRED", Map.of()));
        when(structures.inspectTargets(anyList(), anyMap())).thenThrow(new IllegalStateException("connection refused"));

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));

        assertThat(issues(result, DWD)).extracting(Issue::category, Issue::blocking)
            .containsExactly(tuple(IssueCategory.TARGET, true));
        assertThat(result.general()).extracting(Issue::code).containsExactly("TARGET_INSPECTION_UNAVAILABLE");
        assertThat(result.canBuild()).isFalse();
    }

    @Test
    void compilesEachImplementationRevisionOnceAndSkipsPublishedModels() {
        resolve(node(DIM, "dim_type", ModelStatus.PUBLISHED), node(DWD, "dwd_patent", ModelStatus.DRAFT));
        plan();
        when(structures.inspectTargets(anyList(), anyMap())).thenReturn(List.of());

        var first = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DIM, DWD), null));
        service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DIM, DWD), null));

        String key = ModelCheckService.compileKey(DWD, 5, 4, IMPL_CHECKSUM);
        verify(lifecycle, times(2)).compile(eq(TENANT), eq(ACTOR), eq(DWD), any(), any(), eq(key));
        verify(lifecycle, never()).compile(eq(TENANT), eq(ACTOR), eq(DIM), any(), any(), anyString());
        assertThat(first.canBuild()).isTrue();
        assertThat(first.models()).allSatisfy(model -> assertThat(model.issues()).isEmpty());
    }

    @Test
    void namesAnUpstreamProblemOutsideTheSelection() {
        resolve(node(DWD, "dwd_patent", ModelStatus.DRAFT));
        plan(new Blocker("MODEL_MATERIALIZATION_CROSS_PLAN_UPSTREAM_NOT_CURRENT", DIM, "english", Map.of()));
        when(structures.inspectTargets(anyList(), anyMap())).thenReturn(List.of());

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));

        assertThat(result.general()).extracting(Issue::message)
            .containsExactly("上游模型：上游模型属于其他方案，需要先在那个方案中发布当前版本");
        assertThat(result.canBuild()).isFalse();
    }

    private static List<Issue> issues(ModelCheckService.CheckResult result, UUID id) {
        return result.models().stream().filter(model -> model.modelSpecId().equals(id)).findFirst().orElseThrow().issues();
    }

    private void plan(Blocker... blockers) {
        Preview preview = mock(Preview.class);
        when(preview.blockers()).thenReturn(List.of(blockers));
        when(preview.odsPreparation()).thenReturn(List.of());
        when(preview.planChecksum()).thenReturn("b".repeat(64));
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview);
    }

    private static ResolvedModel node(UUID id, String name, ModelStatus status) {
        ModelSpecView model = mock(ModelSpecView.class);
        when(model.id()).thenReturn(id);
        when(model.name()).thenReturn(name);
        when(model.status()).thenReturn(status);
        when(model.revision()).thenReturn(5);
        when(model.checksum()).thenReturn("c".repeat(64));
        ImplementationView implementation = mock(ImplementationView.class);
        when(implementation.implementationRevision()).thenReturn(4);
        when(implementation.implementationChecksum()).thenReturn(IMPL_CHECKSUM);
        return new ResolvedModel(model, implementation, null);
    }

    private void resolve(ResolvedModel... nodes) {
        Map<UUID, ResolvedModel> models = new HashMap<>();
        for (ResolvedModel node : nodes) models.put(node.model().id(), node);
        when(dependencies.resolvePlan(eq(TENANT), eq(PLAN), anyList()))
            .thenReturn(new PlanResolution(List.copyOf(models.keySet()), models, Map.of()));
    }
}
