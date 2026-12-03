package com.yuzhi.dts.admin.service.personnel;

import com.yuzhi.dts.admin.config.MdmGatewayProperties;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.service.dept.DepartmentAuthorityResolver;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakGroupDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import com.yuzhi.dts.admin.service.dto.personnel.PersonnelPayload;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 封装「按 PersonnelPayload 在 Keycloak 中创建/更新 user」的直写流程。
 * 只负责 Keycloak 侧写入 + 返回 keycloakUserId，不管本地表。
 */
@Service
public class KeycloakUserProvisioningService {

    private static final Logger LOG = LoggerFactory.getLogger(KeycloakUserProvisioningService.class);
    private static final String RANDOM_PASSWORD_PREFIX = "mdm$";

    private final KeycloakAdminClient keycloakAdminClient;
    private final KeycloakAuthService keycloakAuthService;
    private final OrganizationRepository organizationRepository;
    private final MdmGatewayProperties mdmGatewayProperties;
    private final DepartmentAuthorityResolver departmentAuthorityResolver;
    private final String managementClientId;
    private final String managementClientSecret;

    public KeycloakUserProvisioningService(
        KeycloakAdminClient keycloakAdminClient,
        KeycloakAuthService keycloakAuthService,
        OrganizationRepository organizationRepository,
        MdmGatewayProperties mdmGatewayProperties,
        String managementClientId,
        String managementClientSecret
    ) {
        this(
            keycloakAdminClient,
            keycloakAuthService,
            organizationRepository,
            mdmGatewayProperties,
            new DepartmentAuthorityResolver(organizationRepository),
            managementClientId,
            managementClientSecret
        );
    }

    @Autowired
    public KeycloakUserProvisioningService(
        KeycloakAdminClient keycloakAdminClient,
        KeycloakAuthService keycloakAuthService,
        OrganizationRepository organizationRepository,
        MdmGatewayProperties mdmGatewayProperties,
        DepartmentAuthorityResolver departmentAuthorityResolver,
        @Value("${dts.keycloak.admin-client-id:${OAUTH2_ADMIN_CLIENT_ID:}}") String managementClientId,
        @Value("${dts.keycloak.admin-client-secret:${OAUTH2_ADMIN_CLIENT_SECRET:}}") String managementClientSecret
    ) {
        this.keycloakAdminClient = keycloakAdminClient;
        this.keycloakAuthService = keycloakAuthService;
        this.organizationRepository = organizationRepository;
        this.mdmGatewayProperties = mdmGatewayProperties;
        this.departmentAuthorityResolver =
            departmentAuthorityResolver != null ? departmentAuthorityResolver : new DepartmentAuthorityResolver(organizationRepository);
        this.managementClientId = managementClientId == null ? "" : managementClientId.trim();
        this.managementClientSecret = managementClientSecret == null ? "" : managementClientSecret.trim();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ProvisionResult provision(PersonnelPayload payload, String keycloakUsername) {
        return provision(payload, keycloakUsername, true);
    }

    /**
     * Provisions or updates non-department attributes when the caller does NOT hold department
     * maintenance authority (e.g. MDM disabled or unknown status under P2/D36).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProvisionResult provisionWithoutDepartmentChange(PersonnelPayload payload, String keycloakUsername) {
        return provision(payload, keycloakUsername, false);
    }

    /**
     * 创建或更新 Keycloak 用户，并按部门维护权决定是否对齐部门属性与部门组。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProvisionResult provision(PersonnelPayload payload, String keycloakUsername, boolean allowDepartmentWrite) {
        return provision(payload, keycloakUsername, allowDepartmentWrite, false);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ProvisionResult provisionAuthorityPerson(PersonnelPayload payload, String keycloakUsername) {
        return provision(payload, keycloakUsername, true, true);
    }

    private ProvisionResult provision(PersonnelPayload payload, String keycloakUsername, boolean allowDepartmentWrite, boolean strictGroupSync) {
        String username = StringUtils.trimToNull(keycloakUsername);
        if (username == null) {
            username = firstNonBlank(payload.account(), payload.personCode());
        }
        if (StringUtils.isBlank(username)) {
            throw new PersonnelImportException("无法确定 username：account/personCode 均为空");
        }
        String token = resolveManagementToken();
        if (token == null) {
            throw new PersonnelImportException("Keycloak management token 不可用");
        }
        Map<String, List<String>> desiredAttrs = new LinkedHashMap<>(KeycloakUserAttributesMapper.toAttributes(payload));
        OrganizationNode resolvedTargetOrg = null;
        if (allowDepartmentWrite && StringUtils.isNotBlank(payload.deptCode())) {
            DepartmentAuthorityResolver.ResolutionResult deptRes = departmentAuthorityResolver.resolve(payload.deptCode(), false);
            if (deptRes.isConflict()) {
                throw new PersonnelImportException(deptRes.errorCode() + ": " + deptRes.message());
            }
            if (deptRes.isResolved()) {
                resolvedTargetOrg = deptRes.organization();
                if (StringUtils.isNotBlank(deptRes.canonicalCode())) {
                    desiredAttrs.put("dept_code", List.of(deptRes.canonicalCode()));
                }
                if (resolvedTargetOrg != null && StringUtils.isNotBlank(resolvedTargetOrg.getName())) {
                    desiredAttrs.put("dept_name", List.of(resolvedTargetOrg.getName().trim()));
                }
            }
        }

        var existingOpt = keycloakAdminClient.findByUsernameStrict(username, token);
        boolean preexisting = existingOpt.isPresent();
        String keycloakUserId;
        Boolean keycloakEnabled;
        if (existingOpt.isPresent()) {
            KeycloakUserDTO existing = existingOpt.orElseThrow();
            keycloakEnabled = existing.getEnabled();
            Map<String, List<String>> mergedAttrs = mergeManagedAttributes(existing.getAttributes(), desiredAttrs, allowDepartmentWrite);
            boolean dirty = false;
            if (!StringUtils.equals(existing.getFullName(), payload.fullName())) {
                existing.setFullName(payload.fullName());
                dirty = true;
            }
            if (!attributesEqual(existing.getAttributes(), mergedAttrs)) {
                existing.setAttributes(mergedAttrs);
                dirty = true;
            }
            if (dirty) {
                keycloakAdminClient.updateUser(existing.getId(), existing, token);
            }
            keycloakUserId = existing.getId();
        } else {
            KeycloakUserDTO dto = new KeycloakUserDTO();
            dto.setUsername(username);
            dto.setFullName(payload.fullName());
            // MDM 新建的账号一律先禁用，由管理员在 DTS 中核对后启用（走现有审批）。
            // 院级状态（status）只同步到 mdm_enabled 供查看，不决定能否登录。
            dto.setEnabled(false);
            keycloakEnabled = Boolean.FALSE;
            dto.setEmailVerified(false);
            dto.setAttributes(desiredAttrs);
            KeycloakUserDTO created = keycloakAdminClient.createUser(dto, token);
            keycloakUserId = created != null && StringUtils.isNotBlank(created.getId()) ? created.getId() : dto.getId();
            if (StringUtils.isBlank(keycloakUserId)) {
                throw new PersonnelImportException("Keycloak 返回的 user id 为空，无法确定 " + username + " 的 keycloakUserId");
            }
            if (mdmGatewayProperties != null && mdmGatewayProperties.isAutoProvisionEnableLogin()) {
                String pwd = RANDOM_PASSWORD_PREFIX + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
                try {
                    keycloakAdminClient.resetPassword(keycloakUserId, pwd, true, token);
                } catch (Exception ex) {
                    LOG.warn("set temp password failed for user {}: {}", username, ex.getMessage());
                }
            }
        }
        assignBaseRoles(keycloakUserId, token);
        List<String> groupPaths = allowDepartmentWrite
            ? syncDeptGroup(keycloakUserId, payload, resolvedTargetOrg, token, preexisting, strictGroupSync)
            : null;
        if (strictGroupSync && StringUtils.isNotBlank(payload.deptCode()) && groupPaths == null) {
            throw new PersonnelImportException("人员的 Keycloak 部门组同步未完成");
        }
        return new ProvisionResult(keycloakUserId, groupPaths, !preexisting, keycloakEnabled);
    }

    /**
     * Merges source-managed attributes into existing Keycloak attributes rather than wholesale replacement (F10/S1/T03).
     * Preserves DTS-managed attributes and only updates department attributes when {@code allowDepartmentWrite} is true.
     */
    private Map<String, List<String>> mergeManagedAttributes(
        Map<String, List<String>> existingAttrs,
        Map<String, List<String>> desiredAttrs,
        boolean allowDepartmentWrite
    ) {
        Map<String, List<String>> merged = new LinkedHashMap<>();
        if (existingAttrs != null) {
            merged.putAll(existingAttrs);
        }
        if (desiredAttrs != null) {
            desiredAttrs.forEach((key, value) -> {
                if (!allowDepartmentWrite && isDepartmentAttributeKey(key)) {
                    return;
                }
                merged.put(key, value);
            });
        }
        return merged;
    }

    private static boolean isDepartmentAttributeKey(String key) {
        return "dept_code".equalsIgnoreCase(key) || "dept_name".equalsIgnoreCase(key) || "dept_path".equalsIgnoreCase(key)
            || "deptCode".equalsIgnoreCase(key) || "deptName".equalsIgnoreCase(key);
    }

    /**
     * {@link #provision(PersonnelPayload)} 的返回值。
     *
     * @param keycloakUserId Keycloak 侧的 user id
     * @param groupPaths     部门组同步后该用户在 Keycloak 中的完整组路径（含非部门组）；
     *                       未能确定时为 {@code null}，调用方不应改动已有快照
     * @param created        本次调用新建了 Keycloak 用户（新建用户默认禁用）
     * @param enabled        Keycloak 中该账号当前的启用状态；未知时为 {@code null}
     */
    public record ProvisionResult(String keycloakUserId, List<String> groupPaths, boolean created, Boolean enabled) {}

    private boolean attributesEqual(Map<String, List<String>> left, Map<String, List<String>> right) {
        return normalizeAttributes(left).equals(normalizeAttributes(right));
    }

    private Map<String, List<String>> normalizeAttributes(Map<String, List<String>> source) {
        if (source == null) {
            return Map.of();
        }
        Map<String, List<String>> normalized = new HashMap<>();
        source.forEach((k, v) -> {
            List<String> vals = v == null
                ? List.of()
                : v.stream().filter(Objects::nonNull).map(String::valueOf).map(StringUtils::trimToEmpty).sorted().toList();
            normalized.put(k, vals);
        });
        return normalized;
    }

    private void assignBaseRoles(String userId, String token) {
        if (userId == null || token == null || mdmGatewayProperties == null) {
            return;
        }
        String rolesCsv = mdmGatewayProperties.getAutoProvisionRoles();
        if (StringUtils.isBlank(rolesCsv)) {
            return;
        }
        List<String> roles = Arrays.stream(rolesCsv.split(",")).map(String::trim).filter(StringUtils::isNotBlank).toList();
        if (roles.isEmpty()) {
            return;
        }
        try {
            keycloakAdminClient.addRealmRolesToUser(userId, roles, token);
        } catch (Exception ex) {
            LOG.warn("assign base roles failed for user {} roles={} reason={}", userId, roles, ex.getMessage());
        }
    }

    /**
     * 把用户对齐到 payload 指定的部门组：先摘掉其它部门组，再挂到目标组。
     *
     * <p>此前这里只调 {@code addUserToGroup}，人员调岗后会同时留在新旧两个部门组下，
     * 既让页面部门显示错乱，也放大了按部门授权的数据可见范围。
     *
     * <p>只摘除能在 {@code organization_node} 里按 keycloakGroupId 反查到的组，
     * 即「本系统认定的部门组」；专项组、权限组等非部门组一律不动。
     *
     * @param preexisting 该用户在本次调用前就已存在于 Keycloak；为 {@code false} 时（刚创建）
     *                    不可能挂着旧部门组，跳过清理以省掉一次 listUserGroups 远程调用
     * @return 同步后该用户的完整组路径（保留非部门组）；无法确定时返回 {@code null}
     */
    private List<String> syncDeptGroup(
        String userId,
        PersonnelPayload payload,
        OrganizationNode preResolvedOrg,
        String token,
        boolean preexisting,
        boolean strictGroupSync
    ) {
        if (userId == null || token == null) {
            return null;
        }
        String deptCode = payload.deptCode();
        if (StringUtils.isBlank(deptCode) && preResolvedOrg == null) {
            return null;
        }
        OrganizationNode node = preResolvedOrg;
        if (node == null) {
            DepartmentAuthorityResolver.ResolutionResult res = departmentAuthorityResolver.resolve(deptCode, false);
            if (!res.isResolved() || res.organization() == null) {
                LOG.warn("dept {} not resolved ({}); user {} dept group unchanged", deptCode, res.status(), userId);
                return null;
            }
            node = res.organization();
        }
        OrganizationNode targetNode = node;
        String groupPath = buildGroupPath(targetNode);
        String groupId = targetNode.getKeycloakGroupId();
        if (StringUtils.isBlank(groupId)) {
            if (StringUtils.isBlank(groupPath)) {
                groupPath = buildGroupPathFromRepository(targetNode);
            }
            if (StringUtils.isNotBlank(groupPath)) {
                String resolvedPath = groupPath;
                keycloakAdminClient
                    .findGroupByPath(resolvedPath, token)
                    .ifPresent(found -> {
                        targetNode.setKeycloakGroupId(found.getId());
                        organizationRepository.save(targetNode);
                    });
                groupId = targetNode.getKeycloakGroupId();
            }
        }
        if (StringUtils.isBlank(groupId)) {
            LOG.warn("dept {} has no Keycloak group id; user {} not bound to group", deptCode, userId);
            return null;
        }
        if (StringUtils.isBlank(groupPath)) {
            groupPath = buildGroupPathFromRepository(targetNode);
        }
        List<KeycloakGroupDTO> remaining = preexisting ? removeStaleDeptGroups(userId, groupId, token, strictGroupSync) : List.of();
        try {
            keycloakAdminClient.addUserToGroup(userId, groupId, token);
        } catch (RuntimeException ex) {
            if (strictGroupSync) throw ex;
            LOG.warn("bind user {} to dept {} group failed: {}", userId, deptCode, ex.getMessage());
            return null;
        }
        if (remaining == null) {
            // 取不到原有组列表时，无法给出完整组路径，调用方保持快照不变。
            return null;
        }
        List<String> paths = new java.util.ArrayList<>();
        boolean targetListed = false;
        for (KeycloakGroupDTO group : remaining) {
            if (StringUtils.equals(group.getId(), groupId)) {
                targetListed = true;
            }
            if (StringUtils.isNotBlank(group.getPath())) {
                paths.add(group.getPath());
            }
        }
        if (!targetListed) {
            if (StringUtils.isBlank(groupPath)) {
                return null;
            }
            paths.add(groupPath);
        }
        return paths;
    }

    /**
     * 摘除用户当前挂着的、除 {@code keepGroupId} 以外的所有部门组。
     *
     * @return 清理后仍保留的组（含非部门组、摘除失败的部门组及目标组）；取不到组列表时返回 {@code null}
     */
    private List<KeycloakGroupDTO> removeStaleDeptGroups(String userId, String keepGroupId, String token, boolean strictGroupSync) {
        List<KeycloakGroupDTO> current;
        try {
            current = keycloakAdminClient.listUserGroups(userId, token);
        } catch (RuntimeException ex) {
            if (strictGroupSync) throw ex;
            LOG.warn("list groups for user {} failed, skip stale dept group cleanup: {}", userId, ex.getMessage());
            return null;
        }
        List<KeycloakGroupDTO> remaining = new java.util.ArrayList<>();
        if (current == null) {
            return strictGroupSync ? null : remaining;
        }
        for (KeycloakGroupDTO group : current) {
            if (group == null || StringUtils.isBlank(group.getId())) {
                continue;
            }
            // 只有能反查到组织节点的组才是部门组；其余（专项组、权限组等）不属于 MDM 管辖范围。
            boolean staleDept =
                !StringUtils.equals(group.getId(), keepGroupId) && organizationRepository.findByKeycloakGroupId(group.getId()).isPresent();
            if (!staleDept) {
                remaining.add(group);
                continue;
            }
            try {
                keycloakAdminClient.removeUserFromGroup(userId, group.getId(), token);
                LOG.info("removed user {} from stale dept group {} ({})", userId, group.getId(), group.getPath());
            } catch (RuntimeException ex) {
                if (strictGroupSync) throw ex;
                LOG.warn("remove user {} from stale dept group {} failed: {}", userId, group.getId(), ex.getMessage());
                remaining.add(group);
            }
        }
        return remaining;
    }

    private String buildGroupPath(OrganizationNode node) {
        if (node == null) {
            return null;
        }
        List<String> segments = new java.util.ArrayList<>();
        OrganizationNode cursor = node;
        while (cursor != null) {
            String name = StringUtils.trimToNull(cursor.getName());
            if (name != null) {
                segments.add(0, name);
            }
            cursor = cursor.getParent();
        }
        if (segments.isEmpty()) {
            return null;
        }
        return "/" + String.join("/", segments);
    }

    /**
     * 当 JPA 未加载 parent 时，使用递归 CTE 一次性拉回整条祖先链，避免之前
     * 每层都 {@code findFirstByDeptCodeIgnoreCase(...)} 造成的 N+1 查询。
     * 1000 条人员导入、最坏每人部门 20 层祖先 → 从 20,000 次 SELECT 降到 1000 次。
     *
     * <p>CTE 返回按 depth DESC 排序（根节点在前，目标节点在后），因此可以直接
     * 顺序拼接 segment，无需再反转。
     */
    private String buildGroupPathFromRepository(OrganizationNode node) {
        if (node == null) {
            return null;
        }
        String deptCode = StringUtils.trimToNull(node.getDeptCode());
        if (deptCode == null) {
            // 没有 deptCode 无法走 CTE，退化到只用当前节点名构造单段路径。
            String name = StringUtils.trimToNull(node.getName());
            return name == null ? null : "/" + name;
        }
        List<Object[]> rows = organizationRepository.findAncestorChainByDeptCode(deptCode);
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        List<String> segments = new java.util.ArrayList<>(rows.size());
        for (Object[] row : rows) {
            // row layout: [id, dept_code, parent_id, name]
            String name = row.length > 3 ? StringUtils.trimToNull(Objects.toString(row[3], null)) : null;
            if (name != null) {
                segments.add(name);
            }
        }
        if (segments.isEmpty()) {
            return null;
        }
        return "/" + String.join("/", segments);
    }

    private String resolveManagementToken() {
        if (StringUtils.isBlank(managementClientId)) {
            LOG.warn("skip keycloak auto-provision: management clientId missing");
            return null;
        }
        try {
            return keycloakAuthService.obtainClientCredentialsToken(managementClientId, managementClientSecret).accessToken();
        } catch (Exception ex) {
            LOG.warn("obtain service token failed: {}", ex.getMessage());
            return null;
        }
    }

    private String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (StringUtils.isNotBlank(v)) return v.trim();
        }
        return null;
    }
}
