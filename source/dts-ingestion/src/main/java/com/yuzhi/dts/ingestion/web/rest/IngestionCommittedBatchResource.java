package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.IngestionFactsService;
import com.yuzhi.dts.ingestion.service.IngestionFactsService.BatchOption;
import com.yuzhi.dts.ingestion.service.IngestionFactsService.BatchSearch;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS) "
    + "and hasAuthority('ROLE_SERVICE_DTS_PLATFORM') "
    + "and authentication.principal instanceof T(com.yuzhi.dts.ingestion.security.ForwardedUserPrincipal)")
public class IngestionCommittedBatchResource {
    private final IngestionFactsService service;

    public IngestionCommittedBatchResource(IngestionFactsService service) {
        this.service = service;
    }

    @PostMapping("/committed-batches/search")
    public ResponseEntity<List<BatchOption>> search(@Valid @RequestBody BatchSearch request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.searchCommittedBatches(request));
    }

    @GetMapping("/tasks/{taskId}/facts/committed-batches/{executionId}")
    public ResponseEntity<IngestionFactsService.Facts> get(@PathVariable long taskId, @PathVariable long executionId,
                                                           @RequestParam(required = false) String environment) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.getCommittedBatch(taskId, executionId, environment));
    }
}
