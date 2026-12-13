package com.yuzhi.dts.platform.service.filling;

import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.Workflow;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.filling.FillForm;
import com.yuzhi.dts.platform.domain.filling.FillSubmission;
import com.yuzhi.dts.platform.domain.filling.FillTask;
import com.yuzhi.dts.platform.repository.filling.FillFormRepository;
import com.yuzhi.dts.platform.repository.filling.FillSubmissionRepository;
import com.yuzhi.dts.platform.repository.filling.FillTaskRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.DepartmentUtils;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * Lightweight Data Filling service (v2.2.5 S3/T01-T05):
 * Form design -> Task dispatch -> Online filling & validation -> Review & ODS landing -> Summary & Excel import/export.
 */
@Service
@Transactional
public class DataFillingService {

    @org.springframework.beans.factory.annotation.Autowired
    private AdminWorkflowConfigClient workflows;

    private static final Pattern SAFE_IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final int MAX_ROWS_PER_SUBMISSION = 2000;
    private static final int MAX_ROWS_PER_QUERY = 500;
    private static final int MAX_ROWS_PER_EXPORT = 2000;
    private static final DateTimeFormatter SLASH_DATE_FORMATTER = DateTimeFormatter
        .ofPattern("uuuu/MM/dd")
        .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter SPACE_DATETIME_FORMATTER = DateTimeFormatter
        .ofPattern("uuuu-MM-dd HH:mm:ss")
        .withResolverStyle(ResolverStyle.STRICT);
    private static final Set<String> VALID_BOOLEAN_VALUES = Set.of("true", "false", "1", "0", "是", "否");

    public record FieldSpec(
        String name,
        String label,
        String type,
        boolean required,
        List<String> options,
        String defaultValue
    ) {}

    private record RecordRow(FillTask task, Map<String, Object> values) {}

    private record RecordExport(List<FieldSpec> fields, List<RecordRow> rows) {}

    private final FillFormRepository formRepo;
    private final FillTaskRepository taskRepo;
    private final FillSubmissionRepository submissionRepo;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;

    public DataFillingService(
        FillFormRepository formRepo,
        FillTaskRepository taskRepo,
        FillSubmissionRepository submissionRepo,
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper,
        AuditService auditService
    ) {
        this.formRepo = formRepo;
        this.taskRepo = taskRepo;
        this.submissionRepo = submissionRepo;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
    }

    // ==================== S3/T01: Form Design ====================

    @Transactional(readOnly = true)
    public List<FillForm> listForms(String status, String keyword) {
        String normStatus = trimToNull(status);
        String kw = trimToNull(keyword);
        return formRepo
            .findAllByOrderByUpdatedAtDesc()
            .stream()
            .filter(f -> normStatus == null || normStatus.equalsIgnoreCase(f.getStatus()))
            .filter(f -> {
                if (kw == null) return true;
                String l = kw.toLowerCase(Locale.ROOT);
                return (f.getName() != null && f.getName().toLowerCase(Locale.ROOT).contains(l)) ||
                    (f.getCode() != null && f.getCode().toLowerCase(Locale.ROOT).contains(l)) ||
                    (f.getTargetTable() != null && f.getTargetTable().toLowerCase(Locale.ROOT).contains(l));
            })
            .toList();
    }

    @Transactional(readOnly = true)
    public FillForm getForm(UUID id) {
        return formRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "填报表单不存在"));
    }

    public FillForm createForm(Map<String, Object> body, String actor, String dept) {
        String code = requiredText(body, "code").toUpperCase(Locale.ROOT);
        if (formRepo.findByCodeIgnoreCase(code).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "表单编码已存在：" + code);
        }
        String name = requiredText(body, "name");
        String targetSchema = StringUtils.hasText(text(body.get("targetSchema")))
            ? validateIdent(text(body.get("targetSchema")), "targetSchema")
            : "ods";
        String targetTable = validateIdent(requiredText(body, "targetTable"), "targetTable");
        List<FieldSpec> fields = parseAndValidateFields(body.get("fields"));

        FillForm form = new FillForm();
        form.setId(UUID.randomUUID());
        form.setCode(code);
        form.setName(name);
        form.setDescription(trimToNull(text(body.get("description"))));
        form.setTargetSchema(targetSchema);
        form.setTargetTable(targetTable);
        form.setFieldsJson(toJson(fields));
        form.setVersion(1);
        form.setStatus("DRAFT");
        form.setOwnerDept(trimToNull(text(body.get("ownerDept"))) != null ? trimToNull(text(body.get("ownerDept"))) : dept);
        form.setCreatedBy(actor);
        FillForm saved = formRepo.save(form);
        auditService.auditAction("FILLING_FORM_CREATE", AuditStage.SUCCESS, saved.getId().toString(), Map.of("code", code, "name", name));
        return saved;
    }

    public FillForm updateForm(UUID id, Map<String, Object> body) {
        FillForm form = getForm(id);
        String previousSchema = form.getTargetSchema();
        String previousTable = form.getTargetTable();
        String previousFields = form.getFieldsJson();
        if (body.get("name") != null && StringUtils.hasText(text(body.get("name")))) {
            form.setName(text(body.get("name")).trim());
        }
        if (body.get("description") != null) {
            form.setDescription(trimToNull(text(body.get("description"))));
        }
        if (body.get("targetSchema") != null && StringUtils.hasText(text(body.get("targetSchema")))) {
            form.setTargetSchema(validateIdent(text(body.get("targetSchema")), "targetSchema"));
        }
        if (body.get("targetTable") != null && StringUtils.hasText(text(body.get("targetTable")))) {
            form.setTargetTable(validateIdent(text(body.get("targetTable")), "targetTable"));
        }
        if (body.get("fields") != null) {
            List<FieldSpec> fields = parseAndValidateFields(body.get("fields"));
            form.setFieldsJson(toJson(fields));
        }
        if (!Objects.equals(previousSchema, form.getTargetSchema()) ||
            !Objects.equals(previousTable, form.getTargetTable()) ||
            !Objects.equals(previousFields, form.getFieldsJson())) {
            form.setStatus("DRAFT");
        }
        int nextVersion = (form.getVersion() == null || form.getVersion() < 1) ? 2 : form.getVersion() + 1;
        form.setVersion(nextVersion);
        form.setUpdatedAt(Instant.now());
        return formRepo.save(form);
    }

    public FillForm publishForm(UUID id, String actor) {
        FillForm form = getForm(id);
        List<FieldSpec> fields = parseFieldsJson(form.getFieldsJson());
        if (fields.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "发布前请至少配置一个填报字段");
        }
        ensureTargetTable(form.getTargetSchema(), form.getTargetTable(), fields);
        form.setStatus("PUBLISHED");
        form.setUpdatedAt(Instant.now());
        FillForm saved = formRepo.save(form);
        auditService.auditAction(
            "FILLING_FORM_PUBLISH",
            AuditStage.SUCCESS,
            saved.getId().toString(),
            Map.of("code", saved.getCode(), "targetTable", saved.getTargetSchema() + "." + saved.getTargetTable(), "actor", actor)
        );
        return saved;
    }

    public void deleteForm(UUID id) {
        formRepo.deleteById(id);
    }

    // ==================== S3/T02: Task Dispatch ====================

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listTasks(UUID formId, String status) {
        List<FillTask> tasks = formId != null
            ? taskRepo.findByFormIdOrderByCreatedAtDesc(formId)
            : taskRepo.findAllByOrderByCreatedAtDesc();
        String normStatus = trimToNull(status);
        Map<UUID, FillForm> formsById = new LinkedHashMap<>();
        formRepo.findAll().forEach(f -> formsById.put(f.getId(), f));

        String currentUser = SecurityUtils.getCurrentUserLogin().orElse(null);
        String currentDept = SecurityUtils.getCurrentUserDept().orElse(null);
        boolean fullScope = hasFullScope();

        List<Map<String, Object>> out = new ArrayList<>();
        for (FillTask t : tasks) {
            if (normStatus != null && !normStatus.equalsIgnoreCase(t.getStatus())) continue;
            FillForm form = formsById.get(t.getFormId());
            if (!isTaskVisible(t, form, currentUser, currentDept, fullScope)) continue;
            out.add(toTaskView(t, form, null));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listMyTasks(String userLogin, String userDept) {
        Map<UUID, FillForm> formsById = new LinkedHashMap<>();
        formRepo.findAll().forEach(f -> formsById.put(f.getId(), f));
        List<Map<String, Object>> out = new ArrayList<>();
        for (FillTask t : taskRepo.findAllByOrderByCreatedAtDesc()) {
            if (!isAssignedToUser(t, userLogin, userDept)) continue;
            FillSubmission latest = submissionRepo
                .findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(t.getId(), userLogin)
                .orElse(null);
            out.add(toTaskView(t, formsById.get(t.getFormId()), latest));
        }
        return out;
    }

    public FillTask createTask(Map<String, Object> body, String actor) {
        UUID formId = UUID.fromString(requiredText(body, "formId"));
        FillForm form = getForm(formId);
        if (!"PUBLISHED".equalsIgnoreCase(form.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先发布填报表单后再下发任务");
        }
        String title = requiredText(body, "title");
        FillTask task = new FillTask();
        task.setId(UUID.randomUUID());
        task.setFormId(formId);
        task.setFormVersion(form.getVersion() != null && form.getVersion() > 0 ? form.getVersion() : 1);
        task.setFieldsSnapshotJson(form.getFieldsJson());
        task.setTargetSchemaSnapshot(form.getTargetSchema());
        task.setTargetTableSnapshot(form.getTargetTable());
        task.setTitle(title);
        task.setPeriodKey(trimToNull(text(body.get("periodKey"))));
        task.setAssigneeLogin(trimToNull(text(body.get("assigneeLogin"))));
        task.setAssigneeDept(trimToNull(text(body.get("assigneeDept"))));
        String dueStr = trimToNull(text(body.get("dueAt")));
        if (dueStr != null) {
            try {
                task.setDueAt(Instant.parse(dueStr));
            } catch (Exception ignored) {}
        }
        task.setStatus("OPEN");
        task.setCreatedBy(actor);
        FillTask saved = taskRepo.save(task);
        auditService.auditAction(
            "FILLING_TASK_CREATE",
            AuditStage.SUCCESS,
            saved.getId().toString(),
            Map.of("title", title, "formId", formId.toString(), "formVersion", saved.getFormVersion())
        );
        return saved;
    }

    public FillTask closeTask(UUID id) {
        FillTask task = taskRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "填报任务不存在"));
        task.setStatus("CLOSED");
        task.setUpdatedAt(Instant.now());
        return taskRepo.save(task);
    }

    // ==================== S3/T03: Online Filling, Validation & Review ====================

    public Map<String, Object> saveOrSubmitRows(
        UUID taskId,
        List<Map<String, Object>> rows,
        boolean submit,
        String actor,
        String dept
    ) {
        FillTask task = taskRepo
            .findById(taskId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "填报任务不存在"));
        if (!"OPEN".equalsIgnoreCase(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该填报任务已关闭");
        }
        assertTaskAssignee(task, actor, dept);
        FillForm form = getForm(task.getFormId());

        List<FieldSpec> fields = resolveTaskFields(task, form);
        List<Map<String, Object>> safeRows = rows != null ? rows : List.of();
        if (safeRows.size() > MAX_ROWS_PER_SUBMISSION) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次填报最多支持 " + MAX_ROWS_PER_SUBMISSION + " 行");
        }

        List<Map<String, Object>> errors = validateRows(fields, safeRows);
        if (submit) {
            if (safeRows.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "提交前请至少填报 1 行数据");
            }
            if (!errors.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数据校验未通过：" + errors.get(0).get("message"));
            }
        }

        FillSubmission sub = submissionRepo
            .findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(taskId, actor)
            .filter(existing -> "DRAFT".equalsIgnoreCase(existing.getStatus()) || "REJECTED".equalsIgnoreCase(existing.getStatus()))
            .orElseGet(() -> {
                FillSubmission created = new FillSubmission();
                created.setId(UUID.randomUUID());
                created.setTaskId(taskId);
                created.setFormId(form.getId());
                created.setSubmitterLogin(actor);
                created.setSubmitterDept(dept);
                return created;
            });

        if (StringUtils.hasText(dept)) {
            sub.setSubmitterDept(dept.trim());
        }
        sub.setRowCount(safeRows.size());
        sub.setRowsJson(toJson(safeRows));
        sub.setStatus(submit ? "SUBMITTED" : "DRAFT");
        if (submit) {
            sub.setSubmittedAt(Instant.now());
        }
        sub.setUpdatedAt(Instant.now());
        FillSubmission saved = submissionRepo.save(sub);
        if (submit && workflows != null && workflows.automatic(Workflow.DATA_FILLING)) {
            saved = finishReview(saved, task, true, AdminWorkflowConfigClient.AUTO_REASON, AdminWorkflowConfigClient.SYSTEM);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("submission", saved);
        result.put("validationErrors", errors);
        return result;
    }

    @Transactional(readOnly = true)
    public List<FillSubmission> listSubmissions(UUID taskId, UUID formId, String status) {
        return listSubmissions(taskId, formId, status, null, null, null);
    }

    @Transactional(readOnly = true)
    public List<FillSubmission> listSubmissions(
        UUID taskId,
        UUID formId,
        String status,
        String dept,
        String period,
        String keyword
    ) {
        List<FillSubmission> base;
        if (taskId != null) {
            base = submissionRepo.findByTaskIdOrderByUpdatedAtDesc(taskId);
        } else if (formId != null) {
            base = submissionRepo.findByFormIdOrderByUpdatedAtDesc(formId);
        } else {
            base = submissionRepo.findAllByOrderByUpdatedAtDesc();
        }
        Map<UUID, FillTask> tasksById = loadTasksMap();
        Map<UUID, FillForm> formsById = loadFormsMap();

        String currentUser = SecurityUtils.getCurrentUserLogin().orElse(null);
        String currentDept = SecurityUtils.getCurrentUserDept().orElse(null);
        boolean fullScope = hasFullScope();

        String normStatus = trimToNull(status);
        String normDept = trimToNull(dept);
        String normPeriod = trimToNull(period);
        String normKeyword = trimToNull(keyword);
        String lowerKeyword = normKeyword != null ? normKeyword.toLowerCase(Locale.ROOT) : null;

        List<FillSubmission> out = new ArrayList<>();
        for (FillSubmission sub : base) {
            if (sub == null) continue;
            FillTask task = tasksById.get(sub.getTaskId());
            FillForm form = formsById.get(sub.getFormId());
            if (!isSubmissionVisible(sub, task, form, currentUser, currentDept, fullScope)) {
                continue;
            }
            if (normStatus != null && !normStatus.equalsIgnoreCase(sub.getStatus())) {
                continue;
            }
            if (normDept != null && !matchesDeptFilter(sub.getSubmitterDept(), task != null ? task.getAssigneeDept() : null, normDept)) {
                continue;
            }
            if (normPeriod != null && (task == null || !normPeriod.equalsIgnoreCase(task.getPeriodKey()))) {
                continue;
            }
            if (lowerKeyword != null && !matchesSubmissionKeyword(sub, task, lowerKeyword)) {
                continue;
            }
            out.add(sub);
        }
        return out;
    }

    public FillSubmission reviewSubmission(UUID submissionId, boolean approved, String comment, String reviewer) {
        FillSubmission sub = submissionRepo
            .findByIdForUpdate(submissionId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "填报记录不存在"));
        FillTask task = taskRepo.findById(sub.getTaskId()).orElseThrow();
        String submissionDept = StringUtils.hasText(sub.getSubmitterDept()) ? sub.getSubmitterDept() : task.getAssigneeDept();
        if (!hasFullScope() && (
            !SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.DEPT_DATA_OWNER, AuthoritiesConstants.DEPT_LEADER) ||
            !deptMatches(submissionDept, SecurityUtils.getCurrentUserDept().orElse(null))
        )) {
            throw new AccessDeniedException("仅本部门填报负责人或所级管理人员可以审核该记录");
        }
        if (workflows != null) workflows.requireReviewer(Workflow.DATA_FILLING);
        return finishReview(sub, task, approved, comment, reviewer);
    }

    private FillSubmission finishReview(FillSubmission sub, FillTask task, boolean approved, String comment, String reviewer) {
        if (!"SUBMITTED".equalsIgnoreCase(sub.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已提交状态的记录可审核，当前状态：" + sub.getStatus());
        }

        if (approved) {
            FillForm form = getForm(sub.getFormId());
            List<FieldSpec> fields = resolveTaskFields(task, form);
            String targetSchema = resolveTaskTargetSchema(task, form);
            String targetTable = resolveTaskTargetTable(task, form);
            List<Map<String, Object>> rows = parseRowsJson(sub.getRowsJson());
            if (fields.isEmpty() || rows.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "填报字段或提交数据为空，无法审核入库");
            }
            landApprovedRowsToTargetTable(targetSchema, targetTable, task, sub, fields, rows);
            sub.setStatus("APPROVED");
        } else {
            sub.setStatus("REJECTED");
        }
        sub.setReviewedBy(reviewer);
        sub.setReviewedAt(Instant.now());
        sub.setReviewComment(trimToNull(comment));
        sub.setUpdatedAt(Instant.now());
        FillSubmission saved = submissionRepo.save(sub);
        auditService.auditAction(
            approved ? "FILLING_SUBMISSION_APPROVE" : "FILLING_SUBMISSION_REJECT",
            AuditStage.SUCCESS,
            saved.getId().toString(),
            Map.of("status", saved.getStatus(), "reviewer", reviewer, "rowCount", saved.getRowCount())
        );
        return saved;
    }

    // ==================== S3/T04: Summary & Query ====================

    @Transactional(readOnly = true)
    public Map<String, Object> summary(UUID formId) {
        return summary(formId, null, null, null, null);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> summary(UUID formId, UUID taskId) {
        return summary(formId, taskId, null, null, null);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> summary(UUID formId, UUID taskId, String dept, String period, String keyword) {
        List<FillTask> rawTasks = formId != null
            ? taskRepo.findByFormIdOrderByCreatedAtDesc(formId)
            : taskRepo.findAllByOrderByCreatedAtDesc();
        Map<UUID, FillForm> formsById = loadFormsMap();

        String currentUser = SecurityUtils.getCurrentUserLogin().orElse(null);
        String currentDept = SecurityUtils.getCurrentUserDept().orElse(null);
        boolean fullScope = hasFullScope();

        String normDept = trimToNull(dept);
        String normPeriod = trimToNull(period);
        String normKeyword = trimToNull(keyword);
        String lowerKeyword = normKeyword != null ? normKeyword.toLowerCase(Locale.ROOT) : null;

        List<FillTask> tasks = new ArrayList<>();
        for (FillTask t : rawTasks) {
            if (t == null) continue;
            if (taskId != null && !taskId.equals(t.getId())) continue;
            FillForm form = formsById.get(t.getFormId());
            if (!isTaskVisible(t, form, currentUser, currentDept, fullScope)) continue;
            if (normDept != null && !deptMatches(t.getAssigneeDept(), normDept)) continue;
            if (normPeriod != null && !normPeriod.equalsIgnoreCase(t.getPeriodKey())) continue;
            if (lowerKeyword != null && !matchesTaskKeyword(t, lowerKeyword)) continue;
            tasks.add(t);
        }

        List<FillSubmission> subs = listSubmissions(taskId, formId, null, dept, period, keyword);
        long draftCount = subs.stream().filter(s -> "DRAFT".equalsIgnoreCase(s.getStatus())).count();
        long submittedCount = subs.stream().filter(s -> "SUBMITTED".equalsIgnoreCase(s.getStatus())).count();
        long approvedCount = subs.stream().filter(s -> "APPROVED".equalsIgnoreCase(s.getStatus())).count();
        long rejectedCount = subs.stream().filter(s -> "REJECTED".equalsIgnoreCase(s.getStatus())).count();
        long approvedRows = subs
            .stream()
            .filter(s -> "APPROVED".equalsIgnoreCase(s.getStatus()))
            .mapToLong(s -> s.getRowCount() != null ? s.getRowCount() : 0)
            .sum();

        Map<UUID, List<FillSubmission>> subsByTaskId = new LinkedHashMap<>();
        for (FillSubmission s : subs) {
            if (s.getTaskId() != null) {
                subsByTaskId.computeIfAbsent(s.getTaskId(), k -> new ArrayList<>()).add(s);
            }
        }

        Map<String, List<FillTask>> tasksByDept = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (FillTask t : tasks) {
            String deptCode = trimToNull(t.getAssigneeDept());
            if (deptCode == null) {
                List<FillSubmission> taskSubs = subsByTaskId.getOrDefault(t.getId(), List.of());
                deptCode = taskSubs
                    .stream()
                    .map(FillSubmission::getSubmitterDept)
                    .map(DataFillingService::trimToNull)
                    .filter(v -> v != null)
                    .findFirst()
                    .orElse("UNASSIGNED");
            }
            tasksByDept.computeIfAbsent(deptCode, k -> new ArrayList<>()).add(t);
        }

        List<Map<String, Object>> byDepartment = new ArrayList<>();
        for (Map.Entry<String, List<FillTask>> entry : tasksByDept.entrySet()) {
            String deptCode = entry.getKey();
            List<FillTask> deptTasks = entry.getValue();
            int deptTotal = deptTasks.size();
            int deptSubmitted = 0;
            int deptApproved = 0;
            for (FillTask dt : deptTasks) {
                List<FillSubmission> taskSubs = subsByTaskId.getOrDefault(dt.getId(), List.of());
                boolean hasApproved = taskSubs.stream().anyMatch(s -> "APPROVED".equalsIgnoreCase(s.getStatus()));
                boolean hasSubmitted = hasApproved ||
                    taskSubs.stream().anyMatch(s -> "SUBMITTED".equalsIgnoreCase(s.getStatus()));
                if (hasSubmitted) deptSubmitted++;
                if (hasApproved) deptApproved++;
            }
            double completionRate = deptTotal == 0 ? 0.0 : Math.round((deptApproved * 10000.0) / deptTotal) / 100.0;
            Map<String, Object> deptStat = new LinkedHashMap<>();
            deptStat.put("deptCode", deptCode);
            deptStat.put("totalTasks", deptTotal);
            deptStat.put("submittedTasks", deptSubmitted);
            deptStat.put("approvedTasks", deptApproved);
            deptStat.put("completionRate", completionRate);
            byDepartment.add(deptStat);
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("totalTasks", tasks.size());
        resp.put("openTasks", tasks.stream().filter(t -> "OPEN".equalsIgnoreCase(t.getStatus())).count());
        resp.put("totalSubmissions", subs.size());
        resp.put("draftCount", draftCount);
        resp.put("submittedCount", submittedCount);
        resp.put("approvedCount", approvedCount);
        resp.put("rejectedCount", rejectedCount);
        resp.put("approvedRows", approvedRows);
        resp.put("byDepartment", byDepartment);
        return resp;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> queryRecords(UUID formId, String periodKey, String submitter, int limit) {
        return queryRecords(formId, periodKey, submitter, null, null, limit);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> queryRecords(
        UUID formId,
        String periodKey,
        String submitter,
        String dept,
        String keyword,
        int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, MAX_ROWS_PER_QUERY));
        return findRecordRows(formId, periodKey, submitter, dept, keyword, safeLimit).stream().map(RecordRow::values).toList();
    }

    private List<RecordRow> findRecordRows(UUID formId, String periodKey, String submitter, String dept, String keyword, int limit) {
        List<FillSubmission> subs = listSubmissions(null, formId, null, dept, periodKey, null);
        Map<UUID, FillTask> tasksById = loadTasksMap();

        String normSub = trimToNull(submitter);
        String normKeyword = trimToNull(keyword);
        String lowerKeyword = normKeyword != null ? normKeyword.toLowerCase(Locale.ROOT) : null;
        List<RecordRow> flatRows = new ArrayList<>();

        for (FillSubmission sub : subs) {
            // Strictly exclude DRAFT (never leak unsubmitted drafts) and REJECTED submissions.
            if (!isEffectiveRecordStatus(sub.getStatus())) continue;
            FillTask task = tasksById.get(sub.getTaskId());
            if (normSub != null && !normSub.equalsIgnoreCase(sub.getSubmitterLogin())) continue;
            String effectiveDept = trimToNull(sub.getSubmitterDept()) != null
                ? trimToNull(sub.getSubmitterDept())
                : (task != null ? trimToNull(task.getAssigneeDept()) : null);
            for (Map<String, Object> r : parseRowsJson(sub.getRowsJson())) {
                Map<String, Object> enriched = new LinkedHashMap<>(r);
                enriched.put("_submissionId", sub.getId().toString());
                enriched.put("_status", sub.getStatus());
                enriched.put("_submitter", sub.getSubmitterLogin());
                enriched.put("_dept", effectiveDept);
                enriched.put("_periodKey", task != null ? task.getPeriodKey() : null);
                enriched.put("_submittedAt", sub.getSubmittedAt());
                if (lowerKeyword != null && !matchesRecordKeyword(enriched, lowerKeyword)) {
                    continue;
                }
                flatRows.add(new RecordRow(task, enriched));
                if (flatRows.size() >= limit) return flatRows;
            }
        }
        return flatRows;
    }

    // ==================== S3/T05: Excel Template / Import / Export ====================

    @Transactional(readOnly = true)
    public byte[] exportTemplateXlsx(UUID formId) {
        return renderTemplateXlsx(parseFieldsJson(getForm(formId).getFieldsJson()));
    }

    @Transactional(readOnly = true)
    public byte[] exportTaskTemplateXlsx(UUID taskId, String actor, String dept) {
        FillTask task = taskRepo.findById(taskId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "填报任务不存在"));
        assertTaskAssignee(task, actor, dept);
        FillForm form = getForm(task.getFormId());
        return renderTemplateXlsx(resolveTaskFields(task, form));
    }

    private byte[] renderTemplateXlsx(List<FieldSpec> fields) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("填报模板");
            Row header = sheet.createRow(0);
            Row hint = sheet.createRow(1);
            for (int i = 0; i < fields.size(); i++) {
                FieldSpec f = fields.get(i);
                header.createCell(i).setCellValue(StringUtils.hasText(f.label()) ? f.label() : f.name());
                String hintText = f.name() + " (" + f.type() + (f.required() ? ", 必填" : "") + ")";
                hint.createCell(i).setCellValue(hintText);
                sheet.setColumnWidth(i, 22 * 256);
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "生成模板失败", ex);
        }
    }

    public Map<String, Object> importFile(UUID taskId, MultipartFile file, String actor, String activeDept) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件不能为空");
        }
        try (InputStream in = file.getInputStream()) {
            return importFile(taskId, in, file.getOriginalFilename(), file.getContentType(), actor, activeDept);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "读取上传文件失败：" + ex.getMessage());
        }
    }

    public Map<String, Object> importExcel(UUID taskId, InputStream in, String actor, String dept) {
        return importFile(
            taskId,
            in,
            "import.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            actor,
            dept
        );
    }

    private Map<String, Object> importFile(
        UUID taskId,
        InputStream in,
        String filename,
        String contentType,
        String actor,
        String activeDept
    ) {
        FillTask task = taskRepo
            .findById(taskId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "填报任务不存在"));
        if (!"OPEN".equalsIgnoreCase(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该填报任务已关闭");
        }
        assertTaskAssignee(task, actor, activeDept);
        FillForm form = getForm(task.getFormId());

        if (in == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件不能为空");
        }
        byte[] content;
        try {
            content = in.readAllBytes();
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "读取上传文件失败：" + ex.getMessage());
        }
        if (content.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件为空");
        }

        List<FieldSpec> fields = resolveTaskFields(task, form);
        Map<String, FieldSpec> byHeader = buildHeaderLookup(fields);

        List<Map<String, Object>> parsedRows = isCsvImport(content, filename, contentType)
            ? parseCsvImportRows(content, byHeader)
            : parseExcelImportRows(content, byHeader);

        List<Map<String, Object>> errors = validateRows(fields, parsedRows);
        if (!errors.isEmpty() || parsedRows.isEmpty()) {
            Map<String, Object> rejected = new LinkedHashMap<>();
            rejected.put("saved", false);
            rejected.put("importedCount", 0);
            rejected.put("errorCount", errors.size());
            rejected.put("errors", errors);
            rejected.put("rows", parsedRows);
            rejected.put("submission", null);
            return rejected;
        }

        Map<String, Object> saved = saveOrSubmitRows(taskId, parsedRows, false, actor, activeDept);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("saved", true);
        resp.put("importedCount", parsedRows.size());
        resp.put("errorCount", 0);
        resp.put("errors", List.of());
        resp.put("rows", parsedRows);
        resp.put("submission", saved.get("submission"));
        return resp;
    }

    private Map<String, FieldSpec> buildHeaderLookup(List<FieldSpec> fields) {
        Map<String, FieldSpec> byHeader = new LinkedHashMap<>();
        for (FieldSpec f : fields) {
            byHeader.put(f.name().toLowerCase(Locale.ROOT), f);
            if (StringUtils.hasText(f.label())) {
                byHeader.put(f.label().trim().toLowerCase(Locale.ROOT), f);
            }
        }
        return byHeader;
    }

    private static boolean isCsvImport(byte[] content, String filename, String contentType) {
        String lowerName = filename != null ? filename.trim().toLowerCase(Locale.ROOT) : "";
        String lowerType = contentType != null ? contentType.trim().toLowerCase(Locale.ROOT) : "";

        // .xlsx is a zip container, legacy .xls an OLE2 compound document; both parse as Excel.
        if (hasZipMagicBytes(content) || hasOle2MagicBytes(content)) {
            return false;
        }
        if (lowerName.endsWith(".csv") || lowerType.contains("text/csv") || lowerType.contains("application/csv")) {
            return true;
        }
        if (
            lowerName.endsWith(".xlsx") ||
            lowerName.endsWith(".xls") ||
            lowerType.contains("spreadsheetml") ||
            lowerType.contains("application/vnd.openxmlformats") ||
            lowerType.contains("application/vnd.ms-excel")
        ) {
            return false;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持导入 .xlsx、.xls 或 .csv 文件");
    }

    private static boolean hasOle2MagicBytes(byte[] content) {
        return (
            content != null &&
            content.length >= 4 &&
            (content[0] & 0xFF) == 0xD0 &&
            (content[1] & 0xFF) == 0xCF &&
            (content[2] & 0xFF) == 0x11 &&
            (content[3] & 0xFF) == 0xE0
        );
    }

    private static boolean hasZipMagicBytes(byte[] content) {
        return (
            content != null &&
            content.length >= 4 &&
            content[0] == 0x50 &&
            content[1] == 0x4B &&
            (content[2] == 0x03 || content[2] == 0x05 || content[2] == 0x07) &&
            (content[3] == 0x04 || content[3] == 0x06 || content[3] == 0x08)
        );
    }

    private List<Map<String, Object>> parseExcelImportRows(byte[] content, Map<String, FieldSpec> byHeader) {
        List<Map<String, Object>> parsedRows = new ArrayList<>();
        DataFormatter formatter = new DataFormatter();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(content))) {
            Sheet sheet = wb.getNumberOfSheets() > 0 ? wb.getSheetAt(0) : null;
            if (sheet == null || sheet.getPhysicalNumberOfRows() < 1) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Excel 文件为空");
            }
            Row headerRow = sheet.getRow(0);
            if (headerRow == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Excel 文件为空");
            }
            Map<Integer, FieldSpec> colIndexMap = new LinkedHashMap<>();
            for (Cell cell : headerRow) {
                String h = formatter.formatCellValue(cell).trim().toLowerCase(Locale.ROOT);
                FieldSpec spec = byHeader.get(h);
                if (spec != null) {
                    colIndexMap.put(cell.getColumnIndex(), spec);
                }
            }
            if (colIndexMap.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未在表头中匹配到任何表单字段，请使用系统导出的模板");
            }

            int lastRow = sheet.getLastRowNum();
            for (int r = 1; r <= lastRow; r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;
                // Skip template hint row if row 1 looks like "<fieldName> (<TYPE>...)"
                if (
                    r == 1 &&
                    isTemplateHintRow(colIndexMap, colIdx -> {
                        Cell cell = row.getCell(colIdx);
                        return cell != null ? formatter.formatCellValue(cell) : "";
                    })
                ) {
                    continue;
                }
                Map<String, Object> map = new LinkedHashMap<>();
                boolean hasAnyValue = false;
                for (Map.Entry<Integer, FieldSpec> e : colIndexMap.entrySet()) {
                    Cell c = row.getCell(e.getKey());
                    String val = formatExcelCell(c, e.getValue(), formatter);
                    if (!val.isEmpty()) hasAnyValue = true;
                    map.put(e.getValue().name(), val.isEmpty() ? null : val);
                }
                if (hasAnyValue) {
                    parsedRows.add(map);
                    if (parsedRows.size() > MAX_ROWS_PER_SUBMISSION) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次填报最多支持 " + MAX_ROWS_PER_SUBMISSION + " 行");
                    }
                }
            }
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "解析 Excel 失败：" + ex.getMessage());
        }
        return parsedRows;
    }

    private static String formatExcelCell(Cell cell, FieldSpec field, DataFormatter formatter) {
        if (cell == null) {
            return "";
        }
        if (
            field != null &&
            "DATE".equalsIgnoreCase(field.type()) &&
            cell.getCellType() == CellType.NUMERIC &&
            DateUtil.isCellDateFormatted(cell)
        ) {
            LocalDateTime dt = cell.getLocalDateTimeCellValue();
            if (dt != null) {
                if (dt.getHour() == 0 && dt.getMinute() == 0 && dt.getSecond() == 0 && dt.getNano() == 0) {
                    return dt.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE);
                }
                return dt.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            }
        }
        return formatter.formatCellValue(cell).trim();
    }

    private List<Map<String, Object>> parseCsvImportRows(byte[] content, Map<String, FieldSpec> byHeader) {
        String text = decodeCsvContent(content);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        List<List<String>> records = parseRfc4180Csv(text);
        if (records.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "CSV 文件为空");
        }
        List<String> headerRow = records.get(0);
        Map<Integer, FieldSpec> colIndexMap = new LinkedHashMap<>();
        for (int c = 0; c < headerRow.size(); c++) {
            String rawHeader = headerRow.get(c);
            if (rawHeader == null) continue;
            String normalized = !rawHeader.isEmpty() && rawHeader.charAt(0) == '\uFEFF'
                ? rawHeader.substring(1)
                : rawHeader;
            FieldSpec spec = byHeader.get(normalized.trim().toLowerCase(Locale.ROOT));
            if (spec != null) {
                colIndexMap.put(c, spec);
            }
        }
        if (colIndexMap.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未在表头中匹配到任何表单字段，请使用系统导出的模板");
        }

        List<Map<String, Object>> parsedRows = new ArrayList<>();
        for (int r = 1; r < records.size(); r++) {
            List<String> row = records.get(r);
            if (row == null || row.isEmpty()) continue;
            if (
                r == 1 &&
                isTemplateHintRow(colIndexMap, colIdx -> colIdx < row.size() && row.get(colIdx) != null ? row.get(colIdx) : "")
            ) {
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<>();
            boolean hasAnyValue = false;
            for (Map.Entry<Integer, FieldSpec> e : colIndexMap.entrySet()) {
                int colIdx = e.getKey();
                String val = colIdx < row.size() && row.get(colIdx) != null ? row.get(colIdx).trim() : "";
                if (!val.isEmpty()) hasAnyValue = true;
                map.put(e.getValue().name(), val.isEmpty() ? null : val);
            }
            if (hasAnyValue) {
                parsedRows.add(map);
                if (parsedRows.size() > MAX_ROWS_PER_SUBMISSION) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次填报最多支持 " + MAX_ROWS_PER_SUBMISSION + " 行");
                }
            }
        }
        return parsedRows;
    }

    private static String decodeCsvContent(byte[] content) {
        if (hasUtf8Bom(content)) {
            try {
                return decodeStrict(content, StandardCharsets.UTF_8);
            } catch (CharacterCodingException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "CSV 文件 UTF-8 编码无效，请检查文件内容");
            }
        }
        if (hasUtf16Bom(content) || containsNulByte(content)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "CSV 文件编码不支持，请使用 UTF-8 或 GBK/GB18030 编码保存");
        }
        try {
            return decodeStrict(content, StandardCharsets.UTF_8);
        } catch (CharacterCodingException utf8Ex) {
            try {
                return decodeStrict(content, Charset.forName("GB18030"));
            } catch (CharacterCodingException gbEx) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "CSV 文件编码不支持，请使用 UTF-8 或 GBK/GB18030 编码保存"
                );
            }
        }
    }

    private static boolean hasUtf8Bom(byte[] content) {
        return (
            content != null &&
            content.length >= 3 &&
            (content[0] & 0xFF) == 0xEF &&
            (content[1] & 0xFF) == 0xBB &&
            (content[2] & 0xFF) == 0xBF
        );
    }

    private static boolean hasUtf16Bom(byte[] content) {
        if (content == null || content.length < 2) {
            return false;
        }
        int b0 = content[0] & 0xFF;
        int b1 = content[1] & 0xFF;
        return (b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF);
    }

    private static boolean containsNulByte(byte[] content) {
        if (content == null) {
            return false;
        }
        for (byte b : content) {
            if (b == 0x00) {
                return true;
            }
        }
        return false;
    }

    private static String decodeStrict(byte[] content, Charset charset) throws CharacterCodingException {
        CharsetDecoder decoder = charset.newDecoder();
        decoder.onMalformedInput(CodingErrorAction.REPORT);
        decoder.onUnmappableCharacter(CodingErrorAction.REPORT);
        return decoder.decode(ByteBuffer.wrap(content)).toString();
    }

    private static List<List<String>> parseRfc4180Csv(String content) {
        List<List<String>> records = new ArrayList<>();
        if (content == null || content.isEmpty()) {
            return records;
        }
        List<String> currentRow = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        boolean fieldStarted = false;
        int len = content.length();

        for (int i = 0; i < len; i++) {
            char ch = content.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && content.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    cell.append(ch);
                }
            } else {
                if (ch == '"' && !fieldStarted && cell.isEmpty()) {
                    inQuotes = true;
                    fieldStarted = true;
                } else if (ch == ',') {
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                    fieldStarted = false;
                } else if (ch == '\r' || ch == '\n') {
                    if (ch == '\r' && i + 1 < len && content.charAt(i + 1) == '\n') {
                        i++;
                    }
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                    fieldStarted = false;
                    records.add(currentRow);
                    currentRow = new ArrayList<>();
                } else {
                    cell.append(ch);
                    fieldStarted = true;
                }
            }
        }
        if (inQuotes) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "解析 CSV 失败：存在未闭合的双引号");
        }
        if (fieldStarted || !currentRow.isEmpty() || !cell.isEmpty()) {
            currentRow.add(cell.toString());
            records.add(currentRow);
        }
        return records;
    }

    @Transactional(readOnly = true)
    public byte[] exportRecordsXlsx(UUID formId, String periodKey) {
        return exportRecordsXlsx(formId, periodKey, null, null);
    }

    @Transactional(readOnly = true)
    public byte[] exportRecordsXlsx(UUID formId, String periodKey, String dept, String keyword) {
        RecordExport export = recordsForExport(formId, periodKey, dept, keyword);
        List<FieldSpec> fields = export.fields();
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("填报汇总");
            Row header = sheet.createRow(0);
            int colIdx = 0;
            for (FieldSpec f : fields) {
                header.createCell(colIdx++).setCellValue(StringUtils.hasText(f.label()) ? f.label() : f.name());
            }
            header.createCell(colIdx++).setCellValue("期次");
            header.createCell(colIdx++).setCellValue("部门");
            header.createCell(colIdx++).setCellValue("填报人");
            header.createCell(colIdx).setCellValue("审核状态");

            for (int i = 0; i < export.rows().size(); i++) {
                Row row = sheet.createRow(i + 1);
                Map<String, Object> rec = export.rows().get(i).values();
                int c = 0;
                for (FieldSpec f : fields) {
                    Object v = rec.get(f.name());
                    row.createCell(c++).setCellValue(v != null ? String.valueOf(v) : "");
                }
                row.createCell(c++).setCellValue(rec.get("_periodKey") != null ? String.valueOf(rec.get("_periodKey")) : "");
                row.createCell(c++).setCellValue(rec.get("_dept") != null ? String.valueOf(rec.get("_dept")) : "");
                row.createCell(c++).setCellValue(rec.get("_submitter") != null ? String.valueOf(rec.get("_submitter")) : "");
                row.createCell(c).setCellValue(rec.get("_status") != null ? String.valueOf(rec.get("_status")) : "");
            }
            wb.write(out);
            return out.toByteArray();
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "导出汇总 Excel 失败：" + ex.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public byte[] exportRecordsCsv(UUID formId, String periodKey) {
        return exportRecordsCsv(formId, periodKey, null, null);
    }

    @Transactional(readOnly = true)
    public byte[] exportRecordsCsv(UUID formId, String periodKey, String dept, String keyword) {
        RecordExport export = recordsForExport(formId, periodKey, dept, keyword);
        List<FieldSpec> fields = export.fields();

        StringBuilder sb = new StringBuilder();
        List<String> headers = new ArrayList<>();
        for (FieldSpec f : fields) {
            headers.add(StringUtils.hasText(f.label()) ? f.label() : f.name());
        }
        headers.add("期次");
        headers.add("部门");
        headers.add("填报人");
        headers.add("审核状态");
        appendCsvRow(sb, headers);

        for (RecordRow row : export.rows()) {
            Map<String, Object> rec = row.values();
            List<String> cols = new ArrayList<>(headers.size());
            for (FieldSpec f : fields) {
                Object v = rec.get(f.name());
                cols.add(v != null ? String.valueOf(v) : "");
            }
            cols.add(rec.get("_periodKey") != null ? String.valueOf(rec.get("_periodKey")) : "");
            cols.add(rec.get("_dept") != null ? String.valueOf(rec.get("_dept")) : "");
            cols.add(rec.get("_submitter") != null ? String.valueOf(rec.get("_submitter")) : "");
            cols.add(rec.get("_status") != null ? String.valueOf(rec.get("_status")) : "");
            appendCsvRow(sb, cols);
        }

        byte[] bom = new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
        byte[] content = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] result = new byte[bom.length + content.length];
        System.arraycopy(bom, 0, result, 0, bom.length);
        System.arraycopy(content, 0, result, bom.length, content.length);
        return result;
    }

    // ==================== Internal helpers ====================

    private RecordExport recordsForExport(UUID formId, String periodKey, String dept, String keyword) {
        FillForm form = getForm(formId);
        List<RecordRow> rows = findRecordRows(formId, periodKey, null, dept, keyword, MAX_ROWS_PER_EXPORT + 1);
        if (rows.size() > MAX_ROWS_PER_EXPORT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次最多导出 " + MAX_ROWS_PER_EXPORT + " 行，请缩小筛选范围");
        }

        Map<String, FieldSpec> fields = new LinkedHashMap<>();
        parseFieldsJson(form.getFieldsJson()).forEach(field -> fields.put(field.name(), field));
        Set<UUID> seenTasks = new HashSet<>();
        for (RecordRow row : rows) {
            if (row.task() != null && seenTasks.add(row.task().getId())) {
                resolveTaskFields(row.task(), form).forEach(field -> fields.putIfAbsent(field.name(), field));
            }
        }
        return new RecordExport(List.copyOf(fields.values()), rows);
    }

    private void ensureTargetTable(String rawSchema, String rawTable, List<FieldSpec> fields) {
        String schema = validateIdent(rawSchema, "targetSchema");
        String table = validateIdent(rawTable, "targetTable");
        String qualified = "\"" + schema + "\".\"" + table + "\"";
        jdbcTemplate.execute("CREATE SCHEMA IF NOT EXISTS \"" + schema + "\"");
        StringBuilder ddl = new StringBuilder();
        ddl.append("CREATE TABLE IF NOT EXISTS ").append(qualified).append(" (");
        ddl.append("\"_fill_id\" uuid primary key, ");
        ddl.append("\"_task_id\" uuid, ");
        ddl.append("\"_submission_id\" uuid, ");
        ddl.append("\"_period_key\" varchar(64), ");
        ddl.append("\"_submitter\" varchar(64), ");
        ddl.append("\"_submitted_at\" timestamp");
        for (FieldSpec f : fields) {
            ddl.append(", \"").append(validateIdent(f.name(), "field.name")).append("\" ").append(pgColumnType(f.type()));
        }
        ddl.append(")");
        jdbcTemplate.execute(ddl.toString());

        for (FieldSpec f : fields) {
            jdbcTemplate.execute(
                "ALTER TABLE " + qualified + " ADD COLUMN IF NOT EXISTS \"" + validateIdent(f.name(), "field.name") + "\" " + pgColumnType(f.type())
            );
        }
    }

    private void landApprovedRowsToTargetTable(
        String targetSchema,
        String targetTable,
        FillTask task,
        FillSubmission sub,
        List<FieldSpec> fields,
        List<Map<String, Object>> rows
    ) {
        ensureTargetTable(targetSchema, targetTable, fields);
        String schema = validateIdent(targetSchema, "targetSchema");
        String table = validateIdent(targetTable, "targetTable");
        String qualified = "\"" + schema + "\".\"" + table + "\"";

        jdbcTemplate.update("DELETE FROM " + qualified + " WHERE \"_submission_id\" = ?", sub.getId());
        if (rows.isEmpty()) return;

        List<String> colNames = new ArrayList<>(List.of("_fill_id", "_task_id", "_submission_id", "_period_key", "_submitter", "_submitted_at"));
        for (FieldSpec f : fields) {
            colNames.add(validateIdent(f.name(), "field.name"));
        }
        String colSql = String.join(", ", colNames.stream().map(c -> "\"" + c + "\"").toList());
        String placeholders = String.join(", ", java.util.Collections.nCopies(colNames.size(), "?"));
        String insertSql = "INSERT INTO " + qualified + " (" + colSql + ") VALUES (" + placeholders + ")";

        Timestamp submittedTs = Timestamp.from(sub.getSubmittedAt() != null ? sub.getSubmittedAt() : Instant.now());
        String period = task != null ? task.getPeriodKey() : null;

        for (Map<String, Object> row : rows) {
            List<Object> params = new ArrayList<>();
            params.add(UUID.randomUUID());
            params.add(sub.getTaskId());
            params.add(sub.getId());
            params.add(period);
            params.add(sub.getSubmitterLogin());
            params.add(submittedTs);
            for (FieldSpec f : fields) {
                params.add(coerceValue(row.get(f.name()), f.type()));
            }
            jdbcTemplate.update(insertSql, params.toArray());
        }
    }

    private List<FieldSpec> resolveTaskFields(FillTask task, FillForm form) {
        String snapshotJson = task != null ? trimToNull(task.getFieldsSnapshotJson()) : null;
        if (snapshotJson != null) {
            return parseFieldsJson(snapshotJson);
        }
        return form != null ? parseFieldsJson(form.getFieldsJson()) : List.of();
    }

    private String resolveTaskTargetSchema(FillTask task, FillForm form) {
        String snapshot = task != null ? trimToNull(task.getTargetSchemaSnapshot()) : null;
        if (snapshot != null) {
            return validateIdent(snapshot, "targetSchema");
        }
        return validateIdent(form != null ? form.getTargetSchema() : null, "targetSchema");
    }

    private String resolveTaskTargetTable(FillTask task, FillForm form) {
        String snapshot = task != null ? trimToNull(task.getTargetTableSnapshot()) : null;
        if (snapshot != null) {
            return validateIdent(snapshot, "targetTable");
        }
        return validateIdent(form != null ? form.getTargetTable() : null, "targetTable");
    }

    private void assertTaskAssignee(FillTask task, String actor, String dept) {
        if (hasFullScope()) {
            return;
        }
        if (StringUtils.hasText(task.getAssigneeLogin())) {
            if (!isSameUser(task.getAssigneeLogin(), actor)) {
                throw new AccessDeniedException("当前用户不是该填报任务的指定派发人，无权填报");
            }
            return;
        }
        if (StringUtils.hasText(task.getAssigneeDept())) {
            if (!deptMatches(task.getAssigneeDept(), dept)) {
                throw new AccessDeniedException("当前用户所属部门与该填报任务派发部门不匹配，无权填报");
            }
        }
    }

    private boolean isAssignedToUser(FillTask task, String userLogin, String userDept) {
        if (task == null) return false;
        if (StringUtils.hasText(task.getAssigneeLogin())) {
            return isSameUser(task.getAssigneeLogin(), userLogin);
        }
        if (StringUtils.hasText(task.getAssigneeDept())) {
            return deptMatches(task.getAssigneeDept(), userDept);
        }
        return true;
    }

    private boolean hasFullScope() {
        return (
            SecurityUtils.isOpAdminAccount() ||
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES)
        );
    }

    private boolean isTaskVisible(FillTask task, FillForm form, String currentUser, String currentDept, boolean fullScope) {
        if (task == null) return false;
        if (fullScope || isFormCreator(form, currentUser) || isSameUser(task.getCreatedBy(), currentUser)) {
            return true;
        }
        return isAssignedToUser(task, currentUser, currentDept);
    }

    private boolean isSubmissionVisible(
        FillSubmission sub,
        FillTask task,
        FillForm form,
        String currentUser,
        String currentDept,
        boolean fullScope
    ) {
        if (sub == null) return false;
        // Strictly isolate DRAFT records: only the draft author may read their own unsubmitted draft.
        if ("DRAFT".equalsIgnoreCase(sub.getStatus())) {
            return isSameUser(sub.getSubmitterLogin(), currentUser);
        }
        if (fullScope || isFormCreator(form, currentUser) || (task != null && isSameUser(task.getCreatedBy(), currentUser))) {
            return true;
        }
        if (isSameUser(sub.getSubmitterLogin(), currentUser)) {
            return true;
        }
        if (task != null && StringUtils.hasText(task.getAssigneeLogin()) && isSameUser(task.getAssigneeLogin(), currentUser)) {
            return true;
        }
        if (deptMatches(sub.getSubmitterDept(), currentDept)) {
            return true;
        }
        return task != null && deptMatches(task.getAssigneeDept(), currentDept);
    }

    private boolean isEffectiveRecordStatus(String status) {
        return "APPROVED".equalsIgnoreCase(status) || "SUBMITTED".equalsIgnoreCase(status);
    }

    private boolean isFormCreator(FillForm form, String actor) {
        return form != null && isSameUser(form.getCreatedBy(), actor);
    }

    private boolean isSameUser(String expected, String actual) {
        return StringUtils.hasText(expected) && StringUtils.hasText(actual) && expected.trim().equalsIgnoreCase(actual.trim());
    }

    private boolean deptMatches(String left, String right) {
        String a = trimToNull(left);
        String b = trimToNull(right);
        if (a == null || b == null) return false;
        if (a.equalsIgnoreCase(b)) return true;
        String na = DepartmentUtils.normalize(a);
        String nb = DepartmentUtils.normalize(b);
        return !na.isEmpty() && na.equals(nb);
    }

    private boolean matchesDeptFilter(String submitterDept, String taskDept, String filterDept) {
        return deptMatches(submitterDept, filterDept) || deptMatches(taskDept, filterDept);
    }

    private boolean matchesSubmissionKeyword(FillSubmission sub, FillTask task, String lowerKeyword) {
        return containsIgnoreCase(sub.getSubmitterLogin(), lowerKeyword) ||
            containsIgnoreCase(sub.getSubmitterDept(), lowerKeyword) ||
            containsIgnoreCase(sub.getRowsJson(), lowerKeyword) ||
            (task != null && (containsIgnoreCase(task.getTitle(), lowerKeyword) || containsIgnoreCase(task.getPeriodKey(), lowerKeyword)));
    }

    private boolean matchesTaskKeyword(FillTask task, String lowerKeyword) {
        return containsIgnoreCase(task.getTitle(), lowerKeyword) ||
            containsIgnoreCase(task.getPeriodKey(), lowerKeyword) ||
            containsIgnoreCase(task.getAssigneeLogin(), lowerKeyword) ||
            containsIgnoreCase(task.getAssigneeDept(), lowerKeyword);
    }

    private boolean matchesRecordKeyword(Map<String, Object> record, String lowerKeyword) {
        for (Object val : record.values()) {
            if (val != null && String.valueOf(val).toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsIgnoreCase(String value, String lowerNeedle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }

    private Map<UUID, FillTask> loadTasksMap() {
        Map<UUID, FillTask> tasksById = new LinkedHashMap<>();
        taskRepo.findAll().forEach(t -> {
            if (t != null && t.getId() != null) {
                tasksById.put(t.getId(), t);
            }
        });
        return tasksById;
    }

    private Map<UUID, FillForm> loadFormsMap() {
        Map<UUID, FillForm> formsById = new LinkedHashMap<>();
        formRepo.findAll().forEach(f -> {
            if (f != null && f.getId() != null) {
                formsById.put(f.getId(), f);
            }
        });
        return formsById;
    }

    private static void appendCsvRow(StringBuilder sb, List<String> columns) {
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(escapeCsvCell(columns.get(i)));
        }
        sb.append("\r\n");
    }

    private static String escapeCsvCell(String value) {
        if (value == null) return "";
        boolean needsQuotes = value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0;
        if (!needsQuotes) return value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private List<Map<String, Object>> validateRows(List<FieldSpec> fields, List<Map<String, Object>> rows) {
        List<Map<String, Object>> errors = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            int rowNo = i + 1;
            for (FieldSpec f : fields) {
                String label = StringUtils.hasText(f.label()) ? f.label() : f.name();
                Object raw = row != null ? row.get(f.name()) : null;
                String str = raw != null ? String.valueOf(raw).trim() : "";
                if (f.required() && str.isEmpty()) {
                    errors.add(Map.of("rowNo", rowNo, "field", f.name(), "message", "第 " + rowNo + " 行字段「" + label + "」不能为空"));
                    continue;
                }
                if (str.isEmpty()) continue;
                if ("NUMBER".equalsIgnoreCase(f.type())) {
                    try {
                        double num = Double.parseDouble(str);
                        if (!Double.isFinite(num)) {
                            errors.add(Map.of("rowNo", rowNo, "field", f.name(), "message", "第 " + rowNo + " 行字段「" + label + "」必须为有效数值"));
                        }
                    } catch (NumberFormatException ex) {
                        errors.add(Map.of("rowNo", rowNo, "field", f.name(), "message", "第 " + rowNo + " 行字段「" + label + "」必须为数值"));
                    }
                } else if ("DATE".equalsIgnoreCase(f.type())) {
                    if (!isValidDateValue(str)) {
                        errors.add(
                            Map.of(
                                "rowNo",
                                rowNo,
                                "field",
                                f.name(),
                                "message",
                                "第 " + rowNo + " 行字段「" + label + "」日期格式无效（支持 YYYY-MM-DD、YYYY/MM/DD 或 ISO 时间戳）：" + str
                            )
                        );
                    }
                } else if ("BOOLEAN".equalsIgnoreCase(f.type())) {
                    if (!isValidBooleanValue(str)) {
                        errors.add(
                            Map.of(
                                "rowNo",
                                rowNo,
                                "field",
                                f.name(),
                                "message",
                                "第 " + rowNo + " 行字段「" + label + "」必须为布尔值（true/false/1/0/是/否）：" + str
                            )
                        );
                    }
                } else if ("ENUM".equalsIgnoreCase(f.type()) && f.options() != null && !f.options().isEmpty()) {
                    if (!f.options().contains(str)) {
                        errors.add(Map.of("rowNo", rowNo, "field", f.name(), "message", "第 " + rowNo + " 行字段「" + label + "」不在枚举允许值内：" + str));
                    }
                }
            }
        }
        return errors;
    }

    private static boolean isValidDateValue(String str) {
        try {
            LocalDate.parse(str, DateTimeFormatter.ISO_LOCAL_DATE);
            return true;
        } catch (DateTimeParseException ignored) {}
        try {
            LocalDate.parse(str, SLASH_DATE_FORMATTER);
            return true;
        } catch (DateTimeParseException ignored) {}
        try {
            OffsetDateTime.parse(str);
            return true;
        } catch (DateTimeParseException ignored) {}
        try {
            Instant.parse(str);
            return true;
        } catch (DateTimeParseException ignored) {}
        try {
            LocalDateTime.parse(str, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            return true;
        } catch (DateTimeParseException ignored) {}
        try {
            LocalDateTime.parse(str, SPACE_DATETIME_FORMATTER);
            return true;
        } catch (DateTimeParseException ignored) {}
        return false;
    }

    private static boolean isValidBooleanValue(String str) {
        return VALID_BOOLEAN_VALUES.contains(str.toLowerCase(Locale.ROOT));
    }

    private boolean isTemplateHintRow(Map<Integer, FieldSpec> colMap, IntFunction<String> cellReader) {
        int matched = 0;
        for (Map.Entry<Integer, FieldSpec> e : colMap.entrySet()) {
            String raw = cellReader.apply(e.getKey());
            String val = raw != null ? raw.trim() : "";
            if (val.startsWith(e.getValue().name() + " (")) {
                matched++;
            }
        }
        return matched > 0 && matched == colMap.size();
    }

    private Map<String, Object> toTaskView(FillTask task, FillForm form, FillSubmission latestSub) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", task.getId());
        m.put("formId", task.getFormId());
        m.put("formVersion", task.getFormVersion() != null ? task.getFormVersion() : (form != null ? form.getVersion() : null));
        m.put("formCode", form != null ? form.getCode() : null);
        m.put("formName", form != null ? form.getName() : null);
        m.put("targetSchema", trimToNull(task.getTargetSchemaSnapshot()) != null ? task.getTargetSchemaSnapshot() : (form != null ? form.getTargetSchema() : null));
        m.put("targetTable", trimToNull(task.getTargetTableSnapshot()) != null ? task.getTargetTableSnapshot() : (form != null ? form.getTargetTable() : null));
        m.put("fields", resolveTaskFields(task, form));
        m.put("title", task.getTitle());
        m.put("periodKey", task.getPeriodKey());
        m.put("assigneeLogin", task.getAssigneeLogin());
        m.put("assigneeDept", task.getAssigneeDept());
        m.put("dueAt", task.getDueAt());
        m.put("status", task.getStatus());
        m.put("createdBy", task.getCreatedBy());
        m.put("createdAt", task.getCreatedAt());
        if (latestSub != null) {
            m.put("mySubmissionId", latestSub.getId());
            m.put("mySubmissionStatus", latestSub.getStatus());
            m.put("myRowCount", latestSub.getRowCount());
            m.put("myReviewComment", latestSub.getReviewComment());
            m.put("myRows", parseRowsJson(latestSub.getRowsJson()));
        }
        return m;
    }

    private List<FieldSpec> parseAndValidateFields(Object rawFields) {
        if (!(rawFields instanceof List<?> list) || list.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "fields 不能为空");
        }
        List<FieldSpec> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) continue;
            String name = validateIdent(text(m.get("name")), "field.name");
            String label = StringUtils.hasText(text(m.get("label"))) ? text(m.get("label")).trim() : name;
            String type = normalizeFieldType(text(m.get("type")));
            boolean required = Boolean.TRUE.equals(m.get("required"));
            List<String> options = m.get("options") instanceof List<?> opts
                ? opts.stream().filter(o -> o != null && !String.valueOf(o).isBlank()).map(o -> String.valueOf(o).trim()).toList()
                : List.of();
            String defVal = trimToNull(text(m.get("defaultValue")));
            out.add(new FieldSpec(name, label, type, required, options, defVal));
        }
        if (out.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请至少配置一个有效字段");
        }
        return out;
    }

    private List<FieldSpec> parseFieldsJson(String json) {
        if (!StringUtils.hasText(json)) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<FieldSpec>>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private List<Map<String, Object>> parseRowsJson(String json) {
        if (!StringUtils.hasText(json)) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "JSON 序列化失败");
        }
    }

    private static String pgColumnType(String type) {
        return switch (type == null ? "STRING" : type.toUpperCase(Locale.ROOT)) {
            case "NUMBER" -> "double precision";
            case "BOOLEAN" -> "boolean";
            default -> "text";
        };
    }

    private static Object coerceValue(Object raw, String type) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        if (s.isEmpty()) return null;
        if ("NUMBER".equalsIgnoreCase(type)) {
            try {
                return Double.parseDouble(s);
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        if ("BOOLEAN".equalsIgnoreCase(type)) {
            return Boolean.parseBoolean(s) || "1".equals(s) || "是".equals(s);
        }
        return s;
    }

    private static String normalizeFieldType(String raw) {
        if (!StringUtils.hasText(raw)) return "STRING";
        String u = raw.trim().toUpperCase(Locale.ROOT);
        return switch (u) {
            case "STRING", "NUMBER", "DATE", "BOOLEAN", "ENUM" -> u;
            default -> "STRING";
        };
    }

    private static String validateIdent(String raw, String field) {
        if (!StringUtils.hasText(raw) || !SAFE_IDENT.matcher(raw.trim()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 仅允许字母/下划线开头的字母数字下划线组合：" + raw);
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String requiredText(Map<String, Object> body, String key) {
        String v = body != null ? text(body.get(key)) : null;
        if (!StringUtils.hasText(v)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, key + " 不能为空");
        }
        return v.trim();
    }

    private static String text(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static String trimToNull(String v) {
        if (!StringUtils.hasText(v)) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }
}
