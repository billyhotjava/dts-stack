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

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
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
    private ModelCheckService service;

    @BeforeEach
    void setUp() {
        service = new ModelCheckService(candidates, dependencies, lifecycle, structures,
            Clock.fixed(Instant.parse("2026-11-02T00:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void listsEachProblemWithWhatHasToHappenNext() {
        resolve(node(DIM, "dim_type", ModelStatus.DRAFT), node(DWD, "dwd_patent", ModelStatus.DRAFT), node(DWS, "dws_patent", ModelStatus.DRAFT));
        when(lifecycle.compile(eq(TENANT), eq(ACTOR), eq(DIM), any(), any(), anyString()))
            .thenThrow(new ModelSpecException("MODEL_COMPILE_SQL_INVALID", "字段 code 不存在", ModelSpecException.Kind.UNPROCESSABLE));
        plan(new Blocker("ODS_UPSTREAM_DATA_NOT_READY", DWD, "等待 ODS 表接入数据：ods_patent", Map.of("waitingFor", List.of("ods_patent"))));
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of(
            new TargetView(DIM, "dim_type", "dim_type", TargetAction.KEEP),
            new TargetView(DWD, "dwd_patent", "dwd_patent", TargetAction.CREATE),
            new TargetView(DWS, "dws_patent", "dws_patent", TargetAction.REBUILD)
        ));

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWS, DWD, DIM), null));

        verify(candidates).requireMaintainer(TENANT, ACTOR, PLAN);
        assertThat(result.models()).extracting(ModelCheckService.ModelCheck::modelName)
            .containsExactly("dim_type", "dwd_patent", "dws_patent");
        assertThat(issues(result, DIM)).extracting(Issue::category, Issue::code, Issue::blocking)
            .containsExactly(tuple(IssueCategory.MODEL_CHANGE, "MODEL_COMPILE_SQL_INVALID", true));
        assertThat(issues(result, DIM).getFirst().message()).isEqualTo("编译未通过：字段 code 不存在");
        assertThat(issues(result, DWD)).extracting(Issue::category, Issue::blocking)
            .containsExactly(tuple(IssueCategory.WAIT_DATA, false));
        // Classification is optional and never listed.
        assertThat(issues(result, DWS)).extracting(Issue::category, Issue::code, Issue::blocking)
            .containsExactly(tuple(IssueCategory.TARGET, "TARGET_COLUMNS_CHANGED", true));
        assertThat(result.canBuild()).isFalse();
        assertThat(result.waitingForData()).isTrue();
        assertThat(result.counts()).containsEntry(IssueCategory.MODEL_CHANGE, 1L).containsEntry(IssueCategory.TARGET, 1L)
            .containsEntry(IssueCategory.WAIT_DATA, 1L).containsEntry(IssueCategory.BEFORE_PUBLISH, 0L);
        assertThat(result.checksum()).matches("[0-9a-f]{64}");
    }

    @Test
    void saysWhyATableWithoutABuildRecordIsRebuilt() {
        resolve(node(DIM, "dim_type", ModelStatus.DRAFT));
        plan();
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of(
            new TargetView(DIM, "dim_type", "dim_type", TargetAction.REBUILD, TargetView.NOT_RECORDED)));

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DIM), null));

        assertThat(issues(result, DIM)).extracting(Issue::category, Issue::code, Issue::blocking)
            .containsExactly(tuple(IssueCategory.TARGET, "TARGET_NOT_RECORDED", true));
        assertThat(issues(result, DIM).getFirst().message()).contains("dim_type", "归属", "保留", "数据");
        assertThat(result.canBuild()).isFalse();
    }

    @Test
    void aChangedExistingTableStopsTheBuildAndKeepsItsData() {
        resolve(node(DWD, "dwd_patent", ModelStatus.DRAFT));
        plan();
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of(
            new TargetView(DWD, "dwd_patent", "dwd_patent", TargetAction.REBUILD)));

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));

        assertThat(result.canBuild()).isFalse();
        assertThat(issues(result, DWD)).singleElement().satisfies(issue -> {
            assertThat(issue.code()).isEqualTo("TARGET_COLUMNS_CHANGED");
            assertThat(issue.blocking()).isTrue();
            assertThat(issue.message()).contains("dwd_patent", "保留", "数据", "结构");
        });
    }

    @Test
    void checksTheUpstreamsThePlanWouldBuildAndNamesTheirUnsafeTargets() {
        var requested = node(DWD, "dwd_patent", ModelStatus.DRAFT);
        var upstream = node(DIM, "dim_patent_type", ModelStatus.DRAFT);
        resolve(requested, upstream);
        Preview preview = mock(Preview.class);
        when(preview.blockers()).thenReturn(List.of());
        when(preview.odsPreparation()).thenReturn(List.of());
        when(preview.planChecksum()).thenReturn("b".repeat(64));
        var upstreamEntry = mock(ModelMaterializationPlanContract.OrderedEntry.class);
        when(upstreamEntry.modelSpecId()).thenReturn(DIM);
        when(upstreamEntry.action()).thenReturn(ModelMaterializationPlanContract.Action.BUILD);
        when(preview.orderedEntries()).thenReturn(List.of(upstreamEntry));
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview);
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of(
            new TargetView(DWD, "dwd_patent", "dwd_patent", TargetAction.CREATE),
            new TargetView(DIM, "dim_patent_type", "dim_patent_type", TargetAction.REBUILD, TargetView.NOT_RECORDED)));

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), ModelMaterializationPlanContract.Strategy.WITH_MISSING_UPSTREAMS));

        assertThat(result.canBuild()).isFalse();
        assertThat(result.models()).filteredOn(row -> row.modelSpecId().equals(DIM)).singleElement().satisfies(row -> {
            var issue = row.issues().getFirst();
            assertThat(issue.code()).isEqualTo("TARGET_NOT_RECORDED");
            assertThat(issue.blocking()).isTrue();
            assertThat(issue.message()).contains("dim_patent_type", "保留", "数据");
        });
        var inspected = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(structures).inspectTargets(eq(TENANT), eq("dev"), inspected.capture(), anyMap(), anyList());
        assertThat(inspected.getValue()).containsExactly(requested, upstream);
        verify(lifecycle, never()).compile(eq(TENANT), eq(ACTOR), eq(DIM), any(), any(), anyString());
    }

    @Test
    void waitingForDataOrPublishingRequirementsDoNotStopTheBuild() {
        resolve(node(DWD, "dwd_patent", ModelStatus.DRAFT));
        plan(new Blocker("ODS_UPSTREAM_DATA_NOT_READY", DWD, "等待", Map.of()));
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of());

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));

        assertThat(result.canBuild()).isTrue();
        assertThat(result.waitingForData()).isTrue();
    }

    @Test
    void anOdsTargetProblemAndAnUnreadableWarehouseStopTheBuild() {
        resolve(node(DWD, "ods_patent", ModelStatus.DRAFT));
        plan(new Blocker("ODS_TARGET_OWNERSHIP_REQUIRED", DWD, "ODS 目标表需要处理：ODS_TARGET_OWNERSHIP_REQUIRED", Map.of()));
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenThrow(new IllegalStateException("connection refused"));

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
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of());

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
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of());

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));

        assertThat(result.general()).extracting(Issue::message)
            .containsExactly("上游模型：上游模型属于其他方案，需要先在那个方案中发布当前版本");
        assertThat(result.canBuild()).isFalse();
    }

    @Test
    void namesUnbuiltUpstreamModelAndDeduplicatesOdsWaitData() {
        resolve(node(DWS, "biz_dws_patent_monthly", ModelStatus.DRAFT), node(DWD, "biz_ads_patent_board", ModelStatus.DRAFT));
        plan(
            new Blocker("MODEL_MATERIALIZATION_UPSTREAM_NOT_CURRENT", DWS, "目标环境尚无可用的构建记录", Map.of()),
            new Blocker("ODS_UPSTREAM_DATA_NOT_READY", DWS, "等待 ODS 表接入数据：ods_patent_register", Map.of()),
            new Blocker("ODS_UPSTREAM_DATA_NOT_READY", DWD, "等待 ODS 表接入数据：ods_patent_register", Map.of())
        );
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of());

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));

        assertThat(result.general()).extracting(Issue::code, Issue::message)
            .containsExactly(tuple(
                "MODEL_MATERIALIZATION_UPSTREAM_NOT_CURRENT",
                "上游模型 biz_dws_patent_monthly：目标环境尚无可用的构建记录"
            ));
        assertThat(issues(result, DWD)).extracting(Issue::category, Issue::code, Issue::message, Issue::blocking)
            .containsExactly(tuple(IssueCategory.WAIT_DATA, "ODS_UPSTREAM_DATA_NOT_READY", "等待 ODS 表接入数据：ods_patent_register", false));
        assertThat(result.counts()).containsEntry(IssueCategory.MODEL_CHANGE, 1L).containsEntry(IssueCategory.WAIT_DATA, 1L);
        assertThat(result.canBuild()).isFalse();
    }

    @Test
    void verifyExistingDoesNotExposeReusePromptAndSurfacesDownstreamColumnImpacts() {
        resolve(node(DWD, "dwd_patent", ModelStatus.DRAFT));
        plan();
        ReviewedDownstreamTable fakeReuse = mock(ReviewedDownstreamTable.class);
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of(
            new TargetView(DWD, "dwd_patent", "dwd_patent", TargetAction.VERIFY_EXISTING, null, fakeReuse)
        ));
        ModelDownstreamImpactInspector impactInspector = mock(ModelDownstreamImpactInspector.class);
        when(impactInspector.inspect(eq(TENANT), eq(PLAN), eq("dev"), anyList(), anyMap())).thenReturn(Map.of(
            DWD, List.of(
                new Issue(IssueCategory.BEFORE_PUBLISH, "INGESTION_MAPPING_COLUMN_DROPPED",
                    "删除字段 legacy_col 仍被接入任务「订单同步」映射引用", false),
                new Issue(IssueCategory.BEFORE_PUBLISH, "DOWNSTREAM_COLUMN_REFERENCED",
                    "删除字段 legacy_col 仍被下游模型「dws_patent」引用", false)
            )
        ));
        service.useDownstreamImpacts(impactInspector);

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));

        assertThat(result.canBuild()).isTrue();
        assertThat(result.models()).singleElement().satisfies(modelCheck -> {
            assertThat(modelCheck.reuseTarget()).isNull();
            assertThat(modelCheck.issues()).extracting(Issue::code)
                .containsExactly("DOWNSTREAM_COLUMN_REFERENCED", "INGESTION_MAPPING_COLUMN_DROPPED");
        });
    }

    @Test
    void stopsBuildWhenWorkspacePlatformMacrosAreStale() {
        resolve(node(DWD, "dwd_patent", ModelStatus.DRAFT));
        plan();
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of(
            new TargetView(DWD, "dwd_patent", "dwd_patent", TargetAction.CREATE)
        ));
        DbtScopedProjectService scopedProjects = mock(DbtScopedProjectService.class);
        when(scopedProjects.workspacePlatformMacroProblems()).thenReturn(List.of(
            "缺少平台宏目录 macros/dts_platform",
            "旧位置的平台宏仍存在 macros/dts_data_run.sql"
        ));
        service.useScopedProjects(scopedProjects);

        var result = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));

        assertThat(result.canBuild()).isFalse();
        assertThat(result.general()).singleElement().satisfies(issue -> {
            assertThat(issue.category()).isEqualTo(IssueCategory.TARGET);
            assertThat(issue.code()).isEqualTo("MATERIALIZATION_PLATFORM_MACROS_STALE");
            assertThat(issue.blocking()).isTrue();
            assertThat(issue.message()).contains("macros/dts_platform", "macros/dts_data_run.sql");
        });
    }

    @Test
    void stopsBuildWhenDbtWorkspaceIsMissingAndAllowsReadyWorkspace() {
        resolve(node(DWD, "dwd_patent", ModelStatus.DRAFT));
        plan();
        when(structures.inspectTargets(eq(TENANT), eq("dev"), anyList(), anyMap(), anyList())).thenReturn(List.of(
            new TargetView(DWD, "dwd_patent", "dwd_patent", TargetAction.CREATE)
        ));
        DbtScopedProjectService scopedProjects = mock(DbtScopedProjectService.class);
        when(scopedProjects.workspacePlatformMacroProblems())
            .thenThrow(new DbtScopedProjectService.ScopedProjectException("MATERIALIZATION_WORKSPACE_MISSING", "dbt 工作目录不存在"))
            .thenReturn(List.of());
        service.useScopedProjects(scopedProjects);

        var missing = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));
        assertThat(missing.canBuild()).isFalse();
        assertThat(missing.general()).extracting(Issue::code, Issue::blocking)
            .containsExactly(tuple("MATERIALIZATION_WORKSPACE_MISSING", true));

        var ready = service.check(TENANT, ACTOR, PLAN, new CheckCommand("dev", List.of(DWD), null));
        assertThat(ready.canBuild()).isTrue();
        assertThat(ready.general()).isEmpty();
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
