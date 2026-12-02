package com.yuzhi.dts.ingestion.service.etl.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionRealtimeState;
import com.yuzhi.dts.ingestion.repository.IngestionRealtimeStateRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter;
import com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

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

            // Run 5 micro-batches (2 + 2 + 2 + 2 + 1 = 9 rows), plus 1 empty poll
            for (int i = 0; i < 6; i++) {
                harness.runner.triggerOnce(101L);
            }

            assertThat(ods.tableRows("ods.events_rt")).hasSize(9);
            assertThat(ods.columnValues("ods.events_rt", "id")).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L);
            assertThat(harness.state.get().getProcessedRows()).isEqualTo(9L);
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

    private TestHarness createHarness(String dbUrl, InMemoryOdsWriter ods, Map<String, Object> config) throws Exception {
        IngestionRealtimeStateRepository stateRepo = mock(IngestionRealtimeStateRepository.class);
        IngestionTaskRepository taskRepo = mock(IngestionTaskRepository.class);
        KafkaIngestionService kafka = mock(KafkaIngestionService.class);
        IngestionSourceResolver resolver = mock(IngestionSourceResolver.class);
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);

        Map<String, Object> fullConfig = new LinkedHashMap<>(config);
        fullConfig.put("sourceJdbcUrl", dbUrl);
        fullConfig.put("sourceUsername", "sa");
        fullConfig.put("sourcePassword", "");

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
        when(metadata.openConnection(any())).thenAnswer(inv -> DriverManager.getConnection(dbUrl, "sa", ""));
        when(metadata.getTableColumns(any(), any())).thenReturn(List.of());

        RealtimeIngestionRunner runner = new RealtimeIngestionRunner(
            stateRepo, taskRepo, kafka, resolver, metadata, ods, objectMapper
        );
        return new TestHarness(runner, store, stateRepo, taskRepo, kafka, resolver, metadata, ods);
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

        TestHarness(
            RealtimeIngestionRunner runner,
            AtomicReference<IngestionRealtimeState> state,
            IngestionRealtimeStateRepository stateRepo,
            IngestionTaskRepository taskRepo,
            KafkaIngestionService kafka,
            IngestionSourceResolver resolver,
            JdbcMetadataService metadata,
            InMemoryOdsWriter ods
        ) {
            this.runner = runner;
            this.state = state;
            this.stateRepo = stateRepo;
            this.taskRepo = taskRepo;
            this.kafka = kafka;
            this.resolver = resolver;
            this.metadata = metadata;
            this.ods = ods;
        }

        RealtimeIngestionRunner rebuildRunner() {
            return new RealtimeIngestionRunner(stateRepo, taskRepo, kafka, resolver, metadata, ods, objectMapper);
        }
    }

    /**
     * In-memory ODS writer enforcing the exact conflict semantics of {@link ManagedOdsTableWriter}
     * ({@code DO_UPDATE} / {@code DO_NOTHING}) and supporting failure injection for disconnect tests.
     */
    private static final class InMemoryOdsWriter extends ManagedOdsTableWriter {
        final Map<String, Map<String, Map<String, Object>>> tables = new ConcurrentHashMap<>();
        final AtomicInteger failNextWrites = new AtomicInteger(0);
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
            return written;
        }

        List<Map<String, Object>> tableRows(String table) {
            return new ArrayList<>(tables.getOrDefault(table.toLowerCase(Locale.ROOT), Map.of()).values());
        }

        List<Object> columnValues(String table, String column) {
            String col = column.toLowerCase(Locale.ROOT);
            return tableRows(table).stream().map(r -> r.get(col)).toList();
        }
    }
}
