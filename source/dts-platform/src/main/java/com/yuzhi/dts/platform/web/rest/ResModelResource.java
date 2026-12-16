package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ResModelService;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanApplicationService.WarehousePlanException;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ResModelResource {

    private final ResModelService models;

    public ResModelResource(ResModelService models) {
        this.models = models;
    }

    @PostMapping("/api/modeling/res-models")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
    public ResponseEntity<ApiResponse<ModelSpecView>> create(@Valid @RequestBody ResModelService.Request request) {
        var result = models.create(request);
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(ApiResponses.ok(result.modelSpec()));
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> modelError(ModelSpecException error) {
        HttpStatus status = switch (error.kind()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
        };
        String message = "MODEL_SPEC_IDEMPOTENCY_CONFLICT".equals(error.code())
            ? "专用表已有源模型，请沿用原模型名称、部门和数据域重试，或更换目标表"
            : error.getMessage();
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(), message, error.code(), error.details()));
    }

    @ExceptionHandler(WarehousePlanException.class)
    public ResponseEntity<ApiResponse<Object>> planError(WarehousePlanException error) {
        HttpStatus status = switch (error.code()) {
            case "WAREHOUSE_PLAN_NOT_FOUND" -> HttpStatus.NOT_FOUND;
            case "WAREHOUSE_PLAN_OWNER_FORBIDDEN" -> HttpStatus.FORBIDDEN;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(ApiResponses.error(error.code(), error.getMessage()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Object>> targetError(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(ApiResponses.error(error.getReason()));
    }
}
