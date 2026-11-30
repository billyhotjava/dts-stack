package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory.RuntimeTarget;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class RetiredStagingViewCleanerPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    // The target schema comes from the model build configuration; this one is deliberately not "public".
    private static final String WAREHOUSE = "warehouse_test";

    private JdbcTemplate jdbc;
    private DbtTargetConnectionFactory targets;
    private RetiredStagingViewCleaner cleaner;

    @BeforeEach
    void setUp() throws Exception {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("drop schema if exists public cascade; create schema public; drop schema if exists " + WAREHOUSE + " cascade");
        jdbc.execute("create table modeling_dbt_artifact(node_kind text, artifact_type text, path text)");
        jdbc.execute("create schema " + WAREHOUSE);
        jdbc.execute("create table " + WAREHOUSE + ".ods_goal(id int, goal text)");
        targets = mock(DbtTargetConnectionFactory.class);
        RuntimeTarget target = new RuntimeTarget(UUID.randomUUID(), "test", WAREHOUSE, "postgres",
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(), "v1");
        when(targets.resolveRuntimeTarget()).thenReturn(target);
        when(targets.open(target)).thenAnswer(call ->
            DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        cleaner = new RetiredStagingViewCleaner(jdbc, targets);
    }

    private void staging(String path) {
        jdbc.update("insert into public.modeling_dbt_artifact values ('STG','SQL',?)", path);
    }

    private void view(String name, String sql) {
        jdbc.execute("create view " + WAREHOUSE + "." + name + " as " + sql);
    }

    private List<String> warehouseViews() {
        return jdbc.queryForList("select table_name from information_schema.views where table_schema=? order by 1",
            String.class, WAREHOUSE);
    }

    @Test
    void dropsOnlyRecordedStagingViewsNobodyReadsAndKeepsTheRestNamingTheirReaders() throws Exception {
        staging("models/stg/stg_quality__goal.sql");
        staging("models/stg/stg_eqp__project_info.sql");
        staging("models/staging/Stg_Upper.SQL");
        staging("models/stg/stg_also_a_model.sql");
        jdbc.update("insert into public.modeling_dbt_artifact values ('MODEL','SQL','models/dwd/stg_also_a_model.sql')");
        view("stg_quality__goal", "select id, goal from " + WAREHOUSE + ".ods_goal");
        view("stg_eqp__project_info", "select id from " + WAREHOUSE + ".ods_goal");
        view("biz_dwd_project", "select id from " + WAREHOUSE + ".stg_eqp__project_info");
        view("stg_also_a_model", "select id from " + WAREHOUSE + ".ods_goal");
        // Not recorded by the platform: the prefix alone never selects a view.
        view("stg_someone_else", "select id from " + WAREHOUSE + ".ods_goal");
        jdbc.execute("create table " + WAREHOUSE + ".\"Stg_Upper\"(id int)");

        var result = cleaner.clean();

        assertThat(result.dropped()).containsExactly("\"" + WAREHOUSE + "\".\"stg_quality__goal\"");
        assertThat(result.kept()).containsExactly(Map.entry(
            "\"" + WAREHOUSE + "\".\"stg_eqp__project_info\"", List.of(WAREHOUSE + ".biz_dwd_project")));
        assertThat(warehouseViews()).containsExactly("biz_dwd_project", "stg_also_a_model", "stg_eqp__project_info", "stg_someone_else");
        assertThat(jdbc.queryForObject("select count(*) from " + WAREHOUSE + ".\"Stg_Upper\"", Integer.class)).isZero();

        // Once the reader is rebuilt without the view, the next start drops it too.
        jdbc.execute("create or replace view " + WAREHOUSE + ".biz_dwd_project as select id from " + WAREHOUSE + ".ods_goal");
        assertThat(cleaner.clean().dropped()).containsExactly("\"" + WAREHOUSE + "\".\"stg_eqp__project_info\"");
        assertThat(warehouseViews()).containsExactly("biz_dwd_project", "stg_also_a_model", "stg_someone_else");
    }

    @Test
    void withoutRecordedStagingNodesTheWarehouseIsNotOpened() throws Exception {
        view("stg_quality__goal", "select id from " + WAREHOUSE + ".ods_goal");

        assertThat(cleaner.clean()).isEqualTo(RetiredStagingViewCleaner.Result.NOTHING);

        verify(targets, never()).resolveRuntimeTarget();
        assertThat(warehouseViews()).containsExactly("stg_quality__goal");
    }
}
