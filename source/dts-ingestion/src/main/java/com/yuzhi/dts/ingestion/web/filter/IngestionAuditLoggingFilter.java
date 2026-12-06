package com.yuzhi.dts.ingestion.web.filter;

import com.yuzhi.dts.common.net.IpAddressUtils;
import com.yuzhi.dts.ingestion.security.SecurityUtils;
import com.yuzhi.dts.ingestion.service.audit.IngestionHttpAuditForwarderService;
import com.yuzhi.dts.ingestion.service.audit.IngestionHttpAuditForwarderService.IngestionHttpAuditEvent;
import jakarta.servlet.FilterChain;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

public class IngestionAuditLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(IngestionAuditLoggingFilter.class);
    private static final String ATTRIBUTE_AUDITED = IngestionAuditLoggingFilter.class.getName() + ".AUDITED";
    private static final String UNAUTHENTICATED_ACTOR = "unauthenticated";
    private static final String UNAUTHENTICATED_ACTOR_NAME = "未认证请求";
    private static final long READ_DEDUPE_WINDOW_MS = 2_000L;
    private static final int READ_DEDUPE_MAX_SIZE = 2_048;

    private final ObjectProvider<IngestionHttpAuditForwarderService> forwarderProvider;
    private final ConcurrentHashMap<String, Long> recentReadEvents = new ConcurrentHashMap<>();

    public IngestionAuditLoggingFilter(ObjectProvider<IngestionHttpAuditForwarderService> forwarderProvider) {
        this.forwarderProvider = forwarderProvider;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (request == null || Boolean.TRUE.equals(request.getAttribute(ATTRIBUTE_AUDITED))) {
            return true;
        }
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String uri = resolveEffectiveRequestUri(request);
        if (!StringUtils.hasText(uri)) {
            return true;
        }
        if (
            uri.startsWith("/management") ||
            uri.startsWith("/actuator") ||
            "/favicon.ico".equals(uri)
        ) {
            return true;
        }
        return !(uri.equals("/api") || uri.startsWith("/api/") || uri.equals("/internal") || uri.startsWith("/internal/"));
    }

    @Override
    protected void doFilterInternal(
        @NonNull HttpServletRequest request,
        @NonNull HttpServletResponse response,
        @NonNull FilterChain filterChain
    ) throws ServletException, IOException {
        long startNanos = System.nanoTime();
        Throwable failure = null;
        try {
            filterChain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException | Error ex) {
            failure = ex;
            throw ex;
        } finally {
            recordIfNeeded(request, response, startNanos, failure);
        }
    }

    private void recordIfNeeded(
        HttpServletRequest request,
        HttpServletResponse response,
        long startNanos,
        Throwable failure
    ) {
        try {
            IngestionHttpAuditForwarderService forwarder = forwarderProvider != null
                ? forwarderProvider.getIfAvailable()
                : null;
            if (forwarder == null || !forwarder.isEnabled()) {
                return;
            }
            String method = request.getMethod();
            String uri = resolveEffectiveRequestUri(request);
            int effectiveStatus = resolveEffectiveStatus(request, response, failure);
            boolean failed = failure != null || effectiveStatus >= 400;

            String resolvedActor = resolveActor();
            boolean hasHumanActor = resolvedActor != null;
            if (!hasHumanActor && !failed) {
                return;
            }

            String actor = hasHumanActor ? resolvedActor : UNAUTHENTICATED_ACTOR;
            String actorName = hasHumanActor ? resolvedActor : UNAUTHENTICATED_ACTOR_NAME;
            List<String> actorRoles = hasHumanActor ? resolveRoles() : List.of();

            boolean read = "GET".equalsIgnoreCase(method);
            if (read && !failed && isSupplementaryRead(uri)) {
                return;
            }

            String clientIp = IpAddressUtils.resolveClientIp(request::getHeader, request.getRemoteAddr());
            String targetIp = resolveTargetIp(request);
            String action = deriveAction(method, uri);
            String affectedFeature = "数据接入 / " + action;
            String errorReason = failed ? resolveErrorReason(effectiveStatus, failure) : null;
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);

            IngestionHttpAuditEvent event = new IngestionHttpAuditEvent(
                actor,
                actorName,
                actorRoles,
                resolveModule(uri),
                deriveActionCode(method, uri),
                action,
                deriveOperationType(method, uri),
                resolveResourceType(uri),
                resolveResourceId(uri),
                failed ? "FAILED" : "SUCCESS",
                method,
                uri,
                clientIp,
                targetIp,
                affectedFeature,
                errorReason,
                effectiveStatus,
                request.getHeader("User-Agent"),
                durationMs
            );

            if (read && !failed && shouldDedupeRead(actor, event)) {
                return;
            }
            forwarder.record(event);
            request.setAttribute(ATTRIBUTE_AUDITED, Boolean.TRUE);
        } catch (Exception ex) {
            log.warn("Ingestion HTTP audit capture failed for {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
        }
    }

    private String resolveActor() {
        String login = SecurityUtils.getCurrentUserLogin().orElse(null);
        if (!StringUtils.hasText(login)) {
            return null;
        }
        String trimmed = login.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (
            "anonymous".equals(lower) ||
            "anonymoususer".equals(lower) ||
            "unknown".equals(lower) ||
            "system".equals(lower) ||
            lower.startsWith("service:") ||
            lower.startsWith("_system:")
        ) {
            return null;
        }
        return trimmed;
    }

    private List<String> resolveRoles() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getAuthorities() == null) {
            return List.of();
        }
        return authentication.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .filter(StringUtils::hasText)
            .distinct()
            .sorted()
            .toList();
    }

    private boolean isSupplementaryRead(String uri) {
        if (!StringUtils.hasText(uri)) {
            return false;
        }
        String lower = uri.toLowerCase(Locale.ROOT);
        if (lower.contains("/export") || lower.contains("/download") || lower.contains("/preview")) {
            return false;
        }
        return lower.endsWith("/capabilities") || lower.endsWith("/options") || lower.contains("/health");
    }

    private boolean shouldDedupeRead(String actor, IngestionHttpAuditEvent event) {
        String key = actor + "|" + event.httpMethod() + "|" + event.requestUri();
        long now = System.currentTimeMillis();
        Long previous = recentReadEvents.put(key, now);
        if (recentReadEvents.size() > READ_DEDUPE_MAX_SIZE) {
            long threshold = now - READ_DEDUPE_WINDOW_MS;
            recentReadEvents.entrySet().removeIf(entry -> entry.getValue() < threshold);
        }
        return previous != null && (now - previous) <= READ_DEDUPE_WINDOW_MS;
    }

    private static String resolveEffectiveRequestUri(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if ("/error".equals(uri) || (uri != null && uri.startsWith("/error/"))) {
            Object errorUri = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
            if (errorUri instanceof String s && StringUtils.hasText(s)) {
                return s.trim();
            }
        }
        return uri;
    }

    private static int resolveEffectiveStatus(HttpServletRequest request, HttpServletResponse response, Throwable failure) {
        int responseStatus = response.getStatus();
        if (failure != null) {
            return responseStatus >= 400 ? responseStatus : HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
        }
        if (responseStatus >= 400) {
            return responseStatus;
        }
        Object errorStatus = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        if (errorStatus instanceof Number n && n.intValue() >= 400) {
            return n.intValue();
        }
        return responseStatus;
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

    private static String resolveErrorReason(int status, Throwable failure) {
        if (failure != null) {
            return "UNHANDLED_REQUEST_EXCEPTION: 请求处理异常 (" + failure.getClass().getSimpleName() + ")";
        }
        return switch (status) {
            case 401 -> "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)";
            case 403 -> "ACCESS_DENIED: 无权访问该资源 (HTTP 403)";
            case 404 -> "UNKNOWN_ROUTE: 请求的接口路径不存在 (HTTP 404)";
            case 405 -> "METHOD_NOT_ALLOWED: 不支持的请求方法 (HTTP 405)";
            default -> status >= 500
                ? "INTERNAL_ERROR: 服务内部处理失败 (HTTP " + status + ")"
                : "HTTP_" + status + ": 请求处理失败 (HTTP " + status + ")";
        };
    }

    private static String resolveModule(String uri) {
        return "ingestion." + canonicalSegment(uri);
    }

    private static String resolveResourceType(String uri) {
        return "ingestion." + canonicalSegment(uri);
    }

    private static String resolveResourceId(String uri) {
        if (!StringUtils.hasText(uri)) {
            return null;
        }
        String[] parts = uri.split("/");
        for (int i = parts.length - 1; i >= 0; i--) {
            String part = parts[i] == null ? "" : parts[i].trim();
            if (part.matches("\\d+") || part.matches("[0-9a-fA-F-]{32,36}")) {
                return part;
            }
        }
        return null;
    }

    private static String deriveOperationType(String method, String uri) {
        String lower = uri == null ? "" : uri.toLowerCase(Locale.ROOT);
        if (lower.contains("export") || lower.contains("download")) {
            return "EXPORT";
        }
        if (lower.contains("rollback") || lower.contains("restore")) {
            return "UPDATE";
        }
        if (lower.contains("execute") || lower.contains("trigger") || lower.contains("run") || lower.contains("pre-check")) {
            return "EXECUTE";
        }
        return switch (method == null ? "" : method.toUpperCase(Locale.ROOT)) {
            case "POST" -> "CREATE";
            case "PUT", "PATCH" -> "UPDATE";
            case "DELETE" -> "DELETE";
            default -> "READ";
        };
    }

    private static String deriveActionCode(String method, String uri) {
        String segment = canonicalSegment(uri).replace('-', '_').toUpperCase(Locale.ROOT);
        return "INGESTION_" + segment + "_" + deriveOperationType(method, uri);
    }

    private static String deriveAction(String method, String uri) {
        String friendly = friendlyName(canonicalSegment(uri));
        String opType = deriveOperationType(method, uri);
        return switch (opType) {
            case "EXPORT" -> "导出" + friendly;
            case "EXECUTE" -> "执行" + friendly;
            case "CREATE" -> "新增" + friendly;
            case "UPDATE" -> "修改" + friendly;
            case "DELETE" -> "删除" + friendly;
            default -> "查看" + friendly;
        };
    }

    private static String canonicalSegment(String uri) {
        if (!StringUtils.hasText(uri)) {
            return "general";
        }
        String[] parts = uri.split("/");
        for (String part : parts) {
            if (!StringUtils.hasText(part) || "api".equals(part) || "ingestion".equals(part) || "internal".equals(part)) {
                continue;
            }
            return part.toLowerCase(Locale.ROOT);
        }
        return "general";
    }

    private static String friendlyName(String segment) {
        return Map.ofEntries(
            Map.entry("tasks", "接入任务"),
            Map.entry("rollback", "数据回滚"),
            Map.entry("infra", "基础设施"),
            Map.entry("files", "文件接入"),
            Map.entry("file-sources", "文件数据源"),
            Map.entry("data-sources", "数据源"),
            Map.entry("realtime", "实时同步"),
            Map.entry("metadata", "元数据同步"),
            Map.entry("operations", "运维操作"),
            Map.entry("pre-check", "接入预检")
        ).getOrDefault(segment, segment);
    }
}
