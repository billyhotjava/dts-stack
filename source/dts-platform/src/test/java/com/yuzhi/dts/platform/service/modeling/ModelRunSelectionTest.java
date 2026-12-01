package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.Scope;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRunSelectionTest {
    private final CandidateArtifactEntry dimension = model("dimension", "select * from {{ ref('ods_dimension') }}");
    private final CandidateArtifactEntry detail = model("detail", "select * from {{ ref('dimension') }}");
    private final CandidateArtifactEntry summary = model("summary", "select * from {{ ref('summary_stage') }}",
        sql("summary_stage", "select * from {{ ref('detail') }}"));
    private final CandidateArtifactEntry other = model("other", "select * from {{ ref('ods_other') }}");
    private final Scope scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), 4, "dev", "postgres-primary", "scope",
        "deployment", "bundle", List.of(summary, dimension, detail, other), List.of());

    @Test
    void expandsTransitiveDownstreamWithoutPickingUnrelatedRootsOrTheirOds() {
        var result = ModelRunSelection.resolve(scope, List.of(dimension.modelSpecId()), true, Set.of("ods_dimension", "ods_other"));

        assertThat(result.modelIds()).containsExactly(summary.modelSpecId(), dimension.modelSpecId(), detail.modelSpecId());
        assertThat(result.references()).containsExactly("ods_dimension");
        assertThat(result.scope().scopeChecksum()).isEqualTo(scope.scopeChecksum());
        assertThat(result.scope().bundleChecksum()).isEqualTo(scope.bundleChecksum());
    }

    @Test
    void identifiesAnOmittedRootAsAnExternalReadAndRejectsForeignIds() {
        var result = ModelRunSelection.resolve(scope, List.of(summary.modelSpecId()), false, Set.of("ods_dimension", "ods_other"));
        assertThat(result.scope().entries()).containsExactly(summary);
        assertThat(result.references()).containsExactly("detail");
        assertThatThrownBy(() -> ModelRunSelection.resolve(scope, List.of(UUID.randomUUID()), true, Set.of()))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("不在此加工任务");
    }

    @Test
    void keepsLegacyWholeTaskRequestsCanonicalAndFreezesAResolvedSelection() throws Exception {
        var json = new ObjectMapper().findAndRegisterModules();
        var original = json.readTree("""
            {"bindingVersion":4,"mode":"INITIALIZE","sources":[],"outputRange":null,
            "budget":{"maxInputRows":100,"maxOutputRowsPerModel":100,"maxEstimatedCost":100,"timeoutSeconds":30,"threads":1},
            "replacementReason":null,"completeRangeReplacementConfirmed":false,"changeIntent":null}
            """);
        Request whole = json.treeToValue(original, Request.class);
        assertThat(json.readTree(json.writeValueAsString(whole))).isEqualTo(original);

        var fixed = whole.freezeModelSelection(List.of(detail.modelSpecId(), summary.modelSpecId()));
        var serialized = json.readTree(json.writeValueAsString(fixed));
        assertThat(serialized.path("selectedModelSpecIds").size()).isEqualTo(2);
        assertThat(serialized.has("includeDownstream")).isFalse();
        assertThat(json.treeToValue(serialized, Request.class)).isEqualTo(fixed);
    }

    @Test
    void attributesConsumedBatchesByTheModelSqlRatherThanTheWholeTask() {
        var plans = mock(ModelRunPlanRepository.class);
        var runPlans = mock(ModelRunPlanService.class);
        when(plans.scope("tenant", scope.planId(), scope.bindingId())).thenReturn(scope);
        when(runPlans.withInputViews("tenant", scope, null)).thenReturn(scope);
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        when(runPlans.deployedOdsInputs("tenant", scope.planId(), "bundle")).thenReturn(Map.of(
            left, new ModelRunPlanService.OdsInput("ods_dimension", "public.ods_dimension", "1"),
            right, new ModelRunPlanService.OdsInput("ods_other", "public.ods_other", "1")));
        var inputs = List.of(fact(left, 1, "ods_dimension"), fact(right, 2, "ods_other"));
        var request = new Request(4, ModelRunPlanContract.Mode.INITIALIZE, inputs.stream().map(input ->
            new ModelRunPlanContract.SourceBatch(input.sourceBindingId(), "1", input.taskId(), "batch", 1, null)).toList(),
            null, new ModelRunPlanContract.Budget(100, 100, BigDecimal.TEN, 30, 1));
        var estimates = scope.entries().stream().map(entry -> new ModelRunPlanContract.Estimate("MODEL", entry.modelSpecId(),
            BigDecimal.ONE, 1)).toList();
        var view = new ModelRunPlanContract.View(UUID.randomUUID(), scope.planId(), scope.bindingId(), 4, "dev", "postgres-primary",
            null, "scope", "deployment", "bundle", "plan", request, inputs, List.of(), estimates,
            Instant.EPOCH, Instant.EPOCH.plusSeconds(60), null);
        var evidence = new ModelRecomputeModelReads(plans, runPlans).resolve("tenant", scope.planId(), scope.bindingId(),
            Map.of(summary.modelSpecId(), view, other.modelSpecId(), view));

        assertThat(evidence.byModel().get(summary.modelSpecId()).facts()).containsExactly(inputs.getFirst());
        assertThat(evidence.byModel().get(other.modelSpecId()).facts()).containsExactly(inputs.getLast());
        assertThat(evidence.inTaskParents().get(summary.modelSpecId())).containsExactly(detail.modelSpecId());
    }

    private static ModelRunPlanContract.InputFact fact(UUID source, long task, String table) {
        return new ModelRunPlanContract.InputFact(source, "1", task, 1, "batch", 5, "public", table,
            "source", null, Instant.EPOCH);
    }

    private static CandidateArtifactEntry model(String name, String content, CandidateArtifact... support) {
        var artifacts = new java.util.ArrayList<>(List.of(support));
        artifacts.add(sql(name, content));
        return new CandidateArtifactEntry(UUID.randomUUID(), 1, "model", 1, "impl", "model.test." + name, artifacts);
    }

    private static CandidateArtifact sql(String name, String content) {
        return new CandidateArtifact("models/" + name + ".sql", ModelRunPlanSqlCompiler.sha256(content), content, "MODEL", "table");
    }
}
