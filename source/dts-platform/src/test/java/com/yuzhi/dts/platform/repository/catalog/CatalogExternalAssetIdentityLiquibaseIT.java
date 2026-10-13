package com.yuzhi.dts.platform.repository.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class CatalogExternalAssetIdentityLiquibaseIT {

    private static final String IDENTITY_CHANGELOG =
        "config/liquibase/changelog/20260725_21_catalog_external_asset_identity.xml";
    private static final String SYNC_CHANGELOG =
        "config/liquibase/changelog/20260725_22_catalog_external_asset_sync_state.xml";
    private static final Pattern OWNED_SCHEMA = Pattern.compile(
        "^s71_external_identity_[0-9a-f]{32}$"
    );

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17.4")
            .withDatabaseName("catalogExternalIdentityIT")
            .withUsername("catalog_external_identity_test")
            .withPassword("catalog_external_identity_test");

    private String schema;

    @BeforeEach
    void setUpSchema() throws Exception {
        schema =
            "s71_external_identity_" +
            UUID.randomUUID().toString().replace("-", "");
        requireOwnedSchema();
        try (
            Connection connection = openConnection();
            Statement statement = connection.createStatement()
        ) {
            statement.execute("create schema " + schema);
        }
        update();
    }

    @AfterEach
    void dropSchema() throws Exception {
        if (schema == null) {
            return;
        }
        requireOwnedSchema();
        try (
            Connection connection = openConnection();
            Statement statement = connection.createStatement()
        ) {
            statement.execute("drop schema " + schema + " cascade");
        }
    }

    @Test
    void enforcesRemoteIdentityUniquenessAndSynchronizationScopePairing()
        throws Exception {
        String scope =
            "tenant:tenant-a/env:prod/dialect:generic/metric-pack:core";
        UUID runId = UUID.randomUUID();
        insertIdentity(
            "tenant:tenant-a/env:prod/dialect:generic/metric-pack:core/metric:revenue",
            "shared-remote-id",
            scope,
            runId
        );

        assertThat(
            constraintExists(
                "uk_catalog_external_asset_identity_remote"
            )
        )
            .isTrue();
        assertThat(
            constraintExists(
                "ck_catalog_external_asset_identity_sync_scope"
            )
        )
            .isTrue();
        assertThat(
            constraintExists("ck_catalog_external_asset_sync_batch")
        )
            .isTrue();
        assertThatThrownBy(() ->
            insertIdentity(
                "tenant:tenant-b/env:prod/dialect:generic/metric-pack:core/metric:revenue",
                "shared-remote-id",
                "tenant:tenant-b/env:prod/dialect:generic/metric-pack:core",
                UUID.randomUUID()
            )
        )
            .isInstanceOf(SQLException.class)
            .extracting(exception -> ((SQLException) exception).getSQLState())
            .isEqualTo("23505");
        assertThatThrownBy(() ->
            insertIdentity(
                "tenant:tenant-a/env:prod/dialect:generic/metric-pack:core/metric:margin",
                "margin-remote-id",
                scope,
                null
            )
        )
            .isInstanceOf(SQLException.class)
            .extracting(exception -> ((SQLException) exception).getSQLState())
            .isEqualTo("23514");
    }

    @Test
    void upgradesAfterIdentityChangeSetWasAlreadyApplied()
        throws Exception {
        rollbackChangeLog(SYNC_CHANGELOG);

        assertThat(
            tableExists("catalog_external_asset_identity")
        ).isTrue();
        assertThat(
            tableExists("catalog_external_asset_sync_state")
        ).isFalse();

        update();

        assertThat(
            tableExists("catalog_external_asset_identity")
        ).isTrue();
        assertThat(
            tableExists("catalog_external_asset_sync_state")
        ).isTrue();
        assertThat(
            tableExists("catalog_external_asset_sync_run")
        ).isTrue();
        assertThat(
            tableExists("catalog_external_asset_sync_item")
        ).isTrue();
    }

    @Test
    void rollbackDropsExternalIdentityAndSynchronizationTables()
        throws Exception {
        rollback();

        assertThat(
            tableExists("catalog_external_asset_identity")
        ).isFalse();
        assertThat(
            tableExists("catalog_external_asset_sync_state")
        ).isFalse();
        assertThat(
            tableExists("catalog_external_asset_sync_run")
        ).isFalse();
        assertThat(
            tableExists("catalog_external_asset_sync_item")
        ).isFalse();
    }

    private void update() throws Exception {
        updateChangeLog(IDENTITY_CHANGELOG);
        updateChangeLog(SYNC_CHANGELOG);
    }

    private void updateChangeLog(String changeLog) throws Exception {
        withLiquibase(changeLog, liquibase ->
            liquibase.update(
                new Contexts(),
                new LabelExpression()
            )
        );
    }

    private void rollback() throws Exception {
        rollbackChangeLog(SYNC_CHANGELOG);
        rollbackChangeLog(IDENTITY_CHANGELOG);
    }

    private void rollbackChangeLog(String changeLog)
        throws Exception {
        withLiquibase(changeLog, liquibase ->
            liquibase.rollback(
                1,
                new Contexts(),
                new LabelExpression()
            )
        );
    }

    private void withLiquibase(
        String changeLog,
        LiquibaseAction action
    ) throws Exception {
        try (
            Connection connection = connectionInSchema();
            ClassLoaderResourceAccessor resources =
                new ClassLoaderResourceAccessor()
        ) {
            Database database = DatabaseFactory
                .getInstance()
                .findCorrectDatabaseImplementation(
                    new JdbcConnection(connection)
                );
            try {
                database.setDefaultSchemaName(schema);
                database.setLiquibaseSchemaName(schema);
                try (
                    Liquibase liquibase = new Liquibase(
                        changeLog,
                        resources,
                        database
                    )
                ) {
                    action.run(liquibase);
                }
            } finally {
                if (!database.getConnection().isClosed()) {
                    database.close();
                }
            }
        }
    }

    private void insertIdentity(
        String canonicalKey,
        String remoteId,
        String registrationScope,
        UUID syncRunId
    ) throws Exception {
        try (
            Connection connection = connectionInSchema();
            PreparedStatement statement = connection.prepareStatement(
                """
                insert into catalog_external_asset_identity (
                    id, asset_type, canonical_asset_key, remote_asset_id,
                    source_service, registration_scope, sync_run_id, active,
                    created_by, created_date
                ) values (?, 'METRIC', ?, ?, 'dts-metrics', ?, ?, true,
                          'it-user', current_timestamp)
                """
            )
        ) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, canonicalKey);
            statement.setString(3, remoteId);
            statement.setString(4, registrationScope);
            statement.setObject(5, syncRunId);
            statement.executeUpdate();
        }
    }

    private boolean constraintExists(String constraintName)
        throws Exception {
        try (
            Connection connection = connectionInSchema();
            PreparedStatement statement = connection.prepareStatement(
                """
                select exists (
                    select 1
                      from information_schema.table_constraints
                     where constraint_schema = ?
                       and constraint_name = ?
                )
                """
            )
        ) {
            statement.setString(1, schema);
            statement.setString(2, constraintName);
            try (ResultSet result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                return result.getBoolean(1);
            }
        }
    }

    private boolean tableExists(String tableName) throws Exception {
        try (
            Connection connection = connectionInSchema();
            PreparedStatement statement = connection.prepareStatement(
                "select to_regclass(?) is not null"
            )
        ) {
            statement.setString(
                1,
                schema + "." + tableName
            );
            try (ResultSet result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                return result.getBoolean(1);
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
            POSTGRES.getJdbcUrl(),
            POSTGRES.getUsername(),
            POSTGRES.getPassword()
        );
    }

    private void requireOwnedSchema() {
        if (
            schema == null ||
            !OWNED_SCHEMA.matcher(schema).matches()
        ) {
            throw new IllegalStateException(
                "拒绝操作非测试 schema：" + schema
            );
        }
    }

    @FunctionalInterface
    private interface LiquibaseAction {
        void run(Liquibase liquibase) throws Exception;
    }
}
