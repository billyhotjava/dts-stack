package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.InfraSecurityProperties;
import com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.NoSuchElementException;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

class FileSourceRowServiceTest {
    @TempDir Path directory;
    private FileUploadService uploads;
    private FileSourceRowService service;
    private InfraSettingsCryptoService crypto;

    @BeforeEach
    void setup() {
        var security = new InfraSecurityProperties();
        security.setEncryptionKey(Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8)));
        security.setKeyVersion("v1");
        crypto = spy(new InfraSettingsCryptoService(security));
        crypto.init();
        var settings = mock(IngestionSettingsService.class);
        when(settings.getSettings(any())).thenReturn(new IngestionSettingsService.SettingsSnapshot(
            Map.of("jobDir", directory.toString())));
        var csv = new CsvParseService();
        var addaxProps = new AddaxProperties();
        addaxProps.setJobDir(directory.toString());
        uploads = new FileUploadService(addaxProps, settings, csv, crypto);
        service = new FileSourceRowService(uploads, csv);
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void readsOriginalValuesAtTheSelectedSheetPosition(String format) throws Exception {
        var upload = uploadWorkbook(format);
        var row = service.lookup(request(upload, 7, "预算", 1));

        assertThat(row.fileId()).isEqualTo(upload.fileId());
        assertThat(row.fileChecksum()).isEqualTo(upload.fileHash());
        assertThat(row.rowNumber()).isEqualTo(7);
        assertThat(row.rowNumberKind()).isEqualTo("WORKSHEET_ROW");
        assertThat(row.sheetName()).isEqualTo("预算");
        assertThat(row.cells()).hasSize(6);
        assertThat(row.cells().get(0).value()).isEqualTo(" 0007 ");
        assertThat(row.cells().get(1).value()).isEqualTo("12345678901234567890.00100");
        assertThat(row.cells().get(2).value()).isEqualTo("true");
        assertThat(row.cells().get(3).type()).isEqualTo("FORMULA");
        assertThat(row.cells().get(3).formula()).isEqualTo("1+2");
        assertThat(Double.parseDouble(row.cells().get(3).value())).isEqualTo(3d);
        assertThat(row.cells().get(4).type()).isEqualTo("BLANK");
        assertThat(row.cells().get(5).type()).isEqualTo("MISSING");
        assertThat(row.cells().get(0).address()).isEqualTo("A7");
    }

    @Test
    void preservesStoredXlsxNumericLexemeWithoutRoundingToDouble() throws Exception {
        byte[] bytes;
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("data");
            sheet.createRow(0).createCell(0).setCellValue("amount");
            var cell = sheet.createRow(1).createCell(0);
            cell.setCellValue(1d);
            cell.getCTCell().setV("123456789012345.123456789");
            workbook.write(output);
            bytes = output.toByteArray();
        }
        var upload = uploads.handleUpload(new MockMultipartFile("file", "numeric.xlsx", null, bytes));
        assertThat(service.lookup(request(upload, 2, "data", 0)).cells().getFirst().value())
            .isEqualTo("123456789012345.123456789");
    }

    @Test
    void missingOriginalRowDoesNotResolveToTheNextDataRow() throws Exception {
        var upload = uploadWorkbook("xlsx");
        assertThatThrownBy(() -> service.lookup(request(upload, 3, "预算", 1)))
            .isInstanceOf(NoSuchElementException.class).hasMessage("FILE_SOURCE_ROW_NOT_FOUND");
    }

    @Test
    void rejectsAnUnknownOrContradictorySheetRatherThanGuessing() throws Exception {
        var upload = uploadWorkbook("xlsx");
        assertThatThrownBy(() -> service.lookup(request(upload, 7, "missing", 1)))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("未找到指定工作表");
        assertThatThrownBy(() -> service.lookup(request(upload, 7, "预算", 0)))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("工作表名称与序号不一致");
    }

    @Test
    void decryptsOnceAndLeavesOnlyTheOriginalEncryptedFile() throws Exception {
        var upload = uploadWorkbook("xlsx");
        var encryptedPath = Path.of(upload.hostPath());
        byte[] before = Files.readAllBytes(encryptedPath);
        clearInvocations(crypto);

        service.lookup(request(upload, 7, "预算", 1));

        verify(crypto, times(1)).decryptStrict(any(byte[].class), any(byte[].class));
        assertThat(Files.readAllBytes(encryptedPath)).isEqualTo(before);
        try (var paths = Files.list(directory.resolve("uploads"))) {
            assertThat(paths.toList()).containsExactly(encryptedPath);
        }
    }

    @Test
    void rejectsAChangedFileChecksumBeforeReturningAnyOriginalValues() throws Exception {
        var upload = uploadWorkbook("xlsx");
        assertThatThrownBy(() -> service.lookup(new FileSourceRowService.Request(
            upload.fileId(), "f".repeat(64), 7, "预算", 1)))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("FILE_CHECKSUM_MISMATCH");
    }

    @Test
    void rejectsSymlinkedCiphertextOutsideTheUploadDirectory() throws Exception {
        var upload = uploadWorkbook("xlsx");
        var path = Path.of(upload.hostPath());
        var external = directory.resolve("outside.enc");
        Files.move(path, external);
        Files.createSymbolicLink(path, external);
        assertThatThrownBy(() -> service.lookup(request(upload, 7, "预算", 1)))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("MANAGED_FILE_ENCRYPTION_REQUIRED");
    }

    @Test
    void doesNotReportStorageDirectoryFailureAsAMissingFile() throws Exception {
        Files.writeString(directory.resolve("uploads"), "not a directory");
        assertThatThrownBy(() -> service.lookup(new FileSourceRowService.Request("file-id", "0".repeat(64), 2, null, null)))
            .isInstanceOf(IllegalStateException.class).hasMessage("读取上传文件目录失败")
            .hasCauseInstanceOf(java.nio.file.NotDirectoryException.class);
    }

    @Test
    void csvUsesLogicalRecordNumbersAndPreservesQuotedNewlinesAndWhitespace() {
        var upload = uploadCsv("id,amount,note\r\n\"first\nrecord\",1,note\r\n\r\n 0007 ,001.2300,\"a,\"\"b\"\"\"\r\n");
        var row = service.lookup(request(upload, 4, null, null));
        assertThat(row.rowNumberKind()).isEqualTo("CSV_RECORD");
        assertThat(row.cells()).extracting(FileSourceRowService.SourceCell::value)
            .containsExactly(" 0007 ", "001.2300", "a,\"b\"");
        var multiline = service.lookup(request(upload, 2, null, null));
        assertThat(multiline.cells().getFirst().value()).isEqualTo("first\nrecord");
        var blank = service.lookup(request(upload, 3, null, null));
        assertThat(blank.cells().getFirst().value()).isEmpty();
        assertThat(blank.cells().get(1).type()).isEqualTo("MISSING");
    }

    @Test
    void csvLookupDoesNotDropOriginalFieldsBeyondTheHeader() {
        var upload = uploadCsv("id\n01,extra\n");
        var row = service.lookup(request(upload, 2, null, null));
        assertThat(row.cells()).extracting(FileSourceRowService.SourceCell::value).containsExactly("01", "extra");
        assertThat(row.headerCells().get(1).type()).isEqualTo("MISSING");
    }

    @Test
    void csvRejectsMissingRecordsAndSheetSelectors() {
        var upload = uploadCsv("id\n01\n");
        assertThatThrownBy(() -> service.lookup(request(upload, 3, null, null)))
            .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.lookup(request(upload, 2, "data", 0)))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("CSV 文件没有工作表");
    }

    private FileUploadService.FileUploadResult uploadCsv(String content) {
        return uploads.handleUpload(new MockMultipartFile("file", "source.csv", null, content.getBytes(StandardCharsets.UTF_8)));
    }

    private FileUploadService.FileUploadResult uploadWorkbook(String format) throws Exception {
        try (Workbook workbook = "xls".equals(format) ? new HSSFWorkbook() : new XSSFWorkbook();
             var output = new ByteArrayOutputStream()) {
            var other = workbook.createSheet("说明");
            other.createRow(0).createCell(0).setCellValue("other");
            other.createRow(1).createCell(0).setCellValue("not the selected sheet");
            var sheet = workbook.createSheet("预算");
            var header = sheet.createRow(0);
            for (int index = 0; index < 6; index++) header.createCell(index).setCellValue("column_" + index);
            sheet.createRow(1).createCell(0).setCellValue("first data row");
            var row = sheet.createRow(6);
            row.createCell(0).setCellValue(" 0007 ");
            row.createCell(1).setCellValue("12345678901234567890.00100");
            row.createCell(2).setCellValue(true);
            row.createCell(3).setCellFormula("1+2");
            row.createCell(4).setBlank();
            workbook.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(row.getCell(3));
            workbook.write(output);
            return uploads.handleUpload(new MockMultipartFile("file", "source." + format, null, output.toByteArray()));
        }
    }

    private FileSourceRowService.Request request(FileUploadService.FileUploadResult upload, int number, String sheet, Integer index) {
        return new FileSourceRowService.Request(upload.fileId(), upload.fileHash(), number, sheet, index);
    }
}
