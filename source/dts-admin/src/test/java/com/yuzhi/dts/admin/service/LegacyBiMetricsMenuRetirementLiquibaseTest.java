package com.yuzhi.dts.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class LegacyBiMetricsMenuRetirementLiquibaseTest {

    private static final String CHANGELOG =
        "config/liquibase/changelog/20261024_01_retire_legacy_bi_metrics_menu.xml";
    private static final String ACTOR = "20261024-retire-legacy-bi-metrics-menu";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("legacyBiMetricsMenuTest")
        .withUsername("menu_test")
        .withPassword("menu_test");

    private String schema;

    @BeforeEach
    void setUp() throws Exception {
        schema = "legacy_bi_metrics_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
        }
        execute("""
            create table portal_menu (
                id bigint primary key, parent_id bigint references portal_menu(id),
                name varchar(255) not null, metadata text,
                deleted boolean not null default false,
                last_modified_by varchar(100), last_modified_date timestamp
            );
            create table portal_menu_visibility (
                id bigint primary key, menu_id bigint references portal_menu(id), role_code varchar(100)
            );
            insert into portal_menu (id, parent_id, name, metadata, last_modified_by) values
                (1051, null, 'sys.nav.portal.businessIntelligenceApps', '{}', 'seed'),
                (1052, 1051, 'sys.nav.portal.metricsCenter', '{}', 'seed'),
                (1053, 1052, 'sys.nav.portal.metricsWorkbench', '{}', 'seed'),
                (1054, 1052, 'sys.nav.portal.metricsDictionary', '{}', 'seed'),
                (1055, 1052, 'sys.nav.portal.metricsSemantic', '{}', 'seed'),
                (1056, 1052, 'sys.nav.portal.metricsPublish', '{}', 'seed'),
                (1057, 1051, 'sys.nav.portal.bi', '{}', 'seed'),
                (1058, 1057, 'sys.nav.portal.biDashboards', '{}', 'seed'),
                (38, null, 'sys.nav.portal.metricAtomic', '{}', 'seed'),
                (99, null, 'custom.metrics', 'not-json', 'seed');
            insert into portal_menu_visibility values
                (1, 1052, 'ROLE_ADMIN'), (2, 1053, 'ROLE_ANALYST'), (3, 38, 'ROLE_ANALYST');
            """);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (schema == null) return;
        try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("drop schema " + schema + " cascade");
        }
    }

    @Test
    void upgradedDatabaseRetiresFiveLegacyEntriesAndKeepsCanonicalMenusAndBindings() throws Exception {
        runLiquibase(false);
        assertThat(number("select count(*) from portal_menu where deleted")).isEqualTo(5);
        assertThat(number("select count(*) from portal_menu where deleted and last_modified_by = '" + ACTOR + "'"))
            .isEqualTo(5);
        assertThat(number("select count(*) from portal_menu where id in (1051,1057,1058,38,99) and not deleted"))
            .isEqualTo(5);
        assertThat(number("select count(*) from portal_menu_visibility")).isEqualTo(3);
        runLiquibase(false);
        assertThat(number("select count(*) from portal_menu where deleted")).isEqualTo(5);
    }

    @Test
    void customChildKeepsLegacyGroupVisibleWithoutRestoringBuiltinLeaves() throws Exception {
        execute("""
            insert into portal_menu (id,parent_id,name) values (2000,1052,'custom.metrics-report');
            """);
        runLiquibase(false);
        assertThat(number("select count(*) from portal_menu where id in (1052,2000) and not deleted")).isEqualTo(2);
        assertThat(number("select count(*) from portal_menu where deleted")).isEqualTo(4);
    }

    @Test
    void customChildUnderBuiltinLeafKeepsItsAncestorsVisible() throws Exception {
        execute("insert into portal_menu (id,parent_id,name) values (2000,1053,'custom.metrics-report')");
        runLiquibase(false);
        assertThat(number("select count(*) from portal_menu where id in (1052,1053,2000) and not deleted")).isEqualTo(3);
        assertThat(number("select count(*) from portal_menu where deleted")).isEqualTo(3);
    }

    @Test
    void rollbackRestoresOnlyRowsRetiredByThisMigrationAndPreservesBindings() throws Exception {
        execute("""
            update portal_menu set deleted=true, last_modified_by='previous-retirement' where id=1054;
            """);
        runLiquibase(false);
        execute("update portal_menu set last_modified_by='manual-change' where id=1055");
        runLiquibase(true);
        assertThat(number("select count(*) from portal_menu where id in (1052,1053,1056) and not deleted"))
            .isEqualTo(3);
        assertThat(number("select count(*) from portal_menu where id=1054 and deleted and last_modified_by='previous-retirement'"))
            .isEqualTo(1);
        assertThat(number("select count(*) from portal_menu where id=1055 and deleted and last_modified_by='manual-change'"))
            .isEqualTo(1);
        assertThat(number("select count(*) from portal_menu_visibility")).isEqualTo(3);
    }

    @Test
    void databaseWithOnlyCurrentMenusIsUnchanged() throws Exception {
        execute("""
            delete from portal_menu_visibility where menu_id between 1052 and 1056;
            delete from portal_menu where id between 1053 and 1056;
            delete from portal_menu where id=1052;
            """);
        runLiquibase(false);
        assertThat(number("select count(*) from portal_menu where deleted")).isZero();
        assertThat(number("select count(*) from portal_menu")).isEqualTo(5);
    }

    @Test
    void masterRegistersMigrationOnceAndFreshSeedHasNoLegacyBiMetricsBranch() throws Exception {
        try (var resources = new ClassLoaderResourceAccessor()) {
            String master;
            try (var input = resources.get("config/liquibase/master.xml").openInputStream()) {
                master = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            assertThat(master.split(CHANGELOG, -1)).hasSize(2);
            JsonNode seed;
            try (var input = resources.get("config/data/portal-menu-seed.json").openInputStream()) {
                seed = new ObjectMapper().readTree(input);
            }
            assertThat(seed.toString())
                .doesNotContain(
                    "sys.nav.portal.metricsCenter",
                    "sys.nav.portal.metricsWorkbench",
                    "sys.nav.portal.metricsDictionary",
                    "sys.nav.portal.metricsSemantic",
                    "sys.nav.portal.metricsPublish"
                );
        }
    }

    private void runLiquibase(boolean rollback) throws Exception {
        try (Connection connection = connectionInSchema(); var resources = new ClassLoaderResourceAccessor()) {
            Database database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try {
                database.setDefaultSchemaName(schema);
                database.setLiquibaseSchemaName(schema);
                try (Liquibase liquibase = new Liquibase(CHANGELOG, resources, database)) {
                    if (rollback) {
                        liquibase.rollback(1, new Contexts(), new LabelExpression());
                    } else {
                        liquibase.update(new Contexts(), new LabelExpression());
                    }
                }
            } finally {
                if (!database.getConnection().isClosed()) database.close();
            }
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection connection = connectionInSchema(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private long number(String sql) throws Exception {
        try (
            Connection connection = connectionInSchema();
            Statement statement = connection.createStatement();
            ResultSet result = statement.executeQuery(sql)
        ) {
            assertThat(result.next()).isTrue();
            return result.getLong(1);
        }
    }

    private Connection connectionInSchema() throws Exception {
        Connection connection = openConnection();
        try (Statement statement = connection.createStatement()) {
            statement.execute("set search_path to " + schema);
        }
        return connection;
    }

    private Connection openConnection() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}
