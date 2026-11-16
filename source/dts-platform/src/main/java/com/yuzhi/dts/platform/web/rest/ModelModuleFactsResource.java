package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.View;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsService;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.DateRange;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/modeling/model-specs/{id}/facts")
public class ModelModuleFactsResource {
    private final ModelModuleFactsService service;
    private final String tenant;
    public ModelModuleFactsResource(ModelModuleFactsService service,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service = service;
        this.tenant = tenant;
    }

    @GetMapping("/scopes")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<java.util.List<com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.ScopeOption>>> scopes(
        @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(service.scopes(tenant, id)));
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<View>> read(@PathVariable UUID id, @RequestParam int revision,
        @RequestParam String checksum, @RequestParam String environment, @RequestParam String executionTargetKey,
        @RequestParam(required = false) String rangeField, @RequestParam(required = false) LocalDate fromInclusive,
        @RequestParam(required = false) LocalDate toExclusive, @RequestParam(required = false) UUID beforeRunId,
        @RequestParam(required = false) UUID beforeBindingId, @RequestParam(defaultValue = "10") int limit) {
        boolean requested = rangeField != null || fromInclusive != null || toExclusive != null;
        if (requested && (rangeField == null || fromInclusive == null || toExclusive == null)) {
            throw new ModelSpecException("MODEL_FACT_RANGE_INVALID", "范围字段、开始日期和结束日期须同时提供",
                ModelSpecException.Kind.BAD_REQUEST);
        }
        DateRange range = requested ? new DateRange(rangeField, fromInclusive, toExclusive) : null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(service.read(tenant, id,
            revision, checksum, environment, executionTargetKey, range, beforeRunId, beforeBindingId, limit)));
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> failure(ModelSpecException error) {
        int status = switch (error.kind()) {
            case BAD_REQUEST -> 400;
            case UNPROCESSABLE -> 422;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
            case PRECONDITION_REQUIRED -> 428;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(), error.getMessage(), error.code(), error.details()));
    }
}
