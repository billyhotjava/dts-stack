package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.development.ScriptStudioService;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunResponse;
import com.yuzhi.dts.platform.service.security.CatalogBoundReadService;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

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

    public record TargetWrite(UUID datasetId, long rowsWritten) {}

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
        String errorMessage,
        List<TargetWrite> targetWrites
    ) {
        public StageExecutionResult(
            String stageId, ModelTransformPipeline.StageKind stageKind, List<String> upstreamStageIds, String status,
            String summary, String sql, List<String> outputFields, String branchKey, Integer previewRowCount,
            List<Map<String, Object>> previewRows, ScriptStageExecution scriptExecution, BulkLoadStagePlan bulkLoadPlan,
            String errorMessage
        ) {
            this(stageId, stageKind, upstreamStageIds, status, summary, sql, outputFields, branchKey, previewRowCount,
                previewRows, scriptExecution, bulkLoadPlan, errorMessage, List.of());
        }
        public StageExecutionResult {
            upstreamStageIds = upstreamStageIds == null ? List.of() : List.copyOf(upstreamStageIds);
            outputFields = outputFields == null ? List.of() : List.copyOf(outputFields);
            previewRows = previewRows == null ? List.of() : List.copyOf(previewRows);
            targetWrites = targetWrites == null ? List.of() : List.copyOf(targetWrites);
        }
    }

    public record ExecutionResult(
        int schemaVersion,
        boolean dryRun,
        String overallStatus,
        ModelTransformPipeline.OrchestrationPlan plan,
        List<StageExecutionResult> stages,
        UUID runId,
        String failureCode
    ) {
        public ExecutionResult(int schemaVersion, boolean dryRun, String overallStatus,
            ModelTransformPipeline.OrchestrationPlan plan, List<StageExecutionResult> stages) {
            this(schemaVersion, dryRun, overallStatus, plan, stages, null, null);
        }
        public ExecutionResult {
            stages = stages == null ? List.of() : List.copyOf(stages);
        }
    }

    public ModelTransformPipeline.OrchestrationPlan compile(Map<String, Object> rawPipeline) {
        return ModelTransformPipeline.compileOrchestration(rawPipeline);
    }

    public ExecutionResult executePreview(
        ModelTransformPipeline.OrchestrationPlan plan,
        boolean dryRun,
        Integer maxPreviewRows,
        String activeDeptHeader
    ) {
        if (!dryRun && (!plan.targetArtifacts().isEmpty() || plan.stages().stream()
            .anyMatch(stage -> stage.stageKind() != ModelTransformPipeline.StageKind.SQL_MODEL))) {
            throw new IllegalArgumentException("实际写入或提交任务须使用持久化编排入口");
        }
        int resolvedMaxRows = resolveMaxPreviewRows(maxPreviewRows);
        List<StageExecutionResult> results = new ArrayList<>(plan.stages().size());
        for (ModelTransformPipeline.OrchestrationStage stage : plan.stages()) {
            results.add(switch (stage.stageKind()) {
                case SQL_MODEL -> executeSqlStage(stage, dryRun, resolvedMaxRows, activeDeptHeader);
                case SCRIPT_REF -> executeScriptStage(stage, true, activeDeptHeader, null);
                case BULK_LOAD_REF -> previewBulkLoad(stage);
            });
        }
        return new ExecutionResult(plan.schemaVersion(), dryRun, resolveOverallStatus(dryRun, results), plan, results);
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

    StageExecutionResult executeScriptStage(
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

    private static StageExecutionResult previewBulkLoad(ModelTransformPipeline.OrchestrationStage stage) {
        var ref = stage.bulkLoadRef();
        var plan = new BulkLoadStagePlan(ref.ingestionTaskId(), ref.targetSchema(), ref.targetTable(), ref.loadMode(),
            ref.targetSchema() + "." + ref.targetTable(), true, null, null);
        return new StageExecutionResult(stage.stageId(), stage.stageKind(), stage.upstreamStageIds(), "DRY_RUN",
            "目标名称和加载策略格式校验通过，未提交接入任务", null, stage.outputFields(), stage.branchKey(),
            null, List.of(), null, plan, null);
    }

    private static boolean hasUnresolvedPlaceholderRelation(String sql) {
        return sql.contains("\"dts_input_") || sql.contains("\"dts_stage_") || sql.contains("\"dts_baseline_");
    }

    static int resolveMaxPreviewRows(Integer requested) {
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
        if (results.stream().anyMatch(r -> "PLANNED".equals(r.status()))) return "INCOMPLETE";
        if (results.stream().anyMatch(r -> "PREVIEWED".equals(r.status()))) return "PREVIEWED";
        return "SUCCESS";
    }
}
