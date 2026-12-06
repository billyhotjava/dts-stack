package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class QualityTemplateDualDialectLiquibaseIT {

    private static final List<String> CHANGELOGS = List.of(
        "config/liquibase/changelog/20260404_01_gov_quality_template.xml",
        "config/liquibase/changelog/20260404_02_gov_quality_template_seed.xml",
        "config/liquibase/changelog/20260801_13_inceptor_quality_templates.xml",
        "config/liquibase/changelog/20261206_01_enable_aggregate_threshold_quality_template.xml"
    );

    private static final List<String> EXPECTED_SEVEN_CODES = List.of(
        "NOT_NULL",
        "ENUM_CHECK",
        "DATE_FORMAT",
        "NUMERIC_RANGE",
        "UNIQUE_CHECK",
        "REGEX_MATCH",
        "AGGREGATE_THRESHOLD"
    );

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("dual_dialect_quality_template_it")
        .withUsername("quality_template_test")
        .withPassword("quality_template_test");

    @Test
    void enablesAggregateThresholdAndRendersAllSevenBuiltinsForPostgresqlAndInceptor() throws Exception {
        for (String changelog : CHANGELOGS) {
            apply(changelog);
        }

        try (Connection conn = connection(); Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS public.ods_budget");
            stmt.execute(
                "CREATE TABLE public.ods_budget (" +
                "id INT, " +
                "amount VARCHAR(50), " +
                "biz_date VARCHAR(50))"
            );
            stmt.execute(
                "INSERT INTO public.ods_budget (id, amount, biz_date) VALUES " +
                "(1, '10', '2026-01-01'), " +
                "(2, '10', 'bad-date'), " +
                "(3, NULL, '2026-01-03'), " +
                "(4, '999', '2026-01-04')"
            );
        }

        List<TemplateRow> templates = loadEnabledBuiltins();
        assertThat(templates).extracting(TemplateRow::code).containsExactlyInAnyOrderElementsOf(EXPECTED_SEVEN_CODES);

        SqlTemplateRenderer renderer = new SqlTemplateRenderer();
        ObjectMapper mapper = new ObjectMapper();
        for (TemplateRow template : templates) {
            List<Map<String, Object>> schema = mapper.readValue(
                template.paramSchema(),
                new TypeReference<List<Map<String, Object>>>() {}
            );

            // 1. PostgreSQL adaptation + scope validation + real PG SQL execution
            Map<String, Object> pgParams = parameters(template.code(), "public.ods_budget", "null_rate");
            String pgSql = renderer.render(
                template.code(),
                template.sql(),
                pgParams,
                schema,
                template.dialect(),
                "POSTGRESQL"
            );
            assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(pgSql, "public", "ods_budget", "POSTGRESQL"))
                .as("PG scope for " + template.code() + ": " + pgSql)
                .isTrue();
            assertExecutableInPostgres(pgSql);

            // 2. Inceptor/Hive adaptation + scope validation
            Map<String, Object> hiveParams = parameters(template.code(), "default.ods_budget", "null_rate");
            String hiveSql = renderer.render(
                template.code(),
                template.sql(),
                hiveParams,
                schema,
                template.dialect(),
                "INCEPTOR"
            );
            assertThat(hiveSql).doesNotContainIgnoringCase(" AS text").doesNotContain("!~");
            assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(hiveSql, "default", "ods_budget", "INCEPTOR"))
                .as("INCEPTOR scope for " + template.code() + ": " + hiveSql)
                .isTrue();

            if ("AGGREGATE_THRESHOLD".equals(template.code())) {
                Map<String, Object> dupParams = parameters(template.code(), "public.ods_budget", "dup_rate");
                dupParams.put("threshold", 10);
                String dupPgSql = renderer.render(
                    template.code(),
                    template.sql(),
                    dupParams,
                    schema,
                    template.dialect(),
                    "POSTGRESQL"
                );
                assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(dupPgSql, "public", "ods_budget", "POSTGRESQL"))
                    .isTrue();
                assertThat(countFailingRowsInPostgres(dupPgSql)).isEqualTo(1L);
            }
        }

        // Rollback 20261206_01 cleanly disables AGGREGATE_THRESHOLD again
        rollback("config/liquibase/changelog/20261206_01_enable_aggregate_threshold_quality_template.xml");
        assertThat(loadEnabledBuiltins()).extracting(TemplateRow::code).doesNotContain("AGGREGATE_THRESHOLD");
    }

    private static void assertExecutableInPostgres(String sql) throws SQLException {
        assertThat(countFailingRowsInPostgres(sql)).isGreaterThanOrEqualTo(0L);
    }

    private static long countFailingRowsInPostgres(String sql) throws SQLException {
        try (
            Connection conn = connection();
            PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM (" + sql + ") quality_failures");
            ResultSet rs = ps.executeQuery()
        ) {
            assertThat(rs.next()).isTrue();
            return rs.getLong(1);
        }
    }

    private static Map<String, Object> parameters(String code, String table, String metric) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("table", table);
        values.put("column", "DATE_FORMAT".equals(code) ? "biz_date" : "amount");
        values.put("allowed_values", "10,20");
        values.put("pattern", "DATE_FORMAT".equals(code) ? "^\\d{4}-\\d{2}-\\d{2}$" : "^[0-9]+$");
        values.put("min", 0);
        values.put("max", 100);
        values.put("metric", metric);
        values.put("threshold", 10);
        return values;
    }

    private static List<TemplateRow> loadEnabledBuiltins() throws SQLException {
        String sql = "select code, dialect, param_schema::text, sql_template from gov_quality_template " +
            "where builtin=true and enabled=true order by code";
        List<TemplateRow> rows = new ArrayList<>();
        try (
            Connection connection = connection();
            PreparedStatement statement = connection.prepareStatement(sql);
            ResultSet resultSet = statement.executeQuery()
        ) {
            while (resultSet.next()) {
                rows.add(
                    new TemplateRow(
                        resultSet.getString(1),
                        resultSet.getString(2),
                        resultSet.getString(3),
                        resultSet.getString(4)
                    )
                );
            }
        }
        return rows;
    }

    private static void apply(String changelog) throws Exception {
        try (ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor(); Connection conn = connection()) {
            Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(conn));
            try (Liquibase liquibase = new Liquibase(changelog, resources, database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            } finally {
                if (!database.getConnection().isClosed()) {
                    database.close();
                }
            }
        }
    }

    private static void rollback(String changelog) throws Exception {
        try (ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor(); Connection conn = connection()) {
            Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(conn));
            try (Liquibase liquibase = new Liquibase(changelog, resources, database)) {
                liquibase.rollback(1, new Contexts(), new LabelExpression());
            } finally {
                if (!database.getConnection().isClosed()) {
                    database.close();
                }
            }
        }
    }

    private static Connection connection() throws SQLException {
        Connection connection = POSTGRES.createConnection("");
        connection.setAutoCommit(true);
        return connection;
    }

    private record TemplateRow(String code, String dialect, String paramSchema, String sql) {}
}
