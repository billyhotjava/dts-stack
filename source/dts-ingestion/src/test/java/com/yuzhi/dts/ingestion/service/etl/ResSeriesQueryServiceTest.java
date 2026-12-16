package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.ingestion.service.etl.ResSeriesQueryService.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
class ResSeriesQueryServiceTest {
    private final UUID datasource = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final String schema = "res_series_" + UUID.randomUUID().toString().replace("-", "");
    private final String table = schema + ".ods_wind_res_series";
    private final List<String> variables = List.of("Wind1VelX", "RtSpeed", "GenPwr");
    private final List<UUID> ids = new ArrayList<>();
    private JdbcTemplate db;
    private ResSeriesQueryService service;

    @BeforeAll
    void setup() throws Exception {
        var data = new DriverManagerDataSource(System.getenv("RES_TEST_JDBC_URL"));
        new JdbcTemplate(data).execute("CREATE SCHEMA " + schema);
        data.setSchema(schema);
        db = new JdbcTemplate(data);
        for (var name : List.of("01_wind_res_case_revision", "02_wind_res_batch", "03_wind_res_revisions", "04_wind_res_quality")) {
            var migration = new SpringLiquibase();
            migration.setDataSource(data);
            migration.setDefaultSchema(schema);
            migration.setChangeLog("classpath:config/liquibase/changelog/20261216_" + name + ".xml");
            migration.afterPropertiesSet();
        }
        db.execute(Files.readString(Path.of("src/main/resources/wind/ddl/ods_wind_res_series.RES-01.sql")));
        db.update("INSERT INTO wind_res_project_target VALUES (?,?,?,?)", project, "合成算例", datasource, table);
        db.update("INSERT INTO wind_res_project_member VALUES (?,?)", project, "tester");
        var targets = mock(ManagedOdsTableWriter.class);
        when(targets.parseAndValidateTarget(any())).thenCallRealMethod();
        when(targets.openTargetConnection(datasource)).thenAnswer(call -> data.getConnection());
        service = new ResSeriesQueryService(db, new ResCaseService(db, new DataSourceTransactionManager(data)), targets);
        for (long task = 1; task <= 25; task++) insertCase(task);
        db.execute("ANALYZE " + table);
    }

    @AfterAll
    void cleanup() {
        if (db != null) db.execute("DROP SCHEMA " + schema + " CASCADE");
    }

    private void insertCase(long task) {
        UUID id = UUID.randomUUID(), revision = UUID.randomUUID();
        String scope = datasource + ":" + table;
        String hash = "%064x".formatted(task);
        ids.add(revision);
        db.update("""
            INSERT INTO wind_res_case(case_id,scope_key,case_key,source_file_name,name_segments,created_by)
            VALUES (?,?,?,'@test.res','[]','tester')
            """, id, scope, "=case," + task);
        db.update("""
            INSERT INTO wind_res_case_revision(revision_id,case_id,scope_key,file_id,file_sha256,source_file_name,
                classification,task_id,execution_id,template_version,dictionary_version,target_datasource_id,
                target_table,coverage,review,status,row_count,start_time_s,end_time_s,created_by,revision_no)
            VALUES (?,?,?,'abc',?,'@test.res','PUBLIC',?,100,'RES-01','RES-01-v1',?,?,'{}','{}','EFFECTIVE',6001,50,650,'tester',1)
            """, revision, id, scope, hash, task, datasource, table);
        db.update("UPDATE wind_res_case SET current_revision_id=? WHERE case_id=?", revision, id);
        db.update("INSERT INTO wind_res_quality_report(revision_id,rule_version,status,profile) VALUES (?,'RES-01-Q1','PASSED','{}')", revision);
        var fields = ResFileParser.fields();
        String expressions = fields.stream().map(field -> switch (field) {
            case "time_s" -> "50.0+i*0.1";
            case "wind1velx" -> "(i-3000)*0.1";
            case "rtspeed" -> "9.0";
            case "genpwr" -> "CASE WHEN i=414 THEN -50 WHEN i=5877 THEN 1234 ELSE 0.125 END";
            default -> "0";
        }).collect(Collectors.joining(","));
        db.update("INSERT INTO " + table + "(revision_id,source_line,_dts_file_id,_dts_file_sha256,_dts_task_id,_dts_execution_id,"
            + String.join(",", fields) + ") SELECT ?,i+4,'abc',?,?,100," + expressions + " FROM generate_series(0,6000) i", revision, hash, task);
    }

    private Query query(Mode mode, String from, String to, Page page) {
        return new Query(datasource, table, ids.subList(0, 2), List.of(1L, 2L), variables, from, to, mode, page, 2000);
    }

    @Test
    void twoCasesKeepExtremaAndFullPrecisionOnRepeatedQueries() throws Exception {
        var request = query(Mode.SERIES, "50.0", "650.0", null);
        long start = System.nanoTime();
        var result = service.query(request, "tester");
        long initial = System.nanoTime() - start;
        assertThat(result.stats()).hasSize(6);
        assertThat(result.rows()).hasSize(500);
        assertThat(result.series()).hasSize(6);
        for (var stat : result.stats()) {
            assertThat(stat.count()).isEqualTo(6001);
            if (stat.variable().equals("GenPwr")) {
                assertThat(stat.mean()).isCloseTo((-50 + 1234 + 5999 * 0.125) / 6001, within(1e-9));
                assertThat(stat.min()).isEqualTo(-50);
                assertThat(stat.max()).isEqualTo(1234);
            } else if (stat.variable().equals("Wind1VelX")) {
                assertThat(stat.mean()).isCloseTo(0, within(1e-9));
                assertThat(stat.first()).isEqualTo(-300);
                assertThat(stat.last()).isEqualTo(300);
                assertThat(stat.zeros()).isOne();
            }
            var trace = result.series().stream().filter(s -> s.variable().equals(stat.variable())
                && s.revisionId().equals(stat.revisionId())).findFirst().orElseThrow();
            assertThat(trace.downsampled()).isTrue();
            assertThat(trace.totalPoints()).isEqualTo(6001);
            assertThat(trace.displayedPoints()).isEqualTo(2000);
            assertThat(trace.points()).extracting(p -> p.get(1)).contains(stat.min(), stat.max());
        }
        long[] durations = new long[20];
        for (int i = 0; i < durations.length; i++) {
            start = System.nanoTime();
            service.query(request, "tester");
            durations[i] = System.nanoTime() - start;
        }
        Arrays.sort(durations);
        System.out.printf("RES synthetic 25x6001, 2x3 SERIES initial=%.2f ms, 20 repeats p95=%.2f ms, table + indexes=%d bytes, PG=%s%n",
            initial / 1e6, durations[18] / 1e6, db.queryForObject("SELECT pg_total_relation_size(?::regclass)", Long.class, table),
            db.queryForObject("SHOW server_version", String.class));
    }

    @Test
    void closedWindowCursorAndUnpagedCsv() throws Exception {
        var request = query(Mode.SERIES, "50.0", "51.0", new Page(11, null));
        var first = service.query(request, "tester");
        assertThat(first.rows()).hasSize(11);
        assertThat(first.rows().get(0).sourceLine()).isEqualTo(4);
        assertThat(first.rows().get(10).timeS()).isEqualTo("51.0");
        assertThat(first.series()).allMatch(s -> !s.downsampled() && s.points().size() == 11);
        var page = new Page(11, first.next());
        var second = service.query(query(Mode.PAGE, "50.0", "51.0", page), "tester");
        assertThat(second.rows()).hasSize(11);
        assertThat(second.rows().get(0).timeS()).isEqualTo("50.0");
        assertThat(second.rows().get(0).revisionId()).isNotEqualTo(first.rows().get(0).revisionId());
        assertThat(second.next()).isNull();
        var full = service.export(query(Mode.SERIES, "50.0", "650.0", page), "tester");
        assertThat(full.rowCount()).isEqualTo(12002);
        assertThat(full.csv().lines().count()).isEqualTo(12003);
        assertThat(full.csv()).contains("Wind1VelX(m/s),RtSpeed(rpm),GenPwr(kW)", "\"'=case,1\"", "\"'@test.res\"",
            "RES-01,RES-01-v1,4,50.0,-300.0,9.0,0.125", "6004,650.0,300.0,9.0,0.125").doesNotContain("Wind1VelY");
    }

    @Test
    void referenceGapAndEmptyWindowNeverCreateValues() throws Exception {
        db.update("DELETE FROM " + table + " WHERE revision_id=? AND time_s=51", ids.get(2));
        var gapped = new Query(datasource, table, List.of(ids.get(2)), List.of(3L), variables, "50", "650", Mode.SERIES, null, 100);
        var trace = service.query(gapped, "tester").series().get(0);
        assertThat(trace.gaps()).containsExactly(new Gap("50.9", "51.1"));
        assertThat(trace.points()).anyMatch(p -> Boolean.TRUE.equals(p.get(3)));
        var result = service.query(query(Mode.SERIES, "701", "702", null), "tester");
        assertThat(result.rows()).isEmpty();
        assertThat(result.stats()).allMatch(s -> s.count() == 0 && s.mean() == null);
        assertThat(result.series()).allMatch(s -> s.points().isEmpty());
    }

    @Test
    void invalidScopeQualityChannelAndRevokedExportFailClosed() throws Exception {
        var request = new Query(datasource, table, List.of(ids.get(3)), List.of(4L), variables, "50", "650", Mode.STATS, null, 100);
        assertThat(service.query(request, "tester").stats()).hasSize(3);
        assertThatThrownBy(() -> service.query(request, "other")).isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        db.update("DELETE FROM wind_res_quality_report WHERE revision_id=?", ids.get(3));
        assertThatThrownBy(() -> service.export(request, "tester")).hasMessageContaining("403");
        assertThatThrownBy(() -> service.query(new Query(datasource, table, List.of(ids.get(0)), List.of(2L), variables, "50", "51",
            Mode.OVERVIEW, null, 100), "tester")).hasMessageContaining("403");
        for (String code : List.of("HydroFxi", "genpwr,task_id")) {
            assertThatThrownBy(() -> service.query(new Query(datasource, table, List.of(ids.get(0)), List.of(1L), List.of(code),
                "50", "51", Mode.PAGE, null, 2000), "tester")).hasMessageContaining("UNKNOWN_VARIABLE");
        }
        assertThatThrownBy(() -> service.query(query(Mode.PAGE, "51", "50", null), "tester")).hasMessageContaining("RANGE_INVALID");
        assertThatThrownBy(() -> service.query(query(Mode.PAGE, "50", "51", new Page(1001, null)), "tester")).hasMessageContaining("RANGE_INVALID");
        assertThatThrownBy(() -> service.query(new Query(datasource, table, ids, List.of(1L), variables, "50", "51",
            Mode.STATS, null, null), "tester")).hasMessageContaining("TOO_MANY_ITEMS");
    }
}
