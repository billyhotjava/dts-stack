package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.development.ScriptStudioService;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunResponse;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.security.CatalogBoundReadService;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * State-Pull orchestration compiler and executor for multi-stage / multi-target transform pipelines.
 * Keeps zero coupling across major modules by referencing scripts and ingestion tasks only by ID/version.
 */
@Service
public class ModelTransformPipelineOrchestrationService {

    private static final int DEFAULT_MAX_PREVIEW_ROWS = 50;
    private static final int MAX_PREVIEW_ROWS_CAP = 100;

    @Autowired
    private CatalogBoundReadService catalogRead;

    @Autowired(required = false)
    private ScriptStudioService scriptStudioService;

    @Autowired
    private IngestionAccessDecisionService ingestionAccess;

    @Autowired
    private IngestionServiceClient ingestionClient;

    public ModelTransformPipelineOrchestrationService() {}

    public void setCatalogRead(CatalogBoundReadService catalogRead) {
        this.catalogRead = catalogRead;
    }

    public void setScriptStudioService(ScriptStudioService scriptStudioService) {
        this.scriptStudioService = scriptStudioService;
    }

    public record ScriptStageExecution(
        String scriptId,
        int versionNo,
        String scriptType,
        Integer timeoutSeconds,
        UUID runId,
        String executionId,
        String runStatus,
        String isolationMode,
        Integer exitCode
    ) {}

    public record BulkLoadStagePlan(
        String ingestionTaskId,
        String targetSchema,
        String targetTable,
        String loadMode,
        String qualifiedTarget,
        boolean targetValid,
        Long runId,
        String runStatus
    ) {}

    public record StageExecutionResult(
        String stageId,
        ModelTransformPipeline.StageKind stageKind,
        List<String> upstreamStageIds,
        String status,
        String summary,
        String sql,
        List<String> outputFields,
        String branchKey,
        Integer previewRowCount,
        List<Map<String, Object>> previewRows,
        ScriptStageExecution scriptExecution,
        BulkLoadStagePlan bulkLoadPlan,
        String errorMessage
    ) {
        public StageExecutionResult {
            upstreamStageIds = upstreamStageIds == null ? List.of() : List.copyOf(upstreamStageIds);
            outputFields = outputFields == null ? List.of() : List.copyOf(outputFields);
            previewRows = previewRows == null ? List.of() : List.copyOf(previewRows);
        }
    }

    public record ExecutionResult(
        int schemaVersion,
        boolean dryRun,
        String overallStatus,
        ModelTransformPipeline.OrchestrationPlan plan,
        List<StageExecutionResult> stages
    ) {
        public ExecutionResult {
            stages = stages == null ? List.of() : List.copyOf(stages);
        }
    }

    public ModelTransformPipeline.OrchestrationPlan compile(Map<String, Object> rawPipeline) {
        return ModelTransformPipeline.compileOrchestration(rawPipeline);
    }

    public ExecutionResult execute(
        Map<String, Object> rawPipeline,
        boolean dryRun,
        Integer maxPreviewRows,
        String activeDeptHeader,
        Principal principal
    ) {
        ModelTransformPipeline.OrchestrationPlan plan = ModelTransformPipeline.compileOrchestration(rawPipeline);
        int resolvedMaxRows = resolveMaxPreviewRows(maxPreviewRows);

        List<StageExecutionResult> results = new ArrayList<>(plan.stages().size());
        Map<String, String> stageStatuses = new LinkedHashMap<>();

        for (ModelTransformPipeline.OrchestrationStage stage : plan.stages()) {
            boolean upstreamFailed = stage.upstreamStageIds().stream()
                .map(stageStatuses::get)
                .anyMatch(st -> "FAILED".equals(st) || "SKIPPED".equals(st));
            boolean upstreamPending = !dryRun && !stage.upstreamStageIds().isEmpty() && (
                stage.stageKind() != ModelTransformPipeline.StageKind.SQL_MODEL || stage.upstreamStageIds().stream()
                    .map(stageStatuses::get)
                    .anyMatch(st -> st == null || "DISPATCHED".equals(st) || "PLANNED".equals(st) || "BLOCKED".equals(st))
            );
            if (upstreamFailed || upstreamPending) {
                StageExecutionResult skipped = new StageExecutionResult(
                    stage.stageId(),
                    stage.stageKind(),
                    stage.upstreamStageIds(),
                    upstreamFailed ? "SKIPPED" : "BLOCKED",
                    upstreamFailed ? "上游阶段执行失败，已跳过本阶段" : "上游阶段未产出可用结果，本阶段暂未执行",
                    stage.sql(),
                    stage.outputFields(),
                    stage.branchKey(),
                    null,
                    List.of(),
                    null,
                    null,
                    upstreamFailed ? "UPSTREAM_STAGE_FAILED" : null
                );
                results.add(skipped);
                stageStatuses.put(stage.stageId(), skipped.status());
                continue;
            }

            StageExecutionResult stageResult = switch (stage.stageKind()) {
                case SQL_MODEL -> executeSqlStage(stage, dryRun, resolvedMaxRows, activeDeptHeader);
                case SCRIPT_REF -> executeScriptStage(stage, dryRun, activeDeptHeader, principal);
                case BULK_LOAD_REF -> executeBulkLoadStage(stage, dryRun);
            };
            results.add(stageResult);
            stageStatuses.put(stage.stageId(), stageResult.status());
        }

        String overallStatus = resolveOverallStatus(dryRun, results);
        return new ExecutionResult(plan.schemaVersion(), dryRun, overallStatus, plan, results);
    }

    private StageExecutionResult executeSqlStage(
        ModelTransformPipeline.OrchestrationStage stage,
        boolean dryRun,
        int maxPreviewRows,
        String activeDeptHeader
    ) {
        String sql = stage.sql() == null ? "" : stage.sql().strip();
        if (dryRun) {
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "DRY_RUN",
                "SQL 阶段编译与校验通过（预演模式未执行查询）",
                sql,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                null,
                null,
                null
            );
        }
        if (hasUnresolvedPlaceholderRelation(sql)) {
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "PLANNED",
                "SQL 阶段已编译，但包含未绑定物理来源或非 SQL 上游占位引用，需在物理上下文执行",
                sql,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                null,
                null,
                null
            );
        }
        if (catalogRead == null) {
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "PLANNED",
                "SQL 阶段已编译（当前未初始化只读 SQL 执行器，返回编译计划）",
                sql,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                null,
                null,
                null
            );
        }
        try {
            List<Map<String, Object>> safeRows = catalogRead.execute(sql, null, activeDeptHeader, maxPreviewRows).rows();
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "PREVIEWED",
                "SQL 阶段受控只读执行完成，返回 " + safeRows.size() + " 行预览",
                sql,
                stage.outputFields(),
                stage.branchKey(),
                safeRows.size(),
                safeRows,
                null,
                null,
                null
            );
        } catch (Exception ex) {
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "FAILED",
                "SQL 阶段执行失败",
                sql,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                null,
                null,
                msg
            );
        }
    }

    private StageExecutionResult executeScriptStage(
        ModelTransformPipeline.OrchestrationStage stage,
        boolean dryRun,
        String activeDeptHeader,
        Principal principal
    ) {
        ModelTransformPipeline.ScriptReference ref = stage.scriptRef();
        if (ref == null) {
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "FAILED",
                "脚本阶段缺少脚本引用配置",
                null,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                null,
                null,
                "SCRIPT_REFERENCE_MISSING"
            );
        }
        if (dryRun) {
            ScriptStageExecution dryExec = new ScriptStageExecution(
                ref.scriptId(),
                ref.versionNo(),
                ref.scriptType(),
                ref.timeoutSeconds(),
                null,
                null,
                "DRY_RUN",
                null,
                null
            );
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "DRY_RUN",
                "脚本阶段 State-Pull 引用校验通过（预演模式未触发沙箱执行）",
                null,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                dryExec,
                null,
                null
            );
        }
        if (scriptStudioService == null) {
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "FAILED",
                "ScriptStudioService 未初始化，无法执行脚本阶段",
                null,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                new ScriptStageExecution(ref.scriptId(), ref.versionNo(), ref.scriptType(), ref.timeoutSeconds(), null, null, "FAILED", null, null),
                null,
                "SCRIPT_STUDIO_SERVICE_UNAVAILABLE"
            );
        }
        UUID scriptUuid;
        try {
            scriptUuid = UUID.fromString(ref.scriptId());
        } catch (IllegalArgumentException ex) {
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "FAILED",
                "脚本节点 scriptId 不是有效的脚本资产 UUID，无法委托 ScriptStudioService 执行",
                null,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                new ScriptStageExecution(ref.scriptId(), ref.versionNo(), ref.scriptType(), ref.timeoutSeconds(), null, null, "FAILED", null, null),
                null,
                "SCRIPT_ID_INVALID_UUID:" + ref.scriptId()
            );
        }
        try {
            ScriptRunResponse run = scriptStudioService.runScript(
                scriptUuid,
                new ScriptRunRequest(ref.versionNo(), ref.timeoutSeconds()),
                activeDeptHeader,
                principal
            );
            String runStatus = run.status() == null ? "PENDING" : run.status().trim().toUpperCase(Locale.ROOT);
            String stageStatus;
            String summary;
            if ("FAILED".equals(runStatus) || "CANCELED".equals(runStatus)) {
                stageStatus = "FAILED";
                summary = "脚本阶段沙箱执行失败 (executionId=" + run.executionId() + ")";
            } else if ("SUCCESS".equals(runStatus)) {
                stageStatus = "SUCCESS";
                summary = "脚本阶段通过 ScriptStudioService 沙箱执行成功 (executionId=" + run.executionId() + ")";
            } else {
                stageStatus = "DISPATCHED";
                summary = "脚本阶段已委托 ScriptStudioService 沙箱异步调度 (executionId=" + run.executionId() + ")";
            }
            ScriptStageExecution exec = new ScriptStageExecution(
                ref.scriptId(),
                ref.versionNo(),
                ref.scriptType(),
                ref.timeoutSeconds(),
                run.id(),
                run.executionId(),
                runStatus,
                run.isolationMode(),
                run.exitCode()
            );
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                stageStatus,
                summary,
                null,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                exec,
                null,
                "FAILED".equals(stageStatus) ? run.errorMessage() : null
            );
        } catch (Exception ex) {
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "FAILED",
                "委托 ScriptStudioService 执行脚本阶段失败",
                null,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                new ScriptStageExecution(ref.scriptId(), ref.versionNo(), ref.scriptType(), ref.timeoutSeconds(), null, null, "FAILED", null, null),
                null,
                msg
            );
        }
    }

    private StageExecutionResult executeBulkLoadStage(
        ModelTransformPipeline.OrchestrationStage stage,
        boolean dryRun
    ) {
        ModelTransformPipeline.BulkLoadReference ref = stage.bulkLoadRef();
        if (ref == null || !StringUtils.hasText(ref.targetSchema()) || !StringUtils.hasText(ref.targetTable()) || !StringUtils.hasText(ref.loadMode())) {
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "FAILED",
                "批量加载阶段缺少目标表或加载策略配置",
                null,
                stage.outputFields(),
                stage.branchKey(),
                null,
                List.of(),
                null,
                null,
                "BULK_LOAD_REFERENCE_MISSING"
            );
        }
        BulkLoadStagePlan plan = bulkLoadPlan(ref, dryRun, null, null);
        if (dryRun) {
            return bulkLoadResult(stage, plan, "DRY_RUN", "目标名称和加载策略格式校验通过，未提交接入任务", null);
        }
        if (!SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INFRA_MAINTAINERS)) {
            return bulkLoadResult(stage, plan, "FAILED", "当前用户无权运行批量加载任务", "BULK_LOAD_ACCESS_DENIED");
        }
        long taskId;
        try {
            taskId = Long.parseLong(ref.ingestionTaskId());
        } catch (NumberFormatException ex) {
            return bulkLoadResult(stage, plan, "FAILED", "批量加载须绑定有效的接入任务编号", "BULK_LOAD_TASK_INVALID");
        }
        Map<String, Object> task;
        try {
            task = ingestionAccess.requireTaskAccess(taskId, true);
        } catch (ResponseStatusException ex) {
            return bulkLoadResult(stage, plan, "FAILED", "接入任务不可访问或不可用", "BULK_LOAD_TASK_UNAVAILABLE");
        }
        if (!(task.get("effectiveConfigChecksum") instanceof String checksum) || !StringUtils.hasText(checksum)) {
            return bulkLoadResult(stage, plan, "FAILED", "接入任务没有已校验的配置版本", "BULK_LOAD_REVISION_MISSING");
        }
        ApiResponse<Map<String, Object>> response = ingestionClient.executeCheckedBulkLoad(taskId, Map.of(
            "expectedChecksum", checksum, "targetSchema", ref.targetSchema(), "targetTable", ref.targetTable(), "loadMode", ref.loadMode()));
        if (response.getStatus() < 200 || response.getStatus() >= 300 || response.getData() == null
            || !(response.getData().get("id") instanceof Number runId)) {
            return bulkLoadResult(stage, plan, "FAILED", "接入任务提交未确认，请核对任务版本、目标表、策略和执行记录",
                "BULK_LOAD_SUBMISSION_NOT_CONFIRMED");
        }
        String runStatus = String.valueOf(response.getData().get("status"));
        return bulkLoadResult(stage, bulkLoadPlan(ref, true, runId.longValue(), runStatus), "DISPATCHED",
            "接入任务已提交，可在接入执行记录中查看运行结果", null);
    }

    private static BulkLoadStagePlan bulkLoadPlan(ModelTransformPipeline.BulkLoadReference ref, boolean targetValid, Long runId, String runStatus) {
        return new BulkLoadStagePlan(ref.ingestionTaskId(), ref.targetSchema(), ref.targetTable(), ref.loadMode(),
            ref.targetSchema() + "." + ref.targetTable(), targetValid, runId, runStatus);
    }

    private static StageExecutionResult bulkLoadResult(
        ModelTransformPipeline.OrchestrationStage stage, BulkLoadStagePlan plan, String status, String summary, String error
    ) {
        return new StageExecutionResult(
            stage.stageId(),
            stage.stageKind(),
            stage.upstreamStageIds(),
            status,
            summary,
            null,
            stage.outputFields(),
            stage.branchKey(),
            null,
            List.of(),
            null,
            plan,
            error
        );
    }

    private static boolean hasUnresolvedPlaceholderRelation(String sql) {
        return sql.contains("\"dts_input_") || sql.contains("\"dts_stage_") || sql.contains("\"dts_baseline_");
    }

    private static int resolveMaxPreviewRows(Integer requested) {
        if (requested == null || requested <= 0) {
            return DEFAULT_MAX_PREVIEW_ROWS;
        }
        return Math.min(requested, MAX_PREVIEW_ROWS_CAP);
    }

    private static String resolveOverallStatus(boolean dryRun, List<StageExecutionResult> results) {
        if (dryRun) {
            return "DRY_RUN";
        }
        long failedCount = results.stream().filter(r -> "FAILED".equals(r.status()) || "SKIPPED".equals(r.status())).count();
        if (failedCount > 0) return failedCount == results.size() ? "FAILED" : "PARTIAL";
        if (results.stream().anyMatch(r -> "DISPATCHED".equals(r.status()))) return "DISPATCHED";
        if (results.stream().anyMatch(r -> "PLANNED".equals(r.status()) || "BLOCKED".equals(r.status()))) return "INCOMPLETE";
        if (results.stream().anyMatch(r -> "PREVIEWED".equals(r.status()))) return "PREVIEWED";
        return "SUCCESS";
    }
}
