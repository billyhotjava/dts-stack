package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.*;
import com.yuzhi.dts.ingestion.repository.*;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.etl.*;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorRegistry;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import com.yuzhi.dts.ingestion.service.mapper.*;
import jakarta.persistence.EntityManager;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
class IngestionPreparationPostgresIT {
    String url, user, password, schema;
    JdbcTemplate jdbc;
    LocalContainerEntityManagerFactoryBean factoryBean;
    EntityManager entityManager;
    JpaTransactionManager transactionManager;
    TransactionTemplate transactions;
    IngestionTaskRepository tasks;
    IngestionExecutionRepository executions;
    IngestionTaskService service;
    IngestionTaskService rawService;
    IngestionTask task;
    AirflowAdapter adapter;
    AirflowClient airflow;
    AtomicModelRefreshService commandAtomic;
    IngestionAccessContractService commandContracts;
    AirflowDagService dags;
    TargetTableProvisioner target;
    AddaxJobService addax;
    List<Runnable> workers;
    List<Boolean> transactionObservations;
    Map<String, Object> persistedAtTrigger;
    int triggerCount;

    @BeforeAll
    void openFixture() throws Exception {
        url = System.getenv("DTS_F2_PG_URL");
        user = System.getenv("DTS_F2_PG_USER");
        password = System.getenv("DTS_F2_PG_PASSWORD");
        try (var connection = DriverManager.getConnection(url, user, password)) {
            assertThat(connection.getCatalog()).startsWith("f2_");
        }
        schema = "qa_preparation_" + UUID.randomUUID().toString().replace("-", "");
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
    void seed() throws Exception {
        jdbc.execute("drop trigger if exists reject_preparation_commit on ingestion_execution");
        jdbc.execute("truncate ingestion_execution, ingestion_task cascade");
        var json = new ObjectMapper();
        task = new IngestionTask();
        task.setName("prepare-isolation");
        task.setStatus("active");
        task.setSourceType("postgresqlreader");
        task.setSourceConfig(json.createObjectNode().put("table", "source_orders"));
        task.setDestinationType("postgresqlwriter");
        task.setDestinationConfig(json.createObjectNode().put("table", "ods_orders"));
        task.setSyncMode("full_refresh");
        task.setAirflowEnabled(true);
        task.setAirflowDagId("legacy-task-dag");
        task = transactions.execute(status -> tasks.saveAndFlush(task));
        adapter = mock(AirflowAdapter.class);
        airflow = mock(AirflowClient.class);
        commandAtomic = mock(AtomicModelRefreshService.class);
        commandContracts = mock(IngestionAccessContractService.class);
        dags = mock(AirflowDagService.class);
        target = mock(TargetTableProvisioner.class);
        addax = mock(AddaxJobService.class);
        when(adapter.isEnabled()).thenReturn(true);
        when(dags.managedDagsDirectory()).thenReturn(java.nio.file.Path.of("/task-owned/dags"));
        when(addax.createJobFromTask(any(), any(), any(), any(), any())).thenReturn(
            new AddaxJobService.AddaxJobResult("prepared", "/task-owned/job.json", Map.of()));
        when(addax.toContainerJobPath(any())).thenReturn("/opt/addax/job.json");
        when(dags.createExecutionDag(any(), any())).thenAnswer(call -> call.<IngestionTask>getArgument(0).getAirflowDagId());
        workers = new CopyOnWriteArrayList<>();
        transactionObservations = new ArrayList<>();
        triggerCount = 0;
        doAnswer(call -> {
            transactionObservations.add(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(target).ensureTargetTables(any(), any(), any());
        when(adapter.triggerIfRequested(any(), anyMap(), eq(true), anyString())).thenAnswer(call -> trigger(call.getArgument(3)));
        var raw = new IngestionTaskService(tasks, mock(IngestionTaskRevisionRepository.class), executions,
            mock(IngestionTaskMapper.class), new IngestionExecutionMapper(), addax, adapter, airflow, dags,
            mock(IngestionSourceResolver.class), target, mock(IncrementalSyncService.class), mock(AuditService.class),
            mock(IngestionTaskChangeLogService.class), mock(ExcelParseService.class), mock(FileUploadService.class),
            mock(CsvParseService.class), mock(IngestionRetryService.class), mock(DagPreheatService.class),
            mock(PlatformInfraClient.class), mock(SourceConnectorRegistry.class), mock(ApiIngestionExecutor.class),
            mock(IngestionClassificationSealGuard.class), entityManager, transactionManager, workers::add);
        org.springframework.test.util.ReflectionTestUtils.setField(raw, "resourceAdmission",
            new IngestionResourceAdmission(entityManager, executions, json, new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), 8, 200, 30));
        org.springframework.test.util.ReflectionTestUtils.setField(raw, "runtimeArtifacts", mock(IngestionRuntimeArtifactService.class));
        org.springframework.test.util.ReflectionTestUtils.setField(raw, "fileExecutionSources", mock(FileExecutionSourceService.class));
        org.springframework.test.util.ReflectionTestUtils.setField(raw, "atomicModelRefresh", commandAtomic);
        rawService = raw;
        var proxy = new ProxyFactory(raw);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
        service = (IngestionTaskService) proxy.getProxy();
    }

    Map<String, Object> trigger(String runId) {
        triggerCount++;
        transactionObservations.add(TransactionSynchronizationManager.isActualTransactionActive());
        persistedAtTrigger = new JdbcTemplate(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password)).queryForMap("select execution_id,airflow_dag_id,status from ingestion_execution order by id desc limit 1");
        return Map.of("status", "triggered", "payload", Map.of("dag_run_id", runId));
    }

    long submit() {
        long id = service.execute(task.getId()).getId();
        assertThat(workers).hasSize(1);
        return id;
    }

    void drain() {
        var ready = List.copyOf(workers);
        workers.clear();
        ready.forEach(Runnable::run);
    }

    String status(long id) {
        return jdbc.queryForObject("select status from ingestion_execution where id=?", String.class, id);
    }

    @Test
    void targetPreparationAndAirflowWaitDoNotHoldTheMetadataTransaction() {
        long id = submit();
        drain();
        assertThat(status(id)).isEqualTo("running");
        assertThat(transactionObservations).hasSize(2).containsOnly(false);
    }

    @Test
    void theActualRuntimeIdentityIsCommittedBeforeTriggeringAnExternalRun() {
        long id = submit();
        drain();
        assertThat(triggerCount).isEqualTo(1);
        assertThat(persistedAtTrigger.get("airflow_dag_id")).isEqualTo("ingestion_revision_unsealed_execution_" + id);
        assertThat(persistedAtTrigger.get("execution_id").toString()).doesNotStartWith("preparing-");
        assertThat(jdbc.queryForObject("select airflow_dag_id from ingestion_execution where id=?", String.class, id))
            .isEqualTo(persistedAtTrigger.get("airflow_dag_id"));
    }

    @Test
    void anExternalTriggerCanBeRecoveredAfterTheLocalRunningCommitFails() {
        long id = submit();
        jdbc.execute("create or replace function reject_preparation_commit() returns trigger language plpgsql as $$ begin "
            + "if new.id=" + id + " and new.status='running' then raise exception 'deliberate local running commit failure'; end if;"
            + "return new; end $$");
        jdbc.execute("create constraint trigger reject_preparation_commit after update on ingestion_execution "
            + "deferrable initially deferred for each row execute function reject_preparation_commit()");
        drain();
        assertThat(triggerCount).isEqualTo(1);
        assertThat(status(id)).isEqualTo("preparing");
        assertThat(jdbc.queryForObject("select execution_id from ingestion_execution where id=?", String.class, id))
            .doesNotStartWith("preparing-");
        assertThat(jdbc.queryForObject("select airflow_dag_id from ingestion_execution where id=?", String.class, id)).isNotBlank();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aRejectedFileRebuildCleansTheStageOnlyAfterTheFailureCommits(boolean commitFailure) throws Exception {
        var json = new ObjectMapper();
        String hash = "a".repeat(64);
        task.setSourceType("csv");
        var config = json.createObjectNode().put("_fileId", "file-001");
        config.putObject("_fileLanding").put("landingMode", "recreate_existing");
        task.setSourceConfig(config);
        task.setClassificationSeal(json.createObjectNode().put("fileId", "file-001")
            .put("fileSubjectKey", "ingestion-upload:file-001").put("fileChecksum", hash));
        task = transactions.execute(status -> tasks.saveAndFlush(task));
        var uploads = (FileUploadService) org.springframework.test.util.ReflectionTestUtils.getField(rawService, "fileUploadService");
        when(uploads.verifyManagedUpload(eq("file-001"), eq(hash), any())).thenReturn(
            new FileUploadService.ManagedUpload("file-001", "/tmp/file-001.csv.enc", "/uploads/file-001.csv.enc", hash));
        when(commandAtomic.managedFileCandidate(any())).thenReturn(true);
        when(commandAtomic.managedFileBinding(any())).thenAnswer(call -> {
            IngestionExecution attempt = call.getArgument(0);
            return attempt.getTargetTables() == null ? null : attempt.getTargetTables().at("/0/fileWriteBinding");
        });
        when(commandAtomic.requiresCommitRecovery(any(), any())).thenReturn(true);
        doAnswer(call -> {
            IngestionExecution attempt = call.getArgument(2);
            var frozenTargets = json.createArrayNode();
            frozenTargets.addObject().putObject("fileWriteBinding").put("schemaVersion", 1).put("mode", "FILE_RECREATE");
            attempt.setTargetTables(frozenTargets);
            return null;
        }).when(target).ensureTargetTables(any(), any(), any());
        when(adapter.triggerIfRequested(any(), anyMap(), eq(true), anyString())).thenReturn(Map.of("status", "failed"));

        long id = submit();
        var cleanupObservations = new ArrayList<Map<String, Object>>();
        doAnswer(call -> {
            var independent = new JdbcTemplate(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
            cleanupObservations.add(independent.queryForMap(
                "select status, target_tables #>> '{0,fileWriteBinding,mode}' as mode from ingestion_execution where id=?", id));
            return null;
        }).when(commandAtomic).cleanup(any(), eq(id));
        if (!commitFailure) {
            jdbc.execute("create or replace function reject_preparation_commit() returns trigger language plpgsql as $$ begin "
                + "if new.id=" + id + " and new.status='failed' then raise exception 'deliberate terminal commit failure'; end if;"
                + "return new; end $$");
            jdbc.execute("create constraint trigger reject_preparation_commit after update on ingestion_execution "
                + "deferrable initially deferred for each row execute function reject_preparation_commit()");
        }

        drain();

        verify(commandAtomic).prepare(any(), argThat(attempt -> attempt.getId().equals(id)));
        if (commitFailure) {
            assertThat(cleanupObservations).containsExactly(Map.of("status", "failed", "mode", "FILE_RECREATE"));
        } else {
            verify(commandAtomic, never()).cleanup(any(), anyLong());
            assertThat(status(id)).isEqualTo("preparing");
        }
    }

    @Test
    void cancellationDuringPreparationStopsBeforeTheExternalTrigger() throws Exception {
        long id = submit();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(target).ensureTargetTables(any(), any(), any());
        var executor = Executors.newSingleThreadExecutor();
        var worker = executor.submit(this::drain);
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var command = new IngestionExecutionCommandService(executions, new IngestionExecutionMapper(), airflow, new IngestionRuntimeControl(), commandAtomic, commandContracts, transactionManager);
            var cancelled = transactions.execute(tx -> command.cancel(task.getId(), id));
            assertThat(cancelled.getStatus()).isEqualTo("cancel_requested");
            verify(airflow, never()).setDagRunStateStrict(anyString(), anyString(), anyString());
            release.countDown();
            worker.get(10, TimeUnit.SECONDS);
            assertThat(triggerCount).isZero();
            assertThat(status(id)).isIn("cancel_requested", "cancelled");
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void duplicatePreparationDeliveryCannotLaunchASecondRun() throws Exception {
        long id = submit();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(target).ensureTargetTables(any(), any(), any());
        var executor = Executors.newFixedThreadPool(2);
        var first = executor.submit(this::drain);
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var duplicate = executor.submit(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                rawService, "executeAirflowTriggerPhase", task.getId(), id));
            duplicate.get(5, TimeUnit.SECONDS);
            release.countDown();
            first.get(10, TimeUnit.SECONDS);
            assertThat(triggerCount).isEqualTo(1);
            assertThat(status(id)).isEqualTo("running");
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void aCancellationCommittedDuringTheTriggerIsPreservedAsPendingConfirmation() {
        long id = submit();
        when(adapter.triggerIfRequested(any(), anyMap(), eq(true), anyString())).thenAnswer(call -> {
            Map<String, Object> result = trigger(call.getArgument(3));
            jdbc.update("update ingestion_execution set status='cancel_requested',version=version+1 where id=?", id);
            return result;
        });
        drain();
        assertThat(triggerCount).isEqualTo(1);
        assertThat(status(id)).isEqualTo("cancel_requested");
        assertThat(jdbc.queryForObject("select execution_id from ingestion_execution where id=?", String.class, id))
            .isEqualTo("ingestion_execution_" + id);
    }

    @Test
    void anUnconfirmedTriggerPreservesTheRuntimeIdentityAndDoesNotBecomeFailure() {
        long id = submit();
        when(adapter.triggerIfRequested(any(), anyMap(), eq(true), anyString())).thenReturn(
            Map.of("status", "unconfirmed", "code", "AIRFLOW_TRIGGER_UNCONFIRMED", "message", "response lost"));
        drain();
        assertThat(status(id)).isEqualTo("preparing");
        assertThat(jdbc.queryForObject("select execution_id from ingestion_execution where id=?", String.class, id))
            .isEqualTo("ingestion_execution_" + id);
        assertThat(jdbc.queryForObject("select error_message from ingestion_execution where id=?", String.class, id))
            .contains("AIRFLOW_TRIGGER_UNCONFIRMED");
        assertThat(jdbc.queryForObject("select next_retry_at from ingestion_execution where id=?", java.sql.Timestamp.class, id)).isNull();
    }

    @Test
    void preparationClaimMigrationPreservesHistoricalRowsAndCanRollBack() throws Exception {
        String migrationSchema = "qa_preparation_migration_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("create schema " + migrationSchema);
        var migrationSource = new DriverManagerDataSource(url + "?currentSchema=" + migrationSchema, user, password);
        var migrationJdbc = new JdbcTemplate(migrationSource);
        migrationJdbc.execute("create table ingestion_execution(id bigint primary key,status text)");
        migrationJdbc.execute("insert into ingestion_execution values(1,'success')");
        try (var connection = migrationSource.getConnection()) {
            var database = liquibase.database.DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            database.setDefaultSchemaName(migrationSchema);
            database.setLiquibaseSchemaName(migrationSchema);
            try (var migration = new liquibase.Liquibase("config/liquibase/changelog/20261116_02_ingestion_preparation_claim.xml",
                new liquibase.resource.ClassLoaderResourceAccessor(), database)) {
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                assertThat(migrationJdbc.queryForMap("select status,preparation_claim_id,preparation_claimed_at from ingestion_execution where id=1"))
                    .containsEntry("status", "success").containsEntry("preparation_claim_id", null).containsEntry("preparation_claimed_at", null);
                migration.rollback(1, "");
                assertThat(migrationJdbc.queryForObject("select status from ingestion_execution where id=1", String.class)).isEqualTo("success");
            }
        } finally {
            jdbc.execute("drop schema " + migrationSchema + " cascade");
        }
    }

    @Test
    void aRealSlowAirflowHttpRequestRunsWithoutAMetadataTransaction() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var http = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var httpTransactions = java.util.Collections.synchronizedList(new ArrayList<Boolean>());
        var bodies = java.util.Collections.synchronizedList(new ArrayList<com.fasterxml.jackson.databind.JsonNode>());
        var json = new ObjectMapper();
        http.createContext("/api/v1/dags/", exchange -> {
            byte[] response;
            if ("POST".equals(exchange.getRequestMethod())) {
                var body = json.readTree(exchange.getRequestBody());
                bodies.add(body);
                entered.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test release timed out");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException("test server interrupted", interrupted);
                }
                response = json.writeValueAsBytes(Map.of("dag_run_id", body.path("dag_run_id").asText(), "state", "queued"));
            } else {
                response = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        http.start();
        var executor = Executors.newSingleThreadExecutor();
        try {
            var settings = mock(com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService.class);
            when(settings.getSettings("airflow")).thenReturn(
                new com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService.SettingsSnapshot(Map.of(
                    "enabled", true, "baseUrl", "http://127.0.0.1:" + http.getAddress().getPort(), "apiPath", "/api/v1",
                    "dagReadyWaitSeconds", 5, "dagTriggerRetrySeconds", 0, "dagNotFoundRetryWaitSeconds", 0)));
            when(settings.getSettings("addax")).thenReturn(
                new com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService.SettingsSnapshot(Map.of("enabled", false)));
            var builder = new org.springframework.boot.web.client.RestTemplateBuilder().additionalInterceptors((request, body, chain) -> {
                httpTransactions.add(TransactionSynchronizationManager.isActualTransactionActive());
                return chain.execute(request, body);
            });
            var properties = new com.yuzhi.dts.ingestion.config.AirflowProperties();
            var client = new AirflowClient(builder, properties, settings);
            var realAdapter = new AirflowAdapter(client, properties, new com.yuzhi.dts.ingestion.config.AddaxProperties(), settings);
            org.springframework.test.util.ReflectionTestUtils.setField(rawService, "airflowAdapter", realAdapter);
            long id = submit();
            var worker = executor.submit(this::drain);
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(httpTransactions).isNotEmpty().containsOnly(false);
            assertThat(jdbc.queryForObject("select execution_id from ingestion_execution where id=?", String.class, id))
                .isEqualTo("ingestion_execution_" + id);
            release.countDown();
            worker.get(10, TimeUnit.SECONDS);
            assertThat(status(id)).isEqualTo("running");
            assertThat(bodies).hasSize(1);
            assertThat(bodies.get(0).path("dag_run_id").asText()).isEqualTo("ingestion_execution_" + id);
            assertThat(bodies.get(0).at("/conf/ingestion_execution_id").asLong()).isEqualTo(id);
        } finally {
            release.countDown();
            http.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void aTaskReturningToDraftDuringPreparationCannotBeOverwrittenOrLaunched() {
        long id = submit();
        doAnswer(call -> {
            jdbc.update("update ingestion_task set status='draft' where id=?", task.getId());
            return null;
        }).when(target).ensureTargetTables(any(), any(), any());
        drain();
        assertThat(triggerCount).isZero();
        assertThat(status(id)).isEqualTo("failed");
        assertThat(jdbc.queryForObject("select status from ingestion_task where id=?", String.class, task.getId())).isEqualTo("draft");
        assertThat(jdbc.queryForObject("select error_message from ingestion_execution where id=?", String.class, id))
            .contains("executable status");
    }

    @Test
    void aConfirmedTriggerRejectionCanCompleteACancellationWithoutClaimingThatARunStopped() {
        long id = submit();
        when(adapter.triggerIfRequested(any(), anyMap(), eq(true), anyString())).thenAnswer(call -> {
            jdbc.update("update ingestion_execution set status='cancel_requested',version=version+1 where id=?", id);
            return Map.of("status", "failed", "message", "permission denied");
        });
        drain();
        // The published runtime identity requires the stop observer even if triggering was rejected.
        assertThat(status(id)).isEqualTo("cancel_requested");
        assertThat(triggerCount).isZero();
        assertThat(jdbc.queryForObject("select end_time from ingestion_execution where id=?", java.sql.Timestamp.class, id)).isNull();
    }

    void configureConcurrency(int limit, String rejectPolicy) {
        task.setSyncConfig(new ObjectMapper().createObjectNode().set("governance",
            new ObjectMapper().createObjectNode().put("maxConcurrentRuns", limit).put("rejectPolicy", rejectPolicy)));
        task = transactions.execute(status -> tasks.saveAndFlush(task));
    }

    void existingAttempt(String status, java.time.Instant createdAt) {
        var attempt = new IngestionExecution();
        attempt.setTask(task);
        attempt.setExecutionId("existing-" + UUID.randomUUID());
        attempt.setStatus(status);
        attempt.setCreatedAt(createdAt);
        transactions.executeWithoutResult(tx -> executions.saveAndFlush(attempt));
    }

    @Test
    void latestFailedAttemptCannotHideAnOlderRunningExecutionDuringAdmission() {
        configureConcurrency(1, "REJECT");
        existingAttempt("running", java.time.Instant.now().minusSeconds(60));
        existingAttempt("failed", java.time.Instant.now());
        assertThatThrownBy(() -> service.validateAsyncExecutionRequest(task.getId())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cancellationPendingStillConsumesTheConfiguredExecutionSlot() {
        configureConcurrency(1, "REJECT");
        existingAttempt("cancel_requested", java.time.Instant.now().minusSeconds(60));
        existingAttempt("failed", java.time.Instant.now());
        assertThatThrownBy(() -> service.validateAsyncExecutionRequest(task.getId())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theThirdExecutionIsRejectedWhenBothConfiguredSlotsAreOccupied() {
        configureConcurrency(2, "REJECT");
        existingAttempt("running", java.time.Instant.now().minusSeconds(60));
        existingAttempt("preparing", java.time.Instant.now());
        assertThatThrownBy(() -> service.validateAsyncExecutionRequest(task.getId())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void oneActiveExecutionDoesNotDisableTheSecondConfiguredSlot() {
        configureConcurrency(2, "REJECT");
        existingAttempt("running", java.time.Instant.now());
        assertThatCode(() -> service.validateAsyncExecutionRequest(task.getId())).doesNotThrowAnyException();
    }

    @Test
    void queuePolicyCanAcceptAnAttemptWhileTheRunningQuotaIsOccupied() {
        configureConcurrency(1, "QUEUE");
        existingAttempt("running", java.time.Instant.now());
        var result = service.execute(task.getId());
        assertThat(result.getStatus()).isEqualTo("preparing");
        assertThat(workers).isEmpty();
        assertThat(result.getResourceReserved()).isFalse();
        jdbc.update("update ingestion_execution set status='success' where execution_id like 'existing-%'");
        service.dispatchWaitingExecutions();
        assertThat(workers).hasSize(1);
    }

    @Test
    void aTaskWithCancellationPendingCannotBeRetiredAsIfItWereIdle() {
        existingAttempt("cancel_requested", java.time.Instant.now());
        assertThatThrownBy(() -> service.delete(task.getId())).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select status from ingestion_task where id=?", String.class, task.getId())).isEqualTo("active");
    }

    @Test
    void concurrentSubmissionsRespectTwoSlotsWithoutASingleExecutionGlobalLock() throws Exception {
        task.setSyncMode("append");
        task = transactions.execute(status -> tasks.saveAndFlush(task));
        configureConcurrency(2, "REJECT");
        var start = new CyclicBarrier(3);
        var pool = Executors.newFixedThreadPool(3);
        try {
            var submissions = new ArrayList<Future<com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO>>();
            for (int i = 0; i < 3; i++) {
                submissions.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return service.execute(task.getId());
                }));
            }
            int accepted = 0, rejected = 0;
            for (var submission : submissions) {
                try {
                    assertThat(submission.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo("preparing");
                    accepted++;
                } catch (ExecutionException failure) {
                    assertThat(failure.getCause()).isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("并发已达上限(2)");
                    rejected++;
                }
            }
            assertThat(accepted).isEqualTo(2);
            assertThat(rejected).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from ingestion_execution where task_id=?", Integer.class, task.getId())).isEqualTo(2);
            assertThat(workers).hasSize(2);
        } finally {
            pool.shutdownNow();
        }
    }

    @AfterAll
    void closeFixture() {
        if (factoryBean != null) factoryBean.destroy();
        if (schema != null) new JdbcTemplate(new DriverManagerDataSource(url, user, password)).execute("drop schema " + schema + " cascade");
    }

    @Test
    void cancellationCommitsRequestBeforeExternalSignalAndNeverTrustsDagStateAlone() {
        long id = submit();
        drain();
        var observed = new ArrayList<Boolean>();
        doAnswer(call -> {
            observed.add(TransactionSynchronizationManager.isActualTransactionActive());
            assertThat(jdbc.queryForObject("select status from ingestion_execution where id=?", String.class, id))
                .isEqualTo("cancel_requested");
            return null;
        }).when(airflow).setDagRunStateStrict(anyString(), anyString(), eq("failed"));
        var command = commandService();
        var response = command.cancel(task.getId(), id);
        assertThat(observed).containsExactly(false);
        assertThat(response.getStatus()).isEqualTo("cancel_requested");
        assertThat(status(id)).isEqualTo("cancel_requested");
    }

    @Test
    void failedCancellationSignalCannotRollBackDurableRequest() {
        long id = submit();
        drain();
        doThrow(new IllegalStateException("AIRFLOW_UNREACHABLE"))
            .when(airflow).setDagRunStateStrict(anyString(), anyString(), eq("failed"));
        assertThatCode(() -> commandService().cancel(task.getId(), id)).doesNotThrowAnyException();
        assertThat(status(id)).isEqualTo("cancel_requested");
        assertThat(jdbc.queryForObject("select end_time from ingestion_execution where id=?", Object.class, id)).isNull();
    }

    IngestionExecutionCommandService commandService() {
        var command = new IngestionExecutionCommandService(executions, new IngestionExecutionMapper(), airflow, new IngestionRuntimeControl(), commandAtomic, commandContracts, transactionManager);
        var proxy = new ProxyFactory(command);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
        return (IngestionExecutionCommandService) proxy.getProxy();
    }

    @org.junit.jupiter.api.io.TempDir java.nio.file.Path controlRoot;

    com.fasterxml.jackson.databind.JsonNode enroll(long id, boolean commitRecovery) {
        var control = new IngestionRuntimeControl();
        var snapshot = (com.fasterxml.jackson.databind.node.ObjectNode) control.snapshot(
            controlRoot.resolve("runtime.py"), jdbc.queryForObject("select airflow_dag_id from ingestion_execution where id=?", String.class, id), "ingestion_execution_" + id, List.of("writer"));
        snapshot.put("requiresCommitRecovery", commitRecovery);
        transactions.executeWithoutResult(tx -> {
            var execution = executions.findByIdForUpdate(id).orElseThrow();
            execution.setRuntimeControlSnapshot(snapshot);
            executions.save(execution);
        });
        control.publish(snapshot);
        return snapshot;
    }

    @Test
    void cancellationObserverRequiresAllContainerReceiptsBeforeReleasingExecution() throws Exception {
        long id = submit();
        drain();
        var snapshot = enroll(id, false);
        var directory = java.nio.file.Path.of(snapshot.path("directory").asText());
        var attempt = new ObjectMapper().createObjectNode().put("schemaVersion", 1)
            .put("nonce", snapshot.path("nonce").asText()).put("taskId", "writer")
            .put("attemptId", "a".repeat(32)).put("mapIndex", -1).put("tryNumber", 1);
        var json = new ObjectMapper();
        java.nio.file.Files.writeString(directory.resolve("start-" + "a".repeat(32) + ".json"), json.writeValueAsString(attempt));
        assertThat(commandService().cancel(task.getId(), id).getStatus()).isEqualTo("cancel_requested");
        verify(airflow).failTaskInstanceStrict(snapshot.path("dagId").asText(), "ingestion_execution_" + id, "writer");
        assertThat(status(id)).isEqualTo("cancel_requested");
        assertThat(executions.findMaxCancelRequestedExecutionId()).isEqualTo(id);
        assertThat(executions.findCancellationPollBatch(0, id, org.springframework.data.domain.PageRequest.of(0, 50)))
            .extracting(IngestionExecution::getId).containsExactly(id);
        java.nio.file.Files.writeString(directory.resolve("stop-" + "a".repeat(32) + ".json"),
            json.writeValueAsString(attempt.deepCopy().put("reason", "container_stopped").put("containerId", "b".repeat(64))));
        new IngestionCancellationObserver(executions, commandService()).observe();
        assertThat(status(id)).isEqualTo("cancelled");
        assertThat(jdbc.queryForObject("select end_time is not null from ingestion_execution where id=?", Boolean.class, id)).isTrue();
        assertThat(executions.findMaxCancelRequestedExecutionId()).isZero();
    }

    @Test
    void fullRefreshTargetCommitMustBeReconciledBeforeCancellationTerminalState() throws Exception {
        long id = submit();
        drain();
        enroll(id, true);
        when(commandAtomic.requiresCommitRecovery(any(), any())).thenReturn(true);
        when(commandContracts.materializeExecutionTask(any(), any())).thenAnswer(call -> call.getArgument(0));
        when(commandAtomic.observeCommit(any(), any())).thenReturn(new AtomicModelRefreshService.CommitObservation(
            AtomicModelRefreshService.CommitState.UNKNOWN, null));
        var response = commandService().cancel(task.getId(), id);
        assertThat(response.getStatus()).isEqualTo("cancel_requested");
        assertThat(response.getErrorMessage()).contains("MODEL_REFRESH_COMMIT_UNCONFIRMED");
    }

    @Test
    void cancellationCannotOverwriteConcurrentTerminalCommit() {
        long id = submit();
        drain();
        enroll(id, false);
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            jdbc.update("update ingestion_execution set status='success' where id=?", id);
            return null;
        }).when(airflow).failTaskInstanceStrict(anyString(), anyString(), anyString());
        assertThat(commandService().cancel(task.getId(), id).getStatus()).isEqualTo("success");
        assertThat(status(id)).isEqualTo("success");
    }

    @Test
    void corruptStopEvidenceRemainsPendingWithVisibleDiagnostic() throws Exception {
        long id = submit();
        drain();
        var snapshot = enroll(id, false);
        java.nio.file.Files.writeString(java.nio.file.Path.of(snapshot.path("directory").asText()).resolve("start-" + "a".repeat(32) + ".json"), "{");
        var response = commandService().cancel(task.getId(), id);
        assertThat(response.getStatus()).isEqualTo("cancel_requested");
        assertThat(response.getErrorMessage()).contains("CANCEL_STOP_PROOF_UNCONFIRMED");
        assertThat(status(id)).isEqualTo("cancel_requested");
    }

    @Test
    void stopProtocolSnapshotIsCommittedBeforeTriggerAndManifestIoIsOutsideTransaction() {
        long id = submit();
        when(dags.runtimeControlSnapshot(any(), anyString())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return new IngestionRuntimeControl().snapshot(controlRoot.resolve("runtime.py"),
                call.<IngestionTask>getArgument(0).getAirflowDagId(), call.getArgument(1), List.of("writer"));
        });
        var control = spy(new IngestionRuntimeControl());
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(jdbc.queryForObject("select runtime_control_snapshot is not null from ingestion_execution where id=?", Boolean.class, id)).isTrue();
            return call.callRealMethod();
        }).when(control).publish(any());
        org.springframework.test.util.ReflectionTestUtils.setField(rawService, "runtimeControl", control);
        drain();
        assertThat(status(id)).isEqualTo("running");
        verify(control).publish(any());
        var snapshot = transactions.execute(tx -> executions.findById(id).orElseThrow().getRuntimeControlSnapshot());
        assertThat(java.nio.file.Files.exists(java.nio.file.Path.of(snapshot.path("directory").asText()).resolve("manifest.json"))).isTrue();
        verify(adapter).triggerIfRequested(any(), argThat(conf -> Integer.valueOf(1).equals(conf.get("dts_stop_protocol"))), eq(true), eq("ingestion_execution_" + id));
    }

    @Test
    void foreignRunSnapshotCannotCancelOrConfirmAnUnrelatedRun() {
        long id = submit();
        drain();
        var snapshot = (com.fasterxml.jackson.databind.node.ObjectNode) enroll(id, false);
        snapshot.put("runId", "other-run");
        transactions.executeWithoutResult(tx -> {
            var execution = executions.findByIdForUpdate(id).orElseThrow();
            execution.setRuntimeControlSnapshot(snapshot);
        });
        assertThat(commandService().cancel(task.getId(), id).getStatus()).isEqualTo("cancel_requested");
        verify(airflow, never()).failTaskInstanceStrict(anyString(), anyString(), anyString());
        verify(airflow, never()).setDagRunStateStrict(anyString(), anyString(), anyString());
    }

    @Test
    void runtimeSnapshotAndCancellationIndexMigrationsPreserveHistoryAndRollBack() throws Exception {
        String isolated = "qa_stop_migration_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("create schema " + isolated);
        var dataSource = new DriverManagerDataSource(url + "?currentSchema=" + isolated, user, password);
        var sql = new JdbcTemplate(dataSource);
        sql.execute("create table ingestion_execution(id bigint primary key,status text)");
        sql.execute("insert into ingestion_execution values(1,'success'),(2,'cancel_requested')");
        try {
            for (String file : List.of("20261116_03_ingestion_runtime_control_snapshot.xml", "20261116_04_ingestion_cancellation_poll_index.xml")) {
                try (var connection = dataSource.getConnection()) {
                    var database = liquibase.database.DatabaseFactory.getInstance()
                        .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
                    database.setDefaultSchemaName(isolated);
                    database.setLiquibaseSchemaName(isolated);
                    try (var migration = new liquibase.Liquibase("config/liquibase/changelog/" + file,
                        new liquibase.resource.ClassLoaderResourceAccessor(), database)) {
                        migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                        migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                        assertThat(sql.queryForObject("select count(*) from ingestion_execution", Integer.class)).isEqualTo(2);
                        if (file.contains("snapshot")) {
                            assertThat(sql.queryForObject("select count(*) from ingestion_execution where runtime_control_snapshot is not null or preparation_claim_required is not null", Integer.class)).isZero();
                        } else {
                            assertThat(sql.queryForObject("select indexdef from pg_indexes where schemaname=? and indexname='idx_ingestion_cancel_poll'", String.class, isolated))
                                .contains("WHERE", "cancel_requested");
                        }
                        migration.rollback(1, "");
                        assertThat(sql.queryForObject("select status from ingestion_execution where id=1", String.class)).isEqualTo("success");
                        if (file.contains("snapshot")) {
                            assertThat(sql.queryForObject("select count(*) from information_schema.columns where table_schema=? and table_name='ingestion_execution' and column_name in ('runtime_control_snapshot','preparation_claim_required')", Integer.class, isolated)).isZero();
                        } else {
                            assertThat(sql.queryForObject("select count(*) from pg_indexes where schemaname=? and indexname='idx_ingestion_cancel_poll'", Integer.class, isolated)).isZero();
                        }
                    }
                }
            }
        } finally {
            jdbc.execute("drop schema " + isolated + " cascade");
        }
    }

    @Test
    void legacyPreparingWithoutNewAdmissionProofRemainsActiveAfterCancellation() {
        long id = submit();
        assertThat(jdbc.queryForObject("select preparation_claim_required from ingestion_execution where id=?", Boolean.class, id)).isTrue();
        jdbc.update("update ingestion_execution set preparation_claim_required=null where id=?", id);
        assertThat(commandService().cancel(task.getId(), id).getStatus()).isEqualTo("cancel_requested");
        drain();
        assertThat(status(id)).isEqualTo("cancel_requested");
        assertThat(triggerCount).isZero();
        assertThat(executions.countByTaskIdAndStatusesIgnoreCase(task.getId(), List.of("cancel_requested"))).isEqualTo(1);
    }
    List<Long> seedTiedHistory() {
        var ids=new java.util.ArrayList<Long>();
        for (int i=0;i<3;i++) {
            var execution=new IngestionExecution();
            execution.setTask(task);
            execution.setExecutionId("same-time-history-"+i);
            execution.setStatus("success");
            execution.setCreatedAt(java.time.Instant.parse("2026-01-01T00:00:00Z"));
            execution.setStartTime(execution.getCreatedAt());
            ids.add(transactions.execute(tx -> executions.saveAndFlush(execution).getId()));
        }
        return ids;
    }

    @Test
    void equalTimeHistoryHasStableDescendingIdOrderAcrossPages() {
        var ids=seedTiedHistory();
        var order=org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC,"createdAt");
        var first=service.getExecutions(task.getId(),org.springframework.data.domain.PageRequest.of(0,2,order));
        var second=service.getExecutions(task.getId(),org.springframework.data.domain.PageRequest.of(1,2,order));
        assertThat(first.getContent()).extracting(com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO::getId)
            .containsExactly(ids.get(2),ids.get(1));
        assertThat(second.getContent()).extracting(com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO::getId)
            .containsExactly(ids.get(0));
    }

    @Test
    void latestExecutionUsesTheSameIdTieBreakerAsHistoryPages() {
        var ids=seedTiedHistory();
        assertThat(service.getLatestExecution(task.getId()).orElseThrow().getId()).isEqualTo(ids.get(2));
    }

}
