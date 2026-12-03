package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

/**
 * Excel (.xlsx) renderer for Report Factory runs.
 *
 * <p>The "报告" sheet lists the report line by line under its section heading, with Markdown pipe
 * tables expanded into cells; the "摘要" sheet carries the run summary (title, source, counts).
 */
@Service
public class ReportExcelRenderer {

    public static final String XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private static final int MAX_CELL_LENGTH = 32_767;
    private static final Pattern TABLE_SEPARATOR_PATTERN = Pattern.compile("^\\|?[\\s:\\-]+(\\|[\\s:\\-]+)+\\|?$");
    private static final Pattern UNESCAPED_PIPE_SPLIT = Pattern.compile("(?<!\\\\)\\|");
    private static final Pattern LIST_MARKER = Pattern.compile("^([-*+]|\\d+\\.)\\s+");

    public byte[] renderReport(String title, String markdown, JsonNode summary) {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            CellStyle bold = workbook.createCellStyle();
            Font boldFont = workbook.createFont();
            boldFont.setBold(true);
            bold.setFont(boldFont);

            Sheet report = workbook.createSheet("报告");
            int rowIndex = 0;
            writeRow(report, rowIndex++, bold, title);
            rowIndex++;
            writeRow(report, rowIndex++, bold, "章节", "内容");

            String section = "";
            boolean tableHeader = true;
            for (String rawLine : (markdown == null ? "" : markdown).split("\\r?\\n")) {
                String line = rawLine.trim();
                if (line.isEmpty()) {
                    tableHeader = true;
                    continue;
                }
                if (line.startsWith("#")) {
                    String heading = stripInline(line.replaceFirst("^#+\\s*", ""));
                    if (line.startsWith("# ") && heading.equals(title)) {
                        continue;
                    }
                    section = heading;
                    tableHeader = true;
                    continue;
                }
                if (line.startsWith("|") && line.indexOf('|', 1) > 0) {
                    if (TABLE_SEPARATOR_PATTERN.matcher(line).matches()) {
                        continue;
                    }
                    List<String> cells = new ArrayList<>();
                    cells.add(section);
                    cells.addAll(parsePipeRow(line));
                    writeRow(report, rowIndex++, tableHeader ? bold : null, cells.toArray(String[]::new));
                    tableHeader = false;
                    continue;
                }
                writeRow(report, rowIndex++, null, section, stripInline(LIST_MARKER.matcher(line).replaceFirst("")));
            }
            report.setColumnWidth(0, 20 * 256);
            report.setColumnWidth(1, 80 * 256);

            Sheet summarySheet = workbook.createSheet("摘要");
            writeRow(summarySheet, 0, bold, "项目", "值");
            int summaryRow = 1;
            if (summary != null && summary.isObject()) {
                for (Iterator<Map.Entry<String, JsonNode>> it = summary.fields(); it.hasNext(); ) {
                    Map.Entry<String, JsonNode> field = it.next();
                    JsonNode value = field.getValue();
                    writeRow(summarySheet, summaryRow++, null, field.getKey(), value.isValueNode() ? value.asText() : value.toString());
                }
            }
            summarySheet.setColumnWidth(0, 24 * 256);
            summarySheet.setColumnWidth(1, 60 * 256);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("failed to render report xlsx", e);
        }
    }

    private void writeRow(Sheet sheet, int rowIndex, CellStyle style, String... values) {
        Row row = sheet.createRow(rowIndex);
        for (int i = 0; i < values.length; i++) {
            String value = values[i] == null ? "" : values[i];
            var cell = row.createCell(i);
            cell.setCellValue(value.length() > MAX_CELL_LENGTH ? value.substring(0, MAX_CELL_LENGTH) : value);
            if (style != null) {
                cell.setCellStyle(style);
            }
        }
    }

    private List<String> parsePipeRow(String line) {
        String inner = line.substring(1);
        if (inner.endsWith("|") && !inner.endsWith("\\|")) {
            inner = inner.substring(0, inner.length() - 1);
        }
        List<String> cells = new ArrayList<>();
        for (String part : UNESCAPED_PIPE_SPLIT.split(inner, -1)) {
            cells.add(stripInline(part.replace("\\|", "|").trim()));
        }
        return cells;
    }

    private String stripInline(String text) {
        return text.replace("**", "").replace("`", "");
    }
}
