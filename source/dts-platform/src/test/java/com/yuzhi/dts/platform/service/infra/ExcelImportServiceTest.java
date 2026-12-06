package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AirflowProperties;
import com.yuzhi.dts.platform.domain.infra.InfraExternalExchangeFile;
import com.yuzhi.dts.platform.repository.infra.InfraExternalExchangeFileRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.infra.dto.ExcelImportParseRequest;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ExcelImportServiceTest {

    @Mock
    private InfraExternalExchangeFileRepository repository;

    @Mock
    private AuditService auditService;

    @Mock
    private CatalogClassificationService classificationService;

    private ExcelImportService excelImportService;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        AirflowProperties airflowProperties = new AirflowProperties();
        airflowProperties.setDagsDir(tempDir.toString());
        excelImportService =
            new ExcelImportService(airflowProperties, repository, auditService, new ObjectMapper(), classificationService);
    }

    @Test
    void parseShouldWriteEvaluatedFormulaValuesIntoCsv() throws Exception {
        UUID fileId = UUID.randomUUID();
        Path source = tempDir.resolve("exchange/excel/formula/source.xlsx");
        Files.createDirectories(source.getParent());
        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(source)) {
            var sheet = workbook.createSheet("sheet1");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("col_a");
            header.createCell(1).setCellValue("col_b");
            header.createCell(2).setCellValue("calc_value");

            var row = sheet.createRow(1);
            row.createCell(0).setCellValue(7);
            row.createCell(1).setCellValue(5);
            row.createCell(2).setCellFormula("A2+B2");

            workbook.write(out);
        }

        InfraExternalExchangeFile file = buildFile(fileId, source, "formula.xlsx");
        when(repository.findById(fileId)).thenReturn(Optional.of(file));

        var response = excelImportService.parse(
            parseRequest(fileId, Map.of()),
            "tester",
            "信息科",
            true
        );

        assertThat(response.rowCount()).isEqualTo(1);
        assertThat(Files.readAllLines(Path.of(response.csvPath()))).containsExactly("col_a,col_b,calc_value", "7,5,12");
    }

    @Test
    void parseShouldTreatFormulaErrorsAsEmptyCellValues() throws Exception {
        UUID fileId = UUID.randomUUID();
        Path source = tempDir.resolve("exchange/excel/formula-error/source.xlsx");
        Files.createDirectories(source.getParent());
        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(source)) {
            var sheet = workbook.createSheet("sheet1");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("col_a");
            header.createCell(1).setCellValue("formula_value");

            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("demo");
            var formula = row.createCell(1);
            formula.setCellFormula("1/0");
            formula.setCellErrorValue(FormulaError.DIV0.getCode());

            workbook.write(out);
        }

        InfraExternalExchangeFile file = buildFile(fileId, source, "formula-error.xlsx");
        when(repository.findById(fileId)).thenReturn(Optional.of(file));

        var response = excelImportService.parse(
            parseRequest(fileId, Map.of()),
            "tester",
            "信息科",
            true
        );

        assertThat(response.rowCount()).isEqualTo(1);
        assertThat(response.errorCount()).isZero();
        assertThat(Files.readAllLines(Path.of(response.csvPath()))).containsExactly("col_a,formula_value", "demo,");
    }

    @Test
    void parseShouldNormalizeLooseDateStringsIntoConfiguredFormat() throws Exception {
        UUID fileId = UUID.randomUUID();
        Path source = tempDir.resolve("exchange/excel/date-string/source.xlsx");
        Files.createDirectories(source.getParent());
        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(source)) {
            var sheet = workbook.createSheet("sheet1");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("project_no");
            header.createCell(1).setCellValue("plan_date");
            header.createCell(2).setCellValue("issue_date");

            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("P-001");
            row.createCell(1, CellType.STRING).setCellValue("2026/1/2");
            row.createCell(2, CellType.STRING).setCellValue("2026-1-3 4:5:6");

            workbook.write(out);
        }

        InfraExternalExchangeFile file = buildFile(fileId, source, "date-string.xlsx");
        when(repository.findById(fileId)).thenReturn(Optional.of(file));

        var response = excelImportService.parse(
            parseRequest(fileId, Map.of()),
            "tester",
            "信息科",
            true
        );

        assertThat(Files.readAllLines(Path.of(response.csvPath())))
            .containsExactly(
                "project_no,plan_date,issue_date",
                "P-001,2026-01-02 00:00:00,2026-01-03 04:05:06"
            );
    }

    @Test
    void parseShouldKeepNonDateStringsUnchanged() throws Exception {
        UUID fileId = UUID.randomUUID();
        Path source = tempDir.resolve("exchange/excel/non-date-string/source.xlsx");
        Files.createDirectories(source.getParent());
        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(source)) {
            var sheet = workbook.createSheet("sheet1");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("project_no");
            header.createCell(1).setCellValue("remark");

            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("P-002");
            row.createCell(1, CellType.STRING).setCellValue("2026年计划待确认");

            workbook.write(out);
        }

        InfraExternalExchangeFile file = buildFile(fileId, source, "non-date-string.xlsx");
        when(repository.findById(fileId)).thenReturn(Optional.of(file));

        var response = excelImportService.parse(
            parseRequest(fileId, Map.of()),
            "tester",
            "信息科",
            true
        );

        assertThat(Files.readAllLines(Path.of(response.csvPath())))
            .containsExactly("project_no,remark", "P-002,2026年计划待确认");
    }

    @Test
    void parseShouldNormalizeNegativeStringVariantsIntoStandardMinusNumber() throws Exception {
        UUID fileId = UUID.randomUUID();
        Path source = tempDir.resolve("exchange/excel/negative-string/source.xlsx");
        Files.createDirectories(source.getParent());
        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(source)) {
            var sheet = workbook.createSheet("sheet1");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("metric");

            sheet.createRow(1).createCell(0, CellType.STRING).setCellValue("{900}");
            sheet.createRow(2).createCell(0, CellType.STRING).setCellValue("(1,234.50)");
            sheet.createRow(3).createCell(0, CellType.STRING).setCellValue("－900");
            sheet.createRow(4).createCell(0, CellType.STRING).setCellValue("−1200");
            sheet.createRow(5).createCell(0, CellType.STRING).setCellValue("（88）");

            workbook.write(out);
        }

        InfraExternalExchangeFile file = buildFile(fileId, source, "negative-string.xlsx");
        when(repository.findById(fileId)).thenReturn(Optional.of(file));

        var response = excelImportService.parse(
            parseRequest(fileId, Map.of()),
            "tester",
            "信息科",
            true
        );

        assertThat(Files.readAllLines(Path.of(response.csvPath())))
            .containsExactly(
                "metric",
                "-900",
                "-1234.50",
                "-900",
                "-1200",
                "-88"
            );
    }

    @Test
    void fileClassificationIsTheFloorForEveryExcelField() throws Exception {
        UUID fileId = UUID.randomUUID();
        Path source = writeSimpleWorkbook("classification-floor");
        InfraExternalExchangeFile file = buildFile(fileId, source, "classification-floor.xlsx");
        file.setClassification("SECRET");
        when(repository.findById(fileId)).thenReturn(Optional.of(file));

        var response = excelImportService.parse(
            parseRequest(fileId, Map.of("col_a", "CONFIDENTIAL")),
            "tester",
            "信息科",
            true
        );

        assertThat(response.columns())
            .extracting(column -> column.name() + ":" + column.classification())
            .containsExactly("col_a:CONFIDENTIAL", "col_b:SECRET");
    }

    @Test
    void fieldClassificationCannotBeLowerThanFileClassification() throws Exception {
        UUID fileId = UUID.randomUUID();
        Path source = writeSimpleWorkbook("classification-downgrade");
        InfraExternalExchangeFile file = buildFile(fileId, source, "classification-downgrade.xlsx");
        file.setClassification("SECRET");
        when(repository.findById(fileId)).thenReturn(Optional.of(file));

        assertThatThrownBy(() ->
            excelImportService.parse(
                parseRequest(fileId, Map.of("col_a", "INTERNAL")),
                "tester",
                "信息科",
                true
            )
        )
            .hasMessageContaining("不能低于文件密级 SECRET");
    }

    @Test
    void fileClassificationIsAlsoTheFloorForEveryCsvField() throws Exception {
        UUID fileId = UUID.randomUUID();
        Path source = tempDir.resolve("exchange/excel/csv-classification/source.csv");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "col_a,col_b\nalpha,beta\n");
        InfraExternalExchangeFile file = buildFile(fileId, source, "classification.csv");
        file.setClassification("SECRET");
        when(repository.findById(fileId)).thenReturn(Optional.of(file));

        var response = excelImportService.parse(
            parseRequest(fileId, Map.of()),
            "tester",
            "信息科",
            true
        );

        assertThat(response.columns())
            .extracting(column -> column.name() + ":" + column.classification())
            .containsExactly("col_a:SECRET", "col_b:SECRET");
    }

    @Test
    void prepareAndParseShouldSupportLegacyXlsWorkbooksWithAndWithoutFormulas() throws Exception {
        byte[] xlsBytes;
        try (HSSFWorkbook workbook = new HSSFWorkbook(); var out = new java.io.ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("sheet1");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("col_a");
            header.createCell(1).setCellValue("col_b");
            header.createCell(2).setCellValue("calc_value");

            var row = sheet.createRow(1);
            row.createCell(0).setCellValue(3);
            row.createCell(1).setCellValue(4);
            row.createCell(2).setCellFormula("A2+B2");
            workbook.write(out);
            xlsBytes = out.toByteArray();
        }

        UUID fileId = UUID.randomUUID();
        when(repository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            InfraExternalExchangeFile entity = inv.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(fileId);
            }
            return entity;
        });
        com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot seal =
            new com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot();
        seal.setId(UUID.randomUUID());
        seal.setEffectiveLevel("INTERNAL");
        seal.setRecordVersion(1L);
        seal.setEvidenceChecksum("chk");
        seal.setSealedAt(Instant.now());
        when(classificationService.seal(org.mockito.ArgumentMatchers.any())).thenReturn(seal);

        var multipart = new org.springframework.mock.web.MockMultipartFile(
            "file",
            "legacy-report.xls",
            "application/vnd.ms-excel",
            xlsBytes
        );
        var prepared = excelImportService.prepare(multipart, "tester", "信息科", "INTERNAL");
        assertThat(prepared.fileId()).isEqualTo(fileId);
        assertThat(prepared.sheets()).extracting(s -> s.name()).containsExactly("sheet1");

        Path storedPath = tempDir.resolve("exchange/excel/" + prepared.batchCode() + "/source.xls");
        assertThat(Files.exists(storedPath)).isTrue();

        InfraExternalExchangeFile storedEntity = buildFile(fileId, storedPath, "legacy-report.xls");
        when(repository.findById(fileId)).thenReturn(Optional.of(storedEntity));

        var parsed = excelImportService.parse(parseRequest(fileId, Map.of()), "tester", "信息科", true);
        assertThat(parsed.rowCount()).isEqualTo(1);
        assertThat(parsed.errorCount()).isZero();
        assertThat(Files.readAllLines(Path.of(parsed.csvPath()))).containsExactly("col_a,col_b,calc_value", "3,4,7");

        var unsupported = new org.springframework.mock.web.MockMultipartFile(
            "file",
            "notes.txt",
            "text/plain",
            "hello".getBytes(java.nio.charset.StandardCharsets.UTF_8)
        );
        assertThatThrownBy(() -> excelImportService.prepare(unsupported, "tester", "信息科", "INTERNAL"))
            .hasMessageContaining("仅支持 xlsx / xls / csv 文件");
    }

    private ExcelImportParseRequest parseRequest(UUID fileId, Map<String, String> fieldClassifications) {
        return new ExcelImportParseRequest(
            fileId,
            "sheet1",
            null,
            1,
            2,
            ",",
            20,
            true,
            true,
            "yyyy-MM-dd HH:mm:ss",
            fieldClassifications,
            false
        );
    }

    private Path writeSimpleWorkbook(String directory) throws Exception {
        Path source = tempDir.resolve("exchange/excel/" + directory + "/source.xlsx");
        Files.createDirectories(source.getParent());
        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(source)) {
            var sheet = workbook.createSheet("sheet1");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("col_a");
            header.createCell(1).setCellValue("col_b");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("a");
            row.createCell(1).setCellValue("b");
            workbook.write(out);
        }
        return source;
    }

    private InfraExternalExchangeFile buildFile(UUID fileId, Path source, String fileName) {
        InfraExternalExchangeFile file = new InfraExternalExchangeFile();
        file.setId(fileId);
        file.setFileName(fileName);
        file.setFilePath(source.toString());
        file.setOwnerDept("信息科");
        file.setBatchCode("BATCH-001");
        file.setStatus("RECEIVED");
        file.setEnabled(Boolean.TRUE);
        file.setClassification("INTERNAL");
        file.setReceivedAt(Instant.now());
        file.setProps(new ObjectMapper().valueToTree(Map.of("format", "xlsx")).toString());
        return file;
    }
}
