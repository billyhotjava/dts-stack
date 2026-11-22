package com.yuzhi.dts.platform.service.modeling.dbtdraft;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ImportedDbtSourceDefinitions;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.Resolution;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.ModelInput;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.PhysicalSource;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.PhysicalSourceFact;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.Snapshot;
import com.yuzhi.dts.platform.service.modeling.RuntimeProvidedDbtMacros;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.FileInput;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.ArtifactEvidence;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.ImplementationSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Reconstructs an explicitly non-lossless, statically verifiable dbt source project. */
final class DbtCanonicalProjectReconstructor {

    private static final Pattern PROJECT_KEY = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,127}$");
    private static final Pattern MODEL_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,127}$");
    private static final Set<String> ACCEPTED_STATUSES = Set.of("IMPORTED", "COMPILED");
    private static final List<String> STRUCTURED_TYPES = List.of("SCHEMA", "CONFIG", "DEPENDENCY");

    private final ObjectMapper objectMapper;

    DbtCanonicalProjectReconstructor(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper is required");
    }

    CanonicalProject initialize(UUID modelSpecId, String materialization, String targetPhysicalName) {
        return initialize(modelSpecId, materialization, targetPhysicalName, null);
    }

    static String modelProxyName(UUID modelSpecId) {
        return "dts_ref_" + modelSpecId.toString().replace("-", "").substring(0, 12);
    }

    CanonicalProject initialize(
        UUID modelSpecId,
        String materialization,
        String targetPhysicalName,
        Resolution dependencies
    ) {
        if (modelSpecId == null) throw unavailable();
        String token = modelSpecId.toString().replace("-", "").substring(0, 12);
        String projectKey = "dts_model_" + token;
        String modelName = Objects.toString(targetPhysicalName, "").trim();
        if (!modelName.matches("^[a-z][a-z0-9_]{0,62}$")) throw unavailable();
        LinkedHashMap<String, String> files = new LinkedHashMap<>();
        files.put(
            "dbt_project.yml",
            CanonicalDbtProjectBundleAssembler.projectFile(projectKey, List.of("models"), materialization)
        );
        if (dependencies == null) {
            files.put(
                "models/" + modelName + ".sql",
                "-- DTS canonical initialization; replace this placeholder before commit.\n" +
                "select 1 as _dts_placeholder where 1 = 0\n"
            );
            return canonical(projectKey, files, Map.of());
        }
        Snapshot snapshot = dependencies.snapshot();
        if (!Objects.equals(modelSpecId, snapshot.modelSpecId())) throw unavailable();
        LinkedHashMap<String, String> aliases = new LinkedHashMap<>();
        List<ManagedDependency> managed = new ArrayList<>();
        if (!snapshot.physicalSources().isEmpty()) {
            files.put("models/.dts_dependencies/sources.yml", managedSources(snapshot, dependencies));
        }
        for (PhysicalSource source : snapshot.physicalSources()) {
            String[] identity = source.dbtSourceUniqueId().split("\\.", -1);
            if (identity.length != 4 || !"source".equals(identity[0])) throw unavailable();
            managed.add(
                new ManagedDependency(
                    "source('" + identity[2] + "', '" + identity[3] + "')",
                    source.dbtSourceUniqueId()
                )
            );
        }
        for (ModelInput input : snapshot.modelInputs()) {
            String proxyName = modelProxyName(input.modelSpecId());
            String proxyPath = "models/.dts_dependencies/" + proxyName + ".sql";
            files.put(
                proxyPath,
                "{{ config(materialized='ephemeral', tags=['dts-managed-dependency']) }}\n" +
                "-- Managed dependency proxy for " + input.dbtUniqueId() + ". Do not rename or delete.\n" +
                "select 1 as _dts_dependency_placeholder where 1 = 0\n"
            );
            String localUniqueId = "model." + projectKey + "." + proxyName;
            aliases.put(localUniqueId, input.dbtUniqueId());
            managed.add(new ManagedDependency("ref('" + proxyName + "')", localUniqueId));
        }
        String targetPath = "models/" + modelName + ".sql";
        files.put(targetPath, initializedTargetSql(managed));
        Map<String, List<String>> expected = Map.of(
            targetPath,
            managed.stream().map(ManagedDependency::localUniqueId).sorted().toList()
        );
        return canonical(projectKey, files, expected, snapshot, aliases);
    }

    private static String managedSources(Snapshot snapshot, Resolution dependencies) {
        StringBuilder yaml = new StringBuilder("version: 2\nsources:\n");
        for (PhysicalSource source : snapshot.physicalSources()) {
            PhysicalSourceFact fact = dependencies.physicalSourceFacts().get(source.sourceBindingId());
            if (fact == null || !fact.current() || fact.executableRef() == null || fact.executableRef().isBlank()) {
                throw unavailable();
            }
            String[] identity = source.dbtSourceUniqueId().split("\\.", -1);
            if (identity.length != 4) throw unavailable();
            List<String> relation = java.util.Arrays
                .stream(fact.executableRef().split("\\."))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .toList();
            if (relation.isEmpty() || relation.size() > 3) throw unavailable();
            String identifier = relation.getLast();
            String schema = relation.size() >= 2 ? relation.get(relation.size() - 2) : null;
            String database = relation.size() == 3 ? relation.getFirst() : null;
            yaml.append("  - name: '").append(yaml(identity[2])).append("'\n");
            if (database != null) yaml.append("    database: '").append(yaml(database)).append("'\n");
            if (schema != null) yaml.append("    schema: '").append(yaml(schema)).append("'\n");
            yaml
                .append("    tables:\n")
                .append("      - name: '")
                .append(yaml(identity[3]))
                .append("'\n")
                .append("        identifier: '")
                .append(yaml(identifier))
                .append("'\n");
        }
        return yaml.toString();
    }

    private static String initializedTargetSql(List<ManagedDependency> dependencies) {
        if (dependencies.isEmpty()) {
            return "-- DTS canonical initialization; replace this placeholder before commit.\n" +
            "select 1 as _dts_placeholder where 1 = 0\n";
        }
        StringBuilder sql = new StringBuilder(
            "-- DTS managed dependency skeleton. Keep every source/ref until ModelSpec is changed.\nwith\n"
        );
        for (int index = 0; index < dependencies.size(); index++) {
            if (index > 0) sql.append(",\n");
            sql
                .append("_dts_dependency_")
                .append(index + 1)
                .append(" as (select * from {{ ")
                .append(dependencies.get(index).expression())
                .append(" }})");
        }
        sql.append("\nselect _dts_dependency_1.*\n  from _dts_dependency_1\n");
        for (int index = 1; index < dependencies.size(); index++) {
            sql
                .append("  left join _dts_dependency_")
                .append(index + 1)
                .append(" on 1 = 0\n");
        }
        return sql.append(" where 1 = 0\n").toString();
    }

    private static String yaml(String value) {
        return value.replace("'", "''");
    }

    CanonicalProject reconstruct(
        ImplementationSnapshot implementation,
        List<ArtifactEvidence> artifacts,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum
    ) {
        if (implementation == null || !PROJECT_KEY.matcher(Objects.toString(implementation.projectKey(), "")).matches()) {
            throw unavailable();
        }
        LinkedHashMap<String, ArtifactEvidence> sql = new LinkedHashMap<>();
        Map<String, Map<String, ArtifactEvidence>> structured = new LinkedHashMap<>();
        // Import-time source pins (identity + binding id only) carry no #suffix; keep them as plain project files.
        LinkedHashMap<String, String> importedSources = new LinkedHashMap<>();
        List<ArtifactEvidence> orderedArtifacts = (artifacts == null ? List.<ArtifactEvidence>of() : artifacts)
            .stream()
            .filter(Objects::nonNull)
            .sorted(Comparator.comparing(ArtifactEvidence::artifactPath, Comparator.nullsFirst(String::compareTo)))
            .toList();
        // A runtime macro file can appear once per dbt macro node. Only omit a path when
        // every SQL row at that path matches a reviewed runtime copy.
        Map<String, Boolean> runtimeMacroByPath = new LinkedHashMap<>();
        for (ArtifactEvidence artifact : orderedArtifacts) {
            requireExactArtifact(
                artifact,
                modelSpecId,
                modelRevision,
                modelChecksum,
                implementationRevision,
                implementationChecksum
            );
            if ("SQL".equalsIgnoreCase(artifact.artifactType())) {
                String path = DbtImplementationDraftContract.normalizePath(artifact.artifactPath());
                runtimeMacroByPath.merge(path, RuntimeProvidedDbtMacros.contains(path, artifact.artifactContent()), Boolean::logicalAnd);
            }
        }
        for (ArtifactEvidence artifact : orderedArtifacts) {
            String type = Objects.toString(artifact.artifactType(), "").toUpperCase(Locale.ROOT);
            if ("CONFIG".equals(type) && ".dts/dbt-project-bundle.json".equals(artifact.artifactPath())) continue;
            if ("SCHEMA".equals(type) && ImportedDbtSourceDefinitions.isImportedSource(artifact.artifactPath())) {
                String path = normalizedPath(artifact.artifactPath(), artifact.artifactContent());
                if (!path.endsWith(".yml") || importedSources.putIfAbsent(path, artifact.artifactContent()) != null) {
                    throw unavailable();
                }
                continue;
            }
            if ("SQL".equals(type)) {
                String path = normalizedPath(artifact.artifactPath(), artifact.artifactContent());
                if (Boolean.TRUE.equals(runtimeMacroByPath.get(path))) continue;
                if (!path.endsWith(".sql") || sql.putIfAbsent(path, artifact) != null) throw unavailable();
                continue;
            }
            if (!STRUCTURED_TYPES.contains(type)) throw unavailable();
            String suffix = "#" + type.toLowerCase(Locale.ROOT);
            String path = Objects.toString(artifact.artifactPath(), "");
            if (!path.endsWith(suffix)) throw unavailable();
            String basePath = normalizedPath(path.substring(0, path.length() - suffix.length()), "");
            if (Boolean.TRUE.equals(runtimeMacroByPath.get(basePath))) continue;
            if (structured.computeIfAbsent(basePath, ignored -> new LinkedHashMap<>()).putIfAbsent(type, artifact) != null) {
                throw unavailable();
            }
        }
        if (sql.isEmpty() || !structured.keySet().equals(sql.keySet())) throw unavailable();

        List<Map<String, Object>> schemaModels = new ArrayList<>();
        LinkedHashMap<String, List<String>> dependencies = new LinkedHashMap<>();
        Set<String> modelNames = new LinkedHashSet<>();
        for (Map.Entry<String, ArtifactEvidence> entry : sql.entrySet()) {
            String path = entry.getKey();
            Map<String, ArtifactEvidence> metadata = structured.get(path);
            if (metadata == null || !metadata.keySet().containsAll(STRUCTURED_TYPES)) throw unavailable();
            JsonNode schema = object(metadata.get("SCHEMA").artifactContent());
            JsonNode config = object(metadata.get("CONFIG").artifactContent());
            JsonNode dependency = array(metadata.get("DEPENDENCY").artifactContent());
            if (!schema.path("columns").isArray() || !schema.path("tests").isArray()) throw unavailable();
            rejectDynamicConfig(config);

            String name = modelName(path);
            if (!modelNames.add(name)) throw unavailable();
            schemaModels.add(reconstructedSchemaModel(name, schema));
            List<String> expected = textArray(dependency);
            if ("dts_schema_only".equals(config.path("materialized").asText())) {
                // The registered materialization is supplied by the runtime, not a model/source input.
                String materializationMacro = "macro." + implementation.projectKey() + ".materialization_dts_schema_only_postgres";
                expected = expected.stream().filter(value -> !materializationMacro.equals(value)).toList();
            }
            dependencies.put(path, expected);
        }

        List<String> modelPaths = sql.keySet().stream().map(DbtCanonicalProjectReconstructor::topDirectory).distinct().sorted().toList();
        LinkedHashMap<String, String> files = new LinkedHashMap<>();
        files.put(
            "dbt_project.yml",
            CanonicalDbtProjectBundleAssembler.projectFile(
                implementation.projectKey(),
                modelPaths,
                implementation.materialization()
            )
        );
        sql.forEach((path, artifact) -> files.put(path, artifact.artifactContent()));
        importedSources.forEach(files::put);
        addSameProjectDependencyStubs(implementation.projectKey(), modelNames, dependencies, files);
        LinkedHashMap<String, Object> schemaRoot = new LinkedHashMap<>();
        schemaRoot.put("version", 2);
        schemaRoot.put("models", schemaModels);
        files.put(modelPaths.getFirst() + "/schema.yml", dumpSchemaYaml(schemaRoot));
        return canonical(implementation.projectKey(), files, dependencies);
    }

    private static Map<String, Object> reconstructedSchemaModel(String name, JsonNode schema) {
        Set<String> supportedRoles = Set.of("KEY", "ATTRIBUTE", "TIME", "MEASURE");
        List<Map<String, Object>> columns = new ArrayList<>();
        LinkedHashMap<String, String> fieldRoles = new LinkedHashMap<>();
        Set<String> seenNames = new LinkedHashSet<>();
        boolean verifiableContract = !schema.path("columns").isEmpty();
        for (JsonNode column : schema.path("columns")) {
            if (column == null || !column.isObject()) {
                verifiableContract = false;
                continue;
            }
            String columnName = optionalText(column, "name");
            String dataType = optionalText(column, "dataType");
            if (dataType == null) dataType = optionalText(column, "data_type");
            if (columnName == null) {
                verifiableContract = false;
                continue;
            }
            if (dataType == null || !seenNames.add(columnName.toLowerCase(Locale.ROOT))) {
                verifiableContract = false;
            }
            LinkedHashMap<String, Object> yamlColumn = new LinkedHashMap<>();
            yamlColumn.put("name", columnName);
            String description = optionalText(column, "description");
            if (description != null) yamlColumn.put("description", description);
            if (dataType != null) yamlColumn.put("data_type", dataType);
            List<String> columnTests = optionalStringList(column.get("tests"));
            if (!columnTests.isEmpty()) yamlColumn.put("tests", columnTests);
            columns.add(yamlColumn);

            String role = optionalText(column, "role");
            if (role != null) {
                String normalizedRole = role.toUpperCase(Locale.ROOT);
                if (supportedRoles.contains(normalizedRole)) {
                    fieldRoles.putIfAbsent(columnName, normalizedRole);
                }
            }
        }
        LinkedHashMap<String, Object> model = new LinkedHashMap<>();
        model.put("name", name);
        if (verifiableContract && !columns.isEmpty()) {
            model.put("config", Map.of("contract", Map.of("enforced", true)));
            if (!fieldRoles.isEmpty()) {
                model.put("meta", Map.of("dts", Map.of("fieldRoles", fieldRoles)));
            }
        }
        model.put("columns", columns);
        List<String> modelTests = optionalStringList(schema.get("tests"));
        if (!modelTests.isEmpty()) {
            model.put("tests", modelTests);
        }
        return model;
    }

    private static String optionalText(JsonNode object, String field) {
        JsonNode value = object == null ? null : object.get(field);
        if (value == null || !value.isTextual()) return null;
        String trimmed = value.asText().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static List<String> optionalStringList(JsonNode values) {
        if (values == null || !values.isArray()) return List.of();
        List<String> items = new ArrayList<>();
        for (JsonNode value : values) {
            if (value != null && value.isTextual() && !value.asText().isBlank()) {
                items.add(value.asText().trim());
            }
        }
        return List.copyOf(items);
    }

    private static String dumpSchemaYaml(Map<String, Object> root) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        options.setSplitLines(false);
        options.setIndent(2);
        options.setIndicatorIndent(0);
        String rendered = new Yaml(options).dump(root);
        return rendered.endsWith("\n") ? rendered : rendered + "\n";
    }

    private static void addSameProjectDependencyStubs(
        String projectKey,
        Set<String> representedModelNames,
        Map<String, List<String>> dependencies,
        Map<String, String> files
    ) {
        String sameProjectPrefix = "model." + projectKey + ".";
        dependencies
            .values()
            .stream()
            .flatMap(List::stream)
            .distinct()
            .sorted()
            .forEach(dependency -> {
                if (!dependency.startsWith(sameProjectPrefix)) return;
                String modelName = dependency.substring(sameProjectPrefix.length());
                if (representedModelNames.contains(modelName)) return;
                if (!MODEL_NAME.matcher(modelName).matches()) throw unavailable();
                String path = "models/dts_dependencies/" + modelName + ".sql";
                if (files.containsKey(path)) throw unavailable();
                files.put(
                    path,
                    "{{ config(materialized='ephemeral', tags=['dts-source-evidence-placeholder']) }}\n" +
                        "-- Static dependency placeholder reconstructed from exact imported lineage evidence.\n" +
                        "select 1 as _dts_dependency_placeholder where 1 = 0\n"
                );
            });
    }

    private CanonicalProject canonical(
        String projectKey,
        Map<String, String> files,
        Map<String, List<String>> dependencies
    ) {
        return canonical(projectKey, files, dependencies, null, Map.of());
    }

    private CanonicalProject canonical(
        String projectKey,
        Map<String, String> files,
        Map<String, List<String>> dependencies,
        Snapshot dependencySnapshot,
        Map<String, String> dependencyAliases
    ) {
        List<FileInput> normalized = DbtImplementationDraftContract.normalizeFiles(
            files.entrySet().stream().map(entry -> new FileInput(entry.getKey(), entry.getValue())).toList()
        );
        LinkedHashMap<String, String> ordered = new LinkedHashMap<>();
        normalized.stream().sorted(Comparator.comparing(FileInput::path)).forEach(file -> ordered.put(file.path(), file.content()));
        return new CanonicalProject(
            projectKey,
            Map.copyOf(ordered),
            Map.copyOf(dependencies),
            dependencySnapshot,
            Map.copyOf(dependencyAliases)
        );
    }

    private void requireExactArtifact(
        ArtifactEvidence artifact,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum
    ) {
        String content = artifact.artifactContent();
        if (
            !Objects.equals(artifact.modelSpecId(), modelSpecId) ||
            artifact.modelRevision() != modelRevision ||
            !Objects.equals(artifact.modelChecksum(), modelChecksum) ||
            artifact.implementationRevision() != implementationRevision ||
            !Objects.equals(artifact.implementationChecksum(), implementationChecksum) ||
            !ACCEPTED_STATUSES.contains(Objects.toString(artifact.status(), "").toUpperCase(Locale.ROOT)) ||
            content == null ||
            !Objects.equals(artifact.artifactChecksum(), ModelPackageChecksum.sha256Text(content))
        ) {
            throw unavailable();
        }
    }

    private JsonNode object(String content) {
        JsonNode value = json(content);
        if (!value.isObject()) throw unavailable();
        return value;
    }

    private JsonNode array(String content) {
        JsonNode value = json(content);
        if (!value.isArray()) throw unavailable();
        return value;
    }

    private JsonNode json(String content) {
        try {
            return objectMapper.readTree(content);
        } catch (JsonProcessingException exception) {
            throw unavailable();
        }
    }

    private static void rejectDynamicConfig(JsonNode config) {
        if (config == null || !config.isObject()) throw unavailable();
        List<String> forbidden = List.of("pre-hook", "post-hook", "on-run-start", "on-run-end", "vars", "packages");
        if (forbidden.stream().anyMatch(config::has)) throw unavailable();
    }

    private static List<String> textArray(JsonNode values) {
        ArrayList<String> result = new ArrayList<>();
        for (JsonNode value : values) {
            if (!value.isTextual() || value.textValue().isBlank()) throw unavailable();
            result.add(value.textValue());
        }
        return List.copyOf(result);
    }

    private static String normalizedPath(String path, String content) {
        return DbtImplementationDraftContract.normalizeFiles(List.of(new FileInput(path, content))).getFirst().path();
    }

    private static String modelName(String path) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        return file.substring(0, file.length() - ".sql".length());
    }

    private static String topDirectory(String path) {
        int separator = path.indexOf('/');
        if (separator < 1) throw unavailable();
        return path.substring(0, separator);
    }

    private static DbtImplementationDraftContract.DraftException unavailable() {
        return DbtImplementationDraftContract.precondition(
            "DBT_DRAFT_SOURCE_BUNDLE_UNAVAILABLE",
            "The exactly pinned dbt source evidence cannot be reconstructed safely"
        );
    }

    private record ManagedDependency(String expression, String localUniqueId) {}

    record CanonicalProject(
        String projectKey,
        Map<String, String> files,
        Map<String, List<String>> expectedDependencies,
        Snapshot dependencySnapshot,
        Map<String, String> dependencyAliases
    ) {
        CanonicalProject {
            if (!PROJECT_KEY.matcher(Objects.toString(projectKey, "")).matches()) throw unavailable();
            files = Map.copyOf(files);
            expectedDependencies = Map.copyOf(expectedDependencies);
            dependencyAliases = Map.copyOf(dependencyAliases == null ? Map.of() : dependencyAliases);
        }
    }
}
