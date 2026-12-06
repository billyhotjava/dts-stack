package com.yuzhi.dts.ingestion.service.etl.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionRealtimeState;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionRealtimeStateRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter;
import com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;

class RealtimeIngestionRunnerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void compositeWatermarkAcrossMoreThanTwoMicroBatchesZeroLossZeroDuplicates() throws Exception {
        String dbUrl = "jdbc:h2:mem:rt_composite_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(dbUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE events (id BIGINT PRIMARY KEY, updated_at TIMESTAMP NOT NULL, payload VARCHAR(64))");
            // 7 rows share the exact same watermark T1 -> spans 4 micro-batches at batchSize=2
            for (int id = 1; id <= 7; id++) {
                st.execute("INSERT INTO events VALUES (" + id + ", TIMESTAMP '2026-10-01 08:00:00', 'p" + id + "')");
            }
            // 2 more rows at later watermark T2
            st.execute("INSERT INTO events VALUES (8, TIMESTAMP '2026-10-01 08:05:00', 'p8')");
            st.execute("INSERT INTO events VALUES (9, TIMESTAMP '2026-10-01 08:05:00', 'p9')");

            InMemoryOdsWriter ods = new InMemoryOdsWriter();
            TestHarness harness = createHarness(dbUrl, ods, Map.of(
                "sourceTable", "events",
                "incrementalColumn", "updated_at",
                "primaryKeyColumn", "id",
                "targetTable", "ods.events_rt",
                "batchSize", 2
            ));

            // Run 5 micro-batches (2 + 2 + 2 + 2 + 1 = 9 rows) to drain completely
            for (int i = 0; i < 5; i++) {
                harness.runner.triggerOnce(101L);
            }

            assertThat(ods.tableRows("ods.events_rt")).hasSize(9);
            assertThat(ods.columnValues("ods.events_rt", "id")).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L);
            assertThat(harness.state.get().getProcessedRows()).isEqualTo(9L);
            assertThat(harness.state.get().getConfigJson().path("lastPk").asText()).isEqualTo("9");
            assertThat(harness.state.get().getConfigJson().has(RealtimeIngestionRunner.CONFIG_DRAIN_WATERMARK_KEY)).isFalse();
            assertThat(harness.state.get().getLastError()).isNull();

            // Poll 6 runs steady-state bounded replay with DO_UPDATE upsert: preserves exact 9 unique rows with 0 duplicates
            harness.runner.triggerOnce(101L);
            assertThat(ods.tableRows("ods.events_rt")).hasSize(9);
            assertThat(ods.columnValues("ods.events_rt", "id")).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L);
            assertThat(harness.state.get().getConfigJson().path("lastPk").asText()).isEqualTo("9");
            assertThat(harness.state.get().getLastError()).isNull();
        }
    }

    @Test
    void disconnectRestartAndReplayPreserveExactSourceToOdsParity() throws Exception {
        String dbUrl = "jdbc:h2:mem:rt_restart_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(dbUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE orders (id BIGINT PRIMARY KEY, updated_at TIMESTAMP NOT NULL, amount INT)");
            for (int id = 1; id <= 6; id++) {
                st.execute("INSERT INTO orders VALUES (" + id + ", TIMESTAMP '2026-10-01 10:00:00', " + (id * 10) + ")");
            }

            InMemoryOdsWriter ods = new InMemoryOdsWriter();
            TestHarness harness = createHarness(dbUrl, ods, Map.of(
                "sourceTable", "orders",
                "incrementalColumn", "updated_at",
                "primaryKeyColumn", "id",
                "targetTable", "ods.orders_rt",
                "batchSize", 2
            ));

            // Batch 1 succeeds: id=1,2
            harness.runner.triggerOnce(101L);
            assertThat(ods.columnValues("ods.orders_rt", "id")).containsExactly(1L, 2L);
            String cpAfterBatch1 = harness.state.get().getCheckpointValue();
            String pkAfterBatch1 = harness.state.get().getConfigJson().path("lastPk").asText();
            assertThat(pkAfterBatch1).isEqualTo("2");

            // Simulate ODS disconnect on batch 2 -> cursor MUST NOT advance!
            ods.failNextWrites.set(1);
            harness.runner.triggerOnce(101L);
            assertThat(harness.state.get().getCheckpointValue()).isEqualTo(cpAfterBatch1);
            assertThat(harness.state.get().getConfigJson().path("lastPk").asText()).isEqualTo("2");
            assertThat(harness.state.get().getLastError()).contains("simulated_ods_disconnect");
            assertThat(ods.columnValues("ods.orders_rt", "id")).containsExactly(1L, 2L);

            // Simulate service restart: brand-new RealtimeIngestionRunner reading persisted state
            RealtimeIngestionRunner restartedRunner = harness.rebuildRunner();
            restartedRunner.triggerOnce(101L); // id=3,4
            restartedRunner.triggerOnce(101L); // id=5,6
            restartedRunner.triggerOnce(101L); // empty
            assertThat(ods.columnValues("ods.orders_rt", "id")).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);

            // Simulate replay from an earlier checkpoint (initialCheckpoint without lastPk -> inclusive >= with PK upsert)
            restartedRunner.startTask(101L, new RealtimeIngestionRunner.RealtimeStartRequest(
                RealtimeIngestionRunner.MODE_DB_MICRO_BATCH, 5, cpAfterBatch1, null
            ));
            assertThat(harness.state.get().getConfigJson().has("lastPk")).isFalse();
            for (int i = 0; i < 4; i++) {
                restartedRunner.triggerOnce(101L);
            }
            // Exact parity after full replay: still 6 unique rows, 0 missing, 0 duplicates
            assertThat(ods.tableRows("ods.orders_rt")).hasSize(6);
            assertThat(ods.columnValues("ods.orders_rt", "id")).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
        }
    }

    @Test
    void keylessTableUsesInclusiveLowerBoundWithIdempotentRowHashDeduplication() throws Exception {
        String dbUrl = "jdbc:h2:mem:rt_keyless_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(dbUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE metric_logs (event_ts TIMESTAMP NOT NULL, metric_name VARCHAR(64), metric_val INT)");
            // 5 rows share exact same timestamp T1 (> batchSize=2)
            for (int i = 1; i <= 5; i++) {
                st.execute("INSERT INTO metric_logs VALUES (TIMESTAMP '2026-10-01 12:00:00', 'cpu_" + i + "', " + i + ")");
            }
            // 2 rows at later timestamp T2
            st.execute("INSERT INTO metric_logs VALUES (TIMESTAMP '2026-10-01 12:01:00', 'mem_1', 10)");
            st.execute("INSERT INTO metric_logs VALUES (TIMESTAMP '2026-10-01 12:01:00', 'mem_2', 20)");

            InMemoryOdsWriter ods = new InMemoryOdsWriter();
            TestHarness harness = createHarness(dbUrl, ods, Map.of(
                "sourceTable", "metric_logs",
                "incrementalColumn", "event_ts",
                "targetTable", "ods.metric_logs_rt",
                "batchSize", 2
            ));

            // Poll 1: drains full T1 watermark group (5 rows) without splitting or dropping
            harness.runner.triggerOnce(101L);
            assertThat(ods.tableRows("ods.metric_logs_rt")).hasSize(5);
            assertThat(ods.lastConflictMode).isEqualTo(ManagedOdsTableWriter.ConflictMode.DO_NOTHING);
            assertThat(ods.lastConflictCols).containsExactly("_dts_row_hash");

            // Poll 2: inclusive >= advances past T1 into T2 without duplicating T1 rows
            harness.runner.triggerOnce(101L);
            assertThat(ods.tableRows("ods.metric_logs_rt")).hasSize(7);

            // Late-committed row arrives at the exact current checkpoint T2!
            st.execute("INSERT INTO metric_logs VALUES (TIMESTAMP '2026-10-01 12:01:00', 'mem_late', 30)");

            // Poll 3: inclusive >= picks up the late-committed row while skipping duplicates via _dts_row_hash
            harness.runner.triggerOnce(101L);
            assertThat(ods.tableRows("ods.metric_logs_rt")).hasSize(8);
            assertThat(ods.columnValues("ods.metric_logs_rt", "metric_name"))
                .containsExactlyInAnyOrder("cpu_1", "cpu_2", "cpu_3", "cpu_4", "cpu_5", "mem_1", "mem_2", "mem_late");

            // Poll 4: re-poll is completely idempotent (0 new rows written)
            long rowsBefore = harness.state.get().getProcessedRows();
            harness.runner.triggerOnce(101L);
            assertThat(ods.tableRows("ods.metric_logs_rt")).hasSize(8);
            assertThat(harness.state.get().getProcessedRows()).isEqualTo(rowsBefore);
        }
    }

    @Test
    void pkModeCapturesSameWatermarkLowerPkLateCommitAndInPlaceUpdate() throws Exception {
        String dbUrl = "jdbc:h2:mem:rt_pk_late_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(dbUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE orders (id BIGINT PRIMARY KEY, updated_at TIMESTAMP NOT NULL, payload VARCHAR(64))");
            st.execute("INSERT INTO orders VALUES (10, TIMESTAMP '2026-10-01 09:00:10', 'v1_10')");
            st.execute("INSERT INTO orders VALUES (20, TIMESTAMP '2026-10-01 09:00:10', 'v1_20')");

            // Even with lookbackSeconds=0, steady-state must still re-scan >= W with DO_UPDATE upsert.
            InMemoryOdsWriter ods = new InMemoryOdsWriter();
            TestHarness harness = createHarness(dbUrl, ods, Map.of(
                "sourceTable", "orders",
                "incrementalColumn", "updated_at",
                "primaryKeyColumn", "id",
                "targetTable", "ods.orders_late",
                "batchSize", 10,
                "lookbackSeconds", 0
            ));

            harness.runner.triggerOnce(101L);
            assertThat(ods.tableRows("ods.orders_late")).hasSize(2);
            assertThat(ods.lastConflictMode).isEqualTo(ManagedOdsTableWriter.ConflictMode.DO_UPDATE);
            assertThat(ods.lastConflictCols).containsExactly("id");
            assertThat(harness.state.get().getConfigJson().has(RealtimeIngestionRunner.CONFIG_DRAIN_WATERMARK_KEY)).isFalse();
            String watermarkW = harness.state.get().getCheckpointValue();

            // Late-committing transaction inserts a LOWER PK at the exact same watermark W,
            // and an existing lower-PK row is updated in place at the exact same watermark W.
            st.execute("INSERT INTO orders VALUES (5, TIMESTAMP '2026-10-01 09:00:10', 'late_5')");
            st.execute("UPDATE orders SET payload = 'v2_10' WHERE id = 10");

            harness.runner.triggerOnce(101L);
            assertThat(ods.tableRows("ods.orders_late")).hasSize(3);
            assertThat(ods.columnValues("ods.orders_late", "id")).containsExactlyInAnyOrder(5L, 10L, 20L);
            assertThat(ods.rowByColumn("ods.orders_late", "id", 5L)).containsEntry("payload", "late_5");
            assertThat(ods.rowByColumn("ods.orders_late", "id", 10L)).containsEntry("payload", "v2_10");
            assertThat(ods.rowByColumn("ods.orders_late", "id", 20L)).containsEntry("payload", "v1_20");
            assertThat(harness.state.get().getCheckpointValue()).isEqualTo(watermarkW);

            // Now test default timestamp lookback window (5s) with multi-batch drain (batchSize=2):
            // late commits at W - 4s and W - 3s must be captured while checkpointValue stays monotonically at W!
            InMemoryOdsWriter lookbackOds = new InMemoryOdsWriter();
            TestHarness lookbackHarness = createHarness(dbUrl, lookbackOds, Map.of(
                "sourceTable", "orders",
                "incrementalColumn", "updated_at",
                "primaryKeyColumn", "id",
                "targetTable", "ods.orders_lookback",
                "batchSize", 2
            ));

            lookbackHarness.runner.triggerOnce(101L); // id=5, 10
            lookbackHarness.runner.triggerOnce(101L); // id=20 (drain complete)
            String highWatermark = lookbackHarness.state.get().getCheckpointValue();
            assertThat(lookbackOds.tableRows("ods.orders_lookback")).hasSize(3);
            assertThat(lookbackHarness.state.get().getConfigJson().has(RealtimeIngestionRunner.CONFIG_DRAIN_WATERMARK_KEY)).isFalse();

            st.execute("INSERT INTO orders VALUES (2, TIMESTAMP '2026-10-01 09:00:06', 'late_window_2')");
            st.execute("INSERT INTO orders VALUES (3, TIMESTAMP '2026-10-01 09:00:07', 'late_window_3')");

            // Poll 3 reads ONLY id=2 (W-4s) and id=3 (W-3s): batchMaxCheckpoint < W, yet checkpointValue MUST stay W!
            lookbackHarness.runner.triggerOnce(101L);
            assertThat(lookbackOds.tableRows("ods.orders_lookback")).hasSize(5);
            assertThat(lookbackOds.rowByColumn("ods.orders_lookback", "id", 2L)).containsEntry("payload", "late_window_2");
            assertThat(lookbackOds.rowByColumn("ods.orders_lookback", "id", 3L)).containsEntry("payload", "late_window_3");
            assertThat(lookbackHarness.state.get().getCheckpointValue()).isEqualTo(highWatermark);
            assertThat(lookbackHarness.state.get().getConfigJson().has(RealtimeIngestionRunner.CONFIG_DRAIN_WATERMARK_KEY)).isTrue();

            // Finish draining lookback window (5,10 -> 20)
            lookbackHarness.runner.triggerOnce(101L);
            lookbackHarness.runner.triggerOnce(101L);
            assertThat(lookbackHarness.state.get().getCheckpointValue()).isEqualTo(highWatermark);
            assertThat(lookbackHarness.state.get().getConfigJson().has(RealtimeIngestionRunner.CONFIG_DRAIN_WATERMARK_KEY)).isFalse();
            assertThat(lookbackOds.tableRows("ods.orders_lookback")).hasSize(5);
        }
    }

    @Test
    void pkModeDrainsSingleWatermarkExceedingBatchSizeThenCapturesLateLowerPkUpdate() throws Exception {
        String dbUrl = "jdbc:h2:mem:rt_pk_drain_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(dbUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE invoices (id BIGINT PRIMARY KEY, updated_at TIMESTAMP NOT NULL, payload VARCHAR(64))");
            for (int id : List.of(10, 20, 30, 40, 50)) {
                st.execute("INSERT INTO invoices VALUES (" + id + ", TIMESTAMP '2026-10-01 11:00:00', 'init_" + id + "')");
            }

            InMemoryOdsWriter ods = new InMemoryOdsWriter();
            TestHarness harness = createHarness(dbUrl, ods, Map.of(
                "sourceTable", "invoices",
                "incrementalColumn", "updated_at",
                "primaryKeyColumn", "id",
                "targetTable", "ods.invoices_rt",
                "batchSize", 2,
                "lookbackSeconds", 5
            ));

            // Poll 1: drains 10, 20 and enters drain mode
            harness.runner.triggerOnce(101L);
            assertThat(ods.columnValues("ods.invoices_rt", "id")).containsExactly(10L, 20L);
            assertThat(harness.state.get().getConfigJson().has(RealtimeIngestionRunner.CONFIG_DRAIN_WATERMARK_KEY)).isTrue();
            assertThat(harness.state.get().getConfigJson().path("lastPk").asText()).isEqualTo("20");

            // Restart mid-drain and finish draining 30, 40, 50 without looping
            RealtimeIngestionRunner restarted = harness.rebuildRunner();
            restarted.triggerOnce(101L);
            assertThat(ods.columnValues("ods.invoices_rt", "id")).containsExactly(10L, 20L, 30L, 40L);
            assertThat(harness.state.get().getConfigJson().has(RealtimeIngestionRunner.CONFIG_DRAIN_WATERMARK_KEY)).isTrue();

            restarted.triggerOnce(101L);
            assertThat(ods.columnValues("ods.invoices_rt", "id")).containsExactly(10L, 20L, 30L, 40L, 50L);
            assertThat(harness.state.get().getConfigJson().has(RealtimeIngestionRunner.CONFIG_DRAIN_WATERMARK_KEY)).isFalse();
            String firstWatermark = harness.state.get().getCheckpointValue();

            // Late lower-PK commit + same-watermark update + future watermark row
            st.execute("INSERT INTO invoices VALUES (5, TIMESTAMP '2026-10-01 11:00:00', 'late_5')");
            st.execute("UPDATE invoices SET payload = 'updated_10' WHERE id = 10");
            st.execute("INSERT INTO invoices VALUES (60, TIMESTAMP '2026-10-01 11:01:00', 'future_60')");

            // Steady-state lookback drains 5,10 -> 20,30 -> 40,50 -> 60 and clears drain cursor cleanly
            for (int i = 0; i < 4; i++) {
                restarted.triggerOnce(101L);
            }

            assertThat(ods.tableRows("ods.invoices_rt")).hasSize(7);
            assertThat(ods.columnValues("ods.invoices_rt", "id"))
                .containsExactlyInAnyOrder(5L, 10L, 20L, 30L, 40L, 50L, 60L);
            assertThat(ods.rowByColumn("ods.invoices_rt", "id", 5L)).containsEntry("payload", "late_5");
            assertThat(ods.rowByColumn("ods.invoices_rt", "id", 10L)).containsEntry("payload", "updated_10");
            assertThat(ods.rowByColumn("ods.invoices_rt", "id", 60L)).containsEntry("payload", "future_60");
            assertThat(harness.state.get().getCheckpointValue()).isNotEqualTo(firstWatermark);
            assertThat(harness.state.get().getConfigJson().has(RealtimeIngestionRunner.CONFIG_DRAIN_WATERMARK_KEY)).isFalse();
            assertThat(harness.state.get().getConfigJson().path("lastPk").asText()).isEqualTo("60");
            assertThat(harness.state.get().getLastError()).isNull();
        }
    }

    @Test
    void keylessPostgresDrainsOneSnapshotAndRetriesPreviouslyWrittenChunks() throws Exception {
        try (var postgres = new PostgreSQLContainer<>("postgres:17.6")) {
            postgres.start();
            try (Connection conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE metric_logs (event_ts TIMESTAMP NOT NULL, metric_name VARCHAR(64), metric_val INT)");
                List<String> firstWatermark = new ArrayList<>();
                for (int i = 1; i <= 8; i++) {
                    String name = String.format(Locale.ROOT, "row_%02d", i);
                    firstWatermark.add(name);
                    st.execute("INSERT INTO metric_logs VALUES (TIMESTAMP '2026-10-01 12:00:00', '" + name + "', " + i + ")");
                }
                st.execute("INSERT INTO metric_logs VALUES (TIMESTAMP '2026-10-01 12:01:00', 'row_09', 9)");
                st.execute("INSERT INTO metric_logs VALUES (TIMESTAMP '2026-10-01 12:01:00', 'row_10', 10)");

                InMemoryOdsWriter ods = new InMemoryOdsWriter();
                String target = "ods.metric_logs_pg";
                TestHarness harness = createHarness(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword(), ods,
                    Map.of("sourceTable", "metric_logs", "incrementalColumn", "event_ts", "targetTable", target, "batchSize", 2),
                    3
                );
                ods.afterNextWrite = () -> {
                    ods.failNextWrites.set(1);
                    return null;
                };
                harness.runner.triggerOnce(101L);
                assertThat(ods.tableRows(target)).hasSize(3);
                assertThat(harness.state.get().getCheckpointValue()).isNull();
                assertThat(harness.state.get().getLastError()).contains("simulated_ods_disconnect");

                ods.afterNextWrite = () -> {
                    List<Object> written = ods.columnValues(target, "metric_name");
                    String unread = firstWatermark.stream().filter(name -> !written.contains(name)).findFirst().orElseThrow();
                    try (var delete = conn.prepareStatement("DELETE FROM metric_logs WHERE metric_name = ?")) {
                        delete.setString(1, unread);
                        assertThat(delete.executeUpdate()).isEqualTo(1);
                    }
                    return null;
                };
                RealtimeIngestionRunner restarted = harness.rebuildRunner();
                restarted.triggerOnce(101L);
                assertThat(ods.columnValues(target, "metric_name")).containsExactlyInAnyOrderElementsOf(firstWatermark);
                String checkpoint = harness.state.get().getCheckpointValue();
                assertThat(checkpoint).isNotBlank();
                assertThat(harness.state.get().getLastError()).isNull();

                restarted.triggerOnce(101L);
                assertThat(ods.columnValues(target, "metric_name")).contains("row_09", "row_10").hasSize(10);
                assertThat(harness.state.get().getCheckpointValue()).isNotEqualTo(checkpoint);
                long processedBefore = harness.state.get().getProcessedRows();
                restarted.triggerOnce(101L);
                assertThat(ods.tableRows(target)).hasSize(10);
                assertThat(harness.state.get().getProcessedRows()).isEqualTo(processedBefore);
            }
        }
    }

    @Test
    void keylessNonPostgresFailsFastToErrorWhenSameWatermarkExceedsMaxBatchSize() throws Exception {
        String dbUrl = "jdbc:h2:mem:rt_nonpg_overflow_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(dbUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE sensor_events (event_ts TIMESTAMP NOT NULL, sensor_id VARCHAR(32), val INT)");
            // 4 rows at the exact same watermark (> maxBatchSize=3)
            for (int i = 1; i <= 4; i++) {
                st.execute("INSERT INTO sensor_events VALUES (TIMESTAMP '2026-10-01 14:00:00', 's" + i + "', " + i + ")");
            }

            InMemoryOdsWriter ods = new InMemoryOdsWriter();
            TestHarness harness = createHarness(dbUrl, ods, Map.of(
                "sourceTable", "sensor_events",
                "incrementalColumn", "event_ts",
                "targetTable", "ods.sensor_events_rt",
                "batchSize", 2
            ), 3);

            harness.runner.triggerOnce(101L);

            assertThat(harness.state.get().getStatus()).isEqualTo(RealtimeIngestionRunner.STATUS_ERROR);
            assertThat(harness.state.get().getLastError())
                .contains(RealtimeIngestionRunner.KEYLESS_OVERFLOW_ERROR_PREFIX);
            assertThat(ods.tableRows("ods.sensor_events_rt")).isEmpty();
        }

        // Exact-boundary case: single watermark has == maxBatchSize (3) rows followed by a later watermark
        String boundaryUrl = "jdbc:h2:mem:rt_nonpg_boundary_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(boundaryUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE sensor_events (event_ts TIMESTAMP NOT NULL, sensor_id VARCHAR(32), val INT)");
            for (int i = 1; i <= 3; i++) {
                st.execute("INSERT INTO sensor_events VALUES (TIMESTAMP '2026-10-01 15:00:00', 's" + i + "', " + i + ")");
            }
            st.execute("INSERT INTO sensor_events VALUES (TIMESTAMP '2026-10-01 15:01:00', 's4', 4)");

            InMemoryOdsWriter ods = new InMemoryOdsWriter();
            TestHarness harness = createHarness(boundaryUrl, ods, Map.of(
                "sourceTable", "sensor_events",
                "incrementalColumn", "event_ts",
                "targetTable", "ods.sensor_events_boundary",
                "batchSize", 3
            ), 3);

            harness.runner.triggerOnce(101L);

            assertThat(harness.state.get().getStatus()).isEqualTo(RealtimeIngestionRunner.STATUS_ERROR);
            assertThat(harness.state.get().getLastError())
                .contains(RealtimeIngestionRunner.KEYLESS_OVERFLOW_ERROR_PREFIX);
            assertThat(ods.tableRows("ods.sensor_events_boundary")).isEmpty();
        }
    }

    @Test
    void incrementalPolicyInheritanceRespectsThreeTierPrecedenceAndPreservesExplicitSslNull() throws Exception {
        String dbUrl = "jdbc:h2:mem:rt_policy_inherit_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(dbUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE seq_events (id BIGINT PRIMARY KEY, seq_no BIGINT NOT NULL, payload VARCHAR(64))");
            st.execute("INSERT INTO seq_events VALUES (10, 100, 'init_10')");
            st.execute("INSERT INTO seq_events VALUES (20, 110, 'init_20')");

            IngestionRealtimeStateRepository stateRepo = mock(IngestionRealtimeStateRepository.class);
            IngestionTaskRepository taskRepo = mock(IngestionTaskRepository.class);
            KafkaIngestionService kafka = mock(KafkaIngestionService.class);
            IngestionSourceResolver resolver = mock(IngestionSourceResolver.class);
            JdbcMetadataService metadata = mock(JdbcMetadataService.class);
            InMemoryOdsWriter ods = new InMemoryOdsWriter();

            IngestionTask task = new IngestionTask();
            task.setId(202L);
            task.setName("policy_task");
            task.setSourceType("postgresreader");
            task.setSourceConfig(objectMapper.valueToTree(Map.of(
                "sourceTable", "seq_events",
                "sourceJdbcUrl", dbUrl,
                "sourceUsername", "sa",
                "sourcePassword", ""
            )));
            task.setTableMapping(objectMapper.valueToTree(List.of(Map.of("source", "seq_events", "target", "ods.seq_events_rt"))));
            task.setSyncConfig(objectMapper.valueToTree(Map.of(
                "incrementalColumn", "seq_no",
                "incrementalType", "number",
                "incrementalPolicy", Map.of(
                    "strategy", "bounded_replay",
                    "sourceContractConfirmed", true,
                    "keyColumns", List.of("id"),
                    "numericLookback", "5",
                    "lookbackSeconds", 300
                )
            )));

            AtomicReference<IngestionRealtimeState> store = new AtomicReference<>();
            when(stateRepo.findByTaskId(202L)).thenAnswer(inv -> Optional.ofNullable(store.get()).map(this::cloneState));
            when(stateRepo.save(any())).thenAnswer(inv -> {
                IngestionRealtimeState saved = cloneState(inv.getArgument(0));
                store.set(saved);
                return cloneState(saved);
            });
            when(taskRepo.findById(202L)).thenReturn(Optional.of(task));
            when(metadata.openConnection(any())).thenAnswer(inv -> DriverManager.getConnection(dbUrl, "sa", ""));
            when(metadata.getTableColumns(any(), any())).thenReturn(List.of());

            RealtimeIngestionRunner runner = new RealtimeIngestionRunner(
                stateRepo, taskRepo, kafka, resolver, metadata, ods, objectMapper
            );

            // Start with blank primaryKeyColumn & null numericLookback in stateConfig -> must NOT clobber incrementalPolicy
            Map<String, Object> startCfg = new LinkedHashMap<>();
            startCfg.put("primaryKeyColumn", "   ");
            startCfg.put("numericLookback", null);
            runner.startTask(202L, new RealtimeIngestionRunner.RealtimeStartRequest(
                RealtimeIngestionRunner.MODE_DB_MICRO_BATCH, 2, null, startCfg
            ));

            runner.triggerOnce(202L);
            assertThat(ods.tableRows("ods.seq_events_rt")).hasSize(2);
            assertThat(ods.lastConflictMode).isEqualTo(ManagedOdsTableWriter.ConflictMode.DO_UPDATE);
            assertThat(ods.lastConflictCols).containsExactly("id");
            assertThat(store.get().getCheckpointValue()).isEqualTo("110");

            // Insert late lower-PK row at seq_no=106 (within numericLookback=5 of 110 -> >= 105!)
            st.execute("INSERT INTO seq_events VALUES (5, 106, 'late_106')");
            runner.triggerOnce(202L);
            assertThat(ods.tableRows("ods.seq_events_rt")).hasSize(3);
            assertThat(ods.rowByColumn("ods.seq_events_rt", "id", 5L)).containsEntry("payload", "late_106");

            // Tier 2 (syncConfig top-level) overrides Tier 3 (incrementalPolicy), and Tier 1 (stateConfig) overrides Tier 2
            task.setSyncConfig(objectMapper.valueToTree(Map.of(
                "incrementalColumn", "seq_no",
                "incrementalType", "number",
                "numericLookback", "1",
                "incrementalPolicy", Map.of(
                    "strategy", "bounded_replay",
                    "sourceContractConfirmed", true,
                    "keyColumns", List.of("id"),
                    "numericLookback", "5"
                )
            )));
            st.execute("INSERT INTO seq_events VALUES (3, 107, 'late_107_missed_by_tier2')");
            runner.triggerOnce(202L);
            assertThat(ods.tableRows("ods.seq_events_rt")).hasSize(3); // 110 - 1 = 109 > 107

            runner.startTask(202L, new RealtimeIngestionRunner.RealtimeStartRequest(
                RealtimeIngestionRunner.MODE_DB_MICRO_BATCH, 2, null, Map.of("numericLookback", "5")
            ));
            runner.triggerOnce(202L);
            assertThat(ods.tableRows("ods.seq_events_rt")).hasSize(4); // Tier 1 numericLookback=5 picks up seq_no=107

            // Verify Kafka explicit sslEndpointIdentificationAlgorithm=null is preserved
            IngestionTask kafkaTask = new IngestionTask();
            kafkaTask.setId(203L);
            kafkaTask.setName("kafka_ssl_null");
            kafkaTask.setSourceType("kafka");
            kafkaTask.setSourceConfig(objectMapper.valueToTree(Map.of(
                "bootstrapServers", "localhost:9092",
                "topic", "orders_topic",
                "sslEndpointIdentificationAlgorithm", "https"
            )));
            kafkaTask.setTableMapping(objectMapper.valueToTree(List.of(Map.of("source", "orders_topic", "target", "ods.kafka_orders"))));
            IngestionRealtimeState kafkaState = new IngestionRealtimeState();
            kafkaState.setId(2L);
            kafkaState.setTaskId(203L);
            kafkaState.setMode(RealtimeIngestionRunner.MODE_KAFKA_STREAM);
            kafkaState.setStatus(RealtimeIngestionRunner.STATUS_RUNNING);
            kafkaState.setIntervalSeconds(2);
            kafkaState.setProcessedRows(0L);
            Map<String, Object> kafkaStateCfg = new LinkedHashMap<>();
            kafkaStateCfg.put("sslEndpointIdentificationAlgorithm", null);
            kafkaState.setConfigJson(objectMapper.valueToTree(kafkaStateCfg));
            when(stateRepo.findByTaskId(203L)).thenReturn(Optional.of(kafkaState));
            when(taskRepo.findById(203L)).thenReturn(Optional.of(kafkaTask));
            when(kafka.pullBatch(any())).thenReturn(
                new KafkaIngestionService.KafkaPullResult(true, 203L, "orders_topic", "ods.kafka_orders", 0, 0, 0, Map.of(), 1L, null, null)
            );

            runner.triggerOnce(203L);
            ArgumentCaptor<KafkaIngestionService.KafkaPullRequest> kafkaCaptor =
                ArgumentCaptor.forClass(KafkaIngestionService.KafkaPullRequest.class);
            verify(kafka).pullBatch(kafkaCaptor.capture());
            assertThat(kafkaCaptor.getValue().connection().sslEndpointIdentificationAlgorithm()).isNull();
        }
    }

    @Test
    void compositeKeyColumnsRequireExplicitSinglePrimaryKeyAndRejectInvalidNumericOrBatchLimits() {
        IngestionRealtimeStateRepository stateRepo = mock(IngestionRealtimeStateRepository.class);
        IngestionTaskRepository taskRepo = mock(IngestionTaskRepository.class);
        KafkaIngestionService kafka = mock(KafkaIngestionService.class);
        IngestionSourceResolver resolver = mock(IngestionSourceResolver.class);
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        InMemoryOdsWriter ods = new InMemoryOdsWriter();

        IngestionTask task = new IngestionTask();
        task.setId(303L);
        task.setName("composite_pk_task");
        task.setSourceType("mysqlreader");
        task.setSourceConfig(objectMapper.valueToTree(Map.of(
            "sourceTable", "orders",
            "sourceJdbcUrl", "jdbc:mysql://localhost:3306/app"
        )));
        task.setTableMapping(objectMapper.valueToTree(List.of(Map.of("source", "orders", "target", "ods.orders_rt"))));
        task.setSyncConfig(objectMapper.valueToTree(Map.of(
            "incrementalColumn", "updated_at",
            "incrementalType", "datetime",
            "incrementalPolicy", Map.of(
                "strategy", "bounded_replay",
                "sourceContractConfirmed", true,
                "keyColumns", List.of("tenant_id", "id"),
                "lookbackSeconds", 60
            )
        )));
        when(taskRepo.findById(303L)).thenReturn(Optional.of(task));
        when(stateRepo.findByTaskId(303L)).thenReturn(Optional.empty());
        when(stateRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        RealtimeIngestionRunner runner = new RealtimeIngestionRunner(
            stateRepo, taskRepo, kafka, resolver, metadata, ods, objectMapper
        );

        assertThatThrownBy(() ->
            runner.startTask(303L, new RealtimeIngestionRunner.RealtimeStartRequest(
                RealtimeIngestionRunner.MODE_DB_MICRO_BATCH, 2, null, Map.of()
            ))
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("仅支持单列主键");

        assertThatThrownBy(() ->
            runner.startTask(303L, new RealtimeIngestionRunner.RealtimeStartRequest(
                RealtimeIngestionRunner.MODE_DB_MICRO_BATCH, 2, null,
                Map.of("primaryKeyColumn", "id", "numericLookback", "-5")
            ))
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("numericLookback");

        assertThatThrownBy(() ->
            runner.startTask(303L, new RealtimeIngestionRunner.RealtimeStartRequest(
                RealtimeIngestionRunner.MODE_DB_MICRO_BATCH, 2, null,
                Map.of("primaryKeyColumn", "id", "keylessMaxBatchSize", 200000)
            ))
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("keylessMaxBatchSize");

        var started = runner.startTask(303L, new RealtimeIngestionRunner.RealtimeStartRequest(
            RealtimeIngestionRunner.MODE_DB_MICRO_BATCH, 2, null,
            Map.of("primaryKeyColumn", "id")
        ));
        assertThat(started.status()).isEqualTo(RealtimeIngestionRunner.STATUS_RUNNING);
    }

    @Test
    void mysqlJdbcUrlUsesBacktickIdentifierQuotingAndExecutesCleanly() throws Exception {
        String h2MysqlUrl = "jdbc:h2:mem:rt_mysql_quote_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(h2MysqlUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE orders (id BIGINT PRIMARY KEY, updated_at TIMESTAMP NOT NULL, amount INT)");
            st.execute("INSERT INTO orders VALUES (1, TIMESTAMP '2026-10-01 08:00:00', 100)");
            st.execute("INSERT INTO orders VALUES (2, TIMESTAMP '2026-10-01 08:01:00', 200)");

            List<String> capturedSql = new ArrayList<>();
            InMemoryOdsWriter ods = new InMemoryOdsWriter();
            UUID sourceId = UUID.randomUUID();

            IngestionRealtimeStateRepository stateRepo = mock(IngestionRealtimeStateRepository.class);
            IngestionTaskRepository taskRepo = mock(IngestionTaskRepository.class);
            KafkaIngestionService kafka = mock(KafkaIngestionService.class);
            IngestionSourceResolver resolver = mock(IngestionSourceResolver.class);
            JdbcMetadataService metadata = mock(JdbcMetadataService.class);

            when(resolver.resolveJdbcInfo(sourceId)).thenReturn(
                new JdbcMetadataService.JdbcConnectionInfo("jdbc:mysql://127.0.0.1:3306/erp", "sa", "", null, null, Map.of())
            );
            when(metadata.openConnection(any())).thenAnswer(inv -> {
                Connection real = DriverManager.getConnection(h2MysqlUrl, "sa", "");
                return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[] { Connection.class },
                    (proxy, method, args) -> {
                        if ("prepareStatement".equals(method.getName()) && args != null && args.length > 0 && args[0] instanceof String sql) {
                            capturedSql.add(sql);
                        }
                        return method.invoke(real, args);
                    }
                );
            });
            when(metadata.getTableColumns(any(), any())).thenReturn(List.of());

            IngestionRealtimeState initial = new IngestionRealtimeState();
            initial.setId(9L);
            initial.setTaskId(404L);
            initial.setMode(RealtimeIngestionRunner.MODE_DB_MICRO_BATCH);
            initial.setStatus(RealtimeIngestionRunner.STATUS_RUNNING);
            initial.setIntervalSeconds(2);
            initial.setProcessedRows(0L);
            initial.setConfigJson(objectMapper.valueToTree(Map.of(
                "sourceDataSourceId", sourceId.toString(),
                "sourceTable", "orders",
                "incrementalColumn", "updated_at",
                "primaryKeyColumn", "id",
                "targetTable", "ods.orders_mysql",
                "batchSize", 10
            )));
            AtomicReference<IngestionRealtimeState> store = new AtomicReference<>(initial);
            when(stateRepo.findByTaskId(404L)).thenAnswer(inv -> Optional.of(cloneState(store.get())));
            when(stateRepo.save(any())).thenAnswer(inv -> {
                IngestionRealtimeState saved = cloneState(inv.getArgument(0));
                store.set(saved);
                return cloneState(saved);
            });
            when(taskRepo.findById(anyLong())).thenReturn(Optional.empty());

            RealtimeIngestionRunner runner = new RealtimeIngestionRunner(
                stateRepo, taskRepo, kafka, resolver, metadata, ods, objectMapper
            );

            runner.triggerOnce(404L);
            runner.triggerOnce(404L);

            assertThat(ods.tableRows("ods.orders_mysql")).hasSize(2);
            assertThat(capturedSql).hasSize(2);
            assertThat(capturedSql.get(0))
                .contains("FROM `orders`")
                .contains("ORDER BY `updated_at` ASC, `id` ASC")
                .doesNotContain("\"");
            assertThat(capturedSql.get(1))
                .contains("FROM `orders` WHERE `updated_at` >= ?")
                .doesNotContain("\"");
        }
    }

    private TestHarness createHarness(String dbUrl, InMemoryOdsWriter ods, Map<String, Object> config) throws Exception {
        return createHarness(dbUrl, ods, config, RealtimeIngestionRunner.MAX_BATCH_SIZE);
    }

    private TestHarness createHarness(String dbUrl, InMemoryOdsWriter ods, Map<String, Object> config, int maxBatchSize)
        throws Exception {
        return createHarness(dbUrl, "sa", "", ods, config, maxBatchSize);
    }

    private TestHarness createHarness(
        String dbUrl, String username, String password, InMemoryOdsWriter ods, Map<String, Object> config, int maxBatchSize
    ) throws Exception {
        IngestionRealtimeStateRepository stateRepo = mock(IngestionRealtimeStateRepository.class);
        IngestionTaskRepository taskRepo = mock(IngestionTaskRepository.class);
        KafkaIngestionService kafka = mock(KafkaIngestionService.class);
        IngestionSourceResolver resolver = mock(IngestionSourceResolver.class);
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);

        Map<String, Object> fullConfig = new LinkedHashMap<>(config);
        fullConfig.put("sourceJdbcUrl", dbUrl);
        fullConfig.put("sourceUsername", username);
        fullConfig.put("sourcePassword", password);

        IngestionRealtimeState initial = new IngestionRealtimeState();
        initial.setId(1L);
        initial.setTaskId(101L);
        initial.setMode(RealtimeIngestionRunner.MODE_DB_MICRO_BATCH);
        initial.setStatus(RealtimeIngestionRunner.STATUS_RUNNING);
        initial.setIntervalSeconds(5);
        initial.setProcessedRows(0L);
        initial.setConfigJson(objectMapper.valueToTree(fullConfig));

        AtomicReference<IngestionRealtimeState> store = new AtomicReference<>(initial);
        when(stateRepo.findByTaskId(101L)).thenAnswer(inv -> Optional.of(cloneState(store.get())));
        when(stateRepo.save(any())).thenAnswer(inv -> {
            IngestionRealtimeState saved = cloneState(inv.getArgument(0));
            store.set(saved);
            return cloneState(saved);
        });
        when(taskRepo.findById(anyLong())).thenReturn(Optional.empty());
        when(metadata.openConnection(any())).thenAnswer(inv -> DriverManager.getConnection(dbUrl, username, password));
        when(metadata.getTableColumns(any(), any())).thenReturn(List.of());

        RealtimeIngestionRunner runner = new RealtimeIngestionRunner(
            stateRepo, taskRepo, kafka, resolver, metadata, ods, objectMapper, maxBatchSize
        );
        return new TestHarness(runner, store, stateRepo, taskRepo, kafka, resolver, metadata, ods, maxBatchSize);
    }

    private IngestionRealtimeState cloneState(IngestionRealtimeState src) {
        IngestionRealtimeState copy = new IngestionRealtimeState();
        copy.setId(src.getId());
        copy.setTaskId(src.getTaskId());
        copy.setMode(src.getMode());
        copy.setStatus(src.getStatus());
        copy.setIntervalSeconds(src.getIntervalSeconds());
        copy.setCheckpointValue(src.getCheckpointValue());
        copy.setProcessedRows(src.getProcessedRows());
        copy.setLastSyncAt(src.getLastSyncAt());
        copy.setLastError(src.getLastError());
        copy.setConfigJson(src.getConfigJson() == null ? null : src.getConfigJson().deepCopy());
        copy.setUpdatedAt(src.getUpdatedAt());
        return copy;
    }

    private final class TestHarness {
        final RealtimeIngestionRunner runner;
        final AtomicReference<IngestionRealtimeState> state;
        final IngestionRealtimeStateRepository stateRepo;
        final IngestionTaskRepository taskRepo;
        final KafkaIngestionService kafka;
        final IngestionSourceResolver resolver;
        final JdbcMetadataService metadata;
        final InMemoryOdsWriter ods;
        final int maxBatchSize;

        TestHarness(
            RealtimeIngestionRunner runner,
            AtomicReference<IngestionRealtimeState> state,
            IngestionRealtimeStateRepository stateRepo,
            IngestionTaskRepository taskRepo,
            KafkaIngestionService kafka,
            IngestionSourceResolver resolver,
            JdbcMetadataService metadata,
            InMemoryOdsWriter ods,
            int maxBatchSize
        ) {
            this.runner = runner;
            this.state = state;
            this.stateRepo = stateRepo;
            this.taskRepo = taskRepo;
            this.kafka = kafka;
            this.resolver = resolver;
            this.metadata = metadata;
            this.ods = ods;
            this.maxBatchSize = maxBatchSize;
        }

        RealtimeIngestionRunner rebuildRunner() {
            return new RealtimeIngestionRunner(
                stateRepo, taskRepo, kafka, resolver, metadata, ods, objectMapper, maxBatchSize
            );
        }
    }

    /**
     * In-memory ODS writer enforcing the exact conflict semantics of {@link ManagedOdsTableWriter}
     * ({@code DO_UPDATE} / {@code DO_NOTHING}) and supporting failure injection for disconnect tests.
     */
    private static final class InMemoryOdsWriter extends ManagedOdsTableWriter {
        final Map<String, Map<String, Map<String, Object>>> tables = new ConcurrentHashMap<>();
        final AtomicInteger failNextWrites = new AtomicInteger(0);
        Callable<Void> afterNextWrite;
        volatile List<String> lastConflictCols = List.of();
        volatile ConflictMode lastConflictMode = ConflictMode.NONE;

        InMemoryOdsWriter() {
            super(null, null, null);
        }

        @Override
        public long writeRows(
            UUID targetDataSourceId,
            String rawTargetTable,
            List<ColumnDef> columns,
            List<List<Object>> rows,
            boolean truncateFirst,
            List<String> conflictColumns,
            ConflictMode conflictMode
        ) throws Exception {
            if (failNextWrites.getAndUpdate(v -> Math.max(0, v - 1)) > 0) {
                throw new IllegalStateException("simulated_ods_disconnect");
            }
            TableRef ref = parseAndValidateTarget(rawTargetTable);
            String tableKey = ref.displayName();
            lastConflictCols = conflictColumns == null ? List.of() : List.copyOf(conflictColumns);
            lastConflictMode = conflictMode == null ? ConflictMode.NONE : conflictMode;
            Map<String, Map<String, Object>> store = tables.computeIfAbsent(tableKey, k -> new LinkedHashMap<>());
            if (truncateFirst) {
                store.clear();
            }
            long written = 0L;
            for (List<Object> row : rows) {
                Map<String, Object> record = new LinkedHashMap<>();
                for (int i = 0; i < columns.size(); i++) {
                    record.put(columns.get(i).name().toLowerCase(Locale.ROOT), row.get(i));
                }
                if (lastConflictMode == ConflictMode.NONE || lastConflictCols.isEmpty()) {
                    store.put(UUID.randomUUID().toString(), record);
                    written++;
                } else {
                    StringBuilder keyBuilder = new StringBuilder();
                    for (String col : lastConflictCols) {
                        keyBuilder.append(col).append('=').append(record.get(col.toLowerCase(Locale.ROOT))).append('|');
                    }
                    String key = keyBuilder.toString();
                    if (lastConflictMode == ConflictMode.DO_NOTHING) {
                        if (!store.containsKey(key)) {
                            store.put(key, record);
                            written++;
                        }
                    } else {
                        store.put(key, record);
                        written++;
                    }
                }
            }
            if (afterNextWrite != null) {
                Callable<Void> callback = afterNextWrite;
                afterNextWrite = null;
                callback.call();
            }
            return written;
        }

        List<Map<String, Object>> tableRows(String table) {
            return new ArrayList<>(tables.getOrDefault(table.toLowerCase(Locale.ROOT), Map.of()).values());
        }

        List<Object> columnValues(String table, String column) {
            String col = column.toLowerCase(Locale.ROOT);
            return tableRows(table).stream().map(r -> r.get(col)).toList();
        }

        Map<String, Object> rowByColumn(String table, String column, Object value) {
            String col = column.toLowerCase(Locale.ROOT);
            return tableRows(table).stream()
                .filter(r -> Objects.equals(r.get(col), value))
                .findFirst()
                .orElseThrow();
        }
    }
}
