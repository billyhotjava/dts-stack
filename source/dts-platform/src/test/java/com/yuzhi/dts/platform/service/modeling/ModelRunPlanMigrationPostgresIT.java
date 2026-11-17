package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** Real Liquibase, including nontransactional concurrent indexes; this is not a full product-schema upgrade. */
@EnabledIfEnvironmentVariable(named="DTS_F3_PG_URL",matches=".+")
class ModelRunPlanMigrationPostgresIT {
    private final String schema="f3_migration_"+UUID.randomUUID().toString().replace("-","");

    private Connection open() throws SQLException {
        assertThat(System.getenv("DTS_F3_PG_URL")).contains("/f3_");
        return DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"),System.getenv("DTS_F3_PG_USER"),System.getenv("DTS_F3_PG_PASSWORD"));
    }
    @BeforeEach void baseline() throws Exception {
        try(var connection=open();var statement=connection.createStatement()) {
            statement.execute("create schema "+schema);connection.setSchema(schema);
            new ResourceDatabasePopulator(new ClassPathResource("fixtures/f3-closeout/migration-baseline.sql")).populate(connection);
            statement.execute("insert into modeling_physical_relation_observation(id,relation_exists) values ('00000000-0000-0000-0000-000000000001',true)");
        }
    }
    @AfterEach void cleanup() throws Exception {
        try(var connection=open();var statement=connection.createStatement()) { statement.execute("drop schema if exists "+schema+" cascade"); }
    }
    private void migrate() throws Exception {
        try(var connection=open()) {
            connection.setSchema(schema);
            var database=DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDefaultSchemaName(schema);database.setLiquibaseSchemaName(schema);
            try(var migrations=new Liquibase("fixtures/f3-closeout/migrations.xml",new ClassLoaderResourceAccessor(),database)) {
                migrations.update(new Contexts(),new LabelExpression());
            }
        }
    }
    @Test void additiveMigrationsAreRepeatableAndInstallValidIndexesWithoutGuessingHistoricalIdentity() throws Exception {
        migrate();migrate();
        try(var connection=open()) {
            connection.setSchema(schema);
            try(var statement=connection.createStatement();var rows=statement.executeQuery("select data_source_id,object_id from modeling_physical_relation_observation")) {
                assertThat(rows.next()).isTrue();assertThat(rows.getObject(1)).isNull();assertThat(rows.getObject(2)).isNull();
            }
            try(var statement=connection.createStatement();var rows=statement.executeQuery("select count(*) from pg_index i join pg_class c on c.oid=i.indexrelid join pg_namespace n on n.oid=c.relnamespace where n.nspname='"+schema+"' and c.relname in ('uk_model_run_output_claim','idx_model_stop_recovery_pending','idx_model_fact_observation','idx_model_fact_run','idx_model_fact_binding','idx_model_structure_confirmation') and i.indisvalid")) {
                assertThat(rows.next()).isTrue();assertThat(rows.getInt(1)).isEqualTo(6);
            }
            try(var statement=connection.createStatement()) {
                statement.execute("insert into modeling_pipeline_run(id,operational_output_claim_key) values ('00000000-0000-0000-0000-000000000001',repeat('a',64))");
                assertThatThrownBy(()->statement.execute("insert into modeling_pipeline_run(id,operational_output_claim_key) values ('00000000-0000-0000-0000-000000000002',repeat('a',64))"))
                    .isInstanceOf(SQLException.class).extracting("SQLState").isEqualTo("23505");
                assertThatThrownBy(()->statement.execute("update modeling_physical_relation_observation set object_id=42"))
                    .isInstanceOf(SQLException.class).extracting("SQLState").isEqualTo("23514");
            }
        }
    }
    @Test void anActiveOperationalRunBlocksClaimInstallationUntilTheNormalDrainIsComplete() throws Exception {
        try(var connection=open();var statement=connection.createStatement()) {
            connection.setSchema(schema);
            statement.execute("insert into modeling_pipeline_run(id,run_purpose,operational_active_claim_key) values ('00000000-0000-0000-0000-000000000001','OPERATIONAL_RUN','active')");
        }
        assertThatThrownBy(this::migrate).isInstanceOf(LiquibaseException.class);
        try(var connection=open();var statement=connection.createStatement()) {
            connection.setSchema(schema);
            try(var rows=statement.executeQuery("select count(*) from information_schema.columns where table_schema='"+schema+"' and table_name='modeling_pipeline_run' and column_name='operational_output_claim_key'")) {
                assertThat(rows.next()).isTrue();assertThat(rows.getInt(1)).isZero();
            }
            statement.execute("update modeling_pipeline_run set operational_active_claim_key=null");
        }
        migrate();
    }

    @Test void recoversInterruptedInvalidConcurrentIndexesBeforeRecreatingThem() throws Exception {
        migrate();
        try(var connection=open();var statement=connection.createStatement()) {
            connection.setSchema(schema);
            statement.execute("update pg_index set indisvalid=false where indexrelid=(select c.oid from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='"+schema+"' and c.relname='idx_model_fact_run')");
            statement.execute("delete from \""+schema+"\".databasechangelog where id='20261117_03_model_fact_run_index'");
        }
        migrate();
        try(var connection=open();var statement=connection.createStatement();
            var rows=statement.executeQuery("select i.indisvalid from pg_index i join pg_class c on c.oid=i.indexrelid join pg_namespace n on n.oid=c.relnamespace where n.nspname='"+schema+"' and c.relname='idx_model_fact_run'")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getBoolean(1)).isTrue();
        }
    }
}
