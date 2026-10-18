package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewResponse;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs a model import preview as a background job (S106 F4-T02), so a large package does not depend on one HTTP
 * request's lifetime and the browser can leave and come back.
 *
 * <p>The request thread validates and stages; the job runs the very same preview action on a worker under the
 * initiator's modeling identity, reporting progress per model and stopping between models when cancelled. Only
 * status, progress and the resulting run id are stored. A job whose worker stopped (restart) is found by its
 * expired lease and reported as interrupted; the operator previews again. Jobs are visible only to their actor.
 */
@Service
public class ModelSpecImportPreviewJobService {

    public static final String PREVIEW_EXECUTOR = "modelImportPreviewExecutor";
    private static final Logger LOG = LoggerFactory.getLogger(ModelSpecImportPreviewJobService.class);
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration PROGRESS_WRITE_INTERVAL = Duration.ofSeconds(1);
    private static final int MAX_LISTED_JOBS = 20;

    public enum Status {
        QUEUED,
        RUNNING,
        SUCCEEDED,
        FAILED,
        CANCELLED,
    }

    public record Job(
        UUID jobId,
        UUID planId,
        Status status,
        UUID runId,
        int done,
        int total,
        String errorCode,
        String errorMessage,
        Instant createdAt,
        Instant updatedAt
    ) {}

    private final JdbcTemplate jdbcTemplate;
    private final ObjectProvider<AsyncTaskExecutor> executor;
    private final ModelingIdentityService identities;
    private final WarehousePlanActorProvider actorProvider;
    private final Clock clock;
    private final String tenantId;
    private final Set<UUID> queuedJobs = ConcurrentHashMap.newKeySet();

    public ModelSpecImportPreviewJobService(
        JdbcTemplate jdbcTemplate,
        @Qualifier(PREVIEW_EXECUTOR) ObjectProvider<AsyncTaskExecutor> executor,
        ModelingIdentityService identities,
        WarehousePlanActorProvider actorProvider,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenantId
    ) {
        this(jdbcTemplate, executor, identities, actorProvider, Clock.systemUTC(), tenantId);
    }

    ModelSpecImportPreviewJobService(
        JdbcTemplate jdbcTemplate,
        ObjectProvider<AsyncTaskExecutor> executor,
        ModelingIdentityService identities,
        WarehousePlanActorProvider actorProvider,
        Clock clock,
        String tenantId
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.executor = executor;
        this.identities = identities;
        this.actorProvider = actorProvider;
        this.clock = clock;
        this.tenantId = tenantId;
    }

    /** Registers the job and hands the preview action to a worker; the action runs under the caller's identity. */
    public Job submit(UUID planId, Supplier<PreviewResponse> preview) {
        String actorId = actorProvider.currentActor().ownerId();
        AsyncTaskExecutor workers = executor.getIfAvailable();
        if (workers == null) {
            throw new ModelSpecImportPreviewException(
                "MODEL_IMPORT_PREVIEW_JOBS_DISABLED",
                "后台预览未启用，请直接生成预览",
                ModelSpecImportPreviewContract.Kind.UNPROCESSABLE,
                null
            );
        }
        UUID jobId = UUID.randomUUID();
        Instant now = clock.instant();
        jdbcTemplate.update(
            """
            insert into modeling_model_spec_import_preview_job
                (id, tenant_id, plan_id, actor_id, status, lease_expires_at, created_date, last_modified_date)
            values (?, ?, ?, ?, 'QUEUED', ?, ?, ?)
            """,
            jobId,
            tenantId,
            planId,
            actorId,
            Timestamp.from(now.plus(LEASE)),
            Timestamp.from(now),
            Timestamp.from(now)
        );
        queuedJobs.add(jobId);
        try {
            workers.execute(() -> run(jobId, actorId, preview));
        } catch (RejectedExecutionException saturated) {
            queuedJobs.remove(jobId);
            finish(jobId, Status.FAILED, null, "MODEL_IMPORT_PREVIEW_BUSY", "后台预览已满，请稍后重试");
            throw new ModelSpecImportPreviewException(
                "MODEL_IMPORT_PREVIEW_BUSY",
                "后台预览已满，请稍后重试",
                ModelSpecImportPreviewContract.Kind.RATE_LIMITED,
                null
            );
        }
        return find(jobId).orElseThrow();
    }

    public Job get(UUID jobId) {
        String actorId = actorProvider.currentActor().ownerId();
        Job job = find(jobId)
            .filter(found -> actorId.equals(actorOf(jobId)))
            .orElseThrow(() ->
                new ModelSpecImportPreviewException(
                    "MODEL_IMPORT_PREVIEW_JOB_NOT_FOUND",
                    "预览作业不存在",
                    ModelSpecImportPreviewContract.Kind.NOT_FOUND,
                    null
                )
            );
        return interruptedIfAbandoned(job);
    }

    /** The actor's jobs of the last day, newest first, so the wizard can offer to resume one. */
    public List<Job> mine() {
        String actorId = actorProvider.currentActor().ownerId();
        return jdbcTemplate
            .query(
                """
                select id from modeling_model_spec_import_preview_job
                 where tenant_id = ? and actor_id = ? and created_date > ?
                 order by created_date desc
                 limit ?
                """,
                (row, index) -> row.getObject("id", UUID.class),
                tenantId,
                actorId,
                Timestamp.from(clock.instant().minus(Duration.ofDays(1))),
                MAX_LISTED_JOBS
            )
            .stream()
            .map(this::find)
            .flatMap(Optional::stream)
            .map(this::interruptedIfAbandoned)
            .toList();
    }

    public Job cancel(UUID jobId) {
        Job job = get(jobId);
        jdbcTemplate.update(
            "update modeling_model_spec_import_preview_job set cancel_requested = true, last_modified_date = ? where id = ? and status in ('QUEUED', 'RUNNING')",
            Timestamp.from(clock.instant()),
            job.jobId()
        );
        return get(jobId);
    }

    /** Only this process can keep its in-memory queued actions alive; a restart still lets them expire. */
    @Scheduled(fixedDelay = 30_000, scheduler = com.yuzhi.dts.platform.config.ModelImportLeaseConfiguration.SCHEDULER)
    public void renewQueuedLeases() {
        for (UUID jobId : queuedJobs) {
            int changed = jdbcTemplate.update(
                "update modeling_model_spec_import_preview_job set lease_expires_at = ? where id = ? and tenant_id = ? and status = 'QUEUED'",
                Timestamp.from(clock.instant().plus(LEASE)), jobId, tenantId
            );
            if (changed == 0) queuedJobs.remove(jobId);
        }
    }

    private void run(UUID jobId, String actorId, Supplier<PreviewResponse> preview) {
        int claimed;
        try {
            claimed = jdbcTemplate.update(
                "update modeling_model_spec_import_preview_job set status = 'RUNNING', lease_expires_at = ?, last_modified_date = ? where id = ? and tenant_id = ? and status = 'QUEUED'",
                Timestamp.from(clock.instant().plus(LEASE)), Timestamp.from(clock.instant()), jobId, tenantId
            );
        } finally {
            queuedJobs.remove(jobId);
        }
        if (claimed != 1) return;
        if (cancelRequested(jobId)) {
            finish(jobId, Status.CANCELLED, null, null, null);
            return;
        }
        ProgressWriter progress = new ProgressWriter(jobId);
        try (ModelingIdentityService.Scope ignored = identities.openCurrentUser(actorId)) {
            PreviewResponse[] response = new PreviewResponse[1];
            ModelSpecImportPreviewProgress.run(progress, () -> response[0] = preview.get());
            finish(jobId, Status.SUCCEEDED, response[0].runId(), null, null);
        } catch (ModelSpecImportPreviewProgress.CancelledException cancelled) {
            finish(jobId, Status.CANCELLED, null, null, null);
        } catch (ModelSpecImportPreviewException failure) {
            finish(jobId, Status.FAILED, null, failure.code(), failure.getMessage());
        } catch (RuntimeException failure) {
            LOG.warn("Model import preview job {} failed: {}", jobId, failure.getClass().getSimpleName());
            String code = errorCode(failure);
            finish(jobId, Status.FAILED, null, code, "预览生成失败，请重新预览；如持续失败请联系管理员");
        }
    }

    /** Writes progress at most once a second and renews the lease; reads the cancel flag at the same pace. */
    private final class ProgressWriter implements ModelSpecImportPreviewProgress.Listener {

        private final UUID jobId;
        private Instant lastWrite = Instant.EPOCH;
        private boolean cancelled;

        ProgressWriter(UUID jobId) {
            this.jobId = jobId;
        }

        @Override
        public void progress(int done, int total) {
            Instant now = clock.instant();
            if (done != total && done != 0 && Duration.between(lastWrite, now).compareTo(PROGRESS_WRITE_INTERVAL) < 0) return;
            lastWrite = now;
            jdbcTemplate.update(
                "update modeling_model_spec_import_preview_job set done_count = ?, total_count = ?, lease_expires_at = ?, last_modified_date = ? where id = ?",
                done,
                total,
                Timestamp.from(now.plus(LEASE)),
                Timestamp.from(now),
                jobId
            );
            cancelled = ModelSpecImportPreviewJobService.this.cancelRequested(jobId);
        }

        @Override
        public boolean cancelRequested() {
            return cancelled;
        }
    }

    private Job interruptedIfAbandoned(Job job) {
        if ((job.status() != Status.QUEUED && job.status() != Status.RUNNING) || leaseOf(job.jobId()).isAfter(clock.instant())) {
            return job;
        }
        // Recheck expiry in the write itself: a heartbeat may have renewed after the preceding read.
        Instant now = clock.instant();
        jdbcTemplate.update(
            """
            update modeling_model_spec_import_preview_job
               set status = 'FAILED', error_code = 'MODEL_IMPORT_PREVIEW_INTERRUPTED',
                   error_message = '预览在服务重启或中断后未完成，请重新预览', last_modified_date = ?
             where id = ? and tenant_id = ? and status in ('QUEUED', 'RUNNING') and lease_expires_at <= ?
            """,
            Timestamp.from(now), job.jobId(), tenantId, Timestamp.from(now)
        );
        return find(job.jobId()).orElse(job);
    }

    private void finish(UUID jobId, Status status, UUID runId, String code, String message) {
        jdbcTemplate.update(
            """
            update modeling_model_spec_import_preview_job
               set status = ?, run_id = ?, error_code = ?, error_message = ?, last_modified_date = ?,
                   done_count = case when ? = 'SUCCEEDED' then total_count else done_count end
             where id = ? and status in ('QUEUED', 'RUNNING')
            """,
            status.name(),
            runId,
            code,
            message == null ? null : message.substring(0, Math.min(message.length(), 1000)),
            Timestamp.from(clock.instant()),
            status.name(),
            jobId
        );
    }

    private boolean cancelRequested(UUID jobId) {
        return Boolean.TRUE.equals(
            jdbcTemplate.queryForObject("select cancel_requested from modeling_model_spec_import_preview_job where id = ?", Boolean.class, jobId)
        );
    }

    private String actorOf(UUID jobId) {
        return jdbcTemplate.queryForObject("select actor_id from modeling_model_spec_import_preview_job where id = ?", String.class, jobId);
    }

    private Instant leaseOf(UUID jobId) {
        Timestamp lease = jdbcTemplate.queryForObject(
            "select lease_expires_at from modeling_model_spec_import_preview_job where id = ?",
            Timestamp.class,
            jobId
        );
        return lease == null ? Instant.EPOCH : lease.toInstant();
    }

    private Optional<Job> find(UUID jobId) {
        return jdbcTemplate
            .query(
                """
                select id, plan_id, status, run_id, done_count, total_count, error_code, error_message, created_date, last_modified_date
                  from modeling_model_spec_import_preview_job
                 where id = ? and tenant_id = ?
                """,
                (row, index) ->
                    new Job(
                        row.getObject("id", UUID.class),
                        row.getObject("plan_id", UUID.class),
                        Status.valueOf(row.getString("status")),
                        row.getObject("run_id", UUID.class),
                        row.getInt("done_count"),
                        row.getInt("total_count"),
                        row.getString("error_code"),
                        row.getString("error_message"),
                        row.getTimestamp("created_date").toInstant(),
                        row.getTimestamp("last_modified_date").toInstant()
                    ),
                jobId,
                tenantId
            )
            .stream()
            .findFirst();
    }

    private static String errorCode(RuntimeException failure) {
        try {
            Object code = failure.getClass().getMethod("code").invoke(failure);
            return code instanceof String text && !text.isBlank() ? text : "MODEL_IMPORT_PREVIEW_FAILED";
        } catch (ReflectiveOperationException ignored) {
            return "MODEL_IMPORT_PREVIEW_FAILED";
        }
    }
}
