package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.InfraSecurityProperties;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

/**
 * S10DC-167: multi-sheet workbooks expose every worksheet, default to the first worksheet with
 * data, honour an explicit choice, and never count or preview style-only rows.
 */
class ExcelSheetSelectionTest {

    @TempDir
    Path tempDir;

    private FileUploadService service;

    @BeforeEach
    void setUp() {
        InfraSecurityProperties props = new InfraSecurityProperties();
        props.setEncryptionKey(
            Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8))
        );
        props.setKeyVersion("v1");
        InfraSettingsCryptoService crypto = new InfraSettingsCryptoService(props);
        crypto.init();
        AddaxProperties addax = mock(AddaxProperties.class);
        when(addax.getJobDir()).thenReturn(tempDir.toString());
        IngestionSettingsService settings = mock(IngestionSettingsService.class);
        when(settings.getSettings(any()))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of("jobDir", tempDir.toString())));
        service = new FileUploadService(addax, settings, mock(CsvParseService.class), crypto);
    }

    /**
     * Mirrors the reported workbook: the first worksheet has a header and 19 style-only rows,
     * later worksheets hold real data (with a style-only gap and style-only tail).
     */
    static byte[] projectWorkbook() throws Exception {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle styled = workbook.createCellStyle();
            styled.setFillForegroundColor(IndexedColors.LIGHT_YELLOW.getIndex());
            styled.setFillPattern(FillPatternType.SOLID_FOREGROUND);

            Sheet basic = workbook.createSheet("项目基本信息");
            header(basic, "项目编号", "项目名称", "负责人");
            for (int r = 1; r <= 19; r++) {
                styleOnlyRow(basic, r, 3, styled);
            }

            Sheet plan = workbook.createSheet("项目节点计划");
            header(plan, "节点", "计划日期");
            Row p1 = plan.createRow(1);
            p1.createCell(0).setCellValue("立项");
            p1.createCell(1).setCellValue("2026-01-01");

            Sheet imported = workbook.createSheet("项目节点计划-导入");
            header(imported, "项目编号", "节点名称", "完成比例", "备注");
            Row i1 = imported.createRow(1);
            i1.createCell(0).setCellValue("P-001");
            i1.createCell(1).setCellValue("设计");
            i1.createCell(2).setCellValue(0.5);
            styleOnlyRow(imported, 2, 4, styled);
            Row i3 = imported.createRow(3);
            i3.createCell(0).setCellValue("P-002");
            i3.createCell(1).setCellValue("   ");
            i3.createCell(3).setCellValue("复核");
            Row whitespaceOnly = imported.createRow(4);
            whitespaceOnly.createCell(1).setCellValue("  ");
            for (int r = 5; r < 12; r++) {
                styleOnlyRow(imported, r, 6, styled);
            }

            workbook.createSheet("项目付款计划");
            Sheet customers = workbook.createSheet("客户原始信息表");
            header(customers, "客户");
            customers.createRow(1).createCell(0).setCellValue("客户A");

            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static void header(Sheet sheet, String... names) {
        Row header = sheet.createRow(0);
        for (int i = 0; i < names.length; i++) {
            header.createCell(i).setCellValue(names[i]);
        }
    }

    private static void styleOnlyRow(Sheet sheet, int rowIndex, int width, CellStyle style) {
        Row row = sheet.createRow(rowIndex);
        for (int c = 0; c < width; c++) {
            row.createCell(c).setCellStyle(style);
        }
    }

    private MockMultipartFile upload(byte[] bytes) {
        return new MockMultipartFile("file", "项目1014.xlsx", null, bytes);
    }

    @Test
    void uploadListsAllSheetsAndDefaultsToFirstSheetWithData() throws Exception {
        var result = service.handleUploadAndParse(upload(projectWorkbook()), 20, null, null);

        assertThat(result.sheets())
            .extracting(FileUploadService.SheetMetadata::name)
            .containsExactly("项目基本信息", "项目节点计划", "项目节点计划-导入", "项目付款计划", "客户原始信息表");
        assertThat(result.sheets())
            .extracting(FileUploadService.SheetMetadata::rowCount)
            .containsExactly(0, 1, 2, 0, 1);
        assertThat(result.sheetIndex()).isEqualTo(1);
        assertThat(result.sheetName()).isEqualTo("项目节点计划");
        assertThat(result.columns()).extracting(FileUploadService.FileColumn::label).containsExactly("节点", "计划日期");
        assertThat(result.rowCount()).isEqualTo(1);
    }

    @Test
    void explicitSheetSwitchUpdatesColumnsRowCountAndPreviewWithoutStyleOnlyRows() throws Exception {
        var result = service.handleUploadAndParse(upload(projectWorkbook()), 20, 2, null);

        assertThat(result.sheetIndex()).isEqualTo(2);
        assertThat(result.sheetName()).isEqualTo("项目节点计划-导入");
        assertThat(result.columns())
            .extracting(FileUploadService.FileColumn::label)
            .containsExactly("项目编号", "节点名称", "完成比例", "备注");
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.preview()).hasSize(2);
        assertThat(result.preview().get(0)).startsWith("P-001", "设计");
        assertThat(result.preview().get(1).get(0)).isEqualTo("P-002");
        assertThat(result.preview().get(1).get(3)).isEqualTo("复核");
    }

    @Test
    void styleOnlyFirstSheetReportsZeroRowsAndEmptyPreview() throws Exception {
        var result = service.handleUploadAndParse(upload(projectWorkbook()), 20, null, "项目基本信息");

        assertThat(result.sheetIndex()).isEqualTo(0);
        assertThat(result.columns()).hasSize(3);
        assertThat(result.rowCount()).isZero();
        assertThat(result.preview()).isEmpty();
    }

    @Test
    void workbookWithoutAnyDataKeepsFirstSheetAsDefault() throws Exception {
        byte[] bytes;
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            workbook.createSheet("空表一");
            header(workbook.createSheet("只有表头"), "a", "b");
            workbook.write(out);
            bytes = out.toByteArray();
        }

        var result = service.handleUploadAndParse(upload(bytes), 20, null, null);

        assertThat(result.sheetIndex()).isZero();
        assertThat(result.sheetName()).isEqualTo("空表一");
        assertThat(result.rowCount()).isZero();
    }

    @Test
    void singleSheetWorkbookBehavesAsBefore() throws Exception {
        byte[] bytes;
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("数据");
            header(sheet, "姓名", "年龄");
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue("张三");
            row.createCell(1).setCellValue(30);
            workbook.write(out);
            bytes = out.toByteArray();
        }

        var result = service.handleUploadAndParse(upload(bytes), 20, null, null);

        assertThat(result.sheets()).hasSize(1);
        assertThat(result.sheetIndex()).isZero();
        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.preview()).containsExactly(List.of("张三", "30"));
    }

    @Test
    void runtimeHeaderCheckReadsSavedSheetAndKeepsLegacyFirstSheetDefault() throws Exception {
        byte[] bytes = projectWorkbook();

        assertThat(service.parseExcelHeaders(bytes)).hasSize(3);
        assertThat(service.parseExcelHeaders(bytes, "项目节点计划-导入")).hasSize(4);
        assertThat(service.parseExcelHeaders(bytes, "2")).hasSize(4);
        assertThatThrownBy(() -> service.parseExcelHeaders(bytes, "不存在的表"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("未找到指定工作表");
    }

    @Test
    void preCheckParserReadsSelectedSheetAndSkipsStyleOnlyRows() throws Exception {
        ExcelParseService parser = new ExcelParseService();

        var legacy = parser.parse(new ByteArrayInputStream(projectWorkbook()));
        assertThat(legacy.columns()).hasSize(3);
        assertThat(legacy.totalRows()).isZero();
        assertThat(legacy.rows()).isEmpty();
        assertThat(legacy.emptyRows()).hasSize(19);

        var selected = parser.parse(new ByteArrayInputStream(projectWorkbook()), "项目节点计划-导入");
        assertThat(selected.columns()).hasSize(4);
        assertThat(selected.totalRows()).isEqualTo(2);
        assertThat(selected.rows()).hasSize(2);
        assertThat(selected.rows().get(1).get(0)).isEqualTo("P-002");
    }
}
