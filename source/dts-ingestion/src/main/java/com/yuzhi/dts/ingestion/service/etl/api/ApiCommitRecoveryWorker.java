package com.yuzhi.dts.ingestion.service.etl.api;

import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.IngestionTaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Observes original target receipts; never recollects HTTP pages or publishes target data. */
@Component
public class ApiCommitRecoveryWorker {
    private static final Logger LOG = LoggerFactory.getLogger(ApiCommitRecoveryWorker.class);
    private final IngestionExecutionRepository executions;
    private final IngestionTaskService tasks;
    private long cursor;
    private long through;

    public ApiCommitRecoveryWorker(IngestionExecutionRepository executions, IngestionTaskService tasks) {
        this.executions = executions;
        this.tasks = tasks;
    }

    @Scheduled(fixedDelayString = "${dts.ingestion.api.commit-recovery-delay-ms:15000}",
        scheduler = "ingestionApiRecoveryScheduler")
    void recover() {
        if (cursor >= through) {
            cursor = 0L;
            through = executions.findMaxActiveNativeApiId();
        }
        var ids = executions.findActiveNativeApiIds(cursor, through, PageRequest.of(0, 20));
        if (ids.isEmpty()) {
            cursor = through;
            return;
        }
        for (Long id : ids) {
            try {
                tasks.recoverNativeApiCommit(id);
            } catch (Exception failure) {
                // A failed observation retains the attempt/occupancy and does not roll back other recoveries.
                LOG.warn("event=api_commit_recovery_failed execution={} error_type={}", id, failure.getClass().getSimpleName());
            } finally {
                cursor = id;
            }
        }
    }
}
