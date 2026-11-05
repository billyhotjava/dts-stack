package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildScope;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildEntry;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Deterministic artifact projection; contains no dispatch or external side effects. */
final class ModelMaterializationArtifactProjection {
    private ModelMaterializationArtifactProjection() {}
    static List<CandidateArtifactEntry> toArtifacts(
        CandidateBuildScope scope,
        List<ModelMaterializationBuildRepository.BuildArtifact> pinnedDependencies,
        List<PinnedSourceDefinition> pinnedSources
    ) {
        List<ModelMaterializationBuildRepository.BuildArtifact> dependencies =
            pinnedDependencies == null ? List.of() : List.copyOf(pinnedDependencies);
        String sourceYaml = PinnedDbtSourceArtifacts.renderPinnedSources(pinnedSources);
        List<CandidateArtifactEntry> entries = new ArrayList<>();
        for (int index = 0; index < scope.entries().size(); index++) {
            CandidateBuildEntry entry = scope.entries().get(index);
            List<CandidateArtifact> artifacts = new ArrayList<>();
            entry.artifacts().forEach(artifact -> artifacts.add(
                new CandidateArtifact(
                    artifact.path(),
                    artifact.contentChecksum(),
                    artifact.content(),
                    artifact.nodeKind(),
                    artifact.materialization(),
                    artifact.executionSettings()
                )
            ));
            if (index == 0) {
                dependencies.forEach(artifact -> artifacts.add(
                    new CandidateArtifact(
                        artifact.path(),
                        artifact.contentChecksum(),
                        artifact.content(),
                        artifact.nodeKind(),
                        artifact.materialization(),
                        artifact.executionSettings()
                    )
                ));
                if (sourceYaml != null) {
                    artifacts.add(new CandidateArtifact(
                        "models/_dts_pinned_sources.yml",
                        sha256(sourceYaml),
                        sourceYaml
                    ));
                }
            }
            entries.add(
                new CandidateArtifactEntry(
                    entry.modelSpecId(),
                    entry.modelRevision(),
                    entry.modelChecksum(),
                    entry.implementationRevision(),
                    entry.implementationChecksum(),
                    entry.dbtUniqueId(),
                    List.copyOf(artifacts)
                )
            );
        }
        return List.copyOf(entries);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }


}
