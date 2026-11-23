package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Mode;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Runtime overlays are generated from the approved plan; authoring artifacts remain immutable. */
public final class ModelRunPlanArtifacts {
    public static final String PLAN_PATH=".dts-runtime/run-plan.json";
    private ModelRunPlanArtifacts() {}
    public record QueryFile(String modelSpecId,String path) {}
    public record RuntimeDocument(int schemaVersion,String tenantId,java.util.UUID pipelineRunGroupId,View plan,List<QueryFile> trialQueries) {}
    public record Ref(java.util.UUID id,String checksum,Mode mode,java.time.Instant expiresAt) {}

    public static Ref reference(View value) { return new Ref(value.id(),value.checksum(),value.request().mode(),value.expiresAt()); }
    public static String schema(View value) { return "__dts_plan_"+value.id().toString().replace("-", ""); }
    public static String inputName(InputFact value) { return "input_"+value.sourceBindingId().toString().replace("-", ""); }

    public static List<CandidateArtifactEntry> attach(List<CandidateArtifactEntry> entries,View plan,
        Map<String,InputFact> declaredAliases,ObjectMapper json,String tenant,java.util.UUID group) {
        return attach(entries,plan,declaredAliases,Map.of(),json,tenant,group);
    }

    public static List<CandidateArtifactEntry> attach(List<CandidateArtifactEntry> entries,View plan,
        Map<String,InputFact> declaredAliases,Map<String,InputFact> odsRefs,ObjectMapper json,String tenant,java.util.UUID group) {
        Map<String,InputFact> aliases=new LinkedHashMap<>(declaredAliases);
        for(var definition:ImportedDbtSourceDefinitions.storedDefinitions(entries)) {
            var source=plan.inputs().stream().filter(f -> f.sourceBindingId().equals(definition.sourceBindingId())).findFirst().orElseThrow();
            aliases.put((definition.sourceName()+"."+definition.tableName()).toLowerCase(Locale.ROOT),source);
        }
        entries=ModelRunSchemaArtifacts.forDataRun(entries,plan.request().mode()!=Mode.TRIAL);
        List<CandidateArtifact> additional=new ArrayList<>();
        var macros=ModelingSqlReadSetGuard.macroLibrary(entries);
        var yaml=new StringBuilder("version: 2\nsources:\n  - name: __dts_plan_inputs\n    schema: "+schema(plan)+"\n    tables:\n");
        for(var fact:plan.inputs()) {
            String name=inputName(fact);
            yaml.append("      - name: ").append(name).append("\n        meta:\n          dts_source_binding_id: ")
                .append(fact.sourceBindingId()).append("\n          dts_original_relation: ")
                .append(fact.schemaName()).append('.').append(fact.tableName()).append('\n');
            var selected=plan.request().sources().stream().filter(s -> s.sourceBindingId().equals(fact.sourceBindingId())).findFirst().orElseThrow();
            String sql="{{ config(materialized='ephemeral') }}\nselect * from {{ source('__dts_plan_inputs','"+name+"') }} where true";
            if(selected.range()!=null) sql+=range(selected.range());
            additional.add(artifact("models/_dts_run_plan/"+name+".sql",sql,"EPHEMERAL","ephemeral"));
        }
        for(var upstream:plan.upstreams()) {
            String name="upstream_"+upstream.pin().modelSpecId().toString().replace("-", "");
            yaml.append("      - name: ").append(name).append("\n");
            String selector=upstream.pin().dbtUniqueId().substring(upstream.pin().dbtUniqueId().lastIndexOf('.')+1);
            ModelRunPlanContract.identifier(selector);
            String sql="{{ config(materialized='ephemeral', tags=['dts-pinned-dependency'], meta={'modelSpecId':'"
                +upstream.pin().modelSpecId()+"','modelRevision':"+upstream.pin().modelRevision()+",'modelChecksum':'"+upstream.pin().modelChecksum()
                +"','implementationRevision':"+upstream.pin().implementationRevision()+",'implementationChecksum':'"+upstream.pin().implementationChecksum()
                +"'}) }}\nselect * from {{ source('__dts_plan_inputs','"+name+"') }}";
            additional.add(artifact("models/.dts-pinned-dependencies/"+selector+".sql",sql,"EPHEMERAL","ephemeral"));
        }
        if(!plan.inputs().isEmpty() || !plan.upstreams().isEmpty()) additional.add(artifact("models/_dts_run_plan/inputs.yml",yaml.toString(),"SOURCE",null));
        odsRefs.forEach((ref, fact) -> {
            String sql = "{{ config(materialized='ephemeral', tags=['dts-ods-bridge']) }}\n"
                + "select * from {{ ref('" + inputName(fact) + "') }}\n";
            additional.add(artifact(OdsPhysicalReferenceBridge.bridgePath(ref), sql, "EPHEMERAL", "ephemeral"));
        });
        List<QueryFile> queryFiles=new ArrayList<>();
        for(var query:ModelRunPlanSqlCompiler.compile(entries,plan.inputs(),plan.request(),aliases,plan.upstreams(),odsRefs)) {
            String path=".dts-runtime/trial/"+query.modelSpecId()+".json";
            additional.add(artifact(path,encode(json,Map.of("sql",query.sql())),null,null));
            queryFiles.add(new QueryFile(query.modelSpecId().toString(),path));
        }
        try {
            additional.add(artifact(PLAN_PATH,json.writeValueAsString(new RuntimeDocument(1,tenant,group,plan,List.copyOf(queryFiles))),null,null));
        } catch(JsonProcessingException failure) { throw new IllegalStateException("Unable to encode approved run plan",failure); }
        List<CandidateArtifactEntry> result=new ArrayList<>();
        for(var entry:entries) {
            String root=entry.dbtUniqueId().substring(entry.dbtUniqueId().lastIndexOf('.')+1)+".sql";
            List<CandidateArtifact> files=new ArrayList<>();
            for(var original:entry.artifacts()) {
                if(original.path().startsWith("models/_dts_run_plan/") || original.path().startsWith(".dts-runtime/")) throw invalid("模型文件占用了受控运行目录");
                if (ManagedDbtDependencyProxy.isOwnedPath(original.path())) {
                    if (ManagedDbtDependencyProxy.target(original.path(), original.content()) == null) throw invalid("固定的上游引用文件无效");
                    files.add(original);
                    continue;
                }
                if(OdsPhysicalReferenceBridge.isBridgePath(original.path())) {
                    if (odsRefs.keySet().stream().noneMatch(ref -> OdsPhysicalReferenceBridge.bridgePath(ref).equals(original.path()))) {
                        throw invalid("运行计划缺少 ODS 来源的已确认批次");
                    }
                    continue;
                }
                if(!original.path().startsWith("models/") || !original.path().endsWith(".sql")) { files.add(original);continue; }
                String sql=ModelingSqlReadSetGuard.rewriteStaticSources(original.content(),(namespace,table) -> {
                    var fact=aliases.get((namespace+"."+table).toLowerCase(Locale.ROOT));
                    if(fact==null) throw invalid("运行SQL引用了未确认的输入批次");
                    return "{{ ref('"+inputName(fact)+"') }}";
                },macros);
                String materialization = original.materialization();
                if(original.path().equals(root)||original.path().endsWith("/"+root)) {
                    String config=ModelingSqlReadSetGuard.configPrefix(sql);
                    String data=ModelingSqlReadSetGuard.withoutConfig(sql);
                    String extra="{{ config(full_refresh=false) }}\n";
                    if(plan.request().mode()!=Mode.TRIAL) extra+="{{ config(materialized='dts_data_run', dts_operation_mode='"
                        +plan.request().mode().name()+"', contract={'enforced':true}, dts_max_target_rows="+Math.min(plan.request().budget().maxOutputRowsPerModel(),Long.MAX_VALUE-1)+") }}\n";
                    if(plan.request().mode()!=Mode.TRIAL) extra+="{{ config(post_hook="+encode(json,receiptSql(tenant,group,plan,entry))+") }}\n";
                    if(plan.request().mode()==Mode.BACKFILL) {
                        long maximum=Math.min(plan.request().budget().maxOutputRowsPerModel(),Long.MAX_VALUE-1);
                        String delete="with __dts_replace as materialized (select tableoid,ctid from {{ this }} where true"
                            +range(plan.request().outputRange())+" limit "+(maximum+1)+"), __dts_replace_guard as (select case when count(*)>"+maximum
                            +" then ('DTS_TARGET_REPLACE_BUDGET_' || count(*)::text)::bigint else 1 end as allowed from __dts_replace) "
                            +"delete from {{ this }} t using __dts_replace d,__dts_replace_guard g where t.tableoid=d.tableoid and t.ctid=d.ctid and g.allowed=1";
                        extra+="{{ config(pre_hook="+encode(json,delete)+") }}\n";
                    } else if(plan.request().mode()==Mode.INITIALIZE) {
                        long maximum=Math.min(plan.request().budget().maxOutputRowsPerModel(),Long.MAX_VALUE-1);
                        String guard="{% if adapter.get_relation(database=this.database,schema=this.schema,identifier=this.identifier) is not none %}"
                            +"select case when count(*)>"+maximum+" then ('DTS_TARGET_INITIALIZE_BUDGET_' || count(*)::text)::bigint else 1 end "
                            +"from (select 1 from {{ this }} limit "+(maximum+1)+") bounded{% else %}select 1{% endif %}";
                        extra+="{{ config(pre_hook="+encode(json,guard)+") }}\n";
                    }
                    String bounded="with __dts_bounded as (\n"+data+"\n) select * from __dts_bounded where true"
                        +(plan.request().outputRange()==null?"":range(plan.request().outputRange()));
                    long limit=plan.request().budget().maxOutputRowsPerModel();
                    sql=config+extra+"with __dts_checked as materialized (\n"+bounded+" limit "+(limit==Long.MAX_VALUE?limit:limit+1)
                        +"\n), __dts_count as (select count(*) as n from __dts_checked)\n"
                        +"select d.* from __dts_checked d cross join __dts_count c where "
                        +"case when c.n>"+limit+" then ('DTS_MODEL_OUTPUT_BUDGET_EXCEEDED_' || c.n::text)::bigint else 1 end=1\n";
                } else if ("STG".equals(original.nodeKind()) || "EPHEMERAL".equals(original.nodeKind())) {
                    // The task only selects its roots. Inline technical stages so they read this run's batch.
                    materialization = "ephemeral";
                    sql = ModelingSqlReadSetGuard.configPrefix(sql) + "{{ config(materialized='ephemeral') }}\n"
                        + ModelingSqlReadSetGuard.withoutConfig(sql);
                }
                files.add(new CandidateArtifact(original.path(),ModelRunPlanSqlCompiler.sha256(sql),sql,original.nodeKind(),
                    materialization,original.executionSettings()));
            }
            if(result.isEmpty()) files.addAll(additional);
            result.add(new CandidateArtifactEntry(entry.modelSpecId(),entry.modelRevision(),entry.modelChecksum(),entry.implementationRevision(),
                entry.implementationChecksum(),entry.dbtUniqueId(),List.copyOf(files)));
        }
        return List.copyOf(result);
    }
    private static String range(ModelRunPlanContract.DateRange range) {
        return " and "+ModelRunPlanSqlCompiler.quote(range.field())+">=date '"+range.fromInclusive()+"' and "
            +ModelRunPlanSqlCompiler.quote(range.field())+"<date '"+range.toExclusive()+"'";
    }
    private static CandidateArtifact artifact(String path,String content,String kind,String materialization) {
        return new CandidateArtifact(path,ModelRunPlanSqlCompiler.sha256(content),content,kind,materialization);
    }
    private static String encode(ObjectMapper json,Object value) {
        try { return json.writeValueAsString(value); }
        catch(JsonProcessingException failure) { throw new IllegalStateException("Unable to encode planned query",failure); }
    }
    private static String receiptSql(String tenant,java.util.UUID group,View plan,CandidateArtifactEntry entry) {
        String schema="'{{ this.schema | replace(\"'\", \"''\") }}'";
        String identifier="'{{ this.identifier | replace(\"'\", \"''\") }}'";
        return "insert into __dts_control.model_data_receipt (tenant_id,environment,execution_target_key,model_spec_id,model_revision,"
            +"model_checksum,implementation_revision,implementation_checksum,dbt_unique_id,run_group_id,plan_checksum,invocation_id,database_name,schema_name,identifier,committed_at) values ("
            +literal(tenant)+","+literal(plan.environment())+","+literal(plan.targetKey())+","+literal(entry.modelSpecId().toString())+","+entry.modelRevision()+","
            +literal(entry.modelChecksum())+","+entry.implementationRevision()+","+literal(entry.implementationChecksum())+","+literal(entry.dbtUniqueId())+","
            +literal(group.toString())+","+literal(plan.checksum())+",'{{ invocation_id }}'::uuid,current_database(),"+schema+","+identifier+",clock_timestamp())"
            +" on conflict (tenant_id,environment,execution_target_key,model_spec_id) do update set model_revision=excluded.model_revision,"
            +"model_checksum=excluded.model_checksum,implementation_revision=excluded.implementation_revision,implementation_checksum=excluded.implementation_checksum,"
            +"dbt_unique_id=excluded.dbt_unique_id,run_group_id=excluded.run_group_id,plan_checksum=excluded.plan_checksum,invocation_id=excluded.invocation_id,database_name=excluded.database_name,"
            +"schema_name=excluded.schema_name,identifier=excluded.identifier,committed_at=excluded.committed_at";
    }
    private static String literal(String value) { return "E'"+value.replace("\\","\\\\").replace("'","''")+"'"; }
    private static ModelSpecException invalid(String message) {
        return new ModelSpecException("MODEL_RUN_PLAN_ARTIFACT_INVALID",message,ModelSpecException.Kind.UNPROCESSABLE);
    }
}
