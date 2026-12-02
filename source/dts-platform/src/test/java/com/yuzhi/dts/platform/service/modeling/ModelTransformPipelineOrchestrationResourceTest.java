package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.development.SandboxedScriptExecutionRunner;
import com.yuzhi.dts.platform.service.development.ScriptStudioService;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunResponse;
import com.yuzhi.dts.platform.service.governance.PgStatementExecutor;
import com.yuzhi.dts.platform.web.rest.ModelTransformPipelineResource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ModelTransformPipelineOrchestrationResourceTest {

    private UUID modelSpecId;
    private ModelSpecApplicationService models;
    private PgStatementExecutor pgStatementExecutor;
    private ScriptStudioService scriptStudioService;
    private ModelTransformPipelineOrchestrationService orchestrationService;
    private ModelTransformPipelineResource resource;

    @BeforeEach
    void setUp() {
        modelSpecId = UUID.randomUUID();
        models = mock(ModelSpecApplicationService.class);
        ModelSpecContract.ModelSpecView owner = mock(ModelSpecContract.ModelSpecView.class);
        when(owner.id()).thenReturn(modelSpecId);
        when(owner.revision()).thenReturn(3);
        when(owner.checksum()).thenReturn("chk-v3");
        when(models.get("default", modelSpecId)).thenReturn(owner);

        pgStatementExecutor = mock(PgStatementExecutor.class);
        scriptStudioService = mock(ScriptStudioService.class);
        orchestrationService = new ModelTransformPipelineOrchestrationService();
        orchestrationService.setPgStatementExecutor(pgStatementExecutor);
        orchestrationService.setScriptStudioService(scriptStudioService);

        resource = new ModelTransformPipelineResource(models, "default");
        resource.setOrchestrationService(orchestrationService);
    }

    private static Map<String, Object> mixedDagPipeline(String scriptId) {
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
                "versionNo", 2,
                "scriptType", "PYTHON",
                "timeoutSeconds", 45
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
        return Map.of(
            "version", 1,
            "output", "publish_dwd",
            "nodes", List.of(target, script, query, bulkLoad)
        );
    }

    @Test
    void compileEndpointInvokesCompileOrchestrationForMultiTargetAndMixedDag() {
        String scriptId = UUID.randomUUID().toString();
        var response = resource.compileOrchestration(
            modelSpecId,
            new ModelTransformPipelineResource.OrchestrateCompileRequest(3, "chk-v3", mixedDagPipeline(scriptId))
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        var data = response.getBody().getData();
        assertThat(data.modelSpecId()).isEqualTo(modelSpecId);
        assertThat(data.modelRevision()).isEqualTo(3);
        assertThat(data.executionStatus()).isEqualTo("NOT_EXECUTED");
        assertThat(data.plan().stages())
            .extracting(ModelTransformPipeline.OrchestrationStage::stageId, ModelTransformPipeline.OrchestrationStage::stageKind)
            .containsExactly(
                tuple("ingest_orders", ModelTransformPipeline.StageKind.BULK_LOAD_REF),
                tuple("filter_valid", ModelTransformPipeline.StageKind.SQL_MODEL),
                tuple("score_orders", ModelTransformPipeline.StageKind.SCRIPT_REF),
                tuple("publish_dwd", ModelTransformPipeline.StageKind.SQL_MODEL)
            );
        assertThat(data.plan().targetArtifacts()).hasSize(1);
        assertThat(data.plan().targetArtifacts().getFirst().targetName()).isEqualTo("dwd.dwd_scored_orders");
    }

    @Test
    void compileEndpointRejectsRevisionConflictAndUnsafeQuerySql() {
        assertThatThrownBy(() ->
            resource.compileOrchestration(
                modelSpecId,
                new ModelTransformPipelineResource.OrchestrateCompileRequest(99, "chk-v3", mixedDagPipeline(UUID.randomUUID().toString()))
            )
        )
            .isInstanceOf(ModelSpecException.class)
            .hasMessageContaining("版本");

        Map<String, Object> dangerousPipeline = Map.of(
            "version", 1,
            "nodes", List.of(
                Map.of("id", "bad_q", "kind", "QUERY", "inputs", List.of(), "config", Map.of("sql", "DROP TABLE ods.orders"))
            )
        );
        assertThatThrownBy(() ->
            resource.compileOrchestration(
                modelSpecId,
                new ModelTransformPipelineResource.OrchestrateCompileRequest(3, "chk-v3", dangerousPipeline)
            )
        )
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("QUERY_READ_ONLY_REQUIRED");
    }

    @Test
    void executeEndpointDryRunValidatesAllStagesWithoutSideEffects() {
        String scriptId = UUID.randomUUID().toString();
        var response = resource.executeOrchestration(
            modelSpecId,
            new ModelTransformPipelineResource.OrchestrateExecuteRequest(3, "chk-v3", mixedDagPipeline(scriptId), true, 20),
            "DEPT-A",
            () -> "analyst1"
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var execution = response.getBody().getData().execution();
        assertThat(execution.dryRun()).isTrue();
        assertThat(execution.overallStatus()).isEqualTo("DRY_RUN");
        assertThat(execution.stages()).hasSize(4);
        assertThat(execution.stages()).allMatch(st -> "DRY_RUN".equals(st.status()));

        verify(pgStatementExecutor, never()).executeQualityCheck(anyString(), anyInt());
        verify(scriptStudioService, never()).runScript(any(), any(), any(), any());
    }

    @Test
    void executeEndpointLiveModeExecutesStagesInTopologicalOrderViaStatePull() {
        UUID scriptUuid = UUID.randomUUID();
        UUID runUuid = UUID.randomUUID();

        when(pgStatementExecutor.executeQualityCheck(anyString(), eq(25)))
            .thenReturn(List.of(Map.of("id", 101L, "amount", 250.5)));
        when(scriptStudioService.runScript(eq(scriptUuid), eq(new ScriptRunRequest(2, 45)), eq("DEPT-A"), any()))
            .thenReturn(
                new ScriptRunResponse(
                    runUuid,
                    scriptUuid,
                    2,
                    "script_orch_001",
                    "SUCCESS",
                    null,
                    null,
                    "沙箱隔离模式：RESTRICTED_SUBPROCESS_RLIMIT\nok\n",
                    Instant.now(),
                    Instant.now(),
                    42L,
                    "analyst1",
                    Instant.now(),
                    0,
                    "{\"isolationMode\":\"RESTRICTED_SUBPROCESS_RLIMIT\"}",
                    45,
                    "PYTHON",
                    SandboxedScriptExecutionRunner.MODE_RESTRICTED_SUBPROCESS_RLIMIT
                )
            );

        var response = resource.executeOrchestration(
            modelSpecId,
            new ModelTransformPipelineResource.OrchestrateExecuteRequest(3, "chk-v3", mixedDagPipeline(scriptUuid.toString()), false, 25),
            "DEPT-A",
            () -> "analyst1"
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var execution = response.getBody().getData().execution();
        assertThat(execution.dryRun()).isFalse();
        assertThat(execution.overallStatus()).isEqualTo("SUCCESS");
        assertThat(execution.stages()).hasSize(4);

        // Stage 0: BULK_LOAD validated State-Pull plan
        var s0 = execution.stages().get(0);
        assertThat(s0.stageId()).isEqualTo("ingest_orders");
        assertThat(s0.status()).isEqualTo("PLANNED");
        assertThat(s0.bulkLoadPlan()).isNotNull();
        assertThat(s0.bulkLoadPlan().qualifiedTarget()).isEqualTo("ods.ods_orders_raw");
        assertThat(s0.bulkLoadPlan().targetValid()).isTrue();

        // Stage 1: QUERY read-only execution preview
        var s1 = execution.stages().get(1);
        assertThat(s1.stageId()).isEqualTo("filter_valid");
        assertThat(s1.status()).isEqualTo("SUCCESS");
        assertThat(s1.previewRowCount()).isEqualTo(1);
        assertThat(s1.previewRows()).hasSize(1);

        // Stage 2: SCRIPT delegated to ScriptStudioService with isolationMode surfaced
        var s2 = execution.stages().get(2);
        assertThat(s2.stageId()).isEqualTo("score_orders");
        assertThat(s2.status()).isEqualTo("SUCCESS");
        assertThat(s2.scriptExecution()).isNotNull();
        assertThat(s2.scriptExecution().runId()).isEqualTo(runUuid);
        assertThat(s2.scriptExecution().executionId()).isEqualTo("script_orch_001");
        assertThat(s2.scriptExecution().isolationMode())
            .isEqualTo(SandboxedScriptExecutionRunner.MODE_RESTRICTED_SUBPROCESS_RLIMIT);
        assertThat(s2.scriptExecution().exitCode()).isZero();

        // Stage 3: TARGET after non-SQL stage returns compiled SQL plan
        var s3 = execution.stages().get(3);
        assertThat(s3.stageId()).isEqualTo("publish_dwd");
        assertThat(s3.status()).isEqualTo("PLANNED");
        assertThat(s3.sql()).contains("\"dts_stage_score_orders\"");
    }

    @Test
    void executeEndpointSkipsDownstreamStagesWhenUpstreamQueryFails() {
        UUID scriptUuid = UUID.randomUUID();
        when(pgStatementExecutor.executeQualityCheck(anyString(), anyInt()))
            .thenThrow(new IllegalStateException("relation ods.ods_orders_raw does not exist"));

        var response = resource.executeOrchestration(
            modelSpecId,
            new ModelTransformPipelineResource.OrchestrateExecuteRequest(3, "chk-v3", mixedDagPipeline(scriptUuid.toString()), false, 10),
            null,
            () -> "analyst1"
        );

        var execution = response.getBody().getData().execution();
        assertThat(execution.overallStatus()).isEqualTo("PARTIAL");
        assertThat(execution.stages())
            .extracting(
                ModelTransformPipelineOrchestrationService.StageExecutionResult::stageId,
                ModelTransformPipelineOrchestrationService.StageExecutionResult::status
            )
            .containsExactly(
                tuple("ingest_orders", "PLANNED"),
                tuple("filter_valid", "FAILED"),
                tuple("score_orders", "SKIPPED"),
                tuple("publish_dwd", "SKIPPED")
            );
        verify(scriptStudioService, never()).runScript(any(), any(), isNull(), any());
    }
}
