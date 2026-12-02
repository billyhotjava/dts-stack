package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import org.junit.jupiter.api.Test;

class XinchuangJdbcDriverInferenceTest {

    @Test
    void jdbcConnectionTestServiceInfersKingbaseAndOpenGaussDrivers() {
        assertThat(JdbcConnectionTestService.inferDriverClass("jdbc:kingbase8://10.0.0.10:54321/prod"))
            .isEqualTo("com.kingbase8.Driver");
        assertThat(JdbcConnectionTestService.inferDriverClass("jdbc:kingbase://10.0.0.10:54321/prod"))
            .isEqualTo("com.kingbase8.Driver");
        assertThat(JdbcConnectionTestService.inferDriverClass("jdbc:opengauss://10.0.0.11:5432/prod"))
            .isEqualTo("org.opengauss.Driver");
        assertThat(JdbcConnectionTestService.inferDriverClass("jdbc:dm://10.0.0.12:5236/DMHR"))
            .isEqualTo("dm.jdbc.driver.DmDriver");
        assertThat(JdbcConnectionTestService.inferDriverClass("jdbc:postgresql://10.0.0.13:5432/biadmin"))
            .isEqualTo("org.postgresql.Driver");
    }

    @Test
    void odsPrecheckProbeServiceInfersKingbaseAndOpenGaussDrivers() {
        assertThat(OdsPrecheckProbeService.inferDriverClass("jdbc:kingbase8://10.0.0.10:54321/prod"))
            .isEqualTo("com.kingbase8.Driver");
        assertThat(OdsPrecheckProbeService.inferDriverClass("jdbc:kingbase://10.0.0.10:54321/prod"))
            .isEqualTo("com.kingbase8.Driver");
        assertThat(OdsPrecheckProbeService.inferDriverClass("jdbc:opengauss://10.0.0.11:5432/prod"))
            .isEqualTo("org.opengauss.Driver");
        assertThat(OdsPrecheckProbeService.inferDriverClass("jdbc:sqlserver://10.0.0.14:1433;databaseName=erp"))
            .isEqualTo("com.microsoft.sqlserver.jdbc.SQLServerDriver");
        assertThat(OdsPrecheckProbeService.inferDriverClass("jdbc:oracle:thin:@//10.0.0.15:1521/orcl"))
            .isEqualTo("oracle.jdbc.OracleDriver");
    }

    @Test
    void dbtTargetConnectionFactoryInfersKingbaseAndOpenGaussDrivers() {
        assertThat(DbtTargetConnectionFactory.inferDriverClass("jdbc:kingbase8://10.0.0.10:54321/dw"))
            .isEqualTo("com.kingbase8.Driver");
        assertThat(DbtTargetConnectionFactory.inferDriverClass("jdbc:kingbase://10.0.0.10:54321/dw"))
            .isEqualTo("com.kingbase8.Driver");
        assertThat(DbtTargetConnectionFactory.inferDriverClass("jdbc:opengauss://10.0.0.11:5432/dw"))
            .isEqualTo("org.opengauss.Driver");
        assertThat(DbtTargetConnectionFactory.inferDriverClass("jdbc:postgresql://10.0.0.13:5432/dw"))
            .isEqualTo("org.postgresql.Driver");
        assertThat(DbtTargetConnectionFactory.inferDriverClass("jdbc:dm://10.0.0.12:5236/DW"))
            .isEqualTo("dm.jdbc.driver.DmDriver");
    }
}
