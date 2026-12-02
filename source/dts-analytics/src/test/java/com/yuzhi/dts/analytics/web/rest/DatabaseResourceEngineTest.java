package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DatabaseResourceEngineTest {

    @Test
    void resolvesEngineFromTypeAndJdbcUrlAcrossAllSupportedDatabases() {
        assertThat(DatabaseResource.resolveEngineFromType("postgresql", null)).isEqualTo("postgres");
        assertThat(DatabaseResource.resolveEngineFromType("mysql", null)).isEqualTo("mysql");
        assertThat(DatabaseResource.resolveEngineFromType("oracle", null)).isEqualTo("oracle");
        assertThat(DatabaseResource.resolveEngineFromType("sqlserver", null)).isEqualTo("sqlserver");
        assertThat(DatabaseResource.resolveEngineFromType("mssql", null)).isEqualTo("sqlserver");
        assertThat(DatabaseResource.resolveEngineFromType("dm", null)).isEqualTo("dm");
        assertThat(DatabaseResource.resolveEngineFromType("dameng", null)).isEqualTo("dm");
        assertThat(DatabaseResource.resolveEngineFromType("kingbase", null)).isEqualTo("kingbase");
        assertThat(DatabaseResource.resolveEngineFromType("kingbase8", null)).isEqualTo("kingbase");
        assertThat(DatabaseResource.resolveEngineFromType("opengauss", null)).isEqualTo("opengauss");

        assertThat(DatabaseResource.resolveEngineFromType("jdbc", "jdbc:sqlserver://10.0.0.4:1433;databaseName=erp")).isEqualTo("sqlserver");
        assertThat(DatabaseResource.resolveEngineFromType("jdbc", "jdbc:dm://10.0.0.5:5236/DMHR")).isEqualTo("dm");
        assertThat(DatabaseResource.resolveEngineFromType(null, "jdbc:kingbase8://10.0.0.6:54321/kdb")).isEqualTo("kingbase");
        assertThat(DatabaseResource.resolveEngineFromType(null, "jdbc:opengauss://10.0.0.7:5432/ogdb")).isEqualTo("opengauss");
    }
}
