package com.yuzhi.dts.platform.service.permission;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.domain.permission.AssetGrant;
import com.yuzhi.dts.platform.domain.permission.AssetOwnership;
import com.yuzhi.dts.platform.domain.visualization.BiReportLink;
import com.yuzhi.dts.platform.repository.permission.AssetGrantRepository;
import com.yuzhi.dts.platform.repository.permission.AssetOwnershipRepository;
import com.yuzhi.dts.platform.repository.visualization.BiReportLinkRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.GovernanceRoleAliases;
import com.yuzhi.dts.platform.security.session.PortalSessionRegistry;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class AssetPermissionService {

    private static final Logger log = LoggerFactory.getLogger(AssetPermissionService.class);

    private static final String SCREEN_ASSET_TYPE = "SCREEN";
    private static final String SCREEN_CODE_PREFIX = "screen-";
    private static final String NO_ROLE_PLACEHOLDER = "__NO_ROLE__";
    private static final Set<String> SUPERUSER_ROLES = Set.of(
        AuthoritiesConstants.ADMIN,
        AuthoritiesConstants.OP_ADMIN
    );

    private static final Set<String> INST_MANAGE_ROLES = Set.of(
        AuthoritiesConstants.INST_DATA_OWNER
    );

    private static final Set<String> INST_READ_ROLES = Set.of(
        AuthoritiesConstants.INST_LEADER
    );

    private static final Set<String> DEPT_MANAGE_ROLES = Set.of(
        AuthoritiesConstants.DEPT_DATA_OWNER
    );

    private static final Set<String> DEPT_READ_ROLES = Set.of(
        AuthoritiesConstants.DEPT_LEADER
    );

    private static final Set<String> GLOBAL_ACCESS_ROLES;
    static {
        GLOBAL_ACCESS_ROLES = new HashSet<>();
        GLOBAL_ACCESS_ROLES.addAll(SUPERUSER_ROLES);
        GLOBAL_ACCESS_ROLES.addAll(INST_MANAGE_ROLES);
        GLOBAL_ACCESS_ROLES.addAll(INST_READ_ROLES);
    }

    /**
     * Asset types that require explicit grants only.
     * Role-based implicit access (INST/DEPT roles) is bypassed for these types;
     * only superuser roles and explicit grants are honoured.
     */
    private static final Set<String> EXPLICIT_GRANT_ONLY_TYPES = Set.of(SCREEN_ASSET_TYPE);

    private static final Map<String, Integer> PERMISSION_RANK = Map.of(
        "MANAGE", 3,
        "EDIT", 2,
        "READ", 1
    );

    private static final Set<String> BUILTIN_SYSTEM_ACCOUNTS = Set.of(
        "opadmin", "sysadmin", "authadmin", "auditadmin"
    );

    private static final Set<String> PRIVILEGED_GOVERNANCE_ROLES = Set.of(
        AuthoritiesConstants.ADMIN,
        AuthoritiesConstants.OP_ADMIN,
        AuthoritiesConstants.INST_DATA_OWNER,
        AuthoritiesConstants.INST_LEADER,
        AuthoritiesConstants.DEPT_DATA_OWNER,
        AuthoritiesConstants.DEPT_LEADER
    );

    private static final Duration USER_SNAPSHOT_TTL = Duration.ofSeconds(60);
    private static final Duration ORG_LABELS_TTL = Duration.ofMinutes(5);
    private static final int USER_SNAPSHOT_MAX_ENTRIES = 5000;

    private final AssetOwnershipRepository ownershipRepository;
    private final AssetGrantRepository grantRepository;
    private final BiReportLinkRepository reportLinkRepository;
    private final AdminDirectoryGateway directoryGateway;
    private final PortalSessionRegistry sessionRegistry;

    private final ConcurrentHashMap<String, CachedUserSnapshot> userSnapshotCache = new ConcurrentHashMap<>();
    private volatile CachedOrgLabels cachedOrgLabels;

    public AssetPermissionService(AssetOwnershipRepository ownershipRepository, AssetGrantRepository grantRepository) {
        this(ownershipRepository, grantRepository, null, null, null);
    }

    public AssetPermissionService(
        AssetOwnershipRepository ownershipRepository,
        AssetGrantRepository grantRepository,
        BiReportLinkRepository reportLinkRepository
    ) {
        this(ownershipRepository, grantRepository, reportLinkRepository, null, null);
    }

    @Autowired
    public AssetPermissionService(
        AssetOwnershipRepository ownershipRepository,
        AssetGrantRepository grantRepository,
        @Nullable BiReportLinkRepository reportLinkRepository,
        @Nullable AdminDirectoryGateway directoryGateway,
        @Nullable PortalSessionRegistry sessionRegistry
    ) {
        this.ownershipRepository = ownershipRepository;
        this.grantRepository = grantRepository;
        this.reportLinkRepository = reportLinkRepository;
        this.directoryGateway = directoryGateway;
        this.sessionRegistry = sessionRegistry;
    }

    public PermissionResult check(String username, List<String> roles, String deptCode, String assetType, String assetId) {
        return check(username, roles, deptCode, assetType, assetId, null, null);
    }

    public PermissionResult check(
        String username,
        List<String> roles,
        String deptCode,
        String assetType,
        String assetId,
        String userClassification,
        String assetClassification
    ) {
        String normalizedAssetType = normalizeAssetType(assetType);
        if (SCREEN_ASSET_TYPE.equals(normalizedAssetType)) {
            return checkScreen(username, roles, deptCode, assetId, assetClassification);
        }

        // 1. Superuser roles → MANAGE all (applies to every asset type)
        if (hasAny(roles, SUPERUSER_ROLES)) {
            return PermissionResult.allowed("MANAGE", "superuser");
        }

        boolean explicitOnly = EXPLICIT_GRANT_ONLY_TYPES.contains(normalizedAssetType);

        if (!explicitOnly) {
            // 2. Institute leader → READ all
            if (hasAny(roles, INST_READ_ROLES)) {
                if (hasAny(roles, INST_MANAGE_ROLES)) {
                    return PermissionResult.allowed("MANAGE", "inst_manage");
                }
                return PermissionResult.allowed("READ", "inst_read");
            }

            // 3. Institute data owner → MANAGE all
            if (hasAny(roles, INST_MANAGE_ROLES)) {
                return PermissionResult.allowed("MANAGE", "inst_manage");
            }

            // 4. Department-level: check ownership
            Optional<AssetOwnership> ownership = ownershipRepository.findByAssetTypeAndAssetId(normalizedAssetType, assetId);
            if (ownership.isPresent() && deptCode != null && deptCode.equalsIgnoreCase(ownership.orElseThrow().getOwnerDeptCode())) {
                if (hasAny(roles, DEPT_MANAGE_ROLES)) {
                    return PermissionResult.allowed("MANAGE", "dept_ownership");
                }
                if (hasAny(roles, DEPT_READ_ROLES)) {
                    return PermissionResult.allowed("READ", "dept_ownership");
                }
            }
        }

        // 5. Explicit grants (USER / ROLE / DEPT)
        List<String> roleList = safeRoles(roles);
        String effectiveDeptCode = deptCode != null ? deptCode : "";
        List<AssetGrant> grants = grantRepository.findActiveGrantsForUser(
            normalizedAssetType, assetId, username, roleList, effectiveDeptCode, Instant.now()
        );
        if (!grants.isEmpty()) {
            String highestPermission = grants.stream()
                .map(AssetGrant::getPermission)
                .max(Comparator.comparingInt(p -> PERMISSION_RANK.getOrDefault(p, 0)))
                .orElse("READ");
            return PermissionResult.allowed(highestPermission, "explicit_grant");
        }

        // 6. Deny
        return PermissionResult.denied();
    }

    public PermissionDecision checkAction(PermissionCheckCommand command) {
        if (command == null) {
            return PermissionDecision.denied(null, null, null, null, null, "READ", "request_required", "NOT_APPLIED", null);
        }
        String assetType = normalizeAssetType(command.assetType());
        String assetId = firstNonBlank(command.assetId(), command.assetKey());
        String action = normalizeAction(command.action());
        String requiredPermission = requiredPermission(action);
        if (assetType == null || assetId == null) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                null,
                requiredPermission,
                "asset_required",
                "NOT_APPLIED",
                null
            );
        }
        if (requiredPermission == null) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                null,
                null,
                "unsupported_action",
                "NOT_APPLIED",
                null
            );
        }

        PermissionResult base = check(
            command.username(),
            command.userRoles(),
            command.userDeptCode(),
            assetType,
            assetId,
            command.userClassification(),
            command.assetClassification()
        );
        String classificationDecision = classificationDecision(
            assetType,
            command.userRoles(),
            base.reason(),
            command.userClassification(),
            command.assetClassification()
        );
        if (!base.allowed()) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                base.permission(),
                requiredPermission,
                base.reason(),
                classificationDecision,
                base.reason()
            );
        }
        if ("MISSING_ASSET_CLASSIFICATION".equals(classificationDecision)) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                base.permission(),
                requiredPermission,
                "classification_required",
                classificationDecision,
                base.reason(),
                "Asset classification is missing for " + assetType + ":" + assetId + ".",
                "Set the asset classification in platform governance metadata."
            );
        }
        if ("DENIED".equals(classificationDecision)) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                base.permission(),
                requiredPermission,
                "classification_denied",
                classificationDecision,
                base.reason(),
                "User classification " + firstNonBlank(command.userClassification(), "<none>") +
                " is lower than asset classification " + firstNonBlank(command.assetClassification(), "<none>") + ".",
                "Request a classification review or use a lower-sensitivity asset."
            );
        }
        if (!permissionCovers(base.permission(), requiredPermission)) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                base.permission(),
                requiredPermission,
                "insufficient_permission",
                classificationDecision,
                base.reason()
            );
        }
        return PermissionDecision.allowed(
            assetType,
            assetId,
            command.assetKey(),
            action,
            base.permission(),
            requiredPermission,
            base.reason(),
            classificationDecision,
            base.reason()
        );
    }

    /**
     * Authorizes operations on an asset container without applying data-classification clearance.
     * Classification remains a separate execution/export guard at the data consumer boundary.
     */
    public PermissionDecision checkAuthorization(PermissionCheckCommand command) {
        if (command == null) {
            return PermissionDecision.denied(
                null, null, null, null, null, "READ", "request_required", "NOT_APPLIED", null
            );
        }
        String assetType = normalizeAssetType(command.assetType());
        String assetId = firstNonBlank(command.assetId(), command.assetKey());
        String action = normalizeAction(command.action());
        String requiredPermission = requiredPermission(action);
        if (assetType == null || assetId == null) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                null,
                requiredPermission,
                "asset_required",
                "NOT_APPLIED",
                null
            );
        }
        if (requiredPermission == null) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                null,
                null,
                "unsupported_action",
                "NOT_APPLIED",
                null
            );
        }

        PermissionResult base = check(
            command.username(),
            command.userRoles(),
            command.userDeptCode(),
            assetType,
            assetId,
            command.userClassification(),
            command.assetClassification()
        );
        if (!base.allowed()) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                base.permission(),
                requiredPermission,
                base.reason(),
                "NOT_APPLIED",
                base.reason()
            );
        }
        if (!permissionCovers(base.permission(), requiredPermission)) {
            return PermissionDecision.denied(
                assetType,
                assetId,
                command.assetKey(),
                action,
                base.permission(),
                requiredPermission,
                "insufficient_permission",
                "NOT_APPLIED",
                base.reason()
            );
        }
        return PermissionDecision.allowed(
            assetType,
            assetId,
            command.assetKey(),
            action,
            base.permission(),
            requiredPermission,
            base.reason(),
            "NOT_APPLIED",
            base.reason()
        );
    }

    public Map<String, PermissionResult> batchCheck(String username, List<String> roles, String deptCode,
                                                     List<AssetRef> assets) {
        return batchCheck(username, roles, deptCode, assets, null);
    }

    public Map<String, PermissionResult> batchCheck(String username, List<String> roles, String deptCode,
                                                     List<AssetRef> assets, String userClassification) {
        // Short-circuit for superuser roles (applies to every asset type)
        boolean containsScreen = assets != null && assets
            .stream()
            .anyMatch(asset -> SCREEN_ASSET_TYPE.equals(normalizeAssetType(asset.type())));
        if (hasAny(roles, SUPERUSER_ROLES) && !containsScreen) {
            return assets.stream().collect(Collectors.toMap(
                a -> a.type() + ":" + a.id(),
                a -> PermissionResult.allowed("MANAGE", "superuser")
            ));
        }

        // Per-asset check — delegates to check() which honours EXPLICIT_GRANT_ONLY_TYPES
        Map<String, PermissionResult> results = new LinkedHashMap<>();
        for (AssetRef asset : assets) {
            PermissionResult result = check(username, roles, deptCode, asset.type(), asset.id(), userClassification, null);
            results.put(asset.type() + ":" + asset.id(), result);
        }
        return results;
    }

    public AccessibleAssetsResult listAccessibleAssetIds(String username, List<String> roles, String deptCode,
                                                          String assetType, Pageable pageable) {
        return listAccessibleAssetIds(username, roles, deptCode, assetType, pageable, null);
    }

    public AccessibleAssetsResult listAccessibleAssetIds(
        String username,
        List<String> roles,
        String deptCode,
        String assetType,
        Pageable pageable,
        String userClassification
    ) {
        String normalizedAssetType = normalizeAssetType(assetType);
        if (SCREEN_ASSET_TYPE.equals(normalizedAssetType)) {
            return listAccessibleScreenIds(username, roles, deptCode, pageable);
        }

        boolean explicitOnly = EXPLICIT_GRANT_ONLY_TYPES.contains(normalizedAssetType);

        // Global roles see everything — but not for explicit-only asset types
        if (!explicitOnly && hasAny(roles, GLOBAL_ACCESS_ROLES)) {
            return AccessibleAssetsResult.all();
        }
        // Superuser always sees everything, regardless of asset type
        if (hasAny(roles, SUPERUSER_ROLES)) {
            return AccessibleAssetsResult.all();
        }

        // Collect IDs from department ownership + explicit grants
        Set<String> assetIds = new LinkedHashSet<>();

        // Department-level roles: add owned assets (skipped for explicit-only types)
        if (!explicitOnly && deptCode != null && hasAny(roles, Stream.concat(DEPT_MANAGE_ROLES.stream(), DEPT_READ_ROLES.stream())
                .collect(Collectors.toSet()))) {
            List<String> deptAssets = ownershipRepository.findAssetIdsByTypeAndDeptCode(normalizedAssetType, deptCode);
            assetIds.addAll(deptAssets);
        }

        // Explicit grants
        List<String> roleList = safeRoles(roles);
        String effectiveDeptCode = deptCode != null ? deptCode : "";
        List<String> grantedIds = grantRepository.findAccessibleAssetIdsByGrant(
            normalizedAssetType, username, roleList, effectiveDeptCode, Instant.now()
        );
        assetIds.addAll(grantedIds);

        List<String> resultList = new ArrayList<>(assetIds);
        int total = resultList.size();

        // Apply pagination
        int offset = (int) pageable.getOffset();
        int size = pageable.getPageSize();
        if (offset >= total) {
            return new AccessibleAssetsResult(List.of(), total, "FILTERED");
        }
        List<String> page = resultList.subList(offset, Math.min(offset + size, total));
        return new AccessibleAssetsResult(page, total, "FILTERED");
    }

    public List<AssetGrant> listGrants(String assetType, String assetId) {
        return grantRepository.findByAssetTypeAndAssetIdOrderByCreatedDateDescIdAsc(normalizeAssetType(assetType), assetId);
    }

    @Transactional
    public AssetGrant upsertGrant(GrantCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("request body required");
        }
        String assetType = normalizeAssetType(command.assetType());
        String assetId = trimToNull(command.assetId());
        String granteeType = normalizeToken(command.granteeType());
        String granteeId = trimToNull(command.granteeId());
        String permission = normalizePermission(command.permission());
        if (assetType == null || assetId == null || granteeType == null || granteeId == null || permission == null) {
            throw new IllegalArgumentException("assetType, assetId, granteeType, granteeId, and permission are required");
        }
        if (!Set.of("USER", "ROLE", "DEPT").contains(granteeType)) {
            throw new IllegalArgumentException("granteeType must be USER, ROLE, or DEPT");
        }

        List<String> incomingExtraDepts = normalizeExtraDeptCodes(command.extraDeptCodes(), assetType, granteeType);

        List<AssetGrant> existing = grantRepository.findByAssetTypeAndAssetId(assetType, assetId)
            .stream()
            .filter(g -> granteeType.equalsIgnoreCase(g.getGranteeType()) && granteeId.equalsIgnoreCase(g.getGranteeId()))
            .toList();
        AssetGrant grant = existing
            .stream()
            .filter(g -> permission.equalsIgnoreCase(g.getPermission()))
            .findFirst()
            .orElseGet(() -> existing.isEmpty() ? new AssetGrant() : existing.get(0));
        List<AssetGrant> redundant = existing.stream().filter(g -> g != grant).toList();
        if (!redundant.isEmpty()) {
            grantRepository.deleteAll(redundant);
            grantRepository.flush();
        }

        boolean mergeExtraDepts = Boolean.TRUE.equals(command.mergeExtraDepts());
        String effectivePermission = permission;
        String effectiveGrantReason = trimToNull(command.grantReason());
        boolean existingRow = grant.getId() != null || grant.getPermission() != null;
        if (mergeExtraDepts && existingRow && grant.getPermission() != null) {
            int existingRank = PERMISSION_RANK.getOrDefault(grant.getPermission(), 0);
            int incomingRank = PERMISSION_RANK.getOrDefault(permission, 0);
            if (existingRank > incomingRank) {
                effectivePermission = grant.getPermission();
                if (trimToNull(grant.getGrantReason()) != null) {
                    effectiveGrantReason = grant.getGrantReason();
                }
            }
        }

        grant.setAssetType(assetType);
        grant.setAssetId(assetId);
        grant.setGranteeType(granteeType);
        grant.setGranteeId(granteeId);
        grant.setPermission(effectivePermission);
        grant.setLevelOverride(
            (Boolean.TRUE.equals(command.levelOverride()) || (mergeExtraDepts && grant.isLevelOverride()))
                && "READ".equals(effectivePermission)
        );
        grant.setValidFrom(command.validFrom());
        grant.setValidTo(command.validTo());
        grant.setGrantedBy(trimToNull(command.grantedBy()) != null ? command.grantedBy().trim() : "system");
        grant.setGrantReason(effectiveGrantReason);

        if (mergeExtraDepts) {
            Set<String> mergedDepts = new LinkedHashSet<>(grant.getExtraDeptCodesList());
            if (incomingExtraDepts != null) {
                mergedDepts.addAll(incomingExtraDepts);
            }
            if (mergedDepts.stream().anyMatch(AssetPermissionService::isAllDeptsGrantToken)) {
                grant.setExtraDeptCodesList(List.of(ALL_DEPTS_GRANT_TOKEN));
            } else {
                grant.setExtraDeptCodesList(mergedDepts);
            }
        } else if (!"READ".equals(permission)) {
            grant.setExtraDeptCodesList(List.of());
        } else if (command.extraDeptCodes() != null) {
            grant.setExtraDeptCodesList(incomingExtraDepts);
        }

        return grantRepository.save(grant);
    }

    @Transactional
    public Optional<AssetGrant> removeGrantExtraDept(String assetType, String assetId, Long grantId, String deptCode) {
        if (grantId == null || trimToNull(deptCode) == null) {
            return Optional.empty();
        }
        String normalizedAssetType = normalizeAssetType(assetType);
        String normalizedAssetId = trimToNull(assetId);
        String targetDept = deptCode.trim();
        boolean revokeAllToken = isAllDeptsGrantToken(targetDept);
        return grantRepository.findById(grantId)
            .filter(g -> Objects.equals(normalizedAssetType, g.getAssetType()) && Objects.equals(normalizedAssetId, g.getAssetId()))
            .map(g -> {
                List<String> updated = g.getExtraDeptCodesList()
                    .stream()
                    .filter(code -> revokeAllToken ? !isAllDeptsGrantToken(code) : !targetDept.equalsIgnoreCase(code))
                    .toList();
                g.setExtraDeptCodesList(updated);
                return grantRepository.save(g);
            });
    }

    public void evictUserAuthSnapshot(String username) {
        String key = trimToNull(username);
        if (key != null) {
            userSnapshotCache.remove(key.toLowerCase(Locale.ROOT));
        }
    }

    /**
     * Resolves viewer's effective department scope on a published screen:
     * ALL (institute privilege), DEPTS (exact union of viewer deptCode + USER/ROLE grant extraDeptCodes),
     * NONE (missing department scope or screen read denied), or STALE (directory snapshot mismatch / disabled).
     * Data classification is intentionally NOT applied here (D-F5-06).
     */
    @Transactional(noRollbackFor = Exception.class)
    public ScreenScopeDecision resolveScreenDataScope(ScreenScopeCommand command) {
        if (command == null || trimToNull(command.username()) == null || trimToNull(command.screenId()) == null) {
            return ScreenScopeDecision.denied("request_required");
        }
        String username = command.username().trim();
        String screenId = command.screenId().trim();
        List<String> effectiveRoles = normalizeRoleTokens(command.userRoles());
        String effectiveDeptCode = trimToNull(command.userDeptCode());

        if (!BUILTIN_SYSTEM_ACCOUNTS.contains(username.toLowerCase(Locale.ROOT)) && directoryGateway != null) {
            Optional<AdminDirectoryGateway.UserAuthSnapshot> snapshotOpt = loadCachedUserSnapshot(username, effectiveRoles, effectiveDeptCode);
            if (snapshotOpt.isPresent()) {
                AdminDirectoryGateway.UserAuthSnapshot snapshot = snapshotOpt.orElseThrow();
                List<String> snapshotRoles = snapshotRoles(snapshot);
                String staleReason = authContextStaleReason(snapshot, snapshotRoles, effectiveRoles, effectiveDeptCode);
                if (staleReason != null) {
                    revokeStaleUserSession(username);
                    return ScreenScopeDecision.stale(staleReason);
                }
                effectiveRoles = snapshotRoles;
                effectiveDeptCode = trimToNull(snapshot.deptCode());
            }
        }

        boolean isCreator = trimToNull(command.creatorUsername()) != null
            && command.creatorUsername().trim().equalsIgnoreCase(username);
        PermissionResult screenCheck = checkScreen(username, effectiveRoles, effectiveDeptCode, screenId, null);
        boolean canReadScreen = screenCheck.allowed() || isCreator || Boolean.TRUE.equals(command.fallbackCanRead());
        if (!canReadScreen) {
            return ScreenScopeDecision.denied("screen_access_denied");
        }

        Map<String, String> orgLabels = loadActiveOrgLabels();
        if (hasAny(effectiveRoles, GLOBAL_ACCESS_ROLES)) {
            String policyVersion = sha256Hex("ALL|" + username.toLowerCase(Locale.ROOT) + "|" + screenId);
            return new ScreenScopeDecision(
                true,
                false,
                "ALL",
                List.of(),
                orgLabels,
                policyVersion,
                "institute_privilege"
            );
        }

        LinkedHashSet<String> deptCodes = new LinkedHashSet<>();
        if (effectiveDeptCode != null) {
            deptCodes.add(effectiveDeptCode);
        }
        List<AssetGrant> activeGrants = grantRepository.findActiveGrantsForUser(
            SCREEN_ASSET_TYPE,
            screenId,
            username,
            safeRoles(effectiveRoles),
            effectiveDeptCode != null ? effectiveDeptCode : "",
            Instant.now()
        );
        boolean hasScreenAllGrant = false;
        for (AssetGrant grant : activeGrants) {
            if ("USER".equalsIgnoreCase(grant.getGranteeType()) || "ROLE".equalsIgnoreCase(grant.getGranteeType())) {
                for (String extra : grant.getExtraDeptCodesList()) {
                    if (extra != null && !extra.isBlank()) {
                        if (isAllDeptsGrantToken(extra)) {
                            hasScreenAllGrant = true;
                        } else {
                            deptCodes.add(extra.trim());
                        }
                    }
                }
            }
        }
        if (command.localExtraDeptCodes() != null) {
            for (String extra : command.localExtraDeptCodes()) {
                if (extra != null && !extra.isBlank()) {
                    if (isAllDeptsGrantToken(extra)) {
                        hasScreenAllGrant = true;
                    } else {
                        deptCodes.add(extra.trim());
                    }
                }
            }
        }
        if (hasScreenAllGrant) {
            String policyVersion = sha256Hex("ALL|SCREEN_GRANT|" + username.toLowerCase(Locale.ROOT) + "|" + screenId);
            return new ScreenScopeDecision(
                true,
                false,
                "ALL",
                List.of(),
                orgLabels,
                policyVersion,
                "screen_all_depts_grant"
            );
        }

        if (deptCodes.isEmpty()) {
            String policyVersion = sha256Hex("NONE|" + username.toLowerCase(Locale.ROOT) + "|" + screenId);
            return new ScreenScopeDecision(
                true,
                false,
                "NONE",
                List.of(),
                Map.of(),
                policyVersion,
                "missing_department_scope"
            );
        }

        List<String> finalCodes = List.copyOf(deptCodes);
        Map<String, String> scopedLabels = new LinkedHashMap<>();
        for (String code : finalCodes) {
            scopedLabels.put(code, resolveOrgLabel(orgLabels, code));
        }
        String policyVersion = sha256Hex(
            "DEPTS|" + username.toLowerCase(Locale.ROOT) + "|" + screenId + "|" + String.join(",", finalCodes)
        );
        return new ScreenScopeDecision(
            true,
            false,
            "DEPTS",
            finalCodes,
            Map.copyOf(scopedLabels),
            policyVersion,
            "department_scoped"
        );
    }

    @Transactional
    public boolean revokeGrant(String assetType, String assetId, Long grantId) {
        if (grantId == null) {
            return false;
        }
        String normalizedAssetType = normalizeAssetType(assetType);
        String normalizedAssetId = trimToNull(assetId);
        return grantRepository.findById(grantId)
            .filter(g -> Objects.equals(normalizedAssetType, g.getAssetType()) && Objects.equals(normalizedAssetId, g.getAssetId()))
            .map(g -> {
                grantRepository.delete(g);
                return true;
            })
            .orElse(false);
    }

    @Transactional
    public int revokeAllGrants(String assetType, String assetId) {
        List<AssetGrant> grants = grantRepository.findByAssetTypeAndAssetId(normalizeAssetType(assetType), assetId);
        if (!grants.isEmpty()) {
            grantRepository.deleteAll(grants);
        }
        return grants.size();
    }

    /**
     * Screens ignore classification, as in 06patch: neither the caller's personnel level nor the
     * screen's own classification decides access; superuser or an active grant does; PUBLIC does not grant access.
     */
    private PermissionResult checkScreen(
        String username,
        List<String> roles,
        String deptCode,
        String assetId,
        String assetClassification
    ) {
        if (hasAny(roles, SUPERUSER_ROLES)) {
            return PermissionResult.allowed("MANAGE", "superuser_override");
        }

        List<AssetGrant> grants = grantRepository.findActiveGrantsForUser(
            SCREEN_ASSET_TYPE,
            assetId,
            username,
            safeRoles(roles),
            deptCode != null ? deptCode : "",
            Instant.now()
        );
        if (grants.isEmpty()) {
            return PermissionResult.denied();
        }

        String highestPermission = grants.stream()
            .map(AssetGrant::getPermission)
            .max(Comparator.comparingInt(p -> PERMISSION_RANK.getOrDefault(p, 0)))
            .orElse("READ");
        return PermissionResult.allowed(highestPermission, "explicit_grant");
    }

    private AccessibleAssetsResult listAccessibleScreenIds(
        String username,
        List<String> roles,
        String deptCode,
        Pageable pageable
    ) {
        if (hasAny(roles, SUPERUSER_ROLES)) {
            Set<String> screenIds = new LinkedHashSet<>();
            if (reportLinkRepository != null) {
                for (BiReportLink link : reportLinkRepository.findEnabledScreensForPermission()) {
                    String id = screenAssetIdFromCode(link.getCode());
                    if (id != null) {
                        screenIds.add(id);
                    }
                }
            }
            return paginateScreenIds(screenIds, pageable, "SUPERUSER_OVERRIDE");
        }

        Set<String> assetIds = new LinkedHashSet<>();

        List<String> grantedIds = grantRepository.findAccessibleAssetIdsByGrant(
            SCREEN_ASSET_TYPE,
            username,
            safeRoles(roles),
            deptCode != null ? deptCode : "",
            Instant.now()
        );
        for (String id : grantedIds) {
            PermissionResult result = checkScreen(username, roles, deptCode, id, null);
            if (result.allowed()) {
                assetIds.add(id);
            }
        }

        return paginateScreenIds(assetIds, pageable, "FILTERED");
    }

    private String screenClassification(String assetId, String fallbackClassification) {
        if (reportLinkRepository != null) {
            Optional<BiReportLink> link = reportLinkRepository.findEnabledScreenByCode(SCREEN_CODE_PREFIX + assetId);
            if (link.isPresent()) {
                String classification = trimToNull(link.orElseThrow().getClassification());
                if (classification != null) {
                    return classification;
                }
            }
        }
        String fallback = trimToNull(fallbackClassification);
        return fallback;
    }

    private AccessibleAssetsResult paginateScreenIds(
        Set<String> assetIds,
        Pageable pageable,
        String scope
    ) {
        List<String> resultList = new ArrayList<>(assetIds);
        int total = resultList.size();
        int offset = (int) pageable.getOffset();
        int size = pageable.getPageSize();
        if (offset >= total) {
            return new AccessibleAssetsResult(List.of(), total, scope);
        }
        return new AccessibleAssetsResult(
            resultList.subList(offset, Math.min(offset + size, total)),
            total,
            scope
        );
    }

    private boolean isClassificationAllowed(String callerLevel, String assetLevel) {
        int assetRank = classificationRank(assetLevel);
        if (assetRank <= 0) {
            return true;
        }
        int callerRank = classificationRank(callerLevel);
        if (callerRank < 0) {
            return false;
        }
        return callerRank >= assetRank;
    }

    /**
     * Rank on the canonical ladder from {@link SecurityLevelCatalog}.
     *
     * <p>The ordering is unchanged (PUBLIC 0 &lt; INTERNAL 1 &lt; SECRET 2 &lt; CONFIDENTIAL 3);
     * only its source moved, so the ladder can no longer drift from the rest of the platform.
     * One behavioural consequence: the previous exact-match lookup did not recognize prefixed
     * values such as {@code DATA_SECRET}, which scored -1 and were let through by the
     * {@code assetRank <= 0} branch in {@link #isClassificationAllowed}. Those values are stored
     * in practice, so they are now ranked properly and actually enforced. Genuinely unknown
     * values still score -1 and keep their previous behaviour.
     */
    private int classificationRank(String level) {
        return SecurityLevelCatalog.dataRank(normalizeToken(level));
    }

    private boolean isPublic(String classification) {
        return "PUBLIC".equalsIgnoreCase(trimToNull(classification));
    }

    private String screenAssetIdFromCode(String code) {
        String text = trimToNull(code);
        if (text == null || !text.toLowerCase(Locale.ROOT).startsWith(SCREEN_CODE_PREFIX)) {
            return null;
        }
        String id = text.substring(SCREEN_CODE_PREFIX.length()).trim();
        return id.isEmpty() ? null : id;
    }

    private String normalizeAssetType(String value) {
        return normalizeToken(value);
    }

    private String normalizePermission(String value) {
        String token = normalizeToken(value);
        if (token == null) {
            return null;
        }
        return switch (token) {
            case "OWNER", "MANAGER", "MANAGE" -> "MANAGE";
            case "VIEWER", "VIEW", "READ" -> "READ";
            case "EDIT" -> "EDIT";
            default -> null;
        };
    }

    private String normalizeAction(String value) {
        String token = normalizeToken(value);
        return token == null ? "READ" : token;
    }

    private String requiredPermission(String action) {
        if (action == null) {
            return null;
        }
        return switch (action) {
            case "READ", "VIEW", "PREVIEW" -> "READ";
            case "EDIT", "UPDATE" -> "EDIT";
            case "PUBLISH", "GRANT", "MANAGE", "ADMIN" -> "MANAGE";
            default -> null;
        };
    }

    private boolean permissionCovers(String grantedPermission, String requiredPermission) {
        return PERMISSION_RANK.getOrDefault(grantedPermission, 0) >= PERMISSION_RANK.getOrDefault(requiredPermission, 0);
    }

    private String classificationDecision(
        String assetType,
        List<String> roles,
        String grantSource,
        String userClassification,
        String assetClassification
    ) {
        if (SCREEN_ASSET_TYPE.equals(assetType)) {
            return "NOT_APPLIED";
        }
        if (hasAny(roles, SUPERUSER_ROLES)) {
            return "SUPERUSER";
        }
        String assetLevel = trimToNull(assetClassification);
        if (assetLevel == null) {
            return "MISSING_ASSET_CLASSIFICATION";
        }
        if ("level_override".equalsIgnoreCase(trimToNull(grantSource))) {
            return "OVERRIDDEN";
        }
        return isClassificationAllowed(userClassification, assetLevel) ? "ALLOWED" : "DENIED";
    }

    private String normalizeToken(String value) {
        String text = trimToNull(value);
        return text == null ? null : text.toUpperCase(Locale.ROOT);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            String text = trimToNull(value);
            if (text != null) {
                return text;
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }

    private List<String> safeRoles(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return List.of(NO_ROLE_PLACEHOLDER);
        }
        Set<String> expanded = new LinkedHashSet<>();
        for (String role : roles) {
            if (role == null || role.isBlank()) {
                continue;
            }
            String trimmed = role.trim();
            String upper = trimmed.toUpperCase(Locale.ROOT);
            expanded.add(trimmed);
            expanded.add(upper);
            if (upper.startsWith("ROLE_") && trimmed.length() > 5) {
                expanded.add(trimmed.substring(5));
                expanded.add(upper.substring(5));
            } else {
                expanded.add("ROLE_" + trimmed);
                expanded.add("ROLE_" + upper);
            }
        }
        return expanded.isEmpty() ? List.of(NO_ROLE_PLACEHOLDER) : List.copyOf(expanded);
    }

    public static final String ALL_DEPTS_GRANT_TOKEN = "__ALL_DEPTS__";

    public static boolean isAllDeptsGrantToken(String raw) {
        if (raw == null) {
            return false;
        }
        String trimmed = raw.trim();
        return "*".equals(trimmed) || ALL_DEPTS_GRANT_TOKEN.equalsIgnoreCase(trimmed);
    }

    private List<String> normalizeExtraDeptCodes(List<String> rawCodes, String assetType, String granteeType) {
        if (rawCodes == null) {
            return null;
        }
        if (rawCodes.isEmpty()) {
            return List.of();
        }
        if (!SCREEN_ASSET_TYPE.equals(assetType)) {
            throw new IllegalArgumentException("extraDeptCodes is only supported on SCREEN grants");
        }
        if (!"USER".equalsIgnoreCase(granteeType) && !"ROLE".equalsIgnoreCase(granteeType)) {
            throw new IllegalArgumentException("extraDeptCodes is only supported on USER or ROLE grants");
        }
        for (String raw : rawCodes) {
            if (isAllDeptsGrantToken(raw)) {
                return List.of(ALL_DEPTS_GRANT_TOKEN);
            }
        }
        Map<String, String> knownOrgs = new LinkedHashMap<>();
        if (directoryGateway == null) {
            throw new IllegalStateException("Organization directory is unavailable");
        }
        collectOrgLabels(directoryGateway.fetchOrgTree(true), knownOrgs);
        Set<String> normalized = new LinkedHashSet<>();
        for (String raw : rawCodes) {
            String code = trimToNull(raw);
            if (code == null) {
                continue;
            }
            if (code.length() > 64 || code.contains(",") || code.contains(";") || code.contains("'") || code.contains("\"")) {
                throw new IllegalArgumentException("invalid department code: " + code);
            }
            String canonical = matchKnownOrgCode(knownOrgs, code);
            if (canonical == null) {
                throw new IllegalArgumentException("unknown department code: " + code);
            }
            normalized.add(canonical);
        }
        return List.copyOf(normalized);
    }

    private Optional<AdminDirectoryGateway.UserAuthSnapshot> loadCachedUserSnapshot(
        String username,
        List<String> sessionRoles,
        String sessionDeptCode
    ) {
        String key = username.toLowerCase(Locale.ROOT);
        Instant now = Instant.now();
        CachedUserSnapshot cached = userSnapshotCache.get(key);
        boolean cacheValid = cached != null && cached.expiresAt().isAfter(now);
        AdminDirectoryGateway.UserAuthSnapshot cachedSnapshot = cacheValid ? cached.snapshot() : null;
        if (cacheValid && (cachedSnapshot == null
            || authContextStaleReason(cachedSnapshot, snapshotRoles(cachedSnapshot), sessionRoles, sessionDeptCode) == null)) {
            return Optional.ofNullable(cachedSnapshot);
        }
        try {
            Optional<AdminDirectoryGateway.UserAuthSnapshot> fetched = directoryGateway.fetchUserAuthSnapshot(username);
            if (fetched.isEmpty() && cachedSnapshot != null) {
                return Optional.of(cachedSnapshot);
            }
            if (userSnapshotCache.size() >= USER_SNAPSHOT_MAX_ENTRIES) {
                userSnapshotCache.clear();
            }
            userSnapshotCache.put(key, new CachedUserSnapshot(fetched.orElse(null), now.plus(USER_SNAPSHOT_TTL)));
            return fetched;
        } catch (AdminGatewayException ex) {
            log.warn("event=screen_scope_snapshot_unavailable username={} message={}", username, ex.getMessage());
            return Optional.ofNullable(cachedSnapshot);
        }
    }

    private static String authContextStaleReason(
        AdminDirectoryGateway.UserAuthSnapshot snapshot,
        List<String> snapshotRoles,
        List<String> sessionRoles,
        String sessionDeptCode
    ) {
        if (!snapshot.active()) {
            return "account_inactive";
        }
        String canonicalDeptCode = trimToNull(snapshot.deptCode());
        boolean matchesLegacyDept = canonicalDeptCode != null && sessionDeptCode != null
            && sessionDeptCode.equals(snapshot.legacyDeptCode());
        // 登录态部门来自账号自身的部门属性。账号部门未变时（含部门已停用、挂在根组织、
        // 账号无部门而由人员档案补位），重新登录拿到的仍是同一部门，不能判为变更，否则会反复踢回登录页。
        boolean matchesAccountDept = equalsIgnoreCaseNullable(sessionDeptCode, trimToNull(snapshot.accountDeptCode()));
        if (!equalsIgnoreCaseNullable(sessionDeptCode, canonicalDeptCode) && !matchesLegacyDept && !matchesAccountDept) {
            return "dept_changed";
        }
        return hasDowngradedGovernanceRole(sessionRoles, snapshotRoles) ? "role_downgraded" : null;
    }

    /** 快照只有原始角色名，补上与登录时相同的标准角色后再比对和放行。 */
    private static List<String> snapshotRoles(AdminDirectoryGateway.UserAuthSnapshot snapshot) {
        return GovernanceRoleAliases.withCanonicalRoles(normalizeRoleTokens(snapshot.roles()));
    }

    /** 撤销失败时直接报错：会话仍有效时跳转登录页会被自动恢复登录，再回到大屏形成循环。 */
    private void revokeStaleUserSession(String username) {
        userSnapshotCache.remove(username.toLowerCase(Locale.ROOT));
        if (sessionRegistry != null) {
            sessionRegistry.invalidateByUsername(username);
        }
    }

    private Map<String, String> loadActiveOrgLabels() {
        if (directoryGateway == null) {
            return Map.of();
        }
        Instant now = Instant.now();
        CachedOrgLabels local = cachedOrgLabels;
        if (local != null && local.expiresAt().isAfter(now)) {
            return local.labels();
        }
        try {
            List<AdminDirectoryGateway.OrgNode> tree = directoryGateway.fetchOrgTreeReadOnly();
            Map<String, String> labels = new LinkedHashMap<>();
            collectOrgLabels(tree, labels);
            Map<String, String> immutable = Map.copyOf(labels);
            cachedOrgLabels = new CachedOrgLabels(immutable, now.plus(ORG_LABELS_TTL));
            return immutable;
        } catch (RuntimeException ex) {
            log.debug("Failed to load org labels for screen scope: {}", ex.getMessage());
            return local != null ? local.labels() : Map.of();
        }
    }

    private static void collectOrgLabels(List<AdminDirectoryGateway.OrgNode> nodes, Map<String, String> out) {
        if (nodes == null) {
            return;
        }
        for (AdminDirectoryGateway.OrgNode node : nodes) {
            if (node == null) {
                continue;
            }
            if (!Boolean.TRUE.equals(node.getIsRoot()) && !Boolean.TRUE.equals(node.getDisabled())) {
                String code = trimToNull(node.getDeptCode());
                if (code == null && node.getId() != null) {
                    code = String.valueOf(node.getId());
                }
                String name = trimToNull(node.getName());
                if (code != null) {
                    out.putIfAbsent(code, name != null ? name : code);
                }
            }
            collectOrgLabels(node.getChildren(), out);
        }
    }

    private static String matchKnownOrgCode(Map<String, String> knownOrgs, String candidate) {
        if (knownOrgs.containsKey(candidate)) {
            return candidate;
        }
        for (String code : knownOrgs.keySet()) {
            if (code.equalsIgnoreCase(candidate)) {
                return code;
            }
        }
        return null;
    }

    private static String resolveOrgLabel(Map<String, String> knownOrgs, String code) {
        String exact = knownOrgs.get(code);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, String> entry : knownOrgs.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(code)) {
                return entry.getValue();
            }
        }
        return code;
    }

    private static List<String> normalizeRoleTokens(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return List.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String role : roles) {
            String text = trimToNull(role);
            if (text == null) {
                continue;
            }
            String upper = text.replace('-', '_').replace(' ', '_').toUpperCase(Locale.ROOT);
            normalized.add(upper.startsWith("ROLE_") ? upper : "ROLE_" + upper);
        }
        return List.copyOf(normalized);
    }

    private static boolean hasDowngradedGovernanceRole(List<String> sessionRoles, List<String> snapshotRoles) {
        if (sessionRoles == null || sessionRoles.isEmpty()) {
            return false;
        }
        Set<String> currentSet = new HashSet<>(snapshotRoles == null ? List.of() : snapshotRoles);
        for (String role : sessionRoles) {
            if (PRIVILEGED_GOVERNANCE_ROLES.contains(role) && !currentSet.contains(role)) {
                return true;
            }
        }
        return false;
    }

    private static boolean equalsIgnoreCaseNullable(String a, String b) {
        if (a == null && b == null) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.equalsIgnoreCase(b);
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private record CachedUserSnapshot(AdminDirectoryGateway.UserAuthSnapshot snapshot, Instant expiresAt) {}
    private record CachedOrgLabels(Map<String, String> labels, Instant expiresAt) {}

    private static boolean hasAny(List<String> userRoles, Set<String> targetRoles) {
        if (userRoles == null || userRoles.isEmpty()) {
            return false;
        }
        for (String role : userRoles) {
            if (targetRoles.contains(role)) {
                return true;
            }
        }
        return false;
    }

    // --- Inner records ---

    public record PermissionResult(boolean allowed, String permission, String reason) {
        public static PermissionResult allowed(String permission, String reason) {
            return new PermissionResult(true, permission, reason);
        }
        public static PermissionResult denied() {
            return new PermissionResult(false, null, "denied");
        }
        public static PermissionResult denied(String reason) {
            return new PermissionResult(false, null, reason);
        }
    }

    public record AssetRef(String type, String id) {}

    public record PermissionCheckCommand(
        String username,
        List<String> userRoles,
        String userDeptCode,
        String userClassification,
        String assetType,
        String assetId,
        String assetKey,
        String action,
        String assetClassification
    ) {}

    public record PermissionDecision(
        boolean allowed,
        String permission,
        String reason,
        String requiredPermission,
        String action,
        String assetType,
        String assetId,
        String assetKey,
        String classificationDecision,
        String grantSource,
        String reasonCode,
        String reasonDetail,
        String suggestedRemediation,
        Instant deniedAt
    ) {
        public PermissionDecision(
            boolean allowed,
            String permission,
            String reason,
            String requiredPermission,
            String action,
            String assetType,
            String assetId,
            String assetKey,
            String classificationDecision,
            String grantSource
        ) {
            this(
                allowed,
                permission,
                reason,
                requiredPermission,
                action,
                assetType,
                assetId,
                assetKey,
                classificationDecision,
                grantSource,
                allowed ? "ALLOWED" : reasonCodeFor(reason),
                allowed ? reason : reasonDetailFor(reason, action, permission, requiredPermission, classificationDecision),
                allowed ? null : suggestedRemediationFor(reason),
                allowed ? null : Instant.now()
            );
        }

        public static PermissionDecision allowed(
            String assetType,
            String assetId,
            String assetKey,
            String action,
            String permission,
            String requiredPermission,
            String reason,
            String classificationDecision,
            String grantSource
        ) {
            return new PermissionDecision(
                true,
                permission,
                reason,
                requiredPermission,
                action,
                assetType,
                assetId,
                assetKey,
                classificationDecision,
                grantSource,
                "ALLOWED",
                reason,
                null,
                null
            );
        }

        public static PermissionDecision denied(
            String assetType,
            String assetId,
            String assetKey,
            String action,
            String permission,
            String requiredPermission,
            String reason,
            String classificationDecision,
            String grantSource
        ) {
            return denied(
                assetType,
                assetId,
                assetKey,
                action,
                permission,
                requiredPermission,
                reason,
                classificationDecision,
                grantSource,
                null,
                null
            );
        }

        public static PermissionDecision denied(
            String assetType,
            String assetId,
            String assetKey,
            String action,
            String permission,
            String requiredPermission,
            String reason,
            String classificationDecision,
            String grantSource,
            String reasonDetail,
            String suggestedRemediation
        ) {
            return new PermissionDecision(
                false,
                permission,
                reason,
                requiredPermission,
                action,
                assetType,
                assetId,
                assetKey,
                classificationDecision,
                grantSource,
                reasonCodeFor(reason),
                firstNonBlank(reasonDetail, reasonDetailFor(reason, action, permission, requiredPermission, classificationDecision)),
                firstNonBlank(suggestedRemediation, suggestedRemediationFor(reason)),
                Instant.now()
            );
        }

        private static String reasonCodeFor(String reason) {
            String normalized = reason == null ? "" : reason.trim().toLowerCase(Locale.ROOT);
            return switch (normalized) {
                case "request_required", "asset_required" -> "INVALID_REQUEST";
                case "unsupported_action" -> "UNSUPPORTED_ACTION";
                case "classification_required" -> "CLASSIFICATION_REQUIRED";
                case "classification_denied" -> "CLASSIFICATION_MISMATCH";
                case "insufficient_permission" -> "INSUFFICIENT_PERMISSION";
                case "denied", "missing_grant", "no_grant" -> "NO_GRANT";
                default -> "PERMISSION_DENIED";
            };
        }

        private static String reasonDetailFor(
            String reason,
            String action,
            String permission,
            String requiredPermission,
            String classificationDecision
        ) {
            String normalized = reason == null ? "" : reason.trim().toLowerCase(Locale.ROOT);
            return switch (normalized) {
                case "request_required" -> "Permission check request is required.";
                case "asset_required" -> "Asset type and asset id or key are required for the permission check.";
                case "unsupported_action" -> "Action " + firstNonBlank(action, "<unknown>") + " is not supported by the asset permission contract.";
                case "classification_required" -> "Asset classification is required before applying protected data access.";
                case "classification_denied" -> "User classification is lower than the asset classification.";
                case "insufficient_permission" -> "Action " + firstNonBlank(action, "<unknown>") + " requires " +
                firstNonBlank(requiredPermission, "<unknown>") + " but current permission is " + firstNonBlank(permission, "<none>") + ".";
                case "denied", "missing_grant", "no_grant" -> "No active grant covers this asset for the requested user, roles, or department.";
                default -> "Permission decision was denied by platform policy: " + firstNonBlank(reason, "unknown") +
                ", classification decision=" + firstNonBlank(classificationDecision, "NOT_APPLIED") + ".";
            };
        }

        private static String suggestedRemediationFor(String reason) {
            String normalized = reason == null ? "" : reason.trim().toLowerCase(Locale.ROOT);
            return switch (normalized) {
                case "request_required" -> "Retry with a complete permission check request.";
                case "asset_required" -> "Resolve the platform asset identity and retry with asset type plus id or key.";
                case "unsupported_action" -> "Use a supported action or extend the platform permission action matrix first.";
                case "classification_required" -> "Set the asset classification in platform governance metadata.";
                case "classification_denied" -> "Request a classification review or use a lower-sensitivity asset.";
                case "insufficient_permission" -> "Request or grant the required platform asset permission.";
                case "denied", "missing_grant", "no_grant" -> "Create or approve a platform asset grant for the target principal.";
                default -> "Review the platform asset permission policy and grant configuration.";
            };
        }
    }

    public record GrantCommand(
        String assetType,
        String assetId,
        String granteeType,
        String granteeId,
        String permission,
        Boolean levelOverride,
        Instant validFrom,
        Instant validTo,
        String grantReason,
        String grantedBy,
        List<String> extraDeptCodes,
        Boolean mergeExtraDepts
    ) {
        public GrantCommand(
            String assetType,
            String assetId,
            String granteeType,
            String granteeId,
            String permission,
            Boolean levelOverride,
            Instant validFrom,
            Instant validTo,
            String grantReason,
            String grantedBy
        ) {
            this(
                assetType,
                assetId,
                granteeType,
                granteeId,
                permission,
                levelOverride,
                validFrom,
                validTo,
                grantReason,
                grantedBy,
                null,
                false
            );
        }
    }

    public record ScreenScopeCommand(
        String username,
        List<String> userRoles,
        String userDeptCode,
        String screenId,
        String creatorUsername,
        Boolean fallbackCanRead,
        List<String> localExtraDeptCodes
    ) {}

    public record ScreenScopeDecision(
        boolean screenReadAllowed,
        boolean authContextStale,
        String scope,
        List<String> deptCodes,
        Map<String, String> deptLabels,
        String policyVersion,
        String reason
    ) {
        public static ScreenScopeDecision denied(String reason) {
            return new ScreenScopeDecision(false, false, "NONE", List.of(), Map.of(), "", reason);
        }

        public static ScreenScopeDecision stale(String reason) {
            return new ScreenScopeDecision(false, true, "NONE", List.of(), Map.of(), "", reason);
        }
    }

    public record AccessibleAssetsResult(List<String> assetIds, long total, String scope) {
        public static AccessibleAssetsResult all() {
            return new AccessibleAssetsResult(List.of(), 0, "ALL");
        }
    }
}
