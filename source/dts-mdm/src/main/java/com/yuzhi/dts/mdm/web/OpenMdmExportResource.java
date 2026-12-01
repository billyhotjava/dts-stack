package com.yuzhi.dts.mdm.web;

import com.yuzhi.dts.mdm.service.OpenMdmExportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * State-Pull Open-MDM v1 endpoints (M-4 / M-5).
 *
 * <p>{@code /depts} and {@code /users} preserve exact byte-for-byte JSON parity with {@code dts-admin}
 * {@code /api/internal/open-mdm/v1/*}; {@code /changes} provides the monotonic {@code change_seq}
 * incremental cursor feed.</p>
 */
@RestController
@RequestMapping("/api/internal/open-mdm/v1")
public class OpenMdmExportResource {

    private static final Logger log = LoggerFactory.getLogger(OpenMdmExportResource.class);

    private final OpenMdmExportService exportService;

    public OpenMdmExportResource(OpenMdmExportService exportService) {
        this.exportService = exportService;
    }

    @GetMapping("/depts")
    public ResponseEntity<OpenMdmExportResponse<OpenMdmDeptItem>> depts() {
        OpenMdmExportResponse<OpenMdmDeptItem> body = exportService.exportDepts();
        log.info("open-mdm.export.served dataset=depts count={}", body.count());
        return ResponseEntity.ok(body);
    }

    @GetMapping("/users")
    public ResponseEntity<OpenMdmExportResponse<OpenMdmUserItem>> users() {
        OpenMdmExportResponse<OpenMdmUserItem> body = exportService.exportUsers();
        log.info("open-mdm.export.served dataset=users count={}", body.count());
        return ResponseEntity.ok(body);
    }

    @GetMapping("/changes")
    public ResponseEntity<OpenMdmChangesResponse> changes(
        @RequestParam(name = "afterSeq", defaultValue = "0") long afterSeq,
        @RequestParam(name = "limit", required = false) Integer limit,
        @RequestParam(name = "entityType", required = false) String entityType
    ) {
        OpenMdmChangesResponse body = exportService.exportChanges(afterSeq, limit, entityType);
        log.info(
            "open-mdm.changes.served afterSeq={} nextSeq={} count={} hasMore={}",
            afterSeq,
            body.nextSeq(),
            body.count(),
            body.hasMore()
        );
        return ResponseEntity.ok(body);
    }
}
