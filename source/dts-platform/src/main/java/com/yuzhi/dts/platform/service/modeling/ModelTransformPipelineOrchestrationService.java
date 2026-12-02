package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.development.ScriptStudioService;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunResponse;
import com.yuzhi.dts.platform.service.governance.PgStatementExecutor;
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

/**
 * State-Pull orchestration compiler and executor for multi-stage / multi-target transform pipelines.
 * Keeps zero coupling across major modules by referencing scripts and ingestion tasks only by ID/version.
 */
@Service
public class ModelTransformPipelineOrchestrationService {

    private static final int DEFAULT_MAX_PREVIEW_ROWS = 50;
    private static final int MAX_PREVIEW_ROWS_CAP = 100;

    @Autowired(required = false)
    private PgStatementExecutor pgStatementExecutor;

    @Autowired(required = false)
    private ScriptStudioService scriptStudioService;

    public ModelTransformPipelineOrchestrationService() {}

    public void setPgStatementExecutor(PgStatementExecutor pgStatementExecutor) {
        this.pgStatementExecutor = pgStatementExecutor;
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
        boolean targetValid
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
            if (upstreamFailed) {
                StageExecutionResult skipped = new StageExecutionResult(
                    stage.stageId(),
                    stage.stageKind(),
                    stage.upstreamStageIds(),
                    "SKIPPED",
                    "上游阶段未成功，已跳过本阶段执行",
                    stage.sql(),
                    stage.outputFields(),
                    stage.branchKey(),
                    null,
                    List.of(),
                    null,
                    null,
                    "UPSTREAM_STAGE_FAILED"
                );
                results.add(skipped);
                stageStatuses.put(stage.stageId(), skipped.status());
                continue;
            }

            StageExecutionResult stageResult = switch (stage.stageKind()) {
                case SQL_MODEL -> executeSqlStage(stage, dryRun, resolvedMaxRows);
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
        int maxPreviewRows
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
        if (pgStatementExecutor == null) {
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
            String wrapped = "SELECT * FROM (" + sql + ") _dts_orch_stage";
            List<Map<String, Object>> rows = pgStatementExecutor.executeQualityCheck(wrapped, maxPreviewRows);
            List<Map<String, Object>> safeRows = rows == null ? List.of() : rows;
            return new StageExecutionResult(
                stage.stageId(),
                stage.stageKind(),
                stage.upstreamStageIds(),
                "SUCCESS",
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
        String qualifiedTarget = ref.targetSchema() + "." + ref.targetTable();
        BulkLoadStagePlan plan = new BulkLoadStagePlan(
            ref.ingestionTaskId(),
            ref.targetSchema(),
            ref.targetTable(),
            ref.loadMode(),
            qualifiedTarget,
            true
        );
        return new StageExecutionResult(
            stage.stageId(),
            stage.stageKind(),
            stage.upstreamStageIds(),
            dryRun ? "DRY_RUN" : "PLANNED",
            "批量加载阶段 State-Pull 校验通过：采集任务 " + ref.ingestionTaskId() + " 按 " + ref.loadMode() + " 策略装载至 " + qualifiedTarget,
            null,
            stage.outputFields(),
            stage.branchKey(),
            null,
            List.of(),
            null,
            plan,
            null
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
        long failedCount = results.stream().filter(r -> "FAILED".equals(r.status())).count();
        long skippedCount = results.stream().filter(r -> "SKIPPED".equals(r.status())).count();
        if (failedCount == 0 && skippedCount == 0) {
            return "SUCCESS";
        }
        if (failedCount + skippedCount == results.size()) {
            return "FAILED";
        }
        return "PARTIAL";
    }
}
