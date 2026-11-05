package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelPublicationReconciliationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryAction;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryAuditView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkspaceAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.CandidateProgress;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.DataState;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.ModelProgress;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.PrimaryAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.StructureState;
import com.yuzhi.dts.platform.service.ops.WarehousePlanOperationsReadPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ModelReleaseReviewPolicyTest {
    private static final UUID PLAN = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID CANDIDATE = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final UUID MODEL = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final Instant NOW = Instant.parse("2026-11-05T00:00:00Z");
    private static final Set<DeliveryActorRole> DUTIES = Set.of(DeliveryActorRole.values());

    @Test
    void noneNeverOffersOrExecutesReviewAndKeepsPendingHistoryPublishable() {
        ReleaseActionPolicy policy = new ReleaseActionPolicy("NONE");
        var passed = candidate(DeliveryStatus.QUALITY_PASSED, false);
        var pending = candidate(DeliveryStatus.REVIEW_PENDING, false);
        assertThat(policy.allowedActions(passed, "alice", DUTIES))
            .contains(DeliveryAction.PUBLISH, DeliveryAction.CANCEL_CANDIDATE).doesNotContain(DeliveryAction.SUBMIT_REVIEW);
        assertThat(policy.allowedActions(pending, "alice", DUTIES))
            .contains(DeliveryAction.PUBLISH).doesNotContain(DeliveryAction.APPROVE, DeliveryAction.REJECT);
        assertThatThrownBy(() -> policy.require(DeliveryAction.SUBMIT_REVIEW, passed, "alice", DUTIES))
            .isInstanceOf(ModelReleaseCandidateException.class).hasMessage("当前未启用发布审核，请直接发布");
    }

    @Test
    void allRequiresReviewAndCannotBeBypassedByTheSubmitterOrAnotherOperator() {
        ReleaseActionPolicy policy = new ReleaseActionPolicy("ALL");
        for (DeliveryStatus status : List.of(DeliveryStatus.QUALITY_PASSED, DeliveryStatus.REVIEW_PENDING)) {
            var candidate = candidate(status, false);
            assertThat(policy.allowedActions(candidate, "alice", DUTIES)).doesNotContain(DeliveryAction.PUBLISH);
            assertThatThrownBy(() -> policy.require(DeliveryAction.PUBLISH, candidate, "alice", DUTIES))
                .isInstanceOf(ModelReleaseCandidateException.class).hasMessage("请提交审核，由其他审核人员通过后自动发布");
        }
        var pending = candidate(DeliveryStatus.REVIEW_PENDING, false);
        assertThat(policy.allowedActions(pending, "submitter", DUTIES)).doesNotContain(DeliveryAction.APPROVE, DeliveryAction.REJECT);
        assertThatThrownBy(() -> policy.require(DeliveryAction.APPROVE, pending, "submitter", DUTIES))
            .isInstanceOf(ModelReleaseCandidateException.class).hasMessage("提交人不能审核自己提交的发布单");
        assertThat(policy.allowedActions(pending, "alice", DUTIES)).contains(DeliveryAction.APPROVE, DeliveryAction.REJECT);
    }

    @Test
    void approvedHistoryCanBePublishedBySubmitterReviewerOrAnyOtherAuthorizedOperator() {
        for (String mode : List.of("NONE", "ALL")) {
            ReleaseActionPolicy policy = new ReleaseActionPolicy(mode);
            for (String actor : List.of("submitter", "alice", "third-person")) {
                assertThat(policy.allowedActions(candidate(DeliveryStatus.APPROVED, true), actor, DUTIES))
                    .contains(DeliveryAction.PUBLISH);
            }
        }
    }

    @Test
    void qualityPassedCancellationHasBothActionAndStateTransition() {
        assertThat(DeliveryStatus.canTransition(DeliveryStatus.QUALITY_PASSED, DeliveryStatus.CANCELLED)).isTrue();
        assertThat(new ReleaseActionPolicy("NONE").allowedActions(candidate(DeliveryStatus.QUALITY_PASSED, false), "alice", DUTIES))
            .contains(DeliveryAction.CANCEL_CANDIDATE);
    }

    @Test
    void allReadActionsAndPublishCommandUseTheSamePolicy() {
        Fixture fixture = new Fixture("ALL", candidate(DeliveryStatus.REVIEW_PENDING, false));
        assertThat(fixture.service.allowedActionsForRead("tenant", "alice", PLAN, CANDIDATE))
            .contains(DeliveryAction.APPROVE, DeliveryAction.REJECT).doesNotContain(DeliveryAction.PUBLISH);
        assertThatThrownBy(() -> fixture.service.publish("tenant", "alice", PLAN, CANDIDATE, 4, "publish", "publish"))
            .isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(fixture.admission, fixture.coordinator);
    }

    @Test
    void noneRejectsTheSubmitReviewCommandEvenWhenTheCallerKnowsTheEndpoint() {
        Fixture fixture = new Fixture("NONE", candidate(DeliveryStatus.QUALITY_PASSED, false));
        when(fixture.commands.transition(any(), any(), any(), any()))
            .thenReturn(new CommandResult(candidate(DeliveryStatus.REVIEW_PENDING, false), false, List.of()));
        assertThatThrownBy(() -> fixture.service.submitReview("tenant", "alice", PLAN, CANDIDATE, 4, "review", "review"))
            .isInstanceOf(ModelReleaseCandidateException.class);
    }

    @Test
    void pendingHistoryShowsPublishInTheProgressPrimaryWhenBackendAllowsIt() {
        ModelProgress row = new ModelProgress(MODEL, "register", 2, StructureState.READY, DataState.REVIEWING, List.of(), CANDIDATE, null);
        CandidateProgress candidate = new CandidateProgress(CANDIDATE, 4,
            ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH, DeliveryStatus.REVIEW_PENDING,
            List.of(MODEL), List.of(WorkspaceAction.PUBLISH), null);
        assertThat(ModelReleaseProgressService.primary(List.of(row), List.of(candidate)).action()).isEqualTo(PrimaryAction.PUBLISH);
    }

    @Test
    void disabledReviewDoesNotEvenLoadTheBackgroundReviewQueue() {
        ModelPublicationReconciliationRepository pending = mock(ModelPublicationReconciliationRepository.class);
        ModelReleaseCandidateService commands = mock(ModelReleaseCandidateService.class);
        ModelPublicationReviewReconciler reconciler = new ModelPublicationReviewReconciler(pending,
            mock(ModelReleaseCandidateRepository.class), commands, mock(ReleaseDutyDirectoryPort.class), mock(ModelSpecPlanWriteAccessPort.class));
        reconciler.reconcilePending();
        verifyNoInteractions(pending, commands);
    }

    @Test
    void reviewerCanEnterPublishingAndCompleteItWithoutLosingApprovalAudit() {
        for (String actor : List.of("alice", "submitter")) {
            ModelReleaseCandidateRepository repository = mock(ModelReleaseCandidateRepository.class);
            ModelReleaseCandidateRetryDriftGate drift = mock(ModelReleaseCandidateRetryDriftGate.class);
            ModelReleaseCandidateService commands = new ModelReleaseCandidateService(repository,
                new ObjectMapper().findAndRegisterModules(), Clock.fixed(NOW, ZoneOffset.UTC), UUID::randomUUID, null, drift);
            ReflectionTestUtils.setField(commands, "modelAccess", mock(ModelSpecPlanWriteAccessPort.class));
            CandidateView approved = candidate(DeliveryStatus.APPROVED, true);
            when(repository.find("tenant", CANDIDATE)).thenReturn(Optional.of(approved));
            when(repository.findCurrentModelReferences("tenant", PLAN, List.of(MODEL))).thenReturn(Map.of(MODEL,
                new ModelReleaseCandidateContract.CurrentModelReference(MODEL, PLAN, 2, "b".repeat(64), ModelSpecContract.ImplementationMode.DBT_MANAGED)));
            when(repository.transitionAndAppend(any(), anyInt(), any(), any(), anyString(), any(), any())).thenReturn(1);
            CommandResult result = org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> commands.transition("tenant", actor, CANDIDATE,
                new ModelReleaseCandidateContract.TransitionCommand(4, DeliveryStatus.PUBLISHING, "publish-" + actor, "publish")));
            assertThat(result.candidate().status()).isEqualTo(DeliveryStatus.PUBLISHING);
            assertThat(result.candidate().audit().approvedBy()).isEqualTo("alice");
        }
    }

    @Test
    void approveUsesTheCommittedVersionAndASeparatePublishKeyThenReturnsPublication() {
        CandidateView pending = candidate(DeliveryStatus.REVIEW_PENDING, false);
        CandidateView approved = atVersion(candidate(DeliveryStatus.APPROVED, true), 5);
        CandidateView publishing = atVersion(candidate(DeliveryStatus.PUBLISHING, true), 6);
        CandidateView published = atVersion(candidate(DeliveryStatus.PUBLISHED, true), 7);
        Fixture fixture = new Fixture("ALL", pending);
        ModelReleaseApprovalService approvals = mock(ModelReleaseApprovalService.class);
        ReflectionTestUtils.setField(fixture.service, "approvalService", approvals);
        when(fixture.repository.find("tenant", CANDIDATE)).thenReturn(Optional.of(pending), Optional.of(approved));
        when(approvals.approve("tenant", "alice", pending, 4, "approval-key", "approve", Set.of()))
            .thenReturn(new CommandResult(approved, false, List.of()));
        // The old split command stops at APPROVED: this fixture makes that a behavioral assertion failure.
        when(fixture.commands.transition(any(), any(), any(), any()))
            .thenReturn(new CommandResult(approved, false, List.of()));
        when(fixture.quality.requirePublishableSnapshot(approved)).thenReturn(mock(CandidateQualityEvidenceSnapshot.class));
        when(fixture.commands.transitionWithQualityEvidence(any(), any(), any(), any(), any()))
            .thenReturn(new CommandResult(publishing, false, List.of()));
        when(fixture.coordinator.publish(any(), any(), any(), any(), any()))
            .thenReturn(new CommandResult(published, false, List.of()));

        var result = fixture.service.approve("tenant", "alice", PLAN, CANDIDATE, 4, "approval-key", "approve");

        assertThat(result.candidate().status()).isEqualTo(DeliveryStatus.PUBLISHED);
        var command = org.mockito.ArgumentCaptor.forClass(ModelReleaseCandidateContract.TransitionCommand.class);
        var order = inOrder(approvals, fixture.commands, fixture.coordinator);
        order.verify(approvals).approve("tenant", "alice", pending, 4, "approval-key", "approve", Set.of());
        order.verify(fixture.commands).transitionWithQualityEvidence(eq("tenant"), eq("alice"), eq(CANDIDATE), command.capture(), any());
        assertThat(command.getValue().expectedVersion()).isEqualTo(5);
        assertThat(command.getValue().targetStatus()).isEqualTo(DeliveryStatus.PUBLISHING);
        assertThat(command.getValue().idempotencyKey()).isNotEqualTo("approval-key");
    }

    @Test
    void approvalReplayContinuesPublishingWithTheOriginalApprovalVersion() {
        CandidateView publishing = atVersion(candidate(DeliveryStatus.PUBLISHING, true), 6);
        CandidateView published = atVersion(candidate(DeliveryStatus.PUBLISHED, true), 7);
        Fixture fixture = new Fixture("ALL", publishing);
        ModelReleaseApprovalService approvals = mock(ModelReleaseApprovalService.class);
        ReflectionTestUtils.setField(fixture.service, "approvalService", approvals);
        when(approvals.approve("tenant", "alice", publishing, 4, "approval-key", "approve", Set.of()))
            .thenReturn(new CommandResult(publishing, true, List.of()));
        when(fixture.repository.findCommandByIdempotencyKey(eq("tenant"), any())).thenAnswer(call -> {
            String key = call.getArgument(1);
            return Optional.of("approval-key".equals(key)
                ? receipt(DeliveryStatus.REVIEW_PENDING, DeliveryStatus.APPROVED, 5, key)
                : receipt(DeliveryStatus.APPROVED, DeliveryStatus.PUBLISHING, 6, key));
        });
        when(fixture.coordinator.publish(any(), any(), any(), any(), any()))
            .thenReturn(new CommandResult(published, false, List.of()));

        var result = fixture.service.approve("tenant", "alice", PLAN, CANDIDATE, 4, "approval-key", "approve");

        assertThat(result.candidate().status()).isEqualTo(DeliveryStatus.PUBLISHED);
        assertThat(result.replayed()).isTrue();
        var command = org.mockito.ArgumentCaptor.forClass(ModelReleaseCandidateContract.TransitionCommand.class);
        verify(fixture.commands).transition(eq("tenant"), eq("alice"), eq(CANDIDATE), command.capture());
        assertThat(command.getValue().expectedVersion()).isEqualTo(5);
        assertThat(command.getValue().idempotencyKey()).isNotEqualTo("approval-key");
        verify(fixture.coordinator).publish(eq("tenant"), eq("alice"), eq(publishing), eq(command.getValue().idempotencyKey()), eq("approve"));
    }

    @Test
    void approvalReplayOfPublishedReleaseReturnsCurrentStateWithoutPublishingAgain() {
        assertTerminalApprovalReplayDoesNotPublish(DeliveryStatus.PUBLISHED);
    }

    @Test
    void approvalReplayOfPartialReleaseOffersExplicitRetryWithoutPublishingAgain() {
        assertTerminalApprovalReplayDoesNotPublish(DeliveryStatus.PARTIAL);
    }

    @Test
    void approvalCommittedBeforeAnAdmissionFailureCanContinueWithTheSameRequest() {
        CandidateView pending = candidate(DeliveryStatus.REVIEW_PENDING, false);
        CandidateView approved = atVersion(candidate(DeliveryStatus.APPROVED, true), 5);
        CandidateView publishing = atVersion(candidate(DeliveryStatus.PUBLISHING, true), 6);
        CandidateView published = atVersion(candidate(DeliveryStatus.PUBLISHED, true), 7);
        Fixture fixture = new Fixture("ALL", pending);
        java.util.concurrent.atomic.AtomicReference<CandidateView> current = new java.util.concurrent.atomic.AtomicReference<>(pending);
        java.util.concurrent.atomic.AtomicReference<ModelReleaseCandidateContract.CommandEventView> saved = new java.util.concurrent.atomic.AtomicReference<>();
        when(fixture.repository.find("tenant", CANDIDATE)).thenAnswer(call -> Optional.of(current.get()));
        when(fixture.repository.findCommandByIdempotencyKey(eq("tenant"), any())).thenAnswer(call ->
            "approval-key".equals(call.getArgument(1)) ? Optional.ofNullable(saved.get()) : Optional.empty());
        ModelReleaseApprovalService approvals = mock(ModelReleaseApprovalService.class);
        ReflectionTestUtils.setField(fixture.service, "approvalService", approvals);
        when(approvals.approve(eq("tenant"), eq("alice"), any(), eq(4), eq("approval-key"), eq("approve"), eq(Set.of())))
            .thenAnswer(call -> {
                boolean replayed = saved.get() != null;
                saved.set(receipt(DeliveryStatus.REVIEW_PENDING, DeliveryStatus.APPROVED, 5, "approval-key"));
                current.set(approved);
                return new CommandResult(approved, replayed, List.of());
            });
        when(fixture.quality.requirePublishableSnapshot(approved)).thenReturn(mock(CandidateQualityEvidenceSnapshot.class));
        when(fixture.admission.requireAllowed(approved))
            .thenThrow(new ModelReleaseCandidateException("ASSET_DENIED", "asset denied", ModelReleaseCandidateException.Kind.FORBIDDEN))
            .thenReturn(List.of());
        when(fixture.commands.transitionWithQualityEvidence(any(), any(), any(), any(), any()))
            .thenReturn(new CommandResult(publishing, false, List.of()));
        when(fixture.coordinator.publish(any(), any(), any(), any(), any()))
            .thenReturn(new CommandResult(published, false, List.of()));

        assertThatThrownBy(() -> fixture.service.approve("tenant", "alice", PLAN, CANDIDATE, 4, "approval-key", "approve"))
            .isInstanceOf(ModelReleaseCandidateException.class).hasMessage("asset denied");
        assertThat(current.get().status()).isEqualTo(DeliveryStatus.APPROVED);
        var result = fixture.service.approve("tenant", "alice", PLAN, CANDIDATE, 4, "approval-key", "approve");

        assertThat(result.candidate().status()).isEqualTo(DeliveryStatus.PUBLISHED);
        assertThat(result.replayed()).isTrue();
        var command = org.mockito.ArgumentCaptor.forClass(ModelReleaseCandidateContract.TransitionCommand.class);
        verify(fixture.commands).transitionWithQualityEvidence(eq("tenant"), eq("alice"), eq(CANDIDATE), command.capture(), any());
        assertThat(command.getValue().expectedVersion()).isEqualTo(5);
    }

    private void assertTerminalApprovalReplayDoesNotPublish(DeliveryStatus status) {
        CandidateView current = atVersion(candidate(status, true), 7);
        Fixture fixture = new Fixture("ALL", current);
        ModelReleaseApprovalService approvals = mock(ModelReleaseApprovalService.class);
        ReflectionTestUtils.setField(fixture.service, "approvalService", approvals);
        when(approvals.approve("tenant", "alice", current, 4, "approval-key", "approve", Set.of()))
            .thenReturn(new CommandResult(current, true, List.of()));
        when(fixture.repository.findCommandByIdempotencyKey("tenant", "approval-key"))
            .thenReturn(Optional.of(receipt(DeliveryStatus.REVIEW_PENDING, DeliveryStatus.APPROVED, 5, "approval-key")));

        var result = fixture.service.approve("tenant", "alice", PLAN, CANDIDATE, 4, "approval-key", "approve");

        assertThat(result.candidate()).isEqualTo(current);
        assertThat(result.replayed()).isTrue();
        assertThat(result.allowedActions()).doesNotContain(DeliveryAction.PUBLISH, DeliveryAction.APPROVE);
        if (status == DeliveryStatus.PARTIAL) assertThat(result.allowedActions()).contains(DeliveryAction.RETRY_PUBLICATION);
        verifyNoInteractions(fixture.admission, fixture.coordinator, fixture.commands);
    }

    private static ModelReleaseCandidateContract.CommandEventView receipt(DeliveryStatus from, DeliveryStatus to, int version, String key) {
        return new ModelReleaseCandidateContract.CommandEventView(UUID.randomUUID(), "tenant", CANDIDATE, PLAN, version,
            ModelReleaseCandidateContract.CommandEventType.STATUS_CHANGED, from, to, "alice", NOW, "approve", key, "d".repeat(64), "{}");
    }

    private static CandidateView atVersion(CandidateView source, int version) {
        return new CandidateView(source.id(), source.tenantId(), source.planId(), source.environment(), source.status(), version,
            source.idempotencyKey(), source.requestHash(), source.audit(), source.lastModifiedBy(), source.lastModifiedAt(), source.entries());
    }

    static CandidateView candidate(DeliveryStatus status, boolean reviewed) {
        DeliveryAuditView audit = new DeliveryAuditView("creator", NOW.minusSeconds(180), "submitter", NOW.minusSeconds(120),
            reviewed ? "alice" : null, reviewed ? NOW.minusSeconds(60) : null,
            status == DeliveryStatus.PUBLISHED || status == DeliveryStatus.PARTIAL ? "alice" : null,
            status == DeliveryStatus.PUBLISHED || status == DeliveryStatus.PARTIAL ? NOW : null);
        EntryView entry = new EntryView(UUID.randomUUID(), "tenant", CANDIDATE, PLAN, MODEL, 2, "b".repeat(64), null,
            ModelSpecContract.ImplementationMode.DBT_MANAGED, status, 0, "root");
        return new CandidateView(CANDIDATE, "tenant", PLAN, "prod", status, 4, "create", "a".repeat(64), audit, "alice", NOW, List.of(entry));
    }

    private static class Fixture {
        final ModelReleaseCandidateRepository repository = mock(ModelReleaseCandidateRepository.class);
        final ModelReleaseCandidateService commands = mock(ModelReleaseCandidateService.class);
        final CandidatePublicationAdmissionService admission = mock(CandidatePublicationAdmissionService.class);
        final CandidatePublicationCoordinator coordinator = mock(CandidatePublicationCoordinator.class);
        final CandidateGovernanceQualityEvidenceService quality = mock(CandidateGovernanceQualityEvidenceService.class);
        final ModelReleaseCandidateApplicationService service;
        Fixture(String mode, CandidateView candidate) {
            ModelSpecPlanWriteAccessPort plans = mock(ModelSpecPlanWriteAccessPort.class);
            WarehousePlanOperationsReadPort reads = mock(WarehousePlanOperationsReadPort.class);
            ReleaseDutyResolver duties = mock(ReleaseDutyResolver.class);
            service = new ModelReleaseCandidateApplicationService(repository, commands, mock(ModelMaterializationStartService.class),
                plans, reads, duties, admission, coordinator, mock(CandidateRollbackCommitService.class),
                mock(ReleaseCandidateWorkbenchEvidencePort.class), mock(ModelMaterializationPlanService.class),
                mock(ModelReleaseCandidatePreflightService.class), quality);
            when(plans.canMaintain("tenant", PLAN, "alice")).thenReturn(true);
            when(plans.canReadPlan("tenant", PLAN)).thenReturn(true);
            when(reads.canReadPlan(PLAN)).thenReturn(true);
            when(duties.currentDuties()).thenReturn(DUTIES);
            when(repository.find("tenant", CANDIDATE)).thenReturn(Optional.of(candidate));
            ModelSpecAccessService access = mock(ModelSpecAccessService.class);
            when(access.capabilities(eq("tenant"), any())).thenReturn(Map.of(MODEL,
                new ModelSpecAccessService.Capabilities("alice", "alice", true, true, "D1")));
            ReflectionTestUtils.setField(service, "modelAccess", access);
            ReflectionTestUtils.setField(service, "actionPolicy", new ReleaseActionPolicy(mode));
        }
    }
}
