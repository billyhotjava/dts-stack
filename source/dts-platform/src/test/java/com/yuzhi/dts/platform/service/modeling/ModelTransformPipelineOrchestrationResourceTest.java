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

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.development.ScriptStudioService;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.security.CatalogBoundReadService;
import com.yuzhi.dts.platform.web.rest.ModelTransformPipelineResource;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

class ModelTransformPipelineOrchestrationResourceTest {

    private UUID modelSpecId;
    private ModelSpecApplicationService models;
    private CatalogBoundReadService catalogRead;
    private ScriptStudioService scriptStudioService;
    private IngestionAccessDecisionService ingestionAccess;
    private IngestionServiceClient ingestionClient;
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

        catalogRead = mock(CatalogBoundReadService.class);
        scriptStudioService = mock(ScriptStudioService.class);
        orchestrationService = new ModelTransformPipelineOrchestrationService();
        orchestrationService.setCatalogRead(catalogRead);
        orchestrationService.setScriptStudioService(scriptStudioService);
        ingestionAccess = mock(IngestionAccessDecisionService.class);
        ingestionClient = mock(IngestionServiceClient.class);
        ReflectionTestUtils.setField(orchestrationService, "ingestionAccess", ingestionAccess);
        ReflectionTestUtils.setField(orchestrationService, "ingestionClient", ingestionClient);

        resource = new ModelTransformPipelineResource(models, "default");
        resource.setOrchestrationService(orchestrationService);
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private static Map<String, Object> mixedDagPipeline(String scriptId) {
        var bulkLoad = Map.of(
            "id", "ingest_orders",
            "kind", "BULK_LOAD",
            "inputs", List.of(),
            "config", Map.of(
                "ingestionTaskId", "17",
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

        verify(catalogRead, never()).execute(anyString(), isNull(), anyString(), anyInt());
        verify(scriptStudioService, never()).runScript(any(), any(), any(), any());
    }

    @Test
    void submittedBulkLoadKeepsDownstreamStagesBlockedUntilAResultExists() {
        SecurityContextHolder.getContext().setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated("analyst1", null, AuthorityUtils.createAuthorityList(AuthoritiesConstants.ADMIN))
        );
        when(ingestionAccess.requireTaskAccess(17L, true)).thenReturn(Map.of("effectiveConfigChecksum", "approved-checksum"));
        var expected = Map.of("expectedChecksum", "approved-checksum", "targetSchema", "ods", "targetTable", "ods_orders_raw",
            "loadMode", "INCREMENTAL");
        when(ingestionClient.executeCheckedBulkLoad(17L, expected))
            .thenReturn(new ApiResponse<>(202, "OK", Map.of("id", 71L, "status", "preparing")));

        var response = resource.executeOrchestration(
            modelSpecId,
            new ModelTransformPipelineResource.OrchestrateExecuteRequest(3, "chk-v3", mixedDagPipeline(UUID.randomUUID().toString()), false, 25),
            "DEPT-A", () -> "analyst1"
        );

        var execution = response.getBody().getData().execution();
        assertThat(execution.overallStatus()).isEqualTo("DISPATCHED");
        assertThat(execution.stages()).extracting(ModelTransformPipelineOrchestrationService.StageExecutionResult::status)
            .containsExactly("DISPATCHED", "BLOCKED", "BLOCKED", "BLOCKED");
        assertThat(execution.stages().getFirst().bulkLoadPlan().runId()).isEqualTo(71L);
        verify(ingestionClient).executeCheckedBulkLoad(17L, expected);
        verify(catalogRead, never()).execute(anyString(), isNull(), anyString(), anyInt());
        verify(scriptStudioService, never()).runScript(any(), any(), any(), any());
    }

    @Test
    void liveQueryIsAPreviewAndDoesNotSatisfyAnInputForScriptExecution() {
        Map<String, Object> query = Map.of("id", "filter_valid", "kind", "QUERY", "inputs", List.of(),
            "config", Map.of("sql", "SELECT id FROM ods.ods_orders_raw", "fields", List.of(Map.of("name", "id", "dataType", "bigint"))));
        Map<String, Object> script = Map.of("id", "score_orders", "kind", "SCRIPT", "inputs", List.of("filter_valid"),
            "config", Map.of("scriptId", UUID.randomUUID().toString(), "versionNo", 2, "scriptType", "PYTHON"));
        Map<String, Object> pipeline = Map.of("version", 1, "output", "score_orders", "nodes", List.of(query, script));
        when(catalogRead.execute(anyString(), isNull(), eq("DEPT-A"), eq(25)))
            .thenReturn(new CatalogBoundReadService.ReadResult(Map.of(), List.of("id"), List.of(Map.of("id", 101L))));

        var execution = orchestrationService.execute(pipeline, false, 25, "DEPT-A", () -> "analyst1");

        assertThat(execution.overallStatus()).isEqualTo("INCOMPLETE");
        assertThat(execution.stages()).extracting(ModelTransformPipelineOrchestrationService.StageExecutionResult::status)
            .containsExactly("PREVIEWED", "BLOCKED");
        assertThat(execution.stages().getFirst().previewRowCount()).isEqualTo(1);
        verify(scriptStudioService, never()).runScript(any(), any(), any(), any());
    }

    @Test
    void unauthorizedBulkLoadNeverSubmitsOrRunsLaterStages() {
        var execution = orchestrationService.execute(mixedDagPipeline(UUID.randomUUID().toString()), false, 25, null, () -> "analyst1");

        assertThat(execution.overallStatus()).isEqualTo("FAILED");
        assertThat(execution.stages()).extracting(ModelTransformPipelineOrchestrationService.StageExecutionResult::status)
            .containsExactly("FAILED", "SKIPPED", "SKIPPED", "SKIPPED");
        verify(ingestionClient, never()).executeCheckedBulkLoad(any(), any());
        verify(scriptStudioService, never()).runScript(any(), any(), any(), any());
    }
}
