package com.yuzhi.dts.platform.service.filling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.filling.FillForm;
import com.yuzhi.dts.platform.domain.filling.FillTask;
import com.yuzhi.dts.platform.repository.filling.FillFormRepository;
import com.yuzhi.dts.platform.repository.filling.FillSubmissionRepository;
import com.yuzhi.dts.platform.repository.filling.FillTaskRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

class DataFillingValidationTest {

    private FillFormRepository formRepo;
    private FillTaskRepository taskRepo;
    private FillSubmissionRepository submissionRepo;
    private DataFillingService service;

    @BeforeEach
    void setUp() {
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
        when(submissionRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void generatesTemplateAndValidatesImportedExcelRows() throws Exception {
        FillForm form = service.createForm(
            Map.of(
                "code", "SALES_MONTHLY",
                "name", "月度销售填报",
                "targetSchema", "ods",
                "targetTable", "fill_sales_monthly",
                "fields", List.of(
                    Map.of("name", "dept_name", "label", "部门", "type", "STRING", "required", true),
                    Map.of("name", "revenue", "label", "营收", "type", "NUMBER", "required", true)
                )
            ),
            "admin",
            "D01"
        );
        when(formRepo.findById(form.getId())).thenReturn(Optional.of(form));

        byte[] templateBytes = service.exportTemplateXlsx(form.getId());
        assertThat(templateBytes).isNotEmpty();

        ByteArrayOutputStream filledOut = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(templateBytes))) {
            var sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("部门");
            var row2 = sheet.createRow(2);
            row2.createCell(0).setCellValue("研发部");
            row2.createCell(1).setCellValue("12345.5");
            var row3 = sheet.createRow(3);
            row3.createCell(0).setCellValue("市场部");
            row3.createCell(1).setCellValue("not_a_number");
            wb.write(filledOut);
        }

        UUID taskId = UUID.randomUUID();
        FillTask task = new FillTask();
        task.setId(taskId);
        task.setFormId(form.getId());
        task.setTitle("2026-12 销售填报");
        task.setStatus("OPEN");
        when(taskRepo.findById(taskId)).thenReturn(Optional.of(task));
        when(submissionRepo.findFirstByTaskIdAndSubmitterLoginIgnoreCaseOrderByUpdatedAtDesc(taskId, "alice"))
            .thenReturn(Optional.empty());

        Map<String, Object> imported = service.importExcel(
            taskId,
            new ByteArrayInputStream(filledOut.toByteArray()),
            "alice",
            "D01"
        );
        assertThat(imported.get("saved")).isEqualTo(false);
        assertThat(imported.get("importedCount")).isEqualTo(0);
        assertThat(imported.get("errorCount")).isEqualTo(1);
        assertThat(imported.get("submission")).isNull();
        assertThat((List<?>) imported.get("rows")).hasSize(2);
        verify(submissionRepo, never()).save(any());
    }

    @Test
    void rejectsUnsafeTargetTableIdentifier() {
        assertThatThrownBy(() ->
            service.createForm(
                Map.of(
                    "code", "BAD_FORM",
                    "name", "坏表名",
                    "targetTable", "bad; drop table users",
                    "fields", List.of(Map.of("name", "col1", "label", "列1", "type", "STRING"))
                ),
                "admin",
                "D01"
            )
        ).isInstanceOf(ResponseStatusException.class);
    }
}
