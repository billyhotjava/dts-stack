package com.yuzhi.dts.platform.service.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DatasetSqlBuilderDialectTest {

    private final DatasetSqlBuilder sqlBuilder = new DatasetSqlBuilder(
        mock(AccessChecker.class),
        mock(DatasetSecurityMetadataResolver.class)
    );

    @ParameterizedTest
    @ValueSource(
        strings = {
            "POSTGRES",
            "POSTGRESQL",
            "PG",
            "DM",
            "DAMENG",
            "ORACLE",
            "KINGBASE",
            "KINGBASE8",
            "KINGBASEES",
            "OPENGAUSS",
            "GAUSSDB",
            "H2"
        }
    )
    @DisplayName("GAP-19: ANSI-compatible dialects quote identifiers with double quotes")
    void quotesAnsiDialectsWithDoubleQuotes(String type) {
        CatalogDataset dataset = dataset(type);
        assertThat(sqlBuilder.quoteColumn(dataset, "dept_code")).isEqualTo("\"dept_code\"");
        assertThat(sqlBuilder.buildSampleQuery(dataset, 20))
            .isEqualTo("SELECT * FROM \"dws\".\"orders\" LIMIT 20");
    }

    @ParameterizedTest
    @ValueSource(strings = { "SQLSERVER", "MSSQL", "sqlserver" })
    @DisplayName("GAP-19: SQL Server dialects quote identifiers with brackets")
    void quotesSqlServerDialectsWithBrackets(String type) {
        CatalogDataset dataset = dataset(type);
        assertThat(sqlBuilder.quoteColumn(dataset, "dept_code")).isEqualTo("[dept_code]");
        assertThat(sqlBuilder.buildSampleQuery(dataset, 20))
            .isEqualTo("SELECT TOP 20 * FROM [dws].[orders]");
    }

    @ParameterizedTest
    @ValueSource(strings = { "MYSQL", "MARIADB", "HIVE", "SPARK", "CLICKHOUSE" })
    @DisplayName("GAP-19: MySQL/Hive/Spark/ClickHouse dialects quote identifiers with backticks")
    void quotesBacktickDialectsWithBackticks(String type) {
        CatalogDataset dataset = dataset(type);
        assertThat(sqlBuilder.quoteColumn(dataset, "dept_code")).isEqualTo("`dept_code`");
        assertThat(sqlBuilder.buildSampleQuery(dataset, 20))
            .isEqualTo("SELECT * FROM `dws`.`orders` LIMIT 20");
    }

    @Test
    @DisplayName("GAP-19: Untyped dataset defaults to backticks for backward compatibility")
    void untypedDatasetDefaultsToBackticks() {
        CatalogDataset dataset = dataset(null);
        assertThat(sqlBuilder.quoteColumn(dataset, "dept_code")).isEqualTo("`dept_code`");
    }

    private static CatalogDataset dataset(String type) {
        CatalogDataset ds = new CatalogDataset();
        ds.setType(type);
        ds.setHiveDatabase("dws");
        ds.setHiveTable("orders");
        return ds;
    }
}
