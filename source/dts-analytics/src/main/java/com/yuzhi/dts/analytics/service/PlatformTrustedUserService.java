package com.yuzhi.dts.analytics.service;

import com.yuzhi.dts.analytics.config.PlatformAuthProperties;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@Transactional
public class PlatformTrustedUserService {

    private static final Logger LOG = LoggerFactory.getLogger(PlatformTrustedUserService.class);

    private final PlatformAuthProperties properties;
    private final AnalyticsUserRepository userRepository;
    private final GroupService groupService;
    private final PasswordEncoder passwordEncoder;
    private final HttpClient httpClient;

    public PlatformTrustedUserService(
            PlatformAuthProperties properties,
            AnalyticsUserRepository userRepository,
            GroupService groupService,
            PasswordEncoder passwordEncoder) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.groupService = groupService;
        this.passwordEncoder = passwordEncoder;
        this.httpClient = HttpClient.newBuilder().build();
    }

    /**
     * 仅刷新已有 analytics 用户的 platform_username 和 superuser 字段，不创建新用户。
     * 适用于 session 路径：用户已经通过 session cookie 认证，但 platform_username 尚未写入（存量用户）。
     * 比 resolveOrProvision 更安全，因为它不会改变当前 session 对应的用户身份。
     */
    public AnalyticsUser refreshKnownUserAttributes(HttpServletRequest request, AnalyticsUser user) {
        if (!properties.enabled() || user == null) {
            return user;
        }
        Optional<PlatformIdentity> identity = resolveIdentity(request);
        if (identity.isEmpty()) {
            return user;
        }
        String username = identity.get().username();
        String displayName = cleanDisplayName(identity.get().displayName());
        boolean superuser = identity.get().superuser();
        boolean dirty = false;
        if (username != null && !username.isBlank() && !username.equals(user.getPlatformUsername())) {
            user.setPlatformUsername(username.trim());
            dirty = true;
        }
        if (StringUtils.hasText(displayName)
                && !displayName.equalsIgnoreCase(username)
                && !displayName.equals(user.getFirstName())) {
            user.setFirstName(displayName);
            if (StringUtils.hasText(user.getLastName())) {
                user.setLastName("");
            }
            dirty = true;
        } else if (StringUtils.hasText(user.getFirstName())) {
            String cleanedExisting = cleanDisplayName(user.getFirstName());
            if (!cleanedExisting.equals(user.getFirstName())) {
                user.setFirstName(cleanedExisting);
                dirty = true;
            }
        }
        if (user.isSuperuser() != superuser) {
            user.setSuperuser(superuser);
            dirty = true;
        }
        if (dirty) {
            user = userRepository.save(user);
        }
        return user;
    }

    public Optional<AnalyticsUser> resolveOrProvision(HttpServletRequest request) {
        if (!properties.enabled()) {
            return Optional.empty();
        }

        Optional<PlatformIdentity> identity = resolveIdentity(request);
        if (identity.isEmpty()) {
            return Optional.empty();
        }

        String username = identity.get().username();
        String displayName = identity.get().displayName();
        String platformUserId = identity.get().platformUserId();
        String email = deriveEmail(platformUserId, username);
        boolean superuser = identity.get().superuser();

        AnalyticsUser user = userRepository.findByEmailIgnoreCase(email).orElse(null);
        if (user != null) {
            boolean dirty = false;
            if (!displayName.equals(user.getFirstName())) {
                user.setFirstName(displayName);
                dirty = true;
            }
            if (user.isSuperuser() != superuser) {
                user.setSuperuser(superuser);
                dirty = true;
            }
            if (!user.isActive()) {
                user.setActive(true);
                dirty = true;
            }
            if (!username.equals(user.getPlatformUsername())) {
                user.setPlatformUsername(username);
                dirty = true;
            }
            if (dirty) {
                user = userRepository.save(user);
            }
            groupService.ensureUserInDefaultGroups(user);
            return Optional.of(user);
        }

        AnalyticsUser created = new AnalyticsUser();
        created.setEmail(email);
        created.setFirstName(displayName);
        created.setLastName("");
        created.setSuperuser(superuser);
        created.setPlatformUsername(username);
        created.setActive(true);
        created.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));

        try {
            created = userRepository.save(created);
        } catch (DataIntegrityViolationException ex) {
            // Concurrent provisioning; refetch by stable key.
            AnalyticsUser existing = userRepository.findByEmailIgnoreCase(email).orElse(null);
            if (existing != null) {
                groupService.ensureUserInDefaultGroups(existing);
                return Optional.of(existing);
            }
            throw ex;
        }

        groupService.ensureUserInDefaultGroups(created);
        return Optional.of(created);
    }

    private Optional<PlatformIdentity> resolveIdentity(HttpServletRequest request) {
        Optional<PlatformIdentity> fromHeaders = resolveIdentityFromForwardedHeaders(request);
        if (fromHeaders.isPresent()) {
            return fromHeaders;
        }
        String authorization = request == null ? null : request.getHeader("Authorization");
        if (!Boolean.TRUE.equals(properties.allowBearerFallback())) {
            if (StringUtils.hasText(authorization)) {
                LOG.warn("Rejecting analytics auth request without trusted X-DTS headers; bearer fallback is disabled");
            }
            return Optional.empty();
        }
        if (!StringUtils.hasText(authorization)) {
            return Optional.empty();
        }
        if (!authorization.toLowerCase(Locale.ROOT).startsWith("bearer ")) {
            return Optional.empty();
        }
        LOG.warn("Resolving analytics identity via deprecated bearer fallback; please route requests through platform forward-auth");
        return resolveIdentityViaPlatformForwardAuth(authorization, request.getHeader("Cookie"));
    }

    private Optional<PlatformIdentity> resolveIdentityFromForwardedHeaders(HttpServletRequest request) {
        String username = request == null ? "" : header(request, "X-DTS-User");
        if (!StringUtils.hasText(username)) {
            return Optional.empty();
        }

        if (properties.requireForwardedHeaders()) {
            // Basic hardening: only trust identity headers when request comes via reverse-proxy.
            //
            // NOTE: Spring's ForwardedHeaderFilter may consume/remove X-Forwarded-* from the wrapped request,
            // so prefer servlet-level signals (scheme/isSecure) in addition to raw headers.
            if (!looksForwarded(request)) {
                LOG.warn("Rejecting analytics auth request with X-DTS headers but missing forwarded proxy markers");
                return Optional.empty();
            }
        }

        String displayName = decodeDisplayName(header(request, "X-DTS-Display-Name"));
        if (!StringUtils.hasText(displayName)) {
            displayName = username;
        }
        String platformUserId = header(request, "X-DTS-User-Id");
        boolean superuser = isSuperuser(header(request, "X-DTS-Roles"));
        return Optional.of(new PlatformIdentity(username, displayName, platformUserId, superuser));
    }

    private static boolean looksForwarded(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        if (request.isSecure() || "https".equalsIgnoreCase(request.getScheme())) {
            return true;
        }
        // Best-effort fallback for environments where forwarded headers are not consumed.
        return StringUtils.hasText(header(request, "X-Forwarded-Host"))
                || StringUtils.hasText(header(request, "X-Forwarded-Proto"))
                || StringUtils.hasText(header(request, "X-Forwarded-Prefix"))
                || StringUtils.hasText(header(request, "Forwarded"));
    }

    private Optional<PlatformIdentity> resolveIdentityViaPlatformForwardAuth(String authorization, String cookie) {
        URI uri;
        try {
            uri = URI.create(properties.forwardAuthUrl());
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .GET()
                .header("Authorization", authorization.trim());
        if (cookie != null && !cookie.isBlank()) {
            builder.header("Cookie", cookie);
        }
        if (properties.forwardAuthTimeoutMs() > 0) {
            builder.timeout(java.time.Duration.ofMillis(properties.forwardAuthTimeoutMs()));
        }

        HttpResponse<Void> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.discarding());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (IOException ex) {
            return Optional.empty();
        }

        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return Optional.empty();
        }

        String username = response.headers().firstValue("X-DTS-User").orElse("");
        if (!StringUtils.hasText(username)) {
            return Optional.empty();
        }

        String displayName = decodeDisplayName(response.headers().firstValue("X-DTS-Display-Name").orElse(""));
        if (!StringUtils.hasText(displayName)) {
            displayName = username;
        }
        String platformUserId = response.headers().firstValue("X-DTS-User-Id").orElse("");
        String roles = response.headers().firstValue("X-DTS-Roles").orElse("");
        boolean superuser = isSuperuser(roles);
        return Optional.of(new PlatformIdentity(username, displayName, platformUserId, superuser));
    }

    // New platform responses use an ASCII-safe encoded word; older responses remain valid.
    private static String decodeDisplayName(String value) {
        return cleanDisplayName(value);
    }

    /**
     * Decodes RFC 2047 {@code =?UTF-8?B?...?=} headers, URL-encoded UTF-8, and repairs
     * historical ISO-8859-1 mojibake of UTF-8 Chinese display names.
     */
    public static String cleanDisplayName(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.startsWith("=?UTF-8?B?") && trimmed.endsWith("?=")) {
            try {
                return new String(
                        Base64.getDecoder().decode(trimmed.substring(10, trimmed.length() - 2)),
                        StandardCharsets.UTF_8).trim();
            } catch (IllegalArgumentException ex) {
                return ""; // Malformed display metadata must not break authenticated requests.
            }
        }
        if (trimmed.contains("%") && trimmed.matches("(?i).*%[0-9a-f]{2}.*")) {
            try {
                String urlDecoded = java.net.URLDecoder.decode(trimmed, StandardCharsets.UTF_8).trim();
                if (!urlDecoded.isEmpty()) {
                    trimmed = urlDecoded;
                }
            } catch (IllegalArgumentException ignored) {
                // keep original
            }
        }
        if (looksLikeIso88591Utf8Mojibake(trimmed)) {
            try {
                java.nio.charset.CharsetDecoder decoder = StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
                String repaired = decoder.decode(
                        java.nio.ByteBuffer.wrap(trimmed.getBytes(StandardCharsets.ISO_8859_1))).toString().trim();
                if (!repaired.isEmpty() && containsCjk(repaired)) {
                    return repaired;
                }
            } catch (java.nio.charset.CharacterCodingException ignored) {
                // Not valid UTF-8 bytes; keep original
            }
        }
        return trimmed;
    }

    private static boolean looksLikeIso88591Utf8Mojibake(String text) {
        boolean hasLatin1High = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c > '\u00FF') {
                return false;
            }
            if (c >= '\u0080') {
                hasLatin1High = true;
            }
        }
        return hasLatin1High;
    }

    private static boolean containsCjk(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u4E00' && c <= '\u9FFF') {
                return true;
            }
        }
        return false;
    }

    private boolean isSuperuser(String rolesHeader) {
        if (!StringUtils.hasText(rolesHeader)) {
            return false;
        }
        List<String> roles = Arrays.stream(rolesHeader.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .toList();
        if (roles.isEmpty()) {
            return false;
        }
        for (String role : roles) {
            String normalized = role.trim();
            if (!normalized.isEmpty() && properties.superuserRoles().contains(normalized)) {
                return true;
            }
            if (normalized.toUpperCase(Locale.ROOT).contains("OP_ADMIN")) {
                return true;
            }
        }
        return false;
    }

    private String deriveEmail(String platformUserId, String username) {
        String base = StringUtils.hasText(platformUserId) ? platformUserId.trim() : username.trim();
        if (base.contains("@")) {
            return base.toLowerCase(Locale.ROOT);
        }
        return (base + "@" + properties.emailDomain()).toLowerCase(Locale.ROOT);
    }

    private static String header(HttpServletRequest request, String name) {
        String v = request.getHeader(name);
        return v == null ? "" : v.trim();
    }

    private record PlatformIdentity(String username, String displayName, String platformUserId, boolean superuser) {}
}
