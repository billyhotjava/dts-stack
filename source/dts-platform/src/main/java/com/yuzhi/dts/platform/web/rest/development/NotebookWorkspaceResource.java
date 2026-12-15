package com.yuzhi.dts.platform.web.rest.development;

import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.compute.ComputeNodeService;
import com.yuzhi.dts.platform.service.compute.NotebookWorkspaceService;
import com.yuzhi.dts.platform.service.compute.NotebookWorkspaceService.NotebookOperationException;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ArchiveNotebookRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodePublicView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookProfileView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookSessionView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.StartSessionRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.SwitchNodeRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptAssetResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/development/notebooks")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).CATALOG_MAINTAINERS)")
public class NotebookWorkspaceResource {

    private final ComputeNodeService computeNodeService;
    private final NotebookWorkspaceService notebookWorkspaceService;

    public NotebookWorkspaceResource(
        ComputeNodeService computeNodeService,
        NotebookWorkspaceService notebookWorkspaceService
    ) {
        this.computeNodeService = computeNodeService;
        this.notebookWorkspaceService = notebookWorkspaceService;
    }

    @GetMapping("/nodes")
    public ApiResponse<List<ComputeNodePublicView>> listNodes() {
        return ApiResponses.ok(computeNodeService.listSchedulablePublicNodes());
    }

    @GetMapping("/profiles")
    public ApiResponse<List<NotebookProfileView>> listProfiles() {
        return ApiResponses.ok(computeNodeService.listProfiles(true));
    }

    @GetMapping("/sessions/me")
    public ApiResponse<List<NotebookSessionView>> listMySessions(Principal principal) {
        return ApiResponses.ok(notebookWorkspaceService.listMySessions(resolveUser(principal)));
    }

    @PostMapping("/sessions/start")
    public ApiResponse<NotebookSessionView> startSession(
        @RequestBody StartSessionRequest request,
        Principal principal
    ) {
        return ApiResponses.ok(notebookWorkspaceService.startSession(resolveUser(principal), request, principal));
    }

    @PostMapping("/sessions/{sessionId}/switch-node")
    public ApiResponse<NotebookSessionView> switchNode(
        @PathVariable UUID sessionId,
        @RequestBody SwitchNodeRequest request,
        Principal principal
    ) {
        return ApiResponses.ok(notebookWorkspaceService.switchNode(sessionId, resolveUser(principal), request, principal));
    }

    @PostMapping("/sessions/{sessionId}/stop")
    public ApiResponse<NotebookSessionView> stopSession(@PathVariable UUID sessionId, Principal principal) {
        return ApiResponses.ok(notebookWorkspaceService.stopMySession(sessionId, resolveUser(principal), principal));
    }

    @PostMapping("/sessions/{sessionId}/archive")
    public ApiResponse<ScriptAssetResponse> archiveNotebook(
        @PathVariable UUID sessionId,
        @RequestBody ArchiveNotebookRequest request,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept,
        Principal principal
    ) {
        return ApiResponses.ok(
            notebookWorkspaceService.archiveNotebook(sessionId, resolveUser(principal), request, activeDept, principal)
        );
    }

    @ExceptionHandler(NotebookOperationException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotebookOperationException(NotebookOperationException ex) {
        return ResponseEntity.status(ex.getStatus()).body(ApiResponses.error(ex.getErrorCode(), ex.getMessage()));
    }

    private String resolveUser(Principal principal) {
        return SecurityUtils
            .getCurrentUserLogin()
            .filter(StringUtils::hasText)
            .orElseGet(() -> principal != null && StringUtils.hasText(principal.getName()) ? principal.getName() : null);
    }
}
