package com.yuzhi.dts.admin.web.rest.platform;

import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.domain.PersonProfile;
import com.yuzhi.dts.admin.domain.enumeration.PersonLifecycleStatus;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.AdminRoleAssignmentRepository;
import com.yuzhi.dts.admin.repository.AdminRoleMemberRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.repository.PersonProfileRepository;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.service.dept.DepartmentAuthorityResolver;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * DB-only user authorization snapshot for dts-platform screen scope verification.
 *
 * <p>Never invokes Keycloak or external MDM APIs on the screen read path.
 */
@RestController
@RequestMapping("/api/platform/directory")
@Transactional(readOnly = true)
public class ScreenAuthDirectoryResource {

    private static final Set<String> RESERVED_ROLE_KEYWORDS = Set.of("offline_access", "uma_authorization");

    private final AdminInboundServiceAuthenticator authenticator;
    private final AdminKeycloakUserRepository userRepository;
    private final PersonProfileRepository profileRepository;
    private final OrganizationRepository organizationRepository;
    private final AdminRoleMemberRepository roleMemberRepository;
    private final AdminRoleAssignmentRepository roleAssignmentRepository;
    private final DepartmentAuthorityResolver departmentAuthorityResolver;

    public ScreenAuthDirectoryResource(
        AdminInboundServiceAuthenticator authenticator,
        AdminKeycloakUserRepository userRepository,
        PersonProfileRepository profileRepository,
        OrganizationRepository organizationRepository,
        AdminRoleMemberRepository roleMemberRepository,
        AdminRoleAssignmentRepository roleAssignmentRepository
    ) {
        this(
            authenticator,
            userRepository,
            profileRepository,
            organizationRepository,
            roleMemberRepository,
            roleAssignmentRepository,
            new DepartmentAuthorityResolver(organizationRepository)
        );
    }

    @Autowired
    public ScreenAuthDirectoryResource(
        AdminInboundServiceAuthenticator authenticator,
        AdminKeycloakUserRepository userRepository,
        PersonProfileRepository profileRepository,
        OrganizationRepository organizationRepository,
        AdminRoleMemberRepository roleMemberRepository,
        AdminRoleAssignmentRepository roleAssignmentRepository,
        DepartmentAuthorityResolver departmentAuthorityResolver
    ) {
        this.authenticator = authenticator;
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.organizationRepository = organizationRepository;
        this.roleMemberRepository = roleMemberRepository;
        this.roleAssignmentRepository = roleAssignmentRepository;
        this.departmentAuthorityResolver =
            departmentAuthorityResolver != null ? departmentAuthorityResolver : new DepartmentAuthorityResolver(organizationRepository);
    }

    @GetMapping("/users/auth-snapshot")
    public ApiResponse<UserAuthSnapshot> authSnapshot(
        @RequestParam("username") String username,
        HttpServletRequest request
    ) {
        requirePlatformService(request);
        if (!StringUtils.hasText(username) || username.trim().length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "username is required");
        }
        String key = username.trim();
        AdminKeycloakUser user = userRepository
            .findByUsernameIgnoreCase(key)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "user snapshot not found"));

        PersonProfile profile = resolveProfile(user);
        String accountDept = firstNonBlank(user.getDeptCode());
        String rawDept = firstNonBlank(accountDept, profile == null ? null : profile.getDeptCode());
        DepartmentAuthorityResolver.ResolutionResult deptRes = departmentAuthorityResolver.resolve(rawDept, false);
        OrganizationNode matchedOrgNode = deptRes.isResolved() ? deptRes.organization() : null;
        OrganizationNode activeOrgNode = matchedOrgNode != null && activeDepartment(matchedOrgNode)
            ? matchedOrgNode
            : null;

        String resolvedDeptCode;
        if (deptRes.isConflict()) {
            // P1 fail-closed: ambiguous collision or duplicate dept code MUST NOT map to another org.
            resolvedDeptCode = null;
        } else if (activeOrgNode != null) {
            resolvedDeptCode = canonicalOrgCode(activeOrgNode);
        } else if (matchedOrgNode != null) {
            resolvedDeptCode = null;
        } else {
            resolvedDeptCode = rawDept;
        }
        String resolvedDeptName = firstNonBlank(
            activeOrgNode == null ? null : activeOrgNode.getName(),
            !deptRes.isConflict() && matchedOrgNode == null && accountDept == null && profile != null ? profile.getDeptName() : null,
            !deptRes.isConflict() && matchedOrgNode != null ? null : (deptRes.isConflict() ? null : user.getDeptName())
        );

        Set<String> mergedRoles = collectRoles(user);
        boolean active = user.isEnabled()
            && user.getMdmEnabled() != 0
            && "ACTIVE".equalsIgnoreCase(firstNonBlank(user.getAccessState(), "ACTIVE"))
            && (profile == null || profile.getLifecycleStatus() == null || profile.getLifecycleStatus() == PersonLifecycleStatus.ACTIVE);

        String displayName = firstNonBlank(
            profile == null ? null : profile.getFullName(),
            user.getFullName(),
            user.getUsername()
        );

        return ApiResponse.ok(
            new UserAuthSnapshot(
                user.getKeycloakId(),
                user.getUsername(),
                displayName,
                resolvedDeptCode,
                resolvedDeptName,
                List.copyOf(mergedRoles),
                active,
                user.isEnabled(),
                user.getAccessState(),
                user.getSyncState(),
                user.getPersonSecurityLevel(),
                legacyDeptCode(activeOrgNode, resolvedDeptCode),
                accountDept
            )
        );
    }

    private String legacyDeptCode(OrganizationNode activeOrgNode, String canonicalDeptCode) {
        if (activeOrgNode == null) {
            return null;
        }
        String nodeId = activeOrgNode.getId().toString();
        // A different organization may use this numeric ID as its department code.
        if (nodeId.equals(canonicalDeptCode) || organizationRepository.findFirstByDeptCodeIgnoreCase(nodeId).isPresent()) {
            return null;
        }
        return nodeId;
    }

    private PersonProfile resolveProfile(AdminKeycloakUser user) {
        Set<String> identifiers = Stream.of(user.getKeycloakId(), user.getUsername(), user.getPersonCode())
            .filter(StringUtils::hasText)
            .map(String::trim)
            .map(v -> v.toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
        if (identifiers.isEmpty()) {
            return null;
        }
        List<PersonProfile> matches = profileRepository.findByAnyIdentifierLowerIn(identifiers)
            .stream()
            .filter(Objects::nonNull)
            .distinct()
            .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private OrganizationNode findOrganizationNode(String rawDept) {
        if (!StringUtils.hasText(rawDept)) {
            return null;
        }
        String code = rawDept.trim();
        Optional<OrganizationNode> byCode = organizationRepository.findFirstByDeptCodeIgnoreCase(code);
        if (byCode.isPresent()) {
            return byCode.orElseThrow();
        }
        try {
            long numericId = Long.parseLong(code);
            return organizationRepository.findById(numericId).orElse(null);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private boolean activeDepartment(OrganizationNode node) {
        return node != null
            && node.getId() != null
            && !node.isRoot()
            && availableDepartmentStatus(node.getStatus());
    }

    private static boolean availableDepartmentStatus(String status) {
        if (DirectoryCandidateProjection.availableDepartmentStatus(status)) {
            return true;
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        return "ACTIVE".equals(normalized) || "ENABLED".equals(normalized) || "TRUE".equals(normalized);
    }

    private static String canonicalOrgCode(OrganizationNode node) {
        return StringUtils.hasText(node.getDeptCode()) ? node.getDeptCode().trim() : String.valueOf(node.getId());
    }

    private Set<String> collectRoles(AdminKeycloakUser user) {
        Set<String> roles = new LinkedHashSet<>();
        if (user.getRealmRoles() != null) {
            user.getRealmRoles().forEach(role -> addNormalizedRole(roles, role));
        }
        if (StringUtils.hasText(user.getUsername())) {
            roleMemberRepository.findByUsernameIgnoreCase(user.getUsername())
                .forEach(member -> addNormalizedRole(roles, member.getRole()));
            roleAssignmentRepository.findByUsernameIgnoreCase(user.getUsername())
                .forEach(assignment -> addNormalizedRole(roles, assignment.getRole()));
        }
        if (StringUtils.hasText(user.getKeycloakId())) {
            roleMemberRepository.findByKeycloakId(user.getKeycloakId())
                .forEach(member -> addNormalizedRole(roles, member.getRole()));
            roleAssignmentRepository.findByKeycloakId(user.getKeycloakId())
                .forEach(assignment -> addNormalizedRole(roles, assignment.getRole()));
        }
        return roles;
    }

    private static void addNormalizedRole(Set<String> target, String rawRole) {
        if (!StringUtils.hasText(rawRole)) {
            return;
        }
        String trimmed = rawRole.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        String stripped = lower.startsWith("role_") ? lower.substring(5) : lower;
        if (RESERVED_ROLE_KEYWORDS.contains(lower)
            || RESERVED_ROLE_KEYWORDS.contains(stripped)
            || lower.startsWith("default-roles-")
            || stripped.startsWith("default_roles-")) {
            return;
        }
        String normalized = trimmed.replace('-', '_').replace(' ', '_').toUpperCase(Locale.ROOT);
        target.add(normalized.startsWith("ROLE_") ? normalized : "ROLE_" + normalized);
    }

    private void requirePlatformService(HttpServletRequest request) {
        if (!authenticator.authenticate(request, "dts-platform").accepted()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "dts-platform service required");
        }
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    public record UserAuthSnapshot(
        String id,
        String username,
        String displayName,
        String deptCode,
        String deptName,
        List<String> roles,
        boolean active,
        boolean enabled,
        String accessState,
        String syncState,
        String personnelLevel,
        String legacyDeptCode,
        /** 账号自身的已审批部门（未经组织解析），平台据此判断登录态部门是否真的变了。 */
        String accountDeptCode
    ) {}
}
