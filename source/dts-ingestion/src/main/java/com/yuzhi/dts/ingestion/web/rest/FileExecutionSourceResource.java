package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.FileExecutionSourceService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/tasks/{taskId}/executions/{executionId}/file-source")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS) "
    + "and hasAuthority('ROLE_SERVICE_DTS_PLATFORM') and !authentication.name.startsWith('service:')")
public class FileExecutionSourceResource {
    private final FileExecutionSourceService sources;
    public FileExecutionSourceResource(FileExecutionSourceService sources) { this.sources = sources; }
    @GetMapping
    public ResponseEntity<ApiResponse<FileExecutionSourceService.Reference>> get(@PathVariable long taskId, @PathVariable long executionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(new ApiResponse<>(200, "success", sources.get(taskId, executionId)));
    }
}
