package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.repository.modeling.*;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository.PublicationEntryEvidence;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository.PublishedModelBinding;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.StoredModelSpec;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.event.PlatformEventOutboxService;
import com.yuzhi.dts.platform.service.event.dto.PlatformEventRequest;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.ExpectedRelationType;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

class CandidatePublicationCommitServiceTest {
    private static final String TENANT = "tenant-a", ACTOR = "release-operator";
    private static final UUID PLAN_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID CANDIDATE_ID = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final UUID MODEL_ID = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final UUID RELEASE_ID = UUID.fromString("40000000-0000-0000-0000-000000000001");
    private static final Instant NOW = Instant.parse("2026-07-28T12:00:00Z");
    private final CandidatePublicationEvidenceRepository evidence = mock(CandidatePublicationEvidenceRepository.class);
    private final ModelSpecRepository modelSpecs = mock(ModelSpecRepository.class);
    private final ModelLifecycleRepository lifecycle = mock(ModelLifecycleRepository.class);
    private final ModelSpecSnapshotCodec codec = mock(ModelSpecSnapshotCodec.class);
    private final ModelLifecyclePublicationService lifecyclePublication = mock(ModelLifecyclePublicationService.class);
    private final CandidatePublicationRepository publications = mock(CandidatePublicationRepository.class);
    private final PlatformEventOutboxService outbox = mock(PlatformEventOutboxService.class);
    private final ModelReleaseCandidateService commands = mock(ModelReleaseCandidateService.class);
    private final ModelPublicationAssetRegistrationService registration = mock(ModelPublicationAssetRegistrationService.class);
    private final AuditService audit = mock(AuditService.class);
    private final ModelingExecutionAuthorization authorization = mock(ModelingExecutionAuthorization.class);
    private final com.yuzhi.dts.platform.security.modeling.ModelingIdentityService.Scope identity =
        mock(com.yuzhi.dts.platform.security.modeling.ModelingIdentityService.Scope.class);
    private CandidatePublicationCommitService service;

    @BeforeEach void setUp() {
        service = new CandidatePublicationCommitService(evidence, modelSpecs, lifecycle, codec, lifecyclePublication,
            publications, outbox, commands, registration, audit, Clock.fixed(NOW, ZoneOffset.UTC));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "executionAuthorization", authorization);
        when(authorization.actor(TENANT, ACTOR, List.of(MODEL_ID))).thenReturn(identity);
    }

    @Test void commitsPinnedFactsAndDurableRegistrationBeforeTheFinalTransition() {
        CandidateView candidate = candidate(DeliveryStatus.PUBLISHING, 10, audit(false));
        var prepared = prepare(candidate, false);
        CommandResult result = service.commit(TENANT, ACTOR, candidate, "publish-key", "approved");
        assertThat(result.candidate().status()).isEqualTo(DeliveryStatus.PUBLISHED);
        var order = inOrder(evidence, lifecyclePublication, publications, registration, outbox, commands, audit);
        order.verify(evidence).requireCurrent(candidate, true);
        order.verify(lifecyclePublication).publishPinned(eq(TENANT), eq(ACTOR), eq(prepared.model()),
            eq(prepared.implementation()), any(), eq(NOW));
        order.verify(publications).recordPublication(candidate, prepared.observation(), prepared.model(), prepared.release(), NOW);
        order.verify(registration).enqueue(eq(candidate), eq(ACTOR), anyList(), eq(NOW));
        order.verify(outbox).publishInternal(any());
        order.verify(commands).transitionWithinAuditedCommit(eq(TENANT), eq(ACTOR), eq(CANDIDATE_ID), any());
        order.verify(audit).auditActionStrict(eq("MODEL_RELEASE_CANDIDATE_PUBLISH"), eq(AuditStage.SUCCESS), anyString(), any());
        verify(modelSpecs, never()).findCurrent(anyString(), any());
        verify(lifecycle, never()).findImplementation(anyString(), any());
        verify(publications, never()).registerModel(any(), any(), any(), any(), any(), anyString(), any());
        verify(publications, never()).rebuildManualBinding(any(), any(), anyString(), any());
        ArgumentCaptor<PlatformEventRequest> event = ArgumentCaptor.forClass(PlatformEventRequest.class);
        verify(outbox).publishInternal(event.capture());
        assertThat(event.getValue().payload()).containsEntry("entryCount", 1).containsEntry("assetRegistrationState", "PENDING");
        ArgumentCaptor<TransitionCommand> command = ArgumentCaptor.forClass(TransitionCommand.class);
        verify(commands).transitionWithinAuditedCommit(eq(TENANT), eq(ACTOR), eq(CANDIDATE_ID), command.capture());
        assertThat(command.getValue().expectedVersion()).isEqualTo(10);
        assertThat(command.getValue().targetStatus()).isEqualTo(DeliveryStatus.PUBLISHED);
        verify(identity).close();
    }

    @Test void cannotReturnSuccessWithoutTheDurableHandoff() {
        CandidateView candidate = candidate(DeliveryStatus.PUBLISHING, 10, audit(false));
        prepare(candidate, false);
        doThrow(new IllegalStateException("queue unavailable")).when(registration).enqueue(any(), anyString(), anyList(), any());
        assertThatThrownBy(() -> service.commit(TENANT, ACTOR, candidate, "key", "approved"))
            .hasMessage("queue unavailable");
        verifyNoInteractions(outbox, audit);
        verify(commands, never()).transitionWithinAuditedCommit(anyString(), anyString(), any(), any());
        verify(identity).close();
    }

    @Test void fixedHistoryChecksumMismatchCannotPublishOrRegister() {
        CandidateView candidate = candidate(DeliveryStatus.PUBLISHING, 10, audit(false));
        prepare(candidate, false);
        when(codec.matchesStoredContentChecksum(anyString(), any(), anyString())).thenReturn(false);
        assertThatThrownBy(() -> service.commit(TENANT, ACTOR, candidate, "key", "approved"))
            .isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(lifecyclePublication, publications, registration, outbox, audit);
        verify(identity).close();
    }

    @Test void strictAuditFailurePropagatesToTheTransactionBoundary() {
        CandidateView candidate = candidate(DeliveryStatus.PUBLISHING, 10, audit(false));
        prepare(candidate, false);
        doThrow(new IllegalStateException("audit unavailable")).when(audit).auditActionStrict(anyString(), any(), anyString(), any());
        assertThatThrownBy(() -> service.commit(TENANT, ACTOR, candidate, "key", "approved"))
            .hasMessage("audit unavailable");
        verify(identity).close();
    }

    @Test void partialRetryKeepsItsDedicatedActionAndExactSnapshot() {
        CandidateView candidate = candidate(DeliveryStatus.PARTIAL, 10, audit(true));
        prepare(candidate, false);
        service.commit(TENANT, ACTOR, candidate, "retry-key", "retry");
        verify(audit).auditActionStrict(eq("MODEL_RELEASE_CANDIDATE_PUBLICATION_RETRY"), eq(AuditStage.SUCCESS), anyString(), any());
        verify(registration).enqueue(eq(candidate), eq(ACTOR), anyList(), eq(NOW));
        verify(identity).close();
    }

    @Test void replayedTransitionDoesNotDuplicateStrictAudit() {
        CandidateView candidate = candidate(DeliveryStatus.PUBLISHING, 10, audit(false));
        prepare(candidate, true);
        assertThat(service.commit(TENANT, ACTOR, candidate, "key", "approved").replayed()).isTrue();
        verifyNoInteractions(audit);
        verify(identity).close();
    }

    private Prepared prepare(CandidateView candidate, boolean replayed) {
        var observed = observation();
        var stored = mock(StoredModelSpec.class);
        var model = mock(ModelSpecView.class);
        var implementation = mock(ImplementationView.class);
        var release = mock(LifecycleEventView.class);
        when(evidence.requireCurrent(candidate, true)).thenReturn(List.of(observed));
        when(modelSpecs.findRevision(TENANT, MODEL_ID, 2)).thenReturn(Optional.of(stored));
        when(stored.currentSnapshot()).thenReturn("{}");
        when(codec.readView("{}")).thenReturn(model);
        when(codec.matchesStoredContentChecksum("{}", model, observed.modelChecksum())).thenReturn(true);
        when(model.id()).thenReturn(MODEL_ID);
        when(model.planId()).thenReturn(PLAN_ID);
        when(model.status()).thenReturn(ModelStatus.DRAFT);
        when(model.revision()).thenReturn(2);
        when(model.checksum()).thenReturn(observed.modelChecksum());
        when(model.implementationMode()).thenReturn(ImplementationMode.DBT_MANAGED);
        when(model.dependsOn()).thenReturn(List.of());
        when(lifecycle.findCandidateImplementation(TENANT, CANDIDATE_ID, observed.entryId())).thenReturn(Optional.of(implementation));
        when(implementation.modelSpecId()).thenReturn(MODEL_ID);
        when(implementation.planId()).thenReturn(PLAN_ID);
        when(implementation.revision()).thenReturn(2);
        when(implementation.modelChecksum()).thenReturn(observed.modelChecksum());
        when(implementation.ownership()).thenReturn(ImplementationMode.DBT_MANAGED);
        when(implementation.implementationRevision()).thenReturn(3);
        when(implementation.implementationChecksum()).thenReturn(observed.implementationChecksum());
        when(implementation.dbtUniqueId()).thenReturn(observed.dbtUniqueId());
        when(implementation.status()).thenReturn("ACTIVE");
        when(lifecyclePublication.publishPinned(eq(TENANT), eq(ACTOR), eq(model), eq(implementation), any(), eq(NOW)))
            .thenReturn(new ModelLifecyclePublicationService.Publication(model, release));
        when(publications.recordPublication(candidate, observed, model, release, NOW)).thenReturn(
            new PublishedModelBinding(MODEL_ID, RELEASE_ID, 2, observed.dbtUniqueId(), observed.targetIdentifier(),
                observed.artifactChecksum(), observed.dependencySnapshotChecksum(), null));
        when(commands.transitionWithinAuditedCommit(eq(TENANT), eq(ACTOR), eq(CANDIDATE_ID), any()))
            .thenReturn(new CommandResult(candidate(DeliveryStatus.PUBLISHED, 11, audit(true)), replayed, List.of()));
        return new Prepared(observed, model, implementation, release);
    }

    private record Prepared(PublicationEntryEvidence observation, ModelSpecView model,
        ImplementationView implementation, LifecycleEventView release) {}

    private static CandidateView candidate(DeliveryStatus status, int version, DeliveryAuditView audit) {
        return new CandidateView(
            CANDIDATE_ID,
            TENANT,
            PLAN_ID,
            "prod",
            status,
            version,
            "candidate-key",
            "a".repeat(64),
            audit,
            ACTOR,
            NOW,
            List.of(
                new EntryView(
                    UUID.fromString("60000000-0000-0000-0000-000000000001"),
                    TENANT,
                    CANDIDATE_ID,
                    PLAN_ID,
                    MODEL_ID,
                    2,
                    "b".repeat(64),
                    UUID.fromString("50000000-0000-0000-0000-000000000001"),
                    ImplementationMode.DBT_MANAGED,
                    status,
                    0,
                    "release"
                )
            ),
            ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH,
            "postgres:warehouse/prod",
            "postgres",
            "warehouse",
            "prod"
        );
    }

    private static DeliveryAuditView audit(boolean published) {
        return new DeliveryAuditView(
            "creator",
            NOW.minusSeconds(180),
            "submitter",
            NOW.minusSeconds(120),
            "reviewer",
            NOW.minusSeconds(60),
            published ? ACTOR : null,
            published ? NOW : null
        );
    }

    private static PublicationEntryEvidence observation() {
        return new PublicationEntryEvidence(
            UUID.fromString("60000000-0000-0000-0000-000000000001"),
            MODEL_ID,
            2,
            "b".repeat(64),
            3,
            "c".repeat(64),
            "model.finance.fct_payment",
            "fct_payment",
            "d".repeat(64),
            "e".repeat(64),
            UUID.fromString("70000000-0000-0000-0000-000000000001"),
            UUID.fromString("80000000-0000-0000-0000-000000000001"),
            UUID.fromString("90000000-0000-0000-0000-000000000001"),
            "postgres",
            "warehouse",
            "finance",
            "fct_payment",
            ExpectedRelationType.TABLE,
            "f".repeat(64),
            NOW.minusSeconds(240)
        );
    }
}
