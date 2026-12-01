package com.yuzhi.dts.mdm.web;

import com.yuzhi.dts.mdm.service.MdmStockMigrationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Stock migration, reconciliation, and row-level rollback endpoints ({@code /api/internal/mdm/v1/migration/*}). */
@RestController
@RequestMapping("/api/internal/mdm/v1/migration")
public class MdmMigrationResource {

    private final MdmStockMigrationService migrationService;

    public MdmMigrationResource(MdmStockMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    @PostMapping("/import")
    public ResponseEntity<ApiEnvelope<MdmStockMigrationService.MigrationImportReport>> importStock(
        @RequestBody MdmStockMigrationService.MigrationImportRequest request
    ) {
        return ResponseEntity.ok(ApiEnvelope.ok(migrationService.importStock(request)));
    }

    @PostMapping("/reconcile")
    public ResponseEntity<ApiEnvelope<MdmStockMigrationService.ReconcileReport>> reconcile(
        @RequestBody MdmStockMigrationService.ReconcileRequest request
    ) {
        return ResponseEntity.ok(ApiEnvelope.ok(migrationService.reconcile(request)));
    }

    @PostMapping("/rollback")
    public ResponseEntity<ApiEnvelope<MdmStockMigrationService.RollbackReport>> rollback(
        @RequestBody MdmStockMigrationService.RollbackRequest request
    ) {
        return ResponseEntity.ok(ApiEnvelope.ok(migrationService.rollback(request)));
    }
}
