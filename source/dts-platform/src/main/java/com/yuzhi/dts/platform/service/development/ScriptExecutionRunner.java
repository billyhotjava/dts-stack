package com.yuzhi.dts.platform.service.development;

import java.nio.file.Path;
import java.util.UUID;

/**
 * Pluggable SPI for isolated execution of non-SQL development scripts (PYTHON / SHELL).
 */
public interface ScriptExecutionRunner {

    record ExecutionRequest(
        UUID runId,
        String scriptType,
        String content,
        int timeoutSeconds,
        int maxOutputBytes,
        int maxMemoryMb,
        int maxCpuSeconds,
        int maxProcesses,
        boolean networkDisabled,
        Path workDir
    ) {}

    record ExecutionResult(
        int exitCode,
        boolean timedOut,
        String stdout,
        String stderr,
        String isolationMode
    ) {}

    ExecutionResult execute(ExecutionRequest request) throws Exception;
}
