package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/tasks/{taskId}/executions/{executionId}/runtime-artifacts")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
public class IngestionRuntimeArtifactProxyResource {
    public record CleanupRequest(@NotBlank @Pattern(regexp = "[0-9a-f]{64}") String manifestChecksum) {}
    private final IngestionServiceClient ingestion;
    private final IngestionAccessDecisionService access;
    public IngestionRuntimeArtifactProxyResource(IngestionServiceClient ingestion, IngestionAccessDecisionService access) {
        this.ingestion = ingestion; this.access = access;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<Object>> preview(@PathVariable long taskId, @PathVariable long executionId) {
        access.requireTaskAccess(taskId, true);
        var response = access.sanitizeResponse(ingestion.previewRuntimeArtifacts(taskId, executionId));
        return ResponseEntity.status(response.getStatus()).cacheControl(CacheControl.noStore()).body(response);
    }

    @PostMapping("/cleanup")
    public ResponseEntity<ApiResponse<Object>> cleanup(@PathVariable long taskId, @PathVariable long executionId,
                                                       @Valid @RequestBody CleanupRequest request) {
        access.requireTaskAccess(taskId, true);
        var response = access.sanitizeResponse(ingestion.cleanupRuntimeArtifacts(taskId, executionId, request));
        return ResponseEntity.status(response.getStatus()).cacheControl(CacheControl.noStore()).body(response);
    }
}
