package com.yuzhi.dts.admin.service.user;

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
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
        TARGET_GROUP_MISSING,
        /** Keycloak 部门属性指向另一个现有部门，以哪边为准需要人工确认。 */
        KEYCLOAK_DEPARTMENT_CONFLICT,
        /** 任务开始后账号快照已被删除。 */
        USER_REMOVED,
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
    ) {}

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
        Map<String, Department> byCode,
        Map<Long, Department> byId,
        Map<String, Department> byGroupId,
        Map<String, Department> byPathWithoutGroup
    ) {}

    private record Resolution(Department department, SkipReason reason) {}

    private final AdminUserService adminUserService;
    private final AdminKeycloakUserRepository userRepository;
    private final OrganizationRepository organizationRepository;
    private final PersonImportRecordRepository importRecordRepository;
    private final KeycloakAdminClient keycloakAdminClient;
    private final TriadAccountRegistry triadAccounts;
    private final AuditV2Service auditV2Service;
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
        this.readOnlyTransaction = new TransactionTemplate(transactionManager);
        this.readOnlyTransaction.setReadOnly(true);
        this.writeTransaction = new TransactionTemplate(transactionManager);
        this.executor = executor;
    }

    /** 发起检查或修复。已有任务在执行时抛出 {@link IllegalStateException}。 */
    public synchronized RunView start(Mode mode, AuditContext audit) {
        Run running = current;
        if (running != null && running.isRunning()) {
            throw new IllegalStateException("已有人员部门检查或修复任务正在执行，请等待完成");
        }
        Run run = new Run(mode, audit.actor());
        current = run;
        executor.execute(() -> execute(run, audit));
        return run.view();
    }

    /** 最近一次任务的进度和结果；服务重启后为空。 */
    public Optional<RunView> latest() {
        Run run = current;
        return run == null ? Optional.empty() : Optional.of(run.view());
    }

    private void execute(Run run, AuditContext audit) {
        try {
            String token = adminUserService.resolveManagementToken();
            Directory directory = readOnlyTransaction.execute(status -> loadDirectory());
            List<AdminKeycloakUser> users = userRepository
                .findAllExcludingUsernames(triadAccounts.protectedUsernames(), Pageable.unpaged(Sort.by("id")))
                .getContent();
            Map<String, String> mdmDeptByKeycloakId = new HashMap<>();
            for (PersonImportRecord record : importRecordRepository.findLatestAppliedMdmRecords()) {
                if (record.getKeycloakUserId() != null) {
                    mdmDeptByKeycloakId.putIfAbsent(record.getKeycloakUserId(), record.getDeptCode());
                }
            }
            Map<String, Optional<String>> targetGroupIds = new HashMap<>();
            run.begin(users.size());
            for (AdminKeycloakUser listed : users) {
                // 一次任务可能持续几分钟，期间的审批会改快照；每个人都按最新快照判断和保存。
                Optional<AdminKeycloakUser> current = userRepository.findById(listed.getId());
                run.add(
                    current.isEmpty()
                        ? new ResultBuilder(listed, null, null, false).skipped(SkipReason.USER_REMOVED)
                        : process(current.orElseThrow(), run.mode, token, directory, mdmDeptByKeycloakId, targetGroupIds)
                );
            }
            run.finish(null);
        } catch (RuntimeException ex) {
            LOG.warn("User department {} run {} failed", run.mode, run.runId, ex);
            run.finish(ex.getMessage());
        } finally {
            if (run.isRunning()) {
                run.finish("任务异常终止，请查看服务日志");
            }
            recordAudit(run, audit);
        }
    }

    private Directory loadDirectory() {
        Map<String, Department> byCode = new HashMap<>();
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
                byCode.putIfAbsent(code.toLowerCase(Locale.ROOT), department);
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
        Department byCode = directory.byCode().get(raw.toLowerCase(Locale.ROOT));
        Department byId = raw.length() <= 18 && raw.chars().allMatch(Character::isDigit) ? directory.byId().get(Long.parseLong(raw)) : null;
        if (byCode != null && byId != null && byCode != byId) {
            return new Resolution(null, SkipReason.DEPARTMENT_AMBIGUOUS);
        }
        Department department = byCode != null ? byCode : byId;
        return department == null ? new Resolution(null, SkipReason.DEPARTMENT_NOT_FOUND) : new Resolution(department, null);
    }

    private UserResult process(
        AdminKeycloakUser user,
        Mode mode,
        String token,
        Directory directory,
        Map<String, String> mdmDeptByKeycloakId,
        Map<String, Optional<String>> targetGroupIds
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
            Optional<KeycloakUserDTO> found = keycloakAdminClient.findByUsernameStrict(user.getUsername(), token);
            if (found.isEmpty() || StringUtils.isBlank(found.get().getId())) {
                return result.skipped(SkipReason.KEYCLOAK_USER_MISSING);
            }
            KeycloakUserDTO keycloakUser = found.get();
            String keycloakDeptCode = single(keycloakUser, ATTR_DEPT_CODE);
            result.keycloakDeptCode(keycloakDeptCode);
            Department keycloakDepartment = resolve(keycloakDeptCode, directory).department();
            if (keycloakDepartment != null && keycloakDepartment != target) {
                // 登录令牌里的部门取自这个属性，改写它等于给这个人调部门，不能自动处理。
                result.keycloakDeptName(keycloakDepartment.name());
                return result.skipped(SkipReason.KEYCLOAK_DEPARTMENT_CONFLICT);
            }
            String targetGroupId = targetGroupIds
                .computeIfAbsent(String.valueOf(target.node().getId()), id -> findTargetGroup(target, token))
                .orElse(null);
            if (targetGroupId == null && adminUserService.organizationGroupProvisioningEnabled()) {
                return result.skipped(SkipReason.TARGET_GROUP_MISSING);
            }
            List<Issue> issues = new ArrayList<>();
            if (targetGroupId != null) {
                boolean hasTarget = false;
                boolean hasOldGroup = false;
                List<String> departmentGroups = new ArrayList<>();
                for (KeycloakGroupDTO group : keycloakAdminClient.listUserGroupsStrict(keycloakUser.getId(), token)) {
                    Department department = departmentOfGroup(group, directory);
                    if (department == null && !targetGroupId.equals(group.getId())) {
                        continue;
                    }
                    departmentGroups.add(Objects.toString(group.getPath(), group.getId()));
                    if (targetGroupId.equals(group.getId())) {
                        hasTarget = true;
                    } else {
                        hasOldGroup = true;
                    }
                }
                result.departmentGroups(departmentGroups);
                if (!hasTarget) {
                    issues.add(Issue.MISSING_GROUP);
                }
                if (hasOldGroup) {
                    issues.add(Issue.OLD_GROUP);
                }
            }
            if (!Objects.equals(single(keycloakUser, ATTR_DEPT_CODE), target.code()) || !Objects.equals(single(keycloakUser, ATTR_DEPT_NAME), target.name())) {
                issues.add(Issue.ATTRIBUTE);
            }
            if (!Objects.equals(approvedCode, target.code()) || !Objects.equals(StringUtils.trimToNull(user.getDeptName()), target.name())) {
                issues.add(Issue.SNAPSHOT);
            }
            result.issues(issues);
            if (issues.isEmpty()) {
                return result.outcome(Outcome.CONSISTENT);
            }
            if (mode == Mode.CHECK) {
                return result.outcome(Outcome.NEEDS_REPAIR);
            }
            repair(user, keycloakUser, target, issues, token);
            return result.outcome(Outcome.REPAIRED);
        } catch (RuntimeException ex) {
            LOG.warn("User department {} failed for {}: {}", mode, user.getUsername(), ex.getMessage());
            return result.failed(ex.getMessage());
        }
    }

    private Optional<String> findTargetGroup(Department target, String token) {
        String groupId = StringUtils.trimToNull(target.node().getKeycloakGroupId());
        if (groupId != null || target.groupPath() == null) {
            return Optional.ofNullable(groupId);
        }
        return keycloakAdminClient.findGroupByPath(target.groupPath(), token).map(KeycloakGroupDTO::getId).filter(StringUtils::isNotBlank);
    }

    private static Department departmentOfGroup(KeycloakGroupDTO group, Directory directory) {
        Department department = group.getId() == null ? null : directory.byGroupId().get(group.getId());
        if (department == null && group.getPath() != null) {
            department = directory.byPathWithoutGroup().get(group.getPath());
        }
        return department;
    }

    /** 与审批执行一致：先迁移部门组（失败自动恢复），再只改部门两个属性，最后规整快照。 */
    private void repair(AdminKeycloakUser user, KeycloakUserDTO keycloakUser, Department target, List<Issue> issues, String token) {
        AdminUserService.DepartmentMembershipChange membership = null;
        if (issues.contains(Issue.MISSING_GROUP) || issues.contains(Issue.OLD_GROUP)) {
            membership = adminUserService.syncDepartmentMembership(keycloakUser.getId(), target.groupPath(), target.node(), token);
        }
        if (issues.contains(Issue.ATTRIBUTE)) {
            Map<String, List<String>> attributes = new LinkedHashMap<>(keycloakUser.getAttributes() == null ? Map.of() : keycloakUser.getAttributes());
            attributes.put(ATTR_DEPT_CODE, List.of(target.code()));
            attributes.put(ATTR_DEPT_NAME, List.of(target.name()));
            keycloakUser.setAttributes(attributes);
            try {
                keycloakAdminClient.updateUser(keycloakUser.getId(), keycloakUser, token);
            } catch (RuntimeException ex) {
                if (membership != null) {
                    adminUserService.restoreDepartmentMembership(keycloakUser.getId(), membership.addedGroup(), membership.removedGroups(), token, ex);
                }
                throw ex;
            }
        }
        List<String> groupPaths = membership == null ? null : membership.paths();
        writeTransaction.executeWithoutResult(status -> {
            // 只改部门相关列，其他字段以库里当前值为准。
            AdminKeycloakUser current = userRepository
                .findById(user.getId())
                .orElseThrow(() -> new IllegalStateException("账号快照已删除，Keycloak 已对齐但用户列表未更新"));
            current.setDeptCode(target.code());
            current.setDeptName(target.name());
            if (groupPaths != null) {
                current.setGroupPaths(groupPaths);
            }
            userRepository.save(current);
        });
    }

    private static String single(KeycloakUserDTO user, String key) {
        List<String> values = user.getAttributes() == null ? null : user.getAttributes().get(key);
        return values == null || values.isEmpty() ? null : StringUtils.trimToNull(values.getFirst());
    }

    private void recordAudit(Run run, AuditContext audit) {
        RunView view = run.view();
        boolean repair = view.mode() == Mode.REPAIR;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("runId", view.runId());
        detail.put("total", view.total());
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
        String summary = (repair ? "修复人员部门" : "检查人员部门") + (view.error() == null ? "完成" : "失败：" + view.error());
        try {
            auditV2Service.record(
                AuditActionRequest
                    .builder(audit.actor(), repair ? ButtonCodes.ORG_USER_DEPT_REPAIR : ButtonCodes.ORG_USER_DEPT_CHECK)
                    .actorRoles(audit.actorRoles())
                    .summary(summary)
                    .result(view.error() == null ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED)
                    .client(audit.clientIp(), audit.userAgent())
                    .request(audit.uri(), audit.method())
                    .detail("detail", detail)
                    .allowEmptyTargets()
                    .build()
            );
        } catch (RuntimeException ex) {
            // 修复已经执行，不能回退；把审计失败显示在结果里，由管理员补记或排查。
            LOG.warn("Failed to record audit for user department run {}", view.runId(), ex);
            run.auditFailed(StringUtils.defaultIfBlank(ex.getMessage(), ex.getClass().getSimpleName()));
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
        private final Instant startedAt = Instant.now();
        private final List<UserResult> results = new ArrayList<>();
        private Instant finishedAt;
        private int total;
        private String error;
        private String auditError;

        Run(Mode mode, String actor) {
            this.mode = mode;
            this.actor = actor;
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

        synchronized void finish(String error) {
            this.error = error;
            this.finishedAt = Instant.now();
        }

        synchronized void auditFailed(String message) {
            this.auditError = message;
        }

        synchronized RunView view() {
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
                if (result.outcome() != Outcome.CONSISTENT || result.mdmDiffers()) {
                    items.add(result);
                }
            }
            String status = finishedAt == null ? "RUNNING" : error == null ? "DONE" : "FAILED";
            return new RunView(runId, mode, status, actor, startedAt, finishedAt, total, results.size(), outcomes, issues, reasons, mdmDiffers, List.copyOf(items), error, auditError);
        }
    }
}
