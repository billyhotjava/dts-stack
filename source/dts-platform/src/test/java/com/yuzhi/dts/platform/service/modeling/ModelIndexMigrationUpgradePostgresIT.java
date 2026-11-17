package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;

import java.sql.DriverManager;
import java.util.UUID;
import liquibase.*;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** Executes the original migrations first; no checksum rewriting or clearCheckSums. */
@EnabledIfEnvironmentVariable(named = "DTS_F3_PG_URL", matches = ".+")
class ModelIndexMigrationUpgradePostgresIT {
    @Test void anOriginallyMigratedDatabaseUpgradesWithoutReexecutingOrInvalidatingItsSixIndexChanges() throws Exception {
        String url = System.getenv("DTS_F3_PG_URL");
        assertThat(url).contains("/f3_");
        String schema = "f3_index_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, System.getenv("DTS_F3_PG_USER"), System.getenv("DTS_F3_PG_PASSWORD"));
             var statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
            try {
                connection.setSchema(schema);
                new ResourceDatabasePopulator(new ClassPathResource("fixtures/f3-closeout/migration-baseline.sql")).populate(connection);
                migrate(schema, "fixtures/f3-index-upgrade/original.xml");
                var recorded = new java.util.LinkedHashMap<String, String>();
                try (var rows = statement.executeQuery("select id,md5sum from databasechangelog where id like '%index'")) {
                    while (rows.next()) recorded.put(rows.getString(1), rows.getString(2));
                }
                assertThat(recorded).hasSize(6);
                migrate(schema, "fixtures/f3-closeout/migrations.xml");
                migrate(schema, "fixtures/f3-closeout/migrations.xml");
                try (var rows = statement.executeQuery("select id,md5sum from databasechangelog where id like '%index'")) {
                    var after = new java.util.LinkedHashMap<String, String>();
                    while (rows.next()) after.put(rows.getString(1), rows.getString(2));
                    assertThat(after).isEqualTo(recorded);
                }
                try (var rows = statement.executeQuery("select count(*) from databasechangelog where id like '%model_index_recovery'")) {
                    assertThat(rows.next()).isTrue(); assertThat(rows.getInt(1)).isEqualTo(6);
                }
                for (boolean recordedOriginal : new boolean[]{true, false}) {
                    statement.execute("update pg_catalog.pg_index set indisvalid=false where indexrelid in (select c.oid from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace where n.nspname='" + schema + "' and c.relname in ('uk_model_run_output_claim','idx_model_stop_recovery_pending','idx_model_fact_observation','idx_model_fact_run','idx_model_fact_binding','idx_model_structure_confirmation'))");
                    if (!recordedOriginal) statement.execute("delete from databasechangelog where id like '%index'");
                    migrate(schema, "fixtures/f3-closeout/migrations.xml");
                    try (var rows = statement.executeQuery("select count(*) from pg_catalog.pg_index i join pg_catalog.pg_class c on c.oid=i.indexrelid join pg_catalog.pg_namespace n on n.oid=c.relnamespace where n.nspname='" + schema + "' and i.indisvalid and c.relname in ('uk_model_run_output_claim','idx_model_stop_recovery_pending','idx_model_fact_observation','idx_model_fact_run','idx_model_fact_binding','idx_model_structure_confirmation')")) {
                        assertThat(rows.next()).isTrue(); assertThat(rows.getInt(1)).isEqualTo(6);
                    }
                }
            } finally { statement.execute("drop schema if exists " + schema + " cascade"); }
        }
    }

    private void migrate(String schema, String file) throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"), System.getenv("DTS_F3_PG_USER"), System.getenv("DTS_F3_PG_PASSWORD"))) {
            connection.setSchema(schema);
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDefaultSchemaName(schema); database.setLiquibaseSchemaName(schema);
            try (var migrations = new Liquibase(file, new ClassLoaderResourceAccessor(), database)) {
                migrations.update(new Contexts(), new LabelExpression());
            }
        }
    }
}
