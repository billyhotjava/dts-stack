package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.governance.QualityRuleStandardSyncService;
import com.yuzhi.dts.platform.service.governance.dto.QualityRuleDto;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/governance/quality/rules")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).GOVERNANCE_MAINTAINERS)")
public class QualityRuleStandardSyncResource {

    private final QualityRuleStandardSyncService syncService;

    public QualityRuleStandardSyncResource(QualityRuleStandardSyncService syncService) {
        this.syncService = syncService;
    }

    @PostMapping("/from-standard")
    public ApiResponse<QualityRuleDto> generateFromStandard(
        @RequestBody Map<String, Object> body,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        UUID standardId = parseUuid(body.get("standardId"));
        UUID datasetId = parseUuid(body.get("datasetId"));
        String columnName = body.get("columnName") != null ? String.valueOf(body.get("columnName")) : null;
        Boolean autoSync = body.get("autoSyncStandard") instanceof Boolean b ? b : Boolean.TRUE;
        Boolean alertEnabled = body.get("alertEnabled") instanceof Boolean b ? b : Boolean.TRUE;
        String alertOwnerLogin = body.get("alertOwnerLogin") != null ? String.valueOf(body.get("alertOwnerLogin")) : null;
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(
            syncService.generateFromStandard(
                standardId,
                datasetId,
                columnName,
                autoSync,
                alertEnabled,
                alertOwnerLogin,
                actor,
                activeDept
            )
        );
    }

    @GetMapping("/standard-drift")
    public ApiResponse<List<Map<String, Object>>> standardDrift(
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        return ApiResponses.ok(syncService.listStandardDrift(activeDept));
    }

    @PostMapping("/sync-standards")
    public ApiResponse<Map<String, Object>> syncStandards(
        @RequestBody(required = false) Map<String, Object> body,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        UUID ruleId = body != null ? parseUuid(body.get("ruleId")) : null;
        boolean force = body != null && Boolean.TRUE.equals(body.get("force"));
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(syncService.syncDriftedStandards(ruleId, force, actor, activeDept));
    }

    private static UUID parseUuid(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : UUID.fromString(s);
    }
}
