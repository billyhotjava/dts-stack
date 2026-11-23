package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.Status;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.SourceBatch;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.UpstreamInput;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class ModelRecomputeInputEvidenceTest {

    private static final Instant PREVIOUS_COMMIT = Instant.parse("2026-11-23T01:00:00Z");
    private static final Instant NEW_COMMIT = PREVIOUS_COMMIT.plusSeconds(60);
    private static final String ENVIRONMENT = "dev";
    private static final String TABLE = "payments";
    private final ModelRunInputFactsClient factsClient = mock(ModelRunInputFactsClient.class);
    private final ModelRecomputeInputEvidence evidence = new ModelRecomputeInputEvidence(factsClient);

    @Test
    void newerCommittedBatchTakesPrecedenceOverUnavailableInputs() {
        var unavailable = source(7);
        var newer = source(8);
        var prior = previousPlan(List.of(unavailable, newer), List.of(previous(unavailable), previous(newer)), externalUpstreams());
        when(factsClient.latest(unavailable.sourceBindingId(), unavailable.resolvedVersion(), 7L, ENVIRONMENT))
            .thenThrow(new ModelSpecException("MODEL_RUN_INPUT_FACTS_FORBIDDEN", "private details", ModelSpecException.Kind.FORBIDDEN));
        when(factsClient.latest(newer.sourceBindingId(), newer.resolvedVersion(), 8L, ENVIRONMENT))
            .thenReturn(fact(newer, 12, "batch-12", TABLE, NEW_COMMIT));

        assertThat(evidence.compare(ENVIRONMENT, Map.of(), List.of(prior)).byPlan().get(prior.id()).status()).isEqualTo(Status.CHANGED);
    }

    @Test
    void sharesOneAuthorizedLookupForTheSameIngestionTask() {
        var first = source(7);
        var second = source(7);
        var firstPlan = previousPlan(List.of(first), List.of(previous(first)), List.of());
        var secondPlan = previousPlan(List.of(second), List.of(previous(second)), List.of());
        when(factsClient.latest(first.sourceBindingId(), first.resolvedVersion(), 7L, ENVIRONMENT)).thenReturn(previous(first));

        assertThat(evidence.compare(ENVIRONMENT, Map.of(), List.of(firstPlan, secondPlan)).byPlan())
            .hasSize(2)
            .allSatisfy((id, comparison) -> assertThat(comparison.status()).isEqualTo(Status.MATCH));
        verify(factsClient, times(1)).latest(any(), anyString(), eq(7L), eq(ENVIRONMENT));
    }

    @Test
    void retargetedTaskOrAmbiguousCommitOrderLeavesComparisonUnknown() {
        var moved = source(7);
        var reordered = source(8);
        var reusedBatchId = source(9);
        var movedPlan = previousPlan(List.of(moved), List.of(previous(moved)), List.of());
        var reorderedPlan = previousPlan(List.of(reordered), List.of(previous(reordered)), List.of());
        var reusedBatchPlan = previousPlan(List.of(reusedBatchId), List.of(previous(reusedBatchId)), List.of());
        when(factsClient.latest(moved.sourceBindingId(), moved.resolvedVersion(), 7L, ENVIRONMENT))
            .thenReturn(fact(moved, 12, "batch-12", "other_table", NEW_COMMIT));
        when(factsClient.latest(reordered.sourceBindingId(), reordered.resolvedVersion(), 8L, ENVIRONMENT))
            .thenReturn(fact(reordered, 12, "batch-12", TABLE, PREVIOUS_COMMIT));
        when(factsClient.latest(reusedBatchId.sourceBindingId(), reusedBatchId.resolvedVersion(), 9L, ENVIRONMENT))
            .thenReturn(fact(reusedBatchId, 12, reusedBatchId.batchId(), TABLE, NEW_COMMIT));

        assertThat(evidence.compare(ENVIRONMENT, Map.of(), List.of(movedPlan, reorderedPlan, reusedBatchPlan)).byPlan())
            .allSatisfy((id, comparison) -> assertThat(comparison.status()).isEqualTo(Status.UNKNOWN));
    }

    @Test
    void fixedSourceWithUnverifiedExternalUpstreamLeavesWholePlanUnknown() {
        var source = source(7);
        var prior = previousPlan(List.of(source), List.of(previous(source)), externalUpstreams());
        when(factsClient.latest(source.sourceBindingId(), source.resolvedVersion(), 7L, ENVIRONMENT)).thenReturn(previous(source));

        assertThat(evidence.compare(ENVIRONMENT, Map.of(), List.of(prior)).byPlan().get(prior.id()).status()).isEqualTo(Status.UNKNOWN);
    }

    @Test
    void absentOrUnpinnedIngestionFactsAreNotReportedAsUnchanged() {
        var source = source(7);
        var absent = previousPlan(List.of(), List.of(), List.of());
        var inconsistent = previousPlan(List.of(source), List.of(fact(source, 12, "batch-12", TABLE, NEW_COMMIT)), List.of());

        assertThat(evidence.compare(ENVIRONMENT, Map.of(), List.of(absent, inconsistent)).byPlan())
            .allSatisfy((id, comparison) -> assertThat(comparison.status()).isEqualTo(Status.UNKNOWN));
        verifyNoInteractions(factsClient);
    }

    @Test
    void modelAndTaskComparisonsShareTheSameLookupsAndLimit() {
        int limit = ModelRecomputeInputEvidence.DEFAULT_MAX_TASK_LOOKUPS;
        var sources = LongStream.rangeClosed(1, limit + 1).mapToObj(ModelRecomputeInputEvidenceTest::source).toList();
        var modelSources = sources.subList(0, limit);
        for (var source : modelSources) {
            when(factsClient.latest(source.sourceBindingId(), source.resolvedVersion(), source.ingestionTaskId(), ENVIRONMENT))
                .thenReturn(previous(source));
        }
        var fixed = new ModelRecomputeModelReads.Inputs(modelSources, modelSources.stream().map(ModelRecomputeInputEvidenceTest::previous).toList(),
            Set.of(), Set.of());
        var sameTask = source(1);
        var fallback = previousPlan(List.of(sameTask), List.of(previous(sameTask)), List.of());
        var overLimit = previousPlan(List.of(sources.getLast()), List.of(previous(sources.getLast())), List.of());
        UUID model = UUID.randomUUID();

        var comparisons = evidence.compare(ENVIRONMENT, Map.of(model, fixed), List.of(fallback, overLimit));
        assertThat(comparisons.byModel().get(model).status()).isEqualTo(Status.MATCH);
        assertThat(comparisons.byPlan().get(fallback.id()).status()).isEqualTo(Status.MATCH);
        assertThat(comparisons.byPlan().get(overLimit.id()).status()).isEqualTo(Status.UNKNOWN);
        verify(factsClient, times(limit)).latest(any(), anyString(), anyLong(), eq(ENVIRONMENT));
    }

    @Test
    void detectsMatchingAndUpdatedTableSnapshots() {
        var estimator = mock(ModelRunPlanEstimator.class);
        org.springframework.test.util.ReflectionTestUtils.setField(evidence, "estimator", estimator);
        UUID sourceId = UUID.randomUUID();
        String digest = "a".repeat(32);
        String oldBatch = "table-snapshot:v1:" + "b".repeat(32);
        String newBatch = "table-snapshot:v1:" + "c".repeat(32);
        var snapshotSource = new SourceBatch(sourceId, "source-version", 0, oldBatch, 0, null,
            ModelRunPlanContract.InputScope.TABLE_SNAPSHOT, 42L, digest);
        var oldFact = new InputFact(sourceId, "source-version", 0, 0, oldBatch, 10, "ods", TABLE,
            "data-source-1", null, PREVIOUS_COMMIT, ModelRunPlanContract.InputCoverage.UNSPECIFIED, 42L,
            ModelRunPlanContract.InputScope.TABLE_SNAPSHOT, digest);
        var prior = previousInitializePlan(List.of(snapshotSource), List.of(oldFact));

        when(estimator.inspectTableSnapshot(sourceId, "source-version", "ods." + TABLE, PREVIOUS_COMMIT)).thenReturn(oldFact);
        assertThat(evidence.compare(ENVIRONMENT, Map.of(), List.of(prior)).byPlan().get(prior.id()).status()).isEqualTo(Status.MATCH);

        var updatedFact = new InputFact(sourceId, "source-version", 0, 0, newBatch, 12, "ods", TABLE,
            "data-source-1", null, PREVIOUS_COMMIT, ModelRunPlanContract.InputCoverage.UNSPECIFIED, 42L,
            ModelRunPlanContract.InputScope.TABLE_SNAPSHOT, digest);
        when(estimator.inspectTableSnapshot(sourceId, "source-version", "ods." + TABLE, PREVIOUS_COMMIT)).thenReturn(updatedFact);
        assertThat(evidence.compare(ENVIRONMENT, Map.of(), List.of(prior)).byPlan().get(prior.id()).status()).isEqualTo(Status.CHANGED);
        verifyNoInteractions(factsClient);
    }

    private static View previousInitializePlan(List<SourceBatch> sources, List<InputFact> facts) {
        var budget = new ModelRunPlanContract.Budget(100, 100, BigDecimal.TEN, 30, 1);
        var request = new ModelRunPlanContract.Request(1, ModelRunPlanContract.Mode.INITIALIZE, sources, null, budget);
        return new View(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, ENVIRONMENT, "target", null, "scope", "deployment",
            "bundle", "checksum", request, facts, List.of(), List.of(), PREVIOUS_COMMIT, NEW_COMMIT, UUID.randomUUID());
    }

    private static SourceBatch source(long taskId) {
        return new SourceBatch(UUID.randomUUID(), "source-version", taskId, "batch-11", 11, null);
    }

    private static InputFact previous(SourceBatch source) {
        return fact(source, source.executionId(), source.batchId(), TABLE, PREVIOUS_COMMIT);
    }

    private static InputFact fact(SourceBatch source, long executionId, String batchId, String table, Instant committedAt) {
        return new InputFact(source.sourceBindingId(), source.resolvedVersion(), source.ingestionTaskId(), executionId, batchId,
            10, "ods", table, "data-source-1", "physical-version-1", committedAt, ModelRunPlanContract.InputCoverage.RANGE, 42L);
    }

    private static List<UpstreamInput> externalUpstreams() {
        return List.of(new UpstreamInput(null, UUID.randomUUID(), "checksum", "warehouse", "dwd", "payment_base", 10, PREVIOUS_COMMIT));
    }

    private static View previousPlan(List<SourceBatch> sources, List<InputFact> facts, List<UpstreamInput> upstreams) {
        var budget = new ModelRunPlanContract.Budget(100, 100, BigDecimal.TEN, 30, 1);
        var request = new ModelRunPlanContract.Request(1, ModelRunPlanContract.Mode.INCREMENTAL, sources, null, budget);
        return new View(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, ENVIRONMENT, "target", null, "scope", "deployment",
            "bundle", "checksum", request, facts, upstreams, List.of(), PREVIOUS_COMMIT, NEW_COMMIT, UUID.randomUUID());
    }
}
