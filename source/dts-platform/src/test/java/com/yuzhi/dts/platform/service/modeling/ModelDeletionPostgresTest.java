package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.ApplicationProperties;
import com.yuzhi.dts.platform.config.LiquibaseConfiguration;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import java.sql.DriverManager;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ModelDeletionPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");
    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private final UUID model = UUID.randomUUID(), kept = UUID.randomUUID(), plan = UUID.randomUUID();
    private final UUID binding = UUID.randomUUID(), candidate = UUID.randomUUID(), entry = UUID.randomUUID();
    private final UUID run = UUID.randomUUID(), lease = UUID.randomUUID(), dispatch = UUID.randomUUID();

    @BeforeEach
    void schema() throws Exception {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(source);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        jdbc.execute("drop schema public cascade; create schema public");
        try (var fixture = getClass().getResourceAsStream("/modeling/model-delete-schema.sql")) {
            jdbc.execute(new String(fixture.readAllBytes(), StandardCharsets.UTF_8));
        }
        // The shared STG check reads which model stores each technical file and what each model reads.
        jdbc.execute("alter table modeling_dbt_artifact add column plan_id uuid, add column project_key text, add column dbt_unique_id text,"
            + " add column artifact_type text, add column node_kind text, add column status text, add column revision int, add column content text");
        jdbc.execute("""
            alter table modeling_materialization_dispatch add column runtime_consumed_at timestamptz;
            alter table modeling_materialization_dispatch add constraint ck_modeling_materialization_dispatch_lease_pair
                check ((profile_lease_id is null and runtime_consumed_at is null)
                    or (profile_lease_id is not null and runtime_consumed_at is not null));
            alter table modeling_plan_execution_binding add column dependency_bundle_checksum varchar(64), add column plan_id uuid;
            alter table modeling_plan_execution_binding add column environment text default 'dev', add column execution_target_key text default 'pg';
            alter table modeling_model_release_candidate add column plan_id uuid, add column environment text, add column execution_target_key text;
            alter table modeling_physical_relation_observation add column release_candidate_id uuid, add column actual_type text, add column verified boolean;
            alter table modeling_plan_execution_binding_entry add column id uuid, add column model_revision int,
                add column model_checksum text, add column implementation_revision int, add column implementation_checksum text,
                add column dbt_unique_id text, add column target_identifier text;
            """);
        // Every released version of the deletion function, in master changelog order.
        for (String changelog : java.util.List.of("20261117_03_model_delete.xml", "20261121_01_model_delete_cleanup_product_members.xml",
                "20261130_02_model_delete_shared_staging.xml", "20261201_01_execution_binding_views.xml", "20261201_02_pending_binding_view_scope.xml",
                "20261202_01_model_delete_shared_dispatch.xml")) {
            try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                 var migration = new Liquibase("config/liquibase/changelog/" + changelog, new ClassLoaderResourceAccessor(),
                     DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
                migration.update(new Contexts(), new LabelExpression());
            }
        }
        jdbc.update("insert into modeling_warehouse_plan values (?, 'tenant')",plan);
        for (UUID id : java.util.List.of(model, kept)) {
            jdbc.update("insert into modeling_model_spec(id,tenant_id,plan_id,status) values (?,'tenant',?,'PUBLISHED')",id,plan);
            jdbc.update("insert into modeling_model_spec_revision values (?,'tenant',1)",id);
        }
    }

    private String delete(UUID... ids) {
        return jdbc.queryForObject("select modeling_delete_models('tenant',?::uuid[])::text",String.class,
            (Object) java.util.Arrays.stream(ids).map(UUID::toString).toArray(String[]::new));
    }

    private int count(String table) { return jdbc.queryForObject("select count(*) from " + table,Integer.class); }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "prod", "no-liquibase"})
    void missingHistoricalBundleCanBeResyncedAfterLiquibaseStartup(String profile) throws Exception {
        String checksum = "f".repeat(64);
        jdbc.update("""
            insert into modeling_plan_execution_binding(id,tenant_id,plan_id,dag_id,dependency_bundle_checksum)
            values (?,'tenant',?,'existing_quality_task',?)
            """, binding,plan,checksum);
        jdbc.update("insert into modeling_binding_view_import values (?,?)", binding,checksum);
        var env = new MockEnvironment();
        env.setActiveProfiles(profile);
        var migrations = new LiquibaseConfiguration(env);
        var properties = new LiquibaseProperties();
        properties.setEnabled(false); // This schema has already been migrated.
        var sources = new StaticListableBeanFactory();
        sources.addBean("dataSource", jdbc.getDataSource());
        var scheduled = new AtomicReference<Runnable>();
        migrations.liquibase(scheduled::set, properties, new StaticListableBeanFactory().getBeanProvider(DataSource.class),
            sources.getBeanProvider(DataSource.class), new ApplicationProperties(), new DataSourceProperties()).afterPropertiesSet();

        var projects = mock(DbtScopedProjectService.class);
        when(projects.hasWorkspace()).thenReturn(true);
        when(projects.verifyCandidateProject(checksum)).thenThrow(new DbtScopedProjectService.ScopedProjectException(
            "MATERIALIZATION_BUNDLE_MISSING", "package directory missing"));
        var deployments = new PlanExecutionDeploymentRepository(jdbc);
        var importer = new LegacyBindingViewImporter(deployments, projects, migrations);
        var started = CompletableFuture.runAsync(() -> importer.run(null));
        if (profile.equals("dev")) {
            assertThat(scheduled.get()).isNotNull();
            try {
                assertThatThrownBy(() -> started.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            } finally {
                scheduled.get().run();
            }
        } else {
            assertThat(scheduled.get()).isNull();
        }
        started.get(5, TimeUnit.SECONDS);
        org.mockito.Mockito.verify(projects).verifyCandidateProject(checksum);
        assertThat(deployments.pendingViewImports()).hasSize(1);
        // Only views historically verified in this task's environment and target might be hidden in the missing manifest.
        jdbc.update("insert into modeling_model_release_candidate values (?,'tenant',?,'dev','pg')",candidate,plan);
        jdbc.update("insert into modeling_physical_relation_observation(tenant_id,model_spec_id,release_candidate_id,actual_type,verified) "
            + "values ('tenant',?,?,'VIEW',true)",model,candidate);
        UUID otherTarget = UUID.randomUUID();
        jdbc.update("insert into modeling_model_release_candidate values (?,'tenant',?,'dev','other')",otherTarget,plan);
        jdbc.update("insert into modeling_physical_relation_observation(tenant_id,model_spec_id,release_candidate_id,actual_type,verified) "
            + "values ('tenant',?,?,'VIEW',true)",kept,otherTarget);
        assertThat(deployments.pendingResyncMembers("tenant",plan,binding)).contains(List.of(model));
        assertThat(previewDelete(kept)).contains("\"taskCount\": 0");
        assertThatThrownBy(() -> previewDelete(model)).hasMessageContaining("MODEL_SPEC_DELETE_TASK_SCOPE_PENDING");
        assertThatThrownBy(() -> delete(model)).hasMessageContaining("MODEL_SPEC_DELETE_TASK_SCOPE_PENDING");
        var view = new PlanningViewMember(model,"质量目标","goal_period",1,"a".repeat(64),1,"b".repeat(64),"c".repeat(64));
        transaction.executeWithoutResult(status -> deployments.replaceBindingViews("tenant",binding,List.of(view)));
        assertThat(deployments.pendingViewImports()).isEmpty();
        assertThat(deployments.bindingViews("tenant",binding)).containsExactly(view);
    }

    private String previewDelete(UUID id) {
        return jdbc.queryForObject("select modeling_delete_models('tenant',array[?]::uuid[],false)::text",String.class,id);
    }

    @Test
    void validLegacyManifestSurvivesDatabaseLockFailureAndIsProtectedUntilRecovery(@org.junit.jupiter.api.io.TempDir java.nio.file.Path project)
        throws Exception {
        String checksum = "f".repeat(64);
        jdbc.update("""
            insert into modeling_plan_execution_binding(id,tenant_id,plan_id,dag_id,dependency_bundle_checksum)
            values (?,'tenant',?,'quality_task',?)
            """,binding,plan,checksum);
        jdbc.update("""
            insert into modeling_plan_execution_binding_entry(tenant_id,binding_id,model_spec_id,id,model_revision,model_checksum)
            values ('tenant',?,?,?,1,repeat('a',64))
            """,binding,kept,entry);
        jdbc.execute("""
            alter table modeling_model_spec_revision add column snapshot_json jsonb default '{}',
                add column content_checksum text default repeat('a',64), add column contract_version int default 2;
            create view modeling_execution_binding_entry_snapshot as select e.*, b.plan_id,
                'LEGACY_RELEASE'::text as publication_kind, e.published_release_id as publication_id
                from modeling_plan_execution_binding_entry e join modeling_plan_execution_binding b on b.id=e.binding_id;
            """);
        jdbc.update("insert into modeling_binding_view_import(binding_id,bundle_checksum) values (?,?)",binding,checksum);
        var physicalView = new PlanningViewMember(model,"独立视图","goal",1,"a".repeat(64),1,"b".repeat(64),"c".repeat(64));
        PlanningViewMember.write(project,List.of(physicalView));

        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
        var settings = new java.util.Properties();
        settings.setProperty("options","-c lock_timeout=200ms");
        source.setConnectionProperties(settings);
        var deployments = new PlanExecutionDeploymentRepository(new JdbcTemplate(source));
        var projects = mock(DbtScopedProjectService.class);
        when(projects.hasWorkspace()).thenReturn(true);
        when(projects.verifyCandidateProject(checksum)).thenReturn(project);
        var importer = new LegacyBindingViewImporter(deployments,projects,mock(LiquibaseConfiguration.class));
        try (var holder = source.getConnection(); var lock = holder.prepareStatement(
            "select id from modeling_plan_execution_binding where id=? for update")) {
            holder.setAutoCommit(false);
            lock.setObject(1,binding);
            lock.executeQuery().close();
            assertThatThrownBy(() -> importer.run(null)).isInstanceOfSatisfying(org.springframework.dao.DataAccessException.class,
                failure -> assertThat(((java.sql.SQLException)failure.getMostSpecificCause()).getSQLState()).isEqualTo("55P03"));
            holder.rollback();
        }
        assertThat(deployments.pendingViewImports()).hasSize(1);
        assertThat(deployments.storedBindingViews("tenant",binding)).isEmpty();
        assertThatThrownBy(() -> deployments.fixedScope("tenant",plan,binding)).isInstanceOfSatisfying(ModelSpecException.class,
            failure -> assertThat(failure.code()).isEqualTo("MODEL_PLAN_BINDING_SCOPE_INCOMPLETE"));
        assertThatThrownBy(() -> previewDelete(model)).hasMessageContaining("MODEL_SPEC_DELETE_TASK_SCOPE_PENDING");
        assertThatThrownBy(() -> delete(model)).hasMessageContaining("MODEL_SPEC_DELETE_TASK_SCOPE_PENDING");
        assertThat(deployments.pendingResyncMembers("tenant",plan,binding).orElseThrow()).containsExactlyInAnyOrder(model,kept);
        importer.run(null);
        assertThat(deployments.pendingViewImports()).isEmpty();
        assertThat(deployments.fixedScope("tenant",plan,binding)).extracting(PlanExecutionDeploymentRepository.FixedScopeEntry::modelSpecId)
            .containsExactlyInAnyOrder(kept,model);
        assertThat(previewDelete(model)).contains("\"taskCount\": 1");
    }

    @Test
    void importsOnlyTheBoundManifestAndIncludesItsLeafViewInDeletionPreviewAndRunProtection() {
        var deployments = new com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository(jdbc);
        var checksum = "f".repeat(64);
        jdbc.update("""
            insert into modeling_plan_execution_binding(id,tenant_id,plan_id,dag_id,dependency_bundle_checksum)
            values (?,'tenant',?,'existing_quality_task',?)
            """, binding,plan,checksum);
        jdbc.update("insert into modeling_plan_execution_binding_entry(tenant_id,binding_id,model_spec_id) values ('tenant',?,?)",binding,kept);
        jdbc.update("insert into modeling_binding_view_import values (?,?)",binding,checksum);
        var oldView = new PlanningViewMember(model, "质量目标", "goal_period", 2,"a".repeat(64),3,"b".repeat(64),"c".repeat(64));
        var pending = deployments.pendingViewImports().getFirst();
        transaction.executeWithoutResult(status -> deployments.importBindingViews(pending,List.of(oldView)));
        assertThat(deployments.bindingViews("tenant",binding)).containsExactly(oldView);
        assertThat(deployments.bindingViews("other",binding)).isEmpty();
        assertThat(deployments.pendingViewImports()).isEmpty();
        // A second process holding the pre-sync import request cannot erase the new binding members.
        transaction.executeWithoutResult(status -> deployments.importBindingViews(pending,List.of()));
        assertThat(deployments.bindingViews("tenant",binding)).containsExactly(oldView);
        assertThat(jdbc.queryForObject("select modeling_delete_models('tenant',array[?]::uuid[],false)::text",String.class,model))
            .contains("\"taskCount\": 1");
        jdbc.update("insert into modeling_operational_run_dispatch values ('tenant',?,null,'SUBMITTED')",binding);
        assertThatThrownBy(() -> delete(model)).hasMessageContaining("MODEL_SPEC_DELETE_RUNNING");
        jdbc.update("update modeling_operational_run_dispatch set status='COMPLETED'");
        assertThat(delete(model)).contains("\"taskCount\": 1");
        assertThat(deployments.bindingViews("tenant",binding)).isEmpty();
        assertThat(jdbc.queryForObject("select id from modeling_model_spec",UUID.class)).isEqualTo(kept);
    }

    @Test
    void deletesPublishedHistorySharedTasksAndCircularRevisionsButKeepsOtherModelAndPhysicalTable() {
        UUID implementation = UUID.randomUUID(), publication = UUID.randomUUID();
        transaction.executeWithoutResult(status -> {
            jdbc.update("insert into modeling_model_implementation(id,tenant_id,model_spec_id,implementation_revision) values (?,'tenant',?,1)",implementation,model);
            jdbc.update("insert into modeling_model_implementation_revision values ('tenant',?,1)",implementation);
        });
        jdbc.update("insert into modeling_model_definition_event values (?,'tenant',?,?,?)",publication,model,publication,publication);
        jdbc.update("insert into modeling_model_release_candidate values (?,'tenant')",candidate);
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,'tenant',?,?,?)",entry,candidate,model,implementation);
        jdbc.update("insert into modeling_plan_execution_binding(id,tenant_id,dag_id) values (?,'tenant',?)",binding,"dts_plan_"+binding.toString().replace("-",""));
        jdbc.update("insert into modeling_plan_execution_binding_entry values ('tenant',?,?,?,?,null)",binding,model,implementation,publication);
        jdbc.update("insert into modeling_plan_execution_binding_entry values ('tenant',?,?,null,null,null)",binding,kept);
        jdbc.update("insert into modeling_pipeline_run values (?,'tenant',?,?,?,?,'SUCCEEDED',null)",run,model,binding,entry,dispatch);
        jdbc.update("insert into modeling_dbt_runtime_profile_lease values (?,?)",lease,run);
        jdbc.update("insert into modeling_materialization_dispatch values (?,'tenant',?,?,'COMPLETED',now())",dispatch,candidate,lease);
        jdbc.update("insert into modeling_materialization_source_pin values (?)",dispatch);
        jdbc.update("insert into modeling_operational_run_dispatch values ('tenant',?,?,'COMPLETED')",binding,lease);
        jdbc.update("insert into modeling_physical_relation_observation values ('tenant',?,?,?)",model,binding,run);
        jdbc.update("insert into modeling_model_implementation_command_receipt values ('tenant',?)",model);
        jdbc.update("insert into modeling_model_reclassification_command values ('tenant',?)",model);
        jdbc.update("insert into modeling_model_release_candidate_command values ('tenant',?)",candidate);
        jdbc.execute("create table warehouse_business_data(id int); insert into warehouse_business_data values (7)");
        assertThat(delete(model)).contains("\"taskCount\": 1", "\"runCount\": 1");
        assertThat(count("modeling_model_spec")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select id from modeling_model_spec",UUID.class)).isEqualTo(kept);
        for (String table : java.util.List.of("modeling_model_implementation","modeling_model_implementation_revision",
            "modeling_model_definition_event","modeling_pipeline_run","modeling_plan_execution_binding",
            "modeling_materialization_dispatch","modeling_model_release_candidate")) assertThat(count(table)).as(table).isZero();
        assertThat(count("modeling_deleted_plan_dag")).isEqualTo(1);
        assertThat(count("warehouse_business_data")).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void partialDeletionKeepsTheSurvivingRunAndItsSharedDispatch(boolean deleteLeaseOwner) {
        UUID siblingRun = UUID.randomUUID(), siblingEntry = UUID.randomUUID();
        jdbc.update("insert into modeling_model_release_candidate values (?,'tenant')", candidate);
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,'tenant',?,?,null)", entry, candidate, model);
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,'tenant',?,?,null)", siblingEntry, candidate, kept);
        jdbc.update("insert into modeling_pipeline_run values (?,'tenant',?,null,?,?,'FAILED',null)", run, model, entry, dispatch);
        jdbc.update("insert into modeling_pipeline_run values (?,'tenant',?,null,?,?,'DBT_SUCCEEDED',null)", siblingRun, kept, siblingEntry, dispatch);
        jdbc.update("insert into modeling_dbt_runtime_profile_lease values (?,?)", lease, deleteLeaseOwner ? run : siblingRun);
        jdbc.update("insert into modeling_materialization_dispatch values (?,'tenant',?,?,'FAILED',now())", dispatch, candidate, lease);
        jdbc.update("insert into modeling_materialization_source_pin values (?)", dispatch);

        delete(model);
        assertThat(jdbc.queryForObject("select id from modeling_materialization_dispatch", UUID.class)).isEqualTo(dispatch);
        assertThat(jdbc.queryForObject("select id from modeling_pipeline_run", UUID.class)).isEqualTo(siblingRun);
        assertThat(count("modeling_materialization_source_pin")).isOne();
        assertThat(count("modeling_dbt_runtime_profile_lease")).isEqualTo(deleteLeaseOwner ? 0 : 1);
        assertThat(jdbc.queryForObject("select profile_lease_id is null and runtime_consumed_at is null from modeling_materialization_dispatch", Boolean.class))
            .isEqualTo(deleteLeaseOwner);
        delete(kept);
        assertThat(count("modeling_materialization_dispatch")).isZero();
        assertThat(count("modeling_materialization_source_pin")).isZero();
    }

    @Test
    void sharedReleaseOrderAndOtherTenantSurvive() {
        jdbc.update("insert into modeling_model_release_candidate values (?,'tenant')",candidate);
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,'tenant',?,?,null)",entry,candidate,model);
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,'tenant',?,?,null)",UUID.randomUUID(),candidate,kept);
        jdbc.update("insert into modeling_model_asset_registration_task values ('tenant',?)",candidate);
        assertThat(jdbc.queryForObject("select modeling_delete_models('other',array[]::uuid[])::text",String.class)).contains("0");
        delete(model);
        assertThat(count("modeling_model_release_candidate")).isEqualTo(1);
        assertThat(count("modeling_model_release_candidate_entry")).isEqualTo(1);
        assertThat(count("modeling_model_asset_registration_task")).isEqualTo(1);
    }

    @Test
    void blocksJsonDefinitionAndLineageReferencesAndDeletesMutuallyReferencedUpgradeScopeTogether() {
        jdbc.update("update modeling_model_spec set depends_on=jsonb_build_array(jsonb_build_object('modelSpecId',?::text)) where id=?",model.toString(),kept);
        assertThatThrownBy(() -> delete(model)).hasStackTraceContaining("MODEL_SPEC_DELETE_REFERENCED");
        assertThat(count("modeling_model_spec")).isEqualTo(2);
        assertThat(delete(model,kept)).contains("\"modelCount\": 2");
    }

    @Test
    void runningTaskRejectsDeletionAndRollbackPreservesAllRows() {
        jdbc.update("insert into modeling_plan_execution_binding(id,tenant_id,dag_id) values (?,'tenant','dts_plan_test')",binding);
        jdbc.update("insert into modeling_plan_execution_binding_entry values ('tenant',?,?,null,null,null)",binding,model);
        jdbc.update("insert into modeling_pipeline_run values (?,'tenant',?,?,null,null,'RUNNING','claim')",run,kept,binding);
        assertThatThrownBy(() -> delete(model)).hasStackTraceContaining("MODEL_SPEC_DELETE_RUNNING");
        assertThat(count("modeling_deleted_plan_dag")).isZero();
        assertThat(count("modeling_deleted_model_notice")).isZero();
        jdbc.update("update modeling_pipeline_run set status='SUCCEEDED',operational_active_claim_key=null");
        transaction.executeWithoutResult(status -> { delete(model); status.setRollbackOnly(); });
        assertThat(count("modeling_model_spec")).isEqualTo(2);
        assertThat(count("modeling_pipeline_run")).isEqualTo(1);
        assertThat(count("modeling_deleted_plan_dag")).isZero();
        assertThat(count("modeling_deleted_model_notice")).isZero();
    }
    @Test
    void definitionPinsAndPublishedLineageBlockDeletingAnUpstream() {
        UUID publication=UUID.randomUUID();
        jdbc.update("insert into modeling_model_definition_event values (?,'tenant',?,?,?)",publication,kept,publication,publication);
        jdbc.update("insert into modeling_model_definition_input values ('tenant',?,?,?,1)",kept,publication,model);
        assertThatThrownBy(() -> delete(model)).hasStackTraceContaining("MODEL_SPEC_DELETE_REFERENCED");
        jdbc.update("delete from modeling_model_definition_input");
        jdbc.update("insert into modeling_lineage_edge values (?,?)",model,kept);
        assertThatThrownBy(() -> delete(model)).hasStackTraceContaining("MODEL_SPEC_DELETE_REFERENCED");
        delete(model,kept);
        assertThat(count("modeling_model_spec")).isZero();
    }

    @Test
    void queuedBuildWithoutPipelineRowsAlsoBlocksDeletion() {
        jdbc.update("insert into modeling_model_release_candidate values (?,'tenant')",candidate);
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,'tenant',?,?,null)",entry,candidate,model);
        jdbc.update("insert into modeling_materialization_dispatch values (?,'tenant',?,null,'PENDING')",dispatch,candidate);
        assertThatThrownBy(() -> delete(model)).hasStackTraceContaining("MODEL_SPEC_DELETE_RUNNING");
        assertThat(count("modeling_model_release_candidate_entry")).isEqualTo(1);
    }

    @Test
    void removesOdsOwnershipAndImportKeysWhilePreservingPhysicalData() {
        UUID target=UUID.randomUUID(),job=UUID.randomUUID(),importRun=UUID.randomUUID();
        jdbc.update("insert into modeling_ods_target values (?,'tenant',?)",target,model);
        jdbc.update("insert into modeling_ods_rebuild values (?,'tenant',?,?,'COMPLETED')",job,model,target);
        jdbc.update("insert into modeling_ods_generation_fence values ('tenant',?,?)",model,job);
        jdbc.update("insert into modeling_ods_ingestion_evidence values (?)",target);
        jdbc.update("insert into modeling_model_spec_import_run values (?,'tenant')",importRun);
        jdbc.update("insert into modeling_model_spec_import_apply_result values (?,?)",importRun,model);
        delete(model);
        assertThat(count("modeling_ods_target")).isZero();
        assertThat(count("modeling_model_spec_import_apply_result")).isZero();
        assertThat(count("modeling_model_spec_import_run")).isEqualTo(1);
    }

    private void runArchivedCleanup() throws Exception {
        try (var connection=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
             var migration=new Liquibase("config/liquibase/changelog/20261117_04_archived_model_cleanup.xml",new ClassLoaderResourceAccessor(),
                 DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
            migration.update(new Contexts(),new LabelExpression());
        }
    }

    @Test
    void upgradeDeletesOnlyArchivedScopeAndCanBeRunAgain() throws Exception {
        jdbc.update("update modeling_model_spec set status='ARCHIVED' where id=?",model);
        runArchivedCleanup();
        // Databases upgraded with the 2026-11-17 version keep its checksum and must still start.
        jdbc.update("update databasechangelog set md5sum='9:e88e07ef79f5e11388665a100362305c' where id='20261117-04-archived-model-cleanup'");
        runArchivedCleanup();
        assertThat(jdbc.queryForList("select id from modeling_model_spec",UUID.class)).containsExactly(kept);
        assertThat(count("modeling_archived_cleanup_cascade")).isZero();
    }

    @Test
    void upgradeDeletesModelsStillReferencingArchivedModelsAndListsThem() throws Exception {
        UUID downstream=UUID.randomUUID(), other=UUID.randomUUID(), implementation=UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec(id,tenant_id,plan_id,status,name) values (?,'tenant',?,'PUBLISHED','downstream'),(?,'tenant',?,'DRAFT','other')",
            downstream,plan,other,plan);
        jdbc.update("update modeling_model_spec set status='ARCHIVED' where id=?",model);
        transaction.executeWithoutResult(status -> {
            jdbc.update("insert into modeling_model_implementation(id,tenant_id,model_spec_id,implementation_revision,inputs_json) values (?,'tenant',?,1,jsonb_build_array(jsonb_build_object('modelSpecId',?::text)))",
                implementation,kept,model.toString());
            jdbc.update("insert into modeling_model_implementation_revision values ('tenant',?,1)",implementation);
        });
        jdbc.update("insert into modeling_lineage_edge values (?,?)",kept,downstream);
        runArchivedCleanup();
        assertThat(jdbc.queryForList("select id from modeling_model_spec",UUID.class)).containsExactly(other);
        assertThat(jdbc.queryForList("select model_spec_id||' '||referenced_model_spec_id||' '||reference_kind from modeling_archived_cleanup_cascade order by reference_kind",String.class))
            .containsExactly(kept+" "+model+" IMPLEMENTATION_INPUT",downstream+" "+kept+" LINEAGE");
        assertThat(count("modeling_deleted_model_notice")).isEqualTo(3);
    }

    @Test
    void removesDerivedBiDatasetAndVirtualCatalogAssetsButKeepsPhysicalCatalogEntry() {
        UUID dataset=UUID.randomUUID();
        jdbc.update("insert into query_dataset_asset values (?,?)",dataset,model);
        jdbc.update("insert into query_dataset_version values (?)",dataset);
        jdbc.update("insert into catalog_asset_semantic_projection values ('SEMANTIC_MODEL',?)","semantic-model:"+model);
        jdbc.update("insert into catalog_asset_semantic_projection values ('BI_DATASET',?)","bi-dataset:"+dataset);
        jdbc.update("insert into catalog_asset_semantic_projection values ('DATASET','physical-table')");
        delete(model);
        assertThat(count("query_dataset_asset")).isZero();
        assertThat(count("query_dataset_version")).isZero();
        assertThat(count("catalog_asset_semantic_projection")).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("insert into query_dataset_asset values (?,?)",UUID.randomUUID(),model))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test void modelDeletionNeitherReadsNorWritesIngestionTablesAndQueuesOnlyAnOwnerNotice() {
        jdbc.update("insert into ingestion_task(id,destination_config) values (7,jsonb_build_object('modelTarget',jsonb_build_object('modelSpecId',?::text)))",model.toString());
        jdbc.update("insert into ingestion_execution(id,task_id,status) values (72,7,'running')");
        jdbc.execute("alter table ingestion_task rename to external_ingestion_task");
        assertThat(delete(model)).contains("\"taskCount\": 0","\"runCount\": 0").doesNotContain("ingestionTaskCount");
        assertThat(count("external_ingestion_task")).isEqualTo(1);
        assertThat(count("ingestion_execution")).isEqualTo(1);
        assertThat(count("modeling_deleted_model_notice")).isEqualTo(1);
    }

    @Test void previewWorksInAReadOnlyTransactionWithoutLockingModelOrTaskRows() throws Exception {
        jdbc.update("insert into modeling_plan_execution_binding(id,tenant_id,dag_id) values (?,'tenant','dts_plan_preview')",binding);
        jdbc.update("insert into modeling_plan_execution_binding_entry values ('tenant',?,?,null,null,null)",binding,model);
        transaction.setReadOnly(true);
        transaction.executeWithoutResult(tx -> {
            jdbc.execute("set transaction read only");
            assertThat(jdbc.queryForObject("select modeling_delete_models('tenant',array[?]::uuid[],false)::text",String.class,model))
                .contains("\"modelCount\": 1","\"taskCount\": 1");
            try (var other=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
                 var statement=other.createStatement()) {
                statement.execute("select id from modeling_model_spec for update nowait");
                statement.execute("select id from modeling_plan_execution_binding for update nowait");
            } catch (java.sql.SQLException failure) { throw new AssertionError(failure); }
        });
        assertThat(count("modeling_model_spec")).isEqualTo(2);
        assertThat(count("modeling_deleted_plan_dag")).isZero();
    }

    @Test void everyNonterminalOperationalStateBlocksDeletionWithoutAClaimOrDispatch() {
        for (String state : java.util.List.of("PENDING","CLAIMED","QUEUED","SUBMITTED","RUNNING","UNKNOWN","CANCEL_REQUESTED")) {
            jdbc.update("insert into modeling_pipeline_run values (?,'tenant',?,null,null,null,?,null)",run,model,state);
            assertThatThrownBy(()->delete(model)).as(state).hasStackTraceContaining("MODEL_SPEC_DELETE_RUNNING");
            assertThat(count("modeling_model_spec")).isEqualTo(2);
            assertThat(count("modeling_deleted_plan_dag")).isZero();
            jdbc.update("delete from modeling_pipeline_run where id=?",run);
        }
    }

    @Test void ownerApisKeepTenantScopeAndRemoveOnlyTheDeletedTasksDeliveryBookkeeping() {
        var repository=new com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository(jdbc,new com.fasterxml.jackson.databind.ObjectMapper());
        assertThat(repository.existingIds("tenant",java.util.List.of(model,kept,UUID.randomUUID()))).containsExactlyInAnyOrder(model,kept);
        assertThat(repository.existingIds("other",java.util.List.of(model))).isEmpty();
        jdbc.update("insert into catalog_ingestion_lineage_receipt values (7),(8)");
        jdbc.update("insert into catalog_ingestion_lineage_delivery values (7),(8)");
        var owner=new com.yuzhi.dts.platform.service.etl.IngestionLineageDeliveryService(jdbc,
            org.mockito.Mockito.mock(com.yuzhi.dts.platform.service.etl.OdsTableMappingSyncService.class),new com.fasterxml.jackson.databind.ObjectMapper());
        owner.removeDeletedTaskReceipt(7);
        owner.removeDeletedTaskReceipt(7);
        assertThat(jdbc.queryForList("select task_id from catalog_ingestion_lineage_receipt",Long.class)).containsExactly(8L);
        assertThat(jdbc.queryForList("select task_id from catalog_ingestion_lineage_delivery",Long.class)).containsExactly(8L);
    }

    @Test void batchPreviewIgnoresReferencesInsideTheSelectionAndCountsASharedTaskOnce() {
        // kept depends on model: selecting both is a valid batch, selecting only the upstream is not.
        jdbc.update("update modeling_model_spec set depends_on=jsonb_build_array(jsonb_build_object('modelSpecId',?::text)) where id=?",model.toString(),kept);
        jdbc.update("insert into modeling_plan_execution_binding(id,tenant_id,dag_id) values (?,'tenant','dts_plan_batch')",binding);
        jdbc.update("insert into modeling_plan_execution_binding_entry values ('tenant',?,?,null,null,null)",binding,model);
        jdbc.update("insert into modeling_plan_execution_binding_entry values ('tenant',?,?,null,null,null)",binding,kept);
        var service=new ModelDeletionService(jdbc,new com.fasterxml.jackson.databind.ObjectMapper());

        assertThat(service.previewAll("tenant",java.util.List.of(model,kept)))
            .isEqualTo(new ModelDeletionService.Preview(2,1,0));
        assertThatThrownBy(() -> service.previewAll("tenant",java.util.List.of(model)))
            .isInstanceOfSatisfying(ModelSpecException.class,error -> assertThat(error.code()).isEqualTo("MODEL_SPEC_DELETE_REFERENCED"));
        assertThat(count("modeling_model_spec")).isEqualTo(2);
    }

    private void artifact(UUID owner, String node, String type, String kind, int revision, String content) {
        jdbc.update("insert into modeling_dbt_artifact(tenant_id,model_spec_id,plan_id,project_key,dbt_unique_id,artifact_type,node_kind,status,revision,content)"
            + " values ('tenant',?,?,'quality',?,?,?,?,?,?)", owner, plan, node, type, kind,
            "MODEL".equals(kind) ? "COMPILED" : "IMPORTED", revision, content);
    }

    @Test void theOnlyHolderOfSharedStagingIsKeptWhileAnotherModelStillCompilesItIn() {
        // The import stored stg_goal on model; kept's current revision reads it through the import closure.
        jdbc.update("update modeling_model_spec set name='dim_goal_standard' where id=?",kept);
        artifact(model,"model.quality.stg_goal","SQL","STG",1,"select 1");
        artifact(model,"model.quality.stg_goal","DEPENDENCY","STG",1,"[\"model.quality.ods_goal\"]");
        artifact(kept,"model.quality.dim_goal_standard","DEPENDENCY","MODEL",1,"[\"model.quality.stg_goal\"]");
        var service=new ModelDeletionService(jdbc,new com.fasterxml.jackson.databind.ObjectMapper());

        assertThatThrownBy(() -> service.preview("tenant",model))
            .isInstanceOfSatisfying(ModelSpecException.class,error -> {
                assertThat(error.code()).isEqualTo("MODEL_SPEC_DELETE_REFERENCED");
                assertThat(error.getMessage()).contains("stg_goal ← dim_goal_standard");
            });
        assertThatThrownBy(() -> delete(model)).hasStackTraceContaining("MODEL_SPEC_DELETE_REFERENCED: stg_goal ← dim_goal_standard");
        assertThat(count("modeling_model_spec")).isEqualTo(2);
        assertThat(delete(model,kept)).contains("\"modelCount\": 2");
    }

    @Test void sharedStagingReachedThroughAnotherStagingNodeAlsoKeepsItsHolder() {
        jdbc.update("update modeling_model_spec set name='dim_goal_standard' where id=?",kept);
        artifact(model,"model.quality.stg_base","SQL","EPHEMERAL",1,"select 1");
        artifact(kept,"model.quality.stg_goal","SQL","STG",1,"select 1");
        artifact(kept,"model.quality.stg_goal","DEPENDENCY","STG",1,"[\"model.quality.stg_base\"]");
        artifact(kept,"model.quality.dim_goal_standard","DEPENDENCY","MODEL",1,"[\"model.quality.stg_goal\"]");

        assertThatThrownBy(() -> delete(model)).hasStackTraceContaining("stg_base ← dim_goal_standard");
    }

    @Test void staleRevisionsPlatformMacroCopiesAndNodesAnotherModelStillHoldsDoNotBlockDeletion() {
        artifact(model,"model.quality.stg_goal","SQL","STG",1,"select 1");
        artifact(model,"model.quality.stg_other","SQL","STG",1,"select 1");
        // A platform macro copy stored with the import: the platform supplies its own, so it never blocks.
        artifact(model,"macro.quality.materialization_dts_schema_only_postgres","SQL","STG",1,"{% materialization %}");
        artifact(kept,"model.quality.ods_goal","DEPENDENCY","MODEL",1,"[\"macro.quality.materialization_dts_schema_only_postgres\"]");
        // A superseded revision of kept used stg_goal; its current revision holds stg_other itself.
        artifact(kept,"model.quality.dim_goal_standard","DEPENDENCY","MODEL",0,"[\"model.quality.stg_goal\"]");
        artifact(kept,"model.quality.stg_other","SQL","STG",1,"select 1");
        artifact(kept,"model.quality.dim_goal_standard","DEPENDENCY","MODEL",1,"[\"model.quality.stg_other\"]");

        assertThat(delete(model)).contains("\"modelCount\": 1");
        assertThat(jdbc.queryForObject("select id from modeling_model_spec",UUID.class)).isEqualTo(kept);
    }

}
