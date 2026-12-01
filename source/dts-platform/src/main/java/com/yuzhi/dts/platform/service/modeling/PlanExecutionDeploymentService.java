package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository.PublishedModelBinding;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.Deployment;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.DeploymentTarget;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.PinnedArtifactRef;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.PlanningBinding;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PlanExecutionDeploymentService {
    private final PlanExecutionDeploymentRepository deployments;
    private final ModelReleaseCandidateRepository candidates;
    private final CandidatePublicationRepository publications;
    private final ModelSpecApplicationService models;
    private final ModelSpecPlanWriteAccessPort access;
    private final ReleaseDutyResolver duties;
    private final PlanExecutionHealthService health;
    private final AirflowClient airflow;
    private final DbtScopedProjectService scopedProjects;
    private final GeneratedModelDependencyPins dependencyPins;
    private final ModelScheduleAutoFollowService scheduleScopes;

    public PlanExecutionDeploymentService(PlanExecutionDeploymentRepository deployments, ModelReleaseCandidateRepository candidates,
        CandidatePublicationRepository publications, ModelSpecApplicationService models, ModelSpecPlanWriteAccessPort access,
        ReleaseDutyResolver duties, PlanExecutionHealthService health, AirflowClient airflow, DbtScopedProjectService scopedProjects,
        GeneratedModelDependencyPins dependencyPins, ModelScheduleAutoFollowService scheduleScopes) {
        this.deployments=deployments; this.candidates=candidates; this.publications=publications; this.models=models;
        this.access=access; this.duties=duties; this.health=health; this.airflow=airflow; this.scopedProjects=scopedProjects;
        this.dependencyPins=dependencyPins;
        this.scheduleScopes=scheduleScopes;
    }

    @Transactional(readOnly=true)
    public List<Publication> publications(String tenant, String actor, UUID plan) {
        health.requireReadAccess(tenant, actor, plan);
        var modelNames = readableCalculableModels(tenant, plan);
        if (modelNames.isEmpty()) return List.of();
        var targets = deployments.publishedTargets(tenant, plan, modelNames.keySet());
        List<Publication> result = new ArrayList<>();
        for (UUID id : targets) {
            var candidate = candidates.find(tenant, id).orElseThrow();
            List<PublicationEntry> entries;
            if (candidate.status().structureOutcome()) {
                entries = Stream.concat(
                    deployments.loadVerifiedStructureScope(tenant, plan, candidate.environment(), candidate.executionTargetKey()).stream(),
                    deployments.loadVerifiedViewScope(tenant, plan, candidate.environment(), candidate.executionTargetKey()).stream())
                    .filter(entry -> modelNames.containsKey(entry.modelSpecId()))
                    .map(entry -> new PublicationEntry(entry.entryId(), entry.modelSpecId(), entry.modelRevision(),
                        modelNames.get(entry.modelSpecId()))).toList();
            } else {
                entries = publications.loadPublishedScope(candidate)
                    .stream().filter(entry -> modelNames.containsKey(entry.modelSpecId()))
                    .map(entry -> new PublicationEntry(entry.releaseId(), entry.modelSpecId(), entry.modelRevision(),
                        modelNames.get(entry.modelSpecId()))).toList();
            }
            if (entries.isEmpty()) continue;
            var names = entries.stream().map(entry -> entry.name() + " · V" + entry.modelRevision()).toList();
            var ids = entries.stream().map(PublicationEntry::releaseId).sorted().toList();
            result.add(new Publication(id, candidate.version(), candidate.environment(), candidate.executionTargetKey(), names, ids,
                canOperate(tenant, actor, plan), entries));
        }
        return List.copyOf(result);
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public PlanningDefaultPreview planningDefault(String tenant, String actor, UUID plan, String environment, String targetKey) {
        health.requireReadAccess(tenant, actor, plan);
        return planningScope(planningTarget(tenant, plan, environment, targetKey), actor).preview();
    }

    @Transactional
    public Deployment syncPlanningDefault(String tenant, String actor, UUID plan, PlanningDefaultSync request) {
        requireOperator(tenant, actor, plan);
        if (request == null || request.deploymentId() == null || !checksum(request.previewChecksum())
            || (request.bindingId() == null) != (request.expectedBindingVersion() == null)) {
            throw planningInvalid();
        }
        var target = planningTarget(tenant, plan, request.environment(), request.executionTargetKey());
        String requestChecksum = PlanExecutionDeploymentRepository.digest(List.of(target.environment(), target.executionTargetKey(),
            Objects.toString(request.bindingId(), ""), Objects.toString(request.expectedBindingVersion(), ""), request.previewChecksum()));
        candidates.lockPlanForCandidate(tenant, plan);
        var replay = deployments.replayPlanningSync(target, request.deploymentId(), actor, requestChecksum);
        if (replay.isPresent()) {
            access.requireBindingOperation(tenant, plan, replay.orElseThrow().bindingId(), actor);
            return replay.orElseThrow();
        }

        var scope = planningScope(target, actor);
        if (!scope.preview().canSync() || !scope.preview().previewChecksum().equals(request.previewChecksum())) {
            throw planningChanged();
        }
        PlanningBinding binding = null;
        if (request.bindingId() != null) {
            binding = scope.eligible().stream().filter(item -> item.id().equals(request.bindingId())
                && item.version() == request.expectedBindingVersion()).findFirst().orElseThrow(PlanExecutionDeploymentService::planningChanged);
            var pending = deployments.pendingResyncMembers(tenant, plan, binding.id());
            if (pending.isPresent()) access.requireOperation(tenant, pending.orElseThrow(), actor);
            else access.requireBindingOperation(tenant, plan, binding.id(), actor);
        } else if (scope.preview().bindingId() != null) {
            throw planningChanged();
        }
        var selected = scope.entries();
        access.requireOperation(tenant, scope.preview().models().stream().map(PlanningDefaultModel::modelSpecId).toList(), actor);
        var pins = selected.stream().map(entry -> new PinnedArtifactRef(entry.modelSpecId(), entry.modelRevision(),
            entry.modelChecksum(), entry.implementationRevision(), entry.implementationChecksum(), entry.dbtUniqueId())).toList();
        var artifacts = deployments.artifactsForPins(tenant, plan, pins);
        var sourceCandidates = selected.stream().collect(Collectors.toMap(StructureBuildBinding::modelSpecId, StructureBuildBinding::candidateId));
        var project = dependencyPins.prepareDeployment(tenant, plan, target.environment(), target.executionTargetKey(), artifacts, sourceCandidates, deployments, scopedProjects, scope.views());
        var entries = selected.stream().map(PlanExecutionDeploymentRepository::structureEntry).toList();
        Instant now = Instant.now();
        Deployment result;
        if (binding == null) {
            result = deployments.createSnapshot(target, entries, UUID.randomUUID(), actor, now, project.bundleChecksum(), null);
            deployments.markPlanningDefault(target, result.bindingId());
        } else {
            result = scheduleScopes.syncPlanningScope(target, binding, entries, project.bundleChecksum(), actor, now);
        }
        deployments.replaceBindingViews(tenant, result.bindingId(), scope.views());
        deployments.recordPlanningSync(target, request.deploymentId(), actor, requestChecksum, result);
        scopedProjects.retainDeploymentProject(project.bundleChecksum());
        return result;
    }

    private PlanningScope planningScope(DeploymentTarget target, String actor) {
        var modelNames = readableCalculableModels(target.tenantId(), target.planId());
        var verified = deployments.loadVerifiedStructureScope(target.tenantId(), target.planId(), target.environment(), target.executionTargetKey());
        var entries = verified.stream().filter(entry -> modelNames.containsKey(entry.modelSpecId()))
            .sorted(Comparator.comparing(StructureBuildBinding::modelSpecId)).toList();
        var verifiedViews = deployments.loadVerifiedViewScope(target.tenantId(), target.planId(), target.environment(), target.executionTargetKey());
        var views = verifiedViews.stream().filter(entry -> modelNames.containsKey(entry.modelSpecId()))
            .sorted(Comparator.comparing(StructureBuildBinding::modelSpecId))
            .map(entry -> viewMember(entry, modelNames.get(entry.modelSpecId())))
            .toList();
        var writeIds = entries.stream().map(StructureBuildBinding::modelSpecId).collect(Collectors.toSet());
        var viewIds = views.stream().map(PlanningViewMember::modelSpecId).collect(Collectors.toSet());
        var bindings = deployments.planningBindings(target);
        var current = bindings.stream().filter(PlanningBinding::planningDefault).findFirst().orElse(null);
        var eligible = bindings.stream().filter(PlanningBinding::adoptable).filter(binding -> {
            if (current != null) return current.id().equals(binding.id());
            var oldWrites = Set.copyOf(binding.writeModelIds());
            return writeIds.containsAll(oldWrites)
                && binding.modelIds().stream().filter(id -> !oldWrites.contains(id)).allMatch(viewIds::contains);
        }).toList();
        var listed = eligible.stream().map(binding -> new ExistingPlanningBinding(binding.id(), binding.version(),
            binding.jobRevision(), binding.modelIds().size(), binding.planningDefault())).toList();
        var currentModels = current == null ? List.<UUID>of() : current.modelIds();
        var currentInfo = current == null
            ? Map.<UUID, PlanExecutionDeploymentRepository.BindingModelInfo>of()
            : deployments.bindingModelDescriptors(target.tenantId(), target.planId(), current.id());
        var previousViews = current == null ? Map.<UUID,PlanningViewMember>of()
            : deployments.storedBindingViews(target.tenantId(), current.id()).stream()
                .collect(Collectors.toMap(PlanningViewMember::modelSpecId, member -> member));
        var models = new ArrayList<>(entries.stream().map(entry -> {
            var prior = currentInfo.get(entry.modelSpecId());
            String previousTarget = prior != null && !Objects.equals(prior.targetIdentifier(), entry.targetIdentifier())
                ? prior.targetIdentifier() : null;
            return new PlanningDefaultModel(entry.modelSpecId(), modelNames.get(entry.modelSpecId()),
                entry.modelRevision(), entry.implementationRevision(), entry.targetIdentifier(),
                currentModels.contains(entry.modelSpecId()) && !previousViews.containsKey(entry.modelSpecId()), previousTarget, false);
        }).toList());
        for (var view : views) {
            var prior = previousViews.get(view.modelSpecId());
            String previousTarget = prior != null && !prior.targetIdentifier().equals(view.targetIdentifier()) ? prior.targetIdentifier() : null;
            models.add(new PlanningDefaultModel(view.modelSpecId(), view.name(), view.modelRevision(), view.implementationRevision(),
                view.targetIdentifier(), prior != null, previousTarget, true));
        }
        var allIds = models.stream().map(PlanningDefaultModel::modelSpecId).collect(Collectors.toSet());
        var removedModels = new ArrayList<>(currentModels.stream().filter(modelId -> !previousViews.containsKey(modelId) && !writeIds.contains(modelId)).map(modelId -> {
            var prior = currentInfo.get(modelId);
            return new PlanningDefaultRemovedModel(modelId, prior == null ? modelId.toString() : prior.name(),
                prior == null ? "" : Objects.toString(prior.targetIdentifier(), ""));
        }).toList());
        previousViews.values().stream().sorted(Comparator.comparing(PlanningViewMember::modelSpecId)).filter(view -> !viewIds.contains(view.modelSpecId()))
            .forEach(view -> removedModels.add(new PlanningDefaultRemovedModel(view.modelSpecId(), view.name(), view.targetIdentifier())));
        boolean operatorAllowed = canOperate(target.tenantId(), actor, target.planId());
        boolean allVisible = entries.size() == verified.size() && views.size() == verifiedViews.size();
        boolean withinLimit = models.size() <= 100;
        boolean pinsValid = entries.stream().allMatch(PlanExecutionDeploymentService::verifiedPin)
            && verifiedViews.stream().allMatch(PlanExecutionDeploymentService::verifiedPin);
        boolean uniqueOutputs = models.stream().map(PlanningDefaultModel::targetIdentifier).distinct().count() == models.size()
            && allIds.size() == models.size();
        boolean validScope = !entries.isEmpty() && allVisible && withinLimit && pinsValid && uniqueOutputs;
        boolean canSync = operatorAllowed && validScope && (current == null || !eligible.isEmpty());
        String blockerReason = null;
        if (!canSync) {
            if (!operatorAllowed) blockerReason = "需要运行维护权限及当前空间操作权限";
            else if (entries.isEmpty()) blockerReason = views.isEmpty() ? "当前环境与执行目标暂无可同步的已构建模型"
                : "当前范围只有视图，加工任务还需要一个已构建的写入目标表";
            else if (!allVisible) blockerReason = "当前空间存在超出你可见范围的已构建模型，无法同步全局默认任务";
            else if (!withinLimit) blockerReason = "默认任务最多包含 100 个模型，请在调度计划分开部署所需范围";
            else if (!pinsValid) blockerReason = "部分已构建模型缺少完整的版本或产物引用，请重新构建后重试";
            else if (!uniqueOutputs) blockerReason = "可同步范围存在重复物理产出表，请先核对模型表名";
            else blockerReason = "当前默认加工任务正在部署更新或待修复，请稍后刷新后再同步";
        }
        List<String> fingerprint = new ArrayList<>(List.of(target.tenantId(), target.planId().toString(), target.environment(),
            target.executionTargetKey(), Objects.toString(current == null ? null : current.id(), "")));
        if (validScope) {
            fingerprint.add(PlanExecutionDeploymentRepository.computeScopeChecksum("planning-default-preview",
                entries.stream().map(PlanExecutionDeploymentRepository::structureEntry).toList()));
            for (var view : views) {
                fingerprint.addAll(List.of("view", view.modelSpecId().toString(), view.name(), view.targetIdentifier(),
                    Integer.toString(view.modelRevision()), view.modelChecksum(), Integer.toString(view.implementationRevision()),
                    view.implementationChecksum(), view.artifactChecksum()));
            }
        }
        for (var removed : removedModels) {
            fingerprint.addAll(List.of("removed", removed.modelSpecId().toString(), removed.targetIdentifier()));
        }
        for (var binding : eligible) {
            fingerprint.addAll(List.of(binding.id().toString(), Integer.toString(binding.version()), binding.scopeChecksum()));
        }
        var preview = new PlanningDefaultPreview(target.environment(), target.executionTargetKey(), current == null ? null : current.id(),
            current == null ? null : current.version(), current == null ? null : current.scopeChecksum(), models, listed, canSync,
            PlanExecutionDeploymentRepository.digest(fingerprint), removedModels, blockerReason);
        return new PlanningScope(preview, eligible, entries, views);
    }

    private static PlanningViewMember viewMember(StructureBuildBinding entry, String name) {
        return new PlanningViewMember(entry.modelSpecId(), name, entry.targetIdentifier(), entry.modelRevision(), entry.modelChecksum(),
            entry.implementationRevision(), entry.implementationChecksum(), entry.artifactChecksum());
    }

    private static void requireWriteTarget(List<?> writes) {
        if (writes.isEmpty()) throw new PlanExecutionException("MODEL_PLAN_DEPLOY_SELECTION_REQUIRED",
            "加工任务至少需要一个已构建的写入目标表", Kind.INVALID);
    }

    private static boolean verifiedPin(StructureBuildBinding entry) {
        return entry.modelRevision() > 0 && entry.implementationRevision() > 0 && entry.implementationId() != null
            && checksum(entry.modelChecksum()) && checksum(entry.implementationChecksum())
            && checksum(entry.artifactChecksum()) && checksum(entry.dependencySnapshotChecksum())
            && entry.dbtUniqueId() != null && entry.dbtUniqueId().matches("^model\\.[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*$")
            && entry.targetIdentifier() != null && entry.targetIdentifier().matches("^[A-Za-z_][A-Za-z0-9_]*$");
    }

    private static DeploymentTarget planningTarget(String tenant, UUID plan, String environment, String target) {
        String identifier = "[A-Za-z0-9][A-Za-z0-9_-]{0,127}";
        if (environment == null || !environment.matches(identifier) || target == null || !target.matches(identifier)) throw planningInvalid();
        return new DeploymentTarget(tenant, plan, environment, target);
    }

    private static boolean checksum(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    private static PlanExecutionException planningInvalid() {
        return new PlanExecutionException("MODEL_PLANNING_SYNC_INVALID", "请选择运行环境和目标，并确认本次同步范围", Kind.INVALID);
    }

    private static PlanExecutionException planningChanged() {
        return new PlanExecutionException("MODEL_PLANNING_SYNC_CHANGED", "默认任务或可用模型范围已变化，请刷新预览后确认", Kind.CONFLICT);
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public List<PlanExecutionDeploymentRepository.FixedScopeEntry> fixedScope(String tenant, String actor, UUID plan, UUID bindingId) {
        health.requireReadAccess(tenant, actor, plan);
        var scope = deployments.fixedScope(tenant, plan, bindingId);
        scope.forEach(entry -> models.get(tenant, entry.modelSpecId()));
        return scope;
    }

    @Transactional
    public PlanExecutionDeploymentRepository.Deployment deploy(String tenant, String actor, UUID plan, DeployRequest request) {
        requireOperator(tenant, actor, plan);
        if (request == null || request.candidateId() == null || request.deploymentId() == null
            || request.releaseIds() == null || request.releaseIds().isEmpty() || request.releaseIds().size() > 100
            || request.releaseIds().stream().anyMatch(java.util.Objects::isNull)
            || new HashSet<>(request.releaseIds()).size() != request.releaseIds().size()) {
            throw new PlanExecutionException("MODEL_PLAN_DEPLOY_SELECTION_REQUIRED",
                "请选择1至100个不重复的已构建模型，并提供部署请求标识", Kind.INVALID);
        }
        candidates.lockPlanForCandidate(tenant, plan);
        var replay = deployments.replay(tenant, plan, request.deploymentId(), actor, request.releaseIds());
        if (replay.isPresent()) {
            access.requireBindingOperation(tenant, plan, request.deploymentId(), actor);
            return replay.orElseThrow();
        }
        var candidate = candidates.find(tenant, request.candidateId()).orElseThrow(PlanExecutionDeploymentService::conflict);
        if (!plan.equals(candidate.planId()) || candidate.version() != request.candidateVersion()) {
            throw conflict();
        }
        if (candidate.status().structureOutcome()) {
            if (candidate.status() == DeliveryStatus.STRUCTURE_FAILED
                && !deployments.hasVerifiedPartialStructure(tenant, plan, candidate.id(), readableCalculableModels(tenant, plan).keySet())) {
                throw conflict();
            }
            return deployStructureReady(tenant, actor, plan, candidate, request);
        }
        if (candidate.status() != DeliveryStatus.PUBLISHED) {
            throw conflict();
        }
        var selectedIds = new HashSet<>(request.releaseIds());
        var selected = publications.loadPublishedScope(candidate).stream()
            .filter(entry -> selectedIds.contains(entry.releaseId())).toList();
        if (selected.size() != selectedIds.size()) throw conflict();
        if (selected.stream().anyMatch(entry -> entry.modelRevision() < 1
            || entry.dbtUniqueId() == null || !entry.dbtUniqueId().matches("^model\\.[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*$")
            || entry.targetIdentifier() == null || !entry.targetIdentifier().matches("^[A-Za-z_][A-Za-z0-9_]*$")
            || entry.artifactChecksum() == null || !entry.artifactChecksum().matches("^[0-9a-f]{64}$")
            || entry.dependencySnapshotChecksum() == null || !entry.dependencySnapshotChecksum().matches("^[0-9a-f]{64}$"))) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_RELEASE_FACTS_INCOMPLETE",
                "所选发布版本缺少完整的加工或产物引用，请补齐后再部署", Kind.CONFLICT);
        }
        if (selected.stream().map(PublishedModelBinding::targetIdentifier).distinct().count() != selected.size()) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_OUTPUT_CONFLICT",
                "所选模型包含重复产出表，请调整执行范围", Kind.CONFLICT);
        }
        access.requireOperation(tenant, selected.stream().map(PublishedModelBinding::modelSpecId).toList(), actor);
        var modelNames = readableCalculableModels(tenant, plan);
        if (selected.stream().anyMatch(entry -> !modelNames.containsKey(entry.modelSpecId()))) throw conflict();
        var views = deployments.publishedViewMembers(tenant, plan, request.releaseIds());
        var verifiedViews = deployments.loadVerifiedViewScope(tenant, plan, candidate.environment(), candidate.executionTargetKey()).stream()
            .collect(Collectors.toMap(StructureBuildBinding::modelSpecId, entry -> viewMember(entry, modelNames.get(entry.modelSpecId()))));
        if (views.stream().anyMatch(view -> !view.equals(verifiedViews.get(view.modelSpecId())))) throw conflict();
        var viewIds = views.stream().map(PlanningViewMember::modelSpecId).collect(Collectors.toSet());
        var writes = selected.stream().filter(entry -> !viewIds.contains(entry.modelSpecId())).toList();
        requireWriteTarget(writes);
        if (writes.stream().anyMatch(write -> verifiedViews.containsKey(write.modelSpecId()))) throw conflict();
        var artifacts = deployments.artifacts(candidate, writes);
        var project = dependencyPins.prepareDeployment(tenant, plan, candidate.environment(), candidate.executionTargetKey(),
            artifacts, Map.of(), deployments, scopedProjects, views);
        var result = deployments.createSnapshot(candidate, writes, request.releaseIds(), request.deploymentId(), actor, Instant.now(), project.bundleChecksum());
        deployments.replaceBindingViews(tenant, result.bindingId(), views);
        scopedProjects.retainDeploymentProject(project.bundleChecksum());
        return result;
    }

    private PlanExecutionDeploymentRepository.Deployment deployStructureReady(
        String tenant,
        String actor,
        UUID plan,
        ModelReleaseCandidateContract.CandidateView candidate,
        DeployRequest request
    ) {
        var selectedIds = new HashSet<>(request.releaseIds());
        var writes = deployments.loadVerifiedStructureScope(tenant, plan, candidate.environment(), candidate.executionTargetKey())
            .stream().filter(entry -> selectedIds.contains(entry.entryId())).toList();
        var viewBuilds = deployments.loadVerifiedViewScope(tenant, plan, candidate.environment(), candidate.executionTargetKey())
            .stream().filter(entry -> selectedIds.contains(entry.entryId())).toList();
        var selected = Stream.concat(writes.stream(), viewBuilds.stream()).toList();
        if (selected.size() != selectedIds.size()) throw conflict();
        requireWriteTarget(writes);
        if (selected.stream().anyMatch(entry -> entry.modelRevision() < 1
            || entry.implementationRevision() < 1
            || entry.dbtUniqueId() == null || !entry.dbtUniqueId().matches("^model\\.[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*$")
            || entry.targetIdentifier() == null || !entry.targetIdentifier().matches("^[A-Za-z_][A-Za-z0-9_]*$")
            || entry.artifactChecksum() == null || !entry.artifactChecksum().matches("^[0-9a-f]{64}$")
            || entry.dependencySnapshotChecksum() == null || !entry.dependencySnapshotChecksum().matches("^[0-9a-f]{64}$"))) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_RELEASE_FACTS_INCOMPLETE",
                "所选构建版本缺少完整的加工或产物引用，请补齐后再部署", Kind.CONFLICT);
        }
        if (selected.stream().map(StructureBuildBinding::targetIdentifier).distinct().count() != selected.size()) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_OUTPUT_CONFLICT",
                "所选模型包含重复产出表，请调整执行范围", Kind.CONFLICT);
        }
        access.requireOperation(tenant, selected.stream().map(StructureBuildBinding::modelSpecId).toList(), actor);
        var modelNames = readableCalculableModels(tenant, plan);
        if (viewBuilds.stream().anyMatch(view -> !modelNames.containsKey(view.modelSpecId()))) throw conflict();
        var views = viewBuilds.stream().sorted(Comparator.comparing(StructureBuildBinding::modelSpecId))
            .map(entry -> viewMember(entry, modelNames.get(entry.modelSpecId()))).toList();
        List<PinnedArtifactRef> pins = writes.stream().map(entry -> new PinnedArtifactRef(
            entry.modelSpecId(), entry.modelRevision(), entry.modelChecksum(),
            entry.implementationRevision(), entry.implementationChecksum(), entry.dbtUniqueId()
        )).toList();
        var artifacts = deployments.artifactsForPins(tenant, plan, pins);
        var sourceCandidates = writes.stream().collect(Collectors.toMap(StructureBuildBinding::modelSpecId, StructureBuildBinding::candidateId));
        var project = dependencyPins.prepareDeployment(tenant, plan, candidate.environment(), candidate.executionTargetKey(),
            artifacts, sourceCandidates, deployments, scopedProjects, views);
        var result = deployments.createStructureSnapshot(
            candidate, writes, request.releaseIds(), request.deploymentId(), actor, Instant.now(), project.bundleChecksum());
        deployments.replaceBindingViews(tenant, result.bindingId(), views);
        scopedProjects.retainDeploymentProject(project.bundleChecksum());
        return result;
    }

    @Transactional
    public void pause(String tenant, String actor, UUID plan, UUID id, int version) {
        requireOperator(tenant, actor, plan);
        candidates.lockPlanForCandidate(tenant, plan);
        var binding = deployments.bindings(tenant, plan, true).stream().filter(value -> value.id().equals(id)).findFirst()
            .orElseThrow(PlanExecutionDeploymentService::conflict);
        if (binding.version() != version) throw conflict();
        access.requireBindingOperation(tenant, plan, id, actor);
        var actual = airflow.setDagPaused(binding.dagId(), true);
        if (actual.isEmpty() || !Boolean.TRUE.equals(actual.orElseThrow().get("is_paused"))) throw unavailable();
        if (!deployments.pause(tenant, binding, actor)) throw conflict();
    }

    @Transactional
    public void enable(String tenant, String actor, UUID plan, UUID id, int version) {
        requireOperator(tenant, actor, plan);
        candidates.lockPlanForCandidate(tenant, plan);
        var binding = deployments.bindings(tenant, plan, true).stream().filter(value -> value.id().equals(id)).findFirst()
            .orElseThrow(PlanExecutionDeploymentService::conflict);
        if (binding.version() != version || binding.running()) throw conflict();
        access.requireBindingOperation(tenant, plan, id, actor);
        var current = health.workspace(tenant, actor, plan).bindings().stream().filter(value -> value.id().equals(id)).findFirst()
            .orElseThrow(PlanExecutionDeploymentService::conflict);
        if (deployments.outputActivationBlocked(tenant,plan,id)) {
            throw new PlanExecutionException("MODEL_TASK_OUTPUT_VERSION_ACTIVE",
                "相同产出已有启用或运行中的任务，请先暂停并等待该任务结束，再启用本版本",Kind.CONFLICT);
        }
        if (!current.allowedActions().contains("ENABLE")) throw conflict();
        var actual = airflow.setDagPaused(binding.dagId(), false);
        if (actual.isEmpty() || !Boolean.FALSE.equals(actual.orElseThrow().get("is_paused"))) throw unavailable();
        if (!deployments.enable(tenant, binding, actor)) throw conflict();
    }

    private boolean canOperate(String tenant, String actor, UUID plan) {
        var roles = duties.currentDuties();
        return roles != null && roles.contains(DeliveryActorRole.RELEASE_OPERATOR) && access.canMaintain(tenant, plan, actor);
    }
    private void requireOperator(String tenant, String actor, UUID plan) {
        if (!canOperate(tenant, actor, plan)) throw new PlanExecutionException("MODEL_PLAN_DEPLOY_FORBIDDEN", "需要运行维护权限及建模规划操作权限", Kind.FORBIDDEN);
    }

    private Map<UUID, String> readableCalculableModels(String tenant, UUID plan) {
        return models.list(tenant, plan, null, null, null).stream()
            .filter(model -> !(model.modelType() == ModelType.SOURCE && model.layer() == Layer.ODS))
            .collect(Collectors.toMap(ModelSpecView::id, ModelSpecView::name));
    }

    private static PlanExecutionException conflict() { return new PlanExecutionException("MODEL_PLAN_DEPLOY_CONFLICT", "构建范围或运行计划已变化，请刷新后重试", Kind.CONFLICT); }
    private static PlanExecutionException unavailable() { return new PlanExecutionException("MODEL_PLAN_DEPLOY_UNAVAILABLE", "暂时无法确认运行服务状态，请稍后重试", Kind.UNAVAILABLE); }
    public record Publication(UUID candidateId, int candidateVersion, String environment, String executionTargetKey, List<String> models,
        List<UUID> releaseIds, boolean canDeploy, List<PublicationEntry> entries) {}
    public record PublicationEntry(UUID releaseId, UUID modelSpecId, int modelRevision, String name) {}
    public record DeployRequest(UUID candidateId, int candidateVersion, List<UUID> releaseIds, UUID deploymentId) {}
    public record PlanningDefaultSync(String environment, String executionTargetKey, UUID bindingId, Integer expectedBindingVersion,
        String previewChecksum, UUID deploymentId) {}
    public record PlanningDefaultRemovedModel(UUID modelSpecId, String name, String targetIdentifier) {}
    public record PlanningDefaultPreview(String environment, String executionTargetKey, UUID bindingId, Integer bindingVersion,
        String scopeChecksum, List<PlanningDefaultModel> models, List<ExistingPlanningBinding> eligibleExistingBindings,
        boolean canSync, String previewChecksum, List<PlanningDefaultRemovedModel> removedModels, String blockerReason) {
        public PlanningDefaultPreview(String environment, String executionTargetKey, UUID bindingId, Integer bindingVersion,
            String scopeChecksum, List<PlanningDefaultModel> models, List<ExistingPlanningBinding> eligibleExistingBindings,
            boolean canSync, String previewChecksum) {
            this(environment, executionTargetKey, bindingId, bindingVersion, scopeChecksum, models, eligibleExistingBindings,
                canSync, previewChecksum, List.of(), null);
        }
    }
    public record PlanningDefaultModel(UUID modelSpecId, String name, int modelRevision, int implementationRevision,
        String targetIdentifier, boolean inCurrentScope, String previousTargetIdentifier, boolean view) {
        public PlanningDefaultModel(UUID modelSpecId, String name, int modelRevision, int implementationRevision,
            String targetIdentifier, boolean inCurrentScope) {
            this(modelSpecId, name, modelRevision, implementationRevision, targetIdentifier, inCurrentScope, null, false);
        }
    }
    public record ExistingPlanningBinding(UUID bindingId, int bindingVersion, int jobRevision, int modelCount, boolean defaultBinding) {}
    private record PlanningScope(PlanningDefaultPreview preview, List<PlanningBinding> eligible, List<StructureBuildBinding> entries, List<PlanningViewMember> views) {}
}
