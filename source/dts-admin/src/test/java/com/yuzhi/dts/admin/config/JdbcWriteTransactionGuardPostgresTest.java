package com.yuzhi.dts.admin.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.admin.config.JdbcWriteTransactionGuardProperties.Mode;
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

        DataSource unwrapped = JdbcWriteTransactionGuardDataSource.unwrap(failGuard);
        assertThat(unwrapped).isSameAs(hikari);
        try (Connection conn = unwrapped.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE admin_guard_items (id text PRIMARY KEY, val text NOT NULL)");
            stmt.execute("""
                CREATE FUNCTION admin_guard_mutate(p_id text, p_val text) RETURNS text
                LANGUAGE plpgsql AS $$
                BEGIN
                    INSERT INTO admin_guard_items(id, val) VALUES (p_id, p_val);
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
        requiredTx.executeWithoutResult(status -> failJdbc.update("DELETE FROM admin_guard_items"));
    }

    @Test
    void enforcesTransactionsOnWritesLocksReadOnlyAndMutatingFunctions() {
        assertThatThrownBy(() -> failJdbc.update("INSERT INTO admin_guard_items(id, val) VALUES (?, ?)", "k1", "v1"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NO_ACTIVE_TRANSACTION");

        assertThatThrownBy(() ->
            failJdbc.queryForObject("SELECT pg_try_advisory_xact_lock(919191)", Boolean.class)
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NO_ACTIVE_TRANSACTION");

        assertThatThrownBy(() ->
            failJdbc.queryForObject("SELECT admin_guard_mutate(?, ?)", String.class, "k-fn", "v-fn")
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("UNCOMMITTED_PG_TXID");

        assertThatThrownBy(() ->
            readOnlyTx.executeWithoutResult(status ->
                failJdbc.update("INSERT INTO admin_guard_items(id, val) VALUES (?, ?)", "k-ro", "v-ro")
            )
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("READ_ONLY_TRANSACTION");

        // WARN mode logs without throwing; reads and transactional writes succeed cleanly.
        warnJdbc.update("INSERT INTO admin_guard_items(id, val) VALUES (?, ?)", "k-warn", "v-warn");
        assertThat(failJdbc.queryForObject("SELECT count(*) FROM admin_guard_items", Integer.class)).isZero();

        requiredTx.executeWithoutResult(status -> {
            failJdbc.update("INSERT INTO admin_guard_items(id, val) VALUES (?, ?)", "k-ok", "v-ok");
            failJdbc.queryForObject("SELECT admin_guard_mutate(?, ?)", String.class, "k-fn-ok", "v-fn-ok");
            requiresNewTx.executeWithoutResult(inner ->
                failJdbc.update("INSERT INTO admin_guard_items(id, val) VALUES (?, ?)", "k-new", "v-new")
            );
        });
        assertThat(failJdbc.queryForObject("SELECT count(*) FROM admin_guard_items", Integer.class)).isEqualTo(3);
    }
}
