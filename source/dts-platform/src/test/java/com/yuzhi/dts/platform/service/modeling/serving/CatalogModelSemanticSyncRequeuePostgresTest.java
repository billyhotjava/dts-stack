package com.yuzhi.dts.platform.service.modeling.serving;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.CatalogModelServingProjectionRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Map;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Runs the startup re-queue against the production changelogs, not a hand-written schema. */
@Testcontainers
class CatalogModelSemanticSyncRequeuePostgresTest {

    private static final String[] CHANGELOGS = {
        "config/liquibase/changelog/20260802_03_catalog_model_serving_projection.xml",
        "config/liquibase/changelog/20260802_05_catalog_model_serving_asset_key_constraint.xml",
        "config/liquibase/changelog/20260910_02_indicator_analysis_expand.xml",
    };
    private static final String TENANT = "tenant-a";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("semantic_sync_requeue_test")
        .withUsername("semantic_sync")
        .withPassword("semantic_sync");

    private JdbcTemplate jdbc;
    private CatalogModelServingProjectionRepository repository;

    @BeforeEach
    void resetDatabase() throws Exception {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("drop schema public cascade");
        jdbc.execute("create schema public");
        // Only the tables the changelogs reference or require; the tables under test come from the changelogs.
        jdbc.execute("create table modeling_model_spec (tenant_id varchar(128), id uuid, primary key (tenant_id, id))");
        jdbc.execute("create table modeling_model_release_candidate (id uuid primary key)");
        jdbc.execute("create table modeling_materialization_dispatch (id uuid primary key)");
        jdbc.execute("create table modeling_physical_relation_observation (id uuid primary key)");
        jdbc.execute("create table gov_indicator_definition (id uuid primary key, metric_type varchar(32), category varchar(32))");
        jdbc.execute("create table gov_indicator_run (id uuid primary key)");
        jdbc.execute("create table gov_indicator_version (indicator_id uuid, version varchar(32), status varchar(32))");
        // Closing a Liquibase instance closes its connection, so each changelog gets its own.
        for (String changelog : CHANGELOGS) {
            try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
                var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
                try (Liquibase liquibase = new Liquibase(changelog, new ClassLoaderResourceAccessor(), database)) {
                    liquibase.setChangeLogParameter("uuidType", "uuid");
                    liquibase.setChangeLogParameter("datetimeType", "datetime");
                    liquibase.update(new Contexts(), new LabelExpression());
                }
            }
        }
        repository = new CatalogModelServingProjectionRepository(jdbc, new ObjectMapper().findAndRegisterModules());
    }

    @Test
    void requeuesOnlyConfigurationFailuresThatCanStillBeServed() {
        UUID notConfigured = model("SYNC_FAILED", "ANALYTICS_SEMANTIC_PUBLISH_NOT_CONFIGURED", true);
        UUID unauthorized = model("SYNC_FAILED", "ANALYTICS_SEMANTIC_PUBLISH_HTTP_401", true);
        UUID modelDefect = model("SYNC_FAILED", "CATALOG_MODEL_SEMANTIC_ASSET_IDENTITY_MISMATCH", true);
        UUID notServing = model("SYNC_FAILED", "ANALYTICS_SEMANTIC_PUBLISH_NOT_CONFIGURED", false);
        UUID synced = model("SYNCED", null, true);
        UUID indicatorNotConfigured = indicator("ANALYTICS_SEMANTIC_PUBLISH_NOT_CONFIGURED");
        UUID indicatorDefect = indicator("CATALOG_MODEL_SEMANTIC_METRIC_FIELD_NOT_FOUND");

        int requeued = repository.requeueFailedSync(CatalogModelSemanticSyncService.CONFIGURATION_ERROR_CODES);

        assertThat(requeued).isEqualTo(3);
        assertThat(modelRow(notConfigured))
            .containsEntry("sync_status", "SYNC_PENDING")
            .containsEntry("sync_attempts", 0)
            .containsEntry("last_sync_error", null)
            .containsEntry("version", 8L);
        assertThat(modelRow(unauthorized)).containsEntry("sync_status", "SYNC_PENDING");
        assertThat(modelRow(modelDefect)).containsEntry("sync_status", "SYNC_FAILED").containsEntry("version", 7L);
        assertThat(modelRow(notServing)).containsEntry("sync_status", "SYNC_FAILED");
        assertThat(modelRow(synced)).containsEntry("sync_status", "SYNCED");
        Map<String, Object> indicator = jdbc.queryForMap(
            "select sync_status, sync_attempts, next_sync_at from modeling_catalog_indicator_serving_projection where indicator_id = ?",
            indicatorNotConfigured
        );
        assertThat(indicator).containsEntry("sync_status", "SYNC_PENDING").containsEntry("sync_attempts", 0);
        assertThat(indicator.get("next_sync_at")).isNotNull();
        assertThat(jdbc.queryForObject(
            "select sync_status from modeling_catalog_indicator_serving_projection where indicator_id = ?",
            String.class,
            indicatorDefect
        )).isEqualTo("SYNC_FAILED");
    }

    private UUID model(String status, String error, boolean serving) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec (tenant_id, id) values (?, ?)", TENANT, id);
        jdbc.update(
            """
            insert into modeling_catalog_model_serving_projection (
                tenant_id, model_spec_id, catalog_asset_type, catalog_asset_key, latest_published_ref, serving_ref,
                version, sync_status, sync_attempts, last_sync_error, next_sync_at, created_at, updated_at
            ) values (?, ?, 'SEMANTIC_MODEL', ?, '{}'::jsonb, ?::jsonb, 7, ?, 1, ?, null, now(), now())
            """,
            TENANT, id, "semantic-model:" + id, serving ? "{}" : null, status, error
        );
        return id;
    }

    private UUID indicator(String error) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into gov_indicator_definition (id) values (?)", id);
        jdbc.update(
            """
            insert into modeling_catalog_indicator_serving_projection (
                tenant_id, indicator_id, indicator_version, sync_status, sync_attempts, last_sync_error, next_sync_at
            ) values ('default', ?, 'v1', 'SYNC_FAILED', 1, ?, null)
            """,
            id, error
        );
        return id;
    }

    private Map<String, Object> modelRow(UUID id) {
        return jdbc.queryForMap(
            "select sync_status, sync_attempts, last_sync_error, version from modeling_catalog_model_serving_projection where model_spec_id = ?",
            id
        );
    }
}
