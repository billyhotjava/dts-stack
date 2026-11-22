package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.OdsModelTargetMigrationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/ingestion/internal/ods-migration")
@PreAuthorize(
    "hasAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).SERVICE_DTS_PLATFORM)"
        + " or hasAnyAuthority("
        + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).ADMIN, "
        + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).OP_ADMIN)"
)
public class OdsModelTargetMigrationResource {

    private final OdsModelTargetMigrationService migrationService;

    public OdsModelTargetMigrationResource(OdsModelTargetMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    @PostMapping("/preview")
    public ResponseEntity<OdsModelTargetMigrationService.MigrationPreviewResult> preview() {
        return ResponseEntity.ok(migrationService.preview());
    }

    @PostMapping("/execute")
    public ResponseEntity<OdsModelTargetMigrationService.MigrationExecuteResult> execute(
        @RequestParam(name = "dryRun", defaultValue = "false") boolean dryRun
    ) {
        try {
            return ResponseEntity.ok(migrationService.execute(dryRun));
        } catch (IllegalStateException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage());
        }
    }

    @PostMapping("/verify")
    public ResponseEntity<OdsModelTargetMigrationService.MigrationVerifyResult> verify() {
        return ResponseEntity.ok(migrationService.verify());
    }
}
