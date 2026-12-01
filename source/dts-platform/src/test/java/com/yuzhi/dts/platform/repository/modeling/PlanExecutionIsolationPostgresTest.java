package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real SQL regression: editing or withdrawing publication must not rewrite the deployed model snapshot. */
@Testcontainers
class PlanExecutionIsolationPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @Test void explicitDeploymentLocksPublishedRevisionAndActivationBeforeRunningAnOlderRevision() throws Exception {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        jdbc.execute("""
            create table modeling_warehouse_plan (id uuid primary key, tenant_id text);
            create table modeling_model_spec (id uuid primary key, tenant_id text, plan_id uuid, contract_version int,
                status text, revision int, current_checksum text);
            create table modeling_model_spec_revision (tenant_id text, model_spec_id uuid, revision int,
                content_checksum text, snapshot_json jsonb);
            create table modeling_model_implementation (id uuid primary key, tenant_id text, model_spec_id uuid,
                model_revision int, implementation_revision int, current_implementation_checksum text, ownership text, dbt_unique_id text);
            create table modeling_model_implementation_revision (tenant_id text, implementation_id uuid,
                revision int, content_checksum text, ownership text);
            create table modeling_dbt_artifact (id uuid primary key, model_spec_id uuid, revision int,
                model_checksum text, implementation_revision int, ownership text, dbt_unique_id text,
                artifact_key text, path text, content_checksum text, content text, node_kind text,
                materialization text, artifact_type text, status text);
            create table modeling_model_lifecycle_event (id uuid primary key, tenant_id text, model_spec_id uuid,
                model_revision int, model_checksum text, event_type text, status text, details_json jsonb, created_date timestamptz);
            create table modeling_model_release_candidate (id uuid primary key, tenant_id text, plan_id uuid, environment text,
                execution_target_key text, status text, last_modified_date timestamptz);
            create table modeling_plan_execution_binding (id uuid primary key, tenant_id text, plan_id uuid,
                environment text, execution_target_key text, version int, schedule_mode text, cron_expression text, timezone text,
                desired_scope_checksum text, desired_deployment_checksum text, deployed_checksum text, dag_id text,
                deployment_status text, activation_required boolean, airflow_paused boolean, created_by text, created_date timestamptz,
                last_modified_by text, last_modified_date timestamptz, last_error_code text, last_error_message text,
                job_key text, job_revision int, dependency_bundle_checksum text, deployment_request_checksum text,
                unique(tenant_id, plan_id, environment, execution_target_key, job_key, job_revision));
            create table modeling_plan_execution_binding_entry (id uuid primary key, tenant_id text, binding_id uuid,
                model_spec_id uuid, published_release_id uuid, model_revision int, dbt_unique_id text, target_identifier text,
                artifact_checksum text, dependency_snapshot_checksum text, created_date timestamptz,
                definition_publication_id uuid, model_checksum text, implementation_id uuid,
                implementation_revision int, implementation_checksum text);
            create table modeling_pipeline_run (id uuid primary key, tenant_id text, model_spec_id uuid, idempotency_key text,
                status text, airflow_dag_id text, airflow_run_id text, dbt_selector text, target text, started_date timestamptz,
                version int, created_date timestamptz, last_modified_date timestamptz, plan_id uuid, model_revision int,
                model_checksum text, repair_path text, pipeline_run_group_id uuid, implementation_revision int,
                implementation_checksum text, environment text, run_purpose text, attempt int, artifact_bundle_checksum text,
                dbt_invocation_id uuid, execution_binding_id uuid, binding_version int, trigger_type text, logical_date timestamptz,
                scope_checksum text, operational_active_claim_key text);
            create table modeling_operational_run_dispatch (id uuid primary key, tenant_id text, binding_id uuid,
                binding_version int, trigger_type text, logical_date timestamptz, execution_target_key text, target_name text,
                airflow_dag_id text, airflow_run_id text, scope_checksum text, initiator_id text, status text,
                dispatch_attempts int, next_attempt_at timestamptz, created_at timestamptz, last_modified_at timestamptz, project_bundle_checksum text, profile_lease_id uuid, last_error_code text);
            create table modeling_dbt_runtime_profile_lease (id uuid primary key, tenant_id text, credential_version_ref text);
            """);
        UUID plan=UUID.randomUUID(), model=UUID.randomUUID(), release=UUID.randomUUID(), candidateId=UUID.randomUUID();
        String publishedChecksum="a".repeat(64), draftChecksum="b".repeat(64);
        jdbc.update("insert into modeling_warehouse_plan values (?, 't')", plan);
        jdbc.update("insert into modeling_model_spec values (?, 't', ?, 2, 'DRAFT', 3, ?)", model, plan, draftChecksum);
        UUID implementation = UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec_revision values ('t', ?, 2, ?, ?::jsonb)",
            model, publishedChecksum, "{\"fields\":[{\"name\":\"account_id\"}]}");
        jdbc.update("insert into modeling_model_implementation values (?, 't', ?, 2, 1, ?, 'DESIGNER_GENERATED', 'model.dts.budget')",
            implementation, model, "e".repeat(64));
        jdbc.update("insert into modeling_model_implementation_revision values ('t', ?, 1, ?, 'DESIGNER_GENERATED')",
            implementation, "e".repeat(64));
        jdbc.update("insert into modeling_dbt_artifact values (?, ?, 2, ?, 1, 'DESIGNER_GENERATED', 'model.dts.budget', " +
            "'budget', 'models/budget.sql', ?, 'select 42 as account_id', 'MODEL', 'table', 'SQL', 'COMPILED')",
            UUID.randomUUID(), model, publishedChecksum, "f".repeat(64));
        String facts = new ObjectMapper().writeValueAsString(java.util.Map.of(
            "executionTargetKey", "warehouse", "environment", "prod", "dbtUniqueId", "model.dts.budget", "targetIdentifier", "budget",
            "artifactChecksum", "c".repeat(64), "dependencySnapshotChecksum", "d".repeat(64), "physicalAssetId", UUID.randomUUID(),
            "implementationRevision", 1, "implementationChecksum", "e".repeat(64)));
        jdbc.update("insert into modeling_model_lifecycle_event values (?, 't', ?, 2, ?, 'RELEASE', 'PUBLISHED', ?::jsonb, now())", release, model, publishedChecksum, facts);
        jdbc.update("insert into modeling_model_release_candidate values (?, 't', ?, 'prod', 'warehouse', 'PUBLISHED', now())", candidateId, plan);
        jdbc.execute("""
            alter table modeling_model_spec_revision add column contract_version int default 2;
            alter table modeling_model_implementation add column plan_id uuid;
            alter table modeling_model_implementation_revision add column materialization text default 'table';
            alter table modeling_model_implementation_revision add column input_mode text default 'GENERATED';
            alter table modeling_model_implementation_revision add column inputs_json jsonb default '[]';
            alter table modeling_model_implementation_revision add column field_mappings_json jsonb default '[]';
            alter table modeling_model_implementation_revision add column settings_json jsonb default '{}';
            alter table modeling_dbt_artifact add column plan_id uuid;
            alter table modeling_model_lifecycle_event add column plan_id uuid;
            create table modeling_model_definition_event (id uuid,tenant_id text,model_spec_id uuid,
                model_revision int,model_checksum text,action text);
            create table modeling_model_release_candidate_entry (id uuid primary key, tenant_id text, candidate_id uuid,
                model_spec_id uuid, revision int, checksum text, implementation_id uuid, implementation_revision int,
                implementation_checksum text, target_identifier text, status text, dbt_unique_id text,
                dependency_snapshot_checksum text);
            alter table modeling_model_release_candidate add column origin text, add column adapter text;
            alter table modeling_model_spec add column import_reset_id uuid, add column model_type text, add column layer text;
            alter table modeling_model_implementation add column materialization text, add column input_mode text,
                add column inputs_json jsonb;
            alter table modeling_pipeline_run add column release_candidate_id uuid, add column release_candidate_entry_id uuid,
                add column release_candidate_version int, add column scoped_bundle_checksum text;
            create table modeling_materialization_dispatch (tenant_id text, id uuid, candidate_id uuid, candidate_version int,
                scoped_bundle_checksum text, status text);
            create table modeling_physical_relation_observation (id uuid, tenant_id text, pipeline_run_id uuid,
                observation_attempt int, created_date timestamptz, release_candidate_id uuid, pipeline_run_group_id uuid,
                release_candidate_version int, dbt_invocation_id uuid, scoped_bundle_checksum text, run_purpose text,
                model_spec_id uuid, model_revision int, model_checksum text, implementation_revision int,
                implementation_checksum text, identifier text, adapter text, actual_type text, verified boolean, relation_exists boolean,
                metadata_checksum text, observed_at timestamptz);
            create table modeling_ods_generation_fence (tenant_id text, model_spec_id uuid, execution_target_key text,
                suspended boolean, invalidated_before timestamptz);
            alter table modeling_plan_execution_binding_entry add column structure_candidate_id uuid;
            alter table modeling_plan_execution_binding_entry add constraint ck_model_execution_entry_origin check (true);
            """);
        jdbc.update("update modeling_model_implementation set plan_id=?", plan);
        jdbc.update("update modeling_dbt_artifact set plan_id=?", plan);
        jdbc.update("update modeling_model_lifecycle_event set plan_id=?", plan);
        try (var resource = getClass().getResourceAsStream("/config/liquibase/changelog/20261116_07_definition_execution_binding.xml")) {
            String changelog = new String(java.util.Objects.requireNonNull(resource).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            int start = changelog.indexOf("CREATE VIEW modeling_execution_binding_entry_snapshot");
            jdbc.execute(changelog.substring(start, changelog.indexOf(';', start) + 1));
        }
        try (var resource = getClass().getResourceAsStream("/config/liquibase/changelog/20261119_02_structure_build_schedule_follow.xml")) {
            String changelog = new String(java.util.Objects.requireNonNull(resource).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            int start = changelog.indexOf("ALTER TABLE modeling_plan_execution_binding_entry DROP CONSTRAINT");
            int end = changelog.indexOf("]]></sql>", start);
            jdbc.execute(changelog.substring(start, end));
        }
        var candidate=mock(CandidateView.class);
        when(candidate.id()).thenReturn(candidateId); when(candidate.tenantId()).thenReturn("t"); when(candidate.planId()).thenReturn(plan);
        when(candidate.environment()).thenReturn("prod"); when(candidate.executionTargetKey()).thenReturn("warehouse");
        var publications=new CandidatePublicationRepository(jdbc, new ObjectMapper());
        var deployments=new PlanExecutionDeploymentRepository(jdbc);
        assertThat(deployments.publishedTargets("t", plan, Set.of(model))).containsExactly(candidateId);
        assertThat(deployments.publishedTargets("other", plan, Set.of(model))).isEmpty();
        var scope=publications.loadPublishedScope(candidate);
        assertThat(scope).hasSize(1); assertThat(scope.getFirst().modelRevision()).isEqualTo(2);
        UUID deploymentId = UUID.randomUUID();
        tx.executeWithoutResult(status -> deployments.createSnapshot(candidate, scope, deploymentId, "operator", Instant.now(), "f".repeat(64)));
        var binding=deployments.bindings("t", plan, false).getFirst();
        assertThat(binding.status()).isEqualTo("DEPLOYING");
        assertThat(new PlanExecutionBindingRepository(jdbc).requiresActivation(binding.id())).isTrue();
        assertThat(jdbc.queryForObject("select airflow_paused from modeling_plan_execution_binding", Boolean.class)).isTrue();
        // Replaying a request keeps its independent immutable deployment and control version.
        assertThat(deployments.replay("t", plan, deploymentId, "operator", java.util.List.of(release))).isPresent();
        assertThat(deployments.bindings("t", plan, false).getFirst().version()).isEqualTo(1);
        jdbc.update("update modeling_plan_execution_binding set deployment_status='ACTIVE', deployed_checksum=desired_deployment_checksum, dependency_bundle_checksum=repeat('6',64)");
        binding=deployments.bindings("t", plan, false).getFirst();
        assertThat(deployments.enable("t", binding, "operator")).isTrue();
        assertThat(deployments.enable("t", binding, "operator")).isFalse();
        assertThat(new PlanExecutionBindingRepository(jdbc).requiresActivation(binding.id())).isFalse();
        // Withdrawal changes publication only; an explicitly deployed snapshot still identifies revision 2.
        jdbc.update("update modeling_model_lifecycle_event set status='ROLLED_BACK'");
        String checksum=jdbc.queryForObject("select desired_deployment_checksum from modeling_plan_execution_binding", String.class);
        UUID bindingId=binding.id();
        tx.executeWithoutResult(status -> new PlanOperationalRunRepository(jdbc).open("t", plan, bindingId, "run-1", "CRON", Instant.now(), "prod", checksum, Instant.now()));
        assertThat(jdbc.queryForObject("select model_revision from modeling_pipeline_run", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select model_checksum from modeling_pipeline_run", String.class)).isEqualTo(publishedChecksum);

        // The deployed implementation remains runnable after both editable heads move.
        jdbc.update("update modeling_model_implementation set model_revision=3, implementation_revision=2, " +
            "current_implementation_checksum=?, ownership='DBT_MANAGED', dbt_unique_id='model.dts.changed'",
            "9".repeat(64));
        var runs = new PlanOperationalRunRepository(jdbc);
        UUID groupId = jdbc.queryForObject("select pipeline_run_group_id from modeling_pipeline_run", UUID.class);
        var artifact = runs.loadScope(groupId).entries().getFirst();
        assertThat(artifact.modelRevision()).isEqualTo(2);
        assertThat(artifact.implementationRevision()).isEqualTo(1);
        assertThat(artifact.implementationChecksum()).isEqualTo("e".repeat(64));
        assertThat(artifact.dbtUniqueId()).isEqualTo("model.dts.budget");
        assertThat(artifact.artifacts().getFirst().content()).isEqualTo("select 42 as account_id");
        UUID lease = UUID.randomUUID();
        jdbc.update("insert into modeling_dbt_runtime_profile_lease values (?, 't', 'test-credential-version')", lease);
        jdbc.update("update modeling_operational_run_dispatch set profile_lease_id=?, status='SUBMITTED'", lease);
        var runReader = new PlanExecutionHealthRepository(jdbc);
        String dagId = jdbc.queryForObject("select airflow_dag_id from modeling_operational_run_dispatch", String.class);
        var runScope = runReader.findRunScope("t", bindingId, dagId, "run-1").orElseThrow();
        assertThat(runScope.planId()).isEqualTo(plan);
        assertThat(runScope.groupId()).isEqualTo(groupId);
        assertThat(runScope.status()).isEqualTo("SUBMITTED");
        assertThat(runReader.findRunScope("t", bindingId, dagId, "another-run").orElseThrow().groupId()).isNull();
        assertThat(runReader.findRunScope("other", bindingId, dagId, "run-1")).isEmpty();
        assertThat(runReader.findRunScope("t", bindingId, dagId + "_other", "run-1")).isEmpty();
        var evidence = runs.loadEvidenceScope(groupId).entries().getFirst();
        assertThat(evidence.implementationMode()).isEqualTo("DESIGNER_GENERATED");
        assertThat(evidence.dbtUniqueId()).isEqualTo("model.dts.budget");
        assertThat(evidence.expectedColumns()).containsExactly("account_id");

        UUID missingModel = UUID.randomUUID();
        jdbc.update("insert into modeling_pipeline_run (id, tenant_id, model_spec_id, pipeline_run_group_id, run_purpose) " +
            "values (?, 't', ?, ?, 'OPERATIONAL_RUN')", UUID.randomUUID(), missingModel, groupId);
        assertThatThrownBy(() -> runs.loadScope(groupId)).hasMessageContaining("scope is incomplete");
        assertThatThrownBy(() -> runs.loadEvidenceScope(groupId)).hasMessageContaining("scope is incomplete");
        jdbc.update("delete from modeling_pipeline_run where model_spec_id=?", missingModel);

        // A historical row is required; the latest head must never be a substitute.
        jdbc.update("delete from modeling_model_implementation_revision");
        assertThatThrownBy(() -> runs.loadScope(groupId))
            .isInstanceOf(com.yuzhi.dts.platform.service.modeling.PlanExecutionException.class)
            .hasMessageContaining("Operational run scope does not exist");
        assertThatThrownBy(() -> runs.loadEvidenceScope(groupId))
            .isInstanceOf(com.yuzhi.dts.platform.service.modeling.PlanExecutionException.class)
            .hasMessageContaining("Operational run evidence scope does not exist");

    }
}
