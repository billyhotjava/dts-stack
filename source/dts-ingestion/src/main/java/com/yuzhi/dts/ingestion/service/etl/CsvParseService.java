package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.service.dto.ColumnInfo;
import com.yuzhi.dts.ingestion.service.dto.ParseResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class CsvParseService {

    private static final int MAX_ROWS = FileParsingLimits.MAX_ROWS;
    private static final int TYPE_CONFIDENCE_THRESHOLD = 80;
    private static final Pattern LONG_PATTERN = Pattern.compile("^-?\\d+$");
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^-?\\d+\\.\\d+$");
    private static final Pattern BOOLEAN_PATTERN = Pattern.compile("^(?i:true|false|yes|no|0|1)$");
    private static final Pattern DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern DATETIME_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}(:\\d{2})?.*$");

    public ParseResult parse(InputStream inputStream) throws IOException {
        List<List<String>> records = readRecords(inputStream);
        if (records.isEmpty()) {
            return new ParseResult(0, List.of(), List.of(), List.of(), List.of());
        }
        List<String> headers = records.get(0);
        if (!headers.isEmpty()) {
            headers.set(0, stripBom(headers.get(0)));
        }

        int colCount = headers.size();
        if ((long) (records.size() - 1) * colCount > FileParsingLimits.MAX_CELLS) {
            throw new IllegalArgumentException("CSV 补齐缺失字段后的数据单元格超过接入上限");
        }
        List<List<String>> rows = new ArrayList<>();
        List<Integer> emptyRows = new ArrayList<>();
        for (int i = 1; i < records.size(); i++) {
            if (i > MAX_ROWS) {
                throw new IllegalArgumentException("CSV 行数过多，最大支持 " + MAX_ROWS + " 行");
            }
            List<String> row = normalizeRow(records.get(i), colCount);
            if (row.stream().allMatch(value -> value == null || value.isBlank())) {
                emptyRows.add(i);
            }
            rows.add(row);
        }

        return new ParseResult(rows.size(), inferColumns(headers, rows), List.of(), emptyRows, rows);
    }

    public List<FileUploadService.FileColumn> parseHeaders(InputStream inputStream) throws IOException {
        List<List<String>> records = readRecords(inputStream, 2);
        if (records.isEmpty()) {
            return List.of();
        }
        List<String> headers = records.get(0);
        if (!headers.isEmpty()) {
            headers.set(0, stripBom(headers.get(0)));
        }
        List<String> sample = records.size() > 1 ? records.get(1) : List.of();
        Set<String> used = new LinkedHashSet<>();
        List<FileUploadService.FileColumn> columns = new ArrayList<>();
        for (int i = 0; i < headers.size(); i++) {
            String label = headers.get(i) == null ? "" : headers.get(i).trim();
            String name = SqlFieldNameResolver.resolve(label, i, used);
            String type = i < sample.size() ? inferType(sample.get(i)) : "STRING";
            columns.add(new FileUploadService.FileColumn(name, type.toLowerCase(), label));
        }
        return columns;
    }

    private List<ColumnInfo> inferColumns(List<String> headers, List<List<String>> rows) {
        List<ColumnInfo> columns = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        for (int col = 0; col < headers.size(); col++) {
            int longCount = 0;
            int doubleCount = 0;
            int booleanCount = 0;
            int dateCount = 0;
            int timestampCount = 0;
            int total = 0;
            for (List<String> row : rows) {
                String value = col < row.size() ? row.get(col) : null;
                if (value == null || value.isBlank()) {
                    continue;
                }
                total++;
                switch (inferType(value)) {
                    case "LONG" -> longCount++;
                    case "DOUBLE" -> doubleCount++;
                    case "BOOLEAN" -> booleanCount++;
                    case "DATE" -> dateCount++;
                    case "TIMESTAMP" -> timestampCount++;
                    default -> {
                    }
                }
            }

            String type = "STRING";
            int best = 0;
            if (longCount > best) {
                type = "LONG";
                best = longCount;
            }
            if (doubleCount > best) {
                type = "DOUBLE";
                best = doubleCount;
            }
            if (booleanCount > best) {
                type = "BOOLEAN";
                best = booleanCount;
            }
            if (dateCount > best) {
                type = "DATE";
                best = dateCount;
            }
            if (timestampCount > best) {
                type = "TIMESTAMP";
                best = timestampCount;
            }
            int confidence = total == 0 ? 0 : (int) ((best * 100L) / total);
            if (confidence < TYPE_CONFIDENCE_THRESHOLD) {
                type = "STRING";
            }
            String label = headers.get(col) == null ? "" : headers.get(col).trim();
            columns.add(new ColumnInfo(SqlFieldNameResolver.resolve(label, col, used), type, confidence, label));
        }
        return columns;
    }

    public record SourceRecord(List<String> headers, List<String> values) {}

    /** One-based CSV record position, including the header; quoted newlines stay inside a record. */
    public SourceRecord readSourceRecord(InputStream inputStream, int recordNumber) throws IOException {
        if (recordNumber < 1 || recordNumber > MAX_ROWS + 1) {
            throw new IllegalArgumentException("CSV 记录序号超出接入范围");
        }
        List<List<String>> records = readRecords(inputStream, recordNumber);
        if (records.size() < recordNumber) {
            throw new java.util.NoSuchElementException("FILE_SOURCE_ROW_NOT_FOUND");
        }
        return new SourceRecord(List.copyOf(records.getFirst()), List.copyOf(records.get(recordNumber - 1)));
    }

    private String inferType(String value) {
        if (value == null || value.isBlank()) {
            return "STRING";
        }
        String trimmed = value.trim();
        if (LONG_PATTERN.matcher(trimmed).matches()) return "LONG";
        if (DECIMAL_PATTERN.matcher(trimmed).matches()) return "DOUBLE";
        if (BOOLEAN_PATTERN.matcher(trimmed).matches()) return "BOOLEAN";
        if (DATETIME_PATTERN.matcher(trimmed).matches()) return "TIMESTAMP";
        if (DATE_PATTERN.matcher(trimmed).matches()) return "DATE";
        return "STRING";
    }

    private List<String> normalizeRow(List<String> row, int colCount) {
        List<String> normalized = new ArrayList<>(colCount);
        for (int i = 0; i < colCount; i++) {
            normalized.add(i < row.size() ? row.get(i) : null);
        }
        return normalized;
    }

    private List<List<String>> readRecords(InputStream inputStream) throws IOException {
        return readRecords(inputStream, Integer.MAX_VALUE);
    }

    private List<List<String>> readRecords(InputStream inputStream, int recordLimit) throws IOException {
        List<List<String>> records = new ArrayList<>();
        var decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                FileParsingLimits.bounded(inputStream, FileParsingLimits.CSV_BYTES, "CSV"), decoder))) {
            List<String> record = new ArrayList<>();
            StringBuilder field = new StringBuilder();
            boolean inQuotes = false;
            boolean afterQuote = false;
            boolean fieldStarted = false;
            boolean firstCharacter = true;
            long cells = 0;
            long textChars = 0;
            int ch;
            while ((ch = reader.read()) != -1) {
                if (firstCharacter) {
                    firstCharacter = false;
                    if (ch == '\uFEFF') continue;
                }
                if (field.length() > FileParsingLimits.MAX_CELL_CHARS) {
                    throw new IllegalArgumentException("CSV 单元格内容过长，最大支持 " + FileParsingLimits.MAX_CELL_CHARS + " 字符");
                }
                if (ch == '"') {
                    if (!inQuotes) {
                        if (fieldStarted) throw new IllegalArgumentException("CSV 引号只能出现在字段开头，第 " + (records.size() + 1) + " 条记录");
                        inQuotes = true;
                        fieldStarted = true;
                    } else {
                        reader.mark(1);
                        int next = reader.read();
                        if (next == '"') field.append('"');
                        else {
                            inQuotes = false;
                            afterQuote = true;
                            if (next != -1) reader.reset();
                        }
                    }
                    continue;
                }
                if (afterQuote && ch != ',' && ch != '\n' && ch != '\r') {
                    throw new IllegalArgumentException("CSV 结束引号后存在非分隔字符，第 " + (records.size() + 1) + " 条记录");
                }
                if (ch == ',' && !inQuotes) {
                    addField(record, field);
                    fieldStarted = false;
                    afterQuote = false;
                    continue;
                }
                if ((ch == '\n' || ch == '\r') && !inQuotes) {
                    if (ch == '\r') {
                        reader.mark(1);
                        int next = reader.read();
                        if (next != '\n' && next != -1) reader.reset();
                    }
                    addField(record, field);
                    for (String value : record) textChars += value.length();
                    if (textChars > FileParsingLimits.MAX_TEXT_CHARS) throw new IllegalArgumentException("CSV 文本内容超过接入上限");
                    if (!records.isEmpty()) cells += record.size();
                    if (cells > FileParsingLimits.MAX_CELLS) throw new IllegalArgumentException("CSV 数据单元格过多");
                    records.add(record);
                    if (records.size() > FileParsingLimits.MAX_ROWS + 1) {
                        throw new IllegalArgumentException("CSV 最大支持 " + FileParsingLimits.MAX_ROWS + " 行数据");
                    }
                    if (records.size() >= recordLimit) return records;
                    record = new ArrayList<>();
                    fieldStarted = false;
                    afterQuote = false;
                    continue;
                }
                field.append((char) ch);
                fieldStarted = true;
            }
            if (inQuotes) throw new IllegalArgumentException("CSV 引号未闭合，位置在第 " + (records.size() + 1) + " 条记录");
            if (!record.isEmpty() || fieldStarted) {
                addField(record, field);
                for (String value : record) textChars += value.length();
                if (textChars > FileParsingLimits.MAX_TEXT_CHARS) throw new IllegalArgumentException("CSV 文本内容超过接入上限");
                if (!records.isEmpty()) cells += record.size();
                if (cells > FileParsingLimits.MAX_CELLS || records.size() > FileParsingLimits.MAX_ROWS) {
                    throw new IllegalArgumentException("CSV 行数或数据单元格超过接入上限");
                }
                records.add(record);
            }
        }
        return records;
    }

    private void addField(List<String> record, StringBuilder field) {
        if (field.length() > FileParsingLimits.MAX_CELL_CHARS) throw new IllegalArgumentException("CSV 单元格内容过长");
        record.add(field.toString());
        field.setLength(0);
        if (record.size() > FileParsingLimits.MAX_COLUMNS) {
            throw new IllegalArgumentException("CSV 最大支持 " + FileParsingLimits.MAX_COLUMNS + " 列");
        }
    }

    private String stripBom(String value) {
        if (value != null && value.startsWith("\uFEFF")) {
            return value.substring(1);
        }
        return value;
    }
}
