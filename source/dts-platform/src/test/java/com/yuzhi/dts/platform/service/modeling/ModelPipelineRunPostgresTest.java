package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelPipelineRunRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.development.ScriptStudioService;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunResponse;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.TargetIdentity;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.UpstreamDataset;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.WriteResult;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.BulkLoadReference;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.OrchestrationPlan;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.OrchestrationStage;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.ScriptReference;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.StageKind;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.TargetSqlArtifact;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ModelPipelineRunPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");
    private static final String TENANT = "default";
    private static final String ACTOR = "modeling-user-id";
    private static final String DEPT = "APP-01";
    private static final Long TASK = 17L;
    private static final Long INGESTION_RUN = 71L;
    private final UUID modelId = UUID.randomUUID();
    private final UUID inputDataset = UUID.randomUUID();
    private final TargetIdentity target = new TargetIdentity(UUID.randomUUID(), "warehouse", "v1", "postgres");
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final ModelSpecAccessService modelAccess = mock(ModelSpecAccessService.class);
    private final ModelingIdentityService identities = mock(ModelingIdentityService.class);
    private final CurrentUserDeptResolver departments = mock(CurrentUserDeptResolver.class);
    private final ClassificationUtils classifications = mock(ClassificationUtils.class);
    private final ModelPipelineDataStageExecutor data = mock(ModelPipelineDataStageExecutor.class);
    private final IngestionServiceClient ingestion = mock(IngestionServiceClient.class);
    private final IngestionAccessDecisionService ingestionAccess = mock(IngestionAccessDecisionService.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final ScriptStudioService scriptStudio = mock(ScriptStudioService.class);
    private ModelSpecContract.ModelSpecView model;
    private DriverManagerDataSource source;
    private JdbcTemplate jdbc;

    @BeforeEach
    void database() throws Exception {
        source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(source);
        jdbc.execute("drop table if exists modeling_graph_orchestration_run, modeling_pipeline_run, databasechangelog, databasechangeloglock");
        jdbc.execute("create table modeling_pipeline_run (id uuid primary key, airflow_run_id text not null)");
        jdbc.update("insert into modeling_pipeline_run values (?, ?)", UUID.randomUUID(), "existing-model-run");
        try (var connection = source.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var migration = new Liquibase("config/liquibase/changelog/20261203_02_model_pipeline_run.sql",
                new ClassLoaderResourceAccessor(), database)) {
                migration.update(new Contexts(), new LabelExpression());
            }
        }
        assertThat(jdbc.queryForObject("select airflow_run_id from modeling_pipeline_run", String.class)).isEqualTo("existing-model-run");
        model = mock(ModelSpecContract.ModelSpecView.class);
        when(models.get(TENANT, modelId)).thenReturn(model);
        when(model.revision()).thenReturn(3);
        when(model.checksum()).thenReturn("model-v3");
        when(data.pinTarget()).thenReturn(target);
        when(departments.resolveEffectiveActiveDept(DEPT)).thenReturn(DEPT);
        when(departments.resolveEffectiveActiveDept(null)).thenReturn(DEPT);
        when(classifications.getCurrentUserExplicitMaxLevel()).thenReturn(Optional.of("INTERNAL"));
        when(identities.asCurrentUser(eq(ACTOR), any())).thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
            "analyst", null, AuthorityUtils.createAuthorityList(AuthoritiesConstants.ADMIN)));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void resumesFromStoredReceiptAndWritesBothTargetsOnlyAfterIngestionSucceeds() {
        var plan = plan();
        var firstProcess = service();
        var submitted = firstProcess.submit(TENANT, modelId, 3, "model-v3", ACTOR, DEPT, plan, 20);
        UUID runId = submitted.runId();
        assertThat(submitted.overallStatus()).isEqualTo("PENDING");
        assertThatThrownBy(() -> firstProcess.find(TENANT, modelId, "other-user-id", runId)).isInstanceOf(ModelSpecException.class);

        var active = Map.<String, Object>of("revisionId", 5, "effectiveConfigChecksum", "approved-source",
            "classificationSeal", Map.of("effectiveLevel", "INTERNAL"));
        var committed = Map.<String, Object>of("taskRevisionId", 5, "effectiveConfigChecksum", "approved-source",
            "status", "success", "batchId", "batch-from-receipt");
        var input = new UpstreamDataset(inputDataset, "batch-from-receipt");
        var dispatch = Map.of("expectedRevisionId", "5", "expectedChecksum", "approved-source", "targetSchema", "ods",
            "targetTable", "orders", "loadMode", "UPSERT");
        when(ingestion.getActiveBulkLoadTask(TASK)).thenReturn(new ApiResponse<>(200, "OK", active));
        when(ingestion.getBulkLoadTaskRevision(TASK, 5L)).thenReturn(new ApiResponse<>(200, "OK", active));
        when(ingestionAccess.canonicalizeTaskPayloadIdentifiers(active)).thenReturn(active);
        when(ingestion.executeCheckedBulkLoad(TASK, dispatch, runId + ":ingest"))
            .thenReturn(new ApiResponse<>(503, "not confirmed", null), new ApiResponse<>(202, "OK", Map.of("id", INGESTION_RUN, "status", "pending")));
        when(ingestion.getExecution(TASK, INGESTION_RUN)).thenReturn(
            new ApiResponse<>(200, "OK", Map.of("taskRevisionId", 5, "effectiveConfigChecksum", "approved-source", "status", "running")),
            new ApiResponse<>(200, "OK", committed));
        when(data.resolveCommittedIngestionOutput(TASK, INGESTION_RUN, 5L, committed, "ods", "orders")).thenReturn(Optional.of(input));
        when(data.materialize(runId, "all-targets", TENANT, modelId, target, plan.targetArtifacts(), Map.of("ingest", input), DEPT))
            .thenThrow(new IllegalStateException(new SQLException("commit response lost", "08006")))
            .thenReturn(List.of(new WriteResult("write_a", UUID.randomUUID(), 4), new WriteResult("write_b", UUID.randomUUID(), 3)));

        tick(firstProcess);
        when(ingestion.getActiveBulkLoadTask(TASK)).thenReturn(new ApiResponse<>(200, "OK", Map.of("revisionId", 6)));
        var restarted = service();
        tick(restarted);
        tick(restarted);
        tick(restarted);
        tick(restarted);
        assertThat(restarted.view(restarted.find(TENANT, modelId, ACTOR, runId)).stages().getFirst().bulkLoadPlan().runId())
            .isEqualTo(INGESTION_RUN);
        verify(data, never()).materialize(any(), any(), any(), any(), any(), any(), anyMap(), any());
        tick(restarted);
        tick(restarted);
        tick(restarted);

        var result = restarted.view(restarted.find(TENANT, modelId, ACTOR, runId));
        assertThat(result.overallStatus()).isEqualTo("SUCCESS");
        assertThat(result.stages()).allMatch(stage -> "SUCCESS".equals(stage.status()));
        assertThat(result.stages().getLast().targetWrites().getFirst().rowsWritten()).isEqualTo(3);
        verify(ingestion, times(2)).executeCheckedBulkLoad(TASK, dispatch, runId + ":ingest");
        verify(ingestion).getActiveBulkLoadTask(TASK);
        verify(data, times(2)).materialize(runId, "all-targets", TENANT, modelId, target, plan.targetArtifacts(), Map.of("ingest", input), DEPT);
    }

    @Test
    void aChangedModelVersionStopsTheQueuedWorkBeforeAnyStageExecutes() {
        var service = service();
        UUID id = service.submit(TENANT, modelId, 3, "model-v3", ACTOR, DEPT, plan(), null).runId();
        when(model.revision()).thenReturn(4);

        tick(service);

        var result = service.view(service.find(TENANT, modelId, ACTOR, id));
        assertThat(result.overallStatus()).isEqualTo("FAILED");
        assertThat(result.failureCode()).isEqualTo("MODEL_SPEC_REVISION_CONFLICT");
        verify(ingestion, never()).getActiveBulkLoadTask(any());
        verify(data, never()).materialize(any(), any(), any(), any(), any(), any(), anyMap(), any());
    }

    @Test
    void scriptStageExecutesSequentiallyAfterBulkLoadAndFeedsPhysicalQueryToTarget() {
        UUID scriptId = UUID.randomUUID();
        UUID scriptRunId = UUID.randomUUID();
        var load = new BulkLoadReference(TASK.toString(), "ods", "orders", "INCREMENTAL");
        var scriptRef = new ScriptReference(scriptId.toString(), 1, "PYTHON", List.of("ingest"), 60);
        String targetSql = "with \"dts_step_q_phys\" as (select id from ods.orders), "
            + "\"dts_step_write_a\" as (select \"i\".\"id\" from \"dts_step_q_phys\" i) select \"id\" from \"dts_step_write_a\"";
        var targetArtifact = new TargetSqlArtifact("write_a", "dwd.a", null, List.of("id"), targetSql);
        var plan = new OrchestrationPlan(
            1,
            List.of(),
            List.of(targetArtifact),
            List.of(
                new OrchestrationStage("ingest", StageKind.BULK_LOAD_REF, List.of(), null, List.of("id"), null, load, null),
                new OrchestrationStage("enrich", StageKind.SCRIPT_REF, List.of("ingest"), null, List.of("id"), scriptRef, null, null),
                new OrchestrationStage("write_a", StageKind.SQL_MODEL, List.of("enrich"), targetSql, List.of("id"), null, null, null)
            )
        );

        var active = Map.<String, Object>of("revisionId", 5, "effectiveConfigChecksum", "approved-source",
            "classificationSeal", Map.of("effectiveLevel", "INTERNAL"));
        var committed = Map.<String, Object>of("taskRevisionId", 5, "effectiveConfigChecksum", "approved-source",
            "status", "success", "batchId", "batch-1");
        var dispatch = Map.of("expectedRevisionId", "5", "expectedChecksum", "approved-source", "targetSchema", "ods",
            "targetTable", "orders", "loadMode", "INCREMENTAL");
        when(ingestion.getActiveBulkLoadTask(TASK)).thenReturn(new ApiResponse<>(200, "OK", active));
        when(ingestion.getBulkLoadTaskRevision(TASK, 5L)).thenReturn(new ApiResponse<>(200, "OK", active));
        when(ingestionAccess.canonicalizeTaskPayloadIdentifiers(active)).thenReturn(active);
        when(ingestion.executeCheckedBulkLoad(eq(TASK), eq(dispatch), any())).thenReturn(new ApiResponse<>(202, "OK", Map.of("id", INGESTION_RUN, "status", "pending")));
        when(ingestion.getExecution(TASK, INGESTION_RUN)).thenReturn(new ApiResponse<>(200, "OK", committed));
        when(data.resolveCommittedIngestionOutput(TASK, INGESTION_RUN, 5L, committed, "ods", "orders"))
            .thenReturn(Optional.of(new UpstreamDataset(inputDataset, "batch-1")));
        when(scriptStudio.runScript(eq(scriptId), any(ScriptRunRequest.class), eq(DEPT), any()))
            .thenReturn(new ScriptRunResponse(scriptRunId, scriptId, 1, "exec-1", "SUCCESS", null, null, null, null, null, 0L, "analyst", null, 0, null, 60, "PYTHON", "RESTRICTED"));
        when(data.materialize(any(), eq("all-targets"), eq(TENANT), eq(modelId), eq(target), eq(plan.targetArtifacts()), eq(Map.of()), eq(DEPT)))
            .thenReturn(List.of(new WriteResult("write_a", UUID.randomUUID(), 9)));

        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
            "analyst", null, AuthorityUtils.createAuthorityList(AuthoritiesConstants.DEPT_DATA_OWNER)));

        var svc = service();
        UUID runId = svc.submit(TENANT, modelId, 3, "model-v3", ACTOR, DEPT, plan, 20).runId();
        for (int i = 0; i < 6; i++) {
            tick(svc);
        }

        var result = svc.view(svc.find(TENANT, modelId, ACTOR, runId));
        assertThat(result.overallStatus()).isEqualTo("SUCCESS");
        assertThat(result.stages()).extracting(ModelTransformPipelineOrchestrationService.StageExecutionResult::status)
            .containsExactly("SUCCESS", "SUCCESS", "SUCCESS");
        assertThat(result.stages().getLast().targetWrites().getFirst().rowsWritten()).isEqualTo(9);
        verify(scriptStudio).runScript(eq(scriptId), any(ScriptRunRequest.class), eq(DEPT), any());
    }

    @Test
    void scriptDirectlyConnectedToTargetFailsCleanlyWithUpstreamOutputUnavailable() {
        UUID scriptId = UUID.randomUUID();
        UUID scriptRunId = UUID.randomUUID();
        var scriptRef = new ScriptReference(scriptId.toString(), 1, "PYTHON", List.of(), 60);
        String targetSql = "with \"dts_step_write_a\" as (select \"i\".\"id\" from \"dts_stage_enrich\" i) select \"id\" from \"dts_step_write_a\"";
        var targetArtifact = new TargetSqlArtifact("write_a", "dwd.a", null, List.of("id"), targetSql);
        var plan = new OrchestrationPlan(
            1,
            List.of(),
            List.of(targetArtifact),
            List.of(
                new OrchestrationStage("enrich", StageKind.SCRIPT_REF, List.of(), null, List.of("id"), scriptRef, null, null),
                new OrchestrationStage("write_a", StageKind.SQL_MODEL, List.of("enrich"), targetSql, List.of("id"), null, null, null)
            )
        );
        when(scriptStudio.runScript(eq(scriptId), any(ScriptRunRequest.class), eq(DEPT), any()))
            .thenReturn(new ScriptRunResponse(scriptRunId, scriptId, 1, "exec-1", "SUCCESS", null, null, null, null, null, 0L, "analyst", null, 0, null, 60, "PYTHON", "RESTRICTED"));

        var svc = service();
        UUID runId = svc.submit(TENANT, modelId, 3, "model-v3", ACTOR, DEPT, plan, 20).runId();
        tick(svc);
        tick(svc);

        var result = svc.view(svc.find(TENANT, modelId, ACTOR, runId));
        assertThat(result.overallStatus()).isEqualTo("FAILED");
        assertThat(result.stages().get(0).status()).isEqualTo("SUCCESS");
        assertThat(result.stages().get(1).status()).isEqualTo("FAILED");
        assertThat(result.stages().get(1).errorMessage()).isEqualTo("MODEL_PIPELINE_UPSTREAM_OUTPUT_UNAVAILABLE");
        verify(data, never()).materialize(any(), any(), any(), any(), any(), any(), anyMap(), any());
    }

    @Test
    void bulkLoadRejectsUnsealedOrInsufficientClearanceAndNonAuthorRoles() {
        var load = new BulkLoadReference(TASK.toString(), "ods", "orders", "FULL");
        var plan = new OrchestrationPlan(
            1,
            List.of(),
            List.of(),
            List.of(new OrchestrationStage("ingest", StageKind.BULK_LOAD_REF, List.of(), null, List.of("id"), null, load, null))
        );

        // Non-modeling/non-maintainer authority rejected cleanly
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
            "viewer", null, AuthorityUtils.createAuthorityList(AuthoritiesConstants.EMPLOYEE)));
        var svc = service();
        UUID deniedRunId = svc.submit(TENANT, modelId, 3, "model-v3", ACTOR, DEPT, plan, 20).runId();
        tick(svc);
        var deniedResult = svc.view(svc.find(TENANT, modelId, ACTOR, deniedRunId));
        assertThat(deniedResult.overallStatus()).isEqualTo("FAILED");
        assertThat(deniedResult.stages().getFirst().errorMessage()).isEqualTo("BULK_LOAD_ACCESS_DENIED");

        // Authorized modeling author still blocked if task classificationSeal exceeds user clearance
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
            "owner", null, AuthorityUtils.createAuthorityList(AuthoritiesConstants.DEPT_DATA_OWNER)));
        var secretTask = Map.<String, Object>of("revisionId", 5, "effectiveConfigChecksum", "approved-source",
            "classificationSeal", Map.of("effectiveLevel", "SECRET"));
        when(ingestion.getActiveBulkLoadTask(TASK)).thenReturn(new ApiResponse<>(200, "OK", secretTask));
        when(ingestionAccess.canonicalizeTaskPayloadIdentifiers(secretTask)).thenReturn(secretTask);
        UUID clearanceRunId = svc.submit(TENANT, modelId, 3, "model-v3", ACTOR, DEPT, plan, 20).runId();
        tick(svc);
        var clearanceResult = svc.view(svc.find(TENANT, modelId, ACTOR, clearanceRunId));
        assertThat(clearanceResult.overallStatus()).isEqualTo("FAILED");
        assertThat(clearanceResult.stages().getFirst().errorMessage()).isEqualTo("MODEL_PIPELINE_STAGE_REJECTED");
        verify(ingestion, never()).executeCheckedBulkLoad(any(), any(), any());
    }

    private ModelPipelineRunService service() {
        var orchestrator = new ModelTransformPipelineOrchestrationService();
        orchestrator.setScriptStudioService(scriptStudio);
        return new ModelPipelineRunService(new ModelPipelineRunRepository(jdbc, json), models, modelAccess, identities, departments, classifications,
            data, orchestrator, scriptStudio, ingestion, ingestionAccess,
            new DataSourceTransactionManager(source));
    }

    private void tick(ModelPipelineRunService service) {
        jdbc.update("update modeling_graph_orchestration_run set next_step_at = current_timestamp - interval '1 second'");
        service.resumeDueRuns();
    }

    private static OrchestrationPlan plan() {
        var load = new BulkLoadReference(TASK.toString(), "ods", "orders", "UPSERT");
        var ingest = new OrchestrationStage("ingest", StageKind.BULK_LOAD_REF, List.of(), null, List.of("id"), null, load, null);
        String sql = "select id from dts_stage_ingest";
        var targetA = new TargetSqlArtifact("write_a", "dwd.a", null, List.of("id"), sql);
        var targetB = new TargetSqlArtifact("write_b", "dwd.b", null, List.of("id"), sql);
        List<OrchestrationStage> stages = List.of(ingest,
            new OrchestrationStage("write_a", StageKind.SQL_MODEL, List.of("ingest"), sql, List.of("id"), null, null, null),
            new OrchestrationStage("write_b", StageKind.SQL_MODEL, List.of("ingest"), sql, List.of("id"), null, null, null));
        return new OrchestrationPlan(1, List.of(), List.of(targetA, targetB), stages);
    }
}
