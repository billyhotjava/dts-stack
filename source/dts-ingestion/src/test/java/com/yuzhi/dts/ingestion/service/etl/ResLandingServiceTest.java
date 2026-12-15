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
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

class ResLandingServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID target = UUID.randomUUID();
    private final String schema = "res_test_" + UUID.randomUUID().toString().replace("-", "");
    private final String table = schema + ".ods_wind_res_series";
    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private ResLandingService service;
    private FileUploadService files;
    @TempDir Path dir;

    @Test
    void rejectsGapsWrongBoundsAndColumnSubstitution() throws Exception {
        var profile = ResFileParser.parse(ResFileParserTest.sample("50", "50.2"), "case.res", 0).profile();
        var config = config(2);
        assertThatThrownBy(() -> ResSeriesWriter.checkProfile(profile, config)).hasMessageContaining("COVERAGE_UNCONFIRMED");
        var valid = ResFileParser.parse(ResFileParserTest.sample("50", "50.1"), "case.res", 0);
        assertThatThrownBy(() -> ResSeriesWriter.checkProfile(valid.profile(), config)).hasMessageContaining("TARGET_SCHEMA_MISMATCH");
        config.set("_fileColumns", mapper.valueToTree(valid.columns()));
        ResSeriesWriter.checkProfile(valid.profile(), config);
        ((ObjectNode) config.at("/_resCase/coverage")).put("endTimeS", "650");
        assertThatThrownBy(() -> ResSeriesWriter.checkProfile(valid.profile(), config)).hasMessageContaining("COVERAGE_UNCONFIRMED");
    }

    private ObjectNode config(int count) {
        var config = mapper.createObjectNode().put("_fileType", "res").put("_originalName", "case_A.RES");
        config.putObject("_fileLanding").put("mode", "RES_APPEND").put("loadMode", "append").put("writeMode", "APPEND")
            .put("targetDataSourceId", target.toString()).put("targetTable", table);
        var spec = config.putObject("_resCase").put("caseKey", "case_A").put("templateVersion", "RES-01")
            .put("dictionaryVersion", "RES-01-v1").put("revisionId", "untrusted");
        spec.putObject("coverage").put("source", "MANUAL").put("confirmed", true).put("startTimeS", "50.0")
            .put("endTimeS", BigDecimal.valueOf(499L + count, 1).toPlainString()).put("expectedRows", count);
        spec.putObject("review").put("condition", "测试工况").putObject("annotations");
        return config;
    }

    private void setupDatabase() throws Exception {
        String url = System.getenv("RES_TEST_JDBC_URL");
        var data = new DriverManagerDataSource(url);
        new JdbcTemplate(data).execute("CREATE SCHEMA " + schema);
        data.setSchema(schema);
        jdbc = new JdbcTemplate(data);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(data));
        String ddl = Files.readString(Path.of("src/main/resources/wind/ddl/ods_wind_res_series.RES-01.sql"));
        for (int i = 0; i < 2; i++) {
            var migration = new SpringLiquibase();
            migration.setDataSource(data);
            migration.setDefaultSchema(schema);
            migration.setChangeLog("classpath:config/liquibase/changelog/20261216_01_wind_res_case_revision.xml");
            migration.afterPropertiesSet();
            migration.setChangeLog("classpath:config/liquibase/changelog/20261216_02_wind_res_batch.xml");
            migration.afterPropertiesSet();
            jdbc.execute(ddl);
        }
        var props = new InfraSecurityProperties();
        props.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
        props.setKeyVersion("v1");
        var crypto = new InfraSettingsCryptoService(props);
        crypto.init();
        var settings = mock(IngestionSettingsService.class);
        when(settings.getSettings(any())).thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of("jobDir", dir.toString())));
        var addax = mock(AddaxProperties.class);
        when(addax.getJobDir()).thenReturn(dir.toString());
        files = new FileUploadService(addax, settings, mock(CsvParseService.class), crypto);
        var targets = mock(ManagedOdsTableWriter.class);
        when(targets.parseAndValidateTarget(any())).thenCallRealMethod();
        when(targets.openTargetConnection(target)).thenAnswer(call -> data.getConnection());
        service = new ResLandingService(jdbc, files, targets);
    }

    @AfterEach void cleanup() {
        if (jdbc != null) jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
    }

    private IngestionTask task(long id, int rows) throws Exception {
        var times = IntStream.range(0, rows).mapToObj(i -> BigDecimal.valueOf(500 + i, 1).toPlainString()).toArray(String[]::new);
        var result = files.handleUploadAndParse(new MockMultipartFile("file", "case_A.RES", "text/plain",
            ResFileParserTest.sample(times)), 2, null, null);
        var task = new IngestionTask();
        task.setId(id);
        task.setCreatedBy("tester");
        ObjectNode source = config(rows).put("_fileId", result.fileId()).put("_fileHash", result.fileHash());
        source.set("_fileColumns", mapper.valueToTree(result.columns()));
        task.setSourceConfig(source);
        task.setClassificationSeal(mapper.createObjectNode().put("fileId", result.fileId()).put("fileChecksum", result.fileHash())
            .put("fileSubjectKey", "ingestion-upload:" + result.fileId()).put("fileFloor", "INTERNAL"));
        var dest = mapper.createObjectNode().put("targetDataSourceId", target.toString());
        dest.putArray("table").add(table);
        task.setDestinationConfig(dest);
        return task;
    }

    private void register(IngestionTask task) {
        transaction.executeWithoutResult(status -> service.register(task));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void retriesOneOfTwentyFiveWithoutRewritingSuccessfulSiblings() throws Exception {
        setupDatabase();
        jdbc.execute("CREATE TABLE ingestion_task (id bigint primary key, status text)");
        jdbc.execute("CREATE TABLE ingestion_execution (id bigint primary key, task_id bigint, status text, created_at timestamptz default clock_timestamp())");
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT fail_one CHECK (_dts_execution_id <> 113)");
        UUID batch = UUID.randomUUID();
        IngestionTask failed = null;
        int total = 0;
        for (int i = 1; i <= 25; i++) {
            var current = task(i, i+1);
            ((ObjectNode) current.getSourceConfig().path("_resCase")).put("batchId", batch.toString()).put("caseKey", "case_" + i);
            register(current);
            jdbc.update("INSERT INTO ingestion_task VALUES (?, 'active')", i);
            jdbc.update("INSERT INTO ingestion_execution VALUES (?, ?, ?)", 100+i, i, i == 13 ? "failed" : "success");
            if (i == 13) {
                failed = current;
                assertThatThrownBy(() -> service.execute(current, 113)).hasMessageContaining("RES_WRITE_FAILED");
            } else {
                total += service.execute(current, 100+i);
            }
        }
        assertThat(service.batch(batch, "another-user")).isEmpty();
        var items = service.batch(batch, "tester");
        assertThat(items).hasSize(25);
        assertThat(items.stream().filter(item -> item.state().equals("VERIFIED"))).hasSize(24);
        assertThat(items.get(12).state()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE _dts_batch_id=?", Integer.class, batch)).isEqualTo(total);
        var retry = failed;
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> service.prepareRetry(retry, 112)))
            .hasMessageContaining("RES_RETRY_BLOCKED");
        transaction.executeWithoutResult(tx -> service.prepareRetry(retry, 113));
        jdbc.update("INSERT INTO ingestion_execution VALUES (213,13,'success')");
        assertThat(service.execute(retry, 213)).isEqualTo(14);
        assertThat(service.batch(batch, "tester")).allMatch(item -> item.state().equals("VERIFIED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE _dts_execution_id<>213", Integer.class)).isEqualTo(total);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE _dts_execution_id=213 AND _dts_task_id=13",
            Integer.class)).isEqualTo(14);
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> service.prepareRetry(retry, 213)))
            .hasMessageContaining("RES_RETRY_BLOCKED");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void isolatesMismatchedEvidenceAndDoesNotTurnAnUnknownOutcomeIntoRetry() throws Exception {
        setupDatabase();
        var item = task(9, 4);
        register(item);
        service.execute(item, 19);
        jdbc.update("UPDATE wind_res_case_revision SET status='RUNNING' WHERE task_id=9");
        jdbc.update("UPDATE " + table + " SET _dts_file_sha256=repeat('a',64) WHERE source_line=4");
        assertThat(transaction.execute(tx -> service.reconcile(item, 19, true)).state()).isEqualTo("ISOLATED");
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> service.prepareRetry(item, 19)))
            .hasMessageContaining("RES_RETRY_BLOCKED");
        jdbc.execute("DELETE FROM " + table);
        assertThat(transaction.execute(tx -> service.reconcile(item, 19, false)).state()).isEqualTo("VERIFYING");
        assertThat(transaction.execute(tx -> service.reconcile(item, 19, true)).state()).isEqualTo("FAILED");
        transaction.executeWithoutResult(tx -> service.prepareRetry(item, 19));
        assertThat(service.execute(item, 20)).isEqualTo(4);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void limitsDeduplicationToOneTargetAndKeepsUncertainCommitsClaimed() throws Exception {
        setupDatabase();
        var original = task(1, 3);
        register(original);
        jdbc.execute("ALTER TABLE wind_res_case_revision ADD CHECK(status <> 'VERIFYING')");
        assertThatThrownBy(() -> service.execute(original, 10)).hasMessageContaining("RES_RECONCILIATION_REQUIRED");
        assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("select status from wind_res_case_revision", String.class)).isEqualTo("RUNNING");
        assertThatThrownBy(() -> service.execute(original, 11)).hasMessageContaining("RES_REVISION_NOT_ACCEPTED");
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> service.prepareRetry(original, 10)))
            .hasMessageContaining("RES_RETRY_BLOCKED");
        var recovered = transaction.execute(tx -> service.reconcile(original, 10, true));
        assertThat(recovered.state()).isEqualTo("VERIFIED");
        assertThat(recovered.rows()).isEqualTo(3);
        assertThat(jdbc.queryForObject("select status from wind_res_case_revision", String.class)).isEqualTo("VERIFIED");
        var renamed = task(2, 3);
        ((ObjectNode) renamed.getSourceConfig()).put("_originalName", "other.res");
        ((ObjectNode) renamed.getSourceConfig().path("_resCase")).put("caseKey", "other");
        assertThatThrownBy(() -> register(renamed)).hasMessageContaining("DUPLICATE_CONTENT");
        assertThat(jdbc.queryForObject("select count(*) from wind_res_case", Integer.class)).isEqualTo(1);
        var acceptance = table + "_accept";
        jdbc.execute(Files.readString(Path.of("src/main/resources/wind/ddl/ods_wind_res_series.RES-01.sql"))
            .replace("ods_wind_res_series", "ods_wind_res_series_accept"));
        ((ObjectNode) renamed.getSourceConfig().path("_fileLanding")).put("targetTable", acceptance);
        ((ObjectNode) renamed.getDestinationConfig()).putArray("table").add(acceptance);
        register(renamed);
        assertThat(jdbc.queryForObject("select count(*) from " + acceptance, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).isEqualTo(3);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void fullFileRoundTripWithReorderedTimeAndNoDuplicateReplay() throws Exception {
        setupDatabase();
        var task = task(1, 6001);
        register(task);
        assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).isZero();
        service.requireAccepted(1);
        assertThat(service.execute(task, 10)).isEqualTo(6001);
        assertThat(jdbc.queryForObject("select status from wind_res_case_revision", String.class)).isEqualTo("VERIFIED");
        assertThat(jdbc.queryForObject("select count(*) from " + table + " where wind1velx=14.2 and time_s=50+(source_line-4)*0.1 "
            + "and _dts_task_id=1 and _dts_execution_id=10", Integer.class)).isEqualTo(6001);
        assertThatThrownBy(() -> service.requireAccepted(1)).hasMessageContaining("RES_REVISION_NOT_ACCEPTED");
        assertThatThrownBy(() -> service.execute(task, 11)).hasMessageContaining("RES_REVISION_NOT_ACCEPTED");
        assertThatThrownBy(() -> register(task(2, 6001))).hasMessageContaining("DUPLICATE_CONTENT");
        assertThatThrownBy(() -> register(task(3, 2))).hasMessageContaining("CASE_ALREADY_EXISTS");
        assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).isEqualTo(6001);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void rollsBackEarlierBatchesAndRejectsSchemaDrift() throws Exception {
        setupDatabase();
        var first = task(1, 260);
        register(first);
        service.cancel(1);
        assertThatThrownBy(() -> service.execute(first, 10)).hasMessageContaining("RES_REVISION_NOT_ACCEPTED");
        var retry = task(2, 260);
        register(retry);
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT fail_second_batch CHECK (source_line < 155)");
        assertThatThrownBy(() -> service.execute(retry, 11)).hasMessageContaining("RES_WRITE_FAILED");
        assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select status from wind_res_case_revision where task_id=2", String.class)).isEqualTo("FAILED");
        jdbc.execute("ALTER TABLE " + table + " DROP CONSTRAINT fail_second_batch");
        var corrected = task(3, 260);
        register(corrected);
        assertThat(service.execute(corrected, 12)).isEqualTo(260);
        assertThatThrownBy(() -> jdbc.execute("UPDATE " + table + " SET time_s=50 WHERE source_line=5"))
            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.execute("UPDATE " + table + " SET source_line=4 WHERE source_line=5"))
            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        jdbc.execute("ALTER TABLE " + table + " ALTER COLUMN wind1velx TYPE real");
        assertThatThrownBy(() -> register(task(4, 2))).hasMessageContaining("TARGET_SCHEMA_MISMATCH");
        assertThat(jdbc.queryForObject("select count(*) from wind_res_case_revision", Integer.class)).isEqualTo(3);
    }
}
