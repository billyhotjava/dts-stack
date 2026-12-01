package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.IngestionRunArtifactRetentionService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/ingestion/maintenance")
@PreAuthorize(
    "hasAnyAuthority("
        + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).ADMIN, "
        + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).OP_ADMIN)"
)
public class IngestionMaintenanceResource {

    private final IngestionRunArtifactRetentionService retentionService;

    public IngestionMaintenanceResource(IngestionRunArtifactRetentionService retentionService) {
        this.retentionService = retentionService;
    }

    @PostMapping("/cleanup-expired-artifacts")
    public ResponseEntity<ApiResponse<IngestionRunArtifactRetentionService.CleanupReport>> cleanupExpiredArtifacts(
        @RequestParam(name = "dryRun", defaultValue = "true") boolean dryRun,
        @RequestParam(name = "retentionDays", required = false) Integer retentionDays
    ) {
        try {
            IngestionRunArtifactRetentionService.CleanupReport report =
                retentionService.cleanupExpiredArtifacts(dryRun, retentionDays);
            return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>(200, "success", report));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }
}
