package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.PlanExecutionDeploymentService;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionDeploymentService.DeployRequest;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionDeploymentService.PlanningDefaultPreview;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionDeploymentService.PlanningDefaultSync;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionDeploymentService.Publication;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.Deployment;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/modeling/plans/{planId}/execution-bindings")
public class PlanExecutionDeploymentResource {
    private final PlanExecutionDeploymentService service;
    private final WarehousePlanActorProvider actors;
    private final String tenant;
    public PlanExecutionDeploymentResource(PlanExecutionDeploymentService service, WarehousePlanActorProvider actors,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service=service; this.actors=actors; this.tenant=tenant;
    }
    @GetMapping("/publications")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_DUTIES)")
    public ApiResponse<List<Publication>> publications(@PathVariable UUID planId) {
        return ApiResponses.ok(service.publications(tenant, actors.currentActor().ownerId(), planId));
    }
    @PostMapping("/deploy")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_OPERATORS)")
    public ResponseEntity<ApiResponse<Deployment>> deploy(@PathVariable UUID planId, @RequestBody DeployRequest request) {
        Deployment result = service.deploy(tenant, actors.currentActor().ownerId(), planId, request);
        return ResponseEntity.status(result.replayed() ? 200 : 202).body(ApiResponses.ok(result));
    }
    @GetMapping("/planning-default")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_DUTIES)")
    public ApiResponse<PlanningDefaultPreview> planningDefault(@PathVariable UUID planId, @RequestParam String environment,
        @RequestParam String executionTargetKey) {
        return ApiResponses.ok(service.planningDefault(tenant, actors.currentActor().ownerId(), planId, environment, executionTargetKey));
    }
    @PostMapping("/planning-default/sync")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_OPERATORS)")
    public ResponseEntity<ApiResponse<Deployment>> syncPlanningDefault(@PathVariable UUID planId, @RequestBody PlanningDefaultSync request) {
        Deployment result = service.syncPlanningDefault(tenant, actors.currentActor().ownerId(), planId, request);
        return ResponseEntity.status(result.replayed() || request.bindingId() != null ? 200 : 202).body(ApiResponses.ok(result));
    }
    @PostMapping("/{bindingId}/enable")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_OPERATORS)")
    public ResponseEntity<ApiResponse<Void>> enable(@PathVariable UUID planId, @PathVariable UUID bindingId, @RequestBody EnableRequest request) {
        service.enable(tenant, actors.currentActor().ownerId(), planId, bindingId, request.version());
        return ResponseEntity.accepted().body(ApiResponses.ok(null));
    }
    @PostMapping("/{bindingId}/pause")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_OPERATORS)")
    public ResponseEntity<ApiResponse<Void>> pause(@PathVariable UUID planId, @PathVariable UUID bindingId, @RequestBody EnableRequest request) {
        service.pause(tenant, actors.currentActor().ownerId(), planId, bindingId, request.version());
        return ResponseEntity.accepted().body(ApiResponses.ok(null));
    }
    @GetMapping("/{bindingId}/scope")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_DUTIES)")
    public ApiResponse<List<PlanExecutionDeploymentRepository.FixedScopeEntry>> scope(@PathVariable UUID planId, @PathVariable UUID bindingId) {
        return ApiResponses.ok(service.fixedScope(tenant, actors.currentActor().ownerId(), planId, bindingId));
    }
    @ExceptionHandler(PlanExecutionException.class)
    public ResponseEntity<Map<String,String>> handle(PlanExecutionException failure) {
        int status = switch (failure.kind()) { case FORBIDDEN -> 403; case NOT_FOUND -> 404; case INVALID -> 400; case CONFLICT -> 409; case UNAVAILABLE -> 503; };
        return ResponseEntity.status(status).body(Map.of("code", failure.code(), "message", failure.getMessage()));
    }
    public record EnableRequest(int version) {}
}
