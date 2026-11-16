package com.yuzhi.dts.ingestion.service.etl;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Sheet;

/** Shared admission limits for upload, preview and execution preflight. */
final class FileParsingLimits {
    static final long EXCEL_BYTES = 20L * 1024 * 1024;
    static final long CSV_BYTES = 50L * 1024 * 1024;
    static final int MAX_ROWS = 100_000;
    static final int MAX_COLUMNS = 1024;
    static final long MAX_CELLS = 2_000_000;
    static final int MAX_CELL_CHARS = 32_767;
    static final long MAX_TEXT_CHARS = 32_000_000;

    private FileParsingLimits() {}

    static void size(long bytes, String type) {
        long limit = "excel".equals(type) ? EXCEL_BYTES : CSV_BYTES;
        if (bytes <= 0) throw new IllegalArgumentException("上传文件不能为空");
        if (bytes > limit) throw new IllegalArgumentException(
            ("excel".equals(type) ? "Excel" : "CSV") + " 文件过大，最大支持 " + (limit / 1024 / 1024) + "MB");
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
