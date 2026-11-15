package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import jakarta.persistence.EntityManager;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class ExecutionPollingPostgresIT {
    String url, user, password, schema;
    JdbcTemplate jdbc;
    LocalContainerEntityManagerFactoryBean factoryBean;
    EntityManager entityManager;
    JpaTransactionManager transactionManager;
    TransactionTemplate transactions;
    IngestionTaskRepository tasks;
    IngestionExecutionRepository executions;
    AirflowClient airflow;
    PlatformInfraClient platform;
    IngestionSettingsService settings;
    AirflowExecutionSyncService service;
    IngestionTask task;
    List<Long> observed;

    @BeforeAll
    void openFixture() throws Exception {
        url = System.getenv("DTS_F2_PG_URL");
        user = System.getenv("DTS_F2_PG_USER");
        password = System.getenv("DTS_F2_PG_PASSWORD");
        try (var connection = DriverManager.getConnection(url, user, password)) {
            assertThat(connection.getCatalog()).startsWith("f2_");
        }
        schema = "qa_poll_" + UUID.randomUUID().toString().replace("-", "");
        new JdbcTemplate(new DriverManagerDataSource(url, user, password)).execute("create schema " + schema);
        var dataSource = new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(dataSource);
        factoryBean = new LocalContainerEntityManagerFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setPackagesToScan("com.yuzhi.dts.ingestion.domain");
        factoryBean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factoryBean.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop", "hibernate.show_sql", "false"));
        factoryBean.afterPropertiesSet();
        var factory = Objects.requireNonNull(factoryBean.getObject());
        entityManager = SharedEntityManagerCreator.createSharedEntityManager(factory);
        transactionManager = new JpaTransactionManager(factory);
        transactions = new TransactionTemplate(transactionManager);
        var repositories = new JpaRepositoryFactory(entityManager);
        tasks = repositories.getRepository(IngestionTaskRepository.class);
        executions = repositories.getRepository(IngestionExecutionRepository.class);
    }

    @BeforeEach
    void seed() {
        jdbc.execute("drop trigger if exists reject_poll_commit on ingestion_execution");
        jdbc.execute("truncate ingestion_execution, ingestion_task cascade");
        task = new IngestionTask();
        task.setName("poll-isolation");
        task.setStatus("active");
        task.setSourceType("postgresql");
        task.setDestinationType("postgresqlwriter");
        task.setSyncMode("full_refresh");
        task.setAirflowEnabled(true);
        task.setAirflowDagId("poll-dag");
        task = transactions.execute(status -> tasks.saveAndFlush(task));
        airflow = mock(AirflowClient.class);
        platform = mock(PlatformInfraClient.class);
        settings = mock(IngestionSettingsService.class);
        setBatchSize(2);
        observed = new ArrayList<>();
        when(airflow.getDagRunLookup(anyString(), anyString())).thenAnswer(call -> {
            observed.add(Long.valueOf(call.<String>getArgument(1).substring(4)));
            return AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success"));
        });
        when(platform.syncIngestionExecutionLineage(any(), any())).thenReturn(true);
        var target = new AirflowExecutionSyncService(executions, tasks, airflow, new AirflowProperties(),
            settings, platform, mock(IncrementalSyncService.class), mock(AuditService.class), transactionManager);
        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
        service = (AirflowExecutionSyncService) proxy.getProxy();
    }

    void setBatchSize(int size) {
        when(settings.getSettings(IngestionSettingsService.SERVICE_AIRFLOW)).thenReturn(
            new IngestionSettingsService.SettingsSnapshot(Map.of("executionPollEnabled", true, "executionPollBatchSize", size)));
    }

    long running() {
        var execution = new IngestionExecution();
        execution.setTask(task);
        execution.setStatus("running");
        execution.setExecutionId("pending");
        return transactions.execute(status -> {
            var saved = executions.saveAndFlush(execution);
            saved.setExecutionId("run-" + saved.getId());
            return executions.saveAndFlush(saved).getId();
        });
    }

    String status(long id) {
        return jdbc.queryForObject("select status from ingestion_execution where id=?", String.class, id);
    }

    @Test
    void airflowStateStatisticsAndLogsAreReadWithoutMetadataTransaction() {
        long id = running();
        when(airflow.getDagRunLookup("poll-dag", "run-" + id)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success"));
        });
        when(airflow.listTaskInstances("poll-dag", "run-" + id)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return Optional.of(List.of(Map.of("task_id", "load", "try_number", 1)));
        });
        when(airflow.getTaskLog("poll-dag", "run-" + id, "load", 1)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return Optional.of("Number of rec : 10\nFailed record : 0");
        });
        service.syncRunningExecutions();
        assertThat(status(id)).isEqualTo("success");
        assertThat(jdbc.queryForObject("select rows_written from ingestion_execution where id=?", Long.class, id)).isEqualTo(10L);
    }

    @Test
    void deferredCommitFailureDoesNotRollBackAnotherExecutionAndCanBeReconciled() {
        long first = running(), second = running();
        jdbc.execute("create or replace function reject_poll_commit() returns trigger language plpgsql as $$ begin "
            + "if new.id=" + first + " and new.status='success' then raise exception 'deliberate commit boundary failure'; end if;"
            + "return new; end $$");
        jdbc.execute("create constraint trigger reject_poll_commit after update on ingestion_execution "
            + "deferrable initially deferred for each row execute function reject_poll_commit()");
        assertThatCode(service::syncRunningExecutions).doesNotThrowAnyException();
        assertThat(status(first)).isEqualTo("running");
        assertThat(status(second)).isEqualTo("success");
        jdbc.execute("drop trigger reject_poll_commit on ingestion_execution");
        service.syncRunningExecutions();
        assertThat(status(first)).isEqualTo("success");
        assertThat(status(second)).isEqualTo("success");
        verify(platform, times(1)).syncIngestionExecutionLineage(any(), argThat(e -> e.getId().equals(second)));
    }

    @Test
    void aJpaVersionConflictAtCommitDoesNotPoisonTheNextTransaction() {
        long first = running(), second = running();
        var injectOnce = new AtomicBoolean(true);
        when(platform.syncIngestionExecutionLineage(any(), any())).thenAnswer(call -> {
            IngestionExecution execution = call.getArgument(1);
            if (execution.getId().equals(first) && injectOnce.getAndSet(false)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        jdbc.update("update ingestion_execution set version=version+1 where id=?", first);
                    }
                });
            }
            return true;
        });
        assertThatCode(service::syncRunningExecutions).doesNotThrowAnyException();
        assertThat(status(first)).isEqualTo("running");
        assertThat(status(second)).isEqualTo("success");
        service.syncRunningExecutions();
        assertThat(status(first)).isEqualTo("success");
    }

    @Test
    void aCancellationCommittedWhileAirflowIsQueriedCannotBeOverwritten() {
        long id = running();
        when(airflow.getDagRunLookup("poll-dag", "run-" + id)).thenAnswer(call -> {
            var independent = new TransactionTemplate(transactionManager);
            independent.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            independent.executeWithoutResult(status ->
                jdbc.update("update ingestion_execution set status='cancel_requested',version=version+1 where id=?", id));
            return AirflowClient.DagRunLookupResult.found(200, Map.of("state", "success"));
        });
        assertThatCode(service::syncRunningExecutions).doesNotThrowAnyException();
        assertThat(status(id)).isEqualTo("cancel_requested");
        verify(platform, never()).syncIngestionExecutionLineage(any(), any());
    }

    @Test
    void aRunningFirstBatchCannotStarveLaterExecutionsOrNewArrivals() {
        long first = running(), second = running(), third = running();
        when(airflow.getDagRunLookup("poll-dag", "run-" + first)).thenReturn(
            AirflowClient.DagRunLookupResult.found(200, Map.of("state", "running")));
        when(airflow.getDagRunLookup("poll-dag", "run-" + second)).thenReturn(
            AirflowClient.DagRunLookupResult.found(200, Map.of("state", "running")));
        service.syncRunningExecutions();
        long fourth = running();
        service.syncRunningExecutions();
        assertThat(observed).contains(third);
        assertThat(status(third)).isEqualTo("success");
        service.syncRunningExecutions();
        service.syncRunningExecutions();
        assertThat(status(fourth)).isEqualTo("success");
        assertThat(status(first)).isEqualTo("running");
        assertThat(status(second)).isEqualTo("running");
    }

    @Test
    void pollQueryHonorsBothCursorBoundsAndTheConfiguredLimit() {
        long first = running(), second = running(), third = running(), fourth = running();
        jdbc.update("update ingestion_execution set status='success' where id=?", fourth);
        assertThat(executions.findMaxRunningExecutionId()).isEqualTo(third);
        assertThat(executions.findRunningPollBatch(first, third, org.springframework.data.domain.PageRequest.of(0, 1)))
            .extracting(IngestionExecution::getId).containsExactly(second);
        assertThat(executions.findRunningPollBatch(second, third, org.springframework.data.domain.PageRequest.of(0, 10)))
            .extracting(IngestionExecution::getId).containsExactly(third);
    }

    @Test
    void runningPollIndexMigrationIsValidRepeatableAndReversible() throws Exception {
        try (var connection = jdbc.getDataSource().getConnection()) {
            var database = liquibase.database.DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            database.setLiquibaseSchemaName(schema);
            try (var migration = new liquibase.Liquibase("config/liquibase/changelog/20261116_01_ingestion_running_poll_index.xml",
                new liquibase.resource.ClassLoaderResourceAccessor(), database)) {
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                assertThat(jdbc.queryForObject("select i.indisvalid from pg_index i join pg_class c on c.oid=i.indexrelid "
                    + "join pg_namespace n on n.oid=c.relnamespace where c.relname='idx_ingestion_execution_running_poll' "
                    + "and n.nspname=?", Boolean.class, schema)).isTrue();
                migration.rollback(1, "");
                assertThat(jdbc.queryForObject("select count(*) from pg_indexes where schemaname=? "
                    + "and indexname='idx_ingestion_execution_running_poll'", Integer.class, schema)).isZero();
            }
        }
    }

    @AfterAll
    void closeFixture() {
        if (factoryBean != null) factoryBean.destroy();
        if (schema != null) new JdbcTemplate(new DriverManagerDataSource(url, user, password)).execute("drop schema " + schema + " cascade");
    }
}
