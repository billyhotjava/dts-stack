package com.yuzhi.dts.analytics.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Service;

/**
 * Lightweight Word (.docx) renderer backed by Apache POI XWPF.
 *
 * <p>Supports rendering Report Factory Markdown documents and ad-hoc analysis result tables
 * with Chinese-compatible fonts and clean table styling.
 */
@Service
public class ReportWordRenderer {

    public static final String DOCX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private static final String DEFAULT_FONT = "Microsoft YaHei";
    private static final String COLOR_TITLE = "111827";
    private static final String COLOR_HEADING = "1F2937";
    private static final String COLOR_BODY = "262626";
    private static final String COLOR_BORDER = "D9D9D9";
    private static final String COLOR_HEADER_BG = "EEF2F7";
    private static final String COLOR_ZEBRA_BG = "F9FAFB";

    private static final Pattern ORDERED_LIST_PATTERN = Pattern.compile("^\\d+\\.\\s+.*$");
    private static final Pattern TABLE_SEPARATOR_PATTERN = Pattern.compile("^\\|?[\\s:\\-]+(\\|[\\s:\\-]+)+\\|?$");
    private static final Pattern HORIZONTAL_RULE_PATTERN = Pattern.compile("^([-*_])\\1{2,}$");
    private static final Pattern UNESCAPED_PIPE_SPLIT = Pattern.compile("(?<!\\\\)\\|");

    /**
     * Render Markdown text (headings, bullets, numbered lists, pipe tables, plain paragraphs)
     * into a styled Word (.docx) document.
     */
    public byte[] renderMarkdown(String title, String markdown) {
        try (XWPFDocument document = new XWPFDocument()) {
            String cleanTitle = trimToNull(title);
            String cleanMarkdown = markdown == null ? "" : markdown;

            if (cleanTitle != null && !startsWithMatchingH1(cleanMarkdown, cleanTitle)) {
                appendHeading(document, cleanTitle, 1);
            }

            if (!cleanMarkdown.isBlank()) {
                String[] lines = cleanMarkdown.split("\\r?\\n");
                List<List<String>> tableBuffer = new ArrayList<>();

                for (String rawLine : lines) {
                    String line = rawLine == null ? "" : rawLine.trim();

                    if (isPipeTableLine(line)) {
                        if (!isTableSeparatorRow(line)) {
                            List<String> cells = parsePipeRow(line);
                            if (!cells.isEmpty()) {
                                tableBuffer.add(cells);
                            }
                        }
                        continue;
                    }

                    flushTableBuffer(document, tableBuffer);

                    if (line.isBlank() || HORIZONTAL_RULE_PATTERN.matcher(line).matches()) {
                        continue;
                    }

                    if (line.startsWith("#### ")) {
                        appendHeading(document, line.substring(5).trim(), 4);
                    } else if (line.startsWith("### ")) {
                        appendHeading(document, line.substring(4).trim(), 3);
                    } else if (line.startsWith("## ")) {
                        appendHeading(document, line.substring(3).trim(), 2);
                    } else if (line.startsWith("# ")) {
                        appendHeading(document, line.substring(2).trim(), 1);
                    } else if (line.startsWith("- ") || line.startsWith("* ")) {
                        appendBullet(document, line.substring(2).trim());
                    } else if (ORDERED_LIST_PATTERN.matcher(line).matches()) {
                        appendOrderedItem(document, line);
                    } else {
                        appendParagraph(document, line);
                    }
                }

                flushTableBuffer(document, tableBuffer);
            }

            if (document.getBodyElements().isEmpty()) {
                document.createParagraph();
            }

            return toBytes(document);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to render Markdown Word document", e);
        }
    }

    /**
     * Render a document title and structured data table into a Word (.docx) document.
     */
    public byte[] renderTable(String title, List<String> columns, List<List<Object>> rows) {
        try (XWPFDocument document = new XWPFDocument()) {
            String cleanTitle = trimToNull(title);
            if (cleanTitle != null) {
                appendHeading(document, cleanTitle, 1);
            }

            List<String> safeColumns = new ArrayList<>();
            if (columns != null) {
                for (String col : columns) {
                    safeColumns.add(sanitizeXmlText(col == null ? "" : col));
                }
            }

            List<List<String>> safeRows = new ArrayList<>();
            if (rows != null) {
                for (List<Object> row : rows) {
                    List<String> formattedRow = new ArrayList<>();
                    if (row != null) {
                        for (Object cellValue : row) {
                            formattedRow.add(formatCellValue(cellValue));
                        }
                    }
                    safeRows.add(formattedRow);
                }
            }

            int colCount = safeColumns.size();
            for (List<String> row : safeRows) {
                if (row.size() > colCount) {
                    colCount = row.size();
                }
            }

            if (colCount == 0) {
                appendParagraph(document, "（暂无数据）");
            } else {
                appendTable(document, safeColumns, safeRows, colCount);
            }

            return toBytes(document);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to render table Word document", e);
        }
    }

    private void flushTableBuffer(XWPFDocument document, List<List<String>> tableBuffer) {
        if (tableBuffer.isEmpty()) {
            return;
        }
        List<String> headers = tableBuffer.get(0);
        List<List<String>> bodyRows = tableBuffer.size() > 1
                ? new ArrayList<>(tableBuffer.subList(1, tableBuffer.size()))
                : List.of();

        int colCount = headers.size();
        for (List<String> row : bodyRows) {
            if (row.size() > colCount) {
                colCount = row.size();
            }
        }
        if (colCount > 0) {
            appendTable(document, headers, bodyRows, colCount);
        }
        tableBuffer.clear();
    }

    private void appendHeading(XWPFDocument document, String text, int level) {
        XWPFParagraph paragraph = document.createParagraph();
        double fontSize;
        String color;
        switch (level) {
            case 1 -> {
                paragraph.setSpacingBefore(240);
                paragraph.setSpacingAfter(120);
                fontSize = 18.0;
                color = COLOR_TITLE;
            }
            case 2 -> {
                paragraph.setSpacingBefore(200);
                paragraph.setSpacingAfter(100);
                fontSize = 14.0;
                color = COLOR_HEADING;
            }
            case 3 -> {
                paragraph.setSpacingBefore(160);
                paragraph.setSpacingAfter(80);
                fontSize = 12.0;
                color = COLOR_HEADING;
            }
            default -> {
                paragraph.setSpacingBefore(120);
                paragraph.setSpacingAfter(60);
                fontSize = 11.0;
                color = COLOR_HEADING;
            }
        }
        XWPFRun run = paragraph.createRun();
        applyFont(run, fontSize, true, color);
        setRunText(run, sanitizeXmlText(stripInlineMarkers(text)));
    }

    private void appendBullet(XWPFDocument document, String text) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setIndentationLeft(360);
        paragraph.setIndentationHanging(180);
        paragraph.setSpacingBefore(40);
        paragraph.setSpacingAfter(60);

        XWPFRun bulletRun = paragraph.createRun();
        applyFont(bulletRun, 10.5, false, COLOR_BODY);
        bulletRun.setText("• ");

        appendInlineFormattedRuns(paragraph, sanitizeXmlText(text), 10.5, COLOR_BODY);
    }

    private void appendOrderedItem(XWPFDocument document, String text) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setIndentationLeft(360);
        paragraph.setIndentationHanging(240);
        paragraph.setSpacingBefore(40);
        paragraph.setSpacingAfter(60);

        appendInlineFormattedRuns(paragraph, sanitizeXmlText(text), 10.5, COLOR_BODY);
    }

    private void appendParagraph(XWPFDocument document, String text) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setSpacingBefore(40);
        paragraph.setSpacingAfter(100);

        appendInlineFormattedRuns(paragraph, sanitizeXmlText(text), 10.5, COLOR_BODY);
    }

    private void appendInlineFormattedRuns(XWPFParagraph paragraph, String text, double fontSize, String color) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int cursor = 0;
        int len = text.length();
        while (cursor < len) {
            int boldStart = text.indexOf("**", cursor);
            if (boldStart < 0) {
                addStyledRun(paragraph, text.substring(cursor), fontSize, false, color);
                break;
            }
            int boldEnd = text.indexOf("**", boldStart + 2);
            if (boldEnd < 0) {
                addStyledRun(paragraph, text.substring(cursor), fontSize, false, color);
                break;
            }
            if (boldStart > cursor) {
                addStyledRun(paragraph, text.substring(cursor, boldStart), fontSize, false, color);
            }
            String boldText = text.substring(boldStart + 2, boldEnd);
            if (!boldText.isEmpty()) {
                addStyledRun(paragraph, boldText, fontSize, true, color);
            }
            cursor = boldEnd + 2;
        }
    }

    private void addStyledRun(XWPFParagraph paragraph, String text, double fontSize, boolean bold, String color) {
        XWPFRun run = paragraph.createRun();
        applyFont(run, fontSize, bold, color);
        setRunText(run, text);
    }

    private void appendTable(
            XWPFDocument document,
            List<String> headers,
            List<List<String>> rows,
            int colCount) {
        boolean hasHeader = headers != null && !headers.isEmpty();
        int totalRows = (hasHeader ? 1 : 0) + (rows == null ? 0 : rows.size());
        if (totalRows <= 0 || colCount <= 0) {
            return;
        }

        XWPFTable table = document.createTable(totalRows, colCount);
        table.setWidth("100%");
        table.setTopBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, COLOR_BORDER);
        table.setBottomBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, COLOR_BORDER);
        table.setLeftBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, COLOR_BORDER);
        table.setRightBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, COLOR_BORDER);
        table.setInsideHBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, COLOR_BORDER);
        table.setInsideVBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, COLOR_BORDER);
        table.setCellMargins(80, 120, 80, 120);

        int rowIndex = 0;
        if (hasHeader) {
            XWPFTableRow headerRow = table.getRow(rowIndex++);
            headerRow.setRepeatHeader(true);
            for (int c = 0; c < colCount; c++) {
                String value = c < headers.size() ? headers.get(c) : "";
                populateCell(headerRow.getCell(c), sanitizeXmlText(stripInlineMarkers(value)), true, COLOR_HEADER_BG);
            }
        }

        if (rows != null) {
            for (int r = 0; r < rows.size(); r++) {
                List<String> dataRow = rows.get(r);
                XWPFTableRow tableRow = table.getRow(rowIndex++);
                String bg = (r % 2 == 1) ? COLOR_ZEBRA_BG : null;
                for (int c = 0; c < colCount; c++) {
                    String value = (dataRow != null && c < dataRow.size()) ? dataRow.get(c) : "";
                    populateCell(tableRow.getCell(c), sanitizeXmlText(value), false, bg);
                }
            }
        }

        // Small spacing paragraph after table for readability
        XWPFParagraph spacer = document.createParagraph();
        spacer.setSpacingBefore(0);
        spacer.setSpacingAfter(80);
    }

    private void populateCell(XWPFTableCell cell, String text, boolean header, String backgroundColor) {
        if (cell == null) {
            return;
        }
        cell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
        if (backgroundColor != null) {
            cell.setColor(backgroundColor);
        }
        XWPFParagraph paragraph = cell.getParagraphArray(0);
        if (paragraph == null) {
            paragraph = cell.addParagraph();
        }
        paragraph.setSpacingBefore(40);
        paragraph.setSpacingAfter(40);

        XWPFRun run = paragraph.createRun();
        applyFont(run, header ? 10.0 : 9.5, header, header ? COLOR_HEADING : COLOR_BODY);
        setRunText(run, text == null ? "" : text);
    }

    private void applyFont(XWPFRun run, double fontSize, boolean bold, String color) {
        run.setFontFamily(DEFAULT_FONT);
        run.setFontFamily(DEFAULT_FONT, XWPFRun.FontCharRange.ascii);
        run.setFontFamily(DEFAULT_FONT, XWPFRun.FontCharRange.hAnsi);
        run.setFontFamily(DEFAULT_FONT, XWPFRun.FontCharRange.eastAsia);
        run.setFontFamily(DEFAULT_FONT, XWPFRun.FontCharRange.cs);
        run.setFontSize(fontSize);
        run.setBold(bold);
        if (color != null) {
            run.setColor(color);
        }
    }

    private void setRunText(XWPFRun run, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String[] segments = text.split("\\r?\\n", -1);
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                run.addBreak();
            }
            run.setText(segments[i]);
        }
    }

    private boolean startsWithMatchingH1(String markdown, String title) {
        if (markdown == null || markdown.isBlank() || title == null) {
            return false;
        }
        for (String rawLine : markdown.split("\\r?\\n")) {
            String line = rawLine == null ? "" : rawLine.trim();
            if (line.isBlank()) {
                continue;
            }
            if (line.startsWith("# ")) {
                String headingText = stripInlineMarkers(line.substring(2).trim());
                return headingText.equals(title.trim());
            }
            return false;
        }
        return false;
    }

    private boolean isPipeTableLine(String trimmedLine) {
        if (trimmedLine == null || trimmedLine.length() < 3) {
            return false;
        }
        return trimmedLine.startsWith("|") && trimmedLine.indexOf('|', 1) > 0;
    }

    private boolean isTableSeparatorRow(String trimmedLine) {
        return trimmedLine != null && TABLE_SEPARATOR_PATTERN.matcher(trimmedLine).matches();
    }

    private List<String> parsePipeRow(String trimmedLine) {
        String inner = trimmedLine;
        if (inner.startsWith("|")) {
            inner = inner.substring(1);
        }
        if (inner.endsWith("|") && !inner.endsWith("\\|")) {
            inner = inner.substring(0, inner.length() - 1);
        }
        String[] parts = UNESCAPED_PIPE_SPLIT.split(inner, -1);
        List<String> cells = new ArrayList<>(parts.length);
        for (String part : parts) {
            cells.add(part.replace("\\|", "|").trim());
        }
        return cells;
    }

    private String stripInlineMarkers(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("**", "").replace("`", "");
    }

    private String formatCellValue(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof BigDecimal decimal) {
            return sanitizeXmlText(decimal.toPlainString());
        }
        return sanitizeXmlText(value.toString());
    }

    private String sanitizeXmlText(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder sb = null;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            boolean valid = ch == 0x9 || ch == 0xA || ch == 0xD || (ch >= 0x20 && ch <= 0xD7FF)
                    || (ch >= 0xE000 && ch <= 0xFFFD);
            if (!valid) {
                if (sb == null) {
                    sb = new StringBuilder(value.length());
                    sb.append(value, 0, i);
                }
            } else if (sb != null) {
                sb.append(ch);
            }
        }
        return sb == null ? value : sb.toString();
    }

    private byte[] toBytes(XWPFDocument document) throws IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.write(out);
            return out.toByteArray();
        }
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
