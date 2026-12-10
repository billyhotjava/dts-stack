package com.yuzhi.dts.mdm.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.config.MdmApprovalProperties;
import com.yuzhi.dts.mdm.config.MdmProperties;
import com.yuzhi.dts.mdm.config.MdmSnapshotProperties;
import com.yuzhi.dts.mdm.config.MdmSnapshotProperties.Grant;
import com.yuzhi.dts.mdm.config.MdmSnapshotProperties.Subscription;
import com.yuzhi.dts.mdm.web.ApiEnvelope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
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
    public static final String BUSINESS_DOMAINS_PATH = "/api/internal/mdm/v2/business-domains";
    public static final String APPROVALS_PATH = "/api/internal/mdm/v2/approvals";
    public static final String SNAPSHOT_OBJECTS_PATH = "/api/internal/mdm/v2/objects";
    public static final String SNAPSHOT_SUBSCRIPTION_ATTR = "dts.mdm.snapshotSubscription";
    public static final String SNAPSHOT_FORBIDDEN_CODE = "MDM_SNAPSHOT_FORBIDDEN";
    public static final String SNAPSHOT_FORBIDDEN_MESSAGE = "订阅无权读取主数据快照";

    private static final Pattern SNAPSHOT_PATH = Pattern.compile(SNAPSHOT_OBJECTS_PATH + "/[^/]+/snapshot");
    private static final Pattern SUBSCRIPTION_ID = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Logger log = LoggerFactory.getLogger(ServiceTokenAuthFilter.class);

    private final MdmProperties properties;
    private final ObjectMapper objectMapper;
    private final MdmSnapshotProperties snapshots;

    public ServiceTokenAuthFilter(MdmProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, new MdmSnapshotProperties(Map.of()));
    }

    public ServiceTokenAuthFilter(MdmProperties properties, ObjectMapper objectMapper, MdmSnapshotProperties snapshots) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.snapshots = snapshots;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return path == null || !(path.equals("/api/internal") || path.startsWith("/api/internal/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        if (SNAPSHOT_PATH.matcher(path).matches()) {
            authenticateSnapshot(request, response, chain);
            return;
        }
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
        boolean permitted;
        if (path.startsWith("/api/internal/open-mdm/v1/")) {
            permitted = HttpMethod.GET.matches(request.getMethod());
        } else if (path.startsWith("/api/internal/mdm/v1/migration/")) {
            permitted = "dts-mdm-cli".equalsIgnoreCase(canonical);
        } else if (path.startsWith(BUSINESS_DOMAINS_PATH + "/")) {
            permitted = "dts-platform".equalsIgnoreCase(canonical);
        } else if (path.equals(APPROVALS_PATH) || path.startsWith(APPROVALS_PATH + "/")) {
            permitted = MdmApprovalProperties.GATEWAY_SERVICE.equalsIgnoreCase(canonical);
        } else {
            permitted = path.startsWith("/api/internal/mdm/v1/") && "dts-admin".equalsIgnoreCase(canonical);
        }
        if (!permitted) {
            log.warn("mdm.internal.auth.forbidden path={} caller={}", path, canonical);
            respond(response, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN", "内部服务无权访问此主数据接口");
            return;
        }
        request.setAttribute(CALLER_SERVICE_ATTR, canonical);
        chain.doFilter(request, response);
    }

    private void authenticateSnapshot(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        String id = request.getHeader(SERVICE_HEADER);
        String supplied = request.getHeader(TOKEN_HEADER);
        Subscription subscription = id != null && SUBSCRIPTION_ID.matcher(id).matches() ? snapshots.subscriptions().get(id) : null;
        String expected = subscription == null ? null : subscription.tokenSha256();
        if (supplied == null || supplied.isBlank() || expected == null || !SHA256_HEX.matcher(expected).matches()) {
            deny(request, response, "snapshot_credentials_invalid", "订阅凭据无效");
            return;
        }
        byte[] suppliedHash = sha256(supplied.trim());
        if (!MessageDigest.isEqual(suppliedHash, HexFormat.of().parseHex(expected))) {
            deny(request, response, "snapshot_credentials_invalid", "订阅凭据无效");
            return;
        }
        Grant grant = subscription.grant(id);
        if (!HttpMethod.GET.matches(request.getMethod()) || grant == null || hasCredentialConflict(id, expected, suppliedHash)) {
            respond(response, HttpServletResponse.SC_FORBIDDEN, SNAPSHOT_FORBIDDEN_CODE, SNAPSHOT_FORBIDDEN_MESSAGE);
            return;
        }
        request.setAttribute(SNAPSHOT_SUBSCRIPTION_ATTR, grant);
        chain.doFilter(request, response);
    }

    private boolean hasCredentialConflict(String id, String configuredHash, byte[] suppliedHash) {
        return properties.canonicalServiceName(id) != null
            || properties.getServiceTokens().values().stream()
                .anyMatch(token -> token != null && !token.isBlank() && MessageDigest.isEqual(suppliedHash, sha256(token.trim())))
            || snapshots.subscriptions().entrySet().stream()
                .anyMatch(entry -> !id.equals(entry.getKey()) && configuredHash.equalsIgnoreCase(entry.getValue().tokenSha256()));
    }

    private static byte[] sha256(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException cause) {
            throw new IllegalStateException("SHA-256 is unavailable", cause);
        }
    }

    private void deny(HttpServletRequest request, HttpServletResponse response, String reason, String message) throws IOException {
        log.warn("mdm.internal.auth.denied path={} reason={}", request.getRequestURI(), reason);
        respond(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED", message);
    }

    private void respond(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), ApiEnvelope.error(code, message));
    }
}
