package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Automated & manual retention cleanup for expired ingestion execution artifacts and unreferenced uploaded temp files.
 *
 * <p>Safety invariants:
 * <ul>
 *   <li>Never deletes files referenced by any non-deleted task (draft/active/paused) or any active/in-flight execution.</li>
 *   <li>Delegates execution-owned DAG/Addax job deletion to {@link IngestionRuntimeArtifactService} (which verifies
 *       terminal state, Airflow quiescence, writer stop proof, shared references, and SHA-256 content integrity).</li>
 *   <li>Never traverses symlinks or paths outside the managed uploads root, and never exposes host paths in reports.</li>
 * </ul>
 */
@Service
public class IngestionRunArtifactRetentionService {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionRunArtifactRetentionService.class);
    private static final List<String> ACTIVE_EXECUTION_STATUSES = List.of(
        "preparing",
        "pending",
        "queued",
        "running",
        "cancel_requested"
    );
    private static final int MAX_REPORTED_CANDIDATES = 200;
    private static final int EXECUTION_PAGE_SIZE = 20;

    private final IngestionExecutionRepository executionRepository;
    private final IngestionTaskRepository taskRepository;
    private final IngestionRuntimeArtifactService runtimeArtifactService;
    private final Supplier<Path> uploadsDirSupplier;
    private final AuditService auditService;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final int defaultRetentionDays;
    private final boolean scheduledEnabled;
    private final int maxExecutionsPerRun;
    private final int maxUploadFilesPerRun;

    @Autowired
    public IngestionRunArtifactRetentionService(
        IngestionExecutionRepository executionRepository,
        IngestionTaskRepository taskRepository,
        IngestionRuntimeArtifactService runtimeArtifactService,
        FileUploadService fileUploadService,
        AuditService auditService,
        MeterRegistry meterRegistry,
        @Value("${dts.ingestion.retention.days:30}") int defaultRetentionDays,
        @Value("${dts.ingestion.retention.enabled:false}") boolean scheduledEnabled,
        @Value("${dts.ingestion.retention.max-executions-per-run:100}") int maxExecutionsPerRun,
        @Value("${dts.ingestion.retention.max-upload-files-per-run:500}") int maxUploadFilesPerRun
    ) {
        this(
            executionRepository,
            taskRepository,
            runtimeArtifactService,
            () -> {
                if (fileUploadService == null) {
                    return null;
                }
                String jobDir = fileUploadService.resolveJobDir();
                return StringUtils.hasText(jobDir) ? Paths.get(jobDir, "uploads") : null;
            },
            auditService,
            meterRegistry,
            Clock.systemUTC(),
            defaultRetentionDays,
            scheduledEnabled,
            maxExecutionsPerRun,
            maxUploadFilesPerRun
        );
    }

    IngestionRunArtifactRetentionService(
        IngestionExecutionRepository executionRepository,
        IngestionTaskRepository taskRepository,
        IngestionRuntimeArtifactService runtimeArtifactService,
        Supplier<Path> uploadsDirSupplier,
        AuditService auditService,
        MeterRegistry meterRegistry,
        Clock clock,
        int defaultRetentionDays,
        boolean scheduledEnabled,
        int maxExecutionsPerRun,
        int maxUploadFilesPerRun
    ) {
        validateRetentionDays(defaultRetentionDays);
        this.executionRepository = executionRepository;
        this.taskRepository = taskRepository;
        this.runtimeArtifactService = runtimeArtifactService;
        this.uploadsDirSupplier = uploadsDirSupplier == null ? () -> null : uploadsDirSupplier;
        this.auditService = auditService;
        this.meterRegistry = meterRegistry;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.defaultRetentionDays = defaultRetentionDays;
        this.scheduledEnabled = scheduledEnabled;
        this.maxExecutionsPerRun = Math.max(1, Math.min(1000, maxExecutionsPerRun));
        this.maxUploadFilesPerRun = Math.max(1, Math.min(5000, maxUploadFilesPerRun));
    }

    public record ArtifactCandidateSummary(String kind, String name, long bytes, Long executionId) {}

    public record CleanupReport(
        boolean dryRun,
        int retentionDays,
        Instant cutoff,
        Instant executedAt,
        int executionsScanned,
        int executionsEligible,
        int executionsCleaned,
        int executionsSkipped,
        int executionsFailed,
        int uploadFilesScanned,
        int uploadFilesEligible,
        int uploadFilesDeleted,
        int uploadFilesSkippedProtected,
        int uploadFilesSkippedWithinRetention,
        int totalFilesDeleted,
        long reclaimedBytes,
        List<ArtifactCandidateSummary> candidateFiles
    ) {}

    @Scheduled(scheduler = "ingestionArtifactScheduler", cron = "${dts.ingestion.retention.cron:0 30 3 * * *}")
    public void scheduledCleanup() {
        if (!scheduledEnabled) {
            return;
        }
        CleanupReport report = cleanupExpiredArtifacts(false, defaultRetentionDays);
        LOG.info(
            "event=ingestion_retention_scheduled_cleanup retentionDays={} executionsCleaned={} uploadFilesDeleted={} reclaimedBytes={}",
            report.retentionDays(),
            report.executionsCleaned(),
            report.uploadFilesDeleted(),
            report.reclaimedBytes()
        );
    }

    public CleanupReport cleanupExpiredArtifacts(boolean dryRun) {
        return cleanupExpiredArtifacts(dryRun, defaultRetentionDays);
    }

    public CleanupReport cleanupExpiredArtifacts(boolean dryRun, Integer retentionDaysOverride) {
        int effectiveDays = retentionDaysOverride == null ? defaultRetentionDays : retentionDaysOverride;
        validateRetentionDays(effectiveDays);
        Instant now = clock.instant();
        Instant cutoff = now.minus(effectiveDays, ChronoUnit.DAYS);

        List<ArtifactCandidateSummary> candidateFiles = new ArrayList<>();
        ExecutionCleanupStats execStats = cleanupExpiredExecutionArtifacts(dryRun, cutoff, candidateFiles);
        UploadCleanupStats uploadStats = cleanupExpiredUploadFiles(dryRun, cutoff, candidateFiles);

        int totalDeleted = execStats.filesDeleted + uploadStats.filesDeleted;
        long totalReclaimedBytes = execStats.reclaimedBytes + uploadStats.reclaimedBytes;

        if (!dryRun) {
            recordMetricsAndAudit(effectiveDays, cutoff, execStats, uploadStats, totalDeleted, totalReclaimedBytes);
        }

        return new CleanupReport(
            dryRun,
            effectiveDays,
            cutoff,
            now,
            execStats.scanned,
            execStats.eligible,
            execStats.cleaned,
            execStats.skipped,
            execStats.failed,
            uploadStats.scanned,
            uploadStats.eligible,
            uploadStats.filesDeleted,
            uploadStats.skippedProtected,
            uploadStats.skippedWithinRetention,
            totalDeleted,
            totalReclaimedBytes,
            List.copyOf(candidateFiles)
        );
    }

    public int getDefaultRetentionDays() {
        return defaultRetentionDays;
    }

    public static void validateRetentionDays(int days) {
        if (days < 1 || days > 3650) {
            throw new IllegalArgumentException("ARTIFACT_RETENTION_INVALID：保留天数必须在 1～3650 之间");
        }
    }

    private ExecutionCleanupStats cleanupExpiredExecutionArtifacts(
        boolean dryRun,
        Instant cutoff,
        List<ArtifactCandidateSummary> candidateFiles
    ) {
        ExecutionCleanupStats stats = new ExecutionCleanupStats();
        if (executionRepository == null || runtimeArtifactService == null) {
            return stats;
        }
        long afterId = 0L;
        while (stats.scanned < maxExecutionsPerRun) {
            int remaining = maxExecutionsPerRun - stats.scanned;
            int batchSize = Math.min(EXECUTION_PAGE_SIZE, remaining);
            List<IngestionExecutionRepository.ArtifactCandidate> candidates =
                executionRepository.findArtifactCandidates(afterId, cutoff, PageRequest.of(0, batchSize));
            if (candidates == null || candidates.isEmpty()) {
                break;
            }
            for (IngestionExecutionRepository.ArtifactCandidate candidate : candidates) {
                stats.scanned++;
                afterId = candidate.getId();
                try {
                    IngestionRuntimeArtifactService.Preview preview =
                        runtimeArtifactService.preview(candidate.getTaskId(), candidate.getId());
                    if (!preview.eligible()) {
                        stats.skipped++;
                        continue;
                    }
                    stats.eligible++;
                    long presentBytes = 0L;
                    int presentFiles = 0;
                    for (IngestionRuntimeArtifactService.FilePreview file : preview.files()) {
                        if (file.present()) {
                            presentFiles++;
                            presentBytes += Math.max(0L, file.bytes());
                            if (candidateFiles.size() < MAX_REPORTED_CANDIDATES) {
                                candidateFiles.add(
                                    new ArtifactCandidateSummary(file.kind(), file.name(), file.bytes(), candidate.getId())
                                );
                            }
                        }
                    }
                    if (!dryRun) {
                        runtimeArtifactService.cleanup(candidate.getTaskId(), candidate.getId(), preview.manifestChecksum());
                        stats.cleaned++;
                        stats.filesDeleted += presentFiles;
                        stats.reclaimedBytes += presentBytes;
                    } else {
                        stats.reclaimedBytes += presentBytes;
                    }
                } catch (IOException | RuntimeException failure) {
                    stats.failed++;
                    LOG.warn(
                        "event=ingestion_retention_execution_cleanup_failed task={} execution={} error_type={}",
                        candidate.getTaskId(),
                        candidate.getId(),
                        failure.getClass().getSimpleName()
                    );
                }
            }
            if (candidates.size() < batchSize) {
                break;
            }
        }
        return stats;
    }

    private UploadCleanupStats cleanupExpiredUploadFiles(
        boolean dryRun,
        Instant cutoff,
        List<ArtifactCandidateSummary> candidateFiles
    ) {
        UploadCleanupStats stats = new UploadCleanupStats();
        Path uploadsDir = uploadsDirSupplier.get();
        if (uploadsDir == null || !Files.isDirectory(uploadsDir)) {
            return stats;
        }
        Path realUploadsDir;
        try {
            realUploadsDir = uploadsDir.toRealPath();
        } catch (IOException ex) {
            LOG.warn("event=ingestion_retention_uploads_unresolvable error_type={}", ex.getClass().getSimpleName());
            return stats;
        }

        Set<String> protectedTokens = collectProtectedFileTokens();
        try (Stream<Path> entries = Files.list(realUploadsDir)) {
            List<Path> sorted = entries.sorted().limit(maxUploadFilesPerRun).toList();
            for (Path entry : sorted) {
                stats.scanned++;
                BasicFileAttributes attrs;
                try {
                    attrs = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (IOException ex) {
                    continue;
                }
                if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                    stats.skippedProtected++;
                    continue;
                }
                Path normalized = entry.toAbsolutePath().normalize();
                if (!realUploadsDir.equals(normalized.getParent())) {
                    stats.skippedProtected++;
                    continue;
                }
                String fileName = normalized.getFileName().toString();
                if (isProtectedUpload(fileName, protectedTokens)) {
                    stats.skippedProtected++;
                    continue;
                }
                Instant lastModified = attrs.lastModifiedTime().toInstant();
                if (!lastModified.isBefore(cutoff)) {
                    stats.skippedWithinRetention++;
                    continue;
                }
                stats.eligible++;
                long size = Math.max(0L, attrs.size());
                if (candidateFiles.size() < MAX_REPORTED_CANDIDATES) {
                    candidateFiles.add(new ArtifactCandidateSummary("upload", fileName, size, null));
                }
                if (!dryRun) {
                    try {
                        if (Files.deleteIfExists(normalized)) {
                            stats.filesDeleted++;
                            stats.reclaimedBytes += size;
                        }
                    } catch (IOException ex) {
                        LOG.warn(
                            "event=ingestion_retention_upload_delete_failed file={} error_type={}",
                            fileName,
                            ex.getClass().getSimpleName()
                        );
                    }
                } else {
                    stats.reclaimedBytes += size;
                }
            }
        } catch (IOException ex) {
            LOG.warn("event=ingestion_retention_uploads_scan_failed error_type={}", ex.getClass().getSimpleName());
        }
        return stats;
    }

    private Set<String> collectProtectedFileTokens() {
        Set<String> tokens = new LinkedHashSet<>();
        if (taskRepository != null) {
            List<IngestionTask> tasks = taskRepository.findAll();
            if (tasks != null) {
                for (IngestionTask task : tasks) {
                    if (task == null || "deleted".equalsIgnoreCase(safeTrim(task.getStatus()))) {
                        continue;
                    }
                    extractFileTokens(task.getSourceConfig(), tokens);
                    extractFileTokens(task.getClassificationSeal(), tokens);
                }
            }
        }
        if (executionRepository != null) {
            List<IngestionExecution> activeExecutions = executionRepository.findByStatusesIgnoreCase(ACTIVE_EXECUTION_STATUSES);
            if (activeExecutions != null) {
                for (IngestionExecution execution : activeExecutions) {
                    if (execution == null) {
                        continue;
                    }
                    if (execution.getTask() != null) {
                        extractFileTokens(execution.getTask().getSourceConfig(), tokens);
                        extractFileTokens(execution.getTask().getClassificationSeal(), tokens);
                    }
                    extractFileTokens(execution.getSourceTables(), tokens);
                    extractFileTokens(execution.getRuntimeControlSnapshot(), tokens);
                    extractFileTokens(execution.getRuntimeArtifacts(), tokens);
                }
            }
        }
        return tokens;
    }

    private void extractFileTokens(JsonNode node, Set<String> sink) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return;
        }
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                String key = entry.getKey() == null ? "" : entry.getKey().toLowerCase(Locale.ROOT);
                JsonNode val = entry.getValue();
                if (val == null || val.isNull()) {
                    continue;
                }
                if (val.isTextual() && isFileReferenceKey(key)) {
                    addFileToken(val.asText(), sink);
                } else if (val.isArray() && isFileReferenceKey(key)) {
                    for (JsonNode item : val) {
                        if (item != null && item.isTextual()) {
                            addFileToken(item.asText(), sink);
                        } else {
                            extractFileTokens(item, sink);
                        }
                    }
                } else if (val.isObject() || val.isArray()) {
                    extractFileTokens(val, sink);
                }
            }
            return;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                extractFileTokens(item, sink);
            }
        }
    }

    private static boolean isFileReferenceKey(String lowerKey) {
        return "_fileid".equals(lowerKey)
            || "fileid".equals(lowerKey)
            || "path".equals(lowerKey)
            || "filepath".equals(lowerKey)
            || "hostpath".equals(lowerKey)
            || "containerpath".equals(lowerKey)
            || "sourcefile".equals(lowerKey)
            || "storedname".equals(lowerKey);
    }

    private static void addFileToken(String raw, Set<String> sink) {
        String trimmed = safeTrim(raw);
        if (!StringUtils.hasText(trimmed)) {
            return;
        }
        sink.add(trimmed);
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        if (slash >= 0 && slash < trimmed.length() - 1) {
            String baseName = trimmed.substring(slash + 1).trim();
            if (StringUtils.hasText(baseName)) {
                sink.add(baseName);
            }
        }
    }

    private static boolean isProtectedUpload(String fileName, Set<String> protectedTokens) {
        if (!StringUtils.hasText(fileName) || protectedTokens.isEmpty()) {
            return false;
        }
        if (protectedTokens.contains(fileName)) {
            return true;
        }
        for (String token : protectedTokens) {
            if (fileName.startsWith(token + "_") || fileName.startsWith(token + ".")) {
                return true;
            }
        }
        return false;
    }

    private void recordMetricsAndAudit(
        int effectiveDays,
        Instant cutoff,
        ExecutionCleanupStats execStats,
        UploadCleanupStats uploadStats,
        int totalDeleted,
        long totalReclaimedBytes
    ) {
        if (meterRegistry != null) {
            if (totalDeleted > 0) {
                meterRegistry.counter("dts.ingestion.retention.deleted").increment(totalDeleted);
            }
            int totalSkipped = execStats.skipped + uploadStats.skippedProtected + uploadStats.skippedWithinRetention;
            if (totalSkipped > 0) {
                meterRegistry.counter("dts.ingestion.retention.skipped").increment(totalSkipped);
            }
        }
        if (auditService != null) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("retentionDays", effectiveDays);
            details.put("cutoff", cutoff.toString());
            details.put("executionsCleaned", execStats.cleaned);
            details.put("executionsSkipped", execStats.skipped);
            details.put("uploadFilesDeleted", uploadStats.filesDeleted);
            details.put("uploadFilesSkippedProtected", uploadStats.skippedProtected);
            details.put("totalFilesDeleted", totalDeleted);
            details.put("reclaimedBytes", totalReclaimedBytes);
            auditService.auditAction(
                "INGESTION_ARTIFACT_RETENTION_CLEANUP",
                execStats.failed == 0 ? AuditStage.SUCCESS : AuditStage.FAIL,
                "ingestion-maintenance",
                details
            );
        }
    }

    private static String safeTrim(String value) {
        return value == null ? null : value.trim();
    }

    private static final class ExecutionCleanupStats {
        int scanned;
        int eligible;
        int cleaned;
        int skipped;
        int failed;
        int filesDeleted;
        long reclaimedBytes;
    }

    private static final class UploadCleanupStats {
        int scanned;
        int eligible;
        int filesDeleted;
        int skippedProtected;
        int skippedWithinRetention;
        long reclaimedBytes;
    }
}
