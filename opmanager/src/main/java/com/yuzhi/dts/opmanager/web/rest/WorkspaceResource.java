package com.yuzhi.dts.opmanager.web.rest;

import com.yuzhi.dts.opmanager.workspace.WorkspaceOperationResult;
import com.yuzhi.dts.opmanager.workspace.RecreateContainersRequest;
import com.yuzhi.dts.opmanager.workspace.RuntimeUpdateService;
import java.util.List;
import com.yuzhi.dts.opmanager.workspace.WorkspaceRootRequest;
import com.yuzhi.dts.opmanager.workspace.WorkspaceService;
import com.yuzhi.dts.opmanager.workspace.WorkspaceStatus;
import com.yuzhi.dts.opmanager.workspace.TargetStackRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/opmanager/workspace")
public class WorkspaceResource {

    private final WorkspaceService workspaceService;

    private final RuntimeUpdateService runtimeUpdateService;

    public WorkspaceResource(WorkspaceService workspaceService, RuntimeUpdateService runtimeUpdateService) {
        this.workspaceService = workspaceService;
        this.runtimeUpdateService = runtimeUpdateService;
    }

    @GetMapping
    public WorkspaceStatus status() {
        return workspaceService.status();
    }

    @PutMapping("/root")
    public WorkspaceStatus updateRoot(@Valid @RequestBody WorkspaceRootRequest request) {
        return workspaceService.updatePackageRoot(request.packageRoot());
    }

    @PutMapping("/target-stack")
    public WorkspaceStatus updateTargetStack(@Valid @RequestBody TargetStackRequest request) {
        return workspaceService.updateTargetStackDir(request.targetStackDir());
    }

    @PostMapping("/load-images")
    public WorkspaceOperationResult loadImages() {
        return workspaceService.loadImages();
    }

    @PostMapping("/prepare-runtime")
    public WorkspaceOperationResult prepareRuntime() {
        return runtimeUpdateService.prepareRuntime();
    }

    @PostMapping("/recreate-containers")
    public WorkspaceOperationResult recreateContainers(@RequestBody(required = false) RecreateContainersRequest request) {
        return workspaceService.recreateContainers(request == null ? List.of() : request.services());
    }
}
