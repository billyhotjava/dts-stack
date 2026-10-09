package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelFieldSourcePreviewService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;

@RestController
@RequestMapping("/api/modeling/model-specs/field-sources")
public class ModelFieldSourceResource {
    private final ModelFieldSourcePreviewService service;
    private final String tenant;
    public ModelFieldSourceResource(ModelFieldSourcePreviewService service,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) { this.service = service; this.tenant = tenant; }
    @PostMapping("/preview")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<ModelFieldSourcePreviewService.Preview> preview(@RequestBody ModelFieldSourcePreviewService.Request request) {
        return ApiResponses.ok(service.preview(tenant, request));
    }
    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> error(ModelSpecException exception) {
        HttpStatus status = switch (exception.kind()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST; case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case FORBIDDEN -> HttpStatus.FORBIDDEN; case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT; case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(), exception.getMessage(), exception.code(), exception.details()));
    }
}
