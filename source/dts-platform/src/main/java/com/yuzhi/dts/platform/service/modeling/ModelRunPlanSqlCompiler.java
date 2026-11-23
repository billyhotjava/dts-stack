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
        return compile(entries, facts, request, declaredAliases, upstreams, Map.of());
    }

    public static List<Query> compile(List<CandidateArtifactEntry> entries, List<InputFact> facts, Request request,
        Map<String,InputFact> declaredAliases, List<ModelRunPlanContract.UpstreamInput> upstreams, Map<String,InputFact> migratedRefs) {
        Map<String,CandidateArtifact> models = new LinkedHashMap<>();
        Map<String,String> rootIds = new HashMap<>();
        for (var entry : entries) {
            String uniqueId = entry.dbtUniqueId();
            rootIds.put(uniqueId.substring(uniqueId.lastIndexOf('.') + 1), uniqueId);
        }
        var macros=ModelingSqlReadSetGuard.macroLibrary(entries);
        for (var entry : entries) for (var artifact : entry.artifacts()) {
            if (!artifact.path().startsWith("models/") || !artifact.path().endsWith(".sql")) continue;
            if (!sha256(artifact.content()).equals(artifact.contentChecksum())) throw invalid("编译文件校验失败");
            String name = artifact.path().substring(artifact.path().lastIndexOf('/')+1,artifact.path().length()-4);
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw invalid("加工节点名称不合法");
            var migrated = migratedRefs.get(name);
            if (migrated != null && (migrated.schemaName() + "." + migrated.tableName()).equals(
                OdsPhysicalReferenceBridge.extractVerifiedPhysicalTarget(artifact.path(), artifact.content())
            )) continue;
            var old = models.putIfAbsent(name,artifact);
            if (old!=null && !old.contentChecksum().equals(artifact.contentChecksum())) throw invalid("编译节点名称冲突");
        }
        Map<String,InputFact> sources = new HashMap<>();
        Map<UUID,InputFact> pinnedFacts = new HashMap<>();
        for (var fact : facts) {
            var previous = pinnedFacts.putIfAbsent(fact.sourceBindingId(), fact);
            if (previous != null && !previous.equals(fact)) throw invalid("同一来源对应了冲突的输入批次");
            put(sources,fact.schemaName()+"."+fact.tableName(),fact);
        }
        declaredAliases.forEach((key,fact) -> put(sources,key,fact));
        for (var alias : ImportedDbtSourceDefinitions.storedDefinitions(entries)) {
            InputFact fact = facts.stream().filter(f -> f.sourceBindingId().equals(alias.sourceBindingId())).findFirst()
                .orElseThrow(() -> invalid("导入来源没有对应的已提交输入批次"));
            put(sources,alias.sourceName()+"."+alias.tableName(),fact);
        }
        for (String name : migratedRefs.keySet()) {
            if (models.containsKey(name) || upstreams.stream().anyMatch(upstream -> upstream.pin().dbtUniqueId().endsWith("." + name))) {
                throw invalid("迁移来源与加工节点名称冲突");
            }
        }
        List<Query> queries = new ArrayList<>();
        for (var entry : entries) {
            String[] parts = entry.dbtUniqueId().split("\\.");
            String root = parts[parts.length-1];
            Map<String,String> ctes = new LinkedHashMap<>();
            var active = new HashSet<String>();
            class Render {
                private boolean aggregates;
                private boolean analytics;

                String node(String name) {
                    InputFact migrated = migratedRefs.get(name);
                    if (migrated != null) return input(migrated);
                    String id = "dts_node_"+sha256(name).substring(0,24);
                    if (ctes.containsKey(id)) return quote(id);
                    if (!active.add(id)) throw invalid("加工依赖存在循环");
                    var artifact = models.get(name);
                    if (artifact==null) {
                        var upstream=upstreams.stream().filter(value -> value.pin().dbtUniqueId().endsWith("."+name)).toList();
                        if(upstream.size()!=1) throw invalid("任务缺少唯一的固定上游数据版本");
                        var value=upstream.getFirst();active.remove(id);
                        ctes.put(id,"select * from "+quote(value.schemaName())+"."+quote(value.identifier()));
                        return quote(id);
                    }
                    if (ManagedDbtDependencyProxy.isOwnedPath(artifact.path())) {
                        var target = ManagedDbtDependencyProxy.target(artifact.path(), artifact.content());
                        if (target == null) throw invalid("固定的上游引用文件无效");
                        String selector = target.selector();
                        boolean pinned = models.containsKey(selector) ? target.dbtUniqueId().equals(rootIds.get(selector))
                            : migratedRefs.containsKey(selector) || upstreams.stream()
                                .anyMatch(value -> target.dbtUniqueId().equals(value.pin().dbtUniqueId()));
                        if (!pinned) throw invalid("任务缺少与固定引用一致的上游数据版本");
                        String resolved = node(selector);
                        active.remove(id);
                        return resolved;
                    }
                    var body = ModelingSqlReadSetGuard.resolveStaticSelectWithShape(artifact.content(),this::node,(namespace,table) -> {
                        InputFact source = sources.get((namespace+"."+table).toLowerCase(Locale.ROOT));
                        if (source==null) throw invalid("来源未固定到已提交批次");
                        return input(source);
                    },macros);
                    aggregates |= body.shape().aggregates();
                    analytics |= body.shape().analytics();
                    active.remove(id);
                    ctes.put(id,body.sql());
                    return quote(id);
                }

                String input(InputFact source) {
                    if (!source.equals(pinnedFacts.get(source.sourceBindingId()))) throw invalid("来源未固定到已提交批次");
                    var selected = request.sources().stream().filter(batch ->
                        batch.sourceBindingId().equals(source.sourceBindingId()) && batch.resolvedVersion().equals(source.resolvedVersion())
                            && batch.effectiveScope() == source.effectiveScope()
                            && batch.ingestionTaskId() == source.taskId() && batch.executionId() == source.executionId()
                            && batch.batchId().equals(source.batchId())
                            && (batch.effectiveScope() != ModelRunPlanContract.InputScope.TABLE_SNAPSHOT
                                || (java.util.Objects.equals(batch.objectId(), source.objectId())
                                    && java.util.Objects.equals(batch.columnDigest(), source.columnDigest()))))
                        .findFirst().orElseThrow(() -> invalid("缺少输入批次范围"));
                    String sourceId = "dts_source_" + source.sourceBindingId().toString().replace("-", "");
                    ctes.computeIfAbsent(sourceId, ignored -> selected.effectiveScope() == ModelRunPlanContract.InputScope.TABLE_SNAPSHOT
                        ? "select * from " + quote(source.schemaName()) + "." + quote(source.tableName())
                            + " where true" + range(selected.range())
                        : "select * from " + quote(source.schemaName()) + "." + quote(source.tableName())
                            + " where \"_dts_task_id\"::text='" + selected.ingestionTaskId() + "' and \"_dts_batch_id\"::text='" + selected.batchId() + "'"
                            + range(selected.range()));
                    return quote(sourceId);
                }
            }
            var render = new Render();
            String selected = render.node(root);
            StringBuilder sql = new StringBuilder("with ");
            for (var cte : ctes.entrySet()) {
                if (sql.length()>5) sql.append(",\n");
                sql.append(quote(cte.getKey())).append(" as (\n").append(cte.getValue()).append("\n)");
                if (sql.length()>ModelTransformPipeline.MAX_SQL_CHARACTERS) throw invalid("运行查询超出编译容量，请缩小模型范围");
            }
            sql.append("\nselect * from ").append(selected).append(" where true").append(range(request.outputRange()));
            // Every model query was admitted on its own AST. The wrapper contains only generated CTEs and pinned reads.
            queries.add(new Query(entry.modelSpecId(),sql.toString(),render.aggregates,render.analytics));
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
