package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.dto.IngestionHistorySyncDTO;
import com.yuzhi.dts.ingestion.service.etl.IngestionHistorySyncService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/tasks")
public class IngestionHistorySyncResource {
    private final IngestionHistorySyncService history;
    public IngestionHistorySyncResource(IngestionHistorySyncService history) { this.history=history; }

    @GetMapping("/{id}/history-sync")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
    public ResponseEntity<IngestionHistorySyncDTO> getStatus(@PathVariable Long id) {
        return history.getStatus(id).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }
}
