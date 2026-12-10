package com.yuzhi.dts.admin.service;

import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.config.MdmGatewayProperties;
import com.yuzhi.dts.admin.security.SecurityUtils;
import com.yuzhi.dts.admin.service.dept.DepartmentAuthorityResolver;
import com.yuzhi.dts.admin.service.dept.DepartmentCodeException;
import com.yuzhi.dts.admin.service.dept.DepartmentCodePolicy;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakGroupDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import com.yuzhi.dts.admin.service.openmdm.MdmAuthorityWriteClient;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class OrganizationService {

    private static final Logger LOG = LoggerFactory.getLogger(OrganizationService.class);

    private static final Duration PROVISIONING_RETRY_BACKOFF = Duration.ofSeconds(30);

    private final OrganizationRepository repository;
    private final AdminKeycloakUserRepository adminKeycloakUserRepository;
    private final KeycloakAdminClient keycloakAdminClient;
    private final KeycloakAuthService keycloakAuthService;
    private final String managementClientId;
    private final String managementClientSecret;
    private final boolean groupProvisioningEnabled;
    private final String defaultRootName;
    private final String defaultUnassignedName;
    private final String defaultUnassignedDescription;
    private final String defaultUnassignedDataLevel;
    private final MdmGatewayProperties mdmGatewayProperties;
    private final DepartmentAuthorityResolver departmentAuthorityResolver;
    private final AtomicLong provisioningRetryAfter = new AtomicLong(0L);
    private final AtomicBoolean resyncPending = new AtomicBoolean(false);
    private MdmAuthorityWriteClient mdmAuthorityWriteClient;

    public OrganizationService(
        OrganizationRepository repository,
        AdminKeycloakUserRepository adminKeycloakUserRepository,
        KeycloakAdminClient keycloakAdminClient,
        KeycloakAuthService keycloakAuthService,
        String managementClientId,
        String managementClientSecret,
        boolean groupProvisioningEnabled,
        String defaultRootName,
        String defaultUnassignedName,
        String defaultUnassignedDescription,
        String defaultUnassignedDataLevel,
        MdmGatewayProperties mdmGatewayProperties
    ) {
        this(
            repository,
            adminKeycloakUserRepository,
            keycloakAdminClient,
            keycloakAuthService,
            managementClientId,
            managementClientSecret,
            groupProvisioningEnabled,
            defaultRootName,
            defaultUnassignedName,
            defaultUnassignedDescription,
            defaultUnassignedDataLevel,
            mdmGatewayProperties,
            new DepartmentAuthorityResolver(repository)
        );
    }

    @Autowired
    public OrganizationService(
        OrganizationRepository repository,
        AdminKeycloakUserRepository adminKeycloakUserRepository,
        KeycloakAdminClient keycloakAdminClient,
        KeycloakAuthService keycloakAuthService,
        @Value("${dts.keycloak.admin-client-id:${OAUTH2_ADMIN_CLIENT_ID:}}") String managementClientId,
        @Value("${dts.keycloak.admin-client-secret:${OAUTH2_ADMIN_CLIENT_SECRET:}}") String managementClientSecret,
        @Value("${dts.keycloak.group-provisioning-enabled:false}") boolean groupProvisioningEnabled,
        @Value("${dts.organization.default-root-name:}") String defaultRootName,
        @Value("${dts.organization.unassigned-name:}") String defaultUnassignedName,
        @Value("${dts.organization.unassigned-description:}") String defaultUnassignedDescription,
        @Value("${dts.organization.unassigned-data-level:}") String defaultUnassignedDataLevel,
        MdmGatewayProperties mdmGatewayProperties,
        DepartmentAuthorityResolver departmentAuthorityResolver
    ) {
        this.repository = repository;
        this.adminKeycloakUserRepository = adminKeycloakUserRepository;
        this.keycloakAdminClient = keycloakAdminClient;
        this.keycloakAuthService = keycloakAuthService;
        this.managementClientId = managementClientId == null ? "" : managementClientId.trim();
        this.managementClientSecret = managementClientSecret == null ? "" : managementClientSecret.trim();
        this.groupProvisioningEnabled =
            groupProvisioningEnabled || (mdmGatewayProperties != null && mdmGatewayProperties.isAutoProvisionUsers());
        this.defaultRootName = StringUtils.trimToEmpty(defaultRootName);
        this.defaultUnassignedName = StringUtils.trimToEmpty(defaultUnassignedName);
        this.defaultUnassignedDescription = StringUtils.trimToEmpty(defaultUnassignedDescription);
        this.defaultUnassignedDataLevel = normalizeDataLevel(defaultUnassignedDataLevel);
        this.mdmGatewayProperties = mdmGatewayProperties;
        this.departmentAuthorityResolver =
            departmentAuthorityResolver != null ? departmentAuthorityResolver : new DepartmentAuthorityResolver(repository);
    }

    @Autowired(required = false)
    public void setMdmAuthorityWriteClient(MdmAuthorityWriteClient mdmAuthorityWriteClient) {
        this.mdmAuthorityWriteClient = mdmAuthorityWriteClient;
    }

    private boolean isMdmWriteRoutingActive() {
        return mdmAuthorityWriteClient != null && mdmAuthorityWriteClient.isWriteRoutingActive();
    }

    public List<OrganizationNode> findTree() {
        List<OrganizationNode> roots = repository.findByParentIsNullOrderByIdAsc();
        roots.forEach(this::touch);
        return roots;
    }

    public Optional<OrganizationNode> findByDeptCodeIgnoreCase(String deptCode) {
        if (!StringUtils.isNotBlank(deptCode)) {
            return Optional.empty();
        }
        return repository.findFirstByDeptCodeIgnoreCase(deptCode.trim());
    }

    /**
     * 基于院方 MDM 数据同步组织树（deptCode 作为唯一键，parentCode 建立层级）。
     */
    public int syncFromMdm(List<MdmOrgRecord> records) {
        return syncOrganizations(records, false);
    }

    public int projectMdmAuthorityOrganization(MdmOrgRecord record) {
        return syncOrganizations(List.of(record), true);
    }

    private int syncOrganizations(List<MdmOrgRecord> records, boolean independentAuthority) {
        if (records == null || records.isEmpty()) {
            return 0;
        }
        adminKeycloakUserRepository.lockDirectoryWriter();
        Map<String, MdmOrgRecord> byCode = new LinkedHashMap<>();
        for (MdmOrgRecord r : records) {
            String deptCode = StringUtils.trimToNull(r.deptCode());
            if (deptCode == null) {
                continue;
            }
            Optional<String> invalidReason = independentAuthority && DepartmentCodePolicy.isValidFormat(deptCode)
                && !DepartmentCodePolicy.UNASSIGNED_CODE.equalsIgnoreCase(deptCode)
                ? Optional.empty()
                : departmentAuthorityResolver.validateMdmDeptCode(deptCode);
            if (invalidReason.isPresent()) {
                LOG.warn(
                    "Skip invalid MDM organization record deptCode={} name={} reason={}",
                    deptCode,
                    r.deptName(),
                    invalidReason.orElseThrow()
                );
                continue;
            }
            byCode.putIfAbsent(deptCode.toUpperCase(Locale.ROOT), r);
        }
        Map<String, OrganizationNode> cache = new LinkedHashMap<>();
        repository.findAll().forEach(node -> {
            if (StringUtils.isNotBlank(node.getDeptCode())) {
                cache.putIfAbsent(node.getDeptCode().trim().toUpperCase(Locale.ROOT), node);
            }
        });

        int changed = 0;
        boolean progress = true;
        int guard = byCode.size() + 5;
        Set<String> processed = new LinkedHashSet<>();
        String rootCodeProp = mdmGatewayProperties != null ? StringUtils.trimToNull(mdmGatewayProperties.getRootCode()) : null;
        String rootCodeUpper = rootCodeProp != null ? rootCodeProp.toUpperCase(Locale.ROOT) : null;
        while (progress && guard-- > 0) {
            progress = false;
            for (MdmOrgRecord r : byCode.values()) {
                String normalizedCode = r.deptCode().trim();
                String code = normalizedCode.toUpperCase(Locale.ROOT);
                if (processed.contains(code)) {
                    continue;
                }
                OrganizationNode node = cache.get(code);
                if (!independentAuthority && node != null && DepartmentCodePolicy.isLocalCode(node.getDeptCode())) {
                    LOG.warn("Skip MDM overwrite of local organization deptCode={}", node.getDeptCode());
                    processed.add(code);
                    continue;
                }
                OrganizationNode parent = null;
                boolean orphanToRoot = false;
                String parentCode = StringUtils.trimToNull(r.parentCode());
                boolean parentInPayload = parentCode != null && byCode.containsKey(parentCode.toUpperCase(Locale.ROOT));

                if (StringUtils.isNotBlank(parentCode)) {
                    parent = cache.get(parentCode.toUpperCase(Locale.ROOT));
                    if (parent == null) {
                        if (parentInPayload) {
                            continue; // 等待父级先处理
                        } else {
                            orphanToRoot = true; // 父级不在 payload/库，挂到根
                        }
                    }
                }
                if (Objects.equals(parent, node)) {
                    parent = null; // 避免自引用造成环
                }
                if (rootCodeUpper != null && code.equals(rootCodeUpper)) {
                    parent = null; // 根节点不应挂到自身
                } else if (parent == null && rootCodeUpper != null) {
                    OrganizationNode rootNode = cache.get(rootCodeUpper);
                    if (rootNode != null && !Objects.equals(rootNode.getId(), node != null ? node.getId() : null)) {
                        parent = rootNode;
                    }
                }
                if (node == null) {
                    node = repository.findFirstByDeptCodeIgnoreCase(normalizedCode).orElseGet(OrganizationNode::new);
                }
                node.setDeptCode(normalizedCode);
                node.setOrgCode(r.orgCode());
                node.setParentCode(r.parentCode());
                node.setMdmParentCode(StringUtils.defaultString(r.parentCode()));
                node.setName(StringUtils.defaultIfBlank(r.deptName(), r.shortName()));
                if (StringUtils.isBlank(node.getShortName()) && StringUtils.isNotBlank(r.shortName())) {
                    node.setShortName(r.shortName().trim());
                }
                if (StringUtils.isNotBlank(r.status()) || node.getId() == null) {
                    node.setStatus(r.status());
                }
                node.setSortOrder(r.sort());
                node.setMdmType(r.type());
                node.setDataLevel(determineDataLevel(parent, node.getDataLevel()));
                if (independentAuthority) {
                    node.setMdmParentCode(StringUtils.defaultString(r.mdmParentCode()));
                    node.setContact(r.contact());
                    node.setPhone(r.phone());
                    node.setDescription(r.description());
                    if (StringUtils.isNotBlank(r.dataLevel())) {
                        String sourceLevel = normalizeDataLevel(r.dataLevel());
                        if (sourceLevel == null) throw new IllegalArgumentException("独立主数据部门密级无效");
                        node.setDataLevel(sourceLevel);
                    }
                }
                node.setRoot(parent == null);
                if (parent != null) {
                    node.setParent(parent);
                    node.setRoot(false);
                } else {
                    node.setParent(null);
                    node.setRoot(true);
                    if (orphanToRoot) {
                        // 父级缺失但仍允许作为顶级节点接入
                        node.setParentCode(null);
                    }
                }
                OrganizationNode saved = repository.save(node);
                cache.put(code, saved);
                processed.add(code);
                changed++;
                progress = true;
                if (isKeycloakSyncEnabled()) {
                    String token = resolveManagementToken();
                    if (parent != null) {
                        ensureGroupSynced(parent, token);
                    }
                    ensureGroupSynced(saved, token, saved.getParent());
                    synchronizeGroup(saved, token);
                    if (independentAuthority && StringUtils.isNotBlank(saved.getKeycloakGroupId())) {
                        String expectedPath = buildKeycloakGroupPath(saved);
                        boolean pathSynced = keycloakAdminClient.findGroup(saved.getKeycloakGroupId(), token)
                            .filter(group -> Objects.equals(expectedPath, group.getPath())).isPresent();
                        if (!pathSynced) throw new IllegalStateException("主数据部门对应的 Keycloak 组织层级未同步");
                    }
                }
                if (independentAuthority && groupProvisioningEnabled
                    && StringUtils.isNotBlank(managementClientId) && StringUtils.isNotBlank(managementClientSecret)
                    && (StringUtils.isBlank(saved.getKeycloakGroupId()) || !isKeycloakSyncEnabled())) {
                    throw new IllegalStateException("主数据部门对应的 Keycloak 组织同步未完成");
                }
            }
        }
        return changed;
    }

    private void touch(OrganizationNode node) {
        if (node.getChildren() != null) {
            node.getChildren().forEach(this::touch);
        }
    }

    public OrganizationNode create(String name, Long parentId, String description, boolean isRoot) {
        return create(name, null, parentId, description, isRoot, null);
    }

    public OrganizationNode create(String name, Long parentId, String description, boolean isRoot, String requestedDeptCode) {
        return create(name, null, parentId, description, isRoot, requestedDeptCode);
    }

    public OrganizationNode create(String name, String shortName, Long parentId, String description, boolean isRoot) {
        return create(name, shortName, parentId, description, isRoot, null);
    }

    public OrganizationNode create(
        String name, String shortName, Long parentId, String description, boolean isRoot, String requestedDeptCode
    ) {
        adminKeycloakUserRepository.lockDirectoryWriter();
        OrganizationNode parent = null;
        if (isRoot) {
            if (parentId != null) {
                throw new IllegalArgumentException("ROOT 节点不能指定上级部门");
            }
            ensureRootAvailability(null);
        } else {
            if (parentId == null) {
                throw new IllegalArgumentException("非 ROOT 节点必须指定上级部门");
            }
            parent = repository.findById(parentId).orElseThrow(() -> new IllegalArgumentException("指定的上级组织不存在: " + parentId));
        }

        String assignedDeptCode = departmentAuthorityResolver.prepareLocalDeptCode(requestedDeptCode, null);

        OrganizationNode entity = new OrganizationNode();
        entity.setName(name);
        entity.setDeptCode(assignedDeptCode);
        entity.setShortName(StringUtils.trimToNull(shortName));
        entity.setDataLevel(determineDataLevel(parent, null));
        entity.setContact(null);
        entity.setPhone(null);
        entity.setDescription(description);
        entity.setRoot(isRoot);

        if (!isRoot && parent != null) {
            entity.setParent(parent);
            if (StringUtils.isNotBlank(parent.getDeptCode())) {
                entity.setParentCode(parent.getDeptCode().trim());
            }
        } else {
            entity.setParent(null);
            entity.setParentCode(null);
        }

        if (isMdmWriteRoutingActive()) {
            mdmAuthorityWriteClient.createOrganization(
                assignedDeptCode,
                name,
                entity.getParentCode(),
                description,
                SecurityUtils.getCurrentAuditableLogin()
            );
        }

        OrganizationNode saved = repository.save(entity);

        if (isKeycloakSyncEnabled()) {
            String token = resolveManagementToken();
            if (!isRoot && parent != null) {
                ensureGroupSynced(parent, token);
            }
            ensureGroupSynced(saved, token, saved.getParent());
            synchronizeGroup(saved, token);
        }

        return saved;
    }

    public Optional<OrganizationNode> update(Long id, String name, String description, Long parentId, Boolean isRoot) {
        return updateInternal(id, name, null, false, description, parentId, isRoot, null);
    }

    public Optional<OrganizationNode> update(
        Long id, String name, String description, Long parentId, Boolean isRoot, String requestedDeptCode
    ) {
        return updateInternal(id, name, null, false, description, parentId, isRoot, requestedDeptCode);
    }

    public Optional<OrganizationNode> update(Long id, String name, String shortName, String description, Long parentId, Boolean isRoot) {
        return update(id, name, shortName, description, parentId, isRoot, null);
    }

    public Optional<OrganizationNode> update(
        Long id, String name, String shortName, String description, Long parentId, Boolean isRoot, String requestedDeptCode
    ) {
        return updateInternal(id, name, shortName, true, description, parentId, isRoot, requestedDeptCode);
    }

    private Optional<OrganizationNode> updateInternal(
        Long id,
        String name,
        String shortName,
        boolean applyShortName,
        String description,
        Long parentId,
        Boolean isRoot,
        String requestedDeptCode
    ) {
        adminKeycloakUserRepository.lockDirectoryWriter();
        return repository
            .findById(id)
            .map(entity -> {
                String trimmedRequestedCode = DepartmentCodePolicy.normalize(requestedDeptCode);
                String existingCode = DepartmentCodePolicy.normalize(entity.getDeptCode());
                if (trimmedRequestedCode != null) {
                    if (existingCode != null && !existingCode.equalsIgnoreCase(trimmedRequestedCode)) {
                        throw new DepartmentCodeException(
                            DepartmentCodePolicy.ERR_DEPT_CODE_IMMUTABLE,
                            HttpStatus.CONFLICT,
                            "部门编码创建后不可修改: " + existingCode
                        );
                    }
                    if (existingCode == null) {
                        entity.setDeptCode(departmentAuthorityResolver.prepareLocalDeptCode(trimmedRequestedCode, id));
                    }
                }
                Long previousParentId = getId(entity.getParent());
                OrganizationNode newParent = resolveParent(parentId, entity);
                boolean targetRoot = isRoot != null ? isRoot.booleanValue() : entity.isRoot();

                if (targetRoot) {
                    if (newParent != null) {
                        throw new IllegalArgumentException("ROOT 节点不能指定上级部门");
                    }
                    ensureRootAvailability(entity.getId());
                    if (entity.getParent() != null) {
                        reassignParent(entity, null);
                    } else {
                        entity.setParent(null);
                    }
                    entity.setParentCode(null);
                } else {
                    if (newParent == null) {
                        throw new IllegalArgumentException("非 ROOT 节点必须指定上级部门");
                    }
                    if (!Objects.equals(getId(entity.getParent()), getId(newParent))) {
                        reassignParent(entity, newParent);
                    }
                    if (StringUtils.isNotBlank(newParent.getDeptCode())) {
                        entity.setParentCode(newParent.getDeptCode().trim());
                    }
                }
                entity.setRoot(targetRoot);
                entity.setName(name);
                if (applyShortName) {
                    entity.setShortName(StringUtils.trimToNull(shortName));
                }
                OrganizationNode dataLevelParent = targetRoot ? null : entity.getParent();
                entity.setDataLevel(determineDataLevel(dataLevelParent, entity.getDataLevel()));
                entity.setContact(null);
                entity.setPhone(null);
                entity.setDescription(description);
                if (isMdmWriteRoutingActive() && StringUtils.isNotBlank(entity.getDeptCode())) {
                    String targetParentCode = targetRoot
                        ? ""
                        : (StringUtils.isNotBlank(entity.getParentCode()) ? entity.getParentCode().trim() : null);
                    mdmAuthorityWriteClient.updateOrganization(
                        entity.getDeptCode().trim(),
                        name,
                        targetParentCode,
                        entity.getStatus(),
                        description,
                        SecurityUtils.getCurrentAuditableLogin()
                    );
                }
                OrganizationNode saved = repository.save(entity);
                if (isKeycloakSyncEnabled()) {
                    String token = resolveManagementToken();
                    ensureGroupSynced(saved, token, saved.getParent());
                    Long currentParentId = getId(saved.getParent());
                    if (!Objects.equals(previousParentId, currentParentId)) {
                        moveGroup(saved, token, currentParentId == null ? null : saved.getParent().getKeycloakGroupId());
                    }
                    synchronizeGroup(saved, token);
                }
                return saved;
            });
    }

    public OrganizationNode ensureUnassignedRoot() {
        adminKeycloakUserRepository.lockDirectoryWriter();
        OrganizationNode existingRoot = repository.findByParentIsNullOrderByIdAsc().stream().findFirst().orElse(null);
        if (StringUtils.isBlank(defaultRootName)) {
            return existingRoot;
        }
        OrganizationNode root = repository.findFirstByNameAndParentIsNull(defaultRootName).orElse(existingRoot);
        if (root == null) {
            root = create(defaultRootName, null, null, true);
        } else if (!root.isRoot()) {
            root.setRoot(true);
            root = repository.save(root);
        }
        if (StringUtils.isBlank(defaultUnassignedName)) {
            return root;
        }
        OrganizationNode finalRoot = root;
        OrganizationNode node = repository
            .findFirstByParentIdAndName(root.getId(), defaultUnassignedName)
            .orElseGet(() -> {
                String reservedCode = repository.findFirstByDeptCodeIgnoreCase(DepartmentCodePolicy.UNASSIGNED_CODE).isEmpty()
                    ? DepartmentCodePolicy.UNASSIGNED_CODE
                    : null;
                return create(defaultUnassignedName, finalRoot.getId(), defaultUnassignedDescription, false, reservedCode);
            });

        boolean dirty = false;
        if (StringUtils.isNotBlank(defaultUnassignedDataLevel) && !Objects.equals(node.getDataLevel(), defaultUnassignedDataLevel)) {
            node.setDataLevel(defaultUnassignedDataLevel);
            dirty = true;
        }
        if (StringUtils.isNotBlank(defaultUnassignedDescription) && !Objects.equals(node.getDescription(), defaultUnassignedDescription)) {
            node.setDescription(defaultUnassignedDescription);
            dirty = true;
        }
        if (dirty) {
            node = repository.save(node);
        }
        if (isKeycloakSyncEnabled()) {
            String token = resolveManagementToken();
            ensureGroupSynced(root, token, null);
            synchronizeGroup(root, token);
            ensureGroupSynced(node, token, root);
            synchronizeGroup(node, token);
        }
        return node;
    }

    public void pushTreeToKeycloak() {
        if (!isKeycloakSyncEnabled()) {
            return;
        }
        adminKeycloakUserRepository.lockDirectoryWriter();
        String token = resolveManagementToken();
        for (OrganizationNode root : findTree()) {
            syncSubtree(root, token);
        }
    }

    private OrganizationNode resolveParent(Long parentId, OrganizationNode child) {
        if (parentId == null) {
            return null;
        }
        if (child.getId() != null && Objects.equals(child.getId(), parentId)) {
            throw new IllegalArgumentException("不能将组织设置为自己的父级");
        }
        OrganizationNode parent = repository
            .findById(parentId)
            .orElseThrow(() -> new IllegalArgumentException("指定的上级组织不存在: " + parentId));
        if (createsCycle(parent, child)) {
            throw new IllegalArgumentException("不能将组织移动到其子节点之下");
        }
        return parent;
    }

    private boolean createsCycle(OrganizationNode candidateParent, OrganizationNode child) {
        OrganizationNode cursor = candidateParent;
        while (cursor != null) {
            if (child.getId() != null && Objects.equals(child.getId(), cursor.getId())) {
                return true;
            }
            cursor = cursor.getParent();
        }
        return false;
    }

    private void reassignParent(OrganizationNode node, OrganizationNode newParent) {
        node.setParent(newParent);
    }

    private Long getId(OrganizationNode node) {
        return node == null ? null : node.getId();
    }

    public void delete(Long id) {
        adminKeycloakUserRepository.lockDirectoryWriter();
        repository.findById(id).ifPresent(entity -> {
            Long nodeId = entity.getId();
            if (nodeId == null) {
                return;
            }
            if (repository.existsByParent_Id(nodeId)) {
                throw new IllegalArgumentException("该部门下仍有子部门，无法删除");
            }

            String token = isKeycloakSyncEnabled() ? resolveManagementToken() : null;
            assertDepartmentHasNoMembers(entity, token);

            if (isMdmWriteRoutingActive() && StringUtils.isNotBlank(entity.getDeptCode())) {
                mdmAuthorityWriteClient.disableOrganization(
                    entity.getDeptCode().trim(),
                    SecurityUtils.getCurrentAuditableLogin()
                );
            }

            if (isKeycloakSyncEnabled()) {
                deleteKeycloakGroupRecursive(entity, token);
            }
            repository.delete(entity);
        });
    }

    /**
     * 部门下还有人就不允许删除。
     *
     * <p>原实现查的是 {@code person_profile}，而该表自 {@code 4d53821ba}「移除 PersonProfile 写入」
     * 起再无写入方。冻结的数据两头都不对：既会把早已调走的人算在旧部门名下、误拦一个空部门，
     * 也查不到那之后才调进来的人、漏放一个真有人的部门。
     *
     * <p>现按「查不准就不删」处理，依次核对两个仍在维护的来源：
     * <ol>
     *   <li>{@code admin_keycloak_user.dept_code}——Keycloak user attribute 的本地镜像；</li>
     *   <li>Keycloak 组成员——开启组同步且该节点已绑定组时的实时校验。</li>
     * </ol>
     * 两个来源都无法给出可信答案时抛错，而不是当作「部门为空」放行。
     */
    private void assertDepartmentHasNoMembers(OrganizationNode entity, String token) {
        String deptCode = StringUtils.trimToNull(entity.getDeptCode());
        // 快照部门列存组织编码；组织没有编码（DTS 手工维护）时存的是节点 ID，两种都要查。
        Set<String> memberKeys = new LinkedHashSet<>();
        if (deptCode != null) {
            memberKeys.add(deptCode);
        }
        if (entity.getId() != null) {
            memberKeys.add(String.valueOf(entity.getId()));
        }
        for (String key : memberKeys) {
            if (adminKeycloakUserRepository.existsByDeptCodeIgnoreCase(key)) {
                throw new IllegalArgumentException("该部门下仍有关联用户，请先调整用户所属部门后再删除");
            }
        }
        // 整列还没回填时，「查不到人」不等于「没有人」。
        boolean verified = !memberKeys.isEmpty() && adminKeycloakUserRepository.existsByDeptCodeIsNotNull();

        if (isKeycloakSyncEnabled() && StringUtils.isNotBlank(entity.getKeycloakGroupId())) {
            List<KeycloakUserDTO> members;
            try {
                members = keycloakAdminClient.listGroupMembers(entity.getKeycloakGroupId(), 0, 1, token);
            } catch (Exception ex) {
                LOG.warn("check keycloak group members failed for dept {}: {}", deptCode, ex.getMessage());
                throw new IllegalArgumentException("无法确认该部门下是否仍有用户（Keycloak 查询失败），请稍后重试");
            }
            if (members != null && !members.isEmpty()) {
                throw new IllegalArgumentException("该部门下仍有关联用户，请先调整用户所属部门后再删除");
            }
            verified = true;
        }

        if (!verified) {
            throw new IllegalArgumentException("无法确认该部门下是否仍有用户：人员快照尚未同步部门信息，请先执行一次人员主数据同步后再删除");
        }
    }

    private boolean isKeycloakSyncEnabled() {
        if (!groupProvisioningEnabled) {
            return false;
        }
        if (StringUtils.isBlank(managementClientId) || StringUtils.isBlank(managementClientSecret)) {
            return false;
        }
        long retryAfter = provisioningRetryAfter.get();
        if (retryAfter > 0) {
            long now = System.currentTimeMillis();
            if (now < retryAfter) {
                resyncPending.set(true);
                return false;
            }
        }
        return true;
    }

    private String resolveManagementToken() {
        try {
            var token = keycloakAuthService.obtainClientCredentialsToken(managementClientId, managementClientSecret);
            if (token == null || StringUtils.isBlank(token.accessToken())) {
                throw new IllegalStateException("Keycloak 管理客户端未返回 access_token");
            }
            return token.accessToken();
        } catch (Exception ex) {
            throw new IllegalStateException("获取 Keycloak 管理客户端访问令牌失败: " + ex.getMessage(), ex);
        }
    }

    private void ensureGroupSynced(OrganizationNode node, String token) {
        ensureGroupSynced(node, token, node.getParent(), new java.util.HashSet<>());
    }

    private void ensureGroupSynced(OrganizationNode node, String token, OrganizationNode parent) {
        ensureGroupSynced(node, token, parent, new java.util.HashSet<>());
    }

    private void ensureGroupSynced(OrganizationNode node, String token, OrganizationNode parent, java.util.Set<Long> visited) {
        if (!isKeycloakSyncEnabled()) {
            return;
        }
        if (node == null) {
            return;
        }
        Long nodeId = node.getId();
        if (nodeId != null && !visited.add(nodeId)) {
            LOG.warn("Detected cycle while syncing Keycloak groups for org id={} name={}", nodeId, node.getName());
            return;
        }
        OrganizationNode resolvedParent = parent != null ? parent : node.getParent();
        if (resolvedParent != null) {
            ensureGroupSynced(resolvedParent, token, resolvedParent.getParent(), visited);
        }
        String parentGroupId = resolvedParent != null ? resolvedParent.getKeycloakGroupId() : null;
        if (resolvedParent != null && StringUtils.isBlank(parentGroupId)) {
            LOG.debug(
                "Skip provisioning org {} (id={}) because parent {} has no Keycloak group yet; will be retried after parent is ready",
                node.getName(),
                node.getId(),
                resolvedParent.getName()
            );
            return;
        }

        String expectedPath = buildKeycloakGroupPath(node);

        // 已有 groupId 时校验路径并必要时移动到正确父节点
        if (StringUtils.isNotBlank(node.getKeycloakGroupId())) {
            try {
                var existing = keycloakAdminClient.findGroup(node.getKeycloakGroupId(), token);
                if (existing.isPresent()) {
                    var found = existing.orElseThrow();
                    if (
                        StringUtils.isNotBlank(parentGroupId) &&
                        StringUtils.isNotBlank(expectedPath) &&
                        !expectedPath.equals(found.getPath())
                    ) {
                        moveGroup(node, token, parentGroupId);
                    }
                    markProvisioningHealthy();
                    return;
                }
                LOG.warn(
                    "Keycloak group {} referenced by org {} (id={}) is missing, recreating",
                    node.getKeycloakGroupId(),
                    node.getName(),
                    node.getId()
                );
            } catch (RuntimeException ex) {
                LOG.warn(
                    "Failed to verify Keycloak group {} for org {} (id={}): {}",
                    node.getKeycloakGroupId(),
                    node.getName(),
                    node.getId(),
                    ex.getMessage()
                );
            }
            node.setKeycloakGroupId(null);
            repository.save(node);
        }

        // Reuse existing Keycloak groups when possible to avoid duplicate-creation failures.
        if (StringUtils.isNotBlank(expectedPath)) {
            try {
                keycloakAdminClient
                    .findGroupByPath(expectedPath, token)
                    .ifPresent(existing -> {
                        node.setKeycloakGroupId(existing.getId());
                        repository.save(node);
                        markProvisioningHealthy();
                        LOG.info(
                            "Reused Keycloak group {} for organization {} (id={}) via path {}",
                            existing.getId(),
                            node.getName(),
                            node.getId(),
                            expectedPath
                        );
                    });
                if (StringUtils.isNotBlank(node.getKeycloakGroupId())) {
                    return;
                }
            } catch (RuntimeException ex) {
                LOG.warn("Failed probing Keycloak group by path {}: {}", expectedPath, ex.getMessage());
            }
        }

        try {
            KeycloakGroupDTO created = keycloakAdminClient.createGroup(toKeycloakGroupDto(node), parentGroupId, token);
            if (created != null && StringUtils.isNotBlank(created.getId())) {
                node.setKeycloakGroupId(created.getId());
                repository.save(node);
                markProvisioningHealthy();
                LOG.info(
                    "Created Keycloak group {} for organization {} (id={}) under parent {}",
                    created.getId(),
                    node.getName(),
                    node.getId(),
                    parentGroupId
                );
                return;
            }
            LOG.warn(
                "Keycloak createGroup returned empty id for organization {} (id={}) under parent {}",
                node.getName(),
                node.getId(),
                parentGroupId
            );
        } catch (RuntimeException ex) {
            if (StringUtils.isNotBlank(expectedPath) && StringUtils.containsIgnoreCase(ex.getMessage(), "already exists")) {
                try {
                    keycloakAdminClient
                        .findGroupByPath(expectedPath, token)
                        .ifPresent(existing -> {
                            node.setKeycloakGroupId(existing.getId());
                            repository.save(node);
                            markProvisioningHealthy();
                            LOG.info(
                                "Linked existing Keycloak group {} for organization {} (id={}) via path {} after conflict",
                                existing.getId(),
                                node.getName(),
                                node.getId(),
                                expectedPath
                            );
                        });
                    if (StringUtils.isNotBlank(node.getKeycloakGroupId())) {
                        return;
                    }
                } catch (RuntimeException probeEx) {
                    LOG.warn("Failed to recover existing group at path {}: {}", expectedPath, probeEx.getMessage());
                }
            }
            suppressProvisioning("create", node, ex);
        }

        LOG.debug(
            "Skip auto-provisioning Keycloak group for organization {} (id={}); set dts.keycloak.group-provisioning-enabled=true to enable creation",
            node.getName(),
            node.getId()
        );
    }

    private void synchronizeGroup(OrganizationNode node, String token) {
        if (node == null || StringUtils.isBlank(node.getKeycloakGroupId())) {
            return;
        }
        try {
            keycloakAdminClient.updateGroup(node.getKeycloakGroupId(), toKeycloakGroupDto(node), token);
            markProvisioningHealthy();
        } catch (RuntimeException ex) {
            suppressProvisioning("update", node, ex);
        }
    }

    private void deleteKeycloakGroupRecursive(OrganizationNode node, String token) {
        if (node.getChildren() != null) {
            List<OrganizationNode> childrenSnapshot = new ArrayList<>(node.getChildren());
            for (OrganizationNode child : childrenSnapshot) {
                deleteKeycloakGroupRecursive(child, token);
            }
        }
        if (StringUtils.isNotBlank(node.getKeycloakGroupId())) {
            try {
                keycloakAdminClient.deleteGroup(node.getKeycloakGroupId(), token);
                markProvisioningHealthy();
                LOG.info(
                    "Deleted Keycloak group {} for organization {} (id={})",
                    node.getKeycloakGroupId(),
                    node.getName(),
                    node.getId()
                );
            } catch (RuntimeException ex) {
                throw new IllegalStateException("删除 Keycloak 组失败: " + ex.getMessage(), ex);
            }
        }
        node.setKeycloakGroupId(null);
    }

    private void syncSubtree(OrganizationNode node, String token) {
        ensureGroupSynced(node, token, node.getParent());
        synchronizeGroup(node, token);
        if (node.getChildren() != null) {
            for (OrganizationNode child : node.getChildren()) {
                syncSubtree(child, token);
            }
        }
    }

    private void moveGroup(OrganizationNode node, String token, String parentGroupId) {
        if (StringUtils.isBlank(node.getKeycloakGroupId())) {
            return;
        }
        try {
            keycloakAdminClient.moveGroup(node.getKeycloakGroupId(), node.getName(), parentGroupId, token);
            markProvisioningHealthy();
            LOG.info(
                "Moved Keycloak group {} under parent {} (org id={})",
                node.getKeycloakGroupId(),
                parentGroupId,
                node.getId()
            );
        } catch (RuntimeException ex) {
            suppressProvisioning("move", node, ex);
        }
    }

    private KeycloakGroupDTO toKeycloakGroupDto(OrganizationNode node) {
        KeycloakGroupDTO dto = new KeycloakGroupDTO();
        dto.setId(node.getKeycloakGroupId());
        dto.setName(node.getName());
        dto.setDescription(StringUtils.trimToNull(node.getDescription()));
        dto.setAttributes(buildGroupAttributes(node));
        return dto;
    }

    private Map<String, List<String>> buildGroupAttributes(OrganizationNode node) {
        Map<String, List<String>> attributes = new LinkedHashMap<>();
        if (StringUtils.isNotBlank(node.getDataLevel())) {
            attributes.put("data_level", List.of(node.getDataLevel().toUpperCase(Locale.ROOT)));
        }
        if (StringUtils.isNotBlank(node.getContact())) {
            attributes.put("contact", List.of(node.getContact()));
        }
        if (StringUtils.isNotBlank(node.getPhone())) {
            attributes.put("phone", List.of(node.getPhone()));
        }
        String description = StringUtils.trimToNull(node.getDescription());
        if (description != null) {
            attributes.put("description", List.of(description));
        } else {
            attributes.put("description", List.of());
        }
        if (StringUtils.isNotBlank(node.getDeptCode())) {
            attributes.put("dept_code", List.of(node.getDeptCode().trim()));
        }
        if (node.getId() != null) {
            attributes.put("dts_org_id", List.of(String.valueOf(node.getId())));
        }
        return attributes;
    }

    private String buildKeycloakGroupPath(OrganizationNode node) {
        if (node == null) {
            return null;
        }
        List<String> segments = new ArrayList<>();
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

    private String determineDataLevel(OrganizationNode parent, String fallback) {
        String candidate = parent != null ? parent.getDataLevel() : fallback;
        String normalized = normalizeDataLevel(candidate);
        if (StringUtils.isNotBlank(normalized)) {
            return normalized;
        }
        return defaultUnassignedDataLevel;
    }

    private void ensureRootAvailability(Long currentRootId) {
        OrganizationNode existingRoot = repository.findFirstByRootTrue().orElse(null);
        if (existingRoot != null && (currentRootId == null || !Objects.equals(existingRoot.getId(), currentRootId))) {
            throw new IllegalArgumentException("系统中已存在 ROOT 部门，请先调整现有 ROOT 节点");
        }
    }

    private String normalizeDataLevel(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        return SecurityLevelCatalog.normalizePrefixedDataCode(value);
    }

    private void markProvisioningHealthy() {
        long previous = provisioningRetryAfter.getAndSet(0L);
        long now = System.currentTimeMillis();
        if (previous > now) {
            LOG.info("Re-enabled Keycloak group provisioning after successful operation");
            if (resyncPending.compareAndSet(true, false)) {
                try {
                    pushTreeToKeycloak();
                } catch (RuntimeException ex) {
                    LOG.warn("Failed to resync organization tree after Keycloak recovery: {}", ex.getMessage());
                    resyncPending.set(true);
                    provisioningRetryAfter.compareAndSet(0L, now + PROVISIONING_RETRY_BACKOFF.toMillis());
                }
            }
        }
    }

    private void suppressProvisioning(String action, OrganizationNode node, RuntimeException ex) {
        long now = System.currentTimeMillis();
        long retryUntil = now + PROVISIONING_RETRY_BACKOFF.toMillis();
        resyncPending.set(true);
        long previous = provisioningRetryAfter.getAndUpdate(existing -> existing <= now ? retryUntil : Math.max(existing, retryUntil));
        if (previous <= now) {
            LOG.error(
                "Temporarily disabling Keycloak group provisioning after {} failure for organization {} (id={}); will retry after {}s",
                action,
                node != null ? node.getName() : "unknown",
                node != null ? node.getId() : null,
                PROVISIONING_RETRY_BACKOFF.toSeconds(),
                ex
            );
        } else {
            LOG.warn(
                "Keycloak group provisioning still suppressed; latest {} failure for organization {} (id={}): {}",
                action,
                node != null ? node.getName() : "unknown",
                node != null ? node.getId() : null,
                ex.getMessage()
            );
            LOG.debug("Suppressed Keycloak provisioning failure details", ex);
        }
    }

    public record MdmOrgRecord(
        String deptCode,
        String orgCode,
        String parentCode,
        String deptName,
        String shortName,
        String status,
        String sort,
        String type,
        String mdmParentCode,
        String dataLevel,
        String contact,
        String phone,
        String description
    ) {
        public MdmOrgRecord(String deptCode, String orgCode, String parentCode, String deptName, String shortName,
                            String status, String sort, String type) {
            this(deptCode, orgCode, parentCode, deptName, shortName, status, sort, type, null, null, null, null, null);
        }
    }
}
