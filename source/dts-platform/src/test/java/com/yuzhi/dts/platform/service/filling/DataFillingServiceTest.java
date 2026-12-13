package com.yuzhi.dts.platform.service.filling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.filling.FillForm;
import com.yuzhi.dts.platform.domain.filling.FillSubmission;
import com.yuzhi.dts.platform.domain.filling.FillTask;
import com.yuzhi.dts.platform.repository.filling.FillFormRepository;
import com.yuzhi.dts.platform.repository.filling.FillSubmissionRepository;
import com.yuzhi.dts.platform.repository.filling.FillTaskRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

class DataFillingServiceTest {

    private FillFormRepository formRepo;
    private FillTaskRepository taskRepo;
    private FillSubmissionRepository submissionRepo;
    private DataFillingService service;
    private FillForm form;
    private FillTask task;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        formRepo = mock(FillFormRepository.class);
        taskRepo = mock(FillTaskRepository.class);
        submissionRepo = mock(FillSubmissionRepository.class);
        service = new DataFillingService(
            formRepo,
            taskRepo,
            submissionRepo,
            new FillingOdsTargets(mock(JdbcTemplate.class)),
            new ObjectMapper(),
            mock(AuditService.class)
        );
        when(formRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(taskRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(submissionRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        form = new FillForm();
        form.setId(UUID.randomUUID());
        form.setCode("BUDGET_MONTHLY");
        form.setName("月度预算表");
        form.setTargetSchema("ods");
        form.setTargetTable("fill_budget_monthly");
        form.setStatus("PUBLISHED");
        form.setVersion(1);
        form.setFieldsJson(
            """
            [
              {"name":"project_name","label":"项目名称","type":"STRING","required":true,"options":[],"defaultValue":null},
              {"name":"budget_amount","label":"预算金额","type":"NUMBER","required":true,"options":[],"defaultValue":null},
              {"name":"report_date","label":"填报日期","type":"DATE","required":true,"options":[],"defaultValue":null},
              {"name":"is_key","label":"是否重点","type":"BOOLEAN","required":true,"options":[],"defaultValue":null},
              {"name":"category","label":"类别","type":"ENUM","required":false,"options":["研发","采购"],"defaultValue":null}
            ]
            """
        );

        task = new FillTask();
        task.setId(UUID.randomUUID());
        task.setFormId(form.getId());
        task.setTitle("2026-12 月度预算填报");
        task.setStatus("OPEN");
        task.setAssigneeLogin("alice");
        task.setAssigneeDept("D01");
        task.setFieldsSnapshotJson(form.getFieldsJson());

        when(formRepo.findById(form.getId())).thenReturn(Optional.of(form));
        when(taskRepo.findById(task.getId())).thenReturn(Optional.of(task));
        authenticate("alice", "D01", AuthoritiesConstants.EMPLOYEE);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @SuppressWarnings("unchecked")
    void validationFailurePreservesExistingDraftWithoutOverwriting() throws Exception {
        FillSubmission existingDraft = new FillSubmission();
        existingDraft.setId(UUID.randomUUID());
        existingDraft.setTaskId(task.getId());
        existingDraft.setFormId(form.getId());
        existingDraft.setSubmitterLogin("alice");
        existingDraft.setSubmitterDept("D01");
        existingDraft.setStatus("DRAFT");
        existingDraft.setRowCount(1);
        existingDraft.setRowsJson("[{\"project_name\":\"原有草稿\",\"budget_amount\":\"999\"}]");
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(task.getId(), "alice"))
            .thenReturn(Optional.of(existingDraft));

        byte[] invalidXlsx = buildWorkbook(
            List.of("项目名称", "预算金额", "填报日期", "是否重点", "类别"),
            List.of(
                List.of("合法行", "100.5", "2026-12-02", "是", "研发"),
                List.of("异常行", "not-a-num", "2026-02-30", "maybe", "未知")
            )
        );
        MockMultipartFile file = new MockMultipartFile(
            "file",
            "budget.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            invalidXlsx
        );

        Map<String, Object> result = service.importFile(task.getId(), file, "alice", "D01");

        assertThat(result.get("saved")).isEqualTo(false);
        assertThat(result.get("importedCount")).isEqualTo(0);
        assertThat(result.get("errorCount")).isEqualTo(4);
        assertThat(result.get("submission")).isNull();
        assertThat((List<Map<String, Object>>) result.get("rows")).hasSize(2);
        List<Map<String, Object>> errors = (List<Map<String, Object>>) result.get("errors");
        assertThat(errors).hasSize(4);
        assertThat(errors).anyMatch(e -> "budget_amount".equals(e.get("field")) && Integer.valueOf(2).equals(e.get("rowNo")));
        assertThat(errors).anyMatch(e -> "report_date".equals(e.get("field")) && Integer.valueOf(2).equals(e.get("rowNo")));
        assertThat(errors).anyMatch(e -> "is_key".equals(e.get("field")) && Integer.valueOf(2).equals(e.get("rowNo")));
        assertThat(errors).anyMatch(e -> "category".equals(e.get("field")) && Integer.valueOf(2).equals(e.get("rowNo")));

        // Existing draft MUST remain completely untouched
        verify(submissionRepo, never()).save(any());
        assertThat(existingDraft.getRowsJson()).contains("原有草稿");
        assertThat(existingDraft.getStatus()).isEqualTo("DRAFT");
    }

    @Test
    @SuppressWarnings("unchecked")
    void validatesDateAndBooleanFormatsStrictAndCaseInsensitive() {
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(task.getId(), "alice"))
            .thenReturn(Optional.empty());

        List<Map<String, Object>> validRows = List.of(
            Map.of("project_name", "P1", "budget_amount", "10", "report_date", "2026-12-02", "is_key", "true"),
            Map.of("project_name", "P2", "budget_amount", "20", "report_date", "2026/12/02", "is_key", "FALSE"),
            Map.of("project_name", "P3", "budget_amount", "30", "report_date", "2026-12-02T10:30:00Z", "is_key", "1"),
            Map.of("project_name", "P4", "budget_amount", "40", "report_date", "2026-12-02T10:30:00+08:00", "is_key", "0"),
            Map.of("project_name", "P5", "budget_amount", "50", "report_date", "2026-12-02T08:00:00", "is_key", "是"),
            Map.of("project_name", "P6", "budget_amount", "60", "report_date", "2024-02-29", "is_key", "否")
        );

        Map<String, Object> okResult = service.saveOrSubmitRows(task.getId(), validRows, true, "alice", "D01");
        assertThat((List<?>) okResult.get("validationErrors")).isEmpty();
        assertThat(((FillSubmission) okResult.get("submission")).getStatus()).isEqualTo("SUBMITTED");

        List<Map<String, Object>> badDateAndBoolRows = List.of(
            Map.of("project_name", "B1", "budget_amount", "10", "report_date", "2026-02-29", "is_key", "yes"),
            Map.of("project_name", "B2", "budget_amount", "NaN", "report_date", "12-02-2026", "is_key", "2"),
            Map.of("project_name", "B3", "budget_amount", "15", "report_date", "not-a-date", "is_key", "Y")
        );
        Map<String, Object> draftResult = service.saveOrSubmitRows(task.getId(), badDateAndBoolRows, false, "alice", "D01");
        List<Map<String, Object>> errs = (List<Map<String, Object>>) draftResult.get("validationErrors");
        assertThat(errs).hasSize(7);
        assertThat(errs).anyMatch(e -> Integer.valueOf(1).equals(e.get("rowNo")) && "report_date".equals(e.get("field")));
        assertThat(errs).anyMatch(e -> Integer.valueOf(1).equals(e.get("rowNo")) && "is_key".equals(e.get("field")));
        assertThat(errs).anyMatch(e -> Integer.valueOf(2).equals(e.get("rowNo")) && "budget_amount".equals(e.get("field")));
        assertThat(errs).anyMatch(e -> Integer.valueOf(2).equals(e.get("rowNo")) && "report_date".equals(e.get("field")));
        assertThat(errs).anyMatch(e -> Integer.valueOf(2).equals(e.get("rowNo")) && "is_key".equals(e.get("field")));
        assertThat(errs).anyMatch(e -> Integer.valueOf(3).equals(e.get("rowNo")) && "report_date".equals(e.get("field")));
        assertThat(errs).anyMatch(e -> Integer.valueOf(3).equals(e.get("rowNo")) && "is_key".equals(e.get("field")));

        assertThatThrownBy(() -> service.saveOrSubmitRows(task.getId(), badDateAndBoolRows, true, "alice", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("数据校验未通过");
    }

    @Test
    @SuppressWarnings("unchecked")
    void importsRfc4180CsvWithUtf8BomQuotedCommasEscapedQuotesAndNewlines() {
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(task.getId(), "alice"))
            .thenReturn(Optional.empty());

        String csvBody =
            "项目名称,预算金额,填报日期,是否重点,类别\r\n" +
            "\"project_name (STRING, 必填)\",\"budget_amount (NUMBER, 必填)\",\"report_date (DATE, 必填)\",\"is_key (BOOLEAN, 必填)\",category (ENUM)\r\n" +
            "\"研发部,一组 \"\"核心\"\" 项目\",12345.67,2026-12-02,TRUE,研发\r\n" +
            "\"多行备注\n第二行内容\",88.5,2026/12/03,否,采购\r\n";

        byte[] bom = new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
        byte[] textBytes = csvBody.getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[bom.length + textBytes.length];
        System.arraycopy(bom, 0, withBom, 0, bom.length);
        System.arraycopy(textBytes, 0, withBom, bom.length, textBytes.length);

        MockMultipartFile csvFile = new MockMultipartFile("file", "filling.csv", "text/csv", withBom);
        Map<String, Object> result = service.importFile(task.getId(), csvFile, "alice", "D01");

        assertThat(result.get("saved")).isEqualTo(true);
        assertThat(result.get("importedCount")).isEqualTo(2);
        assertThat(result.get("errorCount")).isEqualTo(0);
        assertThat((List<?>) result.get("errors")).isEmpty();
        assertThat(result.get("submission")).isInstanceOf(FillSubmission.class);

        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("project_name")).isEqualTo("研发部,一组 \"核心\" 项目");
        assertThat(rows.get(0).get("budget_amount")).isEqualTo("12345.67");
        assertThat(rows.get(0).get("report_date")).isEqualTo("2026-12-02");
        assertThat(rows.get(0).get("is_key")).isEqualTo("TRUE");
        assertThat(rows.get(1).get("project_name")).isEqualTo("多行备注\n第二行内容");
        assertThat(rows.get(1).get("report_date")).isEqualTo("2026/12/03");
        assertThat(rows.get(1).get("is_key")).isEqualTo("否");

        verify(submissionRepo).save(any(FillSubmission.class));
    }

    @Test
    void csvValidationFailureBlocksSaveAndPreservesRejectedSubmission() {
        FillSubmission rejectedSub = new FillSubmission();
        rejectedSub.setId(UUID.randomUUID());
        rejectedSub.setTaskId(task.getId());
        rejectedSub.setFormId(form.getId());
        rejectedSub.setSubmitterLogin("alice");
        rejectedSub.setStatus("REJECTED");
        rejectedSub.setRowsJson("[{\"project_name\":\"待修改旧稿\"}]");
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(task.getId(), "alice"))
            .thenReturn(Optional.of(rejectedSub));

        String badCsv = "项目名称,预算金额,填报日期,是否重点\n测试项目,100,2026-13-40,invalid_bool\n";
        MockMultipartFile csvFile = new MockMultipartFile(
            "file",
            "bad.csv",
            "application/vnd.ms-excel",
            badCsv.getBytes(StandardCharsets.UTF_8)
        );

        Map<String, Object> result = service.importFile(task.getId(), csvFile, "alice", "D01");

        assertThat(result.get("saved")).isEqualTo(false);
        assertThat(result.get("importedCount")).isEqualTo(0);
        assertThat(result.get("errorCount")).isEqualTo(2);
        assertThat(result.get("submission")).isNull();
        verify(submissionRepo, never()).save(any());
        assertThat(rejectedSub.getStatus()).isEqualTo("REJECTED");
    }

    @Test
    void emptyDataFileDoesNotOverwriteExistingDraft() {
        String headerOnlyCsv = "项目名称,预算金额,填报日期,是否重点\n";
        MockMultipartFile csvFile = new MockMultipartFile(
            "file",
            "empty-rows.csv",
            "text/csv",
            headerOnlyCsv.getBytes(StandardCharsets.UTF_8)
        );

        Map<String, Object> result = service.importFile(task.getId(), csvFile, "alice", "D01");

        assertThat(result.get("saved")).isEqualTo(false);
        assertThat(result.get("importedCount")).isEqualTo(0);
        assertThat(result.get("errorCount")).isEqualTo(0);
        assertThat(result.get("submission")).isNull();
        assertThat((List<?>) result.get("rows")).isEmpty();
        verify(submissionRepo, never()).save(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void importsXlsxViaMagicBytesAndFormatsNativeExcelDates() throws Exception {
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(task.getId(), "alice"))
            .thenReturn(Optional.empty());

        byte[] xlsxBytes;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("填报");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("项目名称");
            header.createCell(1).setCellValue("预算金额");
            header.createCell(2).setCellValue("填报日期");
            header.createCell(3).setCellValue("是否重点");

            Row row1 = sheet.createRow(1);
            row1.createCell(0).setCellValue("鲲鹏适配");
            row1.createCell(1).setCellValue(2500.5);
            Cell dateCell = row1.createCell(2);
            dateCell.setCellValue(LocalDate.of(2026, 12, 2));
            CellStyle dateStyle = wb.createCellStyle();
            CreationHelper helper = wb.getCreationHelper();
            dateStyle.setDataFormat(helper.createDataFormat().getFormat("m/d/yy"));
            dateCell.setCellStyle(dateStyle);
            row1.createCell(3).setCellValue("是");

            wb.write(out);
            xlsxBytes = out.toByteArray();
        }

        // Upload without .xlsx extension to verify PK zip magic byte detection
        MockMultipartFile file = new MockMultipartFile("file", "upload-blob", "application/octet-stream", xlsxBytes);
        Map<String, Object> result = service.importFile(task.getId(), file, "alice", "D01");

        assertThat(result.get("saved")).isEqualTo(true);
        assertThat(result.get("importedCount")).isEqualTo(1);
        assertThat(result.get("errorCount")).isEqualTo(0);
        assertThat(result.get("submission")).isInstanceOf(FillSubmission.class);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(rows.get(0).get("report_date")).isEqualTo("2026-12-02");
        verify(submissionRepo).save(any(FillSubmission.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void importsLegacyXlsWorkbookDetectedByOle2MagicBytes() throws Exception {
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(task.getId(), "alice"))
            .thenReturn(Optional.empty());

        byte[] xlsBytes;
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("填报");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("项目名称");
            header.createCell(1).setCellValue("预算金额");
            header.createCell(2).setCellValue("填报日期");
            header.createCell(3).setCellValue("是否重点");
            Row row1 = sheet.createRow(1);
            row1.createCell(0).setCellValue("旧版模板");
            row1.createCell(1).setCellValue(88);
            Cell dateCell = row1.createCell(2);
            dateCell.setCellValue(LocalDate.of(2026, 12, 4));
            CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("m/d/yy"));
            dateCell.setCellStyle(dateStyle);
            row1.createCell(3).setCellValue("否");
            wb.write(out);
            xlsBytes = out.toByteArray();
        }

        // No extension: the OLE2 signature alone must route the upload to the Excel parser.
        MockMultipartFile file = new MockMultipartFile("file", "upload-blob", "application/octet-stream", xlsBytes);
        Map<String, Object> result = service.importFile(task.getId(), file, "alice", "D01");

        assertThat(result.get("saved")).isEqualTo(true);
        assertThat(result.get("importedCount")).isEqualTo(1);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(rows.get(0).get("project_name")).isEqualTo("旧版模板");
        assertThat(rows.get(0).get("report_date")).isEqualTo("2026-12-04");
        verify(submissionRepo).save(any(FillSubmission.class));
    }

    @Test
    void rejectsUnsupportedFileFormatUnclosedCsvQuotesAndEmptyUpload() {
        MockMultipartFile pdfFile = new MockMultipartFile(
            "file",
            "report.pdf",
            "application/pdf",
            "%PDF-1.7".getBytes(StandardCharsets.UTF_8)
        );
        assertThatThrownBy(() -> service.importFile(task.getId(), pdfFile, "alice", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining(".xlsx、.xls 或 .csv");

        MockMultipartFile truncatedXls = new MockMultipartFile(
            "file",
            "legacy.xls",
            "application/vnd.ms-excel",
            new byte[] { (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0 }
        );
        assertThatThrownBy(() -> service.importFile(task.getId(), truncatedXls, "alice", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("解析 Excel 失败");

        MockMultipartFile brokenCsv = new MockMultipartFile(
            "file",
            "broken.csv",
            "text/csv",
            "项目名称,预算金额\n\"未闭合引号,100".getBytes(StandardCharsets.UTF_8)
        );
        assertThatThrownBy(() -> service.importFile(task.getId(), brokenCsv, "alice", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("未闭合的双引号");

        MockMultipartFile emptyFile = new MockMultipartFile("file", "empty.csv", "text/csv", new byte[0]);
        assertThatThrownBy(() -> service.importFile(task.getId(), emptyFile, "alice", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("不能为空");
    }

    @Test
    @SuppressWarnings("unchecked")
    void importsGb18030CsvWithoutBomFromWindowsExcel() {
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(task.getId(), "alice"))
            .thenReturn(Optional.empty());

        Charset gb18030 = Charset.forName("GB18030");
        String csvBody =
            "项目名称,预算金额,填报日期,是否重点,类别\r\n" +
            "\"研发部,年度\"\"重点\"\"预算\r\n第二行\",2580.75,2026-12-06,是,研发\r\n" +
            "采购专项资金,640,2026/12/07,否,采购\r\n";

        MockMultipartFile csvFile = new MockMultipartFile(
            "file",
            "windows-excel.csv",
            "text/csv",
            csvBody.getBytes(gb18030)
        );
        Map<String, Object> result = service.importFile(task.getId(), csvFile, "alice", "D01");

        assertThat(result.get("saved")).isEqualTo(true);
        assertThat(result.get("importedCount")).isEqualTo(2);
        assertThat(result.get("errorCount")).isEqualTo(0);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("project_name")).isEqualTo("研发部,年度\"重点\"预算\r\n第二行");
        assertThat(rows.get(0).get("budget_amount")).isEqualTo("2580.75");
        assertThat(rows.get(0).get("is_key")).isEqualTo("是");
        assertThat(rows.get(1).get("project_name")).isEqualTo("采购专项资金");
        assertThat(rows.get(1).get("category")).isEqualTo("采购");
        verify(submissionRepo).save(any(FillSubmission.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void importsPureAsciiAndUtf8WithoutBomCsv() {
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(task.getId(), "alice"))
            .thenReturn(Optional.empty());

        String csvBody =
            "project_name,budget_amount,report_date,is_key,category\n" +
            "Alpha Project,100,2026-12-01,true,研发\n";
        MockMultipartFile csvFile = new MockMultipartFile(
            "file",
            "utf8-nobom.csv",
            "text/csv",
            csvBody.getBytes(StandardCharsets.UTF_8)
        );
        Map<String, Object> result = service.importFile(task.getId(), csvFile, "alice", "D01");

        assertThat(result.get("saved")).isEqualTo(true);
        assertThat(result.get("importedCount")).isEqualTo(1);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(rows.get(0).get("project_name")).isEqualTo("Alpha Project");
        assertThat(rows.get(0).get("category")).isEqualTo("研发");
    }

    @Test
    void rejectsUtf8BomWithInvalidUtf8TailCorruptBytesAndBomOnlyCsv() {
        byte[] bomPlusGb18030 = mergeBytes(
            new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF },
            "项目名称,预算金额\n测试,100\n".getBytes(Charset.forName("GB18030"))
        );
        MockMultipartFile bomCorruptFile = new MockMultipartFile("file", "bom-corrupt.csv", "text/csv", bomPlusGb18030);
        assertThatThrownBy(() -> service.importFile(task.getId(), bomCorruptFile, "alice", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode().value()).isEqualTo(400));

        byte[] utf16LeBytes = mergeBytes(
            new byte[] { (byte) 0xFF, (byte) 0xFE },
            "项目名称,预算金额\n测试,100\n".getBytes(StandardCharsets.UTF_16LE)
        );
        MockMultipartFile utf16File = new MockMultipartFile("file", "utf16.csv", "text/csv", utf16LeBytes);
        assertThatThrownBy(() -> service.importFile(task.getId(), utf16File, "alice", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode().value()).isEqualTo(400));

        byte[] invalidBytes = new byte[] { (byte) 0xFF, (byte) 0x80, (byte) 0xFE, (byte) 0xFF };
        MockMultipartFile corruptFile = new MockMultipartFile("file", "corrupt.csv", "text/csv", invalidBytes);
        assertThatThrownBy(() -> service.importFile(task.getId(), corruptFile, "alice", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode().value()).isEqualTo(400));

        MockMultipartFile bomOnlyFile = new MockMultipartFile(
            "file",
            "bom-only.csv",
            "text/csv",
            new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF }
        );
        assertThatThrownBy(() -> service.importFile(task.getId(), bomOnlyFile, "alice", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("CSV 文件为空");
    }

    private static byte[] mergeBytes(byte[] first, byte[] second) {
        byte[] out = new byte[first.length + second.length];
        System.arraycopy(first, 0, out, 0, first.length);
        System.arraycopy(second, 0, out, first.length, second.length);
        return out;
    }

    private byte[] buildWorkbook(List<String> headers, List<List<String>> rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("data");
            Row headerRow = sheet.createRow(0);
            for (int c = 0; c < headers.size(); c++) {
                headerRow.createCell(c).setCellValue(headers.get(c));
            }
            for (int r = 0; r < rows.size(); r++) {
                Row row = sheet.createRow(r + 1);
                List<String> values = rows.get(r);
                for (int c = 0; c < values.size(); c++) {
                    row.createCell(c).setCellValue(values.get(c));
                }
            }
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
        List<SimpleGrantedAuthority> auths = java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, auths, username));
    }
}
