package com.yuzhi.dts.platform.service.filling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.filling.FillForm;
import com.yuzhi.dts.platform.domain.filling.FillSubmission;
import com.yuzhi.dts.platform.domain.filling.FillTask;
import com.yuzhi.dts.platform.repository.filling.FillFormRepository;
import com.yuzhi.dts.platform.repository.filling.FillSubmissionRepository;
import com.yuzhi.dts.platform.repository.filling.FillTaskRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.web.rest.DataFillingResource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

class DataFillingClosureTest {

    private FillFormRepository formRepo;
    private FillTaskRepository taskRepo;
    private FillSubmissionRepository submissionRepo;
    private JdbcTemplate jdbcTemplate;
    private DataFillingService service;

    @BeforeEach
    void setUp() {
        formRepo = mock(FillFormRepository.class);
        taskRepo = mock(FillTaskRepository.class);
        submissionRepo = mock(FillSubmissionRepository.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        service = new DataFillingService(
            formRepo,
            taskRepo,
            submissionRepo,
            new FillingOdsTargets(jdbcTemplate),
            new ObjectMapper(),
            mock(AuditService.class)
        );
        when(formRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(taskRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(submissionRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void formVersionIncrementsAndTaskFreezesSnapshotImmuneToSubsequentFormUpdates() throws Exception {
        authenticate("admin", "D00", AuthoritiesConstants.ADMIN);

        FillForm form = service.createForm(
            Map.of(
                "code", "REV_MONTHLY",
                "name", "月度营收表",
                "targetSchema", "ods",
                "targetTable", "fill_rev_v1",
                "fields", List.of(
                    Map.of("name", "item", "label", "项目", "type", "STRING", "required", true),
                    Map.of("name", "amount", "label", "金额", "type", "NUMBER", "required", true)
                )
            ),
            "admin",
            "D00"
        );
        assertThat(form.getVersion()).isEqualTo(1);
        when(formRepo.findById(form.getId())).thenReturn(Optional.of(form));

        service.publishForm(form.getId(), "admin");
        FillTask task = service.createTask(
            Map.of(
                "formId", form.getId().toString(),
                "title", "2026-12 填报",
                "periodKey", "2026-12",
                "assigneeLogin", "alice",
                "assigneeDept", "D01"
            ),
            "admin"
        );
        assertThat(task.getFormVersion()).isEqualTo(1);
        assertThat(task.getTargetSchemaSnapshot()).isEqualTo("ods");
        assertThat(task.getTargetTableSnapshot()).isEqualTo("fill_rev_v1");
        assertThat(task.getFieldsSnapshotJson()).contains("amount");

        // Mutate form in-place AFTER task dispatch: new required field + different target table
        FillForm updated = service.updateForm(
            form.getId(),
            Map.of(
                "targetSchema", "ods",
                "targetTable", "fill_rev_v2",
                "fields", List.of(
                    Map.of("name", "item", "label", "项目", "type", "STRING", "required", true),
                    Map.of("name", "new_mandatory_col", "label", "新增必填列", "type", "STRING", "required", true)
                )
            )
        );
        assertThat(updated.getVersion()).isEqualTo(2);
        assertThat(updated.getTargetTable()).isEqualTo("fill_rev_v2");

        assertThat(updated.getStatus()).isEqualTo("DRAFT");
        assertThatThrownBy(() -> service.createTask(Map.of("formId", form.getId().toString(), "title", "未发布版本"), "admin"))
            .isInstanceOf(ResponseStatusException.class);

        // Assignee receives and can submit against the version frozen when dispatched.
        authenticate("alice", "D01", AuthoritiesConstants.EMPLOYEE);
        when(taskRepo.findById(task.getId())).thenReturn(Optional.of(task));
        byte[] template = service.exportTaskTemplateXlsx(task.getId(), "alice", "D01");
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(template))) {
            var header = workbook.getSheetAt(0).getRow(0);
            assertThat(header.getCell(1).getStringCellValue()).isEqualTo("金额");
        }
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(task.getId(), "alice"))
            .thenReturn(Optional.empty());

        Map<String, Object> submittedMap = service.saveOrSubmitRows(
            task.getId(),
            List.of(Map.of("item", "合同A", "amount", "100.5")),
            true,
            "alice",
            "D01"
        );
        FillSubmission sub = (FillSubmission) submittedMap.get("submission");
        assertThat(sub.getStatus()).isEqualTo("SUBMITTED");

        // Approve submission -> must land into frozen snapshot target ods.fill_rev_v1 (NOT fill_rev_v2)
        reset(jdbcTemplate);
        authenticate("admin", "D00", AuthoritiesConstants.ADMIN);
        when(submissionRepo.findByIdForUpdate(sub.getId())).thenReturn(Optional.of(sub));

        FillSubmission approved = service.reviewSubmission(sub.getId(), true, "通过", "admin");
        assertThat(approved.getStatus()).isEqualTo("APPROVED");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).update(sqlCaptor.capture(), any(Object[].class));
        assertThat(sqlCaptor.getAllValues()).anyMatch(sql -> sql.contains("DELETE FROM \"ods\".\"fill_rev_v1\"") && sql.contains("\"_submission_id\""));
        assertThat(sqlCaptor.getAllValues()).anyMatch(sql -> sql.contains("INSERT INTO \"ods\".\"fill_rev_v1\"") && sql.contains("\"amount\""));
        assertThat(sqlCaptor.getAllValues()).noneMatch(sql -> sql.contains("fill_rev_v2"));
    }

    @Test
    void rejectsNonAssigneeForSaveDraftSubmitAndImportExcel() throws Exception {
        FillForm form = sampleForm("creator1");
        when(formRepo.findById(form.getId())).thenReturn(Optional.of(form));

        FillTask userAssignedTask = new FillTask();
        userAssignedTask.setId(UUID.randomUUID());
        userAssignedTask.setFormId(form.getId());
        userAssignedTask.setTitle("个人任务");
        userAssignedTask.setStatus("OPEN");
        userAssignedTask.setAssigneeLogin("alice");
        userAssignedTask.setAssigneeDept("D01");
        userAssignedTask.setFieldsSnapshotJson(form.getFieldsJson());
        when(taskRepo.findById(userAssignedTask.getId())).thenReturn(Optional.of(userAssignedTask));

        // Same department user "bob" cannot fill a task specifically assigned to "alice"
        authenticate("bob", "D01", AuthoritiesConstants.EMPLOYEE);
        assertThatThrownBy(() -> service.saveOrSubmitRows(userAssignedTask.getId(), List.of(Map.of("col1", "v")), false, "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.saveOrSubmitRows(userAssignedTask.getId(), List.of(Map.of("col1", "v")), true, "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);

        byte[] xlsx = buildSimpleExcel("列1", "val");
        assertThatThrownBy(() -> service.importExcel(userAssignedTask.getId(), new ByteArrayInputStream(xlsx), "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.exportTaskTemplateXlsx(userAssignedTask.getId(), "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);

        // Department-assigned task (assigneeLogin == null) rejects different department, allows matching department
        FillTask deptTask = new FillTask();
        deptTask.setId(UUID.randomUUID());
        deptTask.setFormId(form.getId());
        deptTask.setTitle("部门任务");
        deptTask.setStatus("OPEN");
        deptTask.setAssigneeDept("D01");
        deptTask.setFieldsSnapshotJson(form.getFieldsJson());
        when(taskRepo.findById(deptTask.getId())).thenReturn(Optional.of(deptTask));

        authenticate("charlie", "D02", AuthoritiesConstants.EMPLOYEE);
        assertThatThrownBy(() -> service.saveOrSubmitRows(deptTask.getId(), List.of(Map.of("col1", "v")), false, "charlie", "D02"))
            .isInstanceOf(AccessDeniedException.class);

        authenticate("dave", "D01", AuthoritiesConstants.EMPLOYEE);
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(deptTask.getId(), "dave"))
            .thenReturn(Optional.empty());
        Map<String, Object> ok = service.saveOrSubmitRows(deptTask.getId(), List.of(Map.of("col1", "v")), false, "dave", "D01");
        assertThat(((FillSubmission) ok.get("submission")).getStatus()).isEqualTo("DRAFT");
    }

    @Test
    @SuppressWarnings("unchecked")
    void enforcesDeptScopeDraftIsolationSummaryByDepartmentAndBomCsvExport() throws Exception {
        FillForm form = sampleForm("ownerAdmin");
        when(formRepo.findById(form.getId())).thenReturn(Optional.of(form));
        when(formRepo.findAll()).thenReturn(List.of(form));

        FillTask t1 = new FillTask();
        t1.setId(UUID.randomUUID());
        t1.setFormId(form.getId());
        t1.setTitle("D01 任务1");
        t1.setPeriodKey("2026-12");
        t1.setAssigneeDept("D01");
        t1.setStatus("OPEN");

        FillTask t2 = new FillTask();
        t2.setId(UUID.randomUUID());
        t2.setFormId(form.getId());
        t2.setTitle("D01 任务2");
        t2.setPeriodKey("2026-12");
        t2.setAssigneeDept("D01");
        t2.setStatus("OPEN");

        FillTask t3 = new FillTask();
        t3.setId(UUID.randomUUID());
        t3.setFormId(form.getId());
        t3.setTitle("D02 任务1");
        t3.setPeriodKey("2026-11");
        t3.setAssigneeDept("D02");
        t3.setStatus("OPEN");

        FillSubmission s1Approved = submission(t1.getId(), form.getId(), "alice", "D01", "APPROVED", "[{\"col1\":\"hello, \\\"world\\\"\"}]");
        FillSubmission s2Draft = submission(t2.getId(), form.getId(), "alice", "D01", "DRAFT", "[{\"col1\":\"SECRET_DRAFT_ONLY_ALICE\"}]");
        FillSubmission s3Submitted = submission(t3.getId(), form.getId(), "bob", "D02", "SUBMITTED", "[{\"col1\":\"D02_VALUE\"}]");

        when(taskRepo.findByFormIdOrderByCreatedAtDesc(form.getId())).thenReturn(List.of(t1, t2, t3));
        when(taskRepo.findAll()).thenReturn(List.of(t1, t2, t3));
        when(submissionRepo.findByFormIdOrderByUpdatedAtDesc(form.getId())).thenReturn(List.of(s1Approved, s2Draft, s3Submitted));

        // 1. Normal user in D01 (eve): cannot see D02 and cannot see alice's DRAFT
        authenticate("eve", "D01", AuthoritiesConstants.EMPLOYEE);
        List<FillSubmission> eveSubs = service.listSubmissions(null, form.getId(), null);
        assertThat(eveSubs).extracting(FillSubmission::getId).containsExactly(s1Approved.getId());

        List<Map<String, Object>> eveRecords = service.queryRecords(form.getId(), null, null, 100);
        assertThat(eveRecords).hasSize(1);
        assertThat(eveRecords.get(0).get("col1")).isEqualTo("hello, \"world\"");

        byte[] csvBytes = service.exportRecordsCsv(form.getId(), null);
        // UTF-8 BOM check
        assertThat(csvBytes[0]).isEqualTo((byte) 0xEF);
        assertThat(csvBytes[1]).isEqualTo((byte) 0xBB);
        assertThat(csvBytes[2]).isEqualTo((byte) 0xBF);
        String csvText = new String(csvBytes, 3, csvBytes.length - 3, StandardCharsets.UTF_8);
        assertThat(csvText).contains("\"hello, \"\"world\"\"\"");
        assertThat(csvText).doesNotContain("SECRET_DRAFT_ONLY_ALICE");
        assertThat(csvText).doesNotContain("D02_VALUE");

        Map<String, Object> eveSummary = service.summary(form.getId());
        List<Map<String, Object>> eveDepts = (List<Map<String, Object>>) eveSummary.get("byDepartment");
        assertThat(eveDepts).hasSize(1);
        assertThat(eveDepts.get(0).get("deptCode")).isEqualTo("D01");
        assertThat(eveDepts.get(0).get("totalTasks")).isEqualTo(2);
        assertThat(eveDepts.get(0).get("submittedTasks")).isEqualTo(1);
        assertThat(eveDepts.get(0).get("approvedTasks")).isEqualTo(1);
        assertThat(eveDepts.get(0).get("completionRate")).isEqualTo(50.0);

        // 2. Admin sees both D01 and D02, can filter by dept/period/keyword, and still NEVER gets DRAFT in queryRecords/export
        authenticate("admin", "D00", AuthoritiesConstants.ADMIN);
        Map<String, Object> adminSummary = service.summary(form.getId());
        List<Map<String, Object>> adminDepts = (List<Map<String, Object>>) adminSummary.get("byDepartment");
        assertThat(adminDepts).extracting(m -> m.get("deptCode")).containsExactly("D01", "D02");

        List<Map<String, Object>> filteredD02 = service.queryRecords(form.getId(), "2026-11", null, "D02", "D02_VALUE", 100);
        assertThat(filteredD02).hasSize(1);
        assertThat(filteredD02.get(0).get("_dept")).isEqualTo("D02");

        Map<String, Object> d02Summary = service.summary(form.getId(), null, "D02", "2026-11", "D02");
        assertThat(d02Summary.get("totalTasks")).isEqualTo(1);
        assertThat(d02Summary.get("submittedCount")).isEqualTo(1L);
        assertThat(d02Summary.get("approvedCount")).isEqualTo(0L);
        assertThat(d02Summary.get("approvedRows")).isEqualTo(0L);
        List<Map<String, Object>> d02SummaryDepts = (List<Map<String, Object>>) d02Summary.get("byDepartment");
        assertThat(d02SummaryDepts).hasSize(1);
        assertThat(d02SummaryDepts.get(0).get("deptCode")).isEqualTo("D02");

        byte[] d02Csv = service.exportRecordsCsv(form.getId(), "2026-11", "D02", "D02_VALUE");
        String d02CsvText = new String(d02Csv, 3, d02Csv.length - 3, StandardCharsets.UTF_8);
        assertThat(d02CsvText).contains("D02_VALUE");
        assertThat(d02CsvText).doesNotContain("hello");

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(service.exportRecordsXlsx(form.getId(), "2026-11", "D02", "D02_VALUE")))) {
            var sheet = wb.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(1);
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("D02_VALUE");
            assertThat(sheet.getRow(1).getCell(2).getStringCellValue()).isEqualTo("D02");
        }

        List<Map<String, Object>> adminAllRecords = service.queryRecords(form.getId(), null, null, 100);
        assertThat(adminAllRecords).hasSize(2);
        assertThat(adminAllRecords).noneMatch(r -> "DRAFT".equals(r.get("_status")));
    }

    @Test
    void summaryEndpointAcceptsPeriodKeyAliasAlongsidePeriodDeptAndKeyword() throws Exception {
        DataFillingService mockService = mock(DataFillingService.class);
        UUID formId = UUID.randomUUID();
        when(mockService.summary(formId, null, "D02", "2026-11", "预算")).thenReturn(Map.of("totalTasks", 3));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DataFillingResource(mockService)).build();

        mvc
            .perform(
                MockMvcRequestBuilders.get("/api/filling/summary")
                    .param("formId", formId.toString())
                    .param("periodKey", "2026-11")
                    .param("dept", "D02")
                    .param("keyword", "预算")
            )
            .andExpect(MockMvcResultMatchers.status().isOk())
            .andExpect(MockMvcResultMatchers.jsonPath("$.data.totalTasks").value(3));

        verify(mockService).summary(formId, null, "D02", "2026-11", "预算");
    }

    @Test
    void reviewRejectNeverWritesOdsAndOdsLandingFailurePropagatesWithoutApproving() {
        authenticate("admin", "D00", AuthoritiesConstants.ADMIN);
        FillForm form = sampleForm("admin");
        when(formRepo.findById(form.getId())).thenReturn(Optional.of(form));

        FillTask task = new FillTask();
        task.setId(UUID.randomUUID());
        task.setFormId(form.getId());
        task.setPeriodKey("2026-12");
        task.setTargetSchemaSnapshot("ods");
        task.setTargetTableSnapshot("fill_safe");
        task.setFieldsSnapshotJson(form.getFieldsJson());
        when(taskRepo.findById(task.getId())).thenReturn(Optional.of(task));

        // Reject case -> zero JDBC calls
        FillSubmission toReject = submission(task.getId(), form.getId(), "alice", "D01", "SUBMITTED", "[{\"col1\":\"x\"}]");
        when(submissionRepo.findByIdForUpdate(toReject.getId())).thenReturn(Optional.of(toReject));
        FillSubmission rejected = service.reviewSubmission(toReject.getId(), false, "数据不完整", "admin");
        assertThat(rejected.getStatus()).isEqualTo("REJECTED");
        verifyNoInteractions(jdbcTemplate);

        // ODS failure case -> exception propagates so @Transactional rolls back and status is NEVER saved as APPROVED
        FillSubmission toFail = submission(task.getId(), form.getId(), "alice", "D01", "SUBMITTED", "[{\"col1\":\"x\"}]");
        when(submissionRepo.findByIdForUpdate(toFail.getId())).thenReturn(Optional.of(toFail));
        doThrow(new RuntimeException("ODS write disk full")).when(jdbcTemplate).update(startsWith("INSERT INTO"), any(Object[].class));

        assertThatThrownBy(() -> service.reviewSubmission(toFail.getId(), true, "通过", "admin"))
            .isInstanceOf(RuntimeException.class)
            .hasMessageContaining("ODS write disk full");
        assertThat(toFail.getStatus()).isEqualTo("SUBMITTED");
        verify(submissionRepo, never()).save(argThat((FillSubmission s) -> s.getId().equals(toFail.getId()) && "APPROVED".equals(s.getStatus())));
    }

    @Test
    void limitsReviewToInstituteManagersOrAuthorizedDepartmentReviewers() {
        FillForm form = sampleForm("creator");
        FillTask task = new FillTask();
        task.setId(UUID.randomUUID());
        task.setFormId(form.getId());
        task.setAssigneeDept("D02");
        FillSubmission submission = submission(task.getId(), form.getId(), "alice", "D01", "SUBMITTED", "[{}]");
        when(submissionRepo.findByIdForUpdate(submission.getId())).thenReturn(Optional.of(submission));
        when(taskRepo.findById(task.getId())).thenReturn(Optional.of(task));

        authenticate("owner-b", "D02", AuthoritiesConstants.DEPT_DATA_OWNER);
        assertThatThrownBy(() -> service.reviewSubmission(submission.getId(), false, "驳回", "owner-b"))
            .isInstanceOf(AccessDeniedException.class);

        authenticate("employee-a", "D01", AuthoritiesConstants.EMPLOYEE);
        assertThatThrownBy(() -> service.reviewSubmission(submission.getId(), true, "通过", "employee-a"))
            .isInstanceOf(AccessDeniedException.class);

        assertThat(submission.getStatus()).isEqualTo("SUBMITTED");
        verify(submissionRepo, never()).save(any());
        verifyNoInteractions(jdbcTemplate);

        authenticate("owner-a", "D01", AuthoritiesConstants.DEPT_DATA_OWNER);
        assertThat(service.reviewSubmission(submission.getId(), false, "驳回", "owner-a").getStatus()).isEqualTo("REJECTED");
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void exportsHistoricTaskColumnsBeyondTheInteractiveQueryLimitAndRejectsTruncation() throws Exception {
        FillForm form = sampleForm("admin");
        FillTask task = new FillTask();
        task.setId(UUID.randomUUID());
        task.setFormId(form.getId());
        task.setFieldsSnapshotJson("[{\"name\":\"historic\",\"label\":\"旧字段\",\"type\":\"STRING\"}]");
        when(formRepo.findById(form.getId())).thenReturn(Optional.of(form));
        when(formRepo.findAll()).thenReturn(List.of(form));
        when(taskRepo.findAll()).thenReturn(List.of(task));

        authenticate("admin", "D00", AuthoritiesConstants.ADMIN);
        FillSubmission submission = submission(task.getId(), form.getId(), "alice", "D01", "APPROVED", "[]");
        ObjectMapper mapper = new ObjectMapper();
        submission.setRowsJson(
            mapper.writeValueAsString(IntStream.rangeClosed(1, 501).mapToObj(i -> Map.of("historic", "历史 " + i)).toList())
        );
        when(submissionRepo.findByFormIdOrderByUpdatedAtDesc(form.getId())).thenReturn(List.of(submission));

        assertThat(service.queryRecords(form.getId(), null, null, 2000)).hasSize(500);
        assertThat(new String(service.exportRecordsCsv(form.getId(), null), StandardCharsets.UTF_8)).contains("旧字段", "历史 501");
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(service.exportRecordsXlsx(form.getId(), null)))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(1).getStringCellValue()).isEqualTo("旧字段");
            assertThat(sheet.getRow(501).getCell(1).getStringCellValue()).isEqualTo("历史 501");
        }

        submission.setRowsJson(mapper.writeValueAsString(IntStream.range(0, 2001).mapToObj(i -> Map.of("historic", i)).toList()));
        assertThatThrownBy(() -> service.exportRecordsCsv(form.getId(), null))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("请缩小筛选范围");
    }

    private FillForm sampleForm(String createdBy) {
        FillForm form = new FillForm();
        form.setId(UUID.randomUUID());
        form.setCode("FORM_A");
        form.setName("测试表单");
        form.setTargetSchema("ods");
        form.setTargetTable("fill_test");
        form.setFieldsJson("[{\"name\":\"col1\",\"label\":\"列1\",\"type\":\"STRING\",\"required\":true,\"options\":[],\"defaultValue\":null}]");
        form.setVersion(1);
        form.setStatus("PUBLISHED");
        form.setCreatedBy(createdBy);
        return form;
    }

    private FillSubmission submission(UUID taskId, UUID formId, String login, String dept, String status, String rowsJson) {
        FillSubmission sub = new FillSubmission();
        sub.setId(UUID.randomUUID());
        sub.setTaskId(taskId);
        sub.setFormId(formId);
        sub.setSubmitterLogin(login);
        sub.setSubmitterDept(dept);
        sub.setStatus(status);
        sub.setRowCount(1);
        sub.setRowsJson(rowsJson);
        sub.setSubmittedAt(Instant.now());
        return sub;
    }

    private byte[] buildSimpleExcel(String header, String value) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var sheet = wb.createSheet("data");
            sheet.createRow(0).createCell(0).setCellValue(header);
            sheet.createRow(1).createCell(0).setCellValue(value);
            wb.write(out);
            return out.toByteArray();
        }
    }

    private void authenticate(String username, String deptCode, String... roles) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("preferred_username", username);
        claims.put("dept_code", deptCode);
        claims.put("roles", List.of(roles));
        Jwt jwt = new Jwt("token-" + username, Instant.now(), Instant.now().plusSeconds(3600), Map.of("alg", "none"), claims);
        List<SimpleGrantedAuthority> auths = new ArrayList<>();
        for (String role : roles) {
            auths.add(new SimpleGrantedAuthority(role));
        }
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, auths, username));
    }
}
