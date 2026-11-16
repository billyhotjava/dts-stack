package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.Deployment;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionJobDeploymentService;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionJobDeploymentService.Options;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionJobDeploymentService.Request;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/modeling/plans/{planId}/execution-bindings")
public class ModelDefinitionJobDeploymentResource {
    private final ModelDefinitionJobDeploymentService service;
    private final WarehousePlanActorProvider actors;
    private final String tenant;
    public ModelDefinitionJobDeploymentResource(ModelDefinitionJobDeploymentService service,WarehousePlanActorProvider actors,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service=service;this.actors=actors;this.tenant=tenant;
    }
    @GetMapping("/definition-publications")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_DUTIES)")
    public ApiResponse<Options> options(@PathVariable UUID planId,@RequestParam String environment,
        @RequestParam(required=false) UUID afterModelId,@RequestParam(defaultValue="100") int pageSize) {
        return ApiResponses.ok(service.options(tenant,actors.currentActor().ownerId(),planId,environment,afterModelId,pageSize));
    }
    @PostMapping("/definition-deployments")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_OPERATORS)")
    public ResponseEntity<ApiResponse<Deployment>> deploy(@PathVariable UUID planId,@RequestBody Request request) {
        Deployment result=service.deploy(tenant,actors.currentActor().ownerId(),planId,request);
        return ResponseEntity.status(result.replayed() ? 200 : 202).body(ApiResponses.ok(result));
    }
    @GetMapping("/{bindingId}/scope")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_DUTIES)")
    public ApiResponse<List<com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.FixedScopeEntry>> scope(
        @PathVariable UUID planId,@PathVariable UUID bindingId) {
        return ApiResponses.ok(service.fixedScope(tenant,actors.currentActor().ownerId(),planId,bindingId));
    }

    @ExceptionHandler(PlanExecutionException.class)
    public ResponseEntity<Map<String,String>> handle(PlanExecutionException failure) {
        int status=switch(failure.kind()) {
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case INVALID -> 400;
            case CONFLICT -> 409;
            case UNAVAILABLE -> 503;
        };
        return ResponseEntity.status(status).body(Map.of("code",failure.code(),"message",failure.getMessage()));
    }
}
