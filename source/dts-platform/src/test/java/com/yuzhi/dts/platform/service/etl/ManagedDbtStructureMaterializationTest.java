package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedProjectException;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ReviewedDownstreamTable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ManagedDbtStructureMaterializationTest {

    @TempDir
    Path workspace;

    private DbtScopedProjectService projects;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(
            workspace.resolve("dbt_project.yml"),
            "name: dts_test\nversion: 1.0.0\nconfig-version: 2\nprofile: dts_test\nmodel-paths: [models]\nmacro-paths: [macros]\n"
        );
        Files.createDirectories(workspace.resolve("models"));
        Files.createDirectories(workspace.resolve("macros"));
        DbtConfigService config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        projects = new DbtScopedProjectService(config, new DbtProperties());
    }

    @Test
    void structureBuildWritesAllPinnedJarStructureMacrosIncludingRecreateMaterialization() throws Exception {
        Files.writeString(
            workspace.resolve(ManagedDbtStructureMaterialization.STRUCTURE_CREATE_PATH),
            ManagedDbtStructureMaterialization.structureCreate().content()
        );
        ReviewedDownstreamTable pin = new ReviewedDownstreamTable(
            UUID.randomUUID(),
            "warehouse",
            "public",
            "biz_dwd_budget",
            101L,
            "abcdef",
            "reviewed",
            "RECREATE",
            List.of("public.biz_dws_budget_view")
        );
        CandidateArtifactEntry entry = entry(
            artifact("models/dwd/biz_dwd_budget.sql", "select 1 as id\n", "MODEL", "table")
        ).withReviewedTable(pin);

        var prepared = projects.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);

        Path bundle = Path.of(prepared.projectDir());
        for (CandidateArtifact expected : ManagedDbtStructureMaterialization.structureBuildArtifacts()) {
            assertThat(Files.readString(bundle.resolve(expected.path()))).isEqualTo(expected.content());
        }
        assertThat(Files.readString(bundle.resolve(ManagedDbtStructureMaterialization.STRUCTURE_CREATE_PATH)))
            .contains("{% materialization dts_structure_recreate, adapter='postgres' %}");
    }

    @Test
    void rejectsStaleWorkspaceStructureCreateMacroMissingRecreateMaterialization() throws Exception {
        // Simulates a deployment where dts-platform was updated without syncing services/dts-dbt/macros/dts_structure_create.sql.
        Files.writeString(
            workspace.resolve(ManagedDbtStructureMaterialization.STRUCTURE_CREATE_PATH),
            "{% materialization dts_structure_table, adapter='postgres' %}{% endmaterialization %}\n" +
            "{% materialization dts_structure_view, adapter='postgres' %}{% endmaterialization %}\n"
        );

        assertThatThrownBy(() -> projects.prepareCandidate(
            List.of(entry(artifact("models/dwd/biz_dwd_budget.sql", "select 1 as id\n", "MODEL", "table"))),
            CandidateOrigin.STRUCTURE_BUILD
        )).isInstanceOfSatisfying(ScopedProjectException.class,
            failure -> assertThat(failure.code()).isEqualTo("MATERIALIZATION_STRUCTURE_MACRO_STALE"));
    }

    @Test
    void rejectsStaleWorkspaceSchemaOnlyOrEmptyRefMacroDuringStructureBuild() throws Exception {
        ManagedDbtStructureMaterialization.installToWorkspace(workspace);
        Files.writeString(
            workspace.resolve(ManagedDbtStructureMaterialization.SCHEMA_ONLY_PATH),
            ManagedDbtStructureMaterialization.schemaOnly().content() + "\n-- outdated revision\n"
        );

        assertThatThrownBy(() -> projects.prepareCandidate(
            List.of(entry(artifact("models/dwd/biz_dwd_budget.sql", "select 1 as id\n", "MODEL", "table"))),
            CandidateOrigin.STRUCTURE_BUILD
        )).isInstanceOfSatisfying(ScopedProjectException.class,
            failure -> assertThat(failure.code()).isEqualTo("MATERIALIZATION_STRUCTURE_MACRO_STALE"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{% materialization dts_structure_recreate, adapter='postgres' %}{% endmaterialization %}",
        "{% materialization dts_structure_table, adapter='postgres' %}{% endmaterialization %}",
        "{% materialization dts_schema_only, adapter='postgres' %}{% endmaterialization %}",
        "{% macro dts_structure_require_config() %}{% endmacro %}",
        "{% macro dts_create_declared_table(rel, cols, keys) %}{% endmacro %}"
    })
    void rejectsCandidateBusinessMacroRedefiningManagedStructureContracts(String macroContent) throws Exception {
        CandidateArtifact model = artifact("models/dwd/biz_dwd_budget.sql", "select 1 as id\n", "MODEL", "table");
        CandidateArtifact hijacker = artifact("macros/custom_override.sql", macroContent, null, null);

        assertThatThrownBy(() -> projects.prepareCandidate(
            List.of(new CandidateArtifactEntry(
                UUID.fromString("30000000-0000-0000-0000-000000000001"),
                1,
                "a".repeat(64),
                1,
                "b".repeat(64),
                "model.dts_test.biz_dwd_budget",
                List.of(model, hijacker)
            ))
        )).isInstanceOfSatisfying(ScopedProjectException.class,
            failure -> assertThat(failure.code()).isEqualTo("MATERIALIZATION_NODE_CONFLICT"));
    }

    private static CandidateArtifactEntry entry(CandidateArtifact model) {
        return new CandidateArtifactEntry(
            UUID.fromString("30000000-0000-0000-0000-000000000001"),
            1,
            "a".repeat(64),
            1,
            "b".repeat(64),
            "model.dts_test.biz_dwd_budget",
            List.of(model)
        );
    }

    private static CandidateArtifact artifact(String path, String content, String kind, String materialization) throws Exception {
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        return new CandidateArtifact(path, checksum, content, kind, materialization);
    }
}
