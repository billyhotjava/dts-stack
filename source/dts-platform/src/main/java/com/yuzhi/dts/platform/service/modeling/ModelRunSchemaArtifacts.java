package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Runtime column contracts retain structure; quality tests remain in the immutable authoring bundle. */
final class ModelRunSchemaArtifacts {
    private static final String SCHEMA_SUFFIX = "#schema";
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private ModelRunSchemaArtifacts() {}
    static List<CandidateArtifactEntry> forDataRun(List<CandidateArtifactEntry> entries,boolean requireTypes) {
        Set<String> selected=entries.stream().map(ModelRunSchemaArtifacts::selector).collect(Collectors.toSet());
        var contracted=new LinkedHashSet<String>();
        var declaredModels=new LinkedHashSet<String>();
        var result=new ArrayList<CandidateArtifactEntry>();
        Map<String, ImportedSchema> imported=new LinkedHashMap<>();
        for(var entry:entries) {
            var files=new ArrayList<CandidateArtifact>();
            String rootName = selector(entry);
            for(var artifact:entry.artifacts()) {
                if("TEST".equals(artifact.nodeKind()) || artifact.path().startsWith("tests/")) continue;
                if(ImportedDbtSourceDefinitions.isImportedSource(artifact.path())) { files.add(artifact);continue; }
                if (artifact.path().endsWith(".sql" + SCHEMA_SUFFIX)) {
                    if (isRootSchema(entry, artifact, rootName)) {
                        var old = imported.putIfAbsent(rootName, new ImportedSchema(result.size(), artifact));
                        if (old != null && !old.artifact().equals(artifact)) throw invalid("同一模型存在冲突的字段声明");
                    }
                    continue;
                }
                if(!artifact.path().endsWith(".yml") && !artifact.path().endsWith(".yaml")) { files.add(artifact);continue; }
                var options=new LoaderOptions();options.setAllowDuplicateKeys(false);options.setAllowRecursiveKeys(false);
                Object document=new Yaml(new SafeConstructor(options)).load(artifact.content());
                if(!(document instanceof Map<?,?> root)) throw invalid("模型字段声明格式不合法");
                var runtime=new LinkedHashMap<String,Object>();runtime.put("version",2);
                if(root.containsKey("sources")) runtime.put("sources",withoutTests(root.get("sources")));
                var models=new ArrayList<Map<String,Object>>();
                if(root.get("models") instanceof List<?> declarations) for(Object raw:declarations) {
                    if(!(raw instanceof Map<?,?> model) || !(model.get("name") instanceof String name) || !selected.contains(name)) continue;
                    declaredModels.add(name);
                    var value=new LinkedHashMap<String,Object>();value.put("name",name);
                    if(model.get("config") instanceof Map<?,?> config) {
                        for(String hook:List.of("pre_hook","pre-hook","post_hook","post-hook","grants")) {
                            Object configured=config.get(hook);
                            if(configured!=null && !List.of().equals(configured) && !Map.of().equals(configured) && !"".equals(configured))
                                throw invalid("加工声明包含额外执行钩子或授权，请移到独立受控操作后再生成运行计划");
                        }
                        var kept=new LinkedHashMap<String,Object>();
                        for(String key:List.of("alias","schema","database")) if(config.get(key)!=null) {
                            if(!(config.get(key) instanceof String text)) throw invalid("物理目标声明必须为静态名称");
                            kept.put(key,ModelRunPlanContract.identifier(text));
                        }
                        if(config.containsKey("unique_key")) kept.put("unique_key",config.get("unique_key"));
                        if(!kept.isEmpty()) value.put("config",kept);
                    }
                    var columns=new ArrayList<Map<String,Object>>();boolean complete=true;
                    if(!(model.get("columns") instanceof List<?> declared) || declared.isEmpty()) complete=false;
                    else for(Object rawColumn:declared) {
                        if(!(rawColumn instanceof Map<?,?> column) || !(column.get("name") instanceof String columnName)) throw invalid("模型字段名缺失");
                        var field=new LinkedHashMap<String,Object>();field.put("name",ModelRunPlanContract.identifier(columnName));
                        if(column.get("data_type") instanceof String type) field.put("data_type",ModelFieldPhysicalTypeContract.canonicalPostgresType(type));
                        else complete=false;
                        columns.add(field);
                    }
                    value.put("columns",columns);models.add(value);
                    if(complete) contracted.add(name);
                }
                if(!models.isEmpty()) runtime.put("models",models);
                if(runtime.size()==1) continue;
                String content=new Yaml().dump(runtime);
                files.add(new CandidateArtifact(artifact.path(),ModelRunPlanSqlCompiler.sha256(content),content,artifact.nodeKind(),artifact.materialization(),artifact.executionSettings()));
            }
            result.add(withFiles(entry, files));
        }
        imported.forEach((name, schema) -> {
            if (declaredModels.contains(name)) return;
            var artifact = importedContract(name, schema.artifact(), contracted);
            var entry = result.get(schema.entryIndex());
            var files = new ArrayList<>(entry.artifacts());
            files.add(artifact);
            result.set(schema.entryIndex(), withFiles(entry, files));
        });
        if(requireTypes && !contracted.containsAll(selected)) throw invalid("任务的固定版本缺少完整字段类型声明，请补齐列名与类型后重新编译或导入");
        return List.copyOf(result);
    }

    private record ImportedSchema(int entryIndex, CandidateArtifact artifact) {}

    private static String selector(CandidateArtifactEntry entry) {
        return entry.dbtUniqueId().substring(entry.dbtUniqueId().lastIndexOf('.') + 1);
    }

    private static boolean isRootSchema(CandidateArtifactEntry entry, CandidateArtifact schema, String rootName) {
        String sqlPath = schema.path().substring(0, schema.path().length() - SCHEMA_SUFFIX.length());
        return "MODEL".equals(schema.nodeKind()) && sqlPath.startsWith("models/") && sqlPath.endsWith("/" + rootName + ".sql")
            && entry.artifacts().stream().anyMatch(artifact -> "MODEL".equals(artifact.nodeKind()) && artifact.path().equals(sqlPath));
    }

    private static CandidateArtifact importedContract(String name, CandidateArtifact schema, Set<String> contracted) {
        if (!ModelRunPlanSqlCompiler.sha256(schema.content()).equals(schema.contentChecksum())) {
            throw invalid("模型字段声明校验失败");
        }
        var columns = new ArrayList<Map<String,Object>>();
        boolean complete;
        try {
            var document = JSON.readTree(schema.content());
            if (document == null || !document.isObject()) throw invalid("模型字段声明格式不合法");
            var declared = document.path("columns");
            if (!declared.isArray()) throw invalid("模型字段声明格式不合法");
            complete = !declared.isEmpty();
            for (var column : declared) {
                var field = new LinkedHashMap<String,Object>();
                if (!column.path("name").isTextual()) throw invalid("模型字段名缺失");
                field.put("name", ModelRunPlanContract.identifier(column.path("name").textValue()));
                var dataType = column.path("dataType");
                if (dataType.isTextual() && !dataType.textValue().isBlank()) {
                    field.put("data_type", ModelFieldPhysicalTypeContract.canonicalPostgresType(dataType.textValue()));
                } else {
                    complete = false;
                }
                columns.add(field);
            }
        } catch (JsonProcessingException malformed) {
            var failure = invalid("模型字段声明格式不合法");
            failure.initCause(malformed);
            throw failure;
        }
        if (complete) contracted.add(name);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("name", name);
        model.put("columns", columns);
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("version", 2);
        runtime.put("models", List.of(model));
        String content = new Yaml().dump(runtime);
        String path = schema.path().substring(0, schema.path().length() - SCHEMA_SUFFIX.length()) + ".dts-run-contract.yml";
        return new CandidateArtifact(path, ModelRunPlanSqlCompiler.sha256(content), content, schema.nodeKind(), schema.materialization());
    }

    private static CandidateArtifactEntry withFiles(CandidateArtifactEntry entry, List<CandidateArtifact> files) {
        return new CandidateArtifactEntry(entry.modelSpecId(),entry.modelRevision(),entry.modelChecksum(),entry.implementationRevision(),
            entry.implementationChecksum(),entry.dbtUniqueId(),List.copyOf(files));
    }

    private static Object withoutTests(Object raw) {
        if(raw instanceof List<?> list) return list.stream().map(ModelRunSchemaArtifacts::withoutTests).toList();
        if(raw instanceof Map<?,?> map) {
            var result=new LinkedHashMap<Object,Object>();
            map.forEach((key,value) -> { if(!Set.of("tests","data_tests","unit_tests","freshness").contains(String.valueOf(key))) result.put(key,withoutTests(value)); });
            return result;
        }
        return raw;
    }
    private static ModelSpecException invalid(String message) {
        return new ModelSpecException("MODEL_RUN_COLUMN_CONTRACT_REQUIRED",message,ModelSpecException.Kind.UNPROCESSABLE);
    }
}
