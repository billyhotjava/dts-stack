package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SqlTemplateRendererTest {

    private final SqlTemplateRenderer renderer = new SqlTemplateRenderer();

    @Test
    void appliesAndEscapesSchemaDefaultWhenRequestOmitsOptionalParameter() {
        String rendered = renderer.render(
            "SELECT * FROM {{table}} WHERE {{column}} RLIKE '{{pattern}}'",
            Map.of("table", "default.ods_budget", "column", "biz_date"),
            List.of(
                Map.of("name", "table", "type", "table_select", "required", true),
                Map.of("name", "column", "type", "column_select", "required", true),
                Map.of("name", "pattern", "type", "text", "required", false, "default", "^\\d{4}-O'Reilly$")
            )
        );

        assertThat(rendered).isEqualTo(
            "SELECT * FROM default.ods_budget WHERE biz_date RLIKE '^\\d{4}-O''Reilly$'"
        );
    }

    @Test
    void explicitParameterOverridesSchemaDefault() {
        String rendered = renderer.render(
            "SELECT '{{pattern}}'",
            Map.of("pattern", "^[0-9]+$"),
            List.of(Map.of("name", "pattern", "type", "text", "required", false, "default", "ignored"))
        );

        assertThat(rendered).isEqualTo("SELECT '^[0-9]+$'");
    }

    @Test
    void rendersAllSevenBuiltinTemplatesAcrossPostgresqlAndInceptorDialectsWithinScopeValidator() {
        List<String> codes = List.of(
            "NOT_NULL",
            "ENUM_CHECK",
            "DATE_FORMAT",
            "NUMERIC_RANGE",
            "UNIQUE_CHECK",
            "REGEX_MATCH",
            "AGGREGATE_THRESHOLD"
        );
        Map<String, Object> baseParams = Map.of(
            "table",
            "default.ods_budget",
            "column",
            "amount",
            "allowed_values",
            "10,20",
            "pattern",
            "^\\d{4}-\\d{2}-\\d{2}$",
            "min",
            0,
            "max",
            100,
            "metric",
            "null_rate",
            "threshold",
            15
        );

        for (String code : codes) {
            String pgSql = renderer.render(code, "SELECT 1", baseParams, List.of(), "INCEPTOR", "POSTGRESQL");
            String hiveSql = renderer.render(code, "SELECT 1", baseParams, List.of(), "POSTGRESQL", "INCEPTOR");

            assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(pgSql, "default", "ods_budget", "POSTGRESQL"))
                .as("PG scope for " + code + ": " + pgSql)
                .isTrue();
            assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(hiveSql, "default", "ods_budget", "INCEPTOR"))
                .as("INCEPTOR scope for " + code + ": " + hiveSql)
                .isTrue();

            if ("DATE_FORMAT".equals(code) || "REGEX_MATCH".equals(code)) {
                assertThat(pgSql).contains("!~");
                assertThat(hiveSql).contains("RLIKE").doesNotContain("!~");
            }
            if (!"UNIQUE_CHECK".equals(code) && !"NUMERIC_RANGE".equals(code)) {
                assertThat(pgSql).contains("AS text");
                assertThat(hiveSql).contains("AS STRING").doesNotContain("AS text");
            }
        }

        // Verify AGGREGATE_THRESHOLD dup_rate branch in both dialects
        Map<String, Object> dupParams = new java.util.HashMap<>(baseParams);
        dupParams.put("metric", "dup_rate");
        String pgDup = renderer.render("AGGREGATE_THRESHOLD", "SELECT 1", dupParams, List.of(), "INCEPTOR", "POSTGRESQL");
        String hiveDup = renderer.render("AGGREGATE_THRESHOLD", "SELECT 1", dupParams, List.of(), "POSTGRESQL", "INCEPTOR");
        assertThat(pgDup).contains("COUNT(DISTINCT amount)").contains("'dup_rate'");
        assertThat(hiveDup).contains("COUNT(DISTINCT amount)").contains("'dup_rate'");
        assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(pgDup, "default", "ods_budget", "POSTGRESQL")).isTrue();
        assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(hiveDup, "default", "ods_budget", "INCEPTOR")).isTrue();
    }
}
