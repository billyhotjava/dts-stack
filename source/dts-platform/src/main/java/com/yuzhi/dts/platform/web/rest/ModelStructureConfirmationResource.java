package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelStructureConfirmationService;
import com.yuzhi.dts.platform.service.modeling.ModelStructureConfirmationService.Command;
import com.yuzhi.dts.platform.service.modeling.ModelStructureConfirmationService.Result;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/modeling/plans/{planId}/structure-ownership-confirmations")
public class ModelStructureConfirmationResource {
    private final ModelStructureConfirmationService service;
    private final WarehousePlanActorProvider actors;
    private final String tenant;

    public ModelStructureConfirmationResource(ModelStructureConfirmationService service, WarehousePlanActorProvider actors,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service = service;
        this.actors = actors;
        this.tenant = tenant;
    }

    @PostMapping
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_DUTIES)")
    public ResponseEntity<ApiResponse<Result>> confirm(@PathVariable UUID planId, @RequestBody Command command) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponses.ok(service.confirm(tenant, actors.currentActor().ownerId(), planId, command)));
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> invalid(ModelSpecException error) {
        int status = switch (error.kind()) {
            case BAD_REQUEST -> 400; case UNPROCESSABLE -> 422; case FORBIDDEN -> 403;
            case NOT_FOUND -> 404; case CONFLICT -> 409; case PRECONDITION_REQUIRED -> 428;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(), error.getMessage(), error.code(), error.details()));
    }

    @ExceptionHandler(PlanExecutionException.class)
    public ResponseEntity<ApiResponse<Void>> forbidden(PlanExecutionException error) {
        int status = switch (error.kind()) {
            case INVALID -> 400; case FORBIDDEN -> 403; case NOT_FOUND -> 404; case CONFLICT -> 409; case UNAVAILABLE -> 503;
        };
        return ResponseEntity.status(status).body(ApiResponses.error(error.code(), error.getMessage()));
    }
}
