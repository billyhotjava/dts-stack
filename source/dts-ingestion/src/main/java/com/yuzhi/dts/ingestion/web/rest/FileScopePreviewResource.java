package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.FileScopePreviewService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/file-scope-preview")
@PreAuthorize(
    "hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)" +
    " && hasAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).SERVICE_DTS_PLATFORM)" +
    " && !authentication.name.startsWith('service:')"
)
public class FileScopePreviewResource {
    private final FileScopePreviewService service;
    public FileScopePreviewResource(FileScopePreviewService service) { this.service = service; }
    @PostMapping
    public FileScopePreviewService.Preview preview(@Valid @RequestBody FileScopePreviewService.Request request) throws Exception {
        return service.preview(request);
    }
}
