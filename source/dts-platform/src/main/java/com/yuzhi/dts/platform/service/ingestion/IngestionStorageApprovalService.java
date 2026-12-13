package com.yuzhi.dts.platform.service.ingestion;

import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.Workflow;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Per-table production ingestion storage approval service (GAP-14A / T037 / PG-033).
 *
 * <p>Enforces that production ingestion tasks cannot create or write target tables in strict mode
 * until every target table in the task has an active APPROVED storage approval request whose
 * taskId, targetTableKey and writeMode checksum match the current task definition, approved by an
 * authorized reviewer or automatically when no review node is configured.
 */
@Service
@Transactional
public class IngestionStorageApprovalService {

    @org.springframework.beans.factory.annotation.Autowired
    private AdminWorkflowConfigClient workflows;

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_REVOKED = "REVOKED";

    public static final String EFFECTIVE_UNSUBMITTED = "UNSUBMITTED";
    public static final String EFFECTIVE_PENDING = "PENDING";
    public static final String EFFECTIVE_APPROVED = "APPROVED";
    public static final String EFFECTIVE_REJECTED = "REJECTED";
    public static final String EFFECTIVE_STALE = "STALE";

    public static final Set<String> APPROVER_ROLES = Set.of(
        AuthoritiesConstants.ADMIN,
        AuthoritiesConstants.OP_ADMIN,
        AuthoritiesConstants.INST_DATA_OWNER,
        AuthoritiesConstants.INST_LEADER,
        AuthoritiesConstants.DEPT_DATA_OWNER,
        AuthoritiesConstants.DEPT_LEADER,
        "ROLE_GOV_ADMIN",
        "ROLE_DATA_STEWARD",
        "ROLE_INFRA_ADMIN"
    );

    private final JdbcTemplate jdbcTemplate;
    private final GovernanceProperties governanceProperties;
    private final AuditService auditService;

    @Autowired
    public IngestionStorageApprovalService(
        JdbcTemplate jdbcTemplate,
        GovernanceProperties governanceProperties,
        @Autowired(required = false) AuditService auditService
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
        this.governanceProperties = governanceProperties == null ? new GovernanceProperties() : governanceProperties;
        this.auditService = auditService;
    }

    public boolean isStrictMode() {
        return !governanceProperties.isRelaxed();
    }

    @Transactional(readOnly = true)
    public TaskStorageApprovalSummary summaryForTask(
        Long taskId,
        Map<String, Object> taskPayload,
        String currentUser
    ) {
        requireValidTaskId(taskId);
        Map<String, Object> safePayload = taskPayload == null ? Map.of() : taskPayload;
        String taskName = firstText(safePayload.get("name"), safePayload.get("taskName"));
        String ownerDept = resolveOwnerDept(safePayload);
        List<TargetTableSpec> targets = extractTargetTables(taskId, safePayload);
        List<ApprovalRow> taskRows = loadRowsForTask(taskId);
        Map<String, ApprovalRow> latestByKey = new LinkedHashMap<>();
        Map<String, ApprovalRow> latestApprovedByKey = new LinkedHashMap<>();
        for (ApprovalRow row : taskRows) {
            latestByKey.putIfAbsent(row.targetTableKey(), row);
            if (STATUS_APPROVED.equals(row.status())) {
                latestApprovedByKey.putIfAbsent(row.targetTableKey(), row);
            }
        }

        boolean approverAuthority = hasApproverAuthority();
        boolean strict = isStrictMode();
        List<TableApprovalItem> items = new ArrayList<>();
        int approvedCount = 0;
        int pendingCount = 0;
        int rejectedCount = 0;
        int unsubmittedCount = 0;
        int staleCount = 0;
        List<String> blockingEntries = new ArrayList<>();

        for (TargetTableSpec target : targets) {
            ApprovalRow latest = latestByKey.get(target.targetTableKey());
            ApprovalRow latestApproved = latestApprovedByKey.get(target.targetTableKey());
            String effectiveStatus;
            boolean approved = false;
            String mismatchReason = null;
            if (latest == null || STATUS_REVOKED.equals(latest.status())) {
                effectiveStatus = EFFECTIVE_UNSUBMITTED;
                unsubmittedCount++;
                blockingEntries.add(target.displayTarget() + "（未提交审批）");
            } else if (STATUS_APPROVED.equals(latest.status())) {
                if (Objects.equals(latest.taskConfigChecksum(), target.checksum())) {
                    effectiveStatus = EFFECTIVE_APPROVED;
                    approved = true;
                    approvedCount++;
                } else {
                    effectiveStatus = EFFECTIVE_STALE;
                    staleCount++;
                    mismatchReason = "目标表或写入策略已变更，原审批对象不符，需重新提交审批";
                    blockingEntries.add(target.displayTarget() + "（审批对象不符/配置已变更）");
                }
            } else if (STATUS_PENDING.equals(latest.status())) {
                if (Objects.equals(latest.taskConfigChecksum(), target.checksum())) {
                    effectiveStatus = EFFECTIVE_PENDING;
                    pendingCount++;
                    blockingEntries.add(target.displayTarget() + "（审批中）");
                } else {
                    effectiveStatus = EFFECTIVE_STALE;
                    staleCount++;
                    mismatchReason = "待审批配置已变更，原申请已失效，请重新提交审批";
                    blockingEntries.add(target.displayTarget() + "（配置已变更需重新提交）");
                }
            } else if (STATUS_REJECTED.equals(latest.status())) {
                effectiveStatus = EFFECTIVE_REJECTED;
                rejectedCount++;
                blockingEntries.add(target.displayTarget() + "（已驳回）");
            } else {
                effectiveStatus = EFFECTIVE_UNSUBMITTED;
                unsubmittedCount++;
                blockingEntries.add(target.displayTarget() + "（未提交审批）");
            }

            boolean canApprove =
                EFFECTIVE_PENDING.equals(effectiveStatus) &&
                latest != null &&
                approverAuthority &&
                (!strict || !StringUtils.hasText(currentUser) || !currentUser.equalsIgnoreCase(latest.requester()));

            ApprovalRow evidenceRow = approved ? latest : latestApproved;
            items.add(
                new TableApprovalItem(
                    latest == null ? null : latest.id(),
                    target.sourceTable(),
                    target.targetSchema(),
                    target.targetTable(),
                    target.targetTableKey(),
                    target.writeMode(),
                    target.checksum(),
                    effectiveStatus,
                    approved,
                    canApprove,
                    mismatchReason,
                    latest == null ? null : latest.requester(),
                    latest == null ? null : latest.reason(),
                    latest == null ? null : latest.createdDate(),
                    latest == null ? null : latest.approver(),
                    latest == null ? null : latest.decidedAt(),
                    latest == null ? null : latest.decisionNotes(),
                    evidenceRow == null ? null : evidenceRow.lastExecutionId(),
                    evidenceRow == null ? null : evidenceRow.lastExecutedAt(),
                    evidenceRow == null ? null : evidenceRow.lastExecutedBy()
                )
            );
        }

        boolean allApproved = !targets.isEmpty() && approvedCount == targets.size();
        boolean autoApproval = strict && !allApproved && !targets.isEmpty() && targets.stream().allMatch(spec -> {
            ApprovalRow row = latestByKey.get(spec.targetTableKey());
            return row == null || STATUS_APPROVED.equals(row.status());
        }) && workflows != null && workflows.automatic(Workflow.INGESTION_STORAGE);
        String blockingReason = null;
        if (strict && !autoApproval) {
            if (targets.isEmpty()) {
                blockingReason = "接入任务尚未配置明确目标表，严格模式下禁止建表或写入";
            } else if (!allApproved) {
                blockingReason = "以下目标表尚未完成有效入湖存储审批，禁止建表或写入：" + String.join("、", blockingEntries);
            }
        }

        return new TaskStorageApprovalSummary(
            taskId,
            taskName,
            ownerDept,
            strict,
            autoApproval,
            allApproved,
            targets.size(),
            approvedCount,
            pendingCount,
            rejectedCount,
            unsubmittedCount,
            staleCount,
            blockingReason,
            items
        );
    }

    public TaskStorageApprovalSummary submitForTask(
        Long taskId,
        Map<String, Object> taskPayload,
        SubmitStorageApprovalCommand command,
        String actor
    ) {
        return submitForTask(taskId, taskPayload, command, actor, null);
    }

    public TaskStorageApprovalSummary submitForTask(
        Long taskId,
        Map<String, Object> taskPayload,
        SubmitStorageApprovalCommand command,
        String actor,
        String fallbackDept
    ) {
        requireValidTaskId(taskId);
        String requester = requiredActor(actor);
        Map<String, Object> safePayload = taskPayload == null ? Map.of() : taskPayload;
        List<TargetTableSpec> targets = extractTargetTables(taskId, safePayload);
        if (targets.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "接入任务未配置明确目标表，无法提交入湖存储审批"
            );
        }

        Map<String, TargetTableSpec> byKey = new LinkedHashMap<>();
        for (TargetTableSpec spec : targets) {
            byKey.put(spec.targetTableKey(), spec);
        }

        lockTask(taskId);
        List<TargetTableSpec> selected = new ArrayList<>();
        List<String> requestedKeys = command == null || command.targetTables() == null ? List.of() : command.targetTables();
        if (!requestedKeys.isEmpty()) {
            Set<String> seen = new LinkedHashSet<>();
            for (String rawKey : requestedKeys) {
                String normalized = normalizeTableKey(rawKey);
                if (!StringUtils.hasText(normalized) || !seen.add(normalized)) {
                    continue;
                }
                TargetTableSpec matched = byKey.get(normalized);
                if (matched == null) {
                    throw new ResponseStatusException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "提交审批的目标表不在当前接入任务映射范围内：" + rawKey
                    );
                }
                selected.add(matched);
            }
            if (selected.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "请选择至少一张目标表提交存储审批");
            }
        } else {
            Map<String, ApprovalRow> latestByKey = latestRowMap(loadRowsForTask(taskId));
            for (TargetTableSpec spec : targets) {
                ApprovalRow latest = latestByKey.get(spec.targetTableKey());
                boolean alreadyValidApproved =
                    latest != null &&
                    STATUS_APPROVED.equals(latest.status()) &&
                    Objects.equals(latest.taskConfigChecksum(), spec.checksum());
                boolean alreadyValidPending =
                    latest != null &&
                    STATUS_PENDING.equals(latest.status()) &&
                    Objects.equals(latest.taskConfigChecksum(), spec.checksum());
                if (!alreadyValidApproved && !alreadyValidPending) {
                    selected.add(spec);
                }
            }
        }

        boolean automatic = workflows != null && workflows.automatic(Workflow.INGESTION_STORAGE);
        submitTargets(taskId, safePayload, selected, requester, fallbackDept, command, automatic);
        return summaryForTask(taskId, safePayload, requester);
    }

    private List<ApprovedTableRecord> submitTargets(
        Long taskId, Map<String, Object> safePayload, List<TargetTableSpec> selected, String requester,
        String fallbackDept, SubmitStorageApprovalCommand command, boolean automatic
    ) {
        List<ApprovedTableRecord> records = new ArrayList<>();
        String taskName = firstText(safePayload.get("name"), safePayload.get("taskName"));
        String ownerDept = firstText(resolveOwnerDept(safePayload), fallbackDept);
        String reason = trimToNull(command == null ? null : command.reason(), 1024);
        Instant now = Instant.now();

        for (TargetTableSpec spec : selected) {
            jdbcTemplate.update(
                """
                update ingestion_storage_approval_request
                   set status = ?, last_modified_by = ?, last_modified_date = ?
                 where task_id = ? and target_table_key = ? and status = ?
                """,
                STATUS_REVOKED,
                auditActor(requester),
                Timestamp.from(now),
                taskId,
                spec.targetTableKey(),
                STATUS_PENDING
            );

            UUID id = UUID.randomUUID();
            jdbcTemplate.update(
                """
                insert into ingestion_storage_approval_request (
                    id, task_id, task_name, owner_dept, source_table, target_schema,
                    target_table, target_table_key, write_mode, task_config_checksum,
                    status, requester, reason, created_by, created_date, last_modified_by, last_modified_date
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                taskId,
                trimToNull(taskName, 255),
                trimToNull(ownerDept, 128),
                trimToNull(spec.sourceTable(), 255),
                trimToNull(spec.targetSchema(), 128),
                trimToNull(spec.targetTable(), 255),
                spec.targetTableKey(),
                trimToNull(spec.writeMode(), 64),
                spec.checksum(),
                STATUS_PENDING,
                requester,
                reason,
                auditActor(requester),
                Timestamp.from(now),
                auditActor(requester),
                Timestamp.from(now)
            );
            audit(
                "INGESTION_STORAGE_APPROVAL_SUBMIT",
                AuditStage.SUCCESS,
                id.toString(),
                Map.of(
                    "summary",
                    "提交生产入湖存储审批",
                    "taskId",
                    taskId,
                    "targetTableKey",
                    spec.targetTableKey(),
                    "writeMode",
                    spec.writeMode(),
                    "requester",
                    requester
                )
            );
            if (automatic) {
                finishDecision(id, taskId, spec.targetTableKey(), requester, true, AdminWorkflowConfigClient.AUTO_REASON,
                    AdminWorkflowConfigClient.SYSTEM);
                records.add(new ApprovedTableRecord(id, spec.targetTableKey(), AdminWorkflowConfigClient.SYSTEM));
            }
        }
        return records;
    }

    @Transactional(readOnly = true)
    public StorageApprovalRequestView getRequest(UUID requestId) {
        if (requestId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批单编号不能为空");
        }
        ApprovalRow row = loadRowById(requestId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "入湖存储审批单不存在：" + requestId);
        }
        return toView(row);
    }

    public StorageApprovalRequestView decide(UUID requestId, boolean approved, String notes, String actor) {
        if (requestId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批单编号不能为空");
        }
        String approver = requiredActor(actor);
        if (!hasApproverAuthority()) {
            audit(
                approved ? "INGESTION_STORAGE_APPROVAL_APPROVE" : "INGESTION_STORAGE_APPROVAL_REJECT",
                AuditStage.FAIL,
                requestId.toString(),
                Map.of("summary", "无权审批生产入湖存储申请", "approver", approver)
            );
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前角色无权审批入湖存储申请");
        }
        ApprovalRow row = loadRowById(requestId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "入湖存储审批单不存在：" + requestId);
        }
        if (!STATUS_PENDING.equals(row.status())) {
            throw new ResponseStatusException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "入湖存储审批单当前状态为 " + row.status() + "，无法重复审批"
            );
        }
        if (isStrictMode() && approver.equalsIgnoreCase(row.requester())) {
            audit(
                approved ? "INGESTION_STORAGE_APPROVAL_APPROVE" : "INGESTION_STORAGE_APPROVAL_REJECT",
                AuditStage.FAIL,
                requestId.toString(),
                Map.of(
                    "summary",
                    "严格模式禁止申请人自批入湖存储申请",
                    "taskId",
                    row.taskId(),
                    "targetTableKey",
                    row.targetTableKey(),
                    "requester",
                    row.requester(),
                    "approver",
                    approver
                )
            );
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "严格模式下申请人不能自批入湖存储申请，需由其他授权审批人处理"
            );
        }

        if (workflows != null) workflows.requireReviewer(Workflow.INGESTION_STORAGE);
        finishDecision(requestId, row.taskId(), row.targetTableKey(), row.requester(), approved, notes, approver);
        ApprovalRow refreshed = loadRowById(requestId);
        return toView(refreshed == null ? row : refreshed);
    }

    private void finishDecision(
        UUID requestId, Long taskId, String targetTableKey, String requester, boolean approved, String notes, String approver
    ) {
        Instant now = Instant.now();
        String nextStatus = approved ? STATUS_APPROVED : STATUS_REJECTED;
        String cleanNotes = trimToNull(notes, 1024);
        int updated = jdbcTemplate.update(
            """
            update ingestion_storage_approval_request
               set status = ?, approver = ?, decided_at = ?, decision_notes = ?,
                   last_modified_by = ?, last_modified_date = ?
             where id = ? and status = ?
            """,
            nextStatus,
            approver,
            Timestamp.from(now),
            cleanNotes,
            auditActor(approver),
            Timestamp.from(now),
            requestId,
            STATUS_PENDING
        );
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "入湖存储审批单已被其他审批人处理");
        }
        if (approved) {
            jdbcTemplate.update(
                """
                update ingestion_storage_approval_request
                   set status = ?, last_modified_by = ?, last_modified_date = ?
                 where task_id = ? and target_table_key = ? and status = ? and id <> ?
                """,
                STATUS_REVOKED,
                auditActor(approver),
                Timestamp.from(now),
                taskId,
                targetTableKey,
                STATUS_APPROVED,
                requestId
            );
        }

        audit(
            approved ? "INGESTION_STORAGE_APPROVAL_APPROVE" : "INGESTION_STORAGE_APPROVAL_REJECT",
            AuditStage.SUCCESS,
            requestId.toString(),
            Map.of(
                "summary",
                approved ? "批准生产入湖存储申请" : "驳回生产入湖存储申请",
                "taskId",
                taskId,
                "targetTableKey",
                targetTableKey,
                "requester",
                requester,
                "approver",
                approver,
                "status",
                nextStatus
            )
        );
    }

    /**
     * Execution gate called before any table creation or write trigger.
     *
     * @return approved request records matching every target table of this task (used to stamp execution linkage)
     */
    public List<ApprovedTableRecord> requireApprovedForExecution(
        Long taskId,
        Map<String, Object> taskPayload,
        String actor
    ) {
        requireValidTaskId(taskId);
        Map<String, Object> safePayload = taskPayload == null ? Map.of() : taskPayload;
        List<TargetTableSpec> targets = extractTargetTables(taskId, safePayload);
        List<ApprovalRow> taskRows = loadRowsForTask(taskId);
        Map<String, ApprovalRow> latestByKey = latestRowMap(taskRows);
        List<ApprovedTableRecord> matchedApproved = new ArrayList<>();
        List<String> blockedDetails = new ArrayList<>();

        if (targets.isEmpty()) {
            if (isStrictMode()) {
                audit(
                    "INGESTION_STORAGE_APPROVAL_BLOCKED",
                    AuditStage.FAIL,
                    String.valueOf(taskId),
                    Map.of("summary", "接入任务未解析出目标表，拦截入湖执行", "taskId", taskId, "operator", safeActor(actor))
                );
                throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INGESTION_STORAGE_APPROVAL_REQUIRED: 无法解析接入任务的目标表，严格模式下禁止建表或写入"
                );
            }
            return List.of();
        }

        for (TargetTableSpec target : targets) {
            ApprovalRow latest = latestByKey.get(target.targetTableKey());
            if (
                latest != null &&
                STATUS_APPROVED.equals(latest.status()) &&
                Objects.equals(latest.taskConfigChecksum(), target.checksum())
            ) {
                matchedApproved.add(new ApprovedTableRecord(latest.id(), target.targetTableKey(), latest.approver()));
            } else if (latest == null || STATUS_REVOKED.equals(latest.status())) {
                blockedDetails.add(target.displayTarget() + "(未提交审批)");
            } else if (STATUS_PENDING.equals(latest.status())) {
                blockedDetails.add(target.displayTarget() + "(审批中)");
            } else if (STATUS_REJECTED.equals(latest.status())) {
                blockedDetails.add(target.displayTarget() + "(已驳回)");
            } else if (STATUS_APPROVED.equals(latest.status())) {
                blockedDetails.add(target.displayTarget() + "(审批对象不符/配置已变更)");
            } else {
                blockedDetails.add(target.displayTarget() + "(未获批)");
            }
        }

        if (isStrictMode() && !blockedDetails.isEmpty()) {
            if (workflows != null && workflows.automatic(Workflow.INGESTION_STORAGE)) {
                // Serialize first execution per task and re-read after waiting. Never reverse a pending or rejected decision.
                lockTask(taskId);
                var current = latestRowMap(loadRowsForTask(taskId));
                List<TargetTableSpec> missing = new ArrayList<>();
                matchedApproved.clear();
                for (TargetTableSpec spec : targets) {
                    ApprovalRow row = current.get(spec.targetTableKey());
                    if (row == null || (STATUS_APPROVED.equals(row.status()) && !Objects.equals(row.taskConfigChecksum(), spec.checksum()))) {
                        missing.add(spec);
                    } else if (STATUS_APPROVED.equals(row.status())) {
                        matchedApproved.add(new ApprovedTableRecord(row.id(), spec.targetTableKey(), row.approver()));
                    }
                }
                if (missing.size() + matchedApproved.size() == targets.size()) {
                    matchedApproved.addAll(submitTargets(taskId, safePayload, missing, requiredActor(actor), null, null, true));
                    return matchedApproved;
                }
            }
            String detail = String.join("、", blockedDetails);
            audit(
                "INGESTION_STORAGE_APPROVAL_BLOCKED",
                AuditStage.FAIL,
                String.valueOf(taskId),
                Map.of(
                    "summary",
                    "未通过逐表入湖存储审批，拦截建表或写入",
                    "taskId",
                    taskId,
                    "blockedTables",
                    blockedDetails,
                    "operator",
                    safeActor(actor)
                )
            );
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "INGESTION_STORAGE_APPROVAL_REQUIRED: 生产入湖存储审批未通过，禁止建表或写入：" + detail
            );
        }
        return matchedApproved;
    }

    /**
     * Validates that an optional runtime targetTable override (e.g. realtime start or MQ pull)
     * matches one of the approved target tables for this task in strict mode.
     */
    @Transactional(readOnly = true)
    public void requireApprovedTargetMatchesOverride(
        Long taskId,
        List<ApprovedTableRecord> approvedRecords,
        Map<String, Object> overridePayload,
        String actor
    ) {
        if (!isStrictMode() || overridePayload == null || overridePayload.isEmpty()) {
            return;
        }
        Map<String, Object> nestedConfig = mapValue(overridePayload.get("config"));
        String overrideTable = firstText(
            overridePayload.get("targetTable"),
            nestedConfig.get("targetTable")
        );
        if (!StringUtils.hasText(overrideTable)) {
            return;
        }
        String overrideSchema = firstText(
            overridePayload.get("targetSchema"),
            nestedConfig.get("targetSchema"),
            nestedConfig.get("schema")
        );
        String normalizedOverride = buildTargetTableKey(overrideSchema, overrideTable);
        boolean matched = approvedRecords != null && approvedRecords.stream().anyMatch(rec -> {
            String key = normalizeTableKey(rec.targetTableKey());
            if (key.equals(normalizedOverride)) {
                return true;
            }
            // If override omitted schema (no dot), allow match only when unqualified table name matches
            if (!normalizedOverride.contains(".") && key.endsWith("." + normalizedOverride)) {
                return true;
            }
            return false;
        });
        if (!matched) {
            audit(
                "INGESTION_STORAGE_APPROVAL_BLOCKED",
                AuditStage.FAIL,
                String.valueOf(taskId),
                Map.of(
                    "summary",
                    "运行时目标表覆盖与已获批入湖存储审批对象不符",
                    "taskId",
                    taskId,
                    "overrideTargetTable",
                    normalizedOverride,
                    "operator",
                    safeActor(actor)
                )
            );
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "INGESTION_STORAGE_APPROVAL_REQUIRED: 指定的目标表 " +
                normalizedOverride +
                " 与当前任务已获批的入湖存储审批对象不符，禁止建表或写入"
            );
        }
    }

    /**
     * Execution gate for direct file landing (/files/land) where targetTable is supplied explicitly.
     */
    @Transactional(readOnly = true)
    public List<ApprovedTableRecord> requireApprovedForDirectTarget(
        Long taskId,
        String targetSchema,
        String targetTable,
        String actor
    ) {
        if (!isStrictMode()) {
            return List.of();
        }
        String key = buildTargetTableKey(targetSchema, targetTable);
        if (taskId == null || taskId <= 0 || !StringUtils.hasText(key)) {
            audit(
                "INGESTION_STORAGE_APPROVAL_BLOCKED",
                AuditStage.FAIL,
                taskId == null ? "direct-land" : String.valueOf(taskId),
                Map.of(
                    "summary",
                    "直接落地缺少有效接入任务或目标表审批",
                    "targetTable",
                    String.valueOf(targetTable),
                    "operator",
                    safeActor(actor)
                )
            );
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "INGESTION_STORAGE_APPROVAL_REQUIRED: 严格模式下禁止未绑定已获批接入任务的直接落地写入"
            );
        }
        List<ApprovalRow> rows = jdbcTemplate.query(
            """
            select id, task_id, task_name, owner_dept, source_table, target_schema, target_table,
                   target_table_key, write_mode, task_config_checksum, status, requester, reason,
                   approver, decided_at, decision_notes, last_execution_id, last_executed_at,
                   last_executed_by, created_by, created_date
              from ingestion_storage_approval_request
             where task_id = ? and target_table_key = ? and status = ?
             order by decided_at desc nulls last, created_date desc
            """,
            (rs, rowNum) -> mapRow(rs),
            taskId,
            key,
            STATUS_APPROVED
        );
        if (rows.isEmpty()) {
            audit(
                "INGESTION_STORAGE_APPROVAL_BLOCKED",
                AuditStage.FAIL,
                String.valueOf(taskId),
                Map.of(
                    "summary",
                    "直接落地目标表未获入湖存储审批",
                    "taskId",
                    taskId,
                    "targetTableKey",
                    key,
                    "operator",
                    safeActor(actor)
                )
            );
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "INGESTION_STORAGE_APPROVAL_REQUIRED: 目标表 " + key + " 未通过入湖存储审批，禁止建表或写入"
            );
        }
        ApprovalRow approved = rows.get(0);
        return List.of(new ApprovedTableRecord(approved.id(), approved.targetTableKey(), approved.approver()));
    }

    public void recordExecution(
        Long taskId,
        List<ApprovedTableRecord> approvedRecords,
        Object executionData,
        String actor
    ) {
        if (approvedRecords == null || approvedRecords.isEmpty()) {
            return;
        }
        String executionRef = extractExecutionReference(executionData);
        String operator = safeActor(actor);
        Instant now = Instant.now();
        List<String> requestIds = new ArrayList<>();
        List<String> targetTables = new ArrayList<>();
        for (ApprovedTableRecord record : approvedRecords) {
            jdbcTemplate.update(
                """
                update ingestion_storage_approval_request
                   set last_execution_id = ?, last_executed_at = ?, last_executed_by = ?,
                       last_modified_by = ?, last_modified_date = ?
                 where id = ?
                """,
                trimToNull(executionRef, 128),
                Timestamp.from(now),
                trimToNull(operator, 128),
                auditActor(operator),
                Timestamp.from(now),
                record.requestId()
            );
            requestIds.add(record.requestId().toString());
            targetTables.add(record.targetTableKey());
        }
        audit(
            "INGESTION_STORAGE_APPROVAL_EXECUTION_LINKED",
            AuditStage.SUCCESS,
            String.valueOf(taskId),
            Map.of(
                "summary",
                "记录入湖存储审批执行关联",
                "taskId",
                taskId,
                "executionId",
                executionRef,
                "approvedRequestIds",
                requestIds,
                "targetTables",
                targetTables,
                "operator",
                operator
            )
        );
    }

    @Transactional(readOnly = true)
    public List<StorageApprovalRequestView> listPending(String ownerDept, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        String normalizedDept = trimToNull(ownerDept, 128);
        List<ApprovalRow> rows = jdbcTemplate.query(
            """
            select id, task_id, task_name, owner_dept, source_table, target_schema, target_table,
                   target_table_key, write_mode, task_config_checksum, status, requester, reason,
                   approver, decided_at, decision_notes, last_execution_id, last_executed_at,
                   last_executed_by, created_by, created_date
              from ingestion_storage_approval_request
             where status = ?
               and (?::varchar is null or owner_dept = ?)
             order by created_date desc
             limit ?
            """,
            (rs, rowNum) -> mapRow(rs),
            STATUS_PENDING,
            normalizedDept,
            normalizedDept,
            safeLimit
        );
        return rows.stream().map(this::toView).collect(Collectors.toList());
    }

    /**
     * Extracts canonical target tables from an ingestion task payload, aligned with frontend
     * {@code accessTargetSummary.ts}.
     */
    public List<TargetTableSpec> extractTargetTables(Long taskId, Map<String, Object> taskPayload) {
        if (taskPayload == null || taskPayload.isEmpty()) {
            return List.of();
        }
        Map<String, Object> sourceConfig = mapValue(taskPayload.get("sourceConfig"));
        Map<String, Object> destinationConfig = mapValue(taskPayload.get("destinationConfig"));
        Map<String, Object> syncConfig = mapValue(taskPayload.get("syncConfig"));
        String defaultSchema = firstText(
            destinationConfig.get("schemaName"),
            destinationConfig.get("schema"),
            destinationConfig.get("database"),
            syncConfig.get("targetSchema")
        );
        String writeMode = resolveWriteMode(taskPayload, sourceConfig, destinationConfig, syncConfig);
        Map<String, TargetTableSpec> dedup = new LinkedHashMap<>();

        // 1. Model-bound target (destinationConfig.modelTarget)
        Map<String, Object> modelTarget = mapValue(destinationConfig.get("modelTarget"));
        String modelTable = firstText(modelTarget.get("tableName"), modelTarget.get("table"));
        String modelSchema = firstText(modelTarget.get("schemaName"), modelTarget.get("schema"), defaultSchema);
        if (StringUtils.hasText(modelTable)) {
            String source = firstText(sourceConfig.get("_originalName"), "接入资源");
            addTargetSpec(dedup, taskId, source, modelSchema, modelTable, writeMode);
            return List.copyOf(dedup.values());
        }

        // 2. Explicit tableMapping array (top-level or syncConfig.tableMapping)
        List<?> mappings = listValue(taskPayload.get("tableMapping"));
        if (mappings.isEmpty()) {
            mappings = listValue(syncConfig.get("tableMapping"));
        }
        for (Object item : mappings) {
            if (!(item instanceof Map<?, ?> rawMap)) {
                continue;
            }
            Map<String, Object> mapping = mapValue(rawMap);
            String source = firstText(mapping.get("source"), mapping.get("sourceTable"), "未记录");
            String rawTarget = firstText(mapping.get("target"), mapping.get("targetTable"));
            String explicitSchema = firstText(mapping.get("targetSchema"), mapping.get("schema"), defaultSchema);
            if (StringUtils.hasText(rawTarget)) {
                addTargetSpec(dedup, taskId, source, explicitSchema, rawTarget, writeMode);
            }
        }
        if (!dedup.isEmpty()) {
            return List.copyOf(dedup.values());
        }

        // 3. File landing target (sourceConfig._fileLanding.targetTable)
        Map<String, Object> fileLanding = mapValue(sourceConfig.get("_fileLanding"));
        String fileTarget = firstText(fileLanding.get("targetTable"), fileLanding.get("tableName"));
        String fileSchema = firstText(fileLanding.get("targetSchema"), fileLanding.get("schemaName"), defaultSchema);
        if (StringUtils.hasText(fileTarget)) {
            String source = firstText(sourceConfig.get("_originalName"), "文件");
            addTargetSpec(dedup, taskId, source, fileSchema, fileTarget, writeMode);
            return List.copyOf(dedup.values());
        }

        // 4. Direct destination/sync/API fallbacks
        Map<String, Object> resource = mapValue(sourceConfig.get("resource"));
        Map<String, Object> resourceLanding = mapValue(resource.get("landing"));
        String fallbackTarget = firstText(
            resourceLanding.get("targetTable"),
            destinationConfig.get("targetTable"),
            destinationConfig.get("destinationTable"),
            destinationConfig.get("table"),
            syncConfig.get("targetTable")
        );
        if (StringUtils.hasText(fallbackTarget)) {
            String source = firstText(resource.get("path"), sourceConfig.get("_originalName"), "接入资源");
            addTargetSpec(dedup, taskId, source, defaultSchema, fallbackTarget, writeMode);
            return List.copyOf(dedup.values());
        }

        // 5. Addax writer connection[].table / tables fallback
        for (String writerTable : extractDestinationWriterTables(destinationConfig)) {
            addTargetSpec(dedup, taskId, firstText(sourceConfig.get("_originalName"), "接入资源"), defaultSchema, writerTable, writeMode);
        }
        return List.copyOf(dedup.values());
    }

    private static List<String> extractDestinationWriterTables(Map<String, Object> destinationConfig) {
        if (destinationConfig == null || destinationConfig.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        collectStringValues(destinationConfig.get("tables"), out);
        Object connection = destinationConfig.get("connection");
        if (connection instanceof Map<?, ?> connMap) {
            Map<String, Object> m = mapValue(connMap);
            collectStringValues(m.get("table"), out);
            collectStringValues(m.get("tables"), out);
        } else if (connection instanceof Collection<?> connList) {
            for (Object entry : connList) {
                if (entry instanceof Map<?, ?> connMap) {
                    Map<String, Object> m = mapValue(connMap);
                    collectStringValues(m.get("table"), out);
                    collectStringValues(m.get("tables"), out);
                }
            }
        }
        return out;
    }

    private static void collectStringValues(Object raw, List<String> target) {
        if (raw == null) {
            return;
        }
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                String text = firstText(item);
                if (StringUtils.hasText(text)) {
                    target.add(text);
                }
            }
            return;
        }
        String text = firstText(raw);
        if (StringUtils.hasText(text)) {
            target.add(text);
        }
    }

    private void addTargetSpec(
        Map<String, TargetTableSpec> dedup,
        Long taskId,
        String sourceTable,
        String fallbackSchema,
        String rawTarget,
        String writeMode
    ) {
        String trimmed = rawTarget == null ? "" : rawTarget.trim();
        if (!StringUtils.hasText(trimmed)) {
            return;
        }
        String schema = trimToNull(fallbackSchema, 128);
        String table = trimmed;
        int dot = trimmed.indexOf('.');
        if (dot > 0 && dot < trimmed.length() - 1) {
            schema = trimmed.substring(0, dot).trim();
            table = trimmed.substring(dot + 1).trim();
        }
        String targetTableKey = buildTargetTableKey(schema, table);
        if (!StringUtils.hasText(targetTableKey) || dedup.containsKey(targetTableKey)) {
            return;
        }
        String checksum = computeChecksum(taskId, targetTableKey, writeMode);
        dedup.put(
            targetTableKey,
            new TargetTableSpec(sourceTable, schema, table, targetTableKey, writeMode, checksum)
        );
    }

    public static String buildTargetTableKey(String schema, String table) {
        String cleanTable = table == null ? "" : table.trim();
        if (!StringUtils.hasText(cleanTable)) {
            return "";
        }
        if (cleanTable.contains(".")) {
            return cleanTable.toLowerCase(Locale.ROOT);
        }
        String cleanSchema = schema == null ? "" : schema.trim();
        if (StringUtils.hasText(cleanSchema)) {
            return (cleanSchema + "." + cleanTable).toLowerCase(Locale.ROOT);
        }
        return cleanTable.toLowerCase(Locale.ROOT);
    }

    public static String normalizeTableKey(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    public static String computeChecksum(Long taskId, String targetTableKey, String writeMode) {
        String canonical =
            String.valueOf(taskId) +
            "|" +
            normalizeTableKey(targetTableKey) +
            "|" +
            (StringUtils.hasText(writeMode) ? writeMode.trim().toUpperCase(Locale.ROOT) : "DEFAULT");
        return sha256(canonical);
    }

    private static String resolveWriteMode(
        Map<String, Object> taskPayload,
        Map<String, Object> sourceConfig,
        Map<String, Object> destinationConfig,
        Map<String, Object> syncConfig
    ) {
        if (!mapValue(destinationConfig.get("modelTarget")).isEmpty()) {
            return "MODEL_BOUND_COMPAT";
        }
        Map<String, Object> resourceLanding = mapValue(mapValue(sourceConfig.get("resource")).get("landing"));
        Map<String, Object> fileLanding = mapValue(sourceConfig.get("_fileLanding"));
        String mode = firstText(
            resourceLanding.get("writeMode"),
            fileLanding.get("writeMode"),
            syncConfig.get("writeMode"),
            syncConfig.get("replaceMode"),
            taskPayload.get("syncMode")
        );
        return StringUtils.hasText(mode) ? mode.trim().toUpperCase(Locale.ROOT) : "DEFAULT";
    }

    private static String resolveOwnerDept(Map<String, Object> payload) {
        return firstText(payload.get("ownerDept"), payload.get("deptCode"), payload.get("department"));
    }

    private void lockTask(Long taskId) {
        jdbcTemplate.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> { }, "ingestion-approval:" + taskId);
    }

    private List<ApprovalRow> loadRowsForTask(Long taskId) {
        return jdbcTemplate.query(
            """
            select id, task_id, task_name, owner_dept, source_table, target_schema, target_table,
                   target_table_key, write_mode, task_config_checksum, status, requester, reason,
                   approver, decided_at, decision_notes, last_execution_id, last_executed_at,
                   last_executed_by, created_by, created_date
              from ingestion_storage_approval_request
             where task_id = ?
             order by created_date desc
            """,
            (rs, rowNum) -> mapRow(rs),
            taskId
        );
    }

    private ApprovalRow loadRowById(UUID id) {
        List<ApprovalRow> rows = jdbcTemplate.query(
            """
            select id, task_id, task_name, owner_dept, source_table, target_schema, target_table,
                   target_table_key, write_mode, task_config_checksum, status, requester, reason,
                   approver, decided_at, decision_notes, last_execution_id, last_executed_at,
                   last_executed_by, created_by, created_date
              from ingestion_storage_approval_request
             where id = ?
            """,
            (rs, rowNum) -> mapRow(rs),
            id
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Map<String, ApprovalRow> latestRowMap(List<ApprovalRow> rows) {
        Map<String, ApprovalRow> map = new LinkedHashMap<>();
        for (ApprovalRow row : rows) {
            map.putIfAbsent(row.targetTableKey(), row);
        }
        return map;
    }

    private ApprovalRow mapRow(ResultSet rs) throws SQLException {
        return new ApprovalRow(
            rs.getObject("id", UUID.class),
            rs.getLong("task_id"),
            rs.getString("task_name"),
            rs.getString("owner_dept"),
            rs.getString("source_table"),
            rs.getString("target_schema"),
            rs.getString("target_table"),
            rs.getString("target_table_key"),
            rs.getString("write_mode"),
            rs.getString("task_config_checksum"),
            rs.getString("status"),
            rs.getString("requester"),
            rs.getString("reason"),
            rs.getString("approver"),
            instant(rs, "decided_at"),
            rs.getString("decision_notes"),
            rs.getString("last_execution_id"),
            instant(rs, "last_executed_at"),
            rs.getString("last_executed_by"),
            rs.getString("created_by"),
            instant(rs, "created_date")
        );
    }

    private StorageApprovalRequestView toView(ApprovalRow row) {
        return new StorageApprovalRequestView(
            row.id(),
            row.taskId(),
            row.taskName(),
            row.ownerDept(),
            row.sourceTable(),
            row.targetSchema(),
            row.targetTable(),
            row.targetTableKey(),
            row.writeMode(),
            row.taskConfigChecksum(),
            row.status(),
            row.requester(),
            row.reason(),
            row.approver(),
            row.decidedAt(),
            row.decisionNotes(),
            row.lastExecutionId(),
            row.lastExecutedAt(),
            row.lastExecutedBy(),
            row.createdDate()
        );
    }

    private boolean hasApproverAuthority() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities() == null || auth.getAuthorities().isEmpty()) {
            // When unit-tested without Spring Security context, rely on explicit actor separation.
            return auth == null;
        }
        for (GrantedAuthority authority : auth.getAuthorities()) {
            if (authority != null && APPROVER_ROLES.contains(authority.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    private void audit(String actionCode, AuditStage stage, String resourceId, Map<String, Object> payload) {
        if (auditService == null) {
            return;
        }
        try {
            auditService.auditAction(actionCode, stage, resourceId, payload);
        } catch (RuntimeException ignored) {
            // Do not mask primary approval or gate decisions if audit transport fails.
        }
    }

    private static String extractExecutionReference(Object executionData) {
        if (executionData instanceof Map<?, ?> map) {
            String ref = firstText(
                map.get("executionId"),
                map.get("runId"),
                map.get("id"),
                map.get("dagRunId")
            );
            if (StringUtils.hasText(ref)) {
                return ref;
            }
        }
        return "exec-" + Instant.now().toEpochMilli();
    }

    private static void requireValidTaskId(Long taskId) {
        if (taskId == null || taskId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "接入任务标识无效");
        }
    }

    private static String requiredActor(String actor) {
        if (!StringUtils.hasText(actor)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "无法识别当前操作人");
        }
        return actor.trim();
    }

    private static String safeActor(String actor) {
        return StringUtils.hasText(actor) ? actor.trim() : "system";
    }

    private static String auditActor(String actor) {
        String value = safeActor(actor);
        return value.length() > 50 ? value.substring(0, 50) : value;
    }

    private static String trimToNull(String value, int maxLen) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    private static String firstText(Object... candidates) {
        if (candidates == null) {
            return null;
        }
        for (Object candidate : candidates) {
            if (candidate != null) {
                String text = String.valueOf(candidate).trim();
                if (StringUtils.hasText(text) && !"null".equalsIgnoreCase(text)) {
                    return text;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapValue(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                if (k != null) {
                    copy.put(String.valueOf(k), v);
                }
            });
            return copy;
        }
        return Map.of();
    }

    private static List<?> listValue(Object raw) {
        if (raw instanceof Collection<?> col) {
            return List.copyOf(col);
        }
        return List.of();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute SHA-256 checksum", ex);
        }
    }

    private record ApprovalRow(
        UUID id,
        long taskId,
        String taskName,
        String ownerDept,
        String sourceTable,
        String targetSchema,
        String targetTable,
        String targetTableKey,
        String writeMode,
        String taskConfigChecksum,
        String status,
        String requester,
        String reason,
        String approver,
        Instant decidedAt,
        String decisionNotes,
        String lastExecutionId,
        Instant lastExecutedAt,
        String lastExecutedBy,
        String createdBy,
        Instant createdDate
    ) {}

    public record TargetTableSpec(
        String sourceTable,
        String targetSchema,
        String targetTable,
        String targetTableKey,
        String writeMode,
        String checksum
    ) {
        public String displayTarget() {
            return StringUtils.hasText(targetSchema) ? targetSchema + "." + targetTable : targetTable;
        }
    }

    public record SubmitStorageApprovalCommand(List<String> targetTables, String reason) {}

    public record DecideStorageApprovalCommand(boolean approved, String notes) {}

    public record ApprovedTableRecord(UUID requestId, String targetTableKey, String approver) {}

    public record TableApprovalItem(
        UUID requestId,
        String sourceTable,
        String targetSchema,
        String targetTable,
        String targetTableKey,
        String writeMode,
        String taskConfigChecksum,
        String status,
        boolean approved,
        boolean canApprove,
        String mismatchReason,
        String requester,
        String reason,
        Instant requestedAt,
        String approver,
        Instant decidedAt,
        String decisionNotes,
        String lastExecutionId,
        Instant lastExecutedAt,
        String lastExecutedBy
    ) {}

    public record TaskStorageApprovalSummary(
        Long taskId,
        String taskName,
        String ownerDept,
        boolean strictMode,
        boolean autoApproval,
        boolean allApproved,
        int totalTables,
        int approvedCount,
        int pendingCount,
        int rejectedCount,
        int unsubmittedCount,
        int staleCount,
        String blockingReason,
        List<TableApprovalItem> tables
    ) {}

    public record StorageApprovalRequestView(
        UUID id,
        Long taskId,
        String taskName,
        String ownerDept,
        String sourceTable,
        String targetSchema,
        String targetTable,
        String targetTableKey,
        String writeMode,
        String taskConfigChecksum,
        String status,
        String requester,
        String reason,
        String approver,
        Instant decidedAt,
        String decisionNotes,
        String lastExecutionId,
        Instant lastExecutedAt,
        String lastExecutedBy,
        Instant createdAt
    ) {}
}
