package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.*;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IngestionLineageDeliveryPostgresIT {
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Fixture {}
    private String schema;
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private DriverManagerDataSource dataSource;
    private AnnotationConfigApplicationContext context;
    private TransactionTemplate transactions;
    private IngestionLineageDeliveryStore store;

    @BeforeAll void start() throws Exception {
        String url = System.getenv("DTS_F2_PG_URL");
        String user = System.getenv("DTS_F2_PG_USER");
        String password = System.getenv("DTS_F2_PG_PASSWORD");
        try (var connection = DriverManager.getConnection(url, user, password)) {
            assertThat(connection.getCatalog()).startsWith("f2_");
        }
        schema = "qa_lineage_outbox_" + UUID.randomUUID().toString().replace("-", "");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        admin.execute("create schema " + schema);
        dataSource = new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table ingestion_execution(id bigint primary key,status varchar(20) not null)");
        migrate(false);
        context = new AnnotationConfigApplicationContext();
        context.register(Fixture.class);
        context.registerBean(JdbcTemplate.class, () -> jdbc);
        context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(dataSource));
        context.registerBean(IngestionLineageDeliveryStore.class);
        context.refresh();
        store = context.getBean(IngestionLineageDeliveryStore.class);
        transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    }

    void migrate(boolean rollback) throws Exception {
        try (var connection = dataSource.getConnection()) {
            var database = liquibase.database.DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            try (var lb = new liquibase.Liquibase("config/liquibase/changelog/20261116_07_ingestion_lineage_delivery.xml",
                    new liquibase.resource.ClassLoaderResourceAccessor(), database)) {
                if (rollback) lb.rollback(1, new liquibase.Contexts(), new liquibase.LabelExpression());
                else lb.update(new liquibase.Contexts(), new liquibase.LabelExpression());
            }
        }
    }

    @BeforeEach void seed() {
        jdbc.execute("drop trigger if exists reject_delivery_commit on ingestion_lineage_delivery");
        jdbc.execute("truncate ingestion_lineage_delivery,ingestion_execution");
        jdbc.update("insert into ingestion_execution values(1,'running')");
    }

    IngestionExecution execution(long id, String state) {
        var execution = new IngestionExecution();
        execution.setId(id);
        execution.setStatus(state);
        return execution;
    }

    void succeed(long id) {
        transactions.executeWithoutResult(tx -> {
            jdbc.update("update ingestion_execution set status='success' where id=?", id);
            store.enqueue(execution(id, "success"));
        });
    }

    void expire(long id) {
        jdbc.update("update ingestion_lineage_delivery set next_attempt_at=now()-interval '1 second' where execution_id=?", id);
    }

    @AfterAll void stop() {
        if (context != null) context.close();
        if (admin != null && schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @Test void sourceSuccessAndPendingIntentCommitTogether() {
        succeed(1);
        assertThat(jdbc.queryForObject("select status from ingestion_execution where id=1", String.class)).isEqualTo("success");
        assertThat(store.status(1).status()).isEqualTo("PENDING");
        assertThat(store.status(1).attemptCount()).isZero();
        assertThat(store.due()).containsExactly(1L);
    }

    @Test void sourceTransactionFailureCannotLeaveAnOrphanNotification() {
        assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> {
            jdbc.update("update ingestion_execution set status='success' where id=1");
            store.enqueue(execution(1, "success"));
            throw new IllegalStateException("metadata commit aborted");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select status from ingestion_execution where id=1", String.class)).isEqualTo("running");
        assertThat(store.status(1)).isNull();
    }

    @Test void failedAndRunningExecutionsDoNotProduceSuccessIntents() {
        transactions.executeWithoutResult(tx -> {
            store.enqueue(execution(1, "running"));
            store.enqueue(execution(1, "failed"));
            store.enqueue(execution(1, "cancelled"));
        });
        assertThat(store.due()).isEmpty();
        assertThat(store.status(1)).isNull();
    }

    @Test void enqueueCannotBeUsedOutsideTheSourceTransaction() {
        assertThatThrownBy(() -> store.enqueue(execution(1, "success")))
            .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    @Test void duplicateEnqueuePreservesTheOriginalDeliveredResult() {
        succeed(1);
        var claim = store.claim(1);
        assertThat(store.complete(claim)).isTrue();
        succeed(1);
        assertThat(store.status(1).status()).isEqualTo("DELIVERED");
        assertThat(store.status(1).attemptCount()).isEqualTo(1);
        assertThat(store.due()).isEmpty();
    }

    @Test void onlyOneConcurrentWorkerCanOwnTheActiveLease() throws Exception {
        succeed(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> store.claim(1));
            var second = workers.submit(() -> store.claim(1));
            var results = java.util.Arrays.asList(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertThat(results.stream().filter(java.util.Objects::nonNull)).hasSize(1);
            assertThat(store.status(1).attemptCount()).isEqualTo(1);
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void leaseRecoveryIgnoresLateCompletionAndFailureFromTheOlderAttempt() {
        succeed(1);
        var lost = store.claim(1);
        assertThat(store.claim(1)).isNull();
        expire(1);
        var recovered = store.claim(1);
        assertThat(recovered.count()).isEqualTo(2);
        assertThat(store.complete(lost)).isFalse();
        store.fail(lost, new IllegalArgumentException("late old error"));
        assertThat(store.status(1).status()).isEqualTo("SENDING");
        assertThat(store.complete(recovered)).isTrue();
        assertThat(store.status(1).status()).isEqualTo("DELIVERED");
        assertThat(store.status(1).completedAt()).isNotNull();
    }

    @Test void confirmedTemporaryFailuresHaveThreeAttemptsAndBoundedDelays() {
        succeed(1);
        var first = store.claim(1);
        store.fail(first, HttpServerErrorException.create(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
            "unavailable", org.springframework.http.HttpHeaders.EMPTY, new byte[0], null));
        assertThat(store.status(1).status()).isEqualTo("RETRY_WAIT");
        long seconds = java.time.Duration.between(java.time.Instant.now(), store.status(1).nextAttemptAt()).getSeconds();
        assertThat(seconds).isBetween(28L, 30L);
        assertThat(store.claim(1)).isNull();
        expire(1);
        store.fail(store.claim(1), new ResourceAccessException("temporary timeout"));
        seconds = java.time.Duration.between(java.time.Instant.now(), store.status(1).nextAttemptAt()).getSeconds();
        assertThat(seconds).isBetween(58L, 60L);
        expire(1);
        store.fail(store.claim(1), new ResourceAccessException("temporary timeout"));
        assertThat(store.status(1).status()).isEqualTo("EXHAUSTED");
        assertThat(store.status(1).attemptCount()).isEqualTo(3);
        assertThat(store.due()).isEmpty();
    }

    @Test void permanentErrorsNeedExplicitRecoveryWithoutResettingAttemptIdentity() {
        succeed(1);
        var original = store.claim(1);
        store.fail(original, HttpClientErrorException.create(org.springframework.http.HttpStatus.BAD_REQUEST,
            "invalid", org.springframework.http.HttpHeaders.EMPTY, new byte[0], null));
        assertThat(store.status(1).status()).isEqualTo("FAILED");
        assertThat(store.due()).isEmpty();
        assertThat(store.resume(1)).isTrue();
        assertThat(store.status(1).attemptCount()).isEqualTo(1);
        assertThat(store.status(1).maxAttempts()).isEqualTo(4);
        var retry = store.claim(1);
        assertThat(retry.count()).isEqualTo(2);
        store.fail(original, new IllegalArgumentException("late pre-recovery result"));
        assertThat(store.status(1).status()).isEqualTo("SENDING");
        assertThat(store.resume(1)).isFalse();
        assertThat(store.complete(retry)).isTrue();
        assertThat(store.resume(1)).isFalse();
    }

    @Test void lostFinalLeaseBecomesExhaustedInsteadOfAnUnboundedFourthSend() {
        succeed(1);
        for (int i = 0; i < 3; i++) {
            assertThat(store.claim(1)).isNotNull();
            expire(1);
        }
        assertThat(store.claim(1)).isNull();
        assertThat(store.status(1).status()).isEqualTo("EXHAUSTED");
        assertThat(store.status(1).attemptCount()).isEqualTo(3);
    }

    @Test void eachScanIsBoundedToFiftyDueExecutions() {
        for (long id = 1; id <= 65; id++) {
            jdbc.update("insert into ingestion_execution values(?,'success') on conflict(id) do nothing", id);
            final long executionId = id;
            transactions.executeWithoutResult(tx -> store.enqueue(execution(executionId, "success")));
        }
        jdbc.update("update ingestion_lineage_delivery set next_attempt_at='2026-01-01T00:00:00Z'");
        assertThat(store.due()).hasSize(50).startsWith(1L, 2L).endsWith(50L);
    }

    @Test void localReceiptCommitFailureLeavesTheOriginalLeaseAndDataSuccessForReplay() {
        succeed(1);
        var original = store.claim(1);
        jdbc.execute("create or replace function reject_delivery_commit() returns trigger language plpgsql as $$ begin "
            + "if new.status='DELIVERED' then raise exception 'delivery receipt commit failed'; end if; return new; end $$");
        jdbc.execute("create constraint trigger reject_delivery_commit after update on ingestion_lineage_delivery "
            + "deferrable initially deferred for each row execute function reject_delivery_commit()");
        assertThatThrownBy(() -> store.complete(original)).isInstanceOf(RuntimeException.class)
            .hasStackTraceContaining("delivery receipt commit failed");
        assertThat(store.status(1).status()).isEqualTo("SENDING");
        assertThat(jdbc.queryForObject("select status from ingestion_execution where id=1", String.class)).isEqualTo("success");
        jdbc.execute("drop trigger reject_delivery_commit on ingestion_lineage_delivery");
        expire(1);
        assertThat(store.complete(store.claim(1))).isTrue();
        assertThat(store.status(1).attemptCount()).isEqualTo(2);
    }

    @Test void migrationRollbackKeepsCommittedExecutionData() throws Exception {
        succeed(1);
        migrate(true);
        assertThat(jdbc.queryForObject("select status from ingestion_execution where id=1", String.class)).isEqualTo("success");
        migrate(false);
        assertThat(store.status(1)).isNull();
    }
}
