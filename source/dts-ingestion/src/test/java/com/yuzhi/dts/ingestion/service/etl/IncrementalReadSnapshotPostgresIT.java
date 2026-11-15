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
        freezeAndReload();
        readToTarget();
        jdbc.update("insert into source_orders values (30,'A')");
        settle();
        assertThat(checkpoint()).isEqualTo("20");
        assertThat(jdbc.queryForList("select seq from target_orders order by seq", Long.class)).containsExactly(15L, 20L);
        execution = newExecution();
        freezeAndReload();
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
