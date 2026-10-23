package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.catalog.CatalogClassificationMigrationService.DryRunCommand;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationMigrationService.MigrationRunView;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CatalogClassificationUpgradeWorkerTest {

    private final UUID runId = UUID.randomUUID();
    private CatalogClassificationMigrationService migration;
    private CatalogClassificationUpgradeWorker worker;

    @BeforeEach
    void setUp() {
        migration = mock(CatalogClassificationMigrationService.class);
        worker = new CatalogClassificationUpgradeWorker(migration);
    }

    @Test
    void dryRunsOnceUnderTheUpgradeKeyAndAppliesUntilTheRunEnds() {
        when(migration.dryRun(any(), anyString())).thenReturn(run("DRY_RUN_COMPLETE"), run("APPLY_RUNNING"));
        when(migration.applyBatch(eq(runId), anyInt(), anyString())).thenReturn(run("APPLY_RUNNING"), run("APPLY_COMPLETE"));

        worker.runBatch();
        worker.runBatch();
        worker.runBatch();

        verify(migration, times(2)).dryRun(new DryRunCommand("upgrade-v2.2.3-legacy-catalog", 500), "upgrade:v2.2.3");
        verify(migration, times(2)).applyBatch(runId, 500, "upgrade:v2.2.3");
    }

    @Test
    void blockedItemsEndTheRunInReconciliationDifferencesWhichAreNotRetried() {
        // Every 06patch site has unclassified datasets (BLOCKED_MISSING), so reconciliation reports them.
        when(migration.dryRun(any(), anyString())).thenReturn(run("APPLY_RUNNING"));
        when(migration.applyBatch(eq(runId), anyInt(), anyString())).thenReturn(run("RECONCILIATION_FAILED"));

        worker.runBatch();
        worker.runBatch();

        verify(migration, times(1)).applyBatch(any(), anyInt(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = { "PAUSED", "DRY_RUN_RUNNING" })
    void operatorPauseAndUnfinishedPlanningAreLeftAlone(String status) {
        when(migration.dryRun(any(), anyString())).thenReturn(run(status));
        worker.runBatch();
        worker.runBatch();
        verify(migration, never()).applyBatch(any(), anyInt(), anyString());
        verify(migration, times(2)).dryRun(any(), anyString());
    }

    @Test
    void failuresDoNotBreakTheSchedulerAndAreRetriedNextTick() {
        when(migration.dryRun(any(), anyString())).thenThrow(new IllegalStateException("db busy")).thenReturn(run("APPLY_COMPLETE"));

        assertThatCode(worker::runBatch).doesNotThrowAnyException();
        worker.runBatch();
        worker.runBatch();

        verify(migration, times(2)).dryRun(any(), anyString());
    }

    private MigrationRunView run(String status) {
        return new MigrationRunView(runId, "upgrade-v2.2.3-legacy-catalog", "DRY_RUN", status, 500, 0, 10, 8, 2, 8, 2,
            null, "upgrade:v2.2.3", null, null, null, null, 1);
    }
}
