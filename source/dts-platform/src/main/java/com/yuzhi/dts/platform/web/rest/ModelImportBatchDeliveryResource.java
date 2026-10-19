package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchDeliveryService;
import com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchDeliveryService.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/modeling/model-spec-imports")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_DUTIES)")
public class ModelImportBatchDeliveryResource {
    private final ModelImportBatchDeliveryService delivery;
    public ModelImportBatchDeliveryResource(ModelImportBatchDeliveryService delivery) { this.delivery = delivery; }

    @GetMapping("/delivery-history")
    public ApiResponse<List<HistoryRow>> history(@RequestParam UUID planId) { return ApiResponses.ok(delivery.history(planId)); }
    @GetMapping("/{runId}/delivery")
    public ApiResponse<BatchView> get(@PathVariable UUID runId, @RequestParam(required = false) String environment) {
        return ApiResponses.ok(delivery.get(runId, environment));
    }
    @PostMapping("/{runId}/delivery/build")
    public ApiResponse<CommandResult> start(@PathVariable UUID runId, @RequestBody StartRequest request) {
        return ApiResponses.ok(delivery.start(runId, request));
    }
    @PostMapping("/{runId}/delivery/{candidateId}/{action}")
    public ApiResponse<CommandResult> action(@PathVariable UUID runId, @PathVariable UUID candidateId,
        @PathVariable String action, @RequestBody ActionRequest request) {
        return ApiResponses.ok(delivery.action(runId, candidateId, action, request));
    }
    @ExceptionHandler(com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.class)
    public org.springframework.http.ResponseEntity<ApiResponse<Object>> handleCandidate(
        com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException exception) {
        var status = switch (exception.kind()) {
            case BAD_REQUEST -> org.springframework.http.HttpStatus.BAD_REQUEST;
            case FORBIDDEN -> org.springframework.http.HttpStatus.FORBIDDEN;
            case NOT_FOUND -> org.springframework.http.HttpStatus.NOT_FOUND;
            case CONFLICT -> org.springframework.http.HttpStatus.CONFLICT;
            case UNPROCESSABLE -> org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY;
            case PRECONDITION_REQUIRED -> org.springframework.http.HttpStatus.PRECONDITION_REQUIRED;
        };
        return org.springframework.http.ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(),
            exception.getMessage(), exception.code(), exception.details()));
    }
    @ExceptionHandler({IllegalArgumentException.class, org.springframework.http.converter.HttpMessageNotReadableException.class})
    public org.springframework.http.ResponseEntity<ApiResponse<Object>> handleInvalid(Exception exception) {
        return org.springframework.http.ResponseEntity.badRequest().body(ApiResponses.error("MODEL_IMPORT_BATCH_REQUEST_INVALID", "批次请求无效，请检查后重试"));
    }

}
