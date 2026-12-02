package com.yuzhi.dts.platform.web.rest.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/catalog/metadata-approvals")
@PreAuthorize("isAuthenticated()")
public class MetadataStagingApprovalResource {

    private static final String MAINTAIN =
        "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).CATALOG_MAINTAINERS)";

    private final MetadataStagingApprovalService approvalService;

    public MetadataStagingApprovalResource(MetadataStagingApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    @GetMapping
    @PreAuthorize(MAINTAIN)
    public ApiResponse<List<CatalogMetadataStaging>> list(
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String actionType,
        @RequestParam(defaultValue = "100") int limit
    ) {
        return ApiResponses.ok(approvalService.list(status, actionType, limit));
    }

    @GetMapping("/pending")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<List<CatalogMetadataStaging>> pending(
        @RequestParam(defaultValue = "100") int limit
    ) {
        return ApiResponses.ok(approvalService.listPending(limit));
    }

    @GetMapping("/{id}")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<CatalogMetadataStaging> get(@PathVariable UUID id) {
        return ApiResponses.ok(approvalService.get(id));
    }

    @PostMapping
    @PreAuthorize(MAINTAIN)
    public ApiResponse<CatalogMetadataStaging> stage(@RequestBody Map<String, Object> body) {
        String sourceType = stringVal(body.get("sourceType"));
        String sourceId = stringVal(body.get("sourceId"));
        UUID datasetId = parseUuid(body.get("datasetId"));
        String assetName = stringVal(body.get("assetName"));
        String actionType = stringVal(body.get("actionType"));
        Object diffSummary = body.get("diffSummary");
        Object payload = body.get("payload");
        if (MetadataStagingApprovalService.isCapturedSourceType(sourceType) || payload instanceof Map<?, ?> values && values.containsKey("snapshot")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "采集快照只能由采集任务提交");
        }
        String user = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(
            approvalService.stage(sourceType, sourceId, datasetId, assetName, actionType, diffSummary, payload, user)
        );
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<CatalogMetadataStaging> approve(
        @PathVariable UUID id,
        @RequestBody(required = false) Map<String, Object> body
    ) {
        String comment = body != null ? stringVal(body.get("comment")) : null;
        String user = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(approvalService.approve(id, comment, user));
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<CatalogMetadataStaging> reject(
        @PathVariable UUID id,
        @RequestBody(required = false) Map<String, Object> body
    ) {
        String comment = body != null ? stringVal(body.get("comment")) : null;
        String user = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(approvalService.reject(id, comment, user));
    }

    private static String stringVal(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static UUID parseUuid(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) return null;
        return UUID.fromString(s);
    }
}
