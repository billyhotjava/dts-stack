package com.yuzhi.dts.platform.service.infra;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.OpenMetadataProperties;
import com.yuzhi.dts.platform.domain.infra.InfraCatalogSyncRun;
import com.yuzhi.dts.platform.repository.infra.InfraCatalogSyncRunRepository;
import com.yuzhi.dts.platform.service.catalog.OpenMetadataAssetSyncService;
import com.yuzhi.dts.platform.service.catalog.OpenMetadataAssetSyncService.SyncResult;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.stereotype.Component;

/**
 * Runs the OpenMetadata asset synchronization one at a time and records each run next to the JDBC and
 * Inceptor catalog runs.
 */
@Component
public class OpenMetadataSyncCoordinator {

    public static final String INTEGRATION = "OPENMETADATA";

    private static final Logger LOG = LoggerFactory.getLogger(OpenMetadataSyncCoordinator.class);

    private final OpenMetadataAssetSyncService syncService;
    private final InfraCatalogSyncRunRepository syncRunRepository;
    private final OpenMetadataProperties props;
    private final ObjectMapper objectMapper;
    private final AtomicBoolean syncing = new AtomicBoolean(false);

    public OpenMetadataSyncCoordinator(
        OpenMetadataAssetSyncService syncService,
        InfraCatalogSyncRunRepository syncRunRepository,
        OpenMetadataProperties props,
        ObjectMapper objectMapper
    ) {
        this.syncService = syncService;
        this.syncRunRepository = syncRunRepository;
        this.props = props;
        this.objectMapper = objectMapper;
    }

    public boolean isEnabled() {
        return props.isEnabled();
    }

    public boolean isAutoSyncEnabled() {
        return props.isEnabled() && props.isAutoSyncEnabled();
    }

    public boolean isSyncInProgress() {
        return syncing.get();
    }

    /**
     * @param unattended scheduled runs wait for an open approval batch instead of staging another one
     * @return empty when a run is already in progress on this or another platform instance
     */
    public Optional<SyncResult> synchronize(String reason, boolean unattended) {
        if (!syncing.compareAndSet(false, true)) {
            return Optional.empty();
        }
        try {
            InfraCatalogSyncRun run = startRun(reason);
            Optional<SyncResult> result;
            try {
                result = syncService.syncTables(null, unattended);
            } catch (RuntimeException ex) {
                finishRun(run, null, ex.toString());
                throw ex;
            }
            if (result.isEmpty()) {
                syncRunRepository.delete(run);
                return result;
            }
            SyncResult completed = result.orElseThrow();
            String error = completed.error();
            if (error == null && completed.failedCount() > 0) {
                error = "有 " + completed.failedCount() + " 张表同步失败";
            }
            finishRun(run, completed, error);
            return result;
        } finally {
            syncing.set(false);
        }
    }

    public void synchronizeAsync(String reason, boolean unattended) {
        Thread worker = new Thread(new DelegatingSecurityContextRunnable(() -> {
            try {
                synchronize(reason, unattended);
            } catch (RuntimeException ex) {
                // The failed run is already recorded; this thread has no caller to report to.
                LOG.warn("OpenMetadata asset sync failed ({}): {}", reason, ex.getMessage());
            }
        }), "openmetadata-asset-sync");
        worker.setDaemon(true);
        worker.start();
    }

    private InfraCatalogSyncRun startRun(String reason) {
        InfraCatalogSyncRun run = new InfraCatalogSyncRun();
        run.setIntegration(INTEGRATION);
        run.setReason(reason);
        run.setStatus("RUNNING");
        run.setStartedAt(Instant.now());
        return syncRunRepository.save(run);
    }

    private void finishRun(InfraCatalogSyncRun run, SyncResult result, String error) {
        run.setFinishedAt(Instant.now());
        run.setError(error);
        run.setStatus(error == null ? "SUCCESS" : "FAILED");
        if (result != null) {
            run.setTablesDiscovered(result.discoveredCount());
            run.setTablesCreated(result.createdCount());
            run.setDatasetsCreated(result.createdCount());
            run.setDatasetsUpdated(result.assetCount() - result.createdCount());
            run.setDatasetsRemoved(result.sourceMissingCount());
            run.setColumnsImported(result.columnCount());
            try {
                run.setDetailsJson(objectMapper.writeValueAsString(result));
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException("Cannot serialize OpenMetadata sync result", ex);
            }
        }
        syncRunRepository.save(run);
    }
}
