package com.yuzhi.dts.addax.patch;

import com.wgzhao.addax.core.element.Column;
import com.wgzhao.addax.core.element.ColumnCast;
import com.wgzhao.addax.core.element.DateColumn;
import com.wgzhao.addax.core.element.LongColumn;
import com.wgzhao.addax.core.element.Record;
import com.wgzhao.addax.core.element.StringColumn;
import com.wgzhao.addax.core.util.Configuration;
import com.wgzhao.addax.plugin.reader.excelreader.ExcelHelper;
import com.wgzhao.addax.plugin.writer.postgresqlwriter.PostgresqlWriter;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TimeZone;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * S10DC-174: dates from CSV/XLSX files must land in PostgreSQL as the literal calendar date,
 * whatever the time zone of the Addax task container.
 */
public final class PostgresqlWriterTemporalLiteralTest {

    private static final List<String> ZONES = List.of(
            "UTC", "Asia/Shanghai", "America/New_York", "Pacific/Kiritimati", "Pacific/Pago_Pago");

    private PostgresqlWriterTemporalLiteralTest() {}

    public static void main(String[] args) throws Exception {
        TimeZone original = TimeZone.getDefault();
        try {
            // Same column-cast settings as the image's conf/core.json.
            ColumnCast.bind(Configuration.from(
                    "{\"common\":{\"column\":{\"datetimeFormat\":\"yyyy-MM-dd HH:mm:ss\",\"timeFormat\":\"HH:mm:ss\","
                            + "\"dateFormat\":\"yyyy-MM-dd\",\"extraFormats\":[\"yyyyMMdd\"],\"timeZone\":\"PRC\","
                            + "\"encoding\":\"utf-8\"}}}"));
            stockBindingShiftsTextDatesOnUtcContainers();
            for (String zone : ZONES) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                bindsTextDateAsLiteral(zone);
                bindsTextTimestampAsLiteral(zone);
                bindsBlankTextAsNull(zone);
                leavesOtherTypesToStockBinding(zone);
                excelDateCellsKeepCalendarDate(zone);
            }
        } finally {
            TimeZone.setDefault(original);
        }
        System.out.println("PostgresqlWriterTemporalLiteralTest: all tests passed");
    }

    /** Evidence of the root cause: parse in core.json PRC, render in the JVM default zone. */
    private static void stockBindingShiftsTextDatesOnUtcContainers() throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        java.util.Date parsed = new StringColumn("2026-07-28").asDate();
        assertEquals("2026-07-27", new java.sql.Date(parsed.getTime()).toString(), "stock java.sql.Date on UTC JVM");
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        assertEquals("2026-07-28", new java.sql.Date(parsed.getTime()).toString(), "stock java.sql.Date on Shanghai JVM");
    }

    private static void bindsTextDateAsLiteral(String zone) throws Exception {
        for (String literal : List.of("2026-07-28", "2026-01-01", "2026-12-31", "20261231")) {
            Recorder recorder = new Recorder();
            boolean bound = PostgresqlWriter.bindTemporalLiteral(
                    recorder.statement(), 3, Types.DATE, "date", new StringColumn(" " + literal + " "));
            assertEquals(true, bound, zone + " date handled");
            assertEquals(List.of("setObject", 3, literal, Types.OTHER), recorder.single(), zone + " date literal " + literal);
        }
    }

    private static void bindsTextTimestampAsLiteral(String zone) throws Exception {
        Recorder recorder = new Recorder();
        boolean bound = PostgresqlWriter.bindTemporalLiteral(
                recorder.statement(), 1, Types.TIMESTAMP, "timestamp", new StringColumn("2026-07-28 10:30:00"));
        assertEquals(true, bound, zone + " timestamp handled");
        assertEquals(List.of("setObject", 1, "2026-07-28 10:30:00", Types.OTHER), recorder.single(), zone + " timestamp literal");
    }

    private static void bindsBlankTextAsNull(String zone) throws Exception {
        Recorder recorder = new Recorder();
        boolean bound = PostgresqlWriter.bindTemporalLiteral(
                recorder.statement(), 2, Types.DATE, "date", new StringColumn("   "));
        assertEquals(true, bound, zone + " blank handled");
        assertEquals(List.of("setNull", 2, Types.DATE), recorder.single(), zone + " blank date");
    }

    private static void leavesOtherTypesToStockBinding(String zone) throws Exception {
        Recorder recorder = new Recorder();
        // timestamptz keeps the stock binding: offset-less text is read in the JVM zone (pinned to Asia/Shanghai).
        assertEquals(false, PostgresqlWriter.bindTemporalLiteral(
                recorder.statement(), 1, Types.TIMESTAMP, "timestamptz", new StringColumn("2026-07-28 10:30:00")), zone + " timestamptz");
        assertEquals(false, PostgresqlWriter.bindTemporalLiteral(
                recorder.statement(), 1, Types.DATE, "date", new DateColumn(new java.util.Date())), zone + " date column");
        assertEquals(false, PostgresqlWriter.bindTemporalLiteral(
                recorder.statement(), 1, Types.DATE, "date", new LongColumn(46231L)), zone + " long column");
        assertEquals(false, PostgresqlWriter.bindTemporalLiteral(
                recorder.statement(), 1, Types.VARCHAR, "varchar", new StringColumn("2026-07-28")), zone + " varchar");
        assertEquals(false, PostgresqlWriter.bindTemporalLiteral(
                recorder.statement(), 1, Types.DATE, "date", new StringColumn()), zone + " null text");
        assertEquals(0, recorder.calls.size(), zone + " no bind calls");
    }

    /**
     * XLSX: date-formatted cells (stored as Excel serials) become DateColumns created in the JVM
     * zone, which the stock binding renders in the same zone; text cells take the literal path.
     */
    private static void excelDateCellsKeepCalendarDate(String zone) throws Exception {
        Path workbookPath = Files.createTempFile("addax-excel-dates-", ".xlsx");
        try {
            try (Workbook workbook = new XSSFWorkbook()) {
                Sheet sheet = workbook.createSheet("data");
                Row header = sheet.createRow(0);
                header.createCell(0).setCellValue("serial_date");
                header.createCell(1).setCellValue("text_date");
                header.createCell(2).setCellValue("serial_datetime");
                CellStyle dateStyle = workbook.createCellStyle();
                dateStyle.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));
                CellStyle datetimeStyle = workbook.createCellStyle();
                datetimeStyle.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
                Row data = sheet.createRow(1);
                data.createCell(0).setCellValue(46231d); // Excel serial of 2026-07-28
                data.getCell(0).setCellStyle(dateStyle);
                data.createCell(1).setCellValue("2026-07-28");
                data.createCell(2).setCellValue(46231.4375d); // 2026-07-28 10:30:00
                data.getCell(2).setCellStyle(datetimeStyle);
                try (var output = Files.newOutputStream(workbookPath)) {
                    workbook.write(output);
                }
            }

            ExcelHelper helper = new ExcelHelper(true, 0);
            helper.open(workbookPath.toString());
            Record record;
            try {
                record = readRecord(helper);
            } finally {
                helper.close();
            }
            Column serialDate = record.getColumn(0);
            assertEquals(Column.Type.DATE, serialDate.getType(), zone + " serial date type");
            assertEquals(false, PostgresqlWriter.bindTemporalLiteral(
                    new Recorder().statement(), 1, Types.DATE, "date", serialDate), zone + " serial date uses stock binding");
            // CommonRdbmsWriter binds new java.sql.Date(asDate().getTime()); pgjdbc renders it in the JVM zone.
            assertEquals(LocalDate.of(2026, 7, 28).toString(),
                    new java.sql.Date(serialDate.asDate().getTime()).toString(), zone + " serial date calendar day");
            assertEquals("2026-07-28 00:00:00.0", serialDate.asTimestamp().toString(), zone + " serial date midnight");

            Recorder recorder = new Recorder();
            assertEquals(true, PostgresqlWriter.bindTemporalLiteral(
                    recorder.statement(), 2, Types.DATE, "date", record.getColumn(1)), zone + " text cell handled");
            assertEquals(List.of("setObject", 2, "2026-07-28", Types.OTHER), recorder.single(), zone + " text cell literal");

            assertEquals("2026-07-28 10:30:00.0", record.getColumn(2).asTimestamp().toString(), zone + " datetime cell wall clock");
        } finally {
            Files.deleteIfExists(workbookPath);
        }
    }

    private static Record readRecord(ExcelHelper helper) {
        Record record = new com.wgzhao.addax.core.transport.record.DefaultRecord();
        Record result = helper.readLine(record);
        if (result == null) {
            throw new AssertionError("expected a data row");
        }
        return result;
    }

    private static final class Recorder {
        private final List<List<Object>> calls = new ArrayList<>();

        PreparedStatement statement() {
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[] {PreparedStatement.class},
                    (proxy, method, args) -> {
                        List<Object> call = new ArrayList<>();
                        call.add(method.getName());
                        if (args != null) {
                            call.addAll(Arrays.asList(args));
                        }
                        calls.add(call);
                        return null;
                    });
        }

        List<Object> single() {
            if (calls.size() != 1) {
                throw new AssertionError("expected one bind call but got " + calls);
            }
            return calls.get(0);
        }
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
