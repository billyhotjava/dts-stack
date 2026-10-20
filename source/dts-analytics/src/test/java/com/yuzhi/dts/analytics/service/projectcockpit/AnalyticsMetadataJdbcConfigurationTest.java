package com.yuzhi.dts.analytics.service.projectcockpit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.jdbc.core.JdbcTemplate;

class AnalyticsMetadataJdbcConfigurationTest {

    @Test
    void metadataMigrationsAndWarehouseQueriesUseTheirOwnDatabase() {
        String metadata = "jdbc:h2:mem:metadata-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        String warehouse = "jdbc:h2:mem:warehouse-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class))
            .withUserConfiguration(JdbcConfiguration.class)
            .withPropertyValues(
                "spring.datasource.url=" + metadata,
                "spring.datasource.driver-class-name=org.h2.Driver",
                "dts.analytics.project-cockpit.warehouse.enabled=true",
                "dts.analytics.project-cockpit.warehouse.url=" + warehouse,
                "dts.analytics.project-cockpit.warehouse.driver-class-name=org.h2.Driver"
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                try (var connection = context.getBean(JdbcTemplate.class).getDataSource().getConnection()) {
                    assertThat(connection.getMetaData().getURL()).startsWith(metadata.split(";")[0]);
                }
                try (var connection = context.getBean("projectCockpitWarehouseJdbcTemplate", JdbcTemplate.class).getDataSource().getConnection()) {
                    assertThat(connection.getMetaData().getURL()).startsWith(warehouse.split(";")[0]);
                }
            });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ProjectCockpitWarehouseProperties.class)
    @ComponentScan(
        basePackages = {"com.yuzhi.dts.analytics.config", "com.yuzhi.dts.analytics.service.projectcockpit"},
        useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
            pattern = {".*\\.AnalyticsJdbcConfiguration", ".*\\.ProjectCockpitWarehouseConfig"})
    )
    static class JdbcConfiguration {}
}
