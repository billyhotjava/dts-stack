package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class SqlDialectHelperTest {

    private static final String BASE_SQL = "SELECT id, name FROM orders";
    private static final String ORDERED_SQL = "SELECT id, name FROM orders ORDER BY id DESC";

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { "postgres", "postgresql", "mysql", "mariadb", "dm", "dm8", "kingbase", "kingbase8", "opengauss", "clickhouse", "trino", "hive", "jdbc" })
    void limitStyleEnginesUseStandardLimitAndOffset(String engine) {
        assertThat(SqlDialectHelper.resolveLimitStyle(engine)).isEqualTo(SqlDialectHelper.LimitStyle.LIMIT_OFFSET);
        assertThat(SqlDialectHelper.applyLimit(BASE_SQL, engine, 50))
            .isEqualTo("SELECT id, name FROM orders LIMIT 50");
        assertThat(SqlDialectHelper.applyLimit(ORDERED_SQL, engine, 50, 20))
            .isEqualTo("SELECT id, name FROM orders ORDER BY id DESC LIMIT 50 OFFSET 20");
    }

    @Test
    void oracleUsesAnsiFetchFirstAndOffsetFetchNext() {
        assertThat(SqlDialectHelper.resolveLimitStyle("oracle")).isEqualTo(SqlDialectHelper.LimitStyle.ORACLE);
        assertThat(SqlDialectHelper.applyLimit(BASE_SQL, "oracle", 100))
            .isEqualTo("SELECT id, name FROM orders FETCH FIRST 100 ROWS ONLY");
        assertThat(SqlDialectHelper.applyLimit(ORDERED_SQL, "oracle", 100))
            .isEqualTo("SELECT id, name FROM orders ORDER BY id DESC FETCH FIRST 100 ROWS ONLY");
        assertThat(SqlDialectHelper.applyLimit(ORDERED_SQL, "oracle", 50, 10))
            .isEqualTo("SELECT id, name FROM orders ORDER BY id DESC OFFSET 10 ROWS FETCH NEXT 50 ROWS ONLY");
    }

    @Test
    void sqlServerUsesOffsetFetchWhenOrderedAndTopWrapperWhenUnordered() {
        assertThat(SqlDialectHelper.resolveLimitStyle("sqlserver")).isEqualTo(SqlDialectHelper.LimitStyle.SQLSERVER);
        assertThat(SqlDialectHelper.resolveLimitStyle("mssql")).isEqualTo(SqlDialectHelper.LimitStyle.SQLSERVER);

        assertThat(SqlDialectHelper.applyLimit(ORDERED_SQL, "sqlserver", 100))
            .isEqualTo("SELECT id, name FROM orders ORDER BY id DESC OFFSET 0 ROWS FETCH NEXT 100 ROWS ONLY");
        assertThat(SqlDialectHelper.applyLimit(ORDERED_SQL, "sqlserver", 50, 25))
            .isEqualTo("SELECT id, name FROM orders ORDER BY id DESC OFFSET 25 ROWS FETCH NEXT 50 ROWS ONLY");

        assertThat(SqlDialectHelper.applyLimit(BASE_SQL, "sqlserver", 100))
            .isEqualTo("SELECT TOP (100) * FROM (SELECT id, name FROM orders) _dts_lim");
        assertThat(SqlDialectHelper.applyLimit(BASE_SQL, "sqlserver", 50, 25))
            .isEqualTo("SELECT id, name FROM orders ORDER BY (SELECT NULL) OFFSET 25 ROWS FETCH NEXT 50 ROWS ONLY");
    }

    @Test
    void ignoresOrderByInsideNestedSubqueryOrStringLiteralWhenDetectingTopLevelOrderBy() {
        String subqueryOrdered = "SELECT * FROM (SELECT id FROM orders ORDER BY id) t";
        String stringOrdered = "SELECT 'order by id' AS label FROM orders";

        assertThat(SqlDialectHelper.hasTopLevelOrderBy(subqueryOrdered)).isFalse();
        assertThat(SqlDialectHelper.hasTopLevelOrderBy(stringOrdered)).isFalse();
        assertThat(SqlDialectHelper.applyLimit(subqueryOrdered, "sqlserver", 10))
            .isEqualTo("SELECT TOP (10) * FROM (SELECT * FROM (SELECT id FROM orders ORDER BY id) t) _dts_lim");

        assertThat(SqlDialectHelper.hasTopLevelOrderBy(ORDERED_SQL)).isTrue();
    }
}
