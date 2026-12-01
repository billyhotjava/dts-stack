package com.yuzhi.dts.admin.web.filter;

import com.yuzhi.dts.admin.security.SecurityUtils;
import com.yuzhi.dts.admin.service.audit.*;
import com.yuzhi.dts.common.net.IpAddressUtils;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Completes reviewed endpoint audit coverage, including validation/authorization failures, without duplicating domain events. */
@Component
public class AdminAuditRequestFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(AdminAuditRequestFilter.class);
    private static final Set<String> QUERY_FIELDS = Set.of("type", "enabledOnly", "page", "size", "sort", "keyword", "actor",
        "actorType", "module", "sourceSystem", "operationGroup", "from", "to", "result", "resource", "dataSourceId", "enabled", "status");
    private final AuditV2Service audit;
    private final MeterRegistry metrics;

    public AdminAuditRequestFilter(AuditV2Service audit, @org.springframework.lang.Nullable MeterRegistry metrics) {
        this.audit = audit;
        this.metrics = metrics != null ? metrics : new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return AdminAuditRouteCatalog.resolve(request.getMethod(), request.getRequestURI()).isEmpty();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String actor = SecurityUtils.getCurrentUserLogin().orElse(null);
        if (actor == null || !SecurityUtils.isAuthenticated()) {
            chain.doFilter(request, response);
            return;
        }
        List<String> roles = List.copyOf(SecurityUtils.getCurrentUserAuthorities());
        var route = AdminAuditRouteCatalog.resolve(request.getMethod(), request.getRequestURI()).orElseThrow();
        long startNanos = System.nanoTime();
        boolean threw = false;
        try {
            chain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException failure) {
            threw = true;
            throw failure;
        } finally {
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            boolean failed = threw || response.getStatus() >= 400 || Boolean.TRUE.equals(request.getAttribute(AdminAuditRequestState.BUSINESS_FAILURE));
            AuditResultStatus result = failed ? AuditResultStatus.FAILED : AuditResultStatus.SUCCESS;
            if (!result.code().equals(request.getAttribute(AdminAuditRequestState.RECORDED_RESULT))) {
                record(request, response, actor, roles, route, result, threw, durationMs);
            }
        }
    }

    private void record(HttpServletRequest request, HttpServletResponse response, String actor, List<String> roles,
        AdminAuditRouteCatalog.Match route, AuditResultStatus result, boolean threw, long durationMs) {
        try {
            int status = threw && response.getStatus() < 400 ? 500 : response.getStatus();
            var builder = AuditActionRequest.builder(actor, route.code()).actorRoles(roles)
                .moduleOverride("system-admin", "系统管理").operationOverride(route.code(), route.name(), route.kind())
                .summary(route.name() + (result == AuditResultStatus.FAILED ? "失败" : ""))
                .result(result).metadata("resourceType", route.table()).metadata("httpStatus", status)
                .metadata("capture", "admin-request-fallback")
                .client(IpAddressUtils.resolveClientIp(request::getHeader, request.getRemoteAddr()), request.getHeader("User-Agent"))
                .request(request.getRequestURI(), request.getMethod())
                .targetIp(request.getLocalAddr())
                .affectedFeature("系统管理 / " + route.name())
                .httpStatus(status)
                .durationMs(durationMs)
                .allowEmptyTargets();
            if (route.target() != null) builder.target(route.table(), route.target(), route.target());
            Map<String, Object> query = new LinkedHashMap<>();
            request.getParameterMap().forEach((key, values) -> {
                if (QUERY_FIELDS.contains(key) && values.length > 0) {
                    String value = values[0];
                    query.put(key, value.length() > 512 ? value.substring(0, 512) : value);
                }
            });
            if (!query.isEmpty()) builder.metadata("query", query);
            if (result == AuditResultStatus.FAILED) {
                boolean businessFailure = Boolean.TRUE.equals(request.getAttribute(AdminAuditRequestState.BUSINESS_FAILURE));
                builder.metadata("errorCode", businessFailure ? "BUSINESS_REJECTED" : "HTTP_" + status);
                Object rawFailureMessage = request.getAttribute(AdminAuditRequestState.BUSINESS_FAILURE_MESSAGE);
                String errorMessage = businessFailure && rawFailureMessage instanceof String msg && !msg.isBlank()
                    ? msg.trim()
                    : (businessFailure ? "业务校验未通过 (BUSINESS_REJECTED)" : "请求处理失败 (HTTP " + status + ")");
                builder.errorMessage(errorMessage);
            }
            audit.record(builder.build());
            metrics.counter("dts.admin.audit.fallback", "result", result.code()).increment();
        } catch (RuntimeException failure) {
            metrics.counter("dts.admin.audit.record.failure").increment();
            LOG.error("event=admin_request_audit_failed actor={} action={} status={} failureType={}",
                actor, route.code(), response.getStatus(), failure.getClass().getSimpleName());
            if (!response.isCommitted()) response.setHeader("X-DTS-Audit-Status", "unavailable");
        }
    }
}
