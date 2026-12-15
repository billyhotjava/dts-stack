package com.yuzhi.dts.ingestion.service.etl;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.util.concurrent.Semaphore;
import java.util.zip.ZipInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

/** Shared admission limits for upload, preview and execution preflight. */
final class FileParsingLimits {
    static final long EXCEL_BYTES = 20L * 1024 * 1024;
    static final long CSV_BYTES = 50L * 1024 * 1024;
    static final int MAX_ROWS = 100_000;
    static final int MAX_COLUMNS = 1024;
    static final long MAX_CELLS = 2_000_000;
    static final int MAX_CELL_CHARS = 32_767;
    static final long MAX_TEXT_CHARS = 32_000_000;
    static final long MAX_EXPANDED_EXCEL_BYTES = 128L * 1024 * 1024;
    static final int MAX_EXCEL_ZIP_ENTRIES = 4096;
    private static final Semaphore FILE_OPERATIONS = new Semaphore(1);
    private static final ThreadLocal<Integer> OPERATION_DEPTH = new ThreadLocal<>();
    private static final java.util.Set<String> VALUE_TAGS = java.util.Set.of("t", "v", "f");

    private FileParsingLimits() {}

    /** Nested upload/inspection/parser calls share the same memory slot. Never block a request thread. */
    static Operation operation() {
        Integer depth = OPERATION_DEPTH.get();
        if (depth == null) {
            if (!FILE_OPERATIONS.tryAcquire()) throw new IllegalStateException("FILE_PROCESSING_BUSY：文件处理资源忙，请稍后重试");
            OPERATION_DEPTH.set(1);
        } else OPERATION_DEPTH.set(depth + 1);
        return new Operation();
    }

    static final class Operation implements AutoCloseable {
        @Override public void close() {
            int depth = OPERATION_DEPTH.get() - 1;
            if (depth == 0) { OPERATION_DEPTH.remove(); FILE_OPERATIONS.release(); }
            else OPERATION_DEPTH.set(depth);
        }
    }

    static Workbook workbook(InputStream input) throws IOException {
        try (var bounded = bounded(input, EXCEL_BYTES, "Excel")) { return workbook(bounded.readAllBytes()); }
    }

    static Workbook workbook(byte[] plain) throws IOException {
        size(plain.length, "excel");
        if (plain.length >= 4 && plain[0] == 'P' && plain[1] == 'K') {
            WorkbookBudget budget = new WorkbookBudget();
            int entries = 0;
            try (var zip = new ZipInputStream(new ByteArrayInputStream(plain))) {
                byte[] buffer = new byte[8192];
                java.util.zip.ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (++entries > MAX_EXCEL_ZIP_ENTRIES) throw new IllegalArgumentException("Excel 内部文件数量超过接入上限");
                    InputStream content = new FilterInputStream(zip) {
                        private void consumed(int count) {
                            if (count > 0 && (budget.expanded += count) > MAX_EXPANDED_EXCEL_BYTES)
                                throw new IllegalArgumentException("Excel 解压后内容过大，最大支持128MB，请拆分文件");
                        }
                        @Override public int read() throws IOException { int value = in.read(); if (value >= 0) consumed(1); return value; }
                        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                            int count = in.read(bytes, offset, length); consumed(count); return count;
                        }
                        @Override public long skip(long amount) throws IOException {
                            long skipped = 0; byte[] scratch = new byte[8192];
                            while (skipped < amount) { int count = read(scratch, 0, (int) Math.min(amount - skipped, scratch.length));
                                if (count == -1) break; skipped += count; }
                            return skipped;
                        }
                        @Override public void close() {} // ZipInputStream owns each entry and the archive.
                    };
                    if (entry.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".xml")) {
                        inspectXml(content, budget);
                    } else {
                        while (content.read(buffer) != -1) { /* Account for images and other archive parts too. */ }
                    }
                }
            }
        }
        return WorkbookFactory.create(new ByteArrayInputStream(plain));
    }

    private static void inspectXml(InputStream input, WorkbookBudget budget) throws IOException {
        try {
            var factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setXIncludeAware(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var reader = factory.newSAXParser().getXMLReader();
            reader.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            reader.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            reader.setContentHandler(new DefaultHandler() {
                int rows, column, fieldChars, valueDepth;
                private boolean spreadsheet(String uri) { return "http://schemas.openxmlformats.org/spreadsheetml/2006/main".equals(uri)
                    || "http://purl.oclc.org/ooxml/spreadsheetml/main".equals(uri); }
                @Override public void startElement(String uri, String name, String qualified, Attributes attributes) {
                    if (!spreadsheet(uri)) return;
                    if (++budget.structures > MAX_CELLS * 2 + MAX_ROWS + MAX_COLUMNS)
                        throw new IllegalArgumentException("Excel 工作簿内部结构超过资源预算，请拆分文件");
                    if ("xf".equals(name) && ++budget.styles > org.apache.poi.ss.SpreadsheetVersion.EXCEL2007.getMaxCellStyles())
                        throw new IllegalArgumentException("Excel 样式数量超过解析上限");
                    if ("row".equals(name)) {
                        column = 0;
                        String row = attributes.getValue("r");
                        if (++rows > MAX_ROWS + 1 || row != null && (!row.matches("[0-9]{1,6}") || Integer.parseInt(row) > MAX_ROWS + 1))
                            throw new IllegalArgumentException("Excel 最大支持100000行数据");
                    }
                    if ("c".equals(name)) {
                        if (++budget.cells > MAX_CELLS + MAX_COLUMNS) throw new IllegalArgumentException("Excel 工作簿单元格总量超过接入上限");
                        String reference = attributes.getValue("r");
                        if (reference != null) {
                            int explicit = 0;
                            for (int i = 0; i < reference.length() && Character.isLetter(reference.charAt(i)); i++) {
                                explicit = explicit * 26 + Character.toUpperCase(reference.charAt(i)) - 'A' + 1;
                                if (explicit > MAX_COLUMNS) throw new IllegalArgumentException("Excel 字段列数超过1024");
                            }
                            column = explicit;
                        } else column++;
                        if (column > MAX_COLUMNS) throw new IllegalArgumentException("Excel 字段列数超过1024");
                    }
                    if ("c".equals(name) || "si".equals(name)) fieldChars = 0;
                    if (VALUE_TAGS.contains(name)) valueDepth++;
                }
                @Override public void endElement(String uri, String name, String qualified) {
                    if (spreadsheet(uri) && VALUE_TAGS.contains(name)) valueDepth--;
                }
                @Override public void characters(char[] text, int start, int length) {
                    if (valueDepth > 0 && ((fieldChars += length) > MAX_CELL_CHARS || (budget.text += length) > MAX_TEXT_CHARS))
                        throw new IllegalArgumentException("Excel 单元格或文本总量超过接入上限");
                }
            });
            reader.parse(new InputSource(input));
        } catch (ParserConfigurationException | SAXException failure) {
            throw new IOException("Excel 内部XML结构无效或不支持安全解析", failure);
        }
    }

    private static final class WorkbookBudget { long expanded, structures, text, styles, cells; }

    static void size(long bytes, String type) {
        long limit = "excel".equals(type) ? EXCEL_BYTES : CSV_BYTES;
        if (bytes <= 0) throw new IllegalArgumentException("上传文件不能为空");
        if (bytes > limit) {
            String label = switch (type == null ? "" : type) {
                case "excel" -> "Excel";
                case "res" -> "RES";
                case "json" -> "JSON";
                case "log" -> "日志";
                default -> "CSV";
            };
            throw new IllegalArgumentException(label + " 文件过大，最大支持 " + (limit / 1024 / 1024) + "MB");
        }
    }

    static InputStream bounded(InputStream source, long limit, String type) {
        return new FilterInputStream(source) {
            private long count;
            private void consumed(long bytes) {
                if (bytes > 0 && (count += bytes) > limit) {
                    throw new IllegalArgumentException(type + " 文件过大，最大支持 " + (limit / 1024 / 1024) + "MB");
                }
            }
            @Override public int read() throws IOException {
                int value = in.read();
                if (value >= 0) consumed(1);
                return value;
            }
            @Override public int read(byte[] target, int offset, int length) throws IOException {
                int read = in.read(target, offset, (int) Math.min(length, limit - count + 1));
                consumed(read);
                return read;
            }
            @Override public long skip(long bytes) throws IOException {
                long skipped = in.skip(Math.min(bytes, limit - count + 1));
                consumed(skipped);
                return skipped;
            }
            @Override public int available() throws IOException { return (int) Math.min(in.available(), limit - count); }
            @Override public boolean markSupported() { return false; }
            @Override public void mark(int readLimit) {}
            @Override public void reset() throws IOException { throw new IOException("Bounded file input does not support reset"); }
        };
    }

    static void sheet(Sheet sheet) {
        if (sheet == null) return;
        if (sheet.getLastRowNum() > MAX_ROWS) throw new IllegalArgumentException("Excel 最大支持 " + MAX_ROWS + " 行数据");
        var header = sheet.getRow(0);
        int width = header == null ? 0 : Math.max(0, header.getLastCellNum());
        if (width > MAX_COLUMNS) throw new IllegalArgumentException("Excel 最大支持 " + MAX_COLUMNS + " 列");
        long cells = 0;
        long textChars = 0;
        for (var row : sheet) {
            int columns = Math.max(0, row.getLastCellNum());
            if (columns > MAX_COLUMNS) throw new IllegalArgumentException("Excel 最大支持 " + MAX_COLUMNS + " 列");
            if (row.getRowNum() > 0 && (cells += columns) > MAX_CELLS) {
                throw new IllegalArgumentException("Excel 数据单元格超过 " + MAX_CELLS + " 个");
            }
            for (var cell : row) {
                String text = cell.getCellType() == CellType.STRING
                    || (cell.getCellType() == CellType.FORMULA && cell.getCachedFormulaResultType() == CellType.STRING)
                    ? cell.getStringCellValue() : null;
                if (text != null && (text.length() > MAX_CELL_CHARS || (textChars += text.length()) > MAX_TEXT_CHARS)) {
                    throw new IllegalArgumentException("Excel 文本内容超过接入上限：" + cell.getAddress().formatAsString());
                }
                if (row.getRowNum() > 0 && cell.getColumnIndex() >= width && cell.getCellType() != CellType.BLANK
                    && (cell.getCellType() != CellType.STRING || !cell.getStringCellValue().isBlank())) {
                    throw new IllegalArgumentException("Excel 数据超出表头字段范围：" + cell.getAddress().formatAsString());
                }
            }
        }
    }
}
