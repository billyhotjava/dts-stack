package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.InputMode;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.PhysicalAssetInput;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldRole;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ModelPipelineSourcePolicyTest {
    private final ModelFieldSourcePreviewService previews = mock(ModelFieldSourcePreviewService.class);
    private final ModelPipelineSourcePolicy policy = new ModelPipelineSourcePolicy(previews);
    private final UUID binding = UUID.randomUUID();
    private final PhysicalAssetInput input = new PhysicalAssetInput(binding, "v1");

    @Test
    void repeatedSourceAliasesReadTheSamePinnedMetadataOnce() {
        when(previews.preview(anyString(), any())).thenReturn(preview(true, "SECRET"));
        policy.validate("tenant", owner("SECRET"), List.of(input, input), pipeline());
        verify(previews).preview(anyString(), any());
    }

    @Test
    void anotherSourceVersionMustBeCheckedIndependently() {
        var changed = new PhysicalAssetInput(binding, "v2");
        when(previews.preview(anyString(), any())).thenReturn(preview(true, "SECRET"), preview(false, "SECRET"));
        assertThatThrownBy(() -> policy.validate("tenant", owner("SECRET"), List.of(input, changed), pipeline()))
            .isInstanceOf(ModelSpecException.class).extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPLEMENTATION_PIPELINE_SOURCE_UNAVAILABLE");
        var requests = ArgumentCaptor.forClass(ModelFieldSourcePreviewService.Request.class);
        verify(previews, times(2)).preview(anyString(), requests.capture());
        assertThat(requests.getAllValues()).extracting(ModelFieldSourcePreviewService.Request::resolvedVersion)
            .containsExactly("v1", "v2");
    }

    @Test
    void aNewOperationDoesNotReuseAnEarlierPermissionDecision() {
        when(previews.preview(anyString(), any())).thenReturn(preview(true, "SECRET"));
        policy.validate("tenant", owner("SECRET"), List.of(input, input), pipeline());
        var denied = new ModelSpecException("MODEL_FIELD_SOURCE_FORBIDDEN", "来源权限已撤回", ModelSpecException.Kind.FORBIDDEN);
        when(previews.preview(anyString(), any())).thenThrow(denied);
        assertThatThrownBy(() -> policy.validate("tenant", owner("SECRET"), List.of(input, input), pipeline())).isSameAs(denied);
        verify(previews, times(2)).preview(anyString(), any());
    }

    @Test
    void sourceClassificationStillAppliesToEveryAliasAndTheOutput() {
        when(previews.preview(anyString(), any())).thenReturn(preview(true, "SECRET"));
        assertThatThrownBy(() -> policy.validate("tenant", owner("PUBLIC"), List.of(input, input), pipeline()))
            .isInstanceOf(ModelSpecException.class).extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPLEMENTATION_PIPELINE_OUTPUT_CLASSIFICATION_CONFLICT");
        verify(previews).preview(anyString(), any());
    }

    @Test
    void unknownSourceClassificationDoesNotBecomeAPublicDefault() {
        when(previews.preview(anyString(), any())).thenReturn(preview(true, null));
        assertThatThrownBy(() -> policy.validate("tenant", owner("SECRET"), List.of(input, input), pipeline()))
            .isInstanceOf(ModelSpecException.class).extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPLEMENTATION_PIPELINE_SOURCE_CLASSIFICATION_REQUIRED");
    }

    @Test
    void orchestrationPipelinePassesSourcePolicyAndExecutionPlannerWhenAuthorized() {
        when(previews.preview(anyString(), any())).thenReturn(preview(true, "SECRET"));
        Map<String, Object> orchestration = Map.of(
            "version", 1,
            "outputs", List.of("target_a", "target_b"),
            "nodes", List.of(
                source("src", 0),
                Map.of(
                    "id", "py_enrich",
                    "kind", "SCRIPT",
                    "inputs", List.of("src"),
                    "config", Map.of(
                        "scriptId", UUID.randomUUID().toString(),
                        "versionNo", 1,
                        "scriptType", "PYTHON",
                        "timeoutSeconds", 30
                    )
                ),
                Map.of(
                    "id", "target_a",
                    "kind", "TARGET",
                    "inputs", List.of("py_enrich"),
                    "config", Map.of("targetSchema", "dwd", "targetTable", "dwd_a", "fields", List.of("id"))
                ),
                Map.of(
                    "id", "target_b",
                    "kind", "TARGET",
                    "inputs", List.of("src"),
                    "config", Map.of("targetSchema", "dwd", "targetTable", "dwd_b", "fields", List.of("id"))
                )
            )
        );
        var spec = owner("SECRET");
        policy.validate("tenant", spec, List.of(input), orchestration);
        var command = new ModelLifecycleContract.SaveImplementationCommand(
            InputMode.PHYSICAL_ASSET,
            List.of(input),
            List.of(),
            Map.of(
                "pipeline", orchestration,
                "targetPhysicalName", "dwd_a",
                "loadStrategy", "FULL"
            ),
            ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,
            "table",
            "save-orchestration"
        );
        var result = ModelImplementationExecutionPlanner.plan(spec, command, "model.dts.dwd_a");
        assertThat(result.valid()).isTrue();
    }

    @Test
    void orchestrationPipelineStillRejectsSourceClassificationConflict() {
        when(previews.preview(anyString(), any())).thenReturn(preview(true, "SECRET"));
        Map<String, Object> orchestration = Map.of(
            "version", 1,
            "outputs", List.of("target_a", "target_b"),
            "nodes", List.of(
                source("src", 0),
                Map.of("id", "target_a", "kind", "TARGET", "inputs", List.of("src"),
                    "config", Map.of("targetSchema", "dwd", "targetTable", "dwd_a", "fields", List.of("id"))),
                Map.of("id", "target_b", "kind", "TARGET", "inputs", List.of("src"),
                    "config", Map.of("targetSchema", "dwd", "targetTable", "dwd_b", "fields", List.of("id")))
            )
        );
        assertThatThrownBy(() -> policy.validate("tenant", owner("PUBLIC"), List.of(input), orchestration))
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPLEMENTATION_PIPELINE_OUTPUT_CLASSIFICATION_CONFLICT");
    }

    @Test
    void sourceFreeOrchestrationPassesSourcePolicyAndExecutionPlanner() {
        Map<String, Object> orchestration = Map.of(
            "version", 1,
            "output", "target",
            "nodes", List.of(
                Map.of(
                    "id", "ingest_orders",
                    "kind", "BULK_LOAD",
                    "inputs", List.of(),
                    "config", Map.of(
                        "ingestionTaskId", "17",
                        "targetSchema", "ods",
                        "targetTable", "ods_orders",
                        "loadMode", "INCREMENTAL"
                    )
                ),
                Map.of(
                    "id", "query_1",
                    "kind", "QUERY",
                    "inputs", List.of("ingest_orders"),
                    "config", Map.of(
                        "sql", "SELECT id FROM ods.ods_orders",
                        "fields", List.of(Map.of("name", "id", "dataType", "STRING"))
                    )
                ),
                Map.of(
                    "id", "target",
                    "kind", "TARGET",
                    "inputs", List.of("query_1"),
                    "config", Map.of("fields", List.of("id"))
                )
            )
        );
        var spec = owner("INTERNAL");
        var generatedInput = new ModelLifecycleContract.GeneratedInput(
            ModelImplementationInputPolicy.PIPELINE_ORCHESTRATION_GENERATOR,
            Map.of()
        );
        policy.validate("tenant", spec, List.of(generatedInput), orchestration);

        var command = new ModelLifecycleContract.SaveImplementationCommand(
            InputMode.GENERATED,
            List.of(generatedInput),
            List.of(),
            Map.of(
                "pipeline", orchestration,
                "targetPhysicalName", "dwd_orders_orch",
                "loadStrategy", "FULL"
            ),
            ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,
            "table",
            "save-source-free-orchestration"
        );
        var plan = ModelImplementationExecutionPlanner.plan(spec, command, "model.dts.dwd_orders_orch");
        assertThat(plan.valid()).isTrue();
    }

    @Test
    void sortPropagatesInputAndEnforcesOrderByClassification() {
        when(previews.preview(anyString(), any())).thenReturn(multiFieldPreview("PUBLIC", "SECRET"));
        Map<String, Object> sorted = Map.of(
            "version", 1,
            "output", "target",
            "nodes", List.of(
                multiFieldSource("src"),
                Map.of(
                    "id", "sorted",
                    "kind", "SORT",
                    "inputs", List.of("src"),
                    "config", Map.of("orderBy", List.of(Map.of("field", "secret_col", "direction", "DESC", "nulls", "LAST")), "limit", 10)
                ),
                Map.of("id", "target", "kind", "TARGET", "inputs", List.of("sorted"), "config", Map.of("fields", List.of("id")))
            )
        );

        policy.validate("tenant", owner("SECRET"), List.of(input), sorted);
        assertThatThrownBy(() -> policy.validate("tenant", owner("PUBLIC"), List.of(input), sorted))
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPLEMENTATION_PIPELINE_OUTPUT_CLASSIFICATION_CONFLICT");

        when(previews.preview(anyString(), any())).thenReturn(multiFieldPreview("PUBLIC", null));
        assertThatThrownBy(() -> policy.validate("tenant", owner("SECRET"), List.of(input), sorted))
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPLEMENTATION_PIPELINE_SOURCE_CLASSIFICATION_REQUIRED");
    }

    @Test
    void columnSplitHandlesKeepSourceAndPropagatesSourceFieldClassificationWithoutMaskingNull() {
        when(previews.preview(anyString(), any())).thenReturn(multiFieldPreview("PUBLIC", "SECRET"));
        Map<String, Object> keepFalse = Map.of(
            "version", 1,
            "output", "target",
            "nodes", List.of(
                multiFieldSource("src"),
                Map.of(
                    "id", "split_node",
                    "kind", "SPLIT",
                    "inputs", List.of("src"),
                    "config", Map.of(
                        "mode", "COLUMN_SPLIT",
                        "sourceField", "secret_col",
                        "delimiter", "-",
                        "targets", List.of("part_a", "part_b"),
                        "keepSource", false
                    )
                ),
                Map.of("id", "target", "kind", "TARGET", "inputs", List.of("split_node"), "config", Map.of("fields", List.of("part_a")))
            )
        );

        policy.validate("tenant", ownerNamed("part_a", "SECRET"), List.of(input), keepFalse);
        assertThatThrownBy(() -> policy.validate("tenant", ownerNamed("part_a", "PUBLIC"), List.of(input), keepFalse))
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPLEMENTATION_PIPELINE_OUTPUT_CLASSIFICATION_CONFLICT");

        when(previews.preview(anyString(), any())).thenReturn(multiFieldPreview("PUBLIC", null));
        assertThatThrownBy(() -> policy.validate("tenant", ownerNamed("part_a", "SECRET"), List.of(input), keepFalse))
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPLEMENTATION_PIPELINE_SOURCE_CLASSIFICATION_REQUIRED");

        when(previews.preview(anyString(), any())).thenReturn(multiFieldPreview("PUBLIC", "SECRET"));
        Map<String, Object> keepTrue = Map.of(
            "version", 1,
            "output", "target",
            "nodes", List.of(
                multiFieldSource("src"),
                Map.of(
                    "id", "split_node",
                    "kind", "SPLIT",
                    "inputs", List.of("src"),
                    "config", Map.of(
                        "sourceField", "secret_col",
                        "delimiter", "-",
                        "targets", List.of("part_a"),
                        "keepSource", true
                    )
                ),
                Map.of("id", "target", "kind", "TARGET", "inputs", List.of("split_node"), "config", Map.of("fields", List.of("secret_col")))
            )
        );
        policy.validate("tenant", ownerNamed("secret_col", "SECRET"), List.of(input), keepTrue);
    }

    @Test
    void branchSplitPropagatesInputAndMergesActiveBranchFilterClassifications() {
        when(previews.preview(anyString(), any())).thenReturn(multiFieldPreview("PUBLIC", "SECRET"));
        var branches = List.of(
            Map.of("key", "public_branch", "filters", List.of(Map.of("field", "id", "operator", "GT", "valueType", "NUMBER", "value", "0"))),
            Map.of("key", "secret_branch", "filters", List.of(Map.of("field", "secret_col", "operator", "EQ", "valueType", "STRING", "value", "vip")))
        );
        Map<String, Object> selectedPublicBranch = Map.of(
            "version", 1,
            "output", "target",
            "nodes", List.of(
                multiFieldSource("src"),
                Map.of(
                    "id", "split_branch",
                    "kind", "SPLIT",
                    "inputs", List.of("src"),
                    "config", Map.of("mode", "BRANCH_SPLIT", "selectedBranch", "public_branch", "branches", branches)
                ),
                Map.of("id", "target", "kind", "TARGET", "inputs", List.of("split_branch"), "config", Map.of("fields", List.of("id")))
            )
        );
        policy.validate("tenant", owner("PUBLIC"), List.of(input), selectedPublicBranch);

        Map<String, Object> elseBranch = Map.of(
            "version", 1,
            "output", "target",
            "nodes", List.of(
                multiFieldSource("src"),
                Map.of(
                    "id", "split_branch",
                    "kind", "SPLIT",
                    "inputs", List.of("src"),
                    "config", Map.of("mode", "BRANCH_SPLIT", "selectedBranch", "ELSE", "branches", branches)
                ),
                Map.of("id", "target", "kind", "TARGET", "inputs", List.of("split_branch"), "config", Map.of("fields", List.of("id")))
            )
        );
        assertThatThrownBy(() -> policy.validate("tenant", owner("PUBLIC"), List.of(input), elseBranch))
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPLEMENTATION_PIPELINE_OUTPUT_CLASSIFICATION_CONFLICT");
        policy.validate("tenant", owner("SECRET"), List.of(input), elseBranch);
    }

    private ModelFieldSourcePreviewService.Preview preview(boolean available, String securityLevel) {
        return new ModelFieldSourcePreviewService.Preview("v1", InputMode.PHYSICAL_ASSET,
            new ModelFieldSourcePreviewService.PhysicalReference(binding, "v1"), available,
            available ? null : "来源版本不可用", List.of(new ModelFieldSourcePreviewService.Field(
                "id", "int8", "BIGINT", false, "编号", securityLevel, List.of())));
    }

    private ModelFieldSourcePreviewService.Preview multiFieldPreview(String idLevel, String secretLevel) {
        return new ModelFieldSourcePreviewService.Preview("v1", InputMode.PHYSICAL_ASSET,
            new ModelFieldSourcePreviewService.PhysicalReference(binding, "v1"), true, null,
            List.of(
                new ModelFieldSourcePreviewService.Field("id", "int8", "BIGINT", false, "编号", idLevel, List.of()),
                new ModelFieldSourcePreviewService.Field("secret_col", "text", "STRING", true, "敏感列", secretLevel, List.of())
            ));
    }

    private static Object multiFieldSource(String id) {
        return Map.of("id", id, "kind", "SOURCE", "inputs", List.of(), "config", Map.of("inputIndex", 0,
            "fields", List.of(
                Map.of("name", "id", "sourceField", "id", "dataType", "bigint"),
                Map.of("name", "secret_col", "sourceField", "secret_col", "dataType", "text")
            )));
    }

    private ModelSpecView owner(String securityLevel) {
        return ownerNamed("id", securityLevel);
    }

    private ModelSpecView ownerNamed(String fieldName, String securityLevel) {
        var owner = mock(ModelSpecView.class);
        when(owner.id()).thenReturn(UUID.randomUUID());
        when(owner.planId()).thenReturn(UUID.randomUUID());
        when(owner.revision()).thenReturn(2);
        when(owner.checksum()).thenReturn("a".repeat(64));
        when(owner.modelType()).thenReturn(ModelType.FACT);
        when(owner.fields()).thenReturn(List.of(new ModelField(fieldName, "字段", "STRING", false,
            null, FieldRole.KEY, securityLevel, null, false, null)));
        return owner;
    }

    private static Object pipeline() {
        return Map.of("version", 1, "output", "target", "nodes", List.of(source("left", 0), source("right", 1),
            Map.of("id", "combined", "kind", "UNION", "inputs", List.of("left", "right"),
                "config", Map.of("all", true, "missingFields", "REJECT")),
            Map.of("id", "target", "kind", "TARGET", "inputs", List.of("combined"), "config", Map.of("fields", List.of("id")))));
    }

    private static Object source(String id, int index) {
        return Map.of("id", id, "kind", "SOURCE", "inputs", List.of(), "config", Map.of("inputIndex", index,
            "fields", List.of(Map.of("name", "id", "sourceField", "id", "dataType", "bigint"))));
    }
}
