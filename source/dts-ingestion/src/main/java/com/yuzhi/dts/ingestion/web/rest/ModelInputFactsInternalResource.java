package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.IngestionFactsService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read-only facts for inputs authorized by the platform's deployed scheduled binding. */
@RestController
@RequestMapping("/internal/modeling/input-facts")
@PreAuthorize("hasAuthority('ROLE_SERVICE_DTS_PLATFORM') and authentication.name == 'service:dts-platform'")
public class ModelInputFactsInternalResource {
    private final IngestionFactsService facts;

    public ModelInputFactsInternalResource(IngestionFactsService facts) { this.facts = facts; }

    @GetMapping("/{taskId}")
    public IngestionFactsService.Facts get(@PathVariable long taskId) {
        return facts.get(taskId, null);
    }
}
