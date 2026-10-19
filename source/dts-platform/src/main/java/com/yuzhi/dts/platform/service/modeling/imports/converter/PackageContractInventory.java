package com.yuzhi.dts.platform.service.modeling.imports.converter;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService.ArchiveInspectionException;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** The declared package inventory is checked by the same code at platform inspection and offline packing. */
public final class PackageContractInventory {
    public static final String FILE_NAME = "package-contract.yml";
    public static final int MAX_BYTES = 128 * 1024;
    private static final Object ABSENT = new Object();
    private PackageContractInventory() {}

    public static Map<String,Object> read(byte[] content) {
        if (content == null) return null;
        if (content.length > MAX_BYTES) throw invalid("清单超过 128 KiB");
        try {
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(10);
            options.setCodePointLimit(MAX_BYTES);
            Object loaded = new Yaml(new SafeConstructor(options)).load(new String(content,StandardCharsets.UTF_8));
            if (!(loaded instanceof Map<?,?> root)) throw invalid("清单必须为 YAML 对象");
            Map<String,Object> result = new LinkedHashMap<>();
            for (var entry : root.entrySet()) {
                if (!(entry.getKey() instanceof String key)) throw invalid("清单键名必须是文本");
                result.put(key,entry.getValue());
            }
            return result;
        } catch (ArchiveInspectionException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw invalid("清单无法解析，请核对 YAML 格式与重复键");
        }
    }

    public static Map<String,Object> read(Path projectRoot) throws IOException {
        Path path = projectRoot.resolve(FILE_NAME);
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) return null;
        try(var input=Files.newInputStream(path)) {
            return read(input.readNBytes(MAX_BYTES+1));
        }
    }

    public static Map<String,Long> expected(JsonNode manifest, ModelPackage modelPackage) {
        if (!manifest.path("nodes").isObject() || (manifest.has("sources") && !manifest.path("sources").isObject())) {
            throw invalid("manifest 的 nodes 与 sources 必须是对象，无法核对清单");
        }
        long models=0,modelColumns=0,tests=0;
        for (JsonNode node : manifest.path("nodes")) {
            String type=node.path("resource_type").asText();
            if ("model".equalsIgnoreCase(type)) { models++;modelColumns+=node.path("columns").size(); }
            if ("test".equalsIgnoreCase(type)) tests++;
        }
        long sourceColumns=0;
        for (JsonNode node : manifest.path("sources")) sourceColumns+=node.path("columns").size();
        long technicalModels=modelPackage.technicalNodes().stream().filter(node -> "model".equalsIgnoreCase(node.resourceType())).count();
        long sourceModels=modelPackage.models().stream().filter(model -> model.semantics()!=null && "SOURCE".equalsIgnoreCase(model.semantics().modelType())).count();
        Map<String,Long> result=new LinkedHashMap<>();
        result.put("inventory.sources",(long)manifest.path("sources").size());
        result.put("inventory.sourceColumns",sourceColumns);
        result.put("inventory.models",models);
        result.put("inventory.modelColumns",modelColumns);
        result.put("inventory.dbtTests",tests);
        result.put("inventory.technicalNodes.total",technicalModels);
        result.put("inventory.businessModels.total",modelPackage.models().size()-sourceModels);
        String[][] categories={{"dimensions","DIMENSION"},{"facts","FACT"},{"summaries","SUMMARY"},{"applications","APPLICATION"}};
        for (String[] category:categories) {
            result.put("inventory.businessModels."+category[0],modelPackage.models().stream()
                .filter(model -> model.semantics()!=null && category[1].equalsIgnoreCase(model.semantics().modelType())).count());
        }
        result.put("reverseModeling.modelSpecs",(long)modelPackage.models().size());
        result.put("reverseModeling.technicalNodes",technicalModels);
        return result;
    }

    public static Map<String,Object> inventory(JsonNode manifest, ModelPackage modelPackage) {
        Map<String,Long> expected=expected(manifest,modelPackage);
        Map<String,Object> result=new LinkedHashMap<>();
        for (String name:List.of("sources","sourceColumns","models","modelColumns","dbtTests")) result.put(name,expected.get("inventory."+name));
        result.put("technicalNodes",new TreeMap<>(Map.of("total",expected.get("inventory.technicalNodes.total"))));
        Map<String,Object> business=new LinkedHashMap<>();
        for(String name:List.of("dimensions","facts","summaries","applications","total")) business.put(name,expected.get("inventory.businessModels."+name));
        result.put("businessModels",business);
        return result;
    }

    public static void validate(Path projectRoot, JsonNode manifest, ModelPackage modelPackage, ModelImportLimits limits) throws IOException {
        validate(projectRoot,manifest,modelPackage,limits,false);
    }

    public static void validatePackedSource(Path projectRoot, JsonNode manifest, ModelPackage modelPackage, ModelImportLimits limits) throws IOException {
        validate(projectRoot,manifest,modelPackage,limits,true);
    }

    private static void validate(Path projectRoot, JsonNode manifest, ModelPackage modelPackage, ModelImportLimits limits, boolean forceSource) throws IOException {
        Map<String,Object> contract=read(projectRoot);
        if (contract == null) {
            if(forceSource) requireSourceParity(projectRoot,manifest,limits);
            return;
        }
        for (String container : List.of("inventory", "inventory.technicalNodes", "inventory.businessModels", "reverseModeling")) {
            Object value = at(contract, container);
            if (value != ABSENT && !(value instanceof Map<?, ?>)) throw invalid(container + " 必须为清单对象");
        }
        List<String> mismatches=new ArrayList<>();
        for(var entry:expected(manifest,modelPackage).entrySet()) {
            Object declared=at(contract,entry.getKey());
            if(declared==ABSENT) continue;
            try {
                if(!(declared instanceof Number number)) throw new ArithmeticException();
                long count=new BigDecimal(number.toString()).longValueExact();
                if(count<0) throw new ArithmeticException();
                if(count!=entry.getValue()) mismatches.add(entry.getKey()+" 声明 "+count+"，实际 "+entry.getValue());
            } catch(ArithmeticException|NumberFormatException invalid) {
                mismatches.add(entry.getKey()+" 必须是非负整数");
            }
        }
        if(!mismatches.isEmpty()) throw invalid("清单计数不一致："+String.join("；",mismatches));
        if(forceSource || "SOURCE_AND_OFFLINE_ARTIFACTS".equals(at(contract,"package.deliveryMode"))) requireSourceParity(projectRoot,manifest,limits);
    }

    public static void requireManifestForDeclaredInventory(Path archiveRoot) throws IOException {
        try(var paths=Files.find(archiveRoot,4,(path,attrs) -> attrs.isRegularFile() && FILE_NAME.equals(path.getFileName().toString()))) {
            for(Path path:paths.toList()) {
                if(!Files.isRegularFile(path.getParent().resolve("dbt_project.yml"))) continue;
                Map<String,Object> contract=read(path.getParent());
                if(contract!=null && contract.containsKey("inventory")) throw invalid("清单声明了统计值但包内缺少 manifest，无法核对；请生成离线 dbt 产物后重新打包");
            }
        }
    }

    private static Object at(Map<String,Object> root,String path) {
        Object value=root;
        for(String segment:path.split("\\.")) {
            if(!(value instanceof Map<?,?> map) || !map.containsKey(segment)) return ABSENT;
            value=map.get(segment);
        }
        return value;
    }

    private static void requireSourceParity(Path root,JsonNode manifest,ModelImportLimits limits) throws IOException {
        PackageSchemaParity.validate(root, manifest, limits);
        String project=manifest.path("metadata").path("project_name").asText();
        for(JsonNode node:manifest.path("nodes")) {
            if(!"model".equalsIgnoreCase(node.path("resource_type").asText())) continue;
            String owner=node.path("package_name").asText(project);
            if(!project.isBlank() && !owner.equals(project)) continue;
            String name=node.path("original_file_path").asText();
            Path source=root.resolve(name).normalize();
            String id=node.path("unique_id").asText();
            if(name.isBlank() || name.contains("\\") || name.startsWith("/") || !source.startsWith(root)
                || !Files.isRegularFile(source,LinkOption.NOFOLLOW_LINKS) || Files.size(source)>limits.get(Limit.TOTAL_MODEL_SQL_BYTES)) {
                throw sourceMismatch(name,id,"模型 SQL 文件缺失或不可读取");
            }
            JsonNode raw=node.hasNonNull("raw_code")?node.path("raw_code"):node.path("raw_sql");
            if(!raw.isTextual() || !normalizedSql(Files.readString(source,StandardCharsets.UTF_8)).equals(normalizedSql(raw.asText()))) {
                throw sourceMismatch(name,id,"模型源码与 manifest 的 raw SQL 不一致，请重新生成 dbt 产物");
            }
        }
    }

    private static String normalizedSql(String value) {
        return value.replace("\r\n","\n").replace('\r','\n').replaceFirst("^\\uFEFF","").strip();
    }

    private static ArchiveInspectionException invalid(String message) {
        return new ArchiveInspectionException("MODEL_IMPORT_PACKAGE_CONTRACT_MISMATCH",FILE_NAME+"："+message,FILE_NAME,null);
    }
    private static ArchiveInspectionException sourceMismatch(String file,String model,String message) {
        return new ArchiveInspectionException("MODEL_IMPORT_PACKAGE_SOURCE_MISMATCH",file+"："+message,file,model);
    }
}
