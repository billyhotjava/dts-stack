package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsMetricRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class AnalyticsClassificationRetryTest {
    @Test
    void failedItemsRotateAcrossBatchesAndServiceRestarts() {
        JdbcTemplate jdbc = ledger();
        UUID run = run(jdbc, 2);
        item(jdbc, run, 0, 1);
        item(jdbc, run, 1, 2);
        var screens = mock(AnalyticsScreenRepository.class);
        var bad = screen(1, false);
        var good = screen(2, false);
        when(screens.findById(1L)).thenReturn(Optional.of(bad));
        when(screens.findById(2L)).thenReturn(Optional.of(good));
        var classifier = mock(AnalyticsConsumerClassificationService.class);
        when(classifier.deriveLegacyScreen(bad)).thenThrow(new IllegalArgumentException("unbound draft"));
        when(classifier.deriveLegacyScreen(good)).thenReturn(new AnalyticsConsumerClassificationService.LegacyScreenDerivation(
            new AnalyticsClassificationClient.ClassificationResult("SCREEN", "screen:2", "SECRET", "s2", 1L, List.of(), "SECRET", List.of()), false));
        service(jdbc, screens, classifier).applyBatch(run, 1, "test");
        // Construct a new service to prove that retry progress survives a process restart.
        service(jdbc, screens, classifier).applyBatch(run, 1, "test");
        assertThat(jdbc.queryForObject("select status from analytics_classification_migration_item where entity_id=2", String.class)).isEqualTo("APPLIED");
        verify(classifier).deriveLegacyScreen(good);
        verify(classifier, times(1)).deriveLegacyScreen(bad);
    }

    @Test
    void existingRunSkipsArchivedScreensWithoutDerivingThem() {
        JdbcTemplate jdbc = ledger();
        UUID run = run(jdbc, 1);
        item(jdbc, run, 0, 1);
        var screens = mock(AnalyticsScreenRepository.class);
        when(screens.findById(1L)).thenReturn(Optional.of(screen(1, true)));
        var classifier = mock(AnalyticsConsumerClassificationService.class);
        var result = service(jdbc, screens, classifier).applyBatch(run, 1, "test");
        assertThat(result.status()).isEqualTo("APPLY_COMPLETE");
        assertThat(result.failedItems()).isZero();
        assertThat(jdbc.queryForObject("select status from analytics_classification_migration_item", String.class)).isEqualTo("SKIPPED");
        verifyNoInteractions(classifier);
    }

    @Test
    void newRunDoesNotSeedArchivedScreens() {
        JdbcTemplate jdbc = ledger();
        var screens = mock(AnalyticsScreenRepository.class);
        when(screens.findAll()).thenReturn(List.of(screen(1, true), screen(2, false)));
        var run = service(jdbc, screens, mock(AnalyticsConsumerClassificationService.class)).dryRun("new-run", 25, "test");
        assertThat(run.totalItems()).isEqualTo(1);
        assertThat(jdbc.queryForList("select entity_id from analytics_classification_migration_item", Long.class)).containsExactly(2L);
    }

    private static AnalyticsScreen screen(long id, boolean archived) {
        var s = new AnalyticsScreen(); s.setId(id); s.setArchived(archived); s.setClassification("SECRET"); return s;
    }
    private static AnalyticsClassificationMigrationService service(JdbcTemplate jdbc, AnalyticsScreenRepository screens, AnalyticsConsumerClassificationService classifier) {
        return new AnalyticsClassificationMigrationService(jdbc, mock(AnalyticsCardRepository.class), mock(AnalyticsMetricRepository.class), screens, mock(AnalyticsDashboardRepository.class), classifier);
    }
    private static JdbcTemplate ledger() {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE analytics_classification_migration_run(id UUID PRIMARY KEY,idempotency_key VARCHAR(128),status VARCHAR(32),batch_size INT,cursor_position BIGINT,total_items BIGINT,applied_items BIGINT,failed_items BIGINT,requested_by VARCHAR(128),started_at TIMESTAMP,completed_at TIMESTAMP,paused_at TIMESTAMP,last_error TEXT)");
        jdbc.execute("CREATE TABLE analytics_classification_migration_item(id UUID PRIMARY KEY,run_id UUID,sequence_no BIGINT,entity_type VARCHAR(32),entity_id BIGINT,legacy_level VARCHAR(32),decision VARCHAR(64),status VARCHAR(32),snapshot_id VARCHAR(128),snapshot_version BIGINT,effective_level VARCHAR(32),error_message TEXT,applied_at TIMESTAMP)");
        return jdbc;
    }
    private static UUID run(JdbcTemplate jdbc, long total) {
        UUID run = UUID.randomUUID();
        jdbc.update("insert into analytics_classification_migration_run(id,idempotency_key,status,batch_size,cursor_position,total_items,applied_items,failed_items) values(?,?,'FAILED',1,0,?,0,?)", run, run.toString(), total, total); return run;
    }
    private static void item(JdbcTemplate jdbc, UUID run, long seq, long entity) {
        jdbc.update("insert into analytics_classification_migration_item(id,run_id,sequence_no,entity_type,entity_id,legacy_level,decision,status) values(?,?,?,'SCREEN',?,'SECRET','DERIVE','FAILED')", UUID.randomUUID(), run, seq, entity);
    }
}
