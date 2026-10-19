package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.*;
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
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ConcurrentTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImportDurableJobsDbTest {
    private ImportDbFixture database;
    private final UUID plan = UUID.randomUUID();
    private Instant now;
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private WarehousePlanActorProvider actors;
    private ModelingIdentityService identities;
    private ModelSpecPlanWriteAccessPort plans;
    private ModelImportDurableJobPayloads payloads;
    private ModelImportBackgroundTaskPort task;
    private List<Runnable> queued;
    private ModelSpecImportPreviewJobService jobs;

    @BeforeEach void setUp() throws Exception {
        database = new ImportDbFixture(); database.jobs(); now = Instant.now();
        actors = mock(WarehousePlanActorProvider.class);
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        identities = mock(ModelingIdentityService.class); when(identities.openCurrentUser(anyString())).thenReturn(() -> {});
        plans = mock(ModelSpecPlanWriteAccessPort.class); when(plans.canMaintain(eq("t"), eq(plan), anyString())).thenReturn(true);
        payloads = database.transactional(new ModelImportDurableJobPayloads(database.jdbc, mapper, new ModelImportRetentionPolicy(), plans));
        task = mock(ModelImportBackgroundTaskPort.class); queued = new ArrayList<>(); jobs = service(queued);
    }
    @AfterEach void tearDown() { if (database != null) database.close(); }

    private ModelSpecImportPreviewJobService service(List<Runnable> queue) {
        @SuppressWarnings("unchecked") ObjectProvider<AsyncTaskExecutor> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(new ConcurrentTaskExecutor(queue::add));
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return now; }
        };
        var service = new ModelSpecImportPreviewJobService(database.jdbc, provider, identities, actors, clock, "t");
        ReflectionTestUtils.setField(service, "durableInputs", payloads);
        ReflectionTestUtils.setField(service, "durableTasks", task);
        ReflectionTestUtils.setField(service, "objectMapper", mapper);
        return service;
    }

    @Test void completesAnInspectionUnderFreshIdentityAndClearsItsUploadBytes() {
        UUID staged = UUID.randomUUID();
        when(task.execute(eq(TaskKind.INSPECT), eq(plan), any(), any())).thenReturn(new Result(staged, mapper.createObjectNode().put("stagedPackageId", staged.toString())));
        var created = jobs.submitInspection(plan, new byte[]{1, 2, 3});
        assertThat(created.status()).isEqualTo(Status.QUEUED);
        queued.removeFirst().run();
        assertThat(jobs.get(created.jobId()).status()).isEqualTo(Status.SUCCEEDED);
        assertThat(jobs.inspectionResult(created.jobId()).path("stagedPackageId").asText()).isEqualTo(staged.toString());
        verify(identities).openCurrentUser("alice");
        assertThat(database.jdbc.queryForObject("select input_archive is null and input_json is null from modeling_model_spec_import_preview_job where id = ?", Boolean.class, created.jobId())).isTrue();
    }

    @Test void restartReschedulesTheSameJobAndDelayedQueuedCallbacksCannotExecuteTwice() {
        when(task.execute(any(), any(), any(), any())).thenReturn(new Result(UUID.randomUUID(), mapper.createObjectNode()));
        var created = jobs.submitInspection(plan, new byte[]{1});
        now = now.plusSeconds(121);
        List<Runnable> recovered = new ArrayList<>();
        var restarted = service(recovered);
        assertThat(restarted.get(created.jobId()).status()).isEqualTo(Status.QUEUED);
        assertThat(recovered).hasSize(1);
        recovered.removeFirst().run(); queued.removeFirst().run();
        assertThat(restarted.get(created.jobId()).status()).isEqualTo(Status.SUCCEEDED);
        verify(task, times(1)).execute(eq(TaskKind.INSPECT), eq(plan), any(), any());
    }

    @Test void aJobWaitingInTheExecutorKeepsItsLeaseAndIsNotSubmittedTwice() {
        var created = jobs.submitInspection(plan, new byte[]{1});
        assertThat(queued).hasSize(1);
        now = now.plusSeconds(60); jobs.renewQueuedLeases();
        now = now.plusSeconds(61); jobs.renewQueuedLeases();
        assertThat(queued).hasSize(1);
        assertThat(jobs.get(created.jobId()).status()).isEqualTo(Status.QUEUED);
    }

    @Test void staleWorkerTokensCannotOverwriteARecoveredResult() {
        UUID id = payloads.create("t", "alice", plan, TaskKind.INSPECT, mapper.createObjectNode(), new byte[]{1}, now);
        UUID oldToken = UUID.randomUUID(), currentToken = UUID.randomUUID();
        assertThat(payloads.claim("t", id, oldToken, now)).isTrue();
        now = now.plusSeconds(121);
        assertThat(payloads.reserveAbandoned("t", id, now)).isTrue();
        assertThat(payloads.claim("t", id, currentToken, now)).isTrue();
        assertThatThrownBy(() -> payloads.progress("t", id, oldToken, 1, 1, now)).isInstanceOf(ModelSpecImportPreviewProgress.CancelledException.class);
        payloads.finish("t", id, oldToken, "SUCCEEDED", new Result(UUID.randomUUID(), mapper.createObjectNode().put("owner", "stale")), null, null, now);
        assertThat(jobs.get(id).status()).isEqualTo(Status.RUNNING);
        payloads.finish("t", id, currentToken, "SUCCEEDED", new Result(UUID.randomUUID(), mapper.createObjectNode().put("owner", "current")), null, null, now);
        assertThat(jobs.inspectionResult(id).path("owner").asText()).isEqualTo("current");
    }

    @Test void cancellationBeforeAWorkerStartsDoesNotExecuteTheInspection() {
        var created = jobs.submitInspection(plan, new byte[]{1});
        jobs.cancel(created.jobId()); queued.removeFirst().run();
        assertThat(jobs.get(created.jobId()).status()).isEqualTo(Status.CANCELLED);
        verifyNoInteractions(task);
    }

    @Test void foreignActorsCannotReadAJobOrItsInspectionResult() {
        var created = jobs.submitInspection(plan, new byte[]{1});
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("bob", "dept"));
        assertThatThrownBy(() -> jobs.get(created.jobId())).isInstanceOf(ModelSpecImportPreviewContract.ModelSpecImportPreviewException.class);
        assertThatThrownBy(() -> jobs.inspectionResult(created.jobId())).isInstanceOf(ModelSpecImportPreviewContract.ModelSpecImportPreviewException.class);
    }

    @Test void quotaAndCurrentPlanPermissionAreEnforcedBeforeQueueing() {
        for (int i = 0; i < 5; i++) jobs.submitInspection(plan, new byte[]{1});
        assertThatThrownBy(() -> jobs.submitInspection(plan, new byte[]{1})).hasMessageContaining("已满");
        when(plans.canMaintain(eq("t"), eq(plan), anyString())).thenReturn(false);
        assertThatThrownBy(() -> jobs.submitInspection(plan, new byte[]{1})).hasMessageContaining("不可用");
        assertThat(database.jdbc.queryForObject("select count(*) from modeling_model_spec_import_preview_job", Integer.class)).isEqualTo(5);
    }

    @Test void expiryRedactsPayloadsAndTheRealChangesetCanRollBack() throws Exception {
        var created = jobs.submitInspection(plan, new byte[]{1});
        payloads.redactExpired("t", now.plus(Duration.ofDays(8)));
        assertThat(jobs.get(created.jobId()).status()).isEqualTo(Status.FAILED);
        assertThat(database.jdbc.queryForObject("select input_json is null and input_archive is null from modeling_model_spec_import_preview_job where id = ?", Boolean.class, created.jobId())).isTrue();
        database.rollback("20261019_04_model_import_durable_job_inputs.xml", 1);
        assertThat(database.jdbc.queryForObject("select count(*) from information_schema.columns where table_schema = ? and table_name = 'modeling_model_spec_import_preview_job' and column_name = 'input_json'",
            Integer.class, database.schema)).isZero();
    }
}
