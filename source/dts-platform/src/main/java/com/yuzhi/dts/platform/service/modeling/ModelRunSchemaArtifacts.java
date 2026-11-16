package com.yuzhi.dts.platform.service.modeling;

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
    private ModelRunSchemaArtifacts() {}
    static List<CandidateArtifactEntry> forDataRun(List<CandidateArtifactEntry> entries,boolean requireTypes) {
        Set<String> selected=entries.stream().map(entry -> entry.dbtUniqueId().substring(entry.dbtUniqueId().lastIndexOf('.')+1))
            .collect(Collectors.toSet());
        var contracted=new LinkedHashSet<String>();var result=new ArrayList<CandidateArtifactEntry>();
        for(var entry:entries) {
            var files=new ArrayList<CandidateArtifact>();
            for(var artifact:entry.artifacts()) {
                if("TEST".equals(artifact.nodeKind()) || artifact.path().startsWith("tests/")) continue;
                if(ImportedDbtSourceDefinitions.isImportedSource(artifact.path())) { files.add(artifact);continue; }
                if(!artifact.path().endsWith(".yml") && !artifact.path().endsWith(".yaml")) { files.add(artifact);continue; }
                var options=new LoaderOptions();options.setAllowDuplicateKeys(false);options.setAllowRecursiveKeys(false);
                Object document=new Yaml(new SafeConstructor(options)).load(artifact.content());
                if(!(document instanceof Map<?,?> root)) throw invalid("模型字段声明格式不合法");
                var runtime=new LinkedHashMap<String,Object>();runtime.put("version",2);
                if(root.containsKey("sources")) runtime.put("sources",withoutTests(root.get("sources")));
                var models=new ArrayList<Map<String,Object>>();
                if(root.get("models") instanceof List<?> declarations) for(Object raw:declarations) {
                    if(!(raw instanceof Map<?,?> model) || !(model.get("name") instanceof String name) || !selected.contains(name)) continue;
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
            result.add(new CandidateArtifactEntry(entry.modelSpecId(),entry.modelRevision(),entry.modelChecksum(),entry.implementationRevision(),
                entry.implementationChecksum(),entry.dbtUniqueId(),List.copyOf(files)));
        }
        if(requireTypes && !contracted.containsAll(selected)) throw invalid("任务的固定版本缺少完整字段类型声明，请补齐列名与类型后重新编译或导入");
        return List.copyOf(result);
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
