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
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlatformDbtMacrosTest {

    @TempDir
    Path workspace;

    private DbtScopedProjectService projects;

    /** How packages before the dedicated directory carried a public platform macro: their own older copy. */
    private static final CandidateArtifact OLD_PACKAGE_COPY = oldPackageCopy();

    private static CandidateArtifact oldPackageCopy() {
        try {
            return artifact("macros/nullif_placeholder.sql", "{% macro nullif_placeholder(expr) %}nullif({{ expr }}, ''){% endmacro %}\n");
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(workspace.resolve("dbt_project.yml"),
            "name: dts_test\nversion: 1.0.0\nconfig-version: 2\nprofile: dts_test\nmodel-paths: [models]\nmacro-paths: [macros]\n");
        Files.createDirectories(workspace.resolve("models"));
        Files.createDirectories(workspace.resolve("macros"));
        PlatformDbtMacrosFixture.install(workspace);
        DbtConfigService config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        projects = new DbtScopedProjectService(config, new DbtProperties());
    }

    @Test
    void repositoryDirectoryMatchesThisPlatformExactly() {
        assertThat(PlatformDbtMacros.problems(workspace)).isEmpty();
        assertThat(projects.workspacePlatformMacroProblems()).isEmpty();
    }

    @Test
    void deliveredHelperMacrosKeepTheirReviewedBehaviour() throws Exception {
        assertThat(PlatformDbtMacrosFixture.content("parse_date_safe.sql")).contains("\\d{1,2}").contains("make_date(");
        assertThat(PlatformDbtMacrosFixture.content("dts_unique_combination.sql"))
            .contains("{% test dts_unique_combination(model, combination_of_columns) %}")
            .contains("group by")
            .contains("having count(*) > 1")
            .doesNotContain("concat(", "||");
    }

    @Test
    void structureBuildUsesTheWorkspacePlatformMacrosIncludingRecreate() throws Exception {
        ReviewedDownstreamTable pin = new ReviewedDownstreamTable(UUID.randomUUID(), "warehouse", "public",
            "biz_dwd_budget", 101L, "abcdef", "reviewed", "RECREATE", List.of("public.biz_dws_budget_view"));
        CandidateArtifactEntry entry = entry(List.of()).withReviewedTable(pin);

        var prepared = projects.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);

        Path bundle = Path.of(prepared.projectDir());
        for (String name : PlatformDbtMacros.FILES) {
            assertThat(Files.readString(bundle.resolve(PlatformDbtMacros.DIRECTORY).resolve(name)))
                .isEqualTo(PlatformDbtMacrosFixture.content(name));
        }
        assertThat(Files.readString(bundle.resolve(PlatformDbtMacros.DIRECTORY).resolve("dts_structure_create.sql")))
            .contains("{% materialization dts_structure_recreate, adapter='postgres' %}");
    }

    /** 2026-11-22 on 84.99: a new platform image ran against macros copied before dts_structure_recreate existed. */
    @Test
    void workspaceStillOnTheFlatLayoutIsRejectedBeforeDbtRuns() throws Exception {
        deleteRecursively(workspace.resolve(PlatformDbtMacros.DIRECTORY));
        Files.writeString(workspace.resolve("macros/dts_structure_create.sql"),
            "{% materialization dts_structure_table, adapter='postgres' %}{% endmaterialization %}\n");

        assertCode(() -> projects.prepareCandidate(List.of(entry(List.of())), CandidateOrigin.STRUCTURE_BUILD),
            "MATERIALIZATION_PLATFORM_MACROS_STALE", "macros/dts_platform");
    }

    @Test
    void contractFromAnotherPlatformVersionIsRejected() throws Exception {
        Files.writeString(workspace.resolve(PlatformDbtMacros.DIRECTORY).resolve("dts_platform_contract.sql"),
            "{% macro dts_platform_contract() %}{{ return(" + (PlatformDbtMacros.CONTRACT + 1) + ") }}{% endmacro %}\n");

        assertCode(() -> projects.prepareCandidate(List.of(entry(List.of()))),
            "MATERIALIZATION_PLATFORM_MACROS_STALE", "本平台需要 " + PlatformDbtMacros.CONTRACT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"macros/parse_date_safe.sql", "macros/dts_platform/left_over.sql"})
    void leftoverPlatformFilesThatDbtWouldLoadTwiceAreRejected(String path) throws Exception {
        Files.writeString(workspace.resolve(path), "{% macro left_over() %}1{% endmacro %}\n");

        assertCode(() -> projects.prepareCandidate(List.of(entry(List.of()))),
            "MATERIALIZATION_PLATFORM_MACROS_STALE", path);
    }

    @Test
    void missingPlatformFileIsRejected() throws Exception {
        Files.delete(workspace.resolve(PlatformDbtMacros.DIRECTORY).resolve("dts_data_run.sql"));

        assertCode(() -> projects.prepareCandidate(List.of(entry(List.of()))),
            "MATERIALIZATION_PLATFORM_MACROS_STALE", "dts_data_run.sql");
    }

    @Test
    void plannedRunKeepsTheDeployedPlatformMacrosAndTheApprovedBusinessMacro() throws Exception {
        var base = projects.prepareCandidate(List.of(entry(List.of())));
        var clean = artifact("macros/finance_clean.sql", "{% macro finance_clean(value) %}trim({{ value }}){% endmacro %}");

        var planned = projects.preparePlannedRun(base, List.of(entry(List.of(clean))));
        var replay = projects.preparePlannedRun(base, List.of(entry(List.of(clean))));

        Path prepared = Path.of(planned.projectDir());
        assertThat(Files.readString(prepared.resolve(PlatformDbtMacros.DIRECTORY).resolve("dts_data_run.sql")))
            .isEqualTo(PlatformDbtMacrosFixture.content("dts_data_run.sql"));
        assertThat(Files.readString(prepared.resolve(clean.path()))).isEqualTo(clean.content());
        assertThat(prepared.resolve("macros/dts_data_run.sql")).doesNotExist();
        assertThat(planned.bundleChecksum()).isEqualTo(replay.bundleChecksum());
    }

    @Test
    void deployedBundleFromOlderPlatformMacrosIsRegeneratedWithOnlyThoseFilesChanged() throws Exception {
        Files.writeString(workspace.resolve("macros/site_helper.sql"), "{% macro site_helper() %}1{% endmacro %}\n");
        var current = projects.prepareDeployment(List.of(entry(List.of(OLD_PACKAGE_COPY))));
        // The same task as an older platform froze it: flat platform copies (the package's own copy of
        // nullif_placeholder overlaid there), no macros/dts_platform.
        String legacy = writeLegacyBundle(Path.of(current.projectDir()));
        assertThat(projects.deploymentBundleNeedsPlatformMacros(legacy)).isTrue();
        assertCode(() -> projects.prepareCandidate(List.of(entry(List.of())), CandidateOrigin.BATCH_WORKBENCH, legacy),
            "MATERIALIZATION_DEPLOYMENT_PLATFORM_MACROS_STALE", "重新生成部署包");

        String refreshed = projects.refreshDeploymentPlatformMacros(legacy);

        assertThat(refreshed).isEqualTo(current.bundleChecksum());
        assertThat(projects.deploymentBundleNeedsPlatformMacros(refreshed)).isFalse();
        Path bundle = projects.verifyCandidateProject(refreshed);
        assertThat(bundle.resolve("macros/dts_data_run.sql")).doesNotExist();
        assertThat(bundle.resolve(OLD_PACKAGE_COPY.path())).doesNotExist();
        assertThat(Files.readString(bundle.resolve("macros/site_helper.sql"))).contains("site_helper");
        assertThat(Files.readString(projects.verifyCandidateProject(legacy).resolve("macros/dts_data_run.sql")))
            .isEqualTo("-- old platform macro\n");
        assertThat(projects.prepareCandidate(List.of(entry(List.of())), CandidateOrigin.BATCH_WORKBENCH, refreshed)
            .bundleChecksum()).isNotBlank();
    }

    @Test
    void sameContractMacroChangeRefreshesOnlyTheManagedFilesAndLeavesThePreviousBundleUsable() throws Exception {
        Path businessMacro = Path.of("macros/site_helper.sql");
        Path platformMacro = Path.of(PlatformDbtMacros.DIRECTORY, "dts_data_run.sql");
        String oldBusiness = "{% macro site_helper() %}1{% endmacro %}\n";
        Files.writeString(workspace.resolve(businessMacro), oldBusiness);
        var root = entry(List.of());
        var deployed = projects.prepareDeployment(List.of(root));
        Path frozen = projects.verifyCandidateProject(deployed.bundleChecksum());
        String oldPlatform = Files.readString(frozen.resolve(platformMacro));

        Files.writeString(workspace.resolve(businessMacro), "{% macro site_helper() %}2{% endmacro %}\n");
        assertThat(projects.deploymentBundleNeedsPlatformMacros(deployed.bundleChecksum())).isFalse();
        String newPlatform = oldPlatform + "\n-- updated managed data run\n";
        Files.writeString(workspace.resolve(platformMacro), newPlatform);

        assertThat(PlatformDbtMacros.problems(frozen)).isEmpty();
        assertThat(PlatformDbtMacros.problems(workspace)).isEmpty();
        assertThat(projects.deploymentBundleNeedsPlatformMacros(deployed.bundleChecksum())).isTrue();
        String refreshed = projects.refreshDeploymentPlatformMacros(deployed.bundleChecksum());
        assertThat(refreshed).isNotEqualTo(deployed.bundleChecksum());
        Path current = projects.verifyCandidateProject(refreshed);
        assertThat(Files.readString(current.resolve(platformMacro))).isEqualTo(newPlatform);
        assertThat(Files.readString(current.resolve(businessMacro))).isEqualTo(oldBusiness);
        for (var artifact : root.artifacts()) {
            assertThat(Files.mismatch(frozen.resolve(artifact.path()), current.resolve(artifact.path()))).isEqualTo(-1);
        }
        assertThat(projects.deploymentBundleNeedsPlatformMacros(refreshed)).isFalse();
        var replay = projects.preparePlannedRun(deployed, List.of(root));
        assertThat(Files.readString(Path.of(replay.projectDir()).resolve(platformMacro))).isEqualTo(oldPlatform);
    }

    @Test
    void olderPackageCopiesOfPublicPlatformMacrosGiveWayToThePlatformCopy() throws Exception {
        var deployed = projects.prepareDeployment(List.of(entry(List.of(OLD_PACKAGE_COPY))));
        var planned = projects.preparePlannedRun(deployed, List.of(entry(List.of(OLD_PACKAGE_COPY))));

        for (Path project : List.of(Path.of(deployed.projectDir()), Path.of(planned.projectDir()))) {
            assertThat(project.resolve(OLD_PACKAGE_COPY.path())).doesNotExist();
            assertThat(Files.readString(project.resolve(PlatformDbtMacros.DIRECTORY).resolve("nullif_placeholder.sql")))
                .isEqualTo(PlatformDbtMacrosFixture.content("nullif_placeholder.sql"));
        }
        var widened = artifact(OLD_PACKAGE_COPY.path(), OLD_PACKAGE_COPY.content() + "{% macro finance_extra() %}1{% endmacro %}\n");
        assertCode(() -> projects.prepareCandidate(List.of(entry(List.of(widened)))), "MATERIALIZATION_NODE_CONFLICT",
            "finance_extra");
    }

    /** Writes a bundle the way releases before macros/dts_platform left it, under its content checksum. */
    private String writeLegacyBundle(Path current) throws Exception {
        java.util.TreeMap<String, byte[]> files = new java.util.TreeMap<>();
        try (var walk = Files.walk(current)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                String relative = current.relativize(file).toString().replace('\\', '/');
                if (relative.startsWith(PlatformDbtMacros.DIRECTORY + "/") || relative.endsWith(".dts-active")) continue;
                files.put(relative, Files.readAllBytes(file));
            }
        }
        files.put("macros/dts_data_run.sql", "-- old platform macro\n".getBytes(StandardCharsets.UTF_8));
        files.put(OLD_PACKAGE_COPY.path(), OLD_PACKAGE_COPY.content().getBytes(StandardCharsets.UTF_8));
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (var file : files.entrySet()) {
            digest.update(file.getKey().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(file.getValue());
            digest.update((byte) 0);
        }
        String checksum = HexFormat.of().formatHex(digest.digest());
        Path bundle = workspace.resolve(".dts-scoped-runs/candidate-" + checksum);
        for (var file : files.entrySet()) {
            Path target = bundle.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, file.getValue());
        }
        return checksum;
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{% materialization dts_data_run, adapter='postgres' %}{% endmaterialization %}",
        "{% materialization dts_structure_recreate, adapter='postgres' %}{% endmaterialization %}",
        "{% materialization dts_schema_only, adapter='postgres' %}{% endmaterialization %}",
        "{% macro dts_data_run_abort(code) %}1{% endmacro %}",
        "{% macro dts_create_declared_table(rel, cols, keys) %}{% endmacro %}",
        "{% macro parse_date_safe(expr) %}{{ expr }}{% endmacro %}"
    })
    void candidateBusinessMacrosCannotRedefinePlatformMacros(String content) throws Exception {
        var replacement = artifact("macros/finance/custom.sql", content);

        assertCode(() -> projects.prepareCandidate(List.of(entry(List.of(replacement)))), "MATERIALIZATION_NODE_CONFLICT", null);
    }

    @Test
    void candidateMacrosCannotBePlacedInThePlatformDirectory() throws Exception {
        var placed = artifact("macros/dts_platform/finance.sql", "{% macro finance_only() %}1{% endmacro %}");

        assertCode(() -> projects.prepareCandidate(List.of(entry(List.of(placed)))), "MATERIALIZATION_NODE_CONFLICT", null);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{% materialization dts_data_run, adapter='postgres' %}{% endmaterialization %}",
        "{% materialization dts_structure_table, adapter='postgres' %}{% endmaterialization %}",
        "{% macro dts_data_run_abort(code) %}1{% endmacro %}"
    })
    void workspaceBusinessMacrosCannotRedefinePlatformMaterializations(String content) throws Exception {
        Files.writeString(workspace.resolve("macros/site_override.sql"), content);

        assertCode(() -> projects.prepareCandidate(List.of(entry(List.of()))), "MATERIALIZATION_NODE_CONFLICT", null);
    }

    private static CandidateArtifactEntry entry(List<CandidateArtifact> extra) throws Exception {
        List<CandidateArtifact> artifacts = new ArrayList<>();
        artifacts.add(new CandidateArtifact("models/model_one.sql", sha256("select 1 as id\n"), "select 1 as id\n", "MODEL", "table"));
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

    private static void deleteRecursively(Path directory) throws Exception {
        try (var walk = Files.walk(directory)) {
            for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String code, String detail) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ScopedProjectException.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            if (detail != null) assertThat(failure.getMessage()).contains(detail);
        });
    }
}
