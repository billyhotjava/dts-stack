package com.yuzhi.dts.ingestion.service;

import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Bounded, per-execution stop-proof observation; unresolved old runs cannot starve newer ones. */
@Component
public class IngestionCancellationObserver {
    private static final Logger LOG = LoggerFactory.getLogger(IngestionCancellationObserver.class);
    private final IngestionExecutionRepository executions;
    private final IngestionExecutionCommandService commands;
    private long afterId;
    private long throughId;

    public IngestionCancellationObserver(IngestionExecutionRepository executions, IngestionExecutionCommandService commands) {
        this.executions = executions;
        this.commands = commands;
    }

    @Scheduled(scheduler = "ingestionControlScheduler", fixedDelayString = "${dts.airflow.cancellation-poll-interval-ms:10000}")
    public void observe() {
        if (afterId >= throughId) {
            afterId = 0;
            throughId = executions.findMaxCancelRequestedExecutionId();
        }
        var batch = executions.findCancellationPollBatch(afterId, throughId, PageRequest.of(0, 50));
        if (batch.isEmpty()) {
            afterId = throughId;
            return;
        }
        for (var execution : batch) {
            afterId = execution.getId();
            try {
                commands.reconcileCancellation(execution.getTask().getId(), execution.getId());
            } catch (RuntimeException failure) {
                // A metadata commit failure belongs to this execution, after its transaction ended.
                LOG.warn("event=ingestion_cancel_poll_failed execution={} error_type={}",
                    execution.getId(), failure.getClass().getSimpleName());
            }
        }
    }
}
