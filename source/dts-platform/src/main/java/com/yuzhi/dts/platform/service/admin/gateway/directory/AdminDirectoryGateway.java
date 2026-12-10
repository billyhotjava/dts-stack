package com.yuzhi.dts.platform.service.admin.gateway.directory;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayEnvelope;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayRequestOptions;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTarget;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTransport;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class AdminDirectoryGateway {

    private static final Logger LOG = LoggerFactory.getLogger(AdminDirectoryGateway.class);

    public static final String DEPT_UNIFICATION_MODE_COMPAT = "COMPAT";
    public static final String DEPT_UNIFICATION_MODE_COMPLETE = "COMPLETE";
    private static final Duration UNIFICATION_MODE_CACHE_TTL = Duration.ofSeconds(10);

    private static final ParameterizedTypeReference<AdminGatewayEnvelope<List<OrgNode>>> ORG_TREE_ENVELOPE =
        new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<AdminGatewayEnvelope<Object>> UNIFICATION_MODE_ENVELOPE =
        new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<AdminGatewayEnvelope<List<PlatformUser>>> PLATFORM_USER_LIST =
        new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<AdminGatewayEnvelope<PlatformUser>> PLATFORM_USER =
        new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<AdminGatewayEnvelope<List<PlatformRole>>> PLATFORM_ROLE_LIST =
        new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<List<KeycloakUser>> KEYCLOAK_USER_LIST = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<AdminGatewayEnvelope<List<KeycloakUser>>> KEYCLOAK_USER_ENVELOPE =
        new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<List<KeycloakRole>> KEYCLOAK_ROLE_LIST = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<AdminGatewayEnvelope<List<KeycloakRole>>> KEYCLOAK_ROLE_ENVELOPE =
        new ParameterizedTypeReference<>() {};

    private record UnificationModeCache(String mode, Instant expiresAt) {}

    private final AdminGatewayTransport transport;
    private final PlatformOutboundAdminProperties properties;
    private final AtomicReference<UnificationModeCache> unificationModeCache = new AtomicReference<>();
    private volatile String deptUnificationModeOverride;

    public AdminDirectoryGateway(AdminGatewayTransport transport, PlatformOutboundAdminProperties properties) {
        this.transport = transport;
        this.properties = properties;
    }

    /**
     * Lightweight State-Pull read of dts-admin's department code unification mode
     * ({@code GET /api/platform/directory/unification-mode}) with short local TTL cache (10s)
     * and graceful degradation to {@code COMPAT} when unreachable.
     */
    public String fetchDeptUnificationMode() {
        String override = deptUnificationModeOverride;
        if (StringUtils.hasText(override)) {
            return normalizeUnificationMode(override);
        }
        if (!properties.isEnabled()) {
            return DEPT_UNIFICATION_MODE_COMPAT;
        }
        Instant now = Instant.now();
        UnificationModeCache cached = unificationModeCache.get();
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return cached.mode();
        }
        try {
            Object data = transport.exchangeEnvelopeData(
                AdminGatewayTarget.API,
                HttpMethod.GET,
                "/platform/directory/unification-mode",
                null,
                UNIFICATION_MODE_ENVELOPE,
                AdminGatewayRequestOptions.defaults()
            );
            String mode = extractUnificationMode(data);
            unificationModeCache.set(new UnificationModeCache(mode, now.plus(UNIFICATION_MODE_CACHE_TTL)));
            return mode;
        } catch (RuntimeException ex) {
            LOG.debug("Failed to pull dept unification-mode from dts-admin, degrading to COMPAT: {}", ex.getMessage());
            unificationModeCache.set(new UnificationModeCache(DEPT_UNIFICATION_MODE_COMPAT, now.plus(UNIFICATION_MODE_CACHE_TTL)));
            return DEPT_UNIFICATION_MODE_COMPAT;
        }
    }

    public void setDeptUnificationModeOverride(String mode) {
        this.deptUnificationModeOverride = StringUtils.hasText(mode) ? normalizeUnificationMode(mode) : null;
        this.unificationModeCache.set(null);
    }

    public void evictDeptUnificationModeCache() {
        this.unificationModeCache.set(null);
    }

    private static String extractUnificationMode(Object data) {
        if (data instanceof String s) {
            return normalizeUnificationMode(s);
        }
        if (data instanceof Map<?, ?> map) {
            Object v = map.get("unificationMode");
            if (v == null) v = map.get("mode");
            if (v == null) v = map.get("status");
            if (v != null) {
                return normalizeUnificationMode(String.valueOf(v));
            }
        }
        return DEPT_UNIFICATION_MODE_COMPAT;
    }

    private static String normalizeUnificationMode(String raw) {
        if (!StringUtils.hasText(raw)) {
            return DEPT_UNIFICATION_MODE_COMPAT;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (DEPT_UNIFICATION_MODE_COMPLETE.equals(upper)) {
            return DEPT_UNIFICATION_MODE_COMPLETE;
        }
        if ("MIGRATING".equals(upper)) {
            return "MIGRATING";
        }
        return DEPT_UNIFICATION_MODE_COMPAT;
    }

    public record ModelingUser(String id, String username, String displayName, String deptCode, String deptName,
        List<String> roles, Boolean enabled, String personnelLevel) {}
    public record ModelingDepartment(String code, String name) {}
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
        String accountDeptCode
    ) {}

    public Optional<UserAuthSnapshot> fetchUserAuthSnapshot(String username) {
        if (!properties.isEnabled() || !StringUtils.hasText(username)) {
            return Optional.empty();
        }
        String path = UriComponentsBuilder.fromPath("/platform/directory/users/auth-snapshot")
            .queryParam("username", username.trim())
            .build()
            .encode()
            .toUriString();
        try {
            UserAuthSnapshot snapshot = transport.currentDirectory(
                path,
                new ParameterizedTypeReference<AdminGatewayEnvelope<UserAuthSnapshot>>() {}
            );
            return Optional.ofNullable(snapshot);
        } catch (AdminGatewayException ex) {
            if (Integer.valueOf(404).equals(ex.getUpstreamStatus())) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    public ModelingUser currentModelingUser(String id) {
        if (!properties.isEnabled()) throw new IllegalStateException("Directory is disabled");
        return transport.currentDirectory(UriComponentsBuilder.fromPath("/platform/directory/users/resolve").queryParam("purpose", "modeling").queryParam("principalKey", id).build().encode().toUriString(),
            new ParameterizedTypeReference<AdminGatewayEnvelope<ModelingUser>>() {});
    }

    public List<ModelingUser> modelingCandidates(String keyword, String departmentCode) {
        if (!properties.isEnabled()) throw new IllegalStateException("Directory is disabled");
        String path = UriComponentsBuilder.fromPath("/platform/directory/users").queryParam("purpose", "modeling")
            .queryParam("keyword", keyword == null ? "" : keyword).queryParam("departmentCode", departmentCode).build().encode().toUriString();
        return transport.currentDirectory(path,
            new ParameterizedTypeReference<AdminGatewayEnvelope<List<ModelingUser>>>() {});
    }

    public List<ModelingDepartment> modelingDepartments() {
        if (!properties.isEnabled()) throw new IllegalStateException("Directory is disabled");
        return transport.currentDirectory("/platform/directory/departments?purpose=modeling",
            new ParameterizedTypeReference<AdminGatewayEnvelope<List<ModelingDepartment>>>() {});
    }

    /** Reads the existing tree for display; never starts organization synchronization. */
    public List<OrgNode> fetchOrgTreeReadOnly() {
        if (!properties.isEnabled()) return List.of();
        List<OrgNode> tree = transport.exchangeEnvelopeData(
            AdminGatewayTarget.ADMIN_API,
            HttpMethod.GET,
            "/platform/orgs",
            null,
            ORG_TREE_ENVELOPE,
            AdminGatewayRequestOptions.defaults()
        );
        List<OrgNode> result = tree != null ? tree : List.of();
        backfillDeptCodes(result);
        return result;
    }

    /** Candidate reads must preserve a valid empty result and never synchronize the directory. */
    public List<OrgNode> fetchOrgTree(boolean availableOnly) {
        if (!availableOnly) return fetchOrgTree();
        if (!properties.isEnabled()) return List.of();
        List<OrgNode> tree = transport.exchangeEnvelopeData(
            AdminGatewayTarget.ADMIN_API, HttpMethod.GET, "/platform/orgs?availableOnly=true",
            null, ORG_TREE_ENVELOPE, AdminGatewayRequestOptions.defaults());
        if (tree == null) throw new AdminGatewayException("Organization candidate response is incomplete");
        backfillDeptCodes(tree);
        return tree;
    }

    public List<OrgNode> fetchOrgTree() {
        if (!properties.isEnabled()) {
            return List.of();
        }
        try {
            List<OrgNode> tree = transport.exchangeEnvelopeData(
                AdminGatewayTarget.ADMIN_API,
                HttpMethod.GET,
                "/platform/orgs",
                null,
                ORG_TREE_ENVELOPE,
                AdminGatewayRequestOptions.defaults()
            );
            if (tree != null && !tree.isEmpty()) {
                backfillDeptCodes(tree);
                return tree;
            }
            LOG.debug("Org tree from dts-admin was empty, falling back to sync");
        } catch (AdminGatewayException ex) {
            LOG.warn("Failed to fetch org tree from dts-admin: {}", ex.getMessage());
        }
        try {
            List<OrgNode> synced = transport.exchangeEnvelopeData(
                AdminGatewayTarget.ADMIN_API,
                HttpMethod.POST,
                "/platform/orgs/sync",
                null,
                ORG_TREE_ENVELOPE,
                AdminGatewayRequestOptions.defaults()
            );
            List<OrgNode> result = synced != null ? synced : List.of();
            backfillDeptCodes(result);
            return result;
        } catch (AdminGatewayException ex) {
            LOG.warn("Failed to sync org tree from dts-admin: {}", ex.getMessage());
            return List.of();
        }
    }

    /**
     * Admin API may return org nodes without deptCode.
     * Use the stable organization ID when the business code is absent.
     */
    private void backfillDeptCodes(List<OrgNode> nodes) {
        if (nodes == null) return;
        for (OrgNode node : nodes) {
            if (!StringUtils.hasText(node.getDeptCode()) && node.getId() != null) {
                node.setDeptCode(node.getId().toString());
                node.setDeptCodeBackfilled(true);
            }
            backfillDeptCodes(node.getChildren());
        }
    }

    /** Available candidates use the authoritative MDM filter, never the unfiltered legacy directory. */
    public List<UserSummary> searchUsers(String keyword, boolean availableOnly) {
        if (!availableOnly) return searchUsers(keyword);
        if (!properties.isEnabled()) return List.of();
        String path = UriComponentsBuilder.fromPath("/platform/directory/users")
            .queryParam("keyword", keyword == null ? "" : keyword.trim()).queryParam("availableOnly", true).build().encode().toUriString();
        List<PlatformUser> users = transport.exchangeEnvelopeData(
            AdminGatewayTarget.API, HttpMethod.GET, path,
            null, PLATFORM_USER_LIST, AdminGatewayRequestOptions.defaults());
        if (users == null) throw new AdminGatewayException("Personnel candidate response is incomplete");
        return normalizePlatformUsers(users);
    }

    public List<UserSummary> searchUsers(String keyword) {
        if (!properties.isEnabled()) {
            return List.of();
        }
        String query = keyword == null ? "" : keyword.trim();
        try {
            List<PlatformUser> users = transport.exchangeEnvelopeData(
                AdminGatewayTarget.API,
                HttpMethod.GET,
                buildQuerySuffix("/platform/directory/users", "keyword", query),
                null,
                PLATFORM_USER_LIST,
                AdminGatewayRequestOptions.defaults()
            );
            List<UserSummary> summaries = normalizePlatformUsers(users);
            if (!summaries.isEmpty()) {
                return summaries;
            }
        } catch (AdminGatewayException ex) {
            LOG.debug("Platform directory users endpoint failed: {}", ex.getMessage());
        }
        List<KeycloakUser> legacy = query.isBlank() ? fetchLegacyUsers("/keycloak/users?first=0&max=100") : fetchLegacyUsers(buildQuerySuffix("/keycloak/users/search", "username", query));
        if (legacy.isEmpty()) {
            return List.of();
        }
        List<UserSummary> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (KeycloakUser user : legacy) {
            UserSummary summary = toSummary(user);
            if (summary != null && seen.add(summary.username().toLowerCase(Locale.ROOT))) {
                result.add(summary);
            }
        }
        return result;
    }

    public Optional<UserSummary> findUserByPrincipalKey(String principalKey) {
        try {
            return resolveUserByPrincipalKey(principalKey);
        } catch (AdminGatewayException ex) {
            LOG.debug("Authoritative directory user lookup failed for principal key {}: {}", principalKey, ex.getMessage());
            return Optional.empty();
        }
    }

    /** Exact lookup for writes: a transport failure must not look like an unknown person. */
    public Optional<UserSummary> resolveUserByPrincipalKey(String principalKey) {
        if (!properties.isEnabled() || !StringUtils.hasText(principalKey)) return Optional.empty();
        String key = principalKey.trim();
        try {
            PlatformUser user = transport.exchangeEnvelopeData(
                AdminGatewayTarget.API, HttpMethod.GET,
                buildQuerySuffix("/platform/directory/users/resolve", "principalKey", key),
                null, PLATFORM_USER, AdminGatewayRequestOptions.defaults()
            );
            UserSummary summary = normalizePlatformUsers(user == null ? List.of() : List.of(user)).stream().findFirst().orElse(null);
            return matchesPrincipalKey(summary, key) ? Optional.of(summary) : Optional.empty();
        } catch (AdminGatewayException ex) {
            if (Integer.valueOf(404).equals(ex.getUpstreamStatus())) return Optional.empty();
            throw ex;
        }
    }

    private boolean matchesPrincipalKey(UserSummary summary, String principalKey) {
        return summary != null &&
        ((StringUtils.hasText(summary.id()) && summary.id().equals(principalKey)) ||
            (StringUtils.hasText(summary.username()) && summary.username().equalsIgnoreCase(principalKey)));
    }

    public List<RoleSummary> listRoles() {
        if (!properties.isEnabled()) {
            return List.of();
        }
        try {
            List<PlatformRole> roles = transport.exchangeEnvelopeData(
                AdminGatewayTarget.API,
                HttpMethod.GET,
                "/platform/directory/roles",
                null,
                PLATFORM_ROLE_LIST,
                AdminGatewayRequestOptions.defaults()
            );
            List<RoleSummary> summaries = normalizePlatformRoles(roles);
            if (!summaries.isEmpty()) {
                return summaries;
            }
        } catch (AdminGatewayException ex) {
            LOG.debug("Platform directory roles endpoint failed: {}", ex.getMessage());
        }

        try {
            List<KeycloakRole> roles = transport.exchangeRaw(
                AdminGatewayTarget.API,
                HttpMethod.GET,
                "/keycloak/platform/roles",
                null,
                KEYCLOAK_ROLE_LIST,
                AdminGatewayRequestOptions.defaults()
            );
            List<RoleSummary> summaries = normalizeLegacyRoles(roles);
            if (!summaries.isEmpty()) {
                return summaries;
            }
        } catch (AdminGatewayException ex) {
            LOG.debug("Legacy platform role list failed: {}", ex.getMessage());
        }

        try {
            List<KeycloakRole> roles = transport.exchangeEnvelopeData(
                AdminGatewayTarget.API,
                HttpMethod.GET,
                "/keycloak/platform/roles",
                null,
                KEYCLOAK_ROLE_ENVELOPE,
                AdminGatewayRequestOptions.defaults()
            );
            return normalizeLegacyRoles(roles);
        } catch (AdminGatewayException ex) {
            LOG.debug("Legacy platform role envelope failed: {}", ex.getMessage());
            return List.of();
        }
    }

    private List<KeycloakUser> fetchLegacyUsers(String suffix) {
        try {
            return safeList(
                transport.exchangeRaw(
                    AdminGatewayTarget.API,
                    HttpMethod.GET,
                    suffix,
                    null,
                    KEYCLOAK_USER_LIST,
                    AdminGatewayRequestOptions.defaults()
                )
            );
        } catch (AdminGatewayException ex) {
            LOG.debug("Legacy keycloak user list failed: {}", ex.getMessage());
        }
        try {
            return safeList(
                transport.exchangeEnvelopeData(
                    AdminGatewayTarget.API,
                    HttpMethod.GET,
                    suffix,
                    null,
                    KEYCLOAK_USER_ENVELOPE,
                    AdminGatewayRequestOptions.defaults()
                )
            );
        } catch (AdminGatewayException ex) {
            LOG.debug("Legacy keycloak user envelope failed: {}", ex.getMessage());
            return List.of();
        }
    }

    private List<UserSummary> normalizePlatformUsers(List<PlatformUser> users) {
        if (users == null || users.isEmpty()) {
            return List.of();
        }
        List<UserSummary> summaries = new ArrayList<>(users.size());
        for (PlatformUser user : users) {
            if (user == null || !StringUtils.hasText(user.username)) {
                continue;
            }
            String username = user.username.trim();
            String id = StringUtils.hasText(user.id) ? user.id.trim() : username;
            String displayName = StringUtils.hasText(user.displayName) ? user.displayName.trim() : username;
            String dept = StringUtils.hasText(user.deptCode) ? user.deptCode.trim() : null;
            String deptName = StringUtils.hasText(user.deptName) ? user.deptName.trim() : null;
            summaries.add(new UserSummary(id, username, displayName, dept, deptName));
        }
        return summaries;
    }

    private List<RoleSummary> normalizePlatformRoles(List<PlatformRole> roles) {
        if (roles == null || roles.isEmpty()) {
            return List.of();
        }
        List<RoleSummary> result = new ArrayList<>(roles.size());
        Set<String> seen = new HashSet<>();
        for (PlatformRole role : roles) {
            RoleSummary summary = toSummary(role);
            if (summary != null && seen.add(summary.name().toLowerCase(Locale.ROOT))) {
                result.add(summary);
            }
        }
        return result;
    }

    private List<RoleSummary> normalizeLegacyRoles(List<KeycloakRole> roles) {
        if (roles == null || roles.isEmpty()) {
            return List.of();
        }
        List<RoleSummary> result = new ArrayList<>(roles.size());
        Set<String> seen = new HashSet<>();
        for (KeycloakRole role : roles) {
            RoleSummary summary = toSummary(role);
            if (summary != null && seen.add(summary.name().toLowerCase(Locale.ROOT))) {
                result.add(summary);
            }
        }
        return result;
    }

    private <T> List<T> safeList(List<T> input) {
        return input == null ? List.of() : input;
    }

    private UserSummary toSummary(KeycloakUser user) {
        if (user == null || !StringUtils.hasText(user.getUsername())) {
            return null;
        }
        String username = user.getUsername().trim();
        String displayName = firstNonBlank(user.getFullName(), firstAttribute(user.getAttributes(), "fullName"), username);
        String dept = firstAttribute(user.getAttributes(), "dept_code", "deptCode", "department");
        return new UserSummary(user.getId(), username, displayName, StringUtils.hasText(dept) ? dept.trim() : null, null);
    }

    private RoleSummary toSummary(PlatformRole role) {
        if (role == null) {
            return null;
        }
        return buildRoleSummary(role.id, role.name, role.description, role.scope, role.operations, role.source);
    }

    private RoleSummary toSummary(KeycloakRole role) {
        if (role == null) {
            return null;
        }
        return buildRoleSummary(role.id, role.name, role.description, null, Collections.emptyList(), "legacy");
    }

    private RoleSummary buildRoleSummary(String id, String name, String description, String scope, List<String> operations, String source) {
        if (!StringUtils.hasText(name)) {
            return null;
        }
        String normalizedName = normalizeRoleName(name);
        if (!StringUtils.hasText(normalizedName)) {
            return null;
        }
        String resolvedId = StringUtils.hasText(id) ? id.trim() : normalizedName;
        String desc = StringUtils.hasText(description) ? description.trim() : null;
        String normalizedScope = StringUtils.hasText(scope) ? scope.trim().toUpperCase(Locale.ROOT) : null;
        List<String> safeOps = operations == null
            ? List.of()
            : operations.stream().filter(StringUtils::hasText).map(op -> op.trim().toLowerCase(Locale.ROOT)).distinct().toList();
        return new RoleSummary(resolvedId, normalizedName, desc, normalizedScope, safeOps, source);
    }

    private String normalizeRoleName(String name) {
        if (!StringUtils.hasText(name)) {
            return null;
        }
        String cleaned = name.trim().replace('-', '_').replace(' ', '_');
        String upper = cleaned.toUpperCase(Locale.ROOT);
        return upper.startsWith("ROLE_") ? upper : "ROLE_" + upper;
    }

    private String buildQuerySuffix(String path, String queryName, String queryValue) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath(path);
        if (StringUtils.hasText(queryName)) {
            builder.queryParam(queryName, queryValue == null ? "" : queryValue);
        }
        return builder.build(true).toUriString();
    }

    private String combine(String first, String last) {
        if (!StringUtils.hasText(first) && !StringUtils.hasText(last)) {
            return null;
        }
        if (!StringUtils.hasText(first)) {
            return last;
        }
        if (!StringUtils.hasText(last)) {
            return first;
        }
        return (first + " " + last).trim();
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String firstAttribute(Map<String, List<String>> attributes, String... keys) {
        if (attributes == null || attributes.isEmpty()) {
            return null;
        }
        for (String key : keys) {
            if (!StringUtils.hasText(key)) {
                continue;
            }
            List<String> values = attributes.get(key);
            if (values == null) {
                continue;
            }
            for (String value : values) {
                if (StringUtils.hasText(value)) {
                    return value;
                }
            }
        }
        return null;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class OrgNode {
        private Long id;
        private String name;
        @JsonProperty("shortName")
        private String shortName;
        @JsonProperty("deptCode")
        private String deptCode;
        private Long parentId;
        private List<OrgNode> children;
        @JsonProperty("isRoot")
        private Boolean isRoot;
        private String groupPath;
        private Boolean disabled;
        private String status;
        private String parentCode;
        private String masterSource;
        @JsonIgnore
        private boolean deptCodeBackfilled;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getShortName() { return shortName; }
        public void setShortName(String shortName) { this.shortName = shortName; }
        public String getDeptCode() { return deptCode; }
        public void setDeptCode(String deptCode) { this.deptCode = deptCode; }
        public Long getParentId() { return parentId; }
        public void setParentId(Long parentId) { this.parentId = parentId; }
        public List<OrgNode> getChildren() { return children; }
        public void setChildren(List<OrgNode> children) { this.children = children; }
        public Boolean getIsRoot() { return isRoot; }
        public void setIsRoot(Boolean isRoot) { this.isRoot = isRoot; }
        public Boolean getDisabled() { return disabled; }
        public void setDisabled(Boolean disabled) { this.disabled = disabled; }
        public String getGroupPath() { return groupPath; }
        public void setGroupPath(String groupPath) { this.groupPath = groupPath; }
        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
        public String getParentCode() { return parentCode; }
        public void setParentCode(String parentCode) { this.parentCode = parentCode; }
        public String getMasterSource() { return masterSource; }
        public void setMasterSource(String masterSource) { this.masterSource = masterSource; }
        @JsonIgnore
        public boolean isDeptCodeBackfilled() { return deptCodeBackfilled; }
        @JsonIgnore
        public void setDeptCodeBackfilled(boolean deptCodeBackfilled) { this.deptCodeBackfilled = deptCodeBackfilled; }
    }

    public record UserSummary(String id, String username, String displayName, String deptCode, String deptName) {}

    public record RoleSummary(String id, String name, String description, String scope, List<String> operations, String source) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class PlatformUser {
        @JsonProperty("id")
        private String id;

        @JsonProperty("username")
        private String username;

        @JsonProperty("displayName")
        private String displayName;

        @JsonProperty("deptCode")
        private String deptCode;

        @JsonProperty("deptName")
        private String deptName;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class PlatformRole {
        @JsonProperty("id")
        private String id;

        @JsonProperty("name")
        private String name;

        @JsonProperty("description")
        private String description;

        @JsonProperty("scope")
        private String scope;

        @JsonProperty("operations")
        private List<String> operations;

        @JsonProperty("source")
        private String source;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class KeycloakUser {
        private String id;
        private String username;
        private String fullName;
        private String firstName;
        private String lastName;
        private Map<String, List<String>> attributes = Collections.emptyMap();

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getFullName() { return fullName; }
        public void setFullName(String fullName) { this.fullName = fullName; }
        public String getFirstName() { return firstName; }
        public void setFirstName(String firstName) { this.firstName = firstName; }
        public String getLastName() { return lastName; }
        public void setLastName(String lastName) { this.lastName = lastName; }
        public Map<String, List<String>> getAttributes() { return attributes == null ? Collections.emptyMap() : attributes; }
        public void setAttributes(Map<String, List<String>> attributes) { this.attributes = attributes; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class KeycloakRole {
        private String id;
        private String name;
        private String description;

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
    }
}
