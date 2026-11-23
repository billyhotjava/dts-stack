package com.yuzhi.dts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.config.JdbcWriteTransactionGuardProperties.Mode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.Statement;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class JdbcWriteTransactionGuardPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    private static HikariDataSource hikari;
    private static JdbcWriteTransactionGuardDataSource failGuard;
    private static JdbcWriteTransactionGuardDataSource warnGuard;
    private static JdbcTemplate failJdbc;
    private static JdbcTemplate warnJdbc;
    private static TransactionTemplate requiredTx;
    private static TransactionTemplate requiresNewTx;
    private static TransactionTemplate readOnlyTx;

    @BeforeAll
    static void setUpDatabase() throws Exception {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(POSTGRES.getJdbcUrl());
        cfg.setUsername(POSTGRES.getUsername());
        cfg.setPassword(POSTGRES.getPassword());
        cfg.setAutoCommit(false);
        cfg.setMaximumPoolSize(4);
        hikari = new HikariDataSource(cfg);

        failGuard = new JdbcWriteTransactionGuardDataSource(hikari, Mode.FAIL, 300, true);
        warnGuard = new JdbcWriteTransactionGuardDataSource(hikari, Mode.WARN, 300, true);

        failJdbc = new JdbcTemplate(failGuard);
        warnJdbc = new JdbcTemplate(warnGuard);

        DataSourceTransactionManager txManager = new DataSourceTransactionManager(failGuard);
        requiredTx = new TransactionTemplate(txManager);
        requiresNewTx = new TransactionTemplate(txManager);
        requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        readOnlyTx = new TransactionTemplate(txManager);
        readOnlyTx.setReadOnly(true);

        // Bootstrap schema using unwrapped DataSource (same pattern as LiquibaseConfiguration).
        DataSource unwrapped = JdbcWriteTransactionGuardDataSource.unwrap(failGuard);
        assertThat(unwrapped).isSameAs(hikari);
        try (Connection conn = unwrapped.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE guard_test_items (id text PRIMARY KEY, val text NOT NULL)");
            stmt.execute("""
                CREATE FUNCTION guard_test_mutate(p_id text, p_val text) RETURNS text
                LANGUAGE plpgsql AS $$
                BEGIN
                    INSERT INTO guard_test_items(id, val) VALUES (p_id, p_val);
                    RETURN p_id;
                END;
                $$
                """);
            conn.commit();
        }
    }

    @AfterAll
    static void tearDown() {
        if (hikari != null) {
            hikari.close();
        }
    }

    @BeforeEach
    void clearTable() {
        requiredTx.executeWithoutResult(status -> failJdbc.update("DELETE FROM guard_test_items"));
    }

    @Test
    void failsOnWriteWithoutTransactionInFailMode() {
        assertThatThrownBy(() -> failJdbc.update("INSERT INTO guard_test_items(id, val) VALUES (?, ?)", "k1", "v1"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NO_ACTIVE_TRANSACTION");
    }

    @Test
    void failsOnInsertReturningExecutedViaQueryForObjectWithoutTransaction() {
        assertThatThrownBy(() ->
            failJdbc.queryForObject(
                "INSERT INTO guard_test_items(id, val) VALUES (?, ?) RETURNING id",
                String.class,
                "k-ret",
                "v-ret"
            )
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NO_ACTIVE_TRANSACTION");
    }

    @Test
    void failsOnAdvisoryXactLockAndForUpdateWithoutTransaction() {
        assertThatThrownBy(() ->
            failJdbc.queryForObject("SELECT pg_try_advisory_xact_lock(424242)", Boolean.class)
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NO_ACTIVE_TRANSACTION");

        assertThatThrownBy(() ->
            failJdbc.queryForList("SELECT id FROM guard_test_items FOR UPDATE", String.class)
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NO_ACTIVE_TRANSACTION");
    }

    @Test
    void failsOnMutatingPostgresFunctionInvokedViaSelectWithoutTransaction() {
        assertThatThrownBy(() ->
            failJdbc.queryForObject("SELECT guard_test_mutate(?, ?)", String.class, "k-fn", "v-fn")
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("UNCOMMITTED_PG_TXID");

        Integer count = failJdbc.queryForObject("SELECT count(*) FROM guard_test_items WHERE id = 'k-fn'", Integer.class);
        assertThat(count).isZero();
    }

    @Test
    void failsOnWriteInsideReadOnlyTransaction() {
        assertThatThrownBy(() ->
            readOnlyTx.executeWithoutResult(status ->
                failJdbc.update("INSERT INTO guard_test_items(id, val) VALUES (?, ?)", "k-ro", "v-ro")
            )
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("READ_ONLY_TRANSACTION");
    }

    @Test
    void allowsReadsWithoutTransactionAndCommitsWritesInsideRequiredAndRequiresNewTransactions() {
        assertThat(failJdbc.queryForObject("SELECT count(*) FROM guard_test_items", Integer.class)).isZero();

        requiredTx.executeWithoutResult(status -> {
            failJdbc.update("INSERT INTO guard_test_items(id, val) VALUES (?, ?)", "k-req", "v-req");
            failJdbc.queryForObject("SELECT guard_test_mutate(?, ?)", String.class, "k-fn-ok", "v-fn-ok");
            requiresNewTx.executeWithoutResult(inner ->
                failJdbc.update("INSERT INTO guard_test_items(id, val) VALUES (?, ?)", "k-new", "v-new")
            );
        });

        Integer count = failJdbc.queryForObject("SELECT count(*) FROM guard_test_items", Integer.class);
        assertThat(count).isEqualTo(3);
    }

    @Test
    void warnModeLogsWithoutThrowingAndAutoCommitTrueConnectionIsNotBlocked() throws Exception {
        // WARN mode does not throw even though Hikari will roll the write back on pool return.
        warnJdbc.update("INSERT INTO guard_test_items(id, val) VALUES (?, ?)", "k-warn", "v-warn");
        Integer warnCount = failJdbc.queryForObject("SELECT count(*) FROM guard_test_items WHERE id = 'k-warn'", Integer.class);
        assertThat(warnCount).isZero();

        // Explicit auto-commit=true connection commits writes without failing guard.
        try (Connection conn = failGuard.getConnection()) {
            conn.setAutoCommit(true);
            try (Statement stmt = conn.createStatement()) {
                stmt.executeUpdate("INSERT INTO guard_test_items(id, val) VALUES ('k-ac', 'v-ac')");
            } finally {
                conn.setAutoCommit(false);
            }
        }
        Integer acCount = failJdbc.queryForObject("SELECT count(*) FROM guard_test_items WHERE id = 'k-ac'", Integer.class);
        assertThat(acCount).isEqualTo(1);
    }
}
