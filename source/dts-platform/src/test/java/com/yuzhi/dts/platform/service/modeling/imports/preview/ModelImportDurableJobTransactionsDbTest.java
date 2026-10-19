package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportRetentionPolicy;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelImportBackgroundTaskPort.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewJobService.Status;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Timestamp;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.concurrent.ConcurrentTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

/** Exercise the production Hikari auto-commit setting with separate observer connections. */
@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImportDurableJobTransactionsDbTest {
    private ImportDbFixture database;
    private HikariDataSource pool;
    private ModelImportDurableJobPayloads payloads;
    private ModelSpecImportPreviewJobService jobs;
    private ModelImportBackgroundTaskPort task;
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final UUID plan = UUID.randomUUID();
    private final List<Runnable> queue = new ArrayList<>();
    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    @BeforeEach
    void setUp() throws Exception {
        database = new ImportDbFixture();
        database.jobs();
        var config = new HikariConfig();
        String url = System.getProperty("jobs.db.url");
        config.setJdbcUrl(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + database.schema);
        config.setUsername(System.getProperty("jobs.db.user", "postgres"));
        config.setPassword(System.getProperty("jobs.db.password", ""));
        config.setAutoCommit(false);
        config.setMinimumIdle(0);
        config.setMaximumPoolSize(2);
        pool = new HikariDataSource(config);
        var jdbc = new JdbcTemplate(pool);
        var plans = mock(ModelSpecPlanWriteAccessPort.class);
        when(plans.canMaintain("t", plan, "alice")).thenReturn(true);
        payloads = transactional(new ModelImportDurableJobPayloads(jdbc, mapper, new ModelImportRetentionPolicy(), plans));
        var actors = mock(WarehousePlanActorProvider.class);
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        var identities = mock(ModelingIdentityService.class);
        when(identities.openCurrentUser("alice")).thenReturn(() -> {});
        @SuppressWarnings("unchecked") ObjectProvider<AsyncTaskExecutor> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(new ConcurrentTaskExecutor(queue::add));
        task = mock(ModelImportBackgroundTaskPort.class);
        var service = new ModelSpecImportPreviewJobService(jdbc, provider, identities, actors, Clock.fixed(now, ZoneOffset.UTC), "t");
        ReflectionTestUtils.setField(service, "durableInputs", payloads);
        ReflectionTestUtils.setField(service, "durableTasks", task);
        ReflectionTestUtils.setField(service, "objectMapper", mapper);
        jobs = transactional(service);
    }

    @AfterEach
    void tearDown() {
        if (pool != null) pool.close();
        if (database != null) database.close();
    }

    @SuppressWarnings("unchecked")
    private <T> T transactional(T target) {
        var factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(pool), new AnnotationTransactionAttributeSource()));
        return (T) factory.getProxy();
    }

    @Test
    void inspectionCommitsProgressAndResultWithAutoCommitDisabled() {
        UUID staged = UUID.randomUUID();
        when(task.execute(eq(TaskKind.INSPECT), eq(plan), any(), any()))
            .thenReturn(new Result(staged, mapper.createObjectNode().put("stagedPackageId", staged.toString())));
        var created = jobs.submitInspection(plan, new byte[] { 1, 2, 3 });
        assertThat(created.status()).isEqualTo(Status.QUEUED);
        queue.removeFirst().run();
        assertThat(jobs.get(created.jobId()).status()).isEqualTo(Status.SUCCEEDED);
        assertThat(jobs.inspectionResult(created.jobId()).path("stagedPackageId").asText()).isEqualTo(staged.toString());
        assertThat(database.jdbc.queryForObject(
            "select input_archive is null and input_json is null and done_count = 1 and total_count = 1 from modeling_model_spec_import_preview_job where id = ?",
            Boolean.class, created.jobId())).isTrue();
    }

    @Test
    void cancellationIsCommittedBeforeTheWorkerStarts() {
        var created = jobs.submitInspection(plan, new byte[] { 1 });
        jobs.cancel(created.jobId());
        assertThat(database.jdbc.queryForObject("select cancel_requested from modeling_model_spec_import_preview_job where id = ?",
            Boolean.class, created.jobId())).isTrue();
        queue.removeFirst().run();
        assertThat(jobs.get(created.jobId()).status()).isEqualTo(Status.CANCELLED);
        verifyNoInteractions(task);
    }

    @Test
    void leaseProgressAndRecoveryAreVisibleToOtherConnections() {
        UUID id = payloads.create("t", "alice", plan, TaskKind.INSPECT, mapper.createObjectNode(), new byte[] { 1 }, now);
        UUID token = UUID.randomUUID();
        assertThat(payloads.claim("t", id, token, now)).isTrue();
        assertThat(database.jdbc.queryForObject("select status from modeling_model_spec_import_preview_job where id = ?", String.class, id))
            .isEqualTo("RUNNING");
        payloads.progress("t", id, token, 4, 10, now);
        assertThat(database.jdbc.queryForObject("select done_count from modeling_model_spec_import_preview_job where id = ?", Integer.class, id))
            .isEqualTo(4);
        assertThat(payloads.heartbeat("t", id, token, now.plusSeconds(15))).isTrue();
        assertThat(database.jdbc.queryForObject("select lease_expires_at from modeling_model_spec_import_preview_job where id = ?", Timestamp.class, id))
            .isEqualTo(Timestamp.from(now.plusSeconds(135)));
        assertThat(payloads.reserveAbandoned("t", id, now.plusSeconds(136))).isTrue();
        assertThat(database.jdbc.queryForObject("select status from modeling_model_spec_import_preview_job where id = ?", String.class, id))
            .isEqualTo("QUEUED");
        assertThat(payloads.claim("t", id, UUID.randomUUID(), now.plusSeconds(136))).isTrue();
        assertThat(database.jdbc.queryForObject("select status from modeling_model_spec_import_preview_job where id = ?", String.class, id))
            .isEqualTo("RUNNING");
    }

    @Test
    void expiryCleanupCommitsAndReleasesTheUploadedArchive() {
        UUID id = payloads.create("t", "alice", plan, TaskKind.INSPECT, mapper.createObjectNode(), new byte[] { 1 }, now);
        assertThat(payloads.redactExpired("t", now.plus(Duration.ofDays(8)))).isEqualTo(1);
        assertThat(database.jdbc.queryForObject(
            "select status = 'FAILED' and input_json is null and input_archive is null from modeling_model_spec_import_preview_job where id = ?",
            Boolean.class, id)).isTrue();
    }
}
