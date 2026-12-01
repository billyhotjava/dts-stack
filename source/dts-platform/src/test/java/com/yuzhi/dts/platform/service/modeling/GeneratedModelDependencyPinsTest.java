package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.PlatformDbtMacrosFixture;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class GeneratedModelDependencyPinsTest {
    private static final String MODEL_HASH = "a".repeat(64);
    private static final String IMPLEMENTATION_HASH = "b".repeat(64);
    private static final String DEPENDENCY_HASH = "c".repeat(64);
    private final UUID plan = UUID.randomUUID();
    private final UUID child = UUID.randomUUID();
    private final UUID parent = UUID.randomUUID();
    private final UUID candidate = UUID.randomUUID();
    private final Pin expected = new Pin(parent, 1, MODEL_HASH, 2, IMPLEMENTATION_HASH, "model.finance.budget");
    private final OdsTemplateRepository templates = mock(OdsTemplateRepository.class);
    private final ModelingSourceScopeGuard access = mock(ModelingSourceScopeGuard.class);

    @TempDir
    Path workspace;

    @Test
    void freezesTheExactDimensionPinInTheCommittedGeneratorConfig() throws Exception {
        String input = """
            [{"generatorType":"DBT","config":{"dependencyChecksum":"%s","dependencySnapshot":{
                "modelSpecId":"%s","modelRevision":1,"modelChecksum":"%s","dependencyChecksum":"%s",
                "modelInputs":[{"modelSpecId":"%s","revision":1,"checksum":"%s","implementationRevision":2,
                                "implementationChecksum":"%s","dbtUniqueId":"model.finance.budget","role":"DIMENSION"}]}}}]
            """.formatted(DEPENDENCY_HASH, child, MODEL_HASH, DEPENDENCY_HASH, parent, MODEL_HASH, IMPLEMENTATION_HASH);
        var jdbc = new EvidenceJdbc(root(input, "dimensionRefs"), List.of());
        var resolver = resolver(jdbc);

        assertThat(freeze(resolver)).containsExactly(expected);
        assertThat(jdbc.legacyLookup).isFalse();
        verify(access).requireModels("default", plan, Set.of(parent));
    }

    @Test
    void legacyGeneratedInputUsesOnlyUnambiguousBuiltSiblingEvidence() throws Exception {
        var root = root("[{\"generatorType\":\"DBT\",\"config\":{}}]", "dependsOn");
        var jdbc = new EvidenceJdbc(root, List.of(evidence(expected)));
        assertThat(freeze(resolver(jdbc))).containsExactly(expected);
        assertThat(jdbc.legacyLookup).isTrue();

        var conflicting = new Pin(parent, 1, MODEL_HASH, 3, DEPENDENCY_HASH, expected.dbtUniqueId());
        assertThatThrownBy(() -> freeze(resolver(new EvidenceJdbc(root, List.of(evidence(expected), evidence(conflicting))))))
            .isInstanceOf(PlanExecutionException.class).hasMessageContaining("缺少唯一的历史构建版本");
        assertThatThrownBy(() -> freeze(resolver(new EvidenceJdbc(root, List.of()))))
            .isInstanceOf(PlanExecutionException.class).hasMessageContaining("缺少唯一的历史构建版本");
    }

    @Test
    void refusesToDeployAViewRevisionTheConsumerHasNotPinned() throws Exception {
        var resolver = resolver(new EvidenceJdbc(root("[]", "dependsOn"), List.of(evidence(expected))));
        var view = new PlanningViewMember(parent, "budget", "budget", 2, DEPENDENCY_HASH, 3, DEPENDENCY_HASH, MODEL_HASH);
        assertThatThrownBy(() -> resolver.prepareDeployment("default", plan, "dev", "postgres-primary",
            List.of(entry()), Map.of(child, candidate), mock(PlanExecutionDeploymentRepository.class),
            mock(DbtScopedProjectService.class), List.of(view)))
            .isInstanceOfSatisfying(PlanExecutionException.class, error ->
                assertThat(error.code()).isEqualTo("MODEL_PLAN_VIEW_DEPENDENCY_STALE"))
            .hasMessageContaining("budget_by_dept").hasMessageContaining("视图 budget");
    }

    @Test
    void reportsAnUnresolvedTaskViewBeforeDeployingAnUnusableExternalDependency() throws Exception {
        var resolver = resolver(new EvidenceJdbc(root("[]", "dependsOn"), List.of(evidence(expected))));
        var view = new PlanningViewMember(parent, "budget", "budget", expected.modelRevision(), expected.modelChecksum(),
            expected.implementationRevision(), expected.implementationChecksum(), MODEL_HASH);
        assertThatThrownBy(() -> resolver.prepareDeployment("default", plan, "dev", "postgres-primary",
            List.of(entry()), Map.of(child, candidate), mock(PlanExecutionDeploymentRepository.class),
            mock(DbtScopedProjectService.class), List.of(view)))
            .isInstanceOf(PlanExecutionException.class).hasMessageContaining("任务视图 budget 被下游用作外部数据结果");
    }

    @Test
    void partialDeploymentRetainsProofAndLetsRuntimeReplaceThePlaceholder() throws Exception {
        Files.writeString(workspace.resolve("dbt_project.yml"),
            "name: finance\nversion: 1.0.0\nconfig-version: 2\nprofile: finance\nmodel-paths: [models]\n");
        Files.createDirectories(workspace.resolve("models"));
        PlatformDbtMacrosFixture.install(workspace);
        var config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        var projects = new DbtScopedProjectService(config, new DbtProperties());
        var childEntry = entry();
        var deployment = projects.prepareDeployment(List.of(childEntry), List.of(expected));
        Path frozen = projects.verifyCandidateProject(deployment.bundleChecksum());
        assertThat(GeneratedModelDependencyPins.readDeployment(frozen)).containsExactly(expected);
        String dependencyPath = "models/.dts-pinned-dependencies/budget.sql";
        assertThat(Files.readString(frozen.resolve(dependencyPath))).contains("where false");

        var base = projects.prepareCandidate(List.of(childEntry), ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH,
            deployment.bundleChecksum());
        String sql = "{{ config(materialized='ephemeral') }}\nselect * from {{ source('__dts_plan_inputs', 'upstream_budget') }}";
        var proxy = new CandidateArtifact(dependencyPath, ModelRunPlanSqlCompiler.sha256(sql), sql, "EPHEMERAL", "ephemeral");
        String yaml = "version: 2\nsources:\n  - name: __dts_plan_inputs\n    schema: __dts_plan_x\n    tables:\n      - name: upstream_budget\n";
        var source = new CandidateArtifact("models/_dts_run_plan/inputs.yml", ModelRunPlanSqlCompiler.sha256(yaml), yaml);
        var overlay = OperationalModelDependencies.attach(List.of(childEntry), List.of(proxy, source));
        var runtime = projects.preparePlannedRun(base, overlay);

        assertThat(runtime.selector()).isEqualTo("budget_by_dept");
        assertThat(Files.readString(Path.of(runtime.projectDir()).resolve(dependencyPath))).contains("upstream_budget")
            .doesNotContain("where false");
    }

    private GeneratedModelDependencyPins resolver(EvidenceJdbc jdbc) {
        when(templates.findRetiredModelTables("default", List.of(parent))).thenReturn(Map.of());
        return new GeneratedModelDependencyPins(jdbc, templates, access);
    }

    private List<Pin> freeze(GeneratedModelDependencyPins resolver) {
        return resolver.freeze("default", plan, "dev", "postgres-primary", List.of(entry()), Map.of(child, candidate));
    }

    private CandidateArtifactEntry entry() {
        String sql = "select event_date from {{ ref('budget') }}";
        return new CandidateArtifactEntry(child, 1, MODEL_HASH, 1, IMPLEMENTATION_HASH, "model.finance.budget_by_dept",
            List.of(new CandidateArtifact("models/budget_by_dept.sql", ModelRunPlanSqlCompiler.sha256(sql), sql, "MODEL", "table")));
    }

    private ResultSet root(String inputs, String role) throws SQLException {
        ResultSet row = mock(ResultSet.class);
        when(row.getObject(1, UUID.class)).thenReturn(child);
        when(row.getString(2)).thenReturn("GENERATED");
        when(row.getString(3)).thenReturn(inputs);
        when(row.getString(4)).thenReturn("{\"" + role + "\":[{\"modelSpecId\":\"" + parent + "\",\"revision\":1}]}");
        return row;
    }

    private ResultSet evidence(Pin pin) throws SQLException {
        ResultSet row = mock(ResultSet.class);
        when(row.getObject(1, UUID.class)).thenReturn(child);
        when(row.getObject(2, UUID.class)).thenReturn(pin.modelSpecId());
        when(row.getInt(3)).thenReturn(pin.modelRevision());
        when(row.getString(4)).thenReturn(pin.modelChecksum());
        when(row.getInt(5)).thenReturn(pin.implementationRevision());
        when(row.getString(6)).thenReturn(pin.implementationChecksum());
        when(row.getString(7)).thenReturn(pin.dbtUniqueId());
        return row;
    }

    private static final class EvidenceJdbc extends JdbcTemplate {
        private final ResultSet root;
        private final List<ResultSet> siblings;
        private boolean legacyLookup;

        private EvidenceJdbc(ResultSet root, List<ResultSet> siblings) {
            this.root = root;
            this.siblings = siblings;
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            boolean legacy = sql.contains("sibling.pipeline_run_group_id");
            legacyLookup |= legacy;
            List<T> result = new ArrayList<>();
            try {
                for (var row : legacy ? siblings : List.of(root)) {
                    result.add(mapper.mapRow(row, result.size()));
                }
                return result;
            } catch (SQLException e) {
                throw new AssertionError(e);
            }
        }
    }
}
