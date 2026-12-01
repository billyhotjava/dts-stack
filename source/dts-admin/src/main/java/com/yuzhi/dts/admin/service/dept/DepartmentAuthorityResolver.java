package com.yuzhi.dts.admin.service.dept;

import com.yuzhi.dts.admin.domain.AdminDeptUnificationState;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminDeptUnificationStateRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

/**
 * Single centralized authority resolver for department codes in {@code dts-admin} (V225-F5 / F10 S1).
 *
 * <p>Enforces:
 * <ol>
 *   <li>Global case-insensitive uniqueness of {@code deptCode} across ALL organizations regardless of {@code orgCode} or hierarchy.</li>
 *   <li>Local {@code DTS-} prefix convention for locally created organizations; MDM codes cannot claim {@code DTS-}.</li>
 *   <li>Unified P1 compatibility-period resolution:
 *     <ul>
 *       <li>Accepts canonical {@code deptCode} of an enabled organization directly.</li>
 *       <li>Accepts legacy numeric org {@code id} ONLY in non-COMPLETE mode AND ONLY if it resolves unambiguously
 *           to a single org without colliding with ANY org's canonical {@code deptCode} (case-insensitive).</li>
 *       <li>If a value matches BOTH one org's {@code deptCode} AND another org's numeric {@code id}, REJECTS it
 *           explicitly with {@code DEPT_CODE_AMBIGUOUS_COLLISION}.</li>
 *       <li>Always normalizes output to canonical {@code deptCode} once populated on the resolved org.</li>
 *     </ul>
 *   </li>
 *   <li>P2 maintenance authority guard: missing or unknown MDM status never steals department maintenance authority.</li>
 * </ol>
 */
@Service
public class DepartmentAuthorityResolver {

    public enum ResolutionStatus {
        RESOLVED_BY_CODE,
        RESOLVED_BY_LEGACY_ID,
        EMPTY,
        NOT_FOUND,
        AMBIGUOUS_COLLISION,
        DUPLICATE_CODE,
        DISABLED_OR_ROOT,
    }

    public record ResolutionResult(
        ResolutionStatus status,
        OrganizationNode organization,
        String canonicalCode,
        String errorCode,
        String message
    ) {
        public boolean isResolved() {
            return status == ResolutionStatus.RESOLVED_BY_CODE || status == ResolutionStatus.RESOLVED_BY_LEGACY_ID;
        }

        public boolean isConflict() {
            return status == ResolutionStatus.AMBIGUOUS_COLLISION || status == ResolutionStatus.DUPLICATE_CODE;
        }
    }

    private final OrganizationRepository organizationRepository;
    private final AdminDeptUnificationStateRepository stateRepository;

    public DepartmentAuthorityResolver(OrganizationRepository organizationRepository) {
        this(organizationRepository, null);
    }

    @Autowired
    public DepartmentAuthorityResolver(
        OrganizationRepository organizationRepository,
        @Nullable AdminDeptUnificationStateRepository stateRepository
    ) {
        this.organizationRepository = organizationRepository;
        this.stateRepository = stateRepository;
    }

    public String currentUnificationMode() {
        if (stateRepository == null) {
            return DepartmentCodePolicy.MODE_COMPAT;
        }
        try {
            return stateRepository
                .findById(AdminDeptUnificationState.SINGLETON_ID)
                .map(AdminDeptUnificationState::getUnificationMode)
                .map(DepartmentCodePolicy::normalize)
                .map(m -> m.toUpperCase(Locale.ROOT))
                .orElse(DepartmentCodePolicy.MODE_COMPAT);
        } catch (RuntimeException ex) {
            return DepartmentCodePolicy.MODE_COMPAT;
        }
    }

    public boolean isStrictCompleteMode() {
        return DepartmentCodePolicy.MODE_COMPLETE.equalsIgnoreCase(currentUnificationMode());
    }

    /**
     * Global case-insensitive uniqueness check across ALL organizations regardless of {@code orgCode} or parent.
     */
    public void assertGlobalDeptCodeUnique(String candidateCode, Long excludeOrgId) {
        String normalized = DepartmentCodePolicy.normalize(candidateCode);
        if (normalized == null || organizationRepository == null) {
            return;
        }
        List<OrganizationNode> matches = findAllByDeptCodeIgnoreCaseSafe(normalized);
        for (OrganizationNode existing : matches) {
            if (existing == null) {
                continue;
            }
            if (excludeOrgId == null || !Objects.equals(existing.getId(), excludeOrgId)) {
                throw new DepartmentCodeException(
                    DepartmentCodePolicy.ERR_DEPT_CODE_DUPLICATE,
                    HttpStatus.CONFLICT,
                    "部门编码已存在（全局大小写不敏感唯一）: " + normalized
                );
            }
        }
    }

    /**
     * Validates or auto-generates a local {@code DTS-} department code for locally created organizations.
     */
    public String prepareLocalDeptCode(String requestedDeptCode, Long excludeOrgId) {
        String normalized = DepartmentCodePolicy.normalize(requestedDeptCode);
        if (normalized == null) {
            Set<String> existingLower = new HashSet<>();
            if (organizationRepository != null) {
                for (OrganizationNode node : organizationRepository.findAll()) {
                    if (node != null && StringUtils.isNotBlank(node.getDeptCode())) {
                        existingLower.add(node.getDeptCode().trim().toLowerCase(Locale.ROOT));
                    }
                }
            }
            for (int i = 0; i < 16; i++) {
                String generated = DepartmentCodePolicy.generateLocalDeptCode(existingLower);
                if (organizationRepository == null || findAllByDeptCodeIgnoreCaseSafe(generated).isEmpty()) {
                    return generated;
                }
                existingLower.add(generated.toLowerCase(Locale.ROOT));
            }
            throw new DepartmentCodeException(
                DepartmentCodePolicy.ERR_DEPT_CODE_DUPLICATE,
                HttpStatus.CONFLICT,
                "无法生成唯一的本地部门编码，请稍后重试"
            );
        }
        if (!DepartmentCodePolicy.isValidFormat(normalized)) {
            throw new DepartmentCodeException(
                DepartmentCodePolicy.ERR_DEPT_CODE_INVALID,
                HttpStatus.UNPROCESSABLE_ENTITY,
                "部门编码格式非法（仅允许字母、数字、点、下划线、短横线，长度不超过 64）: " + normalized
            );
        }
        if (!DepartmentCodePolicy.isLocalCode(normalized)) {
            throw new DepartmentCodeException(
                DepartmentCodePolicy.ERR_DEPT_CODE_NAMESPACE,
                HttpStatus.UNPROCESSABLE_ENTITY,
                "本地自建部门编码必须以 " + DepartmentCodePolicy.LOCAL_PREFIX + " 开头: " + normalized
            );
        }
        assertGlobalDeptCodeUnique(normalized, excludeOrgId);
        return normalized;
    }

    /**
     * Validates an MDM-sourced department code (format + must not claim local {@code DTS-} namespace).
     */
    public Optional<String> validateMdmDeptCode(String mdmDeptCode) {
        String normalized = DepartmentCodePolicy.normalize(mdmDeptCode);
        if (!DepartmentCodePolicy.isValidFormat(normalized)) {
            return Optional.of(DepartmentCodePolicy.ERR_DEPT_CODE_INVALID);
        }
        if (DepartmentCodePolicy.isLocalCode(normalized)) {
            return Optional.of(DepartmentCodePolicy.ERR_DEPT_CODE_NAMESPACE);
        }
        return Optional.empty();
    }

    /**
     * Resolves the canonical code to write for an organization node.
     * Once an org has a canonical {@code deptCode}, ALWAYS returns it instead of legacy numeric {@code id}.
     * When {@code deptCode} is absent:
     * <ul>
     *   <li>In {@code COMPLETE} mode: throws {@code ORG_CODE_REQUIRED}.</li>
     *   <li>In {@code COMPAT}/{@code MIGRATING} mode: rejects if the numeric {@code id} collides with another
     *       organization's canonical {@code deptCode} ({@code DEPT_CODE_AMBIGUOUS_COLLISION}); otherwise returns
     *       {@code String.valueOf(node.getId())}.</li>
     * </ul>
     */
    public String resolveCanonicalWriteCode(OrganizationNode node) {
        if (node == null) {
            throw new DepartmentCodeException(
                DepartmentCodePolicy.ERR_DEPT_CODE_UNKNOWN,
                HttpStatus.UNPROCESSABLE_ENTITY,
                "目标组织机构不存在"
            );
        }
        String canonical = DepartmentCodePolicy.normalize(node.getDeptCode());
        if (canonical != null) {
            return canonical;
        }
        if (isStrictCompleteMode()) {
            throw new DepartmentCodeException(
                DepartmentCodePolicy.ERR_ORG_CODE_REQUIRED,
                HttpStatus.UNPROCESSABLE_ENTITY,
                "组织缺少标准部门编码，严格模式下禁止写入旧节点 ID: " + node.getName()
            );
        }
        if (node.getId() == null) {
            throw new DepartmentCodeException(
                DepartmentCodePolicy.ERR_ORG_CODE_REQUIRED,
                HttpStatus.UNPROCESSABLE_ENTITY,
                "组织缺少标准部门编码与节点 ID"
            );
        }
        String legacyId = String.valueOf(node.getId());
        if (organizationRepository != null) {
            List<OrganizationNode> codeOwners = findAllByDeptCodeIgnoreCaseSafe(legacyId);
            boolean collides = codeOwners.stream().anyMatch(other -> other != null && !Objects.equals(other.getId(), node.getId()));
            if (collides) {
                throw new DepartmentCodeException(
                    DepartmentCodePolicy.ERR_DEPT_CODE_AMBIGUOUS_COLLISION,
                    HttpStatus.CONFLICT,
                    "组织节点 ID [" + legacyId + "] 与另一组织的标准部门编码重号，请先补齐标准部门编码"
                );
            }
        }
        return legacyId;
    }

    /**
     * Unified P1 compatibility-period resolution against the live repository.
     */
    public ResolutionResult resolve(String rawValue, boolean requireAssignable) {
        String trimmed = DepartmentCodePolicy.normalize(rawValue);
        if (trimmed == null) {
            return new ResolutionResult(ResolutionStatus.EMPTY, null, null, null, null);
        }
        if (organizationRepository == null) {
            return new ResolutionResult(
                ResolutionStatus.NOT_FOUND,
                null,
                null,
                DepartmentCodePolicy.ERR_DEPT_CODE_UNKNOWN,
                "组织目录仓储不可用"
            );
        }
        List<OrganizationNode> codeMatches = findAllByDeptCodeIgnoreCaseSafe(trimmed);
        if (codeMatches.size() > 1) {
            return new ResolutionResult(
                ResolutionStatus.DUPLICATE_CODE,
                null,
                null,
                DepartmentCodePolicy.ERR_DEPT_CODE_DUPLICATE,
                "部门编码 [" + trimmed + "] 命中多个组织节点"
            );
        }
        OrganizationNode byCode = codeMatches.isEmpty() ? null : codeMatches.get(0);
        OrganizationNode byId = null;
        if (DepartmentCodePolicy.isNumericId(trimmed)) {
            byId = organizationRepository.findById(Long.parseLong(trimmed)).orElse(null);
        }
        return evaluateMatch(trimmed, byCode, byId, isStrictCompleteMode(), requireAssignable);
    }

    /**
     * In-memory variant of the exact same P1 resolution rule for batch reports and directory endpoints.
     */
    public static ResolutionResult resolveInDirectory(
        String rawValue,
        Collection<OrganizationNode> allOrgs,
        boolean strictCompleteMode,
        boolean requireAssignable
    ) {
        String trimmed = DepartmentCodePolicy.normalize(rawValue);
        if (trimmed == null) {
            return new ResolutionResult(ResolutionStatus.EMPTY, null, null, null, null);
        }
        Map<String, List<OrganizationNode>> byLowerCode = new HashMap<>();
        Map<Long, OrganizationNode> byIdMap = new HashMap<>();
        if (allOrgs != null) {
            for (OrganizationNode node : allOrgs) {
                if (node == null) {
                    continue;
                }
                if (node.getId() != null) {
                    byIdMap.put(node.getId(), node);
                }
                String code = DepartmentCodePolicy.normalize(node.getDeptCode());
                if (code != null) {
                    byLowerCode.computeIfAbsent(code.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(node);
                }
            }
        }
        return resolveWithIndex(trimmed, byLowerCode, byIdMap, strictCompleteMode, requireAssignable);
    }

    public static ResolutionResult resolveWithIndex(
        String rawValue,
        Map<String, List<OrganizationNode>> byLowerCode,
        Map<Long, OrganizationNode> byIdMap,
        boolean strictCompleteMode,
        boolean requireAssignable
    ) {
        String trimmed = DepartmentCodePolicy.normalize(rawValue);
        if (trimmed == null) {
            return new ResolutionResult(ResolutionStatus.EMPTY, null, null, null, null);
        }
        List<OrganizationNode> codeMatches = byLowerCode.getOrDefault(trimmed.toLowerCase(Locale.ROOT), List.of());
        if (codeMatches.size() > 1) {
            return new ResolutionResult(
                ResolutionStatus.DUPLICATE_CODE,
                null,
                null,
                DepartmentCodePolicy.ERR_DEPT_CODE_DUPLICATE,
                "部门编码 [" + trimmed + "] 命中多个组织节点"
            );
        }
        OrganizationNode byCode = codeMatches.isEmpty() ? null : codeMatches.get(0);
        OrganizationNode byId = DepartmentCodePolicy.isNumericId(trimmed)
            ? byIdMap.get(Long.parseLong(trimmed))
            : null;
        return evaluateMatch(trimmed, byCode, byId, strictCompleteMode, requireAssignable);
    }

    private static ResolutionResult evaluateMatch(
        String trimmed,
        OrganizationNode byCode,
        OrganizationNode byId,
        boolean strictCompleteMode,
        boolean requireAssignable
    ) {
        // P1 collision rule: if value is BOTH one org's canonical deptCode AND another org's legacy numeric ID -> REJECT!
        if (byCode != null && byId != null && !Objects.equals(byCode.getId(), byId.getId())) {
            return new ResolutionResult(
                ResolutionStatus.AMBIGUOUS_COLLISION,
                null,
                null,
                DepartmentCodePolicy.ERR_DEPT_CODE_AMBIGUOUS_COLLISION,
                "部门值 [" + trimmed + "] 同时命中组织 [" + byCode.getName() + "](deptCode) 与组织 [" + byId.getName() + "](id=" + byId.getId() + ")，存在重号冲突"
            );
        }
        if (byCode != null) {
            if (requireAssignable && !DepartmentCodePolicy.isAssignableDepartment(byCode)) {
                return new ResolutionResult(
                    ResolutionStatus.DISABLED_OR_ROOT,
                    byCode,
                    null,
                    DepartmentCodePolicy.ERR_ORG_DISABLED,
                    "组织 [" + byCode.getName() + "] 已停用或为根节点，不可分配"
                );
            }
            return new ResolutionResult(
                ResolutionStatus.RESOLVED_BY_CODE,
                byCode,
                byCode.getDeptCode().trim(),
                null,
                null
            );
        }
        if (byId != null) {
            if (strictCompleteMode) {
                return new ResolutionResult(
                    ResolutionStatus.NOT_FOUND,
                    null,
                    null,
                    DepartmentCodePolicy.ERR_DEPT_CODE_UNKNOWN,
                    "已完成部门编码统一（COMPLETE），不再接受旧组织节点 ID: " + trimmed
                );
            }
            if (requireAssignable && !DepartmentCodePolicy.isAssignableDepartment(byId)) {
                return new ResolutionResult(
                    ResolutionStatus.DISABLED_OR_ROOT,
                    byId,
                    null,
                    DepartmentCodePolicy.ERR_ORG_DISABLED,
                    "组织 [" + byId.getName() + "] 已停用或为根节点，不可分配"
                );
            }
            String canonical = StringUtils.isNotBlank(byId.getDeptCode())
                ? byId.getDeptCode().trim()
                : String.valueOf(byId.getId());
            return new ResolutionResult(
                ResolutionStatus.RESOLVED_BY_LEGACY_ID,
                byId,
                canonical,
                null,
                null
            );
        }
        return new ResolutionResult(
            ResolutionStatus.NOT_FOUND,
            null,
            null,
            DepartmentCodePolicy.ERR_DEPT_CODE_UNKNOWN,
            "未找到对应的组织部门: " + trimmed
        );
    }

    /**
     * Enforces D36 / F4-TC07: DTS manual edit cannot overwrite department of an active MDM-managed person.
     */
    public void assertDtsCanEditPersonDepartment(AdminKeycloakUser existingUser) {
        if (DepartmentCodePolicy.isPersonDepartmentManagedByMdm(existingUser)) {
            throw new DepartmentCodeException(
                DepartmentCodePolicy.ERR_PERSON_DEPT_MANAGED_BY_MDM,
                HttpStatus.CONFLICT,
                "该人员由 MDM 主数据维护且处于院级启用状态，禁止在 DTS 手工修改所属部门"
            );
        }
    }

    private List<OrganizationNode> findAllByDeptCodeIgnoreCaseSafe(String code) {
        List<OrganizationNode> all = organizationRepository.findAllByDeptCodeIgnoreCase(code);
        if (all != null && !all.isEmpty()) {
            return all;
        }
        // Fallback for unit-test mocks that only stub findFirstByDeptCodeIgnoreCase
        return organizationRepository.findFirstByDeptCodeIgnoreCase(code).map(List::of).orElse(List.of());
    }
}
