package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineRunService;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipelineOrchestrationService;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtCompiler;
import java.security.Principal;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Static inspection plus State-Pull multi-stage orchestration compilation and controlled execution. */
@RestController
@RequestMapping("/api/modeling/model-specs/{id}/implementation/pipeline")
public class ModelTransformPipelineResource {
    private static final ModelTransformPipelineOrchestrationService DEFAULT_ORCHESTRATION_SERVICE =
        new ModelTransformPipelineOrchestrationService();

    @Autowired
    private com.yuzhi.dts.platform.service.modeling.ModelNodePreviewService previews;
    @Autowired
    private com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider actors;
    @Autowired(required = false)
    private ModelTransformPipelineOrchestrationService orchestrationService;
    @Autowired
    private ModelPipelineRunService pipelineRuns;
    private final ModelSpecApplicationService models;
    private final String tenant;
    public ModelTransformPipelineResource(ModelSpecApplicationService models,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.models = models;
        this.tenant = tenant;
    }

    public void setOrchestrationService(ModelTransformPipelineOrchestrationService orchestrationService) {
        this.orchestrationService = orchestrationService;
    }

    private ModelTransformPipelineOrchestrationService resolveOrchestrationService() {
        return orchestrationService != null ? orchestrationService : DEFAULT_ORCHESTRATION_SERVICE;
    }
    public record Request(int modelRevision, String modelChecksum, int inputCount, Object pipeline) {}
    public record Result(UUID modelSpecId, int modelRevision, String modelChecksum,
        ModelTransformPipeline.Inspection inspection, String executionStatus) {}

    @PostMapping("/inspect")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Result>> inspect(@PathVariable UUID id, @RequestBody Request request) {
        var owner = models.get(tenant, id);
        if (request == null || request.inputCount() < 1 || request.inputCount() > 200) {
            throw new ModelSpecException("IMPLEMENTATION_PIPELINE_REQUEST_INVALID", "请提供有效的加工来源与步骤",
                ModelSpecException.Kind.BAD_REQUEST);
        }
        if (owner.revision() != request.modelRevision() || !Objects.equals(owner.checksum(), request.modelChecksum())) {
            throw new ModelSpecException("MODEL_SPEC_REVISION_CONFLICT", "模型设计版本已变化，请保留配置并重新核对",
                ModelSpecException.Kind.CONFLICT);
        }
        var inspection = ModelTransformPipeline.inspect(request.pipeline(), request.inputCount(), owner.fields());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            new Result(id, owner.revision(), owner.checksum(), inspection, "NOT_EXECUTED")));
    }

    public record StepRequest(int modelRevision, String modelChecksum, int inputCount, Object pipeline, String selectedStepId) {}
    public record StepResult(UUID modelSpecId, int modelRevision, String modelChecksum,
        ModelTransformPipeline.Inspection inspection, String inspectedStepId, String executionStatus) {}

    @PostMapping("/previews")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelNodePreviewService.Result>> preview(
        @PathVariable UUID id,@RequestBody com.yuzhi.dts.platform.service.modeling.ModelNodePreviewService.Request request) {
        var actor=actors.currentActor();
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            previews.submit(tenant,actor.ownerId(),actor.ownerDepartmentId(),id,request)));
    }

    @GetMapping("/previews/{previewId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelNodePreviewService.Result>> previewResult(
        @PathVariable UUID id,@PathVariable UUID previewId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            previews.get(tenant,actors.currentActor().ownerId(),id,previewId)));
    }

    @PostMapping("/previews/{previewId}/cancel")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelNodePreviewService.Result>> cancelPreview(
        @PathVariable UUID id,@PathVariable UUID previewId) throws java.sql.SQLException {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            previews.cancel(tenant,actors.currentActor().ownerId(),id,previewId)));
    }

    @GetMapping("/sources/{sourceId}/committed-batch/{taskId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact>> previewBatch(
        @PathVariable UUID id,@PathVariable UUID sourceId,@PathVariable long taskId,@RequestParam String environment) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            previews.selectBatch(tenant,id,sourceId,taskId,environment)));
    }

    @PostMapping("/inspect-step")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<StepResult>> inspectStep(@PathVariable UUID id, @RequestBody StepRequest request) {
        var owner = models.get(tenant, id);
        if (request == null || request.inputCount() < 1 || request.inputCount() > 200 ||
            request.selectedStepId() == null || request.selectedStepId().isBlank()) {
            throw new ModelSpecException("IMPLEMENTATION_PIPELINE_REQUEST_INVALID", "请提供有效的加工来源与选中步骤",
                ModelSpecException.Kind.BAD_REQUEST);
        }
        if (owner.revision() != request.modelRevision() || !Objects.equals(owner.checksum(), request.modelChecksum())) {
            throw new ModelSpecException("MODEL_SPEC_REVISION_CONFLICT", "模型设计版本已变化，请保留配置并重新核对",
                ModelSpecException.Kind.CONFLICT);
        }
        var inspection = ModelTransformPipeline.inspectStep(request.pipeline(), request.inputCount(), request.selectedStepId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            new StepResult(id, owner.revision(), owner.checksum(), inspection, request.selectedStepId(), "NOT_EXECUTED")));
    }

    public record OrchestrateCompileRequest(Integer modelRevision, String modelChecksum, Map<String, Object> pipeline) {}
    public record OrchestrateCompileResult(UUID modelSpecId, int modelRevision, String modelChecksum,
        ModelTransformPipeline.OrchestrationPlan plan, String executionStatus) {}

    public record OrchestrateExecuteRequest(Integer modelRevision, String modelChecksum, Map<String, Object> pipeline,
        Boolean dryRun, Integer maxPreviewRows) {}
    public record OrchestrateExecuteResult(UUID modelSpecId, int modelRevision, String modelChecksum,
        ModelTransformPipelineOrchestrationService.ExecutionResult execution) {}

    @PostMapping("/orchestrate/compile")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<OrchestrateCompileResult>> compileOrchestration(
        @PathVariable UUID id,
        @RequestBody OrchestrateCompileRequest request
    ) {
        var owner = models.get(tenant, id);
        if (request == null || request.pipeline() == null) {
            throw new ModelSpecException("IMPLEMENTATION_PIPELINE_REQUEST_INVALID", "请提供有效的编排加工步骤配置",
                ModelSpecException.Kind.BAD_REQUEST);
        }
        if ((request.modelRevision() != null && owner.revision() != request.modelRevision()) ||
            (request.modelChecksum() != null && !Objects.equals(owner.checksum(), request.modelChecksum()))) {
            throw new ModelSpecException("MODEL_SPEC_REVISION_CONFLICT", "模型设计版本已变化，请保留配置并重新核对",
                ModelSpecException.Kind.CONFLICT);
        }
        var plan = resolveOrchestrationService().compile(request.pipeline());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            new OrchestrateCompileResult(id, owner.revision(), owner.checksum(), plan, "NOT_EXECUTED")));
    }

    @PostMapping("/orchestrate/execute")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<OrchestrateExecuteResult>> executeOrchestration(
        @PathVariable UUID id,
        @RequestBody OrchestrateExecuteRequest request,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDeptHeader,
        Principal principal
    ) {
        var owner = models.get(tenant, id);
        if (request == null || request.pipeline() == null) {
            throw new ModelSpecException("IMPLEMENTATION_PIPELINE_REQUEST_INVALID", "请提供有效的编排加工步骤配置",
                ModelSpecException.Kind.BAD_REQUEST);
        }
        if ((request.modelRevision() != null && owner.revision() != request.modelRevision()) ||
            (request.modelChecksum() != null && !Objects.equals(owner.checksum(), request.modelChecksum()))) {
            throw new ModelSpecException("MODEL_SPEC_REVISION_CONFLICT", "模型设计版本已变化，请保留配置并重新核对",
                ModelSpecException.Kind.CONFLICT);
        }
        boolean dryRun = request.dryRun() == null || request.dryRun();
        var orchestrator = resolveOrchestrationService();
        var plan = orchestrator.compile(request.pipeline());
        boolean writesOrDispatches = !plan.targetArtifacts().isEmpty() || plan.stages().stream()
            .anyMatch(stage -> stage.stageKind() != ModelTransformPipeline.StageKind.SQL_MODEL);
        if (!dryRun && writesOrDispatches) {
            if (request.modelRevision() == null || request.modelChecksum() == null) {
                throw new ModelSpecException("MODEL_SPEC_REVISION_REQUIRED", "执行编排须指定模型设计版本",
                    ModelSpecException.Kind.PRECONDITION_REQUIRED);
            }
            var submitted = pipelineRuns.submit(tenant, id, owner.revision(), owner.checksum(), actors.currentActor().ownerId(),
                activeDeptHeader, plan, request.maxPreviewRows());
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
                new OrchestrateExecuteResult(id, owner.revision(), owner.checksum(), submitted)));
        }
        var execution = orchestrator.executePreview(plan, dryRun, request.maxPreviewRows(), activeDeptHeader);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            new OrchestrateExecuteResult(id, owner.revision(), owner.checksum(), execution)));
    }

    @GetMapping("/orchestrate/runs/{runId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<OrchestrateExecuteResult>> orchestrationRun(@PathVariable UUID id, @PathVariable UUID runId) {
        models.get(tenant, id);
        var run = pipelineRuns.find(tenant, id, actors.currentActor().ownerId(), runId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            new OrchestrateExecuteResult(id, run.modelRevision(), run.modelChecksum(), pipelineRuns.view(run))));
    }

    @ExceptionHandler(ModelingDbtCompiler.CompileException.class)
    public ResponseEntity<ApiResponse<Object>> invalid(ModelingDbtCompiler.CompileException exception) {
        String[] parts = exception.getMessage().split(":", 2);
        return ResponseEntity.unprocessableEntity().body(new ApiResponse<>(ResultStatus.ERROR.getCode(),
            "加工步骤配置不合法，请核对错误位置", parts[0],
            java.util.Map.of("location", parts.length == 2 ? parts[1] : "pipeline")));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Object>> invalidValue(IllegalArgumentException exception) {
        return ResponseEntity.unprocessableEntity().body(new ApiResponse<>(ResultStatus.ERROR.getCode(),
            "步骤字段类型或参数不合法，请检查声明类型与配置", "IMPLEMENTATION_PIPELINE_VALUE_INVALID", null));
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> failure(ModelSpecException exception) {
        HttpStatus status = switch (exception.kind()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(),
            exception.getMessage(), exception.code(), exception.details()));
    }
}
