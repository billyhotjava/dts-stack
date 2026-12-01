package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** A verified database view included in the default task, even when no output table reads it. */
public record PlanningViewMember(UUID modelSpecId, String name, String targetIdentifier, int modelRevision,
    String modelChecksum, int implementationRevision, String implementationChecksum, String artifactChecksum) {
    private static final String FILE = ".dts-planning-views.json";
    private static final ObjectMapper JSON = new ObjectMapper();

    public static void write(Path project, List<PlanningViewMember> views) throws IOException {
        if (!views.isEmpty()) JSON.writeValue(project.resolve(FILE).toFile(), views);
    }

    /**
     * When a task follows new builds it keeps listing the views it listed, at their current verified build. A view that
     * was deleted or lost its verified build drops out; adding newly built views is left to syncing the default task.
     */
    static List<PlanningViewMember> current(List<PlanningViewMember> listed,
        List<com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding> verified) {
        var builds = new java.util.HashMap<UUID, com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding>();
        verified.forEach(build -> builds.put(build.modelSpecId(), build));
        return listed.stream().filter(view -> builds.containsKey(view.modelSpecId())).map(view -> {
            var build = builds.get(view.modelSpecId());
            return new PlanningViewMember(view.modelSpecId(), view.name(), build.targetIdentifier(), build.modelRevision(),
                build.modelChecksum(), build.implementationRevision(), build.implementationChecksum(), build.artifactChecksum());
        }).toList();
    }

    private static boolean invalidChecksum(String value) {
        return value == null || value.isBlank() || value.length() > 64;
    }

    public static List<PlanningViewMember> read(Path project) {
        Path file = project.resolve(FILE);
        if (Files.notExists(file)) return List.of();
        try {
            var views = JSON.readValue(file.toFile(), new TypeReference<List<PlanningViewMember>>() {});
            var ids = new java.util.HashSet<UUID>();
            if (views == null || views.stream().anyMatch(view -> view == null || view.modelSpecId == null || !ids.add(view.modelSpecId)
                || view.name == null || view.targetIdentifier == null || view.modelRevision < 1 || view.implementationRevision < 1
                || invalidChecksum(view.modelChecksum) || invalidChecksum(view.implementationChecksum) || invalidChecksum(view.artifactChecksum))) {
                throw new IllegalStateException("加工任务的视图清单存在无效或重复的成员");
            }
            return views;
        } catch (IOException failure) {
            throw new IllegalStateException("无法读取加工任务的视图清单", failure);
        }
    }
}
