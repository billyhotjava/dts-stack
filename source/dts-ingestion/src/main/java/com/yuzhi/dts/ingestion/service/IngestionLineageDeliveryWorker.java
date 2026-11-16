package com.yuzhi.dts.ingestion.service;

import com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import org.springframework.stereotype.Service;

/** Platform calls run after the claim commits. Both phases replay the same original identity. */
@Service
public class IngestionLineageDeliveryWorker {
    private final IngestionLineageDeliveryStore store;
    private final IngestionLineageExecutionLoader loader;
    private final PlatformInfraClient platform;

    public IngestionLineageDeliveryWorker(IngestionLineageDeliveryStore store,
        IngestionLineageExecutionLoader loader, PlatformInfraClient platform) {
        this.store = store;
        this.loader = loader;
        this.platform = platform;
    }

    public void deliver(long executionId) {
        var attempt = store.claim(executionId);
        if (attempt == null) return;
        try {
            var work = loader.load(executionId);
            if (!platform.syncIngestionExecutionLineage(work.task(), work.execution())) {
                throw new IllegalStateException("平台未确认接入批次的目录登记");
            }
            if (ApiConnectorTypes.isApiSourceType(work.task().getSourceType())
                && !platform.emitIngestionOpenLineageEvent(work.task(), work.execution())) {
                throw new IllegalStateException("平台未确认接入批次的运行血缘");
            }
        } catch (RuntimeException failure) {
            store.fail(attempt, failure);
            return;
        }
        // A failed local receipt commit leaves the lease for replay; it is not a remote failure.
        store.complete(attempt);
    }
}
