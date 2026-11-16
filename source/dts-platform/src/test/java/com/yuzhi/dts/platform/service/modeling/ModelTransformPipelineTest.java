package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelTransformPipelineTest {
    private static Map<String, Object> source(String id, int index) {
        return Map.of("id", id, "kind", "SOURCE", "inputs", List.of(),
            "config", Map.of("inputIndex", index,
                "fields", List.of(Map.of("name", "amount", "sourceField", "raw_amount", "dataType", "numeric"))));
    }

    private static Map<String, Object> root(Object... nodes) {
        return Map.of("version", 1, "output", "unfinished_target", "nodes", List.of(nodes));
    }

    private static Map<String, Object> unfinishedTarget() {
        return Map.of("id", "unfinished_target", "kind", "TARGET", "inputs", List.of("missing"), "config", Map.of());
    }

    @Test
    void checksOnlyTheSelectedAncestorsWhileUnrelatedDraftsAndOutputAreIncomplete() {
        var filter = Map.of("id", "filtered", "kind", "FILTER", "inputs", List.of("source"),
            "config", Map.of("filters", List.of(Map.of("field", "amount", "operator", "GT", "valueType", "NUMBER", "value", "0"))));
        var unfinished = Map.of("id", "unfinished_join", "kind", "JOIN", "inputs", List.of(""), "config", Map.of());
        var pipeline = root(source("source", 0), filter, unfinished, unfinishedTarget());
        var result = ModelTransformPipeline.inspectStep(pipeline, 2, "filtered");
        assertThat(result.output()).isEqualTo("filtered");
        assertThat(result.nodes()).extracting(ModelTransformPipeline.StepSchema::id).containsExactly("source", "filtered");
        assertThat(result.nodes().getLast().fields()).containsExactly(new ModelTransformPipeline.DeclaredField("amount", "numeric"));
        assertThatThrownBy(() -> ModelTransformPipeline.inspect(pipeline, 2, List.of()))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class);
    }

    @Test
    void stillRejectsInvalidConfigurationInANecessaryAncestor() {
        var incomplete = Map.of("id", "mapped", "kind", "MAP", "inputs", List.of("source"),
            "config", Map.of("fields", List.of()));
        assertThatThrownBy(() -> ModelTransformPipeline.inspectStep(root(source("source", 0), incomplete), 1, "mapped"))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class);
    }

    @Test
    void detectsCyclesAndMissingNodesInTheSelectedScope() {
        var a = Map.of("id", "a", "kind", "FILTER", "inputs", List.of("b"), "config", Map.of());
        var b = Map.of("id", "b", "kind", "FILTER", "inputs", List.of("a"), "config", Map.of());
        assertThatThrownBy(() -> ModelTransformPipeline.inspectStep(root(a, b), 1, "a")).hasMessageContaining("CYCLE");
        assertThatThrownBy(() -> ModelTransformPipeline.inspectStep(root(source("source", 0)), 1, "missing"))
            .hasMessageContaining("STEP_REFERENCE");
    }

    @Test
    void validatesReferencedInputIndicesWithoutRequiringUnrelatedInputs() {
        var pipeline = root(source("source", 1), unfinishedTarget());
        assertThat(ModelTransformPipeline.inspectStep(pipeline, 2, "source").nodes()).hasSize(1);
        assertThatThrownBy(() -> ModelTransformPipeline.inspectStep(pipeline, 1, "source")).hasMessageContaining("INPUT_UNKNOWN");
    }

    @Test
    void malformedSelectedConfigurationProducesAContractErrorInsteadOfANullPointer() {
        var config = new HashMap<String, Object>();
        config.put("inputIndex", 0);
        config.put("fields", null);
        var malformed = Map.of("id", "source", "kind", "SOURCE", "inputs", List.of(), "config", config);
        assertThatThrownBy(() -> ModelTransformPipeline.inspectStep(root(malformed), 1, "source"))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class);
    }
}
