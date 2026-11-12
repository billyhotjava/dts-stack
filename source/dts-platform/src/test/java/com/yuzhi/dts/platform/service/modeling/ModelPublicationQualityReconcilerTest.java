package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelPublicationQualityEvidenceRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelPublicationQualityEvidenceRepository.QualityWorkItem;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryAuditView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelPublicationQualityReconciler.QualityReconcileOutcome;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EvidenceState;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.GovernanceQualitySummaryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.TransitionCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.QualityEvidencePort.QualityEvidence;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ModelPublicationQualityReconcilerTest {

    private static final String TENANT = "tenant-a";
    private static final UUID PLAN_ID = UUID.fromString(
        "30000000-0000-0000-0000-000000000001"
    );
    private static final UUID CANDIDATE_ID = UUID.fromString(
        "30000000-0000-0000-0000-000000000002"
    );
    private static final UUID MODEL_ID = UUID.fromString(
        "30000000-0000-0000-0000-000000000003"
    );
    private static final UUID QUALITY_COMMAND_EVENT_ID = UUID.fromString(
        "30000000-0000-0000-0000-000000000004"
    );
    private static final UUID RUN_GROUP_ID = UUID.fromString(
        "30000000-0000-0000-0000-000000000005"
    );

    @Mock
    private ModelPublicationQualityEvidenceRepository evidence;

    @Mock
    private ModelReleaseCandidateRepository candidates;

    @Mock
    private ModelReleaseCandidateService commands;

    @Mock
    private CandidateGovernanceQualityEvidenceService governanceQuality;

    @Mock
    private CandidateQualityAssetRegistrationService qualityAssets;

    @Mock
    private ModelingExecutionAuthorization executionAuthorization;

    private ModelPublicationQualityReconciler reconciler;

    @BeforeEach
    void setUp() {
        var directory = org.mockito.Mockito.mock(com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.class);
        var identities = new com.yuzhi.dts.platform.security.modeling.ModelingIdentityService(directory);
        var user = new com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser(
            "publisher-id", "publisher", "发布人", "dept-a", "部门甲",
            List.of(com.yuzhi.dts.platform.security.AuthoritiesConstants.DEPT_DATA_OWNER), true, "GENERAL"
        );
        org.mockito.Mockito.lenient().when(directory.currentModelingUser("publisher-id")).thenReturn(user);
        org.mockito.Mockito.lenient().when(executionAuthorization.candidate(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any()))
            .thenAnswer(invocation -> identities.openCurrentUser("publisher-id"));
        // Candidates without a registration task keep the inline registration path.
        org.mockito.Mockito.lenient().when(qualityAssets.registrationStatus(any())).thenReturn(registration(
            CandidateQualityAssetRegistrationService.RegistrationState.UNTRACKED, null
        ));
        reconciler = new ModelPublicationQualityReconciler(
            evidence,
            candidates,
            commands,
            governanceQuality,
            qualityAssets,
            executionAuthorization
        );
    }

    @Test
    void temporaryReleaseEnablesBypassByDefaultAndSupportsRestoringTheOriginalChecks() {
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
            .withBean(ModelPublicationQualityReconciler.class, () -> new ModelPublicationQualityReconciler(
                evidence, candidates, commands, governanceQuality, qualityAssets, executionAuthorization));
        runner.run(context -> assertThat(org.springframework.test.util.ReflectionTestUtils.getField(
            context.getBean(ModelPublicationQualityReconciler.class), "qualityBypass")).isEqualTo(true));
        runner.withPropertyValues("dts.modeling.publication.quality-bypass=false")
            .run(context -> assertThat(org.springframework.test.util.ReflectionTestUtils.getField(
                context.getBean(ModelPublicationQualityReconciler.class), "qualityBypass")).isEqualTo(false));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {1, 53})
    void temporaryBypassCompletesVerifiedBuildsWithoutWaitingForRegistrationOrGovernance(int modelCount) {
        org.springframework.test.util.ReflectionTestUtils.setField(reconciler, "qualityBypass", true);
        CandidateView running = candidate(DeliveryStatus.QUALITY_RUNNING, 8, modelCount);
        when(candidates.find(TENANT, CANDIDATE_ID)).thenReturn(Optional.of(running));
        when(commands.transitionWithQualityEvidence(any(), any(), any(), any(), any()))
            .thenReturn(new CommandResult(candidate(DeliveryStatus.QUALITY_PASSED, 9, modelCount),
                false, List.of(), List.of()));

        var result = reconciler.reconcile(work("COMPLETED", null, modelCount, modelCount, modelCount));

        assertThat(result.outcome()).isEqualTo(QualityReconcileOutcome.PASSED);
        var snapshot = ArgumentCaptor.forClass(CandidateQualityEvidenceSnapshot.class);
        verify(commands).transitionWithQualityEvidence(eq(TENANT), eq("publisher-id"), eq(CANDIDATE_ID),
            any(), snapshot.capture());
        assertThat(snapshot.getValue().governanceQualityRequired()).isFalse();
        assertThat(snapshot.getValue().governanceQualityCode()).isEqualTo("MODEL_RELEASE_QUALITY_BYPASSED");
        assertThat(snapshot.getValue().engineeringEvidence().candidateEntryCount()).isEqualTo(modelCount);
        org.mockito.Mockito.verifyNoInteractions(qualityAssets, governanceQuality);
        assertThat(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.optional()).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "COMPLETED,53,52,52", "COMPLETED,53,0,0", "FAILED,1,1,0"
    })
    void temporaryBypassDoesNotApproveFailedOrIncompleteBuildEvidence(
        String dispatch, int modelCount, int runCount, int verifiedCount
    ) {
        org.springframework.test.util.ReflectionTestUtils.setField(reconciler, "qualityBypass", true);
        when(candidates.find(TENANT, CANDIDATE_ID))
            .thenReturn(Optional.of(candidate(DeliveryStatus.QUALITY_RUNNING, 8)));
        when(commands.transition(any(), any(), any(), any()))
            .thenReturn(new CommandResult(candidate(DeliveryStatus.QUALITY_FAILED, 9), false, List.of(), List.of()));

        var result = reconciler.reconcile(work(dispatch, null, modelCount, runCount, verifiedCount));

        assertThat(result.outcome()).isEqualTo(QualityReconcileOutcome.FAILED);
        var transition = ArgumentCaptor.forClass(TransitionCommand.class);
        verify(commands).transition(eq(TENANT), eq("publisher-id"), eq(CANDIDATE_ID), transition.capture());
        assertThat(transition.getValue().targetStatus()).isEqualTo(DeliveryStatus.QUALITY_FAILED);
        assertThat(transition.getValue().reason()).isEqualTo("FAILED".equals(dispatch)
            ? "MODEL_RELEASE_QUALITY_EXECUTION_FAILED" : "MODEL_RELEASE_QUALITY_EVIDENCE_MISSING");
        verify(commands, never()).transitionWithQualityEvidence(any(), any(), any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(qualityAssets, governanceQuality);
    }

    @Test
    void consumesTheCompletedCanonicalDbtBuildInsteadOfStartingASecondJob() {
        CandidateView running = candidate(
            DeliveryStatus.QUALITY_RUNNING,
            8
        );
        CandidateView passed = candidate(
            DeliveryStatus.QUALITY_PASSED,
            9
        );
        when(candidates.find(TENANT, CANDIDATE_ID))
            .thenReturn(Optional.of(running));
        when(governanceQuality.evaluateLive(running)).thenReturn(passingGovernance());
        when(
            commands.transitionWithQualityEvidence(
                eq(TENANT),
                eq("publisher-id"),
                eq(CANDIDATE_ID),
                any(),
                any()
            )
        )
            .thenReturn(
                new CommandResult(
                    passed,
                    false,
                    List.of(),
                    List.of()
                )
            );

        var result = reconciler.reconcile(
            work("COMPLETED", null, 1, 1, 1)
        );

        assertThat(result.outcome())
            .isEqualTo(QualityReconcileOutcome.PASSED);
        verify(qualityAssets).ensureRegistered(running);
        ArgumentCaptor<TransitionCommand> command =
            ArgumentCaptor.forClass(TransitionCommand.class);
        verify(commands).transitionWithQualityEvidence(
            eq(TENANT),
            eq("publisher-id"),
            eq(CANDIDATE_ID),
            command.capture(),
            any()
        );
        assertThat(command.getValue().targetStatus())
            .isEqualTo(DeliveryStatus.QUALITY_PASSED);
        assertThat(command.getValue().idempotencyKey())
            .isEqualTo(
                "candidate-quality-result:" + QUALITY_COMMAND_EVENT_ID
            );
    }

    @Test
    void waitsUntilAirflowAndEveryCandidateRunAreTerminal() {
        when(candidates.find(TENANT, CANDIDATE_ID))
            .thenReturn(
                Optional.of(
                    candidate(DeliveryStatus.QUALITY_RUNNING, 8)
                )
            );

        var result = reconciler.reconcile(
            work("SUBMITTED", null, 1, 1, 0)
        );

        assertThat(result.outcome())
            .isEqualTo(QualityReconcileOutcome.WAITING);
        verify(commands, never()).transition(any(), any(), any(), any());
    }

    @Test
    void mapsARealTerminalExecutionFailureToQualityFailed() {
        CandidateView running = candidate(
            DeliveryStatus.QUALITY_RUNNING,
            8
        );
        CandidateView failed = candidate(
            DeliveryStatus.QUALITY_FAILED,
            9
        );
        when(candidates.find(TENANT, CANDIDATE_ID))
            .thenReturn(Optional.of(running));
        when(
            commands.transition(
                eq(TENANT),
                eq("publisher-id"),
                eq(CANDIDATE_ID),
                any()
            )
        )
            .thenReturn(
                new CommandResult(
                    failed,
                    false,
                    List.of(),
                    List.of()
                )
            );

        var result = reconciler.reconcile(
            work(
                "FAILED",
                "MODEL_DBT_AIRFLOW_UPSTREAM_FAILED",
                1,
                1,
                0
            )
        );

        assertThat(result.outcome())
            .isEqualTo(QualityReconcileOutcome.FAILED);
    }

    @Test
    void keepsCandidateRunningWhenBlockingGovernanceEvidenceIsMissing() {
        CandidateView running = candidate(DeliveryStatus.QUALITY_RUNNING, 8);
        when(candidates.find(TENANT, CANDIDATE_ID)).thenReturn(Optional.of(running));
        when(governanceQuality.evaluateLive(running))
            .thenReturn(
                new GovernanceQualitySummaryView(
                    true,
                    EvidenceState.FAILED,
                    "MODEL_SPEC_GOVERNANCE_QUALITY_MISSING",
                    "missing governance evidence",
                    300,
                    List.of()
                )
            );

        var result = reconciler.reconcile(work("COMPLETED", null, 1, 1, 1));

        assertThat(result.outcome()).isEqualTo(QualityReconcileOutcome.BLOCKED);
        assertThat(result.blockerCode()).isEqualTo("MODEL_SPEC_GOVERNANCE_QUALITY_MISSING");
        verify(commands, never()).transitionWithQualityEvidence(any(), any(), any(), any(), any());
        verify(commands, never()).transition(any(), any(), any(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void restoresPublicationInitiatorAndClearsIdentityAfterSuccessOrFailure(boolean registrationFails) {
        var directory = org.mockito.Mockito.mock(com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.class);
        var identities = new com.yuzhi.dts.platform.security.modeling.ModelingIdentityService(directory);
        var user = new com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser(
            "publisher-id", "publisher", "发布人", "dept-a", "部门甲",
            List.of(com.yuzhi.dts.platform.security.AuthoritiesConstants.DEPT_DATA_OWNER), true, "GENERAL"
        );
        when(directory.currentModelingUser("publisher-id")).thenReturn(user);
        var previous = org.springframework.security.core.context.SecurityContextHolder.getContext();
        assertThat(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.optional()).isEmpty();
        CandidateView running = candidate(DeliveryStatus.QUALITY_RUNNING, 8);
        when(candidates.find(TENANT, CANDIDATE_ID)).thenReturn(Optional.of(running));
        org.mockito.Mockito.doAnswer(invocation -> identities.openCurrentUser("publisher-id"))
            .when(executionAuthorization).candidate(TENANT, CANDIDATE_ID, 8, "QUALITY_RUNNING");
        when(qualityAssets.ensureRegistered(running)).thenAnswer(invocation -> {
            assertThat(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current().id()).isEqualTo("publisher-id");
            if (registrationFails) {
                throw new ModelReleaseCandidateException("REGISTRATION_FAILED", "登记失败", ModelReleaseCandidateException.Kind.UNPROCESSABLE);
            }
            return List.of();
        });
        if (!registrationFails) {
            when(governanceQuality.evaluateLive(running)).thenAnswer(invocation -> {
                assertThat(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current().id()).isEqualTo("publisher-id");
                return passingGovernance();
            });
            when(commands.transitionWithQualityEvidence(any(), any(), any(), any(), any()))
                .thenReturn(new CommandResult(candidate(DeliveryStatus.QUALITY_PASSED, 9), false, List.of(), List.of()));
        }

        var result = reconciler.reconcile(work("COMPLETED", null, 1, 1, 1));

        assertThat(result.outcome()).isEqualTo(registrationFails ? QualityReconcileOutcome.BLOCKED : QualityReconcileOutcome.PASSED);
        assertThat(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.optional()).isEmpty();
        assertThat(org.springframework.security.core.context.SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void refusesQualityWritesWhenInitiatorAuthorizationWasRevoked(boolean bypass) {
        org.springframework.test.util.ReflectionTestUtils.setField(reconciler, "qualityBypass", bypass);
        when(candidates.find(TENANT, CANDIDATE_ID)).thenReturn(Optional.of(candidate(DeliveryStatus.QUALITY_RUNNING, 8)));
        org.mockito.Mockito.doThrow(new com.yuzhi.dts.platform.security.modeling.ModelingIdentityException(
                403, "MODEL_EXECUTION_AUTHORIZATION_REVOKED", "发布人的权限已失效"))
            .when(executionAuthorization).candidate(TENANT, CANDIDATE_ID, 8, "QUALITY_RUNNING");

        var result = reconciler.reconcile(work("COMPLETED", null, 1, 1, 1));

        assertThat(result.outcome()).isEqualTo(QualityReconcileOutcome.BLOCKED);
        assertThat(result.blockerCode()).isEqualTo("MODEL_EXECUTION_AUTHORIZATION_REVOKED");
        org.mockito.Mockito.verifyNoInteractions(qualityAssets, governanceQuality, commands);
    }

    @Test
    void deniedTransitionDoesNotAbortTheRemainingBatchAndClearsIdentity() {
        CandidateView running = candidate(DeliveryStatus.QUALITY_RUNNING, 8);
        var item = work("COMPLETED", null, 1, 1, 1);
        when(evidence.findQualityRunning(20, null)).thenReturn(List.of(item, item));
        when(candidates.find(TENANT, CANDIDATE_ID)).thenReturn(Optional.of(running));
        when(governanceQuality.evaluateLive(running)).thenReturn(passingGovernance());
        when(commands.transitionWithQualityEvidence(eq(TENANT), eq("publisher-id"), eq(CANDIDATE_ID), any(), any()))
            .thenThrow(new ModelSpecException("MODEL_OPERATION_SCOPE_DENIED", "没有操作权限", ModelSpecException.Kind.FORBIDDEN))
            .thenReturn(new CommandResult(candidate(DeliveryStatus.QUALITY_PASSED, 9), false, List.of(), List.of()));

        reconciler.reconcilePending();

        verify(commands, org.mockito.Mockito.times(2)).transitionWithQualityEvidence(
            eq(TENANT), eq("publisher-id"), eq(CANDIDATE_ID), any(), any());
        assertThat(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.optional()).isEmpty();
    }

    @Test
    void stuckCandidatesDoNotStarveLaterPagesAndThePagingWrapsAround() {
        List<QualityWorkItem> firstPage = java.util.stream.IntStream.range(0, 20)
            .mapToObj(index -> workFor(new UUID(0x31, index + 1)))
            .toList();
        UUID lastOfFirstPage = firstPage.get(19).candidateId();
        QualityWorkItem later = workFor(new UUID(0x31, 99));
        when(evidence.findQualityRunning(20, null)).thenReturn(firstPage);
        when(evidence.findQualityRunning(20, lastOfFirstPage)).thenReturn(List.of(later));

        reconciler.reconcilePending();
        reconciler.reconcilePending();
        reconciler.reconcilePending();

        verify(candidates).find(TENANT, later.candidateId());
        var order = org.mockito.Mockito.inOrder(evidence);
        order.verify(evidence).findQualityRunning(20, null);
        order.verify(evidence).findQualityRunning(20, lastOfFirstPage);
        order.verify(evidence).findQualityRunning(20, null);
    }

    @Test
    void anUnexpectedFailureOfOneCandidateDoesNotAbortTheRemainingBatch() {
        QualityWorkItem broken = workFor(new UUID(0x32, 1));
        QualityWorkItem next = workFor(new UUID(0x32, 2));
        when(evidence.findQualityRunning(20, null)).thenReturn(List.of(broken, next));
        when(candidates.find(TENANT, broken.candidateId())).thenThrow(new IllegalStateException("database unavailable"));

        reconciler.reconcilePending();

        verify(candidates).find(TENANT, next.candidateId());
    }

    private static QualityWorkItem workFor(UUID candidateId) {
        return new QualityWorkItem(
            TENANT, candidateId, PLAN_ID, 8, QUALITY_COMMAND_EVENT_ID, RUN_GROUP_ID, "RUNNING", null, 1, 1, 0
        );
    }

    private static QualityWorkItem work(
        String dispatchStatus,
        String errorCode,
        int candidateCount,
        int runCount,
        int verifiedCount
    ) {
        return new QualityWorkItem(
            TENANT,
            CANDIDATE_ID,
            PLAN_ID,
            8,
            QUALITY_COMMAND_EVENT_ID,
            RUN_GROUP_ID,
            dispatchStatus,
            errorCode,
            candidateCount,
            runCount,
            verifiedCount
        );
    }

    private static CandidateView candidate(DeliveryStatus status, int version) {
        return candidate(status, version, 1);
    }

    private static CandidateView candidate(DeliveryStatus status, int version, int modelCount) {
        Instant now = Instant.parse("2026-07-28T00:00:00Z");
        var audit = new DeliveryAuditView(
            "creator",
            now,
            null,
            null,
            null,
            null,
            null,
            null
        );
        var entries = java.util.stream.IntStream.range(0, modelCount).mapToObj(index -> new EntryView(
            index == 0 ? UUID.fromString("30000000-0000-0000-0000-000000000006") : UUID.randomUUID(),
            TENANT,
            CANDIDATE_ID,
            PLAN_ID,
            index == 0 ? MODEL_ID : UUID.randomUUID(),
            3,
            "a".repeat(64),
            UUID.fromString("30000000-0000-0000-0000-000000000007"),
            ImplementationMode.DBT_MANAGED,
            status,
            index,
            null
        )).toList();
        return new CandidateView(
            CANDIDATE_ID,
            TENANT,
            PLAN_ID,
            "PROD",
            status,
            version,
            "candidate-create",
            "b".repeat(64),
            audit,
            "service:dts-platform-quality",
            now.plusSeconds(60),
            entries,
            CandidateOrigin.SINGLE_MODEL_INTENT,
            "target",
            "postgres",
            "profile",
            "prod"
        );
    }

    private static GovernanceQualitySummaryView passingGovernance() {
        return new GovernanceQualitySummaryView(
            true,
            EvidenceState.PASSED,
            null,
            null,
            300,
            List.of(
                new QualityEvidence(
                    "40000000-0000-0000-0000-000000000001",
                    UUID.fromString("40000000-0000-0000-0000-000000000002"),
                    UUID.fromString("40000000-0000-0000-0000-000000000003"),
                    UUID.fromString("40000000-0000-0000-0000-000000000004"),
                    UUID.fromString("40000000-0000-0000-0000-000000000005"),
                    "SUCCEEDED",
                    Instant.parse("2026-07-28T00:00:30Z"),
                    "c".repeat(64),
                    List.of()
                )
            )
        );
    }

    @Test
    void waitsForAPendingRegistrationTaskWithoutRegisteringInline() {
        CandidateView running = candidate(DeliveryStatus.QUALITY_RUNNING, 8);
        when(candidates.find(TENANT, CANDIDATE_ID)).thenReturn(Optional.of(running));
        when(qualityAssets.registrationStatus(running)).thenReturn(registration(
            CandidateQualityAssetRegistrationService.RegistrationState.PENDING, null
        ));

        var result = reconciler.reconcile(work("COMPLETED", null, 1, 1, 1));

        assertThat(result.outcome()).isEqualTo(QualityReconcileOutcome.WAITING);
        verify(qualityAssets, never()).ensureRegistered(any());
        verify(governanceQuality, never()).evaluateLive(any());
    }

    @Test
    void queuesRegistrationWhenTheBuiltCandidateHasNoTask() {
        CandidateView running = candidate(DeliveryStatus.QUALITY_RUNNING, 8);
        when(candidates.find(TENANT, CANDIDATE_ID)).thenReturn(Optional.of(running));
        when(qualityAssets.registrationStatus(running)).thenReturn(registration(
            CandidateQualityAssetRegistrationService.RegistrationState.MISSING, null
        ));

        var result = reconciler.reconcile(work("COMPLETED", null, 1, 1, 1));

        assertThat(result.outcome()).isEqualTo(QualityReconcileOutcome.WAITING);
        verify(qualityAssets).requestRegistration(running);
        verify(qualityAssets, never()).ensureRegistered(any());
    }

    @Test
    void blocksWithTheTaskCodeWhenRegistrationFailed() {
        CandidateView running = candidate(DeliveryStatus.QUALITY_RUNNING, 8);
        when(candidates.find(TENANT, CANDIDATE_ID)).thenReturn(Optional.of(running));
        when(qualityAssets.registrationStatus(running)).thenReturn(registration(
            CandidateQualityAssetRegistrationService.RegistrationState.FAILED, "CATALOG_UNAVAILABLE"
        ));

        var result = reconciler.reconcile(work("COMPLETED", null, 1, 1, 1));

        assertThat(result.outcome()).isEqualTo(QualityReconcileOutcome.BLOCKED);
        assertThat(result.blockerCode()).isEqualTo("CATALOG_UNAVAILABLE");
        verify(governanceQuality, never()).evaluateLive(any());
    }

    private static CandidateQualityAssetRegistrationService.RegistrationStatus registration(
        CandidateQualityAssetRegistrationService.RegistrationState state,
        String errorCode
    ) {
        return new CandidateQualityAssetRegistrationService.RegistrationStatus(state, errorCode, null, 0);
    }
}
