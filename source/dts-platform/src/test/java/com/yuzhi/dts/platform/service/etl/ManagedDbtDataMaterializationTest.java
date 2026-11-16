package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedProjectException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ManagedDbtDataMaterializationTest {

    @TempDir
    Path workspace;

    private DbtScopedProjectService projects;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(workspace.resolve("dbt_project.yml"),
            "name: dts_test\nversion: 1.0.0\nconfig-version: 2\nprofile: dts_test\nmodel-paths: [models]\nmacro-paths: [macros]\n");
        Files.createDirectories(workspace.resolve("models"));
        Files.createDirectories(workspace.resolve("macros"));
        DbtConfigService config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        projects = new DbtScopedProjectService(config, new DbtProperties());
    }

    @Test
    void plannedBundleKeepsOnePinnedPlatformMacroAndTheApprovedBusinessMacro() throws Exception {
        var managed = ManagedDbtDataMaterialization.artifact();
        Files.writeString(workspace.resolve(managed.path()), managed.content());
        // A separate business project is not another macro path of the root project.
        Path business = Files.createDirectories(workspace.resolve("dbt_model/macros"));
        Files.writeString(business.resolve("dts_data_run.sql"), "{% macro site_only() %}1{% endmacro %}");
        var original = entry(List.of());
        var base = projects.prepareCandidate(List.of(original));
        var clean = artifact("macros/finance_clean.sql", "{% macro finance_clean(value) %}trim({{ value }}){% endmacro %}");

        var planned = projects.preparePlannedRun(base, List.of(entry(List.of(managed, clean))));
        var replay = projects.preparePlannedRun(base, List.of(entry(List.of(managed, clean))));

        Path prepared = Path.of(planned.projectDir());
        assertThat(Files.readString(prepared.resolve(managed.path()))).isEqualTo(managed.content());
        assertThat(Files.readString(prepared.resolve(clean.path()))).isEqualTo(clean.content());
        assertThat(prepared.resolve("macros/_dts_managed_data_run.sql")).doesNotExist();
        assertThat(prepared.resolve("dbt_model/macros/dts_data_run.sql")).doesNotExist();
        assertThat(planned.bundleChecksum()).isEqualTo(replay.bundleChecksum());
        assertThat(sha256(Files.readString(prepared.resolve(managed.path())))).isEqualTo(managed.contentChecksum());
        assertThat(Files.readString(business.resolve("dts_data_run.sql"))).contains("site_only");
    }

    @ParameterizedTest
    @ValueSource(strings = {"macros/dts_data_run.sql", "macros/finance/custom.sql"})
    void rejectsBusinessReplacementByPathOrMaterializationName(String path) throws Exception {
        CandidateArtifact replacement = artifact(path,
            "{% materialization dts_data_run, adapter='postgres' %}select 1{% endmaterialization %}");

        assertConflict(() -> projects.prepareCandidate(List.of(entry(List.of(replacement)))));
    }

    @Test
    void rejectsBusinessReplacementOfThePlatformHelper() throws Exception {
        var replacement = artifact("macros/finance/helper.sql", "{% macro dts_data_run_abort(code) %}1{% endmacro %}");

        assertConflict(() -> projects.prepareCandidate(List.of(entry(List.of(replacement)))));
    }

    @Test
    void frozenRuntimeWithDifferentPlatformMacroRequiresRedeployment() throws Exception {
        var managed = ManagedDbtDataMaterialization.artifact();
        String oldRuntime = managed.content() + "\n-- another reviewed runtime revision\n";
        Files.writeString(workspace.resolve(managed.path()), oldRuntime);
        var base = projects.prepareCandidate(List.of(entry(List.of())));

        assertConflict(() -> projects.preparePlannedRun(base, List.of(entry(List.of(managed)))));
        assertThat(Files.readString(Path.of(base.projectDir()).resolve(managed.path()))).isEqualTo(oldRuntime);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{% materialization dts_data_run, adapter='postgres' %}{% endmaterialization %}",
        "{% macro dts_data_run_abort(code) %}1{% endmacro %}"
    })
    void rejectsConflictingBusinessDefinitionsAlreadyInTheWorkspace(String content) throws Exception {
        Files.writeString(workspace.resolve("macros/site_override.sql"), content);

        assertConflict(() -> projects.prepareCandidate(List.of(entry(List.of()))));
    }

    private static CandidateArtifactEntry entry(List<CandidateArtifact> extra) throws Exception {
        List<CandidateArtifact> artifacts = new ArrayList<>();
        artifacts.add(artifact("models/model_one.sql", "select 1 as id\n"));
        artifacts.addAll(extra);
        return new CandidateArtifactEntry(UUID.fromString("30000000-0000-0000-0000-000000000001"),
            1, "a".repeat(64), 1, "b".repeat(64), "model.dts_test.model_one", List.copyOf(artifacts));
    }

    private static CandidateArtifact artifact(String path, String content) throws Exception {
        return new CandidateArtifact(path, sha256(content), content, null, null);
    }

    private static String sha256(String content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
    }

    private static void assertConflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ScopedProjectException.class,
            failure -> assertThat(failure.code()).isEqualTo("MATERIALIZATION_NODE_CONFLICT"));
    }
}
