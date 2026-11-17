package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.InputMode;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.PhysicalAssetInput;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Budget;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.SourceBatch;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.PhysicalColumn;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.stereotype.Service;

/** Bounded, actor-owned draft preview handles. They never write a model, run receipt or warehouse relation. */
@Service
public class ModelNodePreviewService {
    @org.springframework.beans.factory.annotation.Autowired
    private ModelUpstreamDataPlanner upstreamData;
    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.config.ModelMaterializationProperties runtime;
    @org.springframework.beans.factory.annotation.Autowired
    private ModelReferenceCodeSnapshotService referenceCodeSnapshots;
    public record Request(int modelRevision,String modelChecksum,int implementationRevision,String implementationChecksum,
        Object pipeline,String selectedStepId,List<SourceBatch> sources,Budget budget,int sampleRowsPerInput,int limit,String environment) {}
    public record Result(UUID previewId,UUID modelSpecId,int modelRevision,String implementationChecksum,String graphChecksum,
        String selectedStepId,String status,String errorCode,Instant expiresAt,boolean sampledBeforeTransform,
        boolean masked,List<ModelTransformPipeline.DeclaredField> columns,List<Map<String,Object>> rows,
        List<List<Map<String,Object>>> sourceRows,String diagnosisStatus,List<ModelNodePreviewDiagnostics.BadRow> badRows,
        List<ModelRunPlanContract.UpstreamInput> upstreams) {
        Result withoutData() { return new Result(previewId,modelSpecId,modelRevision,implementationChecksum,graphChecksum,selectedStepId,status,errorCode,
            expiresAt,sampledBeforeTransform,masked,columns,List.of(),List.of(),diagnosisStatus,List.of(),List.of()); }
    }
    private final ModelSpecApplicationService models;
    private final ModelLifecycleRepository implementations;
    private final ModelSpecSourceValidationPort sources;
    private final ModelRunInputFactsClient facts;
    private final ModelNodePreviewPolicy policy;
    private final DbtTargetConnectionFactory targets;
    private final ModelRunPlanEstimator estimates;
    private final ModelingIdentityService identities;
    private final ObjectMapper json;
    private final com.yuzhi.dts.platform.service.audit.AuditService audit;
    private final Map<UUID,Handle> handles=new ConcurrentHashMap<>();
    private final ThreadPoolExecutor executor=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new SynchronousQueue<>(),
        runnable -> { var thread=new Thread(runnable,"model-node-preview");thread.setDaemon(true);return thread; });

    public ModelNodePreviewService(ModelSpecApplicationService models,ModelLifecycleRepository implementations,
        ModelSpecSourceValidationPort sources,ModelRunInputFactsClient facts,ModelNodePreviewPolicy policy,
        DbtTargetConnectionFactory targets,ModelRunPlanEstimator estimates,ModelingIdentityService identities,ObjectMapper json,
        com.yuzhi.dts.platform.service.audit.AuditService audit) {
        this.models=models;this.implementations=implementations;this.sources=sources;this.facts=facts;this.policy=policy;
        this.targets=targets;this.estimates=estimates;this.identities=identities;this.json=json;this.audit=audit;
    }

    public synchronized Result submit(String tenant,String actor,String department,UUID model,Request request) {
        if(request==null || request.budget()==null || request.limit()<1 || request.limit()>100 || request.sampleRowsPerInput()<1
            || request.sampleRowsPerInput()>500 || request.budget().timeoutSeconds()>60 || request.budget().threads()!=1
            || request.sources()==null || request.sources().size()>100 || request.environment()==null
            || !request.environment().matches("[a-z][a-z0-9_-]{0,31}")) throw invalid("请提供有效环境、样本数量、输入批次和预览预算（最多60秒、单并行）");
        expire();
        if(handles.size()>=128 || handles.values().stream().anyMatch(h -> h.actor.equals(actor) && !h.terminal)) {
            throw conflict("MODEL_NODE_PREVIEW_BUSY","已有预览正在执行，请等待或先停止");
        }
        var owner=models.get(tenant,model);
        var impl=implementations.findImplementation(tenant,model).orElseThrow(() -> invalid("请先保存加工来源配置"));
        requirePins(owner,impl,request);
        var inspection=ModelTransformPipeline.inspectStep(request.pipeline(),impl.inputs().size(),request.selectedStepId());
        var selectedIds=inspection.nodes().stream().map(ModelTransformPipeline.StepSchema::id).collect(java.util.stream.Collectors.toSet());
        var pipeline=(Map<?,?>)request.pipeline();
        var selectedNodes=((List<?>)pipeline.get("nodes")).stream().filter(node->selectedIds.contains(((Map<?,?>)node).get("id"))).toList();
        Map<String,Object> previewSettings=Map.of("pipeline",Map.of("version",pipeline.get("version"),"output",request.selectedStepId(),"nodes",selectedNodes));
        if (!ModelReferenceCodeMapping.snapshots(previewSettings).isEmpty()) {
            referenceCodeSnapshots.require(tenant, model, previewSettings);
        }
        String graph=com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum.compute(json.valueToTree(request.pipeline()));
        var handle=new Handle(UUID.randomUUID(),tenant,actor,department,model,request,graph,inspection.nodes().stream()
            .filter(node -> node.id().equals(request.selectedStepId())).findFirst().orElseThrow().fields());
        audit(handle,"REQUESTED",0);
        handles.put(handle.id,handle);
        try { executor.execute(new DelegatingSecurityContextRunnable(() -> execute(handle))); }
        catch(java.util.concurrent.RejectedExecutionException unavailable) {
            handles.remove(handle.id);
            throw conflict("MODEL_NODE_PREVIEW_BUSY","预览执行器繁忙，请稍后重试");
        }
        return view(handle);
    }

    public InputFact selectBatch(String tenant,UUID model,UUID sourceId,long taskId,String environment) {
        if(environment==null || !environment.matches("[a-z][a-z0-9_-]{0,31}")) throw invalid("请选择运行环境");
        var owner=models.get(tenant,model);
        var impl=implementations.findImplementation(tenant,model).orElseThrow(() -> invalid("请先保存加工来源"));
        if(impl.inputMode()!=InputMode.PHYSICAL_ASSET) throw invalid("当前加工配置未使用物理来源");
        var input=impl.inputs().stream().map(PhysicalAssetInput.class::cast).filter(item -> item.sourceBindingId().equals(sourceId))
            .findFirst().orElseThrow(() -> invalid("来源不在已保存的加工配置中"));
        var source=sources.resolveCurrentBindingForCompiler(tenant,owner.planId(),sourceId,input.resolvedVersion())
            .orElseThrow(() -> invalid("来源版本已变化或不可读取"));
        var fact=facts.latest(sourceId,input.resolvedVersion(),taskId,environment);
        estimates.requireInputTarget(fact);
        if(!source.ref().equals(fact.tableName()) && !source.ref().equals(fact.schemaName()+"."+fact.tableName())) throw invalid("所选接入任务与模型来源不一致");
        return fact;
    }

    public Result get(String tenant,String actor,UUID model,UUID id) {
        var handle=requireHandle(tenant,actor,model,id);
        var owner=models.get(tenant,model);
        var impl=implementations.findImplementation(tenant,model).orElseThrow(() -> invalid("加工配置已变化"));
        if(Instant.now().isAfter(handle.expiresAt) || owner.revision()!=handle.request.modelRevision()
            || !owner.checksum().equals(handle.request.modelChecksum()) || impl.implementationRevision()!=handle.request.implementationRevision()
            || !impl.implementationChecksum().equals(handle.request.implementationChecksum())) {
            handle.expired=true;handle.rows=List.of();
        }
        if(handle.terminal && !handle.expired && ("SUCCEEDED".equals(handle.status) || !handle.badRows.isEmpty())) {
            // Policy/permission changes invalidate cached data immediately; remote batch fact rechecks are bounded.
            boolean masked=handle.masked;
            long nowNanos=System.nanoTime();
            boolean recheckFacts=!handle.factVerifiedOnce || (nowNanos-handle.lastFactVerifiedNanos)>=5_000_000_000L;
            boolean factsStillValid=true;
            for(var input:handle.inputs) {
                if(recheckFacts) {
                    var selected=handle.request.sources().stream().filter(source -> source.sourceBindingId().equals(input.sourceBindingId())).findFirst().orElseThrow();
                    if(!input.equals(facts.read(selected,handle.request.environment()))) { handle.expired=true;handle.rows=List.of();factsStillValid=false;break; }
                }
                masked|=policy.require(input,handle.sourceFields.get(input.sourceBindingId()),actor,handle.department);
            }
            if(recheckFacts && factsStillValid) {
                handle.factVerifiedOnce=true;
                handle.lastFactVerifiedNanos=nowNanos;
            }
            if(!handle.expired && !handle.upstreams.isEmpty()) {
                try {
                    upstreamData.requireCurrent(tenant,owner.planId(),null,handle.request.environment(),runtime.getExecutionTargetKey(),handle.upstreams);
                    var target=targets.resolveRuntimeTarget();
                    if(!target.dataSourceId().equals(handle.upstreamDataSource)) { handle.expired=true;handle.rows=List.of(); }
                    for(var input:handle.upstreams) masked|=policy.require(target.dataSourceId(),input.schemaName(),input.identifier(),
                        handle.sourceFields.get(input.pin().modelSpecId()),actor,handle.department);
                } catch(PlanExecutionException changed) {
                    handle.expired=true;handle.rows=List.of();handle.errorCode=changed.code();
                }
            }
            if(masked && !handle.masked) {
                synchronized (handle) {
                    if (!handle.masked) {
                        handle.sourceRows=List.of();
                        handle.badRows=handle.badRows.stream().map(row -> new ModelNodePreviewDiagnostics.BadRow(row.stepId(),row.field(),row.code(),List.of())).toList();
                        handle.rows=handle.rows.stream().map(row -> {
                            var result=new LinkedHashMap<String,Object>();row.forEach((key,value) -> result.put(key,
                                com.yuzhi.dts.platform.service.security.MaskingFunctions.apply(value,"REDACT")));
                            return java.util.Collections.unmodifiableMap(result);
                        }).toList();
                        handle.masked=true;
                    }
                }
            }
        }
        synchronized (handle) {
            if (handle.terminal && !handle.expired && !handle.terminalAudited) {
                audit(handle, handle.status, handle.rows.size());
                handle.terminalAudited = true;
            }
        }
        return view(handle);
    }

    public Result cancel(String tenant,String actor,UUID model,UUID id) throws SQLException {
        var handle=requireHandle(tenant,actor,model,id);
        Statement statement=null;
        synchronized(handle) {
            if(!handle.terminal) { handle.cancelRequested=true;handle.status="CANCEL_REQUESTED";statement=handle.statement; }
        }
        if(statement!=null) statement.cancel();
        audit(handle,"CANCEL_REQUESTED",0);
        return view(handle).withoutData();
    }

    private void execute(Handle handle) {
        try(var identity=identities.openCurrentUser(handle.actor)) {
            handle.status="RUNNING";
            if(handle.cancelRequested) return;
            var owner=models.get(handle.tenant,handle.model);
            var saved=implementations.findImplementation(handle.tenant,handle.model).orElseThrow(() -> invalid("加工配置不存在"));
            requirePins(owner,saved,handle.request);
            if(saved.inputMode()==InputMode.GENERATED) throw invalid("生成类来源当前没有可固定的节点输入数据");
            var plan=ModelTransformPipeline.readStep(handle.request.pipeline(),handle.request.selectedStepId());
            var settings=new LinkedHashMap<String,Object>(saved.settings());
            settings.put("pipeline",handle.request.pipeline());
            var draft=new ImplementationView(saved.id(),saved.modelSpecId(),saved.planId(),saved.revision(),saved.modelChecksum(),saved.ownership(),
                saved.projectKey(),saved.dbtUniqueId(),saved.status(),saved.implementationRevision(),saved.implementationChecksum(),saved.inputMode(),
                saved.inputs(),saved.fieldMappings(),settings,saved.materialization());
            var projection=ModelSpecCompilerProjection.project(owner,draft,ref -> models.revision(handle.tenant,ref),handle.tenant,
                input -> sources.resolveCurrentBindingForCompiler(handle.tenant,owner.planId(),input.sourceBindingId(),input.resolvedVersion())
                    .orElseThrow(() -> invalid("来源版本已变化或无权读取")));
            var selected=new LinkedHashMap<UUID,SourceBatch>();
            for(var source:handle.request.sources()) if(selected.putIfAbsent(source.sourceBindingId(),source)!=null) throw invalid("来源批次重复");
            var aliases=new LinkedHashMap<String,String>();
            var ctes=new ArrayList<String>();
            long total=0;boolean mask=false;
            var usedIndexes=new java.util.TreeSet<Integer>();
            for(var node:plan.nodes()) {
                if(node.kind()==ModelTransformPipeline.Kind.SOURCE) usedIndexes.add(((Number)node.config().get("inputIndex")).intValue());
                if(node.kind()==ModelTransformPipeline.Kind.BASELINE) for(int i=0;i<saved.inputs().size();i++) usedIndexes.add(i);
            }
            if(saved.inputMode()==InputMode.UPSTREAM_MODEL) {
                var pins=new ArrayList<OperationalModelDependencies.Pin>();
                for(int index:usedIndexes) {
                    var input=(ModelLifecycleContract.UpstreamModelInput)saved.inputs().get(index);
                    if(!input.implementationPinned()) throw invalid("上游模型尚未固定完整的加工版本");
                    pins.add(new OperationalModelDependencies.Pin(input.modelSpecId(),input.revision(),input.checksum(),
                        input.implementationRevision(),input.implementationChecksum(),input.dbtUniqueId()));
                }
                handle.upstreams=upstreamData.preview(handle.tenant,owner.planId(),handle.request.environment(),pins,handle.request.budget());
                handle.upstreamDataSource=targets.resolveRuntimeTarget().dataSourceId();
            }
            for(int index:usedIndexes) {
                remainingSeconds(handle);
                if(saved.inputs().get(index) instanceof ModelLifecycleContract.UpstreamModelInput input) {
                    mask|=appendUpstream(handle,input,plan,index,aliases,ctes);
                    continue;
                }
                var input=(PhysicalAssetInput)saved.inputs().get(index);
                var chosen=selected.remove(input.sourceBindingId());
                if(chosen==null || !chosen.resolvedVersion().equals(input.resolvedVersion())) throw invalid("必要上游缺少固定批次或来源版本不一致");
                var fact=facts.read(chosen,handle.request.environment());
                estimates.requireInputTarget(fact);
                if(fact.committedRows()>handle.request.budget().maxInputRows()-total) throw invalid("必要输入批次超过预览行数预算");
                total+=fact.committedRows();
                var source=sources.resolveCurrentBindingForCompiler(handle.tenant,owner.planId(),input.sourceBindingId(),input.resolvedVersion()).orElseThrow();
                if(!source.ref().equals(fact.tableName()) && !source.ref().equals(fact.schemaName()+"."+fact.tableName())) throw invalid("批次与模型物理来源不一致");
                var fields=sources.readFields(handle.tenant,owner.planId(),input.sourceBindingId(),input.resolvedVersion());
                var needed=new java.util.HashSet<String>();
                for(var node:plan.nodes()) {
                    if(node.kind()==ModelTransformPipeline.Kind.SOURCE && ((Number)node.config().get("inputIndex")).intValue()==index) {
                        for(Object value:(List<?>)node.config().get("fields")) needed.add((String)((Map<?,?>)value).get("sourceField"));
                    }
                    if(node.kind()==ModelTransformPipeline.Kind.BASELINE) fields.stream().filter(f -> !f.name().startsWith("_dts_"))
                        .forEach(f -> needed.add(f.name()));
                }
                fields=fields.stream().filter(f -> needed.contains(f.name())).toList();
                if(fields.size()!=needed.size()) throw invalid("节点引用了来源中不存在的字段");
                if(fields.isEmpty() || fields.size()>200) throw invalid("来源字段缺失或超过预览容量");
                var columns=new ArrayList<PhysicalColumn>();
                for(int i=0;i<fields.size();i++) columns.add(new PhysicalColumn(i+1,fields.get(i).name(),fields.get(i).dataType(),!Boolean.FALSE.equals(fields.get(i).nullable())));
                mask|=policy.require(fact,columns,handle.actor,handle.department);
                handle.sourceFields.put(fact.sourceBindingId(),List.copyOf(columns));
                handle.inputs.add(fact);
                String alias="__dts_preview_input_"+index;
                String ref=source.ref().contains(".")?source.ref():"ods."+source.ref();
                aliases.put(ref.toLowerCase(java.util.Locale.ROOT),alias);
                String range=chosen.range()==null?"":" and "+quote(chosen.range().field())+">=date '"+chosen.range().fromInclusive()+"' and "
                    +quote(chosen.range().field())+"<date '"+chosen.range().toExclusive()+"'";
                String batch=alias+"_batch";
                String selections=fields.stream().map(field -> quote(field.name())).collect(Collectors.joining(","));
                String physical=quote(fact.schemaName())+"."+quote(fact.tableName());
                ctes.add(batch+" as materialized (select "+selections+", ctid as \"__dts_preview_tid\",tableoid as \"__dts_preview_tableoid\" from "+physical
                    +" where \"_dts_task_id\"::text='"+fact.taskId()+"' and \"_dts_batch_id\"::text='"+fact.batchId()+"'"+range
                    +" limit "+Math.min(handle.request.budget().maxInputRows(),Long.MAX_VALUE-1)+" + 1)");
                // Verify the full committed receipt when there is no additional source date filter.
                String check=chosen.range()==null?" where case when (select count(*) from "+batch+")="+fact.committedRows()
                    +" then true else ('DTS_PREVIEW_INPUT_CHANGED_' || (select count(*) from "+batch+")::text)::boolean end":"";
                String metadata="jsonb_build_array(jsonb_build_object('sourceBindingId','"+fact.sourceBindingId()+"','taskId',"+fact.taskId()
                    +",'executionId',"+fact.executionId()+",'batchId','"+fact.batchId()+"','fileChecksum',to_jsonb(original)->>'_dts_file_hash',"
                    +"'sheetName',to_jsonb(original)->>'_dts_source_sheet','rowNumber',to_jsonb(original)->>'_dts_row_number'))";
                String selectedColumns=fields.stream().map(field -> "sample."+quote(field.name())).collect(Collectors.joining(","));
                ctes.add(alias+" as materialized (select "+selectedColumns+",origin.refs as "+quote(ModelTransformPipelineSqlRenderer.TRACE_COLUMN)
                    +" from (select * from "+batch+check+" limit "+handle.request.sampleRowsPerInput()+") sample cross join lateral (select "
                    +metadata+" as refs from "+physical+" original where original.ctid=sample.\"__dts_preview_tid\""
                    +" and original.tableoid=sample.\"__dts_preview_tableoid\" limit 1) origin)");
            }
            if(!selected.isEmpty()) throw invalid("预览包含无关分支的输入批次");
            String generated=ModelTransformPipelineSqlRenderer.renderPreview(projection,plan,handle.request.selectedStepId(),
                handle.columns.stream().map(ModelTransformPipeline.DeclaredField::name).toList());
            String resolved=ModelingSqlReadSetGuard.resolveStaticSelect(generated,ref -> {
                var found=aliases.get("model:"+ref);if(found==null) throw invalid("预览缺少固定的模型数据版本");return found; },
                (namespace,table) -> { String found=aliases.get((namespace+"."+table).toLowerCase(java.util.Locale.ROOT));
                    if(found==null) throw invalid("预览SQL引用未确认的输入");return found; });
            long maximum=Math.min(handle.request.budget().maxOutputRowsPerModel(),Long.MAX_VALUE-1);
            String selections=handle.columns.stream().map(field -> "left("+quote(field.name())+"::text,4000) as "+quote(field.name()))
                .collect(Collectors.joining(","));
            String query="with "+String.join(",\n",ctes)+", __dts_preview_result as ("+resolved+")"
                +", __dts_preview_bounded as materialized (select * from __dts_preview_result limit "+(maximum+1)+")"
                +" select "+selections+", left("+quote(ModelTransformPipelineSqlRenderer.TRACE_COLUMN)+"::text,16384) as "+quote(ModelTransformPipelineSqlRenderer.TRACE_COLUMN)
                +" from __dts_preview_bounded where case when (select count(*) from __dts_preview_bounded)>"+maximum
                +" then ('DTS_PREVIEW_OUTPUT_BUDGET_' || (select count(*) from __dts_preview_bounded)::text)::bigint else 1 end=1 limit "+(handle.request.limit()+1);
            handle.masked=mask;
            var diagnosticSteps=new ArrayList<ModelNodePreviewDiagnostics.Step>();
            for(var node:plan.nodes()) if(node.kind()==ModelTransformPipeline.Kind.MAP) {
                String parent=node.inputs().getFirst();
                var columns=plan.fields().get(parent);
                String generatedParent=ModelTransformPipelineSqlRenderer.renderPreview(projection,plan,parent,
                    columns.stream().map(ModelTransformPipeline.Field::name).toList());
                String resolvedParent=ModelingSqlReadSetGuard.resolveStaticSelect(generatedParent,
                    ref -> { var found=aliases.get("model:"+ref);if(found==null) throw invalid("诊断缺少固定模型数据版本");return found; },
                    (namespace,table) -> { var found=aliases.get((namespace+"."+table).toLowerCase(java.util.Locale.ROOT));
                        if(found==null) throw invalid("诊断引用了未确认的来源");return found; });
                var probes=new ArrayList<ModelNodePreviewDiagnostics.Field>();
                for(Object raw:(List<?>)node.config().get("fields")) {
                    var field=(Map<?,?>)raw;String name=(String)field.get("name"),input=(String)field.get("sourceField");
                    String sourceType=columns.stream().filter(column -> column.name().equals(input)).findFirst().orElseThrow().dataType();
                    String type=ModelFieldPhysicalTypeContract.requireSupported((String)field.get("dataType")).postgresType();
                    String expression=ModelFieldExpressionSupport.render(field.get("expression"),"i."+quote(input),type);
                    String probe="select "+ModelImplementationSqlRenderer.castToPostgresType(expression,type)
                        +" from (select cast(? as "+sourceType+") as "+quote(input)+") i";
                    probes.add(new ModelNodePreviewDiagnostics.Field(name,input,probe));
                }
                String data=columns.stream().map(column -> "left("+quote(column.name())+"::text,4000) as "+quote(column.name())).collect(Collectors.joining(","));
                diagnosticSteps.add(new ModelNodePreviewDiagnostics.Step(node.id(),"with "+String.join(",\n",ctes)
                    +", __dts_diagnostic_parent as ("+resolvedParent+") select "+data+", "+quote(ModelTransformPipelineSqlRenderer.TRACE_COLUMN)
                    +"::text from __dts_diagnostic_parent limit 20",List.copyOf(probes)));
            }
            handle.diagnosticSteps=List.copyOf(diagnosticSteps);
            query(handle,query);
            handle.factVerifiedOnce=true;
            handle.lastFactVerifiedNanos=System.nanoTime();
            handle.status="SUCCEEDED";
        } catch(ModelSpecException failure) { handle.errorCode=failure.code();handle.status="FAILED"; }
        catch(PlanExecutionException failure) { handle.errorCode=failure.code();handle.status="FAILED"; }
        catch(SQLException failure) {
            String reason=ModelNodePreviewDiagnostics.reasonCode(failure);
            handle.errorCode="57014".equals(failure.getSQLState())?"MODEL_NODE_PREVIEW_TIMEOUT":!"TYPE_CONVERSION_FAILED".equals(reason)?reason
                :!handle.badRows.isEmpty()?"MODEL_NODE_PREVIEW_TYPE_CONVERSION":"MODEL_NODE_PREVIEW_QUERY_FAILED";
            handle.status="FAILED";
        }
        catch(RuntimeException failure) { handle.errorCode="MODEL_NODE_PREVIEW_FAILED";handle.status="FAILED"; }
        finally {
            synchronized(handle) {
                handle.statement=null;
                if(handle.cancelRequested) { handle.status="CANCELLED";handle.errorCode=null;handle.rows=List.of(); }
                if(handle.expired || !"SUCCEEDED".equals(handle.status)) { handle.rows=List.of();handle.sourceRows=List.of(); }
                handle.terminal=true;
            }
        }
    }

    private boolean appendUpstream(Handle handle,ModelLifecycleContract.UpstreamModelInput input,ModelTransformPipeline.Plan plan,
        int index,Map<String,String> aliases,List<String> ctes) {
        var fixed=handle.upstreams.stream().filter(value -> value.pin().modelSpecId().equals(input.modelSpecId())).findFirst().orElseThrow();
        var upstream=models.revision(handle.tenant,new ModelSpecContract.ModelRevisionRef(input.modelSpecId(),input.revision()));
        if(!input.checksum().equals(upstream.checksum())) throw invalid("上游模型字段版本已变化");
        var needed=new java.util.HashSet<String>();
        for(var node:plan.nodes()) {
            if(node.kind()==ModelTransformPipeline.Kind.SOURCE && ((Number)node.config().get("inputIndex")).intValue()==index) {
                for(Object value:(List<?>)node.config().get("fields")) needed.add((String)((Map<?,?>)value).get("sourceField"));
            }
            if(node.kind()==ModelTransformPipeline.Kind.BASELINE) upstream.fields().stream()
                .filter(field -> !field.name().startsWith("_dts_")).forEach(field -> needed.add(field.name()));
        }
        var fields=upstream.fields().stream().filter(field -> needed.contains(field.name())).toList();
        if(fields.size()!=needed.size() || fields.isEmpty() || fields.size()>200) throw invalid("上游节点字段缺失或超过预览容量");
        var columns=new ArrayList<PhysicalColumn>();
        for(int i=0;i<fields.size();i++) columns.add(new PhysicalColumn(i+1,fields.get(i).name(),fields.get(i).dataType(),
            !Boolean.FALSE.equals(fields.get(i).nullable())));
        boolean masked=policy.require(handle.upstreamDataSource,fixed.schemaName(),fixed.identifier(),columns,handle.actor,handle.department);
        handle.sourceFields.put(input.modelSpecId(),List.copyOf(columns));
        String physical=quote(fixed.schemaName())+"."+quote(fixed.identifier());
        String alias="__dts_preview_input_"+index;
        String selector=input.dbtUniqueId().substring(input.dbtUniqueId().lastIndexOf('.')+1);
        if(aliases.putIfAbsent("model:"+selector,alias)!=null) throw invalid("预览包含重复的上游运行节点引用");
        String names=fields.stream().map(field -> quote(field.name())).collect(Collectors.joining(","));
        ctes.add(alias+" as materialized (select "+names+",'[]'::jsonb as "+quote(ModelTransformPipelineSqlRenderer.TRACE_COLUMN)
            +" from "+physical+" limit "+handle.request.sampleRowsPerInput()+")");
        handle.upstreamCountQueries.add("select count(*)::numeric as n from (select 1 from "+physical+" limit "
            +Math.min(handle.request.budget().maxInputRows(),Long.MAX_VALUE-1)+" + 1) bounded");
        return masked;
    }

    private void query(Handle handle,String sql) throws SQLException {
        var target=targets.resolveRuntimeTarget();
        if(!"postgres".equalsIgnoreCase(target.type())) throw invalid("当前目标不支持受控节点取样");
        try(Connection connection=targets.open(target)) {
            connection.setReadOnly(true);connection.setAutoCommit(false);connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try {
                try(var settings=connection.createStatement()) {
                    settings.execute("set local statement_timeout='"+remainingSeconds(handle)+"s'");
                    settings.execute("set local lock_timeout='3s'");
                }
                if(handle.cancelRequested) return;
                upstreamData.verifyPreviewSnapshot(connection,handle.tenant,handle.request.environment(),runtime.getExecutionTargetKey(),
                    handle.upstreams,handle.deadline,() -> handle.cancelRequested);
                try(var statement=connection.createStatement()) {
                    handle.statement=statement;statement.setQueryTimeout(remainingSeconds(handle));
                    if(handle.cancelRequested) return;
                    BigDecimal inputCost=BigDecimal.ZERO;
                    if(!handle.upstreamCountQueries.isEmpty()) {
                        String counted="select coalesce(sum(n),0) from ("+String.join(" union all ",handle.upstreamCountQueries)+") inputs";
                        try(var result=statement.executeQuery("explain (format json,analyze false,costs true) "+counted)) {
                            if(!result.next()) throw invalid("无法估算上游预览输入成本");
                            inputCost=estimates.decode("INPUT",handle.model,result.getString(1)).totalCost();
                            if(inputCost.compareTo(handle.request.budget().maxEstimatedCost())>0) throw invalid("上游输入成本超过预览预算");
                        }
                        statement.setQueryTimeout(remainingSeconds(handle));
                        try(var result=statement.executeQuery(counted)) {
                            if(!result.next() || result.getBigDecimal(1).compareTo(BigDecimal.valueOf(handle.request.budget().maxInputRows()))>0)
                                throw invalid("必要上游的实际行数超过预览输入预算");
                        }
                    }
                    statement.setQueryTimeout(remainingSeconds(handle));
                    try(var result=statement.executeQuery("explain (format json,analyze false,costs true) "+sql)) {
                        if(!result.next()) throw invalid("无法估算节点预览成本");
                        var estimate=estimates.decode("MODEL",handle.model,result.getString(1));
                        if(estimate.totalCost().add(inputCost).compareTo(handle.request.budget().maxEstimatedCost())>0) throw invalid("节点查询成本超过预览预算");
                    }
                    if(handle.cancelRequested) return;
                    statement.setQueryTimeout(remainingSeconds(handle));
                    var rows=new ArrayList<Map<String,Object>>();var references=new ArrayList<List<Map<String,Object>>>();int bytes=0;
                    var queryPoint=connection.setSavepoint();
                    try(var result=statement.executeQuery(sql)) {
                        var metadata=result.getMetaData();
                        while(result.next() && rows.size()<handle.request.limit()) {
                            var row=new LinkedHashMap<String,Object>();
                            List<Map<String,Object>> sourceRefs=List.of();
                            for(int i=1;i<=metadata.getColumnCount();i++) {
                                Object value=result.getObject(i);
                                if(ModelTransformPipelineSqlRenderer.TRACE_COLUMN.equals(metadata.getColumnLabel(i))) {
                                    if(value!=null && !handle.masked) sourceRefs=readSourceRefs(value.toString());
                                    continue;
                                }
                                if(value!=null) value=handle.masked?com.yuzhi.dts.platform.service.security.MaskingFunctions.apply(value,"REDACT"):value.toString();
                                if(value!=null) { bytes+=value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                                    if(bytes>1024*1024) throw invalid("预览结果超过容量限制，请减少样本或字段"); }
                                row.put(metadata.getColumnLabel(i),value);
                            }
                            rows.add(java.util.Collections.unmodifiableMap(row));
                            references.add(sourceRefs);
                        }
                    } catch(SQLException failed) {
                        if(failed.getSQLState()!=null && failed.getSQLState().startsWith("22") && !handle.cancelRequested) {
                            connection.rollback(queryPoint);
                            var diagnosis=ModelNodePreviewDiagnostics.inspect(connection,handle.diagnosticSteps,handle.masked,
                                () -> remainingSeconds(handle),executing -> handle.statement=executing,this::readSourceRefs);
                            handle.diagnosisStatus=diagnosis.status();handle.badRows=diagnosis.badRows();
                        }
                        throw failed;
                    }
                    if(!handle.cancelRequested) { handle.rows=List.copyOf(rows);handle.sourceRows=List.copyOf(references); }
                }
            } finally { connection.rollback(); }
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=30000)
    public void expire() {
        for(var handle:handles.values()) if(Instant.now().isAfter(handle.expiresAt)) { handle.expired=true;handle.rows=List.of(); }
        handles.entrySet().removeIf(entry -> entry.getValue().terminal && entry.getValue().expired);
    }
    private static int remainingSeconds(Handle handle) {
        long remaining=handle.deadline-System.nanoTime();
        if(remaining<=0) throw conflict("MODEL_NODE_PREVIEW_TIMEOUT","本次预览已超时，请缩小输入范围");
        return (int)Math.max(1,(remaining+999999999L)/1000000000L);
    }
    private Handle requireHandle(String tenant,String actor,UUID model,UUID id) {
        var handle=handles.get(id);
        if(handle==null || !handle.tenant.equals(tenant) || !handle.actor.equals(actor) || !handle.model.equals(model))
            throw new ModelSpecException("MODEL_NODE_PREVIEW_NOT_FOUND","预览不存在、已过期或无权读取",ModelSpecException.Kind.NOT_FOUND);
        return handle;
    }
    private Result view(Handle h) { return new Result(h.id,h.model,h.request.modelRevision(),h.request.implementationChecksum(),h.graph,
        h.request.selectedStepId(),h.expired?"EXPIRED":h.status,h.errorCode,h.expiresAt,true,h.masked,h.columns,
        h.expired || !h.terminal || !"SUCCEEDED".equals(h.status)?List.of():h.rows,
        h.expired || h.masked || !h.terminal || !"SUCCEEDED".equals(h.status)?List.of():h.sourceRows,
        h.diagnosisStatus,h.expired || !h.terminal || !"FAILED".equals(h.status)?List.of():h.badRows,
        h.expired || !h.terminal?List.of():List.copyOf(h.upstreams)); }
    private List<Map<String,Object>> readSourceRefs(String text) {
        if(text==null) return List.of();
        try {
            var values=json.readTree(text);
            if(!values.isArray() || values.size()>16) throw invalid("来源行定位超过容量，请缩小关联范围");
            var result=new ArrayList<Map<String,Object>>();
            for(var value:values) result.add(json.convertValue(value,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
            return List.copyOf(result);
        } catch(com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("Invalid controlled source-row metadata",failure);
        }
    }
    private static void requirePins(ModelSpecContract.ModelSpecView owner,ImplementationView impl,Request request) {
        if(owner.revision()!=request.modelRevision() || !owner.checksum().equals(request.modelChecksum())
            || impl.implementationRevision()!=request.implementationRevision() || !impl.implementationChecksum().equals(request.implementationChecksum())
            || impl.ownership()!=ModelSpecContract.ImplementationMode.DESIGNER_GENERATED) throw conflict("MODEL_NODE_PREVIEW_STALE","模型或加工配置已变化，请重新读取后预览");
    }
    private static String quote(String name) { return ModelRunPlanSqlCompiler.quote(name); }
    private static ModelSpecException invalid(String message) { return new ModelSpecException("MODEL_NODE_PREVIEW_INVALID",message,ModelSpecException.Kind.UNPROCESSABLE); }
    private static ModelSpecException conflict(String code,String message) { return new ModelSpecException(code,message,ModelSpecException.Kind.CONFLICT); }
    private void audit(Handle handle,String phase,int returnedRows) {
        var payload=new LinkedHashMap<String,Object>();
        payload.put("actor",handle.actor);payload.put("tenantId",handle.tenant);payload.put("previewId",handle.id);
        payload.put("catalogAssetKey",com.yuzhi.dts.platform.service.catalog.CatalogAssetKey.semanticModel(handle.model.toString()));
        payload.put("previewMode","DRAFT_NODE_SAMPLE");payload.put("modelRevision",handle.request.modelRevision());
        payload.put("implementationChecksum",handle.request.implementationChecksum());payload.put("graphChecksum",handle.graph);
        payload.put("selectedStepId",handle.request.selectedStepId());payload.put("result",phase);payload.put("returnedRows",returnedRows);
        payload.put("sampleValueCount",0);payload.put("errorCode",handle.errorCode);payload.put("occurredAt",Instant.now());
        audit.auditActionStrict("MODELING_PHYSICAL_PREVIEW","FAILED".equals(phase)?com.yuzhi.dts.common.audit.AuditStage.FAIL:
            com.yuzhi.dts.common.audit.AuditStage.SUCCESS,handle.model.toString(),payload);
    }
    @PreDestroy public void close() { executor.shutdownNow(); }
    private static final class Handle {
        final UUID id,model;final String tenant,actor,department,graph;final Request request;final Instant expiresAt=Instant.now().plusSeconds(300);
        final long deadline;
        final List<ModelTransformPipeline.DeclaredField> columns;final List<InputFact> inputs=new ArrayList<>();
        final Map<UUID,List<PhysicalColumn>> sourceFields=new LinkedHashMap<>();
        volatile List<ModelRunPlanContract.UpstreamInput> upstreams=List.of();
        UUID upstreamDataSource;
        final List<String> upstreamCountQueries=new ArrayList<>();
        volatile String status="QUEUED",errorCode;volatile boolean cancelRequested,terminal,expired,masked,factVerifiedOnce;
        volatile long lastFactVerifiedNanos;
        boolean terminalAudited;
        volatile Statement statement;volatile List<Map<String,Object>> rows=List.of();
        volatile List<List<Map<String,Object>>> sourceRows=List.of();
        volatile List<ModelNodePreviewDiagnostics.Step> diagnosticSteps=List.of();
        volatile String diagnosisStatus="NOT_REQUESTED";volatile List<ModelNodePreviewDiagnostics.BadRow> badRows=List.of();
        Handle(UUID id,String tenant,String actor,String department,UUID model,Request request,String graph,List<ModelTransformPipeline.DeclaredField> columns) {
            this.id=id;this.tenant=tenant;this.actor=actor;this.department=department;this.model=model;this.request=request;this.graph=graph;this.columns=columns;
            this.deadline=System.nanoTime()+request.budget().timeoutSeconds()*1000000000L;
        }
    }
}
