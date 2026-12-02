package com.yuzhi.dts.platform.service.security.backup;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Abstraction for executing real backup commands (e.g. bin/dts-backup, pg_dump, configured script,
 * or built-in pure Java JDBC logical snapshot).
 */
public interface BackupCommandExecutor {

    record BackupExecutionRequest(
        UUID planId,
        String targetKey,
        String backupType,
        String scopeType,
        Path targetArtifactPath,
        Integer retentionDays,
        int timeoutSeconds,
        UUID baseRunId,
        String baseArtifactUri,
        String baseChecksum,
        Instant sinceTimestamp
    ) {
        public BackupExecutionRequest(
            UUID planId,
            String targetKey,
            String backupType,
            String scopeType,
            Path targetArtifactPath,
            Integer retentionDays,
            int timeoutSeconds
        ) {
            this(planId, targetKey, backupType, scopeType, targetArtifactPath, retentionDays, timeoutSeconds, null, null, null, null);
        }
    }

    record BackupExecutionResult(
        int exitCode,
        boolean timedOut,
        String stdout,
        String stderr,
        Path producedArtifactPath,
        String errorMessage,
        Map<String, Object> metadata
    ) {
        public BackupExecutionResult(
            int exitCode,
            boolean timedOut,
            String stdout,
            String stderr,
            Path producedArtifactPath,
            String errorMessage
        ) {
            this(exitCode, timedOut, stdout, stderr, producedArtifactPath, errorMessage, Map.of());
        }

        public BackupExecutionResult {
            metadata = metadata == null || metadata.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
        }

        public boolean succeededProcess() {
            return !timedOut && exitCode == 0;
        }
    }

    BackupExecutionResult execute(BackupExecutionRequest request);
}
