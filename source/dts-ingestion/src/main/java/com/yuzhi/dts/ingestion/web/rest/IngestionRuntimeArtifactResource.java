package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeArtifactService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.io.IOException;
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
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS) "
    + "and hasAuthority('ROLE_SERVICE_DTS_PLATFORM') and !authentication.name.startsWith('service:')")
public class IngestionRuntimeArtifactResource {
    public record CleanupRequest(@NotBlank @Pattern(regexp = "[0-9a-f]{64}") String manifestChecksum) {}
    private final IngestionRuntimeArtifactService artifacts;
    public IngestionRuntimeArtifactResource(IngestionRuntimeArtifactService artifacts) { this.artifacts = artifacts; }

    @GetMapping
    public ResponseEntity<ApiResponse<IngestionRuntimeArtifactService.Preview>> preview(
        @PathVariable long taskId, @PathVariable long executionId) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ApiResponse<>(200, "success", artifacts.preview(taskId, executionId)));
    }

    @PostMapping("/cleanup")
    public ResponseEntity<ApiResponse<IngestionRuntimeArtifactService.Preview>> cleanup(
        @PathVariable long taskId, @PathVariable long executionId, @Valid @RequestBody CleanupRequest request) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(new ApiResponse<>(200, "success", artifacts.cleanup(taskId, executionId, request.manifestChecksum())));
    }
}
