package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelVersionGraphService;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/modeling/plans/{planId}/version-graphs")
@PreAuthorize("isAuthenticated()")
public class ModelVersionGraphResource {
    private final ModelVersionGraphService service;
    private final WarehousePlanActorProvider actors;
    private final String tenant;
    public ModelVersionGraphResource(ModelVersionGraphService service,WarehousePlanActorProvider actors,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) { this.service=service; this.actors=actors; this.tenant=tenant; }
    @GetMapping("/options")
    public ResponseEntity<ApiResponse<ModelVersionGraphService.Options>> options(@PathVariable UUID planId,@RequestParam(required=false) UUID bindingId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(service.options(tenant,actors.currentActor().ownerId(),planId,bindingId)));
    }
    @GetMapping
    public ResponseEntity<ApiResponse<ModelVersionGraphService.Graph>> read(@PathVariable UUID planId,@RequestParam UUID bindingId,@RequestParam(required=false) UUID runGroupId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(service.read(tenant,actors.currentActor().ownerId(),planId,bindingId,runGroupId)));
    }
    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> invalid(ModelSpecException error) {
        int status=switch(error.kind()) { case BAD_REQUEST->400; case UNPROCESSABLE->422; case FORBIDDEN->403; case NOT_FOUND->404; case CONFLICT->409; case PRECONDITION_REQUIRED->428; };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(),error.getMessage(),error.code(),error.details()));
    }
    @ExceptionHandler(PlanExecutionException.class)
    public ResponseEntity<ApiResponse<Void>> forbidden(PlanExecutionException error) {
        int status=switch(error.kind()) { case INVALID->400; case FORBIDDEN->403; case NOT_FOUND->404; case CONFLICT->409; case UNAVAILABLE->503; };
        return ResponseEntity.status(status).body(ApiResponses.error(error.code(),error.getMessage()));
    }
}
