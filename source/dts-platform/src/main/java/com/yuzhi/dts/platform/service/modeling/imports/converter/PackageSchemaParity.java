package com.yuzhi.dts.platform.service.modeling.imports.converter;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.service.modeling.ModelImportTypeCompatibility;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.TreeMap;

/** Reuses the safe schema-contract reader to reject stale declared field contracts in source deliveries. */
final class PackageSchemaParity {
    private PackageSchemaParity() {}

    static void validate(Path root, JsonNode manifest, ModelImportLimits limits) {
        String project = manifest.path("metadata").path("project_name").asText();
        var paths = new LinkedHashSet<String>();
        for (JsonNode model : manifest.path("nodes")) {
            if (!ownModel(model, project)) continue;
            String path = model.path("original_file_path").asText();
            int slash = path.indexOf('/');
            paths.add(slash < 0 ? "." : path.substring(0, slash));
        }
        if (paths.isEmpty()) return;
        var schema = SourceOnlySchemaContractReader.read(root, java.util.List.copyOf(paths), limits);
        for (JsonNode model : manifest.path("nodes")) {
            if (!ownModel(model, project)) continue;
            var declared = schema.contracts().get(model.path("name").asText());
            if (declared == null || !declared.verified()) continue;
            Map<String, String> sourceColumns = new TreeMap<>(), artifactColumns = new TreeMap<>();
            declared.columns().forEach(column -> sourceColumns.put(column.name(), column.dataType()));
            model.path("columns").fields().forEachRemaining(entry ->
                artifactColumns.put(entry.getValue().path("name").asText(entry.getKey()), entry.getValue().path("data_type").asText(null)));
            if (!sourceColumns.keySet().equals(artifactColumns.keySet()) || sourceColumns.entrySet().stream()
                .anyMatch(entry -> !ModelImportTypeCompatibility.matches(entry.getValue(), artifactColumns.get(entry.getKey())))) {
                throw new DbtModelArchiveInspectService.ArchiveInspectionException("MODEL_IMPORT_PACKAGE_SCHEMA_MISMATCH",
                    "源码 schema.yml 字段契约与 manifest 不一致，请重新生成离线产物",
                    model.path("original_file_path").asText(), model.path("unique_id").asText());
            }
        }
    }

    private static boolean ownModel(JsonNode model, String project) {
        return "model".equalsIgnoreCase(model.path("resource_type").asText()) &&
            (project.isBlank() || project.equals(model.path("package_name").asText(project)));
    }
}
