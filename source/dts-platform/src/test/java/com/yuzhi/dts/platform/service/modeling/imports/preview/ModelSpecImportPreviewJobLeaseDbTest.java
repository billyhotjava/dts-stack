package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewResponse;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewJobService.Status;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ConcurrentTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelSpecImportPreviewJobLeaseDbTest {
    private ImportDbFixture database;
    private JdbcTemplate jdbc;
    private ModelSpecImportPreviewJobService jobs;
    private final List<Runnable> queued = new ArrayList<>();
    private Instant now = Instant.parse("2026-10-19T00:00:00Z");

    @AfterEach
    void tearDown() { if (database != null) database.close(); }

    @BeforeEach
    void setUp() throws Exception {
        database = new ImportDbFixture();
        database.jobs();
        jdbc = database.jdbc;
        var actors = mock(WarehousePlanActorProvider.class);
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        var identities = mock(ModelingIdentityService.class);
        when(identities.openCurrentUser(anyString())).thenReturn(() -> {});
        @SuppressWarnings("unchecked")
        ObjectProvider<AsyncTaskExecutor> executor = mock(ObjectProvider.class);
        when(executor.getIfAvailable()).thenReturn(new ConcurrentTaskExecutor(queued::add));
        Clock clock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        jobs = new ModelSpecImportPreviewJobService(jdbc, executor, identities, actors, clock, "t");
    }

    @Test
    void anExpiredTerminalJobCannotBeResurrectedByItsDelayedWorker() {
        AtomicInteger previews = new AtomicInteger();
        var submitted = jobs.submit(UUID.randomUUID(), () -> {
            previews.incrementAndGet();
            return response();
        });
        now = now.plus(Duration.ofMinutes(3));
        assertThat(jobs.get(submitted.jobId()).status()).isEqualTo(Status.FAILED);
        queued.getFirst().run();
        assertThat(previews).hasValue(0);
        assertThat(jobs.get(submitted.jobId()).status()).isEqualTo(Status.FAILED);
    }

    @Test
    void locallyQueuedWorkStaysLeasedUntilAWorkerCanClaimIt() {
        var submitted = jobs.submit(UUID.randomUUID(), ModelSpecImportPreviewJobLeaseDbTest::response);
        now = now.plusSeconds(90);
        ReflectionTestUtils.invokeMethod(jobs, "renewQueuedLeases");
        now = now.plusSeconds(90);
        assertThat(jobs.get(submitted.jobId()).status()).isEqualTo(Status.QUEUED);
        queued.getFirst().run();
        assertThat(jobs.get(submitted.jobId()).status()).isEqualTo(Status.SUCCEEDED);
    }

    private static PreviewResponse response() {
        return new PreviewResponse(UUID.randomUUID(), null, null, null, null, null, List.of());
    }
}
