package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionExecutionInputRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionExecutionInputRepository.Input;
import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionExecutionInputRepository.Selection;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.DefinitionPublication;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.Deployment;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.DeploymentEntry;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.DeploymentTarget;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Deploys model-owned definition publications without requiring a data publication, quality result or catalog registration. */
@Service
public class ModelDefinitionJobDeploymentService {
    private final ModelDefinitionExecutionInputRepository inputs;
    private final PlanExecutionDeploymentRepository deployments;
    private final ModelReleaseCandidateRepository planLocks;
    private final ModelSpecApplicationService models;
    private final ModelSpecPlanWriteAccessPort access;
    private final ReleaseDutyResolver duties;
    private final PlanExecutionHealthService health;
    private final ModelMaterializationProperties properties;
    private final DbtScopedProjectService projects;

    public ModelDefinitionJobDeploymentService(ModelDefinitionExecutionInputRepository inputs,
        PlanExecutionDeploymentRepository deployments,ModelReleaseCandidateRepository planLocks,
        ModelSpecApplicationService models,ModelSpecPlanWriteAccessPort access,ReleaseDutyResolver duties,
        PlanExecutionHealthService health,ModelMaterializationProperties properties,DbtScopedProjectService projects) {
        this.inputs=inputs;this.deployments=deployments;this.planLocks=planLocks;this.models=models;
        this.access=access;this.duties=duties;this.health=health;this.properties=properties;this.projects=projects;
    }

    @Transactional(readOnly=true)
    public Options options(String tenant,String actor,UUID plan,String environment,UUID afterModelId,int pageSize) {
        String env=environment(environment);
        if (pageSize<1 || pageSize>100) throw invalid("每页模型数须为1至100");
        health.requireReadAccess(tenant,actor,plan);
        var rows=inputs.options(tenant,plan,afterModelId,pageSize+1);
        boolean more=rows.size()>pageSize;
        var window=rows.stream().limit(pageSize).toList();
        boolean operator=canOperate(tenant,actor,plan);
        List<Option> options=new ArrayList<>();
        for (Input input : window) {
            try {
                models.get(tenant,input.modelSpecId());
            } catch (ModelSpecException failure) {
                if (failure.kind()==ModelSpecException.Kind.FORBIDDEN || failure.kind()==ModelSpecException.Kind.NOT_FOUND) continue;
                throw failure;
            }
            String blocker=blocker(input);
            if (blocker==null && !properties.isEnabled()) blocker="运行环境尚未启用";
            if (blocker==null && (properties.getExecutionTargetKey()==null || properties.getExecutionTargetKey().isBlank())) {
                blocker="尚未配置加工执行目标";
            }
            if (blocker==null && !operator) blocker="需要运行维护权限及规划操作权限";
            options.add(new Option(input,blocker==null,blocker));
        }
        return new Options(plan,env,Instant.now(),List.copyOf(options),more,
            more ? window.getLast().modelSpecId() : null);
    }

    @Transactional
    public Deployment deploy(String tenant,String actor,UUID plan,Request request) {
        if (!canOperate(tenant,actor,plan)) throw new PlanExecutionException("MODEL_PLAN_DEPLOY_FORBIDDEN",
            "需要运行维护权限及建模规划操作权限",Kind.FORBIDDEN);
        if (request==null || request.deploymentId()==null || request.selections()==null || request.selections().isEmpty()
            || request.selections().size()>100 || request.selections().stream().anyMatch(selection ->
                selection==null || selection.publicationId()==null || selection.implementationRevision()==null
                || selection.implementationRevision()<1 || selection.implementationChecksum()==null
                || !selection.implementationChecksum().matches("^[0-9a-f]{64}$"))
            || request.selections().stream().map(Selection::publicationId).distinct().count()!=request.selections().size()) {
            throw invalid("请选择1至100个不重复的定义发布及完整加工版本");
        }
        String env=environment(request.environment());
        List<String> requestParts=new ArrayList<>(List.of("definition-task-request-v1",plan.toString(),env));
        request.selections().stream().sorted(Comparator.comparing(Selection::publicationId)).forEach(selection ->
            requestParts.addAll(List.of(selection.publicationId().toString(),
                selection.implementationRevision().toString(),selection.implementationChecksum())));
        String requestChecksum=PlanExecutionDeploymentRepository.digest(requestParts);
        planLocks.lockPlanForCandidate(tenant,plan);
        var replay=deployments.replayRequest(tenant,plan,request.deploymentId(),actor,requestChecksum);
        if (replay.isPresent()) {
            access.requireBindingOperation(tenant,plan,request.deploymentId(),actor);
            return replay.orElseThrow();
        }
        if (!properties.isEnabled()) throw new PlanExecutionException("MODEL_MATERIALIZATION_DISABLED",
            "运行环境尚未启用，定义仍可独立保存和发布",Kind.CONFLICT);
        String target=properties.getExecutionTargetKey();
        if (target==null || target.isBlank()) throw new PlanExecutionException("MODEL_EXECUTION_TARGET_UNAVAILABLE",
            "尚未配置加工执行目标",Kind.UNAVAILABLE);
        var modelIds=inputs.lockSelectedModels(tenant,plan,request.selections());
        if (modelIds.size()!=request.selections().size()) throw conflict();
        access.requireOperation(tenant,modelIds,actor);
        var selected=inputs.selected(tenant,plan,request.selections());
        if (selected.size()!=request.selections().size()) throw conflict();
        for (Input input : selected) {
            String blocker=blocker(input);
            if (blocker!=null) throw new PlanExecutionException("MODEL_DEFINITION_TASK_INPUT_INCOMPLETE",blocker,Kind.CONFLICT);
        }
        if (selected.stream().map(Input::targetIdentifier).distinct().count()!=selected.size()) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_OUTPUT_CONFLICT","所选模型包含重复产出表",Kind.CONFLICT);
        }
        var artifacts=inputs.artifacts(tenant,plan,selected);
        var byModel=artifacts.stream().collect(java.util.stream.Collectors.toMap(
            DbtScopedProjectService.CandidateArtifactEntry::modelSpecId,entry -> entry));
        List<DeploymentEntry> entries=new ArrayList<>();
        for (Input input : selected) {
            var compiled=byModel.get(input.modelSpecId());
            List<String> artifactParts=new ArrayList<>(List.of("compiled-model-artifacts-v1",
                input.modelChecksum(),input.implementationChecksum()));
            compiled.artifacts().stream().sorted(Comparator.comparing(CandidateArtifact::path))
                .forEach(file -> artifactParts.addAll(List.of(file.path(),file.contentChecksum())));
            String artifactChecksum=PlanExecutionDeploymentRepository.digest(artifactParts);
            String dependencyChecksum=PlanExecutionDeploymentRepository.digest(List.of("definition-implementation-inputs-v1",
                input.modelChecksum(),input.implementationChecksum()));
            entries.add(new DeploymentEntry(input.modelSpecId(),input.modelRevision(),input.dbtUniqueId(),
                input.targetIdentifier(),artifactChecksum,dependencyChecksum,new DefinitionPublication(
                    input.publicationId(),input.modelChecksum(),input.implementationId(),
                    input.implementationRevision(),input.implementationChecksum())));
        }
        var project=projects.prepareDeployment(artifacts);
        var deployment=deployments.createSnapshot(new DeploymentTarget(tenant,plan,env,target.trim()),entries,
            request.deploymentId(),actor,Instant.now(),project.bundleChecksum(),requestChecksum);
        projects.retainDeploymentProject(project.bundleChecksum());
        return deployment;
    }

    @Transactional(readOnly=true)
    public List<PlanExecutionDeploymentRepository.FixedScopeEntry> fixedScope(String tenant,String actor,UUID plan,UUID bindingId) {
        health.requireReadAccess(tenant,actor,plan);
        var scope=deployments.fixedScope(tenant,plan,bindingId);
        // Read the entire fixed scope or fail; a partial list must not look like a complete task.
        scope.forEach(entry -> models.get(tenant,entry.modelSpecId()));
        return scope;
    }

    private static String blocker(Input input) {
        if (input.implementationId()==null || input.implementationRevision()==null || input.implementationChecksum()==null) {
            return "该定义尚无已编译的匹配加工版本，请先完成加工配置和编译";
        }
        if (input.targetIdentifier()==null || !input.targetIdentifier().matches("^[a-z][a-z0-9_]{0,62}$")) {
            return "固定加工版本缺少有效产出表名，请完善加工配置后重新编译";
        }
        if (input.dbtUniqueId()==null || !input.dbtUniqueId().matches("^model\\.[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*$")) {
            return "固定加工版本缺少有效节点引用，请重新编译";
        }
        if (!"table".equals(input.materialization()) && !"view".equals(input.materialization()) && !"incremental".equals(input.materialization())) {
            return "该加工方式不生成独立产出，请通过下游模型使用";
        }
        return null;
    }

    private boolean canOperate(String tenant,String actor,UUID plan) {
        var roles=duties.currentDuties();
        return roles!=null && roles.contains(DeliveryActorRole.RELEASE_OPERATOR) && access.canMaintain(tenant,plan,actor);
    }
    private static String environment(String value) {
        if (value==null || !value.matches("^[a-z][a-z0-9_-]{0,63}$")) throw invalid("请选择有效执行环境");
        return value;
    }
    private static PlanExecutionException invalid(String message) {
        return new PlanExecutionException("MODEL_DEFINITION_TASK_REQUEST_INVALID",message,Kind.INVALID);
    }
    private static PlanExecutionException conflict() {
        return new PlanExecutionException("MODEL_DEFINITION_TASK_INPUT_STALE",
            "所选定义或加工版本不可用、已撤回或不属于当前规划，请刷新后重试",Kind.CONFLICT);
    }

    public record Request(UUID deploymentId,String environment,List<Selection> selections) {}
    public record Option(Input input,boolean canDeploy,String blocker) {}
    public record Options(UUID planId,String environment,Instant observedAt,List<Option> items,boolean hasMore,UUID nextCursor) {}
}
