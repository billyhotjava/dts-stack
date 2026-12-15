package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.compute.NotebookWorkspaceService;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AllocationVerifyRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AllocationVerifyResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authoritative pre-start verification endpoint invoked by JupyterHub {@code DtsNodeDockerSpawner}.
 */
@RestController
@RequestMapping("/api/internal/notebooks/allocations")
@PreAuthorize("hasAuthority('" + AuthoritiesConstants.SERVICE_INTERNAL + "')")
public class InternalNotebookAllocationResource {

    private final NotebookWorkspaceService notebookWorkspaceService;

    public InternalNotebookAllocationResource(NotebookWorkspaceService notebookWorkspaceService) {
        this.notebookWorkspaceService = notebookWorkspaceService;
    }

    @PostMapping("/verify")
    public ApiResponse<AllocationVerifyResponse> verify(@RequestBody AllocationVerifyRequest request) {
        return ApiResponses.ok(notebookWorkspaceService.verifyAllocation(request));
    }
}
