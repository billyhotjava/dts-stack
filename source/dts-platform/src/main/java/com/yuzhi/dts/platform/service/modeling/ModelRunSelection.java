package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.Scope;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.InputSnapshot;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Resolves write selectors and the references they read from an immutable deployment. */
final class ModelRunSelection {
    private static final Pattern MANAGED_ALIAS_NAME = Pattern.compile("(?i)dts_ref_[a-z0-9_]+");

    record Selection(Scope scope, List<UUID> modelIds, Set<String> references,
        Set<ManagedDbtDependencyProxy.Target> managedTargets, Set<String> odsRefs) {}
    record Reads(Set<String> references, Set<String> sources) {}

    private ModelRunSelection() {}

    /** Only imported bindings and physical sources read by fixed SQL are inputs of a generated model. */
    static final class GeneratedSources {
        private final Map<String, UUID> imports = new HashMap<>();
        private final Set<UUID> importedIds;
        private final ReadGraph graph;
        private final Map<String, Set<String>> directByModel = new HashMap<>();

        GeneratedSources(List<CandidateArtifactEntry> entries) {
            for (var definition : ImportedDbtSourceDefinitions.storedDefinitions(entries)) {
                UUID previous = imports.putIfAbsent(definition.key(), definition.sourceBindingId());
                if (previous != null && !previous.equals(definition.sourceBindingId())) {
                    throw ModelRunPlanContract.invalid("导入来源绑定冲突");
                }
            }
            importedIds = Set.copyOf(imports.values());
            var odsNodes = new HashSet<String>();
            for (var entry : entries) for (var artifact : entry.artifacts()) {
                if (OdsPhysicalReferenceBridge.extractVerifiedPhysicalTarget(artifact.path(), artifact.content()) != null) {
                    odsNodes.add(artifact.path().substring(OdsPhysicalReferenceBridge.BRIDGE_DIR.length(), artifact.path().length() - 4));
                }
            }
            graph = new ReadGraph(entries, odsNodes);
        }

        Set<UUID> importedIds() { return importedIds; }

        boolean includes(String model, JsonNode ref, UUID id, java.util.function.Supplier<String> pinnedReference) {
            if (id != null && importedIds.contains(id) && graph.reads(selector(model)).sources().stream()
                .anyMatch(name -> id.equals(imports.get(name)))) return true;
            var name = ref.path("ref").asText("");
            if (name.isBlank() && id == null) return false;
            var direct = directReads(model);
            if (direct.isEmpty()) return false;
            if (name.isBlank()) {
                if (ref.path("resolvedVersion").asText("").isBlank()) return false;
                name = pinnedReference.get();
            }
            if (name == null || name.isBlank()) return false;
            return direct.contains(sourceName(name));
        }

        Set<String> requiredDirectNames(List<InputSnapshot> inputs) {
            var names = new HashSet<String>();
            for (var root : inputs) if ("GENERATED".equals(root.inputMode())) names.addAll(directReads(root.dbtUniqueId()));
            return names;
        }

        private Set<String> directReads(String model) {
            return directByModel.computeIfAbsent(model, key -> {
                var direct = new HashSet<>(graph.reads(selector(key)).sources());
                direct.removeAll(imports.keySet());
                return direct;
            });
        }

        static String sourceName(String reference) {
            return (reference.contains(".") ? reference : "ods." + reference).toLowerCase(Locale.ROOT);
        }
    }

    static Selection resolve(Scope full, List<UUID> requested, boolean includeDownstream, Set<String> odsRefs) {
        if (requested.isEmpty()) return new Selection(full, List.of(), Set.of(), Set.of(), Set.of());
        Map<UUID, CandidateArtifactEntry> roots = new LinkedHashMap<>();
        full.entries().forEach(entry -> roots.put(entry.modelSpecId(), entry));
        if (!roots.keySet().containsAll(requested)) {
            throw ModelRunPlanContract.invalid("所选模型已不在此加工任务中，请刷新任务范围");
        }
        var graph = new ReadGraph(full.entries(), odsRefs);
        Set<String> selected = new LinkedHashSet<>();
        for (UUID id : requested) selected.add(selector(roots.get(id)));
        if (includeDownstream) {
            boolean expanded;
            do {
                expanded = false;
                for (var entry : full.entries()) {
                    String node = selector(entry);
                    if (!selected.contains(node) && graph.reads(node).references().stream().anyMatch(selected::contains)) {
                        selected.add(node);
                        expanded = true;
                    }
                }
            } while (expanded);
        }
        var reads = new LinkedHashSet<String>();
        for (String node : selected) reads.addAll(graph.reads(node).references());
        var projected = projectUsedManagedProxies(full.entries().stream().filter(entry -> selected.contains(selector(entry))).toList());
        var managed = new HashSet<ManagedDbtDependencyProxy.Target>();
        for (var entry : projected) for (var artifact : entry.artifacts()) {
            var target = ManagedDbtDependencyProxy.target(artifact.path(), artifact.content());
            if (target != null) {
                managed.add(target);
                reads.add(target.selector());
            }
        }
        reads.removeAll(selected);
        var retainedOds = new HashSet<>(reads);
        retainedOds.retainAll(odsRefs);
        var entries = projectOdsBridges(projected, retainedOds);
        var ids = entries.stream().map(CandidateArtifactEntry::modelSpecId).toList();
        var viewFiles = entries.stream().flatMap(entry -> entry.artifacts().stream()).map(CandidateArtifact::path)
            .filter(path -> path.startsWith(FrozenDbtView.DIRECTORY)).collect(java.util.stream.Collectors.toSet());
        var inputs = full.inputs().stream().filter(input -> ids.contains(input.modelSpecId()) ||
            (!viewFiles.isEmpty() && viewFiles.contains(FrozenDbtView.path(input.dbtUniqueId())))).toList();
        var scope = new Scope(full.planId(), full.bindingId(), full.bindingVersion(), full.environment(), full.targetKey(),
            full.scopeChecksum(), full.deploymentChecksum(), full.bundleChecksum(), entries, inputs);
        return new Selection(scope, ids, Set.copyOf(reads), Set.copyOf(managed), Set.copyOf(odsRefs));
    }

    /** In-task writes reached through unselected, receipted tables. Inspect only these upstreams' SQL. */
    static Set<UUID> upstreamWriters(Scope full, Selection selection) {
        var names = new HashMap<String, UUID>();
        for (var entry : full.entries()) names.put(selector(entry), entry.modelSpecId());
        var pending = new java.util.ArrayDeque<String>();
        for (String ref : selection.references()) if (names.containsKey(ref)) pending.add(ref);
        if (pending.isEmpty()) return Set.of();

        var graph = new ReadGraph(full.entries(), selection.odsRefs());
        var found = new LinkedHashSet<UUID>();
        while (!pending.isEmpty()) {
            String ref = pending.removeFirst();
            UUID writer = names.get(ref);
            if (selection.modelIds().contains(writer) || !found.add(writer)) continue;
            for (String parent : graph.reads(ref).references()) if (names.containsKey(parent)) pending.add(parent);
        }
        return found;
    }

    static List<CandidateArtifactEntry> projectArtifacts(List<CandidateArtifactEntry> entries, Set<String> referencedNodes) {
        return projectOdsBridges(projectUsedManagedProxies(entries), referencedNodes);
    }

    private static List<CandidateArtifactEntry> projectUsedManagedProxies(List<CandidateArtifactEntry> entries) {
        var aliases = new HashMap<CandidateArtifact, String>();
        for (var entry : entries) for (var artifact : entry.artifacts()) {
            if (ManagedDbtDependencyProxy.target(artifact.path(), artifact.content()) != null
                && ModelRunPlanSqlCompiler.sha256(artifact.content()).equals(artifact.contentChecksum())) {
                String path = artifact.path();
                aliases.put(artifact, path.substring(path.lastIndexOf('/') + 1, path.length() - 4).toLowerCase(Locale.ROOT));
            }
        }
        if (aliases.isEmpty()) return entries;

        // A retained SQL, macro or YAML file may still require an alias outside the root's direct read graph.
        var mentioned = new HashSet<String>();
        for (var entry : entries) for (var artifact : entry.artifacts()) {
            if (aliases.containsKey(artifact)) continue;
            var matches = MANAGED_ALIAS_NAME.matcher(artifact.content());
            while (matches.find()) mentioned.add(matches.group().toLowerCase(Locale.ROOT));
        }

        return entries.stream().map(entry -> {
            var files = entry.artifacts().stream().filter(file -> !aliases.containsKey(file) || mentioned.contains(aliases.get(file))).toList();
            return withArtifacts(entry, files);
        }).toList();
    }

    private static List<CandidateArtifactEntry> projectOdsBridges(List<CandidateArtifactEntry> entries, Set<String> referencedNodes) {
        Set<String> keptBridges = referencedNodes.stream().map(OdsPhysicalReferenceBridge::bridgePath)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return entries.stream().map(entry -> {
            var files = entry.artifacts().stream().filter(file -> !OdsPhysicalReferenceBridge.isBridgePath(file.path())
                || keptBridges.contains(file.path())
                || OdsPhysicalReferenceBridge.extractVerifiedPhysicalTarget(file.path(), file.content()) == null).toList();
            return withArtifacts(entry, files);
        }).toList();
    }

    private static CandidateArtifactEntry withArtifacts(CandidateArtifactEntry entry, List<CandidateArtifact> files) {
        return files.size() == entry.artifacts().size() ? entry
            : new CandidateArtifactEntry(entry.modelSpecId(), entry.modelRevision(), entry.modelChecksum(),
                entry.implementationRevision(), entry.implementationChecksum(), entry.dbtUniqueId(), files, entry.reviewedTable());
    }

    static Map<String, Reads> readGraph(Scope scope, Set<String> odsRefs) {
        var graph = new ReadGraph(scope.entries(), odsRefs);
        Map<String, Reads> result = new LinkedHashMap<>();
        for (var entry : scope.entries()) {
            String name = selector(entry);
            result.put(name, graph.reads(name));
        }
        return Map.copyOf(result);
    }

    static String selector(CandidateArtifactEntry entry) {
        return selector(entry.dbtUniqueId());
    }

    static String selector(String uniqueId) {
        return ModelRunPlanContract.identifier(uniqueId.substring(uniqueId.lastIndexOf('.') + 1));
    }

    private static final class ReadGraph {
        private final Map<String, CandidateArtifact> nodes = new HashMap<>();
        private final Map<String, Reads> dependencies = new HashMap<>();
        private final Map<String, String> roots = new HashMap<>();
        private final Set<String> odsRefs;
        private final ModelingSafeMacroLibrary macros;

        ReadGraph(List<CandidateArtifactEntry> entries, Set<String> odsRefs) {
            this.odsRefs = odsRefs;
            macros = ModelingSqlReadSetGuard.macroLibrary(entries);
            for (var entry : entries) {
                if (roots.putIfAbsent(selector(entry), entry.dbtUniqueId()) != null) {
                    throw ModelRunPlanContract.invalid("任务包含重复的加工节点名称");
                }
                for (var artifact : entry.artifacts()) {
                    String path = artifact.path();
                    if (!path.startsWith("models/") || !path.endsWith(".sql")) continue;
                    String name = path.substring(path.lastIndexOf('/') + 1, path.length() - 4);
                    var previous = nodes.putIfAbsent(name, artifact);
                    if (previous != null && !previous.contentChecksum().equals(artifact.contentChecksum())) {
                        throw ModelRunPlanContract.invalid("任务包含冲突的加工节点");
                    }
                }
            }
        }

        Reads reads(String root) {
            return dependencies.computeIfAbsent(root, node -> {
                if (!nodes.containsKey(node)) throw ModelRunPlanContract.invalid("所选模型缺少固定的加工文件");
                var reads = new LinkedHashSet<String>();
                var sources = new LinkedHashSet<String>();
                collect(node, new HashSet<>(), new HashSet<>(), reads, sources);
                return new Reads(Set.copyOf(reads), Set.copyOf(sources));
            });
        }

        private void collect(String node, Set<String> active, Set<String> seen, Set<String> reads, Set<String> sources) {
            if (!active.add(node)) throw ModelRunPlanContract.invalid("加工依赖存在循环");
            if (seen.add(node)) {
                var artifact = nodes.get(node);
                if (!ModelRunPlanSqlCompiler.sha256(artifact.content()).equals(artifact.contentChecksum())) {
                    throw ModelRunPlanContract.invalid("固定加工文件校验失败");
                }
                if (ManagedDbtDependencyProxy.isOwnedPath(artifact.path())) {
                    var target = ManagedDbtDependencyProxy.target(artifact.path(), artifact.content());
                    if (target == null) throw ModelRunPlanContract.invalid("固定的上游引用文件无效");
                    String actual = roots.get(target.selector());
                    if (target.selector().equals(node) || actual != null && !actual.equals(target.dbtUniqueId())) {
                        throw ModelRunPlanContract.invalid("固定的上游引用与任务模型标识不一致");
                    }
                    reads.add(target.selector());
                } else {
                    ModelingSqlReadSetGuard.resolveStaticSelect(artifact.content(), name -> {
                        if (roots.containsKey(name) || odsRefs.contains(name) || !nodes.containsKey(name)) reads.add(name);
                        else collect(name, active, seen, reads, sources);
                        return "dts_fixed_model";
                    }, (source, table) -> {
                        sources.add((source + "." + table).toLowerCase(java.util.Locale.ROOT));
                        return "dts_fixed_source";
                    }, macros);
                }
            }
            active.remove(node);
        }
    }
}
