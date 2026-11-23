package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.NewWait;
import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Verifies modeling repository writes commit across independent connections when Hikari auto-commit is disabled. */
@Testcontainers
class ModelingRepositoryTransactionPersistencePostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @Test
    void commitsOdsRebuildLifecycleWritesWithAutoCommitDisabled() {
        var observer = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        observer.execute("""
            create table modeling_ods_target (id uuid primary key);
            create table modeling_model_release_candidate_entry (tenant_id varchar(128), candidate_id uuid, model_spec_id uuid);
            create table modeling_materialization_dispatch (tenant_id varchar(128), candidate_id uuid, status varchar(32));
            create table modeling_ods_rebuild (
                id uuid primary key,
                tenant_id varchar(128) not null,
                model_spec_id uuid not null,
                target_id uuid not null,
                operation_key uuid not null,
                actor_id varchar(128) not null,
                state varchar(32) not null default 'ACTIVE',
                phase varchar(64) not null default 'PLANNED',
                plan_json jsonb not null,
                result_json jsonb,
                error_code varchar(128),
                lease_token uuid,
                lease_until timestamptz,
                created_at timestamptz not null default current_timestamp,
                updated_at timestamptz not null default current_timestamp
            );
            create table modeling_ods_generation_fence (
                job_id uuid not null,
                tenant_id varchar(128) not null,
                model_spec_id uuid not null,
                execution_target_key varchar(128) not null,
                suspended boolean not null default true,
                invalidated_before timestamptz
            );
            """);

        UUID targetId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        observer.update("insert into modeling_ods_target(id) values (?)", targetId);

        try (var pool = nonAutoCommitPool()) {
            var repository = transactionalProxy(new OdsRebuildRepository(new JdbcTemplate(pool)), pool);

            repository.create("tenant", jobId, modelId, targetId, opId, "operator", "{}", List.of(modelId), "postgres-primary");
            UUID lease = repository.lease(jobId);

            assertThat(observer.queryForObject("select lease_token from modeling_ods_rebuild where id=?", UUID.class, jobId))
                .isEqualTo(lease);

            repository.phase(jobId, lease, "SWAPPED", "{\"ok\":true}");

            assertThat(observer.queryForObject("select phase from modeling_ods_rebuild where id=?", String.class, jobId))
                .isEqualTo("SWAPPED");
            assertThat(observer.queryForObject("select invalidated_before from modeling_ods_generation_fence where job_id=?",
                Object.class, jobId)).isNotNull();

            repository.release(jobId, lease, "TEMP_ERROR");

            assertThat(observer.queryForObject("select lease_token from modeling_ods_rebuild where id=?", UUID.class, jobId))
                .isNull();
            assertThat(observer.queryForObject("select error_code from modeling_ods_rebuild where id=?", String.class, jobId))
                .isEqualTo("TEMP_ERROR");
        }
    }

    @Test
    void commitsModelBuildWaitWritesWithAutoCommitDisabled() {
        var observer = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        observer.execute("""
            create table modeling_build_wait (
                id uuid primary key,
                tenant_id varchar(128) not null,
                plan_id uuid not null,
                environment varchar(64) not null,
                model_spec_id uuid not null,
                model_revision integer not null,
                implementation_revision integer not null,
                strategy varchar(64) not null,
                requested_by varchar(128) not null,
                structure_candidate_id uuid,
                status varchar(32) not null,
                candidate_id uuid,
                waiting_for text,
                outcome_code varchar(128),
                outcome_message text,
                attempt_count integer not null default 0,
                created_at timestamptz not null default current_timestamp,
                updated_at timestamptz not null default current_timestamp
            );
            create unique index uk_modeling_build_wait_active
                on modeling_build_wait(tenant_id, plan_id, environment, model_spec_id) where status='WAITING';
            """);

        UUID planId = UUID.randomUUID();
        UUID modelToRetire = UUID.randomUUID();
        UUID modelToCancel = UUID.randomUUID();
        UUID modelToStart = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID();

        try (var pool = nonAutoCommitPool()) {
            var repository = transactionalProxy(new ModelBuildWaitRepository(new JdbcTemplate(pool)), pool);

            repository.register("tenant", planId, "dev", "WITH_MISSING_UPSTREAMS", "actor", null, List.of(
                new NewWait(modelToRetire, 1, 1),
                new NewWait(modelToCancel, 1, 1),
                new NewWait(modelToStart, 1, 1)
            ));
            assertThat(observer.queryForObject("select count(*) from modeling_build_wait where status='WAITING'", Integer.class))
                .isEqualTo(3);

            UUID retireId = observer.queryForObject("select id from modeling_build_wait where model_spec_id=?", UUID.class, modelToRetire);
            UUID startId = observer.queryForObject("select id from modeling_build_wait where model_spec_id=?", UUID.class, modelToStart);

            repository.noteWaiting(List.of(retireId), "ods_finance_budget");
            repository.noteAttempt(List.of(retireId), "RETRYABLE", "waiting");
            assertThat(observer.queryForObject("select attempt_count from modeling_build_wait where id=?", Integer.class, retireId))
                .isEqualTo(1);

            assertThat(repository.cancel("tenant", planId, "dev", List.of(modelToCancel), "actor")).isEqualTo(1);
            assertThat(observer.queryForObject("select status from modeling_build_wait where model_spec_id=?", String.class, modelToCancel))
                .isEqualTo("CANCELLED");

            assertThat(repository.markStarted(List.of(startId), candidateId)).isEqualTo(1);
            assertThat(observer.queryForObject("select status from modeling_build_wait where id=?", String.class, startId))
                .isEqualTo("STARTED");

            assertThat(repository.retireAutomaticTrials(10, "MODEL_TRIAL_REQUIRES_EXPLICIT_ACTION", "retired")).isEqualTo(1);
            assertThat(observer.queryForObject("select status from modeling_build_wait where id=?", String.class, retireId))
                .isEqualTo("DROPPED");
        }
    }

    private static HikariDataSource nonAutoCommitPool() {
        var pool = new HikariDataSource();
        pool.setJdbcUrl(POSTGRES.getJdbcUrl());
        pool.setUsername(POSTGRES.getUsername());
        pool.setPassword(POSTGRES.getPassword());
        pool.setAutoCommit(false);
        return pool;
    }

    @SuppressWarnings("unchecked")
    private static <T> T transactionalProxy(T target, HikariDataSource pool) {
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(new DataSourceTransactionManager(pool));
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var factory = new ProxyFactory(target);
        factory.addAdvice(advice);
        return (T) factory.getProxy();
    }
}
