package com.yuzhi.dts.platform.service.modeling.imports.apply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.ApplyRequest;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.ApplySummary;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.Attempt;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.AttemptStatus;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.BeginDisposition;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.CandidateResult;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.Kind;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.ModelSpecImportApplyException;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.ResultStatus;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.ApplyPlan;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.Candidate;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewSummary;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.RunStatus;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PlanSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.StoredApplyPlan;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.StoredRun;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanAuthorizationGuard;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.LifecycleStatus;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.OnboardingMode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ModelSpecImportApplyServiceTest {

    private static final String TENANT = "default";
    private static final String PREVIEW_HASH = "a".repeat(64);
    private static final Instant NOW = Instant.parse("2026-07-25T00:00:00Z");
    private static final UUID RUN_ID = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final UUID PLAN_ID = UUID.fromString("20000000-0000-0000-0000-000000000002");

    private final com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway directory =
        mock(com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.class);
    private final com.yuzhi.dts.platform.security.modeling.ModelingIdentityService identities =
        new com.yuzhi.dts.platform.security.modeling.ModelingIdentityService(directory);

    private final ModelSpecImportPreviewRepository previewRepository = mock(ModelSpecImportPreviewRepository.class);
    private final ModelSpecImportApplyRepository applyRepository = mock(ModelSpecImportApplyRepository.class);
    private final ModelSpecImportApplyPreflightService preflight = mock(ModelSpecImportApplyPreflightService.class);
    private final ModelSpecImportApplyPayloadCodec payloadCodec = mock(ModelSpecImportApplyPayloadCodec.class);
    private final WarehousePlanActorProvider actorProvider = mock(WarehousePlanActorProvider.class);
    private final WarehousePlanAuthorizationGuard authorizationGuard = mock(WarehousePlanAuthorizationGuard.class);
    private final ModelSpecImportCandidateTransactionWorker candidateWorker = mock(ModelSpecImportCandidateTransactionWorker.class);
    private final ModelSpecImportApplyService service = new ModelSpecImportApplyService(
        previewRepository,
        applyRepository,
        preflight,
        candidateWorker,
        actorProvider,
        authorizationGuard,
        payloadCodec,
        new ObjectMapper(),
        TENANT
    );

    @BeforeEach
    void setUp() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "identities", identities);
        when(directory.currentModelingUser("actor")).thenReturn(modelingUser("before", true));
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor("actor", "dept"));
        when(previewRepository.findPlan(TENANT, PLAN_ID)).thenReturn(Optional.of(plan()));
        when(payloadCodec.checksum(org.mockito.ArgumentMatchers.any())).thenReturn("request-hash");
    }

    @Test
    void replaysSameCanonicalRawRequestBeforeMutablePreflight() {
        List<String> canonical = List.of("model.pjm.fact", "model.pjm.summary");
        when(previewRepository.findRun(TENANT, RUN_ID)).thenReturn(Optional.of(run(freshExpiry())));
        when(previewRepository.findApplyPlan(TENANT, RUN_ID)).thenReturn(Optional.of(stored(canonical)));
        when(applyRepository.findByIdempotencyKey(TENANT, "same-key")).thenReturn(
            Optional.of(attempt(AttemptStatus.SUCCESS, canonical))
        );

        var response = service.apply(
            new ApplyRequest(
                RUN_ID,
                PREVIEW_HASH,
                List.of("model.pjm.summary", "model.pjm.fact"),
                "same-key"
            )
        );

        assertThat(response.disposition()).isEqualTo(BeginDisposition.REPLAY);
        verify(preflight, never()).prepare(
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void latestRestoresExpiredAttemptButNewApplyStillRequiresFreshPreview() {
        when(previewRepository.findRun(TENANT, RUN_ID)).thenReturn(
            Optional.of(run(Instant.now().minusSeconds(60)))
        );
        when(applyRepository.findLatest(TENANT, RUN_ID)).thenReturn(
            Optional.of(attempt(AttemptStatus.SUCCESS, List.of("model.pjm.fact")))
        );

        assertThat(service.latest(RUN_ID).status()).isEqualTo(AttemptStatus.SUCCESS);
        assertThatThrownBy(() ->
            service.apply(
                new ApplyRequest(RUN_ID, PREVIEW_HASH, List.of("model.pjm.fact"), "expired-apply-key")
            )
        )
            .isInstanceOfSatisfying(ModelSpecImportApplyException.class, exception ->
                assertThat(exception.kind()).isEqualTo(Kind.GONE)
            );
        verify(previewRepository, never()).findApplyPlan(TENANT, RUN_ID);
    }

    @Test
    void latestRecoversExpiredRunningLeaseEvenAfterPreviewExpires() {
        Attempt recovered = attempt(AttemptStatus.FAILED, List.of("model.pjm.fact"));
        when(previewRepository.findRun(TENANT, RUN_ID)).thenReturn(
            Optional.of(run(Instant.now().minusSeconds(60)))
        );
        when(applyRepository.recoverExpiredRunning(TENANT, RUN_ID, "actor")).thenReturn(
            Optional.of(recovered)
        );
        when(applyRepository.findLatest(TENANT, RUN_ID)).thenReturn(Optional.of(recovered));

        assertThat(service.latest(RUN_ID).status()).isEqualTo(AttemptStatus.FAILED);
        verify(applyRepository).recoverExpiredRunning(TENANT, RUN_ID, "actor");
    }

    @Test
    void replaysAttemptThatWinsRaceWhileMutablePreflightFails() {
        List<String> selected = List.of("model.pjm.fact");
        Attempt winner = attempt(AttemptStatus.RUNNING, selected);
        when(previewRepository.findRun(TENANT, RUN_ID)).thenReturn(Optional.of(run(freshExpiry())));
        when(previewRepository.findApplyPlan(TENANT, RUN_ID)).thenReturn(Optional.of(stored(selected)));
        when(applyRepository.findByIdempotencyKey(TENANT, "race-key")).thenReturn(
            Optional.empty(),
            Optional.of(winner)
        );
        when(
            preflight.prepare(
                org.mockito.ArgumentMatchers.eq(TENANT),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(PREVIEW_HASH),
                org.mockito.ArgumentMatchers.eq(selected),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.anyMap(),
                org.mockito.ArgumentMatchers.anyMap(),
                org.mockito.ArgumentMatchers.anyMap(),
                org.mockito.ArgumentMatchers.any()
            )
        ).thenThrow(
            new ModelSpecImportApplyException(
                "MODEL_IMPORT_PREVIEW_STALE",
                "racing mutable state",
                Kind.CONFLICT,
                null
            )
        );

        assertThat(
            service.apply(new ApplyRequest(RUN_ID, PREVIEW_HASH, selected, "race-key")).disposition()
        ).isEqualTo(BeginDisposition.RUNNING);
    }

    @Test
    void assignsSharedTechnicalNodeOnceAndBlocksSharerOnlyWhenOwnerFails() {
        Candidate owner = technicalCandidate("model.pjm.owner", "model.pjm.shared_stg");
        Candidate sharer = technicalCandidate("model.pjm.sharer", "model.pjm.shared_stg");
        ModelSpecImportApplyService.TechnicalAllocation allocation = service.technicalAllocation(
            stored(List.of(owner.dbtUniqueId(), sharer.dbtUniqueId()), List.of(owner, sharer)),
            List.of(owner.dbtUniqueId(), sharer.dbtUniqueId()),
            Map.of()
        );

        assertThat(allocation.ownedTechnicalNodeIds().get(owner.dbtUniqueId()))
            .containsExactly("model.pjm.shared_stg");
        assertThat(allocation.ownedTechnicalNodeIds()).doesNotContainKey(sharer.dbtUniqueId());
        assertThat(allocation.syntheticDependencies().get(sharer.dbtUniqueId()))
            .containsExactly(owner.dbtUniqueId());
        assertThat(
            ModelSpecImportApplyService.hasFailedDependency(
                sharer.dbtUniqueId(),
                allocation.syntheticDependencies(),
                Map.of(owner.dbtUniqueId(), ResultStatus.CREATED)
            )
        ).isFalse();
        assertThat(
            ModelSpecImportApplyService.hasFailedDependency(
                sharer.dbtUniqueId(),
                allocation.syntheticDependencies(),
                Map.of(owner.dbtUniqueId(), ResultStatus.FAILED)
            )
        ).isTrue();
    }

    @Test
    void allocatesExternalDbtTechnicalNodesEvenForDesignerRepresentableSql() {
        Candidate candidate = new Candidate(
            "model.pjm.simple",
            UUID.randomUUID(),
            1,
            1,
            0,
            null,
            "DRAFT",
            0,
            null,
            "model-checksum",
            "implementation-checksum",
            "CREATE",
            "DESIGNER_GENERATED",
            "{}",
            "{\"command\":{\"ownership\":\"DBT_MANAGED\"}}",
            "{}",
            "{}",
            "{\"canonicalDependencies\":[],\"technicalPathNodes\":[\"model.pjm.simple_stg\"]}",
            "{}"
        );

        ModelSpecImportApplyService.TechnicalAllocation allocation = service.technicalAllocation(
            stored(List.of(candidate.dbtUniqueId()), List.of(candidate)),
            List.of(candidate.dbtUniqueId()),
            Map.of()
        );

        assertThat(allocation.ownedTechnicalNodeIds().get(candidate.dbtUniqueId()))
            .containsExactly("model.pjm.simple_stg");
    }

    @Test
    void aggregatesSuccessfulPinsAcrossMultiHopRetryAncestors() {
        UUID rootAttemptId = UUID.fromString("20000000-0000-0000-0000-000000000010");
        UUID latestAttemptId = UUID.fromString("20000000-0000-0000-0000-000000000011");
        CandidateResult ownerSuccess = result("model.pjm.owner", ResultStatus.CREATED);
        Attempt root = attempt(
            rootAttemptId,
            null,
            AttemptStatus.PARTIAL,
            List.of("model.pjm.owner", "model.pjm.sharer"),
            List.of(ownerSuccess, result("model.pjm.sharer", ResultStatus.FAILED))
        );
        Attempt latest = attempt(
            latestAttemptId,
            rootAttemptId,
            AttemptStatus.FAILED,
            List.of("model.pjm.sharer"),
            List.of(result("model.pjm.sharer", ResultStatus.FAILED))
        );
        when(applyRepository.find(TENANT, rootAttemptId)).thenReturn(Optional.of(root));

        ModelSpecImportApplyService.RetryHistory history = service.retryHistory(latest);

        assertThat(history.rootSelectedClosure()).containsExactly(
            "model.pjm.owner",
            "model.pjm.sharer"
        );
        assertThat(history.successfulResults()).containsEntry("model.pjm.owner", ownerSuccess);
    }

    @Test
    void canonicalRunKeepsUnresolvedRootFailuresWhenLatestRetrySucceeds() {
        UUID rootAttemptId = UUID.fromString("20000000-0000-0000-0000-000000000020");
        UUID retryAttemptId = UUID.fromString("20000000-0000-0000-0000-000000000021");
        Attempt root = attempt(
            rootAttemptId,
            null,
            AttemptStatus.PARTIAL,
            List.of("model.pjm.ready", "model.pjm.retried", "model.pjm.unresolved"),
            List.of(
                result("model.pjm.ready", ResultStatus.CREATED),
                result("model.pjm.retried", ResultStatus.FAILED),
                result("model.pjm.unresolved", ResultStatus.BLOCKED)
            )
        );
        Attempt retry = attempt(
            retryAttemptId,
            rootAttemptId,
            AttemptStatus.SUCCESS,
            List.of("model.pjm.retried"),
            List.of(result("model.pjm.retried", ResultStatus.CREATED))
        );
        when(applyRepository.find(TENANT, rootAttemptId)).thenReturn(Optional.of(root));

        var overall = service.canonicalRun(retry);

        assertThat(overall.rootAttemptId()).isEqualTo(rootAttemptId);
        assertThat(overall.status()).isEqualTo(AttemptStatus.PARTIAL);
        assertThat(overall.summary().created()).isEqualTo(2);
        assertThat(overall.summary().blocked()).isOne();
        assertThat(overall.items())
            .extracting(CandidateResult::dbtUniqueId, CandidateResult::status)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("model.pjm.ready", ResultStatus.CREATED),
                org.assertj.core.groups.Tuple.tuple("model.pjm.retried", ResultStatus.CREATED),
                org.assertj.core.groups.Tuple.tuple("model.pjm.unresolved", ResultStatus.BLOCKED)
            );
    }

    @Test
    void runsCandidatesInTheBackgroundAfterRegisteringTheAttempt() throws Exception {
        var observedActor = new java.util.concurrent.atomic.AtomicReference<String>();
        var observedLogin = new java.util.concurrent.atomic.AtomicReference<String>();
        var background = enqueueBackground(List.of(technicalCandidate("model.pjm.fact", "model.pjm.stg_fact")));
        when(directory.currentModelingUser("actor")).thenReturn(modelingUser("after", true));
        when(candidateWorker.execute(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            observedActor.set(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current().id());
            observedLogin.set(org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getName());
            return result("model.pjm.fact", ResultStatus.CREATED);
        });

        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            pool.submit(background).get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(observedActor.get()).isEqualTo("actor");
            assertThat(observedLogin.get()).isEqualTo("after");
            assertThat(pool.submit(() ->
                com.yuzhi.dts.platform.security.modeling.ModelingIdentity.optional().isEmpty() &&
                    org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication() == null
            ).get(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
        verify(candidateWorker).execute(org.mockito.ArgumentMatchers.any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"DISABLED", "ROLE_REVOKED"})
    void rechecksAccountAndRoleAfterTheAttemptWasQueued(String change) throws Exception {
        var background = enqueueBackground(List.of(technicalCandidate("model.pjm.fact", "model.pjm.stg_fact")));
        var changed = "DISABLED".equals(change) ? modelingUser("changed", false) :
            new com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser(
                "actor", "changed", "Changed", "dept", "Department",
                List.of(com.yuzhi.dts.platform.security.AuthoritiesConstants.EMPLOYEE), true, "GENERAL");
        when(directory.currentModelingUser("actor")).thenReturn(changed);
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            pool.submit(background).get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(pool.submit(() ->
                com.yuzhi.dts.platform.security.modeling.ModelingIdentity.optional().isEmpty() &&
                    org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication() == null
            ).get(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
        verify(candidateWorker, never()).execute(org.mockito.ArgumentMatchers.any());
        verify(applyRepository).recordFailure(
            org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.eq(RUN_ID), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.argThat(item -> item.status() == ResultStatus.FAILED));
    }

    @Test
    void rechecksRevocationBetweenIndependentCandidates() throws Exception {
        var background = enqueueBackground(List.of(
            technicalCandidate("model.pjm.one", "model.pjm.stg_one"),
            technicalCandidate("model.pjm.two", "model.pjm.stg_two")));
        when(candidateWorker.execute(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            assertThat(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current().id()).isEqualTo("actor");
            when(directory.currentModelingUser("actor")).thenReturn(modelingUser("disabled", false));
            return result("model.pjm.one", ResultStatus.CREATED);
        });
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            pool.submit(background).get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
        verify(candidateWorker, org.mockito.Mockito.times(1)).execute(org.mockito.ArgumentMatchers.any());
        verify(applyRepository).recordFailure(
            org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.eq(RUN_ID), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.argThat(item -> item.dbtUniqueId().equals("model.pjm.two") && item.status() == ResultStatus.FAILED));
    }

    @Test
    void cancellationStopsCandidatesThatHaveNotStartedAndKeepsFinishedOnes() throws Exception {
        var background = enqueueBackground(List.of(
            technicalCandidate("model.pjm.one", "model.pjm.stg_one"),
            technicalCandidate("model.pjm.two", "model.pjm.stg_two")));
        when(applyRepository.cancelRequested(org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.any()))
            .thenReturn(false, true);
        when(candidateWorker.execute(org.mockito.ArgumentMatchers.any())).thenReturn(result("model.pjm.one", ResultStatus.CREATED));
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            pool.submit(background).get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
        verify(candidateWorker, org.mockito.Mockito.times(1)).execute(org.mockito.ArgumentMatchers.any());
        verify(applyRepository).recordBlocked(
            org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.eq(RUN_ID), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.argThat(item ->
                item.dbtUniqueId().equals("model.pjm.two") &&
                item.status() == ResultStatus.BLOCKED &&
                item.issues().getFirst().code().equals("MODEL_IMPORT_APPLY_CANCELLED")));
    }

    @Test
    void candidateFailureClearsIdentityBeforeThePoolRunsAnotherTask() throws Exception {
        var background = enqueueBackground(List.of(technicalCandidate("model.pjm.fact", "model.pjm.stg_fact")));
        when(candidateWorker.execute(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            assertThat(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current().id()).isEqualTo("actor");
            throw new IllegalStateException("candidate failed");
        });
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            pool.submit(background).get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(pool.submit(() ->
                com.yuzhi.dts.platform.security.modeling.ModelingIdentity.optional().isEmpty() &&
                    org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication() == null
            ).get(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
        verify(applyRepository).recordFailure(
            org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.eq(RUN_ID), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.argThat(item -> item.status() == ResultStatus.FAILED));
    }

    private Runnable enqueueBackground(List<Candidate> candidates) {
        List<String> canonical = candidates.stream().map(Candidate::dbtUniqueId).toList();
        StoredApplyPlan stored = stored(canonical, candidates);
        when(previewRepository.findRun(TENANT, RUN_ID)).thenReturn(Optional.of(run(freshExpiry())));
        when(previewRepository.findApplyPlan(TENANT, RUN_ID)).thenReturn(Optional.of(stored));
        when(applyRepository.findByIdempotencyKey(TENANT, "async-key")).thenReturn(Optional.empty());
        when(
            preflight.prepare(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyList(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyMap(),
                org.mockito.ArgumentMatchers.anyMap(),
                org.mockito.ArgumentMatchers.anyMap(),
                org.mockito.ArgumentMatchers.any()
            )
        ).thenReturn(new ModelSpecImportApplyPreflightService.PreparedApply(plan(), stored, canonical, canonical, candidates, Map.of()));
        Attempt running = attempt(AttemptStatus.RUNNING, canonical);
        when(applyRepository.begin(org.mockito.ArgumentMatchers.any())).thenReturn(
            new ModelSpecImportApplyContract.BeginResult(BeginDisposition.STARTED, running, "owner-token")
        );
        when(applyRepository.recordFailure(
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()
        )).thenAnswer(call -> call.getArgument(4));
        when(applyRepository.finalizeAttempt(
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyMap()
        )).thenReturn(attempt(AttemptStatus.SUCCESS, canonical));
        java.util.List<Runnable> queued = new java.util.ArrayList<>();
        org.springframework.test.util.ReflectionTestUtils.setField(service, "applyExecutor", (java.util.concurrent.Executor) queued::add);
        var response = identities.asCurrentUser("actor", () ->
            service.apply(new ApplyRequest(RUN_ID, PREVIEW_HASH, canonical, "async-key")));
        assertThat(response.status()).isEqualTo(AttemptStatus.RUNNING);
        assertThat(queued).hasSize(1);
        verify(candidateWorker, never()).execute(org.mockito.ArgumentMatchers.any());
        assertThat(com.yuzhi.dts.platform.security.modeling.ModelingIdentity.optional()).isEmpty();
        return queued.getFirst();
    }

    private static com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser modelingUser(
        String login, boolean enabled
    ) {
        return new com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser(
            "actor", login, login, "dept", "Department",
            List.of(com.yuzhi.dts.platform.security.AuthoritiesConstants.DEPT_DATA_OWNER), enabled, "GENERAL");
    }

    @Test
    void retryDiagnosticsUseRetryStage() {
        assertThat(ModelSpecImportApplyService.diagnosticStage(null)).isEqualTo("APPLY");
        assertThat(
            ModelSpecImportApplyService.diagnosticStage(
                attempt(AttemptStatus.FAILED, List.of("model.pjm.retry"))
            )
        ).isEqualTo("RETRY");
    }

    @Test
    void enforcesApplyCommandBoundariesBeforeRepositoryAccess() {
        assertThatThrownBy(() ->
            new ApplyRequest(RUN_ID, "not-a-checksum", List.of("model.pjm.fact"), "key")
        ).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
            new ApplyRequest(
                RUN_ID,
                PREVIEW_HASH,
                java.util.stream.IntStream
                    .rangeClosed(0, ModelSpecImportApplyContract.MAX_SELECTED_UNIQUE_IDS)
                    .mapToObj(index -> "model.pjm.n" + index)
                    .toList(),
                "key"
            )
        ).isInstanceOf(IllegalArgumentException.class);
        assertThat(
            new ApplyRequest(
                RUN_ID,
                PREVIEW_HASH,
                java.util.stream.IntStream.range(0, 1_000).mapToObj(index -> "model.pjm.n" + index).toList(),
                "key"
            ).selectedUniqueIds()
        ).hasSize(1_000);
        assertThatThrownBy(() ->
            new ApplyRequest(RUN_ID, PREVIEW_HASH, List.of("x".repeat(513)), "key")
        ).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
            new ApplyRequest(RUN_ID, PREVIEW_HASH, List.of("model.pjm.fact"), "k".repeat(257))
        ).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sanitizesUnknownCandidateFailuresAndOnlyAllowsFixedApplyMessages() {
        ModelSpecImportApplyService.SanitizedFailure unknown =
            ModelSpecImportApplyService.sanitizeCandidateFailure(
                new RuntimeException("select secret from /tmp/customer.sql")
            );
        ModelSpecImportApplyService.SanitizedFailure allowlisted =
            ModelSpecImportApplyService.sanitizeCandidateFailure(
                new ModelSpecImportApplyException(
                    "MODEL_IMPORT_IDEMPOTENCY_CONFLICT",
                    "raw database detail",
                    Kind.CONFLICT,
                    null
                )
            );

        assertThat(unknown.code()).isEqualTo("MODEL_IMPORT_CANDIDATE_FAILED");
        assertThat(unknown.message()).doesNotContain("secret", "/tmp", "select");
        assertThat(allowlisted.code()).isEqualTo("MODEL_IMPORT_IDEMPOTENCY_CONFLICT");
        assertThat(allowlisted.message()).isEqualTo(
            "Candidate request conflicts with a previously persisted apply result"
        );
        assertThat(allowlisted.message()).doesNotContain("raw database detail");
    }

    private static StoredRun run(Instant expiresAt) {
        return new StoredRun(
            RUN_ID,
            PLAN_ID,
            PREVIEW_HASH,
            "payload-checksum",
            RunStatus.PREVIEWED,
            expiresAt,
            new PreviewSummary(1, 1, 0, 1, 0, 0, 0),
            List.of()
        );
    }

    private static Instant freshExpiry() {
        return Instant.now().plusSeconds(3600);
    }

    private static StoredApplyPlan stored(List<String> topology) {
        return stored(topology, List.of());
    }

    private static StoredApplyPlan stored(List<String> topology, List<Candidate> candidates) {
        return new StoredApplyPlan(
            RUN_ID,
            PLAN_ID,
            PREVIEW_HASH,
            RunStatus.PREVIEWED,
            freshExpiry(),
            "package-checksum",
            "payload-checksum",
            "plan-checksum",
            "{}",
            "{}",
            "{}",
            new ApplyPlan(
                RUN_ID,
                PLAN_ID,
                PREVIEW_HASH,
                "package-checksum",
                "payload-checksum",
                topology,
                candidates
            )
        );
    }

    private static Candidate technicalCandidate(String uniqueId, String technicalNodeId) {
        return new Candidate(
            uniqueId,
            UUID.randomUUID(),
            1,
            1,
            0,
            null,
            "DRAFT",
            0,
            null,
            "model-checksum",
            "implementation-checksum",
            "CREATE",
            "DBT_BACKED",
            "{}",
            "{}",
            "{}",
            "{}",
            """
            {"canonicalDependencies":[],"technicalPathNodes":["%s"]}
            """.formatted(technicalNodeId),
            "{}"
        );
    }

    private static Attempt attempt(AttemptStatus status, List<String> selected) {
        return attempt(
            UUID.fromString("20000000-0000-0000-0000-000000000003"),
            null,
            status,
            selected,
            List.of()
        );
    }

    private static Attempt attempt(
        UUID attemptId,
        UUID retrySourceAttemptId,
        AttemptStatus status,
        List<String> selected,
        List<CandidateResult> results
    ) {
        return new Attempt(
            attemptId,
            RUN_ID,
            PLAN_ID,
            retrySourceAttemptId,
            TENANT,
            1,
            PREVIEW_HASH,
            selected,
            selected,
            "same-key",
            "request-hash",
            status,
            ApplySummary.EMPTY,
            "actor",
            NOW,
            status == AttemptStatus.RUNNING ? null : NOW,
            results
        );
    }

    private static CandidateResult result(String uniqueId, ResultStatus status) {
        boolean successful = status == ResultStatus.CREATED;
        return new CandidateResult(
            UUID.randomUUID(),
            0,
            uniqueId,
            "candidate-key-" + uniqueId,
            "candidate-hash-" + uniqueId,
            status,
            successful ? UUID.randomUUID() : null,
            successful ? 1 : null,
            successful ? "model-checksum" : null,
            successful ? 1 : null,
            successful ? "implementation-checksum" : null,
            successful ? 4 : 0,
            List.of(),
            NOW
        );
    }

    private static PlanSnapshot plan() {
        return new PlanSnapshot(
            PLAN_ID,
            TENANT,
            "wp_apply",
            "Apply plan",
            "Import models",
            "PJM",
            "actor",
            "dept",
            OnboardingMode.BUSINESS_FIRST,
            LifecycleStatus.DESIGNING,
            3,
            4,
            5
        );
    }
    @Test
    void queuedApplyIsKeptLeasedAndStopsRenewingWhenTheWorkerFinishes() {
        Runnable background = enqueueBackground(List.of(technicalCandidate("model.pjm.fact", "model.pjm.stg_fact")));
        when(candidateWorker.execute(org.mockito.ArgumentMatchers.any())).thenReturn(result("model.pjm.fact", ResultStatus.CREATED));
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "renewActiveLeases");
        verify(applyRepository).renewLease(org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.eq(RUN_ID),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("owner-token"));
        background.run();
        org.mockito.Mockito.clearInvocations(applyRepository);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "renewActiveLeases");
        verify(applyRepository, never()).renewLease(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void maintenanceDriftIsReportedAsRepreviewRequiredRatherThanPersistenceRetry() {
        var failure = ModelSpecImportApplyService.sanitizeCandidateFailure(new com.yuzhi.dts.platform.service.modeling.ModelSpecException(
            "MODEL_IMPORT_PREVIEW_STALE", "维护方已变化", com.yuzhi.dts.platform.service.modeling.ModelSpecException.Kind.CONFLICT));
        assertThat(failure.code()).isEqualTo("MODEL_IMPORT_PREVIEW_STALE");
        assertThat(failure.retryable()).isFalse();
        assertThat(failure.recoveryAction()).isEqualTo("REFRESH_PREVIEW");
    }

    @Test
    void aTransientHeartbeatFailureDoesNotDropAQueuedApply() {
        Runnable background = enqueueBackground(List.of(technicalCandidate("model.pjm.fact", "model.pjm.stg_fact")));
        when(candidateWorker.execute(org.mockito.ArgumentMatchers.any())).thenReturn(result("model.pjm.fact", ResultStatus.CREATED));
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("temporary test outage"))
            .doNothing().when(applyRepository).renewLease(org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.eq(RUN_ID),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("owner-token"));
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "renewActiveLeases");
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "renewActiveLeases");
        verify(applyRepository, org.mockito.Mockito.times(2)).renewLease(org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.eq(RUN_ID),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("owner-token"));
        background.run();
    }

    @Test
    void aWorkerPastTheRenewalCeilingIsLeftForLeaseRecovery() {
        Runnable background = enqueueBackground(List.of(technicalCandidate("model.pjm.fact", "model.pjm.stg_fact")));
        when(candidateWorker.execute(org.mockito.ArgumentMatchers.any())).thenReturn(result("model.pjm.fact", ResultStatus.CREATED));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "maxLeaseRenewal", java.time.Duration.ofMillis(-1));
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "renewActiveLeases");
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "renewActiveLeases");
        verify(applyRepository, never()).renewLease(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
        background.run();
    }

}
