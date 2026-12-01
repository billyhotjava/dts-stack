package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.RecomputeEvidence;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.RecomputeModel;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.Scope;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.Comparison;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.PreviewComparisons;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputePreviewService.Item;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputePreviewService.Status;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Budget;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Estimate;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Mode;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRecomputePreviewServiceTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path project;
    private final UUID plan = UUID.randomUUID();
    private final UUID binding = UUID.randomUUID();
    private final ModelRunPlanRepository plans = mock(ModelRunPlanRepository.class);
    private final PlanExecutionDeploymentRepository deployments = mock(PlanExecutionDeploymentRepository.class);
    private final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
    private final ReleaseDutyResolver duties = mock(ReleaseDutyResolver.class);
    private final ModelRecomputeInputEvidence inputs = mock(ModelRecomputeInputEvidence.class);
    private final ModelRecomputeModelReads reads = mock(ModelRecomputeModelReads.class);
    private final ModelRecomputeUpstreamEvidence upstreams = mock(ModelRecomputeUpstreamEvidence.class);
    private final com.yuzhi.dts.platform.service.etl.DbtScopedProjectService projects = mock(com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.class);
    private final ModelRecomputePreviewService service = new ModelRecomputePreviewService(plans, deployments, access, duties, inputs, reads, upstreams, projects);

    @Test
    void identifiesChangedVerifiedBuildAndHistoricalRunVersionWithoutReadingInputs() {
        var oldDeployment = model("old deployment", null, false, false);
        var followedDeployment = model("followed deployment", run(Mode.INITIALIZE), false, false);
        var noRun = model("no verified run", null, false, false);
        var noBuild = model("no verified build", null, false, false);
        scope(List.of(oldDeployment, followedDeployment, noRun, noBuild),
            List.of(build(oldDeployment, 2), build(followedDeployment, 1), build(noRun, 1)));

        var preview = service.preview("tenant", "operator", plan, binding);
        assertThat(preview.bindingId()).isEqualTo(binding);
        assertThat(preview.environment()).isEqualTo("dev");
        assertThat(preview.executionTargetKey()).isEqualTo("postgres-primary");
        assertThat(preview.models()).extracting(Item::status).containsExactly(
            Status.RECOMPUTE_NEEDED, Status.RECOMPUTE_NEEDED, Status.NEEDS_EVIDENCE, Status.NEEDS_EVIDENCE);
        assertThat(preview.models().get(1).lastSucceededAt()).isEqualTo(Instant.EPOCH);
        assertThat(preview.models().getFirst().readyForRun()).isFalse();
        verifyNoInteractions(inputs);
    }

    @Test
    void keepsInputComparisonWithinTheProvenOutputScope() {
        UUID directModel = UUID.randomUUID();
        UUID sharedModel = UUID.randomUUID();
        View latestDirect = run(Mode.INITIALIZE, directModel);
        View latestShared = run(Mode.INITIALIZE, sharedModel, UUID.randomUUID());
        View latestMatch = run(Mode.INITIALIZE);
        View latestUnknown = run(Mode.INITIALIZE);
        var direct = new RecomputeModel(directModel, "direct", 1, "model", 1, "impl", Instant.EPOCH, latestDirect, true, true);
        var shared = new RecomputeModel(sharedModel, "shared", 1, "model", 1, "impl", Instant.EPOCH, latestShared, true, true);
        var matching = model("matching", latestMatch, true, true);
        var unknown = model("unknown", latestUnknown, true, true);
        var incremental = model("incremental", run(Mode.INCREMENTAL), true, true);
        var scopeChanged = model("changed scope", run(Mode.INITIALIZE), true, false);
        var models = List.of(direct, shared, matching, unknown, incremental, scopeChanged);
        scope(models, models.stream().map(model -> build(model, 1)).toList());
        when(inputs.compare(eq("dev"), eq(Map.of()), anyCollection())).thenAnswer(invocation -> {
            assertThat(invocation.<java.util.Collection<View>>getArgument(2)).containsExactly(latestDirect, latestShared, latestMatch, latestUnknown);
            var changed = new Comparison(ModelRecomputeInputEvidence.Status.CHANGED, "接入批次有更新");
            return new PreviewComparisons(Map.of(), Map.of(latestDirect.id(), changed, latestShared.id(), changed,
                latestMatch.id(), new Comparison(ModelRecomputeInputEvidence.Status.MATCH, "接入批次一致"),
                latestUnknown.id(), new Comparison(ModelRecomputeInputEvidence.Status.UNKNOWN, "缺少输入记录")));
        });

        var entries = service.preview("tenant", "operator", plan, binding).models();
        assertThat(entries).extracting(Item::status).containsExactly(Status.RECOMPUTE_NEEDED, Status.NEEDS_EVIDENCE,
            Status.INPUTS_MATCH, Status.NEEDS_EVIDENCE, Status.NEEDS_EVIDENCE, Status.NEEDS_EVIDENCE);
        assertThat(entries.get(1).reason()).contains("需核对该模型");
        assertThat(entries.get(4).reason()).contains("全量重算");
    }

    @Test
    void doesNotReadOtherSystemsWhenAccessToTaskModelsIsDenied() {
        var model = model("hidden", null, false, false);
        scope(List.of(model), List.of());
        doThrow(new ModelSpecException("FORBIDDEN", "禁止操作", ModelSpecException.Kind.FORBIDDEN))
            .when(access).requireOperation("tenant", List.of(model.modelSpecId()), "operator");

        assertThatThrownBy(() -> service.preview("tenant", "operator", plan, binding)).isInstanceOf(ModelSpecException.class);
        verifyNoInteractions(inputs);
    }

    @Test
    void handlesNullCurrentDutiesWithoutNullPointerException() {
        when(duties.currentDuties()).thenReturn(null);
        assertThatThrownBy(() -> service.preview("tenant", "operator", plan, binding))
            .isInstanceOfSatisfying(ModelSpecException.class, failure -> assertThat(failure.code()).isEqualTo("MODEL_RUN_PLAN_FORBIDDEN"));
        verifyNoInteractions(plans, deployments, inputs);
    }

    @Test
    void keepsAnUnrelatedModelOutOfAnAffectedDownstreamChain() {
        var receipt = run(Mode.INITIALIZE);
        var source = model("source", receipt, true, true);
        var child = model("child", receipt, true, true);
        var independent = model("independent", receipt, true, true);
        var models = List.of(child, independent, source);
        scope(models, models.stream().map(model -> build(model, 1)).toList());
        var origin = source.modelSpecId();
        var downstream = child.modelSpecId();
        var unrelated = independent.modelSpecId();
        var noParents = new ModelRecomputeModelReads.Inputs(List.of(), List.of(), Set.of(), Set.of());
        var recorded = Map.of(origin, noParents, downstream, noParents, unrelated, noParents);
        when(reads.resolve(eq("tenant"), eq(plan), eq(binding), anyMap()))
            .thenReturn(new ModelRecomputeModelReads.Evidence(recorded, Map.of(downstream, Set.of(origin))));
        var matching = new Comparison(ModelRecomputeInputEvidence.Status.MATCH, "输入一致");
        when(inputs.compare("dev", recorded, List.of())).thenReturn(new PreviewComparisons(Map.of(downstream, matching, unrelated, matching,
            origin, new Comparison(ModelRecomputeInputEvidence.Status.CHANGED, "接入批次有更新")), Map.of()));

        var preview = service.preview("tenant", "operator", plan, binding);
        assertThat(preview.models()).extracting(Item::status).containsExactly(
            Status.RECOMPUTE_NEEDED, Status.INPUTS_MATCH, Status.RECOMPUTE_NEEDED);
        assertThat(preview.models().getFirst().reason()).contains("source");
    }

    @Test
    void propagatesAChangedUpstreamThroughTheFixedGraphWithoutMatchingRunHistory() {
        var before = run(Mode.INITIALIZE);
        var upstream = model("budget", before, false, false);
        var child = model("summary", before, true, false);
        var unrelated = model("unrelated", before, true, false);
        var models = List.of(child, unrelated, upstream);
        scope(models, models.stream().map(model -> build(model, 1)).toList());
        when(plans.scope("tenant", plan, binding)).thenReturn(new Scope(plan, binding, 2, "dev", "postgres-primary", "new-scope",
            "deployment", "new-bundle", List.of(artifact(upstream, "select 1 as amount"),
                artifact(child, "select amount from {{ ref('budget') }}"), artifact(unrelated, "select 2 as amount")), List.of()));
        var runPlans = mock(ModelRunPlanService.class);
        when(runPlans.withInputViews(eq("tenant"), org.mockito.ArgumentMatchers.any(Scope.class),
            org.mockito.ArgumentMatchers.any())).thenAnswer(call -> call.getArgument(1));
        when(runPlans.deployedOdsInputs("tenant", plan, "new-bundle")).thenReturn(Map.of());
        var fixedService = new ModelRecomputePreviewService(plans, deployments, access, duties, inputs,
            new ModelRecomputeModelReads(plans, runPlans), upstreams, projects);

        var preview = fixedService.preview("tenant", "operator", plan, binding);
        assertThat(preview.models()).extracting(Item::status).containsExactly(
            Status.RECOMPUTE_NEEDED, Status.NEEDS_EVIDENCE, Status.RECOMPUTE_NEEDED);
        assertThat(preview.models().getFirst().reason()).contains("budget");
        verifyNoInteractions(inputs, upstreams);
    }

    @Test
    void reportsViewDriftOnlyForItsConsumersAndComparesThePriorRunAfterSynchronization() throws Exception {
        var oldRun = run(Mode.INITIALIZE);
        var writer = model("dept_summary", oldRun, true, false);
        var independent = model("inspection", oldRun, true, false);
        var board = model("annual_summary", oldRun, true, false);
        var writers = List.of(writer, independent, board);
        scope(writers, writers.stream().map(row -> build(row, 1)).toList());
        when(reads.resolve(eq("tenant"), eq(plan), eq(binding), anyMap())).thenReturn(
            new ModelRecomputeModelReads.Evidence(Map.of(), Map.of(board.modelSpecId(), Set.of(writer.modelSpecId()))));

        UUID goal = UUID.randomUUID();
        UUID detail = UUID.randomUUID();
        var member = new PlanningViewMember(goal, "goal", "goal", 1, "goal1", 1, "i1", "sql1");
        var build = new StructureBuildBinding(UUID.randomUUID(), UUID.randomUUID(), goal, 2, "goal2",
            UUID.randomUUID(), 2, "i2", "model.project.goal", "goal", "sql2", "deps");
        var detailBuild = new StructureBuildBinding(UUID.randomUUID(), UUID.randomUUID(), detail, 1, "detail",
            UUID.randomUUID(), 1, "d1", "model.project.detail", "detail", "detail-sql", "deps");
        when(deployments.bindingViews("tenant", binding)).thenReturn(List.of(member));
        when(deployments.loadVerifiedViewScope("tenant", plan, "dev", "postgres-primary")).thenReturn(List.of(build, detailBuild));
        var intermediate = new FrozenDbtView(new OperationalModelDependencies.Pin(detail, 1, "detail", 1, "d1", "model.project.detail"),
            List.of(writer.modelSpecId()), List.of());
        var previous = new FrozenDbtView(new OperationalModelDependencies.Pin(goal, 1, "goal1", 1, "i1", "model.project.goal"),
            List.of(detail), List.of());
        FrozenDbtView.write(project, List.of(intermediate, previous));
        var stale = service.preview("tenant", "operator", plan, binding);
        assertThat(stale.taskViews()).singleElement().satisfies(view -> assertThat(view.requiresDeployment()).isTrue());
        assertThat(stale.models().getFirst().status()).isEqualTo(Status.RECOMPUTE_NEEDED);
        assertThat(stale.models().getFirst().readyForRun()).isFalse();
        assertThat(stale.models().get(1).status()).isEqualTo(Status.NEEDS_EVIDENCE);
        assertThat(stale.models().get(1).readyForRun()).isTrue();
        assertThat(stale.models().get(2).status()).isEqualTo(Status.RECOMPUTE_NEEDED);
        assertThat(stale.models().get(2).readyForRun()).isFalse();

        var history = java.nio.file.Files.createDirectory(project.resolve("previous"));
        FrozenDbtView.write(history, List.of(intermediate, previous));
        when(projects.verifyCandidateProject("bundle")).thenReturn(history);
        when(deployments.bindingViews("tenant", binding)).thenReturn(List.of(
            new PlanningViewMember(goal, "goal", "goal", 2, "goal2", 2, "i2", "sql2")));
        var current = new FrozenDbtView(new OperationalModelDependencies.Pin(goal, 2, "goal2", 2, "i2", "model.project.goal"),
            List.of(detail), List.of());
        FrozenDbtView.write(project, List.of(intermediate, current));
        var synced = service.preview("tenant", "operator", plan, binding);
        assertThat(synced.taskViews()).singleElement().satisfies(view -> assertThat(view.requiresDeployment()).isFalse());
        assertThat(synced.models().getFirst().status()).isEqualTo(Status.RECOMPUTE_NEEDED);
        assertThat(synced.models().getFirst().readyForRun()).isTrue();
        assertThat(synced.models().get(1).status()).isEqualTo(Status.NEEDS_EVIDENCE);
        assertThat(synced.models().get(2).status()).isEqualTo(Status.RECOMPUTE_NEEDED);
        assertThat(synced.models().get(2).readyForRun()).isTrue();
    }

    @Test
    void listsTheDatabaseScopeAndRequestsRedeploymentWhenTheFixedBundleIsMissing() {
        var table = model("inspection", null, false, false);
        scope(List.of(table), List.of(build(table, 1)));
        var member = new PlanningViewMember(UUID.randomUUID(), "detail", "detail", 1, "model", 1, "impl", "sql");
        when(deployments.bindingViews("tenant", binding)).thenReturn(List.of(member));
        when(projects.verifyCandidateProject("new-bundle")).thenThrow(new com.yuzhi.dts.platform.service.etl.DbtScopedProjectService
            .ScopedProjectException("MATERIALIZATION_BUNDLE_MISSING", "missing"));
        var preview = service.preview("tenant", "operator", plan, binding);
        assertThat(preview.taskViews()).extracting(ModelRecomputePreviewService.ViewItem::modelSpecId).containsExactly(member.modelSpecId());
        assertThat(preview.models()).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo(Status.NEEDS_EVIDENCE);
            assertThat(row.readyForRun()).isFalse();
            assertThat(row.reason()).contains("固定依赖包");
        });
    }

    @Test
    void requiresTableEvidenceForStructureBoundWritesButPreservesLegacyPublishedWrites() {
        var structure = model("former_view", null, false, false);
        var legacy = model("legacy", null, false, false);
        scope(List.of(structure, legacy), List.of());
        when(deployments.structureWriterIds("tenant", binding)).thenReturn(Set.of(structure.modelSpecId()));
        var preview = service.preview("tenant", "operator", plan, binding);
        assertThat(preview.models()).extracting(Item::readyForRun).containsExactly(false, true);
        assertThat(preview.models()).extracting(Item::status).containsExactly(Status.RECOMPUTE_NEEDED, Status.NEEDS_EVIDENCE);
    }

    private static CandidateArtifactEntry artifact(RecomputeModel model, String sql) {
        return new CandidateArtifactEntry(model.modelSpecId(), model.modelRevision(), model.modelChecksum(), model.implementationRevision(),
            model.implementationChecksum(), "model.project." + model.name(), List.of(new CandidateArtifact(
                "models/" + model.name() + ".sql", ModelRunPlanSqlCompiler.sha256(sql), sql, "MODEL", "table")));
    }

    private void scope(List<RecomputeModel> models, List<StructureBuildBinding> builds) {
        when(projects.verifyCandidateProject("new-bundle")).thenReturn(project);
        when(projects.verifyCandidateProject("bundle")).thenReturn(project);
        when(duties.currentDuties()).thenReturn(Set.of(DeliveryActorRole.RELEASE_OPERATOR));
        when(access.canMaintain("tenant", plan, "operator")).thenReturn(true);
        when(plans.recomputeEvidence("tenant", plan, binding)).thenReturn(new RecomputeEvidence("dev", "postgres-primary", "new-bundle", models));
        when(deployments.loadVerifiedStructureScope("tenant", plan, "dev", "postgres-primary")).thenReturn(builds);
        when(reads.resolve(eq("tenant"), eq(plan), eq(binding), anyMap()))
            .thenReturn(new ModelRecomputeModelReads.Evidence(Map.of(), Map.of()));
    }

    private static RecomputeModel model(String name, View run, boolean versionMatches, boolean scopeMatches) {
        return new RecomputeModel(UUID.randomUUID(), name, 1, "model", 1, "impl", run == null ? null : Instant.EPOCH,
            run, versionMatches, scopeMatches);
    }

    private static StructureBuildBinding build(RecomputeModel model, int version) {
        return new StructureBuildBinding(UUID.randomUUID(), UUID.randomUUID(), model.modelSpecId(), version, "model",
            UUID.randomUUID(), 1, "impl", "model.project.name", "name", "artifact", "dependencies");
    }

    private View run(Mode mode, UUID... outputs) {
        var request = new Request(1, mode, List.of(), null, new Budget(100, 100, BigDecimal.TEN, 30, 1));
        var estimates = java.util.Arrays.stream(outputs).map(id -> new Estimate("MODEL", id, BigDecimal.ONE, 1)).toList();
        return new View(UUID.randomUUID(), plan, binding, 1, "dev", "postgres-primary", null, "scope", "deployment", "bundle",
            "run", request, List.of(), List.of(), estimates, Instant.EPOCH, Instant.EPOCH.plusSeconds(60), UUID.randomUUID());
    }
}
