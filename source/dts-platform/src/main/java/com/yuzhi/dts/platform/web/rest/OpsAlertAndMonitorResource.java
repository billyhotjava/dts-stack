package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.domain.ops.OpsAlertEvent;
import com.yuzhi.dts.platform.domain.ops.OpsAlertRule;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.ops.OpsAlertRuleService;
import com.yuzhi.dts.platform.service.ops.OpsAlertRuleService.RuleUpdate;
import com.yuzhi.dts.platform.service.ops.OpsSystemMonitorService;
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
@RequestMapping("/api/ops")
@PreAuthorize("isAuthenticated()")
public class OpsAlertAndMonitorResource {

    private static final String OPS_MAINTAIN =
        "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).CATALOG_MAINTAINERS)";

    private final OpsAlertRuleService alertRuleService;
    private final OpsSystemMonitorService systemMonitorService;

    public OpsAlertAndMonitorResource(
        OpsAlertRuleService alertRuleService,
        OpsSystemMonitorService systemMonitorService
    ) {
        this.alertRuleService = alertRuleService;
        this.systemMonitorService = systemMonitorService;
    }

    @GetMapping("/alert-rules")
    public ApiResponse<List<OpsAlertRule>> listRules() {
        return ApiResponses.ok(alertRuleService.listRules());
    }

    @PostMapping("/alert-rules")
    @PreAuthorize(OPS_MAINTAIN)
    public ApiResponse<OpsAlertRule> createRule(@RequestBody OpsAlertRule rule) {
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(alertRuleService.createRule(rule, actor));
    }

    @PutMapping("/alert-rules/{id}")
    @PreAuthorize(OPS_MAINTAIN)
    public ApiResponse<OpsAlertRule> updateRule(@PathVariable UUID id, @RequestBody RuleUpdate patch) {
        return ApiResponses.ok(alertRuleService.updateRule(id, patch));
    }

    @DeleteMapping("/alert-rules/{id}")
    @PreAuthorize(OPS_MAINTAIN)
    public ApiResponse<Boolean> deleteRule(@PathVariable UUID id) {
        alertRuleService.deleteRule(id);
        return ApiResponses.ok(Boolean.TRUE);
    }

    @PostMapping("/alert-rules/evaluate")
    @PreAuthorize(OPS_MAINTAIN)
    public ApiResponse<Map<String, Object>> evaluateRules() {
        return ApiResponses.ok(alertRuleService.evaluateAllRules());
    }

    @GetMapping("/alert-events")
    public ApiResponse<List<OpsAlertEvent>> listEvents(
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String severity,
        @RequestParam(required = false) String metricType,
        @RequestParam(defaultValue = "100") int limit
    ) {
        return ApiResponses.ok(alertRuleService.listEvents(status, severity, metricType, limit));
    }

    @PostMapping("/alert-events/{id}/ack")
    @PreAuthorize(OPS_MAINTAIN)
    public ApiResponse<OpsAlertEvent> acknowledge(@PathVariable UUID id) {
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(alertRuleService.acknowledgeEvent(id, actor));
    }

    @PostMapping("/alert-events/{id}/resolve")
    @PreAuthorize(OPS_MAINTAIN)
    public ApiResponse<OpsAlertEvent> resolve(
        @PathVariable UUID id,
        @RequestBody(required = false) Map<String, Object> body
    ) {
        String note = body != null && body.get("note") != null ? String.valueOf(body.get("note")) : null;
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(alertRuleService.resolveEvent(id, note, actor));
    }

    @GetMapping("/metrics/resources")
    public ApiResponse<Map<String, Object>> resources() {
        return ApiResponses.ok(systemMonitorService.getResourceSummary());
    }

    @GetMapping("/metrics/performance")
    public ApiResponse<Map<String, Object>> performance() {
        return ApiResponses.ok(systemMonitorService.getPerformanceTrends());
    }
}
