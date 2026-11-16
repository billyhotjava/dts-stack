package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.IngestionFactsService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/tasks/{taskId}/facts")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
public class IngestionFactsResource {
    private final IngestionFactsService service;

    public IngestionFactsResource(IngestionFactsService service) { this.service = service; }

    @GetMapping
    public IngestionFactsService.Facts get(@PathVariable long taskId,
                                          @RequestParam(required = false) String environment) {
        return service.get(taskId, environment);
    }
}
