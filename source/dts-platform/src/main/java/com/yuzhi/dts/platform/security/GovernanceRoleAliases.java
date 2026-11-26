package com.yuzhi.dts.platform.security;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Keycloak 角色别名到平台标准角色的对应关系，与登录时 {@code KeycloakAuthResource.mapRoles} 一致。
 *
 * <p>登录态同时保存标准角色和原始角色名；admin 目录快照只有原始角色名。比对或按角色放行前，
 * 用这里补上标准角色，否则别名账号（如 DEPARTMENT_LEADER）会被误判为降权。
 */
public final class GovernanceRoleAliases {

    private static final Map<String, String> CANONICAL = buildCanonical();

    private GovernanceRoleAliases() {}

    /** 返回别名对应的标准角色（ROLE_ 前缀）；不是已知别名时返回 null。 */
    public static String canonical(String role) {
        if (role == null || role.isBlank()) {
            return null;
        }
        String up = role.trim().toUpperCase(Locale.ROOT);
        return CANONICAL.get(up.startsWith("ROLE_") ? up.substring(5) : up);
    }

    /** 保留原有角色，并为别名补上标准角色。入参需已规整为 ROLE_ 前缀大写。 */
    public static List<String> withCanonicalRoles(List<String> roles) {
        Set<String> result = new LinkedHashSet<>(roles);
        for (String role : roles) {
            String canonical = canonical(role);
            if (canonical != null) {
                result.add(canonical);
            }
        }
        return List.copyOf(result);
    }

    static Set<String> knownAliases() {
        return CANONICAL.keySet();
    }

    private static Map<String, String> buildCanonical() {
        Map<String, String> map = new java.util.HashMap<>();
        put(map, AuthoritiesConstants.OP_ADMIN, "OP_ADMIN", "OPADMIN");
        put(map, AuthoritiesConstants.ADMIN, "ADMIN");
        put(
            map,
            AuthoritiesConstants.INST_DATA_OWNER,
            "CATALOG_ADMIN", "CATALOGADMIN",
            "GOV_ADMIN", "GOVERNANCE_ADMIN", "GOVADMIN",
            "IAM_ADMIN", "IAMADMIN",
            "INST_DATA_DEV", "INST_EDITOR", "INSTITUTE_EDITOR", "INSTITUTION_EDITOR",
            "INST_DATA_OWNER", "INST_OWNER", "INSTITUTE_OWNER", "INSTITUTION_OWNER"
        );
        put(map, AuthoritiesConstants.INST_LEADER, "INST_LEADER", "INSTITUTE_LEADER", "INSTITUTION_LEADER");
        put(
            map,
            AuthoritiesConstants.DEPT_DATA_OWNER,
            "DEPT_DATA_DEV", "DEPT_EDITOR", "DEPARTMENT_EDITOR",
            "DEPT_DATA_OWNER", "DEPT_OWNER", "DEPARTMENT_OWNER"
        );
        put(map, AuthoritiesConstants.DEPT_LEADER, "DEPT_LEADER", "DEPARTMENT_LEADER");
        put(
            map,
            AuthoritiesConstants.EMPLOYEE,
            "DEPT_DATA_VIEWER", "DEPT_VIEWER", "DEPARTMENT_VIEWER",
            "INST_DATA_VIEWER", "INST_VIEWER", "INSTITUTE_VIEWER", "INSTITUTION_VIEWER",
            "EMPLOYEE", "USER_EMPLOYEE"
        );
        return Map.copyOf(map);
    }

    private static void put(Map<String, String> map, String canonical, String... aliases) {
        for (String alias : aliases) {
            map.put(alias, canonical);
        }
    }
}
