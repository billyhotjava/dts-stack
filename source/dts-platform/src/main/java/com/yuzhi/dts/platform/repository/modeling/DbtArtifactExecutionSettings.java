package com.yuzhi.dts.platform.repository.modeling;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.boot.json.JsonParser;
import org.springframework.boot.json.JsonParserFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Reads the persisted dbt node settings needed by a scoped incremental run. */
final class DbtArtifactExecutionSettings {
    private static final JsonParser JSON = JsonParserFactory.getJsonParser();
    private static final List<String> KEYS = List.of("unique_key", "incremental_strategy");

    private DbtArtifactExecutionSettings() {}

    static Map<String, Object> read(String content, String artifactPath) {
        if (content == null || content.isBlank()) return Map.of();
        Map<String, Object> declared = JSON.parseMap(content);
        Map<String, Object> settings = new LinkedHashMap<>();
        if (declared.get("files") instanceof List<?> files) {
            readBundle(files, artifactPath, settings);
        } else {
            copySettings(declared, settings);
        }
        return Map.copyOf(settings);
    }

    private static void readBundle(List<?> entries, String artifactPath, Map<String, Object> settings) {
        // Bundle shape and paths were verified before this immutable implementation was persisted.
        Map<String, String> files = new TreeMap<>();
        for (Object entry : entries) {
            Map<?, ?> file = (Map<?, ?>) entry;
            files.put((String) file.get("path"), (String) file.get("content"));
        }
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(32);
        options.setCodePointLimit(2 * 1024 * 1024);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        Map<?, ?> project = map(yaml.load(files.get("dbt_project.yml")));
        List<?> modelPaths = project.get("model-paths") instanceof List<?> paths ? paths : List.of("models");
        String relativeModelPath = null;
        for (Object path : modelPaths) {
            String prefix = path + "/";
            if (artifactPath.startsWith(prefix) && artifactPath.endsWith(".sql")) {
                relativeModelPath = artifactPath.substring(prefix.length(), artifactPath.length() - 4);
                break;
            }
        }
        if (relativeModelPath == null) return;

        Map<?, ?> models = map(project.get("models"));
        copySettings(models, settings);
        Map<?, ?> scope = map(models.get(project.get("name")));
        copySettings(scope, settings);
        for (String part : relativeModelPath.split("/")) {
            scope = map(scope.get(part));
            copySettings(scope, settings);
        }
        String modelName = relativeModelPath.substring(relativeModelPath.lastIndexOf('/') + 1);
        for (Map.Entry<String, String> file : files.entrySet()) {
            String path = file.getKey();
            boolean schemaFile = (path.endsWith(".yml") || path.endsWith(".yaml")) &&
                modelPaths.stream().anyMatch(modelPath -> path.startsWith(modelPath + "/"));
            if (!schemaFile) continue;
            Object schemaModels = map(yaml.load(file.getValue())).get("models");
            if (!(schemaModels instanceof List<?> nodes)) continue;
            for (Object node : nodes) {
                Map<?, ?> model = map(node);
                if (modelName.equals(model.get("name"))) copySettings(map(model.get("config")), settings);
            }
        }
    }

    private static Map<?, ?> map(Object value) {
        return value == null ? Map.of() : (Map<?, ?>) value;
    }

    private static void copySettings(Map<?, ?> declared, Map<String, Object> settings) {
        for (String key : KEYS) {
            Object value = declared.containsKey("+" + key) ? declared.get("+" + key) : declared.get(key);
            if (value != null) settings.put(key, value);
        }
    }
}
