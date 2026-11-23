package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.RecomputeModel;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.Comparison;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Mode;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Advisory comparison of verified builds and successful runs in an existing task. */
@Service
public class ModelRecomputePreviewService {

    public enum Status { RECOMPUTE_NEEDED, INPUTS_MATCH, NEEDS_EVIDENCE }

    public record Item(UUID modelSpecId, String name, Status status, String reason, Instant lastSucceededAt) {}

    public record Preview(UUID bindingId, String environment, String executionTargetKey, List<Item> models) {}

    private final ModelRunPlanRepository plans;
    private final PlanExecutionDeploymentRepository deployments;
    private final ModelSpecPlanWriteAccessPort access;
    private final ReleaseDutyResolver duties;
    private final ModelRecomputeInputEvidence inputs;

    public ModelRecomputePreviewService(ModelRunPlanRepository plans, PlanExecutionDeploymentRepository deployments,
        ModelSpecPlanWriteAccessPort access, ReleaseDutyResolver duties, ModelRecomputeInputEvidence inputs) {
        this.plans = plans;
        this.deployments = deployments;
        this.access = access;
        this.duties = duties;
        this.inputs = inputs;
    }

    public Preview preview(String tenant, String actor, UUID plan, UUID binding) {
        if (actor == null || !duties.currentDuties().contains(DeliveryActorRole.RELEASE_OPERATOR)
            || !access.canMaintain(tenant, plan, actor)) {
            throw new ModelSpecException("MODEL_RUN_PLAN_FORBIDDEN", "需要任务运行权限和规划维护权限",
                ModelSpecException.Kind.FORBIDDEN);
        }
        var evidence = plans.recomputeEvidence(tenant, plan, binding);
        access.requireOperation(tenant, evidence.models().stream().map(RecomputeModel::modelSpecId).toList(), actor);

        var builds = deployments.loadVerifiedStructureScope(tenant, plan, evidence.environment(), evidence.targetKey())
            .stream().collect(Collectors.toMap(StructureBuildBinding::modelSpecId, Function.identity()));
        Map<UUID, Item> decided = new LinkedHashMap<>();
        Map<UUID, View> previousPlans = new LinkedHashMap<>();
        for (var model : evidence.models()) {
            var item = compareBuildAndRun(model, builds.get(model.modelSpecId()));
            if (item == null) previousPlans.putIfAbsent(model.lastPlan().id(), model.lastPlan());
            else decided.put(model.modelSpecId(), item);
        }
        Map<UUID, Comparison> comparisons = previousPlans.isEmpty() ? Map.of() : inputs.compare(evidence.environment(), previousPlans.values());
        return new Preview(binding, evidence.environment(), evidence.targetKey(), evidence.models().stream()
            .map(model -> decided.containsKey(model.modelSpecId()) ? decided.get(model.modelSpecId())
                : compareInputs(model, comparisons.get(model.lastPlan().id())))
            .toList());
    }

    private static Item compareBuildAndRun(RecomputeModel model, StructureBuildBinding build) {
        if (model.implementationRevision() < 1) {
            return item(model, Status.NEEDS_EVIDENCE, "该模型缺少任务固定版本，请在调度计划核对部署记录");
        }
        if (build == null) {
            return item(model, Status.NEEDS_EVIDENCE, "未找到该运行环境下的已核验构建记录");
        }
        if (build.modelRevision() != model.modelRevision() || !Objects.equals(build.modelChecksum(), model.modelChecksum())
            || build.implementationRevision() != model.implementationRevision()
            || !Objects.equals(build.implementationChecksum(), model.implementationChecksum())) {
            return item(model, Status.RECOMPUTE_NEEDED, "已核验构建与任务固定版本不同，请先在调度计划核对部署版本");
        }
        if (model.lastPlan() == null) {
            return item(model, Status.NEEDS_EVIDENCE, "这个任务还没有该模型的已核验成功运行记录");
        }
        if (!model.lastVersionMatches()) {
            return item(model, Status.RECOMPUTE_NEEDED, "已构建的模型或加工配置与上次成功运行使用的版本不同");
        }
        if (!model.lastScopeMatches()) {
            return item(model, Status.NEEDS_EVIDENCE, "任务范围或依赖包已变化，请核对本次运行的输入");
        }
        var request = model.lastPlan().request();
        if (request.mode() != Mode.INITIALIZE || request.outputRange() != null
            || request.sources().stream().anyMatch(source -> source.range() != null)) {
            return item(model, Status.NEEDS_EVIDENCE, "上次成功运行的范围不足以核对全量重算");
        }
        return null;
    }

    private static Item compareInputs(RecomputeModel model, Comparison comparison) {
        return switch (comparison.status()) {
            case CHANGED -> ranOnlyThisModel(model)
                ? item(model, Status.RECOMPUTE_NEEDED, comparison.reason())
                : item(model, Status.NEEDS_EVIDENCE, "任务有更新的输入，需核对该模型是否使用这批数据");
            case MATCH -> item(model, Status.INPUTS_MATCH, comparison.reason());
            case UNKNOWN -> item(model, Status.NEEDS_EVIDENCE, comparison.reason());
        };
    }

    private static boolean ranOnlyThisModel(RecomputeModel model) {
        var outputs = model.lastPlan().estimates().stream().filter(estimate -> "MODEL".equals(estimate.kind())).toList();
        return outputs.size() == 1 && model.modelSpecId().equals(outputs.getFirst().objectId());
    }

    private static Item item(RecomputeModel model, Status status, String reason) {
        return new Item(model.modelSpecId(), model.name(), status, reason, model.lastSucceededAt());
    }
}
