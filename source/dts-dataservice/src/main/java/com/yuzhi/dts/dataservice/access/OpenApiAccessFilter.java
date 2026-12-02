package com.yuzhi.dts.dataservice.access;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.net.IpAddressUtils;
import com.yuzhi.dts.dataservice.access.AccessCache.AppAccess;
import com.yuzhi.dts.dataservice.audit.AuditActions;
import com.yuzhi.dts.dataservice.audit.AuditEventWriter;
import com.yuzhi.dts.dataservice.audit.AuditEventWriter.AuditEvent;
import com.yuzhi.dts.dataservice.web.JsonResponses;
import com.yuzhi.dts.dataservice.web.OpenApiError;
import com.yuzhi.dts.dataservice.web.OpenMdmResource;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * F3/T02 + Sprint110 F6: checks every {@code /openapi/**} call except ping, in this order:
 * token (401) → client IP allowlist (403) → API grant (403) → optional per-app rate cap (429).
 * Master data is answered locally; data APIs are forwarded to dts-platform by
 * {@link com.yuzhi.dts.dataservice.web.OpenDataResource}. Every call to a published path is counted and audited.
 */
public class OpenApiAccessFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(OpenApiAccessFilter.class);
    /** The checked {@link AppAccess} of the caller, for controllers that need the app (data API forwarding). */
    public static final String ACCESS_ATTRIBUTE = OpenApiAccessFilter.class.getName() + ".access";
    /** Error code set by the controller layer when it answers with an {@link OpenApiError}. */
    public static final String ERROR_ATTRIBUTE = OpenApiAccessFilter.class.getName() + ".error";

    private final AccessCache accessCache;
    private final AppRateLimiter rateLimiter;
    private final CallCounter callCounter;
    private final AuditEventWriter auditWriter;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OpenApiAccessFilter(
        AccessCache accessCache,
        AppRateLimiter rateLimiter,
        CallCounter callCounter,
        AuditEventWriter auditWriter,
        ObjectMapper objectMapper,
        Clock clock
    ) {
        this.accessCache = accessCache;
        this.rateLimiter = rateLimiter;
        this.callCounter = callCounter;
        this.auditWriter = auditWriter;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return path == null || !(path.equals("/openapi") || path.startsWith("/openapi/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        if (ApiCodes.PING_PATH.equals(path)) {
            chain.doFilter(request, response);
            return;
        }
        ApiCodes.Route route = ApiCodes.route(path);
        if (route == null) {
            JsonResponses.write(response, objectMapper, OpenApiError.NOT_FOUND);
            return;
        }
        if (!route.method().equals(request.getMethod())) {
            response.setHeader(HttpHeaders.ALLOW, route.method());
            JsonResponses.write(response, objectMapper, OpenApiError.METHOD_NOT_ALLOWED);
            return;
        }
        String apiCode = route.apiCode();

        long started = System.nanoTime();
        String clientIp = IpAddressUtils.resolveClientIp(request::getHeader, request.getRemoteAddr());
        AppAccess access = null;
        OpenApiError denied = null;
        try {
            String token = TokenCodec.fromAuthorizationHeader(request.getHeader(HttpHeaders.AUTHORIZATION));
            access = token == null ? null : accessCache.resolve(TokenCodec.sha256Hex(token)).orElse(null);
            denied = decide(access, clientIp, route);
        } catch (DataAccessException ex) {
            log.error("event=open_api_access_lookup_failed cause={}", ex.getClass().getSimpleName());
            JsonResponses.write(response, objectMapper, OpenApiError.SERVICE_UNAVAILABLE);
            return;
        }

        if (denied != null) {
            JsonResponses.write(response, objectMapper, denied);
        } else {
            request.setAttribute(ACCESS_ATTRIBUTE, access);
            chain.doFilter(request, response);
        }

        int status = response.getStatus();
        boolean success = status >= 200 && status < 300;
        if (access != null && denied != OpenApiError.TOKEN_INVALID) {
            callCounter.record(access.appId(), apiCode, !success);
        }
        audit(request, route, access, denied, clientIp, status, success, started);
    }

    private OpenApiError decide(AppAccess access, String clientIp, ApiCodes.Route route) {
        if (access == null || !access.usableAt(clock.instant())) {
            return OpenApiError.TOKEN_INVALID;
        }
        if (!access.allowsIp(clientIp)) {
            return OpenApiError.IP_NOT_ALLOWED;
        }
        String apiCode = route.apiCode();
        if (!access.grants().contains(apiCode) && !accessCache.allowsProduct(access, apiCode, clock.instant())) {
            return OpenApiError.API_NOT_AUTHORIZED;
        }
        if (route.write() && !access.allowsWrite(apiCode)) {
            return OpenApiError.FORBIDDEN;
        }
        if (!rateLimiter.tryAcquire(access.appId(), access.token().qpsLimit())) {
            return OpenApiError.RATE_LIMITED;
        }
        return null;
    }

    private void audit(
        HttpServletRequest request,
        ApiCodes.Route route,
        AppAccess access,
        OpenApiError denied,
        String clientIp,
        int status,
        boolean success,
        long started
    ) {
        boolean knownApp = access != null && denied != OpenApiError.TOKEN_INVALID;
        String apiCode = route.apiCode();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("apiCode", apiCode);
        if (route.write()) {
            details.put("operation", "write");
        }
        details.put("httpStatus", status);
        details.put("durationMs", (System.nanoTime() - started) / 1_000_000L);
        String errorReason = null;
        if (denied != null) {
            details.put("errorCode", denied.name());
            errorReason = formatOpenApiErrorReason(denied);
        } else if (!success) {
            Object answered = request.getAttribute(ERROR_ATTRIBUTE);
            String errorCode = answered != null
                ? String.valueOf(answered)
                : (status == 503 ? OpenApiError.SERVICE_UNAVAILABLE.name() : "HTTP_" + status);
            details.put("errorCode", errorCode);
            errorReason = formatErrorCodeReason(errorCode, status);
        }
        Object rows = request.getAttribute(OpenMdmResource.ROWS_ATTRIBUTE);
        if (rows != null) {
            details.put("rows", rows);
        }
        if (knownApp) {
            details.put("appCode", access.token().appCode());
            details.put("appName", access.token().appName());
        }
        String query = request.getQueryString();
        String summary = (knownApp ? access.token().appName() : "未识别的调用方") + " 调用 " + apiCode + (success ? "" : "（失败）");
        String targetIp = request.getLocalAddr() != null && !request.getLocalAddr().isBlank()
            ? request.getLocalAddr().trim()
            : AuditEventWriter.resolveLocalHostIp();
        String affectedFeature = AuditActions.MODULE_NAME + " / " + apiCode;
        auditWriter.record(
            new AuditEvent(
                route.mdm() ? AuditActions.OPEN_MDM_QUERY : AuditActions.OPEN_DATA_QUERY,
                AuditActions.OPEN_API_ACTOR,
                knownApp ? "外部应用：" + access.token().appName() : "外部应用",
                null,
                success,
                summary,
                clientIp,
                request.getHeader(HttpHeaders.USER_AGENT),
                request.getRequestURI() + (query == null || query.length() > 200 ? "" : "?" + query),
                request.getMethod(),
                knownApp ? access.token().appCode() : null,
                details,
                targetIp,
                affectedFeature,
                errorReason
            )
        );
    }

    private static String formatOpenApiErrorReason(OpenApiError error) {
        // Avoid matching generic secret-prefix regex (api_<12+ chars>) in AuditPayloadSanitizer
        String code = error == OpenApiError.API_NOT_AUTHORIZED ? "OPENAPI_NOT_AUTHORIZED" : error.name();
        return code + ": " + error.message();
    }

    private static String formatErrorCodeReason(String errorCode, int status) {
        if (errorCode == null || errorCode.isBlank()) {
            return "HTTP_" + status;
        }
        for (OpenApiError known : OpenApiError.values()) {
            if (known.name().equalsIgnoreCase(errorCode.trim())) {
                return formatOpenApiErrorReason(known);
            }
        }
        return errorCode.trim();
    }
}
