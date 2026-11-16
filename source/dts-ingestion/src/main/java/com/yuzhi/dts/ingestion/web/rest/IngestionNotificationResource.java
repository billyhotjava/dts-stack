package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.IngestionNotificationService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/tasks/{taskId}/executions/{executionId}/notifications")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
public class IngestionNotificationResource {
    private final IngestionNotificationService service;

    public IngestionNotificationResource(IngestionNotificationService service) { this.service = service; }

    @GetMapping
    public IngestionNotificationService.Snapshot status(@PathVariable long taskId, @PathVariable long executionId) {
        return service.status(taskId, executionId);
    }

    @PostMapping("/{kind}/retry")
    public IngestionNotificationService.Snapshot retry(@PathVariable long taskId, @PathVariable long executionId,
                                                       @PathVariable String kind) {
        return service.retry(taskId, executionId, kind);
    }
}
