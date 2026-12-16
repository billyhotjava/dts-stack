package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.InfraSecurityProperties;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

/** Opt-in local measurement. Generates every sample in memory and removes only its own schema and test directory. */
@EnabledIfEnvironmentVariable(named = "RES_BENCHMARK", matches = "true")
@EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
class ResLandingPerformanceTest {
    private static final int FILES = 25;
    private static final int ROWS = 6001;
    private static final String ACTOR = "res-benchmark";
    private final String schema = "res_bench_" + UUID.randomUUID().toString().replace("-", "");
    private final String table = schema + ".ods_wind_res_series";
    private final UUID model = UUID.randomUUID(), plan = UUID.randomUUID();
    private final UUID source = UUID.randomUUID(), batch = UUID.randomUUID();
    private final ObjectMapper mapper = new ObjectMapper();
    @TempDir Path dir;
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private FileUploadService files;
    private ResLandingService landing;
    private ResQualityService quality;
    private ResSeriesQueryService series;
    private ResCatalogService catalog;

    @BeforeEach
    void prepareBenchmark() throws Exception {
        var data = new DriverManagerDataSource(System.getenv("RES_TEST_JDBC_URL"));
        new JdbcTemplate(data).execute("CREATE SCHEMA " + schema);
        data.setSchema(schema);
        db = new JdbcTemplate(data);
        for (String name : List.of("01_wind_res_case_revision", "02_wind_res_batch", "03_wind_res_revisions",
                "04_wind_res_quality", "05_wind_res_screen", "06_wind_res_models")) {
            var migration = new SpringLiquibase();
            migration.setDataSource(data);
            migration.setDefaultSchema(schema);
            migration.setChangeLog("classpath:config/liquibase/changelog/20261216_" + name + ".xml");
            migration.afterPropertiesSet();
        }
        db.execute(Files.readString(Path.of("src/main/resources/wind/ddl/ods_wind_res_series.RES-01.sql")));
        db.update("INSERT INTO wind_res_project_target VALUES (?,?,?,?,?,?,?)", model, "合成测试", source, table, model, plan, "验收");
        tx = new TransactionTemplate(new DataSourceTransactionManager(data));
        var cases = new ResCaseService(db, tx.getTransactionManager());
        var security = new InfraSecurityProperties();
        security.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
        security.setKeyVersion("v1");
        var crypto = new InfraSettingsCryptoService(security);
        crypto.init();
        var settings = mock(IngestionSettingsService.class);
        when(settings.getSettings(any())).thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of("jobDir", dir.toString())));
        var addax = mock(AddaxProperties.class);
        when(addax.getJobDir()).thenReturn(dir.toString());
        files = new FileUploadService(addax, settings, mock(CsvParseService.class), crypto);
        var targets = mock(ManagedOdsTableWriter.class);
        when(targets.parseAndValidateTarget(any())).thenCallRealMethod();
        when(targets.openTargetConnection(source)).thenAnswer(call -> data.getConnection());
        landing = new ResLandingService(db, files, targets, cases);
        quality = new ResQualityService(db, files, targets, new FileSourceRowService(files, mock(CsvParseService.class)));
        series = new ResSeriesQueryService(db, cases, targets);
        catalog = new ResCatalogService(db, cases, mapper);
    }

    @AfterEach
    void dropBenchmarkSchema() {
        if (db != null) db.execute("DROP SCHEMA " + schema + " CASCADE");
    }

    private byte[] syntheticSeries(int seed) {
        var vars = ResFileParser.variables().stream().filter(v -> !v.field().isEmpty()).toList();
        assertThat(vars.getFirst().code()).isEqualTo("Time");
        String[] values = IntStream.range(0, 1000).mapToObj(i -> "1." + (1000 + i) + "E+01").toArray(String[]::new);
        var text = new StringBuilder(ROWS * 2100).append('\n')
            .append(vars.stream().map(ResFileParser.Variable::code).collect(Collectors.joining("\t"))).append('\n')
            .append(vars.stream().map(ResFileParser.Variable::unit).collect(Collectors.joining("\t"))).append('\n');
        for (int row = 0; row < ROWS; row++) {
            text.append(BigDecimal.valueOf(500 + row, 1).toPlainString());
            for (int i = 1; i < vars.size(); i++) {
                int index = (seed * 31 + row * 17 + i * 13) % values.length;
                text.append('\t').append(i == 2 ? "0.0000E+00" : values[index]);
            }
            text.append('\n');
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private IngestionTask uploadSeries(int taskId, int caseNumber, byte[] content) {
        return uploadSeries(taskId, "synthetic_" + caseNumber, content);
    }

    private IngestionTask uploadSeries(int taskId, String name, byte[] content) {
        var result = files.handleUploadAndParse(new MockMultipartFile("file", name + ".RES", "text/plain", content), 20, null, null);
        var task = new IngestionTask();
        task.setId((long) taskId);
        task.setCreatedBy(ACTOR);
        var config = mapper.createObjectNode().put("_fileType", "res").put("_originalName", name + ".RES")
            .put("_fileId", result.fileId()).put("_fileHash", result.fileHash());
        config.set("_fileColumns", mapper.valueToTree(result.columns()));
        config.putObject("_fileLanding").put("mode", "RES_APPEND").put("loadMode", "append").put("writeMode", "APPEND")
            .put("targetDataSourceId", source.toString()).put("targetTable", table);
        var spec = config.putObject("_resCase").put("modelId", model.toString()).put("planId", plan.toString())
            .put("projectId", model.toString()).put("caseKey", name).put("templateVersion", "RES-01")
            .put("dictionaryVersion", "RES-01-v1").put("batchId", batch.toString());
        spec.putObject("coverage").put("source", "MANUAL").put("confirmed", true).put("startTimeS", "50.0")
            .put("endTimeS", "650.0").put("expectedRows", ROWS);
        spec.putObject("review").put("condition", name.startsWith("synthetic_") ? "合成工况" : "")
            .putObject("annotations");
        task.setSourceConfig(config);
        task.setClassificationSeal(mapper.createObjectNode().put("fileId", result.fileId()).put("fileChecksum", result.fileHash())
            .put("fileSubjectKey", "ingestion-upload:" + result.fileId()).put("fileFloor", "INTERNAL"));
        var destination = mapper.createObjectNode().put("targetDataSourceId", source.toString());
        destination.putArray("table").add(table);
        task.setDestinationConfig(destination);
        return task;
    }

    @Test
    void measureSerialLandingAndVerifyPreviousRevision() throws Exception {
        var memory = ManagementFactory.getMemoryMXBean();
        var peak = new AtomicLong();
        var revisions = new UUID[FILES];
        long upload = 0, register = 0, write = 0;
        try (var sampler = Executors.newSingleThreadScheduledExecutor()) {
            sampler.scheduleAtFixedRate(() -> peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max),
                0, 5, TimeUnit.MILLISECONDS);
            for (int i = 0; i < FILES; i++) {
                byte[] content = syntheticSeries(i + 1);
                if (i == 0) {
                    long baseline = memory.getHeapMemoryUsage().getUsed();
                    peak.set(baseline);
                    long start = System.nanoTime();
                    assertThat(ResFileParser.parse(content, "synthetic.RES", 20).profile().rowCount()).isEqualTo(ROWS);
                    System.out.printf("RES-BENCH bytes=%d parseMs=%.2f heapLimit=%d parseStartHeap=%d parsePeakHeap=%d%n",
                        content.length, (System.nanoTime() - start) / 1e6, memory.getHeapMemoryUsage().getMax(), baseline, peak.get());
                }
                long begin = System.nanoTime();
                var task = uploadSeries(i + 1, i + 1, content);
                long uploaded = System.nanoTime();
                tx.executeWithoutResult(status -> landing.register(task));
                long registered = System.nanoTime();
                int count = landing.execute(task, 7001L + i);
                long finished = System.nanoTime();
                assertThat(count).isEqualTo(ROWS);
                revisions[i] = UUID.fromString(task.getSourceConfig().at("/_resCase/revisionId").asText());
                upload += uploaded - begin;
                register += registered - uploaded;
                write += finished - registered;
                System.out.printf("RES-BENCH n=%d uploadMs=%.2f registerMs=%.2f writeMs=%.2f heapPeak=%d%n",
                    i + 1, (uploaded - begin) / 1e6, (registered - uploaded) / 1e6, (finished - registered) / 1e6, peak.get());
            }
            sampler.shutdown();
        }
        assertThat(db.queryForObject("SELECT count(*) FROM " + table, Integer.class)).isEqualTo(FILES * ROWS);
        assertThat(db.queryForObject("SELECT count(*) FROM wind_res_effective_revision WHERE batch_id=?", Integer.class, batch)).isEqualTo(FILES);
        long bytes = db.queryForObject("SELECT pg_total_relation_size(?::regclass)", Long.class, table);
        System.out.printf("RES-BENCH rows=%d relationBytes=%d uploadMs=%.2f registerMs=%.2f writeMs=%.2f totalMs=%.2f writeRowsPerS=%.1f totalRowsPerS=%.1f%n",
            FILES * ROWS, bytes, upload / 1e6, register / 1e6, write / 1e6, (upload + register + write) / 1e6,
            FILES * ROWS * 1e9 / write, FILES * ROWS * 1e9 / (upload + register + write));
        assertThat(bytes).isLessThan(500_000_000L);
        var query = new ResSeriesQueryService.Query(source, table, List.of(revisions[0], revisions[1]), List.of(1L, 2L),
            List.of("Wind1VelX", "RtSpeed", "GenPwr"), "50.0", "650.0", ResSeriesQueryService.Mode.SERIES, null, 2000);
        long start = System.nanoTime();
        var result = series.query(query);
        long first = System.nanoTime() - start;
        assertThat(result.stats()).hasSize(6).allMatch(s -> s.count() == ROWS);
        long[] times = new long[20];
        for (int i = 0; i < times.length; i++) {
            start = System.nanoTime();
            series.query(query);
            times[i] = System.nanoTime() - start;
        }
        Arrays.sort(times);
        System.out.printf("RES-BENCH firstQueryMs=%.2f repeated20P95Ms=%.2f%n", first / 1e6, times[18] / 1e6);
        verifyInterruptedRevision(revisions[0]);
        assertThat(series.query(query).stats()).isEqualTo(result.stats());
        assertThat(series.export(query).rowCount()).isEqualTo(2 * ROWS);
        System.out.println("RES-BENCH cancellation, transactional rollback, retained source, review, previous stats and export passed");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_SCREEN_VERIFY_DIR", matches = ".+")
    void verifyScreenWithThe25ResFiles() throws Exception {
        List<Path> samples;
        try (var entries = Files.list(Path.of(System.getenv("RES_SCREEN_VERIFY_DIR")))) {
            samples = entries.filter(p -> p.getFileName().toString().endsWith(".res")).sorted().toList();
        }
        assertThat(samples).hasSize(FILES);
        for (int i = 0; i < samples.size(); i++) {
            var path = samples.get(i);
            String filename = path.getFileName().toString();
            var task = uploadSeries(i + 1, filename.substring(0, filename.length() - 4), Files.readAllBytes(path));
            tx.executeWithoutResult(status -> landing.register(task));
            assertThat(landing.execute(task, 8001L + i)).isEqualTo(ROWS);
        }
        assertThat(db.queryForObject("SELECT count(*) FROM " + table, Long.class)).isEqualTo(150025L);
        assertThat(db.queryForObject("SELECT count(*) FROM dws_wind_res_revision_channel_stats", Long.class)).isEqualTo(4725L);
        var resolved = catalog.list(source, table);
        var items = resolved.path("items");
        assertThat(items.size()).isEqualTo(25);
        assertThat(java.util.stream.StreamSupport.stream(items.spliterator(), false).mapToInt(item -> item.path("rows").asInt()).sum()).isEqualTo(150025);
        assertThat(java.util.stream.StreamSupport.stream(items.spliterator(), false).mapToInt(item -> item.at("/summary/allZeroChannels").asInt()).sum()).isEqualTo(77);
        var first = items.get(10);
        var second = items.get(12);
        var request = new ResSeriesQueryService.Query(source, table,
            List.of(UUID.fromString(first.path("revisionId").asText()), UUID.fromString(second.path("revisionId").asText())),
            List.of(first.path("taskId").asLong(), second.path("taskId").asLong()),
            List.of("Wind1VelX", "GenPwr", "RtSpeed", "TwrBsMyt"), "50.0", "650.0",
            ResSeriesQueryService.Mode.SERIES, new ResSeriesQueryService.Page(100, null), 800);
        var window = series.query(request);
        assertThat(window.stats()).hasSize(8).allMatch(stat -> stat.count() == ROWS);
        for (var item : List.of(first, second)) {
            var revision = UUID.fromString(item.path("revisionId").asText());
            var peak = window.stats().stream().filter(s -> s.revisionId().equals(revision) && s.variable().equals("TwrBsMyt"))
                .findFirst().orElseThrow().peak();
            assertThat(Math.abs(peak.value())).isEqualTo(item.at("/summary/channels/TwrBsMyt/absolutePeak").asDouble());
            var raw = quality.source(item.path("taskId").asLong(), revision, peak.sourceLine(), "TwrBsMyt");
            assertThat(Double.parseDouble(raw.raw())).isEqualTo(peak.value());
        }
        assertThat(first.at("/summary/channels/TwrBsMyt/absolutePeak").asDouble()).isEqualTo(58120);
        assertThat(second.at("/summary/channels/TwrBsMyt/absolutePeak").asDouble()).isEqualTo(41210);
        assertThat(series.export(request).rowCount()).isEqualTo(12002);
        String destination = System.getenv("RES_SCREEN_VERIFY_OUTPUT");
        if (destination != null) {
            mapper.writeValue(Path.of(destination).toFile(), Map.of("source", source, "table", table,
                "catalog", resolved, "selected", List.of(first, second), "window", window));
        }
    }

    private void verifyInterruptedRevision(UUID first) {
        var original = quality.source(1, first, 4, "Wind1VelX");
        var review = quality.review(1, first, ACTOR, new ResQualityService.Review(
            "Q06", "Wind1VelY", 4, "ACKNOWLEDGED", "合成测试的恒零通道"));
        var caseId = db.queryForObject("SELECT case_id FROM wind_res_case_revision WHERE revision_id=?", UUID.class, first);
        for (int id : List.of(26, 27)) {
            var next = uploadSeries(id, 1, syntheticSeries(id));
            ((ObjectNode) next.getSourceConfig().get("_resCase")).put("caseId", caseId.toString())
                .put("expectedCurrentRevisionId", first.toString());
            tx.executeWithoutResult(status -> landing.register(next));
            if (id == 26) {
                landing.cancel(id);
                assertThatThrownBy(() -> landing.requireAccepted(id)).hasMessageContaining("RES_REVISION_NOT_ACCEPTED");
            } else {
                db.execute("ALTER TABLE " + table + " ADD CHECK (_dts_execution_id<>7027 OR source_line<3004)");
                assertThatThrownBy(() -> landing.execute(next, 7027)).hasMessageContaining("RES_WRITE_FAILED");
            }
        }
        assertThat(db.queryForList("SELECT status FROM wind_res_case_revision WHERE case_id=? ORDER BY revision_no", String.class, caseId))
            .containsExactly("EFFECTIVE", "CANCELLED", "FAILED");
        assertThat(db.queryForObject("SELECT count(*) FROM " + table + " WHERE _dts_task_id IN (26,27)", Integer.class)).isZero();
        assertThat(quality.source(1, first, 4, "Wind1VelX")).isEqualTo(original);
        assertThat(db.queryForObject("SELECT count(*) FROM wind_res_quality_review WHERE revision_id=? AND id=?", Integer.class, first, review.id()))
            .isOne();
    }
}
