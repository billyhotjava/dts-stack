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

    public static List<PlanningViewMember> read(Path project) {
        Path file = project.resolve(FILE);
        if (Files.notExists(file)) return List.of();
        try {
            return JSON.readValue(file.toFile(), new TypeReference<List<PlanningViewMember>>() {});
        } catch (IOException failure) {
            throw new IllegalStateException("无法读取加工任务的视图清单", failure);
        }
    }
}
