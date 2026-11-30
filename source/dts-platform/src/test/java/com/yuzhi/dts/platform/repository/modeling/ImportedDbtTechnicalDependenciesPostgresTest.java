package com.yuzhi.dts.platform.repository.modeling;

import static com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum.sha256Text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.PinnedArtifactRef;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.PlatformDbtMacrosFixture;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Budget;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Mode;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanSqlCompiler;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ImportedDbtTechnicalDependenciesPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");
    private static final String PACKAGE = "quality";
    private static final String OWNER = "biz_dwd_quality_goal_period";
    private static final String DIM = "dim_quality_goal_standard";
    private static final String STG = "stg_quality__goal";
    private static final String BASE = "stg_quality__input";
    private static final String STG_SQL = "select * from {{ ref('" + BASE + "') }}";
    private final UUID plan = UUID.randomUUID();
    private final ObjectMapper json = new ObjectMapper();
    private JdbcTemplate jdbc;
    private PlanExecutionDeploymentRepository deployments;
    private DbtScopedProjectService projects;
    @TempDir Path workspace;

    @BeforeEach
    void setUp() throws Exception {
        String schema = "quality_" + UUID.randomUUID().toString().replace("-", "");
        var admin = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        admin.execute("create schema " + schema);
        String separator = POSTGRES.getJdbcUrl().contains("?") ? "&" : "?";
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl() + separator + "currentSchema=" + schema,
            POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("""
            create table modeling_model_spec_revision (tenant_id text, model_spec_id uuid, revision int,
                content_checksum text, contract_version int);
            create table modeling_model_implementation (id uuid primary key, tenant_id text, plan_id uuid, model_spec_id uuid,
                project_key text, dbt_unique_id text, ownership text);
            create table modeling_model_implementation_revision (tenant_id text, implementation_id uuid, revision int,
                content_checksum text, ownership text, input_mode text, inputs_json jsonb);
            create table modeling_dbt_artifact (id uuid primary key default gen_random_uuid(), plan_id uuid, project_key text,
                model_spec_id uuid, revision int, model_checksum text, implementation_revision int,
                dbt_unique_id text, ownership text, artifact_key text, artifact_type text, node_kind text, status text,
                materialization text, path text, content text, content_checksum text);
            create table modeling_model_spec_import_run (id uuid primary key, tenant_id text, plan_id uuid, package_checksum text);
            create table modeling_model_spec_import_apply_attempt (id uuid primary key, run_id uuid, tenant_id text, plan_id uuid,
                status text, operation_type text not null default 'APPLY');
            create table modeling_model_spec_import_apply_result (run_id uuid, attempt_id uuid, status text, model_spec_id uuid,
                model_revision int, model_checksum text, implementation_revision int, implementation_checksum text,
                dbt_unique_id text, project_key text, artifact_count int default 0);
            """);
        deployments = new PlanExecutionDeploymentRepository(jdbc);
        Files.writeString(workspace.resolve("dbt_project.yml"), "name: quality\nversion: '1.0'\nconfig-version: 2\nprofile: quality\nmodel-paths: [models]\n");
        Files.createDirectories(workspace.resolve("models"));
        PlatformDbtMacrosFixture.install(workspace);
        var config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        projects = new DbtScopedProjectService(config, null);
    }

    @Test
    void packagesThreeNewBusinessModelsWithTheirSharedStagingOutsideTheSelectedRange() throws Exception {
        UUID run = importBatch(1);
        var roots = new ArrayList<PinnedArtifactRef>();
        for (int i = 1; i <= 8; i++) roots.add(model(run, "ncr_" + i, 1, "select 1 as id", List.of(), null));
        var dim = model(run, DIM, 1, ref(STG), List.of(STG), closure(1));
        var owner = owner(run, 1);
        roots.add(dim);
        roots.add(model(run, "biz_dws_quality_goal_level_period", 1, ref(OWNER), List.of(OWNER), null));
        roots.add(model(run, "biz_dws_quality_goal_dept_period", 1, ref(OWNER), List.of(OWNER), null));
        var externalView = new Pin(owner.modelSpecId(), owner.modelRevision(), owner.modelChecksum(),
            owner.implementationRevision(), owner.implementationChecksum(), owner.dbtUniqueId());

        var result = projects.prepareDeployment(deployments.artifactsForPins("tenant", plan, roots), List.of(externalView));

        assertThat(result.entries()).extracting(CandidateArtifactEntry::modelSpecId)
            .containsExactlyInAnyOrderElementsOf(roots.stream().map(PinnedArtifactRef::modelSpecId).toList());
        assertThat(Files.readString(Path.of(result.projectDir()).resolve(path(STG)))).contains(STG_SQL);
        assertThat(Path.of(result.projectDir()).resolve(path(BASE))).isRegularFile();
    }

    @Test
    void selectingOnlyTheDimensionRetainsTheImportedRevisionAndExecutionSettings() throws Exception {
        UUID first = importBatch(1);
        var dimV1 = model(first, DIM, 1, ref(STG), List.of(STG), closure(1));
        owner(first, 1);
        UUID next = importBatch(2);
        var dimV2 = model(next, DIM, 2, ref(STG), List.of(STG), closure(2));
        owner(next, 2);

        for (var pin : List.of(dimV1, dimV2)) {
            var entries = deployments.artifactsForPins("tenant", plan, List.of(pin));
            var project = projects.prepareDeployment(entries);
            assertThat(entries).singleElement().satisfies(entry -> {
                assertThat(entry.modelSpecId()).isEqualTo(dimV1.modelSpecId());
                assertThat(entry.artifacts()).filteredOn(artifact -> path(STG).equals(artifact.path())).singleElement()
                    .satisfies(staging -> assertThat(staging.executionSettings()).containsEntry("unique_key", "id"));
            });
            assertThat(Files.readString(Path.of(project.projectDir()).resolve(path(BASE))))
                .contains(baseSql(pin.implementationRevision()));
        }
    }

    @Test
    void laterSkippedConsumerCannotChangeTheOriginalTechnicalSql() throws Exception {
        UUID original = importBatch(1);
        var dim = model(original, DIM, 1, ref(STG), List.of(STG), closure(1));
        owner(original, 1);
        UUID next = importBatch(2);
        importResult(next, "SKIPPED", dim);
        owner(next, 2);

        var entries = deployments.artifactsForPins("tenant", plan, List.of(dim));
        assertThat(execute(entries, 1)).isEqualTo(1);
    }

    @Test
    void keepsCompleteTechnicalArtifactsAlreadyStoredOnThePinnedRootWithoutImportHistory() throws Exception {
        UUID batch = importBatch(1);
        var dim = model(batch, DIM, 1, ref(STG), List.of(STG), closure(1));
        staging(dim, 1);
        jdbc.update("delete from modeling_model_spec_import_apply_result where run_id = ?", batch);

        var entries = deployments.artifactsForPins("tenant", plan, List.of(dim));
        var project = projects.prepareDeployment(entries);
        assertThat(project.entries()).hasSize(1);
        assertThat(execute(entries, 1)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void usesExactImportEvidenceForHistoricalResultsWithoutProjectKeyOrClosureChecksum(boolean replayedCreation) throws Exception {
        UUID first = importBatch(1);
        var dim = model(first, DIM, 1, ref(STG), List.of(STG), null);
        owner(first, 1);
        jdbc.update("update modeling_model_spec_import_apply_result set project_key = null where run_id = ?", first);
        if (replayedCreation) {
            jdbc.update("update modeling_model_spec_import_apply_result set status='SKIPPED', artifact_count=3 where run_id=? and model_spec_id=?",
                first, dim.modelSpecId());
        }
        owner(importBatch(2), 2);

        var entries = deployments.artifactsForPins("tenant", plan, List.of(dim));
        assertThat(execute(entries, 1)).isEqualTo(1);
    }

    @Test
    void forwardUndoResultsCannotReplaceTheOriginalImportsOwner() throws Exception {
        UUID first = importBatch(1);
        var dim = model(first, DIM, 1, ref(STG), List.of(STG), closure(1));
        owner(first, 1);
        UUID undo = UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec_import_apply_attempt values (?, ?, 'tenant', ?, 'SUCCESS', 'FORWARD_UNDO')",
            undo, first, plan);
        var changedOwner = owner(importBatch(2), 2);
        jdbc.update("""
            update modeling_model_spec_import_apply_result set run_id=?, attempt_id=?
            where model_spec_id=? and implementation_revision=?
            """, first, undo, changedOwner.modelSpecId(), changedOwner.implementationRevision());

        assertThat(execute(deployments.artifactsForPins("tenant", plan, List.of(dim)), 1)).isEqualTo(1);
    }

    @Test
    void sharedStagingCountsOnceTowardsTheSizeOfTheDeployedProject() throws Exception {
        String sharedSql = "select 1 as id\n-- " + "x".repeat(4 * 1024 * 1024);
        var shared = new CandidateArtifact(path(STG), sha256Text(sharedSql), sharedSql, "STG", "view");
        var roots = new ArrayList<CandidateArtifactEntry>();
        for (int index = 0; index < 26; index++) {
            String name = "report_" + index;
            String sql = ref(STG);
            var model = new CandidateArtifact(path(name), sha256Text(sql), sql, "MODEL", "table");
            roots.add(new CandidateArtifactEntry(UUID.randomUUID(), 1, sha256Text(name), 1, sha256Text("implementation:" + name),
                id(name), List.of(model, shared)));
        }

        var project = projects.prepareDeployment(roots);

        assertThat(project.entries()).hasSize(26);
        Path models = Path.of(project.projectDir()).resolve("models");
        assertThat(Files.size(models.resolve(STG + ".sql"))).isGreaterThanOrEqualTo((long) sharedSql.length());
        try (var files = Files.walk(models)) {
            assertThat(files.filter(Files::isRegularFile).count()).isEqualTo(27);
        }
    }

    @Test
    void differentDeployedFilesStillCountTowardsTheProjectSizeLimit() {
        String sql = "select 1 as id\n-- " + "x".repeat(4 * 1024 * 1024);
        String checksum = sha256Text(sql);
        var roots = new ArrayList<CandidateArtifactEntry>();
        for (int index = 0; index < 26; index++) {
            String name = "report_" + index;
            var file = new CandidateArtifact(path(name), checksum, sql, "MODEL", "table");
            roots.add(new CandidateArtifactEntry(UUID.randomUUID(), 1, sha256Text(name), 1, sha256Text("implementation:" + name),
                id(name), List.of(file)));
        }

        assertThatThrownBy(() -> projects.prepareDeployment(roots))
            .isInstanceOfSatisfying(DbtScopedProjectService.ScopedProjectException.class,
                failure -> assertThat(failure.code()).isEqualTo("MATERIALIZATION_BUNDLE_TOO_LARGE"));
    }

    @Test
    void currentPlanAndPreviouslyStartedRunExecuteTheirOwnSharedSql() throws Exception {
        UUID first = importBatch(1);
        var previous = model(first, DIM, 1, ref(STG), List.of(STG), closure(1));
        owner(first, 1);
        UUID next = importBatch(2);
        var current = model(next, DIM, 2, ref(STG), List.of(STG), closure(2));
        owner(next, 2);
        UUID binding = UUID.randomUUID();
        UUID dispatch = UUID.randomUUID();
        jdbc.execute("""
            create table modeling_plan_execution_binding (id uuid,tenant_id text,plan_id uuid,version int,environment text,
                execution_target_key text,desired_scope_checksum text,desired_deployment_checksum text,deployed_checksum text,
                deployment_status text,dependency_bundle_checksum text);
            create table modeling_execution_binding_entry_snapshot (binding_id uuid,tenant_id text,plan_id uuid,environment text,
                execution_target_key text,model_spec_id uuid,model_revision int,model_checksum text,
                implementation_revision int,implementation_checksum text,dbt_unique_id text,ownership text,
                input_mode text,inputs_json jsonb,source_refs_json jsonb);
            create table modeling_execution_binding_scope_archive (tenant_id text,binding_id uuid,scope_checksum text);
            create table modeling_execution_binding_dispatch_entry_snapshot as
                select s.*, null::text as scope_checksum from modeling_execution_binding_entry_snapshot s with no data;
            create table modeling_operational_run_dispatch (id uuid,tenant_id text,binding_id uuid,binding_version int,
                execution_target_key text,target_name text,airflow_dag_id text,airflow_run_id text,
                scope_checksum text,project_bundle_checksum text);
            create table modeling_pipeline_run (id uuid,pipeline_run_group_id uuid,tenant_id text,run_purpose text,
                execution_binding_id uuid,binding_version int,plan_id uuid,environment text,target text,model_spec_id uuid,
                model_revision int,model_checksum text,implementation_revision int,implementation_checksum text,dbt_selector text);
            """);
        jdbc.update("insert into modeling_plan_execution_binding values (?,'tenant',?,2,'dev','pg','new','ok','ok','ACTIVE','bundle')",
            binding,plan);
        jdbc.update("""
            insert into modeling_execution_binding_entry_snapshot
            values (?,'tenant',?,'dev','pg',?,1,?,2,?,?,'DBT_MANAGED','GENERATED','[]','[]')
            """, binding,plan,current.modelSpecId(),current.modelChecksum(),current.implementationChecksum(),id(DIM));
        jdbc.update("insert into modeling_execution_binding_scope_archive values ('tenant',?,'old')",binding);
        jdbc.update("""
            insert into modeling_execution_binding_dispatch_entry_snapshot
            values (?,'tenant',?,'dev','pg',?,1,?,1,?,?,'DBT_MANAGED','GENERATED','[]','[]','old')
            """, binding,plan,previous.modelSpecId(),previous.modelChecksum(),previous.implementationChecksum(),id(DIM));
        jdbc.update("insert into modeling_operational_run_dispatch values (?,'tenant',?,1,'pg','dev','dag','run','old','old_bundle')",
            dispatch,binding);
        jdbc.update("""
            insert into modeling_pipeline_run values (gen_random_uuid(),?,'tenant','OPERATIONAL_RUN',?,1,?,'dev','dev',
                ?,1,?,1,?,?)
            """, dispatch,binding,plan,previous.modelSpecId(),previous.modelChecksum(),previous.implementationChecksum(),DIM);

        var planEntries = new ModelRunPlanRepository(jdbc,json).scope("tenant",plan,binding).entries();
        var historicalEntries = new PlanOperationalRunRepository(jdbc).loadScope(dispatch).entries();
        assertThat(execute(planEntries, 2)).isEqualTo(2);
        assertThat(execute(historicalEntries, 1)).isEqualTo(1);
    }

    private int execute(List<CandidateArtifactEntry> entries, int version) {
        var request = new Request(version, Mode.INITIALIZE, List.of(), null, new Budget(100, 100, BigDecimal.TEN, 60, 1));
        var queries = ModelRunPlanSqlCompiler.compile(entries, List.of(), request);
        assertThat(queries).hasSize(1);
        return jdbc.queryForObject(queries.getFirst().sql(), Integer.class);
    }

    @Test
    void missingSqlForThePinnedTechnicalNodeReportsBothTheConsumerAndDependency() throws Exception {
        UUID first = importBatch(1);
        var dim = model(first, DIM, 1, ref(STG), List.of(STG), closure(1));
        owner(first, 1);
        jdbc.update("delete from modeling_dbt_artifact where path=? and artifact_type='SQL'", path(STG));
        owner(importBatch(2), 2);

        assertThatThrownBy(() -> deployments.artifactsForPins("tenant", plan, List.of(dim)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT);
                assertThat(failure.getMessage()).contains(DIM, STG);
            });
    }

    @Test
    void rejectsConflictingSettingsForTheSameTechnicalSqlWithinThePinnedImport() throws Exception {
        UUID batch = importBatch(1);
        var dim = model(batch, DIM, 1, ref(STG), List.of(STG), closure(1));
        owner(batch, 1);
        var duplicate = model(batch, "dwd_duplicate", 1, ref(STG), List.of(STG), closure(1));
        node(duplicate, STG, "STG", "view", STG_SQL, List.of(BASE), "{\"unique_key\":\"other_id\"}");

        assertThatThrownBy(() -> deployments.artifactsForPins("tenant", plan, List.of(dim)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT);
                assertThat(failure.getMessage()).contains(DIM, STG);
            });
    }

    @Test
    void structureBuildAttachesSharedStagingAndCustomMacroWithoutOwnerInCandidate() throws Exception {
        String customMacro = "{% macro quality_one(x) %}({{ x }}){% endmacro %}\n";
        String legacyPlatformMacro = "{% macro parse_numeric_safe(expr) %}{% set n = 1 %}{{ expr }}{% endmacro %}\n";
        String dimSql = "select {{ quality_one('id') }} as id from {{ ref('" + STG + "') }}";
        var closureEntries = new TreeMap<String, String>();
        closureEntries.put(id(STG), sha256Text(STG_SQL));
        closureEntries.put(id(BASE), sha256Text(baseSql(1)));
        closureEntries.put(macroId("quality_one"), sha256Text(customMacro));
        closureEntries.put(macroId("parse_numeric_safe"), sha256Text(legacyPlatformMacro));
        String expectedClosure = closureOf(closureEntries);

        UUID run = importBatch(1);
        var dim = modelWithRawDeps(run, DIM, 1, dimSql,
            List.of(id(STG), macroId("quality_one"), macroId("parse_numeric_safe")), expectedClosure);
        var owner = modelWithRawDeps(run, OWNER, 1, ref(STG),
            List.of(id(STG), macroId("quality_one"), macroId("parse_numeric_safe")), expectedClosure);
        staging(owner, 1);
        macroNode(owner, "quality_one", "macros/quality_one.sql", customMacro, List.of());
        macroNode(owner, "parse_numeric_safe", "macros/parse_numeric_safe.sql", legacyPlatformMacro, List.of());

        // 1) Deployment & run-plan compiler receive custom macro and skip legacy platform macro copy
        var deployed = deployments.artifactsForPins("tenant", plan, List.of(dim));
        assertThat(deployed).singleElement().satisfies(entry -> {
            assertThat(entry.artifacts()).extracting(CandidateArtifact::path)
                .contains(path(STG), path(BASE), "macros/quality_one.sql")
                .doesNotContain("macros/parse_numeric_safe.sql");
        });
        assertThat(execute(deployed, 1)).isEqualTo(1);
        var deployedProject = projects.prepareDeployment(deployed);
        assertThat(Path.of(deployedProject.projectDir()).resolve("macros/quality_one.sql")).isRegularFile();

        // 2) Structure build scope for consumer alone attaches shared STG + custom macro without breaking entry checksum
        jdbc.execute("""
            create table modeling_model_release_candidate (id uuid, tenant_id text, plan_id uuid, version int,
                execution_target_key text, origin text);
            create table modeling_model_release_candidate_entry (id uuid, tenant_id text, candidate_id uuid,
                model_spec_id uuid, revision int, checksum text, implementation_id uuid, implementation_revision int,
                implementation_checksum text, implementation_mode text, dbt_unique_id text, target_identifier text,
                artifact_bundle_checksum text, dependency_snapshot_checksum text);
            create table modeling_pipeline_run (id uuid, tenant_id text, pipeline_run_group_id uuid, run_purpose text,
                release_candidate_id uuid, release_candidate_version int, release_candidate_entry_id uuid,
                model_spec_id uuid, model_revision int, model_checksum text,
                implementation_revision int, implementation_checksum text, artifact_bundle_checksum text);
            """);
        jdbc.execute("alter table modeling_model_spec_revision add column snapshot_json jsonb");
        jdbc.update("update modeling_model_spec_revision set snapshot_json = '{\"fields\":[{\"name\":\"id\"}]}'::jsonb where model_spec_id = ?",
            dim.modelSpecId());
        UUID candidateId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        UUID runRowId = UUID.randomUUID();
        UUID dimImplId = UUID.nameUUIDFromBytes(("implementation:" + DIM).getBytes(StandardCharsets.UTF_8));
        String entryChecksum = buildDigest(List.of(id(DIM) + ":SQL", path(DIM), sha256Text(dimSql)));
        String depChecksum = sha256Text("deps:" + DIM);
        String groupChecksum = buildDigest(List.of(dim.modelSpecId().toString(), entryChecksum, depChecksum));
        jdbc.update("insert into modeling_model_release_candidate values (?,'tenant',?,1,'pg','STRUCTURE_BUILD')",
            candidateId, plan);
        jdbc.update("""
            insert into modeling_model_release_candidate_entry values (?,?,?, ?,1,?, ?,1, ?, 'DBT_MANAGED', ?, ?, ?, ?)
            """, entryId, "tenant", candidateId, dim.modelSpecId(), dim.modelChecksum(), dimImplId, dim.implementationChecksum(),
            id(DIM), DIM, entryChecksum, depChecksum);
        jdbc.update("""
            insert into modeling_pipeline_run values (?,'tenant',?,'RELEASE_BUILD', ?,1,?, ?,1,?, 1,?, ?)
            """, runRowId, groupId, candidateId, entryId, dim.modelSpecId(), dim.modelChecksum(),
            dim.implementationChecksum(), groupChecksum);

        var buildRepo = new ModelMaterializationBuildRepository(jdbc, json, new ModelMaterializationProperties());
        var scope = buildRepo.loadCandidateBuildScope("tenant", groupId);
        assertThat(scope.entries()).singleElement().satisfies(entry ->
            assertThat(entry.artifacts()).extracting(ModelMaterializationBuildRepository.BuildArtifact::path)
                .contains(path(DIM), path(STG), path(BASE), "macros/quality_one.sql")
                .doesNotContain("macros/parse_numeric_safe.sql")
        );
        // The run-empty selection must build the attached STG view too; the ephemeral input is inlined.
        assertThat(new ModelMaterializationDispatchRepository(jdbc).technicalNodes("tenant", candidateId))
            .containsExactly(STG);
        var structureArtifacts = scope.entries().stream().map(e -> new CandidateArtifactEntry(
            e.modelSpecId(), e.modelRevision(), e.modelChecksum(), e.implementationRevision(),
            e.implementationChecksum(), e.dbtUniqueId(),
            e.artifacts().stream().map(a -> new CandidateArtifact(
                a.path(), a.contentChecksum(), a.content(), a.nodeKind(), a.materialization(), a.executionSettings()
            )).toList()
        )).toList();
        var structureProject = projects.prepareCandidate(structureArtifacts, CandidateOrigin.STRUCTURE_BUILD);
        assertThat(Path.of(structureProject.projectDir()).resolve(path(STG))).isRegularFile();
        assertThat(Path.of(structureProject.projectDir()).resolve(path(BASE))).isRegularFile();
        assertThat(Path.of(structureProject.projectDir()).resolve("macros/quality_one.sql")).isRegularFile();
    }

    @Test
    void sharedStagingDedupInScopedProjectSurvivesUnnormalizedFieldsAndExtraSettings() throws Exception {
        String sharedSql = "select 1 as id\n-- " + "x".repeat(4 * 1024 * 1024);
        var firstShared = new CandidateArtifact("./" + path(STG), sha256Text(sharedSql), sharedSql,
            " stg ", "VIEW", Map.of("unique_key", "id", "extra_ignored", "a"));
        var secondShared = new CandidateArtifact(path(STG), sha256Text(sharedSql), sharedSql,
            "STG", "view", Map.of("unique_key", "id", "extra_ignored", "b"));
        var roots = new ArrayList<CandidateArtifactEntry>();
        for (int index = 0; index < 26; index++) {
            String name = "report_" + index;
            String sql = ref(STG);
            var model = new CandidateArtifact(path(name), sha256Text(sql), sql, "MODEL", "table");
            roots.add(new CandidateArtifactEntry(UUID.randomUUID(), 1, sha256Text(name), 1, sha256Text("implementation:" + name),
                id(name), List.of(model, index % 2 == 0 ? firstShared : secondShared)));
        }

        var project = projects.prepareDeployment(roots);

        assertThat(project.entries()).hasSize(26);
        assertThat(Files.readString(Path.of(project.projectDir()).resolve(path(STG)))).contains(sharedSql);
    }

    @Test
    void rejectsConflictingSharedStagingAcrossTwoPinnedRootsInSameDeployment() throws Exception {
        UUID first = importBatch(1);
        var consumerA = model(first, DIM, 1, ref(STG), List.of(STG), closure(1));
        owner(first, 1);
        UUID second = importBatch(2);
        var consumerB = model(second, "dim_quality_goal_other", 1, ref(STG), List.of(STG), closure(2));
        owner(second, 2);

        assertThatThrownBy(() -> deployments.artifactsForPins("tenant", plan, List.of(consumerA, consumerB)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT);
                assertThat(failure.getMessage()).contains(path(BASE));
            });
    }

    @Test
    void corruptedDependencyJsonRaisesDomainConflictInsteadOfSqlException() throws Exception {
        UUID batch = importBatch(1);
        var dim = model(batch, DIM, 1, ref(STG), List.of(STG), closure(1));
        owner(batch, 1);

        // Corrupt intermediate STG dependency JSON to a non-array JSON object
        String badIntermediate = "{\"not\":\"array\"}";
        jdbc.update("update modeling_dbt_artifact set content=?, content_checksum=? where path=? and artifact_type='DEPENDENCY'",
            badIntermediate, sha256Text(badIntermediate), path(STG) + "#dependency");
        assertThatThrownBy(() -> deployments.artifactsForPins("tenant", plan, List.of(dim)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure ->
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT));

        // Corrupt root dependency JSON to invalid syntax
        String brokenRoot = "{broken-json";
        jdbc.update("update modeling_dbt_artifact set content=?, content_checksum=? where model_spec_id=? and artifact_type='DEPENDENCY'",
            brokenRoot, sha256Text(brokenRoot), dim.modelSpecId());
        assertThatThrownBy(() -> deployments.artifactsForPins("tenant", plan, List.of(dim)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure ->
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT));
    }

    @Test
    void resolvesDiamondTechnicalGraphAndRejectsDeletedOwnerWhenClosureIsPinned() throws Exception {
        String stgA = "stg_quality__left";
        String stgB = "stg_quality__right";
        String stgASql = "select id from {{ ref('" + BASE + "') }}";
        String stgBSql = "select id from {{ ref('" + BASE + "') }}";
        String dimSql = "select l.id from {{ ref('" + stgA + "') }} l join {{ ref('" + stgB + "') }} r on l.id = r.id";
        var closureEntries = new TreeMap<String, String>();
        closureEntries.put(id(stgA), sha256Text(stgASql));
        closureEntries.put(id(stgB), sha256Text(stgBSql));
        closureEntries.put(id(BASE), sha256Text(baseSql(7)));
        String expectedClosure = closureOf(closureEntries);

        UUID batch = importBatch(1);
        var dim = model(batch, DIM, 1, dimSql, List.of(stgA, stgB), expectedClosure);
        var owner = model(batch, OWNER, 1, dimSql, List.of(stgA, stgB), expectedClosure);
        node(owner, stgA, "STG", "view", stgASql, List.of(BASE), "{}");
        node(owner, stgB, "STG", "view", stgBSql, List.of(BASE), "{}");
        node(owner, BASE, "EPHEMERAL", "ephemeral", baseSql(7), List.of(), "{}");

        var resolved = deployments.artifactsForPins("tenant", plan, List.of(dim));
        assertThat(execute(resolved, 1)).isEqualTo(7);

        // Deleting the owner removes its technical artifacts and triggers a closure conflict on the consumer
        jdbc.update("delete from modeling_dbt_artifact where model_spec_id = ?", owner.modelSpecId());
        jdbc.update("delete from modeling_model_spec_import_apply_result where model_spec_id = ?", owner.modelSpecId());
        assertThatThrownBy(() -> deployments.artifactsForPins("tenant", plan, List.of(dim)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT);
                assertThat(failure.getMessage()).contains(DIM);
            });
    }

    @Test
    void rejectsSpoofedPlatformMacroDirectoryInImportedDependencies() throws Exception {
        String evilMacro = "{% macro dts_evil() %}1{% endmacro %}\n";
        var closureEntries = new TreeMap<String, String>();
        closureEntries.put(macroId("dts_evil"), sha256Text(evilMacro));
        UUID batch = importBatch(1);
        var dim = modelWithRawDeps(batch, DIM, 1, "select 1 as id", List.of(macroId("dts_evil")), closureOf(closureEntries));
        var owner = modelWithRawDeps(batch, OWNER, 1, "select 1 as id", List.of(macroId("dts_evil")), closureOf(closureEntries));
        macroNode(owner, "dts_evil", "macros/dts_platform/dts_evil.sql", evilMacro, List.of());

        assertThatThrownBy(() -> deployments.artifactsForPins("tenant", plan, List.of(dim)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT);
                assertThat(failure.getMessage()).contains("dts_evil");
            });
    }

    private PinnedArtifactRef modelWithRawDeps(UUID run, String name, int version, String sql, List<String> rawDeps, String closure)
        throws Exception {
        UUID model = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
        UUID implementation = UUID.nameUUIDFromBytes(("implementation:" + name).getBytes(StandardCharsets.UTF_8));
        var pin = new PinnedArtifactRef(model, 1, sha256Text(name), version, sha256Text(name + version), id(name));
        if (version == 1) {
            jdbc.update("insert into modeling_model_spec_revision (tenant_id, model_spec_id, revision, content_checksum, contract_version) values ('tenant', ?, 1, ?, 2)",
                model, pin.modelChecksum());
            jdbc.update("insert into modeling_model_implementation values (?, 'tenant', ?, ?, ?, ?, 'DBT_MANAGED')",
                implementation, plan, model, PACKAGE, id(name));
        }
        var config = new LinkedHashMap<String, Object>(Map.of("projectKey", PACKAGE, "dbtUniqueId", id(name),
            "resourcePath", path(name), "effectiveSqlChecksum", sha256Text(sql)));
        if (closure != null) config.put("technicalClosureChecksum", closure);
        jdbc.update("insert into modeling_model_implementation_revision values ('tenant', ?, ?, ?, 'DBT_MANAGED', 'GENERATED', ?::jsonb)",
            implementation, version, pin.implementationChecksum(), json.writeValueAsString(List.of(Map.of("generatorType", "DBT", "config", config))));
        importResult(run, version == 1 ? "CREATED" : "UPDATED", pin);
        rawNode(pin, id(name), "MODEL", name.equals(OWNER) ? "view" : "table", path(name), sql, rawDeps, "{}");
        return pin;
    }

    private void macroNode(PinnedArtifactRef owner, String macroName, String macroPath, String sql, List<String> rawDeps)
        throws Exception {
        rawNode(owner, macroId(macroName), "STG", "view", macroPath, sql, rawDeps, "{}");
    }

    private void rawNode(PinnedArtifactRef owner, String uniqueId, String kind, String materialization, String nodePath,
                         String sql, List<String> rawDeps, String config) throws Exception {
        rawArtifact(owner, uniqueId, kind, materialization, "SQL", nodePath, sql);
        rawArtifact(owner, uniqueId, kind, materialization, "CONFIG", nodePath + "#config", config);
        rawArtifact(owner, uniqueId, kind, materialization, "DEPENDENCY", nodePath + "#dependency", json.writeValueAsString(rawDeps));
    }

    private void rawArtifact(PinnedArtifactRef owner, String uniqueId, String kind, String materialization, String type,
                             String artifactPath, String content) {
        jdbc.update("""
            insert into modeling_dbt_artifact (plan_id,project_key,model_spec_id,revision,model_checksum,implementation_revision,
                 dbt_unique_id,ownership,artifact_key,artifact_type,node_kind,status,materialization,path,content,content_checksum)
            values (?,?,?,?,?,?,?,'DBT_MANAGED',?,?,?,?,?,?,?,?)
            """, plan, PACKAGE, owner.modelSpecId(), 1, owner.modelChecksum(), owner.implementationRevision(), uniqueId,
            uniqueId + ":" + type, type, kind, kind.equals("MODEL") ? "COMPILED" : "IMPORTED", materialization, artifactPath, content, sha256Text(content));
    }

    private static String buildDigest(List<String> parts) {
        return sha256Text(String.join("\u0000", parts) + "\u0000");
    }

    private static String closureOf(TreeMap<String, String> entries) {
        StringBuilder sb = new StringBuilder();
        entries.forEach((k, v) -> sb.append(k).append('=').append(v).append('\n'));
        return sha256Text(sb.toString());
    }

    private static String macroId(String name) { return "macro." + PACKAGE + "." + name; }

    private UUID importBatch(int version) {
        UUID run = UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec_import_run values (?, 'tenant', ?, ?)", run, plan, sha256Text("package" + version));
        jdbc.update("insert into modeling_model_spec_import_apply_attempt (id,run_id,tenant_id,plan_id,status) values (?, ?, 'tenant', ?, 'SUCCESS')", run, run, plan);
        return run;
    }

    private PinnedArtifactRef owner(UUID run, int version) throws Exception {
        var owner = model(run, OWNER, version, ref(STG), List.of(STG), closure(version));
        staging(owner, version);
        return owner;
    }

    private void staging(PinnedArtifactRef root, int version) throws Exception {
        node(root, STG, "STG", "view", STG_SQL, List.of(BASE), "{\"unique_key\":\"id\"}");
        node(root, BASE, "EPHEMERAL", "ephemeral", baseSql(version), List.of(), "{}");
    }

    private PinnedArtifactRef model(UUID run, String name, int version, String sql, List<String> dependencies, String closure)
        throws Exception {
        UUID model = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
        UUID implementation = UUID.nameUUIDFromBytes(("implementation:" + name).getBytes(StandardCharsets.UTF_8));
        var pin = new PinnedArtifactRef(model, 1, sha256Text(name), version, sha256Text(name + version), id(name));
        if (version == 1) {
            jdbc.update("insert into modeling_model_spec_revision values ('tenant', ?, 1, ?, 2)", model, pin.modelChecksum());
            jdbc.update("insert into modeling_model_implementation values (?, 'tenant', ?, ?, ?, ?, 'DBT_MANAGED')",
                implementation, plan, model, PACKAGE, id(name));
        }
        var config = new LinkedHashMap<String, Object>(Map.of("projectKey", PACKAGE, "dbtUniqueId", id(name),
            "resourcePath", path(name), "effectiveSqlChecksum", sha256Text(sql)));
        if (closure != null) config.put("technicalClosureChecksum", closure);
        jdbc.update("insert into modeling_model_implementation_revision values ('tenant', ?, ?, ?, 'DBT_MANAGED', 'GENERATED', ?::jsonb)",
            implementation, version, pin.implementationChecksum(), json.writeValueAsString(List.of(Map.of("generatorType", "DBT", "config", config))));
        importResult(run, version == 1 ? "CREATED" : "UPDATED", pin);
        node(pin, name, "MODEL", name.equals(OWNER) ? "view" : "table", sql, dependencies, "{}");
        return pin;
    }

    private void importResult(UUID run, String status, PinnedArtifactRef pin) {
        jdbc.update("""
            insert into modeling_model_spec_import_apply_result (run_id, attempt_id, status, model_spec_id, model_revision,
                model_checksum, implementation_revision, implementation_checksum, dbt_unique_id, project_key)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            run, run, status, pin.modelSpecId(), pin.modelRevision(), pin.modelChecksum(),
            pin.implementationRevision(), pin.implementationChecksum(), pin.dbtUniqueId(), PACKAGE);
    }

    private void node(PinnedArtifactRef owner, String name, String kind, String materialization, String sql, List<String> dependencies,
                      String config) throws Exception {
        artifact(owner, name, kind, materialization, "SQL", path(name), sql);
        artifact(owner, name, kind, materialization, "CONFIG", path(name) + "#config", config);
        artifact(owner, name, kind, materialization, "DEPENDENCY", path(name) + "#dependency",
            json.writeValueAsString(dependencies.stream().map(ImportedDbtTechnicalDependenciesPostgresTest::id).toList()));
    }

    private void artifact(PinnedArtifactRef owner, String name, String kind, String materialization, String type, String path, String content) {
        jdbc.update("""
            insert into modeling_dbt_artifact (plan_id,project_key,model_spec_id,revision,model_checksum,implementation_revision,
                 dbt_unique_id,ownership,artifact_key,artifact_type,node_kind,status,materialization,path,content,content_checksum)
            values (?,?,?,?,?,?,?,'DBT_MANAGED',?,?,?,?,?,?,?,?)
            """, plan, PACKAGE, owner.modelSpecId(), 1, owner.modelChecksum(), owner.implementationRevision(), id(name),
            id(name) + ":" + type, type, kind, kind.equals("MODEL") ? "COMPILED" : "IMPORTED", materialization, path, content, sha256Text(content));
    }

    private static String closure(int version) {
        return sha256Text(id(STG) + "=" + sha256Text(STG_SQL) + "\n" + id(BASE) + "=" + sha256Text(baseSql(version)) + "\n");
    }
    private static String ref(String name) { return "select * from {{ ref('" + name + "') }}"; }
    private static String baseSql(int version) { return "select " + version + " as id"; }
    private static String path(String name) { return "models/" + name + ".sql"; }
    private static String id(String name) { return "model." + PACKAGE + "." + name; }
}
