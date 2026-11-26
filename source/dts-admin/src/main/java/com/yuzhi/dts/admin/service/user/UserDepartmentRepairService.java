package com.yuzhi.dts.admin.service.user;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.domain.PersonImportRecord;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.repository.PersonImportRecordRepository;
import com.yuzhi.dts.admin.security.TriadAccountRegistry;
import com.yuzhi.dts.admin.service.audit.AuditActionRequest;
import com.yuzhi.dts.admin.service.audit.AuditResultStatus;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.audit.ButtonCodes;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakGroupDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 批量检查并修复人员部门：以 admin 账号快照中已审批的部门为准，把 Keycloak 的部门属性和部门组对齐过去。
 *
 * <p>旧的审批执行流程只改了 {@code dept_code} 属性和快照，没有迁移 Keycloak 部门组，且属性可能写成了组织 ID。
 * 这里不改变任何人的所属部门，只修复同一归属在各处的不一致；归属无法确定、或 Keycloak 部门属性指向另一个部门的记录只报告。
 * 检查和修复都在后台逐人执行，处理每个人前重新读取快照，单人失败不影响其他人，同一时间只允许一个任务。
 */
@Service
public class UserDepartmentRepairService {

    private static final Logger LOG = LoggerFactory.getLogger(UserDepartmentRepairService.class);
    private static final String ATTR_DEPT_CODE = "dept_code";
    private static final String ATTR_DEPT_NAME = "dept_name";

    public enum Mode {
        CHECK,
        REPAIR,
    }

    public enum Outcome {
        CONSISTENT,
        NEEDS_REPAIR,
        REPAIRED,
        SKIPPED,
        FAILED,
    }

    /** 需要修复的差异。 */
    public enum Issue {
        /** Keycloak 的 dept_code/dept_name 与已审批部门不同（含写成组织 ID）。 */
        ATTRIBUTE,
        /** 不在目标部门的 Keycloak 组中。 */
        MISSING_GROUP,
        /** 仍在其他部门的 Keycloak 组中。 */
        OLD_GROUP,
        /** 快照中的部门编码或名称不是组织目录的标准值。 */
        SNAPSHOT,
    }

    /** 无法自动修复、只报告的原因。 */
    public enum SkipReason {
        NO_DEPARTMENT,
        DEPARTMENT_NOT_FOUND,
        DEPARTMENT_AMBIGUOUS,
        DEPARTMENT_UNASSIGNABLE,
        KEYCLOAK_USER_MISSING,
        KEYCLOAK_USER_MISMATCH,
        TARGET_GROUP_MISSING,
        /** Keycloak 部门属性指向另一个现有部门，以哪边为准需要人工确认。 */
        KEYCLOAK_DEPARTMENT_CONFLICT,
        KEYCLOAK_DEPARTMENT_AMBIGUOUS,
        /** 任务开始后账号快照已被删除。 */
        USER_REMOVED,
        CHECK_CHANGED,
        DIRECTORY_BUSY,
    }

    public record UserResult(
        String username,
        String fullName,
        Outcome outcome,
        List<Issue> issues,
        SkipReason skipReason,
        String error,
        String approvedDeptCode,
        String approvedDeptName,
        String keycloakDeptCode,
        String keycloakDeptName,
        List<String> departmentGroups,
        String targetDeptCode,
        String targetDeptName,
        String targetGroupPath,
        String mdmDeptCode,
        boolean mdmDiffers
    ) {
        private UserResult withOutcome(Outcome result, SkipReason reason, String message) {
            return new UserResult(username, fullName, result, issues, reason, message, approvedDeptCode, approvedDeptName,
                keycloakDeptCode, keycloakDeptName, departmentGroups, targetDeptCode, targetDeptName, targetGroupPath,
                mdmDeptCode, mdmDiffers);
        }
    }

    public record RunView(
        String runId,
        Mode mode,
        String status,
        String actor,
        Instant startedAt,
        Instant finishedAt,
        int total,
        int processed,
        Map<Outcome, Integer> outcomes,
        Map<Issue, Integer> issues,
        Map<SkipReason, Integer> skipReasons,
        int mdmDiffers,
        List<UserResult> items,
        String error,
        String auditError
    ) {}

    /** 发起任务时的审计上下文，任务结束后写一条审计。 */
    public record AuditContext(String actor, List<String> actorRoles, String clientIp, String userAgent, String uri, String method) {}

    private record Department(OrganizationNode node, String code, String name, String groupPath, boolean assignable) {}

    private record Directory(
        Map<String, List<Department>> byCode,
        Map<Long, Department> byId,
        Map<String, Department> byGroupId,
        Map<String, Department> byPathWithoutGroup
    ) {}

    private record Resolution(Department department, SkipReason reason) {}

    private record Membership(String id, String path) {}

    private record CheckedDepartment(
        String username, String keycloakId, String snapshotCode, String snapshotName, List<String> snapshotGroups,
        Long organizationId, String targetCode, String targetName, String targetPath, String targetGroupId,
        String keycloakCode, String keycloakName, List<Membership> memberships
    ) {}

    private record Candidate(Long userId, CheckedDepartment before, UserResult preview) {}

    private final AdminUserService adminUserService;
    private final AdminKeycloakUserRepository userRepository;
    private final OrganizationRepository organizationRepository;
    private final PersonImportRecordRepository importRecordRepository;
    private final KeycloakAdminClient keycloakAdminClient;
    private final TriadAccountRegistry triadAccounts;
    private final AuditV2Service auditV2Service;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate readOnlyTransaction;
    private final TransactionTemplate writeTransaction;
    private final Executor executor;
    private volatile Run current;

    @Autowired
    public UserDepartmentRepairService(
        AdminUserService adminUserService,
        AdminKeycloakUserRepository userRepository,
        OrganizationRepository organizationRepository,
        PersonImportRecordRepository importRecordRepository,
        KeycloakAdminClient keycloakAdminClient,
        TriadAccountRegistry triadAccounts,
        AuditV2Service auditV2Service,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager
    ) {
        this(
            adminUserService,
            userRepository,
            organizationRepository,
            importRecordRepository,
            keycloakAdminClient,
            triadAccounts,
            auditV2Service,
            objectMapper,
            transactionManager,
            Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "user-department-repair");
                thread.setDaemon(true);
                return thread;
            })
        );
    }

    UserDepartmentRepairService(
        AdminUserService adminUserService,
        AdminKeycloakUserRepository userRepository,
        OrganizationRepository organizationRepository,
        PersonImportRecordRepository importRecordRepository,
        KeycloakAdminClient keycloakAdminClient,
        TriadAccountRegistry triadAccounts,
        AuditV2Service auditV2Service,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        Executor executor
    ) {
        this.adminUserService = adminUserService;
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.importRecordRepository = importRecordRepository;
        this.keycloakAdminClient = keycloakAdminClient;
        this.triadAccounts = triadAccounts;
        this.auditV2Service = auditV2Service;
        this.objectMapper = objectMapper;
        this.readOnlyTransaction = new TransactionTemplate(transactionManager);
        this.readOnlyTransaction.setReadOnly(true);
        this.writeTransaction = new TransactionTemplate(transactionManager);
        this.executor = executor;
    }

    /** 发起检查或修复。已有任务在执行时抛出 {@link IllegalStateException}。 */
    public synchronized RunView start(Mode mode, AuditContext audit) {
        if (mode != Mode.CHECK) {
            throw new IllegalStateException("请确认最近一次已完成的检查后再修复");
        }
        return startRun(mode, audit, null, List.of());
    }

    public synchronized RunView startRepair(String checkRunId, AuditContext audit) {
        Run check = current;
        if (check == null || !check.runId.equals(checkRunId) || !Objects.equals(check.actor, audit.actor())) {
            throw new IllegalStateException("检查结果已变更或不属于当前管理员，请重新检查");
        }
        List<Candidate> candidates = check.confirmedCandidates();
        if (candidates.isEmpty()) {
            throw new IllegalStateException("请先完成检查并确认需要修复的人员");
        }
        return startRun(Mode.REPAIR, audit, checkRunId, candidates);
    }

    private RunView startRun(Mode mode, AuditContext audit, String checkRunId, List<Candidate> candidates) {
        Run running = current;
        if (running != null && running.isRunning()) {
            throw new IllegalStateException("已有人员部门检查或修复任务正在执行，请等待完成");
        }
        Run run = new Run(mode, audit.actor(), checkRunId);
        current = run;
        try {
            executor.execute(() -> execute(run, audit, candidates));
        } catch (RejectedExecutionException ex) {
            run.finish("后台任务未启动，请重新发起", null);
            throw new IllegalStateException("后台任务未启动，请重新发起", ex);
        }
        return run.view();
    }

    /** 最近一次任务的进度和结果；服务重启后为空。 */
    public Optional<RunView> latest() {
        Run run = current;
        return run == null ? Optional.empty() : Optional.of(run.view());
    }

    private void execute(Run run, AuditContext audit, List<Candidate> candidates) {
        String failure = "任务异常终止，请查看服务日志";
        try {
            Map<String, String> mdmDeptByKeycloakId = new HashMap<>();
            for (PersonImportRecord record : importRecordRepository.findLatestAppliedMdmRecords()) {
                if (record.getKeycloakUserId() != null) {
                    mdmDeptByKeycloakId.putIfAbsent(record.getKeycloakUserId(), record.getDeptCode());
                }
            }
            ManagementCredential credential = new ManagementCredential();
            if (run.mode == Mode.CHECK) {
                checkDirectory(run, credential, mdmDeptByKeycloakId);
            } else {
                run.begin(candidates.size());
                for (Candidate candidate : candidates) {
                    run.add(repairCandidate(run, candidate, credential.token(), mdmDeptByKeycloakId));
                }
            }
            failure = null;
        } catch (RuntimeException ex) {
            LOG.warn("User department {} run {} failed", run.mode, run.runId, ex);
            failure = errorText(ex);
        } finally {
            String auditError = "审计记录未完成，请查看服务日志";
            try {
                auditError = recordAudit(run.completedView(failure), audit, run.checkRunId);
            } finally {
                run.finish(failure, auditError);
            }
        }
    }

    private final class ManagementCredential {
        private AdminUserService.ManagementToken currentToken;

        String token() {
            if (currentToken == null || currentToken.expiresAt() == null || !currentToken.expiresAt().isAfter(Instant.now().plusSeconds(30))) {
                currentToken = adminUserService.resolveDepartmentManagementToken();
            }
            return currentToken.accessToken();
        }
    }

    private void checkDirectory(Run run, ManagementCredential credential, Map<String, String> mdmDeptByKeycloakId) {
        Directory directory = readOnlyTransaction.execute(status -> loadDirectory());
        List<AdminKeycloakUser> users = userRepository
            .findAllExcludingUsernames(triadAccounts.protectedUsernames(), Pageable.unpaged(Sort.by("id")))
            .getContent();
        Map<String, Optional<String>> targetGroupIds = new HashMap<>();
        run.begin(users.size());
        for (AdminKeycloakUser user : users) {
            run.add(process(run, user, credential.token(), directory, mdmDeptByKeycloakId, targetGroupIds, null));
        }
    }

    private UserResult repairCandidate(Run run, Candidate candidate, String token, Map<String, String> mdmDeptByKeycloakId) {
        try {
            return writeTransaction.execute(status -> {
                if (!userRepository.tryLockDirectoryRepair()) {
                    return candidate.preview().withOutcome(Outcome.SKIPPED, SkipReason.DIRECTORY_BUSY, null);
                }
                Optional<AdminKeycloakUser> found = userRepository.findById(candidate.userId());
                if (found.isEmpty()) {
                    return candidate.preview().withOutcome(Outcome.SKIPPED, SkipReason.USER_REMOVED, null);
                }
                AdminKeycloakUser user = found.orElseThrow();
                if (!sameSnapshot(user, candidate.before()) || triadAccounts.isProtectedUsername(user.getUsername())) {
                    return candidate.preview().withOutcome(Outcome.SKIPPED, SkipReason.CHECK_CHANGED, null);
                }
                return process(run, user, token, loadDirectory(), mdmDeptByKeycloakId, new HashMap<>(), candidate);
            });
        } catch (RuntimeException ex) {
            if (keycloakUnavailable(ex) || ex instanceof CannotCreateTransactionException) {
                throw ex;
            }
            LOG.warn("Could not save department repair for {}", candidate.preview().username(), ex);
            return candidate.preview().withOutcome(Outcome.FAILED, null, errorText(ex));
        }
    }

    private static boolean sameSnapshot(AdminKeycloakUser user, CheckedDepartment checked) {
        return Objects.equals(user.getUsername(), checked.username())
            && Objects.equals(user.getKeycloakId(), checked.keycloakId())
            && Objects.equals(user.getDeptCode(), checked.snapshotCode())
            && Objects.equals(user.getDeptName(), checked.snapshotName())
            && groupPaths(user).equals(checked.snapshotGroups());
    }

    private Directory loadDirectory() {
        Map<String, List<Department>> byCode = new HashMap<>();
        Map<Long, Department> byId = new HashMap<>();
        Map<String, Department> byGroupId = new HashMap<>();
        Map<String, Department> byPathWithoutGroup = new HashMap<>();
        for (OrganizationNode node : organizationRepository.findAll(Sort.by("id"))) {
            String groupPath = adminUserService.buildGroupPath(node);
            Department department = new Department(
                node,
                AdminUserService.departmentCode(node),
                StringUtils.trimToNull(node.getName()),
                groupPath,
                AdminUserService.isAssignableDepartment(node)
            );
            String code = StringUtils.trimToNull(node.getDeptCode());
            if (code != null) {
                byCode.computeIfAbsent(code.toLowerCase(Locale.ROOT), key -> new ArrayList<>()).add(department);
            }
            byId.put(node.getId(), department);
            String groupId = StringUtils.trimToNull(node.getKeycloakGroupId());
            if (groupId != null) {
                byGroupId.put(groupId, department);
            } else if (groupPath != null) {
                byPathWithoutGroup.put(groupPath, department);
            }
        }
        return new Directory(byCode, byId, byGroupId, byPathWithoutGroup);
    }

    /** 先按部门编码、再按历史组织 ID 定位；同一个值同时命中两个不同组织时无法确定归属。 */
    private static Resolution resolve(String value, Directory directory) {
        String raw = StringUtils.trimToNull(value);
        if (raw == null) {
            return new Resolution(null, SkipReason.NO_DEPARTMENT);
        }
        List<Department> matches = directory.byCode().getOrDefault(raw.toLowerCase(Locale.ROOT), List.of());
        if (matches.size() > 1) {
            return new Resolution(null, SkipReason.DEPARTMENT_AMBIGUOUS);
        }
        Department byCode = matches.isEmpty() ? null : matches.getFirst();
        Department byId = raw.length() <= 18 && raw.chars().allMatch(Character::isDigit) ? directory.byId().get(Long.parseLong(raw)) : null;
        if (byCode != null && byId != null && byCode != byId) {
            return new Resolution(null, SkipReason.DEPARTMENT_AMBIGUOUS);
        }
        Department department = byCode != null ? byCode : byId;
        return department == null ? new Resolution(null, SkipReason.DEPARTMENT_NOT_FOUND) : new Resolution(department, null);
    }

    private UserResult process(
        Run run,
        AdminKeycloakUser user,
        String token,
        Directory directory,
        Map<String, String> mdmDeptByKeycloakId,
        Map<String, Optional<String>> targetGroupIds,
        Candidate candidate
    ) {
        String approvedCode = StringUtils.trimToNull(user.getDeptCode());
        Resolution resolution = resolve(approvedCode, directory);
        Department target = resolution.department();
        String mdmDept = StringUtils.trimToNull(mdmDeptByKeycloakId.get(user.getKeycloakId()));
        boolean mdmDiffers = mdmDept != null && target != null && resolve(mdmDept, directory).department() != target;
        ResultBuilder result = new ResultBuilder(user, target, mdmDept, mdmDiffers);
        if (target == null) {
            return result.skipped(resolution.reason());
        }
        if (!target.assignable()) {
            return result.skipped(SkipReason.DEPARTMENT_UNASSIGNABLE);
        }
        try {
            String keycloakId = StringUtils.trimToNull(user.getKeycloakId());
            if (keycloakId == null) {
                return result.skipped(SkipReason.KEYCLOAK_USER_MISSING);
            }
            Optional<KeycloakUserDTO> found = keycloakAdminClient.findByIdStrict(keycloakId, token);
            if (found.isEmpty()) {
                return result.skipped(SkipReason.KEYCLOAK_USER_MISSING);
            }
            KeycloakUserDTO keycloakUser = found.orElseThrow();
            if (!keycloakId.equals(keycloakUser.getId()) || !StringUtils.equalsIgnoreCase(user.getUsername(), keycloakUser.getUsername())) {
                return result.skipped(SkipReason.KEYCLOAK_USER_MISMATCH);
            }
            String keycloakDeptCode = single(keycloakUser, ATTR_DEPT_CODE);
            String keycloakDeptName = single(keycloakUser, ATTR_DEPT_NAME);
            result.keycloakDeptCode(keycloakDeptCode);
            Resolution keycloakResolution = resolve(keycloakDeptCode, directory);
            if (keycloakResolution.reason() == SkipReason.DEPARTMENT_AMBIGUOUS) {
                return result.skipped(SkipReason.KEYCLOAK_DEPARTMENT_AMBIGUOUS);
            }
            Department keycloakDepartment = keycloakResolution.department();
            if (keycloakDepartment != null && keycloakDepartment != target) {
                // 登录令牌里的部门取自这个属性，改写它等于给这个人调部门，不能自动处理。
                result.keycloakDeptName(keycloakDepartment.name());
                return result.skipped(SkipReason.KEYCLOAK_DEPARTMENT_CONFLICT);
            }
            String targetGroupId = targetGroupIds
                .computeIfAbsent(String.valueOf(target.node().getId()), id -> findTargetGroup(target, token))
                .orElse(null);
            List<Membership> memberships = readMemberships(keycloakId, token);
            List<Membership> departmentGroups = memberships.stream()
                .filter(group -> group.id().equals(targetGroupId) || departmentOfGroup(group, directory) != null)
                .toList();
            result.departmentGroups(departmentGroups.stream().map(group -> Objects.toString(group.path(), group.id())).toList());
            if (targetGroupId == null && (adminUserService.organizationGroupProvisioningEnabled() || !departmentGroups.isEmpty())) {
                return result.skipped(SkipReason.TARGET_GROUP_MISSING);
            }
            CheckedDepartment observed = new CheckedDepartment(
                user.getUsername(), user.getKeycloakId(), user.getDeptCode(), user.getDeptName(), groupPaths(user),
                target.node().getId(), target.code(), target.name(), target.groupPath(), targetGroupId,
                keycloakDeptCode, keycloakDeptName, memberships
            );
            if (candidate != null && !candidate.before().equals(observed)) {
                return result.skipped(SkipReason.CHECK_CHANGED);
            }
            List<Issue> issues = new ArrayList<>();
            if (targetGroupId != null && departmentGroups.stream().noneMatch(group -> group.id().equals(targetGroupId))) {
                issues.add(Issue.MISSING_GROUP);
            }
            if (departmentGroups.stream().anyMatch(group -> !group.id().equals(targetGroupId))) {
                issues.add(Issue.OLD_GROUP);
            }
            // Some deployed realms only manage dept_code. A missing dept_name is not a repair target.
            if (!Objects.equals(keycloakDeptCode, target.code())
                || (keycloakDeptName != null && target.name() != null && !keycloakDeptName.equals(target.name()))) {
                issues.add(Issue.ATTRIBUTE);
            }
            List<String> expectedPaths = expectedGroupPaths(target, targetGroupId, memberships, directory);
            if (!Objects.equals(user.getDeptCode(), target.code())
                || !Objects.equals(user.getDeptName(), target.name())
                || !groupPaths(user).equals(expectedPaths)) {
                issues.add(Issue.SNAPSHOT);
            }
            result.issues(issues);
            if (issues.isEmpty()) {
                return result.outcome(Outcome.CONSISTENT);
            }
            if (candidate == null) {
                UserResult preview = result.outcome(Outcome.NEEDS_REPAIR);
                run.addCandidate(new Candidate(user.getId(), observed, preview));
                return preview;
            }
            repair(user, keycloakUser, target, targetGroupId, issues, expectedPaths, directory, token);
            return result.outcome(Outcome.REPAIRED);
        } catch (RuntimeException ex) {
            if (keycloakUnavailable(ex)) {
                run.add(result.failed(errorText(ex)));
                throw ex;
            }
            LOG.warn("User department {} failed for {}: {}", run.mode, user.getUsername(), ex.getMessage());
            return result.failed(errorText(ex));
        }
    }

    private List<Membership> readMemberships(String keycloakId, String token) {
        return keycloakAdminClient.listUserGroupsStrict(keycloakId, token).stream().map(group -> {
            if (StringUtils.isBlank(group.getId())) {
                throw new IllegalStateException("Keycloak 用户组缺少标识");
            }
            return new Membership(group.getId(), StringUtils.trimToNull(group.getPath()));
        }).sorted(Comparator.comparing(Membership::id)).toList();
    }

    private static List<String> groupPaths(AdminKeycloakUser user) {
        return user.getGroupPaths() == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(user.getGroupPaths()));
    }

    private static List<String> expectedGroupPaths(
        Department target, String targetGroupId, List<Membership> memberships, Directory directory
    ) {
        Set<String> expected = new LinkedHashSet<>();
        if (target.groupPath() != null) {
            expected.add(target.groupPath());
        }
        for (Membership group : memberships) {
            if (group.path() != null && !group.id().equals(targetGroupId) && departmentOfGroup(group, directory) == null) {
                expected.add(group.path());
            }
        }
        return List.copyOf(expected);
    }

    private Optional<String> findTargetGroup(Department target, String token) {
        String groupId = StringUtils.trimToNull(target.node().getKeycloakGroupId());
        if (groupId != null || target.groupPath() == null) {
            return Optional.ofNullable(groupId);
        }
        return keycloakAdminClient.findGroupByPath(target.groupPath(), token).map(KeycloakGroupDTO::getId).filter(StringUtils::isNotBlank);
    }

    private static Department departmentOfGroup(Membership group, Directory directory) {
        Department department = directory.byGroupId().get(group.id());
        if (department == null && group.path() != null) {
            department = directory.byPathWithoutGroup().get(group.path());
        }
        return department;
    }

    private void repair(
        AdminKeycloakUser user, KeycloakUserDTO keycloakUser, Department target, String targetGroupId,
        List<Issue> issues, List<String> expectedPaths, Directory directory, String token
    ) {
        String keycloakId = keycloakUser.getId();
        if (issues.contains(Issue.ATTRIBUTE)) {
            writeDepartmentAttributes(keycloakUser, target, token);
        }
        if (issues.contains(Issue.MISSING_GROUP) || issues.contains(Issue.OLD_GROUP)) {
            adminUserService.syncDepartmentMembership(keycloakId, target.groupPath(), target.node(), token);
            List<Membership> current = readMemberships(keycloakId, token);
            if (current.stream().noneMatch(group -> group.id().equals(targetGroupId))
                || current.stream().anyMatch(group -> !group.id().equals(targetGroupId) && departmentOfGroup(group, directory) != null)
                || !expectedPaths.equals(expectedGroupPaths(target, targetGroupId, current, directory))) {
                throw new IllegalStateException("Keycloak 部门组回读与检查结果不一致，请重新检查");
            }
        }
        if (issues.contains(Issue.SNAPSHOT)
            && userRepository.updateRepairedDepartment(
                user.getId(), keycloakId, user.getDeptCode(), user.getDeptName(), groupsJson(groupPaths(user)),
                target.code(), target.name(), groupsJson(expectedPaths)
            ) != 1) {
            throw new IllegalStateException("账号快照已变化，请重新检查 Keycloak 和账号部门组");
        }
    }

    private void writeDepartmentAttributes(KeycloakUserDTO keycloakUser, Department target, String token) {
        Map<String, List<String>> attributes = new LinkedHashMap<>(
            keycloakUser.getAttributes() == null ? Map.of() : keycloakUser.getAttributes()
        );
        attributes.put(ATTR_DEPT_CODE, List.of(target.code()));
        boolean writeName = single(keycloakUser, ATTR_DEPT_NAME) != null && target.name() != null;
        if (writeName) {
            attributes.put(ATTR_DEPT_NAME, List.of(target.name()));
        }
        String emailBefore = keycloakUser.getEmail();
        RuntimeException writeFailure = null;
        try {
            keycloakAdminClient.replaceUserAttributes(keycloakUser, attributes, token);
        } catch (RestClientResponseException ex) {
            if (!ex.getStatusCode().is5xxServerError()) {
                throw ex;
            }
            writeFailure = ex;
        } catch (ResourceAccessException ex) {
            writeFailure = ex;
        }
        // A lost response can follow a successful write. Confirm it before changing group memberships.
        Optional<KeycloakUserDTO> confirmed = keycloakAdminClient.findByIdStrict(keycloakUser.getId(), token);
        if (confirmed.isEmpty() || !Objects.equals(target.code(), single(confirmed.orElseThrow(), ATTR_DEPT_CODE))
            || (writeName && !Objects.equals(target.name(), single(confirmed.orElseThrow(), ATTR_DEPT_NAME)))) {
            throw new IllegalStateException("无法确认 Keycloak 部门属性写入，请重新检查", writeFailure);
        }
        if (!Objects.equals(emailBefore, confirmed.orElseThrow().getEmail())) {
            throw new IllegalStateException("写入部门属性后 Keycloak 账号邮箱发生变化，请人工核对该账号");
        }
    }

    private String groupsJson(List<String> paths) {
        try {
            return objectMapper.writeValueAsString(paths);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法保存部门组路径", ex);
        }
    }

    private static boolean keycloakUnavailable(RuntimeException ex) {
        return ex instanceof ResourceAccessException
            || (ex instanceof RestClientResponseException response
                && (response.getStatusCode().is5xxServerError() || Set.of(401, 403, 429).contains(response.getStatusCode().value())));
    }

    private static String errorText(RuntimeException ex) {
        return StringUtils.defaultIfBlank(ex.getMessage(), ex.getClass().getSimpleName());
    }

    private static String single(KeycloakUserDTO user, String key) {
        List<String> values = user.getAttributes() == null ? null : user.getAttributes().get(key);
        return values == null || values.isEmpty() ? null : StringUtils.trimToNull(values.getFirst());
    }

    private String recordAudit(RunView view, AuditContext audit, String checkRunId) {
        boolean repair = view.mode() == Mode.REPAIR;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("runId", view.runId());
        if (checkRunId != null) {
            detail.put("checkRunId", checkRunId);
        }
        detail.put("total", view.total());
        detail.put("processed", view.processed());
        detail.put("status", view.status());
        detail.put("outcomes", view.outcomes());
        detail.put("issues", view.issues());
        detail.put("skipReasons", view.skipReasons());
        List<Map<String, Object>> changed = new ArrayList<>();
        for (UserResult item : view.items()) {
            if (item.outcome() == Outcome.REPAIRED || item.outcome() == Outcome.FAILED) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("username", item.username());
                row.put("outcome", item.outcome());
                row.put("issues", item.issues());
                row.put("beforeDeptCode", item.approvedDeptCode());
                row.put("beforeKeycloakDeptCode", item.keycloakDeptCode());
                row.put("beforeDepartmentGroups", item.departmentGroups());
                row.put("targetDeptCode", item.targetDeptCode());
                row.put("targetGroupPath", item.targetGroupPath());
                if (item.error() != null) {
                    row.put("error", item.error());
                }
                changed.add(row);
            }
        }
        if (!changed.isEmpty()) {
            detail.put("users", changed);
        }
        if (view.error() != null) {
            detail.put("error", view.error());
        }
        String summary = (repair ? "修复人员部门" : "检查人员部门") + switch (view.status()) {
            case "DONE" -> "完成";
            case "PARTIAL" -> "部分完成，请查看处理明细";
            default -> "失败：" + view.error();
        };
        try {
            auditV2Service.record(
                AuditActionRequest
                    .builder(audit.actor(), repair ? ButtonCodes.ORG_USER_DEPT_REPAIR : ButtonCodes.ORG_USER_DEPT_CHECK)
                    .actorRoles(audit.actorRoles())
                    .summary(summary)
                    .result("DONE".equals(view.status()) ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED)
                    .client(audit.clientIp(), audit.userAgent())
                    .request(audit.uri(), audit.method())
                    .detail("detail", detail)
                    .allowEmptyTargets()
                    .build()
            );
            return null;
        } catch (RuntimeException ex) {
            LOG.warn("Failed to record audit for user department run {}", view.runId(), ex);
            return errorText(ex);
        }
    }

    private static final class ResultBuilder {

        private final String username;
        private final String fullName;
        private final String approvedDeptCode;
        private final String approvedDeptName;
        private final Department target;
        private final String mdmDeptCode;
        private final boolean mdmDiffers;
        private String keycloakDeptCode;
        private String keycloakDeptName;
        private List<String> departmentGroups = List.of();
        private List<Issue> issues = List.of();

        ResultBuilder(AdminKeycloakUser user, Department target, String mdmDeptCode, boolean mdmDiffers) {
            this.username = user.getUsername();
            this.fullName = user.getFullName();
            this.approvedDeptCode = StringUtils.trimToNull(user.getDeptCode());
            this.approvedDeptName = StringUtils.trimToNull(user.getDeptName());
            this.target = target;
            this.mdmDeptCode = mdmDeptCode;
            this.mdmDiffers = mdmDiffers;
        }

        void keycloakDeptCode(String value) {
            this.keycloakDeptCode = value;
        }

        void keycloakDeptName(String value) {
            this.keycloakDeptName = value;
        }

        void departmentGroups(List<String> value) {
            this.departmentGroups = List.copyOf(value);
        }

        void issues(List<Issue> value) {
            this.issues = List.copyOf(value);
        }

        UserResult outcome(Outcome outcome) {
            return build(outcome, null, null);
        }

        UserResult skipped(SkipReason reason) {
            return build(Outcome.SKIPPED, reason, null);
        }

        UserResult failed(String error) {
            return build(Outcome.FAILED, null, StringUtils.defaultIfBlank(error, "未知错误"));
        }

        private UserResult build(Outcome outcome, SkipReason reason, String error) {
            return new UserResult(
                username,
                fullName,
                outcome,
                issues,
                reason,
                error,
                approvedDeptCode,
                approvedDeptName,
                keycloakDeptCode,
                keycloakDeptName,
                departmentGroups,
                target == null ? null : target.code(),
                target == null ? null : target.name(),
                target == null ? null : target.groupPath(),
                mdmDeptCode,
                mdmDiffers
            );
        }
    }

    /** 一次任务的进度；工作线程写、请求线程读，统一加锁。 */
    private static final class Run {

        private final String runId = UUID.randomUUID().toString();
        private final Mode mode;
        private final String actor;
        private final String checkRunId;
        private final Instant startedAt = Instant.now();
        private final List<UserResult> results = new ArrayList<>();
        private final List<Candidate> candidates = new ArrayList<>();
        private Instant finishedAt;
        private int total;
        private String error;
        private String auditError;

        Run(Mode mode, String actor, String checkRunId) {
            this.mode = mode;
            this.actor = actor;
            this.checkRunId = checkRunId;
        }

        synchronized boolean isRunning() {
            return finishedAt == null;
        }

        synchronized void begin(int total) {
            this.total = total;
        }

        synchronized void add(UserResult result) {
            results.add(result);
        }

        synchronized void addCandidate(Candidate candidate) {
            candidates.add(candidate);
        }

        synchronized List<Candidate> confirmedCandidates() {
            // 个别人员检查失败只排除这些人；整批失败或审计未写入时不能修复。
            if (mode != Mode.CHECK || finishedAt == null || error != null || auditError != null) {
                return List.of();
            }
            return List.copyOf(candidates);
        }

        synchronized void finish(String error, String auditError) {
            this.error = error;
            this.auditError = auditError;
            this.finishedAt = Instant.now();
        }

        synchronized RunView completedView(String batchError) {
            return view(Instant.now(), batchError, null);
        }

        synchronized RunView view() {
            return view(finishedAt, error, auditError);
        }

        private RunView view(Instant completion, String batchError, String auditFailure) {
            Map<Outcome, Integer> outcomes = new EnumMap<>(Outcome.class);
            Map<Issue, Integer> issues = new EnumMap<>(Issue.class);
            Map<SkipReason, Integer> reasons = new EnumMap<>(SkipReason.class);
            int mdmDiffers = 0;
            List<UserResult> items = new ArrayList<>();
            for (UserResult result : results) {
                outcomes.merge(result.outcome(), 1, Integer::sum);
                result.issues().forEach(issue -> issues.merge(issue, 1, Integer::sum));
                if (result.skipReason() != null) {
                    reasons.merge(result.skipReason(), 1, Integer::sum);
                }
                if (result.mdmDiffers()) {
                    mdmDiffers++;
                }
                if (completion != null && (result.outcome() != Outcome.CONSISTENT || result.mdmDiffers())) {
                    items.add(result);
                }
            }
            String status = status(completion, batchError, outcomes);
            return new RunView(runId, mode, status, actor, startedAt, completion, total, results.size(), outcomes, issues,
                reasons, mdmDiffers, List.copyOf(items), batchError, auditFailure);
        }

        private String status(Instant completion, String batchError, Map<Outcome, Integer> outcomes) {
            if (completion == null) {
                return "RUNNING";
            }
            if (batchError != null) {
                return "FAILED";
            }
            return outcomes.containsKey(Outcome.FAILED) || (mode == Mode.REPAIR && outcomes.containsKey(Outcome.SKIPPED))
                ? "PARTIAL" : "DONE";
        }
    }
}
