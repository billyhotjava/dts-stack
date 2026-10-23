package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class AnalyticsClassificationUpgradeWorkerTest {

    private JdbcTemplate jdbc;
    private AnalyticsClassificationMigrationService migration;
    private AnalyticsClassificationUpgradeWorker worker;
    private final UUID runId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1"));
        jdbc.execute("""
            CREATE TABLE analytics_screen (
              id BIGINT PRIMARY KEY, archived BOOLEAN,
              classification VARCHAR(32), manual_classification_floor VARCHAR(32),
              classification_snapshot_id VARCHAR(128),
              classification_derived_at TIMESTAMP, classification_evidence_json TEXT
            )
            """);
        jdbc.execute("CREATE TABLE analytics_classification_migration_run (idempotency_key VARCHAR(128))");
        migration = mock(AnalyticsClassificationMigrationService.class);
        worker = new AnalyticsClassificationUpgradeWorker(jdbc, migration);
    }

    @Test
    void noLegacyScreenDoesNotStartAMigration() {
        worker.runBatch();
        verifyNoInteractions(migration);
    }

    @Test
    void newBlockedDraftsArchivedAndUnclassifiedScreensAreLeftForTheirExistingWorkflow() {
        jdbc.update("INSERT INTO analytics_screen VALUES(1,false,'INTERNAL','INTERNAL',NULL,CURRENT_TIMESTAMP,'blocked')");
        jdbc.update("INSERT INTO analytics_screen VALUES(2,true,'INTERNAL','INTERNAL',NULL,NULL,NULL)");
        jdbc.update("INSERT INTO analytics_screen VALUES(3,false,NULL,NULL,NULL,NULL,NULL)");
        jdbc.update("INSERT INTO analytics_screen VALUES(4,false,'INTERNAL','INTERNAL','already-derived',NULL,NULL)");
        worker.runBatch();
        verifyNoInteractions(migration);
    }

    @Test
    void legacyScreenUsesExistingAuditedMigrationService() {
        legacyScreen();
        when(migration.dryRun(anyString(), anyInt(), anyString())).thenReturn(run("DRY_RUN_COMPLETE"));
        when(migration.applyBatch(eq(runId), anyInt(), anyString())).thenReturn(run("APPLY_COMPLETE"));

        worker.runBatch();

        verify(migration).dryRun("upgrade-v2.2.3-legacy-consumers", 25, "upgrade:v2.2.3");
        verify(migration).applyBatch(runId, 25, "upgrade:v2.2.3");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAUSED", "APPLY_COMPLETE", "DRY_RUN_RUNNING"})
    void operatorPauseAndTerminalStatesAreRespected(String status) {
        legacyScreen();
        when(migration.dryRun(anyString(), anyInt(), anyString())).thenReturn(run(status));
        worker.runBatch();
        verify(migration, never()).applyBatch(any(), anyInt(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "APPLY_RUNNING"})
    void unfinishedRunCanContinueAfterPlatformStartupOrSourceRepair(String status) {
        legacyScreen();
        when(migration.dryRun(anyString(), anyInt(), anyString())).thenReturn(run(status));
        when(migration.applyBatch(eq(runId), anyInt(), anyString())).thenReturn(run("APPLY_COMPLETE"));
        worker.runBatch();
        verify(migration).applyBatch(runId, 25, "upgrade:v2.2.3");
    }

    @Test
    void restartResumesAnExistingRunEvenWhenAllScreensWereAlreadyDerived() {
        jdbc.update("INSERT INTO analytics_classification_migration_run VALUES(?)", "upgrade-v2.2.3-legacy-consumers");
        when(migration.dryRun(anyString(), anyInt(), anyString())).thenReturn(run("APPLY_RUNNING"));
        when(migration.applyBatch(eq(runId), anyInt(), anyString())).thenReturn(run("APPLY_COMPLETE"));
        worker.runBatch();
        verify(migration).applyBatch(runId, 25, "upgrade:v2.2.3");
    }

    @Test
    void unavailablePlatformDoesNotBreakSchedulerAndIsRetriedOnNextTick() {
        legacyScreen();
        when(migration.dryRun(anyString(), anyInt(), anyString()))
            .thenThrow(new IllegalStateException("private backend error"))
            .thenReturn(run("DRY_RUN_COMPLETE"));
        when(migration.applyBatch(eq(runId), anyInt(), anyString())).thenReturn(run("APPLY_COMPLETE"));

        assertThatCode(worker::runBatch).doesNotThrowAnyException();
        worker.runBatch();

        verify(migration, times(2)).dryRun(anyString(), anyInt(), anyString());
        verify(migration).applyBatch(runId, 25, "upgrade:v2.2.3");
    }

    @Test
    void legacyFloorScreensAreRecomputedEvenAfterTheUpgradeRunFinished() {
        legacyScreen();
        when(migration.dryRun(anyString(), anyInt(), anyString())).thenReturn(run("APPLY_COMPLETE"));
        worker.runBatch();
        when(migration.recomputeLegacyFloorScreens(25)).thenThrow(new IllegalStateException("platform down")).thenReturn(2);

        assertThatCode(worker::recomputeLegacyFloorScreens).doesNotThrowAnyException();
        worker.recomputeLegacyFloorScreens();

        verify(migration, times(2)).recomputeLegacyFloorScreens(25);
    }

    private void legacyScreen() {
        jdbc.update("INSERT INTO analytics_screen VALUES(1,false,'SECRET','SECRET',NULL,NULL,NULL)");
    }

    private AnalyticsClassificationMigrationService.RunView run(String status) {
        return new AnalyticsClassificationMigrationService.RunView(
            runId, "upgrade-v2.2.3-legacy-consumers", status, 25, 0,
            1, 0, 0, "upgrade:v2.2.3", null, null, null, null
        );
    }
}
