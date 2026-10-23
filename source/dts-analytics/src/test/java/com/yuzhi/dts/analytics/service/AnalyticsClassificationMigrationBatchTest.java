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
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.HttpClientErrorException;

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
        when(classification.deriveLegacyScreen(bad)).thenThrow(new IllegalArgumentException("Unbound legacy draft"));
        when(classification.deriveLegacyScreen(good)).thenReturn(new AnalyticsConsumerClassificationService.LegacyScreenDerivation(
            new AnalyticsClassificationClient.ClassificationResult(
                "SCREEN","analytics-screen:2","SECRET","snapshot-2",1L,List.of(),"SECRET",List.of()
            ), false
        ));
        var service = new AnalyticsClassificationMigrationService(jdbc,
            mock(AnalyticsCardRepository.class),mock(AnalyticsMetricRepository.class),
            screens,mock(AnalyticsDashboardRepository.class),classification);

        service.applyBatch(run,1,"upgrade:test");

        assertThat(jdbc.queryForObject("SELECT status FROM analytics_classification_migration_item WHERE id=?",String.class,pendingItem))
            .isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject("SELECT status FROM analytics_classification_migration_item WHERE id=?",String.class,failedItem))
            .isEqualTo("FAILED");
        verify(classification,never()).deriveLegacyScreen(bad);
        service.applyBatch(run,1,"upgrade:test");
        verify(classification).deriveLegacyScreen(bad);
        assertThat(jdbc.queryForObject("SELECT applied_items FROM analytics_classification_migration_run WHERE id=?",Long.class,run))
            .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT failed_items FROM analytics_classification_migration_run WHERE id=?",Long.class,run))
            .isEqualTo(1);
    }

    @Test
    void legacyScreenKeptAtItsOldLevelIsRecordedAndPlatformAnswersAreKeptForFailures() {
        JdbcTemplate jdbc = ledger();
        UUID run = UUID.randomUUID(), floorItem = UUID.randomUUID(), failedItem = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO analytics_classification_migration_run
            (id,idempotency_key,status,batch_size,cursor_position,total_items,applied_items,failed_items)
            VALUES(?,?,'DRY_RUN_COMPLETE',25,0,2,0,0)
            """, run, "upgrade-test");
        jdbc.update("""
            INSERT INTO analytics_classification_migration_item
            (id,run_id,sequence_no,entity_type,entity_id,legacy_level,decision,status)
            VALUES(?,?,0,'SCREEN',1,'CONFIDENTIAL','DERIVE','PENDING')
            """, floorItem, run);
        jdbc.update("""
            INSERT INTO analytics_classification_migration_item
            (id,run_id,sequence_no,entity_type,entity_id,legacy_level,decision,status)
            VALUES(?,?,1,'SCREEN',2,'SECRET','DERIVE','PENDING')
            """, failedItem, run);
        AnalyticsScreen kept = new AnalyticsScreen();
        kept.setId(1L);
        kept.setClassification("CONFIDENTIAL");
        AnalyticsScreen broken = new AnalyticsScreen();
        broken.setId(2L);
        broken.setManualClassificationFloor("SECRET");
        var screens = mock(AnalyticsScreenRepository.class);
        when(screens.findById(1L)).thenReturn(Optional.of(kept));
        when(screens.findById(2L)).thenReturn(Optional.of(broken));
        var classification = mock(AnalyticsConsumerClassificationService.class);
        when(classification.deriveLegacyScreen(kept)).thenReturn(new AnalyticsConsumerClassificationService.LegacyScreenDerivation(
            new AnalyticsClassificationClient.ClassificationResult(
                "SCREEN","screen:1","CONFIDENTIAL","snapshot-1",1L,List.of(),"CONFIDENTIAL",List.of()
            ), true
        ));
        when(classification.deriveLegacyScreen(broken)).thenThrow(new AnalyticsClassificationClient.ClassificationContractException(
            "Platform classification contract call failed",
            HttpClientErrorException.create(HttpStatus.UNPROCESSABLE_ENTITY, "Unprocessable", HttpHeaders.EMPTY,
                "{\"code\":\"CONSUMER_CLASSIFICATION_STALE\",\"message\":\"upstream changed\"}".getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8)
        ));
        var service = new AnalyticsClassificationMigrationService(jdbc,
            mock(AnalyticsCardRepository.class),mock(AnalyticsMetricRepository.class),
            screens,mock(AnalyticsDashboardRepository.class),classification);

        service.applyBatch(run,25,"upgrade:test");

        // The old level was applied from the dry run's legacy level although the screen had no floor yet.
        assertThat(kept.getManualClassificationFloor()).isEqualTo("CONFIDENTIAL");
        assertThat(jdbc.queryForObject("SELECT decision||'/'||status FROM analytics_classification_migration_item WHERE id=?",String.class,floorItem))
            .isEqualTo("LEGACY_FLOOR/APPLIED");
        assertThat(jdbc.queryForObject("SELECT error_message FROM analytics_classification_migration_item WHERE id=?",String.class,failedItem))
            .isEqualTo("Platform classification contract call failed: HTTP 422 CONSUMER_CLASSIFICATION_STALE: upstream changed");
        assertThat(jdbc.queryForObject("SELECT status FROM analytics_classification_migration_run WHERE id=?",String.class,run))
            .isEqualTo("FAILED");
    }

    @Test
    void recomputationVisitsScreensBeyondAnUnclassifiedFirstBatchAndIsolatesFailures() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1"));
        jdbc.execute("""
            CREATE TABLE analytics_screen(id BIGINT PRIMARY KEY, archived BOOLEAN,
                classification_evidence_json TEXT, classification_derived_at TIMESTAMP)
            """);
        var screens = mock(AnalyticsScreenRepository.class);
        var classification = mock(AnalyticsConsumerClassificationService.class);
        for (long id = 1; id <= 26; id++) {
            jdbc.update("INSERT INTO analytics_screen VALUES(?, false, ?, CURRENT_TIMESTAMP)",
                id, "{\"legacyFloor\":true}");
            var screen = new AnalyticsScreen();
            screen.setId(id);
            when(screens.findById(id)).thenReturn(Optional.of(screen));
            when(classification.recomputeLegacyFloorScreen(screen)).thenReturn(id == 26);
        }
        var service = new AnalyticsClassificationMigrationService(jdbc,
            mock(AnalyticsCardRepository.class), mock(AnalyticsMetricRepository.class), screens,
            mock(AnalyticsDashboardRepository.class), classification);

        assertThat(service.recomputeLegacyFloorScreens(25)).isZero();
        assertThat(service.recomputeLegacyFloorScreens(25)).isEqualTo(1);
        var first = screens.findById(1L).orElseThrow();
        var second = screens.findById(2L).orElseThrow();
        when(classification.recomputeLegacyFloorScreen(first)).thenThrow(new IllegalArgumentException("bad source"));
        when(classification.recomputeLegacyFloorScreen(second)).thenReturn(true);
        assertThat(service.recomputeLegacyFloorScreens(25)).isEqualTo(1);
    }

    private static JdbcTemplate ledger() {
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
        return jdbc;
    }
}
