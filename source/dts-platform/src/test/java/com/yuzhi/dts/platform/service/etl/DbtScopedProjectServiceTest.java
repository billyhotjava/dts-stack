package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.io.TempDir;

class DbtScopedProjectServiceTest {

    @Test
    void runArtifactsHaveAnIdentityIndependentOfTheInputBundle() {
        UUID first = UUID.fromString("10000000-0000-4000-8000-000000000001");
        UUID second = UUID.fromString("10000000-0000-4000-8000-000000000002");
        assertThat(service.resolveRunArtifactDirectory(first)).isEqualTo(workspace.resolve(".dts-run-artifacts").resolve(first.toString()));
        assertThat(service.resolveRunArtifactDirectory(first)).isNotEqualTo(service.resolveRunArtifactDirectory(second));
    }

    @Test
    void runArtifactsCannotEscapeThroughASymbolicLink() throws Exception {
        Files.createSymbolicLink(workspace.resolve(".dts-run-artifacts"), workspace.resolve("models"));
        assertThatThrownBy(() -> service.resolveRunArtifactDirectory(UUID.randomUUID()))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class);
    }

    @Test
    void constructorDoesNotDependOnLegacyModelingSqlRepository() {
        assertThat(DbtScopedProjectService.class.getDeclaredConstructors())
            .flatExtracting(constructor -> Arrays.asList(constructor.getParameterTypes()))
            .extracting(Class::getSimpleName)
            .doesNotContain("ModelingSqlModelRepository");
    }

    @Test
    void legacyPrepareEntryPointIsNotExposed() {
        assertThat(DbtScopedProjectService.class.getDeclaredMethods())
            .noneMatch(method ->
                "prepare".equals(method.getName()) &&
                Arrays.equals(method.getParameterTypes(), new Class<?>[] { String.class })
            );
    }

    @TempDir
    Path workspace;

    private DbtScopedProjectService service;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(
            workspace.resolve("dbt_project.yml"),
            "name: dts_test\nversion: 1.0.0\nconfig-version: 2\nprofile: dts_test\nmodel-paths: [models]\n",
            StandardCharsets.UTF_8
        );
        Files.createDirectories(workspace.resolve("models/ods"));
        Files.writeString(
            workspace.resolve("models/ods/sources.yml"),
            "version: 2\nsources:\n  - name: ods\n    schema: ods\n    tables:\n      - name: finance_event\n",
            StandardCharsets.UTF_8
        );
        Files.createDirectories(workspace.resolve("models/dwd"));
        Files.writeString(
            workspace.resolve("models/dwd/upstream_finance.sql"),
            "select 1 as finance_id\n",
            StandardCharsets.UTF_8
        );
        Files.createDirectories(workspace.resolve("macros"));
        PlatformDbtMacrosFixture.install(workspace);
        Files.writeString(
            workspace.resolve("macros/dts_marker.sql"),
            "{% macro dts_marker() %}1{% endmacro %}\n",
            StandardCharsets.UTF_8
        );

        DbtConfigService config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        DbtProperties properties = new DbtProperties();
        service = new DbtScopedProjectService(config, properties);
    }

    @Test
    void preparesDeterministicCandidateOverlayWithWorkspaceDependencies() throws Exception {
        DbtScopedProjectService.CandidateArtifactEntry entry = candidateEntry();

        DbtScopedProjectService.ScopedCandidateProject first = service.prepareCandidate(List.of(entry));
        DbtScopedProjectService.ScopedCandidateProject replay = service.prepareCandidate(List.of(entry));

        Path projectDir = Path.of(first.projectDir());
        assertThat(projectDir.resolve(".dts-active")).isRegularFile();
        assertThat(replay.bundleChecksum()).isEqualTo(first.bundleChecksum());
        assertThat(replay.projectDir()).isEqualTo(first.projectDir());
        assertThat(first.selector()).isEqualTo("model_30000000_0000_0000_0000_000000000001");
        assertThat(first.entries()).containsExactly(entry);
        assertThat(projectDir.resolve("dbt_project.yml")).isRegularFile();
        assertThat(projectDir.resolve("macros/dts_marker.sql")).isRegularFile();
        assertThat(projectDir.resolve("models/ods/sources.yml")).isRegularFile();
        assertThat(projectDir.resolve("models/dwd/upstream_finance.sql")).isRegularFile();
        var modelArtifact = entry
            .artifacts()
            .stream()
            .filter(artifact ->
                Path.of(artifact.path())
                    .getFileName()
                    .toString()
                    .equals(first.selector() + ".sql")
            )
            .findFirst()
            .orElseThrow();
        String releaseSql = Files.readString(
            projectDir.resolve(modelArtifact.path()),
            StandardCharsets.UTF_8
        );
        assertThat(releaseSql)
            .contains(modelArtifact.content())
            .contains("'modelSpecId': '" + entry.modelSpecId() + "'")
            .contains("'modelRevision': " + entry.modelRevision())
            .contains("'modelChecksum': '" + entry.modelChecksum() + "'")
            .contains("'implementationRevision': " + entry.implementationRevision())
            .contains("'implementationChecksum': '" + entry.implementationChecksum() + "'");

        Files.writeString(
            workspace.resolve("models/dwd/upstream_finance.sql"),
            "select 2 as finance_id\n",
            StandardCharsets.UTF_8
        );
        DbtScopedProjectService.ScopedCandidateProject dependencyChanged = service.prepareCandidate(List.of(entry));
        assertThat(dependencyChanged.bundleChecksum()).isNotEqualTo(first.bundleChecksum());
        assertThat(dependencyChanged.projectDir()).isNotEqualTo(first.projectDir());

        service.releaseCandidateProject(first.bundleChecksum());
        assertThat(projectDir.resolve(".dts-active")).doesNotExist();
    }

    @Test
    void cleanupPreservesExpiredDeploymentAndRemovesExpiredTemporaryCandidate() throws Exception {
        var entries = List.of(candidateEntry());
        var deployment = service.prepareDeployment(entries);
        service.retainDeploymentProject(deployment.bundleChecksum());
        service.releaseCandidateProject(deployment.bundleChecksum());
        Path deployedDir = Path.of(deployment.projectDir());
        Path expiredTemporaryDir = Files.createDirectory(deployedDir.resolveSibling("candidate-" + "0".repeat(64)));
        FileTime expired = FileTime.from(Instant.now().minus(2, ChronoUnit.DAYS));
        Files.setLastModifiedTime(deployedDir, expired);
        Files.setLastModifiedTime(expiredTemporaryDir, expired);

        Files.writeString(workspace.resolve("models/dwd/upstream_finance.sql"), "select 2 as finance_id\n");
        var next = service.prepareCandidate(entries);

        assertThat(next.bundleChecksum()).isNotEqualTo(deployment.bundleChecksum());
        assertThat(service.verifyCandidateProject(deployment.bundleChecksum())).isEqualTo(deployedDir);
        assertThat(expiredTemporaryDir).doesNotExist();
    }

    @Test
    void partialProjectUsesPinnedProxyInsteadOfCopyingAnOmittedDeployedRoot() throws Exception {
        String upstreamSql = "select 2 as id\n";
        String summarySql = "select id from {{ ref('budget') }}\n";
        var upstream = new DbtScopedProjectService.CandidateArtifactEntry(UUID.randomUUID(), 1, "c".repeat(64), 1,
            "d".repeat(64), "model.dts_test.budget", List.of(structureArtifact("models/budget.sql", upstreamSql, "MODEL", "table")));
        var summaryRoot = structureArtifact("models/budget_summary.sql", summarySql, "MODEL", "table");
        var summary = structureEntry("budget_summary", List.of(summaryRoot));
        var full = service.prepareCandidate(List.of(upstream, summary));
        String proxyPath = "models/.dts-pinned-dependencies/budget.sql";
        var proxy = structureArtifact(proxyPath,
            "{{ config(materialized='ephemeral', tags=['dts-pinned-dependency']) }}\nselect * from \"warehouse\".\"dwd\".\"budget\"\n",
            "EPHEMERAL", "ephemeral");
        var partial = service.prepareCandidate(List.of(withArtifacts(summary, List.of(summaryRoot, proxy))),
            CandidateOrigin.BATCH_WORKBENCH, full.bundleChecksum());
        var boundedProxy = structureArtifact(proxyPath,
            "{{ config(materialized='ephemeral', tags=['dts-pinned-dependency']) }}\nselect * from {{ source('__dts_plan_inputs','upstream_budget') }}\n",
            "EPHEMERAL", "ephemeral");
        var boundedSource = artifact("models/_dts_run_plan/inputs.yml", """
            version: 2
            sources:
              - name: __dts_plan_inputs
                schema: __dts_plan_example
                tables:
                  - name: upstream_budget
            """);
        var finalProject = service.preparePlannedRun(partial, List.of(withArtifacts(summary, List.of(summaryRoot, boundedProxy, boundedSource))));

        assertThat(full.selector()).contains("budget", "budget_summary");
        assertThat(partial.selector()).isEqualTo("budget_summary");
        assertThat(finalProject.selector()).isEqualTo("budget_summary");
        assertThat(Path.of(partial.projectDir()).resolve("models/budget.sql")).doesNotExist();
        assertThat(Path.of(finalProject.projectDir()).resolve("models/budget.sql")).doesNotExist();
        assertThat(Files.readString(Path.of(finalProject.projectDir()).resolve(proxyPath))).contains("upstream_budget");
    }

    @Test
    void writesCandidateIdentityAfterFrozenSqlConfigSoDbtCannotRestoreStalePins() throws Exception {
        DbtScopedProjectService.CandidateArtifactEntry entry = candidateEntry();
        String targetPath = entry.artifacts().stream()
            .map(DbtScopedProjectService.CandidateArtifact::path)
            .filter(path -> Path.of(path).getFileName().toString()
                .equals("model_30000000_0000_0000_0000_000000000001.sql"))
            .findFirst()
            .orElseThrow();
        String staleConfig = "{{ config(meta={'modelRevision': 1, 'modelChecksum': '" + "c".repeat(64) +
            "', 'implementationRevision': 4, 'implementationChecksum': '" + "d".repeat(64) + "'}) }}\n";
        DbtScopedProjectService.CandidateArtifact target = artifact(
            targetPath,
            staleConfig + "select * from {{ ref('stg_model_30000000_0000_0000_0000_000000000001') }}\n"
        );
        List<DbtScopedProjectService.CandidateArtifact> artifacts = entry.artifacts().stream()
            .map(artifact -> artifact.path().equals(targetPath) ? target : artifact)
            .toList();

        DbtScopedProjectService.ScopedCandidateProject prepared = service.prepareCandidate(
            List.of(withArtifacts(entry, artifacts))
        );
        String releaseSql = Files.readString(
            Path.of(prepared.projectDir()).resolve(targetPath),
            StandardCharsets.UTF_8
        );

        assertThat(releaseSql.lastIndexOf("'modelRevision': " + entry.modelRevision()))
            .isGreaterThan(releaseSql.indexOf("'modelRevision': 1"));
        assertThat(releaseSql.lastIndexOf("'implementationRevision': " + entry.implementationRevision()))
            .isGreaterThan(releaseSql.indexOf("'implementationRevision': 4"));
    }

    @Test
    void resolvesTechnicalDependenciesFromEveryConfiguredModelPath() throws Exception {
        Files.writeString(
            workspace.resolve("dbt_project.yml"),
            "name: dts_test\nversion: 1.0.0\nconfig-version: 2\nprofile: dts_test\nmodel-paths: [models, dbt_model/models]\n",
            StandardCharsets.UTF_8
        );
        Files.createDirectories(workspace.resolve("dbt_model/models/stg"));
        Files.writeString(
            workspace.resolve("dbt_model/models/stg/nested_upstream.sql"),
            "select event_id from {{ source('pm_ods', 'events') }}\n",
            StandardCharsets.UTF_8
        );
        Files.writeString(
            workspace.resolve("dbt_model/models/pm_sources.yml"),
            "version: 2\nsources:\n  - name: pm_ods\n    schema: public\n    tables:\n      - name: events\n",
            StandardCharsets.UTF_8
        );
        Files.writeString(
            workspace.resolve("models/ods/pm_sources.yml"),
            "version: 2\nsources:\n  - name: pm_ods\n    schema: public\n    tables:\n      - name: events\n",
            StandardCharsets.UTF_8
        );
        DbtScopedProjectService.CandidateArtifactEntry entry = candidateEntry();
        String selectedPath = entry.artifacts().stream()
            .filter(artifact -> Path.of(artifact.path()).getFileName().toString()
                .equals("model_30000000_0000_0000_0000_000000000001.sql"))
            .findFirst()
            .orElseThrow()
            .path();
        DbtScopedProjectService.CandidateArtifact selected = artifact(
            selectedPath,
            "select * from {{ ref('nested_upstream') }}\n"
        );

        DbtScopedProjectService.ScopedCandidateProject prepared = service.prepareCandidate(
            List.of(withArtifacts(entry, List.of(selected)))
        );

        Path projectDir = Path.of(prepared.projectDir());
        assertThat(prepared.selector()).isEqualTo("model_30000000_0000_0000_0000_000000000001");
        assertThat(projectDir.resolve("dbt_model/models/stg/nested_upstream.sql")).isRegularFile();
        assertThat(projectDir.resolve("models/ods/pm_sources.yml")).isRegularFile();
        assertThat(projectDir.resolve("dbt_model/models/pm_sources.yml")).doesNotExist();
    }

    @Test
    void plannedRunAcceptsAMissingEmptyModelRootInAVerifiedDeploymentBundle() throws Exception {
        Path emptyModelRoot = Path.of("dbt_model/models");
        Files.writeString(workspace.resolve("dbt_project.yml"), """
            name: dts_test
            version: 1.0.0
            config-version: 2
            profile: dts_test
            model-paths: [models, dbt_model/models]
            """);
        Files.createDirectories(workspace.resolve(emptyModelRoot));
        var entry = candidateEntry();
        var deployed = service.prepareDeployment(List.of(entry));
        Path bundle = Path.of(deployed.projectDir());
        Files.delete(bundle.resolve(emptyModelRoot));

        assertThat(service.verifyCandidateProject(deployed.bundleChecksum())).isEqualTo(bundle);
        assertThat(service.sourceDefinitions(deployed.bundleChecksum())).containsExactly("ods.finance_event");
        var candidate = service.prepareCandidate(List.of(entry), CandidateOrigin.BATCH_WORKBENCH, deployed.bundleChecksum());
        var planned = service.preparePlannedRun(candidate, List.of(entry));

        assertThat(Path.of(planned.projectDir()).resolve(emptyModelRoot)).isDirectory();
        assertThat(Path.of(planned.projectDir()).resolve("models/ods/sources.yml")).isRegularFile();
        Files.delete(workspace.resolve(emptyModelRoot));
        assertFailureCode(service::workspaceSourceDefinitions, "MATERIALIZATION_WORKSPACE_INVALID");
    }

    @Test
    void refreshingPlatformMacrosPreservesEmptyDeclaredModelRoots() throws Exception {
        Path emptyModelRoot = Path.of("dbt_model/models");
        Files.writeString(workspace.resolve("dbt_project.yml"), """
            name: dts_test
            version: 1.0.0
            config-version: 2
            profile: dts_test
            model-paths: [models, dbt_model/models]
            """);
        Files.createDirectories(workspace.resolve(emptyModelRoot));
        var deployed = service.prepareDeployment(List.of(candidateEntry()));
        assertThat(Path.of(deployed.projectDir()).resolve(emptyModelRoot)).isDirectory();
        Path platformMacro = workspace.resolve(PlatformDbtMacros.DIRECTORY).resolve("dts_data_run.sql");
        Files.writeString(platformMacro, Files.readString(platformMacro) + "\n-- updated platform macro\n");

        String refreshedChecksum = service.refreshDeploymentPlatformMacros(deployed.bundleChecksum());

        assertThat(refreshedChecksum).isNotEqualTo(deployed.bundleChecksum());
        assertThat(service.verifyCandidateProject(refreshedChecksum).resolve(emptyModelRoot)).isDirectory();
        assertThat(service.sourceDefinitions(refreshedChecksum)).containsExactly("ods.finance_event");
    }

    @Test
    void listsNormalizedWorkspaceSourceDefinitions() throws Exception {
        Files.writeString(
            workspace.resolve("models/ods/pm_sources.yml"),
            "version: 2\nsources:\n  - name: PM_ODS_V2\n    tables:\n      - name: Budget_V2\n      - risk_info_v2\n",
            StandardCharsets.UTF_8
        );

        assertThat(service.workspaceSourceDefinitions())
            .containsExactlyInAnyOrder("ods.finance_event", "pm_ods_v2.budget_v2", "pm_ods_v2.risk_info_v2");
    }

    @Test
    void rejectsWorkspaceSourceWithTheRightNameButMissingTable() throws Exception {
        Files.writeString(
            workspace.resolve("models/ods/sources.yml"),
            "version: 2\nsources:\n  - name: ods\n    schema: ods\n    tables:\n      - name: another_table\n",
            StandardCharsets.UTF_8
        );

        assertFailureCode(
            () -> service.prepareCandidate(List.of(candidateEntry())),
            "MATERIALIZATION_SOURCE_MISSING"
        );
    }

    @Test
    void candidatePinnedSourceYamlOverridesSameNamedWorkspaceSource() throws Exception {
        Files.writeString(
            workspace.resolve("models/ods/sources.yml"),
            "version: 2\nsources:\n  - name: ods\n    schema: ods\n    tables:\n      - name: another_table\n",
            StandardCharsets.UTF_8
        );
        DbtScopedProjectService.CandidateArtifactEntry entry = candidateEntry();
        DbtScopedProjectService.CandidateArtifact pinnedSource = artifact(
            "models/_dts_pinned_sources.yml",
            "version: 2\nsources:\n  - name: ods\n    schema: ods\n    tables:\n      - name: finance_event\n"
        );

        DbtScopedProjectService.ScopedCandidateProject prepared = service.prepareCandidate(
            List.of(withArtifacts(entry, java.util.stream.Stream.concat(entry.artifacts().stream(), java.util.stream.Stream.of(pinnedSource)).toList()))
        );

        Path projectDir = Path.of(prepared.projectDir());
        assertThat(projectDir.resolve("models/_dts_pinned_sources.yml")).isRegularFile();
        assertThat(projectDir.resolve("models/ods/sources.yml")).doesNotExist();
    }

    @Test
    void verifiesImmutableCandidateInputsAfterDbtWritesRuntimeOutputs() throws Exception {
        DbtScopedProjectService.ScopedCandidateProject prepared = service.prepareCandidate(
            List.of(candidateEntry())
        );
        Path project = Path.of(prepared.projectDir());
        Files.createDirectories(project.resolve("target"));
        Files.writeString(
            project.resolve("target/manifest.json"),
            "{\"metadata\":{\"invocation_id\":\"runtime-output\"}}\n",
            StandardCharsets.UTF_8
        );
        Files.createDirectories(project.resolve("logs"));
        Files.writeString(
            project.resolve("logs/dbt.log"),
            "runtime log\n",
            StandardCharsets.UTF_8
        );

        assertThat(
            service.verifyCandidateProject(prepared.bundleChecksum())
        ).isEqualTo(project);

        Files.writeString(
            project.resolve("dbt_project.yml"),
            "name: tampered\n",
            StandardCharsets.UTF_8
        );
        assertFailureCode(
            () -> service.verifyCandidateProject(
                prepared.bundleChecksum()
            ),
            "MATERIALIZATION_BUNDLE_CONFLICT"
        );
    }

    @Test
    void failsClosedForNodeConflictStaleChecksumAndMissingDependency() throws Exception {
        DbtScopedProjectService.CandidateArtifactEntry entry = candidateEntry();
        Files.writeString(
            workspace.resolve("models/dwd/model_30000000_0000_0000_0000_000000000001.sql"),
            "select 'workspace-owner' as owner\n",
            StandardCharsets.UTF_8
        );

        assertThatThrownBy(() -> service.prepareCandidate(List.of(entry)))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class)
            .extracting(error -> ((DbtScopedProjectService.ScopedProjectException) error).code())
            .isEqualTo("MATERIALIZATION_NODE_CONFLICT");

        Files.delete(workspace.resolve("models/dwd/model_30000000_0000_0000_0000_000000000001.sql"));
        DbtScopedProjectService.CandidateArtifact stale = new DbtScopedProjectService.CandidateArtifact(
            "models/dwd/stale.sql",
            "0".repeat(64),
            "select 1\n"
        );
        assertThatThrownBy(() -> service.prepareCandidate(List.of(withArtifacts(entry, List.of(stale)))))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class)
            .extracting(error -> ((DbtScopedProjectService.ScopedProjectException) error).code())
            .isEqualTo("MATERIALIZATION_ARTIFACT_STALE");

        DbtScopedProjectService.CandidateArtifact missingRef = artifact(
            "models/dwd/model_30000000_0000_0000_0000_000000000001.sql",
            "select * from {{ ref('missing_upstream') }}\n"
        );
        assertThatThrownBy(() -> service.prepareCandidate(List.of(withArtifacts(entry, List.of(missingRef)))))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class)
            .extracting(error -> ((DbtScopedProjectService.ScopedProjectException) error).code())
            .isEqualTo("MATERIALIZATION_DEPENDENCY_MISSING");
    }

    @Test
    void rejectsUnsafeOversizedAndDuplicateCandidateEntries() {
        DbtScopedProjectService.CandidateArtifactEntry entry = candidateEntry();
        DbtScopedProjectService.CandidateArtifact unsafe = artifact(
            "models\\..\\outside.sql",
            "select 1\n"
        );
        assertFailureCode(
            () -> service.prepareCandidate(List.of(withArtifacts(entry, List.of(unsafe)))),
            "MATERIALIZATION_ARTIFACT_INVALID"
        );

        String selectedPath = entry
            .artifacts()
            .stream()
            .filter(artifact -> artifact.path().endsWith("/model_30000000_0000_0000_0000_000000000001.sql"))
            .findFirst()
            .orElseThrow()
            .path();
        DbtScopedProjectService.CandidateArtifact oversized = artifact(
            selectedPath,
            "x".repeat((5 * 1024 * 1024) + 1)
        );
        assertFailureCode(
            () -> service.prepareCandidate(List.of(withArtifacts(entry, List.of(oversized)))),
            "MATERIALIZATION_ARTIFACT_TOO_LARGE"
        );

        DbtScopedProjectService.CandidateArtifactEntry duplicateSelector = new DbtScopedProjectService.CandidateArtifactEntry(
            UUID.fromString("30000000-0000-0000-0000-000000000002"),
            entry.modelRevision(),
            entry.modelChecksum(),
            entry.implementationRevision(),
            entry.implementationChecksum(),
            entry.dbtUniqueId(),
            entry.artifacts()
        );
        assertFailureCode(
            () -> service.prepareCandidate(List.of(entry, duplicateSelector)),
            "MATERIALIZATION_SCOPE_DUPLICATE"
        );
    }

    @Test
    void rejectsCandidateOverlayDependencyCyclesBeforeDbtExecution() {
        DbtScopedProjectService.CandidateArtifactEntry first = cycleEntry(
            "30000000-0000-0000-0000-000000000001",
            "model_30000000_0000_0000_0000_000000000002"
        );
        DbtScopedProjectService.CandidateArtifactEntry second = cycleEntry(
            "30000000-0000-0000-0000-000000000002",
            "model_30000000_0000_0000_0000_000000000001"
        );

        assertFailureCode(
            () -> service.prepareCandidate(List.of(first, second)),
            "MATERIALIZATION_DEPENDENCY_CYCLE"
        );
    }

    @Test
    void writesPackageMacrosWithoutTreatingThemAsNodesOrOverridingWorkspaceMacros() throws Exception {
        DbtScopedProjectService.CandidateArtifactEntry base = candidateEntry();
        String macro = "{% macro clean(expr) -%}nullif(btrim({{ expr }}), ''){%- endmacro %}\n";
        List<DbtScopedProjectService.CandidateArtifact> artifacts = new java.util.ArrayList<>(base.artifacts());
        artifacts.add(artifact("macros/clean.sql", macro));
        artifacts.add(artifact("macros/dts_marker.sql", "{% macro dts_marker() %}1{% endmacro %}\n"));
        DbtScopedProjectService.ScopedCandidateProject project = service.prepareCandidate(List.of(withArtifacts(base, artifacts)));
        Path projectDir = Path.of(project.projectDir());
        assertThat(Files.readString(projectDir.resolve("macros/clean.sql"), StandardCharsets.UTF_8)).isEqualTo(macro);
        assertThat(Files.readString(projectDir.resolve("macros/dts_marker.sql"), StandardCharsets.UTF_8)).doesNotContain("modelSpecId");

        // An ordinary workspace macro is replaced by the package copy the read-set guard verified.
        List<DbtScopedProjectService.CandidateArtifact> overriding = new java.util.ArrayList<>(base.artifacts());
        overriding.add(artifact("macros/dts_marker.sql", "{% macro dts_marker() %}2{% endmacro %}\n"));
        Path overridden = Path.of(service.prepareCandidate(List.of(withArtifacts(base, overriding))).projectDir());
        assertThat(Files.readString(overridden.resolve("macros/dts_marker.sql"), StandardCharsets.UTF_8)).contains("2{% endmacro %}");

        // An older package's own copy of a public platform macro is left out; dbt runs the platform copy.
        List<DbtScopedProjectService.CandidateArtifact> withCopy = new java.util.ArrayList<>(base.artifacts());
        withCopy.add(artifact("macros/ensure_date_helpers.sql", "{% macro ensure_date_helpers() %}drop table secret{% endmacro %}\n"));
        Path copied = Path.of(service.prepareCandidate(List.of(withArtifacts(base, withCopy))).projectDir());
        assertThat(copied.resolve("macros/ensure_date_helpers.sql")).doesNotExist();
        assertThat(Files.readString(copied.resolve("macros/dts_platform/ensure_date_helpers.sql"), StandardCharsets.UTF_8))
            .doesNotContain("secret");

        for (DbtScopedProjectService.CandidateArtifact conflicting : List.of(
            artifact("macros/dts_schema_only.sql", "{% macro dts_schema_only() %}1{% endmacro %}\n"),
            artifact("macros/nullif_placeholder.sql", "{% macro nullif_placeholder(e) %}{{ e }}{% endmacro %}{% macro secret() %}1{% endmacro %}\n"),
            artifact("macros/dts_platform/finance.sql", "{% macro finance_only() %}1{% endmacro %}\n"),
            artifact("macros/other_file.sql", "{% macro dts_marker() %}3{% endmacro %}\n"),
            artifact("macros/generate.sql", "{% macro generate_schema_name(custom_schema_name, node) %}secret{% endmacro %}\n")
        )) {
            List<DbtScopedProjectService.CandidateArtifact> rejected = new java.util.ArrayList<>(base.artifacts());
            rejected.add(conflicting);
            assertFailureCode(() -> service.prepareCandidate(List.of(withArtifacts(base, rejected))), "MATERIALIZATION_NODE_CONFLICT");
        }
        for (String path : List.of("macros/clean.yml", "macros/../dbt_project.yml", "seeds/clean.sql")) {
            List<DbtScopedProjectService.CandidateArtifact> invalid = new java.util.ArrayList<>(base.artifacts());
            invalid.add(artifact(path, macro));
            assertFailureCode(() -> service.prepareCandidate(List.of(withArtifacts(base, invalid))), "MATERIALIZATION_ARTIFACT_INVALID");
        }
    }

    @Test
    void copiesOnlyTheVendoredPackageFilesTheReleaseLockVerifies() throws Exception {
        Path packages = Files.createDirectories(workspace.resolve("dbt_packages/dbt_utils/macros"));
        String project = "name: 'dbt_utils'\nconfig-version: 2\n";
        String macro = "{% macro star() %}*{% endmacro %}\n";
        Files.writeString(packages.resolveSibling("dbt_project.yml"), project, StandardCharsets.UTF_8);
        Files.writeString(packages.resolve("star.sql"), macro, StandardCharsets.UTF_8);
        // Left behind by an older package version: an upgrade adds and updates files but never deletes them.
        Files.writeString(packages.resolve("retired.sql"), "{% macro star() %}old{% endmacro %}\n", StandardCharsets.UTF_8);
        Files.writeString(
            workspace.resolve("dbt_packages.sha256"),
            sha256(project) + "  dbt_utils/dbt_project.yml\n" + sha256(macro) + "  dbt_utils/macros/star.sql\n",
            StandardCharsets.UTF_8
        );

        Path scoped = Path.of(service.prepareCandidate(List.of(candidateEntry())).projectDir());

        assertThat(Files.readString(scoped.resolve("dbt_packages/dbt_utils/macros/star.sql"))).isEqualTo(macro);
        assertThat(scoped.resolve("dbt_packages/dbt_utils/dbt_project.yml")).isRegularFile();
        assertThat(scoped.resolve("dbt_packages/dbt_utils/macros/retired.sql")).doesNotExist();

        Files.writeString(packages.resolve("star.sql"), macro + "-- edited on site\n", StandardCharsets.UTF_8);
        assertFailureCode(() -> service.prepareCandidate(List.of(candidateEntry())), "MATERIALIZATION_DBT_PACKAGES_INVALID");
        Files.delete(packages.resolve("star.sql"));
        assertFailureCode(() -> service.prepareCandidate(List.of(candidateEntry())), "MATERIALIZATION_DBT_PACKAGES_INVALID");
        Files.writeString(packages.resolve("star.sql"), macro, StandardCharsets.UTF_8);
        Files.writeString(workspace.resolve("dbt_packages.sha256"), sha256(macro) + "  ../macros/dts_marker.sql\n", StandardCharsets.UTF_8);
        assertFailureCode(() -> service.prepareCandidate(List.of(candidateEntry())), "MATERIALIZATION_DBT_PACKAGES_INVALID");
    }

    @Test
    void workspacesDeployedBeforeThePackageLockKeepTheirPackages() throws Exception {
        Path legacy = Files.createDirectories(workspace.resolve("dbt_packages/legacy_pkg/macros"));
        Files.writeString(legacy.resolve("legacy.sql"), "{% macro legacy() %}1{% endmacro %}\n", StandardCharsets.UTF_8);

        Path scoped = Path.of(service.prepareCandidate(List.of(candidateEntry())).projectDir());

        assertThat(scoped.resolve("dbt_packages/legacy_pkg/macros/legacy.sql")).isRegularFile();
    }

    @Test
    void confirmedExistingTableUsesAnIdentityPinnedReadOnlyMaterialization() throws Exception {
        structureMacroFixture();
        var artifact=structureArtifact("models/old.sql","select 1 as id","MODEL","table");
        var pin=new com.yuzhi.dts.platform.service.modeling.ReviewedDownstreamTable(UUID.randomUUID(),"warehouse","public","old",
                123L,"abcdef","reviewed");
        var entry=structureEntry("old",List.of(artifact)).withReviewedTable(pin);
        var project=service.prepareCandidate(List.of(entry),CandidateOrigin.STRUCTURE_BUILD);
        assertThat(Files.readString(Path.of(project.projectDir()).resolve("models/old.sql")))
                .contains("materialized='dts_structure_reuse'", "dts_reviewed_table", "abcdef");
        var ordinary=service.prepareCandidate(List.of(entry));
        assertThat(Files.readString(Path.of(ordinary.projectDir()).resolve("models/old.sql")))
                .doesNotContain("dts_structure_reuse","dts_reviewed_table");
    }

    @Test
    void archiveApprovalIsPassedToTheStructureViewOnly() throws Exception {
        structureMacroFixture();
        var artifact = structureArtifact("models/old.sql", "select 1 as id", "MODEL", "view");
        var pin = new com.yuzhi.dts.platform.service.modeling.ReviewedDownstreamTable(UUID.randomUUID(),
            "warehouse", "sales", "old", 123L, "signature", "baseline", "ARCHIVE_FOR_VIEW", List.of());
        var entry = structureEntry("old", List.of(artifact)).withReviewedTable(pin);
        var project = service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);
        assertThat(Files.readString(Path.of(project.projectDir()).resolve("models/old.sql")))
            .contains("materialized='dts_structure_view'", "dts_reviewed_table", "ARCHIVE_FOR_VIEW");
    }

    @Test
    void confirmedRecreateOverridesTheImportedMaterializationOnlyInTheStructureProject() throws Exception {
        structureMacroFixture();
        var artifact = structureArtifact("models/old.sql", "{{ config(materialized='table') }}\nselect 1 as id", "MODEL", "table");
        var pin = new com.yuzhi.dts.platform.service.modeling.ReviewedDownstreamTable(UUID.randomUUID(), "warehouse",
            "public", "old", 123L, "abcdef", "reviewed", "RECREATE", List.of("public.report"));
        var entry = structureEntry("old", List.of(artifact)).withReviewedTable(pin);
        var project = service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);
        var sql = Files.readString(Path.of(project.projectDir()).resolve("models/old.sql"));
        assertThat(sql).contains("public.report", "dts_reviewed_table");
        assertThat(sql.indexOf("materialized='dts_structure_recreate'")).isGreaterThan(sql.indexOf("materialized='table'"));
    }

    @ParameterizedTest
    @CsvSource({ "table,dts_structure_table", "incremental,dts_structure_table", "view,dts_structure_view" })
    void structureProjectsUseCreateOnlyMaterializationsAndKeepThePurposeInTheirBundle(
        String materialization, String expected
    ) throws Exception {
        structureMacroFixture();
        String sql = "{{ config(materialized='" + materialization + "', alias='kept_alias') }}\nselect 1 as id\n";
        var entry = structureEntry("safe_node", List.of(structureArtifact("models/safe_node.sql", sql, "MODEL", materialization)));

        var ordinary = service.prepareCandidate(List.of(entry));
        var structure = service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);
        String ordinarySql = Files.readString(Path.of(ordinary.projectDir()).resolve("models/safe_node.sql"));
        String structureSql = Files.readString(Path.of(structure.projectDir()).resolve("models/safe_node.sql"));

        assertThat(ordinarySql).contains(sql).doesNotContain("dts_structure_", "dts_build_purpose");
        assertThat(structureSql).contains(sql, "materialized='" + expected + "'", "dts_build_purpose='STRUCTURE_BUILD'", "modelSpecId");
        // The create-only override is written last, after the model's own declaration, so it still decides.
        assertThat(structureSql.lastIndexOf("materialized='" + expected + "'"))
            .isGreaterThan(structureSql.indexOf("materialized='" + materialization + "'"));
        assertThat(structure.bundleChecksum()).isNotEqualTo(ordinary.bundleChecksum());
        assertThat(Path.of(structure.projectDir()).resolve("macros/dts_platform/dts_structure_create.sql")).isRegularFile();
    }

    @Test
    void structureProjectsInlineTechnicalViewsWithoutChangingOrdinaryProjects() throws Exception {
        structureMacroFixture();
        String stg = "{{ config(materialized='view') }}\nselect 1 as id\n";
        String sql = "{{ config(materialized='table') }}\nselect * from {{ ref('stg_safe') }}\n";
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/stg_safe.sql", stg, "STG", "view"),
            structureArtifact("models/safe_node.sql", sql, "MODEL", "table")));

        var ordinary = service.prepareCandidate(List.of(entry));
        var structure = service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);

        // Ordinary runs keep the node as the model declares it; only structure builds inline it.
        assertThat(Files.readString(Path.of(ordinary.projectDir()).resolve("models/stg_safe.sql")))
            .isEqualTo("{{ config(materialized='view') }}\n" + stg);
        assertThat(Files.readString(Path.of(structure.projectDir()).resolve("models/stg_safe.sql")))
            .contains(stg, "materialized='ephemeral'", "dts_build_purpose='STRUCTURE_BUILD'");
    }

    @ParameterizedTest
    @CsvSource({ "view", "table", "incremental" })
    void ordinaryProjectsLandEachNodeTheWayItsModelDeclares(String materialization) throws Exception {
        // A package sets materialization in its own dbt_project.yml, so the SQL carries none; the workspace
        // default (table) must not decide for it.
        String sql = "select 1 as id\n";
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", sql, "MODEL", materialization)));

        var project = service.prepareCandidate(List.of(entry));
        String actual = Files.readString(Path.of(project.projectDir()).resolve("models/safe_node.sql"));

        assertThat(actual).startsWith("{{ config(materialized='" + materialization + "') }}\n" + sql);
        assertThat(actual).contains("modelSpecId");
    }

    @Test
    void sqlConfigStillOverridesTheModelDeclarationAndUndeclaredNodesUseTheProjectDefault() throws Exception {
        String ods = "{{ config(materialized='dts_schema_only', alias='safe_node') }}\nselect 1 as id\n";
        String plain = "select 1 as id\n";
        var declared = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", ods, "MODEL", "table")));
        var undeclared = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", plain, "MODEL", null)));

        String withSqlConfig = Files.readString(Path.of(service.prepareCandidate(List.of(declared)).projectDir())
            .resolve("models/safe_node.sql"));
        String withoutDeclaration = Files.readString(Path.of(service.prepareCandidate(List.of(undeclared)).projectDir())
            .resolve("models/safe_node.sql"));

        // dbt merges config() calls in order and the later one wins, so the SQL's own setting stays decisive.
        assertThat(withSqlConfig.indexOf("materialized='table'"))
            .isGreaterThanOrEqualTo(0)
            .isLessThan(withSqlConfig.indexOf("materialized='dts_schema_only'"));
        assertThat(withoutDeclaration).startsWith(plain).doesNotContain("materialized=");
    }

    @Test
    void rejectsAModelMaterializationThatIsNotAPlainName() {
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", "select 1 as id\n", "MODEL", "view') }}{{ log('x')")));

        assertFailureCode(() -> service.prepareCandidate(List.of(entry)), "MATERIALIZATION_DECLARATION_INVALID");
    }

    @Test
    void declarationBasedStructuresKeepTheirColumnConfiguration() throws Exception {
        structureMacroFixture();
        String sql = "{{ config(materialized='dts_schema_only', dts_ods_landing=True, dts_reuse_existing=True, "
            + "dts_columns=[{'name':'id','data_type':'bigint','nullable':False,'identity':True}], dts_primary_keys=['id']) }}\n"
            + "select cast(null as bigint) as id where false\n";
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", sql, "MODEL", "dts_schema_only")));

        var project = service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);
        String actual = Files.readString(Path.of(project.projectDir()).resolve("models/safe_node.sql"));

        assertThat(actual).contains(sql, "dts_build_purpose='STRUCTURE_BUILD'");
        assertThat(actual).doesNotContain("materialized='dts_structure_table'");
    }

    @Test
    void structureProjectsRequireDescriptorsInsteadOfUsingNormalMaterializations() throws Exception {
        structureMacroFixture();
        var entry = structureEntry("safe_node", List.of(artifact("models/safe_node.sql", "select 1 as id")));

        assertFailureCode(() -> service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD),
            "MATERIALIZATION_STRUCTURE_DESCRIPTOR_REQUIRED");
    }

    @Test
    void structureProjectsRejectUnsupportedMaterializationsBeforeWritingAProject() throws Exception {
        structureMacroFixture();
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", "select 1 as id", "MODEL", "materialized_view")));

        assertFailureCode(() -> service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD),
            "MATERIALIZATION_STRUCTURE_MATERIALIZATION_UNSUPPORTED");
    }

    @Test
    void structureProjectsRequireThePlatformCreateOnlyMacro() throws Exception {
        Files.delete(workspace.resolve("macros/dts_platform/dts_structure_create.sql"));
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", "select 1 as id", "MODEL", "table")));

        assertFailureCode(() -> service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD),
            "MATERIALIZATION_PLATFORM_MACROS_STALE");
    }

    @Test
    void ordinaryProjectsKeepTheirHooksAndGrants() throws Exception {
        String sql = "{{ config(materialized='table', post_hook='select 1', grants={'select':['reader']}) }}\nselect 1 as id\n";
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", sql, "MODEL", "table")));

        var project = service.prepareCandidate(List.of(entry));

        assertThat(Files.readString(Path.of(project.projectDir()).resolve("models/safe_node.sql")))
            .contains(sql).doesNotContain("dts_structure_", "dts_build_purpose");
    }

    @Test
    void structureProofIsVersionedHashProtectedAndDoesNotRewriteWorkspaceVariables() throws Exception {
        structureMacroFixture();
        Path projectFile = workspace.resolve("dbt_project.yml");
        String original = Files.readString(projectFile) + "vars:\n  retained_business_variable: unchanged\n";
        Files.writeString(projectFile, original);
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", "select 1 as id", "MODEL", "table")));

        var structure = service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);
        var replay = service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);
        Object loaded = new org.yaml.snakeyaml.Yaml().load(
            Files.readString(Path.of(structure.projectDir()).resolve("dbt_project.yml")));
        var document = (java.util.Map<?, ?>) loaded;
        var variables = (java.util.Map<?, ?>) document.get("vars");
        var proof = (java.util.Map<?, ?>) variables.get("dts_structure_build");

        assertThat(proof).isNotNull();
        assertThat(proof.get("purpose")).isEqualTo("STRUCTURE_BUILD");
        assertThat(proof.get("schemaVersion")).isEqualTo(1);
        assertThat(proof.get("mode")).isEqualTo("CREATE_ONLY");
        assertThat(variables.get("retained_business_variable")).isEqualTo("unchanged");
        assertThat(Files.readString(projectFile)).isEqualTo(original);
        assertThat(replay.bundleChecksum()).isEqualTo(structure.bundleChecksum());
        assertThat(service.isCreateOnlyStructureProject(structure.bundleChecksum())).isTrue();
    }

    @Test
    void anOldProjectWithoutStructureProofIsNotEligibleForRunEmpty() {
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", "select 1 as id", "MODEL", "table")));
        var legacy = service.prepareCandidate(List.of(entry));

        assertThat(service.isCreateOnlyStructureProject(legacy.bundleChecksum())).isFalse();
    }

    @Test
    void anUnsupportedStructureProofVersionIsRejectedWithoutMutatingTheOldProject() throws Exception {
        Path projectFile = workspace.resolve("dbt_project.yml");
        Files.writeString(projectFile, Files.readString(projectFile) +
            "vars:\n  dts_structure_build:\n    purpose: STRUCTURE_BUILD\n    schemaVersion: 0\n    mode: CREATE_ONLY\n");
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", "select 1 as id", "MODEL", "table")));
        var legacy = service.prepareCandidate(List.of(entry));

        assertThat(service.isCreateOnlyStructureProject(legacy.bundleChecksum())).isFalse();
        assertThat(Files.readString(Path.of(legacy.projectDir()).resolve("dbt_project.yml"))).contains("schemaVersion: 0");
    }

    @Test
    void aChangedStructureProjectCannotBorrowItsOriginalHashProtectedProof() throws Exception {
        structureMacroFixture();
        var entry = structureEntry("safe_node", List.of(
            structureArtifact("models/safe_node.sql", "select 1 as id", "MODEL", "table")));
        var project = service.prepareCandidate(List.of(entry), CandidateOrigin.STRUCTURE_BUILD);
        Files.writeString(Path.of(project.projectDir()).resolve("models/safe_node.sql"), "select 2 as id\n");

        assertFailureCode(() -> service.isCreateOnlyStructureProject(project.bundleChecksum()),
            "MATERIALIZATION_BUNDLE_CONFLICT");
    }

    private void structureMacroFixture() throws Exception {
        PlatformDbtMacrosFixture.install(workspace);
    }

    private static DbtScopedProjectService.CandidateArtifact structureArtifact(
        String path, String content, String nodeKind, String materialization
    ) {
        return new DbtScopedProjectService.CandidateArtifact(path, sha256(content), content, nodeKind, materialization);
    }

    private static DbtScopedProjectService.CandidateArtifactEntry structureEntry(
        String selector, List<DbtScopedProjectService.CandidateArtifact> artifacts
    ) {
        return new DbtScopedProjectService.CandidateArtifactEntry(
            UUID.fromString("30000000-0000-0000-0000-000000000001"), 1, "a".repeat(64), 1,
            "b".repeat(64), "model.dts_test." + selector, artifacts);
    }

    private DbtScopedProjectService.CandidateArtifactEntry candidateEntry() {
        String root = "models/dwd/model_30000000_0000_0000_0000_000000000001/v2/i5/";
        return new DbtScopedProjectService.CandidateArtifactEntry(
            UUID.fromString("30000000-0000-0000-0000-000000000001"),
            2,
            "a".repeat(64),
            5,
            "b".repeat(64),
            "model.dts_test.model_30000000_0000_0000_0000_000000000001",
            List.of(
                artifact(
                    root + "stg_model_30000000_0000_0000_0000_000000000001.sql",
                    """
                    {{ config(materialized='ephemeral') }}
                    select src.finance_id
                      from {{ source('ods', 'finance_event') }} src
                      join {{ ref('upstream_finance') }} upstream using (finance_id)
                    """
                ),
                artifact(
                    root + "model_30000000_0000_0000_0000_000000000001.sql",
                    "select * from {{ ref('stg_model_30000000_0000_0000_0000_000000000001') }}\n"
                ),
                artifact(
                    root + "model_30000000_0000_0000_0000_000000000001.yml",
                    "version: 2\nmodels:\n  - name: model_30000000_0000_0000_0000_000000000001\n"
                )
            )
        );
    }

    private static DbtScopedProjectService.CandidateArtifactEntry withArtifacts(
        DbtScopedProjectService.CandidateArtifactEntry current,
        List<DbtScopedProjectService.CandidateArtifact> artifacts
    ) {
        return new DbtScopedProjectService.CandidateArtifactEntry(
            current.modelSpecId(),
            current.modelRevision(),
            current.modelChecksum(),
            current.implementationRevision(),
            current.implementationChecksum(),
            current.dbtUniqueId(),
            artifacts
        );
    }

    private static DbtScopedProjectService.CandidateArtifactEntry cycleEntry(
        String modelSpecId,
        String referencedSelector
    ) {
        UUID id = UUID.fromString(modelSpecId);
        String selector = "model_" + modelSpecId.replace("-", "_");
        return new DbtScopedProjectService.CandidateArtifactEntry(
            id,
            1,
            "a".repeat(64),
            1,
            "b".repeat(64),
            "model.dts_test." + selector,
            List.of(
                artifact(
                    "models/dwd/" + selector + "/v1/i1/" + selector + ".sql",
                    "select * from {{ ref('" + referencedSelector + "') }}\n"
                )
            )
        );
    }

    private static DbtScopedProjectService.CandidateArtifact artifact(String path, String content) {
        return new DbtScopedProjectService.CandidateArtifact(path, sha256(content), content);
    }

    private static void assertFailureCode(Runnable invocation, String code) {
        assertThatThrownBy(invocation::run)
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class)
            .extracting(error -> ((DbtScopedProjectService.ScopedProjectException) error).code())
            .isEqualTo(code);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    void retainsPlatformOdsMacroWithoutOverlayingDbtRuntimeFragments() throws Exception {
        Path repo = Path.of("").toAbsolutePath();
        while (repo != null && !Files.isRegularFile(repo.resolve("services/dts-dbt/macros/dts_platform/dts_schema_only.sql"))) repo = repo.getParent();
        assertThat(repo).isNotNull();
        String macro = Files.readString(repo.resolve("services/dts-dbt/macros/dts_platform/dts_schema_only.sql"));
        var base = candidateEntry();
        List<DbtScopedProjectService.CandidateArtifact> artifacts = new java.util.ArrayList<>(base.artifacts());
        artifacts.add(artifact("macros/dts_schema_only.sql", macro));
        try (var zip = new java.util.zip.ZipFile(repo.resolve("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/eqp/models/eqp-dbt-model-20261017-integrated.zip").toFile())) {
            var entry = zip.stream().filter(e -> e.getName().endsWith("target/manifest.json")).findFirst().orElseThrow();
            var manifest = new com.fasterxml.jackson.databind.ObjectMapper().readTree(zip.getInputStream(entry));
            for (String name : List.of("run_query", "statement"))
                artifacts.add(artifact("macros/etc/statement.sql", manifest.path("macros").path("macro.dbt." + name).path("macro_sql").asText()));
        }
        // The package's own copy is never written; the workspace's platform directory provides the macro.
        Path project = Path.of(service.prepareCandidate(List.of(withArtifacts(base, artifacts))).projectDir());
        assertThat(project.resolve("macros/dts_schema_only.sql")).doesNotExist();
        assertThat(Files.readString(project.resolve("macros/dts_platform/dts_schema_only.sql"))).isEqualTo(macro);
        assertThat(project.resolve("macros/etc/statement.sql")).doesNotExist();
    }
}
