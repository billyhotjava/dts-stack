package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.Scope;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Plans computation independently of model publication, DDL, quality and asset registration. */
@Service
public class ModelRunPlanService {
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
    @Autowired(required = false)
    private com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository odsTemplates;
    @Autowired(required = false)
    private com.yuzhi.dts.platform.service.etl.DbtConfigService dbtConfig;
    @Autowired(required = false)
    private OdsPhysicalTablePrecheckService odsPhysicalPrecheck;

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
        requireOperator(tenant,actor,plan,binding);
        return createCore(tenant,actor,plan,binding,key,request);
    }

    private View createCore(String tenant,String actor,UUID plan,UUID binding,String key,Request request) {
        if (key==null || key.isBlank() || key.length()>200 || request==null) throw ModelRunPlanContract.invalid("请提供幂等键和运行计划");
        ModelChangeImpactPolicy.requireSupported(request);
        UUID id=UUID.nameUUIDFromBytes(("model-run-plan:"+tenant+":"+actor+":"+plan+":"+binding+":"+key).getBytes(StandardCharsets.UTF_8));
        Scope scope=plans.scope(tenant,plan,binding);
        if (scope.bundleChecksum()==null || !scope.bundleChecksum().matches("[0-9a-f]{64}")) {
            throw changed("任务尚未固定依赖包，请重新部署已发布版本");
        }
        if (scope.bindingVersion()!=request.bindingVersion()) throw changed("任务版本已变化，请重新生成运行计划");
        var codeOwned = new java.util.HashSet<UUID>();
        for(var fixed:plans.fixedSettings(tenant,plan,binding)) {
            if ("DBT_MANAGED".equals(fixed.ownership())) codeOwned.add(fixed.modelSpecId());
            if(!"DESIGNER_GENERATED".equals(fixed.ownership())) continue;
            try {
                var settings=json.readTree(fixed.settingsJson());
                if (request.mode()==ModelRunPlanContract.Mode.INCREMENTAL && (
                    settings.findValues("aggregations").stream().anyMatch(value -> value.isContainerNode() && !value.isEmpty())
                    || settings.findValues("kind").stream().anyMatch(value -> "AGGREGATE".equals(value.asText()) || "WINDOW".equals(value.asText())))) {
                    throw ModelRunPlanContract.invalid("汇总和跨行窗口不能只用变化行替换历史结果；请准备完整范围输入，选择范围补数或首次装载");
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
        Map<UUID,String> required=requiredSources(scope);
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
        Map<String,InputFact> aliases=new LinkedHashMap<>();
        long deadline=System.nanoTime()+30_000_000_000L;
        for (var expected : request.sources()) {
            if (System.nanoTime()>=deadline) throw changed("读取输入批次超时，请缩小任务范围后重新计划");
            if (!Objects.equals(required.get(expected.sourceBindingId()),expected.resolvedVersion())) throw changed("输入来源版本不匹配");
            var source=sources.resolveCurrentBindingForCompiler(tenant,plan,expected.sourceBindingId(),expected.resolvedVersion())
                .orElseThrow(() -> changed("固定来源已变化或当前操作人无权读取"));
            if (source.kind()!=ModelSpecContract.SourceKind.TABLE) throw changed("此来源尚不能固定到接入数据批次");
            var fact=facts.read(expected,scope.environment());
            String reference=source.ref().contains(".") ? source.ref() : "ods."+source.ref();
            if (!source.ref().equals(fact.schemaName()+"."+fact.tableName()) && !source.ref().equals(fact.tableName())) {
                throw changed("批次物理目标与固定来源不一致");
            }
            aliases.put(reference.toLowerCase(java.util.Locale.ROOT),fact);
            input.add(fact);
        }
        var upstreams=upstreamData.plan(tenant,plan,binding,scope.environment(),requiredUpstreams(scope),request.budget());
        var odsBridges=resolveOdsBridgeSchemasByTable(tenant,scope,upstreams);
        var queries=ModelRunPlanSqlCompiler.compile(scope.entries(),input,request,aliases,upstreams,odsBridges);
        if (request.mode()==ModelRunPlanContract.Mode.INCREMENTAL && queries.stream().anyMatch(query ->
            query.aggregates() || codeOwned.contains(query.modelSpecId()) && query.analytics())) {
            throw ModelRunPlanContract.invalid("所选SQL含聚合或跨行窗口，无法证明变化批次能独立更新目标；请选择已确认完整输入范围的补数");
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
        var estimated=estimator.estimate(queries,input,request.budget(),upstreams);
        if(estimated.target().schema().startsWith("__dts_")) throw ModelRunPlanContract.invalid("该数据库命名空间保留给平台运行控制，请选择业务目标");
        var now=clock.instant();
        View unsigned=new View(id,plan,binding,scope.bindingVersion(),scope.environment(),scope.targetKey(),estimated.target(),scope.scopeChecksum(),
            scope.deploymentChecksum(),scope.bundleChecksum(),null,request,List.copyOf(input),upstreams,estimated.estimates(),now,now.plusSeconds(300),null);
        View value=withChecksum(unsigned,checksum(unsigned));
        plans.save(tenant,actor,value);
        View stored=plans.find(tenant,plan,id).orElseThrow(() -> new IllegalStateException("Run plan was not persisted"));
        if (!json.valueToTree(stored.request()).equals(json.valueToTree(request))) throw changed("运行计划并发提交冲突");
        return stored;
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
        var required=requiredSources(scope);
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
                new Request(scope.bindingVersion(),policy.mode(),selected,policy.outputRange(),policy.budget(),policy.replacementReason(),false,policy.changeIntent()));
        }
    }

    public record SourceOption(UUID sourceBindingId, String resolvedVersion, String reference) {}
    public record Options(int bindingVersion, List<SourceOption> sources, ModelExecutionBudget executorLimits) {}

    public Options options(String tenant, String actor, UUID plan, UUID binding) {
        requireOperator(tenant, actor, plan, binding);
        var scope = plans.scope(tenant, plan, binding);
        var options = new java.util.ArrayList<SourceOption>();
        for (var entry : requiredSources(scope).entrySet()) {
            var source = sources.resolveCurrentBindingForCompiler(tenant, plan, entry.getKey(), entry.getValue())
                .orElseThrow(() -> changed("任务来源版本已变化或不可读取"));
            options.add(new SourceOption(entry.getKey(), entry.getValue(), source.ref()));
        }
        return new Options(scope.bindingVersion(), List.copyOf(options), properties.executionBudget());
    }

    public InputFact selectBatch(String tenant, String actor, UUID plan, UUID binding, UUID sourceId, long taskId) {
        var option = options(tenant, actor, plan, binding).sources().stream()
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

    public Map<String,InputFact> aliases(String tenant,UUID plan,View value) {
        Map<String,InputFact> result=new LinkedHashMap<>();
        for(var fact:value.inputs()) {
            var source=sources.resolveCurrentBindingForCompiler(tenant,plan,fact.sourceBindingId(),fact.resolvedVersion())
                .orElseThrow(() -> changed("固定来源已变化或不可读取"));
            String reference=source.ref().contains(".")?source.ref():"ods."+source.ref();
            result.put(reference.toLowerCase(java.util.Locale.ROOT),fact);
        }
        return result;
    }

    public View requireCurrent(String tenant,String actor,UUID plan,UUID id,String expectedChecksum) {
        View value=get(tenant,actor,plan,id);
        ModelChangeImpactPolicy.requireSupported(value.request());
        if (!Objects.equals(value.checksum(),expectedChecksum) || !Objects.equals(value.checksum(),checksum(withChecksum(value,null)))) {
            throw changed("运行计划校验和不匹配");
        }
        if (value.consumedRunGroupId()==null && !clock.instant().isBefore(value.expiresAt())) throw changed("运行计划已过期，请重新计划");
        requireScope(value,plans.scope(tenant,plan,value.bindingId()));
        upstreamData.requireCurrent(tenant,plan,value.bindingId(),value.environment(),value.targetKey(),value.upstreams());
        for (var expected : value.request().sources()) {
            var current=facts.read(expected,value.environment());
            var pinned=value.inputs().stream().filter(f -> f.sourceBindingId().equals(expected.sourceBindingId())).findFirst().orElseThrow();
            if (!pinned.equals(current)) throw changed("输入数据批次已变化，请重新生成运行计划");
            if (sources.resolveCurrentBindingForCompiler(tenant,plan,expected.sourceBindingId(),expected.resolvedVersion()).isEmpty()) {
                throw changed("输入来源版本或权限已变化");
            }
        }
        return value;
    }

    private Map<UUID,String> requiredSources(Scope scope) {
        Map<UUID,String> required=new LinkedHashMap<>();
        for (var root : scope.inputs()) {
            var inputs=read(root.inputsJson());
            if (!inputs.isArray()) throw changed("固定实现缺少输入快照");
            for (var input : inputs) {
                if ("PHYSICAL_ASSET".equals(root.inputMode())) {
                    var id=UUID.fromString(input.path("sourceBindingId").asText());
                    String version=input.path("resolvedVersion").textValue();
                    if (version==null || version.isBlank()) throw changed("固定来源版本缺失");
                    var old=required.putIfAbsent(id,version);
                    if (old!=null && !old.equals(version)) throw changed("任务包含冲突的来源版本");
                } else if ("UPSTREAM_MODEL".equals(root.inputMode())) {
                    UUID id=UUID.fromString(input.path("modelSpecId").asText());
                    var parent=scope.inputs().stream().filter(p -> p.modelSpecId().equals(id)).findFirst().orElse(null);
                    if(parent==null) continue;
                    if (parent.modelRevision()!=input.path("revision").asInt() || !parent.modelChecksum().equals(input.path("checksum").asText())
                        || parent.implementationRevision()!=input.path("implementationRevision").asInt()
                        || !parent.implementationChecksum().equals(input.path("implementationChecksum").asText())) {
                        throw changed("内部上游版本与任务快照不匹配");
                    }
                } else if (!"GENERATED".equals(root.inputMode())) throw changed("固定实现的来源类型无法识别");
            }
        }
        return required;
    }
    private List<OperationalModelDependencies.Pin> requiredUpstreams(Scope scope) {
        var required=new LinkedHashMap<UUID,OperationalModelDependencies.Pin>();
        for(var root:scope.inputs()) if("UPSTREAM_MODEL".equals(root.inputMode())) for(var input:read(root.inputsJson())) {
            UUID id=UUID.fromString(input.path("modelSpecId").asText());
            if(scope.inputs().stream().anyMatch(parent -> parent.modelSpecId().equals(id))) continue;
            var pin=new OperationalModelDependencies.Pin(id,input.path("revision").asInt(),input.path("checksum").asText(),
                input.path("implementationRevision").asInt(),input.path("implementationChecksum").asText(),input.path("dbtUniqueId").asText());
            var old=required.putIfAbsent(id,pin);
            if(old!=null && !old.equals(pin)) throw changed("外部上游包含冲突的版本");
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

    private Map<String, String> resolveOdsBridgeSchemasByTable(
        String tenant,
        Scope scope,
        List<ModelRunPlanContract.UpstreamInput> upstreams
    ) {
        if (odsTemplates == null || scope == null || scope.entries() == null || scope.entries().isEmpty()) {
            return Map.of();
        }
        java.util.Set<String> internalOrUpstream = new java.util.LinkedHashSet<>();
        if (upstreams != null) {
            for (var upstream : upstreams) {
                String uid = upstream.pin().dbtUniqueId();
                int dot = uid.lastIndexOf('.');
                if (dot >= 0 && dot + 1 < uid.length()) {
                    internalOrUpstream.add(uid.substring(dot + 1).toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        java.util.List<String> sqlTexts = new java.util.ArrayList<>();
        java.util.Set<String> rawRefs = new java.util.LinkedHashSet<>();
        for (var entry : scope.entries()) {
            for (var artifact : entry.artifacts()) {
                if (!artifact.path().startsWith("models/") || !artifact.path().endsWith(".sql")) continue;
                if (OdsPhysicalReferenceBridge.isBridgePath(artifact.path())) continue;
                String name = artifact.path().substring(artifact.path().lastIndexOf('/') + 1, artifact.path().length() - 4);
                internalOrUpstream.add(name.toLowerCase(java.util.Locale.ROOT));
                sqlTexts.add(artifact.content());
                rawRefs.addAll(OdsPhysicalTablePrecheckService.extractRefNames(artifact.content()));
            }
        }
        rawRefs.removeAll(internalOrUpstream);
        if (rawRefs.isEmpty()) {
            return Map.of();
        }
        var found = odsTemplates.findByTableNames(tenant, rawRefs);
        if (found == null || found.isEmpty()) {
            return Map.of();
        }
        String runtimeSchema = null;
        if (dbtConfig != null) {
            try {
                var cfg = dbtConfig.loadRuntimeConfig();
                if (cfg != null && cfg.schema() != null && !cfg.schema().isBlank()) {
                    runtimeSchema = cfg.schema().trim().toLowerCase(java.util.Locale.ROOT);
                }
            } catch (RuntimeException ignored) {}
        }
        Map<String, String> bridges = new LinkedHashMap<>();
        for (var template : found) {
            if (template == null || template.tableName() == null || template.tableName().isBlank()) continue;
            String schema = runtimeSchema != null
                ? runtimeSchema
                : (template.schemaName() != null && !template.schemaName().isBlank()
                    ? template.schemaName().trim().toLowerCase(java.util.Locale.ROOT)
                    : "public");
            bridges.put(template.tableName().trim().toLowerCase(java.util.Locale.ROOT), schema);
        }
        if (!bridges.isEmpty() && odsPhysicalPrecheck != null) {
            var report = odsPhysicalPrecheck.checkDownstreamReferences(tenant, sqlTexts, bridges.keySet());
            if (!report.passed()) {
                var failedTable = report.tables().stream().filter(t -> !t.passed()).findFirst().orElse(null);
                String code = failedTable != null && failedTable.statusCode() != null
                    ? failedTable.statusCode()
                    : (report.errorCode() != null ? report.errorCode() : "ODS_PHYSICAL_PRECHECK_BLOCKED");
                String msg = failedTable != null && failedTable.message() != null
                    ? failedTable.message()
                    : report.message();
                throw new ModelSpecException(code, msg, ModelSpecException.Kind.UNPROCESSABLE);
            }
        }
        return Map.copyOf(bridges);
    }
}
