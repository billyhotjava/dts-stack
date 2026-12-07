package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ModelTransformPipelineOrchestrationTest {

    private static Map<String, Object> sourceNode() {
        return Map.of(
            "id", "src",
            "kind", "SOURCE",
            "inputs", List.of(),
            "config", Map.of(
                "inputIndex", 0,
                "fields", List.of(
                    Map.of("name", "id", "sourceField", "id", "dataType", "bigint"),
                    Map.of("name", "amount", "sourceField", "amount", "dataType", "numeric"),
                    Map.of("name", "region", "sourceField", "region", "dataType", "text")
                )
            )
        );
    }

    @Test
    void queryNodeCompilesCleanlyAsReadOnlyCteInSingleTargetAndOrchestrationPipelines() {
        var query = Map.of(
            "id", "q_active",
            "kind", "QUERY",
            "inputs", List.of(),
            "config", Map.of(
                "sql", "WITH recent AS (SELECT id, amount FROM ods.orders WHERE amount > 0) SELECT id, amount FROM recent",
                "fields", List.of(
                    Map.of("name", "id", "dataType", "bigint"),
                    Map.of("name", "amount", "dataType", "numeric")
                )
            )
        );
        var target = Map.of(
            "id", "out",
            "kind", "TARGET",
            "inputs", List.of("q_active"),
            "config", Map.of("fields", List.of("id", "amount"))
        );
        Map<String, Object> pipeline = Map.of("version", 1, "output", "out", "nodes", List.of(query, target));

        var expectedFields = List.of(
            new ModelSpecContract.ModelField("id", "bigint", false, null, ModelSpecContract.FieldRole.KEY, null),
            new ModelSpecContract.ModelField("amount", "numeric", true, null, ModelSpecContract.FieldRole.MEASURE, null)
        );
        var inspection = ModelTransformPipeline.inspect(pipeline, 0, expectedFields);
        assertThat(inspection.nodes()).extracting(ModelTransformPipeline.StepSchema::kind).containsExactly("QUERY", "TARGET");

        ModelTransformPipeline.Plan plan = ModelTransformPipeline.read(pipeline);
        String singleSql = ModelTransformPipelineSqlRenderer.render(null, plan, "out", List.of("id", "amount"));
        assertThat(singleSql).contains("\"dts_step_q_active\" as (");
        assertThat(singleSql).contains("WITH recent AS (SELECT id, amount FROM ods.orders WHERE amount > 0)");
        assertThat(singleSql).contains("from \"dts_step_out\"");

        ModelTransformPipeline.OrchestrationPlan orchestration = ModelTransformPipeline.compileOrchestration(pipeline);
        assertThat(orchestration.stages()).hasSize(1);
        assertThat(orchestration.stages().getFirst().stageKind()).isEqualTo(ModelTransformPipeline.StageKind.SQL_MODEL);
        assertThat(orchestration.targetArtifacts()).hasSize(1);
        assertThat(orchestration.targetArtifacts().getFirst().sql()).contains("\"dts_step_q_active\" as (");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "DROP TABLE ods.orders",
        "DELETE FROM ods.orders WHERE id = 1",
        "UPDATE ods.orders SET amount = 0",
        "INSERT INTO ods.orders VALUES (1, 10)",
        "SELECT id, amount FROM ods.orders; DROP TABLE ods.orders",
        "SELECT id, amount FROM ods.orders;",
        "WITH removed AS (DELETE FROM ods.orders RETURNING *) SELECT * FROM removed",
        "SELECT id, amount INTO temp_orders FROM ods.orders",
        "   "
    })
    void queryNodeRejectsDdlDmlAndSemicolonInjection(String dangerousSql) {
        var query = Map.of(
            "id", "bad_q",
            "kind", "QUERY",
            "inputs", List.of(),
            "config", Map.of(
                "sql", dangerousSql,
                "fields", List.of(Map.of("name", "id", "dataType", "bigint"))
            )
        );
        var target = Map.of(
            "id", "out",
            "kind", "TARGET",
            "inputs", List.of("bad_q"),
            "config", Map.of("fields", List.of("id"))
        );
        Map<String, Object> pipeline = Map.of("version", 1, "output", "out", "nodes", List.of(query, target));

        assertThatThrownBy(() -> ModelTransformPipeline.read(pipeline))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("QUERY_READ_ONLY_REQUIRED");
        assertThatThrownBy(() -> ModelTransformPipeline.compileOrchestration(pipeline))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("QUERY_READ_ONLY_REQUIRED");
    }

    @Test
    void multiTargetBranchSplitCompilesIntoSharedStagingAndTwoIndependentTargetSqlOutputs() {
        var branchSplit = Map.of(
            "id", "route_amount",
            "kind", "SPLIT",
            "inputs", List.of("src"),
            "config", Map.of(
                "mode", "BRANCH_SPLIT",
                "branches", List.of(
                    Map.of(
                        "key", "high_value",
                        "filters", List.of(Map.of("field", "amount", "operator", "GTE", "valueType", "NUMBER", "value", "100"))
                    ),
                    Map.of(
                        "key", "low_value",
                        "filters", List.of(Map.of("field", "amount", "operator", "LT", "valueType", "NUMBER", "value", "100"))
                    )
                )
            )
        );
        var targetA = Map.of(
            "id", "target_high",
            "kind", "TARGET",
            "inputs", List.of("route_amount"),
            "config", Map.of(
                "branchKey", "high_value",
                "targetSchema", "dwd",
                "targetTable", "dwd_high_orders",
                "fields", List.of("id", "amount")
            )
        );
        var targetB = Map.of(
            "id", "target_low",
            "kind", "TARGET",
            "inputs", List.of("route_amount"),
            "config", Map.of(
                "branchKey", "low_value",
                "targetSchema", "dwd",
                "targetTable", "dwd_low_orders",
                "fields", List.of("id", "amount", "region")
            )
        );

        Map<String, Object> pipeline = Map.of(
            "version", 1,
            "outputs", List.of("target_high", "target_low"),
            "nodes", List.of(sourceNode(), branchSplit, targetA, targetB)
        );

        ModelTransformPipeline.OrchestrationPlan plan = ModelTransformPipeline.compileOrchestration(pipeline);

        assertThat(plan.schemaVersion()).isEqualTo(1);
        assertThat(plan.sharedStagingCtes()).hasSize(1);
        assertThat(plan.sharedStagingCtes().getFirst()).contains("\"dts_step_src\" as (");

        assertThat(plan.targetArtifacts()).hasSize(2);
        var artifactA = plan.targetArtifacts().get(0);
        var artifactB = plan.targetArtifacts().get(1);

        assertThat(artifactA.targetNodeId()).isEqualTo("target_high");
        assertThat(artifactA.targetName()).isEqualTo("dwd.dwd_high_orders");
        assertThat(artifactA.branchKey()).isEqualTo("high_value");
        assertThat(artifactA.fields()).containsExactly("id", "amount");
        assertThat(artifactA.sql())
            .contains("\"dts_step_src\" as (")
            .contains("\"dts_step_route_amount__high_value\" as (")
            .contains("i.\"amount\" >= 100")
            .contains("from \"dts_step_target_high\"");

        assertThat(artifactB.targetNodeId()).isEqualTo("target_low");
        assertThat(artifactB.targetName()).isEqualTo("dwd.dwd_low_orders");
        assertThat(artifactB.branchKey()).isEqualTo("low_value");
        assertThat(artifactB.fields()).containsExactly("id", "amount", "region");
        assertThat(artifactB.sql())
            .contains("\"dts_step_src\" as (")
            .contains("\"dts_step_route_amount__low_value\" as (")
            .contains("i.\"amount\" < 100")
            .contains("from \"dts_step_target_low\"");

        assertThat(plan.stages())
            .extracting(ModelTransformPipeline.OrchestrationStage::stageId, ModelTransformPipeline.OrchestrationStage::stageKind)
            .containsExactly(
                tuple("target_high", ModelTransformPipeline.StageKind.SQL_MODEL),
                tuple("target_low", ModelTransformPipeline.StageKind.SQL_MODEL)
            );
    }

    @Test
    void multiTargetBranchSplitSupportsElseFallbackBranch() {
        var branchSplit = Map.of(
            "id", "route_amount",
            "kind", "SPLIT",
            "inputs", List.of("src"),
            "config", Map.of(
                "mode", "BRANCH_SPLIT",
                "branches", List.of(
                    Map.of(
                        "key", "high_value",
                        "targetNodeId", "target_high",
                        "filters", List.of(Map.of("field", "amount", "operator", "GTE", "valueType", "NUMBER", "value", "100"))
                    )
                )
            )
        );
        var targetHigh = Map.of(
            "id", "target_high",
            "kind", "TARGET",
            "inputs", List.of("route_amount"),
            "config", Map.of("fields", List.of("id", "amount"))
        );
        var targetElse = Map.of(
            "id", "target_else",
            "kind", "TARGET",
            "inputs", List.of("route_amount"),
            "config", Map.of("branchKey", "ELSE", "fields", List.of("id", "amount"))
        );

        Map<String, Object> pipeline = Map.of(
            "version", 1,
            "nodes", List.of(sourceNode(), branchSplit, targetHigh, targetElse)
        );

        ModelTransformPipeline.OrchestrationPlan plan = ModelTransformPipeline.compileOrchestration(pipeline);
        assertThat(plan.targetArtifacts()).hasSize(2);
        assertThat(plan.targetArtifacts().get(0).branchKey()).isEqualTo("high_value");
        assertThat(plan.targetArtifacts().get(1).branchKey()).isEqualTo("ELSE");
        assertThat(plan.targetArtifacts().get(1).sql()).contains("where not ((i.\"amount\" >= 100))");
    }

    @Test
    void mixedDagBulkLoadQueryScriptTargetProducesTopologicallyOrderedStatePullStages() {
        String scriptId = UUID.randomUUID().toString();
        var bulkLoad = Map.of(
            "id", "ingest_orders",
            "kind", "BULK_LOAD",
            "inputs", List.of(),
            "config", Map.of(
                "ingestionTaskId", "ing_task_2026_01",
                "targetSchema", "ods",
                "targetTable", "ods_orders_raw",
                "loadMode", "INCREMENTAL"
            )
        );
        var query = Map.of(
            "id", "filter_valid",
            "kind", "QUERY",
            "inputs", List.of("ingest_orders"),
            "config", Map.of(
                "sql", "SELECT id, amount FROM ods.ods_orders_raw WHERE amount > 0",
                "fields", List.of(
                    Map.of("name", "id", "dataType", "bigint"),
                    Map.of("name", "amount", "dataType", "numeric")
                )
            )
        );
        var script = Map.of(
            "id", "score_orders",
            "kind", "SCRIPT",
            "inputs", List.of("filter_valid"),
            "config", Map.of(
                "scriptId", scriptId,
                "versionNo", 3,
                "scriptType", "PYTHON",
                "timeoutSeconds", 120
            )
        );
        var target = Map.of(
            "id", "publish_dwd",
            "kind", "TARGET",
            "inputs", List.of("score_orders"),
            "config", Map.of(
                "targetSchema", "dwd",
                "targetTable", "dwd_scored_orders",
                "fields", List.of("id", "amount")
            )
        );

        // Intentionally pass nodes in reverse order to prove topological sorting
        Map<String, Object> pipeline = Map.of(
            "version", 1,
            "nodes", List.of(target, script, query, bulkLoad)
        );

        ModelTransformPipeline.OrchestrationPlan plan = ModelTransformPipeline.compileOrchestration(pipeline);

        assertThat(plan.stages())
            .extracting(ModelTransformPipeline.OrchestrationStage::stageId, ModelTransformPipeline.OrchestrationStage::stageKind)
            .containsExactly(
                tuple("ingest_orders", ModelTransformPipeline.StageKind.BULK_LOAD_REF),
                tuple("filter_valid", ModelTransformPipeline.StageKind.SQL_MODEL),
                tuple("score_orders", ModelTransformPipeline.StageKind.SCRIPT_REF),
                tuple("publish_dwd", ModelTransformPipeline.StageKind.SQL_MODEL)
            );

        var stage0 = plan.stages().get(0);
        assertThat(stage0.upstreamStageIds()).isEmpty();
        assertThat(stage0.bulkLoadRef()).isEqualTo(
            new ModelTransformPipeline.BulkLoadReference("ing_task_2026_01", "ods", "ods_orders_raw", "INCREMENTAL")
        );

        var stage1 = plan.stages().get(1);
        assertThat(stage1.upstreamStageIds()).containsExactly("ingest_orders");
        assertThat(stage1.sql()).contains("SELECT id, amount FROM ods.ods_orders_raw WHERE amount > 0");
        assertThat(stage1.outputFields()).containsExactly("id", "amount");

        var stage2 = plan.stages().get(2);
        assertThat(stage2.upstreamStageIds()).containsExactly("filter_valid");
        assertThat(stage2.scriptRef()).isNotNull();
        assertThat(stage2.scriptRef().scriptId()).isEqualTo(scriptId);
        assertThat(stage2.scriptRef().versionNo()).isEqualTo(3);
        assertThat(stage2.scriptRef().scriptType()).isEqualTo("PYTHON");
        assertThat(stage2.scriptRef().upstreamNodeIds()).containsExactly("filter_valid");
        assertThat(stage2.scriptRef().timeoutSeconds()).isEqualTo(120);

        var stage3 = plan.stages().get(3);
        assertThat(stage3.upstreamStageIds()).containsExactly("score_orders");
        assertThat(stage3.sql()).contains("\"dts_stage_score_orders\"");
        assertThat(plan.targetArtifacts()).hasSize(1);
        assertThat(plan.targetArtifacts().getFirst().targetName()).isEqualTo("dwd.dwd_scored_orders");
    }

    @Test
    void orchestrationRejectsMissingStatePullReferencesAndCycles() {
        var missingScriptId = Map.of(
            "id", "bad_script",
            "kind", "SCRIPT",
            "inputs", List.of(),
            "config", Map.of("versionNo", 1, "scriptType", "PYTHON")
        );
        assertThatThrownBy(() -> ModelTransformPipeline.compileOrchestration(Map.of("version", 1, "nodes", List.of(missingScriptId))))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("SCRIPT_REFERENCE_INVALID");

        var invalidScriptVersion = Map.of(
            "id", "bad_script_ver",
            "kind", "SCRIPT",
            "inputs", List.of(),
            "config", Map.of("scriptId", UUID.randomUUID().toString(), "versionNo", 0, "scriptType", "PYTHON")
        );
        assertThatThrownBy(() -> ModelTransformPipeline.compileOrchestration(Map.of("version", 1, "nodes", List.of(invalidScriptVersion))))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("SCRIPT_REFERENCE_INVALID");

        var missingBulkLoadTask = Map.of(
            "id", "bad_bulk",
            "kind", "BULK_LOAD",
            "inputs", List.of(),
            "config", Map.of("targetSchema", "ods", "targetTable", "t1", "loadMode", "FULL")
        );
        assertThatThrownBy(() -> ModelTransformPipeline.compileOrchestration(Map.of("version", 1, "nodes", List.of(missingBulkLoadTask))))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("BULK_LOAD_REFERENCE_INVALID");

        var cycleA = Map.of(
            "id", "step_a",
            "kind", "SCRIPT",
            "inputs", List.of("step_b"),
            "config", Map.of("scriptId", UUID.randomUUID().toString(), "versionNo", 1, "scriptType", "PYTHON")
        );
        var cycleB = Map.of(
            "id", "step_b",
            "kind", "QUERY",
            "inputs", List.of("step_a"),
            "config", Map.of("sql", "SELECT 1 AS id")
        );
        assertThatThrownBy(() -> ModelTransformPipeline.compileOrchestration(Map.of("version", 1, "nodes", List.of(cycleA, cycleB))))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("CYCLE");

        var dangling = Map.of(
            "id", "step_c",
            "kind", "SCRIPT",
            "inputs", List.of("nonexistent"),
            "config", Map.of("scriptId", UUID.randomUUID().toString(), "versionNo", 1, "scriptType", "SHELL")
        );
        assertThatThrownBy(() -> ModelTransformPipeline.compileOrchestration(Map.of("version", 1, "nodes", List.of(dangling))))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("STEP_REFERENCE");
    }

    @Test
    void existingSingleTargetPipelineContractRemainsStrictlyEnforced() {
        var targetA = Map.of(
            "id", "t_a",
            "kind", "TARGET",
            "inputs", List.of("src"),
            "config", Map.of("fields", List.of("id", "amount"))
        );
        var targetB = Map.of(
            "id", "t_b",
            "kind", "TARGET",
            "inputs", List.of("src"),
            "config", Map.of("fields", List.of("id", "region"))
        );
        Map<String, Object> multiTarget = Map.of("version", 1, "output", "t_a", "nodes", List.of(sourceNode(), targetA, targetB));
        assertThatThrownBy(() -> ModelTransformPipeline.read(multiTarget))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("SINGLE_OUTPUT_REQUIRED");

        var scriptNode = Map.of(
            "id", "py_step",
            "kind", "SCRIPT",
            "inputs", List.of("src"),
            "config", Map.of("scriptId", UUID.randomUUID().toString(), "versionNo", 1, "scriptType", "PYTHON")
        );
        var targetAfterScript = Map.of(
            "id", "out",
            "kind", "TARGET",
            "inputs", List.of("py_step"),
            "config", Map.of("fields", List.of("id"))
        );
        Map<String, Object> nonSqlSingle = Map.of("version", 1, "output", "out", "nodes", List.of(sourceNode(), scriptNode, targetAfterScript));
        assertThatThrownBy(() -> ModelTransformPipeline.read(nonSqlSingle))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("NON_SQL_STAGE_REQUIRES_ORCHESTRATION");

        // Standard single-target SQL pipeline remains 100% intact
        var filter = Map.of(
            "id", "filtered",
            "kind", "FILTER",
            "inputs", List.of("src"),
            "config", Map.of("filters", List.of(Map.of("field", "amount", "operator", "GT", "valueType", "NUMBER", "value", "0")))
        );
        var singleTarget = Map.of(
            "id", "out",
            "kind", "TARGET",
            "inputs", List.of("filtered"),
            "config", Map.of("fields", List.of("id", "amount"))
        );
        Map<String, Object> standard = Map.of("version", 1, "output", "out", "nodes", List.of(sourceNode(), filter, singleTarget));
        var expected = List.of(
            new ModelSpecContract.ModelField("id", "bigint", false, null, ModelSpecContract.FieldRole.KEY, null),
            new ModelSpecContract.ModelField("amount", "numeric", true, null, ModelSpecContract.FieldRole.MEASURE, null)
        );
        var inspection = ModelTransformPipeline.inspect(standard, 1, expected);
        assertThat(inspection.output()).isEqualTo("out");
        assertThat(inspection.nodes()).extracting(ModelTransformPipeline.StepSchema::kind)
            .containsExactly("SOURCE", "FILTER", "TARGET");
    }

    @Test
    void saveTimeSettingsAndLifecycleValidationAcceptOrchestrationPipelinesWhileRejectingInvalidDags() {
        // 1) Multi-target BRANCH_SPLIT with outputs + targetSchema/targetTable/branchKey
        var branchSplit = Map.of(
            "id", "route_amount",
            "kind", "SPLIT",
            "inputs", List.of("src"),
            "config", Map.of(
                "mode", "BRANCH_SPLIT",
                "branches", List.of(
                    Map.of(
                        "key", "high_value",
                        "filters", List.of(Map.of("field", "amount", "operator", "GTE", "valueType", "NUMBER", "value", "100"))
                    ),
                    Map.of(
                        "key", "low_value",
                        "filters", List.of(Map.of("field", "amount", "operator", "LT", "valueType", "NUMBER", "value", "100"))
                    )
                )
            )
        );
        var targetA = Map.of(
            "id", "target_high",
            "kind", "TARGET",
            "inputs", List.of("route_amount"),
            "config", Map.of(
                "branchKey", "high_value",
                "targetSchema", "dwd",
                "targetTable", "dwd_high_orders",
                "fields", List.of("id", "amount")
            )
        );
        var targetB = Map.of(
            "id", "target_low",
            "kind", "TARGET",
            "inputs", List.of("route_amount"),
            "config", Map.of(
                "branchKey", "low_value",
                "targetSchema", "dwd",
                "targetTable", "dwd_low_orders",
                "fields", List.of("id", "amount", "region")
            )
        );
        Map<String, Object> multiTargetPipeline = Map.of(
            "version", 1,
            "output", "target_high",
            "outputs", List.of("target_high", "target_low"),
            "nodes", List.of(sourceNode(), branchSplit, targetA, targetB)
        );
        assertThat(ModelTransformPipeline.isOrchestrationPipeline(multiTargetPipeline)).isTrue();
        ModelImplementationSettingsContract.validate(Map.of("pipeline", multiTargetPipeline));
        var multiTargetCmd = new ModelLifecycleContract.SaveImplementationCommand(
            ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(UUID.randomUUID(), "v1")),
            List.of(),
            Map.of("pipeline", multiTargetPipeline),
            ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,
            "table",
            "save-multi-target"
        );
        assertThat(multiTargetCmd.settings()).containsKey("pipeline");

        // 2) Mixed BULK_LOAD -> QUERY (no manual fields array) -> SCRIPT -> TARGET
        var bulkLoad = Map.of(
            "id", "ingest_orders",
            "kind", "BULK_LOAD",
            "inputs", List.of(),
            "config", Map.of(
                "ingestionTaskId", "ing_task_01",
                "targetSchema", "ods",
                "targetTable", "ods_orders_raw",
                "loadMode", "INCREMENTAL"
            )
        );
        var inlineQuery = Map.of(
            "id", "q_inline",
            "kind", "QUERY",
            "inputs", List.of("ingest_orders"),
            "config", Map.of("sql", "SELECT id, amount FROM ods.ods_orders_raw WHERE amount > 0")
        );
        var script = Map.of(
            "id", "score_orders",
            "kind", "SCRIPT",
            "inputs", List.of("q_inline"),
            "config", Map.of(
                "scriptId", UUID.randomUUID().toString(),
                "versionNo", 1,
                "scriptType", "PYTHON",
                "timeoutSeconds", 60
            )
        );
        var target = Map.of(
            "id", "publish_dwd",
            "kind", "TARGET",
            "inputs", List.of("score_orders"),
            "config", Map.of(
                "targetSchema", "dwd",
                "targetTable", "dwd_scored_orders",
                "fields", List.of("id", "amount")
            )
        );
        Map<String, Object> mixedPipeline = Map.of(
            "version", 1,
            "output", "publish_dwd",
            "nodes", List.of(bulkLoad, inlineQuery, script, target)
        );
        assertThat(ModelTransformPipeline.isOrchestrationPipeline(mixedPipeline)).isTrue();
        var mixedCmd = new ModelLifecycleContract.SaveImplementationCommand(
            ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(UUID.randomUUID(), "v1")),
            List.of(),
            Map.of("pipeline", mixedPipeline),
            ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,
            "table",
            "save-mixed-dag"
        );
        assertThat(mixedCmd.settings()).containsKey("pipeline");

        // 3) Single-target QUERY without manual fields + optional targetSchema/targetTable also works in read() & save
        var standaloneQuery = Map.of(
            "id", "q_only",
            "kind", "QUERY",
            "inputs", List.of(),
            "config", Map.of("sql", "SELECT 1 AS id")
        );
        var annotatedTarget = Map.of(
            "id", "out",
            "kind", "TARGET",
            "inputs", List.of("q_only"),
            "config", Map.of("targetSchema", "dwd", "targetTable", "dwd_q", "fields", List.of("id"))
        );
        Map<String, Object> queryOnlyPipeline = Map.of(
            "version", 1,
            "output", "out",
            "nodes", List.of(standaloneQuery, annotatedTarget)
        );
        assertThat(ModelTransformPipeline.isOrchestrationPipeline(queryOnlyPipeline)).isTrue();
        assertThat(ModelTransformPipeline.read(queryOnlyPipeline).output()).isEqualTo("out");
        ModelImplementationSettingsContract.validate(Map.of("pipeline", queryOnlyPipeline));

        // 4) Plain single-SQL pipeline is NOT treated as orchestration
        var plainTarget = Map.of(
            "id", "out",
            "kind", "TARGET",
            "inputs", List.of("src"),
            "config", Map.of("fields", List.of("id", "amount"))
        );
        Map<String, Object> plainPipeline = Map.of("version", 1, "output", "out", "nodes", List.of(sourceNode(), plainTarget));
        assertThat(ModelTransformPipeline.isOrchestrationPipeline(plainPipeline)).isFalse();

        // 5) Invalid orchestration DAGs are still rejected at save time
        Map<String, Object> badQueryPipeline = Map.of(
            "version", 1,
            "output", "out",
            "nodes", List.of(
                Map.of("id", "bad_q", "kind", "QUERY", "inputs", List.of(), "config", Map.of("sql", "DROP TABLE ods.orders")),
                Map.of("id", "out", "kind", "TARGET", "inputs", List.of("bad_q"), "config", Map.of("fields", List.of("id")))
            )
        );
        assertThatThrownBy(() -> ModelImplementationSettingsContract.validate(Map.of("pipeline", badQueryPipeline)))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("QUERY_READ_ONLY_REQUIRED");

        Map<String, Object> outOfBoundsSource = Map.of(
            "version", 1,
            "output", "publish_dwd",
            "nodes", List.of(
                Map.of(
                    "id", "src_bad",
                    "kind", "SOURCE",
                    "inputs", List.of(),
                    "config", Map.of(
                        "inputIndex", 2,
                        "fields", List.of(Map.of("name", "id", "sourceField", "id", "dataType", "bigint"))
                    )
                ),
                Map.of(
                    "id", "publish_dwd",
                    "kind", "TARGET",
                    "inputs", List.of("src_bad"),
                    "config", Map.of("targetSchema", "dwd", "targetTable", "dwd_t", "fields", List.of("id"))
                )
            )
        );
        assertThatThrownBy(() ->
            new ModelLifecycleContract.SaveImplementationCommand(
                ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
                List.of(new ModelLifecycleContract.PhysicalAssetInput(UUID.randomUUID(), "v1")),
                List.of(),
                Map.of("pipeline", outOfBoundsSource),
                ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,
                "table",
                "save-bad-source-idx"
            )
        )
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("INPUT_UNKNOWN");
    }

    @Test
    void sourceFreeGeneratedOrchestrationRendersValidSqlForQueryWithAndWithoutDeclaredFields() {
        var compilerModel = new ModelingCompilerContract.CompilerModel(
            "dwd_q_fields",
            ModelingCompilerContract.Layer.DWD,
            ModelingCompilerContract.ModelType.FACT,
            ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED,
            "dwd_q_fields",
            new ModelingCompilerContract.Grain("one row", List.of("id")),
            List.of(),
            List.of(new ModelingCompilerContract.SourceRef("DBT_MODEL", "stg_dwd_q_fields", ModelingCompilerContract.Layer.STG)),
            List.of("id"),
            List.of("id"),
            1
        );
        var generatedInput = new ModelLifecycleContract.GeneratedInput(
            ModelImplementationInputPolicy.PIPELINE_ORCHESTRATION_GENERATOR,
            Map.of()
        );
        var idFields = List.of(new ModelSpecCompilerProjection.CompilerField("id", "BIGINT", false));

        Map<String, Object> queryWithFields = Map.of(
            "version", 1,
            "output", "target",
            "nodes", List.of(
                Map.of(
                    "id", "query_1",
                    "kind", "QUERY",
                    "inputs", List.of(),
                    "config", Map.of(
                        "sql", "SELECT 1 AS id",
                        "fields", List.of(Map.of("name", "id", "dataType", "BIGINT"))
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
        assertThat(ModelTransformPipeline.requiresMultiStageOrchestration(queryWithFields)).isFalse();
        var projectionWithFields = new ModelSpecCompilerProjection.ImplementationProjection(
            compilerModel,
            "tenant",
            "a".repeat(64),
            1,
            "b".repeat(64),
            "model.dts.dwd_q_fields",
            ModelLifecycleContract.InputMode.GENERATED,
            List.of(generatedInput),
            List.of(),
            Map.of("pipeline", queryWithFields, "targetPhysicalName", "dwd_q_fields", "loadStrategy", "FULL"),
            "table",
            idFields
        );
        String renderedWithFields = ModelTransformPipelineSqlRenderer.render(projectionWithFields, List.of("id"));
        assertThat(renderedWithFields).contains("SELECT 1 AS id").contains("\"id\"");
        assertThat(ModelingDbtCompiler.compile(projectionWithFields).files().get("stg_dwd_q_fields.sql"))
            .contains("SELECT 1 AS id");

        Map<String, Object> queryWithoutFields = Map.of(
            "version", 1,
            "output", "target",
            "nodes", List.of(
                Map.of(
                    "id", "query_1",
                    "kind", "QUERY",
                    "inputs", List.of(),
                    "config", Map.of("sql", "SELECT 1 AS id")
                ),
                Map.of(
                    "id", "target",
                    "kind", "TARGET",
                    "inputs", List.of("query_1"),
                    "config", Map.of("fields", List.of("id"))
                )
            )
        );
        var projectionWithoutFields = new ModelSpecCompilerProjection.ImplementationProjection(
            compilerModel,
            "tenant",
            "a".repeat(64),
            1,
            "b".repeat(64),
            "model.dts.dwd_q_fields",
            ModelLifecycleContract.InputMode.GENERATED,
            List.of(generatedInput),
            List.of(),
            Map.of("pipeline", queryWithoutFields, "targetPhysicalName", "dwd_q_fields", "loadStrategy", "FULL"),
            "table",
            idFields
        );
        String renderedWithoutFields = ModelTransformPipelineSqlRenderer.render(projectionWithoutFields, List.of("id"));
        assertThat(renderedWithoutFields).contains("SELECT 1 AS id").doesNotContain("select \nfrom");

        Map<String, Object> scriptOrchestration = Map.of(
            "version", 1,
            "output", "target",
            "nodes", List.of(
                Map.of(
                    "id", "py_1",
                    "kind", "SCRIPT",
                    "inputs", List.of(),
                    "config", Map.of("scriptId", UUID.randomUUID().toString(), "versionNo", 1, "scriptType", "PYTHON")
                ),
                Map.of(
                    "id", "target",
                    "kind", "TARGET",
                    "inputs", List.of("py_1"),
                    "config", Map.of("fields", List.of("id"))
                )
            )
        );
        assertThat(ModelTransformPipeline.requiresMultiStageOrchestration(scriptOrchestration)).isTrue();
    }
}
