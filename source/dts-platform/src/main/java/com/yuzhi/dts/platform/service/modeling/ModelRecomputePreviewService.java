package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.RecomputeModel;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.Comparison;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.PreviewComparisons;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Mode;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.UpstreamInput;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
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

    public record Item(UUID modelSpecId, String name, Status status, String reason, Instant lastSucceededAt, boolean readyForRun) {}

    public record Preview(UUID bindingId, String environment, String executionTargetKey, List<Item> models, List<ModelRunPlanService.ModelOption> taskViews) {}

    private final ModelRunPlanRepository plans;
    private final PlanExecutionDeploymentRepository deployments;
    private final ModelSpecPlanWriteAccessPort access;
    private final ReleaseDutyResolver duties;
    private final ModelRecomputeInputEvidence inputs;
    private final ModelRecomputeModelReads reads;
    private final ModelRecomputeUpstreamEvidence upstreams;

    private final DbtScopedProjectService projects;

    public ModelRecomputePreviewService(ModelRunPlanRepository plans, PlanExecutionDeploymentRepository deployments,
        ModelSpecPlanWriteAccessPort access, ReleaseDutyResolver duties, ModelRecomputeInputEvidence inputs,
        ModelRecomputeModelReads reads, ModelRecomputeUpstreamEvidence upstreams, DbtScopedProjectService projects) {
        this.projects = projects;
        this.plans = plans;
        this.deployments = deployments;
        this.access = access;
        this.duties = duties;
        this.inputs = inputs;
        this.reads = reads;
        this.upstreams = upstreams;
    }

    public Preview preview(String tenant, String actor, UUID plan, UUID binding) {
        var roles = duties.currentDuties();
        if (actor == null || roles == null || !roles.contains(DeliveryActorRole.RELEASE_OPERATOR)
            || !access.canMaintain(tenant, plan, actor)) {
            throw new ModelSpecException("MODEL_RUN_PLAN_FORBIDDEN", "需要任务运行权限和规划维护权限",
                ModelSpecException.Kind.FORBIDDEN);
        }
        var evidence = plans.recomputeEvidence(tenant, plan, binding);
        access.requireOperation(tenant, evidence.models().stream().map(RecomputeModel::modelSpecId).toList(), actor);

        var builds = deployments.loadVerifiedStructureScope(tenant, plan, evidence.environment(), evidence.targetKey())
            .stream().collect(Collectors.toMap(StructureBuildBinding::modelSpecId, Function.identity()));
        Map<UUID, Item> decided = new LinkedHashMap<>();
        Map<UUID, View> histories = new LinkedHashMap<>();
        for (var model : evidence.models()) {
            var item = compareBuildAndRun(model, builds.get(model.modelSpecId()));
            if (item == null) histories.put(model.modelSpecId(), model.lastPlan());
            else decided.put(model.modelSpecId(), item);
        }
        boolean needsGraph = !histories.isEmpty() || decided.values().stream().anyMatch(item ->
            item.status() == Status.RECOMPUTE_NEEDED || !item.readyForRun());
        var trace = needsGraph ? reads.resolve(tenant, plan, binding, histories) : new ModelRecomputeModelReads.Evidence(Map.of(), Map.of());
        var unassigned = histories.entrySet().stream().filter(entry -> !trace.byModel().containsKey(entry.getKey()))
            .map(Map.Entry::getValue).distinct().toList();
        var comparisons = trace.byModel().isEmpty() && unassigned.isEmpty() ? new PreviewComparisons(Map.of(), Map.of())
            : inputs.compare(evidence.environment(), trace.byModel(), unassigned);
        Map<UpstreamInput, Comparison> external = trace.byModel().values().stream().anyMatch(value -> !value.upstreams().isEmpty())
            ? upstreams.compareByUpstream(tenant, plan, binding, evidence.environment(), evidence.targetKey(), histories.values()) : Map.of();
        for (var model : evidence.models()) {
            if (decided.containsKey(model.modelSpecId())) continue;
            var dependencies = trace.byModel().get(model.modelSpecId());
            decided.put(model.modelSpecId(), dependencies == null ? compareInputs(model, comparisons.byPlan().get(model.lastPlan().id()))
                : compareReads(model, dependencies, comparisons.byModel().get(model.modelSpecId()), external));
        }
        includeAffectedDownstream(evidence.models(), decided, trace);
        var listed = projects.planningViews(evidence.bundleChecksum());
        var views = listed.isEmpty() ? listed : PlanningViewMember.existing(listed,
            deployments.liveModels(tenant, plan, listed.stream().map(PlanningViewMember::modelSpecId).toList()));
        if (!views.isEmpty()) access.requireOperation(tenant, views.stream().map(PlanningViewMember::modelSpecId).toList(), actor);
        return new Preview(binding, evidence.environment(), evidence.targetKey(), evidence.models().stream()
            .map(model -> decided.get(model.modelSpecId())).toList(),
            views.stream().map(view -> new ModelRunPlanService.ModelOption(view.modelSpecId(), view.name())).toList());
    }

    private static Item compareBuildAndRun(RecomputeModel model, StructureBuildBinding build) {
        if (model.implementationRevision() < 1) {
            return item(model, Status.NEEDS_EVIDENCE, "该模型缺少任务固定版本，请在调度计划核对部署记录", false);
        }
        if (build == null) {
            return item(model, Status.NEEDS_EVIDENCE, "未找到该运行环境下的已核验构建记录");
        }
        if (build.modelRevision() != model.modelRevision() || !Objects.equals(build.modelChecksum(), model.modelChecksum())
            || build.implementationRevision() != model.implementationRevision()
            || !Objects.equals(build.implementationChecksum(), model.implementationChecksum())) {
            return item(model, Status.RECOMPUTE_NEEDED, "已核验构建与任务固定版本不同，请先在调度计划核对部署版本", false);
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
        if (model.lastPlan().estimates() == null) return false;
        var outputs = model.lastPlan().estimates().stream().filter(estimate -> "MODEL".equals(estimate.kind())).toList();
        return outputs.size() == 1 && model.modelSpecId().equals(outputs.getFirst().objectId());
    }

    private static Item compareReads(RecomputeModel model, ModelRecomputeModelReads.Inputs reads, Comparison source,
        Map<UpstreamInput, Comparison> external) {
        if (source.status() == ModelRecomputeInputEvidence.Status.CHANGED) return item(model, Status.RECOMPUTE_NEEDED, source.reason());
        var incomplete = source.status() == ModelRecomputeInputEvidence.Status.UNKNOWN ? source.reason() : null;
        for (var upstream : reads.upstreams()) {
            var comparison = external.get(upstream);
            if (comparison != null && comparison.status() == ModelRecomputeInputEvidence.Status.CHANGED) {
                return item(model, Status.RECOMPUTE_NEEDED, comparison.reason());
            }
            if (comparison == null || comparison.status() == ModelRecomputeInputEvidence.Status.UNKNOWN) {
                incomplete = comparison == null ? "尚未核对固定上游的数据回执" : comparison.reason();
            }
        }
        return incomplete == null ? item(model, Status.INPUTS_MATCH, "已核对的输入与上次成功运行一致")
            : item(model, Status.NEEDS_EVIDENCE, incomplete);
    }

    private static void includeAffectedDownstream(List<RecomputeModel> models, Map<UUID, Item> result, ModelRecomputeModelReads.Evidence trace) {
        var byId = models.stream().collect(Collectors.toMap(RecomputeModel::modelSpecId, Function.identity()));
        boolean changed;
        do {
            changed = false;
            for (var model : models) {
                var id = model.modelSpecId();
                if (!result.get(id).readyForRun()) continue;
                for (UUID parent : trace.inTaskParents().getOrDefault(id, java.util.Set.of())) {
                    var parentResult = result.get(parent);
                    if (parentResult == null) continue;
                    if (!parentResult.readyForRun()) {
                        result.put(id, item(model, Status.RECOMPUTE_NEEDED, "上游「" + parentResult.name() + "」需要先核对部署版本", false));
                    } else if (result.get(id).status() != Status.RECOMPUTE_NEEDED
                        && (parentResult.status() == Status.RECOMPUTE_NEEDED || computedLater(model, byId.get(parent), trace.byModel().get(id)))) {
                        result.put(id, item(model, Status.RECOMPUTE_NEEDED, "上游「" + parentResult.name() + "」的数据有更新或需要重算"));
                    } else continue;
                    changed = true;
                    break;
                }
            }
        } while (changed);
    }

    private static boolean computedLater(RecomputeModel model, RecomputeModel parent, ModelRecomputeModelReads.Inputs reads) {
        return reads != null && reads.inRunParents().contains(parent.modelSpecId()) && parent.lastPlan() != null
            && model.lastSucceededAt() != null && parent.lastSucceededAt() != null
            && !parent.lastPlan().id().equals(model.lastPlan().id()) && parent.lastSucceededAt().isAfter(model.lastSucceededAt());
    }

    private static Item item(RecomputeModel model, Status status, String reason) {
        return item(model, status, reason, true);
    }

    private static Item item(RecomputeModel model, Status status, String reason, boolean readyForRun) {
        return new Item(model.modelSpecId(), model.name(), status, reason, model.lastSucceededAt(), readyForRun);
    }
}
