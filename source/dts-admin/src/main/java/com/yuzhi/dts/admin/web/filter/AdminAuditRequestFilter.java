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
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/** Completes reviewed endpoint audit coverage, including validation/authorization failures, without duplicating domain events. */
@Component
public class AdminAuditRequestFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(AdminAuditRequestFilter.class);
    private static final String ANONYMOUS_ACTOR = "anonymous";
    private static final Set<String> QUERY_FIELDS = Set.of("type", "enabledOnly", "page", "size", "sort", "keyword", "actor",
        "actorType", "module", "sourceSystem", "operationGroup", "from", "to", "result", "resource", "dataSourceId", "enabled", "status");
    private static final List<String> EXCLUDED_PREFIXES = List.of(
        "/management",
        "/actuator",
        "/v3/api-docs",
        "/swagger",
        "/webjars",
        "/assets",
        "/static"
    );
    private final AuditV2Service audit;
    private final MeterRegistry metrics;

    public AdminAuditRequestFilter(AuditV2Service audit, @org.springframework.lang.Nullable MeterRegistry metrics) {
        this.audit = audit;
        this.metrics = metrics != null ? metrics : new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (request == null || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String uri = request.getRequestURI();
        if (!StringUtils.hasText(uri)) {
            return true;
        }
        if ("/api/audit-events".equals(uri) || uri.startsWith("/api/audit-events/") || "/favicon.ico".equals(uri)) {
            return true;
        }
        for (String prefix : EXCLUDED_PREFIXES) {
            if (uri.startsWith(prefix)) {
                return true;
            }
        }
        if (uri.equals("/api") || uri.startsWith("/api/") || uri.equals("/admin") || uri.startsWith("/admin/")) {
            return false;
        }
        return AdminAuditRouteCatalog.resolve(request.getMethod(), uri).isEmpty();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        Optional<AdminAuditRouteCatalog.Match> routeOpt = AdminAuditRouteCatalog.resolve(request.getMethod(), request.getRequestURI());
        String initialActor = resolveAuthenticatedActor();
        List<String> initialRoles = initialActor != null ? List.copyOf(SecurityUtils.getCurrentUserAuthorities()) : List.of();
        long startNanos = System.nanoTime();
        Throwable failure = null;
        try {
            chain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException | Error ex) {
            failure = ex;
            throw ex;
        } finally {
            boolean threw = failure != null;
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            boolean businessFailure = Boolean.TRUE.equals(request.getAttribute(AdminAuditRequestState.BUSINESS_FAILURE));
            int status = threw && response.getStatus() < 400 ? 500 : response.getStatus();
            boolean failed = threw || status >= 400 || businessFailure;

            String authenticatedActor = initialActor != null ? initialActor : resolveAuthenticatedActor();
            List<String> roles = initialActor != null
                ? initialRoles
                : (authenticatedActor != null ? List.copyOf(SecurityUtils.getCurrentUserAuthorities()) : List.of());

            boolean cataloged = routeOpt.isPresent();
            boolean shouldAudit = (authenticatedActor != null && cataloged) || failed;
            if (shouldAudit) {
                AuditResultStatus result = failed ? AuditResultStatus.FAILED : AuditResultStatus.SUCCESS;
                if (!result.code().equals(request.getAttribute(AdminAuditRequestState.RECORDED_RESULT))) {
                    String effectiveActor = authenticatedActor != null ? authenticatedActor : ANONYMOUS_ACTOR;
                    AdminAuditRouteCatalog.Match effectiveRoute = routeOpt.orElseGet(() -> fallbackRoute(request, status, threw));
                    record(
                        request,
                        response,
                        effectiveActor,
                        authenticatedActor != null,
                        roles,
                        effectiveRoute,
                        cataloged,
                        result,
                        failure,
                        status,
                        durationMs
                    );
                }
            }
        }
    }

    private void record(
        HttpServletRequest request,
        HttpServletResponse response,
        String actor,
        boolean authenticated,
        List<String> roles,
        AdminAuditRouteCatalog.Match route,
        boolean cataloged,
        AuditResultStatus result,
        Throwable failure,
        int status,
        long durationMs
    ) {
        try {
            String sourceIp = IpAddressUtils.resolveClientIp(request::getHeader, request.getRemoteAddr());
            String targetIp = resolveTargetIp(request);
            String affectedFeature = cataloged
                ? "系统管理 / " + route.name()
                : "系统管理 / " + request.getRequestURI();
            var builder = AuditActionRequest.builder(actor, route.code()).actorRoles(roles)
                .moduleOverride("system-admin", "系统管理").operationOverride(route.code(), route.name(), route.kind())
                .summary(route.name() + (result == AuditResultStatus.FAILED ? "失败" : ""))
                .result(result).metadata("resourceType", route.table()).metadata("httpStatus", status)
                .metadata("capture", "admin-request-fallback")
                .client(sourceIp, request.getHeader("User-Agent"))
                .request(request.getRequestURI(), request.getMethod())
                .targetIp(targetIp)
                .affectedFeature(affectedFeature)
                .httpStatus(status)
                .durationMs(durationMs)
                .allowEmptyTargets();
            if (!authenticated) {
                builder.allowSystemActor();
                builder.metadata("authenticated", false);
            }
            if (!cataloged) {
                builder.metadata("uncataloguedRoute", true);
            }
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
                String errorCode = resolveErrorCode(status, failure != null, businessFailure);
                builder.metadata("errorCode", errorCode);
                String errorMessage = resolveErrorMessage(request, status, failure, businessFailure, errorCode);
                builder.metadata("errorReason", errorMessage);
                builder.errorMessage(errorMessage);
            }
            audit.record(builder.build());
            metrics.counter("dts.admin.audit.fallback", "result", result.code()).increment();
        } catch (RuntimeException auditFailure) {
            metrics.counter("dts.admin.audit.record.failure").increment();
            LOG.error("event=admin_request_audit_failed actor={} action={} status={} failureType={}",
                actor, route.code(), status, auditFailure.getClass().getSimpleName());
            if (!response.isCommitted()) response.setHeader("X-DTS-Audit-Status", "unavailable");
        }
    }

    private static String resolveAuthenticatedActor() {
        if (!SecurityUtils.isAuthenticated()) {
            return null;
        }
        String login = SecurityUtils.getCurrentUserLogin().orElse(null);
        if (!StringUtils.hasText(login)) {
            return null;
        }
        String trimmed = login.trim();
        if ("anonymous".equalsIgnoreCase(trimmed) || "anonymoususer".equalsIgnoreCase(trimmed)) {
            return null;
        }
        return trimmed;
    }

    private static AdminAuditRouteCatalog.Match fallbackRoute(HttpServletRequest request, int status, boolean threw) {
        String method = StringUtils.hasText(request.getMethod()) ? request.getMethod().trim().toUpperCase(Locale.ROOT) : "UNKNOWN";
        String uri = StringUtils.hasText(request.getRequestURI()) ? request.getRequestURI().trim() : "/api";
        String code;
        String name;
        if (threw || status >= 500) {
            code = "ADMIN_API_INTERNAL_ERROR";
            name = "访问管理接口异常";
        } else if (status == 401) {
            code = "ADMIN_API_UNAUTHENTICATED";
            name = "未认证访问管理接口";
        } else if (status == 403) {
            code = "ADMIN_API_ACCESS_DENIED";
            name = "越权访问管理接口";
        } else if (status == 404) {
            code = "ADMIN_API_UNKNOWN_ROUTE";
            name = "访问未知管理接口";
        } else if (status == 405) {
            code = "ADMIN_API_METHOD_NOT_ALLOWED";
            name = "使用不支持的方法访问管理接口";
        } else {
            code = "ADMIN_API_REQUEST";
            name = "管理接口请求 " + method + " " + uri;
        }
        AuditOperationKind kind = switch (method) {
            case "GET", "HEAD" -> AuditOperationKind.QUERY;
            case "POST" -> AuditOperationKind.CREATE;
            case "PUT", "PATCH" -> AuditOperationKind.UPDATE;
            case "DELETE" -> AuditOperationKind.DELETE;
            default -> AuditOperationKind.OTHER;
        };
        return new AdminAuditRouteCatalog.Match(code, name, kind, "admin_http_api", null);
    }

    private static String resolveTargetIp(HttpServletRequest request) {
        if (StringUtils.hasText(request.getLocalAddr())) {
            return request.getLocalAddr().trim();
        }
        if (StringUtils.hasText(request.getServerName())) {
            return request.getServerName().trim();
        }
        return "127.0.0.1";
    }

    private static String resolveErrorCode(int status, boolean threw, boolean businessFailure) {
        if (threw) {
            return "INTERNAL_ERROR";
        }
        if (businessFailure) {
            return "BUSINESS_REJECTED";
        }
        return switch (status) {
            case 401 -> "UNAUTHENTICATED";
            case 403 -> "ACCESS_DENIED";
            case 404 -> "UNKNOWN_ROUTE";
            case 405 -> "METHOD_NOT_ALLOWED";
            default -> status >= 500 ? "INTERNAL_ERROR" : "HTTP_" + status;
        };
    }

    private static String resolveErrorMessage(
        HttpServletRequest request,
        int status,
        Throwable failure,
        boolean businessFailure,
        String errorCode
    ) {
        if (businessFailure) {
            Object rawFailureMessage = request.getAttribute(AdminAuditRequestState.BUSINESS_FAILURE_MESSAGE);
            if (rawFailureMessage instanceof String msg && !msg.isBlank()) {
                return msg.trim();
            }
            return "业务校验未通过 (BUSINESS_REJECTED)";
        }
        if (failure != null) {
            return errorCode + ": 请求处理异常 (" + failure.getClass().getSimpleName() + ")";
        }
        return switch (status) {
            case 401 -> "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)";
            case 403 -> "ACCESS_DENIED: 无权访问该资源 (HTTP 403)";
            case 404 -> "UNKNOWN_ROUTE: 请求的接口路径不存在 (HTTP 404)";
            case 405 -> "METHOD_NOT_ALLOWED: 不支持的请求方法 (HTTP 405)";
            default -> status >= 500
                ? "INTERNAL_ERROR: 服务内部处理失败 (HTTP " + status + ")"
                : errorCode + ": 请求处理失败 (HTTP " + status + ")";
        };
    }
}
