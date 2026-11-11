package com.yuzhi.dts.platform.service.modeling;

import java.time.Instant;
import java.util.UUID;

/** Read-only facts from the canonical target, sealed task revision and latest execution. */
public record ModelOdsIngestionObservation(
    UUID modelSpecId, String tableName, String dataState, boolean currentStructure, boolean suspended,
    Long taskId, boolean currentBinding, Long executionId, boolean currentExecution, boolean sealed,
    String syncMode, String executionStatus, Long rowsRead, Long rowsWritten, Long rowsFailed,
    boolean overflow, Instant completedAt
) {}
