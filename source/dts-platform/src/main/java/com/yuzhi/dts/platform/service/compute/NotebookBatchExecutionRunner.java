package com.yuzhi.dts.platform.service.compute;

import java.util.Map;
import java.util.UUID;

/**
 * Contract skeleton for headless batch execution of archived NOTEBOOK versions
 * via Airflow + papermill on designated Hygon compute nodes (F6/S3/T03).
 */
public interface NotebookBatchExecutionRunner {

    record BatchExecutionRequest(
        UUID runId,
        UUID scriptId,
        int versionNo,
        String notebookJson,
        String targetNodeCode,
        String profileCode,
        Map<String, Object> parameters,
        int timeoutSeconds
    ) {}

    record BatchExecutionReceipt(
        String executionId,
        String status,
        String outputNotebookPath,
        String outputHtmlPath,
        String message
    ) {}

    boolean isAvailable();

    BatchExecutionReceipt submit(BatchExecutionRequest request);
}
