package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.OpenMetadataProperties;
import com.yuzhi.dts.platform.domain.infra.InfraCatalogSyncRun;
import com.yuzhi.dts.platform.repository.infra.InfraCatalogSyncRunRepository;
import com.yuzhi.dts.platform.service.catalog.OpenMetadataAssetSyncService;
import com.yuzhi.dts.platform.service.catalog.OpenMetadataAssetSyncService.SyncResult;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class OpenMetadataSyncCoordinatorTest {

    @Mock
    private OpenMetadataAssetSyncService syncService;

    @Mock
    private InfraCatalogSyncRunRepository syncRunRepository;

    private OpenMetadataProperties properties;
    private OpenMetadataSyncCoordinator coordinator;

    @BeforeEach
    void setUp() {
        properties = new OpenMetadataProperties();
        properties.setEnabled(true);
        coordinator = new OpenMetadataSyncCoordinator(syncService, syncRunRepository, properties, new ObjectMapper());
        when(syncRunRepository.save(any(InfraCatalogSyncRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void aCompletedRunIsRecordedWithItsCounts() {
        when(syncService.syncTables(null, true))
            .thenReturn(Optional.of(new SyncResult(true, null, 7, 5, 40, 1, 0, 0, 8, 2, 3, null, null)));

        assertThat(coordinator.synchronize("scheduled", true)).isPresent();

        InfraCatalogSyncRun run = lastSavedRun();
        assertThat(run.getIntegration()).isEqualTo("OPENMETADATA");
        assertThat(run.getReason()).isEqualTo("scheduled");
        assertThat(run.getStatus()).isEqualTo("SUCCESS");
        assertThat(run.getTablesDiscovered()).isEqualTo(8);
        assertThat(run.getDatasetsCreated()).isEqualTo(2);
        assertThat(run.getDatasetsUpdated()).isEqualTo(5);
        assertThat(run.getDatasetsRemoved()).isEqualTo(3);
        assertThat(run.getColumnsImported()).isEqualTo(40);
        assertThat(run.getDetailsJson()).contains("\"sourceMissingCount\":3");
        assertThat(coordinator.isSyncInProgress()).isFalse();
    }

    @Test
    void anIncompleteListingIsRecordedAsFailedWithItsReason() {
        when(syncService.syncTables(null, false))
            .thenReturn(Optional.of(new SyncResult(true, "连接失败", 1, 1, 4, 0, 1, 0, 1, 1, 0, null, "连接失败")));

        coordinator.synchronize("api:manual", false);

        InfraCatalogSyncRun run = lastSavedRun();
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(run.getError()).isEqualTo("连接失败");
    }

    @Test
    void failedTablesMakeTheRunUnsuccessfulWithoutDiscardingCompletedCounts() {
        when(syncService.syncTables(null, false))
            .thenReturn(Optional.of(new SyncResult(true, "同步完成，跳过 0 个，失败 1 个", 2, 2, 4, 0, 1, 0, 3, 1, 0, null, null)));

        coordinator.synchronize("api:manual", false);

        InfraCatalogSyncRun run = lastSavedRun();
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(run.getError()).isEqualTo("有 1 张表同步失败");
        assertThat(run.getDatasetsCreated()).isEqualTo(1);
        assertThat(run.getDatasetsUpdated()).isEqualTo(1);
        assertThat(run.getDetailsJson()).contains("\"failedCount\":1");
    }

    @Test
    void anUnexpectedFailureIsRecordedAndStillPropagates() {
        when(syncService.syncTables(null, true)).thenThrow(new IllegalStateException("database unavailable"));

        assertThatThrownBy(() -> coordinator.synchronize("scheduled", true)).isInstanceOf(IllegalStateException.class);

        InfraCatalogSyncRun run = lastSavedRun();
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(run.getError()).contains("database unavailable");
        assertThat(coordinator.isSyncInProgress()).isFalse();
    }

    @Test
    void aRunHeldByAnotherInstanceLeavesNoRecord() {
        when(syncService.syncTables(null, true)).thenReturn(Optional.empty());

        assertThat(coordinator.synchronize("scheduled", true)).isEmpty();

        verify(syncRunRepository).delete(any(InfraCatalogSyncRun.class));
    }

    @Test
    void automaticSyncNeedsBothOpenMetadataAndItsOwnSwitch() {
        org.mockito.Mockito.reset(syncRunRepository);
        assertThat(coordinator.isAutoSyncEnabled()).isFalse();
        properties.setAutoSyncEnabled(true);
        assertThat(coordinator.isAutoSyncEnabled()).isTrue();
        properties.setEnabled(false);
        assertThat(coordinator.isAutoSyncEnabled()).isFalse();
        verify(syncService, never()).syncTables(any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    private InfraCatalogSyncRun lastSavedRun() {
        ArgumentCaptor<InfraCatalogSyncRun> saved = ArgumentCaptor.forClass(InfraCatalogSyncRun.class);
        verify(syncRunRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        return saved.getValue();
    }
}
