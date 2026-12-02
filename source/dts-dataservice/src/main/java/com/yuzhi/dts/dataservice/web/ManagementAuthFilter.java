package com.yuzhi.dts.dataservice.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.net.IpAddressUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * ADR-10: management API ({@code /api/**} inside the container, {@code /dataservice/api/**} outside)
 * trusts the identity headers injected by Traefik {@code platform-forward-auth}. The Traefik route
 * clears client-supplied X-DTS-* headers first, and this container publishes no host port.
 *
 * <p>Permission: institute-level administrators, the same set as the platform's
 * {@code AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES} (ADMIN, OP_ADMIN, INST_DATA_OWNER, INST_LEADER), so the
 * feature is not tied to the built-in opadmin account. The permission matrix is still coarse read/write/export (D4).</p>
 */
public class ManagementAuthFilter extends OncePerRequestFilter {

    static final String USER_HEADER = "X-DTS-User";
    static final String DISPLAY_NAME_HEADER = "X-DTS-Display-Name";
    static final String ROLES_HEADER = "X-DTS-Roles";
    /** Role codes without the ROLE_ prefix; keep in line with platform INSTITUTE_PRIVILEGED_ROLES. */
    static final Set<String> MANAGER_ROLES = Set.of("ADMIN", "OP_ADMIN", "OPADMIN", "INST_DATA_OWNER", "INST_LEADER");

    private final ObjectMapper objectMapper;

    public ManagementAuthFilter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return path == null || !(path.equals("/api") || path.startsWith("/api/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String username = identity(request.getHeader(USER_HEADER));
        if (username == null) {
            JsonResponses.write(response, objectMapper, 401, ApiEnvelope.error("UNAUTHENTICATED", "未登录或登录已过期"));
            return;
        }
        List<String> roles = roles(request.getHeader(ROLES_HEADER));
        if (roles.stream().noneMatch(ManagementAuthFilter::isManagerRole)) {
            JsonResponses.write(response, objectMapper, 403, ApiEnvelope.error("FORBIDDEN", "需要所级管理员权限"));
            return;
        }
        String displayName = decodeDisplayName(request.getHeader(DISPLAY_NAME_HEADER));
        Operator operator = new Operator(
            username,
            displayName == null ? username : displayName,
            roles,
            IpAddressUtils.resolveClientIp(request::getHeader, request.getRemoteAddr()),
            request.getHeader(HttpHeaders.USER_AGENT),
            request.getLocalAddr(),
            request.getRequestURI(),
            request.getMethod()
        );
        request.setAttribute(Operator.REQUEST_ATTRIBUTE, operator);
        chain.doFilter(request, response);
    }

    static String identity(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.length() > 128 || value.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        return value;
    }

    static List<String> roles(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isEmpty() && s.length() <= 64).distinct().limit(64).toList();
    }

    /** platform-forward-auth sends the display name as RFC 2047 {@code =?UTF-8?B?...?=}. */
    static String decodeDisplayName(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (value.startsWith("=?UTF-8?B?") && value.endsWith("?=")) {
            try {
                value = new String(Base64.getDecoder().decode(value.substring(10, value.length() - 2)), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
        return identity(value);
    }

    static boolean isManagerRole(String role) {
        String code = role.trim().toUpperCase(Locale.ROOT);
        return MANAGER_ROLES.contains(code.startsWith("ROLE_") ? code.substring("ROLE_".length()) : code);
    }
}
