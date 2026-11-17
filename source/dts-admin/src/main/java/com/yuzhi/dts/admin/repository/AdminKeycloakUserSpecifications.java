package com.yuzhi.dts.admin.repository;

import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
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
 *
 * <p>部门与角色不在本类里展开 jsonb 列：快照的 {@code group_paths} / {@code realm_roles} 是 JSON，
 * 由服务层先解析成部门编码/名称集合与角色成员用户名集合，再以普通列精确匹配，避免依赖数据库专属 JSON 函数。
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
        return snapshotFilter(keyword, mdmEnabled, enabled, null, null, null, null, null, null, excludedUsernames);
    }

    public static Specification<AdminKeycloakUser> snapshotFilter(
        String keyword,
        Integer mdmEnabled,
        Boolean enabled,
        String fullName,
        String department,
        Collection<String> matchingDeptCodes,
        Collection<String> matchingDeptNames,
        String personSecurityLevel,
        Collection<String> roleMatchedUsernames,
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
            if (StringUtils.isNotBlank(department) || nonEmpty(matchingDeptCodes) || nonEmpty(matchingDeptNames)) {
                Expression<String> deptCodeExpr = cb.lower(cb.coalesce(root.get("deptCode"), ""));
                Expression<String> deptNameExpr = cb.lower(cb.coalesce(root.get("deptName"), ""));
                List<Predicate> deptPredicates = new ArrayList<>();
                Set<String> lowerCodes = lowercase(matchingDeptCodes);
                if (!lowerCodes.isEmpty()) {
                    deptPredicates.add(deptCodeExpr.in(lowerCodes));
                }
                Set<String> lowerNames = lowercase(matchingDeptNames);
                if (!lowerNames.isEmpty()) {
                    deptPredicates.add(deptNameExpr.in(lowerNames));
                }
                if (StringUtils.isNotBlank(department)) {
                    // 下拉框值可能是部门编码，也可能是部门名称；两种都按精确值兜底匹配。
                    String selected = department.trim().toLowerCase(Locale.ROOT);
                    deptPredicates.add(cb.equal(deptCodeExpr, selected));
                    deptPredicates.add(cb.equal(deptNameExpr, selected));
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
            if (roleMatchedUsernames != null) {
                Set<String> lowerUsernames = lowercase(roleMatchedUsernames);
                // 已指定角色但没有匹配到任何账号时，必须返回空集，不能退化为「不过滤」。
                predicates.add(lowerUsernames.isEmpty() ? cb.disjunction() : username.in(lowerUsernames));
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

    private static boolean nonEmpty(Collection<String> values) {
        return values != null && !values.isEmpty();
    }

    private static Set<String> lowercase(Collection<String> values) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (values == null) {
            return result;
        }
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                result.add(value.trim().toLowerCase(Locale.ROOT));
            }
        }
        return result;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
