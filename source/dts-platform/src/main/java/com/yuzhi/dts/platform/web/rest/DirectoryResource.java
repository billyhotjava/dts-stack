package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.security.SessionDepartmentValidator;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.UserSummary;
import java.util.List;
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

    private final AdminDirectoryGateway adminDirectoryGateway;
    private final SessionDepartmentValidator sessionDepartmentValidator;

    public DirectoryResource(AdminDirectoryGateway adminDirectoryGateway) {
        this(adminDirectoryGateway, null);
    }

    @Autowired
    public DirectoryResource(
        AdminDirectoryGateway adminDirectoryGateway,
        @Nullable SessionDepartmentValidator sessionDepartmentValidator
    ) {
        this.adminDirectoryGateway = adminDirectoryGateway;
        this.sessionDepartmentValidator = sessionDepartmentValidator;
    }

    @GetMapping("/orgs")
    public ApiResponse<List<OrgNode>> orgs(@RequestParam(name = "availableOnly", defaultValue = "true") boolean availableOnly) {
        List<OrgNode> tree = adminDirectoryGateway.fetchOrgTree(availableOnly);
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
