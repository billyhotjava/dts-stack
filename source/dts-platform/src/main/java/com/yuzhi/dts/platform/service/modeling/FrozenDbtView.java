package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.InputSnapshot;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Business views read by the deployed outputs. The bundle digest also covers the pin and consumer list. */
public record FrozenDbtView(Pin pin, List<UUID> consumers, List<CandidateArtifact> files, Inputs inputs) {
    public static final String DIRECTORY = "models/.dts-input-views/";
    private static final String MANIFEST = ".dts-input-views.json";
    private static final ObjectMapper JSON = new ObjectMapper();

    public record Inputs(String mode, String inputsJson, String sourceRefsJson) {}

    public FrozenDbtView(Pin pin, List<UUID> consumers, List<CandidateArtifact> files) {
        this(pin, consumers, files, null);
    }

    static FrozenDbtView from(Pin pin, Collection<UUID> consumers, CandidateArtifactEntry view) {
        return from(pin, consumers, view, null);
    }

    static FrozenDbtView from(Pin pin, Collection<UUID> consumers, CandidateArtifactEntry view, Inputs inputs) {
        String selector = ModelRunSelection.selector(pin.dbtUniqueId());
        var files = new ArrayList<CandidateArtifact>();
        boolean found = false;
        for (var file : view.artifacts()) {
            boolean source = ImportedDbtSourceDefinitions.isImportedSource(file.path());
            if (!source && (!file.path().endsWith(".sql") || file.path().startsWith("tests/"))) continue;
            if (!file.contentChecksum().equals(ModelRunPlanSqlCompiler.sha256(file.content()))) {
                throw invalid("固定视图加工文件校验失败：" + file.path());
            }
            if (source) {
                var definition = ImportedDbtSourceDefinitions.parse(file.content());
                if (!file.path().equals(ImportedDbtSourceDefinitions.path(definition))) throw invalid("固定视图的来源声明路径不匹配");
                files.add(file);
            } else if ("MODEL".equals(file.nodeKind()) && file.path().endsWith("/" + selector + ".sql")) {
                if (found || !"view".equalsIgnoreCase(file.materialization())) throw invalid("固定视图的节点声明冲突：" + selector);
                found = true;
                String sql = "{{ config(materialized='ephemeral') }}\n" + ModelingSqlReadSetGuard.withoutConfig(file.content());
                files.add(new CandidateArtifact(path(pin.dbtUniqueId()), ModelRunPlanSqlCompiler.sha256(sql), sql,
                    "EPHEMERAL", "ephemeral"));
            } else if (file.path().startsWith("macros/") || "STG".equals(file.nodeKind()) || "EPHEMERAL".equals(file.nodeKind())) {
                files.add(file);
            }
        }
        if (!found) throw invalid("缺少固定视图的加工文件：" + selector);
        return new FrozenDbtView(pin, consumers.stream().sorted().toList(), List.copyOf(files), inputs);
    }

    public static String path(String uniqueId) {
        return DIRECTORY + uniqueId.replace('.', '/') + ".sql";
    }

    private record FileRef(String path, String checksum, String nodeKind, String materialization,
        Map<String, Object> settings, String storedPath, int length) {}
    private record ViewRef(Pin pin, List<UUID> consumers, List<FileRef> files, Inputs inputs) {}

    public static void write(Path project, List<FrozenDbtView> views) throws IOException {
        if (views.isEmpty()) return;
        var manifest = new ArrayList<ViewRef>();
        var stored = new LinkedHashMap<CandidateArtifact, FileRef>();
        for (var view : views) {
            var files = new ArrayList<FileRef>();
            for (var file : view.files()) {
                var ref = stored.get(file);
                if (ref == null) {
                    // Deployment rendering can prefix dbt config. Keep the exact authoring SQL for replay.
                    String storedPath = file.path();
                    Path rendered = project.resolve(storedPath);
                    if (!Files.isRegularFile(rendered) || !Files.readString(rendered).endsWith(file.content())) {
                        // Canonical dependency proxies can be replaced, or a package macro supplied by the platform.
                        storedPath = ".dts-input-view-sources/" + file.contentChecksum();
                        Path raw = project.resolve(storedPath);
                        Files.createDirectories(raw.getParent());
                        Files.writeString(raw, file.content());
                    }
                    ref = new FileRef(file.path(), file.contentChecksum(), file.nodeKind(), file.materialization(),
                        file.executionSettings(), storedPath, file.content().length());
                    stored.put(file, ref);
                }
                files.add(ref);
            }
            manifest.add(new ViewRef(view.pin(), view.consumers(), files, view.inputs()));
        }
        JSON.writeValue(project.resolve(MANIFEST).toFile(), manifest);
    }

    static List<FrozenDbtView> read(Path verifiedProject) {
        Path file = verifiedProject.resolve(MANIFEST);
        if (Files.notExists(file)) return List.of();
        try {
            var manifest = JSON.readValue(file.toFile(), new TypeReference<List<ViewRef>>() {});
            var views = new ArrayList<FrozenDbtView>();
            var restored = new LinkedHashMap<FileRef, CandidateArtifact>();
            for (var view : manifest) {
                var artifacts = new ArrayList<CandidateArtifact>();
                for (var ref : view.files()) {
                    var artifact = restored.get(ref);
                    if (artifact == null) {
                        Path path = verifiedProject.resolve(ref.storedPath()).normalize();
                        if (!path.startsWith(verifiedProject)) throw invalid("固定视图文件路径无效");
                        String rendered = Files.readString(path);
                        if (ref.length() < 0 || ref.length() > rendered.length()) throw invalid("固定视图文件长度无效");
                        String sql = rendered.substring(rendered.length() - ref.length());
                        if (!ModelRunPlanSqlCompiler.sha256(sql).equals(ref.checksum())) throw invalid("固定视图加工文件校验失败：" + ref.path());
                        artifact = new CandidateArtifact(ref.path(), ref.checksum(), sql, ref.nodeKind(), ref.materialization(), ref.settings());
                        restored.put(ref, artifact);
                    }
                    artifacts.add(artifact);
                }
                views.add(new FrozenDbtView(view.pin(), view.consumers(), List.copyOf(artifacts), view.inputs()));
            }
            return List.copyOf(views);
        } catch (IOException failure) {
            var error = invalid("无法读取任务中固定的视图定义，请重新部署加工任务");
            error.initCause(failure);
            throw error;
        }
    }

    static List<InputSnapshot> inputSnapshots(String tenant, UUID plan, List<CandidateArtifactEntry> entries, List<FrozenDbtView> views) {
        var used = new TaskViewDependencies(views).inputs(entries.stream().map(CandidateArtifactEntry::modelSpecId).toList());
        return views.stream().filter(view -> view.inputs() != null && used.contains(view.pin())).map(view -> {
            var pin = view.pin();
            var inputs = view.inputs();
            return new InputSnapshot(tenant, plan, pin.modelSpecId(), pin.modelRevision(), pin.modelChecksum(), inputs.mode(),
                inputs.inputsJson(), inputs.sourceRefsJson(), pin.implementationRevision(), pin.implementationChecksum(), pin.dbtUniqueId());
        }).toList();
    }

    public static List<CandidateArtifactEntry> attach(List<CandidateArtifactEntry> roots, List<FrozenDbtView> views) {
        if (views.isEmpty()) return roots;
        Map<String, Pin> selectors = new LinkedHashMap<>();
        Map<UUID, List<FrozenDbtView>> dependencies = new LinkedHashMap<>();
        for (var view : views) {
            if (selectors.putIfAbsent(ModelRunSelection.selector(view.pin().dbtUniqueId()), view.pin()) != null) {
                throw invalid("固定视图的 dbt 节点名称冲突");
            }
            for (UUID consumer : view.consumers()) {
                dependencies.computeIfAbsent(consumer, ignored -> new ArrayList<>()).add(view);
            }
        }
        return roots.stream().map(root -> {
            if (selectors.containsKey(ModelRunSelection.selector(root))) throw invalid("视图与输出模型的 dbt 节点名称冲突");
            if (!dependencies.containsKey(root.modelSpecId())) return root;
            Map<String, CandidateArtifact> additional = new LinkedHashMap<>();
            var visitedViews = new HashSet<UUID>();
            collect(root.modelSpecId(), dependencies, new HashSet<>(), visitedViews, additional);
            for (var existing : root.artifacts()) {
                var duplicate = additional.remove(existing.path());
                if (duplicate != null && !duplicate.equals(existing)) throw invalid("视图文件与任务文件冲突：" + existing.path());
            }
            var files = new ArrayList<>(root.artifacts());
            files.addAll(additional.values());
            // Rewrite only canonical proxies for exact views captured for this consumer.
            for (int i = 0; i < files.size(); i++) {
                var proxy = files.get(i);
                var target = ManagedDbtDependencyProxy.target(proxy.path(), proxy.content());
                if (target == null) continue;
                Pin pinned = selectors.get(target.selector());
                if (pinned == null) continue;
                if (!pinned.dbtUniqueId().equals(target.dbtUniqueId())) throw invalid("视图引用与固定版本的工程标识不一致");
                if (!visitedViews.contains(pinned.modelSpecId())) continue;
                if (!proxy.contentChecksum().equals(ModelRunPlanSqlCompiler.sha256(proxy.content()))) {
                    throw invalid("视图引用文件校验失败：" + proxy.path());
                }
                String sql = target.boundSql(proxy.content());
                String alias = proxy.path().substring(proxy.path().lastIndexOf('/') + 1);
                files.set(i, new CandidateArtifact(DIRECTORY + "proxies/" + alias,
                    ModelRunPlanSqlCompiler.sha256(sql), sql, "EPHEMERAL", "ephemeral"));
            }
            return new CandidateArtifactEntry(root.modelSpecId(), root.modelRevision(), root.modelChecksum(),
                root.implementationRevision(), root.implementationChecksum(), root.dbtUniqueId(), files, root.reviewedTable());
        }).toList();
    }

    private static void collect(UUID owner, Map<UUID, List<FrozenDbtView>> dependencies, Set<UUID> active,
        Set<UUID> visited, Map<String, CandidateArtifact> files) {
        if (!active.add(owner)) throw invalid("固定视图之间存在循环依赖");
        if (visited.add(owner)) {
            for (var view : dependencies.getOrDefault(owner, List.of())) {
                for (var file : view.files()) {
                    var previous = files.putIfAbsent(file.path(), file);
                    if (previous != null && !previous.equals(file)) throw invalid("固定视图文件冲突：" + file.path());
                }
                collect(view.pin().modelSpecId(), dependencies, active, visited, files);
            }
        }
        active.remove(owner);
    }

    private static ModelSpecException invalid(String message) {
        return new ModelSpecException("MODEL_DEPLOYMENT_VIEW_INVALID", message, ModelSpecException.Kind.CONFLICT);
    }
}
