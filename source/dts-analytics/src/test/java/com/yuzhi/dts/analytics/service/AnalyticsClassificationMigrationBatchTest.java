package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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

class AnalyticsClassificationMigrationBatchTest {

    @Test
    void failedLegacyDraftDoesNotStarveUnprocessedScreensInSmallBatches() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
        ));
        jdbc.execute("""
            CREATE TABLE analytics_classification_migration_run(
                id UUID PRIMARY KEY,idempotency_key VARCHAR(128),status VARCHAR(32),
                batch_size INT,cursor_position BIGINT,total_items BIGINT,
                applied_items BIGINT,failed_items BIGINT,requested_by VARCHAR(128),
                started_at TIMESTAMP,completed_at TIMESTAMP,paused_at TIMESTAMP,last_error TEXT
            )
            """);
        jdbc.execute("""
            CREATE TABLE analytics_classification_migration_item(
                id UUID PRIMARY KEY,run_id UUID,sequence_no BIGINT,entity_type VARCHAR(32),
                entity_id BIGINT,legacy_level VARCHAR(32),decision VARCHAR(64),status VARCHAR(32),
                snapshot_id VARCHAR(128),snapshot_version BIGINT,effective_level VARCHAR(32),
                error_message TEXT,applied_at TIMESTAMP
            )
            """);
        UUID run = UUID.randomUUID(), failedItem = UUID.randomUUID(), pendingItem = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO analytics_classification_migration_run
            (id,idempotency_key,status,batch_size,cursor_position,total_items,applied_items,failed_items)
            VALUES(?,?,'FAILED',1,1,2,0,1)
            """, run, "upgrade-test");
        jdbc.update("""
            INSERT INTO analytics_classification_migration_item
            (id,run_id,sequence_no,entity_type,entity_id,legacy_level,decision,status)
            VALUES(?,?,0,'SCREEN',1,'SECRET','DERIVE','FAILED')
            """, failedItem, run);
        jdbc.update("""
            INSERT INTO analytics_classification_migration_item
            (id,run_id,sequence_no,entity_type,entity_id,legacy_level,decision,status)
            VALUES(?,?,1,'SCREEN',2,'SECRET','DERIVE','PENDING')
            """, pendingItem, run);
        AnalyticsScreen bad = new AnalyticsScreen();
        bad.setId(1L);
        bad.setManualClassificationFloor("SECRET");
        AnalyticsScreen good = new AnalyticsScreen();
        good.setId(2L);
        good.setManualClassificationFloor("SECRET");
        var screens = mock(AnalyticsScreenRepository.class);
        when(screens.findById(1L)).thenReturn(Optional.of(bad));
        when(screens.findById(2L)).thenReturn(Optional.of(good));
        var classification = mock(AnalyticsConsumerClassificationService.class);
        when(classification.deriveScreen(bad)).thenThrow(new IllegalArgumentException("Unbound legacy draft"));
        when(classification.deriveScreen(good)).thenReturn(new AnalyticsClassificationClient.ClassificationResult(
            "SCREEN","analytics-screen:2","SECRET","snapshot-2",1L,List.of(),"SECRET",List.of()
        ));
        var service = new AnalyticsClassificationMigrationService(jdbc,
            mock(AnalyticsCardRepository.class),mock(AnalyticsMetricRepository.class),
            screens,mock(AnalyticsDashboardRepository.class),classification);

        service.applyBatch(run,1,"upgrade:test");

        assertThat(jdbc.queryForObject("SELECT status FROM analytics_classification_migration_item WHERE id=?",String.class,pendingItem))
            .isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject("SELECT status FROM analytics_classification_migration_item WHERE id=?",String.class,failedItem))
            .isEqualTo("FAILED");
        verify(classification,never()).deriveScreen(bad);
        service.applyBatch(run,1,"upgrade:test");
        verify(classification).deriveScreen(bad);
        assertThat(jdbc.queryForObject("SELECT applied_items FROM analytics_classification_migration_run WHERE id=?",Long.class,run))
            .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT failed_items FROM analytics_classification_migration_run WHERE id=?",Long.class,run))
            .isEqualTo(1);
    }
}
