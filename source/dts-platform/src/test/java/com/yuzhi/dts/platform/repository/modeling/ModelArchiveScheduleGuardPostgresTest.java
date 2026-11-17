package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real SQL: deployment history alone must not block archiving; only a task that can still run the model does. */
@Testcontainers
class ModelArchiveScheduleGuardPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    JdbcTemplate jdbc;
    ModelSpecRepository models;
    PlanExecutionDeploymentRepository deployments;
    final UUID plan = UUID.randomUUID();
    final UUID model = UUID.randomUUID();
    final UUID binding = UUID.randomUUID();

    @BeforeEach void setup() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("""
            drop table if exists modeling_model_spec, modeling_model_lifecycle_event, modeling_plan_execution_binding,
                modeling_plan_execution_binding_entry, modeling_pipeline_run, modeling_operational_run_dispatch;
            create table modeling_model_spec (id uuid primary key, tenant_id text, status text);
            create table modeling_model_lifecycle_event (id uuid primary key, tenant_id text, model_spec_id uuid,
                event_type text, status text, created_date timestamptz);
            create table modeling_plan_execution_binding (id uuid primary key, tenant_id text, plan_id uuid, airflow_paused boolean);
            create table modeling_plan_execution_binding_entry (id uuid primary key, tenant_id text, binding_id uuid, model_spec_id uuid);
            create table modeling_pipeline_run (id uuid primary key, tenant_id text, execution_binding_id uuid,
                run_purpose text, operational_active_claim_key text);
            create table modeling_operational_run_dispatch (id uuid primary key, tenant_id text, binding_id uuid, status text);
            """);
        models = new ModelSpecRepository(jdbc, new ObjectMapper());
        deployments = new PlanExecutionDeploymentRepository(jdbc);
        jdbc.update("insert into modeling_model_spec values (?, 't', 'PUBLISHED')", model);
        jdbc.update("insert into modeling_plan_execution_binding values (?, 't', ?, false)", binding, plan);
        jdbc.update("insert into modeling_plan_execution_binding_entry values (?, 't', ?, ?)", UUID.randomUUID(), binding, model);
    }

    @Test void pausedTaskWithFinishedRunsNoLongerBlocksArchiving() {
        assertThat(models.hasEffectiveSchedule("t", model)).isTrue();
        jdbc.update("update modeling_plan_execution_binding set airflow_paused = true where id = ?", binding);
        jdbc.update("insert into modeling_pipeline_run values (?, 't', ?, 'OPERATIONAL_RUN', null)", UUID.randomUUID(), binding);
        jdbc.update("insert into modeling_operational_run_dispatch values (?, 't', ?, 'COMPLETED')", UUID.randomUUID(), binding);

        assertThat(models.hasEffectiveSchedule("t", model)).isFalse();
        assertThat(models.hasEffectiveSchedule("other", model)).isFalse();
    }

    @Test void unconfirmedPauseStateStillBlocks() {
        jdbc.update("update modeling_plan_execution_binding set airflow_paused = null where id = ?", binding);

        assertThat(models.hasEffectiveSchedule("t", model)).isTrue();
    }

    @Test void pausedTaskWithAnUnfinishedRunOrDispatchStillBlocks() {
        jdbc.update("update modeling_plan_execution_binding set airflow_paused = true where id = ?", binding);
        UUID run = UUID.randomUUID();
        jdbc.update("insert into modeling_pipeline_run values (?, 't', ?, 'OPERATIONAL_RUN', 'claim')", run, binding);
        assertThat(models.hasEffectiveSchedule("t", model)).isTrue();

        jdbc.update("update modeling_pipeline_run set operational_active_claim_key = null where id = ?", run);
        UUID dispatch = UUID.randomUUID();
        jdbc.update("insert into modeling_operational_run_dispatch values (?, 't', ?, 'SUBMITTED')", dispatch, binding);
        assertThat(models.hasEffectiveSchedule("t", model)).isTrue();

        jdbc.update("update modeling_operational_run_dispatch set status = 'FAILED' where id = ?", dispatch);
        assertThat(models.hasEffectiveSchedule("t", model)).isFalse();
    }

    @Test void liveReleaseIgnoresDeploymentHistoryAndClearsAfterRollback() {
        jdbc.update("update modeling_plan_execution_binding set airflow_paused = true where id = ?", binding);
        assertThat(models.hasLiveRelease("t", model)).isFalse();

        jdbc.update("insert into modeling_model_lifecycle_event values (?, 't', ?, 'RELEASE', 'PUBLISHED', now() - interval '1 hour')",
            UUID.randomUUID(), model);
        assertThat(models.hasLiveRelease("t", model)).isTrue();

        jdbc.update("insert into modeling_model_lifecycle_event values (?, 't', ?, 'ROLLBACK', 'PUBLISHED', now())",
            UUID.randomUUID(), model);
        assertThat(models.hasLiveRelease("t", model)).isFalse();
    }

    @Test void taskIncludingAnArchivedModelIsReported() {
        assertThat(deployments.includesArchivedModel("t", plan, binding)).isFalse();

        jdbc.update("update modeling_model_spec set status = 'ARCHIVED' where id = ?", model);

        assertThat(deployments.includesArchivedModel("t", plan, binding)).isTrue();
        assertThat(deployments.includesArchivedModel("t", UUID.randomUUID(), binding)).isFalse();
    }
}
