package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.yuzhi.dts.platform.service.audit.AuditService;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImplementationMaintenanceImportDbTest {
    private final UUID model = UUID.randomUUID();
    private String schema;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ModelImplementationMaintenanceService service;

    @BeforeEach
    void setUp() throws Exception {
        schema = "s106_maintenance_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(System.getProperty("jobs.db.url"),
            System.getProperty("jobs.db.user", "postgres"), System.getProperty("jobs.db.password", "")); var statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
        }
        String url = System.getProperty("jobs.db.url") + (System.getProperty("jobs.db.url").contains("?") ? "&" : "?") + "currentSchema=" + schema;
        var dataSource = new DriverManagerDataSource(url, System.getProperty("jobs.db.user", "postgres"), System.getProperty("jobs.db.password", ""));
        jdbc = new JdbcTemplate(dataSource);
        tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        jdbc.execute("create table modeling_model_implementation (tenant_id text not null, model_spec_id uuid not null, import_reset_id uuid, maintained_by text not null)");
        jdbc.update("insert into modeling_model_implementation values ('tenant', ?, null, 'OFFLINE_DBT')", model);
        service = new ModelImplementationMaintenanceService(jdbc, mock(AuditService.class), mock(ModelSpecPlanWriteAccessPort.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        if (schema == null) return;
        if (!schema.matches("s106_maintenance_[0-9a-f]{32}")) throw new IllegalStateException("Not an owned schema");
        try (var connection = DriverManager.getConnection(System.getProperty("jobs.db.url"),
            System.getProperty("jobs.db.user", "postgres"), System.getProperty("jobs.db.password", "")); var statement = connection.createStatement()) {
            statement.execute("drop schema " + schema + " cascade");
        }
    }

    @Test
    void rejectsTransferredMaintenanceAndAllowsAnExplicitMatchingPlatformFact() {
        jdbc.update("update modeling_model_implementation set maintained_by = 'PLATFORM'");
        assertThatThrownBy(() -> tx.execute(status -> { service.requireImportMaintenance("tenant", model, "OFFLINE_DBT"); return null; }))
            .isInstanceOfSatisfying(ModelSpecException.class, error -> assertThat(error.code()).isEqualTo("MODEL_IMPORT_PREVIEW_STALE"));
        tx.execute(status -> { service.requireImportMaintenance("tenant", model, "PLATFORM"); return null; });
        assertThat(jdbc.queryForObject("select maintained_by from modeling_model_implementation", String.class)).isEqualTo("PLATFORM");
    }

    @Test
    void aConcurrentTransferWaitsForTheImportTransactionAndKeepsTheFinalMaintenanceDecision() throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        String transferTag = "s106-transfer-" + UUID.randomUUID();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var importer = pool.submit(() -> tx.execute(status -> {
                service.requireImportMaintenance("tenant", model, "OFFLINE_DBT"); locked.countDown();
                try { if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Release timed out"); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
                return null;
            }));
            try {
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
                var transfer = pool.submit(() -> tx.execute(status -> {
                    jdbc.queryForObject("select set_config('application_name', ?, true)", String.class, transferTag);
                    return service.transferToPlatform("tenant", "alice", model, "在平台维护加工逻辑");
                }));
                long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                boolean blocked = false;
                while (System.nanoTime() < deadline) {
                    blocked = Boolean.TRUE.equals(jdbc.queryForObject("select exists (select 1 from pg_stat_activity where application_name = ? and wait_event_type = 'Lock')", Boolean.class, transferTag));
                    if (blocked) break;
                    TimeUnit.MILLISECONDS.sleep(10);
                }
                assertThat(blocked).as("the real transfer transaction waits on the row lock").isTrue();
                release.countDown();
                assertThat(transfer.get(10, TimeUnit.SECONDS)).isEqualTo("PLATFORM");
                importer.get(10, TimeUnit.SECONDS);
            } finally { release.countDown(); }
        }
        assertThat(jdbc.queryForObject("select maintained_by from modeling_model_implementation", String.class)).isEqualTo("PLATFORM");
    }
}
