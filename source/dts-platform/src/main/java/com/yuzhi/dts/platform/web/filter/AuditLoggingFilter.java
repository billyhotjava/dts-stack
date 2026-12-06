package com.yuzhi.dts.platform.web.filter;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.security.AuthEndpointPaths;
import com.yuzhi.dts.common.net.IpAddressUtils;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.audit.AuditFlowManager;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService.PendingAuditEvent;
import com.yuzhi.dts.common.audit.AuditStage;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.FilterChain;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;

@Component
public class AuditLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AuditLoggingFilter.class);
    private static final String[] EXCLUDED_PATH_PREFIXES = new String[] {
        "/management",
        "/actuator",
        "/v3/api-docs",
        "/swagger",
        "/webjars",
        // auth APIs are domain-audited explicitly; skip generic request log to avoid anonymousUser actor
        AuthEndpointPaths.KEYCLOAK_AUTH_API_BASE,
        // localization is permitAll and fetched pre-login by FE
        AuthEndpointPaths.KEYCLOAK_LOCALIZATION_API_BASE
    };

    private static final boolean AUDIT_CONTEXT_PRESENT;
    private static final Class<?> AUDIT_CONTEXT_CLASS;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<Map<String, Object>>() {};
    private static final String ATTRIBUTE_BODY_CACHE = AuditLoggingFilter.class.getName() + ".JSON_BODY";
    private static final String ATTRIBUTE_AUDITED = AuditLoggingFilter.class.getName() + ".AUDITED";
    public static final String ATTR_OVERRIDE_ERROR_CODE = AuditLoggingFilter.class.getName() + ".OVERRIDE_ERROR_CODE";
    public static final String ATTR_OVERRIDE_ERROR_REASON = AuditLoggingFilter.class.getName() + ".OVERRIDE_ERROR_REASON";
    private static final String UNAUTHENTICATED_ACTOR = "unauthenticated";

    static {
        boolean present;
        Class<?> ctxClass = null;
        try {
            ctxClass = Class.forName("com.yuzhi.dts.platform.service.audit.AuditRequestContext");
            present = true;
        } catch (ClassNotFoundException | NoClassDefFoundError ex) {
            present = false;
        }
        AUDIT_CONTEXT_PRESENT = present;
        AUDIT_CONTEXT_CLASS = ctxClass;
    }

    private final ObjectProvider<AuditForwarderService> auditServiceProvider;
    private final AuditFlowManager flowManager;
    private final boolean accessLogEnabled;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.micrometer.core.instrument.MeterRegistry auditMetrics = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();

    public AuditLoggingFilter(
        ObjectProvider<AuditForwarderService> auditServiceProvider,
        AuditFlowManager flowManager,
        @Value("${dts.http-access-log:false}") boolean accessLogEnabled
    ) {
        this.auditServiceProvider = auditServiceProvider;
        this.flowManager = flowManager;
        this.accessLogEnabled = accessLogEnabled;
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
        String path = resolveEffectiveRequestUri(request);
        if (path == null) {
            return true;
        }
        for (String prefix : EXCLUDED_PATH_PREFIXES) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
        throws ServletException, IOException {
        long start = System.nanoTime();
        ContentCachingRequestWrapper wrapper = new ContentCachingRequestWrapper(request);
        ContentCachingResponseWrapper responseWrapper = new ContentCachingResponseWrapper(response);
        clearAuditContext();
        String actionHeader = wrapper.getHeader("X-Audit-Action");
        String flowHeader = wrapper.getHeader("X-Audit-Flow");
        String stageHeader = wrapper.getHeader("X-Audit-Stage");
        AuditStage declaredStage = StringUtils.hasText(stageHeader) ? AuditStage.fromString(stageHeader) : null;
        boolean flowOwned = false;
        Throwable failure = null;
        AuditFlowManager.FlowContext flowContext = null;
        if (StringUtils.hasText(actionHeader)) {
            String flowId = StringUtils.hasText(flowHeader) ? flowHeader : null;
            if (declaredStage == AuditStage.BEGIN) {
                flowContext = flowManager.begin(actionHeader, flowId);
                flowOwned = true;
            } else {
                flowContext = flowManager.attach(actionHeader, flowId);
                flowOwned = true;
            }
        }
        try {
            filterChain.doFilter(wrapper, responseWrapper);
        } catch (IOException | ServletException ex) {
            failure = ex;
            throw ex;
        } catch (RuntimeException | Error ex) {
            failure = ex;
            throw ex;
        } finally {
            try {
                boolean alreadyAudited = wasDomainAuditMarked();
                boolean fallbackRequested = consumeFallbackRequest();
                PendingAuditEvent event = buildEvent(wrapper, responseWrapper, System.nanoTime() - start, failure);
                alreadyAudited = alreadyAudited && com.yuzhi.dts.platform.service.audit.AuditRequestContext.wasDomainAudited(event.result);
                boolean suppressed = shouldSuppressAudit(wrapper, event);
                boolean failedEvent = "FAILED".equalsIgnoreCase(event.result);
                boolean failedApiOrError = failedEvent && (isApiPath(event.requestUri) || isErrorPath(wrapper.getRequestURI()));
                // Auto-enable fallback for write operations (POST/PUT/DELETE/PATCH), failed API/error responses,
                // and auditable read queries so that structured audit evidence is never bypassed
                if (!fallbackRequested && !alreadyAudited) {
                    String method = wrapper.getMethod();
                    if (failedApiOrError) {
                        fallbackRequested = true;
                    } else if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)
                            || "DELETE".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method)) {
                        fallbackRequested = true;
                    } else if (shouldRecordReadFallback(wrapper, event)) {
                        fallbackRequested = true;
                    }
                }
                if (fallbackRequested && !alreadyAudited && !suppressed) {
                    AuditForwarderService svc = auditServiceProvider.getIfAvailable();
                    if (svc != null) {
                        boolean authenticated = com.yuzhi.dts.platform.security.SecurityUtils.isAuthenticated();
                        String actor = event.actor == null ? "" : event.actor.trim();
                        boolean hasAuthenticatedActor = authenticated
                            && !actor.isEmpty()
                            && !"anonymous".equalsIgnoreCase(actor)
                            && !"anonymoususer".equalsIgnoreCase(actor);
                        if (hasAuthenticatedActor) {
                            svc.record(event);
                            request.setAttribute(ATTRIBUTE_AUDITED, Boolean.TRUE);
                        } else if (failedApiOrError) {
                            // Record unauthenticated/anonymous API failures (401/403/404/405/5xx or exceptions)
                            // with full 6-element structured audit evidence instead of silently dropping them
                            event.actor = UNAUTHENTICATED_ACTOR;
                            event.metadata = new java.util.LinkedHashMap<>(event.metadata == null ? Map.of() : event.metadata);
                            event.metadata.put("authenticated", false);
                            svc.record(event);
                            request.setAttribute(ATTRIBUTE_AUDITED, Boolean.TRUE);
                        } else if (log.isDebugEnabled()) {
                            log.debug("Skip HTTP fallback audit for actor='{}', uri={}", actor, request.getRequestURI());
                        }
                    } else {
                        throw new IllegalStateException("AuditForwarderService is unavailable");
                    }
                }
                Map<String, Object> flowSummary = new HashMap<>();
                flowSummary.put("status", resolveEffectiveStatus(wrapper, responseWrapper, failure));
                flowSummary.put("uri", event.requestUri != null ? event.requestUri : wrapper.getRequestURI());
                flowSummary.put("method", wrapper.getMethod());
                flowSummary.put("durationMs", event.latencyMs);
                flowSummary.put("actor", event.actor);
                flowSummary.put("result", event.result);
                if (failure != null) {
                    flowSummary.put("exception", failure.getClass().getSimpleName());
                    flowSummary.put("errorCode", "UNHANDLED_REQUEST_EXCEPTION");
                }
                AuditStage effectiveStage = failedEvent ? AuditStage.FAIL : declaredStage;
                if (flowContext != null && effectiveStage == null) {
                    effectiveStage = failedEvent ? AuditStage.FAIL : AuditStage.SUCCESS;
                }
                if (flowContext != null) {
                    if (effectiveStage == AuditStage.SUCCESS) {
                        flowManager.completeSuccess(flowSummary);
                    } else if (effectiveStage == AuditStage.FAIL) {
                        flowManager.completeFailure(failure, flowSummary);
                    } else if (effectiveStage != AuditStage.BEGIN) {
                        flowManager.appendSupportingCall(wrapper.getMethod(), wrapper.getRequestURI(), flowSummary);
                    }
                }
                // Lightweight access log for quick dev troubleshooting
                if (accessLogEnabled && log.isInfoEnabled()) {
                    String user = event.actor == null || event.actor.isBlank() ? "anonymous" : event.actor;
                    String uri = event.requestUri == null ? wrapper.getRequestURI() : event.requestUri;
                    String safeIp = (event.clientIp == null || event.clientIp.isBlank()) ? "-" : event.clientIp;
                    log.info(
                        "[access] {} {} status={} user={} ua=\"{}\" ip={} dur={}ms",
                        wrapper.getMethod(),
                        uri,
                        resolveEffectiveStatus(wrapper, responseWrapper, failure),
                        user,
                        safeHeader(wrapper, "User-Agent"),
                        safeIp,
                        event.latencyMs
                    );
                }
            } catch (Exception ex) {
                auditMetrics.counter("dts.platform.audit.record.failure").increment();
                log.error("event=platform_request_audit_failed method={} uri={} failureType={}", request.getMethod(), request.getRequestURI(), ex.getClass().getSimpleName());
                if (!response.isCommitted()) response.setHeader("X-DTS-Audit-Status", "unavailable");
            } finally {
                if (flowOwned) {
                    flowManager.clear();
                }
                try { responseWrapper.copyBodyToResponse(); }
                catch (IOException copyFailure) {
                    if (failure == null) throw copyFailure;
                    log.error("event=platform_response_copy_failed uri={}", request.getRequestURI());
                }
            }
        }
    }

    private void clearAuditContext() {
        if (!AUDIT_CONTEXT_PRESENT) {
            return;
        }
        try {
            if (AUDIT_CONTEXT_CLASS != null) {
                AUDIT_CONTEXT_CLASS.getMethod("clear").invoke(null);
            }
        } catch (ReflectiveOperationException | NoClassDefFoundError ignored) {}
    }

    private boolean wasDomainAuditMarked() {
        if (!AUDIT_CONTEXT_PRESENT) {
            return false;
        }
        try {
            if (AUDIT_CONTEXT_CLASS != null) {
                Object result = AUDIT_CONTEXT_CLASS.getMethod("wasDomainAudited").invoke(null);
                if (result instanceof Boolean b) {
                    return b.booleanValue();
                }
            }
        } catch (ReflectiveOperationException | NoClassDefFoundError ignored) {
            return false;
        }
        return false;
    }

    private boolean shouldRecordReadFallback(ContentCachingRequestWrapper request, PendingAuditEvent event) {
        if (request == null || event == null) {
            return false;
        }
        String uri = StringUtils.hasText(event.requestUri) ? event.requestUri : request.getRequestURI();
        if ("FAILED".equalsIgnoreCase(event.result) && (isApiPath(uri) || isErrorPath(request.getRequestURI()))) {
            return true;
        }
        if (!"GET".equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        if (!StringUtils.hasText(uri) || !uri.startsWith("/api/")) {
            return false;
        }
        if (isSupplementaryQuery(request)) {
            return false;
        }
        return StringUtils.hasText(event.action) && StringUtils.hasText(event.module);
    }

    private boolean consumeFallbackRequest() {
        if (!AUDIT_CONTEXT_PRESENT) {
            return false;
        }
        try {
            if (AUDIT_CONTEXT_CLASS != null) {
                Object result = AUDIT_CONTEXT_CLASS.getMethod("consumeHttpFallbackRequest").invoke(null);
                if (result instanceof Boolean b) {
                    return b.booleanValue();
                }
            }
        } catch (ReflectiveOperationException | NoClassDefFoundError ignored) {
            return false;
        }
        return false;
    }

    private PendingAuditEvent buildEvent(
        ContentCachingRequestWrapper request,
        ContentCachingResponseWrapper response,
        long elapsedNanos,
        Throwable failure
    ) {
        PendingAuditEvent event = new PendingAuditEvent();
        event.occurredAt = Instant.now();
        event.actor = SecurityUtils.getCurrentUserLogin().orElse("");
        event.actorRole = resolvePrimaryAuthority();
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        event.actorRoles = authentication == null ? List.of() : authentication.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority).distinct().sorted().toList();
        String uri = resolveEffectiveRequestUri(request);
        String[] seg = splitSegments(uri);
        String module = resolveModuleFromSegments(seg);
        String resourceType = resolveResourceTypeFromSegments(seg);
        event.module = module;
        event.resourceType = resourceType;
        // Derive a semantic action code instead of raw "METHOD URI"
        event.action = deriveActionCode(resourceType, request.getMethod());
        String defaultResourceId = uri;
        event.resourceId = null;
        String forwardedCombined = request.getHeader("Forwarded");
        String forwardedHeader = request.getHeader("X-Forwarded-For");
        String realIpHeader = request.getHeader("X-Real-IP");
        String remoteAddress = request.getRemoteAddr();
        String[] ipCandidates = resolveClientIpCandidates(forwardedCombined, forwardedHeader, realIpHeader, remoteAddress);
        String resolvedClientIp = IpAddressUtils.resolveClientIp(ipCandidates);
        event.clientIp = resolvedClientIp;
        logClientIpTrace("platform", forwardedHeader, forwardedCombined, realIpHeader, remoteAddress, resolvedClientIp, ipCandidates);
        event.clientAgent = request.getHeader("User-Agent");
        event.requestUri = uri;
        event.httpMethod = request.getMethod();
        int effectiveStatus = resolveEffectiveStatus(request, response, failure);
        boolean httpFail = effectiveStatus >= HttpStatus.BAD_REQUEST.value();
        boolean bizFail = failure == null && detectBizFailure(response);
        event.result = (failure != null || httpFail || bizFail) ? "FAILED" : "SUCCESS";
        event.latencyMs = (int) (elapsedNanos / 1_000_000);

        Map<String, Object> payload = new HashMap<>();
        payload.put("status", effectiveStatus);
        if (!request.getParameterMap().isEmpty()) {
            payload.put("queryKeys", request.getParameterMap().keySet().stream().sorted().toList());
        }
        payload.put("responseSize", (long) response.getContentAsByteArray().length);
        payload.put("requestSize", request.getContentLengthLong());
        event.payload = payload;
        applySemanticHints(event, request, defaultResourceId);
        com.yuzhi.dts.platform.service.audit.PlatformHttpAuditCatalog.apply(request.getMethod(), uri, event);
        event.metadata = new java.util.LinkedHashMap<>(event.metadata == null ? Map.of() : event.metadata);
        event.metadata.put("queryFingerprint", com.yuzhi.dts.platform.service.audit.PlatformHttpAuditCatalog.queryFingerprint(request));
        event.metadata.put("httpStatus", effectiveStatus);
        String targetIp = resolveTargetIp(request);
        event.metadata.putIfAbsent("targetIp", targetIp);
        if (StringUtils.hasText(resolvedClientIp)) {
            event.metadata.putIfAbsent("sourceIp", resolvedClientIp);
        }
        String featureLabel = StringUtils.hasText(event.summary) ? event.summary : (StringUtils.hasText(event.action) ? event.action : event.requestUri);
        if (StringUtils.hasText(featureLabel)) {
            event.metadata.putIfAbsent("affectedFeature", featureLabel);
        }
        if ("FAILED".equalsIgnoreCase(event.result)) {
            Object overrideCode = request.getAttribute(ATTR_OVERRIDE_ERROR_CODE);
            Object overrideReason = request.getAttribute(ATTR_OVERRIDE_ERROR_REASON);
            String errorCode = overrideCode instanceof String s && StringUtils.hasText(s)
                ? s.trim()
                : resolveErrorCode(effectiveStatus, failure, bizFail);
            String errorReason = overrideReason instanceof String s && StringUtils.hasText(s)
                ? s.trim()
                : resolveErrorReason(effectiveStatus, failure, bizFail, errorCode);
            payload.put("errorCode", errorCode);
            event.metadata.put("errorCode", errorCode);
            event.metadata.put("errorReason", errorReason);
        }
        if (!StringUtils.hasText(event.resourceId) && !event.disableDefaultResourceFallback) {
            event.resourceId = defaultResourceId;
        }
        return event;
    }

    private static String resolveEffectiveRequestUri(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String uri = request.getRequestURI();
        if (isErrorPath(uri)) {
            Object errorUri = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
            if (errorUri instanceof String s && StringUtils.hasText(s)) {
                return s.trim();
            }
        }
        return uri;
    }

    private static int resolveEffectiveStatus(HttpServletRequest request, ContentCachingResponseWrapper response, Throwable failure) {
        int responseStatus = response.getStatus();
        if (failure != null) {
            return responseStatus >= HttpStatus.BAD_REQUEST.value() ? responseStatus : HttpStatus.INTERNAL_SERVER_ERROR.value();
        }
        if (responseStatus >= HttpStatus.BAD_REQUEST.value()) {
            return responseStatus;
        }
        Object errorStatus = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        if (errorStatus instanceof Number n && n.intValue() >= HttpStatus.BAD_REQUEST.value()) {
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

    private static boolean isApiPath(String uri) {
        if (!StringUtils.hasText(uri)) {
            return false;
        }
        return uri.equals("/api") || uri.startsWith("/api/") || uri.equals("/openapi") || uri.startsWith("/openapi/");
    }

    private static boolean isErrorPath(String uri) {
        return "/error".equals(uri) || (uri != null && uri.startsWith("/error/"));
    }

    private static String resolveErrorCode(int status, Throwable failure, boolean bizFail) {
        if (failure != null) {
            return "UNHANDLED_REQUEST_EXCEPTION";
        }
        if (status >= HttpStatus.BAD_REQUEST.value()) {
            return switch (status) {
                case 401 -> "UNAUTHENTICATED";
                case 403 -> "ACCESS_DENIED";
                case 404 -> "UNKNOWN_ROUTE";
                case 405 -> "METHOD_NOT_ALLOWED";
                default -> status >= 500 ? "INTERNAL_ERROR" : "HTTP_" + status;
            };
        }
        return bizFail ? "BUSINESS_REJECTED" : "HTTP_" + status;
    }

    private static String resolveErrorReason(int status, Throwable failure, boolean bizFail, String errorCode) {
        if (failure != null) {
            return errorCode + ": 请求处理异常 (" + failure.getClass().getSimpleName() + ")";
        }
        if (status >= HttpStatus.BAD_REQUEST.value()) {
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
        return bizFail ? "BUSINESS_REJECTED: 业务处理失败" : errorCode;
    }

    private boolean shouldSuppressAudit(ContentCachingRequestWrapper request, PendingAuditEvent event) {
        if (request != null && !"FAILED".equalsIgnoreCase(event.result) && isSupplementaryQuery(request)) {
            return true;
        }
        String actor = event.actor;
        if (actor != null) {
            String normalizedActor = actor.trim().toLowerCase(Locale.ROOT);
            if (normalizedActor.startsWith("service:") || "system".equals(normalizedActor)) {
                return true;
            }
        }
        return false;
    }

    private boolean isSupplementaryQuery(ContentCachingRequestWrapper request) {
        if (request == null) {
            return false;
        }
        String uri = request.getRequestURI();
        String method = request.getMethod();
        if (!StringUtils.hasText(uri) || !StringUtils.hasText(method)) {
            return false;
        }
        if (!"GET".equalsIgnoreCase(method)) {
            return false;
        }
        String lowerUri = uri.toLowerCase(Locale.ROOT);
        if (lowerUri.startsWith("/api/infra/screen-fonts") || lowerUri.startsWith("/api/infra/screen-images")) {
            return true;
        }
        if (
            containsAny(
                lowerUri,
                "/export",
                "/download",
                "/csv",
                "/xlsx",
                "/excel",
                "/query",
                "/preview",
                "/explain",
                "/search",
                "/validate",
                "/diagnostics",
                "/diff",
                "/impact"
            )
        ) {
            return false;
        }
        if (
            uri.startsWith("/api/catalog/config") ||
            uri.startsWith("/api/catalog/summary") ||
            uri.startsWith("/api/catalog/domains") ||
            uri.startsWith("/api/catalog/classification-mapping") ||
            uri.startsWith("/api/catalog/masking-rules")
        ) {
            return true;
        }
        if (uri.startsWith("/api/forward-auth") || uri.startsWith("/api/menu/tree")) {
            return true;
        }
        if (
            lowerUri.endsWith("/asset-stats") ||
            lowerUri.endsWith("/stats") ||
            lowerUri.endsWith("/summary") ||
            lowerUri.contains("/options") ||
            lowerUri.contains("/dropdown") ||
            lowerUri.contains("/selector")
        ) {
            return true;
        }
        if (uri.startsWith("/api/catalog/datasets/") && uri.endsWith("/grants")) {
            return true;
        }
        if (uri.startsWith("/api/modeling/orgs") || uri.startsWith("/api/iam/orgs")) {
            // 组织树查询属于附带请求，不计入审计
            return true;
        }
        if (uri.startsWith("/api/directory/orgs") || uri.startsWith("/api/directory/users") || uri.startsWith("/api/directory/roles")) {
            return true;
        }
        if (uri.startsWith("/api/catalog/domains") || uri.contains("/dictionary/") || uri.contains("/lookup/")) {
            return true;
        }
        return false;
    }

    private String[] splitSegments(String uri) {
        if (uri == null || uri.isBlank()) {
            return new String[0];
        }
        String sanitized = uri.startsWith("/") ? uri.substring(1) : uri;
        return sanitized.split("/");
    }

    private String[] resolveClientIpCandidates(String forwardedCombined, String forwarded, String realIp, String remote) {
        List<String> candidates = new ArrayList<>();
        appendForwardedHeaderCandidates(forwardedCombined, candidates);
        if (StringUtils.hasText(forwarded)) {
            String[] parts = forwarded.split(",");
            for (String part : parts) {
                String trimmed = part == null ? null : part.trim();
                if (StringUtils.hasText(trimmed)) {
                    candidates.add(trimmed);
                }
            }
        }
        if (StringUtils.hasText(realIp)) {
            candidates.add(realIp.trim());
        }
        if (StringUtils.hasText(remote)) {
            candidates.add(remote.trim());
        }
        return candidates.toArray(new String[0]);
    }

    private void logClientIpTrace(String marker, String forwarded, String forwardedCombined, String realIp, String remote, String resolved, String[] candidates) {
        boolean fallbackToRemote = StringUtils.hasText(resolved)
            && StringUtils.hasText(remote)
            && resolved.trim().equals(remote.trim());
        boolean missingForwarded = !StringUtils.hasText(forwarded);
        if (log.isInfoEnabled()) {
            log.info("[{}-client-ip] resolved={} forwarded='{}' forwardedStd='{}' real='{}' remote='{}' candidates={} fallbackToRemote={} missingForwarded={}",
                marker,
                nullSafe(resolved),
                nullSafe(forwarded),
                nullSafe(forwardedCombined),
                nullSafe(realIp),
                nullSafe(remote),
                Arrays.toString(candidates),
                fallbackToRemote,
                missingForwarded
            );
        } else if (log.isDebugEnabled()) {
            log.debug("[{}-client-ip] resolved={} forwarded='{}' forwardedStd='{}' real='{}' remote='{}' candidates={} fallbackToRemote={} missingForwarded={}",
                marker,
                nullSafe(resolved),
                nullSafe(forwarded),
                nullSafe(forwardedCombined),
                nullSafe(realIp),
                nullSafe(remote),
                Arrays.toString(candidates),
                fallbackToRemote,
                missingForwarded
            );
        }
    }

    private void appendForwardedHeaderCandidates(String header, List<String> candidates) {
        if (!StringUtils.hasText(header)) {
            return;
        }
        String[] segments = header.split(",");
        for (String segment : segments) {
            if (!StringUtils.hasText(segment)) {
                continue;
            }
            String[] parts = segment.split(";");
            for (String part : parts) {
                String trimmed = part == null ? "" : part.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                int idx = trimmed.toLowerCase(Locale.ROOT).indexOf("for=");
                if (idx != 0) {
                    continue;
                }
                String value = trimmed.substring(4).trim();
                if (value.isEmpty()) {
                    continue;
                }
                if (value.startsWith("\"") && value.endsWith("\"") && value.length() > 1) {
                    value = value.substring(1, value.length() - 1);
                }
                if (value.startsWith("[")) {
                    int closeIdx = value.indexOf(']');
                    if (closeIdx > 0) {
                        String ipv6 = value.substring(1, closeIdx);
                        if (!ipv6.isBlank()) {
                            candidates.add(ipv6);
                            continue;
                        }
                    }
                }
                int colon = value.indexOf(':');
                if (colon > 0 && value.indexOf(':', colon + 1) == -1) {
                    value = value.substring(0, colon);
                }
                if (!value.isBlank() && !"unknown".equalsIgnoreCase(value)) {
                    candidates.add(value);
                }
            }
        }
    }

    private String nullSafe(String value) {
        return value == null ? "" : value;
    }

    // Prefer the first meaningful segment as module; skip common prefixes like "api", "v1", "v2"
    private String resolveModuleFromSegments(String[] seg) {
        if (seg == null || seg.length == 0) return "general";
        int i = 0;
        while (i < seg.length && (seg[i] == null || seg[i].isBlank() || isGenericPrefix(seg[i]))) i++;
        return i < seg.length ? seg[i] : "general";
    }

    private boolean isGenericPrefix(String s) {
        String k = s.toLowerCase();
        return k.equals("api") || k.equals("v1") || k.equals("v2");
    }

    // Derive a more specific resourceType from URI segments to avoid non-existent tables like "api"
    private String resolveResourceTypeFromSegments(String[] seg) {
        if (seg == null || seg.length == 0) return "general";
        int i = 0;
        while (i < seg.length && (seg[i] == null || seg[i].isBlank() || isGenericPrefix(seg[i]))) i++;
        if (i >= seg.length) return "general";
        String s1 = seg[i].toLowerCase();
        String s2 = (i + 1) < seg.length ? seg[i + 1].toLowerCase() : null;
        String s3 = (i + 2) < seg.length ? seg[i + 2].toLowerCase() : null;
        // Known mappings
        if ("keycloak".equals(s1) && "auth".equals(s2)) {
            return "admin.auth"; // maps to admin_keycloak_user
        }
        if ("admin".equals(s1)) {
            return "admin"; // maps to admin_keycloak_user in table mapping
        }
        if ("portal".equals(s1) && "menus".equals(s2)) {
            return "portal_menu";
        }
        // Fallbacks: prefer the next segment when present; otherwise use first meaningful
        if (s2 != null && !s2.isBlank()) {
            return s2;
        }
        return s1;
    }

    private String deriveActionCode(String resourceType, String httpMethod) {
        String friendly = friendlyName(resourceType);
        String method = httpMethod == null ? "" : httpMethod.toUpperCase(Locale.ROOT);
        return switch (method) {
            case "POST" -> "新增" + friendly;
            case "PUT", "PATCH" -> "修改" + friendly;
            case "DELETE" -> "删除" + friendly;
            case "GET" -> "查看" + friendly;
            default -> "操作" + friendly;
        };
    }

    private void applySemanticHints(PendingAuditEvent event, ContentCachingRequestWrapper request, String defaultResourceId) {
        String uri = request.getRequestURI();
        String method = request.getMethod() == null ? "" : request.getMethod().toUpperCase(Locale.ROOT);
        Map<String, String[]> params = request.getParameterMap();
        boolean paged = params.containsKey("page") || params.containsKey("size") || params.containsKey("limit");

        String policyUri = "/api/internal/modeling/governance-policy";
        boolean policyView = "GET".equals(method) && policyUri.equals(uri);
        boolean policyImpact = "GET".equals(method) && (policyUri + "/impact").equals(uri);
        boolean policyUpdate = "PUT".equals(method) && policyUri.equals(uri);
        if (policyView || policyImpact || policyUpdate) {
            String actionCode = "MODELING_GOVERNANCE_POLICY_" + (policyUpdate ? "UPDATE" : policyImpact ? "IMPACT" : "VIEW");
            String title = policyUpdate ? "修改模型发布治理策略" : policyImpact ? "查看治理策略切换影响" : "查看模型发布治理策略";
            event.module = "platform.modeling";
            event.resourceType = "model_governance_policy";
            event.operationType = policyUpdate ? "UPDATE" : "QUERY";
            event.summary = title;
            event.metadata = new HashMap<>(Map.of("actionCode", actionCode));
            setAction(event, title, "PLATFORM_DEFAULT", true, false);
            return;
        }

        if (uri.startsWith("/api/explore/query/preview")) {
            event.module = "platform.explore";
            event.resourceType = "explore.dataset";
            String datasetId = extractJsonField(request, "datasetId");
            setAction(event, "预览数据集", datasetId, true, false);
            return;
        }

        if (uri.startsWith("/api/explore/explain")) {
            event.module = "platform.explore";
            event.resourceType = "explore.query";
            if ("POST".equals(method)) {
                setAction(event, "查看查询计划", null, true, false);
            }
            return;
        }

        if (uri.startsWith("/api/explore/save-result/")) {
            String id = extractTrailingId(uri, "/api/explore/save-result");
            event.module = "platform.explore";
            event.resourceType = "explore.resultSet";
            if ("POST".equals(method)) {
                setAction(event, "保存查询结果", id, false, false);
            }
            return;
        }

        if (uri.startsWith("/api/explore/result-preview")) {
            String id = extractTrailingId(uri, "/api/explore/result-preview");
            event.module = "platform.explore";
            event.resourceType = "explore.resultSet";
            if ("GET".equals(method)) {
                setAction(event, "预览查询结果", id, false, false);
            }
            return;
        }

        if (uri.startsWith("/api/explore/result-sets/cleanup")) {
            event.module = "platform.explore";
            event.resourceType = "explore.resultSet";
            if ("POST".equals(method)) {
                setAction(event, "清理查询结果集", null, true, false);
            }
            return;
        }

        if (uri.startsWith("/api/explore/result-sets")) {
            String id = extractTrailingId(uri, "/api/explore/result-sets");
            event.module = "platform.explore";
            event.resourceType = "explore.resultSet";
            boolean isDownload = uri.contains("/download");
            if ("GET".equals(method) && !StringUtils.hasText(id)) {
                setAction(event, "查看查询结果列表", null, true, true);
            } else if ("GET".equals(method) && isDownload) {
                setAction(event, "下载查询结果", id, false, false);
            } else if ("GET".equals(method)) {
                setAction(event, "查看查询结果", id, false, false);
            } else if ("POST".equals(method) && !StringUtils.hasText(id)) {
                setAction(event, "提交查询任务", null, true, false);
            } else if ("DELETE".equals(method) && StringUtils.hasText(id)) {
                setAction(event, "删除查询结果", id, false, false);
            }
            return;
        }

        if (uri.startsWith("/api/menu/tree")) {
            event.module = "platform.menu";
            event.resourceType = "portal.menu";
            setAction(event, "获取菜单树", null, true, true);
            return;
        }

        if (uri.startsWith("/api/approval-requests")) {
            String id = extractTrailingId(uri, "/api/approval-requests");
            event.module = "platform.approval";
            event.resourceType = "approval.request";
            if ("GET".equals(method) && !StringUtils.hasText(id)) {
                setAction(event, "查看审批请求列表", null, true, true);
            } else if ("GET".equals(method)) {
                setAction(event, "查看审批请求", id, false, false);
            }
            return;
        }

        if (uri.startsWith("/api/explore/execute")) {
            event.module = "platform.explore";
            event.resourceType = "explore.query";
            if ("POST".equals(method)) {
                String datasetId = extractJsonField(request, "datasetId");
                setAction(event, "执行数据查询", datasetId, true, false);
            }
            return;
        }

        if (uri.startsWith("/api/explore/query-executions")) {
            event.module = "platform.explore";
            event.resourceType = "explore.execution";
            if ("GET".equals(method)) {
                setAction(event, "查看查询任务历史", null, true, true);
            }
            return;
        }

        if (uri.startsWith("/api/explore/saved-queries")) {
            event.module = "platform.explore";
            boolean run = uri.endsWith("/run") || uri.contains("/run?");
            String id = extractFirstPathSegment(uri, "/api/explore/saved-queries/");
            if (!StringUtils.hasText(id)) {
                id = extractTrailingId(uri, "/api/explore/saved-queries");
            }
            if (run) {
                event.resourceType = "explore.savedQuery";
                if ("POST".equals(method)) {
                    setAction(event, "运行保存查询", id, false, false);
                }
                return;
            }
            event.resourceType = "explore.savedQuery";
            switch (method) {
                case "GET" -> {
                    if (!StringUtils.hasText(id) || uri.endsWith("/saved-queries")) {
                        setAction(event, "查看保存查询列表", null, true, true);
                    } else {
                        setAction(event, "查看保存查询", id, false, false);
                    }
                }
                case "POST" -> {
                    String name = extractJsonField(request, "name");
                    setAction(event, "新建保存查询", name, true, false);
                }
                case "PUT" -> setAction(event, "更新保存查询", id, false, false);
                case "DELETE" -> setAction(event, "删除保存查询", id, false, false);
                default -> {}
            }
            return;
        }

        if (uri.startsWith("/api/catalog/datasets")) {
            String id = extractTrailingId(uri, "/api/catalog/datasets");
            event.module = "platform.catalog";
            event.resourceType = "catalog.dataset";
            if ("GET".equals(method) && !StringUtils.hasText(id)) {
                setAction(event, "查看数据集列表", null, true, true);
            } else if ("GET".equals(method)) {
                setAction(event, "查看数据集详情", id, false, false);
            }
            return;
        }

        if (uri.startsWith("/api/governance/compliance/batches")) {
            String id = extractTrailingId(uri, "/api/governance/compliance/batches");
            event.module = "platform.governance";
            event.resourceType = "governance.compliance";
            switch (method) {
                case "GET" -> {
                    if (!StringUtils.hasText(id)) {
                        setAction(event, "查看合规批次列表", null, true, true);
                    } else {
                        setAction(event, "查看合规批次", id, false, false);
                    }
                }
                case "POST" -> setAction(event, "新建合规批次", null, true, false);
                case "DELETE" -> setAction(event, "删除合规批次", id, false, false);
                default -> {}
            }
            return;
        }

        if (uri.startsWith("/api/governance/compliance/items")) {
            String id = extractTrailingId(uri, "/api/governance/compliance/items");
            event.module = "platform.governance";
            event.resourceType = "governance.compliance.item";
            if ("PUT".equals(method)) {
                setAction(event, "更新合规批次项", id, false, false);
            } else if ("DELETE".equals(method)) {
                setAction(event, "删除合规批次项", id, false, false);
            } else if ("GET".equals(method)) {
                if (!StringUtils.hasText(id)) {
                    setAction(event, "查看合规批次项列表", null, true, true);
                } else {
                    setAction(event, "查看合规批次项", id, false, false);
                }
            }
            return;
        }

        if (uri.startsWith("/api/governance/quality/rules")) {
            boolean toggle = uri.endsWith("/toggle");
            String id = extractTrailingId(uri, "/api/governance/quality/rules");
            if (toggle && !StringUtils.hasText(id)) {
                id = extractFirstPathSegment(uri, "/api/governance/quality/rules/");
            }
            event.module = "platform.governance";
            event.resourceType = "governance.quality.rule";
            switch (method) {
                case "GET" -> {
                    if (!StringUtils.hasText(id) || uri.endsWith("/rules")) {
                        setAction(event, "查看质量规则列表", null, true, true);
                    } else if (!toggle) {
                        setAction(event, "查看质量规则", id, false, false);
                    }
                }
                case "POST" -> {
                    if (toggle) {
                        setAction(event, "调整质量规则状态", id, false, false);
                    } else {
                        setAction(event, "新建质量规则", null, true, false);
                    }
                }
                case "PUT" -> setAction(event, "更新质量规则", id, false, false);
                case "DELETE" -> setAction(event, "删除质量规则", id, false, false);
                default -> {}
            }
            return;
        }

        if (uri.startsWith("/api/modeling/standards")) {
            String basePrefix = "/api/modeling/standards/";
            String standardId = extractFirstPathSegment(uri, basePrefix);
            boolean attachments = uri.contains("/attachments");
            event.module = "platform.modeling";
            if (attachments) {
                event.resourceType = "modeling.standard.attachment";
                String attachmentBase = standardId == null ? "/api/modeling/standards" : basePrefix + standardId + "/attachments";
                String attachmentId = standardId == null ? null : extractTrailingId(uri, attachmentBase);
                boolean isDownload = uri.contains("/download");
                if ("GET".equals(method) && !StringUtils.hasText(attachmentId)) {
                    setAction(event, "查看数据标准附件列表", standardId, true, true);
                } else if ("GET".equals(method) && isDownload) {
                    setAction(event, "下载数据标准附件", attachmentId, false, false);
                    event.operationType = "DOWNLOAD";
                } else if ("GET".equals(method)) {
                    setAction(event, "查看数据标准附件", attachmentId, false, false);
                } else if ("POST".equals(method)) {
                    setAction(event, "上传数据标准附件", standardId, false, false);
                } else if ("DELETE".equals(method)) {
                    setAction(event, "删除数据标准附件", attachmentId, false, false);
                }
            } else {
                event.resourceType = "modeling.standard";
                String id = extractTrailingId(uri, "/api/modeling/standards");
                if (!StringUtils.hasText(id)) {
                    id = standardId;
                }
                switch (method) {
                    case "GET" -> {
                        if (!StringUtils.hasText(id) || uri.endsWith("/standards")) {
                            setAction(event, "查看数据标准列表", null, true, true);
                        } else {
                            setAction(event, "查看数据标准", id, false, false);
                        }
                    }
                    case "POST" -> setAction(event, "新建数据标准", null, true, false);
                    case "PUT", "PATCH" -> setAction(event, "更新数据标准", id, false, false);
                    case "DELETE" -> setAction(event, "删除数据标准", id, false, false);
                    default -> {}
                }
            }
            return;
        }

        if (applyPriorityOperationHint(event, uri, method)) {
            return;
        }

        if ("GET".equals(method) && paged) {
            String friendly = friendlyName(event.resourceType);
            setAction(event, "查看" + friendly + "列表", null, true, true);
            return;
        }

        if ("GET".equals(method) && defaultResourceId != null && defaultResourceId.contains("/api")) {
            // Detail view heuristic: use last path segment as id when numeric/uuid
            String id = extractLastSegment(defaultResourceId);
            if (id != null && !id.isBlank() && !id.contains("/")) {
                setAction(event, "查看" + friendlyName(event.resourceType), id, false, false);
                return;
            }
        }
    }

    private boolean applyPriorityOperationHint(PendingAuditEvent event, String uri, String method) {
        if (event == null || !StringUtils.hasText(uri)) {
            return false;
        }
        String lowerUri = uri.toLowerCase(Locale.ROOT);
        String friendly = friendlyName(event.resourceType);
        String id = extractLastMeaningfulSegment(uri);

        if (containsAny(lowerUri, "/export", "/download", "/csv", "/xlsx", "/excel")) {
            setAction(event, "导出" + friendly, id, false, false);
            event.operationType = "EXPORT";
            return true;
        }
        if (containsAny(lowerUri, "/import", "/upload")) {
            setAction(event, "导入" + friendly, id, false, false);
            event.operationType = "IMPORT";
            return true;
        }
        if (containsAny(lowerUri, "/save", "/save-result", "/save-as", "/copy", "/clone")) {
            setAction(event, "保存" + friendly, id, false, false);
            event.operationType = "UPDATE";
            return true;
        }
        if (containsAny(lowerUri, "/sync", "/sync-schema", "/sync_schema", "/rescan", "/refresh", "/rebuild")) {
            setAction(event, "同步" + friendly, id, false, false);
            event.operationType = "REFRESH";
            return true;
        }
        if (containsAny(lowerUri, "/publish", "/submit", "/release")) {
            setAction(event, "发布" + friendly, id, false, false);
            event.operationType = "PUBLISH";
            return true;
        }
        if (containsAny(lowerUri, "/archive", "/offline")) {
            setAction(event, "归档" + friendly, id, false, false);
            event.operationType = "ARCHIVE";
            return true;
        }
        if (containsAny(lowerUri, "/restore", "/rollback", "/revert")) {
            setAction(event, "回滚" + friendly, id, false, false);
            event.operationType = "UPDATE";
            return true;
        }
        if (containsAny(lowerUri, "/approve", "/decide")) {
            setAction(event, "审批" + friendly, id, false, false);
            event.operationType = "APPROVE";
            return true;
        }
        if (containsAny(lowerUri, "/reject", "/cancel", "/close")) {
            setAction(event, "驳回" + friendly, id, false, false);
            event.operationType = "REJECT";
            return true;
        }
        if (containsAny(lowerUri, "/grant", "/public_link", "/public-link")) {
            setAction(event, "授权" + friendly, id, false, false);
            event.operationType = "GRANT";
            return true;
        }
        if (containsAny(lowerUri, "/revoke", "/ungrant")) {
            setAction(event, "撤销授权" + friendly, id, false, false);
            event.operationType = "REVOKE";
            return true;
        }
        if (containsAny(lowerUri, "/execute", "/run", "/trigger", "/apply", "/test", "/compile", "/docs", "/generate")) {
            setAction(event, "执行" + friendly, id, false, false);
            event.operationType = "EXECUTE";
            return true;
        }
        if (containsAny(lowerUri, "/query", "/preview", "/explain", "/search", "/validate", "/diagnostics", "/diff", "/impact")) {
            setAction(event, "查询" + friendly, id, "GET".equals(method), false);
            event.operationType = "READ";
            return true;
        }
        return false;
    }

    private boolean containsAny(String source, String... needles) {
        if (!StringUtils.hasText(source) || needles == null) {
            return false;
        }
        for (String needle : needles) {
            if (StringUtils.hasText(needle) && source.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private String extractLastMeaningfulSegment(String uri) {
        if (!StringUtils.hasText(uri)) {
            return null;
        }
        String working = uri;
        int queryIdx = working.indexOf('?');
        if (queryIdx >= 0) {
            working = working.substring(0, queryIdx);
        }
        String[] parts = working.split("/");
        for (int i = parts.length - 1; i >= 0; i--) {
            String part = parts[i] == null ? "" : parts[i].trim();
            if (!StringUtils.hasText(part) || isPriorityOperationSegment(part.toLowerCase(Locale.ROOT))) {
                continue;
            }
            return part;
        }
        return null;
    }

    private boolean isPriorityOperationSegment(String segment) {
        return switch (segment) {
            case "export", "download", "csv", "xlsx", "excel", "import", "upload", "save", "save-result", "save-as",
                "copy", "clone", "sync", "sync-schema", "sync_schema", "rescan", "refresh", "rebuild", "publish",
                "submit", "release", "archive", "offline", "restore", "rollback", "revert", "approve", "decide",
                "reject", "cancel", "close", "grant", "public_link", "public-link", "revoke", "ungrant", "execute",
                "run", "trigger", "apply", "test", "compile", "docs", "generate", "query", "preview", "explain",
                "search", "validate", "diagnostics", "diff", "impact" -> true;
            default -> false;
        };
    }

    private void setAction(
        AuditForwarderService.PendingAuditEvent event,
        String action,
        String resourceId,
        boolean disableFallback,
        boolean markList
    ) {
        if (event == null) {
            return;
        }
        if (StringUtils.hasText(action)) {
            event.action = action;
        }
        if (disableFallback) {
            event.disableDefaultResourceFallback = true;
        }
        if (markList) {
            event.extraTags = appendExtraTag(event.extraTags, "scope=list");
        }
        if (resourceId != null) {
            String trimmed = resourceId.trim();
            event.resourceId = trimmed.isEmpty() ? null : trimmed;
        } else {
            event.resourceId = null;
        }
    }

    private String extractTrailingId(String uri, String basePath) {
        if (uri == null || basePath == null) {
            return null;
        }
        if (!uri.startsWith(basePath)) {
            return null;
        }
        String remainder = uri.substring(basePath.length());
        if (remainder.isEmpty() || "/".equals(remainder)) {
            return null;
        }
        if (remainder.startsWith("/")) {
            remainder = remainder.substring(1);
        }
        int slash = remainder.indexOf('/');
        return slash >= 0 ? remainder.substring(0, slash) : remainder;
    }

    private String extractLastSegment(String uri) {
        if (uri == null || uri.isBlank()) {
            return null;
        }
        String trimmed = uri;
        int queryIdx = trimmed.indexOf('?');
        if (queryIdx >= 0) {
            trimmed = trimmed.substring(0, queryIdx);
        }
        if (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        int slash = trimmed.lastIndexOf('/');
        if (slash < 0) {
            return null;
        }
        return trimmed.substring(slash + 1);
    }

    private String friendlyName(String resourceType) {
        if (!StringUtils.hasText(resourceType)) {
            return "资源";
        }
        String key = resourceType.toLowerCase(Locale.ROOT);
        return switch (key) {
            case "explore.resultset", "explore.result-set", "explore.result" -> "查询结果";
            case "explore.dataset" -> "数据集";
            case "explore.query" -> "查询";
            case "explore.execution" -> "查询任务";
            case "explore.savedquery", "explore.saved-query" -> "保存查询";
            case "portal.menu", "portal_menu", "menu" -> "菜单";
            case "approval.request", "approval_request" -> "审批请求";
            case "organization", "organization_node" -> "组织";
            case "dataset", "data.dataset" -> "数据集";
            case "governance.compliance", "governance.compliance.batch" -> "合规批次";
            case "governance.compliance.item", "compliance.item" -> "合规批次项";
            case "governance.quality.rule", "quality.rule" -> "质量规则";
            case "modeling.standard", "modeling.standard.definition" -> "数据标准";
            case "modeling.standard.attachment", "standard.attachment" -> "数据标准附件";
            case "catalog", "catalogs" -> "数据目录";
            case "classification-mapping" -> "密级映射";
            case "masking-rules" -> "脱敏规则";
            case "domains" -> "主题域";
            case "access" -> "数据集访问审批";
            case "indicators" -> "指标";
            case "dimensions" -> "维度";
            case "tasks", "task" -> "任务";
            case "standards" -> "数据标准";
            case "models", "sql-models" -> "模型";
            case "dbt" -> "dbt模型";
            case "files", "file" -> "文件";
            case "tokens", "token" -> "令牌";
            case "permissions", "permission" -> "权限";
            case "requests", "request" -> "申请";
            case "grants", "grant" -> "授权";
            case "asset-grants" -> "资产授权";
            case "asset-ownership" -> "资产负责人";
            case "quality" -> "质量";
            case "issues", "issue" -> "问题";
            case "templates", "template" -> "模板";
            case "lineage" -> "血缘";
            case "sync" -> "同步任务";
            default -> resourceType;
        };
    }

    private String extractFirstPathSegment(String uri, String prefix) {
        if (!StringUtils.hasText(uri) || !StringUtils.hasText(prefix)) {
            return null;
        }
        String working = uri;
        int queryIdx = working.indexOf('?');
        if (queryIdx >= 0) {
            working = working.substring(0, queryIdx);
        }
        if (!working.startsWith(prefix)) {
            return null;
        }
        String remainder = working.substring(prefix.length());
        if (remainder.startsWith("/")) {
            remainder = remainder.substring(1);
        }
        if (remainder.isEmpty()) {
            return null;
        }
        int slash = remainder.indexOf('/');
        String segment = slash >= 0 ? remainder.substring(0, slash) : remainder;
        return trimToNull(segment);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String appendExtraTag(String existing, String addition) {
        if (!StringUtils.hasText(addition)) {
            return existing;
        }
        if (!StringUtils.hasText(existing)) {
            return addition;
        }
        if (existing.contains(addition)) {
            return existing;
        }
        return existing + "," + addition;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJsonBody(ContentCachingRequestWrapper request) {
        if (request == null) {
            return Collections.emptyMap();
        }
        Object cached = request.getAttribute(ATTRIBUTE_BODY_CACHE);
        if (cached instanceof Map<?, ?> cachedMap) {
            return (Map<String, Object>) cachedMap;
        }
        byte[] body = request.getContentAsByteArray();
        if (body == null || body.length == 0) {
            request.setAttribute(ATTRIBUTE_BODY_CACHE, Collections.emptyMap());
            return Collections.emptyMap();
        }
        String text = new String(body, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            request.setAttribute(ATTRIBUTE_BODY_CACHE, Collections.emptyMap());
            return Collections.emptyMap();
        }
        try {
            Map<String, Object> parsed = JSON.readValue(text, MAP_TYPE);
            request.setAttribute(ATTRIBUTE_BODY_CACHE, parsed);
            return parsed;
        } catch (Exception ex) {
            request.setAttribute(ATTRIBUTE_BODY_CACHE, Collections.emptyMap());
            return Collections.emptyMap();
        }
    }

    private String extractJsonField(ContentCachingRequestWrapper request, String path) {
        if (!StringUtils.hasText(path)) {
            return null;
        }
        Map<String, Object> body = readJsonBody(request);
        if (body.isEmpty()) {
            return null;
        }
        Object current = body;
        String[] segments = path.split("\\.");
        for (String segment : segments) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(segment);
            if (current == null) {
                return null;
            }
        }
        if (current instanceof List<?> list) {
            current = list.isEmpty() ? null : list.get(0);
        }
        if (current == null) {
            return null;
        }
        return trimToNull(String.valueOf(current));
    }

    private boolean detectBizFailure(ContentCachingResponseWrapper response) {
        try {
            byte[] body = response.getContentAsByteArray();
            if (body == null || body.length == 0) return false;
            String text = new String(body, java.nio.charset.StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) return false;
            com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
            com.fasterxml.jackson.databind.JsonNode node = om.readTree(text);
            if (node == null) return false;
            if (node.has("status") && node.get("status").isInt()) {
                int code = node.get("status").asInt(200);
                return code != 200;
            }
            if (node.has("status") && node.get("status").isTextual()) {
                String s = node.get("status").asText("");
                return !"SUCCESS".equalsIgnoreCase(s);
            }
            return false;
        } catch (Exception ignore) {
            return false;
        }
    }

    private String resolvePrimaryAuthority() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return null;
        }
        return authentication
            .getAuthorities()
            .stream()
            .findFirst()
            .map(GrantedAuthority::getAuthority)
            .orElse(null);
    }

    private String safeHeader(HttpServletRequest req, String name) {
        try {
            String v = req.getHeader(name);
            return v == null ? "" : v;
        } catch (Exception ignored) {
            return "";
        }
    }
}
