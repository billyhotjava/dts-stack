package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewResponse;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewJobService.Status;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ConcurrentTaskExecutor;

/**
 * Runs the preview job service against PostgreSQL with the table created from the shipped changeset. Local
 * Testcontainers cannot reach this Docker version, so it runs only when a database is given:
 * {@code -Djobs.db.url=jdbc:postgresql://host:port/db -Djobs.db.user=... -Djobs.db.password=...}.
 */
@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelSpecImportPreviewJobServiceDbTest {

    private static final UUID PLAN = UUID.randomUUID();

    private ImportDbFixture database;
    private JdbcTemplate jdbc;
    private final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    private final ModelingIdentityService identities = mock(ModelingIdentityService.class);
    private Instant now = Instant.parse("2026-10-18T10:00:00Z");

    @AfterEach
    void tearDown() { if (database != null) database.close(); }

    @BeforeEach
    void schema() throws Exception {
        database = new ImportDbFixture();
        database.jobs();
        jdbc = database.jdbc;
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        when(identities.openCurrentUser(anyString())).thenReturn(() -> {});
    }

    private ModelSpecImportPreviewJobService service(AsyncTaskExecutor executor) {
        @SuppressWarnings("unchecked")
        ObjectProvider<AsyncTaskExecutor> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(executor);
        Clock clock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        return new ModelSpecImportPreviewJobService(jdbc, provider, identities, actors, clock, "t");
    }

    private static PreviewResponse response(UUID runId) {
        return new PreviewResponse(runId, null, null, null, null, null, java.util.List.of());
    }

    @Test
    void runsThePreviewOnAWorkerAndRecordsProgressAndTheRun() {
        UUID run = UUID.randomUUID();
        var jobs = service(new ConcurrentTaskExecutor(Runnable::run));

        var job = jobs.submit(PLAN, () -> {
            ModelSpecImportPreviewProgress.report(0, 3);
            ModelSpecImportPreviewProgress.report(3, 3);
            return response(run);
        });

        assertThat(job.status()).isEqualTo(Status.SUCCEEDED);
        assertThat(job.runId()).isEqualTo(run);
        assertThat(job.done()).isEqualTo(3);
        assertThat(job.total()).isEqualTo(3);
        assertThat(jobs.mine()).extracting(found -> found.jobId()).containsExactly(job.jobId());
    }

    @Test
    void stopsBetweenModelsOnceCancelledAndReportsPreviewFailures() {
        var jobs = service(new ConcurrentTaskExecutor(Runnable::run));
        UUID[] id = new UUID[1];
        var cancelled = jobs.submit(PLAN, () -> {
            ModelSpecImportPreviewProgress.report(0, 2);
            id[0] = jdbc.queryForObject("select id from modeling_model_spec_import_preview_job where status = 'RUNNING'", UUID.class);
            jdbc.update("update modeling_model_spec_import_preview_job set cancel_requested = true where id = ?", id[0]);
            ModelSpecImportPreviewProgress.report(2, 2);
            ModelSpecImportPreviewProgress.report(2, 2);
            return response(UUID.randomUUID());
        });
        assertThat(cancelled.status()).isEqualTo(Status.CANCELLED);

        var failed = jobs.submit(PLAN, () -> {
            throw new ModelSpecImportPreviewException("MODEL_IMPORT_PLAN_NOT_IMPORTABLE", "规划不可导入", ModelSpecImportPreviewContract.Kind.UNPROCESSABLE, null);
        });
        assertThat(failed.status()).isEqualTo(Status.FAILED);
        assertThat(failed.errorCode()).isEqualTo("MODEL_IMPORT_PLAN_NOT_IMPORTABLE");
    }

    @Test
    void reportsASaturatedPoolAnAbandonedLeaseAndHidesOtherActorsJobs() {
        var busy = service(new ConcurrentTaskExecutor(task -> { throw new RejectedExecutionException(); }));
        assertThatThrownBy(() -> busy.submit(PLAN, () -> response(UUID.randomUUID())))
            .isInstanceOfSatisfying(ModelSpecImportPreviewException.class, error -> assertThat(error.code()).isEqualTo("MODEL_IMPORT_PREVIEW_BUSY"));

        var queued = service(new ConcurrentTaskExecutor(task -> {})).submit(PLAN, () -> response(UUID.randomUUID()));
        assertThat(queued.status()).isEqualTo(Status.QUEUED);
        now = now.plus(Duration.ofMinutes(5));
        var jobs = service(new ConcurrentTaskExecutor(Runnable::run));
        assertThat(jobs.get(queued.jobId()))
            .extracting(job -> job.status(), job -> job.errorCode())
            .containsExactly(Status.FAILED, "MODEL_IMPORT_PREVIEW_INTERRUPTED");

        when(actors.currentActor()).thenReturn(new WarehousePlanActor("mallory", "dept"));
        assertThatThrownBy(() -> jobs.get(queued.jobId()))
            .isInstanceOfSatisfying(ModelSpecImportPreviewException.class, error -> assertThat(error.code()).isEqualTo("MODEL_IMPORT_PREVIEW_JOB_NOT_FOUND"));
    }
}
