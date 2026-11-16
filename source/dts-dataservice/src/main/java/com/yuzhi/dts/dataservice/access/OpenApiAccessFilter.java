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
 * F3/T02: checks every {@code /openapi/mdm/**} call except ping, in this order:
 * token (401) → client IP allowlist (403) → API grant (403) → optional per-app rate cap (429).
 * Every call to a published path is counted and audited, success or not.
 */
public class OpenApiAccessFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(OpenApiAccessFilter.class);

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
        String apiCode = ApiCodes.forPath(path);
        if (apiCode == null) {
            JsonResponses.write(response, objectMapper, OpenApiError.NOT_FOUND);
            return;
        }
        if (!"GET".equals(request.getMethod())) {
            response.setHeader(HttpHeaders.ALLOW, "GET");
            JsonResponses.write(response, objectMapper, OpenApiError.METHOD_NOT_ALLOWED);
            return;
        }

        long started = System.nanoTime();
        String clientIp = IpAddressUtils.resolveClientIp(request::getHeader, request.getRemoteAddr());
        AppAccess access = null;
        OpenApiError denied = null;
        try {
            String token = TokenCodec.fromAuthorizationHeader(request.getHeader(HttpHeaders.AUTHORIZATION));
            access = token == null ? null : accessCache.resolve(TokenCodec.sha256Hex(token)).orElse(null);
            denied = decide(access, clientIp, apiCode);
        } catch (DataAccessException ex) {
            log.error("event=open_api_access_lookup_failed cause={}", ex.getClass().getSimpleName());
            JsonResponses.write(response, objectMapper, OpenApiError.SERVICE_UNAVAILABLE);
            return;
        }

        if (denied != null) {
            JsonResponses.write(response, objectMapper, denied);
        } else {
            chain.doFilter(request, response);
        }

        int status = response.getStatus();
        boolean success = status >= 200 && status < 300;
        if (access != null && denied != OpenApiError.TOKEN_INVALID) {
            callCounter.record(access.appId(), apiCode, !success);
        }
        audit(request, access, denied, apiCode, clientIp, status, success, started);
    }

    private OpenApiError decide(AppAccess access, String clientIp, String apiCode) {
        if (access == null || !access.usableAt(clock.instant())) {
            return OpenApiError.TOKEN_INVALID;
        }
        if (!access.allowsIp(clientIp)) {
            return OpenApiError.IP_NOT_ALLOWED;
        }
        if (!access.grants().contains(apiCode)) {
            return OpenApiError.API_NOT_AUTHORIZED;
        }
        if (!rateLimiter.tryAcquire(access.appId(), access.token().qpsLimit())) {
            return OpenApiError.RATE_LIMITED;
        }
        return null;
    }

    private void audit(
        HttpServletRequest request,
        AppAccess access,
        OpenApiError denied,
        String apiCode,
        String clientIp,
        int status,
        boolean success,
        long started
    ) {
        boolean knownApp = access != null && denied != OpenApiError.TOKEN_INVALID;
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("apiCode", apiCode);
        details.put("httpStatus", status);
        details.put("durationMs", (System.nanoTime() - started) / 1_000_000L);
        if (denied != null) {
            details.put("errorCode", denied.name());
        } else if (!success) {
            details.put("errorCode", status == 503 ? OpenApiError.SERVICE_UNAVAILABLE.name() : "HTTP_" + status);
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
        auditWriter.record(
            new AuditEvent(
                AuditActions.OPEN_MDM_QUERY,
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
                details
            )
        );
    }
}
