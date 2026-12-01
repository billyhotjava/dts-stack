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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Advisory comparison of verified builds and successful runs in an existing task. */
@Service
public class ModelRecomputePreviewService {

    public enum Status { RECOMPUTE_NEEDED, INPUTS_MATCH, NEEDS_EVIDENCE }

    public record Item(UUID modelSpecId, String name, Status status, String reason, Instant lastSucceededAt, boolean readyForRun) {}

    public record ViewItem(UUID modelSpecId, String name, boolean requiresDeployment) {}

    public record Preview(UUID bindingId, String environment, String executionTargetKey, List<Item> models, List<ViewItem> taskViews) {}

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
        var structureWriters = deployments.structureWriterIds(tenant, binding);
        var members = deployments.bindingViews(tenant, binding);
        if (!members.isEmpty()) access.requireOperation(tenant, members.stream().map(PlanningViewMember::modelSpecId).toList(), actor);
        var verifiedViews = deployments.loadVerifiedViewScope(tenant, plan, evidence.environment(), evidence.targetKey())
            .stream().collect(Collectors.toMap(StructureBuildBinding::modelSpecId, Function.identity()));
        var taskViews = members.stream().map(member -> new ViewItem(member.modelSpecId(), member.name(),
            !TaskViewDependencies.matches(member, verifiedViews.get(member.modelSpecId())))).toList();
        var staleMembers = taskViews.stream().filter(ViewItem::requiresDeployment).map(ViewItem::modelSpecId).collect(Collectors.toSet());
        var frozen = viewInputs(evidence.bundleChecksum());
        var previousBundles = new LinkedHashMap<String, Optional<TaskViewDependencies>>();
        Map<UUID, Item> decided = new LinkedHashMap<>();
        Map<UUID, View> histories = new LinkedHashMap<>();
        for (var model : evidence.models()) {
            var item = verifiedViews.containsKey(model.modelSpecId())
                ? item(model, Status.RECOMPUTE_NEEDED, "任务中的写入表已构建为视图，请先同步或重新部署加工任务", false)
                : compareBuildAndRun(model, builds.get(model.modelSpecId()), structureWriters.contains(model.modelSpecId()));
            if (item == null || item.readyForRun()) {
                var viewChange = compareViewInputs(model, frozen, verifiedViews, staleMembers, previousBundles, evidence.bundleChecksum());
                if (viewChange != null) item = viewChange;
            }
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
        return new Preview(binding, evidence.environment(), evidence.targetKey(), evidence.models().stream()
            .map(model -> decided.get(model.modelSpecId())).toList(), taskViews);
    }

    private Optional<TaskViewDependencies> viewInputs(String checksum) {
        if (checksum == null) return Optional.empty();
        try {
            return Optional.of(new TaskViewDependencies(FrozenDbtView.read(projects.verifyCandidateProject(checksum))));
        } catch (DbtScopedProjectService.ScopedProjectException | ModelSpecException unavailable) {
            // The preview can still list the database scope and tell the operator to repair the deployment.
            return Optional.empty();
        }
    }

    private Item compareViewInputs(RecomputeModel model, Optional<TaskViewDependencies> frozen,
        Map<UUID, StructureBuildBinding> verified, Set<UUID> staleMembers,
        Map<String, Optional<TaskViewDependencies>> history, String checksum) {
        if (frozen.isEmpty()) {
            return item(model, Status.NEEDS_EVIDENCE, "任务的固定依赖包不可用，请重新同步或部署加工任务", false);
        }
        var writer = List.of(model.modelSpecId());
        var pins = frozen.orElseThrow().inputs(writer);
        if (pins.stream().anyMatch(pin -> staleMembers.contains(pin.modelSpecId())
            || !TaskViewDependencies.matches(pin, verified.get(pin.modelSpecId())))) {
            return item(model, Status.RECOMPUTE_NEEDED, "依赖视图的已核验版本与任务固定版本不同，请先核对下游引用并同步或重新部署加工任务", false);
        }
        if (model.lastPlan() != null && model.lastVersionMatches() && !model.lastScopeMatches()
            && !Objects.equals(checksum, model.lastPlan().bundleChecksum())) {
            var previous = history.computeIfAbsent(model.lastPlan().bundleChecksum(), this::viewInputs);
            if (previous.isPresent() && !previous.orElseThrow().inputs(writer).equals(pins)) {
                return item(model, Status.RECOMPUTE_NEEDED, "本次依赖的视图与上次成功计算使用的版本不同");
            }
        }
        return null;
    }

    private static Item compareBuildAndRun(RecomputeModel model, StructureBuildBinding build, boolean fromStructure) {
        if (model.implementationRevision() < 1) {
            return item(model, Status.NEEDS_EVIDENCE, "该模型缺少任务固定版本，请在调度计划核对部署记录", false);
        }
        if (build == null) {
            if (fromStructure) return item(model, Status.RECOMPUTE_NEEDED, "该写入目标缺少当前已核验的表结构，请重新构建并同步加工任务", false);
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
