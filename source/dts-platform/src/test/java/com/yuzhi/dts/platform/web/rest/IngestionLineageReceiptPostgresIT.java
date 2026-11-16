package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.catalog.*;
import com.yuzhi.dts.platform.repository.infra.InfraOdsTableMappingRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.lineage.IngestionLineageWriter;
import com.yuzhi.dts.platform.service.etl.OdsTableMappingSyncService;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class IngestionLineageReceiptPostgresIT {
    String schema;
    JdbcTemplate admin;
    JdbcTemplate jdbc;
    TransactionTemplate transactions;
    DriverManagerDataSource dataSource;
    OdsTableMappingSyncService mappings;
    CatalogLineageResource resource;
    CatalogLineageJobRepository nativeJobs;
    com.yuzhi.dts.platform.web.rest.internal.OpenLineageReceiverResource nativeResource;

    @BeforeAll
    void openFixture() throws Exception {
        String url = System.getenv("DTS_F2_PG_URL");
        String user = System.getenv("DTS_F2_PG_USER");
        String password = System.getenv("DTS_F2_PG_PASSWORD");
        try (var connection = DriverManager.getConnection(url, user, password)) {
            assertThat(connection.getCatalog()).startsWith("f2_");
        }
        schema = "qa_lineage_" + UUID.randomUUID().toString().replace("-", "");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        admin.execute("create schema " + schema);
        var source = new DriverManagerDataSource(url + "?currentSchema=" + schema + "&ApplicationName=" + schema, user, password);
        dataSource = source;
        jdbc = new JdbcTemplate(source);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        jdbc.execute("create table delivery_probe(id int primary key, execution_seq bigint, writes int not null)");
        jdbc.execute("create table native_delivery_probe(id int primary key, writes int not null, last_run varchar(255))");
        migrate(false);
    }

    void migrate(boolean rollback) throws Exception {
        String order = "config/liquibase/changelog/20261116_03_ingestion_lineage_receipt.xml";
        String history = "config/liquibase/changelog/20261116_04_ingestion_lineage_delivery.xml";
        if (rollback) {
            migrateFile(history, true);
            migrateFile(order, true);
        } else {
            migrateFile(order, false);
            migrateFile(history, false);
        }
    }

    void migrateFile(String path, boolean rollback) throws Exception {
        try (var connection = dataSource.getConnection()) {
            var database = liquibase.database.DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            try (var lb = new liquibase.Liquibase(path, new liquibase.resource.ClassLoaderResourceAccessor(), database)) {
                if (rollback) lb.rollback(1, new liquibase.Contexts(), new liquibase.LabelExpression());
                else lb.update(new liquibase.Contexts(), new liquibase.LabelExpression());
            }
        }
    }

    @BeforeEach
    void seed() {
        jdbc.execute("drop trigger if exists reject_lineage_commit on catalog_ingestion_lineage_receipt");
        jdbc.execute("drop trigger if exists reject_native_commit on catalog_ingestion_lineage_delivery");
        jdbc.execute("truncate delivery_probe, catalog_ingestion_lineage_receipt, catalog_ingestion_lineage_delivery, native_delivery_probe");
        jdbc.update("insert into native_delivery_probe values(1,0,null)");
        jdbc.update("insert into delivery_probe values (1,0,0)");
        mappings = mock(OdsTableMappingSyncService.class);
        when(mappings.syncFromIngestionPayload(anyMap(), any(IngestionLineageWriter.LineageObservation.class)))
            .thenAnswer(call -> {
                Map<?, ?> execution = (Map<?, ?>) call.<Map<?, ?>>getArgument(0).get("execution");
                jdbc.update("update delivery_probe set execution_seq=?, writes=writes+1 where id=1",
                    ((Number) execution.get("id")).longValue());
                return new OdsTableMappingSyncService.SyncResult(true, 1, "lineage updated");
            });
        resource = newResource();
        nativeJobs = mock(CatalogLineageJobRepository.class);
        when(nativeJobs.save(any(com.yuzhi.dts.platform.domain.catalog.CatalogLineageJob.class))).thenAnswer(call -> {
            var job = call.<com.yuzhi.dts.platform.domain.catalog.CatalogLineageJob>getArgument(0);
            if (job.getId() == null) job.setId(UUID.randomUUID());
            jdbc.update("update native_delivery_probe set writes=writes+1,last_run=? where id=1", job.getLastExecutionId());
            return job;
        });
        nativeResource = new com.yuzhi.dts.platform.web.rest.internal.OpenLineageReceiverResource(
            mock(CatalogDatasetRepository.class), mock(CatalogDatasetLineageRepository.class), nativeJobs,
            mock(com.yuzhi.dts.platform.service.catalog.CatalogClassificationService.class),
            mock(com.yuzhi.dts.platform.service.catalog.CatalogClassificationPropagationJobService.class),
            new com.yuzhi.dts.platform.service.etl.IngestionLineageDeliveryService(jdbc, mappings, new com.fasterxml.jackson.databind.ObjectMapper()));
    }

    CatalogLineageResource newResource() {
        return new CatalogLineageResource(
            mock(CatalogDatasetRepository.class), mock(CatalogDatasetLineageRepository.class),
            mock(CatalogColumnLineageRepository.class), mock(CatalogLineageJobRepository.class),
            mock(InfraOdsTableMappingRepository.class), mock(InfraDataSourceRepository.class),
            mock(IngestionLineageWriter.class),
            new com.yuzhi.dts.platform.service.etl.IngestionLineageDeliveryService(jdbc, mappings, new com.fasterxml.jackson.databind.ObjectMapper()),
            mock(AccessChecker.class), mock(AuditService.class));
    }

    Map<String, Object> payload(long sequence) {
        return Map.of("task", Map.of("id", 31L, "name", "orders", "sourceType", "postgresql"),
            "execution", Map.of("id", sequence, "executionSequence", sequence, "executionId", "run-" + sequence,
                "batchId", "batch-" + sequence, "status", "success", "createdAt", "2026-11-16T00:00:00Z",
                "endTime", "2026-11-16T00:00:00Z"));
    }

    void deliver(long sequence) {
        transactions.executeWithoutResult(tx -> resource.syncIngestionExecutionLineage(payload(sequence)));
    }

    @Test
    void replayOfTheSameCommittedNotificationDoesNotRepeatCatalogActions() {
        deliver(71L);
        deliver(71L);
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isEqualTo(1);
        verify(mappings, times(1)).syncFromIngestionPayload(anyMap(), any());
    }

    @Test
    void lateOlderNotificationCannotMutateTheCurrentMappings() {
        deliver(72L);
        assertThatThrownBy(() -> deliver(71L))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(jdbc.queryForObject("select execution_seq from delivery_probe where id=1", Long.class)).isEqualTo(72L);
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isEqualTo(1);
    }

    @Test
    void importedOlderAttemptWithAHigherDatabaseIdCannotOverwriteTheCurrentMapping() {
        deliver(72L);
        var older = new LinkedHashMap<String, Object>(payload(1000L));
        var execution = new LinkedHashMap<String, Object>((Map<String, Object>) older.get("execution"));
        execution.put("createdAt", "2026-11-15T00:00:00Z");
        older.put("execution", execution);
        assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> resource.syncIngestionExecutionLineage(older)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(jdbc.queryForObject("select execution_seq from delivery_probe where id=1", Long.class)).isEqualTo(72L);
    }

    @Test
    void aNewerOriginalAttemptCanFollowAnImportedOlderAttemptWithAHigherDatabaseId() {
        var older = new LinkedHashMap<String, Object>(payload(1000L));
        var execution = new LinkedHashMap<String, Object>((Map<String, Object>) older.get("execution"));
        execution.put("createdAt", "2026-11-15T00:00:00Z");
        older.put("execution", execution);
        transactions.executeWithoutResult(tx -> resource.syncIngestionExecutionLineage(older));
        deliver(72L);
        assertThat(jdbc.queryForObject("select execution_seq from delivery_probe where id=1", Long.class)).isEqualTo(72L);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "missing-task", "overflow-task-id", "different-sequence", "missing-execution-ref", "oversized-batch", "missing-created-at", "invalid-created-at"
    })
    void invalidIdentityCannotReserveOrMutateCatalogFacts(String invalidField) {
        var altered = new LinkedHashMap<String, Object>(payload(71L));
        var task = new LinkedHashMap<String, Object>((Map<String, Object>) altered.get("task"));
        var execution = new LinkedHashMap<String, Object>((Map<String, Object>) altered.get("execution"));
        switch (invalidField) {
            case "missing-task" -> altered.remove("task");
            case "overflow-task-id" -> { task.put("id", "9223372036854775808"); altered.put("task", task); }
            case "different-sequence" -> execution.put("executionSequence", 72L);
            case "missing-execution-ref" -> execution.remove("executionId");
            case "oversized-batch" -> execution.put("batchId", "x".repeat(129));
            case "missing-created-at" -> execution.remove("createdAt");
            case "invalid-created-at" -> execution.put("createdAt", "not-an-instant");
            default -> throw new AssertionError(invalidField);
        }
        altered.put("execution", execution);
        assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> resource.syncIngestionExecutionLineage(altered)))
            .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                failure -> assertThat(failure.getStatusCode().value()).isEqualTo(400));
        assertThat(jdbc.queryForObject("select count(*) from catalog_ingestion_lineage_receipt", Long.class)).isZero();
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isZero();
        verify(mappings, never()).syncFromIngestionPayload(anyMap(), any());
    }

    @Test
    void conflictingIdentityAtTheSameSequenceCannotChangeTheAcceptedMapping() {
        deliver(71L);
        var altered = new LinkedHashMap<String, Object>(payload(71L));
        var execution = new LinkedHashMap<String, Object>((Map<String, Object>) altered.get("execution"));
        execution.put("batchId", "different-batch");
        altered.put("execution", execution);
        assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> resource.syncIngestionExecutionLineage(altered)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("身份不一致");
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isEqualTo(1);
    }

    @Test
    void unsuccessfulExecutionCannotPublishCurrentCatalogTruth() {
        var altered = new LinkedHashMap<String, Object>(payload(71L));
        var execution = new LinkedHashMap<String, Object>((Map<String, Object>) altered.get("execution"));
        execution.put("status", "failed");
        altered.put("execution", execution);
        assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> resource.syncIngestionExecutionLineage(altered)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("已提交成功");
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from catalog_ingestion_lineage_receipt", Long.class)).isZero();
    }

    @Test
    void failedMappingAcknowledgementDoesNotAdvanceTheReceipt() {
        when(mappings.syncFromIngestionPayload(anyMap(), any()))
            .thenReturn(new OdsTableMappingSyncService.SyncResult(false, 0, "mapping unavailable"));
        deliver(71L);
        assertThat(jdbc.queryForObject("select execution_sequence from catalog_ingestion_lineage_receipt where task_id=31",
            Long.class)).isNull();
        when(mappings.syncFromIngestionPayload(anyMap(), any()))
            .thenReturn(new OdsTableMappingSyncService.SyncResult(true, 1, "mapping restored"));
        deliver(71L);
        assertThat(jdbc.queryForObject("select execution_sequence from catalog_ingestion_lineage_receipt where task_id=31",
            Long.class)).isEqualTo(71L);
        verify(mappings, times(2)).syncFromIngestionPayload(anyMap(), any());
    }

    @Test
    void receiptCommitFailureRollsBackCatalogActionsAndAllowsOriginalIdentityReplay() {
        jdbc.execute("create or replace function reject_lineage_commit() returns trigger language plpgsql as $$ begin "
            + "if new.execution_sequence=73 then raise exception 'receipt commit failed'; end if; return new; end $$");
        jdbc.execute("create constraint trigger reject_lineage_commit after insert or update on catalog_ingestion_lineage_receipt "
            + "deferrable initially deferred for each row execute function reject_lineage_commit()");
        assertThatThrownBy(() -> deliver(73L)).isInstanceOf(RuntimeException.class)
            .hasStackTraceContaining("receipt commit failed");
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from catalog_ingestion_lineage_receipt", Long.class)).isZero();
        jdbc.execute("drop trigger reject_lineage_commit on catalog_ingestion_lineage_receipt");
        deliver(73L);
        deliver(73L);
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select execution_sequence from catalog_ingestion_lineage_receipt where task_id=31",
            Long.class)).isEqualTo(73L);
    }

    @Test
    void concurrentNewerDeliveryWinsWithoutRepeatingTheOlderMappingAfterwards() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var alternate = newResource();
        var workers = Executors.newFixedThreadPool(2);
        when(mappings.syncFromIngestionPayload(anyMap(), any())).thenAnswer(call -> {
            Map<?, ?> execution = (Map<?, ?>) call.<Map<?, ?>>getArgument(0).get("execution");
            long sequence = ((Number) execution.get("id")).longValue();
            if (sequence == 72L) {
                started.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            }
            jdbc.update("update delivery_probe set execution_seq=?,writes=writes+1 where id=1", sequence);
            return new OdsTableMappingSyncService.SyncResult(true, 1, "lineage updated");
        });
        try {
            var newer = workers.submit(() -> deliver(72L));
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            var older = workers.submit(() -> transactions.executeWithoutResult(tx ->
                alternate.syncIngestionExecutionLineage(payload(71L))));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            boolean blocked = false;
            while (!blocked && System.nanoTime() < deadline) {
                blocked = jdbc.queryForObject("select exists(select 1 from pg_stat_activity where application_name=? "
                    + "and wait_event_type='Lock')", Boolean.class, schema);
                if (!blocked) Thread.sleep(20);
            }
            assertThat(blocked).isTrue();
            release.countDown();
            newer.get(10, TimeUnit.SECONDS);
            assertThatThrownBy(() -> older.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            assertThat(jdbc.queryForObject("select execution_seq from delivery_probe where id=1", Long.class)).isEqualTo(72L);
            assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isEqualTo(1);
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void migrationRollbackPreservesCatalogActionsAndCanBeReapplied() throws Exception {
        deliver(71L);
        migrate(true);
        assertThat(jdbc.queryForObject("select to_regclass('catalog_ingestion_lineage_receipt') is null", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("select execution_seq from delivery_probe where id=1", Long.class)).isEqualTo(71L);
        migrate(false);
        assertThat(jdbc.queryForObject("select count(*) from catalog_ingestion_lineage_receipt", Long.class)).isZero();
    }

    Map<String, Object> nativeEvent(long sequence) {
        return Map.of("eventType", "COMPLETE", "eventTime", "2026-11-16T00:00:00Z",
            "job", Map.of("namespace", "dts-ingestion", "name", "ingestion-task-31"),
            "run", Map.of("runId", "run-" + sequence),
            "facets", Map.of("dtsIngestion", Map.of("taskId", "31", "executionId", Long.toString(sequence),
                "taskName", "orders", "sourceType", "postgresql", "jobType", "ADDAX_TASK",
                "createdAt", "2026-11-16T00:00:00Z", "batchId", "batch-" + sequence)));
    }

    Map<String, Object> deliverNative(long sequence) {
        var previous = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("service:dts-ingestion",
                "n/a", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                    com.yuzhi.dts.platform.security.AuthoritiesConstants.SERVICE_INTERNAL))));
        try {
            return transactions.execute(tx -> nativeResource.receive(nativeEvent(sequence)).getBody());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(previous);
        }
    }

    @Test
    void lostOlderCatalogAckCanBeReplayedAfterANewerAttemptWithoutChangingCurrentMappings() {
        deliver(71L);
        deliver(72L);
        deliver(71L);
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select execution_seq from delivery_probe where id=1", Long.class)).isEqualTo(72L);
    }

    @Test
    void nativeTaskNameUsesTheExistingTwoHundredCharacterTaskLimit() {
        deliver(71L);
        var event = new LinkedHashMap<String, Object>(nativeEvent(71L));
        var fact = new LinkedHashMap<String, Object>((Map<String, Object>)
            ((Map<?, ?>) event.get("facets")).get("dtsIngestion"));
        String name = "n".repeat(200);
        fact.put("taskName", name);
        event.put("facets", Map.of("dtsIngestion", fact));
        var service = new com.yuzhi.dts.platform.service.etl.IngestionLineageDeliveryService(
            jdbc, mappings, new com.fasterxml.jackson.databind.ObjectMapper());
        assertThat(transactions.execute(tx -> service.beginOpenLineage(event)).taskName()).isEqualTo(name);
        fact.put("taskName", name + "n");
        assertThatThrownBy(() -> transactions.execute(tx -> service.beginOpenLineage(event)))
            .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                failure -> assertThat(failure.getStatusCode().value()).isEqualTo(400));
    }

    @Test
    void nativeReplayReturnsTheOriginalAckWithoutRepeatingGraphActions() {
        deliver(71L);
        var first = deliverNative(71L);
        var repeated = deliverNative(71L);
        assertThat(repeated).containsEntry("jobId", first.get("jobId"));
        assertThat(jdbc.queryForObject("select writes from native_delivery_probe where id=1", Integer.class)).isEqualTo(1);
    }

    @Test
    void lateNativeEventCannotChangeTheGraphAfterANewerCatalogReceipt() {
        deliver(71L);
        deliver(72L);
        assertThat(deliverNative(71L)).containsEntry("deliveryStatus", "SUPERSEDED");
        assertThat(jdbc.queryForObject("select writes from native_delivery_probe where id=1", Integer.class)).isZero();
        assertThat(deliverNative(71L)).containsEntry("deliveryStatus", "SUPERSEDED");
    }

    @Test
    void nativeAckCommitFailureRollsBackTheGraphButKeepsTheAlreadyAcceptedCatalogFact() {
        deliver(73L);
        jdbc.execute("create or replace function reject_native_commit() returns trigger language plpgsql as $$ begin "
            + "if new.execution_sequence=73 and new.native_response is not null then raise exception 'native receipt commit failed'; "
            + "end if; return new; end $$");
        jdbc.execute("create constraint trigger reject_native_commit after update on catalog_ingestion_lineage_delivery "
            + "deferrable initially deferred for each row execute function reject_native_commit()");
        assertThatThrownBy(() -> deliverNative(73L)).isInstanceOf(RuntimeException.class)
            .hasStackTraceContaining("native receipt commit failed");
        assertThat(jdbc.queryForObject("select writes from native_delivery_probe where id=1", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select native_response from catalog_ingestion_lineage_delivery "
            + "where task_id=31 and execution_sequence=73", String.class)).isNull();
        jdbc.execute("drop trigger reject_native_commit on catalog_ingestion_lineage_delivery");
        var accepted = deliverNative(73L);
        assertThat(deliverNative(73L)).containsEntry("jobId", accepted.get("jobId"));
        assertThat(jdbc.queryForObject("select writes from native_delivery_probe where id=1", Integer.class)).isEqualTo(1);
    }

    @Test
    void oldNativeAckRemainsReplayableAfterBothCatalogAndGraphHaveAdvanced() {
        deliver(71L);
        var original = deliverNative(71L);
        deliver(72L);
        deliverNative(72L);
        assertThat(deliverNative(71L)).containsEntry("jobId", original.get("jobId"));
        assertThat(jdbc.queryForObject("select last_run from native_delivery_probe where id=1", String.class)).isEqualTo("run-72");
        assertThat(jdbc.queryForObject("select writes from native_delivery_probe where id=1", Integer.class)).isEqualTo(2);
    }

    @Test
    void incompleteAndMismatchedNativeEventsCannotUseTheAcceptedCatalogIdentity() {
        deliver(71L);
        var altered = new LinkedHashMap<String, Object>(nativeEvent(71L));
        var fact = new LinkedHashMap<String, Object>((Map<String, Object>)
            ((Map<?, ?>) altered.get("facets")).get("dtsIngestion"));
        fact.put("batchId", "wrong-original-batch");
        altered.put("facets", Map.of("dtsIngestion", fact));
        var previous = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("service:dts-ingestion",
                "n/a", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                    com.yuzhi.dts.platform.security.AuthoritiesConstants.SERVICE_INTERNAL))));
        try {
            assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> nativeResource.receive(altered)))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("身份不一致");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(previous);
        }
        assertThat(jdbc.queryForObject("select writes from native_delivery_probe where id=1", Integer.class)).isZero();
    }

    @Test
    void catalogAndNativeUpdatesSerializeOnTheSameTaskRowAcrossTheTwoEndpoints() throws Exception {
        deliver(71L);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(nativeJobs.save(any(com.yuzhi.dts.platform.domain.catalog.CatalogLineageJob.class))).thenAnswer(call -> {
            var job = call.<com.yuzhi.dts.platform.domain.catalog.CatalogLineageJob>getArgument(0);
            started.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            job.setId(UUID.randomUUID());
            jdbc.update("update native_delivery_probe set writes=writes+1,last_run=? where id=1", job.getLastExecutionId());
            return job;
        });
        var workers = Executors.newFixedThreadPool(2);
        try {
            var nativeDelivery = workers.submit(() -> deliverNative(71L));
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            var nextCatalog = workers.submit(() -> deliver(72L));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            boolean blocked = false;
            while (!blocked && System.nanoTime() < deadline) {
                blocked = jdbc.queryForObject("select exists(select 1 from pg_stat_activity where application_name=? "
                    + "and wait_event_type='Lock')", Boolean.class, schema);
                if (!blocked) Thread.sleep(20);
            }
            assertThat(blocked).isTrue();
            release.countDown();
            var original = nativeDelivery.get(10, TimeUnit.SECONDS);
            nextCatalog.get(10, TimeUnit.SECONDS);
            assertThat(deliverNative(71L)).containsEntry("jobId", original.get("jobId"));
            assertThat(jdbc.queryForObject("select writes from native_delivery_probe where id=1", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select execution_seq from delivery_probe where id=1", Long.class)).isEqualTo(72L);
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void deliveryHistoryCanBeRebuiltFromTheConfirmedCurrentReceiptAfterCodeRollback() {
        deliver(71L);
        jdbc.execute("delete from catalog_ingestion_lineage_delivery");
        deliver(71L);
        assertThat(jdbc.queryForObject("select writes from delivery_probe where id=1", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from catalog_ingestion_lineage_delivery", Long.class)).isEqualTo(1);
    }

    @AfterAll
    void closeFixture() {
        if (admin != null && schema != null) {
            assertThat(schema).startsWith("qa_lineage_");
            admin.execute("drop schema " + schema + " cascade");
        }
    }
}
