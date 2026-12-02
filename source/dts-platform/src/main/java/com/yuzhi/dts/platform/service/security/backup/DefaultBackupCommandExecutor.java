package com.yuzhi.dts.platform.service.security.backup;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Default {@link BackupCommandExecutor} invoking a configured backup command/script
 * ({@code dts.backup.command}), {@code bin/dts-backup}, or {@code pg_dump} when available;
 * seamlessly delegates to {@link JdbcBackupSnapshotExecutor} when running in slim JRE containers
 * without external backup binaries.
 */
@Component
public class DefaultBackupCommandExecutor implements BackupCommandExecutor {

    private static final int MAX_STREAM_BYTES = 64 * 1024;
    private static final int DEFAULT_TIMEOUT_SECONDS = 600;

    private final String configuredCommand;
    private final int defaultTimeoutSeconds;
    private final JdbcBackupSnapshotExecutor jdbcSnapshotExecutor;

    public DefaultBackupCommandExecutor(String configuredCommand, int defaultTimeoutSeconds) {
        this(configuredCommand, defaultTimeoutSeconds, null);
    }

    @Autowired
    public DefaultBackupCommandExecutor(
        @Value("${dts.backup.command:}") String configuredCommand,
        @Value("${dts.backup.timeout-seconds:600}") int defaultTimeoutSeconds,
        @Nullable JdbcBackupSnapshotExecutor jdbcSnapshotExecutor
    ) {
        this.configuredCommand = configuredCommand != null ? configuredCommand.trim() : "";
        this.defaultTimeoutSeconds = defaultTimeoutSeconds > 0 ? defaultTimeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
        this.jdbcSnapshotExecutor = jdbcSnapshotExecutor;
    }

    @Nullable
    JdbcBackupSnapshotExecutor getJdbcSnapshotExecutor() {
        return jdbcSnapshotExecutor;
    }

    @Override
    public BackupExecutionResult execute(BackupExecutionRequest request) {
        if (request == null || request.targetArtifactPath() == null) {
            return new BackupExecutionResult(-1, false, "", "", null, "备份执行参数缺失");
        }

        if ("builtin:jdbc".equalsIgnoreCase(configuredCommand) || "jdbc".equalsIgnoreCase(configuredCommand)) {
            if (jdbcSnapshotExecutor != null) {
                return jdbcSnapshotExecutor.execute(request);
            }
            return new BackupExecutionResult(
                127,
                false,
                "",
                "",
                request.targetArtifactPath(),
                "已指定内置 JDBC 快照模式，但 JdbcBackupSnapshotExecutor 未启用"
            );
        }

        List<String> baseCmd = resolveCommandTokens();
        if (baseCmd.isEmpty()) {
            if (jdbcSnapshotExecutor != null) {
                return jdbcSnapshotExecutor.execute(request);
            }
            return new BackupExecutionResult(
                127,
                false,
                "",
                "",
                request.targetArtifactPath(),
                "未配置有效的备份命令 (dts.backup.command)，且未检测到可执行的 bin/dts-backup、pg_dump 或内置 JDBC 快照执行器"
            );
        }

        String executable = baseCmd.get(0);
        if (executable.contains("/") || executable.contains("\\")) {
            if (!Files.exists(Path.of(executable))) {
                return new BackupExecutionResult(
                    127,
                    false,
                    "",
                    "",
                    request.targetArtifactPath(),
                    "备份执行命令不存在：" + executable
                );
            }
        } else {
            Path resolved = resolveExecutableOnPath(executable);
            if (resolved == null) {
                return new BackupExecutionResult(
                    127,
                    false,
                    "",
                    "",
                    request.targetArtifactPath(),
                    "备份执行命令不存在：" + executable
                );
            }
        }

        Path targetArtifact = request.targetArtifactPath();
        Path parentDir = targetArtifact.getParent();
        if (parentDir != null) {
            try {
                Files.createDirectories(parentDir);
            } catch (Exception ex) {
                return new BackupExecutionResult(
                    -1,
                    false,
                    "",
                    "",
                    targetArtifact,
                    "无法创建备份存储目录 " + parentDir + "：" + ex.getMessage()
                );
            }
        }

        String backupType = StringUtils.hasText(request.backupType())
            ? request.backupType().trim().toUpperCase(Locale.ROOT)
            : "FULL";
        String scopeType = StringUtils.hasText(request.scopeType())
            ? request.scopeType().trim().toUpperCase(Locale.ROOT)
            : "FULL_DB";
        String targetKey = StringUtils.hasText(request.targetKey()) ? request.targetKey().trim() : "default";

        boolean isDtsBackupScript = executable.endsWith("dts-backup");
        boolean isPgDump = executable.endsWith("pg_dump");
        String engineName = isDtsBackupScript ? "DTS_BACKUP_SCRIPT" : (isPgDump ? "PG_DUMP" : "EXTERNAL_COMMAND");

        List<String> command = new ArrayList<>(baseCmd);
        if (isDtsBackupScript) {
            command.add("--mode");
            command.add("INCREMENTAL".equals(backupType) ? "incremental" : "full");
            command.add("--dir");
            command.add((parentDir != null ? parentDir : Path.of(".")).toAbsolutePath().toString());
            if (request.retentionDays() != null && request.retentionDays() > 0) {
                command.add("--retention-days");
                command.add(String.valueOf(request.retentionDays()));
            }
        } else if (isPgDump) {
            command.add("-Fc");
            command.add("-f");
            command.add(targetArtifact.toAbsolutePath().toString());
        } else {
            command.add("--type");
            command.add(backupType);
            command.add("--scope");
            command.add(scopeType);
            command.add("--target");
            command.add(targetKey);
            command.add("--output");
            command.add(targetArtifact.toAbsolutePath().toString());
        }

        int timeoutSec = request.timeoutSeconds() > 0 ? request.timeoutSeconds() : defaultTimeoutSeconds;
        Instant startedAt = Instant.now();

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.environment().put("DTS_BACKUP_TYPE", backupType);
        pb.environment().put("DTS_BACKUP_SCOPE", scopeType);
        pb.environment().put("DTS_BACKUP_TARGET", targetKey);
        pb.environment().put("DTS_BACKUP_OUTPUT", targetArtifact.toAbsolutePath().toString());
        if (request.planId() != null) {
            pb.environment().put("DTS_BACKUP_PLAN_ID", request.planId().toString());
        }
        if (request.baseRunId() != null) {
            pb.environment().put("DTS_BACKUP_BASE_RUN_ID", request.baseRunId().toString());
        }
        if (request.sinceTimestamp() != null) {
            pb.environment().put("DTS_BACKUP_SINCE_TIMESTAMP", request.sinceTimestamp().toString());
        }

        Process process;
        try {
            process = pb.start();
        } catch (IOException ex) {
            return new BackupExecutionResult(
                127,
                false,
                "",
                "",
                targetArtifact,
                "启动备份命令失败：" + ex.getMessage()
            );
        }

        CompletableFuture<String> stdoutFuture = readStreamBoundedAsync(process.getInputStream());
        CompletableFuture<String> stderrFuture = readStreamBoundedAsync(process.getErrorStream());

        try {
            boolean finished = process.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!finished) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
                String stdout = stdoutFuture.completeOnTimeout("", 2, TimeUnit.SECONDS).join();
                String stderr = stderrFuture.completeOnTimeout("", 2, TimeUnit.SECONDS).join();
                return new BackupExecutionResult(
                    -1,
                    true,
                    stdout,
                    stderr,
                    targetArtifact,
                    "备份命令执行超时（" + timeoutSec + "s）已强制终止"
                );
            }
            int exitCode = process.exitValue();
            String stdout = stdoutFuture.completeOnTimeout("", 5, TimeUnit.SECONDS).join();
            String stderr = stderrFuture.completeOnTimeout("", 5, TimeUnit.SECONDS).join();
            Path produced = targetArtifact;
            if (exitCode == 0 && isDtsBackupScript && !Files.exists(targetArtifact) && parentDir != null) {
                produced = resolveNewestArtifactInDir(parentDir, startedAt).orElse(targetArtifact);
            }
            String errMsg = exitCode == 0
                ? null
                : (StringUtils.hasText(stderr) ? truncate(stderr, 512) : "备份命令返回非零退出码：" + exitCode);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("engine", engineName);
            metadata.put("requestedMode", backupType);
            metadata.put("effectiveMode", backupType);
            metadata.put("scopeType", scopeType);
            if (request.baseRunId() != null) {
                metadata.put("parentRunId", request.baseRunId().toString());
            }
            return new BackupExecutionResult(exitCode, false, stdout, stderr, produced, errMsg, metadata);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            return new BackupExecutionResult(-1, false, "", "", targetArtifact, "备份命令执行被中断");
        }
    }

    private List<String> resolveCommandTokens() {
        if (StringUtils.hasText(configuredCommand)) {
            List<String> tokens = new ArrayList<>();
            for (String token : configuredCommand.trim().split("\\s+")) {
                if (StringUtils.hasText(token)) {
                    tokens.add(token);
                }
            }
            return tokens;
        }
        for (String candidate : List.of("bin/dts-backup", "/opt/dts/bin/dts-backup")) {
            Path p = Path.of(candidate);
            if (Files.isRegularFile(p) && Files.isExecutable(p)) {
                return List.of(p.toAbsolutePath().toString());
            }
        }
        Path pgDump = resolveExecutableOnPath("pg_dump");
        if (pgDump != null) {
            return List.of(pgDump.toAbsolutePath().toString());
        }
        return List.of();
    }

    @Nullable
    private Path resolveExecutableOnPath(String binaryName) {
        if (!StringUtils.hasText(binaryName)) {
            return null;
        }
        String pathEnv = System.getenv("PATH");
        if (!StringUtils.hasText(pathEnv)) {
            return null;
        }
        String separator = System.getProperty("path.separator", ":");
        for (String dir : pathEnv.split(Pattern.quote(separator))) {
            if (!StringUtils.hasText(dir)) {
                continue;
            }
            try {
                Path candidate = Path.of(dir.trim(), binaryName);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    return candidate;
                }
            } catch (Exception ignored) {
                // skip malformed PATH segment
            }
        }
        return null;
    }

    private java.util.Optional<Path> resolveNewestArtifactInDir(Path baseDir, Instant notBefore) {
        try (Stream<Path> walk = Files.walk(baseDir, 2)) {
            return walk
                .filter(Files::isRegularFile)
                .filter(p -> {
                    try {
                        return Files.size(p) > 0 && !Files.getLastModifiedTime(p).toInstant().isBefore(notBefore.minusSeconds(2));
                    } catch (IOException ex) {
                        return false;
                    }
                })
                .filter(p -> {
                    String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                    return name.endsWith(".dump") || name.endsWith(".tar.gz") || name.equals("backup-manifest.json") || name.equals("sha256sums");
                })
                .max(Comparator.comparingLong(p -> {
                    try {
                        return Files.getLastModifiedTime(p).toMillis();
                    } catch (IOException ex) {
                        return 0L;
                    }
                }));
        } catch (IOException ex) {
            return java.util.Optional.empty();
        }
    }

    private CompletableFuture<String> readStreamBoundedAsync(InputStream in) {
        return CompletableFuture.supplyAsync(() -> {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream stream = in) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = stream.read(buf)) != -1) {
                    if (out.size() < MAX_STREAM_BYTES) {
                        int allowed = Math.min(n, MAX_STREAM_BYTES - out.size());
                        out.write(buf, 0, allowed);
                    }
                }
            } catch (IOException ignored) {}
            return out.toString(StandardCharsets.UTF_8);
        });
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }
}
