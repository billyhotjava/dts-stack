package com.yuzhi.dts.ingestion.repository;

import static org.assertj.core.api.Assertions.*;

import java.sql.DriverManager;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class IngestionResourceAdmissionMigrationPostgresIT {
    @Container private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("f2_admission_migration_test").withUsername("f2_test").withPassword("f2_test");
    private static final String CHANGELOG = "config/liquibase/changelog/20261116_12_ingestion_resource_admission.xml";
    private JdbcTemplate jdbc;

    @BeforeEach void resetSchema() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("DROP SCHEMA public CASCADE");
        jdbc.execute("CREATE SCHEMA public");
        jdbc.execute("CREATE TABLE ingestion_execution(id bigint primary key, task_id bigint, created_at timestamptz, status text)");
        jdbc.execute("CREATE TABLE ingestion_task_revision(id bigint primary key)");
        jdbc.execute("INSERT INTO ingestion_execution VALUES (1,7,now(),'success'),(2,7,now(),'preparing')");
    }

    @Test void upgradeOriginUniquenessRollbackAndReapplyKeepHistoricalExecutions() throws Exception {
        migrate(false);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid "
            + "WHERE c.relname IN ('idx_ingestion_resource_admission','ux_ingestion_submission_origin','idx_ingestion_artifact_retention') "
            + "AND i.indisvalid", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_execution WHERE admission_snapshot IS NULL "
            + "AND runtime_artifacts IS NULL AND file_source_snapshot IS NULL", Long.class)).isEqualTo(2);
        jdbc.update("UPDATE ingestion_execution SET submission_dag_id='parent-dag',submission_run_id='parent-run' WHERE id=1");
        assertThatThrownBy(() -> jdbc.update("UPDATE ingestion_execution SET submission_dag_id='parent-dag',submission_run_id='parent-run' WHERE id=2"))
            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        migrate(true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_execution", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema='public' "
            + "AND table_name='ingestion_execution' AND column_name IN ('admission_snapshot','runtime_artifacts','file_source_snapshot','submission_dag_id','submission_run_id','artifacts_cleaned_at')",
            Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE schemaname='public' AND indexname IN "
            + "('idx_ingestion_resource_admission','ux_ingestion_submission_origin','idx_ingestion_artifact_retention')", Long.class)).isZero();
        migrate(false);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_execution", Long.class)).isEqualTo(2);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "idx_ingestion_resource_admission", "ux_ingestion_submission_origin", "idx_ingestion_artifact_retention"
    })
    void anInterruptedIndexBuildCanBeRepairedAndRetried(String index) throws Exception {
        migrate(false);
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                liquibase.rollback(3, new Contexts(), new LabelExpression());
            }
        }
        // A failed concurrent build leaves a real invalid index on the managed table.
        assertThatThrownBy(() -> jdbc.execute("CREATE UNIQUE INDEX CONCURRENTLY " + index + " ON ingestion_execution(task_id)"))
            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(jdbc.queryForObject("SELECT indisvalid FROM pg_index WHERE indexrelid=to_regclass(?)", Boolean.class, index)).isFalse();

        migrate(false);

        assertThat(jdbc.queryForObject("SELECT indisvalid FROM pg_index WHERE indexrelid=to_regclass(?)", Boolean.class, index)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_execution", Long.class)).isEqualTo(2);
    }
    private void migrate(boolean rollback) throws Exception {
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                if (rollback) liquibase.rollback(4, new Contexts(), new LabelExpression());
                else liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }
}
