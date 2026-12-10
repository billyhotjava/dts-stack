package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.InputSnapshot;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.Scope;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.service.etl.DbtRuntimeTargetException;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Collection;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/** Plans computation independently of model publication, DDL, quality and asset registration. */
@Service
public class ModelRunPlanService {
    public enum CreationStage {
        VALIDATE_REQUEST("校验运行参数与权限"),
        CHECK_DEPLOYMENT("核对任务部署与模型版本"),
        FIX_INPUTS("核对输入批次与上游数据"),
        PREPARE_SQL("准备模型查询"),
        CHECK_BUDGET("校验运行预算"),
        SAVE_PLAN("保存运行计划");

        private final String description;

        CreationStage(String description) {
            this.description = description;
        }

        public String description() {
            return description;
        }
    }

    private static final Consumer<CreationStage> IGNORE_STAGE = stage -> {};

    private final ModelRunPlanRepository plans;
    private final ModelSpecPlanWriteAccessPort access;
    private final ReleaseDutyResolver duties;
    private final ModelSpecSourceValidationPort sources;
    private final ModelRunInputFactsClient facts;
    private final ModelRunPlanEstimator estimator;
    private final ModelMaterializationProperties properties;
    private final ObjectMapper json;
    private final Clock clock;
    @Autowired
    private ModelUpstreamDataPlanner upstreamData;
    @Autowired
    private ModelingSourceScopeGuard viewAccess;
    @Autowired
    private DbtScopedProjectService scopedProjects;
    @Autowired
    private PlanExecutionDeploymentRepository deployments;
    @Autowired
    private ModelExecutionTargetSourceFence targetSources;
    @Autowired
    private OdsPhysicalTablePrecheckService odsPrecheck;

    @Autowired
    public ModelRunPlanService(ModelRunPlanRepository plans,ModelSpecPlanWriteAccessPort access,ReleaseDutyResolver duties,
        ModelSpecSourceValidationPort sources,ModelRunInputFactsClient facts,ModelRunPlanEstimator estimator,
        ModelMaterializationProperties properties,ObjectMapper json) {
        this(plans,access,duties,sources,facts,estimator,properties,json,Clock.systemUTC());
    }
    ModelRunPlanService(ModelRunPlanRepository plans,ModelSpecPlanWriteAccessPort access,ReleaseDutyResolver duties,
        ModelSpecSourceValidationPort sources,ModelRunInputFactsClient facts,ModelRunPlanEstimator estimator,
        ModelMaterializationProperties properties,ObjectMapper json,Clock clock) {
        this.plans=plans;this.access=access;this.duties=duties;this.sources=sources;this.facts=facts;
        this.estimator=estimator;this.properties=properties;this.json=json;this.clock=clock;
    }

    public View create(String tenant,String actor,UUID plan,UUID binding,String key,Request request) {
        return create(tenant,actor,plan,binding,key,request,IGNORE_STAGE);
    }

    public View create(String tenant,String actor,UUID plan,UUID binding,String key,Request request,Consumer<CreationStage> reportStage) {
        requireOperator(tenant,actor,plan,binding);
        return createCore(tenant,actor,plan,binding,key,request,reportStage);
    }

    private View createCore(String tenant,String actor,UUID plan,UUID binding,String key,Request proposed,Consumer<CreationStage> reportStage) {
        if (key==null || key.isBlank() || key.length()>200 || proposed==null) throw ModelRunPlanContract.invalid("请提供幂等键和运行计划");
        ModelChangeImpactPolicy.requireSupported(proposed);
        UUID id=UUID.nameUUIDFromBytes(("model-run-plan:"+tenant+":"+actor+":"+plan+":"+binding+":"+key).getBytes(StandardCharsets.UTF_8));
        reportStage.accept(CreationStage.CHECK_DEPLOYMENT);
        Scope storedScope=plans.scope(tenant,plan,binding);
        if (storedScope.bundleChecksum()==null || !storedScope.bundleChecksum().matches("[0-9a-f]{64}")) {
            throw changed("任务尚未固定依赖包，请重新部署已发布版本");
        }
        if (storedScope.bindingVersion()!=proposed.bindingVersion()) throw changed("任务版本已变化，请重新生成运行计划");
        var deployment = verifiedDeployment(storedScope.bundleChecksum());
        var views = FrozenDbtView.read(deployment);
        Scope full = withInputViews(tenant, storedScope, views);
        var knownOds = deployedOdsInputs(tenant, plan, deployment);
        var selection = selectModels(full, proposed.selectedModelSpecIds(), proposed.includeDownstream(), knownOds);
        requireViewAccess(tenant, plan, selection.scope().entries(), views);
        requireCurrentSelection(tenant, plan, full, selection, views, deployments.bindingViews(tenant, binding));
        Scope scope = selection.scope();
        Request request = selection.modelIds().isEmpty() ? proposed : proposed.freezeModelSelection(selection.modelIds());
        var codeOwned = new java.util.HashSet<UUID>();
        for(var fixed:plans.fixedSettings(tenant,plan,binding)) {
            if (!selection.modelIds().isEmpty() && !selection.modelIds().contains(fixed.modelSpecId())) continue;
            if ("DBT_MANAGED".equals(fixed.ownership())) codeOwned.add(fixed.modelSpecId());
            if(!"DESIGNER_GENERATED".equals(fixed.ownership())) continue;
            try {
                var settings=json.readTree(fixed.settingsJson());
                if (request.mode()==ModelRunPlanContract.Mode.INCREMENTAL && (
                    settings.findValues("aggregations").stream().anyMatch(value -> value.isContainerNode() && !value.isEmpty())
                    || settings.findValues("kind").stream().anyMatch(value -> "AGGREGATE".equals(value.asText()) || "WINDOW".equals(value.asText())))) {
                    throw ModelRunPlanContract.invalid("汇总和跨行窗口需要完整输入，请选择全量重算并核对各来源批次");
                }
                requireRunOrdering(settings);
                var entry=scope.entries().stream().filter(value -> value.modelSpecId().equals(fixed.modelSpecId())).findFirst().orElseThrow();
                for(var function:settings.findValues("function")) {
                    String kind=switch(function.asText()) {
                        case "PARSE_DATE" -> "DATE";
                        case "PARSE_DECIMAL" -> "DECIMAL";
                        case "PARSE_TIMESTAMP" -> "TIMESTAMP";
                        default -> null;
                    };
                    if(kind!=null && entry.artifacts().stream().noneMatch(file -> file.path().startsWith("models/")
                        && file.path().endsWith(".sql") && file.content().contains("DTS_PARSE_"+kind+"_INVALID_"))) {
                        throw ModelRunPlanContract.invalid("已部署的清洗代码仍使用旧的非法值处理方式，请重新编译、发布并部署后再运行");
                    }
                }
                if(settings.path("deduplication").isObject() && entry.artifacts().stream().noneMatch(file ->
                    file.path().startsWith("models/") && file.path().endsWith(".sql") && file.content().contains("DTS_DEDUP_ORDER_CONFLICT_"))) {
                    throw ModelRunPlanContract.invalid("已部署的去重代码缺少实际排序冲突检查，请重新编译、发布并部署后再运行");
                }
            }
            catch(com.fasterxml.jackson.core.JsonProcessingException invalid) {
                throw new IllegalStateException("固定加工版本的设置无法读取",invalid);
            }
        }
        if (!properties.getExecutionTargetKey().equals(scope.targetKey()) || !"postgres".equalsIgnoreCase(properties.getAdapter())) {
            throw changed("任务目标与当前预算执行器不一致");
        }
        var limits=properties.executionBudget();
        if (request.budget().timeoutSeconds()>limits.timeoutSeconds() || request.budget().threads()>limits.threads()) {
            throw ModelRunPlanContract.invalid("运行时限或并发超过当前执行器配置的上限");
        }
        var existing=plans.find(tenant,plan,id);
        if (existing.isPresent()) {
            View stored=existing.orElseThrow();
            if (!json.valueToTree(stored.request()).equals(json.valueToTree(request))) throw changed("幂等键已用于其他运行配置");
            requireScope(stored,scope);
            if (!clock.instant().isBefore(stored.expiresAt())) throw changed("运行计划已过期，请使用新幂等键重新生成");
            return stored;
        }
        reportStage.accept(CreationStage.FIX_INPUTS);
        var odsInputs = selectedOdsInputs(knownOds, selection);
        Map<UUID,String> required=requiredSources(scope, odsInputs);
        ModelRunSchemaArtifacts.forDataRun(scope.entries(),request.mode()!=ModelRunPlanContract.Mode.TRIAL);
        for(var root:scope.inputs()) if("GENERATED".equals(root.inputMode())) for(var generator:read(root.inputsJson())) {
            if("SCHEMA_ONLY".equals(generator.path("generatorType").asText())
                || "SCHEMA_ONLY".equals(generator.path("config").path("buildMode").asText())) {
                throw ModelRunPlanContract.invalid("仅结构模型不执行数据加工，请使用结构部署操作");
            }
        }
        if (!required.keySet().equals(request.sources().stream().map(ModelRunPlanContract.SourceBatch::sourceBindingId)
            .collect(java.util.stream.Collectors.toSet()))) throw ModelRunPlanContract.invalid("输入批次必须完整对应任务的固定来源");
        var input=new java.util.ArrayList<InputFact>();
        long deadline=System.nanoTime()+30_000_000_000L;
        for (var expected : request.sources()) {
            if (System.nanoTime()>=deadline) throw changed("读取输入批次超时，请缩小任务范围后重新计划");
            if (!Objects.equals(required.get(expected.sourceBindingId()),expected.resolvedVersion())) throw changed("输入来源版本不匹配");
            InputFact fact;
            if (expected.effectiveScope() == ModelRunPlanContract.InputScope.TABLE_SNAPSHOT) {
                String reference = inputReference(tenant, plan, odsInputs, expected.sourceBindingId(), expected.resolvedVersion());
                fact = estimator.inspectTableSnapshot(expected.sourceBindingId(), expected.resolvedVersion(), reference, clock.instant());
                if (!Objects.equals(expected.batchId(), fact.batchId())
                    || !Objects.equals(expected.objectId(), fact.objectId())
                    || !Objects.equals(expected.columnDigest(), fact.columnDigest())) {
                    throw changed("来源表全量快照已变化，请重新读取快照后再提交");
                }
            } else {
                fact = facts.readForRunPlan(expected, scope.environment());
            }
            input.add(fact);
        }
        var inputAliases = inputAliases(tenant, plan, odsInputs, input);
        var pins = selection.modelIds().isEmpty() ? requiredUpstreams(scope, deployment) : subsetUpstreams(full, selection, deployment);
        var upstreams=upstreamData.plan(tenant,plan,binding,scope.environment(),pins,request.budget());
        if (!selection.modelIds().isEmpty() && upstreams.stream().anyMatch(upstream -> upstream.confirmedTable() != null
            && full.entries().stream().anyMatch(entry -> entry.modelSpecId().equals(upstream.pin().modelSpecId())))) {
            throw changed("未选中的上游模型缺少成功运行的数据回执，请将它加入本次运行");
        }
        reportStage.accept(CreationStage.PREPARE_SQL);
        var queries=ModelRunPlanSqlCompiler.compile(scope.entries(),input,request,inputAliases.sources(),upstreams,inputAliases.odsRefs());
        if (request.mode()==ModelRunPlanContract.Mode.INCREMENTAL && queries.stream().anyMatch(query ->
            query.aggregates() || codeOwned.contains(query.modelSpecId()) && query.analytics())) {
            throw ModelRunPlanContract.invalid("所选 SQL 含聚合或跨行窗口，需要完整输入，请选择全量重算并核对各来源批次");
        }
        for (var entry : scope.entries()) {
            String name=entry.dbtUniqueId().substring(entry.dbtUniqueId().lastIndexOf('.')+1);
            var model=entry.artifacts().stream().filter(a -> a.path().equals(name+".sql") || a.path().endsWith("/"+name+".sql"))
                .findFirst().orElseThrow(() -> changed("任务缺少目标模型SQL"));
            if (request.mode()!=ModelRunPlanContract.Mode.TRIAL && !List.of("table","incremental").contains(model.materialization())) {
                throw ModelRunPlanContract.invalid("数据运行仅支持表或增量表；视图请部署结构或进行只读试算");
            }
            if (request.mode()==ModelRunPlanContract.Mode.INCREMENTAL) {
                if (!"incremental".equals(model.materialization()) || (model.executionSettings().get("unique_key")==null
                    && ModelingSqlReadSetGuard.staticUniqueKey(model.content()).isEmpty())) {
                    throw ModelRunPlanContract.invalid("逐键增量需要已编译的增量模型及唯一键");
                }
            }
        }
        reportStage.accept(CreationStage.CHECK_BUDGET);
        ModelRunPlanEstimator.Result estimated;
        try {
            estimated = estimator.estimate(queries, input, request.budget(), upstreams);
        } catch (ModelSpecException failure) {
            if (!"MODEL_RUN_PLAN_ESTIMATE_UNAVAILABLE".equals(failure.code())
                || !(failure.getCause() instanceof SQLException sql) || !"42703".equals(sql.getSQLState())) throw failure;
            var downstreamSqls = scope.entries().stream().flatMap(entry -> entry.artifacts().stream())
                .filter(artifact -> artifact.path().startsWith("models/") && artifact.path().endsWith(".sql"))
                .map(DbtScopedProjectService.CandidateArtifact::content).toList();
            throw missingRunColumns(tenant, inputAliases.odsRefs().values(), downstreamSqls, failure);
        }
        if(estimated.target().schema().startsWith("__dts_")) throw ModelRunPlanContract.invalid("该数据库命名空间保留给平台运行控制，请选择业务目标");
        reportStage.accept(CreationStage.SAVE_PLAN);
        var now=clock.instant();
        View unsigned=new View(id,plan,binding,scope.bindingVersion(),scope.environment(),scope.targetKey(),estimated.target(),scope.scopeChecksum(),
            scope.deploymentChecksum(),scope.bundleChecksum(),null,request,List.copyOf(input),upstreams,estimated.estimates(),now,now.plusSeconds(300),null);
        View value=withChecksum(unsigned,checksum(unsigned));
        plans.save(tenant,actor,value);
        View stored=plans.find(tenant,plan,id).orElseThrow(() -> new IllegalStateException("Run plan was not persisted"));
        if (!json.valueToTree(stored.request()).equals(json.valueToTree(request))) throw changed("运行计划并发提交冲突");
        return stored;
    }

    private ModelSpecException missingRunColumns(String tenant, Collection<InputFact> odsInputs, List<String> downstreamSqls,
        ModelSpecException estimateFailure) {
        List<OdsPhysicalTablePrecheckService.MissingInputColumns> missing;
        try {
            missing = odsPrecheck.missingRunColumns(tenant, odsInputs, downstreamSqls);
        } catch (OdsPreparationFailure | DbtRuntimeTargetException | DataAccessException diagnosisFailure) {
            estimateFailure.addSuppressed(diagnosisFailure);
            missing = List.of();
        }
        var error = missing.isEmpty()
            ? new ModelSpecException("MODEL_RUN_PLAN_FIELD_NOT_FOUND",
                "模型查询引用了不存在的字段，请核对来源表结构和模型加工 SQL", ModelSpecException.Kind.UNPROCESSABLE)
            : new ModelSpecException("MODEL_RUN_INPUT_COLUMNS_MISSING",
                "来源表缺少 ODS 模板字段，请按模板补齐后重新提交", ModelSpecException.Kind.UNPROCESSABLE,
                Map.of("missingColumns", missing));
        error.initCause(estimateFailure);
        return error;
    }

    private static void requireRunOrdering(com.fasterxml.jackson.databind.JsonNode settings) {
        if(settings==null || !settings.isObject()) throw changed("固定加工版本的设置缺失，请重新部署完整版本");
        var keys=settings.has("deduplicateBy") ? settings.path("deduplicateBy") : settings.path("dedupBy");
        if(keys.isArray() && !keys.isEmpty() && !settings.path("deduplication").isObject()) {
            throw ModelRunPlanContract.invalid("已部署版本的去重尚未指定保留顺序，请配置业务排序和稳定字段、发布并重新部署后再运行");
        }
        for(var node:settings.path("pipeline").path("nodes")) {
            if("BASELINE".equals(node.path("kind").asText())) requireRunOrdering(node.path("config").path("settings"));
        }
    }

    public View get(String tenant,String actor,UUID plan,UUID id) {
        View value=plans.find(tenant,plan,id).orElseThrow(() -> new ModelSpecException("MODEL_RUN_PLAN_NOT_FOUND",
            "运行计划不存在",ModelSpecException.Kind.NOT_FOUND));
        requireOperator(tenant,actor,plan,value.bindingId());
        return value;
    }

    public void savePolicy(String tenant,String actor,UUID plan,UUID binding,UUID runPlanId,String checksum) {
        var value=requireCurrent(tenant,actor,plan,runPlanId,checksum);
        if(!value.request().selectedModelSpecIds().isEmpty()) {
            throw ModelRunPlanContract.invalid("定时运行配置必须覆盖整个加工任务");
        }
        if(!value.bindingId().equals(binding) || value.request().mode()!=ModelRunPlanContract.Mode.INCREMENTAL)
            throw ModelRunPlanContract.invalid("定时任务只支持逐键增量；范围替换须逐次确认完整输入后人工发起");
        plans.savePolicy(tenant,value);
    }

    View createScheduled(com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.OpenedRun run) {
        if(!"CRON".equals(run.triggerType()) || !ModelingSystemExecution.permits(run.tenantId(),run.planId())) {
            throw new ModelSpecException("MODEL_RUN_PLAN_FORBIDDEN","定时运行授权范围不匹配",ModelSpecException.Kind.FORBIDDEN);
        }
        var replay=plans.findByGroup(run.pipelineRunGroupId());
        if(replay.isPresent()) return replay.orElseThrow();
        var scope=plans.scope(run.tenantId(),run.planId(),run.bindingId());
        var policy=plans.policy(run.tenantId(),run.bindingId()).orElseThrow(() -> changed("请先保存输入任务、运行方式、范围及预算，再启用定时运行"));
        if (policy.mode()!=ModelRunPlanContract.Mode.INCREMENTAL) {
            throw changed("该定时配置需要逐次确认完整范围替换，请改为人工补数或重新配置逐键增量");
        }
        if(!scope.scopeChecksum().equals(policy.scopeChecksum()) || !scope.bundleChecksum().equals(policy.bundleChecksum())
            || !scope.environment().equals(policy.environment()) || !scope.targetKey().equals(policy.targetKey())) {
            throw changed("任务依赖版本或运行目标已变化，请重新确认定时配置");
        }
        var deployment = verifiedDeployment(scope.bundleChecksum());
        scope = withInputViews(run.tenantId(), scope, FrozenDbtView.read(deployment));
        var required=requiredSources(scope, deployedOdsInputs(run.tenantId(), run.planId(), deployment));
        var taskIds = new java.util.HashSet<Long>();
        for (var source : policy.sources()) {
            if (!required.containsKey(source.sourceBindingId())) throw changed("定时配置中的来源已不在任务范围内");
            taskIds.add(source.taskId());
        }
        try (var inputScope = ModelingSystemExecution.inputs(run.tenantId(), run.planId(), taskIds)) {
            var selected=new java.util.ArrayList<ModelRunPlanContract.SourceBatch>();
            for(var source:policy.sources()) {
                var version=required.get(source.sourceBindingId());
                var current=facts.latest(source.sourceBindingId(),version,source.taskId(),scope.environment());
                selected.add(new ModelRunPlanContract.SourceBatch(current.sourceBindingId(),current.resolvedVersion(),current.taskId(),
                    current.batchId(),current.executionId(),source.range()));
            }
            return createCore(run.tenantId(),"service:dts-airflow",run.planId(),run.bindingId(),"cron:"+run.pipelineRunGroupId(),
                new Request(scope.bindingVersion(),policy.mode(),selected,policy.outputRange(),policy.budget(),policy.replacementReason(),false,policy.changeIntent()),
                IGNORE_STAGE);
        }
    }

    public record SourceOption(UUID sourceBindingId, String resolvedVersion, String reference, List<InputFact> batches) {
        SourceOption(UUID sourceBindingId, String resolvedVersion, String reference) {
            this(sourceBindingId, resolvedVersion, reference, List.of());
        }
    }
    public record ModelOption(UUID modelSpecId, String name) {}
    void narrowRetiredSchedulePolicy(String tenant, UUID plan, UUID binding, String oldScope, String oldBundle,
        String nextScope, String nextBundle) {
        var policy = plans.policy(tenant, binding).orElse(null);
        if (policy == null || !oldScope.equals(policy.scopeChecksum()) || !Objects.equals(oldBundle,policy.bundleChecksum())) return;
        var deployment = verifiedDeployment(nextBundle);
        var scope = withInputViews(tenant,plans.scope(tenant,plan,binding),FrozenDbtView.read(deployment));
        var needed = requiredSources(scope,deployedOdsInputs(tenant,plan,deployment)).keySet();
        plans.narrowSchedulePolicy(tenant,binding,oldScope,oldBundle,nextScope,nextBundle,needed);
    }

    public record Options(
        int bindingVersion,
        List<SourceOption> sources,
        ModelExecutionBudget executorLimits,
        List<ModelOption> models,
        boolean incrementalSupported,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String incrementalDisabledReason, List<ModelOption> taskViews, int taskModelCount, List<UUID> inputViewIds
    ) {
        public Options(int bindingVersion, List<SourceOption> sources, ModelExecutionBudget executorLimits, List<ModelOption> models) {
            this(bindingVersion, sources, executorLimits, models, true, null, List.of(), models.size(), List.of());
        }
    }

    public Options options(String tenant, String actor, UUID plan, UUID binding) {
        return options(tenant, actor, plan, binding, List.of(), false);
    }

    public Options options(String tenant, String actor, UUID plan, UUID binding, List<UUID> selected, boolean includeDownstream) {
        return resolveOptions(tenant, actor, plan, binding, selected, includeDownstream, false);
    }

    public Options optionsWithBatches(String tenant, String actor, UUID plan, UUID binding,
        List<UUID> selected, boolean includeDownstream) {
        return resolveOptions(tenant, actor, plan, binding, selected, includeDownstream, true);
    }

    private Options resolveOptions(String tenant, String actor, UUID plan, UUID binding, List<UUID> selected,
        boolean includeDownstream, boolean loadBatches) {
        requireOperator(tenant, actor, plan, binding);
        var full = plans.scope(tenant, plan, binding);
        var deployment = verifiedDeployment(full.bundleChecksum());
        var views = FrozenDbtView.read(deployment);
        full = withInputViews(tenant, full, views);
        var knownOds = deployedOdsInputs(tenant, plan, deployment);
        var selection = selectModels(full, ModelRunPlanContract.validateModelSelection(selected, includeDownstream), includeDownstream, knownOds);
        requireViewAccess(tenant, plan, selection.scope().entries(), views);
        var members = deployments.bindingViews(tenant, binding);
        var inputViews = requireCurrentSelection(tenant, plan, full, selection, views, members);
        var options = options(tenant, plan, binding, selection.scope(), selection.modelIds(), selectedOdsInputs(knownOds, selection));
        var taskViews = members.stream()
            .map(view -> new ModelOption(view.modelSpecId(), view.name())).toList();
        if (!taskViews.isEmpty()) viewAccess.requireModels(tenant, plan, taskViews.stream().map(ModelOption::modelSpecId).toList());
        var sources = options.sources();
        if (loadBatches && !sources.isEmpty()) {
            if (!properties.getExecutionTargetKey().equals(full.targetKey()) || !"postgres".equalsIgnoreCase(properties.getAdapter())) {
                throw changed("任务目标与当前预算执行器不一致");
            }
            UUID dataSourceId = targetSources.targetDataSourceId().orElseThrow(() -> changed("当前执行目标未配置数据源"));
            var batchSources = sources.stream()
                .map(source -> new ModelRunInputFactsClient.BatchSource(source.sourceBindingId(), source.resolvedVersion(), source.reference()))
                .toList();
            var batches = facts.committedBatches(dataSourceId, full.environment(), batchSources);
            sources = sources.stream()
                .map(source -> new SourceOption(source.sourceBindingId(), source.resolvedVersion(), source.reference(),
                    batches.getOrDefault(source.sourceBindingId(), List.of())))
                .toList();
        }
        return new Options(options.bindingVersion(), sources, options.executorLimits(), options.models(), options.incrementalSupported(),
            options.incrementalDisabledReason(), taskViews, full.entries().size() + taskViews.size(), inputViews);
    }

    private Options options(String tenant, UUID plan, UUID binding, Scope scope, List<UUID> selectedModelIds, Map<UUID, OdsInput> odsInputs) {
        var options = new java.util.ArrayList<SourceOption>();
        for (var entry : requiredSources(scope, odsInputs).entrySet()) {
            String reference = inputReference(tenant, plan, odsInputs, entry.getKey(), entry.getValue());
            options.add(new SourceOption(entry.getKey(), entry.getValue(), reference));
        }
        var models = scope.entries().stream().map(entry -> new ModelOption(entry.modelSpecId(), ModelRunSelection.selector(entry))).toList();
        String incrementalDisabledReason = incrementalDisabledReason(tenant, plan, binding, scope, selectedModelIds);
        return new Options(scope.bindingVersion(), List.copyOf(options), properties.executionBudget(), models,
            incrementalDisabledReason == null, incrementalDisabledReason, List.of(), models.size(), List.of());
    }

    private String incrementalDisabledReason(String tenant, UUID plan, UUID binding, Scope scope, List<UUID> selectedModelIds) {
        if (scope.entries().isEmpty()) return null;
        var codeOwned = new java.util.HashSet<UUID>();
        var fixedSettings = plans.fixedSettings(tenant, plan, binding);
        if (fixedSettings != null) {
            for (var fixed : fixedSettings) {
                if (!selectedModelIds.isEmpty() && !selectedModelIds.contains(fixed.modelSpecId())) continue;
                if ("DBT_MANAGED".equals(fixed.ownership())) codeOwned.add(fixed.modelSpecId());
                if (!"DESIGNER_GENERATED".equals(fixed.ownership())) continue;
                try {
                    var settings = json.readTree(fixed.settingsJson());
                    if (settings.findValues("aggregations").stream().anyMatch(value -> value.isContainerNode() && !value.isEmpty())
                        || settings.findValues("kind").stream().anyMatch(value -> "AGGREGATE".equals(value.asText()) || "WINDOW".equals(value.asText()))) {
                        return "汇总和跨行窗口需要完整输入，请选择全量重算并核对各来源批次";
                    }
                } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                    // Validated strictly when creating the run plan.
                }
            }
        }
        for (var entry : scope.entries()) {
            String name = entry.dbtUniqueId().substring(entry.dbtUniqueId().lastIndexOf('.') + 1);
            var model = entry.artifacts().stream()
                .filter(a -> a.path().equals(name + ".sql") || a.path().endsWith("/" + name + ".sql"))
                .findFirst().orElse(null);
            if (model == null) continue;
            if (!"incremental".equals(model.materialization())
                || (model.executionSettings().get("unique_key") == null
                    && ModelingSqlReadSetGuard.staticUniqueKey(model.content()).isEmpty())) {
                return "逐键增量需要已编译的增量模型及唯一键，当前所选模型仅支持全量重算";
            }
        }
        var macros = ModelingSqlReadSetGuard.macroLibrary(scope.entries());
        for (var entry : scope.entries()) {
            boolean isCodeOwned = codeOwned.contains(entry.modelSpecId());
            for (var artifact : entry.artifacts()) {
                if (!artifact.path().startsWith("models/") || !artifact.path().endsWith(".sql")) continue;
                if (OdsPhysicalReferenceBridge.extractVerifiedPhysicalTarget(artifact.path(), artifact.content()) != null) continue;
                try {
                    var shape = ModelingSqlReadSetGuard.inspectShape(artifact.content(), macros);
                    if (shape.aggregates() || (isCodeOwned && shape.analytics())) {
                        return "所选 SQL 含聚合或跨行窗口，需要完整输入，请选择全量重算并核对各来源批次";
                    }
                } catch (ModelSpecException ignored) {
                    // Validated strictly when creating the run plan.
                }
            }
        }
        return null;
    }

    public InputFact selectBatch(String tenant, String actor, UUID plan, UUID binding, UUID sourceId, long taskId) {
        return selectBatch(tenant, actor, plan, binding, sourceId, taskId, List.of(), false);
    }

    public InputFact selectBatch(String tenant, String actor, UUID plan, UUID binding, UUID sourceId, long taskId,
        List<UUID> selected, boolean includeDownstream) {
        var option = options(tenant, actor, plan, binding, selected, includeDownstream).sources().stream()
            .filter(value -> value.sourceBindingId().equals(sourceId)).findFirst()
            .orElseThrow(() -> ModelRunPlanContract.invalid("所选来源不在任务版本范围内"));
        var scope = plans.scope(tenant, plan, binding);
        var fact = facts.latest(sourceId, option.resolvedVersion(), taskId, scope.environment());
        estimator.requireInputTarget(fact);
        if (!option.reference().equals(fact.tableName()) && !option.reference().equals(fact.schemaName()+"."+fact.tableName())) {
            throw changed("所选接入任务的落地表与模型来源不一致");
        }
        return fact;
    }

    public InputFact selectTableSnapshot(String tenant, String actor, UUID plan, UUID binding, UUID sourceId) {
        return selectTableSnapshot(tenant, actor, plan, binding, sourceId, List.of(), false);
    }

    public InputFact selectTableSnapshot(String tenant, String actor, UUID plan, UUID binding, UUID sourceId,
        List<UUID> selected, boolean includeDownstream) {
        var option = options(tenant, actor, plan, binding, selected, includeDownstream).sources().stream()
            .filter(value -> value.sourceBindingId().equals(sourceId)).findFirst()
            .orElseThrow(() -> ModelRunPlanContract.invalid("所选来源不在任务版本范围内"));
        return estimator.inspectTableSnapshot(sourceId, option.resolvedVersion(), option.reference(), clock.instant());
    }

    record InputAliases(Map<String, InputFact> sources, Map<String, InputFact> odsRefs) {}

    InputAliases aliases(String tenant, UUID plan, View value) {
        var odsInputs = deployedOdsInputs(tenant, plan, value.bundleChecksum());
        if (!value.request().selectedModelSpecIds().isEmpty()) {
            var pinnedSources = value.inputs().stream().map(InputFact::sourceBindingId).collect(java.util.stream.Collectors.toSet());
            odsInputs.keySet().retainAll(pinnedSources);
        }
        return inputAliases(tenant, plan, odsInputs, value.inputs());
    }

    public View requireCurrent(String tenant,String actor,UUID plan,UUID id,String expectedChecksum) {
        View value=get(tenant,actor,plan,id);
        ModelChangeImpactPolicy.requireSupported(value.request());
        if (!Objects.equals(value.checksum(),expectedChecksum) || !Objects.equals(value.checksum(),checksum(withChecksum(value,null)))) {
            throw changed("运行计划校验和不匹配");
        }
        if (value.consumedRunGroupId()==null && !clock.instant().isBefore(value.expiresAt())) throw changed("运行计划已过期，请重新计划");
        var full = plans.scope(tenant, plan, value.bindingId());
        requireScope(value, full);
        var deployment = verifiedDeployment(value.bundleChecksum());
        var views = FrozenDbtView.read(deployment);
        full = withInputViews(tenant, full, views);
        var selection = selectModels(full, value.request().selectedModelSpecIds(), false,
            value.request().selectedModelSpecIds().isEmpty() ? Map.of() : deployedOdsInputs(tenant, plan, deployment));
        requireViewAccess(tenant, plan, selection.scope().entries(), views);
        if (value.consumedRunGroupId() == null) {
            requireCurrentSelection(tenant, plan, full, selection, views, deployments.bindingViews(tenant, value.bindingId()));
        }
        upstreamData.requireCurrent(tenant,plan,value.bindingId(),value.environment(),value.targetKey(),value.upstreams());
        var currentOdsInputs = value.request().sources().stream()
            .anyMatch(source -> source.effectiveScope() == ModelRunPlanContract.InputScope.TABLE_SNAPSHOT)
            ? deployedOdsInputs(tenant, plan, value.bundleChecksum()) : Map.<UUID, OdsInput>of();
        for (var expected : value.request().sources()) {
            var pinned = value.inputs().stream().filter(f -> f.sourceBindingId().equals(expected.sourceBindingId())).findFirst().orElseThrow();
            if (expected.effectiveScope() == ModelRunPlanContract.InputScope.TABLE_SNAPSHOT) {
                String reference = inputReference(tenant, plan, currentOdsInputs, expected.sourceBindingId(), expected.resolvedVersion());
                var current = estimator.inspectTableSnapshot(expected.sourceBindingId(), expected.resolvedVersion(), reference, pinned.committedAt());
                if (!pinned.equals(current)) throw changed("来源表全量快照已变化，请重新生成运行计划");
            } else {
                var current = facts.readForRunPlan(expected, value.environment());
                if (!pinned.equals(current)) throw changed("输入数据批次已变化，请重新生成运行计划");
            }
        }
        aliases(tenant, plan, value);
        return value;
    }

    record OdsInput(String dbtRef, String reference, String version) {}

    private static ModelRunSelection.Selection selectModels(Scope full, List<UUID> models, boolean includeDownstream,
        Map<UUID, OdsInput> odsInputs) {
        Set<String> odsRefs = odsInputs.values().stream().map(OdsInput::dbtRef).collect(java.util.stream.Collectors.toSet());
        return ModelRunSelection.resolve(full, models, includeDownstream, odsRefs);
    }

    private List<UUID> requireCurrentSelection(String tenant, UUID plan, Scope full, ModelRunSelection.Selection selection,
        List<FrozenDbtView> views, List<PlanningViewMember> members) {
        var writers = selection.scope().entries().stream().map(DbtScopedProjectService.CandidateArtifactEntry::modelSpecId)
            .collect(java.util.stream.Collectors.toSet());
        var structureWriters = deployments.structureWriterIds(tenant, full.bindingId());
        var dependencies = new TaskViewDependencies(views);
        var inputs = dependencies.inputs(writers);
        var verifiedViews = deployments.loadVerifiedViewScope(tenant, plan, full.environment(), full.targetKey()).stream()
            .collect(java.util.stream.Collectors.toMap(PlanExecutionDeploymentRepository.StructureBuildBinding::modelSpecId,
                java.util.function.Function.identity()));
        var changedWriters = full.entries().stream().map(DbtScopedProjectService.CandidateArtifactEntry::modelSpecId)
            .filter(verifiedViews::containsKey).toList();
        var upstreams = selection.modelIds().isEmpty() || (views.isEmpty() && changedWriters.isEmpty() && structureWriters.isEmpty())
            ? Set.<UUID>of() : ModelRunSelection.upstreamWriters(full, selection);
        if (changedWriters.stream().anyMatch(id -> writers.contains(id) || upstreams.contains(id))) {
            throw changed("任务中的写入表已构建为视图，请先同步或重新部署加工任务");
        }
        var staleMembers = members.stream().filter(member -> !TaskViewDependencies.matches(member, verifiedViews.get(member.modelSpecId())))
            .map(PlanningViewMember::modelSpecId).collect(java.util.stream.Collectors.toSet());
        java.util.function.Predicate<OperationalModelDependencies.Pin> stale = pin -> staleMembers.contains(pin.modelSpecId())
            || !TaskViewDependencies.matches(pin, verifiedViews.get(pin.modelSpecId()));
        for (var pin : inputs) {
            if (stale.test(pin)) throw changed("本次依赖的视图「" + ModelRunSelection.selector(pin.dbtUniqueId())
                + "」与当前已核验版本不一致，请先核对下游引用并同步或重新部署加工任务");
        }
        if (dependencies.inputs(upstreams).stream().anyMatch(stale)) {
            throw changed("所选模型读取的上游表依赖已变更的视图，请更新加工任务并重算受影响的上游表");
        }
        var inputIds = inputs.stream().map(OperationalModelDependencies.Pin::modelSpecId).sorted().toList();
        if (selection.modelIds().isEmpty() && structureWriters.isEmpty()) return inputIds;
        var tables = deployments.loadVerifiedStructureScope(tenant, plan, full.environment(), full.targetKey()).stream()
            .collect(java.util.stream.Collectors.toMap(PlanExecutionDeploymentRepository.StructureBuildBinding::modelSpecId,
                java.util.function.Function.identity()));
        for (var entry : full.entries()) {
            UUID id = entry.modelSpecId();
            boolean fromStructure = structureWriters.contains(id) && (writers.contains(id) || upstreams.contains(id));
            boolean selectedOrRead = !selection.modelIds().isEmpty()
                && (writers.contains(id) || selection.references().contains(ModelRunSelection.selector(entry)));
            if (!fromStructure && !selectedOrRead) continue;
            var build = tables.get(id);
            if (fromStructure && build == null) {
                throw changed("写入目标「" + ModelRunSelection.selector(entry) + "」缺少当前已核验的表结构，请重新构建并同步加工任务");
            }
            if (build != null && (entry.modelRevision() != build.modelRevision() || !entry.modelChecksum().equals(build.modelChecksum())
                || entry.implementationRevision() != build.implementationRevision()
                || !entry.implementationChecksum().equals(build.implementationChecksum()))) {
                throw changed("所选范围含有更新的已核验模型，请先在调度计划同步加工任务");
            }
        }
        return inputIds;
    }

    private static Map<UUID, OdsInput> selectedOdsInputs(Map<UUID, OdsInput> all, ModelRunSelection.Selection selection) {
        if (selection.modelIds().isEmpty()) return all;
        var result = new LinkedHashMap<UUID, OdsInput>();
        all.forEach((id, input) -> {
            if (selection.references().contains(input.dbtRef())) result.put(id, input);
        });
        return result;
    }

    Scope withInputViews(String tenant, Scope scope, java.nio.file.Path project) {
        var views = FrozenDbtView.read(project);
        var expanded = withInputViews(tenant, scope, views);
        requireViewAccess(tenant, scope.planId(), expanded.entries(), views);
        return expanded;
    }

    private static Scope withInputViews(String tenant, Scope scope, List<FrozenDbtView> views) {
        if (views.isEmpty()) return scope;
        var entries = FrozenDbtView.attach(scope.entries(), views);
        var inputs = new java.util.ArrayList<>(scope.inputs());
        inputs.addAll(FrozenDbtView.inputSnapshots(tenant, scope.planId(), scope.entries(), views));
        return new Scope(scope.planId(), scope.bindingId(), scope.bindingVersion(), scope.environment(), scope.targetKey(),
            scope.scopeChecksum(), scope.deploymentChecksum(), scope.bundleChecksum(), entries, List.copyOf(inputs));
    }

    record RunViewInputs(List<DbtScopedProjectService.CandidateArtifactEntry> entries, List<InputSnapshot> snapshots) {}

    RunViewInputs resolveInputViews(String tenant, UUID plan, List<DbtScopedProjectService.CandidateArtifactEntry> entries,
        String bundleChecksum) {
        var views = FrozenDbtView.read(scopedProjects.verifyCandidateProject(bundleChecksum));
        var expanded = FrozenDbtView.attach(entries, views);
        requireViewAccess(tenant, plan, expanded, views);
        return new RunViewInputs(expanded, FrozenDbtView.inputSnapshots(tenant, plan, entries, views));
    }

    private void requireViewAccess(String tenant, UUID plan, List<DbtScopedProjectService.CandidateArtifactEntry> entries,
        List<FrozenDbtView> views) {
        if (views.isEmpty()) return;
        var paths = entries.stream().flatMap(entry -> entry.artifacts().stream()).map(DbtScopedProjectService.CandidateArtifact::path)
            .collect(java.util.stream.Collectors.toSet());
        viewAccess.requireModels(tenant, plan, views.stream().map(FrozenDbtView::pin)
            .filter(pin -> paths.contains(FrozenDbtView.path(pin.dbtUniqueId()))).map(OperationalModelDependencies.Pin::modelSpecId).toList());
    }

    java.nio.file.Path verifiedDeployment(String checksum) {
        if (checksum == null || !checksum.matches("[0-9a-f]{64}")) {
            throw changed("任务尚未固定依赖包，请重新部署已发布版本");
        }
        try {
            return scopedProjects.verifyCandidateProject(checksum);
        } catch (DbtScopedProjectService.ScopedProjectException failure) {
            if (!Set.of("MATERIALIZATION_BUNDLE_MISSING", "MATERIALIZATION_BUNDLE_CONFLICT").contains(failure.code())) throw failure;
            var unavailable = changed("任务固定依赖包缺失或校验失败，请重新同步或部署加工任务");
            unavailable.initCause(failure);
            throw unavailable;
        }
    }

    Map<UUID, OdsInput> deployedOdsInputs(String tenant, UUID plan, String checksum) {
        return deployedOdsInputs(tenant, plan, verifiedDeployment(checksum));
    }

    private Map<UUID, OdsInput> deployedOdsInputs(String tenant, UUID plan, java.nio.file.Path project) {
        Map<UUID, OdsInput> result = new LinkedHashMap<>();
        OdsPhysicalReferenceBridge.deployedTargets(project).forEach((ref, relation) -> {
            String identity = "deployed-ods:" + tenant + ":" + plan + ":" + ref;
            UUID source = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
            result.put(source, new OdsInput(ref, relation, ModelRunPlanSqlCompiler.sha256(identity + ":" + relation)));
        });
        return result;
    }

    private String inputReference(String tenant, UUID plan, Map<UUID, OdsInput> odsInputs, UUID id, String version) {
        var ods = odsInputs.get(id);
        if (ods != null) {
            if (!ods.version().equals(version)) throw changed("任务 ODS 来源版本已变化");
            return ods.reference();
        }
        var source = sources.resolveCurrentBindingForCompiler(tenant, plan, id, version)
            .orElseThrow(() -> changed("固定来源已变化或当前操作人无权读取"));
        if (source.kind() != ModelSpecContract.SourceKind.TABLE) throw changed("此来源尚不能固定到接入数据批次");
        return source.ref();
    }

    private InputAliases inputAliases(String tenant, UUID plan, Map<UUID, OdsInput> odsInputs, List<InputFact> facts) {
        Map<String, InputFact> aliases = new LinkedHashMap<>();
        Map<String, InputFact> odsRefs = new LinkedHashMap<>();
        for (var fact : facts) {
            String reference = inputReference(tenant, plan, odsInputs, fact.sourceBindingId(), fact.resolvedVersion());
            if (!reference.equals(fact.schemaName() + "." + fact.tableName()) && !reference.equals(fact.tableName())) {
                throw changed("批次物理目标与固定来源不一致");
            }
            var ods = odsInputs.get(fact.sourceBindingId());
            if (ods != null) {
                odsRefs.put(ods.dbtRef(), fact);
            } else {
                String alias = reference.contains(".") ? reference : "ods." + reference;
                aliases.put(alias.toLowerCase(java.util.Locale.ROOT), fact);
            }
        }
        if (odsRefs.size() != odsInputs.size()) throw changed("运行计划缺少已部署 ODS 来源的输入批次");
        return new InputAliases(aliases, odsRefs);
    }

    private Map<UUID,String> requiredSources(Scope scope, Map<UUID, OdsInput> odsInputs) {
        Map<UUID,String> required=new LinkedHashMap<>();
        var generated = new ModelRunSelection.GeneratedSources(scope.entries());
        for (var root : scope.inputs()) {
            var inputs=read(root.inputsJson());
            if (!inputs.isArray()) throw changed("固定实现缺少输入快照");
            if ("GENERATED".equals(root.inputMode()) && root.sourceRefsJson() != null && !root.sourceRefsJson().isBlank()) {
                var refs = read(root.sourceRefsJson());
                if (!refs.isArray()) throw changed("固定模型缺少来源版本");
                for (var ref : refs) {
                    UUID sourceBindingId = parseUuid(ref.path("sourceBindingId").asText(null));
                    String version = ref.path("resolvedVersion").textValue();
                    if (generated.includes(root.dbtUniqueId(), ref, sourceBindingId,
                        () -> sources.resolveCurrentBindingForCompiler(root.tenantId(), root.planId(), sourceBindingId, version)
                            .map(ModelSpecContract.SourceRef::ref).orElse(null))) {
                        addRequiredSource(required, ref);
                    }
                }
            }
            for (var input : inputs) {
                if ("PHYSICAL_ASSET".equals(root.inputMode())) {
                    addRequiredSource(required, input);
                } else if ("UPSTREAM_MODEL".equals(root.inputMode())) {
                    UUID id = parseUuid(input.path("modelSpecId").asText(null));
                    if (id == null) throw changed("固定上游模型标识缺失或无效");
                    var parent=scope.inputs().stream().filter(p -> p.modelSpecId().equals(id)).findFirst().orElse(null);
                    if(parent==null) continue;
                    if (!parent.dbtUniqueId().equals(input.path("dbtUniqueId").asText())
                        || parent.modelRevision()!=input.path("revision").asInt() || !parent.modelChecksum().equals(input.path("checksum").asText())
                        || parent.implementationRevision()!=input.path("implementationRevision").asInt()
                        || !parent.implementationChecksum().equals(input.path("implementationChecksum").asText())) {
                        throw changed("内部上游版本与任务快照不匹配");
                    }
                } else if (!"GENERATED".equals(root.inputMode())) throw changed("固定实现的来源类型无法识别");
            }
        }
        if (!required.keySet().containsAll(generated.importedIds())) throw changed("导入来源缺少固定版本");
        var direct = generated.requiredDirectNames(scope.inputs());
        if (!direct.isEmpty()) {
            var root = scope.inputs().getFirst();
            for (var pin : required.entrySet()) {
                String reference = inputReference(root.tenantId(), scope.planId(), Map.of(), pin.getKey(), pin.getValue());
                direct.remove(ModelRunSelection.GeneratedSources.sourceName(reference));
            }
            if (!direct.isEmpty()) throw changed("加工 SQL 的来源缺少可验证的固定版本");
        }
        odsInputs.forEach((id, ods) -> {
            if (required.putIfAbsent(id, ods.version()) != null) throw changed("任务包含冲突的来源标识");
        });
        return required;
    }
    private static void addRequiredSource(Map<UUID,String> required, com.fasterxml.jackson.databind.JsonNode input) {
        var id=parseUuid(input.path("sourceBindingId").asText(null));
        if (id==null) throw changed("固定来源标识缺失或无效");
        String version=input.path("resolvedVersion").textValue();
        if (version==null || version.isBlank()) throw changed("固定来源版本缺失");
        var old=required.putIfAbsent(id,version);
        if (old!=null && !old.equals(version)) throw changed("任务包含冲突的来源版本");
    }
    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
    private List<OperationalModelDependencies.Pin> requiredUpstreams(Scope scope, java.nio.file.Path deployment) {
        return requiredUpstreams(scope, GeneratedModelDependencyPins.readDeployment(deployment));
    }

    private List<OperationalModelDependencies.Pin> requiredUpstreams(Scope scope, List<OperationalModelDependencies.Pin> generated) {
        var required=new LinkedHashMap<UUID,OperationalModelDependencies.Pin>();
        generated.forEach(pin -> required.put(pin.modelSpecId(), pin));
        for(var root:scope.inputs()) if("UPSTREAM_MODEL".equals(root.inputMode())) for(var input:read(root.inputsJson())) {
            UUID id=parseUuid(input.path("modelSpecId").asText(null));
            if(id==null) throw changed("固定上游模型标识缺失或无效");
            if(scope.inputs().stream().anyMatch(parent -> parent.modelSpecId().equals(id))) continue;
            var pin=new OperationalModelDependencies.Pin(id,input.path("revision").asInt(),input.path("checksum").asText(),
                input.path("implementationRevision").asInt(),input.path("implementationChecksum").asText(),input.path("dbtUniqueId").asText());
            var old=required.putIfAbsent(id,pin);
            if(old!=null && !old.equals(pin)) throw changed("外部上游包含冲突的版本");
        }
        return List.copyOf(required.values());
    }

    private List<OperationalModelDependencies.Pin> subsetUpstreams(Scope full, ModelRunSelection.Selection selection,
        java.nio.file.Path deployment) {
        var required = new LinkedHashMap<UUID, OperationalModelDependencies.Pin>();
        var generated = GeneratedModelDependencyPins.readDeployment(deployment).stream()
            .filter(pin -> selection.references().contains(ModelRunSelection.selector(pin.dbtUniqueId()))).toList();
        for (var pin : requiredUpstreams(selection.scope(), generated)) required.put(pin.modelSpecId(), pin);
        for (var entry : full.entries()) {
            if (!selection.references().contains(ModelRunSelection.selector(entry))) continue;
            var pin = new OperationalModelDependencies.Pin(entry.modelSpecId(), entry.modelRevision(), entry.modelChecksum(),
                entry.implementationRevision(), entry.implementationChecksum(), entry.dbtUniqueId());
            var previous = required.putIfAbsent(entry.modelSpecId(), pin);
            if (previous != null && !previous.equals(pin)) throw changed("选中的模型与未选上游版本不一致");
        }
        for (var target : selection.managedTargets()) {
            if (!selection.odsRefs().contains(target.selector())
                && required.values().stream().noneMatch(pin -> target.dbtUniqueId().equals(pin.dbtUniqueId()))
                && selection.scope().entries().stream().noneMatch(entry -> target.dbtUniqueId().equals(entry.dbtUniqueId()))) {
                throw changed("任务缺少与固定引用一致的上游数据版本");
            }
        }
        return List.copyOf(required.values());
    }
    private com.fasterxml.jackson.databind.JsonNode read(String value) {
        try { return json.readTree(value); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("Invalid immutable implementation inputs",failure); }
    }
    private void requireOperator(String tenant,String actor,UUID plan,UUID binding) {
        var roles=duties.currentDuties();
        if (actor==null || roles==null || !roles.contains(DeliveryActorRole.RELEASE_OPERATOR) || !access.canMaintain(tenant,plan,actor)) {
            throw new ModelSpecException("MODEL_RUN_PLAN_FORBIDDEN","需要任务运行权限和规划维护权限",ModelSpecException.Kind.FORBIDDEN);
        }
        access.requireBindingOperation(tenant,plan,binding,actor);
    }
    static void requireScope(View value,Scope scope) {
        if (value.bindingVersion()!=scope.bindingVersion() || !Objects.equals(value.scopeChecksum(),scope.scopeChecksum())
            || !Objects.equals(value.deploymentChecksum(),scope.deploymentChecksum()) || !Objects.equals(value.bundleChecksum(),scope.bundleChecksum())
            || !Objects.equals(value.environment(),scope.environment()) || !Objects.equals(value.targetKey(),scope.targetKey())) {
            throw changed("任务部署或运行范围已变化，请重新生成计划");
        }
    }
    private String checksum(View value) {
        var canonical=json.valueToTree(value);
        ((com.fasterxml.jackson.databind.node.ObjectNode)canonical).remove("checksum");
        ((com.fasterxml.jackson.databind.node.ObjectNode)canonical).remove("consumedRunGroupId");
        return com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum.compute(canonical);
    }
    private static View withChecksum(View value,String checksum) {
        return new View(value.id(),value.planId(),value.bindingId(),value.bindingVersion(),value.environment(),value.targetKey(),
            value.target(),value.scopeChecksum(),value.deploymentChecksum(),value.bundleChecksum(),checksum,value.request(),value.inputs(),value.upstreams(),value.estimates(),
            value.createdAt(),value.expiresAt(),value.consumedRunGroupId());
    }
    private static ModelSpecException changed(String message) {
        return new ModelSpecException("MODEL_RUN_PLAN_STALE",message,ModelSpecException.Kind.CONFLICT);
    }
}
