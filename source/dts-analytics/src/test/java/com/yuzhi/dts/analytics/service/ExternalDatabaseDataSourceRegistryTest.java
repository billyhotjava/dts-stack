package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ExternalDatabaseDataSourceRegistryTest {

    private final AnalyticsDatabaseRepository repository = mock(AnalyticsDatabaseRepository.class);
    private final JdbcDetailsResolver resolver = mock(JdbcDetailsResolver.class);
    private ExternalDatabaseDataSourceRegistry registry;

    @AfterEach
    void closePools() {
        if (registry != null) {
            registry.shutdown();
        }
    }

    @Test
    void postgresSessionsUseTheDeploymentTimeZone() {
        HikariDataSource dataSource = dataSourceFor("jdbc:postgresql://dts-pg:5432/biadmin", "Asia/Shanghai");

        assertThat(dataSource.getConnectionInitSql()).isEqualTo("SET TIME ZONE 'Asia/Shanghai'");
    }

    @Test
    void sessionTimeZoneIsLeftAloneWhenNotConfigured() {
        HikariDataSource dataSource = dataSourceFor("jdbc:postgresql://dts-pg:5432/biadmin", "");

        assertThat(dataSource.getConnectionInitSql()).isNull();
    }

    @Test
    void rejectsAZoneThatIsNotARegionName() {
        assertThatThrownBy(() -> new ExternalDatabaseDataSourceRegistry(repository, new ObjectMapper(), resolver, "CST-8"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("CST-8");
    }

    private HikariDataSource dataSourceFor(String jdbcUrl, String sessionTimeZone) {
        AnalyticsDatabase database = new AnalyticsDatabase();
        database.setId(1L);
        database.setEngine("postgres");
        database.setDetailsJson("{}");
        when(repository.findById(1L)).thenReturn(Optional.of(database));
        when(resolver.resolve(anyString(), any())).thenReturn(new JdbcDetailsResolver.JdbcDetails(jdbcUrl, "u", "p"));
        registry = new ExternalDatabaseDataSourceRegistry(repository, new ObjectMapper(), resolver, sessionTimeZone);
        return registry.get(1L);
    }
}
