package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.compute.ComputeNodeService;
import com.yuzhi.dts.platform.service.compute.NotebookWorkspaceService;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AllocationVerifyRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AllocationVerifyResponse;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NodeAgentAuthView;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authoritative pre-start verification endpoint invoked by JupyterHub {@code DtsNodeAgentSpawner}.
 */
@RestController
@RequestMapping("/api/internal/notebooks/allocations")
@PreAuthorize("hasAuthority('" + AuthoritiesConstants.SERVICE_INTERNAL + "')")
public class InternalNotebookAllocationResource {

    private final NotebookWorkspaceService notebookWorkspaceService;
    private final ComputeNodeService computeNodeService;

    public InternalNotebookAllocationResource(
        NotebookWorkspaceService notebookWorkspaceService,
        ComputeNodeService computeNodeService
    ) {
        this.notebookWorkspaceService = notebookWorkspaceService;
        this.computeNodeService = computeNodeService;
    }

    @PostMapping("/verify")
    public ApiResponse<AllocationVerifyResponse> verify(@RequestBody AllocationVerifyRequest request) {
        return ApiResponses.ok(notebookWorkspaceService.verifyAllocation(request));
    }

    @GetMapping("/nodes/{nodeCode}/agent")
    public ApiResponse<NodeAgentAuthView> getNodeAgentAuth(@PathVariable String nodeCode) {
        return ApiResponses.ok(computeNodeService.getNodeAgentAuth(nodeCode));
    }
}
