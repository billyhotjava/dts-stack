package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository.PublicationEntryEvidence;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetKey;
import com.yuzhi.dts.platform.service.modeling.ModelGovernancePolicyPort.Policy;
import com.yuzhi.dts.platform.service.modeling.ModelGovernancePolicyPort.QualityGate;
import com.yuzhi.dts.platform.service.modeling.ModelGovernancePolicyPort.StandardCoverage;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandEventView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EvidenceState;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.GovernanceQualitySummaryView;
import com.yuzhi.dts.platform.service.modeling.QualityEvidencePort.QualityEvidence;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CandidateGovernanceRelaxedQualityTest {

    private static final Instant NOW = Instant.parse("2026-11-06T00:00:00Z");
    private static final UUID SOURCE_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final CandidatePublicationEvidenceRepository physical = mock(CandidatePublicationEvidenceRepository.class);
    private final ModelExecutionTargetCatalogResolver targets = mock(ModelExecutionTargetCatalogResolver.class);
    private final QualityEvidencePort quality = mock(QualityEvidencePort.class);
    private final ModelGovernancePolicyPort policy = mock(ModelGovernancePolicyPort.class);
    private final ModelReleaseCandidateRepository candidates = mock(ModelReleaseCandidateRepository.class);
    private final CandidateView candidate = mock(CandidateView.class);

    @BeforeEach
    void setUp() {
        when(candidate.id()).thenReturn(UUID.fromString("20000000-0000-0000-0000-000000000001"));
        when(candidate.tenantId()).thenReturn("server");
        when(candidate.version()).thenReturn(4);
        when(candidate.status()).thenReturn(DeliveryStatus.QUALITY_PASSED);
        EntryView entry = mock(EntryView.class);
        when(entry.modelSpecId()).thenReturn(UUID.fromString("30000000-0000-0000-0000-000000000001"));
        when(entry.revision()).thenReturn(2);
        when(entry.checksum()).thenReturn("a".repeat(64));
        when(candidate.entries()).thenReturn(List.of(entry));
        when(targets.resolve(candidate)).thenReturn(
            new ModelExecutionTargetCatalogResolver.ResolvedCatalogTarget("postgres-primary", SOURCE_ID, "postgres")
        );
        PublicationEntryEvidence observation = mock(PublicationEntryEvidence.class);
        when(observation.databaseName()).thenReturn("biadmin");
        when(observation.schemaName()).thenReturn("ods");
        when(observation.identifier()).thenReturn("test_input");
        when(physical.requireCurrent(candidate, false)).thenReturn(List.of(observation));
        when(policy.resolve()).thenReturn(Policy.available(StandardCoverage.ALL_FIELDS, QualityGate.BLOCKING, 300));
        when(candidates.findLatestQualityEvidenceSnapshot("server", candidate.id())).thenReturn(Optional.empty());
    }

    @ParameterizedTest
    @ValueSource(strings = { "MISSING", "RUNNING", "FAILED", "EXPIRED", "ERROR", "BINDING_MISMATCH", "VERSION_MISMATCH" })
    void relaxedGovernanceFailuresRemainVisibleWithoutBlockingPublication(String violation) {
        when(quality.read(any())).thenReturn(List.of(evidence(violation, assetKey())));
        withService(true, service -> {
            var summary = service.requirePublishable(candidate);
            assertThat(summary.required()).isFalse();
            assertThat(summary.passed()).isFalse();
            assertThat(summary.code()).isEqualTo("MODEL_SPEC_GOVERNANCE_QUALITY_" + violation);
            assertThat(summary.evidence()).hasSize(1);
            assertThat(service.governanceQualityRequired()).isFalse();
        });
    }

    @Test
    void explicitStrictModeKeepsTheBlockingPolicy() {
        when(quality.read(any())).thenReturn(List.of(evidence("MISSING", assetKey())));
        withService(false, service -> {
            assertThat(service.governanceQualityRequired()).isTrue();
            assertThatThrownBy(() -> service.requirePublishable(candidate))
                .isInstanceOf(ModelReleaseCandidateException.class);
        });
    }

    @Test
    void unreadableGovernancePolicyIsAdvisoryOnlyAfterPhysicalEvidenceIsVerified() {
        when(policy.resolve()).thenReturn(Policy.unavailable("PLATFORM_MODEL_GOVERNANCE_POLICY_UNREADABLE"));
        withService(true, service -> {
            var summary = service.requirePublishable(candidate);
            assertThat(summary.required()).isFalse();
            assertThat(summary.state()).isEqualTo(EvidenceState.UNAVAILABLE);
            assertThat(summary.code()).isEqualTo("MODEL_SPEC_GOVERNANCE_QUALITY_POLICY_UNAVAILABLE");
            verify(physical).requireCurrent(candidate, false);
        });
    }

    @Test
    void relaxedModeStillRequiresVerifiedPhysicalEvidenceEvenWhenPolicyIsUnavailable() {
        when(policy.resolve()).thenReturn(Policy.unavailable("PLATFORM_MODEL_GOVERNANCE_POLICY_UNREADABLE"));
        when(physical.requireCurrent(candidate, false)).thenThrow(new IllegalStateException("build missing"));
        withService(true, service -> {
            assertThat(service.evaluate(candidate).code())
                .isEqualTo("MODEL_SPEC_GOVERNANCE_QUALITY_BUILD_EVIDENCE_UNAVAILABLE");
            assertThatThrownBy(() -> service.requirePublishable(candidate))
                .isInstanceOf(ModelReleaseCandidateException.class);
        });
    }

    @Test
    void relaxedModeDoesNotWaiveBuildStateOrAnotherAssetsEvidence() {
        when(candidate.status()).thenReturn(DeliveryStatus.DRAFT);
        withService(true, service -> {
            assertThat(service.evaluate(candidate).required()).isTrue();
            assertThat(service.evaluate(candidate).code()).isEqualTo("MODEL_SPEC_GOVERNANCE_QUALITY_BUILD_REQUIRED");
        });
        when(candidate.status()).thenReturn(DeliveryStatus.QUALITY_PASSED);
        when(quality.read(any())).thenReturn(List.of(evidence("FAILED", "another-asset")));
        withService(true, service -> {
            assertThat(service.evaluate(candidate).required()).isTrue();
            assertThat(service.evaluate(candidate).code()).isEqualTo("MODEL_SPEC_GOVERNANCE_QUALITY_ASSET_MISMATCH");
            assertThatThrownBy(() -> service.requirePublishable(candidate))
                .isInstanceOf(ModelReleaseCandidateException.class);
        });
    }

    @Test
    void relaxedQualityServiceOutageIsAnUnavailableHint() {
        when(quality.read(any())).thenThrow(new IllegalStateException("quality unavailable"));
        withService(true, service -> {
            var summary = service.requirePublishable(candidate);
            assertThat(summary.required()).isFalse();
            assertThat(summary.state()).isEqualTo(EvidenceState.UNAVAILABLE);
            assertThat(summary.passed()).isFalse();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = { "MISSING", "EXPIRED" })
    void previouslyFrozenBlockingSnapshotIsReadAsAdvisoryWithoutChangingItsAudit(String violation) throws Exception {
        var rawSummary = new GovernanceQualitySummaryView(
            true, "EXPIRED".equals(violation) ? EvidenceState.STALE : EvidenceState.FAILED,
            "MODEL_SPEC_GOVERNANCE_QUALITY_" + violation, "original quality warning", 300, List.of()
        );
        CandidateQualityEvidenceSnapshot raw = CandidateQualityEvidenceSnapshot.captureLegacy(candidate, rawSummary);
        pin(raw, false);
        withService(true, service -> {
            var current = service.evaluateForRead(candidate);
            assertThat(current.required()).isFalse();
            assertThat(current.passed()).isFalse();
            assertThat(current.state()).isEqualTo(rawSummary.state());
            assertThat(current.code()).isEqualTo(rawSummary.code());
            var publishedSnapshot = service.requirePublishableSnapshot(candidate);
            assertThat(publishedSnapshot).isEqualTo(raw);
            assertThat(publishedSnapshot.governanceQualityRequired()).isTrue();
            assertThat(publishedSnapshot.combinedEvidenceChecksum()).isEqualTo(raw.combinedEvidenceChecksum());
        });
        withService(false, service -> assertThatThrownBy(() -> service.requirePublishable(candidate))
            .isInstanceOf(ModelReleaseCandidateException.class));
    }

    @Test
    void relaxedModeCannotUseATamperedFrozenSnapshot() throws Exception {
        var raw = CandidateQualityEvidenceSnapshot.captureLegacy(candidate, new GovernanceQualitySummaryView(
            true, EvidenceState.PASSED, null, null, 300, List.of()
        ));
        pin(raw, true);
        withService(true, service -> assertThatThrownBy(() -> service.requirePublishableSnapshot(candidate))
            .isInstanceOf(ModelReleaseCandidateException.class)
            .extracting(error -> ((ModelReleaseCandidateException) error).code())
            .isEqualTo("MODEL_SPEC_GOVERNANCE_QUALITY_SNAPSHOT_INVALID"));
    }

    @Test
    void relaxedModeCannotReplaceAnotherCandidatesValidSnapshotWithLiveEvidence() throws Exception {
        var entries = candidate.entries();
        CandidateView other = mock(CandidateView.class);
        when(other.id()).thenReturn(UUID.fromString("20000000-0000-0000-0000-000000000099"));
        when(other.version()).thenReturn(4);
        when(other.status()).thenReturn(DeliveryStatus.QUALITY_PASSED);
        when(other.entries()).thenReturn(entries);
        var raw = CandidateQualityEvidenceSnapshot.captureLegacy(other, new GovernanceQualitySummaryView(
            true, EvidenceState.PASSED, null, null, 300, List.of()
        ));
        pin(raw, false);
        withService(true, service -> assertThatThrownBy(() -> service.requirePublishableSnapshot(candidate))
            .isInstanceOf(ModelReleaseCandidateException.class)
            .extracting(error -> ((ModelReleaseCandidateException) error).code())
            .isEqualTo("MODEL_SPEC_GOVERNANCE_QUALITY_SNAPSHOT_INVALID"));
    }

    @Test
    void relaxedPolicyProjectionMakesCoverageOptionalAndQualityAdvisory() {
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> query(String sql, RowMapper<T> rowMapper) {
                return (List<T>) List.of(Policy.available(StandardCoverage.ALL_FIELDS, QualityGate.BLOCKING, 300));
            }
        };
        context(true).withBean(JdbcModelGovernancePolicyAdapter.class, () -> new JdbcModelGovernancePolicyAdapter(jdbc))
            .run(context -> {
                Policy projected = context.getBean(JdbcModelGovernancePolicyAdapter.class).resolve();
                assertThat(projected.available()).isTrue();
                assertThat(projected.standardCoverage()).isEqualTo(StandardCoverage.NONE);
                assertThat(projected.qualityGate()).isEqualTo(QualityGate.ADVISORY);
                assertThat(projected.qualityEvidenceMaxAgeSeconds()).isEqualTo(300);
            });
    }

    private void withService(boolean relaxed, Consumer<CandidateGovernanceQualityEvidenceService> assertions) {
        context(relaxed).withBean(CandidateGovernanceQualityEvidenceService.class, () ->
            new CandidateGovernanceQualityEvidenceService(
                physical, targets, quality, policy, Clock.fixed(NOW, ZoneOffset.UTC), candidates, mapper
            )
        ).run(context -> assertions.accept(context.getBean(CandidateGovernanceQualityEvidenceService.class)));
    }

    private ApplicationContextRunner context(boolean relaxed) {
        return new ApplicationContextRunner().withBean(GovernanceProperties.class, () -> {
            GovernanceProperties properties = new GovernanceProperties();
            properties.setRelaxed(relaxed);
            return properties;
        });
    }

    private void pin(CandidateQualityEvidenceSnapshot snapshot, boolean tampered) throws Exception {
        var response = mapper.createObjectNode();
        snapshot.appendTo(response, mapper);
        if (tampered) response.put("governanceQualityRequired", false);
        CommandEventView event = mock(CommandEventView.class);
        when(event.responseSnapshot()).thenReturn(mapper.writeValueAsString(response));
        when(candidates.findLatestQualityEvidenceSnapshot("server", candidate.id())).thenReturn(Optional.of(event));
    }

    private static String assetKey() {
        return CatalogAssetKey.dataset(SOURCE_ID, "biadmin", "ods", "test_input", "test_input");
    }

    private static QualityEvidence evidence(String violation, String asset) {
        return new QualityEvidence(
            asset, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            "FAILED", NOW.minusSeconds(60), "b".repeat(64), List.of(violation)
        );
    }
}
