package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Captures only files generated for one execution. Uploads, logs and revision DAGs are never registered. */
@Service
public class IngestionRuntimeArtifactService {
    private static final Logger LOG = LoggerFactory.getLogger(IngestionRuntimeArtifactService.class);
    private final IngestionExecutionRepository executions;
    private final AddaxJobService jobs;
    private final AirflowDagService dags;
    private final AirflowClient airflow;
    private final IngestionRuntimeControl runtimeControl;
    private final ObjectMapper mapper;
    private final AuditService audit;
    private final MeterRegistry metrics;
    private final TransactionTemplate transactions;
    private final int retentionDays;
    @Value("${dts.ingestion.artifacts.cleanup-enabled:false}")
    private boolean cleanupEnabled;
    private long cleanupAfter;

    public IngestionRuntimeArtifactService(IngestionExecutionRepository executions, AddaxJobService jobs,
        AirflowDagService dags, AirflowClient airflow, IngestionRuntimeControl runtimeControl,
        ObjectMapper mapper, AuditService audit, MeterRegistry metrics,
        PlatformTransactionManager manager, @Value("${dts.ingestion.artifacts.retention-days:7}") int retentionDays) {
        if (retentionDays < 1 || retentionDays > 3650) throw new IllegalArgumentException("ARTIFACT_RETENTION_INVALID");
        this.executions = executions; this.jobs = jobs; this.dags = dags; this.airflow = airflow;
        this.mapper = mapper; this.audit = audit; this.metrics = metrics; this.retentionDays = retentionDays;
        this.runtimeControl = runtimeControl;
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setTimeout(10);
    }

    public record Artifact(String kind, Path path) {}
    public record FilePreview(String kind, String name, long bytes, String sha256, boolean present) {}
    public record Preview(long executionId, String manifestChecksum, boolean eligible, String reason,
                          Instant retainUntil, Instant cleanedAt, List<FilePreview> files) {}
    private record Work(long taskId, long executionId, String status, Instant endTime, String failureCategory,
                        String dagId, String runId, JsonNode control, JsonNode manifest, Instant cleanedAt) {}

    /** Opt-in policy reuses the preview/cleanup checks. It never discovers files by scanning directories. */
    @Scheduled(scheduler = "ingestionArtifactScheduler", fixedDelayString = "${dts.ingestion.artifacts.cleanup-interval-ms:60000}")
    public void cleanupExpired() {
        if (!cleanupEnabled) return;
        var candidates = executions.findArtifactCandidates(cleanupAfter,
            Instant.now().minus(retentionDays, ChronoUnit.DAYS), PageRequest.of(0, 10));
        if (candidates.isEmpty()) { cleanupAfter = 0; return; }
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        for (var candidate : candidates) {
            cleanupAfter = candidate.getId();
            try {
                Preview preview = preview(candidate.getTaskId(), candidate.getId());
                if (preview.eligible()) cleanup(candidate.getTaskId(), candidate.getId(), preview.manifestChecksum());
                else metrics.counter("dts.ingestion.artifacts.skipped").increment();
            } catch (IOException | RuntimeException failure) {
                // Isolate one failed cleanup while keeping the execution eligible for a later policy pass.
                metrics.counter("dts.ingestion.artifacts.failed").increment();
                LOG.warn("event=ingestion_artifact_cleanup_failed task={} execution={} error_type={}",
                    candidate.getTaskId(), candidate.getId(), failure.getClass().getSimpleName());
            }
            if (System.nanoTime() >= deadline) break;
        }
    }

    public void capture(long executionId, UUID claimId, List<Artifact> generated) throws IOException {
        if (generated.isEmpty()) return;
        if (generated.size() > 512) throw new IllegalArgumentException("ARTIFACT_COUNT_LIMIT");
        List<JsonNode> entries = new ArrayList<>();
        for (Artifact artifact : generated) {
            Path path = checked(artifact.kind(), artifact.path());
            BasicFileAttributes attributes = attributes(path);
            entries.add(mapper.createObjectNode().put("kind", artifact.kind()).put("path", path.toString())
                .put("bytes", attributes.size()).put("sha256", digest(path)));
        }
        transactions.executeWithoutResult(tx -> {
            var execution = executions.findByIdForUpdate(executionId).orElseThrow();
            if (!Objects.equals(execution.getPreparationClaimId(), claimId)) throw new IllegalStateException("ARTIFACT_OWNER_CHANGED");
            ObjectNode manifest = execution.getRuntimeArtifacts() == null
                ? mapper.createObjectNode().put("version", 1).put("executionId", executionId)
                : execution.getRuntimeArtifacts().deepCopy();
            var files = manifest.withArray("files");
            for (JsonNode entry : entries) {
                int previous = -1;
                for (int i = 0; i < files.size(); i++) if (files.get(i).path("path").equals(entry.path("path"))) { previous = i; break; }
                if (previous < 0) files.add(entry);
                else {
                    if (execution.getRuntimeControlSnapshot() != null && !files.get(previous).equals(entry))
                        throw new IllegalStateException("ARTIFACT_ALREADY_PUBLISHED");
                    files.set(previous, entry);
                }
            }
            if (files.size() > 512) throw new IllegalStateException("ARTIFACT_COUNT_LIMIT");
            long totalBytes = 0;
            for (JsonNode file : files) totalBytes += file.path("bytes").asLong();
            if (totalBytes > 256L * 1024 * 1024) throw new IllegalStateException("ARTIFACT_TOTAL_SIZE_LIMIT");
            execution.setRuntimeArtifacts(manifest);
            executions.save(execution);
        });
    }

    public Preview preview(long taskId, long executionId) throws IOException {
        Work work = load(taskId, executionId);
        return inspect(work);
    }

    public Preview cleanup(long taskId, long executionId, String checksum) throws IOException {
        Work work = load(taskId, executionId);
        Preview preview = inspect(work);
        if (!Objects.equals(checksum, preview.manifestChecksum())) throw new IllegalStateException("ARTIFACT_PREVIEW_CHANGED");
        if (work.cleanedAt() != null) return preview;
        if (!preview.eligible()) throw new IllegalStateException("ARTIFACT_RETENTION_BLOCKED：" + preview.reason());
        if (work.control() != null && work.control().has("directory")) {
            // Seal this old one-off run so a concurrently cleared Airflow attempt cannot launch after the proof.
            runtimeControl.requestCancellation(work.control());
            if (!runtimeControl.stopped(work.control())) throw new IllegalStateException("ARTIFACT_WRITER_STOP_UNCONFIRMED");
        }
        // Terminal executions and their manifests are immutable. Recheck references and every file before deletion.
        if (!shared(work).isEmpty()) throw new IllegalStateException("ARTIFACT_SHARED_REFERENCE");
        for (JsonNode file : work.manifest().path("files")) {
            Path path = checked(file.path("kind").asText(), Path.of(file.path("path").asText()));
            if (present(path) && (attributes(path).size() != file.path("bytes").asLong()
                || !file.path("sha256").asText().equals(digest(path))))
                throw new IllegalStateException("ARTIFACT_CONTENT_CHANGED");
        }
        int deleted = 0;
        boolean complete = false;
        try {
            for (JsonNode file : work.manifest().path("files")) {
                Path path = checked(file.path("kind").asText(), Path.of(file.path("path").asText()));
                if (Files.deleteIfExists(path)) deleted++;
            }
            complete = true;
        } finally {
            // Partial filesystem failure is visible; it never changes ingestion/commit/quality status.
            metrics.counter("dts.ingestion.artifacts.deleted").increment(deleted);
            audit.auditAction("INGESTION_RUNTIME_ARTIFACT_CLEANUP", complete ? AuditStage.SUCCESS : AuditStage.FAIL, "ingestion-execution",
                Map.of("taskId", taskId, "executionId", executionId, "manifestChecksum", checksum,
                    "deletedFiles", deleted, "expectedFiles", preview.files().size()));
        }
        transactions.executeWithoutResult(tx -> {
            var current = executions.findByIdForUpdate(executionId).orElseThrow();
            if (!Objects.equals(current.getRuntimeArtifacts(), work.manifest()) || !Objects.equals(current.getStatus(), work.status()))
                throw new IllegalStateException("ARTIFACT_OWNER_CHANGED");
            current.setArtifactsCleanedAt(Instant.now());
            executions.save(current);
        });
        return preview(taskId, executionId);
    }

    /** The model deletion transaction retained this immutable manifest before removing its execution. */
    public void cleanupDeletedModelFiles(JsonNode manifest) throws IOException {
        List<String> paths=new ArrayList<>();
        manifest.path("files").forEach(file -> paths.add(file.path("path").asText()));
        if (!paths.isEmpty() && !executions.findSharedRuntimeArtifactPaths(paths.toArray(String[]::new),manifest.path("executionId").asLong()).isEmpty()) {
            throw new IllegalStateException("ARTIFACT_SHARED_REFERENCE");
        }
        for (JsonNode file : manifest.path("files")) {
            Path path=checked(file.path("kind").asText(),Path.of(file.path("path").asText()));
            if (present(path) && (attributes(path).size()!=file.path("bytes").asLong() ||
                !file.path("sha256").asText().equals(digest(path)))) throw new IllegalStateException("ARTIFACT_CONTENT_CHANGED");
        }
        for (JsonNode file : manifest.path("files")) Files.deleteIfExists(checked(file.path("kind").asText(),Path.of(file.path("path").asText())));
    }

    private Work load(long taskId, long executionId) {
        return transactions.execute(tx -> {
            var execution = executions.findByIdForUpdate(executionId)
                .orElseThrow(() -> new java.util.NoSuchElementException("EXECUTION_NOT_FOUND"));
            if (!Objects.equals(taskId, execution.getTask().getId())) throw new java.util.NoSuchElementException("EXECUTION_NOT_FOUND");
            return new Work(taskId, executionId, execution.getStatus(), execution.getEndTime(), execution.getFailureCategory(),
                execution.getAirflowDagId(), execution.getExecutionId(), copy(execution.getRuntimeControlSnapshot()),
                copy(execution.getRuntimeArtifacts()), execution.getArtifactsCleanedAt());
        });
    }

    private Preview inspect(Work work) throws IOException {
        Instant retainUntil = work.endTime() == null ? null : work.endTime().plus(retentionDays, ChronoUnit.DAYS);
        if (work.manifest() == null) return new Preview(work.executionId(), null, false,
            "没有可核验的本次运行文件清单，历史文件不自动归类", retainUntil, work.cleanedAt(), List.of());
        if (work.manifest().path("version").asInt() != 1 || work.manifest().path("executionId").asLong() != work.executionId()
            || !work.manifest().path("files").isArray() || work.manifest().path("files").size() > 512)
            throw new IllegalStateException("ARTIFACT_MANIFEST_INVALID");
        String reason = null;
        if (!Set.of("success", "failed", "cancelled").contains(work.status()) || retainUntil == null)
            reason = "运行尚未结束，或取消/提交仍待确认";
        else if ("COMMIT_UNCONFIRMED".equals(work.failureCategory())) reason = "批次提交尚待核验";
        else if (retainUntil.isAfter(Instant.now())) reason = "尚在恢复留存期内";
        else if (work.control() != null && work.control().has("directory")) {
            if (!Objects.equals(work.dagId(), work.control().path("dagId").asText())
                || !Objects.equals(work.runId(), work.control().path("runId").asText()))
                throw new IllegalStateException("ARTIFACT_RUNTIME_IDENTITY_MISMATCH");
            var observation = airflow.getDagRunLookup(work.dagId(), work.runId());
            String state = observation.found() ? Objects.toString(observation.dagRun().get("state"), "") : "";
            if (!Set.of("success", "failed").contains(state)) reason = "调度运行仍在引用，或暂时无法确认已结束";
            if (reason == null) {
                var history = airflow.listDagRunsForHistory(work.dagId(), 0, 20, Instant.now());
                if (history.isEmpty() || history.orElseThrow().totalEntries() > 20
                    || history.orElseThrow().runs().stream().anyMatch(run -> !Set.of("success", "failed").contains(run.get("state"))))
                    reason = "运行文件仍有调度引用，或运行数量超出本次核验范围";
            }
            if (reason == null && !runtimeControl.attemptsStopped(work.control()))
                reason = "尚未确认所有写入进程已停止";
        }
        if (!shared(work).isEmpty()) reason = "文件仍被任务、版本或其他运行引用";
        List<FilePreview> files = new ArrayList<>();
        for (JsonNode file : work.manifest().path("files")) {
            Path path = checked(file.path("kind").asText(), Path.of(file.path("path").asText()));
            boolean present = present(path);
            if (present && (attributes(path).size() != file.path("bytes").asLong()
                || !file.path("sha256").asText().equals(digest(path)))) reason = "文件内容已变化，请核查文件归属";
            files.add(new FilePreview(file.path("kind").asText(), path.getFileName().toString(),
                file.path("bytes").asLong(), file.path("sha256").asText(), present));
        }
        return new Preview(work.executionId(), digest(work.manifest().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            work.cleanedAt() == null && reason == null, work.cleanedAt() == null ? reason : "本次运行文件已回收",
            retainUntil, work.cleanedAt(), List.copyOf(files));
    }

    private List<String> shared(Work work) {
        List<String> paths = new ArrayList<>();
        work.manifest().path("files").forEach(file -> paths.add(file.path("path").asText()));
        return paths.isEmpty() ? List.of() : transactions.execute(tx ->
            executions.findSharedRuntimeArtifactPaths(paths.toArray(String[]::new), work.executionId()));
    }

    private Path checked(String kind, Path requested) throws IOException {
        Path root = switch (kind) {
            case "job" -> jobs.managedJobDirectory();
            case "dag" -> dags.managedDagsDirectory();
            default -> throw new IllegalArgumentException("ARTIFACT_KIND_INVALID");
        };
        Path path = requested.toAbsolutePath().normalize();
        if (!root.equals(path.getParent()) || !root.toRealPath().equals(path.getParent().toRealPath())
            || Files.isSymbolicLink(path)) throw new IllegalStateException("ARTIFACT_PATH_OUTSIDE_MANAGED_ROOT");
        return path;
    }

    private static boolean present(Path path) throws IOException {
        try { attributes(path); return true; }
        catch (NoSuchFileException missing) { return false; }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()) throw new IllegalStateException("ARTIFACT_NOT_REGULAR_FILE");
        return attributes;
    }

    private static String digest(Path path) throws IOException {
        MessageDigest hash = sha256();
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[65536];
            long bytes = 0; int read;
            while ((read = input.read(buffer)) != -1) {
                bytes += read;
                if (bytes > 256L * 1024 * 1024) throw new IllegalStateException("ARTIFACT_SIZE_LIMIT");
                hash.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    private static String digest(byte[] bytes) { return HexFormat.of().formatHex(sha256().digest(bytes)); }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException("SHA-256 unavailable", failure); }
    }
    private static JsonNode copy(JsonNode node) { return node == null ? null : node.deepCopy(); }
}
