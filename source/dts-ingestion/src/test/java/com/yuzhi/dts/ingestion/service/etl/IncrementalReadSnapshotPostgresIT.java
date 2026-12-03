package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.*;
import com.yuzhi.dts.ingestion.repository.*;
import jakarta.persistence.EntityManager;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class IncrementalReadSnapshotPostgresIT {
    String url, user, password, schema;
    DriverManagerDataSource dataSource;
    JdbcTemplate jdbc;
    LocalContainerEntityManagerFactoryBean factoryBean;
    EntityManager entityManager;
    TransactionTemplate transactions;
    IngestionIncrementalStateRepository states;
    IngestionIncrementalAuditRepository audits;
    IngestionTaskRepository tasks;
    IngestionExecutionRepository executions;
    JdbcMetadataService metadata;
    IncrementalSyncService service;
    IngestionTask task;
    IngestionExecution execution;
    final ObjectMapper json = new ObjectMapper();

    @BeforeAll
    void openFixture() throws Exception {
        url = System.getenv("DTS_F2_PG_URL"); user = System.getenv("DTS_F2_PG_USER"); password = System.getenv("DTS_F2_PG_PASSWORD");
        try (var c = DriverManager.getConnection(url, user, password)) { assertThat(c.getCatalog()).startsWith("f2_"); }
        schema = "qa_incremental_" + UUID.randomUUID().toString().replace("-", "");
        var admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        admin.execute("create schema " + schema);
        dataSource = new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(dataSource);
        factoryBean = new LocalContainerEntityManagerFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setPackagesToScan("com.yuzhi.dts.ingestion.domain");
        factoryBean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factoryBean.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop", "hibernate.show_sql", "false"));
        factoryBean.afterPropertiesSet();
        var factory = Objects.requireNonNull(factoryBean.getObject());
        entityManager = SharedEntityManagerCreator.createSharedEntityManager(factory);
        transactions = new TransactionTemplate(new JpaTransactionManager(factory));
        var repositories = new JpaRepositoryFactory(entityManager);
        states = repositories.getRepository(IngestionIncrementalStateRepository.class);
        audits = repositories.getRepository(IngestionIncrementalAuditRepository.class);
        tasks = repositories.getRepository(IngestionTaskRepository.class);
        executions = repositories.getRepository(IngestionExecutionRepository.class);
        jdbc.execute("create table source_orders(seq bigint primary key, department text not null)");
        jdbc.execute("create table target_orders(seq bigint primary key)");
        jdbc.execute("create table other_orders(seq bigint primary key, department text not null)");
        var sources = mock(IngestionSourceResolver.class);
        metadata = mock(JdbcMetadataService.class);
        var info = new JdbcMetadataService.JdbcConnectionInfo(url + "?currentSchema=" + schema, user, password,
            "org.postgresql.Driver", null, Map.of());
        when(sources.resolveJdbcInfo(any())).thenReturn(info);
        when(metadata.openConnection(info)).thenAnswer(call -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return dataSource.getConnection();
        });
        service = new IncrementalSyncService(states, audits, sources, metadata, json);
    }

    @BeforeEach
    void seed() {
        jdbc.execute("truncate ingestion_incremental_audit, ingestion_incremental_state, ingestion_execution, ingestion_task cascade");
        jdbc.execute("truncate source_orders, other_orders, target_orders");
        clearInvocations(metadata);
        task = new IngestionTask();
        task.setName("bounded-source"); task.setStatus("active"); task.setSourceType("postgresql");
        task.setDestinationType("postgresqlwriter"); task.setSyncMode("incremental");
        task.setSourceDataSourceId(UUID.randomUUID());
        task.setSourceConfig(json.createObjectNode().put("table", "source_orders").put("where", "department='A'"));
        task.setSyncConfig(json.createObjectNode().put("incrementalColumn", "seq").put("incrementalType", "number"));
        task = transactions.execute(status -> tasks.saveAndFlush(task));
        var checkpoint = new IngestionIncrementalState();
        checkpoint.setTaskId(task.getId()); checkpoint.setSourceTable("source_orders"); checkpoint.setLastSuccessWatermark("10");
        transactions.executeWithoutResult(status -> states.saveAndFlush(checkpoint));
        execution = newExecution();
        jdbc.update("insert into source_orders values (15,'A'),(20,'A'),(100,'B')");
        jdbc.update("insert into other_orders values(21,'A'),(22,'A')");
    }

    IngestionExecution newExecution() {
        var value = new IngestionExecution();
        value.setTask(task); value.setStatus("preparing"); value.setExecutionId("run-" + UUID.randomUUID());
        return transactions.execute(status -> executions.saveAndFlush(value));
    }

    void freezeAndReload() throws Exception {
        service.prepareReadSnapshot(task, null, execution);
        execution = transactions.execute(status -> executions.saveAndFlush(execution));
        execution = executions.findById(execution.getId()).orElseThrow();
    }

    void readToTarget() {
        var overrides = (Map<?, ?>) service.buildReaderRuntimeOverrides(task, null, execution).get("_perTableWhere");
        jdbc.update("insert into target_orders select seq from source_orders where " + overrides.get("source_orders"));
    }

    void settle() {
        execution.setStatus("success");
        transactions.executeWithoutResult(status -> service.updateCheckpointOnSuccess(task, execution));
    }

    String checkpoint() {
        return states.findByTaskIdAndSourceTableIgnoreCase(task.getId(), "source_orders").orElseThrow().getLastSuccessWatermark();
    }

    @Test
    void rowsArrivingAfterTheReadAreFetchedByTheNextExecution() throws Exception {
        var config = (com.fasterxml.jackson.databind.node.ObjectNode) task.getSyncConfig();
        config.putObject("incrementalPolicy").put("strategy", "append_only").put("sourceContractConfirmed", true);
        freezeAndReload();
        readToTarget();
        jdbc.update("insert into source_orders values (30,'A')");
        settle();
        assertThat(checkpoint()).isEqualTo("20");
        assertThat(jdbc.queryForList("select seq from target_orders order by seq", Long.class)).containsExactly(15L, 20L);
        execution = newExecution();
        freezeAndReload();
        assertThat(execution.getIncrementalReadSnapshot().path("tables").get(0).path("where").asText()).contains("seq > 20");
        readToTarget();
        settle();
        assertThat(checkpoint()).isEqualTo("30");
        assertThat(jdbc.queryForList("select seq from target_orders order by seq", Long.class)).containsExactly(15L, 20L, 30L);
        verify(metadata, times(2)).openConnection(any());
    }

    @Test
    void anEmptyFrozenReadCannotPickUpRowsInsertedBeforeReaderStart() throws Exception {
        jdbc.execute("truncate source_orders");
        freezeAndReload();
        jdbc.update("insert into source_orders values (20,'A')");
        readToTarget();
        settle();
        assertThat(checkpoint()).isEqualTo("10");
        assertThat(jdbc.queryForObject("select count(*) from target_orders", Long.class)).isZero();
        execution = newExecution();
        freezeAndReload(); readToTarget(); settle();
        assertThat(checkpoint()).isEqualTo("20");
        assertThat(jdbc.queryForList("select seq from target_orders", Long.class)).containsExactly(20L);
    }

    @Test
    void metadataFailureRollsBackCheckpointAndCanRecoverFromThePersistedRange() throws Exception {
        var config = json.createObjectNode().put("where", "department='A'");
        config.putArray("tables").add("source_orders").add("other_orders");
        task.setSourceConfig(config);
        task = transactions.execute(status -> tasks.saveAndFlush(task));
        freezeAndReload(); readToTarget();
        var overrides = (Map<?, ?>) service.buildReaderRuntimeOverrides(task, null, execution).get("_perTableWhere");
        jdbc.update("insert into target_orders select seq from other_orders where " + overrides.get("other_orders"));
        jdbc.execute("create function reject_incremental_audit() returns trigger language plpgsql as $$begin if NEW.source_table='other_orders' then raise exception 'test_metadata_failure'; end if; return NEW; end$$");
        jdbc.execute("create trigger reject_incremental_audit before insert on ingestion_incremental_audit for each row execute function reject_incremental_audit()");
        try {
            assertThatThrownBy(this::settle).hasStackTraceContaining("test_metadata_failure");
            assertThat(checkpoint()).isEqualTo("10");
            assertThat(jdbc.queryForObject("select count(*) from ingestion_incremental_audit", Long.class)).isZero();
            assertThat(jdbc.queryForList("select seq from target_orders order by seq", Long.class)).containsExactly(15L, 20L, 21L, 22L);
        } finally {
            jdbc.execute("drop trigger reject_incremental_audit on ingestion_incremental_audit");
            jdbc.execute("drop function reject_incremental_audit()");
        }
        execution = executions.findById(execution.getId()).orElseThrow();
        settle();
        assertThat(checkpoint()).isEqualTo("20");
        assertThat(jdbc.queryForObject("select count(*) from ingestion_incremental_audit", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForList("select seq from target_orders order by seq", Long.class)).containsExactly(15L, 20L, 21L, 22L);
        assertThat(states.findByTaskIdAndSourceTableIgnoreCase(task.getId(), "other_orders").orElseThrow().getLastSuccessWatermark()).isEqualTo("22");
        verify(metadata, times(2)).openConnection(any());
    }

    @Test
    void checkpointUpdateLocksTheRowUntilItsMetadataTransactionCompletes() throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        var owner = executor.submit(() -> transactions.executeWithoutResult(status -> {
            states.findForCheckpointUpdate(task.getId(), "source_orders").orElseThrow();
            locked.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("lock owner timeout");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }));
        try {
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                entityManager.createNativeQuery("set local lock_timeout='200ms'").executeUpdate();
                states.findForCheckpointUpdate(task.getId(), "source_orders").orElseThrow();
            })).hasStackTraceContaining("lock timeout");
        } finally {
            release.countDown(); owner.get(5, TimeUnit.SECONDS); executor.shutdownNow();
        }
    }

    @Test
    void retryReconciliationSkipsPreparationButKeepsDispatchedAndApiFailures() {
        execution.setStatus("failed");
        execution.setFailureCategory(ExecutionFailureClassifier.CATEGORY_CONNECTION);
        transactions.executeWithoutResult(status -> executions.saveAndFlush(execution));
        var dispatched = newExecution();
        dispatched.setStatus("failed");
        dispatched.setFailureCategory(ExecutionFailureClassifier.CATEGORY_CONNECTION);
        dispatched.setAirflowDagId("qa-dispatched");
        var apiTask = new IngestionTask();
        apiTask.setName("qa-api"); apiTask.setStatus("active"); apiTask.setSourceType("httpreader");
        apiTask.setDestinationType("postgresqlwriter"); apiTask.setSyncMode("full_refresh");
        transactions.executeWithoutResult(status -> tasks.saveAndFlush(apiTask));
        var apiFailure = new IngestionExecution();
        apiFailure.setTask(apiTask); apiFailure.setStatus("failed"); apiFailure.setExecutionId("qa-api-run");
        apiFailure.setFailureCategory(ExecutionFailureClassifier.CATEGORY_CONNECTION);
        apiFailure.setRuntimeControlSnapshot(json.createObjectNode().put("apiReplayKey", "read-only"));
        var rebuildTargets = json.createArrayNode();
        rebuildTargets.addObject().putObject(ManagedFileTargetBinding.KEY)
            .put("schemaVersion", 1).put("mode", ManagedFileTargetBinding.RECREATE_MODE);
        var rebuildTask = new IngestionTask();
        rebuildTask.setName("qa-file-rebuild");
        rebuildTask.setStatus("active");
        rebuildTask.setSourceType("txtfilereader");
        rebuildTask.setDestinationType("postgresqlwriter");
        rebuildTask.setSyncMode("full_refresh");
        transactions.executeWithoutResult(status -> {
            executions.saveAndFlush(dispatched);
            executions.saveAndFlush(apiFailure);
            tasks.saveAndFlush(rebuildTask);
            for (int index = 0; index < 100; index++) {
                var rebuild = new IngestionExecution();
                rebuild.setTask(rebuildTask);
                rebuild.setStatus("failed");
                rebuild.setExecutionId("qa-file-rebuild-" + index);
                rebuild.setAirflowDagId("qa-file-rebuild");
                rebuild.setFailureCategory(ExecutionFailureClassifier.CATEGORY_CONNECTION);
                rebuild.setTargetTables(rebuildTargets);
                rebuild.setCreatedAt(execution.getCreatedAt().minusSeconds(1));
                executions.save(rebuild);
                var legacy = new IngestionExecution();
                legacy.setTask(apiTask);
                legacy.setStatus("failed");
                legacy.setFailureCategory(ExecutionFailureClassifier.CATEGORY_CONNECTION);
                legacy.setCreatedAt(execution.getCreatedAt().minusSeconds(1));
                executions.save(legacy);
            }
        });
        var properties = new com.yuzhi.dts.ingestion.config.IngestionProperties();
        properties.getAutoRetry().setEnabled(true);
        var commands = mock(com.yuzhi.dts.ingestion.service.IngestionTaskService.class);
        var retries = new IngestionRetryService(executions, commands, properties, entityManager,
            new com.yuzhi.dts.ingestion.service.IngestionRequiresNewExecutor());

        transactions.executeWithoutResult(status -> retries.processRetryQueue());

        assertThat(executions.findById(execution.getId()).orElseThrow().getNextRetryAt()).isNull();
        assertThat(executions.findById(dispatched.getId()).orElseThrow().getNextRetryAt()).isAfter(java.time.Instant.now());
        assertThat(executions.findById(apiFailure.getId()).orElseThrow().getNextRetryAt()).isAfter(java.time.Instant.now());
        verifyNoInteractions(commands);
    }

    @Test
    void boundedReplayUpsertsLateCommitsAtTheSameWatermarkAndKeepsTheFrozenUpperBound() throws Exception {
        jdbc.execute("create table replay_source(id bigint primary key, amount numeric(18,2), updated_at timestamptz)");
        jdbc.execute("create table replay_target(id bigint primary key, amount numeric(18,2), updated_at timestamptz)");
        jdbc.execute("insert into replay_source values(1,10,'2026-10-01T00:00:00Z'),(2,20,'2026-10-01T00:00:00Z')");
        jdbc.execute("insert into replay_target select * from replay_source");
        task.setSourceConfig(json.createObjectNode().put("table", "replay_source"));
        var config = json.createObjectNode().put("incrementalColumn", "updated_at")
            .put("incrementalType", "timestamptz").put("sourceTimeZone", "UTC")
            .put("initialWatermark", "2026-09-30T23:59:59Z");
        config.putObject("incrementalPolicy").put("strategy", "bounded_replay")
            .put("sourceContractConfirmed", true).put("lookbackSeconds", 7200).putArray("keyColumns").add("id");
        task.setSyncConfig(config);
        transactions.executeWithoutResult(status -> tasks.saveAndFlush(task));

        try (var late = dataSource.getConnection(); var statement = late.createStatement()) {
            late.setAutoCommit(false);
            statement.executeUpdate("insert into replay_source values(3,5,'2026-10-01T01:00:00Z')");
            jdbc.execute("insert into replay_source values(4,7,'2026-10-01T01:00:00Z')");
            freezeAndReload();
            upsertFrozenReplay();
            settle();
            assertThat(jdbc.queryForList("select id from replay_target order by id", Long.class)).containsExactly(1L, 2L, 4L);
            assertThat(jdbc.queryForObject("select sum(amount) from replay_target", java.math.BigDecimal.class))
                .isEqualByComparingTo("37");

            late.commit();
            execution = newExecution();
            freezeAndReload();
            upsertFrozenReplay();
            settle();
            assertThat(jdbc.queryForList("select id from replay_target order by id", Long.class)).containsExactly(1L, 2L, 3L, 4L);
            assertThat(jdbc.queryForObject("select sum(amount) from replay_target", java.math.BigDecimal.class))
                .isEqualByComparingTo("42");

            execution = newExecution();
            freezeAndReload();
            jdbc.execute("insert into replay_source values(5,5,'2026-10-01T02:00:00Z')");
            upsertFrozenReplay();
            settle();
            assertThat(jdbc.queryForObject("select count(*) from replay_target", Integer.class)).isEqualTo(4);
            assertThat(jdbc.queryForObject("select sum(amount) from replay_target", java.math.BigDecimal.class))
                .isEqualByComparingTo("42");

            execution = newExecution();
            freezeAndReload();
            upsertFrozenReplay();
            settle();
            assertThat(jdbc.queryForObject("select count(*) from replay_target", Integer.class)).isEqualTo(5);
            assertThat(jdbc.queryForObject("select sum(amount) from replay_target", java.math.BigDecimal.class))
                .isEqualByComparingTo("47");
        }
    }

    @SuppressWarnings("unchecked")
    private void upsertFrozenReplay() {
        var overrides = service.buildReaderRuntimeOverrides(task, null, execution);
        assertThat(overrides.get("_incrementalWriteKeys")).isEqualTo(List.of("id"));
        Map<String, Object> parameters = new HashMap<>(Map.of("column", List.of("id", "amount", "updated_at")));
        var job = Map.<String, Object>of("job", Map.of("content", List.of(Map.of(
            "writer", Map.of("name", "postgresqlwriter", "parameter", parameters)))));
        IncrementalReplayPolicy.configure(job, overrides.get("_incrementalWriteKeys"), true);
        assertThat(parameters.get("writeMode")).isEqualTo("update(id)");
        String where = ((Map<String, String>) overrides.get("_perTableWhere")).get("replay_source");
        jdbc.update("insert into replay_target select * from replay_source where " + where
            + " on conflict(id) do update set amount=excluded.amount, updated_at=excluded.updated_at");
    }

    @Test
    void nullableSnapshotMigrationPreservesHistoricalExecutionsAndCanRollBack() throws Exception {
        String migrationSchema = "qa_incremental_migration_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("create schema " + migrationSchema);
        var migrationSource = new DriverManagerDataSource(url + "?currentSchema=" + migrationSchema, user, password);
        var migrationJdbc = new JdbcTemplate(migrationSource);
        migrationJdbc.execute("create table ingestion_execution(id bigint primary key,status text)");
        migrationJdbc.execute("insert into ingestion_execution values(1,'success')");
        try (var connection = migrationSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDefaultSchemaName(migrationSchema);
            database.setLiquibaseSchemaName(migrationSchema);
            try (var migration = new Liquibase("config/liquibase/changelog/20261115_01_ingestion_incremental_read_snapshot.xml",
                new ClassLoaderResourceAccessor(), database)) {
                migration.update(new Contexts(), new LabelExpression());
                migration.update(new Contexts(), new LabelExpression());
                assertThat(migrationJdbc.queryForMap("select status,incremental_read_snapshot from ingestion_execution where id=1"))
                    .containsEntry("status", "success").containsEntry("incremental_read_snapshot", null);
                migration.rollback(1, "");
                assertThat(migrationJdbc.queryForObject("select status from ingestion_execution where id=1", String.class)).isEqualTo("success");
            }
        } finally {
            jdbc.execute("drop schema " + migrationSchema + " cascade");
        }
    }

    @AfterAll
    void closeFixture() {
        if (factoryBean != null && factoryBean.getObject() != null) factoryBean.destroy();
        if (schema != null) new JdbcTemplate(new DriverManagerDataSource(url, user, password)).execute("drop schema " + schema + " cascade");
    }
}
