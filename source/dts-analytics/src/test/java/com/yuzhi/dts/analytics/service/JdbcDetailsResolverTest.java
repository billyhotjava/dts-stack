package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;

class JdbcDetailsResolverTest {

    private static final UUID PLATFORM_ID = UUID.fromString("f07b674b-c6ee-4710-b13e-0b2b11272c2d");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void resolve_platformBiadminDockerIp_rewritesToConfiguredPgHost() throws Exception {
        PlatformInfraClient platformInfraClient = fakeClient("jdbc:postgresql://172.19.0.12:5432/biadmin");
        JdbcDetailsResolver resolver = new JdbcDetailsResolver(platformInfraClient, "dts-pg");

        JsonNode details = objectMapper.readTree("""
                {
                  "platformDataSourceId": "f07b674b-c6ee-4710-b13e-0b2b11272c2d"
                }
                """);

        JdbcDetailsResolver.JdbcDetails jdbc = resolver.resolve("jdbc", details);

        assertThat(jdbc.jdbcUrl()).isEqualTo("jdbc:postgresql://dts-pg:5432/biadmin");
        assertThat(jdbc.username()).isEqualTo("biadmin");
        assertThat(jdbc.password()).isEqualTo("secret");
    }

    @Test
    void resolve_platformNonBiadminDockerIp_keepsOriginalJdbcUrl() throws Exception {
        PlatformInfraClient platformInfraClient = fakeClient("jdbc:postgresql://172.19.0.12:5432/customdb");
        JdbcDetailsResolver resolver = new JdbcDetailsResolver(platformInfraClient, "dts-pg");

        JsonNode details = objectMapper.readTree("""
                {
                  "platformDataSourceId": "f07b674b-c6ee-4710-b13e-0b2b11272c2d"
                }
                """);

        JdbcDetailsResolver.JdbcDetails jdbc = resolver.resolve("jdbc", details);

        assertThat(jdbc.jdbcUrl()).isEqualTo("jdbc:postgresql://172.19.0.12:5432/customdb");
    }

    @Test
    void resolve_platformBiadminNonDockerIp_keepsOriginalJdbcUrl() throws Exception {
        PlatformInfraClient platformInfraClient = fakeClient("jdbc:postgresql://10.1.2.3:5432/biadmin");
        JdbcDetailsResolver resolver = new JdbcDetailsResolver(platformInfraClient, "dts-pg");

        JsonNode details = objectMapper.readTree("""
                {
                  "platformDataSourceId": "f07b674b-c6ee-4710-b13e-0b2b11272c2d"
                }
                """);

        JdbcDetailsResolver.JdbcDetails jdbc = resolver.resolve("jdbc", details);

        assertThat(jdbc.jdbcUrl()).isEqualTo("jdbc:postgresql://10.1.2.3:5432/biadmin");
    }

    @Test
    void resolve_buildsJdbcUrlsAndInfersDriversForAllSixEngines() throws Exception {
        JdbcDetailsResolver resolver = new JdbcDetailsResolver(fakeClient("jdbc:postgresql://localhost:5432/biadmin"), "dts-pg");

        var pg = resolver.resolve("postgres", objectMapper.readTree("{\"host\":\"10.0.0.1\",\"dbname\":\"bi\",\"user\":\"u\",\"password\":\"p\"}"));
        assertThat(pg.jdbcUrl()).isEqualTo("jdbc:postgresql://10.0.0.1:5432/bi");
        assertThat(pg.driverClassName()).isEqualTo("org.postgresql.Driver");

        var mysql = resolver.resolve("mysql", objectMapper.readTree("{\"host\":\"10.0.0.2\",\"dbname\":\"erp\",\"user\":\"u\",\"password\":\"p\"}"));
        assertThat(mysql.jdbcUrl()).isEqualTo("jdbc:mysql://10.0.0.2:3306/erp");
        assertThat(mysql.driverClassName()).isEqualTo("com.mysql.cj.jdbc.Driver");

        var oracleService = resolver.resolve("oracle", objectMapper.readTree("{\"host\":\"10.0.0.3\",\"service-name\":\"orclpdb\",\"user\":\"u\",\"password\":\"p\"}"));
        assertThat(oracleService.jdbcUrl()).isEqualTo("jdbc:oracle:thin:@//10.0.0.3:1521/orclpdb");
        assertThat(oracleService.driverClassName()).isEqualTo("oracle.jdbc.OracleDriver");

        var sqlServer = resolver.resolve("sqlserver", objectMapper.readTree("{\"host\":\"10.0.0.4\",\"dbname\":\"finance\",\"user\":\"sa\",\"password\":\"p\"}"));
        assertThat(sqlServer.jdbcUrl()).isEqualTo("jdbc:sqlserver://10.0.0.4:1433;databaseName=finance");
        assertThat(sqlServer.driverClassName()).isEqualTo("com.microsoft.sqlserver.jdbc.SQLServerDriver");

        var dm = resolver.resolve("dm", objectMapper.readTree("{\"host\":\"10.0.0.5\",\"schema\":\"DMHR\",\"user\":\"SYSDBA\",\"password\":\"p\"}"));
        assertThat(dm.jdbcUrl()).isEqualTo("jdbc:dm://10.0.0.5:5236/DMHR");
        assertThat(dm.driverClassName()).isEqualTo("dm.jdbc.driver.DmDriver");

        var kingbase = resolver.resolve("kingbase", objectMapper.readTree("{\"host\":\"10.0.0.6\",\"dbname\":\"kdb\",\"user\":\"system\",\"password\":\"p\"}"));
        assertThat(kingbase.jdbcUrl()).isEqualTo("jdbc:kingbase8://10.0.0.6:54321/kdb");
        assertThat(kingbase.driverClassName()).isEqualTo("com.kingbase8.Driver");

        var kingbase8 = resolver.resolve("kingbase8", objectMapper.readTree("{\"host\":\"10.0.0.6\",\"port\":54322,\"dbname\":\"kdb\"}"));
        assertThat(kingbase8.jdbcUrl()).isEqualTo("jdbc:kingbase8://10.0.0.6:54322/kdb");
        assertThat(kingbase8.driverClassName()).isEqualTo("com.kingbase8.Driver");

        var openGauss = resolver.resolve("opengauss", objectMapper.readTree("{\"host\":\"10.0.0.7\",\"dbname\":\"ogdb\",\"user\":\"gauss\",\"password\":\"p\"}"));
        assertThat(openGauss.jdbcUrl()).isEqualTo("jdbc:opengauss://10.0.0.7:5432/ogdb");
        assertThat(openGauss.driverClassName()).isEqualTo("org.opengauss.Driver");
    }

    private PlatformInfraClient.DataSourceDetail dataSourceDetail(String jdbcUrl) {
        return new PlatformInfraClient.DataSourceDetail(
                PLATFORM_ID.toString(),
                "pg-lake",
                "JDBC",
                jdbcUrl,
                "biadmin",
                "desc",
                null,
                Map.of(),
                Map.of("password", "secret"),
                "ACTIVE",
                null);
    }

    private PlatformInfraClient fakeClient(String jdbcUrl) {
        com.yuzhi.dts.analytics.config.AnalyticsOutboundPlatformProperties props =
            new com.yuzhi.dts.analytics.config.AnalyticsOutboundPlatformProperties();
        return new PlatformInfraClient(new RestTemplateBuilder(), new ObjectMapper(), props) {
            @Override
            public DataSourceDetail fetchDataSourceDetail(UUID id) {
                assertThat(id).isEqualTo(PLATFORM_ID);
                return dataSourceDetail(jdbcUrl);
            }
        };
    }
}
