package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.services.ApiCatalogService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import com.yuzhi.dts.common.audit.AuditStage;

/**
 * Data API publishing. Calls go through dts-dataservice (Sprint110 F6); preview is /api/services/apis/{id}/try.
 */
@RestController
@RequestMapping("/api/apis")
@Transactional
public class ApiGatewayResource {

    private final AuditService audit;
    private final ApiCatalogService apiCatalogService;

    public ApiGatewayResource(AuditService audit, ApiCatalogService apiCatalogService) {
        this.audit = audit;
        this.apiCatalogService = apiCatalogService;
    }

    @PostMapping("/{id}/publish")
    public ApiResponse<Map<String, Object>> publish(@PathVariable UUID id, @RequestBody(required = false) Map<String, Object> input) {
        String version = null;
        if (input != null && input.get("version") != null) {
            version = String.valueOf(input.get("version"));
        }
        String user = SecurityUtils.getCurrentUserLogin().orElse("system");
        var detail = apiCatalogService.publish(id, version, user);
        audit.auditAction("SERVICE_API_PUBLISH", AuditStage.SUCCESS, id.toString(), Map.of("summary", "发布API服务", "targetId", id.toString(), "version", detail.latestVersion()));
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("id", id);
        resp.put("version", detail.latestVersion());
        resp.put("status", detail.status());
        resp.put("publishedAt", detail.lastPublishedAt());
        return ApiResponses.ok(resp);
    }
}
