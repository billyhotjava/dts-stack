package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository.PublishedModelBinding;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.PinnedArtifactRef;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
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

    public PlanExecutionDeploymentService(PlanExecutionDeploymentRepository deployments, ModelReleaseCandidateRepository candidates,
        CandidatePublicationRepository publications, ModelSpecApplicationService models, ModelSpecPlanWriteAccessPort access,
        ReleaseDutyResolver duties, PlanExecutionHealthService health, AirflowClient airflow, DbtScopedProjectService scopedProjects,
        GeneratedModelDependencyPins dependencyPins) {
        this.deployments=deployments; this.candidates=candidates; this.publications=publications; this.models=models;
        this.access=access; this.duties=duties; this.health=health; this.airflow=airflow; this.scopedProjects=scopedProjects;
        this.dependencyPins=dependencyPins;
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
                entries = deployments.loadVerifiedStructureScope(tenant, plan, candidate.environment(), candidate.executionTargetKey())
                    .stream().filter(entry -> modelNames.containsKey(entry.modelSpecId()))
                    .map(entry -> new PublicationEntry(entry.entryId(), entry.modelSpecId(), entry.modelRevision(),
                        modelNames.get(entry.modelSpecId()))).toList();
            } else {
                entries = publications.loadPublishedScope(candidate)
                    .stream().filter(entry -> modelNames.containsKey(entry.modelSpecId()))
                    .map(entry -> new PublicationEntry(entry.releaseId(), entry.modelSpecId(), entry.modelRevision(),
                        modelNames.get(entry.modelSpecId()))).toList();
            }
            if (entries.isEmpty()) continue;
            var names = entries.stream().map(entry -> entry.name() + " · r" + entry.modelRevision()).toList();
            var ids = entries.stream().map(PublicationEntry::releaseId).sorted().toList();
            result.add(new Publication(id, candidate.version(), candidate.environment(), names, ids,
                canOperate(tenant, actor, plan), entries));
        }
        return List.copyOf(result);
    }

    @Transactional(readOnly=true)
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
        var artifacts = deployments.artifacts(candidate, selected);
        var upstreamPins = dependencyPins.freeze(tenant, plan, candidate.environment(), candidate.executionTargetKey(), artifacts, Map.of());
        var project = scopedProjects.prepareDeployment(artifacts, upstreamPins);
        var result = deployments.createSnapshot(candidate, selected, request.deploymentId(), actor, Instant.now(), project.bundleChecksum());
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
        Map<UUID, StructureBuildBinding> byEntryId = new LinkedHashMap<>();
        for (StructureBuildBinding item : deployments.loadVerifiedStructureScope(
            tenant, plan, candidate.environment(), candidate.executionTargetKey())) {
            byEntryId.put(item.entryId(), item);
        }
        var selectedIds = new HashSet<>(request.releaseIds());
        List<StructureBuildBinding> selected = selectedIds.stream()
            .map(byEntryId::get)
            .filter(java.util.Objects::nonNull)
            .toList();
        if (selected.size() != selectedIds.size()) throw conflict();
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
        List<PinnedArtifactRef> pins = selected.stream().map(entry -> new PinnedArtifactRef(
            entry.modelSpecId(), entry.modelRevision(), entry.modelChecksum(),
            entry.implementationRevision(), entry.implementationChecksum(), entry.dbtUniqueId()
        )).toList();
        var artifacts = deployments.artifactsForPins(tenant, plan, pins);
        var sourceCandidates = selected.stream().collect(Collectors.toMap(StructureBuildBinding::modelSpecId, StructureBuildBinding::candidateId));
        var upstreamPins = dependencyPins.freeze(tenant, plan, candidate.environment(), candidate.executionTargetKey(), artifacts, sourceCandidates);
        var project = scopedProjects.prepareDeployment(artifacts, upstreamPins);
        var result = deployments.createStructureSnapshot(
            candidate, selected, request.releaseIds(), request.deploymentId(), actor, Instant.now(), project.bundleChecksum());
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
    public record Publication(UUID candidateId, int candidateVersion, String environment, List<String> models,
        List<UUID> releaseIds, boolean canDeploy, List<PublicationEntry> entries) {}
    public record PublicationEntry(UUID releaseId, UUID modelSpecId, int modelRevision, String name) {}
    public record DeployRequest(UUID candidateId, int candidateVersion, List<UUID> releaseIds, UUID deploymentId) {}
}
