package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.security.SessionDepartmentValidator;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.UserSummary;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Directory APIs exposed to the platform frontend.
 * Provides organization tree endpoint used by dataset editor, IAM pages, etc.
 */
@RestController
@RequestMapping("/api/directory")
public class DirectoryResource {

    private static final Duration ORG_TREE_CACHE_TTL = Duration.ofSeconds(60);
    private final SessionDepartmentValidator sessionDepartmentValidator;

    private final AdminDirectoryGateway adminDirectoryGateway;
    private final Clock clock;
    private final Map<Boolean, CachedOrgTree> orgTreeCache = new ConcurrentHashMap<>();

    public DirectoryResource(AdminDirectoryGateway adminDirectoryGateway) {
        this(adminDirectoryGateway, null, Clock.systemUTC());
    }

    @Autowired
    public DirectoryResource(
        AdminDirectoryGateway adminDirectoryGateway,
        @Nullable SessionDepartmentValidator sessionDepartmentValidator
    ) {
        this(adminDirectoryGateway, sessionDepartmentValidator, Clock.systemUTC());
    }

    DirectoryResource(AdminDirectoryGateway adminDirectoryGateway, Clock clock) {
        this(adminDirectoryGateway, null, clock);
    }

    private DirectoryResource(
        AdminDirectoryGateway adminDirectoryGateway,
        @Nullable SessionDepartmentValidator sessionDepartmentValidator,
        Clock clock
    ) {
        this.adminDirectoryGateway = adminDirectoryGateway;
        this.sessionDepartmentValidator = sessionDepartmentValidator;
        this.clock = clock;
    }

    @GetMapping("/orgs")
    public ApiResponse<List<OrgNode>> orgs(@RequestParam(name = "availableOnly", defaultValue = "true") boolean availableOnly) {
        long now = clock.millis();
        CachedOrgTree cached = orgTreeCache.get(availableOnly);
        if (cached != null && now < cached.expiresAtMillis()) {
            return ApiResponses.ok(cached.tree());
        }
        List<OrgNode> tree = adminDirectoryGateway.fetchOrgTree(availableOnly);
        if (tree != null && !tree.isEmpty()) {
            orgTreeCache.put(availableOnly, new CachedOrgTree(tree, now + ORG_TREE_CACHE_TTL.toMillis()));
        }
        return ApiResponses.ok(tree);
    }

    @GetMapping("/orgs/validate")
    public ApiResponse<SessionDepartmentValidator.CodeResolution> validateOrgCode(
        @RequestParam(name = "deptCode") String deptCode
    ) {
        SessionDepartmentValidator validator = sessionDepartmentValidator != null
            ? sessionDepartmentValidator
            : new SessionDepartmentValidator(adminDirectoryGateway);
        return ApiResponses.ok(validator.validateDepartmentCode(deptCode, false));
    }

    private record CachedOrgTree(List<OrgNode> tree, long expiresAtMillis) {}

    @GetMapping("/users")
    public ApiResponse<List<UserSummary>> users(@RequestParam(name = "keyword", required = false) String keyword,
        @RequestParam(name = "availableOnly", defaultValue = "true") boolean availableOnly) {
        List<UserSummary> list = adminDirectoryGateway.searchUsers(keyword, availableOnly);
        return ApiResponses.ok(list);
    }

    @GetMapping("/users/resolve")
    public ApiResponse<UserSummary> resolveUser(@RequestParam(name = "principalKey") String principalKey) {
        try {
            return ApiResponses.ok(adminDirectoryGateway.resolveUserByPrincipalKey(principalKey)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "人员不存在或无法确认")));
        } catch (com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException ex) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "人员目录暂不可用，请稍后重试");
        }
    }

    @GetMapping("/roles")
    public ApiResponse<List<AdminDirectoryGateway.RoleSummary>> roles() {
        List<AdminDirectoryGateway.RoleSummary> roles = adminDirectoryGateway.listRoles();
        return ApiResponses.ok(roles);
    }
}
