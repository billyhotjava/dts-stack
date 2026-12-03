package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.security.CatalogBoundReadService;
import com.yuzhi.dts.platform.service.security.SecurityGuardException;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/sql")
public class SqlResource {

    private static final int QUERY_LIMIT = 100_000;

    private final CatalogBoundReadService catalogRead;
    private final AuditService audit;

    public SqlResource(CatalogBoundReadService catalogRead, AuditService audit) {
        this.catalogRead = catalogRead;
        this.audit = audit;
    }

    @PostMapping("/query")
    public ApiResponse<Map<String, Object>> query(
        @RequestBody Map<String, Object> body,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        UUID datasetId = parseUuid(body.get("datasetId"));
        String sql = Objects.toString(body.get("sql"), null);
        if (datasetId == null || sql == null || sql.isBlank()) {
            return ApiResponses.error("datasetId and sql are required");
        }

        CatalogBoundReadService.ReadResult result;
        try {
            result = catalogRead.execute(sql, datasetId, activeDept, QUERY_LIMIT);
        } catch (CatalogBoundReadService.Rejected ex) {
            audit.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.FAIL, datasetId.toString(), null);
            return ApiResponses.error(ex.code(), ex.getMessage());
        } catch (SecurityGuardException | IllegalArgumentException | IllegalStateException ex) {
            audit.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.FAIL, datasetId.toString(), null);
            return ApiResponses.error(ex.getMessage());
        }
        audit.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.SUCCESS, datasetId.toString(), null);
        return ApiResponses.ok(result.payload());
    }

    private UUID parseUuid(Object value) {
        try {
            return value == null ? null : UUID.fromString(String.valueOf(value));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
