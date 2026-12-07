package com.yuzhi.dts.admin.service.openmdm;

import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.security.TriadAccountRegistry;
import com.yuzhi.dts.admin.service.dept.DepartmentAuthorityResolver;
import com.yuzhi.dts.admin.service.dept.DepartmentCodePolicy;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only projection of the current organization and personnel records owned by dts-admin. */
@Service
@Transactional(readOnly = true)
public class MasterDataDirectoryService {

    private static final Sort BY_ID = Sort.by("id");
    private final OrganizationRepository organizations;
    private final AdminKeycloakUserRepository users;
    private final TriadAccountRegistry triadAccounts;

    public MasterDataDirectoryService(OrganizationRepository organizations, AdminKeycloakUserRepository users, TriadAccountRegistry triadAccounts) {
        this.organizations = organizations;
        this.users = users;
        this.triadAccounts = triadAccounts;
    }

    public List<Organization> organizations(boolean referenceOnly) {
        List<OrganizationNode> nodes = organizations.findAll(BY_ID);
        if (referenceOnly) {
            // The exact reference lookup matches stored department codes without trimming them.
            var stableCodes = nodes.stream().filter(node -> node.getDeptCode() != null
                && node.getDeptCode().length() <= DepartmentCodePolicy.MAX_LENGTH
                && node.getDeptCode().equals(DepartmentCodePolicy.normalize(node.getDeptCode()))).toList();
            var assignable = unambiguousEnabled(stableCodes, OrganizationNode::getDeptCode, DepartmentCodePolicy::isAssignableDepartment);
            nodes = stableCodes.stream().filter(node -> assignable.containsKey(DepartmentCodePolicy.canonicalKey(node.getDeptCode()))).toList();
        }
        return nodes.stream().map(node -> new Organization(
            node.getId().toString(),
            node.getParent() == null ? null : node.getParent().getId().toString(),
            DepartmentCodePolicy.normalize(node.getDeptCode()),
            node.getName(),
            DepartmentCodePolicy.isEnabledOrgStatus(node.getStatus())
        )).toList();
    }

    public PeoplePage people(String keyword, Long orgId, int page, int size, boolean referenceOnly) {
        var directory = new OrganizationIndex(organizations.findAll());
        List<String> departmentKeys = orgId == null ? List.of() : directory.keysFor(orgId);
        if (orgId != null && departmentKeys.isEmpty()) {
            return new PeoplePage(List.of(), 0);
        }
        var matches = users.findAll(personnelMatching(keyword, departmentKeys, referenceOnly), PageRequest.of(page, size, BY_ID));
        return new PeoplePage(matches.stream().map(user -> person(user, directory, referenceOnly)).toList(), matches.getTotalElements());
    }

    public ResolvedReferences resolveReferences(List<String> departmentCodes, List<String> personCodes) {
        Set<String> normalizedDepartments = keys(departmentCodes);
        Set<String> normalizedPeople = keys(personCodes);
        var departments = normalizedDepartments.isEmpty() ? List.<OrganizationNode>of() : organizations.findByDeptCodeLowerIn(normalizedDepartments);
        var people = normalizedPeople.isEmpty() ? List.<AdminKeycloakUser>of() : users.findAll((root, query, builder) ->
            personReferenceKey(root, builder).in(normalizedPeople));
        Set<String> protectedNames = triadAccounts.protectedUsernames();
        return new ResolvedReferences(
            unambiguousEnabled(departments, OrganizationNode::getDeptCode, DepartmentCodePolicy::isAssignableDepartment),
            unambiguousEnabled(people, AdminKeycloakUser::getPersonCode, person -> {
                String username = DepartmentCodePolicy.canonicalKey(person.getUsername());
                return person.getMdmEnabled() != 0 && username != null && !protectedNames.contains(username);
            })
        );
    }

    private static Set<String> keys(List<String> codes) {
        return codes.stream().map(DepartmentCodePolicy::canonicalKey).filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
    }

    private static <T> Map<String, String> unambiguousEnabled(List<T> rows, Function<T, String> code, java.util.function.Predicate<T> enabled) {
        Map<String, List<T>> byCode = rows.stream()
            .filter(row -> DepartmentCodePolicy.canonicalKey(code.apply(row)) != null)
            .collect(Collectors.groupingBy(row -> DepartmentCodePolicy.canonicalKey(code.apply(row))));
        return byCode.entrySet().stream()
            .filter(entry -> entry.getValue().size() == 1 && enabled.test(entry.getValue().getFirst()))
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> DepartmentCodePolicy.normalize(code.apply(entry.getValue().getFirst()))));
    }

    private Specification<AdminKeycloakUser> personnelMatching(String keyword, List<String> departmentKeys, boolean referenceOnly) {
        String query = keyword.trim().toLowerCase(Locale.ROOT);
        var protectedUsernames = triadAccounts.protectedUsernames();
        return (root, criteria, builder) -> {
            var username = builder.trim(root.<String>get("username"));
            var code = builder.trim(root.<String>get("personCode"));
            List<Predicate> filters = new ArrayList<>();
            filters.add(builder.notEqual(username, ""));
            if (!protectedUsernames.isEmpty()) {
                filters.add(builder.not(builder.lower(username).in(protectedUsernames)));
            }
            if (referenceOnly) {
                filters.add(builder.notEqual(code, ""));
                filters.add(builder.notEqual(root.get("mdmEnabled"), 0));
                // Any duplicate makes the code ambiguous, including rows outside the current search.
                var duplicates = criteria.subquery(Long.class);
                var other = duplicates.from(AdminKeycloakUser.class);
                duplicates.select(other.get("id")).where(
                    builder.notEqual(other.get("id"), root.get("id")),
                    builder.equal(personReferenceKey(other, builder), personReferenceKey(root, builder)));
                filters.add(builder.not(builder.exists(duplicates)));
            }
            if (!query.isEmpty()) {
                var displayCode = referenceOnly ? code : builder.coalesce(builder.nullif(code, ""), username);
                filters.add(builder.or(
                    builder.gt(builder.locate(builder.lower(displayCode), query), 0),
                    builder.gt(builder.locate(builder.lower(root.<String>get("fullName")), query), 0)
                ));
            }
            if (!departmentKeys.isEmpty()) {
                filters.add(builder.lower(builder.trim(root.<String>get("deptCode"))).in(departmentKeys));
            }
            return builder.and(filters.toArray(Predicate[]::new));
        };
    }

    private static Expression<String> personReferenceKey(Root<AdminKeycloakUser> root, CriteriaBuilder builder) {
        return builder.lower(builder.trim(root.<String>get("personCode")));
    }

    private static Person person(AdminKeycloakUser user, OrganizationIndex directory, boolean referenceOnly) {
        String code = DepartmentCodePolicy.normalize(user.getPersonCode());
        if (code == null && !referenceOnly) code = user.getUsername().trim();
        OrganizationNode department = directory.resolve(user.getDeptCode());
        return new Person(
            user.getId().toString(),
            code,
            user.getFullName(),
            department == null ? null : DepartmentCodePolicy.normalize(department.getDeptCode()),
            department == null ? null : department.getName(),
            user.getMdmEnabled() != 0
        );
    }

    private static final class OrganizationIndex {
        private final Map<Long, OrganizationNode> byId = new HashMap<>();
        private final Map<String, List<OrganizationNode>> byCode = new HashMap<>();

        OrganizationIndex(List<OrganizationNode> nodes) {
            for (var node : nodes) {
                byId.put(node.getId(), node);
                String key = DepartmentCodePolicy.canonicalKey(node.getDeptCode());
                if (key != null) {
                    byCode.computeIfAbsent(key, ignored -> new ArrayList<>()).add(node);
                }
            }
        }

        OrganizationNode resolve(String code) {
            // Historical directory reads accept unambiguous legacy IDs, including for inactive organizations.
            var result = DepartmentAuthorityResolver.resolveWithIndex(code, byCode, byId, false, false);
            return result.isResolved() ? result.organization() : null;
        }

        List<String> keysFor(Long id) {
            OrganizationNode node = byId.get(id);
            if (node == null) {
                return List.of();
            }
            var candidates = new LinkedHashSet<String>();
            candidates.add(DepartmentCodePolicy.canonicalKey(node.getDeptCode()));
            for (String legacyId = id.toString(); DepartmentCodePolicy.isNumericId(legacyId); legacyId = "0" + legacyId) {
                candidates.add(legacyId);
            }
            return candidates.stream()
                .filter(Objects::nonNull)
                .filter(key -> resolve(key) == node)
                .toList();
        }
    }

    public record Organization(String id, String parentId, String code, String name, boolean enabled) {}

    public record Person(String id, String personCode, String name, String deptCode, String organizationName, boolean enabled) {}

    public record PeoplePage(List<Person> items, long total) {}

    public record ResolvedReferences(Map<String, String> departmentCodes, Map<String, String> personCodes) {}
}
