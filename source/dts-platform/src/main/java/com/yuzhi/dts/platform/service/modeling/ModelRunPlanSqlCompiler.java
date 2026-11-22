package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.DateRange;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Composes admitted immutable dbt SELECT artifacts as CTEs through the existing read-set validator. */
public final class ModelRunPlanSqlCompiler {
    private ModelRunPlanSqlCompiler() {}
    public record Query(UUID modelSpecId, String sql, boolean aggregates, boolean analytics) {
        public Query(UUID modelSpecId, String sql) { this(modelSpecId, sql, false, false); }
    }

    public static List<Query> compile(List<CandidateArtifactEntry> entries, List<InputFact> facts, Request request) {
        return compile(entries,facts,request,Map.of());
    }

    public static List<Query> compile(List<CandidateArtifactEntry> entries, List<InputFact> facts, Request request,
        Map<String,InputFact> declaredAliases) {
        return compile(entries,facts,request,declaredAliases,List.of());
    }

    public static List<Query> compile(List<CandidateArtifactEntry> entries,List<InputFact> facts,Request request,
        Map<String,InputFact> declaredAliases,List<ModelRunPlanContract.UpstreamInput> upstreams) {
        return compile(entries,facts,request,declaredAliases,upstreams,Map.of());
    }

    public static List<Query> compile(List<CandidateArtifactEntry> entries,List<InputFact> facts,Request request,
        Map<String,InputFact> declaredAliases,List<ModelRunPlanContract.UpstreamInput> upstreams,
        Map<String,String> odsBridgeSchemasByTable) {
        Map<String,String> odsBridges = new LinkedHashMap<>();
        if (odsBridgeSchemasByTable != null) {
            odsBridgeSchemasByTable.forEach((tableName, schemaName) -> {
                if (tableName != null && !tableName.isBlank() && schemaName != null && !schemaName.isBlank()) {
                    odsBridges.put(
                        ModelRunPlanContract.identifier(tableName.trim().toLowerCase(Locale.ROOT)),
                        ModelRunPlanContract.identifier(schemaName.trim().toLowerCase(Locale.ROOT))
                    );
                }
            });
        }
        Map<String,CandidateArtifact> models = new LinkedHashMap<>();
        var macros=ModelingSqlReadSetGuard.macroLibrary(entries);
        for (var entry : entries) for (var artifact : entry.artifacts()) {
            if (!artifact.path().startsWith("models/") || !artifact.path().endsWith(".sql")) continue;
            if (!sha256(artifact.content()).equals(artifact.contentChecksum())) throw invalid("编译文件校验失败");
            if (OdsPhysicalReferenceBridge.isBridgePath(artifact.path())) {
                String verified = OdsPhysicalReferenceBridge.extractVerifiedPhysicalTarget(artifact.path(), artifact.content());
                if (verified == null) throw invalid("ODS物理桥接文件不合法");
                int dot = verified.indexOf('.');
                odsBridges.putIfAbsent(verified.substring(dot + 1), verified.substring(0, dot));
                continue;
            }
            String name = artifact.path().substring(artifact.path().lastIndexOf('/')+1,artifact.path().length()-4);
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw invalid("加工节点名称不合法");
            var old = models.putIfAbsent(name,artifact);
            if (old!=null && !old.contentChecksum().equals(artifact.contentChecksum())) throw invalid("编译节点名称冲突");
        }
        Map<String,InputFact> sources = new HashMap<>();
        for (var fact : facts) put(sources,fact.schemaName()+"."+fact.tableName(),fact);
        declaredAliases.forEach((key,fact) -> put(sources,key,fact));
        for (var alias : ImportedDbtSourceDefinitions.storedDefinitions(entries)) {
            InputFact fact = facts.stream().filter(f -> f.sourceBindingId().equals(alias.sourceBindingId())).findFirst()
                .orElseThrow(() -> invalid("导入来源没有对应的已提交输入批次"));
            put(sources,alias.sourceName()+"."+alias.tableName(),fact);
        }
        List<Query> queries = new ArrayList<>();
        for (var entry : entries) {
            String[] parts = entry.dbtUniqueId().split("\\.");
            String root = parts[parts.length-1];
            Map<String,String> ctes = new LinkedHashMap<>();
            var active = new HashSet<String>();
            class Render {
                String node(String name) {
                    String id = "dts_node_"+sha256(name).substring(0,24);
                    if (ctes.containsKey(id)) return quote(id);
                    if (!active.add(id)) throw invalid("加工依赖存在循环");
                    var artifact = models.get(name);
                    if (artifact==null) {
                        var upstream=upstreams.stream().filter(value -> value.pin().dbtUniqueId().endsWith("."+name)).toList();
                        if(upstream.size()==1) {
                            var value=upstream.getFirst();active.remove(id);
                            ctes.put(id,"select * from "+quote(value.schemaName())+"."+quote(value.identifier()));
                            return quote(id);
                        }
                        if(upstream.isEmpty()) {
                            String normalizedName = name.toLowerCase(Locale.ROOT);
                            String odsSchema = odsBridges.get(normalizedName);
                            if (odsSchema != null) {
                                active.remove(id);
                                ctes.put(id,"select * from "+quote(odsSchema)+"."+quote(normalizedName));
                                return quote(id);
                            }
                        }
                        throw invalid("任务缺少唯一的固定上游数据版本");
                    }
                    String body = ModelingSqlReadSetGuard.resolveStaticSelect(artifact.content(),this::node,(namespace,table) -> {
                        InputFact source = sources.get((namespace+"."+table).toLowerCase(Locale.ROOT));
                        if (source==null) throw invalid("来源未固定到已提交批次");
                        String sourceId = "dts_source_"+source.sourceBindingId().toString().replace("-", "");
                        if (!ctes.containsKey(sourceId)) {
                            var selected = request.sources().stream().filter(s -> s.sourceBindingId().equals(source.sourceBindingId()))
                                .findFirst().orElseThrow(() -> invalid("缺少输入批次范围"));
                            String sourceSql = "select * from "+quote(source.schemaName())+"."+quote(source.tableName())
                                + " where \"_dts_task_id\"::text='"+source.taskId()+"' and \"_dts_batch_id\"::text='"+source.batchId()+"'";
                            ctes.put(sourceId,sourceSql+range(selected.range()));
                        }
                        return quote(sourceId);
                    },macros);
                    active.remove(id);
                    ctes.put(id,body);
                    return quote(id);
                }
            }
            String selected = new Render().node(root);
            StringBuilder sql = new StringBuilder("with ");
            for (var cte : ctes.entrySet()) {
                if (sql.length()>5) sql.append(",\n");
                sql.append(quote(cte.getKey())).append(" as (\n").append(cte.getValue()).append("\n)");
                if (sql.length()>ModelTransformPipeline.MAX_SQL_CHARACTERS) throw invalid("运行查询超出编译容量，请缩小模型范围");
            }
            sql.append("\nselect * from ").append(selected).append(" where true").append(range(request.outputRange()));
            var allowed=new ArrayList<String>(facts.stream().map(f -> f.schemaName()+"."+f.tableName()).toList());
            upstreams.forEach(upstream -> allowed.add(upstream.schemaName()+"."+upstream.identifier()));
            odsBridges.forEach((tableName, schemaName) -> allowed.add(schemaName + "." + tableName));
            var shape = ModelingSqlReadSetGuard.requireDeclaredShape(sql.toString(),allowed);
            queries.add(new Query(entry.modelSpecId(),sql.toString(),shape.aggregates(),shape.analytics()));
        }
        return List.copyOf(queries);
    }

    private static void put(Map<String,InputFact> values,String key,InputFact fact) {
        var old = values.putIfAbsent(key.toLowerCase(Locale.ROOT),fact);
        if (old!=null && !old.equals(fact)) throw invalid("同一物理来源对应了冲突的输入批次");
    }
    private static String range(DateRange range) {
        return range==null ? "" : " and "+quote(range.field())+">=date '"+range.fromInclusive()+"' and "
            +quote(range.field())+"<date '"+range.toExclusive()+"'";
    }
    static String quote(String value) { return "\""+ModelRunPlanContract.identifier(value)+"\""; }
    static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static ModelSpecException invalid(String message) {
        return new ModelSpecException("MODEL_RUN_PLAN_SQL_UNSUPPORTED",message,ModelSpecException.Kind.UNPROCESSABLE);
    }
}
