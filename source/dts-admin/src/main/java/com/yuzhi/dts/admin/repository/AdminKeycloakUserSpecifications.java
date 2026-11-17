package com.yuzhi.dts.admin.repository;

import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.AdminRoleMember;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.jpa.domain.Specification;

/**
 * 用户快照列表的组合过滤条件。
 *
 * <p>固定 JPQL 方法按「关键词 × 院级状态」已有 4 个组合，再叠加账号状态、姓名、部门、人员密级、角色会成倍膨胀；
 * 这里用 Criteria 按需拼接，未给出的条件不参与查询，也不涉及 null 参数绑定。
 */
public final class AdminKeycloakUserSpecifications {

    private static final char LIKE_ESCAPE = '\\';

    private AdminKeycloakUserSpecifications() {}

    /**
     * @param keyword          用户名关键词（包含匹配，忽略大小写）；空则不过滤
     * @param mdmEnabled       院级状态 0/1；{@code null} 不过滤
     * @param enabled          账号状态；{@code null} 不过滤
     * @param excludedUsernames 需隐藏的用户名（小写）
     */
    public static Specification<AdminKeycloakUser> snapshotFilter(
        String keyword,
        Integer mdmEnabled,
        Boolean enabled,
        Collection<String> excludedUsernames
    ) {
        return snapshotFilter(keyword, mdmEnabled, enabled, null, null, null, null, null, excludedUsernames);
    }

    public static Specification<AdminKeycloakUser> snapshotFilter(
        String keyword,
        Integer mdmEnabled,
        Boolean enabled,
        String fullName,
        String department,
        Collection<String> matchingDeptCodes,
        String personSecurityLevel,
        Collection<String> roleFilterKeys,
        Collection<String> excludedUsernames
    ) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            Expression<String> username = cb.lower(root.get("username"));
            predicates.add(cb.isNotNull(root.get("username")));
            if (excludedUsernames != null && !excludedUsernames.isEmpty()) {
                predicates.add(cb.not(username.in(excludedUsernames)));
            }
            if (StringUtils.isNotBlank(keyword)) {
                String pattern = "%" + escapeLike(keyword.trim().toLowerCase(Locale.ROOT)) + "%";
                // 页面按原始人员编码展示，检索也要能命中它。
                Expression<String> personCode = cb.lower(cb.coalesce(root.get("personCode"), ""));
                predicates.add(cb.or(cb.like(username, pattern, LIKE_ESCAPE), cb.like(personCode, pattern, LIKE_ESCAPE)));
            }
            if (StringUtils.isNotBlank(fullName)) {
                String pattern = "%" + escapeLike(fullName.trim().toLowerCase(Locale.ROOT)) + "%";
                Expression<String> fullNameExpr = cb.lower(cb.coalesce(root.get("fullName"), ""));
                predicates.add(cb.like(fullNameExpr, pattern, LIKE_ESCAPE));
            }
            if (StringUtils.isNotBlank(department) || (matchingDeptCodes != null && !matchingDeptCodes.isEmpty())) {
                List<Predicate> deptPredicates = new ArrayList<>();
                Expression<String> deptCodeExpr = cb.lower(cb.coalesce(root.get("deptCode"), ""));
                Expression<String> deptNameExpr = cb.lower(cb.coalesce(root.get("deptName"), ""));
                Expression<String> groupPathsExpr = cb.lower(cb.coalesce(root.get("groupPaths").as(String.class), ""));
                if (matchingDeptCodes != null && !matchingDeptCodes.isEmpty()) {
                    Set<String> lowerCodes = new LinkedHashSet<>();
                    for (String code : matchingDeptCodes) {
                        if (StringUtils.isNotBlank(code)) {
                            lowerCodes.add(code.trim().toLowerCase(Locale.ROOT));
                        }
                    }
                    if (!lowerCodes.isEmpty()) {
                        deptPredicates.add(deptCodeExpr.in(lowerCodes));
                    }
                }
                if (StringUtils.isNotBlank(department)) {
                    String rawDept = department.trim().toLowerCase(Locale.ROOT);
                    String leafDept = rawDept.contains("/")
                        ? rawDept.substring(rawDept.lastIndexOf('/') + 1).trim()
                        : rawDept;
                    String rawPattern = "%" + escapeLike(rawDept) + "%";
                    deptPredicates.add(cb.equal(deptCodeExpr, rawDept));
                    deptPredicates.add(cb.like(deptNameExpr, rawPattern, LIKE_ESCAPE));
                    deptPredicates.add(cb.like(groupPathsExpr, rawPattern, LIKE_ESCAPE));
                    if (StringUtils.isNotBlank(leafDept) && !leafDept.equals(rawDept)) {
                        String leafPattern = "%" + escapeLike(leafDept) + "%";
                        deptPredicates.add(cb.equal(deptCodeExpr, leafDept));
                        deptPredicates.add(cb.like(deptNameExpr, leafPattern, LIKE_ESCAPE));
                        deptPredicates.add(cb.like(groupPathsExpr, leafPattern, LIKE_ESCAPE));
                    }
                }
                if (!deptPredicates.isEmpty()) {
                    predicates.add(cb.or(deptPredicates.toArray(new Predicate[0])));
                }
            }
            if (StringUtils.isNotBlank(personSecurityLevel)) {
                Set<String> levelTokens = expandPersonnelLevelTokens(personSecurityLevel);
                if (!levelTokens.isEmpty()) {
                    Expression<String> secLevelExpr = cb.lower(cb.coalesce(root.get("personSecurityLevel"), ""));
                    predicates.add(secLevelExpr.in(levelTokens));
                }
            }
            if (roleFilterKeys != null && !roleFilterKeys.isEmpty()) {
                Set<String> lowerRoles = new LinkedHashSet<>();
                for (String key : roleFilterKeys) {
                    if (StringUtils.isNotBlank(key)) {
                        lowerRoles.add(key.trim().toLowerCase(Locale.ROOT));
                    }
                }
                if (!lowerRoles.isEmpty()) {
                    List<Predicate> rolePredicates = new ArrayList<>();
                    if (query != null) {
                        Subquery<Integer> roleSubquery = query.subquery(Integer.class);
                        Root<AdminRoleMember> rm = roleSubquery.from(AdminRoleMember.class);
                        roleSubquery
                            .select(cb.literal(1))
                            .where(
                                cb.equal(cb.lower(rm.get("username")), username),
                                cb.lower(rm.get("role")).in(lowerRoles)
                            );
                        rolePredicates.add(cb.exists(roleSubquery));
                    }
                    Expression<String> realmRolesText = cb.lower(cb.coalesce(root.get("realmRoles").as(String.class), ""));
                    for (String roleKey : lowerRoles) {
                        String quotedPattern = "%\"" + escapeLike(roleKey) + "\"%";
                        rolePredicates.add(cb.like(realmRolesText, quotedPattern, LIKE_ESCAPE));
                    }
                    predicates.add(cb.or(rolePredicates.toArray(new Predicate[0])));
                }
            }
            if (mdmEnabled != null) {
                predicates.add(cb.equal(root.get("mdmEnabled"), mdmEnabled));
            }
            if (enabled != null) {
                predicates.add(cb.equal(root.get("enabled"), enabled));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    static Set<String> expandPersonnelLevelTokens(String raw) {
        String trimmed = StringUtils.trimToEmpty(raw).toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || "all".equals(trimmed)) {
            return Set.of();
        }
        return switch (trimmed) {
            case "0", "general", "non_secret", "none_secret", "一般" -> Set.of("0", "general", "non_secret", "none_secret", "一般");
            case "1", "important", "重要" -> Set.of("1", "important", "重要");
            case "2", "core", "核心" -> Set.of("2", "core", "核心");
            default -> Set.of(trimmed);
        };
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
