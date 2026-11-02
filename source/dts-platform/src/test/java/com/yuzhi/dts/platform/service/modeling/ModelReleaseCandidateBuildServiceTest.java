package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Blocker;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Preview;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateBuildService.BuildAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateBuildService.BuildCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CreateCandidateCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.ScopeEntryCommand;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ModelReleaseCandidateBuildServiceTest {

    private static final String TENANT = "server-tenant";
    private static final String ACTOR = "alice";
    private static final UUID PLAN = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID OLD = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final UUID NEW = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final UUID MODEL = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final List<ScopeEntryCommand> ENTRIES = List.of(new ScopeEntryCommand(MODEL, 0, "从模型工作台选择"));

    private ModelReleaseCandidateApplicationService candidates;
    private ModelReleaseCandidateRepository repository;
    private ModelReleaseCandidateBuildService service;

    @BeforeEach
    void setUp() {
        candidates = mock(ModelReleaseCandidateApplicationService.class);
        repository = mock(ModelReleaseCandidateRepository.class);
        service = new ModelReleaseCandidateBuildService(candidates, repository);
    }

    @Test
    void cancelAndCreateRunsEveryStepWithKeysDerivedFromTheOneIntent() {
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview(true));
        CommandResult draft = result(NEW, 1);
        CommandResult started = result(NEW, 2);
        when(candidates.create(eq(TENANT), eq(ACTOR), eq(PLAN), any(), eq("plan-sum"), eq(Strategy.WITH_MISSING_UPSTREAMS))).thenReturn(draft);
        when(candidates.lock(eq(TENANT), eq(ACTOR), eq(PLAN), eq(NEW), eq(1), anyString(), anyString())).thenReturn(started);

        CommandResult result = service.build(TENANT, ACTOR, PLAN, "intent-1", command(BuildAction.CANCEL_AND_CREATE));

        assertThat(result).isSameAs(started);
        var order = inOrder(candidates);
        order.verify(candidates).cancel(TENANT, ACTOR, PLAN, OLD, 7, ModelReleaseCandidateBuildService.key("intent-1", "cancel"), "构建");
        order.verify(candidates).previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any());
        ArgumentCaptor<CreateCandidateCommand> created = ArgumentCaptor.forClass(CreateCandidateCommand.class);
        order.verify(candidates).create(eq(TENANT), eq(ACTOR), eq(PLAN), created.capture(), eq("plan-sum"), eq(Strategy.WITH_MISSING_UPSTREAMS));
        order.verify(candidates).lock(TENANT, ACTOR, PLAN, NEW, 1, ModelReleaseCandidateBuildService.key("intent-1", "start"), "构建");
        assertThat(created.getValue().idempotencyKey()).isEqualTo(ModelReleaseCandidateBuildService.key("intent-1", "create"));
        assertThat(ModelReleaseCandidateBuildService.key("intent-1", "create"))
            .isEqualTo(ModelReleaseCandidateBuildService.key(" intent-1 ".trim(), "create"))
            .isNotEqualTo(ModelReleaseCandidateBuildService.key("intent-2", "create"))
            .hasSizeLessThanOrEqualTo(128);
    }

    @Test
    void aBlockedPlanStopsBeforeAnyCandidateIsCreatedOrStarted() {
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview(false));

        assertThatThrownBy(() -> service.build(TENANT, ACTOR, PLAN, "intent-1", command(BuildAction.CREATE_CANDIDATE)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_MATERIALIZATION_PLAN_BLOCKED");
                assertThat(failure.getMessage()).contains("MODELING_SOURCE_READ_SET_UNVERIFIABLE：函数 extract 不在允许清单内");
            });
        verify(candidates, never()).create(any(), any(), any(), any(), any(), any());
        verify(candidates, never()).lock(any(), any(), any(), any(), anyInt(), any(), any());
    }

    @Test
    void refreshAndReplaceBuildsTheReplacementFromTheRefreshedCandidate() {
        CommandResult refreshed = result(OLD, 8);
        CommandResult replacement = result(NEW, 1);
        CommandResult started = result(NEW, 2);
        when(candidates.refreshDrift(eq(TENANT), eq(ACTOR), eq(PLAN), eq(OLD), eq(7), anyString(), anyString())).thenReturn(refreshed);
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview(true));
        when(candidates.createReplacement(eq(TENANT), eq(ACTOR), eq(PLAN), eq(OLD), eq(8), any(), eq("plan-sum"), any())).thenReturn(replacement);
        when(candidates.lock(eq(TENANT), eq(ACTOR), eq(PLAN), eq(NEW), eq(1), anyString(), anyString())).thenReturn(started);

        service.build(TENANT, ACTOR, PLAN, "intent-1", command(BuildAction.REFRESH_AND_REPLACE));

        verify(candidates).createReplacement(eq(TENANT), eq(ACTOR), eq(PLAN), eq(OLD), eq(8), any(), eq("plan-sum"), any());
        verify(candidates, never()).cancel(any(), any(), any(), any(), anyInt(), any(), any());
    }

    @Test
    void aRetriedIntentReplaysTheCreatedCandidateEvenIfThePlanIsNowBlocked() {
        CandidateView stored = mock(CandidateView.class);
        CommandResult draft = result(NEW, 1);
        CommandResult started = result(NEW, 2);
        when(repository.findByIdempotencyKey(TENANT, ModelReleaseCandidateBuildService.key("intent-1", "create")))
            .thenReturn(java.util.Optional.of(stored));
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview(false));
        when(candidates.create(eq(TENANT), eq(ACTOR), eq(PLAN), any(), eq("plan-sum"), any())).thenReturn(draft);
        when(candidates.lock(eq(TENANT), eq(ACTOR), eq(PLAN), eq(NEW), eq(1), anyString(), anyString())).thenReturn(started);

        assertThat(service.build(TENANT, ACTOR, PLAN, "intent-1", command(BuildAction.CREATE_CANDIDATE)).candidate().version()).isEqualTo(2);
    }

    @Test
    void existingCandidateActionsRequireItsVersion() {
        assertThatThrownBy(() -> service.build(TENANT, ACTOR, PLAN, "intent-1",
            new BuildCommand(BuildAction.CANCEL_AND_CREATE, OLD, null, "prod", ENTRIES, null, "构建")))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_RELEASE_CANDIDATE_BUILD_REQUEST_INVALID"));
        verify(candidates, never()).cancel(any(), any(), any(), any(), anyInt(), any(), any());
    }

    private static BuildCommand command(BuildAction action) {
        return new BuildCommand(action, OLD, 7, "prod", ENTRIES, Strategy.WITH_MISSING_UPSTREAMS, "构建");
    }

    private static Preview preview(boolean canStart) {
        List<Blocker> blockers = canStart ? List.of()
            : List.of(new Blocker("MODELING_SOURCE_READ_SET_UNVERIFIABLE", MODEL, "函数 extract 不在允许清单内", Map.of()));
        return new Preview(PLAN, "prod", Strategy.WITH_MISSING_UPSTREAMS, "plan-sum", canStart, List.of(MODEL), List.of(), blockers);
    }

    private static CommandResult result(UUID id, int version) {
        CandidateView candidate = mock(CandidateView.class);
        when(candidate.id()).thenReturn(id);
        when(candidate.version()).thenReturn(version);
        when(candidate.status()).thenReturn(version == 1 ? DeliveryStatus.DRAFT : DeliveryStatus.BUILDING);
        return new CommandResult(candidate, false, List.of());
    }
}
