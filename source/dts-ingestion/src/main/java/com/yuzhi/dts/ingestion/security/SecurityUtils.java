package com.yuzhi.dts.ingestion.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public final class SecurityUtils {

    public static final String DEPT_HEADER = "X-DTS-Dept";
    public static final String ACTIVE_DEPT_HEADER = "X-Active-Dept";
    public static final String REQUEST_DEPT_ATTRIBUTE = "dts.ingestion.currentUserDept";

    private static final Set<String> GLOBAL_VISIBILITY_ROLES = Set.of(
        AuthoritiesConstants.ADMIN,
        AuthoritiesConstants.OP_ADMIN,
        AuthoritiesConstants.INST_DATA_OWNER,
        AuthoritiesConstants.INST_LEADER
    );

    private SecurityUtils() {}

    public static Optional<String> getCurrentUserLogin() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return Optional.empty();
        }
        Object principal = authentication.getPrincipal();
        if (principal instanceof String value) {
            return Optional.of(value);
        }
        return Optional.ofNullable(authentication.getName());
    }

    public static Optional<String> getCurrentUserDepartment() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getDetails() instanceof ForwardedUserContextDetails details) {
            if (StringUtils.hasText(details.department())) {
                return Optional.of(details.department().trim());
            }
        }
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest request = attrs.getRequest();
            if (request != null) {
                Object attr = request.getAttribute(REQUEST_DEPT_ATTRIBUTE);
                if (attr instanceof String deptAttr && StringUtils.hasText(deptAttr)) {
                    return Optional.of(deptAttr.trim());
                }
                for (String header : List.of(DEPT_HEADER, ACTIVE_DEPT_HEADER)) {
                    String value = request.getHeader(header);
                    if (StringUtils.hasText(value)) {
                        String trimmed = value.trim();
                        if (trimmed.length() <= 100 && trimmed.chars().noneMatch(Character::isISOControl)) {
                            return Optional.of(trimmed);
                        }
                    }
                }
            }
        }
        return Optional.empty();
    }

    public static boolean hasGlobalDataVisibility() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        boolean hasGlobalRole = authentication.getAuthorities() != null
            && authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(GLOBAL_VISIBILITY_ROLES::contains);
        if (hasGlobalRole) {
            return true;
        }
        Object principal = authentication.getPrincipal();
        if (principal instanceof String text && text.startsWith("service:")) {
            return authentication.getAuthorities() != null
                && authentication.getAuthorities().stream()
                    .map(GrantedAuthority::getAuthority)
                    .anyMatch(a -> AuthoritiesConstants.SERVICE_DTS_PLATFORM.equals(a)
                        || AuthoritiesConstants.SERVICE_DTS_AIRFLOW.equals(a));
        }
        return false;
    }

    public record ForwardedUserContextDetails(Object webDetails, String department) {}
}
