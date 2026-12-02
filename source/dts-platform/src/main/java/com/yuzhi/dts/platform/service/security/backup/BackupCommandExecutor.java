package com.yuzhi.dts.platform.service.security.backup;

import java.nio.file.Path;
import java.util.UUID;

/**
 * Abstraction for executing real backup commands (e.g. bin/dts-backup, pg_dump, or configured script).
 */
public interface BackupCommandExecutor {

    record BackupExecutionRequest(
        UUID planId,
        String targetKey,
        String backupType,
        String scopeType,
        Path targetArtifactPath,
        Integer retentionDays,
        int timeoutSeconds
    ) {}

    record BackupExecutionResult(
        int exitCode,
        boolean timedOut,
        String stdout,
        String stderr,
        Path producedArtifactPath,
        String errorMessage
    ) {
        public boolean succeededProcess() {
            return !timedOut && exitCode == 0;
        }
    }

    BackupExecutionResult execute(BackupExecutionRequest request);
}
