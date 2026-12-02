package com.yuzhi.dts.platform.security;

import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.UserAuthSnapshot;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Shared department validation for BOTH password login and {@code /pki-session} (V225-F5 / F10 S2).
 *
 * <p>Invoked strictly AFTER identity authentication succeeds — NEVER alters PKI certificate
 * verification, certificate binding, or login username (D45).
 *
 * <p>Enforces the unified P1 compatibility-period rule:
 * <ul>
 *   <li>Canonical {@code deptCode} of an enabled org is accepted directly.</li>
 *   <li>Legacy numeric org {@code id} is accepted only if it resolves unambiguously to a single enabled
 *       org and does NOT collide with ANY org's canonical {@code deptCode} (case-insensitive).</li>
 *   <li>If a value matches BOTH one org's {@code deptCode} AND another org's numeric {@code id},
 *       it is REJECTED with {@code DEPT_CODE_AMBIGUOUS_COLLISION}.</li>
 *   <li>When directory &amp; Keycloak disagree, new sessions adopt ONLY the directory-verified canonical
 *       affiliation, or reject issuance with an explicit recovery hint when directory attribution is
 *       invalid/ambiguous.</li>
 *   <li>Empty or unknown department NEVER expands restricted data scope (fail-closed).</li>
 * </ul>
 */
@Component
public class SessionDepartmentValidator {

    private static final Logger log = LoggerFactory.getLogger(SessionDepartmentValidator.class);

    public static final String ERR_AMBIGUOUS_COLLISION = "DEPT_CODE_AMBIGUOUS_COLLISION";
    public static final String ERR_UNRESOLVED = "DEPT_CODE_UNRESOLVED";
    public static final String ERR_UNKNOWN = "DEPT_CODE_UNKNOWN";
    public static final String ERR_DISABLED = "ORG_DISABLED";

    private static final Duration DEFAULT_ORG_CACHE_TTL = Duration.ofSeconds(60);
    private static final Set<String> DISABLED_STATUSES = Set.of("0", "INACTIVE", "DISABLED", "FALSE");

    public enum CodeResolutionStatus {
        RESOLVED_BY_CODE,
        RESOLVED_BY_LEGACY_ID,
        EMPTY,
        NOT_FOUND,
        AMBIGUOUS_COLLISION,
        DISABLED_OR_ROOT,
        DIRECTORY_UNAVAILABLE,
    }

    public record CodeResolution(
        CodeResolutionStatus status,
        String canonicalCode,
        String deptName,
        String errorCode,
        String message
    ) {
        public boolean isResolved() {
            return status == CodeResolutionStatus.RESOLVED_BY_CODE || status == CodeResolutionStatus.RESOLVED_BY_LEGACY_ID;
        }

        public boolean isConflict() {
            return status == CodeResolutionStatus.AMBIGUOUS_COLLISION;
        }
    }

    public record SessionDeptDecision(
        boolean allowed,
        String effectiveDeptCode,
        String effectiveDeptName,
        String errorCode,
        String recoveryHint
    ) {
        public static SessionDeptDecision allow(String deptCode, String deptName) {
            return new SessionDeptDecision(true, trimToNull(deptCode), trimToNull(deptName), null, null);
        }

        public static SessionDeptDecision reject(String errorCode, String recoveryHint) {
            return new SessionDeptDecision(false, null, null, errorCode, recoveryHint);
        }
    }

    private record OrgTreeCache(List<OrgNode> nodes, Instant expiresAt) {}

    private final AdminDirectoryGateway directoryGateway;
    private final Duration cacheTtl;
    private final AtomicReference<OrgTreeCache> orgCache = new AtomicReference<>();
    private volatile Boolean strictModeOverride;

    @Autowired
    public SessionDepartmentValidator(@Nullable AdminDirectoryGateway directoryGateway) {
        this(directoryGateway, DEFAULT_ORG_CACHE_TTL);
    }

    public SessionDepartmentValidator(@Nullable AdminDirectoryGateway directoryGateway, Duration cacheTtl) {
        this.directoryGateway = directoryGateway;
        this.cacheTtl = cacheTtl == null ? DEFAULT_ORG_CACHE_TTL : cacheTtl;
    }

    public void evictCache() {
        orgCache.set(null);
    }

    public void setStrictModeOverride(@Nullable Boolean strictModeOverride) {
        this.strictModeOverride = strictModeOverride;
    }

    public boolean isStrictCompleteMode() {
        Boolean override = strictModeOverride;
        if (override != null) {
            return override;
        }
        if (directoryGateway == null) {
            return false;
        }
        try {
            return AdminDirectoryGateway.DEPT_UNIFICATION_MODE_COMPLETE.equalsIgnoreCase(
                directoryGateway.fetchDeptUnificationMode()
            );
        } catch (RuntimeException ex) {
            log.debug("[session-dept] unification mode lookup failed, defaulting to COMPAT: {}", ex.getMessage());
            return false;
        }
    }

    /**
     * Validates and canonicalizes a user's session department strictly AFTER identity authentication succeeds.
     * Shared identically by password {@code /login} and PKI {@code /pki-session}.
     */
    public SessionDeptDecision validateForSession(String username, String claimedDeptCode, String claimedDeptName) {
        String claimed = trimToNull(claimedDeptCode);
        String claimedName = trimToNull(claimedDeptName);
        if (directoryGateway == null) {
            return SessionDeptDecision.allow(claimed, claimedName);
        }

        Optional<UserAuthSnapshot> snapshotOpt = Optional.empty();
        boolean snapshotLookupFailed = false;
        if (StringUtils.hasText(username)) {
            try {
                snapshotOpt = directoryGateway.fetchUserAuthSnapshot(username.trim());
            } catch (RuntimeException ex) {
                snapshotLookupFailed = true;
                log.warn("[session-dept] directory auth-snapshot unavailable for user={}: {}", username, ex.getMessage());
            }
        }

        List<OrgNode> orgTree = loadOrgTreeReadOnly(false);
        boolean strictMode = isStrictCompleteMode();

        if (snapshotOpt.isPresent()) {
            UserAuthSnapshot snapshot = snapshotOpt.orElseThrow();
            String directoryDept = trimToNull(snapshot.deptCode());
            String directoryDeptName = trimToNull(snapshot.deptName());
            String accountDept = trimToNull(snapshot.accountDeptCode());

            if (directoryDept != null) {
                if (orgTree != null && !orgTree.isEmpty()) {
                    CodeResolution res = resolveCodeInTree(directoryDept, orgTree, strictMode);
                    if (res.isConflict()) {
                        log.warn("[session-dept] rejected user={} code={} reason={}", username, directoryDept, res.errorCode());
                        return SessionDeptDecision.reject(
                            ERR_AMBIGUOUS_COLLISION,
                            "所属部门编码存在重号冲突（" + directoryDept + "），请联系系统管理员核对部门编码后重新登录"
                        );
                    }
                    if (res.status() == CodeResolutionStatus.DISABLED_OR_ROOT) {
                        log.warn("[session-dept] rejected user={} code={} reason=disabled_or_root", username, directoryDept);
                        return SessionDeptDecision.reject(
                            ERR_UNRESOLVED,
                            "所属部门已停用或不可分配，请联系系统管理员调整部门归属后重新登录"
                        );
                    }
                    if (res.isResolved()) {
                        if (claimed != null && !claimed.equalsIgnoreCase(res.canonicalCode())) {
                            log.info(
                                "[session-dept] directory overrides claimed dept for user={}: claimed={} -> verified={}",
                                username,
                                claimed,
                                res.canonicalCode()
                            );
                        }
                        return SessionDeptDecision.allow(
                            res.canonicalCode(),
                            firstNonBlank(res.deptName(), directoryDeptName)
                        );
                    }
                    if (strictMode && res.status() == CodeResolutionStatus.NOT_FOUND) {
                        log.warn("[session-dept] strict mode rejected user={} code={} reason={}", username, directoryDept, res.message());
                        return SessionDeptDecision.reject(
                            ERR_UNRESOLVED,
                            "严格模式下部门编码 [" + directoryDept + "] 无效或为旧组织 ID，请联系系统管理员核对后重新登录"
                        );
                    }
                }
                // Org tree unavailable or empty: adopt directory-verified snapshot code rather than Keycloak claim.
                if (claimed != null && !claimed.equalsIgnoreCase(directoryDept)) {
                    log.info(
                        "[session-dept] directory snapshot overrides claimed dept for user={}: claimed={} -> verified={}",
                        username,
                        claimed,
                        directoryDept
                    );
                }
                return SessionDeptDecision.allow(directoryDept, directoryDeptName);
            }

            // Directory snapshot has blank deptCode:
            // If accountDeptCode is non-blank, the directory explicitly cleared it because the org is disabled/root/ambiguous!
            if (accountDept != null) {
                if (orgTree != null && !orgTree.isEmpty()) {
                    CodeResolution check = resolveCodeInTree(accountDept, orgTree, strictMode);
                    if (check.isConflict()) {
                        return SessionDeptDecision.reject(
                            ERR_AMBIGUOUS_COLLISION,
                            "账号部门编码 [" + accountDept + "] 存在重号冲突，请联系系统管理员修复部门编码后重新登录"
                        );
                    }
                }
                return SessionDeptDecision.reject(
                    ERR_UNRESOLVED,
                    "账号所属部门 [" + accountDept + "] 无效、已停用或存在冲突，请联系系统管理员核对部门属性与部门组后重新登录"
                );
            }

            // Both snapshot.deptCode and snapshot.accountDeptCode are blank (unassigned / triad user).
            // Never adopt an unverified Keycloak claimed dept when directory confirms no department (fail-closed).
            if (claimed != null && orgTree != null && !orgTree.isEmpty()) {
                CodeResolution claimedCheck = resolveCodeInTree(claimed, orgTree, strictMode);
                if (claimedCheck.isConflict()) {
                    return SessionDeptDecision.reject(
                        ERR_AMBIGUOUS_COLLISION,
                        "会话声明的部门编码 [" + claimed + "] 存在重号冲突，请联系系统管理员核对后重新登录"
                    );
                }
            }
            return SessionDeptDecision.allow(null, null);
        }

        // Snapshot not found (404) or directory temporarily unreachable:
        if (claimed == null) {
            return SessionDeptDecision.allow(null, null);
        }
        if (orgTree != null && !orgTree.isEmpty()) {
            CodeResolution res = resolveCodeInTree(claimed, orgTree, strictMode);
            if (res.isResolved()) {
                return SessionDeptDecision.allow(res.canonicalCode(), firstNonBlank(res.deptName(), claimedName));
            }
            if (res.isConflict()) {
                return SessionDeptDecision.reject(
                    ERR_AMBIGUOUS_COLLISION,
                    "部门编码 [" + claimed + "] 同时命中多个组织或存在 ID 重号冲突，请联系系统管理员核对后重新登录"
                );
            }
            return SessionDeptDecision.reject(
                ERR_UNRESOLVED,
                "部门编码 [" + claimed + "] 在组织目录中无效或已停用，请联系系统管理员核对部门归属后重新登录"
            );
        }

        // Directory is completely unavailable (no snapshot and no valid cached org tree): fail-closed (null dept).
        if (snapshotLookupFailed) {
            log.warn("[session-dept] directory unavailable for user={}, issuing fail-closed empty dept", username);
            return SessionDeptDecision.allow(null, null);
        }
        return SessionDeptDecision.allow(null, null);
    }

    /**
     * Validates a department code using the current unification mode pulled from dts-admin
     * ({@code COMPAT} vs strict {@code COMPLETE}).
     */
    public CodeResolution validateDepartmentCode(String rawDeptCode) {
        return validateDepartmentCode(rawDeptCode, isStrictCompleteMode());
    }

    /**
     * Validates a department code (from session claim, forward-auth, or business write) against the
     * read-only directory org tree using the exact same P1 compatibility &amp; collision rules.
     *
     * <p>Never invokes {@code POST /platform/orgs/sync}; on cache miss attempts a read-only GET refresh once.
     */
    public CodeResolution validateDepartmentCode(String rawDeptCode, boolean strictCompleteMode) {
        String trimmed = trimToNull(rawDeptCode);
        if (trimmed == null) {
            return new CodeResolution(CodeResolutionStatus.EMPTY, null, null, null, null);
        }
        if (directoryGateway == null) {
            return new CodeResolution(CodeResolutionStatus.RESOLVED_BY_CODE, trimmed, null, null, null);
        }
        List<OrgNode> tree = loadOrgTreeReadOnly(false);
        if (tree == null) {
            return new CodeResolution(
                CodeResolutionStatus.DIRECTORY_UNAVAILABLE,
                null,
                null,
                ERR_UNRESOLVED,
                "组织目录暂不可用且无有效缓存"
            );
        }
        CodeResolution res = resolveCodeInTree(trimmed, tree, strictCompleteMode);
        if (res.status() == CodeResolutionStatus.NOT_FOUND) {
            // Single read-only cache refresh in case a newly created org code was added after last cache fill.
            List<OrgNode> refreshed = loadOrgTreeReadOnly(true);
            if (refreshed != null) {
                res = resolveCodeInTree(trimmed, refreshed, strictCompleteMode);
            }
        }
        return res;
    }

    /**
     * Pure in-memory P1 department code resolution against a directory org tree.
     */
    public static CodeResolution resolveCodeInTree(String rawValue, List<OrgNode> tree, boolean strictCompleteMode) {
        String trimmed = trimToNull(rawValue);
        if (trimmed == null) {
            return new CodeResolution(CodeResolutionStatus.EMPTY, null, null, null, null);
        }
        List<OrgNode> flat = new ArrayList<>();
        flatten(tree, flat);
        if (flat.isEmpty()) {
            return new CodeResolution(CodeResolutionStatus.NOT_FOUND, null, null, ERR_UNKNOWN, "组织目录为空");
        }

        Map<String, List<OrgNode>> byLowerCode = new HashMap<>();
        Map<Long, OrgNode> byId = new HashMap<>();
        for (OrgNode node : flat) {
            if (node == null) {
                continue;
            }
            if (node.getId() != null) {
                byId.put(node.getId(), node);
            }
            String code = trimToNull(node.getDeptCode());
            if (code != null) {
                byLowerCode.computeIfAbsent(code.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(node);
            }
        }

        List<OrgNode> codeMatches = byLowerCode.getOrDefault(trimmed.toLowerCase(Locale.ROOT), List.of());
        if (codeMatches.size() > 1) {
            return new CodeResolution(
                CodeResolutionStatus.AMBIGUOUS_COLLISION,
                null,
                null,
                ERR_AMBIGUOUS_COLLISION,
                "部门编码 [" + trimmed + "] 命中多个组织节点"
            );
        }
        OrgNode byCodeNode = codeMatches.isEmpty() ? null : codeMatches.get(0);
        OrgNode byIdNode = (!strictCompleteMode && isNumericId(trimmed)) ? byId.get(Long.parseLong(trimmed)) : null;

        // P1 collision guard (COMPAT mode): value is BOTH org A's canonical deptCode AND org B's numeric id -> REJECT!
        if (byCodeNode != null && byIdNode != null && !Objects.equals(byCodeNode.getId(), byIdNode.getId())) {
            return new CodeResolution(
                CodeResolutionStatus.AMBIGUOUS_COLLISION,
                null,
                null,
                ERR_AMBIGUOUS_COLLISION,
                "部门值 [" + trimmed + "] 同时命中两个不同组织（标准编码与旧节点 ID 重号冲突）"
            );
        }

        if (byCodeNode != null) {
            if (strictCompleteMode && byCodeNode.isDeptCodeBackfilled()) {
                return new CodeResolution(
                    CodeResolutionStatus.NOT_FOUND,
                    null,
                    null,
                    ERR_UNKNOWN,
                    "严格模式下拒绝未迁移的旧节点 ID: " + trimmed
                );
            }
            if (!isEnabledAssignable(byCodeNode)) {
                return new CodeResolution(
                    CodeResolutionStatus.DISABLED_OR_ROOT,
                    null,
                    null,
                    ERR_DISABLED,
                    "组织 [" + byCodeNode.getName() + "] 已停用或为根节点"
                );
            }
            String canonical = trimToNull(byCodeNode.getDeptCode());
            return new CodeResolution(
                CodeResolutionStatus.RESOLVED_BY_CODE,
                canonical,
                trimToNull(byCodeNode.getName()),
                null,
                null
            );
        }

        if (strictCompleteMode && isNumericId(trimmed) && byId.containsKey(Long.parseLong(trimmed))) {
            return new CodeResolution(
                CodeResolutionStatus.NOT_FOUND,
                null,
                null,
                ERR_UNKNOWN,
                "严格模式下不再接受旧组织节点 ID: " + trimmed
            );
        }

        if (byIdNode != null) {
            if (!isEnabledAssignable(byIdNode)) {
                return new CodeResolution(
                    CodeResolutionStatus.DISABLED_OR_ROOT,
                    null,
                    null,
                    ERR_DISABLED,
                    "组织 [" + byIdNode.getName() + "] 已停用或为根节点"
                );
            }
            String canonical = firstNonBlank(trimToNull(byIdNode.getDeptCode()), String.valueOf(byIdNode.getId()));
            return new CodeResolution(
                CodeResolutionStatus.RESOLVED_BY_LEGACY_ID,
                canonical,
                trimToNull(byIdNode.getName()),
                null,
                null
            );
        }

        return new CodeResolution(
            CodeResolutionStatus.NOT_FOUND,
            null,
            null,
            ERR_UNKNOWN,
            "组织目录中未找到部门编码: " + trimmed
        );
    }

    private List<OrgNode> loadOrgTreeReadOnly(boolean forceRefresh) {
        Instant now = Instant.now();
        OrgTreeCache cached = orgCache.get();
        if (!forceRefresh && cached != null && now.isBefore(cached.expiresAt())) {
            return cached.nodes();
        }
        try {
            List<OrgNode> fresh = directoryGateway.fetchOrgTreeReadOnly();
            List<OrgNode> safe = fresh == null ? List.of() : fresh;
            orgCache.set(new OrgTreeCache(safe, now.plus(cacheTtl)));
            return safe;
        } catch (RuntimeException ex) {
            log.warn("[session-dept] read-only org tree fetch failed: {}", ex.getMessage());
            // Use non-expired cache if available; never invent data when expired/absent.
            if (cached != null && now.isBefore(cached.expiresAt())) {
                return cached.nodes();
            }
            return null;
        }
    }

    private static void flatten(List<OrgNode> nodes, List<OrgNode> out) {
        if (nodes == null) {
            return;
        }
        for (OrgNode node : nodes) {
            if (node == null) {
                continue;
            }
            out.add(node);
            flatten(node.getChildren(), out);
        }
    }

    private static boolean isEnabledAssignable(OrgNode node) {
        if (node == null || Boolean.TRUE.equals(node.getIsRoot()) || Boolean.TRUE.equals(node.getDisabled())) {
            return false;
        }
        String status = trimToNull(node.getStatus());
        if (status != null && DISABLED_STATUSES.contains(status.toUpperCase(Locale.ROOT))) {
            return false;
        }
        return true;
    }

    static boolean isNumericId(String value) {
        if (value == null || value.isEmpty() || value.length() > 18) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            String trimmed = trimToNull(v);
            if (trimmed != null) {
                return trimmed;
            }
        }
        return null;
    }
}
