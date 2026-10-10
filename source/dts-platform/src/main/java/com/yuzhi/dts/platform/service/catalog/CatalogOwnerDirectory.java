package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.UserSummary;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Validates catalog business responsibility against the existing authoritative directory. */
@Service
public class CatalogOwnerDirectory {
    private final AdminDirectoryGateway directory;

    public CatalogOwnerDirectory(AdminDirectoryGateway directory) {
        this.directory = directory;
    }

    public record Assignment(String owner, String department) {}

    public Assignment assignment(String ownerKey, String departmentKey) {
        String owner = text(ownerKey);
        String department = text(departmentKey);
        if (owner == null && department == null) return new Assignment(null, null);
        if (owner != null && owner.toLowerCase(java.util.Locale.ROOT).startsWith("service:")) {
            throw invalid("请选择真实人员作为业务负责人");
        }
        try {
            List<OrgNode> organizations = organizations();
            String proposed = department == null ? null : resolveDepartment(organizations, department);
            if (owner == null) return new Assignment(null, proposed);
            UserSummary user = directory.resolveUserByPrincipalKey(owner)
                .orElseThrow(() -> invalid("人员不存在或无法确认，请重新选择业务负责人"));
            if (user.username().toLowerCase(java.util.Locale.ROOT).startsWith("service:")) throw invalid("请选择真实人员作为业务负责人");
            String actual = resolveDepartment(organizations, user.deptCode());
            if (proposed != null && !proposed.equals(actual)) throw invalid("业务负责人不属于所选部门");
            return new Assignment(user.username(), actual);
        } catch (AdminGatewayException ex) {
            throw unavailable();
        }
    }

    /** Background registration may leave an unknown creator unassigned, never use its service actor. */
    public Optional<Assignment> creator(String principalKey) {
        String key = text(principalKey);
        if (key == null || key.toLowerCase(java.util.Locale.ROOT).startsWith("service:")) return Optional.empty();
        try {
            Optional<UserSummary> user = directory.resolveUserByPrincipalKey(key);
            if (user.isEmpty()) return Optional.empty();
            UserSummary resolved = user.orElseThrow();
            if (resolved.username().toLowerCase(java.util.Locale.ROOT).startsWith("service:")) return Optional.empty();
            if (!StringUtils.hasText(resolved.deptCode())) return Optional.empty();
            return Optional.of(new Assignment(resolved.username(), resolveDepartment(organizations(), resolved.deptCode())));
        } catch (AdminGatewayException ex) {
            throw unavailable();
        }
    }

    public String department(String value) {
        return resolveDepartment(organizations(), value);
    }

    @SuppressWarnings("unchecked")
    private List<OrgNode> organizations() {
        var request = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        String cacheKey = CatalogOwnerDirectory.class.getName() + ".organizations";
        if (request != null && request.getAttribute(cacheKey, 0) instanceof List<?> cached) return (List<OrgNode>) cached;
        List<OrgNode> tree = directory.fetchOrgTree();
        if (tree == null || tree.isEmpty()) throw unavailable();
        List<OrgNode> result = new ArrayList<>();
        flatten(tree, result);
        if (request != null) request.setAttribute(cacheKey, List.copyOf(result), 0);
        return result;
    }

    private void flatten(List<OrgNode> tree, List<OrgNode> result) {
        if (tree == null) return;
        for (OrgNode node : tree) {
            if (node == null) continue;
            result.add(node);
            flatten(node.getChildren(), result);
        }
    }

    private String resolveDepartment(List<OrgNode> organizations, String value) {
        String key = text(value);
        if (key == null) throw invalid("人员尚未关联有效部门，请先完善人员信息");
        List<OrgNode> matches = organizations.stream().filter(node ->
            key.equals(text(node.getDeptCode())) || key.equals(text(node.getName())) ||
                (node.getId() != null && key.equals(node.getId().toString()))
        ).toList();
        long identities = matches.stream().map(node -> node.getId() == null ? node.getDeptCode() : node.getId().toString()).distinct().count();
        if (identities != 1) throw invalid("部门不存在或无法唯一确认，请重新选择归属部门");
        OrgNode node = matches.getFirst();
        String code = text(node.getDeptCode());
        // Chinese legacy names are aliases, not stable responsibility codes.
        if (code != null && code.chars().allMatch(c -> c > 32 && c < 127)) return code;
        if (node.getId() != null) return node.getId().toString();
        throw invalid("部门缺少有效编码，请先完善组织信息");
    }

    private static String text(String value) { return StringUtils.hasText(value) ? value.trim() : null; }
    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "人员及部门目录暂不可用，请稍后重试");
    }
}
