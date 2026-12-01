package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.Scope;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.PlatformDbtMacrosFixture;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FrozenDbtViewTest {
    @TempDir Path workspace;

    @Test
    void selectedOutputReadsFrozenViewFromTheChosenBatchAndAloneWritesAReceipt() throws Exception {
        Files.writeString(workspace.resolve("dbt_project.yml"),
            "name: quality\nversion: 1.0.0\nconfig-version: 2\nprofile: quality\nmodel-paths: [models]\n");
        Files.createDirectories(workspace.resolve("models"));
        PlatformDbtMacrosFixture.install(workspace);
        var config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        var projects = new DbtScopedProjectService(config, new DbtProperties());
        var first = entry("summary", file("models/summary.sql", "select amount from {{ ref('detail') }}", "MODEL", "table"),
            file("models/summary.yml", "version: 2\nmodels:\n  - name: summary\n    columns:\n      - name: amount\n        data_type: integer\n", "MODEL", "table"));
        var second = entry("other", file("models/other.sql", "select 1 as amount", "MODEL", "table"));
        var detail = entry("detail", file("models/detail.sql", "{{ config(materialized='view') }}\nselect amount + 1 as amount from {{ ref('stage') }}", "MODEL", "view"),
            file("models/stage.sql", "select amount from {{ ref('ods_goal') }}", "STG", "view"),
            OdsPhysicalReferenceBridge.renderArtifact("ods", "ods_goal"));
        var view = FrozenDbtView.from(pin(detail), List.of(first.modelSpecId()), detail);
        var roots = List.of(first, second);
        var members = List.of(new PlanningViewMember(detail.modelSpecId(), "detail", "detail", 1,
            detail.modelChecksum(), 1, detail.implementationChecksum(), "f".repeat(64)),
            new PlanningViewMember(UUID.randomUUID(), "exception", "exception", 1, "a".repeat(64), 1, "b".repeat(64), "c".repeat(64)));
        var old = projects.prepareDeployment(roots, List.of(), List.of(view));
        var project = projects.prepareDeployment(roots, List.of(), List.of(view), members);
        assertThat(project.bundleChecksum()).isNotEqualTo(old.bundleChecksum());
        assertThat(projects.planningViews(old.bundleChecksum())).isEmpty();
        assertThat(projects.planningViews(project.bundleChecksum())).containsExactlyElementsOf(members);
        // A task whose bundle directory is gone lists no views, so syncing it can still write a new bundle.
        assertThat(projects.planningViews("0".repeat(64))).isEmpty();
        assertThat(projects.planningViews(null)).isEmpty();
        assertThatThrownBy(() -> projects.planningViews("not-a-checksum"))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class);
        Path deployed = projects.verifyCandidateProject(project.bundleChecksum());
        assertThat(GeneratedModelDependencyPins.readDeployment(deployed)).isEmpty();
        var saved = FrozenDbtView.read(deployed);
        assertThat(saved).containsExactly(view);
        var expanded = FrozenDbtView.attach(roots, saved);
        assertThat(expanded.get(1)).isEqualTo(second);
        var scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), 1, "dev", "postgres-primary",
            "scope", "deployment", project.bundleChecksum(), expanded, List.of());
        var selection = ModelRunSelection.resolve(scope, List.of(first.modelSpecId()), false, Set.of("ods_goal"));
        assertThat(selection.modelIds()).containsExactly(first.modelSpecId());
        assertThat(selection.references()).containsExactly("ods_goal");
        var entries = selection.scope().entries();
        UUID source = UUID.randomUUID();
        var input = new InputFact(source, "v1", 7, 11, "batch-11", 5, "ods", "ods_goal", UUID.randomUUID().toString(), null, Instant.EPOCH);
        var request = new Request(1, Mode.INITIALIZE, List.of(new SourceBatch(source, "v1", 7, "batch-11", 11, null)),
            null, new Budget(100, 100, BigDecimal.valueOf(10000), 30, 1));
        var odsRefs = Map.of("ods_goal", input);
        var query = ModelRunPlanSqlCompiler.compile(entries, List.of(input), request, Map.of(), List.of(), odsRefs);
        assertThat(query).singleElement().satisfies(q -> {
            assertThat(q.modelSpecId()).isEqualTo(first.modelSpecId());
            assertThat(q.sql()).contains("amount + 1", "\"ods\".\"ods_goal\"", "\"_dts_task_id\"::text='7'", "\"_dts_batch_id\"::text='batch-11'");
        });
        var plan = new View(UUID.randomUUID(), scope.planId(), scope.bindingId(), 1, scope.environment(), scope.targetKey(),
            null, scope.scopeChecksum(), scope.deploymentChecksum(), project.bundleChecksum(), "f".repeat(64), request,
            List.of(input), List.of(), List.of(), Instant.EPOCH, Instant.EPOCH.plusSeconds(60), null);
        var overlay = ModelRunPlanArtifacts.attach(entries, plan, Map.of(), odsRefs,
            new ObjectMapper().findAndRegisterModules(), "default", UUID.randomUUID());
        var base = projects.prepareCandidate(ModelRunSchemaArtifacts.forDataRun(entries, true), CandidateOrigin.BATCH_WORKBENCH, project.bundleChecksum());
        var runtime = projects.preparePlannedRun(base, overlay);
        Path directory = projects.verifyCandidateProject(runtime.bundleChecksum());
        assertThat(runtime.selector()).isEqualTo("summary");
        assertThat(Files.readString(directory.resolve("models/summary.sql"))).contains("post_hook", "model_data_receipt");
        assertThat(Files.readString(directory.resolve(FrozenDbtView.path(detail.dbtUniqueId())))).contains("'ephemeral'", "amount + 1").doesNotContain("post_hook");
        assertThat(Files.readString(directory.resolve(OdsPhysicalReferenceBridge.bridgePath("ods_goal")))).contains(ModelRunPlanArtifacts.inputName(input));
    }

    @Test
    void bindsManagedAliasesOnlyToThePinnedProject() {
        String path = "models/.dts_dependencies/dts_ref_detail.sql";
        String proxy = "{{ config(materialized='ephemeral', tags=['dts-managed-dependency']) }}\n"
            + "-- Managed dependency proxy for model.%s.detail. Do not rename or delete.\n"
            + "select 1 as _dts_dependency_placeholder where 1 = 0\n";
        var root = entry("summary", file(path, proxy.formatted("quality"), "EPHEMERAL", "ephemeral"));
        var detail = entry("detail", file("models/detail.sql", "select 1", "MODEL", "view"));
        var frozen = FrozenDbtView.from(pin(detail), List.of(root.modelSpecId()), detail);
        var bound = FrozenDbtView.attach(List.of(root), List.of(frozen)).getFirst();
        assertThat(bound.artifacts()).anyMatch(f -> f.path().endsWith("/dts_ref_detail.sql") && f.content().contains("ref('detail')"));
        var wrongProject = new CandidateArtifactEntry(root.modelSpecId(), 1, root.modelChecksum(), 1, root.implementationChecksum(),
            root.dbtUniqueId(), List.of(file(path, proxy.formatted("other"), "EPHEMERAL", "ephemeral")));
        assertThatThrownBy(() -> FrozenDbtView.attach(List.of(wrongProject), List.of(frozen)))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("工程标识");
    }

    @Test
    void rejectsCyclesInNestedViews() {
        var root = entry("summary");
        var a = entry("a");
        var b = entry("b");
        var views = List.of(new FrozenDbtView(pin(a), List.of(root.modelSpecId(), b.modelSpecId()), List.of()),
            new FrozenDbtView(pin(b), List.of(a.modelSpecId()), List.of()));
        assertThatThrownBy(() -> FrozenDbtView.attach(List.of(root), views)).isInstanceOf(ModelSpecException.class).hasMessageContaining("循环");
    }

    @Test
    void followingANewBuildKeepsListedViewsAtTheirCurrentBuildAndDropsDeletedOnes() {
        UUID kept = UUID.randomUUID(), deleted = UUID.randomUUID(), unlisted = UUID.randomUUID();
        var listed = List.of(
            new PlanningViewMember(kept, "goal_period", "goal_period", 1, "a".repeat(64), 1, "b".repeat(64), "c".repeat(64)),
            new PlanningViewMember(deleted, "exception", "exception", 1, "d".repeat(64), 1, "e".repeat(64), "f".repeat(64)));
        var verified = List.of(build(kept, 2, "goal_period_v2"), build(unlisted, 1, "new_view"));

        assertThat(PlanningViewMember.current(listed, verified)).containsExactly(
            new PlanningViewMember(kept, "goal_period", "goal_period_v2", 2, "1".repeat(64), 3, "2".repeat(64), "3".repeat(64)));
        assertThat(PlanningViewMember.existing(listed, Set.of(kept))).containsExactly(listed.getFirst());
    }

    private static com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding build(
        UUID model, int revision, String target) {
        return new com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding(
            UUID.randomUUID(), UUID.randomUUID(), model, revision, "1".repeat(64), UUID.randomUUID(), 3, "2".repeat(64),
            "model.quality." + target, target, "3".repeat(64), "4".repeat(64));
    }

    private static CandidateArtifact file(String path, String sql, String kind, String materialization) {
        return new CandidateArtifact(path, ModelRunPlanSqlCompiler.sha256(sql), sql, kind, materialization);
    }

    private static CandidateArtifactEntry entry(String name, CandidateArtifact... files) {
        return new CandidateArtifactEntry(UUID.randomUUID(), 1, "a".repeat(64), 1, "b".repeat(64), "model.quality." + name, List.of(files));
    }

    private static Pin pin(CandidateArtifactEntry entry) {
        return new Pin(entry.modelSpecId(), entry.modelRevision(), entry.modelChecksum(), entry.implementationRevision(),
            entry.implementationChecksum(), entry.dbtUniqueId());
    }
}
