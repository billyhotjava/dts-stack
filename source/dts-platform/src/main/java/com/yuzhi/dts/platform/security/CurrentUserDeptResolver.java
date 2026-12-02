package com.yuzhi.dts.platform.security;

import java.lang.reflect.Array;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Single centralized resolver for the current user's canonical department code across {@code dts-platform}
 * (V225-F5 / F10 S2).
 *
 * <p>Unifies:
 * <ul>
 *   <li>Claim / principal extraction ({@code dept_code} / {@code deptCode}) across JWT and opaque portal sessions.</li>
 *   <li>Forward-auth {@code X-DTS-Dept-Code} directory verification (fail-closed on unknown/disabled/ambiguous).</li>
 *   <li>Privileged vs non-privileged {@code X-Active-Dept} resolution (anti-spoofing).</li>
 *   <li>Downstream business write validation (HTTP 422 {@code DEPT_CODE_UNKNOWN} / HTTP 409 {@code DEPT_CODE_AMBIGUOUS_COLLISION}).</li>
 * </ul>
 */
@Component
public class CurrentUserDeptResolver {

    private static final Logger log = LoggerFactory.getLogger(CurrentUserDeptResolver.class);
    private static final Pattern DEPT_CODE_ALLOWLIST = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    private final SessionDepartmentValidator validator;

    public CurrentUserDeptResolver() {
        this(null);
    }

    @Autowired
    public CurrentUserDeptResolver(@Nullable SessionDepartmentValidator validator) {
        this.validator = validator;
    }

    /**
     * Static, pure claim extraction from any Spring Security {@link Authentication}.
     * Used by {@link SecurityUtils#getCurrentUserDept()} and resources without direct Spring injection.
     */
    public static Optional<String> extractFromAuthentication(@Nullable Authentication authentication) {
        if (authentication == null) {
            return Optional.empty();
        }
        try {
            if (authentication instanceof JwtAuthenticationToken token) {
                Jwt jwt = token.getToken();
                if (jwt != null) {
                    Optional<String> fromClaims = extractFromMap(jwt.getClaims());
                    if (fromClaims.isPresent()) {
                        return fromClaims;
                    }
                }
            }
            Object principal = authentication.getPrincipal();
            if (principal instanceof Jwt jwt) {
                Optional<String> fromClaims = extractFromMap(jwt.getClaims());
                if (fromClaims.isPresent()) {
                    return fromClaims;
                }
            }
            if (principal instanceof DefaultOidcUser oidcUser) {
                Optional<String> fromAttrs = extractFromMap(oidcUser.getAttributes());
                if (fromAttrs.isPresent()) {
                    return fromAttrs;
                }
            }
            if (principal instanceof OAuth2AuthenticatedPrincipal opaque) {
                Optional<String> fromAttrs = extractFromMap(opaque.getAttributes());
                if (fromAttrs.isPresent()) {
                    return fromAttrs;
                }
            }
        } catch (Exception ignored) {}
        return Optional.empty();
    }

    public static Optional<String> extractFromCurrentContext() {
        return extractFromAuthentication(SecurityContextHolder.getContext().getAuthentication());
    }

    /**
     * Resolves the current authenticated user's verified canonical department code.
     * Returns empty (fail-closed) when absent, unknown, disabled, or ambiguous.
     */
    public Optional<String> resolveCurrentUserDept() {
        return resolveDeptFromAuthentication(SecurityContextHolder.getContext().getAuthentication());
    }

    /**
     * Resolves and directory-verifies the department code for a given {@link Authentication}.
     * Used by {@link com.yuzhi.dts.platform.web.rest.ForwardAuthResource} before emitting {@code X-DTS-Dept-Code}.
     */
    public Optional<String> resolveDeptFromAuthentication(@Nullable Authentication authentication) {
        Optional<String> rawOpt = extractFromAuthentication(authentication);
        if (rawOpt.isEmpty()) {
            return Optional.empty();
        }
        String raw = rawOpt.orElseThrow();
        if (validator == null) {
            return Optional.of(raw);
        }
        SessionDepartmentValidator.CodeResolution resolution = validator.validateDepartmentCode(raw);
        if (resolution.isResolved() && StringUtils.hasText(resolution.canonicalCode())) {
            return Optional.of(resolution.canonicalCode());
        }
        if (resolution.status() == SessionDepartmentValidator.CodeResolutionStatus.DIRECTORY_UNAVAILABLE) {
            log.warn("DEPT_CODE_UNRESOLVED: directory unavailable for dept='{}', failing closed", raw);
            return Optional.empty();
        }
        log.warn("DEPT_CODE_UNRESOLVED: rejected dept='{}' status={} reason={}", raw, resolution.status(), resolution.message());
        return Optional.empty();
    }

    /**
     * Resolves the effective active department for a request carrying an optional {@code X-Active-Dept} header.
     *
     * <p>Non-institute-privileged users ALWAYS receive their own authoritative department (client headers ignored).
     * Institute-privileged users may override with a valid allowlisted/directory-verified department.
     */
    public String resolveEffectiveActiveDept(@Nullable String requestedActiveDept) {
        boolean privileged =
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES) ||
            SecurityUtils.isOpAdminAccount();
        String userDept = resolveCurrentUserDept().map(CurrentUserDeptResolver::allowlistedOrNull).orElse(null);
        if (!privileged) {
            return userDept;
        }
        String requested = allowlistedOrNull(requestedActiveDept);
        if (requested == null) {
            return userDept;
        }
        if (validator != null) {
            SessionDepartmentValidator.CodeResolution res = validator.validateDepartmentCode(requested);
            if (res.isResolved() && StringUtils.hasText(res.canonicalCode())) {
                return res.canonicalCode();
            }
            if (res.isConflict()) {
                log.warn("DEPT_CODE_AMBIGUOUS_COLLISION: privileged header '{}' rejected", requested);
                return null;
            }
            if (validator.isStrictCompleteMode()) {
                log.warn("DEPT_CODE_UNRESOLVED: strict mode rejected privileged header '{}' status={}", requested, res.status());
                return null;
            }
        }
        return requested;
    }

    /**
     * Validates a user-selected department code on downstream business write endpoints (R39 / F4-TC10).
     *
     * @throws ResponseStatusException 409 on {@code DEPT_CODE_AMBIGUOUS_COLLISION}, 422 on {@code DEPT_CODE_UNKNOWN}
     */
    public String requireValidWritableDept(String requestedDept) {
        String trimmed = allowlistedOrNull(requestedDept);
        if (trimmed == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "DEPT_CODE_UNKNOWN: 部门编码为空或格式非法");
        }
        if (validator == null) {
            return trimmed;
        }
        SessionDepartmentValidator.CodeResolution res = validator.validateDepartmentCode(trimmed);
        if (res.isResolved() && StringUtils.hasText(res.canonicalCode())) {
            return res.canonicalCode();
        }
        if (res.isConflict()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                SessionDepartmentValidator.ERR_AMBIGUOUS_COLLISION + ": " + res.message()
            );
        }
        throw new ResponseStatusException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            SessionDepartmentValidator.ERR_UNKNOWN + ": 部门编码无效或已停用 (" + trimmed + ")"
        );
    }

    public static String allowlistedOrNull(@Nullable String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        return DEPT_CODE_ALLOWLIST.matcher(trimmed).matches() ? trimmed : null;
    }

    private static Optional<String> extractFromMap(@Nullable Map<String, Object> claims) {
        if (claims == null || claims.isEmpty()) {
            return Optional.empty();
        }
        Optional<String> snake = stringifyClaim(claims.get("dept_code"));
        if (snake.isPresent()) {
            return snake;
        }
        return stringifyClaim(claims.get("deptCode"));
    }

    private static Optional<String> stringifyClaim(@Nullable Object raw) {
        Object flattened = flatten(raw);
        if (flattened == null) {
            return Optional.empty();
        }
        String text = String.valueOf(flattened).trim();
        return text.isEmpty() ? Optional.empty() : Optional.of(text);
    }

    private static Object flatten(@Nullable Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Collection<?> col) {
            return col.stream().filter(Objects::nonNull).findFirst().orElse(null);
        }
        if (raw.getClass().isArray()) {
            int len = Array.getLength(raw);
            for (int i = 0; i < len; i++) {
                Object elem = Array.get(raw, i);
                if (elem != null) {
                    return elem;
                }
            }
            return null;
        }
        if (raw instanceof Map<?, ?> map) {
            Object candidate = map.get("value");
            if (candidate == null) candidate = map.get("code");
            if (candidate == null) candidate = map.get("id");
            return flatten(candidate);
        }
        return raw;
    }
}
