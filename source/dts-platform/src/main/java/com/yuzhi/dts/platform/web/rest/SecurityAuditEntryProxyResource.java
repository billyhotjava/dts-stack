package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.session.PortalSessionCookieService;
import com.yuzhi.dts.platform.service.admin.gateway.audit.AdminAuditGateway;
import com.yuzhi.dts.platform.service.audit.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Browser-facing proxy that forwards audit log queries to dts-admin.
 * <p>
 * BMB17 triad roles ({@code SYS_ADMIN}/{@code AUTH_ADMIN}/{@code AUDITOR_ADMIN}) forward their
 * user bearer to {@code dts-admin} {@code /api/audit-entries/**} for full triad-scoped audit
 * queries. Non-triad institute privileged/ops roles ({@code OP_ADMIN}/{@code INST_DATA_OWNER}/
 * {@code INST_LEADER}/{@code ADMIN}) are routed via pairwise service authentication to the
 * sanitized fault-summary channel ({@code /api/platform/internal/ops-error-logs}) returning only
 * {@code FAILED}/{@code httpStatus >= 400} entries without actor identities or business payloads.
 */
@RestController
@RequestMapping("/api/security/audit-logs")
@Transactional(readOnly = true)
@PreAuthorize(
    "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INSTITUTE_PRIVILEGED_ROLES)" +
    " or hasAnyAuthority(" +
    "T(com.yuzhi.dts.platform.security.AuthoritiesConstants).SYS_ADMIN," +
    "T(com.yuzhi.dts.platform.security.AuthoritiesConstants).AUTH_ADMIN," +
    "T(com.yuzhi.dts.platform.security.AuthoritiesConstants).AUDITOR_ADMIN," +
    "'AUTHADMIN','AUDITADMIN','AUDITOR_ADMIN','AUTH_ADMIN')"
)
public class SecurityAuditEntryProxyResource {

    private static final Logger log = LoggerFactory.getLogger(SecurityAuditEntryProxyResource.class);
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Set<String> TRIAD_AUTHORITIES = Set.of(
        AuthoritiesConstants.SYS_ADMIN,
        AuthoritiesConstants.AUTH_ADMIN,
        AuthoritiesConstants.AUDITOR_ADMIN,
        "AUTHADMIN",
        "AUDITADMIN",
        "AUDITOR_ADMIN",
        "AUTH_ADMIN"
    );
    private static final Set<String> OPS_PRIVILEGED_AUTHORITIES = Set.of(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES);

    private final AdminAuditGateway adminAuditGateway;
    private final AuditService auditService;
    private final PortalSessionCookieService portalSessionCookieService;

    public SecurityAuditEntryProxyResource(
        AdminAuditGateway adminAuditGateway,
        AuditService auditService,
        PortalSessionCookieService portalSessionCookieService
    ) {
        this.adminAuditGateway = adminAuditGateway;
        this.auditService = auditService;
        this.portalSessionCookieService = portalSessionCookieService;
    }

    @GetMapping
    public ApiResponse<Object> list(@RequestParam Map<String, String> params, HttpServletRequest request) {
        Object data;
        boolean faultSummaryMode = shouldUseOpsFaultSummary();
        if (faultSummaryMode) {
            data = withFaultSummaryFlag(adminAuditGateway.listOpsErrorLogs(params));
        } else {
            String bearer = resolveUserBearer(request);
            data = adminAuditGateway.list(params, bearer);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", faultSummaryMode ? "查看运维故障摘要日志" : "查看审计日志");
        payload.put("filters", params != null ? new LinkedHashMap<>(params) : Map.of());
        auditService.auditAction("SECURITY_AUDIT_LOG_LIST", AuditStage.SUCCESS, "audit-logs", payload);
        return ApiResponses.ok(data);
    }

    @GetMapping("/{id}")
    public ApiResponse<Object> get(@PathVariable String id, HttpServletRequest request) {
        if (shouldUseOpsFaultSummary()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "非安全审计三员角色仅可查看脱敏故障摘要，禁止查看全量审计详情");
        }
        String bearer = resolveUserBearer(request);
        Object data = adminAuditGateway.get(id, bearer);
        auditService.auditAction(
            "SECURITY_AUDIT_LOG_VIEW",
            AuditStage.SUCCESS,
            id,
            Map.of("summary", "查看审计日志详情")
        );
        return ApiResponses.ok(data);
    }

    @GetMapping(value = "/export", produces = "text/csv")
    public void export(
        @RequestParam Map<String, String> params,
        HttpServletRequest request,
        HttpServletResponse response
    ) throws IOException {
        boolean faultSummaryMode = shouldUseOpsFaultSummary();
        byte[] csv;
        if (faultSummaryMode) {
            csv = adminAuditGateway.exportOpsErrorLogs(params);
        } else {
            String bearer = resolveUserBearer(request);
            csv = adminAuditGateway.export(params, bearer);
        }
        auditService.auditAction(
            "SECURITY_AUDIT_LOG_EXPORT",
            AuditStage.SUCCESS,
            "audit-logs.export",
            Map.of(
                "summary",
                faultSummaryMode ? "导出运维故障摘要日志" : "导出审计日志",
                "filters",
                params != null ? new LinkedHashMap<>(params) : Map.of()
            )
        );
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=audit-logs.csv");
        response.setContentType("text/csv;charset=UTF-8");
        response.getOutputStream().write(csv);
    }

    private boolean shouldUseOpsFaultSummary() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            // Standalone unit tests without SecurityContextHolder fall back to bearer forwarding.
            return false;
        }
        boolean hasTriad = false;
        boolean hasOpsPrivileged = false;
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (authority == null || !StringUtils.hasText(authority.getAuthority())) {
                continue;
            }
            String role = authority.getAuthority().trim();
            if (TRIAD_AUTHORITIES.contains(role)) {
                hasTriad = true;
            }
            if (OPS_PRIVILEGED_AUTHORITIES.contains(role)) {
                hasOpsPrivileged = true;
            }
        }
        if (hasTriad) {
            return false;
        }
        if (hasOpsPrivileged) {
            return true;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限查看审计或故障日志");
    }

    private Object withFaultSummaryFlag(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), v));
            copy.put("faultSummaryOnly", Boolean.TRUE);
            return copy;
        }
        return raw;
    }

    /**
     * Resolves the user's KC access token from the BFF portal session cookie and wraps it as a
     * Bearer header value. Falls back to a legacy Authorization header for backward compatibility
     * during rollout.
     */
    private String resolveUserBearer(HttpServletRequest request) {
        String cookieToken = portalSessionCookieService != null
            ? portalSessionCookieService.resolvePortalSessionToken(request)
            : null;
        if (StringUtils.hasText(cookieToken)) {
            return BEARER_PREFIX + cookieToken;
        }
        String header = request != null ? request.getHeader(HttpHeaders.AUTHORIZATION) : null;
        if (StringUtils.hasText(header)) {
            log.debug("Falling back to Authorization header for audit log proxy");
            return header;
        }
        log.warn("Audit log proxy could not resolve a user token from cookie or header");
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "无法识别当前用户会话");
    }
}
