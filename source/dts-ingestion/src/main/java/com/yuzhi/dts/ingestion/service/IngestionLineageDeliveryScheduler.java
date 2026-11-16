package com.yuzhi.dts.ingestion.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class IngestionLineageDeliveryScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(IngestionLineageDeliveryScheduler.class);
    private final IngestionLineageDeliveryStore store;
    private final IngestionLineageDeliveryWorker worker;

    public IngestionLineageDeliveryScheduler(IngestionLineageDeliveryStore store, IngestionLineageDeliveryWorker worker) {
        this.store = store;
        this.worker = worker;
    }

    @Scheduled(scheduler = "ingestionLineageScheduler", fixedDelayString = "${dts.ingestion.lineage-delivery-delay-ms:30000}")
    public void deliverDue() {
        for (Long executionId : store.due()) {
            try {
                worker.deliver(executionId);
            } catch (RuntimeException failure) {
                LOG.warn("event=ingestion_lineage_delivery_failed executionId={} errorType={}",
                    executionId, failure.getClass().getSimpleName());
            }
        }
    }
}
