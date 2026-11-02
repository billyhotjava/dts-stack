package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException;
import com.yuzhi.dts.platform.service.modeling.OdsRebuildService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/modeling/model-specs/{model}/ods-rebuild")
public class OdsRebuildResource {
    private final OdsRebuildService service;
    private final String tenant;

    public OdsRebuildResource(
            OdsRebuildService service,
            @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service = service;
        this.tenant = tenant;
    }

    @GetMapping("/preview")
    public ApiResponse<OdsRebuildService.Preview> preview(@PathVariable UUID model) {
        return ApiResponses.ok(service.preview(tenant, model));
    }

    @GetMapping
    public ApiResponse<List<OdsRebuildService.View>> list(@PathVariable UUID model) {
        return ApiResponses.ok(service.list(tenant, model));
    }

    @PostMapping
    public ApiResponse<OdsRebuildService.View> start(
            @PathVariable UUID model, @RequestBody OdsRebuildService.Start command) {
        return ApiResponses.ok(service.start(tenant, model, command));
    }

    @PostMapping("/{id}/{action}")
    public ApiResponse<OdsRebuildService.View> act(
            @PathVariable UUID model,
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestBody OdsRebuildService.Command command) {
        return ApiResponses.ok(service.act(tenant, model, id, action, command));
    }

    @ExceptionHandler(ModelReleaseCandidateException.class)
    public ResponseEntity<ApiResponse<Object>> error(ModelReleaseCandidateException ex) {
        var status =
                ex.kind() == ModelReleaseCandidateException.Kind.FORBIDDEN
                        ? HttpStatus.FORBIDDEN
                        : HttpStatus.CONFLICT;
        return ResponseEntity.status(status)
                .body(
                        new ApiResponse<>(
                                ResultStatus.ERROR.getCode(),
                                ex.getMessage(),
                                ex.code(),
                                ex.details()));
    }
}
