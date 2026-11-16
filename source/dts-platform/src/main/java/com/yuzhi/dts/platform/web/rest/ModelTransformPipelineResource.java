package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtCompiler;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Static inspection only: no source health, database connection, macro, DDL, saved revision or execution. */
@RestController
@RequestMapping("/api/modeling/model-specs/{id}/implementation/pipeline")
public class ModelTransformPipelineResource {
    private final ModelSpecApplicationService models;
    private final String tenant;
    public ModelTransformPipelineResource(ModelSpecApplicationService models,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.models = models;
        this.tenant = tenant;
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
