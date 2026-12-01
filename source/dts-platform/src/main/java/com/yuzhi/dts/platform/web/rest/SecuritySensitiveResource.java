package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.domain.security.SecuritySensitiveFinding;
import com.yuzhi.dts.platform.domain.security.SecuritySensitiveRule;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.security.SensitiveScanService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/security/sensitive")
@PreAuthorize("isAuthenticated()")
public class SecuritySensitiveResource {

    private static final String SECURITY_MAINTAIN =
        "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).CATALOG_MAINTAINERS)";

    private final SensitiveScanService scanService;

    public SecuritySensitiveResource(SensitiveScanService scanService) {
        this.scanService = scanService;
    }

    @GetMapping("/rules")
    public ApiResponse<List<SecuritySensitiveRule>> listRules() {
        return ApiResponses.ok(scanService.listRules());
    }

    @PostMapping("/rules")
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<SecuritySensitiveRule> createRule(@RequestBody SecuritySensitiveRule rule) {
        return ApiResponses.ok(scanService.createRule(rule));
    }

    @PutMapping("/rules/{id}")
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<SecuritySensitiveRule> updateRule(@PathVariable UUID id, @RequestBody SecuritySensitiveRule rule) {
        return ApiResponses.ok(scanService.updateRule(id, rule));
    }

    @DeleteMapping("/rules/{id}")
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<Boolean> deleteRule(@PathVariable UUID id) {
        scanService.deleteRule(id);
        return ApiResponses.ok(Boolean.TRUE);
    }

    @PostMapping("/scans")
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<Map<String, Object>> scan(@RequestBody Map<String, Object> body) {
        UUID datasetId = body.get("datasetId") != null ? UUID.fromString(String.valueOf(body.get("datasetId")).trim()) : null;
        Integer sampleSize = body.get("sampleSize") instanceof Number n ? n.intValue() : null;
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(scanService.scanDataset(datasetId, sampleSize, actor));
    }

    @GetMapping("/findings")
    public ApiResponse<List<SecuritySensitiveFinding>> listFindings(
        @RequestParam(required = false) UUID datasetId,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String category
    ) {
        return ApiResponses.ok(scanService.listFindings(datasetId, status, category));
    }

    @PostMapping("/findings/{id}/confirm")
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<SecuritySensitiveFinding> confirmFinding(
        @PathVariable UUID id,
        @RequestBody(required = false) Map<String, Object> body
    ) {
        boolean applyMasking = body == null || !Boolean.FALSE.equals(body.get("applyMasking"));
        String strategy = body != null && body.get("strategy") != null ? String.valueOf(body.get("strategy")) : null;
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(scanService.confirmFinding(id, applyMasking, strategy, actor));
    }

    @PostMapping("/findings/{id}/ignore")
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<SecuritySensitiveFinding> ignoreFinding(@PathVariable UUID id) {
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(scanService.ignoreFinding(id, actor));
    }

    @GetMapping("/monitor")
    public ApiResponse<Map<String, Object>> monitor() {
        return ApiResponses.ok(scanService.monitorSummary());
    }
}
