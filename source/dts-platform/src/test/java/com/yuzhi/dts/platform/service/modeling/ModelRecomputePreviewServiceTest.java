package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.RecomputeEvidence;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.RecomputeModel;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.Comparison;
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
    private final UUID plan = UUID.randomUUID();
    private final UUID binding = UUID.randomUUID();
    private final ModelRunPlanRepository plans = mock(ModelRunPlanRepository.class);
    private final PlanExecutionDeploymentRepository deployments = mock(PlanExecutionDeploymentRepository.class);
    private final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
    private final ReleaseDutyResolver duties = mock(ReleaseDutyResolver.class);
    private final ModelRecomputeInputEvidence inputs = mock(ModelRecomputeInputEvidence.class);
    private final ModelRecomputePreviewService service = new ModelRecomputePreviewService(plans, deployments, access, duties, inputs);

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
        when(inputs.compare(eq("dev"), anyCollection())).thenAnswer(invocation -> {
            assertThat(invocation.<java.util.Collection<View>>getArgument(1)).containsExactly(latestDirect, latestShared, latestMatch, latestUnknown);
            var changed = new Comparison(ModelRecomputeInputEvidence.Status.CHANGED, "接入批次有更新");
            return Map.of(latestDirect.id(), changed, latestShared.id(), changed,
                latestMatch.id(), new Comparison(ModelRecomputeInputEvidence.Status.MATCH, "接入批次一致"),
                latestUnknown.id(), new Comparison(ModelRecomputeInputEvidence.Status.UNKNOWN, "缺少输入记录"));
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

    private void scope(List<RecomputeModel> models, List<StructureBuildBinding> builds) {
        when(duties.currentDuties()).thenReturn(Set.of(DeliveryActorRole.RELEASE_OPERATOR));
        when(access.canMaintain("tenant", plan, "operator")).thenReturn(true);
        when(plans.recomputeEvidence("tenant", plan, binding)).thenReturn(new RecomputeEvidence("dev", "postgres-primary", models));
        when(deployments.loadVerifiedStructureScope("tenant", plan, "dev", "postgres-primary")).thenReturn(builds);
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
