package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Planning returns immutable evidence only; creation never starts Airflow, DDL or model computation. */
@RestController
@RequestMapping("/api/modeling/plans/{planId}")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_OPERATORS)")
public class ModelRunPlanResource {
    private final ModelRunPlanService service;
    private final WarehousePlanActorProvider actors;
    private final String tenant;
    public ModelRunPlanResource(ModelRunPlanService service,WarehousePlanActorProvider actors,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service=service;this.actors=actors;this.tenant=tenant;
    }
    @PostMapping("/execution-bindings/{bindingId}/run-plans")
    public ResponseEntity<ApiResponse<View>> create(@PathVariable UUID planId,@PathVariable UUID bindingId,
        @RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Request request) {
        return response(service.create(tenant,actors.currentActor().ownerId(),planId,bindingId,key,request));
    }
    @GetMapping("/run-plans/{id}")
    public ResponseEntity<ApiResponse<View>> get(@PathVariable UUID planId,@PathVariable UUID id) {
        return response(service.get(tenant,actors.currentActor().ownerId(),planId,id));
    }
    @PostMapping("/execution-bindings/{bindingId}/run-policy")
    public ResponseEntity<ApiResponse<Object>> savePolicy(@PathVariable UUID planId,@PathVariable UUID bindingId,
        @RequestBody com.yuzhi.dts.platform.web.rest.PlanExecutionBindingResource.PlannedRunRequest request) {
        if(request==null || request.runPlanId()==null || request.checksum()==null) throw new ModelSpecException("MODEL_RUN_PLAN_REQUIRED",
            "请先生成运行计划",ModelSpecException.Kind.BAD_REQUEST);
        service.savePolicy(tenant,actors.currentActor().ownerId(),planId,bindingId,request.runPlanId(),request.checksum());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(null));
    }
    @GetMapping("/execution-bindings/{bindingId}/run-plan-options")
    public ResponseEntity<ApiResponse<ModelRunPlanService.Options>> options(@PathVariable UUID planId, @PathVariable UUID bindingId,
        @RequestParam(required = false) List<UUID> selectedModelSpecIds,
        @RequestParam(defaultValue = "false") boolean includeDownstream) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            service.optionsWithBatches(tenant, actors.currentActor().ownerId(), planId, bindingId, selectedModelSpecIds, includeDownstream)));
    }
    @GetMapping("/execution-bindings/{bindingId}/sources/{sourceId}/committed-batch/{taskId}")
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact>> selectBatch(
        @PathVariable UUID planId, @PathVariable UUID bindingId, @PathVariable UUID sourceId, @PathVariable long taskId,
        @RequestParam(required = false) List<UUID> selectedModelSpecIds,
        @RequestParam(defaultValue = "false") boolean includeDownstream) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            service.selectBatch(tenant, actors.currentActor().ownerId(), planId, bindingId, sourceId, taskId, selectedModelSpecIds, includeDownstream)));
    }
    @GetMapping("/execution-bindings/{bindingId}/sources/{sourceId}/table-snapshot")
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact>> selectTableSnapshot(
        @PathVariable UUID planId, @PathVariable UUID bindingId, @PathVariable UUID sourceId,
        @RequestParam(required = false) List<UUID> selectedModelSpecIds,
        @RequestParam(defaultValue = "false") boolean includeDownstream) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(
            service.selectTableSnapshot(tenant, actors.currentActor().ownerId(), planId, bindingId, sourceId, selectedModelSpecIds, includeDownstream)));
    }
    private static ResponseEntity<ApiResponse<View>> response(View value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).eTag("\"model-run-plan:"+value.id()+":"+value.checksum()+"\"")
            .body(ApiResponses.ok(value));
    }
    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> failure(ModelSpecException failure) {
        int status=switch(failure.kind()) {
            case BAD_REQUEST -> 400;case FORBIDDEN -> 403;case NOT_FOUND -> 404;case CONFLICT -> 409;
            case PRECONDITION_REQUIRED -> 428;case UNPROCESSABLE -> 422;
        };
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(new ApiResponse<>(
            ResultStatus.ERROR.getCode(),failure.getMessage(),failure.code(),failure.details()));
    }
}
