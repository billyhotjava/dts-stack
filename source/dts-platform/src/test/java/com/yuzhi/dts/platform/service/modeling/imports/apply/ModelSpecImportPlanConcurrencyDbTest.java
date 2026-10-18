package com.yuzhi.dts.platform.service.modeling.imports.apply;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.BeginCommand;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.ModelSpecImportApplyException;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs against an explicit disposable database, with production changelogs and real independent transactions. */
@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelSpecImportPlanConcurrencyDbTest {
    private static final List<String> CHANGELOGS = List.of(
        "config/liquibase/changelog/20260725_04_model_spec_import_apply.xml",
        "config/liquibase/changelog/20260725_05_model_spec_import_apply_lease.xml",
        "config/liquibase/changelog/20260802_01_model_spec_import_apply_status_canonical.xml",
        "config/liquibase/changelog/20260802_04_model_spec_import_reconciliation_undo.xml",
        "config/liquibase/changelog/20261018_05_model_import_preview_job.xml"
    );
    private static final Pattern OWNED_SCHEMA = Pattern.compile("^s106_apply_[0-9a-f]{32}$");
    private String schema;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private ModelSpecImportApplyRepository repository;

    @BeforeEach
    void setUpSchema() throws Exception {
        schema = "s106_apply_" + UUID.randomUUID().toString().replace("-", "");
        requireOwnedSchema();
        try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
            statement.execute("set search_path to " + schema);
            statement.execute("create table modeling_model_spec_import_run (id uuid primary key)");
            statement.execute("create table modeling_model_spec_revision (id uuid primary key)");
            statement.execute("create table modeling_model_implementation_revision (id uuid primary key)");
            statement.execute(
                """
                create table modeling_model_implementation (
                    id uuid primary key,
                    tenant_id varchar(128) not null,
                    model_spec_id uuid not null,
                    plan_id uuid not null,
                    project_key varchar(128) not null,
                    dbt_unique_id varchar(512) not null
                )
                """
            );
            statement.execute(
                """
                create table modeling_dbt_artifact (
                    id uuid primary key,
                    model_spec_id uuid not null,
                    revision int not null,
                    implementation_revision int not null,
                    project_key varchar(128) not null,
                    dbt_unique_id varchar(512) not null,
                    node_kind varchar(64) not null,
                    artifact_type varchar(64) not null,
                    ownership varchar(32) not null
                )
                """
            );
            statement.execute(
                """
                create unique index uk_modeling_dbt_artifact_dbt_slot
                    on modeling_dbt_artifact (
                        model_spec_id, revision, implementation_revision, node_kind, artifact_type
                    )
                 where ownership = 'DBT_MANAGED'
                """
            );
        }
        applyChangelog();

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            schemaJdbcUrl(),
            System.getProperty("jobs.db.user", "postgres"),
            System.getProperty("jobs.db.password", "")
        );
        jdbc = new JdbcTemplate(dataSource);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        ObjectMapper objectMapper = new ObjectMapper();
        repository = new ModelSpecImportApplyRepository(jdbc, objectMapper);
    }

    @AfterEach
    void dropSchema() throws Exception {
        if (schema == null) {
            return;
        }
        requireOwnedSchema();
        try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("drop schema " + schema + " cascade");
        }
    }

    @Test
    void concurrentRunsOfOnePlanRegisterOnlyOneLiveAttempt() throws Exception {
        UUID plan = UUID.randomUUID();
        BeginCommand first = command(plan);
        BeginCommand second = command(plan);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var left = pool.submit(() -> beginAfterBarrier(first, ready, start));
            var right = pool.submit(() -> beginAfterBarrier(second, ready, start));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(left.get(30, TimeUnit.SECONDS), right.get(30, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("STARTED", "MODEL_IMPORT_APPLY_PLAN_BUSY");
        }
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec_import_apply_attempt where plan_id = ? and status = 'RUNNING'", Integer.class, plan))
            .isEqualTo(1);
    }

    @Test
    void sameKeyReplaysItsOwnerAndDifferentPlansRemainIndependent() {
        BeginCommand first = command(UUID.randomUUID());
        assertThat(transactions.execute(status -> repository.begin(first)).disposition().name()).isEqualTo("STARTED");
        assertThat(transactions.execute(status -> repository.begin(first)).disposition().name()).isEqualTo("RUNNING");
        BeginCommand otherPlan = command(UUID.randomUUID());
        assertThat(transactions.execute(status -> repository.begin(otherPlan)).disposition().name()).isEqualTo("STARTED");
    }

    private String beginAfterBarrier(BeginCommand command, CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start barrier timed out");
        try {
            return transactions.execute(status -> repository.begin(command)).disposition().name();
        } catch (ModelSpecImportApplyException failure) {
            return failure.code();
        }
    }

    private BeginCommand command(UUID plan) {
        UUID run = UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec_import_run (id) values (?)", run);
        return new BeginCommand(UUID.randomUUID(), run, plan, null, "default", "preview-hash",
            List.of("model.project.fact"), List.of("model.project.fact"), UUID.randomUUID().toString(),
            "request-hash", "actor", Instant.now());
    }

    private void applyChangelog() throws Exception {
        try (
            Connection connection = connectionInSchema();
            ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor()
        ) {
            Database database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try {
                database.setDefaultSchemaName(schema);
                database.setLiquibaseSchemaName(schema);
                for (String changelog : CHANGELOGS) {
                    Liquibase liquibase = new Liquibase(changelog, resources, database);
                    liquibase.setChangeLogParameter("uuidType", "uuid");
                    liquibase.update(new Contexts(), new LabelExpression());
                }
            } finally {
                if (!database.getConnection().isClosed()) {
                    database.close();
                }
            }
        }
    }

    private Connection connectionInSchema() throws Exception {
        Connection connection = openConnection();
        connection.setSchema(schema);
        return connection;
    }

    private Connection openConnection() throws Exception {
        return java.sql.DriverManager.getConnection(
            System.getProperty("jobs.db.url"),
            System.getProperty("jobs.db.user", "postgres"),
            System.getProperty("jobs.db.password", "")
        );
    }

    private String schemaJdbcUrl() {
        String separator = System.getProperty("jobs.db.url").contains("?") ? "&" : "?";
        return System.getProperty("jobs.db.url") + separator + "currentSchema=" + schema;
    }

    private void requireOwnedSchema() {
        if (schema == null || !OWNED_SCHEMA.matcher(schema).matches()) {
            throw new IllegalStateException("Refusing to operate on an unowned integration-test schema");
        }
    }
}
