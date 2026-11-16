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
    com.yuzhi.dts.ingestion.service.IngestionLineageDeliveryStore lineageStore;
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
        try (var connection = dataSource.getConnection()) {
            var database = liquibase.database.DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            database.setLiquibaseSchemaName(schema);
            try (var migration = new liquibase.Liquibase("config/liquibase/changelog/20261116_07_ingestion_lineage_delivery.xml",
                    new liquibase.resource.ClassLoaderResourceAccessor(), database)) {
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
            }
        }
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
        lineageStore = spy(new com.yuzhi.dts.ingestion.service.IngestionLineageDeliveryStore(jdbc));
        var target = new AirflowExecutionSyncService(executions, tasks, airflow, new AirflowProperties(),
            settings, lineageStore, mock(IncrementalSyncService.class), mock(AuditService.class), transactionManager);
        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
        service = (AirflowExecutionSyncService) proxy.getProxy();
    }

    @Test
    void lostLocalQualityReceiptCommitReplaysTheOriginalWorkflowWithoutChangingDataSuccess() {
        long id = running();
        jdbc.update("update ingestion_execution set status='success', quality_policy_ref=?, "
            + "quality_workflow_status='PENDING', quality_workflow_next_retry_at=now() where id=?",
            "dataset:00000000-0000-0000-0000-000000000021", id);
        var storeTarget = new com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowAttemptStore(
            executions, mock(AuditService.class));
        var proxy = new ProxyFactory(storeTarget);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
        var workflow = new com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowService(
            (com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowAttemptStore) proxy.getProxy(), platform);
        when(platform.triggerQualityWorkflowByPolicyRef(anyString(), eq("INGESTION"), eq(Long.toString(id))))
            .thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(status(id)).isEqualTo("success");
                assertThat(jdbc.queryForObject("select quality_workflow_status from ingestion_execution where id=?",
                    String.class, id)).isEqualTo("TRIGGERING");
                return new PlatformInfraClient.QualityWorkflowReceipt("original-workflow", "original-run");
            });
        jdbc.execute("create or replace function reject_poll_commit() returns trigger language plpgsql as $$ begin "
            + "if new.quality_workflow_status='TRIGGERED' then raise exception 'quality receipt commit failed'; "
            + "end if; return new; end $$");
        jdbc.execute("create constraint trigger reject_poll_commit after update on ingestion_execution "
            + "deferrable initially deferred for each row execute function reject_poll_commit()");

        assertThatThrownBy(() -> workflow.trigger(id)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(status(id)).isEqualTo("success");
        assertThat(jdbc.queryForObject("select quality_workflow_status from ingestion_execution where id=?",
            String.class, id)).isEqualTo("TRIGGERING");
        assertThat(jdbc.queryForObject("select quality_workflow_error from ingestion_execution where id=?",
            String.class, id)).isNull();
        assertThat(jdbc.queryForObject("select quality_workflow_attempt_count from ingestion_execution where id=?",
            Integer.class, id)).isEqualTo(1);

        jdbc.execute("drop trigger reject_poll_commit on ingestion_execution");
        jdbc.update("update ingestion_execution set quality_workflow_next_retry_at=now()-interval '1 second' where id=?", id);
        var recovered = workflow.trigger(id);
        assertThat(recovered.status()).isEqualTo("TRIGGERED");
        assertThat(recovered.workflowId()).isEqualTo("original-workflow");
        assertThat(recovered.attemptCount()).isEqualTo(2);
        assertThat(status(id)).isEqualTo("success");
        verify(platform, times(2)).triggerQualityWorkflowByPolicyRef(anyString(), eq("INGESTION"), eq(Long.toString(id)));
        workflow.trigger(id);
        verify(platform, times(2)).triggerQualityWorkflowByPolicyRef(anyString(), eq("INGESTION"), eq(Long.toString(id)));
    }

    @Test
    void successfulSyncCommitsPendingIntentBeforeTheIndependentWorkerDispatches() {
        long id = running();
        jdbc.update("update ingestion_execution set quality_policy_ref=? where id=?",
            "dataset:00000000-0000-0000-0000-000000000021", id);
        service.syncRunningExecutions();
        assertThat(status(id)).isEqualTo("success");
        assertThat(jdbc.queryForObject("select quality_workflow_status from ingestion_execution where id=?",
            String.class, id)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select quality_workflow_attempt_count from ingestion_execution where id=?",
            Integer.class, id)).isZero();
        verify(platform, never()).triggerQualityWorkflowByPolicyRef(any(), any(), any());
        var store = new com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowAttemptStore(
            executions, mock(AuditService.class));
        var proxy = new ProxyFactory(store);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
        var workflow = new com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowService(
            (com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowAttemptStore) proxy.getProxy(), platform);
        when(platform.triggerQualityWorkflowByPolicyRef(anyString(), eq("INGESTION"), eq(Long.toString(id))))
            .thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(status(id)).isEqualTo("success");
                return new PlatformInfraClient.QualityWorkflowReceipt("queued-workflow", "queued-run");
            });
        var worker = new com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowRetryScheduler(executions, workflow);
        worker.retryDueWorkflows();
        assertThat(jdbc.queryForObject("select quality_workflow_id from ingestion_execution where id=?",
            String.class, id)).isEqualTo("queued-workflow");
        assertThat(status(id)).isEqualTo("success");
        worker.retryDueWorkflows();
        verify(platform, times(1)).triggerQualityWorkflowByPolicyRef(any(), any(), any());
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
        assertThat(lineageStore.status(first)).isNull();
        assertThat(status(second)).isEqualTo("success");
        assertThat(lineageStore.status(second).status()).isEqualTo("PENDING");
        jdbc.execute("drop trigger reject_poll_commit on ingestion_execution");
        service.syncRunningExecutions();
        assertThat(status(first)).isEqualTo("success");
        assertThat(status(second)).isEqualTo("success");
        verify(platform, never()).syncIngestionExecutionLineage(any(), any());
        assertThat(lineageStore.status(first).status()).isEqualTo("PENDING");
        assertThat(lineageStore.status(second).status()).isEqualTo("PENDING");
        assertThat(lineageStore.status(second).attemptCount()).isZero();
    }

    @Test
    void aJpaVersionConflictAtCommitDoesNotPoisonTheNextTransaction() {
        long first = running(), second = running();
        var injectOnce = new AtomicBoolean(true);
        doAnswer(call -> {
            IngestionExecution execution = call.getArgument(0);
            if (execution.getId().equals(first) && injectOnce.getAndSet(false)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        jdbc.update("update ingestion_execution set version=version+1 where id=?", first);
                    }
                });
            }
            return call.callRealMethod();
        }).when(lineageStore).enqueue(any());
        assertThatCode(service::syncRunningExecutions).doesNotThrowAnyException();
        assertThat(status(first)).isEqualTo("running");
        assertThat(lineageStore.status(first)).isNull();
        assertThat(status(second)).isEqualTo("success");
        assertThat(lineageStore.status(second).status()).isEqualTo("PENDING");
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

    final Map<String,JdbcTemplate> recoverySchemas = new LinkedHashMap<>();

    record RefreshFixture(long id, String target, String stage, String writes, long oid, AtomicModelRefreshService atomic, JdbcTemplate targetSql, JdbcMetadataService metadata, JdbcMetadataService.JdbcConnectionInfo connectionInfo) {}

    RefreshFixture modelRefreshExecution() throws Exception {
        return modelRefreshExecution(url);
    }

    RefreshFixture modelRefreshExecution(String targetUrl) throws Exception {
        var targetSql = new JdbcTemplate(new DriverManagerDataSource(targetUrl,user,password));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String targetSchema = "qa_target_" + UUID.randomUUID().toString().replace("-", "");
        targetSql.execute("create schema " + targetSchema);
        recoverySchemas.put(targetSchema,targetSql);
        String target = AtomicModelRefreshPlan.quote(targetSchema) + ".ods_recovery";
        String writes = AtomicModelRefreshPlan.quote(targetSchema) + ".writes";
        targetSql.execute("create table " + target + "(id bigint primary key, content text)");
        targetSql.execute("insert into " + target + " values(1,'old')");
        targetSql.execute("create view " + AtomicModelRefreshPlan.quote(targetSchema) + ".stg_recovery as select * from " + target);
        targetSql.execute("create table " + writes + "(n int)");
        targetSql.execute("create function " + AtomicModelRefreshPlan.quote(targetSchema) + ".count_write() returns trigger language plpgsql as $$ begin insert into "
            + writes + " values(1); return new; end $$");
        targetSql.execute("create trigger count_write after insert on " + target + " for each row execute function "
            + AtomicModelRefreshPlan.quote(targetSchema) + ".count_write()");
        long oid = targetSql.queryForObject("select ?::regclass::oid::bigint", Long.class, target);
        var binding = json.createObjectNode().put("modelSpecId", UUID.randomUUID().toString())
            .put("physicalVersion", UUID.randomUUID().toString()).put("dataSourceId", UUID.randomUUID().toString())
            .put("databaseName", targetSql.queryForObject("select current_database()", String.class))
            .put("schemaName", targetSchema).put("tableName", "ods_recovery").put("objectId", oid);
        var destination = json.createObjectNode().set("modelTarget", binding);
        task = transactions.execute(tx -> {
            var current = tasks.findById(task.getId()).orElseThrow();
            current.setDestinationConfig(destination);
            return tasks.saveAndFlush(current);
        });
        var revisions = new JpaRepositoryFactory(entityManager).getRepository(
            com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository.class);
        var revision = new com.yuzhi.dts.ingestion.domain.IngestionTaskRevision();
        revision.setTask(task); revision.setRevisionNumber(1); revision.setState("ACTIVE");
        revision.setSourceKind("DATABASE"); revision.setTaskSnapshot(json.createObjectNode().set("destinationConfig", destination));
        revision.setEffectiveConfig(json.createObjectNode()); revision.setEffectiveConfigChecksum("a".repeat(64));
        revision.setDefaultPolicyVersion(1); revision.setDefaultPolicyChecksum("b".repeat(64));
        revision.setCreatedBy("fixture"); revision.setCreatedAt(java.time.Instant.now());
        long revisionId = transactions.execute(tx -> revisions.saveAndFlush(revision).getId());
        long id = running();
        transactions.executeWithoutResult(tx -> {
            var execution = executions.findByIdForUpdate(id).orElseThrow();
            execution.setTaskRevisionId(revisionId); execution.setRevisionNumber(1);
            execution.setAirflowDagId("poll-dag");
            execution.setEffectiveConfigChecksum("a".repeat(64));
        });
        String stage = AtomicModelRefreshPlan.quote(targetSchema) + "." + AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(id));
        targetSql.execute("create table " + stage + "(like " + target + " including defaults including constraints)");
        targetSql.execute("insert into " + stage + " values(2,'new')");
        targetSql.execute("comment on table " + stage + " is '" + AtomicModelRefreshPlan.marker(binding.path("modelSpecId").asText(),
            binding.path("physicalVersion").asText(), id) + "'");
        var sources = mock(IngestionSourceResolver.class);
        var metadata = mock(JdbcMetadataService.class);
        var info = new JdbcMetadataService.JdbcConnectionInfo(targetUrl,user,password,"org.postgresql.Driver",null,Map.of());
        when(sources.resolveJdbcInfo(any())).thenReturn(info);
        when(metadata.openConnection(info)).thenAnswer(call -> DriverManager.getConnection(targetUrl,user,password));
        var atomic = new AtomicModelRefreshService(sources, metadata, platform, jdbc);
        var proxy = new ProxyFactory(atomic); proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"atomicRefresh",proxy.getProxy());
        when(airflow.listTaskInstances("poll-dag","run-" + id)).thenReturn(Optional.of(List.of(Map.of("task_id","load","try_number",1))));
        when(airflow.getTaskLog("poll-dag","run-" + id,"load",1)).thenReturn(Optional.of("Number of rec : 1\nFailed record : 0"));
        return new RefreshFixture(id,target,stage,writes,oid,(AtomicModelRefreshService)proxy.getProxy(),targetSql,metadata,info);
    }

    @AfterEach
    void cleanRecoverySchemas() {
        recoverySchemas.forEach((targetSchema,sql) -> sql.execute("drop schema " + targetSchema + " cascade"));
        recoverySchemas.clear();
    }

    @Test
    void targetCommitSurvivesMetadataCommitFailureAndLaterFailedAirflowWithoutLogStatistics() throws Exception {
        var fixture = modelRefreshExecution();
        jdbc.execute("create or replace function reject_poll_commit() returns trigger language plpgsql as $$ begin if new.id="
            + fixture.id() + " and new.status='success' then raise exception 'after target commit'; end if; return new; end $$");
        jdbc.execute("create constraint trigger reject_poll_commit after update on ingestion_execution deferrable initially deferred "
            + "for each row execute function reject_poll_commit()");
        service.syncRunningExecutions();
        assertThat(status(fixture.id())).isEqualTo("running");
        assertThat(jdbc.queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("new");
        assertThat(jdbc.queryForObject("select rows_written from ingestion_execution where id=?",Long.class,fixture.id())).isNull();
        jdbc.execute("drop trigger reject_poll_commit on ingestion_execution");
        when(airflow.getDagRunLookup("poll-dag","run-" + fixture.id())).thenReturn(
            AirflowClient.DagRunLookupResult.found(200,Map.of("state","failed")));
        when(airflow.getTaskLog("poll-dag","run-" + fixture.id(),"load",1)).thenReturn(Optional.empty());
        service.syncRunningExecutions();
        assertThat(status(fixture.id())).isEqualTo("success");
        assertThat(jdbc.queryForObject("select rows_written from ingestion_execution where id=?",Long.class,fixture.id())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select ?::regclass::oid::bigint",Long.class,fixture.target())).isEqualTo(fixture.oid());
    }

    @Test
    void rejectedOlderRefreshCanPersistFailureWithoutPoisoningMetadataTransaction() throws Exception {
        var fixture = modelRefreshExecution();
        long newer = running();
        long revisionId = jdbc.queryForObject("select task_revision_id from ingestion_execution where id=?",Long.class,fixture.id());
        jdbc.update("update ingestion_execution set task_revision_id=? where id=?",revisionId,newer);
        setBatchSize(1);
        service.syncRunningExecutions();
        assertThat(status(fixture.id())).isEqualTo("failed");
        assertThat(status(newer)).isEqualTo("running");
        assertThat(jdbc.queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("old");
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isZero();
    }

    @Test
    void missingTargetCommitEvidenceKeepsExecutionActiveWithAnExplicitDiagnostic() throws Exception {
        var fixture = modelRefreshExecution();
        jdbc.execute("drop table " + fixture.stage());
        service.syncRunningExecutions();
        assertThat(status(fixture.id())).isEqualTo("running");
        assertThat(jdbc.queryForObject("select error_message from ingestion_execution where id=?",String.class,fixture.id()))
            .isNotNull().contains("MODEL_REFRESH_COMMIT_UNCONFIRMED");
        assertThat(jdbc.queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("old");
    }

    @org.junit.jupiter.api.io.TempDir java.nio.file.Path controlRoot;

    com.yuzhi.dts.ingestion.service.IngestionExecutionCommandService cancellationCommand(RefreshFixture fixture) throws Exception {
        return cancellationCommand(fixture,fixture.atomic());
    }

    com.yuzhi.dts.ingestion.service.IngestionExecutionCommandService cancellationCommand(
        RefreshFixture fixture, AtomicModelRefreshService atomic) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var control = new IngestionRuntimeControl();
        var snapshot = (com.fasterxml.jackson.databind.node.ObjectNode) control.snapshot(controlRoot.resolve("poll.py"),
            "poll-dag", "run-" + fixture.id(), List.of("load"));
        snapshot.put("requiresCommitRecovery", true);
        control.publish(snapshot);
        var attempt = json.createObjectNode().put("schemaVersion", 1).put("nonce", snapshot.path("nonce").asText())
            .put("attemptId", "e".repeat(32)).put("taskId","load").put("mapIndex",-1).put("tryNumber",1);
        var directory = java.nio.file.Path.of(snapshot.path("directory").asText());
        java.nio.file.Files.writeString(directory.resolve("start-" + "e".repeat(32) + ".json"),json.writeValueAsString(attempt));
        java.nio.file.Files.writeString(directory.resolve("stop-" + "e".repeat(32) + ".json"),
            json.writeValueAsString(attempt.deepCopy().put("reason","container_stopped").put("containerId","b".repeat(64))));
        transactions.executeWithoutResult(tx -> executions.findByIdForUpdate(fixture.id()).orElseThrow()
            .setRuntimeControlSnapshot(snapshot));
        var contracts = mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class);
        IngestionTask pinnedTask = task;
        when(contracts.materializeExecutionTask(any(), anyLong())).thenReturn(pinnedTask);
        return new com.yuzhi.dts.ingestion.service.IngestionExecutionCommandService(executions,
            new com.yuzhi.dts.ingestion.service.mapper.IngestionExecutionMapper(), airflow, control,
            atomic, contracts, transactionManager);
    }

    void commitTargetWithoutFinalizingExecution(RefreshFixture fixture) throws Exception {
        var execution = transactions.execute(tx -> executions.findByIdForUpdate(fixture.id()).orElseThrow());
        execution.setRowsRead(1L); execution.setRowsWritten(1L); execution.setRowsFailed(0L);
        fixture.atomic().commit(task, execution);
        assertThat(status(fixture.id())).isEqualTo("running");
    }

    @Test
    void cancelAfterTargetCommitRecoversOriginalSuccessAndQueuesQualityFromThePinnedRevision() throws Exception {
        var fixture = modelRefreshExecution();
        jdbc.update("update ingestion_execution set quality_policy_ref='fixture-policy',batch_id='original-batch' where id=?",fixture.id());
        commitTargetWithoutFinalizingExecution(fixture);
        var command = cancellationCommand(fixture);
        // A newer task draft cannot rebind the original execution's recovery target.
        jdbc.update("update ingestion_task set status='draft',destination_config='{\"modelTarget\":{\"changedDraft\":true}}'::jsonb where id=?",task.getId());
        var result = command.cancel(task.getId(), fixture.id());
        assertThat(result.getStatus()).isEqualTo("success");
        assertThat(result.getBatchId()).isEqualTo("original-batch");
        assertThat(jdbc.queryForObject("select rows_written from ingestion_execution where id=?",Long.class,fixture.id())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select quality_workflow_status from ingestion_execution where id=?",String.class,fixture.id())).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select status from ingestion_task where id=?",String.class,task.getId())).isEqualTo("draft");
        assertThat(jdbc.queryForObject("select destination_config#>>'{modelTarget,changedDraft}' from ingestion_task where id=?",String.class,task.getId())).isEqualTo("true");
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isEqualTo(1L);
        assertThat(executions.findDueQualityWorkflowRetries(java.time.Instant.now().plusSeconds(1),org.springframework.data.domain.PageRequest.of(0,50)))
            .extracting(IngestionExecution::getId).contains(fixture.id());
    }

    @Test
    void committedLegacyBatchRecoversEvenWhenStopSignallingFailsAndHasNoRuntimeSnapshot() throws Exception {
        var fixture = modelRefreshExecution();
        commitTargetWithoutFinalizingExecution(fixture);
        var command = cancellationCommand(fixture);
        jdbc.update("update ingestion_execution set runtime_control_snapshot=null where id=?",fixture.id());
        doThrow(new IllegalStateException("deliberate Airflow failure"))
            .when(airflow).setDagRunStateStrict("poll-dag","run-" + fixture.id(),"failed");
        assertThat(command.cancel(task.getId(),fixture.id()).getStatus()).isEqualTo("success");
        assertThat(status(fixture.id())).isEqualTo("success");
        assertThat(jdbc.queryForObject("select to_regclass(?) is not null",Boolean.class,fixture.stage())).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isEqualTo(1L);
    }

    @Test
    void damagedRuntimeManifestCannotHideAnAlreadyCommittedBatchOrTriggerStageCleanup() throws Exception {
        var fixture = modelRefreshExecution();
        commitTargetWithoutFinalizingExecution(fixture);
        var command = cancellationCommand(fixture);
        var snapshot = transactions.execute(tx -> executions.findById(fixture.id()).orElseThrow().getRuntimeControlSnapshot());
        java.nio.file.Files.writeString(java.nio.file.Path.of(snapshot.path("directory").asText()).resolve("manifest.json"),"{}");
        assertThat(command.cancel(task.getId(),fixture.id()).getStatus()).isEqualTo("success");
        assertThat(status(fixture.id())).isEqualTo("success");
        assertThat(jdbc.queryForObject("select to_regclass(?) is not null",Boolean.class,fixture.stage())).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isEqualTo(1L);
    }

    @Test
    void uncommittedBatchWithoutStopProofStaysPendingAndRetainsItsStage() throws Exception {
        var fixture = modelRefreshExecution();
        var command = cancellationCommand(fixture);
        jdbc.update("update ingestion_execution set runtime_control_snapshot=null where id=?",fixture.id());
        var result = command.cancel(task.getId(),fixture.id());
        assertThat(result.getStatus()).isEqualTo("cancel_requested");
        assertThat(result.getEndTime()).isNull();
        assertThat(result.getErrorMessage()).contains("CANCEL_STOP_PROOF_REQUIRED");
        assertThat(jdbc.queryForObject("select to_regclass(?) is not null",Boolean.class,fixture.stage())).isTrue();
        assertThat(jdbc.queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("old");
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isZero();
    }

    @Test
    void confirmedStopWithoutTargetCommitCancelsAndKeepsTheLastValidRows() throws Exception {
        var fixture = modelRefreshExecution();
        var result = cancellationCommand(fixture).cancel(task.getId(),fixture.id());
        assertThat(result.getStatus()).isEqualTo("cancelled");
        assertThat(result.getRowsWritten()).isZero();
        assertThat(jdbc.queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("old");
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isZero();
        assertThat(jdbc.queryForObject("select to_regclass(?) is null",Boolean.class,fixture.stage())).isTrue();
    }

    @Test
    void missingCommitProofCannotBecomeCancelledEvenAfterContainerStopWasConfirmed() throws Exception {
        var fixture = modelRefreshExecution();
        var command = cancellationCommand(fixture);
        jdbc.execute("drop table " + fixture.stage());
        var result = command.cancel(task.getId(),fixture.id());
        assertThat(result.getStatus()).isEqualTo("cancel_requested");
        assertThat(result.getEndTime()).isNull();
        assertThat(result.getErrorMessage()).contains("MODEL_REFRESH_COMMIT_UNCONFIRMED");
        assertThat(executions.countByTaskIdAndStatusesIgnoreCase(task.getId(),List.of("cancel_requested"))).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("old");
    }

    @Test
    void failedCancellationMetadataCommitCannotRemoveTheStageNeededForRecovery() throws Exception {
        var fixture = modelRefreshExecution();
        var command = cancellationCommand(fixture);
        jdbc.execute("create or replace function reject_poll_commit() returns trigger language plpgsql as $$ begin if new.id="
            +fixture.id()+" and new.status in ('success','cancelled') then raise exception 'cancel commit failed'; end if; return new; end $$");
        jdbc.execute("create constraint trigger reject_poll_commit after update on ingestion_execution deferrable initially deferred "
            +"for each row execute function reject_poll_commit()");
        assertThat(command.cancel(task.getId(),fixture.id()).getStatus()).isEqualTo("cancel_requested");
        assertThat(jdbc.queryForObject("select to_regclass(?) is not null",Boolean.class,fixture.stage())).isTrue();
        jdbc.execute("drop trigger reject_poll_commit on ingestion_execution");
        assertThat(command.reconcileCancellation(task.getId(),fixture.id()).getStatus()).isEqualTo("cancelled");
        assertThat(jdbc.queryForObject("select to_regclass(?) is null",Boolean.class,fixture.stage())).isTrue();
        assertThat(jdbc.queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("old");
    }

    @Test
    void processExitAfterCommitInAnotherDatabaseRecoversTheOriginalBatchWithoutWritingTwice() throws Exception {
        String database = "f2_target_" + UUID.randomUUID().toString().replace("-","");
        try (var connection = jdbc.getDataSource().getConnection(); var sql = connection.createStatement()) {
            sql.execute("CREATE DATABASE " + AtomicModelRefreshPlan.quote(database));
        }
        String targetUrl = url.substring(0,url.lastIndexOf('/') + 1) + database;
        try {
            var fixture = modelRefreshExecution(targetUrl);
            assertThat(fixture.targetSql().queryForObject("select current_database()",String.class))
                .isNotEqualTo(jdbc.queryForObject("select current_database()",String.class));
            String binding = jdbc.queryForObject("select destination_config->'modelTarget' from ingestion_task where id=?",String.class,task.getId());
            var output = controlRoot.resolve("commit-crash-child.log");
            var builder = new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-Xmx192m","-cp",System.getProperty("java.class.path"),CommitRecoveryCrashProbe.class.getName());
            builder.environment().put("DTS_F2_TARGET_PG_URL",targetUrl);
            builder.environment().put("DTS_F2_METADATA_SCHEMA",schema);
            builder.environment().put("DTS_F2_EXECUTION_ID",Long.toString(fixture.id()));
            builder.environment().put("DTS_F2_BOUND_TARGET",binding);
            builder.redirectErrorStream(true).redirectOutput(output.toFile());
            var process = builder.start();
            try {
                assertThat(process.waitFor(30,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(process.exitValue()).withFailMessage(() -> "Crash probe failed: " + readProbeOutput(output)).isEqualTo(23);
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS);
                }
            }
            assertThat(status(fixture.id())).isEqualTo("running");
            assertThat(jdbc.queryForObject("select rows_written from ingestion_execution where id=?",Long.class,fixture.id())).isNull();
            assertThat(fixture.targetSql().queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("new");
            when(airflow.getDagRunLookup("poll-dag","run-" + fixture.id())).thenReturn(
                AirflowClient.DagRunLookupResult.found(200,Map.of("state","failed")));
            when(airflow.getTaskLog("poll-dag","run-" + fixture.id(),"load",1)).thenReturn(Optional.empty());
            service.syncRunningExecutions();
            assertThat(status(fixture.id())).isEqualTo("success");
            assertThat(jdbc.queryForObject("select rows_written from ingestion_execution where id=?",Long.class,fixture.id())).isEqualTo(1L);
            assertThat(fixture.targetSql().queryForObject("select count(*) from " + fixture.writes(),Long.class)).isEqualTo(1L);
            assertThat(fixture.targetSql().queryForObject("select ?::regclass::oid::bigint",Long.class,fixture.target())).isEqualTo(fixture.oid());
        } finally {
            cleanRecoverySchemas();
            try (var connection = jdbc.getDataSource().getConnection(); var sql = connection.createStatement()) {
                sql.execute("DROP DATABASE " + AtomicModelRefreshPlan.quote(database));
            }
        }
    }

    private static String readProbeOutput(java.nio.file.Path path) {
        try {
            return java.nio.file.Files.readString(path);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    @Test
    void lostTargetCommitAcknowledgementIsConfirmedBeforeAnyFailureIsRecorded() throws Exception {
        var fixture = modelRefreshExecution();
        var loseOnce = new AtomicBoolean(true);
        when(fixture.metadata().openConnection(fixture.connectionInfo())).thenAnswer(call -> {
            var delegate = DriverManager.getConnection(fixture.connectionInfo().jdbcUrl(),user,password);
            return java.lang.reflect.Proxy.newProxyInstance(java.sql.Connection.class.getClassLoader(),
                new Class<?>[]{java.sql.Connection.class}, (proxy,method,args) -> {
                    final Object result;
                    try {
                        result = method.invoke(delegate,args);
                    } catch (java.lang.reflect.InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                    if ("commit".equals(method.getName()) && loseOnce.getAndSet(false))
                        throw new java.sql.SQLException("deliberate lost COMMIT acknowledgement","08006");
                    return result;
                });
        });
        service.syncRunningExecutions();
        assertThat(loseOnce).isFalse();
        assertThat(status(fixture.id())).isEqualTo("success");
        assertThat(jdbc.queryForObject("select rows_written from ingestion_execution where id=?",Long.class,fixture.id())).isEqualTo(1L);
        assertThat(fixture.targetSql().queryForObject("select count(*) from " + fixture.writes(),Long.class)).isEqualTo(1L);
        assertThat(fixture.targetSql().queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("new");
    }

    @Test
    void targetObservationFailurePreservesAnActiveExecutionAndItsRecoveryEvidence() throws Exception {
        var fixture = modelRefreshExecution();
        when(fixture.metadata().openConnection(fixture.connectionInfo()))
            .thenThrow(new java.sql.SQLException("deliberate connection outage","08006"));
        service.syncRunningExecutions();
        assertThat(status(fixture.id())).isEqualTo("running");
        assertThat(jdbc.queryForObject("select failure_category from ingestion_execution where id=?",String.class,fixture.id()))
            .isEqualTo("COMMIT_UNCONFIRMED");
        assertThat(jdbc.queryForObject("select end_time is null from ingestion_execution where id=?",Boolean.class,fixture.id())).isTrue();
        assertThat(jdbc.queryForObject("select to_regclass(?) is not null",Boolean.class,fixture.stage())).isTrue();
        assertThat(jdbc.queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("old");
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isZero();
    }

    @Test
    void lostCommitResponseAndFailedReobservationStayPendingUntilTheOriginalCommitCanBeConfirmed() throws Exception {
        var fixture = modelRefreshExecution();
        var connections = new java.util.concurrent.atomic.AtomicInteger();
        var loseOnce = new AtomicBoolean(true);
        when(fixture.metadata().openConnection(fixture.connectionInfo())).thenAnswer(call -> {
            if (connections.incrementAndGet() == 4)
                throw new java.sql.SQLException("deliberate recovery connection outage","08006");
            var delegate = DriverManager.getConnection(fixture.connectionInfo().jdbcUrl(),user,password);
            return java.lang.reflect.Proxy.newProxyInstance(java.sql.Connection.class.getClassLoader(),
                new Class<?>[]{java.sql.Connection.class}, (proxy,method,args) -> {
                    final Object result;
                    try {
                        result = method.invoke(delegate,args);
                    } catch (java.lang.reflect.InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                    if ("commit".equals(method.getName()) && loseOnce.getAndSet(false))
                        throw new java.sql.SQLException("deliberate lost COMMIT acknowledgement","08006");
                    return result;
                });
        });
        service.syncRunningExecutions();
        assertThat(connections.get()).isEqualTo(4);
        assertThat(status(fixture.id())).isEqualTo("running");
        assertThat(jdbc.queryForObject("select failure_category from ingestion_execution where id=?",String.class,fixture.id()))
            .isEqualTo("COMMIT_UNCONFIRMED");
        assertThat(jdbc.queryForObject("select to_regclass(?) is not null",Boolean.class,fixture.stage())).isTrue();
        assertThat(jdbc.queryForObject("select content from " + fixture.target(),String.class)).isEqualTo("new");
        when(airflow.getTaskLog("poll-dag","run-" + fixture.id(),"load",1)).thenReturn(Optional.empty());
        when(airflow.getDagRunLookup("poll-dag","run-" + fixture.id())).thenReturn(
            AirflowClient.DagRunLookupResult.found(200,Map.of("state","failed")));
        service.syncRunningExecutions();
        assertThat(status(fixture.id())).isEqualTo("success");
        assertThat(jdbc.queryForObject("select failure_category from ingestion_execution where id=?",String.class,fixture.id())).isNull();
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isEqualTo(1L);
    }

    @Test
    void stageCleanupFailureCannotRewriteARecoveredSuccessfulCommit() throws Exception {
        var fixture = modelRefreshExecution();
        commitTargetWithoutFinalizingExecution(fixture);
        var cleanupFailure = spy((AtomicModelRefreshService) org.springframework.test.util.AopTestUtils.getUltimateTargetObject(fixture.atomic()));
        doThrow(new java.sql.SQLException("deliberate cleanup failure","42501"))
            .when(cleanupFailure).cleanup(any(),eq(fixture.id()));
        var result = cancellationCommand(fixture,cleanupFailure).cancel(task.getId(),fixture.id());
        assertThat(result.getStatus()).isEqualTo("success");
        verify(cleanupFailure).cleanup(any(),eq(fixture.id()));
        assertThat(status(fixture.id())).isEqualTo("success");
        assertThat(jdbc.queryForObject("select to_regclass(?) is not null",Boolean.class,fixture.stage())).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isEqualTo(1L);
    }

    @Test
    void recoveringAnOlderCommittedBatchCannotOverwriteTheLatestAttemptSummary() throws Exception {
        var fixture = modelRefreshExecution();
        commitTargetWithoutFinalizingExecution(fixture);
        long newer = running();
        jdbc.update("update ingestion_task set last_execution_status='running' where id=?",task.getId());
        when(airflow.getDagRunLookup("poll-dag","run-" + fixture.id())).thenReturn(
            AirflowClient.DagRunLookupResult.found(200,Map.of("state","failed")));
        when(airflow.getTaskLog("poll-dag","run-" + fixture.id(),"load",1)).thenReturn(Optional.empty());
        setBatchSize(1);
        service.syncRunningExecutions();
        assertThat(status(fixture.id())).isEqualTo("success");
        assertThat(status(newer)).isEqualTo("running");
        assertThat(jdbc.queryForObject("select last_execution_status from ingestion_task where id=?",String.class,task.getId())).isEqualTo("running");
        assertThat(jdbc.queryForObject("select count(*) from " + fixture.writes(),Long.class)).isEqualTo(1L);
    }
    IngestionHistorySyncService historySync(com.yuzhi.dts.ingestion.service.IngestionAccessContractService contracts,
        AtomicModelRefreshService atomic) {
        var repositories=new JpaRepositoryFactory(entityManager);
        return new IngestionHistorySyncService(tasks,
            repositories.getRepository(com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository.class),
            executions,repositories.getRepository(com.yuzhi.dts.ingestion.repository.IngestionHistorySyncRepository.class),
            contracts,airflow,atomic,transactionManager);
    }

    Map<String,Object> historyRun(String dag, String run, String state) {
        return Map.of("dag_id",dag,"dag_run_id",run,"state",state,
            "execution_date","2026-01-01T00:00:00Z","start_date","2026-01-01T00:00:00Z","end_date","2026-01-01T00:01:00Z");
    }

    @Test
    void historyPagesResumeAfterServiceRestartAndRepeatedSweepsNeverDuplicateExecutions() {
        var contracts=mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class);
        var atomic=mock(AtomicModelRefreshService.class);
        var runs=new ArrayList<Map<String,Object>>();
        for (int i=0;i<45;i++) runs.add(historyRun("poll-dag","history-"+i,"success"));
        var bounds=new ArrayList<java.time.Instant>();
        when(airflow.listDagRunsForHistory(eq("poll-dag"),anyInt(),eq(20),any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            int offset=call.getArgument(1);
            bounds.add(call.getArgument(3));
            return Optional.of(new AirflowClient.DagRunHistoryPage(runs.subList(offset,Math.min(offset+20,runs.size())),45));
        });
        var first=historySync(contracts,atomic);
        first.poll();
        assertThat(executions.count()).isEqualTo(20);
        assertThat(jdbc.queryForObject("select next_offset from ingestion_history_sync where task_id=?",Integer.class,task.getId())).isEqualTo(20);
        assertThat(first.getStatus(task.getId()).orElseThrow().status()).isEqualTo("SCANNING");
        var restarted=historySync(contracts,atomic);
        restarted.poll();
        restarted.poll();
        assertThat(bounds.get(0)).isEqualTo(bounds.get(1)).isEqualTo(bounds.get(2));
        assertThat(executions.count()).isEqualTo(45);
        assertThat(restarted.getStatus(task.getId()).orElseThrow().status()).isEqualTo("CHECKED");
        assertThat(jdbc.queryForObject("select next_offset from ingestion_history_sync where task_id=?",Integer.class,task.getId())).isZero();
        restarted.poll();
        assertThat(executions.count()).isEqualTo(45);
        assertThat(jdbc.queryForObject("select count(distinct batch_id) from ingestion_execution",Long.class)).isEqualTo(45);
        assertThat(jdbc.queryForObject("select count(*) from ingestion_execution where task_revision_id is not null",Long.class)).isZero();
    }

    @Test
    void failedHistorySourceRemainsVisibleAndDoesNotPreventTheNextTaskFromBeingChecked() {
        IngestionTask next=transactions.execute(tx -> tasks.saveAndFlush(nextTask("history-next-dag")));
        Long nextId=next.getId();
        when(airflow.listDagRunsForHistory(eq("poll-dag"),anyInt(),eq(20),any()))
            .thenThrow(new IllegalStateException("deliberate external history failure"));
        when(airflow.listDagRunsForHistory(eq("history-next-dag"),anyInt(),eq(20),any()))
            .thenReturn(Optional.of(new AirflowClient.DagRunHistoryPage(List.of(historyRun("history-next-dag","other-history","success")),1)));
        var history=historySync(mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class),mock(AtomicModelRefreshService.class));
        history.poll();
        assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("FAILED");
        assertThat(history.getStatus(nextId).orElseThrow().status()).isEqualTo("CHECKED");
        assertThat(jdbc.queryForObject("select count(*) from ingestion_execution where task_id=?",Long.class,nextId)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from ingestion_execution where task_id=?",Long.class,task.getId())).isZero();
    }

    IngestionTask nextTask(String dag) {
        var value=new IngestionTask();
        value.setName(dag);value.setStatus("active");value.setSourceType("postgresql");
        value.setSyncMode("full_refresh");value.setAirflowEnabled(true);value.setAirflowDagId(dag);
        return value;
    }

    @Test
    void concurrentHistoryObserversCannotCreateDuplicateExecutionsOrAdvanceTheSamePageTwice() throws Exception {
        var barrier=new java.util.concurrent.CyclicBarrier(2);
        var runs=new ArrayList<Map<String,Object>>();
        for (int i=0;i<20;i++) runs.add(historyRun("poll-dag","parallel-history-"+i,"success"));
        when(airflow.listDagRunsForHistory(eq("poll-dag"),eq(0),eq(20),any())).thenAnswer(call -> {
            barrier.await(10,java.util.concurrent.TimeUnit.SECONDS);
            return Optional.of(new AirflowClient.DagRunHistoryPage(runs,40));
        });
        var contracts=mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class);
        var atomic=mock(AtomicModelRefreshService.class);
        var first=historySync(contracts,atomic);
        var second=historySync(contracts,atomic);
        try (var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(first::poll);var b=pool.submit(second::poll);
            a.get(15,java.util.concurrent.TimeUnit.SECONDS);b.get(15,java.util.concurrent.TimeUnit.SECONDS);
        }
        assertThat(executions.count()).isEqualTo(20);
        assertThat(jdbc.queryForObject("select next_offset from ingestion_history_sync where task_id=?",Integer.class,task.getId())).isEqualTo(20);
    }

    @Test
    void missingHistoricalModelRuntimeIdentityIsVisibleWithoutInventingASuccessfulBatch() throws Exception {
        var fixture=modelRefreshExecution();
        when(airflow.listDagRunsForHistory(eq("poll-dag"),eq(0),eq(20),any())).thenReturn(Optional.of(
            new AirflowClient.DagRunHistoryPage(List.of(historyRun("poll-dag","unknown-historical-model-run","success")),1)));
        var history=historySync(mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class),fixture.atomic());
        history.poll();
        assertThat(executions.count()).isEqualTo(1L);
        assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("RUNTIME_BINDING_REQUIRED");
        assertThat(status(fixture.id())).isEqualTo("running");
        assertThat(jdbc.queryForObject("select content from "+fixture.target(),String.class)).isEqualTo("old");
        assertThat(jdbc.queryForObject("select count(*) from "+fixture.writes(),Long.class)).isZero();
    }

    @Test
    void unconfiguredHistoryIsDifferentFromAnEmptySuccessfulResponse() {
        when(airflow.listDagRunsForHistory(eq("poll-dag"),eq(0),eq(20),any())).thenReturn(Optional.empty());
        var history=historySync(mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class),mock(AtomicModelRefreshService.class));
        assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("PENDING");
        history.poll();
        assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("NOT_CONFIGURED");
        assertThat(executions.count()).isZero();
        when(airflow.listDagRunsForHistory(eq("poll-dag"),eq(0),eq(20),any()))
            .thenReturn(Optional.of(new AirflowClient.DagRunHistoryPage(List.of(),0)));
        history.poll();
        assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("CHECKED");
        assertThat(executions.count()).isZero();
    }

    @Test
    void importingAnOlderHistoricalRunCannotSuppressTheCurrentAttemptsTaskSummary() {
        long current=running();
        jdbc.update("update ingestion_task set last_execution_status='running' where id=?",task.getId());
        when(airflow.listDagRunsForHistory(eq("poll-dag"),eq(0),eq(20),any())).thenReturn(Optional.of(
            new AirflowClient.DagRunHistoryPage(List.of(historyRun("poll-dag","older-imported-run","success")),1)));
        var history=historySync(mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class),mock(AtomicModelRefreshService.class));
        history.poll();
        assertThat(executions.findFirstByTaskIdOrderByCreatedAtDesc(task.getId()).orElseThrow().getId()).isEqualTo(current);
        service.syncRunningExecutions();
        assertThat(status(current)).isEqualTo("success");
        assertThat(jdbc.queryForObject("select last_execution_status from ingestion_task where id=?",String.class,task.getId())).isEqualTo("success");
    }

    @Test
    void invalidHistoryRowRollsBackTheWholePageAndLeavesAVisibleFailure() {
        var bad=new java.util.LinkedHashMap<>(historyRun("poll-dag","bad-history-time","success"));
        bad.put("start_date","invalid-source-time");
        when(airflow.listDagRunsForHistory(eq("poll-dag"),eq(0),eq(20),any())).thenReturn(Optional.of(
            new AirflowClient.DagRunHistoryPage(List.of(historyRun("poll-dag","valid-history-row","success"),bad),2)));
        var history=historySync(mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class),mock(AtomicModelRefreshService.class));
        history.poll();
        assertThat(executions.count()).isZero();
        assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("select next_offset from ingestion_history_sync where task_id=?",Integer.class,task.getId())).isZero();
    }

    @Test
    void historyProgressCannotCommitWithoutItsImportedExecutions() {
        jdbc.execute("create or replace function reject_history_commit() returns trigger language plpgsql as $$ begin "
            +"if new.status='CHECKED' then raise exception 'deliberate history metadata commit failure'; end if; return new; end $$");
        jdbc.execute("create constraint trigger reject_history_commit after insert or update on ingestion_history_sync "
            +"deferrable initially deferred for each row execute function reject_history_commit()");
        try {
            when(airflow.listDagRunsForHistory(eq("poll-dag"),eq(0),eq(20),any())).thenReturn(Optional.of(
                new AirflowClient.DagRunHistoryPage(List.of(historyRun("poll-dag","history-commit-failure","success")),1)));
            var history=historySync(mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class),mock(AtomicModelRefreshService.class));
            history.poll();
            assertThat(executions.count()).isZero();
            assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("FAILED");
            jdbc.execute("drop trigger reject_history_commit on ingestion_history_sync");
            history.poll();
            assertThat(executions.count()).isEqualTo(1);
            assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("CHECKED");
        } finally {
            jdbc.execute("drop trigger if exists reject_history_commit on ingestion_history_sync");
        }
    }

    @Test
    void boundedHistorySweepIncludesLaterTasksWithoutLettingNewArrivalsExtendItsCurrentBoundary() {
        for (int i=0;i<11;i++) {
            String dag="history-bounded-"+i;
            transactions.executeWithoutResult(tx -> tasks.saveAndFlush(nextTask(dag)));
        }
        var visited=new java.util.ArrayList<String>();
        when(airflow.listDagRunsForHistory(anyString(),eq(0),eq(20),any())).thenAnswer(call -> {
            visited.add(call.getArgument(0));
            return Optional.of(new AirflowClient.DagRunHistoryPage(List.of(),0));
        });
        var history=historySync(mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class),mock(AtomicModelRefreshService.class));
        history.poll();
        assertThat(visited).hasSize(10);
        transactions.executeWithoutResult(tx -> tasks.saveAndFlush(nextTask("history-new-arrival")));
        history.poll();
        assertThat(visited).hasSize(12).doesNotContain("history-new-arrival");
        history.poll();
        history.poll();
        assertThat(visited).contains("history-new-arrival");
        assertThat(visited.subList(0,12)).doesNotHaveDuplicates();
    }

    com.yuzhi.dts.ingestion.domain.IngestionTaskRevision historyRevision(String state,int number) {
        var value=new com.yuzhi.dts.ingestion.domain.IngestionTaskRevision();
        value.setTask(task);value.setRevisionNumber(number);value.setState(state);value.setSourceKind("DATABASE");
        value.setTaskSnapshot(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode());
        value.setEffectiveConfig(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode());
        value.setEffectiveConfigChecksum((number==1 ? "a" : "b").repeat(64));
        value.setDefaultPolicyVersion(1);value.setDefaultPolicyChecksum("c".repeat(64));
        value.setRuntimeSnapshot(new byte[]{1});value.setRuntimeSnapshotIv(new byte[]{2});
        value.setRuntimeSnapshotKeyVersion("fixture-key");value.setCreatedBy("fixture");value.setCreatedAt(java.time.Instant.now());
        value.setTargetDatasetId(java.util.UUID.randomUUID());
        return transactions.execute(tx -> {
            entityManager.persist(value);
            entityManager.flush();
            return value;
        });
    }

    @Test
    void historyDiscoveryBindsEachSealedRevisionAndNeverUsesTheCurrentDraftDag() {
        var old=historyRevision("SUPERSEDED",1);
        var active=historyRevision("ACTIVE",2);
        jdbc.update("update ingestion_task set status='draft',airflow_dag_id='new-draft-dag' where id=?",task.getId());
        var oldRuntime=nextTask("pinned-old-dag");oldRuntime.setId(task.getId());
        var activeRuntime=nextTask("pinned-active-dag");activeRuntime.setId(task.getId());
        var contracts=mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class);
        var repository=new JpaRepositoryFactory(entityManager).getRepository(com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(contracts,"revisionRepository",repository);
        when(contracts.materializeExecutionTask(any(),eq(old.getId()))).thenReturn(oldRuntime);
        when(contracts.materializeExecutionTask(any(),eq(active.getId()))).thenReturn(activeRuntime);
        doCallRealMethod().when(contracts).bindExactRevision(any(),any(),anyLong(),anyString());
        when(airflow.listDagRunsForHistory(eq("pinned-old-dag"),eq(0),eq(20),any()))
            .thenReturn(Optional.of(new AirflowClient.DagRunHistoryPage(List.of(historyRun("pinned-old-dag","same-native-run","success")),1)));
        when(airflow.listDagRunsForHistory(eq("pinned-active-dag"),eq(0),eq(20),any()))
            .thenReturn(Optional.of(new AirflowClient.DagRunHistoryPage(List.of(historyRun("pinned-active-dag","same-native-run","failed")),1)));
        historySync(contracts,mock(AtomicModelRefreshService.class)).poll();
        assertThat(executions.count()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select task_revision_id from ingestion_execution where airflow_dag_id='pinned-old-dag'",Long.class)).isEqualTo(old.getId());
        assertThat(jdbc.queryForObject("select task_revision_id from ingestion_execution where airflow_dag_id='pinned-active-dag'",Long.class)).isEqualTo(active.getId());
        assertThat(jdbc.queryForObject("select effective_config_checksum from ingestion_execution where airflow_dag_id='pinned-old-dag'",String.class)).isEqualTo("a".repeat(64));
        assertThat(jdbc.queryForObject("select status from ingestion_task where id=?",String.class,task.getId())).isEqualTo("draft");
        assertThat(jdbc.queryForObject("select airflow_dag_id from ingestion_task where id=?",String.class,task.getId())).isEqualTo("new-draft-dag");
        verify(airflow,never()).listDagRunsForHistory(eq("new-draft-dag"),anyInt(),anyInt(),any());
    }

    @Test
    void disabledHistorySynchronizationIsAnExplicitReadOnlyState() {
        var history=historySync(mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class),mock(AtomicModelRefreshService.class));
        org.springframework.test.util.ReflectionTestUtils.setField(history,"enabled",false);
        history.poll();
        assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("DISABLED");
        assertThat(history.getStatus(-1L)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from ingestion_history_sync",Long.class)).isZero();
        verifyNoInteractions(airflow);
    }

    @Test
    void aSourceWithExternalSchedulingDisabledIsNeverQueriedAndCanResumeWhenEnabled() {
        jdbc.update("update ingestion_task set airflow_enabled=false where id=?",task.getId());
        var history=historySync(mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class),mock(AtomicModelRefreshService.class));
        history.poll();
        verifyNoInteractions(airflow);
        assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("SOURCE_DISABLED");
        jdbc.update("update ingestion_task set airflow_enabled=true where id=?",task.getId());
        when(airflow.listDagRunsForHistory(eq("poll-dag"),eq(0),eq(20),any()))
            .thenReturn(Optional.of(new AirflowClient.DagRunHistoryPage(List.of(),0)));
        history.poll();
        assertThat(history.getStatus(task.getId()).orElseThrow().status()).isEqualTo("CHECKED");
    }

    @Test
    void historyPageExistenceChecksDoNotGrowOneQueryPerImportedRow() {
        var statistics=factoryBean.getObject().unwrap(org.hibernate.SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        var count=new java.util.concurrent.atomic.AtomicInteger(1);
        when(airflow.listDagRunsForHistory(eq("poll-dag"),eq(0),eq(20),any())).thenAnswer(call -> {
            var runs=new java.util.ArrayList<Map<String,Object>>();
            for (int i=0;i<count.get();i++) runs.add(historyRun("poll-dag","batch-query-"+i,"success"));
            return Optional.of(new AirflowClient.DagRunHistoryPage(runs,count.get()));
        });
        var contracts=mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class);
        var atomic=mock(AtomicModelRefreshService.class);
        try {
            statistics.clear();
            historySync(contracts,atomic).poll();
            long single=statistics.getQueryExecutionCount();
            jdbc.update("delete from ingestion_execution where task_id=?",task.getId());
            jdbc.update("delete from ingestion_history_sync where task_id=?",task.getId());
            count.set(20);
            statistics.clear();
            historySync(contracts,atomic).poll();
            long page=statistics.getQueryExecutionCount();
            assertThat(executions.count()).isEqualTo(20);
            assertThat(page).withFailMessage("History query count grew with rows: one=%d twenty=%d",single,page).isLessThanOrEqualTo(single+2);
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    @Test
    void anUnresolvableRevisionHasADurableFailureWithoutPreventingTheNextRevisionFromBeingObserved() {
        var broken=historyRevision("SUPERSEDED",1);
        var good=historyRevision("ACTIVE",2);
        var contracts=mock(com.yuzhi.dts.ingestion.service.IngestionAccessContractService.class);
        var repository=new JpaRepositoryFactory(entityManager).getRepository(com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(contracts,"revisionRepository",repository);
        when(contracts.materializeExecutionTask(any(),eq(broken.getId())))
            .thenThrow(new IllegalStateException("deliberate runtime decryption failure: private-fixture"));
        var runtime=nextTask("next-resolvable-dag");runtime.setId(task.getId());
        when(contracts.materializeExecutionTask(any(),eq(good.getId()))).thenReturn(runtime);
        doCallRealMethod().when(contracts).bindExactRevision(any(),any(),anyLong(),anyString());
        when(airflow.listDagRunsForHistory(eq("next-resolvable-dag"),eq(0),eq(20),any()))
            .thenReturn(Optional.of(new AirflowClient.DagRunHistoryPage(List.of(historyRun("next-resolvable-dag","surviving-history","success")),1)));
        var history=historySync(contracts,mock(AtomicModelRefreshService.class));
        assertThatCode(history::poll).doesNotThrowAnyException();
        var diagnostic=history.getStatus(task.getId()).orElseThrow();
        assertThat(diagnostic.status()).isEqualTo("FAILED");
        assertThat(diagnostic.message()).doesNotContain("private-fixture");
        assertThat(executions.count()).isEqualTo(1);
        verify(airflow).listDagRunsForHistory(eq("next-resolvable-dag"),eq(0),eq(20),any());
    }

}
