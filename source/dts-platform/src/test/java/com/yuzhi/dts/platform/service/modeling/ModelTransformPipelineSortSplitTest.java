package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelTransformPipelineSortSplitTest {

    private static Map<String, Object> sourceNode() {
        return Map.of(
            "id", "src",
            "kind", "SOURCE",
            "inputs", List.of(),
            "config", Map.of(
                "inputIndex", 0,
                "fields", List.of(
                    Map.of("name", "id", "sourceField", "id", "dataType", "bigint"),
                    Map.of("name", "full_tag", "sourceField", "full_tag", "dataType", "text"),
                    Map.of("name", "amount", "sourceField", "amount", "dataType", "numeric")
                )
            )
        );
    }

    @Test
    void inspectsSortNodeWithOrderByAndLimit() {
        var sort = Map.of(
            "id", "sorted",
            "kind", "SORT",
            "inputs", List.of("src"),
            "config", Map.of(
                "orderBy", List.of(Map.of("field", "amount", "direction", "DESC", "nulls", "LAST")),
                "limit", 50
            )
        );
        var target = Map.of(
            "id", "out",
            "kind", "TARGET",
            "inputs", List.of("sorted"),
            "config", Map.of("fields", List.of("id", "amount"))
        );
        var pipeline = Map.of("version", 1, "output", "out", "nodes", List.of(sourceNode(), sort, target));
        var inspection = ModelTransformPipeline.inspectStep(pipeline, 1, "sorted");
        assertThat(inspection.nodes()).extracting(ModelTransformPipeline.StepSchema::kind).containsExactly("SOURCE", "SORT");
        assertThat(inspection.nodes().getLast().fields()).extracting(ModelTransformPipeline.DeclaredField::name)
            .containsExactly("id", "full_tag", "amount");
    }

    @Test
    void inspectsColumnSplitAndBranchSplitPreservingSingleTarget() {
        var colSplit = Map.of(
            "id", "split_cols",
            "kind", "SPLIT",
            "inputs", List.of("src"),
            "config", Map.of(
                "mode", "COLUMN_SPLIT",
                "sourceField", "full_tag",
                "delimiter", "-",
                "targets", List.of("tag_prefix", "tag_suffix"),
                "keepSource", true
            )
        );
        var branchSplit = Map.of(
            "id", "split_branch",
            "kind", "SPLIT",
            "inputs", List.of("split_cols"),
            "config", Map.of(
                "mode", "BRANCH_SPLIT",
                "selectedBranch", "high_value",
                "branches", List.of(
                    Map.of(
                        "key", "high_value",
                        "filters", List.of(Map.of("field", "amount", "operator", "GTE", "valueType", "NUMBER", "value", "100"))
                    )
                )
            )
        );
        var target = Map.of(
            "id", "out",
            "kind", "TARGET",
            "inputs", List.of("split_branch"),
            "config", Map.of("fields", List.of("id", "tag_prefix", "tag_suffix", "amount"))
        );
        var pipeline = Map.of("version", 1, "output", "out", "nodes", List.of(sourceNode(), colSplit, branchSplit, target));
        var inspection = ModelTransformPipeline.inspectStep(pipeline, 1, "split_branch");
        assertThat(inspection.nodes()).extracting(ModelTransformPipeline.StepSchema::kind)
            .containsExactly("SOURCE", "SPLIT", "SPLIT");
        assertThat(inspection.nodes().getLast().fields()).extracting(ModelTransformPipeline.DeclaredField::name)
            .contains("id", "full_tag", "amount", "tag_prefix", "tag_suffix");
    }
}
