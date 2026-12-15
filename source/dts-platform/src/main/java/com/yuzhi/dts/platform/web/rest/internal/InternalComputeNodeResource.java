package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.compute.ComputeNodeService;
import com.yuzhi.dts.platform.service.compute.NotebookWorkspaceService;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodeAdminView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodeUpsertRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.MaintenanceToggleRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookHubConfigUpdateRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookHubConfigView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookHubTestResult;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookProfileUpsertRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookProfileView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookSessionView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.OrphanContainerView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ReconcileReport;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal compute-node & notebook administration API consumed exclusively by {@code dts-admin}.
 */
@RestController
@RequestMapping("/api/internal/compute")
@PreAuthorize("hasAuthority('" + AuthoritiesConstants.SERVICE_INTERNAL + "')")
public class InternalComputeNodeResource {

    private final ComputeNodeService computeNodeService;
    private final NotebookWorkspaceService notebookWorkspaceService;

    public InternalComputeNodeResource(
        ComputeNodeService computeNodeService,
        NotebookWorkspaceService notebookWorkspaceService
    ) {
        this.computeNodeService = computeNodeService;
        this.notebookWorkspaceService = notebookWorkspaceService;
    }

    @GetMapping("/nodes")
    public ApiResponse<List<ComputeNodeAdminView>> listNodes() {
        return ApiResponses.ok(computeNodeService.listAdminNodes());
    }

    @GetMapping("/nodes/{nodeId}")
    public ApiResponse<ComputeNodeAdminView> getNode(@PathVariable UUID nodeId) {
        return ApiResponses.ok(computeNodeService.getAdminNode(nodeId));
    }

    @PostMapping("/nodes")
    public ApiResponse<ComputeNodeAdminView> createNode(@RequestBody ComputeNodeUpsertRequest request) {
        return ApiResponses.ok(computeNodeService.createNode(request));
    }

    @PutMapping("/nodes/{nodeId}")
    public ApiResponse<ComputeNodeAdminView> updateNode(
        @PathVariable UUID nodeId,
        @RequestBody ComputeNodeUpsertRequest request
    ) {
        return ApiResponses.ok(computeNodeService.updateNode(nodeId, request));
    }

    @PutMapping("/nodes/{nodeId}/maintenance")
    public ApiResponse<ComputeNodeAdminView> setMaintenance(
        @PathVariable UUID nodeId,
        @RequestBody MaintenanceToggleRequest request
    ) {
        return ApiResponses.ok(computeNodeService.setMaintenance(nodeId, request));
    }

    @PostMapping("/nodes/{nodeId}/retire")
    public ApiResponse<ComputeNodeAdminView> retireNode(@PathVariable UUID nodeId) {
        return ApiResponses.ok(computeNodeService.retireNode(nodeId));
    }

    @PostMapping("/nodes/{nodeId}/probe")
    public ApiResponse<ComputeNodeAdminView> probeNode(@PathVariable UUID nodeId) {
        return ApiResponses.ok(computeNodeService.probeNode(nodeId));
    }

    @GetMapping("/profiles")
    public ApiResponse<List<NotebookProfileView>> listProfiles() {
        return ApiResponses.ok(computeNodeService.listProfiles(false));
    }

    @PostMapping("/profiles")
    public ApiResponse<NotebookProfileView> createProfile(@RequestBody NotebookProfileUpsertRequest request) {
        return ApiResponses.ok(computeNodeService.createProfile(request));
    }

    @PutMapping("/profiles/{profileId}")
    public ApiResponse<NotebookProfileView> updateProfile(
        @PathVariable UUID profileId,
        @RequestBody NotebookProfileUpsertRequest request
    ) {
        return ApiResponses.ok(computeNodeService.updateProfile(profileId, request));
    }

    @GetMapping("/sessions")
    public ApiResponse<List<NotebookSessionView>> listSessions() {
        return ApiResponses.ok(notebookWorkspaceService.listAllSessionsForAdmin());
    }

    @PostMapping("/sessions/{sessionId}/force-stop")
    public ApiResponse<NotebookSessionView> forceStopSession(@PathVariable UUID sessionId, Principal principal) {
        return ApiResponses.ok(notebookWorkspaceService.forceStopSession(sessionId, principal));
    }

    @GetMapping("/orphans")
    public ApiResponse<List<OrphanContainerView>> listOrphans() {
        return ApiResponses.ok(notebookWorkspaceService.listOrphanContainers());
    }

    @PostMapping("/reconcile")
    public ApiResponse<ReconcileReport> reconcile() {
        return ApiResponses.ok(notebookWorkspaceService.reconcileAllocationsAndSessions());
    }

    @GetMapping("/hub")
    public ApiResponse<NotebookHubConfigView> getHubConfig() {
        return ApiResponses.ok(computeNodeService.getHubConfig());
    }

    @PutMapping("/hub")
    public ApiResponse<NotebookHubConfigView> updateHubConfig(@RequestBody NotebookHubConfigUpdateRequest request) {
        return ApiResponses.ok(computeNodeService.updateHubConfig(request));
    }

    @PostMapping("/hub/test")
    public ApiResponse<NotebookHubTestResult> testHub(@RequestBody(required = false) NotebookHubConfigUpdateRequest request) {
        return ApiResponses.ok(computeNodeService.testHubConnection(request));
    }
}
