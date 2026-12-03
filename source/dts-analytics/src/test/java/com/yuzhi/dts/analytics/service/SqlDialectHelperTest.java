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
    void sqlServerUsesOffsetFetchWhenOrderedAndOrderBySelectNullWhenUnordered() {
        assertThat(SqlDialectHelper.resolveLimitStyle("sqlserver")).isEqualTo(SqlDialectHelper.LimitStyle.SQLSERVER);
        assertThat(SqlDialectHelper.resolveLimitStyle("mssql")).isEqualTo(SqlDialectHelper.LimitStyle.SQLSERVER);

        assertThat(SqlDialectHelper.applyLimit(ORDERED_SQL, "sqlserver", 100))
            .isEqualTo("SELECT id, name FROM orders ORDER BY id DESC OFFSET 0 ROWS FETCH NEXT 100 ROWS ONLY");
        assertThat(SqlDialectHelper.applyLimit(ORDERED_SQL, "sqlserver", 50, 25))
            .isEqualTo("SELECT id, name FROM orders ORDER BY id DESC OFFSET 25 ROWS FETCH NEXT 50 ROWS ONLY");

        assertThat(SqlDialectHelper.applyLimit(BASE_SQL, "sqlserver", 100))
            .isEqualTo("SELECT id, name FROM orders ORDER BY (SELECT NULL) OFFSET 0 ROWS FETCH NEXT 100 ROWS ONLY");
        assertThat(SqlDialectHelper.applyLimit(BASE_SQL, "sqlserver", 50, 25))
            .isEqualTo("SELECT id, name FROM orders ORDER BY (SELECT NULL) OFFSET 25 ROWS FETCH NEXT 50 ROWS ONLY");

        String cteCountSql = "WITH recent AS (SELECT id FROM orders) SELECT COUNT(*) FROM recent";
        assertThat(SqlDialectHelper.applyLimit(cteCountSql, "sqlserver", 10))
            .isEqualTo(cteCountSql + " ORDER BY (SELECT NULL) OFFSET 0 ROWS FETCH NEXT 10 ROWS ONLY");
    }

    @Test
    void ignoresOrderByInsideNestedSubqueryCommentsOrStringLiteralWhenDetectingTopLevelOrderBy() {
        String subqueryOrdered = "SELECT * FROM (SELECT id FROM orders ORDER BY id) t";
        String stringOrdered = "SELECT 'order by id' AS label FROM orders";
        String lineCommentOrdered = "SELECT id FROM orders -- order by id";
        String blockCommentOrdered = "SELECT id FROM orders /* order by id */";

        assertThat(SqlDialectHelper.hasTopLevelOrderBy(subqueryOrdered)).isFalse();
        assertThat(SqlDialectHelper.hasTopLevelOrderBy(stringOrdered)).isFalse();
        assertThat(SqlDialectHelper.hasTopLevelOrderBy(lineCommentOrdered)).isFalse();
        assertThat(SqlDialectHelper.hasTopLevelOrderBy(blockCommentOrdered)).isFalse();
        assertThat(SqlDialectHelper.applyLimit(subqueryOrdered, "sqlserver", 10))
            .isEqualTo("SELECT * FROM (SELECT id FROM orders ORDER BY id) t ORDER BY (SELECT NULL) OFFSET 0 ROWS FETCH NEXT 10 ROWS ONLY");

        assertThat(SqlDialectHelper.hasTopLevelOrderBy(ORDERED_SQL)).isTrue();
    }

    @Test
    void stripsTrailingCommentsAndDoesNotDoubleAppendExistingTopLevelLimits() {
        assertThat(SqlDialectHelper.applyLimit("SELECT id FROM orders; -- trailing comment", "postgres", 25))
            .isEqualTo("SELECT id FROM orders LIMIT 25");
        assertThat(SqlDialectHelper.applyLimit("SELECT id FROM orders /* trailing */ ;", "oracle", 25))
            .isEqualTo("SELECT id FROM orders FETCH FIRST 25 ROWS ONLY");

        // Existing top-level limits must NOT be double-appended
        assertThat(SqlDialectHelper.applyLimit("SELECT id FROM orders LIMIT 10; -- c", "postgres", 50))
            .isEqualTo("SELECT id FROM orders LIMIT 10");
        assertThat(SqlDialectHelper.applyLimit("SELECT id FROM orders FETCH FIRST 10 ROWS ONLY;", "oracle", 50))
            .isEqualTo("SELECT id FROM orders FETCH FIRST 10 ROWS ONLY");
        assertThat(SqlDialectHelper.applyLimit("SELECT id FROM orders ORDER BY id OFFSET 0 ROWS FETCH NEXT 10 ROWS ONLY", "sqlserver", 50))
            .isEqualTo("SELECT id FROM orders ORDER BY id OFFSET 0 ROWS FETCH NEXT 10 ROWS ONLY");
        assertThat(SqlDialectHelper.applyLimit("SELECT TOP (10) id FROM orders", "sqlserver", 50))
            .isEqualTo("SELECT TOP (10) id FROM orders");
        assertThat(SqlDialectHelper.applyLimit("SELECT DISTINCT TOP 10 id FROM orders", "sqlserver", 50))
            .isEqualTo("SELECT DISTINCT TOP 10 id FROM orders");

        // Subquery LIMIT or column named "top" must NOT suppress outer limit
        assertThat(SqlDialectHelper.applyLimit("SELECT * FROM (SELECT id FROM orders LIMIT 10) t", "postgres", 50))
            .isEqualTo("SELECT * FROM (SELECT id FROM orders LIMIT 10) t LIMIT 50");
        assertThat(SqlDialectHelper.applyLimit("SELECT id, top FROM orders", "postgres", 50))
            .isEqualTo("SELECT id, top FROM orders LIMIT 50");
    }
}
