package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Status;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Wait;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelBuildWaitServiceTest {
    private static final String TENANT = "tenant-1";
    private static final String ACTOR = "maintainer";
    private static final UUID PLAN = UUID.randomUUID();
    private static final UUID MODEL = UUID.randomUUID();
    private final ModelBuildWaitRepository waits = mock(ModelBuildWaitRepository.class);
    private final ModelReleaseCandidateApplicationService access = mock(ModelReleaseCandidateApplicationService.class);
    private final ModelBuildWaitService service = new ModelBuildWaitService(waits, access);

    @Test
    void scheduledMaintenanceOnlyRetiresABoundedBatchOfLegacyRequests() {
        when(waits.retireAutomaticTrials(anyInt(), anyString(), anyString())).thenReturn(100);
        service.reconcile();
        verify(waits).retireAutomaticTrials(100, "MODEL_TRIAL_REQUIRES_EXPLICIT_ACTION",
            "旧自动试算等待已结束；数据运行需要单独规划并发起");
        verifyNoMoreInteractions(waits);
        verifyNoInteractions(access);
    }

    @Test
    void readsHistoricalStartedRunsWithoutChangingTheirFacts() {
        var now = Instant.now();
        var candidate = UUID.randomUUID();
        var started = new Wait(UUID.randomUUID(), TENANT, PLAN, "dev", MODEL, 1, 1, "SELECTED_ONLY", ACTOR,
            null, Status.STARTED, candidate, null, null, null, 0, now, now);
        when(waits.latest(TENANT, PLAN, "dev")).thenReturn(List.of(started));
        assertThat(service.list(TENANT, ACTOR, PLAN, " dev ")).singleElement().satisfies(view -> {
            assertThat(view.status()).isEqualTo("STARTED");
            assertThat(view.candidateId()).isEqualTo(candidate);
        });
        verify(access).requireMaintainer(TENANT, ACTOR, PLAN);
        verify(waits).latest(TENANT, PLAN, "dev");
        verifyNoMoreInteractions(waits);
    }

    @Test
    void deniedReadNeverAccessesWaitRecords() {
        doThrow(new IllegalStateException("denied")).when(access).requireMaintainer(TENANT, ACTOR, PLAN);
        assertThatThrownBy(() -> service.list(TENANT, ACTOR, PLAN, "dev")).hasMessage("denied");
        verifyNoInteractions(waits);
    }

    @Test
    void cancelsOnlyTheRequestedTenantPlanEnvironmentAndModels() {
        when(waits.cancel(TENANT, PLAN, "dev", List.of(MODEL), ACTOR)).thenReturn(1);
        assertThat(service.cancel(TENANT, ACTOR, PLAN, " dev ", List.of(MODEL, MODEL))).isEqualTo(1);
        verify(access).requireMaintainer(TENANT, ACTOR, PLAN);
        verify(waits).cancel(TENANT, PLAN, "dev", List.of(MODEL), ACTOR);
    }

    @Test
    void deniedCancelNeverChangesWaitRecords() {
        doThrow(new IllegalStateException("denied")).when(access).requireMaintainer(TENANT, ACTOR, PLAN);
        assertThatThrownBy(() -> service.cancel(TENANT, ACTOR, PLAN, "dev", List.of(MODEL))).hasMessage("denied");
        verifyNoInteractions(waits);
    }

    @Test
    void rejectsAnEmptyCancellationScope() {
        assertThatThrownBy(() -> service.cancel(TENANT, ACTOR, PLAN, "dev", List.of()))
            .isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(waits);
    }

    @Test
    void maintenanceFailuresRemainVisibleInsteadOfBecomingSuccessfulCleanup() {
        when(waits.retireAutomaticTrials(anyInt(), anyString(), anyString())).thenThrow(new IllegalStateException("database unavailable"));
        assertThatThrownBy(service::reconcile).hasMessage("database unavailable");
        verifyNoInteractions(access);
    }
}
