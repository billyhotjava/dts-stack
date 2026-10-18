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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.concurrent.ConcurrentTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelSpecImportPreviewJobLeaseDbTest {
    private JdbcTemplate jdbc;
    private ModelSpecImportPreviewJobService jobs;
    private final List<Runnable> queued = new ArrayList<>();
    private Instant now = Instant.parse("2026-10-19T00:00:00Z");

    @BeforeEach
    void setUp() throws Exception {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(System.getProperty("jobs.db.url"),
            System.getProperty("jobs.db.user", "postgres"), System.getProperty("jobs.db.password", "")));
        jdbc.execute("DROP TABLE IF EXISTS modeling_model_spec_import_preview_job");
        jdbc.execute("CREATE TABLE IF NOT EXISTS modeling_model_spec_import_apply_attempt (id uuid PRIMARY KEY)");
        String xml = Files.readString(Path.of("src/main/resources/config/liquibase/changelog/20261018_05_model_import_preview_job.xml"));
        String sql = xml.substring(xml.indexOf("<sql splitStatements=\"true\">") + 28, xml.indexOf("</sql>"))
            .replace("&lt;", "<").replace("&gt;", ">");
        for (String statement : sql.split(";")) if (!statement.isBlank()) jdbc.execute(statement);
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
