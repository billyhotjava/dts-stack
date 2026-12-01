package com.yuzhi.dts.mdm.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.config.MdmProperties;
import com.yuzhi.dts.mdm.web.ApiEnvelope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * Pairwise service-token authenticator for {@code /api/internal/**}.
 *
 * <p>Validates {@code X-DTS-Service} and {@code X-DTS-Service-Token} using constant-time digest comparison
 * (aligned with Sprint110 ADR-4). {@code /management/**} remains public for container health probes.</p>
 */
public class ServiceTokenAuthFilter extends OncePerRequestFilter {

    public static final String SERVICE_HEADER = "X-DTS-Service";
    public static final String TOKEN_HEADER = "X-DTS-Service-Token";
    public static final String CALLER_SERVICE_ATTR = "dts.mdm.callerService";

    private static final Logger log = LoggerFactory.getLogger(ServiceTokenAuthFilter.class);

    private final MdmProperties properties;
    private final ObjectMapper objectMapper;

    public ServiceTokenAuthFilter(MdmProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return path == null || !(path.equals("/api/internal") || path.startsWith("/api/internal/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String declared = request.getHeader(SERVICE_HEADER);
        String canonical = properties.canonicalServiceName(declared);
        if (canonical == null) {
            deny(request, response, "service_unknown", "未识别的内部调用服务");
            return;
        }
        String supplied = request.getHeader(TOKEN_HEADER);
        String expected = properties.expectedToken(canonical);
        if (supplied == null || supplied.isBlank() || expected == null) {
            deny(request, response, "token_missing_or_unconfigured", "缺少或未配置内部服务令牌");
            return;
        }
        boolean matches = MessageDigest.isEqual(
            supplied.trim().getBytes(StandardCharsets.UTF_8),
            expected.getBytes(StandardCharsets.UTF_8)
        );
        if (!matches) {
            deny(request, response, "token_mismatch", "内部服务令牌校验失败");
            return;
        }
        request.setAttribute(CALLER_SERVICE_ATTR, canonical);
        chain.doFilter(request, response);
    }

    private void deny(HttpServletRequest request, HttpServletResponse response, String reason, String message) throws IOException {
        log.warn("mdm.internal.auth.denied path={} reason={}", request.getRequestURI(), reason);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), ApiEnvelope.error("UNAUTHORIZED", message));
    }
}
