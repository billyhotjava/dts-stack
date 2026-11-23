package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelRecomputePreviewService;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputePreviewService.Preview;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/modeling/plans/{planId}/execution-bindings/{bindingId}/recompute-preview")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_OPERATORS)")
public class ModelRecomputePreviewResource {

    private final ModelRecomputePreviewService service;
    private final WarehousePlanActorProvider actors;
    private final String tenant;

    public ModelRecomputePreviewResource(ModelRecomputePreviewService service, WarehousePlanActorProvider actors,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service = service;
        this.actors = actors;
        this.tenant = tenant;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<Preview>> preview(@PathVariable UUID planId, @PathVariable UUID bindingId) {
        var result = service.preview(tenant, actors.currentActor().ownerId(), planId, bindingId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(result));
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> failure(ModelSpecException failure) {
        int status = switch (failure.kind()) {
            case BAD_REQUEST -> 400;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
            case PRECONDITION_REQUIRED -> 428;
            case UNPROCESSABLE -> 422;
        };
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(new ApiResponse<>(
            ResultStatus.ERROR.getCode(), failure.getMessage(), failure.code(), failure.details()));
    }
}
