package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThatCode;

import java.sql.DriverManager;
import org.junit.jupiter.api.Test;

class JdbcMetadataDriverClasspathTest {

    @Test
    void mysqlJdbcDriverIsAvailableForSourceMetadataDiscovery() {
        assertThatCode(() -> DriverManager.getDriver("jdbc:mysql://127.0.0.1:3306/rs_cloud_flower"))
            .doesNotThrowAnyException();
    }
}
