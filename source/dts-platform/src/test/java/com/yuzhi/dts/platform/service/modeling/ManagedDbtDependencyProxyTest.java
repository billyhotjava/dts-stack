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
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedProjectException;
import com.yuzhi.dts.platform.service.etl.PlatformDbtMacrosFixture;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ManagedDbtDependencyProxyTest {

    private static final String PROXY = "dts_ref_0123456789ab";
    private static final String PROXY_PATH = "models/.dts_dependencies/" + PROXY + ".sql";
    private static final String PINNED_PATH = "models/.dts-pinned-dependencies/budget.sql";
    private final CandidateArtifactEntry budget = entry("budget", "select date '2026-11-01' as event_date");
    private final Pin pin = new Pin(budget.modelSpecId(), budget.modelRevision(), budget.modelChecksum(),
        budget.implementationRevision(), budget.implementationChecksum(), budget.dbtUniqueId());
    private final UpstreamInput receipt = new UpstreamInput(pin, UUID.randomUUID(), "c".repeat(64), "warehouse", "dwd",
        "budget", 12, Instant.EPOCH);
    private final CandidateArtifactEntry child = child("model.finance.budget");
    private final Request trial = request(List.of());
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @TempDir
    Path workspace;

    @Test
    void resolvesCanonicalAliasesToAnInScopeModelOrAnExactPinnedReceipt() {
        var whole = ModelRunPlanSqlCompiler.compile(List.of(budget, child), List.of(), trial);
        var partial = ModelRunPlanSqlCompiler.compile(List.of(child), List.of(), trial, Map.of(), List.of(receipt));

        assertThat(whole.getLast().sql()).contains("date '2026-11-01' as event_date").doesNotContain("_dts_dependency_placeholder");
        assertThat(partial.getFirst().sql()).contains("\"dwd\".\"budget\"").doesNotContain("_dts_dependency_placeholder");
        assertThatThrownBy(() -> ModelRunPlanSqlCompiler.compile(List.of(child), List.of(), trial))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("与固定引用一致的上游数据版本");
        assertThatThrownBy(() -> ModelRunPlanSqlCompiler.compile(List.of(child("model.stale.budget")), List.of(), trial, Map.of(), List.of(receipt)))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("与固定引用一致的上游数据版本");
    }

    @Test
    void expandsDownstreamAndRecognizesOmittedManagedRootsAndOdsAsReads() {
        var scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), 1, "dev", "postgres", "scope", "deployment", "bundle",
            List.of(budget, child), List.of());
        var expanded = ModelRunSelection.resolve(scope, List.of(budget.modelSpecId()), true, Set.of());
        var partial = ModelRunSelection.resolve(scope, List.of(child.modelSpecId()), false, Set.of());
        assertThat(expanded.modelIds()).containsExactly(budget.modelSpecId(), child.modelSpecId());
        assertThat(partial.references()).containsExactly("budget");

        UUID odsId = UUID.randomUUID();
        var batch = new SourceBatch(odsId, "v1", 7, "committed-11", 11, null);
        var fact = new InputFact(odsId, "v1", 7, 11, "committed-11", 5, "ods", "ods_budget", "datasource", null, Instant.EPOCH);
        var odsChild = child("model.finance.ods_budget");
        var odsQuery = ModelRunPlanSqlCompiler.compile(List.of(odsChild), List.of(fact), request(List.of(batch)), Map.of(), List.of(),
            Map.of("ods_budget", fact));
        assertThat(odsQuery.getFirst().sql()).contains("\"ods\".\"ods_budget\"", "committed-11").doesNotContain("_dts_dependency_placeholder");
    }

    @Test
    void preparesActualManagedProxyForWholeAndPartialRunsAndRejectsStaleProject() throws Exception {
        var projects = projects();
        var wholeEntries = List.of(budget, child).stream()
            .sorted(java.util.Comparator.comparing(entry -> entry.modelSpecId().toString())).toList();
        var deployment = projects.prepareDeployment(wholeEntries);
        var wholeBase = projects.prepareCandidate(wholeEntries, CandidateOrigin.BATCH_WORKBENCH, deployment.bundleChecksum());
        var fullRuntime = projects.preparePlannedRun(wholeBase, plannedArtifacts(wholeEntries, trial, List.of(), deployment.bundleChecksum()));
        assertThat(fullRuntime.selector()).contains("budget_summary", "budget");
        assertThat(Files.readString(Path.of(fullRuntime.projectDir()).resolve(PROXY_PATH))).contains("ref('budget')")
            .doesNotContain("_dts_dependency_placeholder");

        var deployedPartial = projects.prepareDeployment(List.of(child), List.of(pin));
        assertThatThrownBy(() -> projects.prepareCandidate(List.of(child), CandidateOrigin.BATCH_WORKBENCH, deployedPartial.bundleChecksum()))
            .isInstanceOfSatisfying(ScopedProjectException.class, failure -> assertThat(failure.code()).isEqualTo("MODEL_DBT_DEPENDENCY_PROXY_UNBOUND"));
        var raw = artifact(PINNED_PATH, "{{ config(materialized='ephemeral') }}\nselect * from \"warehouse\".\"dwd\".\"budget\"\n",
            "EPHEMERAL", "ephemeral");
        var partialBase = projects.prepareCandidate(OperationalModelDependencies.attach(List.of(child), List.of(raw)),
            CandidateOrigin.BATCH_WORKBENCH, deployedPartial.bundleChecksum());
        Request selection = trial.freezeModelSelection(List.of(child.modelSpecId()));
        var partialRuntime = projects.preparePlannedRun(partialBase,
            plannedArtifacts(List.of(child), selection, List.of(receipt), deployedPartial.bundleChecksum()));

        Path scoped = Path.of(partialRuntime.projectDir());
        assertThat(partialRuntime.selector()).isEqualTo("budget_summary");
        assertThat(scoped.resolve("models/budget.sql")).doesNotExist();
        assertThat(Files.readString(scoped.resolve(PROXY_PATH))).contains("ref('budget')").doesNotContain("_dts_dependency_placeholder");
        assertThat(Files.readString(scoped.resolve(PINNED_PATH))).contains("__dts_plan_inputs");
        var changed = OperationalModelDependencies.attach(List.of(child("model.finance.changed_budget")), List.of(raw));
        assertThatThrownBy(() -> projects.prepareCandidate(changed, CandidateOrigin.BATCH_WORKBENCH, partialBase.bundleChecksum()))
            .isInstanceOfSatisfying(ScopedProjectException.class, failure -> assertThat(failure.code()).isEqualTo("MATERIALIZATION_NODE_CONFLICT"));
    }

    @Test
    void subsetOmitsOnlyUnusedVerifiedAliasesFromItsApprovedPlanAndRuntimeProject() throws Exception {
        String extraAlias = "dts_ref_bbbbbbbbbbbb";
        String extraPath = "models/.dts_dependencies/" + extraAlias + ".sql";
        var unused = artifact(extraPath, "{{ config(materialized='ephemeral', tags=['dts-managed-dependency']) }}\n"
            + "-- Managed dependency proxy for model.finance.tax. Do not rename or delete.\n"
            + "select 1 as _dts_dependency_placeholder where 1 = 0\n", "EPHEMERAL", "ephemeral");
        var files = new java.util.ArrayList<>(child.artifacts());
        files.add(unused);
        var withUnused = new CandidateArtifactEntry(child.modelSpecId(), child.modelRevision(), child.modelChecksum(),
            child.implementationRevision(), child.implementationChecksum(), child.dbtUniqueId(), files);
        var unusedPin = new Pin(UUID.randomUUID(), 1, "d".repeat(64), 1, "e".repeat(64), "model.finance.tax");
        var projects = projects();
        var deployment = projects.prepareDeployment(List.of(withUnused), List.of(pin, unusedPin));
        var scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), 1, "dev", "postgres", "scope", "deployment",
            deployment.bundleChecksum(), List.of(withUnused), List.of());

        var subset = ModelRunSelection.resolve(scope, List.of(withUnused.modelSpecId()), false, Set.of());
        assertThat(subset.references()).containsExactly("budget");
        var runtimeEntries = ModelRunSelection.projectArtifacts(List.of(withUnused), Set.of());
        assertThat(runtimeEntries).isEqualTo(subset.scope().entries());
        assertThat(runtimeEntries.getFirst().artifacts()).extracting(CandidateArtifact::path).contains(PROXY_PATH).doesNotContain(extraPath);

        var approved = trial.freezeModelSelection(subset.modelIds());
        var raw = artifact(PINNED_PATH, "{{ config(materialized='ephemeral') }}\nselect * from \"warehouse\".\"dwd\".\"budget\"\n",
            "EPHEMERAL", "ephemeral");
        var base = projects.prepareCandidate(OperationalModelDependencies.attach(runtimeEntries, List.of(raw)),
            CandidateOrigin.BATCH_WORKBENCH, deployment.bundleChecksum());
        var runtime = projects.preparePlannedRun(base, plannedArtifacts(runtimeEntries, approved, List.of(receipt), deployment.bundleChecksum()));
        assertThat(runtime.selector()).isEqualTo("budget_summary");
        assertThat(Path.of(runtime.projectDir()).resolve(extraPath)).doesNotExist();

        files.add(artifact("models/technical_support.sql", "select * from {{ ref('" + extraAlias + "') }}", "EPHEMERAL", "ephemeral"));
        var supported = new CandidateArtifactEntry(child.modelSpecId(), child.modelRevision(), child.modelChecksum(),
            child.implementationRevision(), child.implementationChecksum(), child.dbtUniqueId(), files);
        var kept = ModelRunSelection.projectArtifacts(List.of(supported), Set.of());
        assertThat(kept.getFirst().artifacts()).extracting(CandidateArtifact::path).contains(extraPath);
        var supportingScope = new Scope(scope.planId(), scope.bindingId(), scope.bindingVersion(), scope.environment(), scope.targetKey(),
            scope.scopeChecksum(), scope.deploymentChecksum(), scope.bundleChecksum(), List.of(supported), List.of());
        assertThat(ModelRunSelection.resolve(supportingScope, List.of(supported.modelSpecId()), false, Set.of()).references())
            .containsExactlyInAnyOrder("budget", "tax");
    }

    private DbtScopedProjectService projects() throws Exception {
        Files.writeString(workspace.resolve("dbt_project.yml"),
            "name: finance\nversion: 1.0.0\nconfig-version: 2\nprofile: finance\nmodel-paths: [models]\n");
        Files.createDirectories(workspace.resolve("models"));
        PlatformDbtMacrosFixture.install(workspace);
        var config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        return new DbtScopedProjectService(config, new DbtProperties());
    }

    private List<CandidateArtifactEntry> plannedArtifacts(List<CandidateArtifactEntry> entries, Request request,
        List<UpstreamInput> upstreams, String bundle) {
        var plan = new View(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, "dev", "postgres", null,
            "scope", "deployment", bundle, "checksum", request, List.of(), upstreams, List.of(), Instant.EPOCH, Instant.EPOCH.plusSeconds(300), null);
        return ModelRunPlanArtifacts.attach(entries, plan, Map.of(), json, "tenant", UUID.randomUUID());
    }

    private static Request request(List<SourceBatch> sources) {
        return new Request(1, Mode.TRIAL, sources, new DateRange("event_date", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 1)),
            new Budget(100, 100, BigDecimal.TEN, 30, 1));
    }

    private static CandidateArtifactEntry child(String target) {
        String stub = "{{ config(materialized='ephemeral', tags=['dts-managed-dependency']) }}\n"
            + "-- Managed dependency proxy for " + target + ". Do not rename or delete.\n"
            + "select 1 as _dts_dependency_placeholder where 1 = 0\n";
        return entry("budget_summary", "select event_date from {{ ref('" + PROXY + "') }}",
            artifact(PROXY_PATH, stub, "EPHEMERAL", "ephemeral"));
    }

    private static CandidateArtifactEntry entry(String name, String sql, CandidateArtifact... support) {
        var files = new java.util.ArrayList<>(List.of(support));
        files.add(artifact("models/" + name + ".sql", sql, "MODEL", "table"));
        return new CandidateArtifactEntry(UUID.randomUUID(), 1, "a".repeat(64), 1, "b".repeat(64), "model.finance." + name, files);
    }

    private static CandidateArtifact artifact(String path, String sql, String nodeKind, String materialization) {
        return new CandidateArtifact(path, ModelRunPlanSqlCompiler.sha256(sql), sql, nodeKind, materialization);
    }
}
