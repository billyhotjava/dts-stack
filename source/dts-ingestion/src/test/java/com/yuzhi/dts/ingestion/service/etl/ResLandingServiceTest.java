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
import java.util.List;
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
    private ResCaseService cases;
    private ResQualityService quality;
    private final UUID project = UUID.randomUUID(), plan = UUID.randomUUID(), model = UUID.randomUUID();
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
        var spec = config.putObject("_resCase").put("projectId", project.toString()).put("modelId", model.toString())
            .put("planId", plan.toString()).put("caseKey", "case_A").put("templateVersion", "RES-01")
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
            migration.setChangeLog("classpath:config/liquibase/changelog/20261216_03_wind_res_revisions.xml");
            migration.afterPropertiesSet();
            migration.setChangeLog("classpath:config/liquibase/changelog/20261216_04_wind_res_quality.xml");
            migration.afterPropertiesSet();
            migration.setChangeLog("classpath:config/liquibase/changelog/20261216_05_wind_res_screen.xml");
            migration.afterPropertiesSet();
            migration.setChangeLog("classpath:config/liquibase/changelog/20261216_06_wind_res_models.xml");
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
        cases = new ResCaseService(jdbc, transaction.getTransactionManager());
        jdbc.update("INSERT INTO wind_res_project_target VALUES (?,?,?,?,?,?,?)", project, "模型一", target, table, model, plan, "方案");
        service = new ResLandingService(jdbc, files, targets, cases);
        quality = new ResQualityService(jdbc, files, targets, new FileSourceRowService(files, mock(CsvParseService.class)));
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

    private ObjectNode spec(IngestionTask task) {
        return (ObjectNode) task.getSourceConfig().path("_resCase");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void provisionsPhysicalTableAndAdoptsExistingTableWithoutChangingHistoricalIdentity() throws Exception {
        setupDatabase();
        jdbc.update("UPDATE wind_res_project_target SET model_id=null,plan_id=null,plan_name=null");
        var upload = task(1, 3);
        assertThatThrownBy(() -> register(upload)).hasMessageContaining("409");
        var fresh = table + "_new";
        assertThatThrownBy(() -> service.prepareTarget(target, fresh, false, true)).hasMessageContaining("400");
        assertThat(service.prepareTarget(target, fresh, true, true)).hasSize(197).contains("time_s","genpwr");
        assertThat(service.prepareTarget(target, fresh, true, true)).hasSize(197);
        var created = service.bindModel(target, table, plan, "方案", model, " 风场一 ");
        assertThat(created.projectId()).isEqualTo(project);
        assertThat(created.name()).isEqualTo("风场一");
        assertThat(service.bindModel(target, table, plan, "方案", model, "风场一")).isEqualTo(created);
        assertThatThrownBy(() -> service.bindModel(target, table, plan, "方案", UUID.randomUUID(), "风场二")).hasMessageContaining("409");
        assertThatThrownBy(() -> service.bindModel(target, fresh, plan, "方案", model, "风场二")).hasMessageContaining("409");
        assertThat(cases.projects(target)).containsExactly(created);
        assertThat(cases.projects(UUID.randomUUID())).isEmpty();
        spec(upload).put("modelId", UUID.randomUUID().toString());
        assertThatThrownBy(() -> register(upload)).hasMessageContaining("409");
        spec(upload).put("modelId", model.toString());
        register(upload);
        assertThat(service.execute(upload, 42)).isEqualTo(3);
        var second = UUID.randomUUID();
        service.bindModel(target, fresh, plan, "方案", second, "风场二");
        var other = task(2, 3);
        spec(other).put("projectId", second.toString()).put("modelId", second.toString());
        ((ObjectNode) other.getSourceConfig().path("_fileLanding")).put("targetTable", fresh);
        ((ObjectNode) other.getDestinationConfig()).putArray("table").add(fresh);
        register(other);
        assertThat(service.execute(other, 43)).isEqualTo(3);
    }

    private IngestionTask revision(IngestionTask base, long taskId, int rows) throws Exception {
        var next = task(taskId, rows);
        spec(next).put("caseId", spec(base).get("caseId").asText())
            .put("expectedCurrentRevisionId", spec(base).get("revisionId").asText());
        return next;
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void removedBindingStopsQueuedWritesAndWrongSourceCannotReplaceAnEffectiveVersion() throws Exception {
        setupDatabase();
        var first = task(1, 2);
        register(first);
        jdbc.update("DELETE FROM wind_res_project_target WHERE project_id=?", project);
        assertThatThrownBy(() -> service.requireAccepted(1)).hasMessageContaining("RES_REVISION_NOT_ACCEPTED");
        assertThatThrownBy(() -> service.execute(first, 101)).hasMessageContaining("RES_REVISION_NOT_ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).isZero();
        jdbc.update("INSERT INTO wind_res_project_target VALUES (?,?,?,?,?,?,?)", project, "模型一", target, table, model, plan, "方案");
        service.execute(first, 102);
        jdbc.update("DELETE FROM wind_res_project_target WHERE project_id=?", project);
        assertThatThrownBy(() -> service.prepareTarget(target, table, false, true)).hasMessageContaining("422");
        jdbc.update("INSERT INTO wind_res_project_target VALUES (?,?,?,?,?,?,?)", project, "模型一", target, table, model, plan, "方案");
        var next = revision(first, 2, 3);
        register(next);
        jdbc.execute("CREATE FUNCTION corrupt_source() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN " +
            "NEW._dts_execution_id=99; RETURN NEW; END $$");
        jdbc.execute("CREATE TRIGGER wrong_source BEFORE INSERT ON " + table + " FOR EACH ROW EXECUTE FUNCTION corrupt_source()");
        assertThatThrownBy(() -> service.execute(next, 103)).hasMessageContaining("RES_RECONCILIATION_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT failure_code FROM wind_res_case_revision WHERE task_id=2",String.class))
            .isEqualTo("RES_DATA_MISMATCH");
        assertThat(jdbc.queryForObject("SELECT current_revision_id::text FROM wind_res_case", String.class))
            .isEqualTo(spec(first).get("revisionId").asText());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void oldRevisionSurvivesFailureThenSwitchesAtomicallyAndRejectsStaleCommands() throws Exception {
        setupDatabase();
        var first = task(1, 2);
        register(first);
        service.execute(first, 101);
        var second = revision(first, 2, 3);
        ((ObjectNode) spec(second).get("review")).put("condition", "新工况");
        register(second);
        assertThat(spec(second).get("revisionNo").asInt()).isEqualTo(2);
        assertThatThrownBy(() -> register(revision(first, 3, 4))).hasMessageContaining("RES_REVISION_CONFLICT");
        jdbc.execute("ALTER TABLE " + table + " ADD CHECK (_dts_execution_id<>102)");
        assertThatThrownBy(() -> service.execute(second, 102)).hasMessageContaining("RES_WRITE_FAILED");
        assertThat(jdbc.queryForObject("SELECT current_revision_id::text FROM wind_res_case", String.class))
            .isEqualTo(spec(first).get("revisionId").asText());
        assertThat(jdbc.queryForObject("SELECT condition_attrs->>'description' FROM wind_res_case",String.class)).isEqualTo("测试工况");
        transaction.executeWithoutResult(tx -> service.prepareRetry(second, 102));
        service.execute(second, 103);
        assertThat(jdbc.queryForList("SELECT status FROM wind_res_case_revision ORDER BY revision_no", String.class))
            .containsExactly("SUPERSEDED","EFFECTIVE");
        assertThat(jdbc.queryForObject("SELECT current_revision_id::text FROM wind_res_case", String.class))
            .isEqualTo(spec(second).get("revisionId").asText());
        assertThat(jdbc.queryForObject("SELECT condition_attrs->>'description' FROM wind_res_case",String.class)).isEqualTo("新工况");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).isEqualTo(5);
        assertThatThrownBy(() -> register(revision(first, 4, 5))).hasMessageContaining("RES_REVISION_CONFLICT");
        var id = UUID.fromString(spec(first).get("caseId").asText());
        assertThat((List<?>) cases.lookup(target,table,null,null,null,id).get("versions")).hasSize(2);
        assertThat(cases.projects(target)).extracting(ResCaseService.Project::projectId).containsExactly(project);
        assertThatThrownBy(() -> cases.lookup(target,table + "_accept",null,null,null,id))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(cases.lookup(target,table,"renamed.res",first.getSourceConfig().get("_fileHash").asText(),null,null)
            .get("suggestion")).extracting("match").isEqualTo("SAME_CONTENT");
        for (String key : List.of("LDDLC1.1_NTM_108_16.400_0.000_1","LDDLC1.1_NTM_108_4.600_0.000_2")) {
            var suggestion = (ResCaseService.Suggestion) cases.lookup(target,table,key+".res","a".repeat(64),null,null)
                .get("suggestion");
            assertThat(suggestion.caseKey()).isEqualTo(key);
            assertThat(suggestion.segments()).hasSize(6);
            assertThat(suggestion.match()).isEqualTo("NEW");
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void concurrentIdenticalUploadsHaveOneOwnerEvenAfterRename() throws Exception {
        setupDatabase();
        var a = task(1,3);
        var b = task(2,3);
        spec(b).put("caseKey","renamed");
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var results = List.of(a,b).stream().map(item -> pool.submit(() -> {
                start.await(10,java.util.concurrent.TimeUnit.SECONDS);
                try {
                    register(item);
                    return "created";
                } catch (IllegalStateException conflict) {
                    assertThat(conflict).hasMessageContaining("DUPLICATE_CONTENT");
                    return "duplicate";
                }
            })).toList();
            assertThat(List.of(results.get(0).get(),results.get(1).get())).containsExactlyInAnyOrder("created","duplicate");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM wind_res_case",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM wind_res_case_revision",Integer.class)).isEqualTo(1);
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
        jdbc.update("DELETE FROM wind_res_project_target WHERE project_id=?", project);
        assertThat(service.batch(batch, "tester")).isEmpty();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void isolatesMismatchedEvidenceAndDoesNotTurnAnUnknownOutcomeIntoRetry() throws Exception {
        setupDatabase();
        var item = task(9, 4);
        register(item);
        service.execute(item, 19);
        jdbc.update("UPDATE wind_res_case SET current_revision_id=NULL");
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
        jdbc.execute("ALTER TABLE wind_res_case_revision ADD CONSTRAINT block_verifying CHECK(status <> 'VERIFYING')");
        assertThatThrownBy(() -> service.execute(original, 10)).hasMessageContaining("RES_RECONCILIATION_REQUIRED");
        assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("select status from wind_res_case_revision", String.class)).isEqualTo("RUNNING");
        assertThatThrownBy(() -> service.execute(original, 11)).hasMessageContaining("RES_REVISION_NOT_ACCEPTED");
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> service.prepareRetry(original, 10)))
            .hasMessageContaining("RES_RETRY_BLOCKED");
        var recovered = transaction.execute(tx -> service.reconcile(original, 10, true));
        assertThat(recovered.state()).isEqualTo("VERIFIED");
        assertThat(recovered.rows()).isEqualTo(3);
        assertThat(jdbc.queryForObject("select status from wind_res_case_revision", String.class)).isEqualTo("EFFECTIVE");
        jdbc.execute("ALTER TABLE wind_res_case_revision DROP CONSTRAINT block_verifying");
        var renamed = task(2, 3);
        ((ObjectNode) renamed.getSourceConfig()).put("_originalName", "other.res");
        ((ObjectNode) renamed.getSourceConfig().path("_resCase")).put("caseKey", "other");
        assertThatThrownBy(() -> register(renamed)).hasMessageContaining("DUPLICATE_CONTENT");
        assertThat(jdbc.queryForObject("select count(*) from wind_res_case", Integer.class)).isEqualTo(1);
        var acceptance = table + "_one";
        ((ObjectNode) renamed.getSourceConfig().path("_fileLanding")).put("targetTable", acceptance);
        ((ObjectNode) renamed.getDestinationConfig()).putArray("table").add(acceptance);
        var second = UUID.randomUUID();
        jdbc.update("INSERT INTO wind_res_project_target VALUES (?,?,?,?,?,?,?)", second, "模型二", target, acceptance, second, plan, "方案");
        spec(renamed).put("projectId", second.toString()).put("modelId", second.toString());
        assertThatThrownBy(() -> register(renamed)).hasMessageContaining("TARGET_SCHEMA_MISMATCH");
        jdbc.execute(Files.readString(Path.of("src/main/resources/wind/ddl/ods_wind_res_series.RES-01.sql"))
            .replace("ods_wind_res_series", "ods_wind_res_series_one"));
        register(renamed);
        assertThat(jdbc.queryForObject("select count(*) from " + acceptance, Integer.class)).isZero();
        assertThat(service.execute(renamed, 12)).isEqualTo(3);
        var verified = transaction.execute(tx -> service.reconcile(renamed, 12, false));
        assertThat(verified).isEqualTo(new ResLandingService.CheckResult("VERIFIED", 3));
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
        assertThat(jdbc.queryForObject("select status from wind_res_case_revision", String.class)).isEqualTo("EFFECTIVE");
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

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void publishesCheckedRevisionsAndAuditableReviews() throws Exception {
        setupDatabase();
        var task = task(1, 2);
        register(task);
        var id = UUID.fromString(spec(task).get("revisionId").asText());
        var report = quality.report(1,id);
        assertThat(report.effective()).isFalse();
        assertThat(report.checks()).hasSize(6);
        assertThat(report.channels()).hasSize(189);
        assertThat(report.notProvided()).hasSize(12);
        assertThat(report.findings()).extracting(ResQualityService.Finding::variable).doesNotHaveDuplicates();
        assertThat(report.findings()).filteredOn(f -> f.kind().equals("ALL_ZERO")).hasSize(187);
        assertThat(report.findings()).filteredOn(f -> f.kind().equals("CONSTANT"))
            .extracting(ResQualityService.Finding::variable).containsExactly("Wind1VelX");
        assertThatThrownBy(() -> quality.source(1,id,4,"Time")).hasMessageContaining("404");
        var input = new ResQualityService.Review("Q06","Wind1VelX",4,"ACKNOWLEDGED","已核对工况");
        assertThatThrownBy(() -> quality.review(2,id,"tester",input)).hasMessageContaining("403");
        assertThatThrownBy(() -> quality.review(1,id,"tester",
            new ResQualityService.Review("Q06","Time",4,"ACKNOWLEDGED","非提示项"))).hasMessageContaining("400");
        var first = quality.review(1,id,"tester",input);
        var second = quality.review(1,id,"tester",
            new ResQualityService.Review("Q06","Wind1VelX",4,"INVESTIGATE","需进一步核对"));
        assertThat(quality.report(1,id).reviews()).containsExactly(second,first);
        service.execute(task,10);
        assertThat(quality.report(1,id).effective()).isTrue();
        jdbc.update("UPDATE wind_res_quality_report SET profile=NULL,status='LEGACY_VERIFIED' WHERE revision_id=?",id);
        var legacy = quality.report(1,id);
        assertThat(legacy.effective()).isTrue();
        assertThat(legacy.findings()).isEqualTo(report.findings());
        var next = revision(task,2,3);
        register(next);
        assertThat(jdbc.queryForList("SELECT task_id FROM wind_res_effective_revision",Long.class)).containsExactly(1L);
        service.execute(next,11);
        assertThat(jdbc.queryForList("SELECT task_id FROM wind_res_effective_revision",Long.class)).containsExactly(2L);
        var catalog = new ResCatalogService(jdbc, cases, new ObjectMapper());
        var items = catalog.list(target, table).get("items");
        assertThat(items.size()).isEqualTo(1);
        assertThat(items.get(0).get("revisionId")).isEqualTo(spec(next).get("revisionId"));
        assertThatThrownBy(() -> catalog.list(UUID.randomUUID(), table)).hasMessageContaining("403");
        assertThat(quality.report(1,id).effective()).isFalse();
        assertThat(quality.source(1,id,4,"Wind1VelX").raw()).isEqualTo(" 1.42E+01");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void resolvesFirstAndLastPhysicalLines() throws Exception {
        setupDatabase();
        String url = System.getenv("RES_TARGET_TEST_JDBC_URL");
        if (url != null) assertThat(url).startsWith("jdbc:postgresql://127.0.0.1:");
        var targetData = new DriverManagerDataSource(url == null ? System.getenv("RES_TEST_JDBC_URL") : url);
        String targetSchema = "target_" + schema;
        new JdbcTemplate(targetData).execute("CREATE SCHEMA " + targetSchema);
        targetData.setSchema(targetSchema);
        var series = new JdbcTemplate(targetData);
        try {
            var targets = mock(ManagedOdsTableWriter.class);
            when(targets.parseAndValidateTarget(any())).thenCallRealMethod();
            when(targets.openTargetConnection(target)).thenAnswer(call -> targetData.getConnection());
            service = new ResLandingService(jdbc,files,targets,cases);
            quality = new ResQualityService(jdbc,files,targets,new FileSourceRowService(files,mock(CsvParseService.class)));
            series.execute(Files.readString(Path.of("src/main/resources/wind/ddl/ods_wind_res_series.RES-01.sql")));
            String newTable = targetSchema + ".ods_wind_res_series";
            jdbc.update("UPDATE wind_res_project_target SET target_table=?",newTable);
            var task = task(1,6001);
            ((ObjectNode) task.getSourceConfig().path("_fileLanding")).put("targetTable",newTable);
            ((ObjectNode) task.getDestinationConfig()).putArray("table").add(newTable);
            register(task);
            var id = UUID.fromString(spec(task).get("revisionId").asText());
            service.execute(task,10);
            var head = quality.source(1,id,4,"Wind1VelX");
            assertThat(head.sourceColumn()).isEqualTo(1);
            assertThat(head.raw()).isEqualTo(" 1.42E+01");
            assertThat(head.parsed()).isEqualTo("14.2");
            assertThat(head.timeS()).isEqualTo("50.0");
            var tail = quality.source(1,id,6004,"Time");
            assertThat(tail.sourceColumn()).isEqualTo(2);
            assertThat(tail.timeS()).isEqualTo("650.0");
            assertThatThrownBy(() -> quality.source(1,id,6005,"Time")).hasMessageContaining("404");
            assertThatThrownBy(() -> quality.source(1,id,3,"Time")).hasMessageContaining("404");
            assertThatThrownBy(() -> quality.source(1,id,4,"HydroFxi")).hasMessageContaining("404");
            assertThatThrownBy(() -> quality.source(2,id,4,"Time")).hasMessageContaining("403");
            series.execute("UPDATE " + newTable + " SET wind1velx=0 WHERE source_line=4");
            assertThatThrownBy(() -> quality.source(1,id,4,"Wind1VelX")).hasMessageContaining("409");
            jdbc.update("UPDATE wind_res_case_revision SET file_sha256=?", "0".repeat(64));
            assertThatThrownBy(() -> quality.source(1,id,4,"Time")).hasMessageContaining("409");
            jdbc.update("DELETE FROM wind_res_project_target");
            assertThatThrownBy(() -> quality.source(1,id,4,"Time")).hasMessageContaining("403");
            assertThatThrownBy(() -> quality.report(1,id)).hasMessageContaining("403");
        } finally {
            series.execute("DROP SCHEMA " + targetSchema + " CASCADE");
        }
    }
}
