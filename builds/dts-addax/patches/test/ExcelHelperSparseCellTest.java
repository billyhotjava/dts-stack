package com.yuzhi.dts.addax.patch;

import com.wgzhao.addax.core.element.Record;
import com.wgzhao.addax.core.exception.AddaxException;
import com.wgzhao.addax.core.plugin.RecordSender;
import com.wgzhao.addax.core.spi.ErrorCode;
import com.wgzhao.addax.core.transport.record.DefaultRecord;
import com.wgzhao.addax.core.util.Configuration;
import com.wgzhao.addax.plugin.reader.excelreader.ExcelHelper;
import com.wgzhao.addax.plugin.reader.excelreader.ExcelReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

public final class ExcelHelperSparseCellTest {

    private ExcelHelperSparseCellTest() {}

    public static void main(String[] args) throws Exception {
        readsSparseRowsAtHeaderWidth();
        preservesMiddleGapsWithoutHeader();
        doesNotSilentlyDropColumnsBeyondHeader();
        skipsStyleOnlyRowsAndTrailingStyledCells();
        readsWorksheetSelectedByNameOrIndex();
        rejectsMissingWorksheetInsteadOfReadingAnother();
        readerTaskPassesWorksheetSelectionToHelper();
        emitsNullForBlankDateAndNumberCells();
        preservesOriginalRowPositionsAfterGapsAndSkipping();
        readerTaskPassesSourceRowNumberOption();
        closesInputAfterWriterFailure();
        closesInputAfterMissingWorksheet();
        closesInputAfterInvalidWorkbook();
        System.out.println("ExcelHelperSparseCellTest: all tests passed");
    }

    private static void readsSparseRowsAtHeaderWidth() throws Exception {
        Path workbookPath = Files.createTempFile("addax-excelreader-sparse-", ".xlsx");
        try {
            try (Workbook workbook = new XSSFWorkbook()) {
                Sheet sheet = workbook.createSheet("data");
                Row header = sheet.createRow(0);
                header.createCell(0).setCellValue("col_a");
                header.createCell(1).setCellValue("col_b");
                header.createCell(2).setCellValue("col_c");
                header.createCell(3).setCellValue("col_d");
                Row data = sheet.createRow(1);
                data.createCell(0).setCellValue("value_a");
                data.createCell(2).setCellValue("value_c");
                try (var output = Files.newOutputStream(workbookPath)) {
                    workbook.write(output);
                }
            }

            Record record = readFirstDataRecord(workbookPath);
            assertEquals(4, record.getColumnNumber(), "fixed-width sparse row");
            assertEquals("value_a", record.getColumn(0).asString(), "column A");
            assertEquals(null, record.getColumn(1).getRawData(), "missing column B");
            assertEquals("value_c", record.getColumn(2).asString(), "column C");
            assertEquals(null, record.getColumn(3).getRawData(), "missing trailing column D");
        } finally {
            Files.deleteIfExists(workbookPath);
        }
    }

    private static void doesNotSilentlyDropColumnsBeyondHeader() throws Exception {
        Path workbookPath = Files.createTempFile("addax-excelreader-wide-row-", ".xlsx");
        try {
            try (Workbook workbook = new XSSFWorkbook()) {
                Sheet sheet = workbook.createSheet("data");
                Row header = sheet.createRow(0);
                header.createCell(0).setCellValue("col_a");
                header.createCell(1).setCellValue("col_b");
                header.createCell(2).setCellValue("col_c");
                Row data = sheet.createRow(1);
                data.createCell(0).setCellValue("value_a");
                data.createCell(4).setCellValue("unexpected_value_e");
                try (var output = Files.newOutputStream(workbookPath)) {
                    workbook.write(output);
                }
            }

            try {
                readFirstDataRecord(workbookPath);
                throw new AssertionError("expected a wider-than-header row to fail");
            } catch (AddaxException exception) {
                assertEquals(ErrorCode.ILLEGAL_VALUE, exception.getErrorCode(), "error code");
                assertContains(
                        exception.getMessage(),
                        "5 columns, exceeding the 3-column header schema",
                        "schema mismatch message");
            }
        } finally {
            Files.deleteIfExists(workbookPath);
        }
    }

    private static void preservesMiddleGapsWithoutHeader() throws Exception {
        Path workbookPath = Files.createTempFile("addax-excelreader-headerless-", ".xlsx");
        try {
            try (Workbook workbook = new XSSFWorkbook()) {
                Sheet sheet = workbook.createSheet("data");
                Row data = sheet.createRow(0);
                data.createCell(0).setCellValue("value_a");
                data.createCell(2).setCellValue("value_c");
                Row widerData = sheet.createRow(1);
                widerData.createCell(0).setCellValue("next_a");
                widerData.createCell(4).setCellValue("next_e");
                try (var output = Files.newOutputStream(workbookPath)) {
                    workbook.write(output);
                }
            }

            ExcelHelper helper = new ExcelHelper(false, 0);
            helper.open(workbookPath.toString());
            try {
                Record firstRecord = requireRecord(helper);
                assertEquals(3, firstRecord.getColumnNumber(), "headerless sparse row");
                assertEquals("value_a", firstRecord.getColumn(0).asString(), "headerless column A");
                assertEquals(null, firstRecord.getColumn(1).getRawData(), "headerless missing column B");
                assertEquals("value_c", firstRecord.getColumn(2).asString(), "headerless column C");

                Record secondRecord = requireRecord(helper);
                assertEquals(5, secondRecord.getColumnNumber(), "wider headerless row");
                assertEquals("next_a", secondRecord.getColumn(0).asString(), "wider column A");
                assertEquals(null, secondRecord.getColumn(3).getRawData(), "wider missing column D");
                assertEquals("next_e", secondRecord.getColumn(4).asString(), "wider column E");
            } finally {
                helper.close();
            }
        } finally {
            Files.deleteIfExists(workbookPath);
        }
    }

    /** S10DC-167 fixture: style-only first sheet, data on later sheets with style-only gaps/tail. */
    private static Path multiSheetWorkbook() throws Exception {
        Path workbookPath = Files.createTempFile("addax-excelreader-multisheet-", ".xlsx");
        try (Workbook workbook = new XSSFWorkbook()) {
            CellStyle styled = workbook.createCellStyle();
            styled.setFillForegroundColor(IndexedColors.LIGHT_YELLOW.getIndex());
            styled.setFillPattern(FillPatternType.SOLID_FOREGROUND);

            Sheet basic = workbook.createSheet("项目基本信息");
            Row basicHeader = basic.createRow(0);
            basicHeader.createCell(0).setCellValue("项目编号");
            basicHeader.createCell(1).setCellValue("项目名称");
            for (int r = 1; r <= 19; r++) {
                Row row = basic.createRow(r);
                row.createCell(0).setCellStyle(styled);
                row.createCell(1).setCellStyle(styled);
            }

            Sheet imported = workbook.createSheet("项目节点计划-导入");
            Row header = imported.createRow(0);
            header.createCell(0).setCellValue("节点名称");
            header.createCell(1).setCellValue("完成比例");
            Row first = imported.createRow(1);
            first.createCell(0).setCellValue("设计");
            first.createCell(1).setCellValue(50);
            for (int c = 2; c < 6; c++) {
                first.createCell(c).setCellStyle(styled);
            }
            Row gap = imported.createRow(2);
            gap.createCell(0).setCellStyle(styled);
            gap.createCell(1).setCellValue("   ");
            Row second = imported.createRow(3);
            second.createCell(0).setCellValue("施工");
            for (int r = 4; r < 10; r++) {
                Row tail = imported.createRow(r);
                for (int c = 0; c < 6; c++) {
                    tail.createCell(c).setCellStyle(styled);
                }
            }
            try (var output = Files.newOutputStream(workbookPath)) {
                workbook.write(output);
            }
        }
        return workbookPath;
    }

    private static List<Record> readAll(Path workbookPath, String sheetName, Integer sheetIndex) {
        ExcelHelper helper = new ExcelHelper(true, 0, sheetName, sheetIndex);
        helper.open(workbookPath.toString());
        try {
            List<Record> records = new ArrayList<>();
            Record record = helper.readLine(new DefaultRecord());
            while (record != null) {
                records.add(record);
                record = helper.readLine(new DefaultRecord());
            }
            return records;
        } finally {
            helper.close();
        }
    }

    private static void skipsStyleOnlyRowsAndTrailingStyledCells() throws Exception {
        Path workbookPath = multiSheetWorkbook();
        try {
            assertEquals(0, readAll(workbookPath, null, null).size(), "style-only first sheet rows");
            List<Record> records = readAll(workbookPath, "项目节点计划-导入", null);
            assertEquals(2, records.size(), "data rows without style-only gap/tail");
            assertEquals(2, records.get(0).getColumnNumber(), "header width despite styled cells");
            assertEquals("设计", records.get(0).getColumn(0).asString(), "first row");
            assertEquals("施工", records.get(1).getColumn(0).asString(), "second row");
            assertEquals(null, records.get(1).getColumn(1).getRawData(), "second row missing cell");
        } finally {
            Files.deleteIfExists(workbookPath);
        }
    }

    private static void readsWorksheetSelectedByNameOrIndex() throws Exception {
        Path workbookPath = multiSheetWorkbook();
        try {
            assertEquals("设计", readAll(workbookPath, null, 1).get(0).getColumn(0).asString(), "by index");
            assertEquals(
                    "设计",
                    readAll(workbookPath, "项目节点计划-导入", 0).get(0).getColumn(0).asString(),
                    "name wins over index");
        } finally {
            Files.deleteIfExists(workbookPath);
        }
    }

    private static void rejectsMissingWorksheetInsteadOfReadingAnother() throws Exception {
        Path workbookPath = multiSheetWorkbook();
        try {
            for (Object[] selector : new Object[][] {{"不存在", null}, {null, 5}}) {
                try {
                    readAll(workbookPath, (String) selector[0], (Integer) selector[1]);
                    throw new AssertionError("expected missing worksheet to fail");
                } catch (AddaxException exception) {
                    assertEquals(ErrorCode.ILLEGAL_VALUE, exception.getErrorCode(), "missing worksheet error code");
                }
            }
        } finally {
            Files.deleteIfExists(workbookPath);
        }
    }

    private static void readerTaskPassesWorksheetSelectionToHelper() throws Exception {
        Path workbookPath = multiSheetWorkbook();
        try {
            ExcelReader.Task task = new ExcelReader.Task();
            task.setPluginJobConf(Configuration.from(Map.of(
                    "sourceFiles", List.of(workbookPath.toString()),
                    "header", true,
                    "sheetName", "项目节点计划-导入",
                    "sheetIndex", 1)));
            task.init();
            List<Record> sent = new ArrayList<>();
            task.startRead(new RecordSender() {
                @Override
                public Record createRecord() {
                    return new DefaultRecord();
                }

                @Override
                public void sendToWriter(Record record) {
                    sent.add(record);
                }

                @Override
                public void flush() {}

                @Override
                public void terminate() {}

                @Override
                public void shutdown() {}
            });
            assertEquals(2, sent.size(), "reader task records from selected worksheet");
            assertEquals("施工", sent.get(1).getColumn(0).asString(), "reader task second record");
        } finally {
            Files.deleteIfExists(workbookPath);
        }
    }

    /** S10DC-168: empty date/number cells must reach the writer as NULL, never as "". */
    private static void emitsNullForBlankDateAndNumberCells() throws Exception {
        Path workbookPath = Files.createTempFile("addax-excelreader-blank-", ".xlsx");
        try {
            try (Workbook workbook = new XSSFWorkbook()) {
                Sheet sheet = workbook.createSheet("data");
                Row header = sheet.createRow(0);
                header.createCell(0).setCellValue("seq_no");
                header.createCell(1).setCellValue("device_name");
                header.createCell(2).setCellValue("plan_finish_date");
                header.createCell(3).setCellValue("actual_finish_date");
                header.createCell(4).setCellValue("amount");
                Row data = sheet.createRow(1);
                data.createCell(0).setCellValue(4);
                data.createCell(1).setCellValue("   ");
                data.createCell(2).setCellValue("2026-10-08");
                data.createCell(3).setBlank();
                // column E (amount) is physically missing
                try (var output = Files.newOutputStream(workbookPath)) {
                    workbook.write(output);
                }
            }

            Record record = readFirstDataRecord(workbookPath);
            assertEquals(5, record.getColumnNumber(), "fixed-width blank row");
            assertEquals(4L, record.getColumn(0).asLong(), "numeric seq_no");
            assertEquals(null, record.getColumn(1).getRawData(), "whitespace-only text cell");
            assertEquals("2026-10-08", record.getColumn(2).asString(), "text date cell");
            assertEquals(null, record.getColumn(3).getRawData(), "style-only blank date cell");
            assertEquals(null, record.getColumn(3).asDate(), "blank date cell converts to NULL date");
            assertEquals(null, record.getColumn(4).getRawData(), "missing amount cell");
            assertEquals(null, record.getColumn(4).asBigDecimal(), "missing amount converts to NULL number");
        } finally {
            Files.deleteIfExists(workbookPath);
        }
    }

    private static void preservesOriginalRowPositionsAfterGapsAndSkipping() throws Exception {
        Path workbookPath = Files.createTempFile("addax-excelreader-source-rows-", ".xlsx");
        try {
            try (Workbook workbook = new XSSFWorkbook()) {
                Sheet sheet = workbook.createSheet("data");
                sheet.createRow(0).createCell(0).setCellValue("name");
                sheet.createRow(2).createCell(0).setCellValue("same value");
                sheet.createRow(4).createCell(0).setCellValue("  ");
                sheet.createRow(7).createCell(0).setCellValue("same value");
                try (var output = Files.newOutputStream(workbookPath)) { workbook.write(output); }
            }
            ExcelHelper helper = new ExcelHelper(true, 0, "data", null, true);
            helper.open(workbookPath.toString());
            try {
                Record first = requireRecord(helper);
                Record second = requireRecord(helper);
                assertEquals(2, first.getColumnNumber(), "business column and source position");
                assertEquals("same value", first.getColumn(0).asString(), "first duplicate value");
                assertEquals("same value", second.getColumn(0).asString(), "second duplicate value");
                assertEquals(3L, first.getColumn(1).asLong(), "first original row");
                assertEquals(8L, second.getColumn(1).asLong(), "row after missing and whitespace-only rows");
                assertEquals(null, helper.readLine(new DefaultRecord()), "end of source");
            } finally { helper.close(); }

            ExcelHelper skipped = new ExcelHelper(true, 1, "data", null, true);
            skipped.open(workbookPath.toString());
            try {
                assertEquals(8L, requireRecord(skipped).getColumn(1).asLong(), "skipped rows do not renumber the source");
            } finally { skipped.close(); }
        } finally { Files.deleteIfExists(workbookPath); }
    }

    private static void readerTaskPassesSourceRowNumberOption() throws Exception {
        Path workbookPath = multiSheetWorkbook();
        try {
            ExcelReader.Task task = new ExcelReader.Task();
            task.setPluginJobConf(Configuration.from(Map.of(
                    "sourceFiles", List.of(workbookPath.toString()), "header", true,
                    "sheetName", "项目节点计划-导入", "includeSourceRowNumber", true)));
            task.init();
            List<Record> sent = new ArrayList<>();
            task.startRead(new RecordSender() {
                @Override public Record createRecord() { return new DefaultRecord(); }
                @Override public void sendToWriter(Record record) { sent.add(record); }
                @Override public void flush() {}
                @Override public void terminate() {}
                @Override public void shutdown() {}
            });
            assertEquals(2, sent.size(), "selected sheet row count");
            assertEquals(3, sent.get(0).getColumnNumber(), "original fields plus position");
            assertEquals(2L, sent.get(0).getColumn(2).asLong(), "first sheet row");
            assertEquals(4L, sent.get(1).getColumn(2).asLong(), "second sheet row after gap");
        } finally { Files.deleteIfExists(workbookPath); }
    }

    private static void closesInputAfterWriterFailure() throws Exception {
        Path workbookPath = multiSheetWorkbook();
        try {
            ExcelReader.Task task = new ExcelReader.Task();
            task.setPluginJobConf(Configuration.from(Map.of(
                    "sourceFiles", List.of(workbookPath.toString()), "header", true,
                    "sheetName", "项目节点计划-导入")));
            task.init();
            RuntimeException failure = new IllegalStateException("writer rejected record");
            try {
                task.startRead(new RecordSender() {
                    @Override public Record createRecord() { return new DefaultRecord(); }
                    @Override public void sendToWriter(Record record) { throw failure; }
                    @Override public void flush() {}
                    @Override public void terminate() {}
                    @Override public void shutdown() {}
                });
                throw new AssertionError("writer failure must propagate");
            } catch (RuntimeException actual) {
                assertEquals(failure, actual, "original writer failure");
            }
            assertNoOpenDescriptor(workbookPath);
        } finally { Files.deleteIfExists(workbookPath); }
    }

    private static void closesInputAfterMissingWorksheet() throws Exception {
        Path workbookPath = multiSheetWorkbook();
        try {
            assertReadFailsAndClosesInput(workbookPath, "missing-sheet");
        } finally { Files.deleteIfExists(workbookPath); }
    }

    private static void closesInputAfterInvalidWorkbook() throws Exception {
        Path workbookPath = Files.createTempFile("addax-excelreader-invalid-", ".xlsx");
        try {
            Files.writeString(workbookPath, "not an Excel workbook");
            assertReadFailsAndClosesInput(workbookPath, "data");
        } finally { Files.deleteIfExists(workbookPath); }
    }

    private static void assertReadFailsAndClosesInput(Path workbookPath, String sheet) throws Exception {
        ExcelReader.Task task = new ExcelReader.Task();
        task.setPluginJobConf(Configuration.from(Map.of(
                "sourceFiles", List.of(workbookPath.toString()), "header", true, "sheetName", sheet)));
        task.init();
        try {
            task.startRead(new RecordSender() {
                @Override public Record createRecord() { return new DefaultRecord(); }
                @Override public void sendToWriter(Record record) { throw new AssertionError("invalid input emitted a record"); }
                @Override public void flush() {}
                @Override public void terminate() {}
                @Override public void shutdown() {}
            });
            throw new AssertionError("invalid input must fail");
        } catch (AddaxException expected) {
            // The reader boundary must preserve Addax's failure rather than mask it during cleanup.
        }
        assertNoOpenDescriptor(workbookPath);
    }

    private static void assertNoOpenDescriptor(Path workbookPath) throws Exception {
        // Both local development and the shipped Addax image run on Linux.
        String realPath = workbookPath.toRealPath().toString();
        try (var descriptors = Files.list(Path.of("/proc/self/fd"))) {
            for (Path descriptor : descriptors.toList()) {
                if (descriptor.toFile().getCanonicalPath().equals(realPath)) {
                    throw new AssertionError("Excel input descriptor remains open after failure: " + realPath);
                }
            }
        }
    }

    private static Record readFirstDataRecord(Path workbookPath) {
        return readFirstRecord(workbookPath, true);
    }

    private static Record readFirstRecord(Path workbookPath, boolean header) {
        ExcelHelper helper = new ExcelHelper(header, 0);
        helper.open(workbookPath.toString());
        try {
            return requireRecord(helper);
        } finally {
            helper.close();
        }
    }

    private static Record requireRecord(ExcelHelper helper) {
        Record record = helper.readLine(new DefaultRecord());
        if (record == null) {
            throw new AssertionError("expected one data record");
        }
        return record;
    }

    private static void assertEquals(Object expected, Object actual, String label) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(label + ": expected [" + expected + "] but got [" + actual + "]");
        }
    }

    private static void assertContains(String actual, String expectedFragment, String label) {
        if (actual == null || !actual.contains(expectedFragment)) {
            throw new AssertionError(
                    label + ": expected [" + actual + "] to contain [" + expectedFragment + "]");
        }
    }
}
