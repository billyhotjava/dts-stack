package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsPreparationRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldRole;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Real PostgreSQL 17.6 end-to-end verification for Sprint 109 04 pure-build four-state, comment-only sync,
 * schedule auto-follow with in-flight R1 isolation, and reused non-empty ODS ordered workflow.
 */
@Testcontainers
class Sprint109FourStateAutoFollowPostgresIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @Test
    void structureReadyScheduleAutoFollowKeepsInFlightR1IntactWhileNextRunUsesR2() throws Exception {
        String schema = "s109_autofollow_" + UUID.randomUUID().toString().replace("-", "");
        var jdbc = schemaJdbc(schema);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));

        jdbc.execute("""
            create table modeling_warehouse_plan (id uuid primary key, tenant_id text, code text);
            create table modeling_model_spec (id uuid primary key, tenant_id text, plan_id uuid, contract_version int,
                status text, revision int, current_checksum text, name text, model_type text, layer text, import_reset_id uuid);
            create table modeling_model_spec_revision (tenant_id text, model_spec_id uuid, revision int,
                content_checksum text, contract_version int, snapshot_json jsonb);
            create table modeling_model_implementation (id uuid primary key, tenant_id text, plan_id uuid, model_spec_id uuid,
                status text, model_revision int, model_checksum text, implementation_revision int,
                current_implementation_checksum text, ownership text, dbt_unique_id text, materialization text,
                input_mode text, inputs_json jsonb, field_mappings_json jsonb, settings_json jsonb, source_refs_json jsonb);
            create table modeling_model_implementation_revision (tenant_id text, implementation_id uuid,
                revision int, content_checksum text, ownership text, materialization text, input_mode text,
                inputs_json jsonb, field_mappings_json jsonb, settings_json jsonb, source_refs_json jsonb);
            create table modeling_dbt_artifact (id uuid primary key, plan_id uuid, model_spec_id uuid, revision int,
                model_checksum text, implementation_revision int, ownership text, dbt_unique_id text,
                artifact_key text, path text, content_checksum text, content text, node_kind text,
                materialization text, artifact_type text, status text);
            create table modeling_model_lifecycle_event (id uuid primary key, tenant_id text, plan_id uuid, model_spec_id uuid,
                model_revision int, model_checksum text, event_type text, status text, details_json jsonb, created_date timestamptz);
            create table modeling_model_definition_event (id uuid primary key, tenant_id text, model_spec_id uuid,
                model_revision int, model_checksum text, action text);
            create table modeling_plan_execution_binding (id uuid primary key, tenant_id text, plan_id uuid,
                environment text, execution_target_key text, version int, schedule_mode text, cron_expression text, timezone text,
                desired_scope_checksum text, desired_deployment_checksum text, deployed_checksum text, dag_id text,
                deployment_status text, activation_required boolean, airflow_paused boolean, created_by text, created_date timestamptz,
                last_modified_by text, last_modified_date timestamptz, last_error_code text, last_error_message text,
                job_key text, job_revision int, dependency_bundle_checksum text, deployment_request_checksum text, run_policy jsonb);
            create table modeling_plan_execution_binding_entry (id uuid primary key, tenant_id text, binding_id uuid,
                model_spec_id uuid, published_release_id uuid, model_revision int, dbt_unique_id text, target_identifier text,
                artifact_checksum text, dependency_snapshot_checksum text, created_date timestamptz,
                definition_publication_id uuid, structure_candidate_id uuid, model_checksum text, implementation_id uuid,
                implementation_revision int, implementation_checksum text,
                constraint ck_model_execution_entry_origin check (true), unique(binding_id, model_spec_id));
            create table modeling_run_plan (tenant_id text, binding_id uuid, consumed_run_group_id uuid);
            create table modeling_operational_run_dispatch (id uuid primary key, tenant_id text, binding_id uuid,
                binding_version int, trigger_type text, logical_date timestamptz, execution_target_key text, target_name text,
                airflow_dag_id text, airflow_run_id text, scope_checksum text, initiator_id text, status text,
                dispatch_attempts int, next_attempt_at timestamptz, created_at timestamptz, last_modified_at timestamptz,
                project_bundle_checksum text, profile_lease_id uuid);
            create table modeling_dbt_runtime_profile_lease (id uuid primary key, tenant_id text, credential_version_ref text);
            """);
        new ResourceDatabasePopulator(new ClassPathResource("modeling/ods-deployment-evidence-schema.sql"))
            .execute(jdbc.getDataSource());
        jdbc.execute("""
            alter table modeling_pipeline_run add column if not exists idempotency_key text,
                add column if not exists airflow_dag_id text,
                add column if not exists airflow_run_id text,
                add column if not exists dbt_selector text,
                add column if not exists started_date timestamptz,
                add column if not exists version int,
                add column if not exists last_modified_date timestamptz,
                add column if not exists plan_id uuid,
                add column if not exists repair_path text,
                add column if not exists environment text,
                add column if not exists artifact_bundle_checksum text,
                add column if not exists execution_binding_id uuid,
                add column if not exists binding_version int,
                add column if not exists trigger_type text,
                add column if not exists logical_date timestamptz,
                add column if not exists scope_checksum text,
                add column if not exists operational_active_claim_key text;
            """);
        try (var r1 = getClass().getResourceAsStream("/config/liquibase/changelog/20261116_07_definition_execution_binding.xml")) {
            String xml = new String(Objects.requireNonNull(r1).readAllBytes(), StandardCharsets.UTF_8);
            int s = xml.indexOf("CREATE VIEW modeling_execution_binding_entry_snapshot");
            jdbc.execute(xml.substring(s, xml.indexOf(';', s) + 1));
        }
        try (var r2 = getClass().getResourceAsStream("/config/liquibase/changelog/20261119_02_structure_build_schedule_follow.xml")) {
            String xml = new String(Objects.requireNonNull(r2).readAllBytes(), StandardCharsets.UTF_8);
            int s = xml.indexOf("ALTER TABLE modeling_plan_execution_binding_entry DROP CONSTRAINT");
            int e = xml.indexOf("]]></sql>", s);
            jdbc.execute(xml.substring(s, e));
        }
        var migration = new SpringLiquibase();
        migration.setDataSource(jdbc.getDataSource());
        migration.setDefaultSchema(schema);
        migration.setChangeLog("classpath:config/liquibase/changelog/20261123_01_model_planning_default.xml");
        migration.setTestRollbackOnUpdate(true);
        migration.afterPropertiesSet();
        migration.setChangeLog("classpath:config/liquibase/changelog/20261201_01_execution_binding_views.xml");
        migration.afterPropertiesSet();

        UUID planId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        UUID implId = UUID.randomUUID();
        UUID candidateR1 = UUID.randomUUID();
        UUID entryR1 = UUID.randomUUID();
        UUID groupR1 = UUID.randomUUID();
        UUID runR1 = UUID.randomUUID();
        UUID invR1 = UUID.randomUUID();
        String csumR1 = "1".repeat(64), implCsumR1 = "a".repeat(64), artCsumR1 = "b".repeat(64), depCsum = "c".repeat(64);

        jdbc.update("insert into modeling_warehouse_plan values (?, 't', 'finance_plan')", planId);
        jdbc.update("insert into modeling_model_spec values (?, 't', ?, 2, 'DRAFT', 1, ?, 'dwd_fund', 'TRANSFORM', 'DWD', null)",
            modelId, planId, csumR1);
        jdbc.update("insert into modeling_model_spec_revision values ('t', ?, 1, ?, 2, '{\"name\":\"dwd_fund\",\"fields\":[{\"name\":\"account_id\"}]}'::jsonb)",
            modelId, csumR1);
        jdbc.update("""
            insert into modeling_model_implementation values (?, 't', ?, ?, 'ACTIVE', 1, ?, 1, ?, 'DESIGNER_GENERATED',
                'model.dts.dwd_fund', 'table', 'SQL', '[]'::jsonb, '[]'::jsonb, '{}'::jsonb, '[]'::jsonb)
            """, implId, planId, modelId, csumR1, implCsumR1);
        jdbc.update("""
            insert into modeling_model_implementation_revision values ('t', ?, 1, ?, 'DESIGNER_GENERATED',
                'table', 'SQL', '[]'::jsonb, '[]'::jsonb, '{}'::jsonb, '[]'::jsonb)
            """, implId, implCsumR1);
        jdbc.update("""
            insert into modeling_dbt_artifact values (?, ?, ?, 1, ?, 1, 'DESIGNER_GENERATED', 'model.dts.dwd_fund',
                'models/dwd/dwd_fund.sql', 'models/dwd/dwd_fund.sql', ?, 'select 42 as account_id', 'MODEL', 'table', 'SQL', 'COMPILED')
            """, UUID.randomUUID(), planId, modelId, csumR1, artCsumR1);
        jdbc.update("""
            insert into modeling_model_release_candidate (id, tenant_id, plan_id, environment, execution_target_key,
                status, origin, adapter, created_by, last_modified_by, last_modified_date)
            values (?, 't', ?, 'dev', 'postgres-primary', 'STRUCTURE_READY', 'STRUCTURE_BUILD', 'postgres', 'alice', 'alice', now())
            """, candidateR1, planId);
        jdbc.update("""
            insert into modeling_model_release_candidate_entry (id, tenant_id, candidate_id, plan_id, model_spec_id,
                revision, checksum, implementation_id, implementation_mode, status, implementation_revision,
                implementation_checksum, dbt_unique_id, target_identifier, artifact_bundle_checksum, dependency_snapshot_checksum)
            values (?, 't', ?, ?, ?, 1, ?, ?, 'DESIGNER_GENERATED', 'STRUCTURE_READY', 1, ?, 'model.dts.dwd_fund', 'dwd_fund', ?, ?)
            """, entryR1, candidateR1, planId, modelId, csumR1, implId, implCsumR1, artCsumR1, depCsum);
        jdbc.update("insert into modeling_materialization_dispatch values (?, 't', ?, 'COMPLETED', 1, now(), 1, ?)",
            groupR1, candidateR1, artCsumR1);
        jdbc.update("""
            insert into modeling_pipeline_run (id, tenant_id, pipeline_run_group_id, release_candidate_id,
                release_candidate_entry_id, run_purpose, status, model_revision, model_checksum,
                implementation_revision, implementation_checksum, target, dbt_invocation_id, model_spec_id,
                release_candidate_version, scoped_bundle_checksum, attempt, created_date)
            values (?, 't', ?, ?, ?, 'RELEASE_BUILD', 'BUILT', 1, ?, 1, ?, 'dwd_fund', ?, ?, 1, ?, 1, now())
            """, runR1, groupR1, candidateR1, entryR1, csumR1, implCsumR1, invR1, modelId, artCsumR1);
        jdbc.update("""
            insert into modeling_physical_relation_observation values (?, 't', ?, ?, ?, ?, 1, ?, 1, ?, 'postgres',
                'biadmin', 'public', 'dwd_fund', 'TABLE', '[]'::jsonb, ?, now(), 1, now(), true, true, 1, ?, ?, 'RELEASE_BUILD')
            """, UUID.randomUUID(), candidateR1, groupR1, runR1, modelId, csumR1, implCsumR1, csumR1, invR1, artCsumR1);

        var deployments = new PlanExecutionDeploymentRepository(jdbc);
        var pin = new OperationalModelDependencies.Pin(modelId, 1, csumR1, 1, implCsumR1, "model.dts.dwd_fund");
        String requested = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(List.of(pin));
        tx.executeWithoutResult(status -> {
            assertThat(deployments.verifiedInputViews("t", planId, "dev", "postgres-primary", requested)).isEmpty();
            jdbc.update("update modeling_model_implementation_revision set ownership='DBT_MANAGED', input_mode='GENERATED', materialization='view', inputs_json=jsonb_build_array(jsonb_build_object('generatorType','DBT')) where implementation_id=?", implId);
            jdbc.update("update modeling_physical_relation_observation set actual_type='VIEW' where pipeline_run_id=?", runR1);
            assertThat(deployments.verifiedInputViews("t", planId, "dev", "postgres-primary", requested)).containsOnlyKeys(pin);
            assertThat(deployments.verifiedInputViews("t", planId, "prod", "postgres-primary", requested)).isEmpty();
            assertViewAndTableInputs(jdbc, deployments, planId, pin);
            jdbc.update("""
                update modeling_model_implementation_revision set ownership='DESIGNER_GENERATED',
                    input_mode='PHYSICAL_ASSET', materialization='VIEW' where implementation_id=?
                """, implId);
            var declaration = UUID.randomUUID();
            jdbc.update("""
                insert into modeling_dbt_artifact(id,plan_id,model_spec_id,revision,model_checksum,implementation_revision,
                    ownership,node_kind,artifact_type,status,path) values (?,?,?,1,?,1,'DESIGNER_GENERATED','SOURCE','SCHEMA',
                    'IMPORTED','models/_dts_import_sources/logical__goals.yml')
                """, declaration,planId,modelId,csumR1);
            assertThat(deployments.verifiedInputViews("t", planId, "dev", "postgres-primary", requested)).containsOnlyKeys(pin);
            jdbc.update("update modeling_dbt_artifact set path='models/vendor_sources.yml' where id=?", declaration);
            assertThat(deployments.verifiedInputViews("t", planId, "dev", "postgres-primary", requested)).isEmpty();
            assertThat(deployments.loadVerifiedStructureScope("t", planId, "dev", "postgres-primary")).isEmpty();
            jdbc.update("update modeling_model_implementation set materialization='view' where id=?", implId);
            assertThat(deployments.loadVerifiedViewScope("t", planId, "dev", "postgres-primary"))
                .extracting(PlanExecutionDeploymentRepository.StructureBuildBinding::modelSpecId).containsExactly(modelId);
            assertThat(deployments.loadVerifiedStructureScope("t", planId, "dev", "postgres-primary")).isEmpty();
            jdbc.update("update modeling_physical_relation_observation set verified=false where pipeline_run_id=?", runR1);
            assertThat(deployments.verifiedInputViews("t", planId, "dev", "postgres-primary", requested)).isEmpty();
            assertThat(deployments.loadVerifiedViewScope("t", planId, "dev", "postgres-primary")).isEmpty();
            assertThat(deployments.liveModels("t", planId, List.of(modelId, UUID.randomUUID()))).containsExactly(modelId);
            jdbc.update("update modeling_model_spec set status='ARCHIVED' where id=?", modelId);
            assertThat(deployments.liveModels("t", planId, List.of(modelId))).isEmpty();
            status.setRollbackOnly();
        });
        // Directly deploy STRUCTURE_READY R1 without any legacy PUBLISHED event
        assertThat(deployments.publishedTargets("t", planId, Set.of(modelId))).containsExactly(candidateR1);
        tx.executeWithoutResult(status -> {
            jdbc.update("update modeling_model_release_candidate set status='STRUCTURE_FAILED' where id=?", candidateR1);
            jdbc.update("update modeling_model_release_candidate_entry set status='STRUCTURE_FAILED' where id=?", entryR1);
            jdbc.update("update modeling_pipeline_run set status='DBT_SUCCEEDED' where id=?", runR1);
            jdbc.update("update modeling_materialization_dispatch set status='FAILED' where id=?", groupR1);
            assertThat(deployments.publishedTargets("t", planId, Set.of(modelId))).containsExactly(candidateR1);
            assertThat(deployments.hasVerifiedPartialStructure("t", planId, candidateR1, Set.of(modelId))).isTrue();
            UUID earlierPublication = UUID.randomUUID();
            jdbc.update("""
                insert into modeling_model_release_candidate (id, tenant_id, plan_id, environment, execution_target_key,
                    status, last_modified_date)
                values (?, 't', ?, 'dev', 'postgres-primary', 'PUBLISHED', now() - interval '1 day')
                """, earlierPublication, planId);
            assertThat(deployments.publishedTargets("t", planId, Set.of(modelId))).containsExactly(candidateR1);
            assertThat(deployments.publishedTargets("t", planId, Set.of(UUID.randomUUID()))).containsExactly(earlierPublication);
            jdbc.update("update modeling_physical_relation_observation set verified=false where pipeline_run_id=?", runR1);
            assertThat(deployments.publishedTargets("t", planId, Set.of(modelId))).containsExactly(earlierPublication);
            assertThat(deployments.hasVerifiedPartialStructure("t", planId, candidateR1, Set.of(modelId))).isFalse();
            status.setRollbackOnly();
        });
        var candidateView = mock(CandidateView.class);
        when(candidateView.id()).thenReturn(candidateR1);
        when(candidateView.tenantId()).thenReturn("t");
        when(candidateView.planId()).thenReturn(planId);
        when(candidateView.environment()).thenReturn("dev");
        when(candidateView.executionTargetKey()).thenReturn("postgres-primary");

        var structureEntry = new PlanExecutionDeploymentRepository.StructureBuildBinding(
            entryR1, candidateR1, modelId, 1, csumR1, implId, 1, implCsumR1,
            "model.dts.dwd_fund", "dwd_fund", artCsumR1, depCsum);
        UUID bindingId = UUID.randomUUID();
        String bundleR1 = "6".repeat(64);
        tx.executeWithoutResult(s -> deployments.createStructureSnapshot(
            candidateView, List.of(structureEntry), List.of(entryR1), bindingId, "alice", Instant.now(), bundleR1));
        jdbc.update("update modeling_plan_execution_binding set deployment_status='ACTIVE', deployed_checksum=desired_deployment_checksum");
        assertThat(deployments.enable("t", deployments.bindings("t", planId, false).getFirst(), "alice")).isTrue();

        // Start in-flight operational run on R1
        String deployChecksum = jdbc.queryForObject(
            "select desired_deployment_checksum from modeling_plan_execution_binding where id=?", String.class, bindingId);
        var operationalRuns = new PlanOperationalRunRepository(jdbc);
        tx.executeWithoutResult(s -> operationalRuns.open(
            "t", planId, bindingId, "dag-run-r1", "CRON", Instant.now(), "dev", deployChecksum, Instant.now()));
        UUID opGroupR1 = jdbc.queryForObject(
            "select pipeline_run_group_id from modeling_pipeline_run where airflow_run_id='dag-run-r1'", UUID.class);
        UUID lease = UUID.randomUUID();
        jdbc.update("insert into modeling_dbt_runtime_profile_lease values (?, 't', 'cred-v1')", lease);
        jdbc.update("update modeling_operational_run_dispatch set profile_lease_id=?, status='SUBMITTED' where airflow_run_id='dag-run-r1'", lease);

        // Now Bob builds R2 (revision 2, new SQL 'select 99 as account_id, 1 as bonus') while dag-run-r1 is still in-flight!
        UUID candidateR2 = UUID.randomUUID(), entryR2 = UUID.randomUUID(), groupR2 = UUID.randomUUID(), runR2 = UUID.randomUUID(), invR2 = UUID.randomUUID();
        String csumR2 = "2".repeat(64), implCsumR2 = "d".repeat(64), artCsumR2 = "e".repeat(64), bundleR2 = "7".repeat(64);
        jdbc.update("update modeling_model_spec set revision=2, current_checksum=? where id=?", csumR2, modelId);
        jdbc.update("insert into modeling_model_spec_revision values ('t', ?, 2, ?, 2, '{\"name\":\"dwd_fund\",\"fields\":[{\"name\":\"account_id\"},{\"name\":\"bonus\"}]}'::jsonb)",
            modelId, csumR2);
        jdbc.update("update modeling_model_implementation set model_revision=2, model_checksum=?, implementation_revision=2, current_implementation_checksum=? where id=?",
            csumR2, implCsumR2, implId);
        jdbc.update("""
            insert into modeling_model_implementation_revision values ('t', ?, 2, ?, 'DESIGNER_GENERATED',
                'table', 'SQL', '[]'::jsonb, '[]'::jsonb, '{}'::jsonb, '[]'::jsonb)
            """, implId, implCsumR2);
        jdbc.update("""
            insert into modeling_dbt_artifact values (?, ?, ?, 2, ?, 2, 'DESIGNER_GENERATED', 'model.dts.dwd_fund',
                'models/dwd/dwd_fund.sql', 'models/dwd/dwd_fund.sql', ?, 'select 99 as account_id, 1 as bonus', 'MODEL', 'table', 'SQL', 'COMPILED')
            """, UUID.randomUUID(), planId, modelId, csumR2, artCsumR2);
        jdbc.update("""
            insert into modeling_model_release_candidate (id, tenant_id, plan_id, environment, execution_target_key,
                status, origin, adapter, created_by, last_modified_by, last_modified_date)
            values (?, 't', ?, 'dev', 'postgres-primary', 'STRUCTURE_READY', 'STRUCTURE_BUILD', 'postgres', 'bob', 'bob', now())
            """, candidateR2, planId);
        jdbc.update("""
            insert into modeling_model_release_candidate_entry (id, tenant_id, candidate_id, plan_id, model_spec_id,
                revision, checksum, implementation_id, implementation_mode, status, implementation_revision,
                implementation_checksum, dbt_unique_id, target_identifier, artifact_bundle_checksum, dependency_snapshot_checksum)
            values (?, 't', ?, ?, ?, 2, ?, ?, 'DESIGNER_GENERATED', 'STRUCTURE_READY', 2, ?, 'model.dts.dwd_fund', 'dwd_fund', ?, ?)
            """, entryR2, candidateR2, planId, modelId, csumR2, implId, implCsumR2, artCsumR2, depCsum);
        jdbc.update("insert into modeling_materialization_dispatch values (?, 't', ?, 'COMPLETED', 1, now(), 1, ?)",
            groupR2, candidateR2, artCsumR2);
        jdbc.update("""
            insert into modeling_pipeline_run (id, tenant_id, pipeline_run_group_id, release_candidate_id,
                release_candidate_entry_id, run_purpose, status, model_revision, model_checksum,
                implementation_revision, implementation_checksum, target, dbt_invocation_id, model_spec_id,
                release_candidate_version, scoped_bundle_checksum, attempt, created_date)
            values (?, 't', ?, ?, ?, 'RELEASE_BUILD', 'BUILT', 2, ?, 2, ?, 'dwd_fund', ?, ?, 1, ?, 1, now())
            """, runR2, groupR2, candidateR2, entryR2, csumR2, implCsumR2, invR2, modelId, artCsumR2);
        jdbc.update("""
            insert into modeling_physical_relation_observation values (?, 't', ?, ?, ?, ?, 2, ?, 2, ?, 'postgres',
                'biadmin', 'public', 'dwd_fund', 'TABLE', '[]'::jsonb, ?, now(), 1, now(), true, true, 1, ?, ?, 'RELEASE_BUILD')
            """, UUID.randomUUID(), candidateR2, groupR2, runR2, modelId, csumR2, implCsumR2, csumR2, invR2, artCsumR2);

        tx.executeWithoutResult(status -> {
            // V1 table -> V2 view -> table draft. An unbuilt draft must not resurrect the V1 TABLE observation.
            jdbc.update("update modeling_model_implementation_revision set materialization='view' where implementation_id=? and revision=2",implId);
            jdbc.update("update modeling_physical_relation_observation set actual_type='VIEW' where pipeline_run_id=?",runR2);
            assertThat(deployments.loadVerifiedStructureScope("t",planId,"dev","postgres-primary")).isEmpty();
            jdbc.update("update modeling_model_implementation set materialization='view' where id=?",implId);
            assertThat(deployments.loadVerifiedViewScope("t",planId,"dev","postgres-primary"))
                .extracting(PlanExecutionDeploymentRepository.StructureBuildBinding::entryId).containsExactly(entryR2);
            // V1 view -> V2 table -> view draft. The newest physical object is a table.
            jdbc.update("update modeling_model_implementation_revision set materialization=case revision when 1 then 'view' else 'table' end where implementation_id=?",implId);
            jdbc.update("update modeling_physical_relation_observation set actual_type=case when pipeline_run_id=? then 'VIEW' else 'TABLE' end where model_spec_id=?",runR1,modelId);
            assertThat(deployments.loadVerifiedViewScope("t",planId,"dev","postgres-primary")).isEmpty();
            status.setRollbackOnly();
        });

        var scopedProjects = mock(DbtScopedProjectService.class);
        var prepared = mock(DbtScopedProjectService.ScopedCandidateProject.class);
        when(prepared.bundleChecksum()).thenReturn(bundleR2);
        when(scopedProjects.prepareDeployment(anyList(), anyList())).thenReturn(prepared);
        var dependencies = mock(GeneratedModelDependencyPins.class);
        when(dependencies.prepareDeployment(eq("t"), eq(planId), eq("dev"), eq("postgres-primary"), anyList(),
            org.mockito.ArgumentMatchers.anyMap(), eq(deployments), eq(scopedProjects), eq(List.of()))).thenReturn(prepared);
        var autoFollow = new ModelScheduleAutoFollowService(
            jdbc, new ModelReleaseCandidateRepository(jdbc), deployments, scopedProjects, dependencies);
        tx.executeWithoutResult(status -> {
            assertQualityTaskScope(jdbc, deployments, autoFollow);
            status.setRollbackOnly();
        });

        int preparing = tx.execute(s -> autoFollow.followVerifiedRunGroup(groupR2, "bob", Instant.now()));
        assertThat(preparing).isZero();
        jdbc.update("insert into modeling_run_plan values ('t', ?, ?)", bindingId, opGroupR1);
        jdbc.execute("""
            create function reject_binding_switch() returns trigger language plpgsql as $$
            begin raise exception 'test binding write failure'; end $$;
            create trigger reject_switch before update of dependency_bundle_checksum on modeling_plan_execution_binding
                for each row execute function reject_binding_switch();
            """);
        assertThatThrownBy(() -> tx.execute(s -> autoFollow.followVerifiedRunGroup(groupR2, "bob", Instant.now())))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(jdbc.queryForObject("select model_revision from modeling_plan_execution_binding_entry where binding_id=?",
            Integer.class, bindingId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from modeling_execution_binding_switch_log where binding_id=?",
            Integer.class, bindingId)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from modeling_execution_binding_scope_archive where binding_id=?",
            Integer.class, bindingId)).isZero();
        jdbc.execute("drop trigger reject_switch on modeling_plan_execution_binding");
        int switched = tx.execute(s -> autoFollow.followVerifiedRunGroup(groupR2, "bob", Instant.now()));
        assertThat(switched).isEqualTo(1);

        // 1) In-flight R1 operational run MUST still resolve R1's SQL and expected columns from archive!
        var r1Scope = operationalRuns.loadScope(opGroupR1).entries().getFirst();
        assertThat(r1Scope.modelRevision()).isEqualTo(1);
        assertThat(r1Scope.artifacts().getFirst().content()).isEqualTo("select 42 as account_id");
        var r1Evidence = operationalRuns.loadEvidenceScope(opGroupR1).entries().getFirst();
        assertThat(r1Evidence.expectedColumns()).containsExactly("account_id");

        // 2) Switch audit log recorded R1 -> R2, trigger candidate, and operator 'bob'
        Map<String, Object> switchRow = jdbc.queryForMap(
            "select from_model_revision, to_model_revision, trigger_candidate_id, switched_by from modeling_execution_binding_switch_log where binding_id=?",
            bindingId);
        assertThat(switchRow.get("from_model_revision")).isEqualTo(1);
        assertThat(switchRow.get("to_model_revision")).isEqualTo(2);
        assertThat(switchRow.get("trigger_candidate_id")).isEqualTo(candidateR2);
        assertThat(switchRow.get("switched_by")).isEqualTo("bob");

        int replayedOlder = tx.execute(s -> autoFollow.followVerifiedRunGroup(groupR1, "alice", Instant.now()));
        assertThat(replayedOlder).isZero();
        assertThat(deployments.fixedScope("t", planId, bindingId)).singleElement()
            .satisfies(entry -> assertThat(entry.modelRevision()).isEqualTo(2));

        // 3) Finish R1 run, then open next scheduled run -> automatically uses R2 without Airflow DAG redeploy!
        jdbc.update("update modeling_pipeline_run set status='SUCCEEDED', operational_active_claim_key=null where airflow_run_id='dag-run-r1'");
        tx.executeWithoutResult(s -> operationalRuns.open(
            "t", planId, bindingId, "dag-run-r2", "CRON", Instant.now().plusSeconds(60), "dev", deployChecksum, Instant.now().plusSeconds(60)));
        UUID opGroupR2 = jdbc.queryForObject(
            "select pipeline_run_group_id from modeling_pipeline_run where airflow_run_id='dag-run-r2'", UUID.class);
        jdbc.update("update modeling_operational_run_dispatch set profile_lease_id=?, status='SUBMITTED' where airflow_run_id='dag-run-r2'", lease);

        var r2Scope = operationalRuns.loadScope(opGroupR2).entries().getFirst();
        assertThat(r2Scope.modelRevision()).isEqualTo(2);
        assertThat(r2Scope.artifacts().getFirst().content()).isEqualTo("select 99 as account_id, 1 as bonus");
        var r2Evidence = operationalRuns.loadEvidenceScope(opGroupR2).entries().getFirst();
        assertThat(r2Evidence.expectedColumns()).containsExactly("account_id", "bonus");

        var target = new PlanExecutionDeploymentRepository.DeploymentTarget("t", planId, "dev", "postgres-primary");
        var oldBinding = deployments.planningBindings(target).getFirst();
        assertThat(oldBinding.adoptable()).isTrue();
        assertThat(oldBinding.modelIds()).containsExactly(modelId);
        assertThat(oldBinding.planningDefault()).isFalse();
        jdbc.update("insert into modeling_binding_view_import(binding_id,bundle_checksum) values (?,?)",bindingId,bundleR2);
        assertThat(deployments.planningBindings(target).getFirst().adoptable()).isFalse();
        jdbc.update("delete from modeling_binding_view_import where binding_id=?",bindingId);
        var selected = deployments.loadVerifiedStructureScope("t", planId, "dev", "postgres-primary").stream()
            .map(PlanExecutionDeploymentRepository::structureEntry).toList();
        String refreshedBundle = "8".repeat(64);
        assertThatThrownBy(() -> tx.execute(s -> autoFollow.syncPlanningScope(target, oldBinding, selected, refreshedBundle, "bob", Instant.now())))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_PLANNING_SYNC_RUN_PREPARING"));
        when(scopedProjects.deploymentBundleNeedsPlatformMacros(bundleR2)).thenReturn(true);
        boolean refreshedWhilePreparing = tx.execute(s -> autoFollow.refreshPlatformMacros(bindingId, "system:upgrade", Instant.now()));
        assertThat(refreshedWhilePreparing).isFalse();
        assertThat(operationalRuns.deploymentBundleChecksum(opGroupR2)).isEqualTo(bundleR2);
        when(scopedProjects.deploymentBundleNeedsPlatformMacros(bundleR2)).thenReturn(false);
        jdbc.update("insert into modeling_run_plan values ('t', ?, ?)", bindingId, opGroupR2);
        jdbc.update("""
            update modeling_plan_execution_binding set run_policy=jsonb_build_object('scopeChecksum', cast(? as text),
                'bundleChecksum', cast(? as text), 'environment', 'dev', 'targetKey', 'postgres-primary', 'mode', 'INCREMENTAL',
                'sources', jsonb_build_array(1)) where id=?
            """, oldBinding.scopeChecksum(), bundleR2, bindingId);
        when(scopedProjects.sameScheduledProject(eq(bundleR2), anyList(), eq(refreshedBundle), anyList())).thenReturn(true);
        var synced = Objects.requireNonNull(tx.execute(s -> autoFollow.syncPlanningScope(
            target, oldBinding, selected, refreshedBundle, "bob", Instant.now())));
        assertThat(synced.bindingId()).isEqualTo(bindingId);
        assertThat(synced.jobRevision()).isEqualTo(oldBinding.jobRevision());
        var updated = deployments.planningBindings(target).getFirst();
        assertThat(updated.planningDefault()).isTrue();
        assertThat(updated.version()).isEqualTo(oldBinding.version() + 1);
        assertThat(updated.scopeChecksum()).isEqualTo(synced.scopeChecksum()).isNotEqualTo(oldBinding.scopeChecksum());
        tx.executeWithoutResult(status -> {
            jdbc.update("update modeling_plan_execution_binding set last_error_code='MODEL_PLAN_VIEW_DEPENDENCY_STALE', last_error_message='old' where id=?", bindingId);
            autoFollow.syncPlanningScope(target, updated, selected, refreshedBundle, "bob", Instant.now());
            assertThat(jdbc.queryForObject("select last_error_code is null and last_error_message is null and version=? from modeling_plan_execution_binding where id=?",
                Boolean.class, updated.version(), bindingId)).isTrue();
            jdbc.update("update modeling_plan_execution_binding set last_error_code='MODEL_PLAN_DAG_REGISTRATION_DRIFT' where id=?", bindingId);
            autoFollow.syncPlanningScope(target, updated, selected, refreshedBundle, "bob", Instant.now());
            assertThat(jdbc.queryForObject("select last_error_code from modeling_plan_execution_binding where id=?", String.class, bindingId))
                .isEqualTo("MODEL_PLAN_DAG_REGISTRATION_DRIFT");
            status.setRollbackOnly();
        });
        assertThat(operationalRuns.loadScope(opGroupR2).entries()).containsExactly(r2Scope);
        assertThat(jdbc.queryForObject("select run_policy ->> 'scopeChecksum' from modeling_plan_execution_binding where id=?",
            String.class, bindingId)).isEqualTo(updated.scopeChecksum());
        assertThat(jdbc.queryForObject("select run_policy ->> 'bundleChecksum' from modeling_plan_execution_binding where id=?",
            String.class, bindingId)).isEqualTo(refreshedBundle);

        UUID addedModel = UUID.randomUUID(), addedImpl = UUID.randomUUID(), addedEntry = UUID.randomUUID();
        UUID addedRun = UUID.randomUUID(), addedInvocation = UUID.randomUUID();
        String addedChecksum = "3".repeat(64), addedImplChecksum = "4".repeat(64), addedSqlChecksum = "5".repeat(64);
        jdbc.update("insert into modeling_model_spec values (?, 't', ?, 2, 'DRAFT', 1, ?, 'dws_fund', 'SUMMARY', 'DWS', null)",
            addedModel, planId, addedChecksum);
        jdbc.update("insert into modeling_model_spec_revision values ('t', ?, 1, ?, 2, '{\"name\":\"dws_fund\",\"fields\":[{\"name\":\"id\"}]}'::jsonb)",
            addedModel, addedChecksum);
        jdbc.update("""
            insert into modeling_model_implementation values (?, 't', ?, ?, 'ACTIVE', 1, ?, 1, ?, 'DESIGNER_GENERATED',
                'model.dts.dws_fund', 'table', 'SQL', '[]'::jsonb, '[]'::jsonb, '{}'::jsonb, '[]'::jsonb)
            """, addedImpl, planId, addedModel, addedChecksum, addedImplChecksum);
        jdbc.update("""
            insert into modeling_model_implementation_revision values ('t', ?, 1, ?, 'DESIGNER_GENERATED',
                'table', 'SQL', '[]'::jsonb, '[]'::jsonb, '{}'::jsonb, '[]'::jsonb)
            """, addedImpl, addedImplChecksum);
        jdbc.update("""
            insert into modeling_dbt_artifact values (?, ?, ?, 1, ?, 1, 'DESIGNER_GENERATED', 'model.dts.dws_fund',
                'models/dws/dws_fund.sql', 'models/dws/dws_fund.sql', ?, 'select 42 as id', 'MODEL', 'table', 'SQL', 'COMPILED')
            """, UUID.randomUUID(), planId, addedModel, addedChecksum, addedSqlChecksum);
        jdbc.update("""
            insert into modeling_model_release_candidate_entry (id, tenant_id, candidate_id, plan_id, model_spec_id,
                revision, checksum, implementation_id, implementation_mode, status, implementation_revision,
                implementation_checksum, dbt_unique_id, target_identifier, artifact_bundle_checksum, dependency_snapshot_checksum)
            values (?, 't', ?, ?, ?, 1, ?, ?, 'DESIGNER_GENERATED', 'STRUCTURE_READY', 1, ?, 'model.dts.dws_fund', 'dws_fund', ?, ?)
            """, addedEntry, candidateR2, planId, addedModel, addedChecksum, addedImpl, addedImplChecksum, artCsumR2, depCsum);
        jdbc.update("""
            insert into modeling_pipeline_run (id, tenant_id, pipeline_run_group_id, release_candidate_id,
                release_candidate_entry_id, run_purpose, status, model_revision, model_checksum,
                implementation_revision, implementation_checksum, target, dbt_invocation_id, model_spec_id,
                release_candidate_version, scoped_bundle_checksum, attempt, created_date)
            values (?, 't', ?, ?, ?, 'RELEASE_BUILD', 'BUILT', 1, ?, 1, ?, 'dws_fund', ?, ?, 1, ?, 1, now())
            """, addedRun, groupR2, candidateR2, addedEntry, addedChecksum, addedImplChecksum, addedInvocation, addedModel, artCsumR2);
        jdbc.update("""
            insert into modeling_physical_relation_observation values (?, 't', ?, ?, ?, ?, 1, ?, 1, ?, 'postgres',
                'biadmin', 'public', 'dws_fund', 'TABLE', '[]'::jsonb, ?, now(), 1, now(), true, true, 1, ?, ?, 'RELEASE_BUILD')
            """, UUID.randomUUID(), candidateR2, groupR2, addedRun, addedModel, addedChecksum, addedImplChecksum, addedChecksum,
            addedInvocation, artCsumR2);

        // A view-only build can switch the existing binding while an admitted run still owns the old bundle.
        tx.executeWithoutResult(status -> {
            var oldView = new PlanningViewMember(addedModel, "dws_fund", "dws_fund", 1, addedChecksum,
                1, "b".repeat(64), "e".repeat(64));
            var updatedView = new PlanningViewMember(addedModel, "dws_fund", "dws_fund", 1, addedChecksum,
                2, addedImplChecksum, addedSqlChecksum);
            deployments.replaceBindingViews("t", bindingId, List.of(oldView));
            UUID viewOnlyGroup = UUID.randomUUID();
            jdbc.update("insert into modeling_materialization_dispatch values (?, 't', ?, 'COMPLETED', 1, now(), 1, ?)",
                viewOnlyGroup, candidateR2, artCsumR2);
            jdbc.update("update modeling_model_implementation set materialization='view',implementation_revision=2 where id=?", addedImpl);
            jdbc.update("update modeling_model_implementation_revision set materialization='view',revision=2 where implementation_id=?", addedImpl);
            jdbc.update("update modeling_dbt_artifact set implementation_revision=2 where model_spec_id=?", addedModel);
            jdbc.update("update modeling_model_release_candidate_entry set implementation_revision=2 where id=?", addedEntry);
            jdbc.update("update modeling_pipeline_run set pipeline_run_group_id=?,implementation_revision=2 where id=?", viewOnlyGroup, addedRun);
            jdbc.update("update modeling_physical_relation_observation set pipeline_run_group_id=?,implementation_revision=2,actual_type='VIEW' where pipeline_run_id=?",
                viewOnlyGroup, addedRun);

            var nextProject = mock(DbtScopedProjectService.ScopedCandidateProject.class);
            String viewBundle = "f".repeat(64);
            when(nextProject.bundleChecksum()).thenReturn(viewBundle);
            when(dependencies.prepareDeployment(eq("t"), eq(planId), eq("dev"), eq("postgres-primary"), anyList(),
                org.mockito.ArgumentMatchers.anyMap(), eq(deployments), eq(scopedProjects), eq(List.of(updatedView))))
                .thenThrow(new PlanExecutionException("MODEL_PLAN_VIEW_DEPENDENCY_STALE", "下游仍引用旧视图", PlanExecutionException.Kind.CONFLICT))
                .thenReturn(nextProject);
            assertThat(autoFollow.followVerifiedRunGroup(viewOnlyGroup, "bob", Instant.now())).isZero();
            assertThat(deployments.bindingViews("t", bindingId)).containsExactly(oldView);
            assertThat(jdbc.queryForObject("select last_error_code from modeling_plan_execution_binding where id=?", String.class, bindingId))
                .isEqualTo("MODEL_PLAN_VIEW_DEPENDENCY_STALE");
            assertThat(autoFollow.followVerifiedRunGroup(viewOnlyGroup, "bob", Instant.now())).isEqualTo(1);
            assertThat(deployments.bindingViews("t", bindingId)).containsExactly(updatedView);
            assertThat(jdbc.queryForObject("select dependency_bundle_checksum from modeling_plan_execution_binding where id=?",
                String.class, bindingId)).isEqualTo(viewBundle);
            assertThat(jdbc.queryForObject("select last_error_code from modeling_plan_execution_binding where id=?", String.class, bindingId)).isNull();
            assertThat(deployments.planningBindings(target).getFirst().modelIds()).containsExactlyInAnyOrder(modelId, addedModel);
            assertThat(deployments.planningBindings(target).getFirst().writeModelIds()).containsExactly(modelId);
            assertThat(operationalRuns.deploymentBundleChecksum(opGroupR2)).isEqualTo(bundleR2);
            assertThat(autoFollow.followVerifiedRunGroup(viewOnlyGroup, "bob", Instant.now())).isZero();

            // A pre-write prepare failure on one binding must not abort or roll back sibling bindings in the same run group.
            UUID failingBinding = UUID.fromString("00000000-0000-0000-0000-000000000001");
            UUID healthyBinding = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");
            var currentWrite = deployments.loadVerifiedStructureScope("t", planId, "dev", "postgres-primary").stream()
                .map(PlanExecutionDeploymentRepository::structureEntry).toList();
            deployments.createSnapshot(target, List.of(PlanExecutionDeploymentRepository.structureEntry(structureEntry)),
                failingBinding, "alice", Instant.now(), bundleR1, null);
            deployments.replaceBindingViews("t", failingBinding, List.of(oldView));
            deployments.createSnapshot(target, currentWrite, healthyBinding, "alice", Instant.now(), bundleR2, null);
            deployments.replaceBindingViews("t", healthyBinding, List.of(oldView));
            when(dependencies.prepareDeployment(eq("t"), eq(planId), eq("dev"), eq("postgres-primary"), anyList(),
                org.mockito.ArgumentMatchers.anyMap(), eq(deployments), eq(scopedProjects), eq(List.of(updatedView))))
                .thenThrow(new PlanExecutionException("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE", "外部上游未就绪", PlanExecutionException.Kind.CONFLICT))
                .thenReturn(nextProject);
            assertThat(autoFollow.followVerifiedRunGroup(viewOnlyGroup, "bob", Instant.now())).isEqualTo(1);
            assertThat(deployments.bindingViews("t", failingBinding)).containsExactly(oldView);
            assertThat(deployments.bindingViews("t", healthyBinding)).containsExactly(updatedView);
            assertThat(jdbc.queryForObject("select dependency_bundle_checksum from modeling_plan_execution_binding where id=?",
                String.class, healthyBinding)).isEqualTo(viewBundle);
            assertThat(jdbc.queryForObject("select last_error_code from modeling_plan_execution_binding where id=?", String.class, failingBinding))
                .isEqualTo("MODEL_PLAN_AUTO_FOLLOW_FAILED");
            assertThat(jdbc.queryForObject("select last_error_message from modeling_plan_execution_binding where id=?", String.class, failingBinding))
                .isEqualTo("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE");

            deployments.replaceBindingViews("t", healthyBinding, List.of(oldView));
            jdbc.update("update modeling_plan_execution_binding set dependency_bundle_checksum=?, desired_scope_checksum=? where id=?",
                bundleR2, "1".repeat(64), healthyBinding);
            when(dependencies.prepareDeployment(eq("t"), eq(planId), eq("dev"), eq("postgres-primary"), anyList(),
                org.mockito.ArgumentMatchers.anyMap(), eq(deployments), eq(scopedProjects), eq(List.of(updatedView))))
                .thenThrow(new DbtScopedProjectService.ScopedProjectException("MATERIALIZATION_BUNDLE_MISSING", "missing"))
                .thenReturn(nextProject);
            assertThat(autoFollow.followVerifiedRunGroup(viewOnlyGroup, "bob", Instant.now())).isEqualTo(1);
            assertThat(deployments.bindingViews("t", failingBinding)).containsExactly(oldView);
            assertThat(deployments.bindingViews("t", healthyBinding)).containsExactly(updatedView);
            assertThat(jdbc.queryForObject("select last_error_message from modeling_plan_execution_binding where id=?", String.class, failingBinding))
                .isEqualTo("MODEL_DEPLOYMENT_BUNDLE_UNAVAILABLE");
            assertThat(autoFollow.followVerifiedRunGroup(viewOnlyGroup, "bob", Instant.now())).isEqualTo(1);
            assertThat(jdbc.queryForObject("select last_error_code is null and last_error_message is null from modeling_plan_execution_binding where id=?",
                Boolean.class, failingBinding)).isTrue();
            assertThat(jdbc.queryForObject("select model_revision from modeling_plan_execution_binding_entry where binding_id=? and model_spec_id=?",
                Integer.class, failingBinding, modelId)).isEqualTo(2);

            jdbc.update("update modeling_model_implementation set materialization='view' where id=?", implId);
            jdbc.update("update modeling_model_implementation_revision set materialization='view' where implementation_id=? and revision=2", implId);
            jdbc.update("update modeling_physical_relation_observation set actual_type='VIEW' where pipeline_run_id=?", runR2);
            assertThat(autoFollow.followVerifiedRunGroup(groupR2, "bob", Instant.now())).isZero();
            assertThat(jdbc.queryForObject("select last_error_code from modeling_plan_execution_binding where id=?", String.class, bindingId))
                .isEqualTo("MODEL_PLAN_VIEW_DEPENDENCY_STALE");
            assertThat(jdbc.queryForObject("select dependency_bundle_checksum from modeling_plan_execution_binding where id=?",
                String.class, bindingId)).isEqualTo(viewBundle);
            status.setRollbackOnly();
        });

        int autoEnrolled = tx.execute(s -> autoFollow.followVerifiedRunGroup(groupR2, "bob", Instant.now()));
        assertThat(autoEnrolled).isZero();
        assertThat(deployments.planningBindings(target).getFirst().modelIds()).containsExactly(modelId);
        var expanded = deployments.loadVerifiedStructureScope("t", planId, "dev", "postgres-primary").stream()
            .map(PlanExecutionDeploymentRepository::structureEntry).sorted(java.util.Comparator.comparing(
                PlanExecutionDeploymentRepository.DeploymentEntry::modelSpecId)).toList();
        assertThat(expanded).extracting(PlanExecutionDeploymentRepository.DeploymentEntry::modelSpecId)
            .containsExactlyInAnyOrder(modelId, addedModel);
        UUID owner = UUID.randomUUID();
        deployments.createSnapshot(target, expanded.stream().filter(item -> item.modelSpecId().equals(addedModel)).toList(), owner,
            "alice", Instant.now(), refreshedBundle, null);
        jdbc.update("update modeling_plan_execution_binding set deployment_status='ACTIVE', deployed_checksum=desired_deployment_checksum where id=?", owner);
        var priorOwner = deployments.bindings("t", planId, false).stream().filter(item -> item.id().equals(owner)).findFirst().orElseThrow();
        assertThat(deployments.enable("t", priorOwner, "alice")).isTrue();

        String expandedBundle = "9".repeat(64);
        assertThatThrownBy(() -> tx.execute(s -> autoFollow.syncPlanningScope(target, updated, expanded, expandedBundle, "bob", Instant.now())))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_TASK_OUTPUT_VERSION_ACTIVE"));
        assertThat(deployments.planningBindings(target).stream().filter(PlanExecutionDeploymentRepository.PlanningBinding::planningDefault))
            .containsExactly(updated);
        priorOwner = deployments.bindings("t", planId, false).stream().filter(item -> item.id().equals(owner)).findFirst().orElseThrow();
        assertThat(deployments.pause("t", priorOwner, "alice")).isTrue();
        var expansion = Objects.requireNonNull(tx.execute(s -> autoFollow.syncPlanningScope(
            target, updated, expanded, expandedBundle, "bob", Instant.now())));
        assertThat(expansion.bindingId()).isEqualTo(bindingId);
        assertThat(deployments.planningBindings(target).stream().filter(PlanExecutionDeploymentRepository.PlanningBinding::planningDefault))
            .singleElement().satisfies(current -> assertThat(current.modelIds()).containsExactlyInAnyOrder(modelId, addedModel));
        assertThat(operationalRuns.loadScope(opGroupR2).entries()).containsExactly(r2Scope);
        assertThat(jdbc.queryForObject("select run_policy ->> 'scopeChecksum' from modeling_plan_execution_binding where id=?",
            String.class, bindingId)).isEqualTo(updated.scopeChecksum()).isNotEqualTo(expansion.scopeChecksum());

        // A startup macro refresh archives the existing deployment, keeping admitted groups on their original bundle.
        String upgradedMacroBundle = "a".repeat(64);
        when(scopedProjects.hasWorkspace()).thenReturn(true);
        when(scopedProjects.deploymentBundleNeedsPlatformMacros(expandedBundle)).thenReturn(true);
        when(scopedProjects.refreshDeploymentPlatformMacros(expandedBundle)).thenReturn(upgradedMacroBundle);
        var macroRefresher = new DeploymentPlatformMacroRefresher(scopedProjects, autoFollow);
        tx.executeWithoutResult(s -> macroRefresher.refreshAfterStartup());
        assertThat(operationalRuns.deploymentBundleChecksum(opGroupR2)).isEqualTo(bundleR2);
        String upgradedScope = jdbc.queryForObject("select desired_scope_checksum from modeling_plan_execution_binding where id=?",
            String.class, bindingId);
        assertThat(upgradedScope).isNotEqualTo(expansion.scopeChecksum());
        assertThat(jdbc.queryForObject("select dependency_bundle_checksum from modeling_plan_execution_binding where id=?",
            String.class, bindingId)).isEqualTo(upgradedMacroBundle);
        assertThat(jdbc.queryForObject("select run_policy ->> 'scopeChecksum' from modeling_plan_execution_binding where id=?",
            String.class, bindingId)).isEqualTo(updated.scopeChecksum());
        tx.executeWithoutResult(s -> macroRefresher.refreshAfterStartup());
        assertThat(jdbc.queryForObject("select desired_scope_checksum from modeling_plan_execution_binding where id=?",
            String.class, bindingId)).isEqualTo(upgradedScope);

        // Retire one member, then the last member of the same DAG.
        jdbc.execute("create table modeling_deleted_plan_dag(dag_id text primary key, tenant_id text, binding_id uuid)");
        var policies = mock(ModelRunPlanService.class);
        when(dependencies.prepareDeployment(eq("t"), eq(planId), eq("dev"), eq("postgres-primary"), anyList(),
            org.mockito.ArgumentMatchers.anyMap(), eq(deployments), eq(scopedProjects), anyList())).thenReturn(prepared);
        UUID keptView = UUID.randomUUID(), writerSource = UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec(id, tenant_id, plan_id, name) values (?, 't', ?, 'retained_view')", keptView, planId);
        deployments.replaceBindingViews("t", bindingId, List.of(new PlanningViewMember(keptView,
            "retained_view", "retained_view", 1, addedChecksum, 1, addedImplChecksum, addedSqlChecksum)));
        jdbc.execute("alter table modeling_plan_execution_binding_view add column writer_source uuid");
        jdbc.update("update modeling_plan_execution_binding_view set writer_source=? where binding_id=? and model_spec_id=?",
            writerSource, bindingId, keptView);
        int previousVersion = jdbc.queryForObject("select version from modeling_plan_execution_binding where id=?", Integer.class, bindingId);
        tx.executeWithoutResult(s -> autoFollow.retireMembers("t", List.of(addedModel), "bob", policies));
        assertThat(jdbc.queryForObject(
            "select writer_source from modeling_plan_execution_binding_view where binding_id=? and model_spec_id=?",
            UUID.class, bindingId, keptView)).isEqualTo(writerSource);
        assertThat(deployments.bindingModelDescriptors("t", planId, bindingId)).containsOnlyKeys(modelId);
        assertThat(jdbc.queryForObject("select version from modeling_plan_execution_binding where id=?", Integer.class, bindingId))
            .isEqualTo(previousVersion + 1);
        assertThat(operationalRuns.loadScope(opGroupR2).entries()).containsExactly(r2Scope);
        assertThat(jdbc.queryForObject("select count(*) from modeling_deleted_plan_dag where binding_id=?", Integer.class,bindingId)).isZero();
        tx.executeWithoutResult(s -> autoFollow.retireMembers("t", List.of(modelId, keptView), "bob", policies));
        tx.executeWithoutResult(s -> autoFollow.retireMembers("t", List.of(modelId, keptView), "bob", policies));
        assertThat(jdbc.queryForObject("select deployment_status from modeling_plan_execution_binding where id=?", String.class, bindingId))
            .isEqualTo("DISABLED");
        assertThat(jdbc.queryForObject("select count(*) from modeling_deleted_plan_dag where binding_id=?", Integer.class, bindingId))
            .isEqualTo(1);
    }

    private static void assertQualityTaskScope(JdbcTemplate jdbc, PlanExecutionDeploymentRepository deployments,
        ModelScheduleAutoFollowService follow) {
        UUID plan = UUID.randomUUID(), candidate = UUID.randomUUID(), group = UUID.randomUUID(), binding = UUID.randomUUID();
        var target = new PlanExecutionDeploymentRepository.DeploymentTarget("t", plan, "dev", "postgres-primary");
        String bundle = "6".repeat(64);
        jdbc.update("insert into modeling_warehouse_plan values (?, 't', 'quality_plan')", plan);
        jdbc.update("""
            insert into modeling_model_release_candidate (id,tenant_id,plan_id,environment,execution_target_key,status,origin,adapter)
            values (?, 't', ?, 'dev','postgres-primary','STRUCTURE_READY','STRUCTURE_BUILD','postgres')
            """, candidate, plan);
        jdbc.update("insert into modeling_materialization_dispatch values (?, 't', ?, 'COMPLETED', 1, now(), 1, ?)", group, candidate, bundle);
        jdbc.execute("""
            create temp table quality_models on commit drop as
            select gen_random_uuid() model_id,gen_random_uuid() impl_id,gen_random_uuid() entry_id,
                   gen_random_uuid() run_id,gen_random_uuid() invocation,name,kind,
                   'model.dts.'||name node,'models/'||name||'.sql' path,
                   case when name like 'biz_dws_quality_goal_%' then
                       'select * from {{ ref(''biz_dwd_quality_goal_period'') }}' else 'select 1 as id' end model_sql
              from (values ('biz_dws_quality_goal_dept_period','table'),('biz_dws_quality_goal_level_period','table'),
                   ('biz_dwd_quality_nonconforming','table'),('biz_dws_quality_ncr_by_unit','table'),
                   ('biz_dws_quality_ncr_by_project','table'),('biz_dws_quality_ncr_by_unit_inspection','table'),
                   ('dim_quality_characteristic_class','table'),('dim_quality_inspection_type','table'),
                   ('dim_quality_goal_standard','table'),('dim_quality_closure_status','table'),('biz_ads_quality_ncr_board','table'),
                   ('biz_dwd_quality_goal_period','view'),('biz_ads_quality_goal_exception','view')) models(name,kind)
            """);
        jdbc.update("""
            insert into modeling_model_spec select model_id,'t',?,2,'DRAFT',1,repeat('1',64),name,'TRANSFORM','DWD',null from quality_models
            """, plan);
        jdbc.update("""
            insert into modeling_model_spec_revision select 't',model_id,1,repeat('1',64),2,jsonb_build_object('name',name,'fields','[]'::jsonb) from quality_models
            """);
        jdbc.update("""
            insert into modeling_model_implementation select impl_id,'t',?,model_id,'ACTIVE',1,repeat('1',64),1,repeat('a',64),
                'DESIGNER_GENERATED',node,kind,'SQL','[]','[]','{}','[]' from quality_models
            """, plan);
        jdbc.update("""
            insert into modeling_model_implementation_revision select 't',impl_id,1,repeat('a',64),'DESIGNER_GENERATED',
                kind,'SQL','[]','[]','{}','[]' from quality_models
            """);
        jdbc.update("""
            insert into modeling_dbt_artifact select gen_random_uuid(),?,model_id,1,repeat('1',64),1,'DESIGNER_GENERATED',
                node,path,path,encode(sha256(convert_to(model_sql,'UTF8')),'hex'),model_sql,'MODEL',kind,'SQL','COMPILED' from quality_models
            """, plan);
        jdbc.update("""
            insert into modeling_model_release_candidate_entry (id,tenant_id,candidate_id,plan_id,model_spec_id,revision,checksum,
                implementation_id,implementation_mode,status,implementation_revision,implementation_checksum,dbt_unique_id,
                target_identifier,artifact_bundle_checksum,dependency_snapshot_checksum)
            select entry_id,'t',?,?,model_id,1,repeat('1',64),impl_id,'DESIGNER_GENERATED','STRUCTURE_READY',
                1,repeat('a',64),node,name,?,repeat('c',64) from quality_models
            """, candidate, plan, bundle);
        jdbc.update("""
            insert into modeling_pipeline_run (id,tenant_id,pipeline_run_group_id,release_candidate_id,release_candidate_entry_id,
                run_purpose,status,model_revision,model_checksum,implementation_revision,implementation_checksum,target,dbt_invocation_id,
                model_spec_id,release_candidate_version,scoped_bundle_checksum,attempt,created_date)
            select run_id,'t',?,?,entry_id,'RELEASE_BUILD','BUILT',1,repeat('1',64),1,repeat('a',64),name,invocation,model_id,1,?,1,now() from quality_models
            """, group, candidate, bundle);
        jdbc.update("""
            insert into modeling_physical_relation_observation select gen_random_uuid(),'t',?,?,run_id,model_id,1,repeat('1',64),
                1,repeat('a',64),'postgres','biadmin','public',name,upper(kind),'[]'::jsonb,repeat('b',64),now(),1,now(),
                true,true,1,invocation,?,'RELEASE_BUILD' from quality_models
            """, candidate, group, bundle);

        var writes = deployments.loadVerifiedStructureScope("t",plan,"dev","postgres-primary").stream()
            .map(PlanExecutionDeploymentRepository::structureEntry).toList();
        var views = deployments.loadVerifiedViewScope("t",plan,"dev","postgres-primary").stream().map(v ->
            new PlanningViewMember(v.modelSpecId(),v.targetIdentifier(),v.targetIdentifier(),v.modelRevision(),
                v.modelChecksum(),v.implementationRevision(),v.implementationChecksum(),v.artifactChecksum())).toList();
        assertThat(writes).hasSize(11);
        assertThat(views).extracting(PlanningViewMember::name).containsExactlyInAnyOrder("biz_dwd_quality_goal_period","biz_ads_quality_goal_exception");
        deployments.createSnapshot(target, writes, binding, "alice", Instant.now(), bundle, null);
        deployments.replaceBindingViews("t",binding,views);
        deployments.markPlanningDefault(target,binding);
        jdbc.update("update modeling_plan_execution_binding set deployment_status='ACTIVE',deployed_checksum=desired_deployment_checksum where id=?",binding);
        var saved = deployments.planningBindings(target).getFirst();
        assertThat(saved.modelIds()).hasSize(13);
        assertThat(saved.writeModelIds()).hasSize(11);
        assertThat(deployments.fixedScope("t",plan,binding)).hasSize(13).filteredOn(PlanExecutionDeploymentRepository.FixedScopeEntry::view).hasSize(2);
        follow.syncPlanningScope(target,saved,writes,"7".repeat(64),"alice",Instant.now());
        var scope = new ModelRunPlanRepository(jdbc,new com.fasterxml.jackson.databind.ObjectMapper()).scope("t",plan,binding);
        assertThat(scope.entries()).hasSize(11);
        var two = writes.stream().filter(entry -> entry.targetIdentifier().startsWith("biz_dws_quality_goal_"))
            .map(PlanExecutionDeploymentRepository.DeploymentEntry::modelSpecId).toList();
        var selected = ModelRunSelection.resolve(scope,two,false,Set.of());
        assertThat(selected.scope().entries()).hasSize(2);
        assertThat(selected.references()).contains("biz_dwd_quality_goal_period");
    }

    private static void assertViewAndTableInputs(JdbcTemplate jdbc, PlanExecutionDeploymentRepository deployments,
        UUID plan, OperationalModelDependencies.Pin view) {
        var output = UUID.randomUUID();
        var outputImpl = UUID.randomUUID();
        var table = new OperationalModelDependencies.Pin(UUID.randomUUID(), 1, "c".repeat(64), 1, "d".repeat(64), "model.dts.fact_table");
        var deps = List.of(view, table).stream().map(pin -> Map.of("modelSpecId", pin.modelSpecId(), "revision", pin.modelRevision(),
            "checksum", pin.modelChecksum(), "implementationRevision", pin.implementationRevision(),
            "implementationChecksum", pin.implementationChecksum(), "dbtUniqueId", pin.dbtUniqueId())).toList();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var snapshot = Map.of("modelSpecId", output, "modelRevision", 1, "modelChecksum", view.modelChecksum(),
            "dependencyChecksum", table.modelChecksum(), "modelInputs", deps);
        String inputs = json.valueToTree(List.of(Map.of("generatorType", "DBT", "config",
            Map.of("dependencyChecksum", table.modelChecksum(), "dependencySnapshot", snapshot)))).toString();
        jdbc.update("insert into modeling_model_spec_revision values ('t', ?, 1, ?, 2, '{}'::jsonb)", output, view.modelChecksum());
        jdbc.update("insert into modeling_model_implementation (id, tenant_id, plan_id, model_spec_id) values (?, 't', ?, ?)",
            outputImpl, plan, output);
        jdbc.update("""
            insert into modeling_model_implementation_revision (tenant_id, implementation_id, revision, content_checksum, input_mode, inputs_json)
            values ('t', ?, 1, ?, 'GENERATED', ?::jsonb)
            """, outputImpl, view.implementationChecksum(), inputs);
        var viewFile = new DbtScopedProjectService.CandidateArtifact("models/dwd_fund.sql",
            ModelRunPlanSqlCompiler.sha256("select 42 as amount"), "select 42 as amount", "MODEL", "view");
        var viewEntry = new DbtScopedProjectService.CandidateArtifactEntry(view.modelSpecId(), 1, view.modelChecksum(),
            1, view.implementationChecksum(), view.dbtUniqueId(), List.of(viewFile));
        var out = new DbtScopedProjectService.CandidateArtifactEntry(output, 1, view.modelChecksum(), 1,
            view.implementationChecksum(), "model.dts.summary", List.of());
        var repository = org.mockito.Mockito.spy(deployments);
        var ref = new PlanExecutionDeploymentRepository.PinnedArtifactRef(view.modelSpecId(), view.modelRevision(), view.modelChecksum(),
            view.implementationRevision(), view.implementationChecksum(), view.dbtUniqueId());
        org.mockito.Mockito.doReturn(List.of(viewEntry)).when(repository).artifactsForPins("t", plan, List.of(ref));
        var projects = mock(DbtScopedProjectService.class);
        var resolver = new GeneratedModelDependencyPins(jdbc,
            mock(com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository.class), mock(ModelingSourceScopeGuard.class));
        resolver.prepareDeployment("t", plan, "dev", "postgres-primary", List.of(out), Map.of(), repository, projects);
        org.mockito.ArgumentCaptor<List<FrozenDbtView>> capturedViews = org.mockito.ArgumentCaptor.captor();
        org.mockito.Mockito.verify(projects).prepareDeployment(eq(List.of(out)), eq(List.of(table)), capturedViews.capture());
        var expected = FrozenDbtView.from(view, List.of(output), viewEntry);
        assertThat(capturedViews.getValue()).singleElement().satisfies(frozen -> {
            assertThat(frozen.pin()).isEqualTo(expected.pin());
            assertThat(frozen.consumers()).isEqualTo(expected.consumers());
            assertThat(frozen.files()).isEqualTo(expected.files());
            assertThat(frozen.inputs().mode()).isEqualTo("GENERATED");
        });
        jdbc.update("""
            update modeling_model_implementation_revision set input_mode='UPSTREAM_MODEL', inputs_json=?::jsonb
            where implementation_id=? and revision=1
            """, json.valueToTree(deps).toString(), outputImpl);
        var explicitProjects = mock(DbtScopedProjectService.class);
        resolver.prepareDeployment("t", plan, "dev", "postgres-primary", List.of(out), Map.of(), repository, explicitProjects);
        org.mockito.Mockito.verify(explicitProjects).prepareDeployment(List.of(out), List.of(table), capturedViews.getValue());
    }

    @Test
    void frozenViewReadsOnlyItsChosenSourceBindingTaskAndBatch(@org.junit.jupiter.api.io.TempDir java.nio.file.Path project) throws Exception {
        String schema = "source_view_" + UUID.randomUUID().toString().replace("-", "");
        var jdbc = schemaJdbc(schema);
        jdbc.execute("create table physical_goals(amount int, _dts_task_id int, _dts_batch_id text)");
        jdbc.execute("insert into physical_goals values (42,7,'batch-11'),(71,7,'batch-10'),(80,8,'batch-11')");
        UUID binding = UUID.randomUUID();
        var source = new ImportedDbtSourceDefinitions.Definition("logical", "goals", binding);
        var definition = testArtifact(ImportedDbtSourceDefinitions.path(source),
            ImportedDbtSourceDefinitions.storedContent(source), "SOURCE", "source");
        var summary = new CandidateArtifactEntry(UUID.randomUUID(),1,"a".repeat(64),1,"b".repeat(64),"model.quality.summary",
            List.of(testArtifact("models/summary.sql", "select amount from {{ ref('detail') }}", "MODEL", "table"),
                testArtifact("models/summary.yml", """
                    version: 2
                    models:
                      - name: summary
                        columns:
                          - name: amount
                            data_type: integer
                    """, "MODEL", "table")));
        var detail = new CandidateArtifactEntry(UUID.randomUUID(),1,"a".repeat(64),1,"c".repeat(64),"model.quality.detail",
            List.of(testArtifact("models/detail.sql", "select amount from {{ source('logical','goals') }}", "MODEL", "VIEW"), definition));
        var pin = new OperationalModelDependencies.Pin(detail.modelSpecId(),1,detail.modelChecksum(),1,
            detail.implementationChecksum(),detail.dbtUniqueId());
        var frozen = FrozenDbtView.from(pin, List.of(summary.modelSpecId()), detail);
        FrozenDbtView.write(project, List.of(frozen));
        var entries = FrozenDbtView.attach(List.of(summary), FrozenDbtView.read(project));
        var fact = new ModelRunPlanContract.InputFact(binding,"v1",7,11,"batch-11",1,schema,"physical_goals",
            UUID.randomUUID().toString(), null, Instant.EPOCH);
        var request = new ModelRunPlanContract.Request(1, ModelRunPlanContract.Mode.INITIALIZE,
            List.of(new ModelRunPlanContract.SourceBatch(binding,"v1",7,"batch-11",11,null)),null,
            new ModelRunPlanContract.Budget(100,100,java.math.BigDecimal.valueOf(10000),30,1));
        var queries = ModelRunPlanSqlCompiler.compile(entries,List.of(fact),request);
        assertThat(jdbc.queryForList(queries.getFirst().sql(), Integer.class)).containsExactly(42);
        assertThatThrownBy(() -> ModelRunPlanSqlCompiler.compile(entries,List.of(),request)).hasMessageContaining("输入批次");

        var plan = new ModelRunPlanContract.View(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),1,"dev","postgres-primary",
            null,"scope","deployment","bundle","f".repeat(64),request,List.of(fact),List.of(),List.of(),Instant.EPOCH,
            Instant.EPOCH.plusSeconds(60),null);
        var files = ModelRunPlanArtifacts.attach(entries,plan,Map.of(),new com.fasterxml.jackson.databind.ObjectMapper()
            .findAndRegisterModules(),"t",UUID.randomUUID()).getFirst().artifacts();
        String input = ModelRunPlanArtifacts.inputName(fact);
        assertThat(files).filteredOn(file -> file.path().equals(FrozenDbtView.path(pin.dbtUniqueId()))).singleElement()
            .satisfies(file -> assertThat(file.content()).contains("ref('" + input + "')").doesNotContain("source(", "physical_goals"));
        assertThat(files).filteredOn(file -> file.path().equals("models/_dts_run_plan/" + input + ".sql")).singleElement()
            .satisfies(file -> assertThat(file.content()).contains("source('__dts_plan_inputs','" + input + "')"));
    }

    private static CandidateArtifact testArtifact(String path, String content, String kind, String materialization) {
        return new CandidateArtifact(path, ModelRunPlanSqlCompiler.sha256(content), content, kind, materialization);
    }

    @Test
    void descriptionOnlyEditSyncsColumnCommentsPreservingOdsTableMarkerAndKeepsReady() throws Exception {
        String schema = "s109_comments_" + UUID.randomUUID().toString().replace("-", "");
        var jdbc = schemaJdbc(schema);
        new ResourceDatabasePopulator(new ClassPathResource("modeling/ods-deployment-evidence-schema.sql"))
            .execute(jdbc.getDataSource());
        jdbc.execute("alter table modeling_physical_relation_observation add column if not exists data_source_id uuid");

        String dbName = jdbc.queryForObject("select current_database()", String.class);
        UUID sourceId = UUID.randomUUID(), planId = UUID.randomUUID(), modelId = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID(), groupId = UUID.randomUUID(), runId = UUID.randomUUID(), invId = UUID.randomUUID();
        String marker = "dts:ods:v1:model=" + modelId + ";pv=" + UUID.randomUUID();

        jdbc.execute("create table " + schema + ".ods_fund (id bigint primary key, amount numeric(18,2))");
        jdbc.execute("comment on table " + schema + ".ods_fund is '" + marker + "'");
        jdbc.execute("comment on column " + schema + ".ods_fund.amount is '初始金额说明'");

        jdbc.update("""
            insert into modeling_model_release_candidate (id, tenant_id, plan_id, environment, execution_target_key, status, origin, adapter)
            values (?, 't', ?, 'dev', 'postgres-primary', 'STRUCTURE_READY', 'STRUCTURE_BUILD', 'postgres')
            """, candidateId, planId);
        jdbc.update("""
            insert into modeling_pipeline_run (id, tenant_id, pipeline_run_group_id, release_candidate_id, run_purpose, status,
                model_revision, model_checksum, implementation_revision, implementation_checksum, target, dbt_invocation_id,
                model_spec_id, release_candidate_version, scoped_bundle_checksum, attempt, created_date)
            values (?, 't', ?, ?, 'RELEASE_BUILD', 'BUILT', 1, 'c1', 1, 'i1', 'ods_fund', ?, ?, 1, 's1', 1, now())
            """, runId, groupId, candidateId, invId, modelId);
        jdbc.update("""
            insert into modeling_physical_relation_observation (id, tenant_id, release_candidate_id, pipeline_run_group_id,
                pipeline_run_id, model_spec_id, model_revision, model_checksum, implementation_revision, implementation_checksum,
                adapter, database_name, schema_name, identifier, actual_type, actual_columns, metadata_checksum, observed_at,
                observation_attempt, created_date, verified, relation_exists, release_candidate_version, dbt_invocation_id,
                scoped_bundle_checksum, run_purpose, data_source_id)
            values (?, 't', ?, ?, ?, ?, 1, 'c1', 1, 'i1', 'postgres', ?, ?, 'ods_fund', 'TABLE', '[]'::jsonb, 'm1', now(),
                1, now(), true, true, 1, ?, 's1', 'RELEASE_BUILD', ?)
            """, UUID.randomUUID(), candidateId, groupId, runId, modelId, dbName, schema, invId, sourceId);

        var targets = mock(DbtTargetConnectionFactory.class);
        var runtime = new DbtTargetConnectionFactory.RuntimeTarget(
            sourceId, dbName, schema, "postgres", POSTGRES.getJdbcUrl(),
            POSTGRES.getUsername(), POSTGRES.getPassword(), "cred-v1");
        when(targets.resolveRuntimeTarget()).thenReturn(runtime);
        when(targets.open(runtime)).thenAnswer(call ->
            DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));

        ModelSpecView r1 = mockModel(modelId, 1, "旧表说明", List.of(
            mockField("id", "bigint", FieldRole.KEY, false, "主键"),
            mockField("amount", "numeric(18,2)", FieldRole.MEASURE, true, "初始金额说明")
        ));
        ModelSpecView r2 = mockModel(modelId, 2, "新表业务说明", List.of(
            mockField("id", "bigint", FieldRole.KEY, false, "主键"),
            mockField("amount", "numeric(18,2)", FieldRole.MEASURE, true, "更新后的科研经费金额说明")
        ));

        String fp1 = ModelBuildFingerprint.fromView(r1);
        String fp2 = ModelBuildFingerprint.fromView(r2);
        assertThat(fp2).isEqualTo(fp1);

        new ModelColumnCommentSynchronizer(jdbc, targets).syncIfDescriptionsChanged("t", r1, r2);

        // Verify column comment updated while ODS table marker comment remained untouched!
        String tableComment = jdbc.queryForObject(
            "select obj_description((? || '.ods_fund')::regclass, 'pg_class')", String.class, schema);
        String colComment = jdbc.queryForObject(
            "select col_description((? || '.ods_fund')::regclass, 2)", String.class, schema);
        assertThat(tableComment).isEqualTo(marker);
        assertThat(colComment).isEqualTo("更新后的科研经费金额说明");

        // Verify pure-build state stays READY (构建完成) despite revision 1 -> 2
        var deployed = new ModelProgressObservationRepository.Deployment(1, "c1", 1, "i1", fp1);
        var state = ModelCurrentProgressResolver.pureBuild(2, fp2, "i1", null, deployed, false);
        assertThat(state.state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(state.message()).isEqualTo("构建完成");
    }

    @Test
    void reusedNonEmptyOdsShowsBuildReadyAllowsDownstreamBuildGatesRunUntilConfirmed() {
        String schema = "s109_reuse_" + UUID.randomUUID().toString().replace("-", "");
        var jdbc = schemaJdbc(schema);
        jdbc.execute("""
            create table modeling_model_spec(id uuid, tenant_id text, plan_id uuid, name text, model_type text,
                layer text, revision int, current_checksum text, contract_version int, status text, import_reset_id uuid);
            create table modeling_model_implementation(tenant_id text, model_spec_id uuid, model_revision int,
                model_checksum text, status text, implementation_revision int, current_implementation_checksum text);
            create table modeling_ods_target(id uuid, tenant_id text, model_spec_id uuid, execution_target_key text,
                data_source_id uuid, database_name text, schema_name text, identifier text, object_id bigint,
                physical_version uuid, data_state text, confirmed_by text, confirmed_at timestamptz,
                updated_at timestamptz, schema_fingerprint text);
            create table modeling_ods_rebuild(target_id uuid, state text);
            create table modeling_ods_ingestion_evidence(id uuid, target_id uuid, physical_version uuid, object_id bigint,
                execution_id bigint, task_revision_id bigint, effective_checksum text, completed_at timestamptz,
                rows_written bigint, evidence_checksum text);
            """);
        new ResourceDatabasePopulator(new ClassPathResource("modeling/ods-deployment-evidence-schema.sql"))
            .execute(jdbc.getDataSource());

        UUID planId = UUID.randomUUID(), odsId = UUID.randomUUID(), dwdId = UUID.randomUUID();
        UUID targetRowId = UUID.randomUUID(), sourceId = UUID.randomUUID(), pv = UUID.randomUUID();
        String csum = "a".repeat(64), fp = "f".repeat(64);
        String snapshotOds = "{\"name\":\"ods_old\",\"modelType\":\"SOURCE\",\"layer\":\"ODS\",\"fields\":[{\"name\":\"id\",\"dataType\":\"bigint\",\"role\":\"KEY\",\"nullable\":false}]}";
        String snapshotDwd = "{\"name\":\"dwd_child\",\"modelType\":\"TRANSFORM\",\"layer\":\"DWD\",\"fields\":[{\"name\":\"id\",\"dataType\":\"bigint\",\"role\":\"KEY\",\"nullable\":false}]}";

        // Step 1: Reused non-empty old ODS table (data_state = EXISTING_UNVERIFIED, verified structure build)
        jdbc.update("insert into modeling_model_spec values (?, 't', ?, 'ods_old', 'SOURCE', 'ODS', 1, ?, 2, 'DRAFT', null)", odsId, planId, csum);
        jdbc.update("insert into modeling_model_spec_revision values ('t', ?, 1, ?, 2, ?::jsonb)", odsId, csum, snapshotOds);
        jdbc.update("insert into modeling_model_implementation values ('t', ?, 1, ?, 'ACTIVE', 1, ?)", odsId, csum, csum);
        jdbc.update("insert into modeling_ods_target values (?, 't', ?, 'postgres-primary', ?, 'biadmin', 'public', 'ods_old', 777, ?, 'EXISTING_UNVERIFIED', null, null, now(), ?)",
            targetRowId, odsId, sourceId, pv, fp);
        insertVerifiedBuild(jdbc, planId, odsId, "ods_old", csum);

        var ingestionClient = mock(OdsIngestionEvidenceClient.class);
        when(ingestionClient.observations(anyList())).thenAnswer(call -> {
            List<OdsIngestionEvidenceClient.ObservationScope> scopes = call.getArgument(0);
            var arr = new com.fasterxml.jackson.databind.ObjectMapper().createArrayNode();
            for (var s : scopes) {
                arr.addObject().put("scopeId", s.scopeId().toString()).putNull("latest").putNull("physical").putNull("task");
            }
            return arr.toString();
        });
        var obsRepo = new ModelProgressObservationRepository(jdbc, ingestionClient);
        var odsPrep = new OdsPreparationRepository(jdbc, ingestionClient);

        var deployedOds = obsRepo.deployments("t", "dev", "postgres-primary", List.of(odsId)).get(odsId);
        var odsBuildState = ModelCurrentProgressResolver.pureBuild(1, deployedOds.structuralFingerprint(), csum, null, deployedOds, false);
        var odsDetailObs = obsRepo.observations("t", "dev", List.of(odsId)).get(odsId);
        var odsDataDetail = ModelCurrentProgressResolver.ods(odsDetailObs);

        // ODS pure-build state is READY (构建完成), while detail/dialog still flags 历史数据待确认!
        assertThat(odsBuildState.state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(odsBuildState.message()).isEqualTo("构建完成");
        assertThat(odsDataDetail.reasonCode()).isEqualTo("ODS_HISTORY_CONFIRMATION_REQUIRED");
        assertThat(odsDataDetail.message()).isEqualTo("原表已复用 · 历史数据待确认");

        // Step 2: Build downstream DWD table BEFORE confirming ODS historical data -> succeeds and shows 构建完成!
        jdbc.update("insert into modeling_model_spec values (?, 't', ?, 'dwd_child', 'TRANSFORM', 'DWD', 1, ?, 2, 'DRAFT', null)", dwdId, planId, csum);
        jdbc.update("insert into modeling_model_spec_revision values ('t', ?, 1, ?, 2, ?::jsonb)", dwdId, csum, snapshotDwd);
        jdbc.update("insert into modeling_model_implementation values ('t', ?, 1, ?, 'ACTIVE', 1, ?)", dwdId, csum, csum);
        insertVerifiedBuild(jdbc, planId, dwdId, "dwd_child", csum);

        var deployedDwd = obsRepo.deployments("t", "dev", "postgres-primary", List.of(dwdId)).get(dwdId);
        var dwdBuildState = ModelCurrentProgressResolver.pureBuild(1, deployedDwd.structuralFingerprint(), csum, null, deployedDwd, false);
        assertThat(dwdBuildState.state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(dwdBuildState.message()).isEqualTo("构建完成");

        // Step 3: Initiating downstream run checks ODS data readiness -> gates on EXISTING_UNVERIFIED with 历史数据待确认!
        assertThat(OdsDataReadiness.ready(mockPrep("EXISTING_UNVERIFIED"))).isFalse();

        // Step 4: Confirm historical data on ODS -> DB state becomes READY_CONFIRMED and downstream run gate passes!
        odsPrep.confirmData(targetRowId, fp, "alice");
        var targetAfter = odsPrep.targets(sourceId, "biadmin", "public", List.of("ods_old")).getFirst();
        assertThat(targetAfter.dataState()).isEqualTo("READY_CONFIRMED");
        assertThat(targetAfter.confirmedBy()).isEqualTo("alice");

        assertThat(OdsDataReadiness.ready(mockPrep(targetAfter.dataState()))).isTrue();
        var odsDetailAfter = ModelCurrentProgressResolver.ods(obsRepo.observations("t", "dev", List.of(odsId)).get(odsId));
        assertThat(odsDetailAfter.state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(odsDetailAfter.reasonCode()).isEqualTo("ODS_DATA_CONFIRMED");
    }

    @Test
    void onlyCurrentGeneratedSchemaOnlyInputsAreExcludedFromWorkbenchTasks() {
        var jdbc = schemaJdbc("workbench_roles_" + UUID.randomUUID().toString().replace("-", ""));
        jdbc.execute("create table modeling_model_implementation (tenant_id text, model_spec_id uuid, input_mode text, inputs_json jsonb)");
        UUID generated = UUID.randomUUID(), dbt = UUID.randomUUID(), regular = UUID.randomUUID(), otherMode = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_model_implementation values
            ('t', ?, 'GENERATED', '[{"generatorType":"SCHEMA_ONLY"}]'),
            ('t', ?, 'GENERATED', '[{"generatorType":"DBT","config":{"buildMode":"SCHEMA_ONLY"}}]'),
            ('t', ?, 'GENERATED', '[{"generatorType":"DBT","config":{"buildMode":"DATA_BUILD"}}]'),
            ('t', ?, 'UPSTREAM_MODEL', '[]'),
            ('other', ?, 'GENERATED', '[{"generatorType":"SCHEMA_ONLY"}]')
            """, generated, dbt, regular, otherMode, regular);
        var models = new ModelSpecRepository(jdbc, new ObjectMapper());
        assertThat(models.schemaOnlyModelIds("t", List.of(generated, dbt, regular, otherMode))).containsExactlyInAnyOrder(generated, dbt);
        assertThat(models.schemaOnlyModelIds("t", List.of(dbt))).containsExactly(dbt);
    }

    private static JdbcTemplate schemaJdbc(String schema) {
        var root = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        root.execute("create schema " + schema);
        var ds = new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        ds.setSchema(schema);
        return new JdbcTemplate(ds);
    }

    private static void insertVerifiedBuild(JdbcTemplate jdbc, UUID planId, UUID modelId, String table, String csum) {
        UUID cand = UUID.randomUUID(), entry = UUID.randomUUID(), grp = UUID.randomUUID(), run = UUID.randomUUID(), inv = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_model_release_candidate(id, tenant_id, plan_id, environment, execution_target_key, status, origin, adapter)
            values (?, 't', ?, 'dev', 'postgres-primary', 'STRUCTURE_READY', 'STRUCTURE_BUILD', 'postgres')
            """, cand, planId);
        jdbc.update("""
            insert into modeling_model_release_candidate_entry(id, candidate_id, tenant_id, plan_id, model_spec_id, revision, checksum,
                implementation_revision, implementation_checksum, status, target_identifier)
            values (?, ?, 't', ?, ?, 1, ?, 1, ?, 'STRUCTURE_READY', ?)
            """, entry, cand, planId, modelId, csum, csum, table);
        jdbc.update("insert into modeling_materialization_dispatch values (?, 't', ?, 'COMPLETED', 1, now(), 1, ?)", grp, cand, csum);
        jdbc.update("""
            insert into modeling_pipeline_run values (?, 't', ?, ?, ?, 'RELEASE_BUILD', 'BUILT', 1, ?, 1, ?, ?, ?, ?, 1, ?, 1, now())
            """, run, grp, cand, entry, csum, csum, table, inv, modelId, csum);
        jdbc.update("""
            insert into modeling_physical_relation_observation values (?, 't', ?, ?, ?, ?, 1, ?, 1, ?, 'postgres', 'biadmin', 'public',
                ?, 'TABLE', '[]'::jsonb, ?, now(), 1, now(), true, true, 1, ?, ?, 'RELEASE_BUILD')
            """, UUID.randomUUID(), cand, grp, run, modelId, csum, csum, table, csum, inv, csum);
    }

    private static OdsPreparationService.Preparation mockPrep(String dataState) {
        var prep = mock(OdsPreparationService.Preparation.class);
        when(prep.managed()).thenReturn(true);
        when(prep.action()).thenReturn(OdsSchemaDiff.Action.REUSE);
        when(prep.blockers()).thenReturn(List.of());
        when(prep.dataState()).thenReturn(dataState);
        return prep;
    }

    private static ModelSpecView mockModel(UUID id, int rev, String desc, List<ModelField> fields) {
        ModelSpecView v = mock(ModelSpecView.class);
        when(v.id()).thenReturn(id);
        when(v.revision()).thenReturn(rev);
        when(v.name()).thenReturn("ods_fund");
        when(v.description()).thenReturn(desc);
        when(v.modelType()).thenReturn(ModelType.SOURCE);
        when(v.layer()).thenReturn(Layer.ODS);
        when(v.fields()).thenReturn(fields);
        return v;
    }

    private static ModelField mockField(String name, String dataType, FieldRole role, boolean nullable, String desc) {
        ModelField f = mock(ModelField.class);
        when(f.name()).thenReturn(name);
        when(f.dataType()).thenReturn(dataType);
        when(f.role()).thenReturn(role);
        when(f.nullable()).thenReturn(nullable);
        when(f.displayName()).thenReturn(desc);
        return f;
    }
}
