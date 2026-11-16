package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * dbt source definitions for imported packages that reference logical sources (for example
 * {@code source('pm_ods_eqp', 'eqp_project_info')}) which the deployed dbt workspace does not define.
 *
 * <p>Import stores only the logical identity and the confirmed plan source binding. The physical relation
 * is never taken from the package: it is rendered at materialization time from the dispatch's pinned
 * source of that binding, so the read set stays the authorized one. Workspace definitions win, which
 * keeps delivered projects unchanged and avoids duplicate dbt source nodes.
 */
public final class ImportedDbtSourceDefinitions {
    private ImportedDbtSourceDefinitions() {}

    public static final String PATH_PREFIX = "models/_dts_import_sources/";
    static final String RENDERED_PATH = "models/_dts_import_sources.yml";
    private static final String NAME = "[A-Za-z_][A-Za-z0-9_]*";
    private static final Pattern STORED = Pattern.compile(
        "version: 2\nsources:\n  - name: (" + NAME + ")\n    tables:\n      - name: (" + NAME + ")\n" +
        "        meta:\n          dts_source_binding_id: ([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\n"
    );

    public record Definition(String sourceName, String tableName, UUID sourceBindingId) {
        String key() { return (sourceName + "." + tableName).toLowerCase(Locale.ROOT); }
    }

    /** Logical identity of a dbt source unique id {@code source.<project>.<source>.<table>}. */
    public static Optional<Definition> fromSourceUniqueId(String sourceUniqueId, UUID sourceBindingId) {
        if (sourceUniqueId == null || sourceBindingId == null) return Optional.empty();
        String[] parts = sourceUniqueId.split("\\.", -1);
        if (parts.length != 4 || !"source".equals(parts[0]) || !parts[2].matches(NAME) || !parts[3].matches(NAME)) {
            return Optional.empty();
        }
        return Optional.of(new Definition(parts[2], parts[3], sourceBindingId));
    }

    public static String path(Definition definition) {
        return PATH_PREFIX + definition.sourceName() + "__" + definition.tableName() + ".yml";
    }

    public static String storedContent(Definition definition) {
        return "version: 2\nsources:\n  - name: " + definition.sourceName() +
            "\n    tables:\n      - name: " + definition.tableName() +
            "\n        meta:\n          dts_source_binding_id: " + definition.sourceBindingId() + "\n";
    }

    public static boolean isImportedSource(String path) {
        return path != null && path.replace('\\', '/').toLowerCase(Locale.ROOT).startsWith(PATH_PREFIX);
    }

    public static List<Definition> storedDefinitions(List<CandidateArtifactEntry> entries) {
        List<Definition> result = new ArrayList<>();
        for (var entry : entries) for (var artifact : entry.artifacts()) {
            if (isImportedSource(artifact.path())) result.add(parse(artifact.content()));
        }
        return List.copyOf(result);
    }

    /**
     * Replaces the stored per-source artifacts with one rendered definition file on the first entry.
     * Sources already defined by the workspace or by the pinned physical source file are dropped.
     */
    static List<CandidateArtifactEntry> attach(
        List<CandidateArtifactEntry> entries,
        List<PinnedSourceDefinition> pinnedSources,
        Set<String> workspaceSources
    ) {
        Map<String, Definition> requested = new TreeMap<>();
        List<CandidateArtifactEntry> stripped = new ArrayList<>();
        for (CandidateArtifactEntry entry : entries) {
            List<CandidateArtifact> kept = new ArrayList<>();
            for (CandidateArtifact artifact : entry.artifacts()) {
                if (!isImportedSource(artifact.path())) {
                    kept.add(artifact);
                    continue;
                }
                Definition definition = parse(artifact.content());
                Definition previous = requested.putIfAbsent(definition.key(), definition);
                if (previous != null && !previous.sourceBindingId().equals(definition.sourceBindingId())) {
                    throw conflict("Imported dbt source " + definition.key() + " is bound to more than one source");
                }
            }
            stripped.add(entry.artifacts().size() == kept.size() ? entry : withArtifacts(entry, kept));
        }
        String yaml = render(requested.values(), pinnedSources, workspaceSources);
        if (yaml == null) return List.copyOf(stripped);
        CandidateArtifactEntry first = stripped.getFirst();
        List<CandidateArtifact> artifacts = new ArrayList<>(first.artifacts());
        artifacts.add(new CandidateArtifact(RENDERED_PATH, sha256(yaml), yaml));
        stripped.set(0, withArtifacts(first, artifacts));
        return List.copyOf(stripped);
    }

    private static String render(
        java.util.Collection<Definition> definitions,
        List<PinnedSourceDefinition> pinnedSources,
        Set<String> workspaceSources
    ) {
        Set<String> pinnedKeys = new java.util.HashSet<>();
        for (PinnedSourceDefinition pin : pinnedSources) pinnedKeys.add((pin.sourceName() + "." + pin.tableName()).toLowerCase(Locale.ROOT));
        Map<String, Map<String, String[]>> grouped = new TreeMap<>();
        for (Definition definition : definitions) {
            if (workspaceSources.contains(definition.key()) || pinnedKeys.contains(definition.key())) continue;
            List<PinnedSourceDefinition> pins = pinnedSources
                .stream()
                .filter(pin -> pin.sourceBindingId().equals(definition.sourceBindingId()))
                .toList();
            if (pins.isEmpty()) {
                throw new ModelReleaseCandidateException(
                    "MATERIALIZATION_SOURCE_MISSING",
                    "Imported dbt source " + definition.key() + " has no pinned source binding",
                    ModelReleaseCandidateException.Kind.UNPROCESSABLE,
                    Map.of("source", definition.key(), "sourceBindingId", definition.sourceBindingId())
                );
            }
            if (pins.stream().map(pin -> pin.schemaName() + "." + pin.tableName()).distinct().count() != 1) {
                throw conflict("Imported dbt source " + definition.key() + " resolves to more than one relation");
            }
            PinnedSourceDefinition pin = pins.getFirst();
            grouped
                .computeIfAbsent(definition.sourceName() + "\u0000" + pin.schemaName(), ignored -> new TreeMap<>())
                .put(definition.tableName(), new String[] { pin.tableName(), definition.sourceBindingId().toString() });
        }
        if (grouped.isEmpty()) return null;
        Set<String> sourceNames = new java.util.HashSet<>();
        StringBuilder yaml = new StringBuilder("version: 2\nsources:\n");
        grouped.forEach((group, tables) -> {
            String[] identity = group.split("\u0000", -1);
            if (!sourceNames.add(identity[0])) {
                throw conflict("Imported dbt source " + identity[0] + " spans more than one schema");
            }
            yaml.append("  - name: ").append(identity[0]).append('\n');
            yaml.append("    schema: ").append(identity[1]).append('\n');
            yaml.append("    tables:\n");
            tables.forEach((table, physical) -> yaml
                .append("      - name: ").append(table).append('\n')
                .append("        identifier: ").append(physical[0]).append('\n')
                .append("        meta:\n          dts_source_binding_id: ").append(physical[1]).append('\n'));
        });
        return yaml.toString();
    }

    private static Definition parse(String content) {
        Matcher matcher = STORED.matcher(content == null ? "" : content);
        if (!matcher.matches()) throw conflict("Imported dbt source definition is not platform generated");
        return new Definition(matcher.group(1), matcher.group(2), UUID.fromString(matcher.group(3)));
    }

    private static CandidateArtifactEntry withArtifacts(CandidateArtifactEntry entry, List<CandidateArtifact> artifacts) {
        return new CandidateArtifactEntry(entry.modelSpecId(), entry.modelRevision(), entry.modelChecksum(),
            entry.implementationRevision(), entry.implementationChecksum(), entry.dbtUniqueId(), List.copyOf(artifacts));
    }

    private static ModelReleaseCandidateException conflict(String message) {
        return new ModelReleaseCandidateException(
            "MATERIALIZATION_SOURCE_CONFLICT",
            message,
            ModelReleaseCandidateException.Kind.CONFLICT
        );
    }

    private static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
