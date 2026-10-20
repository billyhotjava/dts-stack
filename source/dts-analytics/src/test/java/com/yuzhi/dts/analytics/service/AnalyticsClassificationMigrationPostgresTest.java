package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsMetricRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class AnalyticsClassificationMigrationPostgresTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "DTS_PG_TEST_CONFIG", matches = ".+")
    void auditedMigrationWritesTimestampsWithTheActualPostgresDriver() throws Exception {
        Properties properties = new Properties();
        try (var input = Files.newInputStream(Path.of(System.getenv("DTS_PG_TEST_CONFIG")))) {
            properties.load(input);
        }
        try (var connection = DriverManager.getConnection(properties.getProperty("jdbc.url"),
                properties.getProperty("jdbc.user"), properties.getProperty("jdbc.password"))) {
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            // Only session-local shadow tables; no persistent business row is read or changed.
            jdbc.execute("CREATE TEMP TABLE analytics_classification_migration_run (LIKE public.analytics_classification_migration_run INCLUDING ALL)");
            jdbc.execute("CREATE TEMP TABLE analytics_classification_migration_item (LIKE public.analytics_classification_migration_item INCLUDING ALL)");
            var screen = new AnalyticsScreen();
            screen.setId(901L);
            screen.setClassification("SECRET");
            screen.setManualClassificationFloor("SECRET");
            var screens = mock(AnalyticsScreenRepository.class);
            when(screens.findAll()).thenReturn(List.of(screen));
            when(screens.findById(901L)).thenReturn(Optional.of(screen));
            var classification = mock(AnalyticsConsumerClassificationService.class);
            when(classification.deriveScreen(screen)).thenReturn(
                new AnalyticsClassificationClient.ClassificationResult(
                    "SCREEN","analytics-screen:901","SECRET","test-snapshot",1L,List.of(),"SECRET",List.of()
                )
            );
            var service = new AnalyticsClassificationMigrationService(jdbc,
                mock(AnalyticsCardRepository.class),mock(AnalyticsMetricRepository.class),
                screens,mock(AnalyticsDashboardRepository.class),classification);
            var plan = service.dryRun("postgres-driver-test",1,"test:postgres");
            assertThat(plan.startedAt()).isNotNull();
            assertThat(plan.completedAt()).isNotNull();
            jdbc.update("UPDATE analytics_classification_migration_run SET status='APPLY_RUNNING' WHERE id=?",plan.id());
            assertThat(service.pause(plan.id()).pausedAt()).isNotNull();
            assertThat(service.resume(plan.id()).status()).isEqualTo("APPLY_RUNNING");
            var applied = service.applyBatch(plan.id(),1,"test:postgres");
            assertThat(applied.status()).isEqualTo("APPLY_COMPLETE");
            assertThat(applied.appliedItems()).isEqualTo(1);
            assertThat(service.items(plan.id(),10).getFirst().appliedAt()).isNotNull();
        }
    }
}
