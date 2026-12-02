package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.yuzhi.dts.ingestion.service.dto.ColumnInfo;
import com.yuzhi.dts.ingestion.service.dto.ParseResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Parser for JSON (array / single object) and line-delimited JSON (.jsonl / .ndjson) files.
 * Top-level keys become columns; nested objects and arrays serialize cleanly as JSON strings.
 */
@Service
public class JsonParseService {

    private static final int MAX_ROWS = FileParsingLimits.MAX_ROWS;
    private static final int MAX_MALFORMED_SAMPLES = 50;
    private static final int TYPE_CONFIDENCE_THRESHOLD = 80;
    private static final Pattern LONG_PATTERN = Pattern.compile("^-?\\d+$");
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^-?\\d+\\.\\d+$");
    private static final Pattern BOOLEAN_PATTERN = Pattern.compile("^(?i:true|false)$");
    private static final Pattern DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern DATETIME_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}(:\\d{2})?.*$");

    private final ObjectMapper objectMapper;
    private final ObjectReader strictReader;

    public JsonParseService() {
        this(new ObjectMapper());
    }

    @Autowired
    public JsonParseService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        this.strictReader = this.objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    public record MalformedLine(int lineNumber, String reason) {}

    public record JsonParseOutput(
        ParseResult parseResult,
        int malformedCount,
        List<MalformedLine> malformedLines,
        String errorSummary
    ) {
        public List<Integer> malformedLineNumbers() {
            return malformedLines == null
                ? List.of()
                : malformedLines.stream().map(MalformedLine::lineNumber).toList();
        }
    }

    public ParseResult parse(InputStream inputStream) throws IOException {
        return parseDetailed(inputStream).parseResult();
    }

    public JsonParseOutput parseDetailed(InputStream inputStream) throws IOException {
        String content = readUtf8Content(inputStream);
        if (content.isBlank()) {
            return new JsonParseOutput(
                new ParseResult(0, List.of(), List.of(), List.of(), List.of()),
                0,
                List.of(),
                null
            );
        }

        String trimmed = content.trim();
        List<Map<String, String>> records = new ArrayList<>();
        LinkedHashSet<String> keySet = new LinkedHashSet<>();
        List<MalformedLine> malformedLines = new ArrayList<>();
        int malformedCount = 0;

        JsonNode singleDocument = tryParseStrictDocument(trimmed);
        if (singleDocument != null) {
            if (singleDocument.isArray()) {
                int index = 0;
                for (JsonNode element : singleDocument) {
                    index++;
                    if (records.size() >= MAX_ROWS) {
                        throw new IllegalArgumentException("JSON 行数过多，最大支持 " + MAX_ROWS + " 行");
                    }
                    if (element == null || element.isNull()) {
                        malformedCount++;
                        if (malformedLines.size() < MAX_MALFORMED_SAMPLES) {
                            malformedLines.add(new MalformedLine(index, "数组元素为空"));
                        }
                        continue;
                    }
                    collectRecord(element, records, keySet);
                }
            } else {
                collectRecord(singleDocument, records, keySet);
            }
        } else {
            // Line-delimited JSON (.jsonl / .ndjson) or partially malformed JSON stream
            String[] lines = content.split("\\r?\\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (line == null || line.isBlank()) {
                    continue;
                }
                int lineNumber = i + 1;
                if (records.size() >= MAX_ROWS) {
                    throw new IllegalArgumentException("JSON 行数过多，最大支持 " + MAX_ROWS + " 行");
                }
                try {
                    JsonNode node = strictReader.readTree(line);
                    if (node == null || node.isNull()) {
                        malformedCount++;
                        if (malformedLines.size() < MAX_MALFORMED_SAMPLES) {
                            malformedLines.add(new MalformedLine(lineNumber, "JSON 记录为空"));
                        }
                        continue;
                    }
                    collectRecord(node, records, keySet);
                } catch (JsonProcessingException ex) {
                    malformedCount++;
                    if (malformedLines.size() < MAX_MALFORMED_SAMPLES) {
                        malformedLines.add(new MalformedLine(lineNumber, conciseJsonError(ex)));
                    }
                }
            }
        }

        List<String> headers = new ArrayList<>(keySet);
        if (headers.size() > FileParsingLimits.MAX_COLUMNS) {
            throw new IllegalArgumentException("JSON 字段列数过多，最大支持 " + FileParsingLimits.MAX_COLUMNS + " 列");
        }
        if ((long) records.size() * headers.size() > FileParsingLimits.MAX_CELLS) {
            throw new IllegalArgumentException("JSON 数据单元格超过接入上限");
        }

        List<List<String>> rows = new ArrayList<>(records.size());
        List<Integer> emptyRows = new ArrayList<>();
        long textChars = 0;
        for (int rowIndex = 0; rowIndex < records.size(); rowIndex++) {
            Map<String, String> record = records.get(rowIndex);
            List<String> row = new ArrayList<>(headers.size());
            boolean allBlank = true;
            for (String header : headers) {
                String value = record.get(header);
                if (value != null) {
                    if (value.length() > FileParsingLimits.MAX_CELL_CHARS) {
                        throw new IllegalArgumentException(
                            "JSON 单元格内容过长，最大支持 " + FileParsingLimits.MAX_CELL_CHARS + " 字符"
                        );
                    }
                    textChars += value.length();
                    if (textChars > FileParsingLimits.MAX_TEXT_CHARS) {
                        throw new IllegalArgumentException("JSON 文本内容超过接入上限");
                    }
                    if (!value.isBlank()) {
                        allBlank = false;
                    }
                }
                row.add(value);
            }
            if (allBlank) {
                emptyRows.add(rowIndex + 1);
            }
            rows.add(row);
        }

        List<ColumnInfo> columns = inferColumns(headers, rows);
        ParseResult parseResult = new ParseResult(rows.size(), columns, List.of(), emptyRows, rows);
        String errorSummary = buildErrorSummary(malformedCount, malformedLines);
        return new JsonParseOutput(parseResult, malformedCount, List.copyOf(malformedLines), errorSummary);
    }

    public List<FileUploadService.FileColumn> parseHeaders(InputStream inputStream) throws IOException {
        JsonParseOutput output = parseDetailed(inputStream);
        List<FileUploadService.FileColumn> columns = new ArrayList<>();
        for (ColumnInfo info : output.parseResult().columns()) {
            String label = info.label() != null && !info.label().isBlank() ? info.label() : info.name();
            columns.add(new FileUploadService.FileColumn(
                info.name(),
                info.inferredType() == null ? "string" : info.inferredType().toLowerCase(java.util.Locale.ROOT),
                label
            ));
        }
        return columns;
    }

    private JsonNode tryParseStrictDocument(String trimmed) {
        try {
            return strictReader.readTree(trimmed);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private void collectRecord(JsonNode node, List<Map<String, String>> records, LinkedHashSet<String> keySet)
        throws IOException {
        Map<String, String> rowMap = new LinkedHashMap<>();
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey() == null ? "" : entry.getKey().trim();
                if (key.isEmpty()) {
                    continue;
                }
                keySet.add(key);
                if (keySet.size() > FileParsingLimits.MAX_COLUMNS) {
                    throw new IllegalArgumentException("JSON 字段列数过多，最大支持 " + FileParsingLimits.MAX_COLUMNS + " 列");
                }
                rowMap.put(key, serializeCellValue(entry.getValue()));
            }
        } else {
            keySet.add("value");
            rowMap.put("value", serializeCellValue(node));
        }
        records.add(rowMap);
    }

    private String serializeCellValue(JsonNode value) throws JsonProcessingException {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        if (value.isTextual()) {
            return value.asText();
        }
        if (value.isNumber()) {
            return value.asText();
        }
        if (value.isBoolean()) {
            return String.valueOf(value.asBoolean());
        }
        // Nested objects and arrays serialize cleanly as compact JSON strings
        return objectMapper.writeValueAsString(value);
    }

    private String readUtf8Content(InputStream inputStream) throws IOException {
        var decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            FileParsingLimits.bounded(inputStream, FileParsingLimits.CSV_BYTES, "JSON"),
            decoder
        ))) {
            char[] buf = new char[8192];
            int read;
            boolean first = true;
            while ((read = reader.read(buf)) != -1) {
                int offset = 0;
                if (first && read > 0 && buf[0] == '\uFEFF') {
                    offset = 1;
                }
                first = false;
                if (read > offset) {
                    sb.append(buf, offset, read - offset);
                    if (sb.length() > FileParsingLimits.MAX_TEXT_CHARS) {
                        throw new IllegalArgumentException("JSON 文本内容超过接入上限");
                    }
                }
            }
        } catch (java.nio.charset.CharacterCodingException ex) {
            throw new IllegalArgumentException("JSON 文件编码无效，请使用 UTF-8 编码", ex);
        }
        return sb.toString();
    }

    private List<ColumnInfo> inferColumns(List<String> headers, List<List<String>> rows) {
        List<ColumnInfo> columns = new ArrayList<>(headers.size());
        Set<String> used = new LinkedHashSet<>();
        for (int col = 0; col < headers.size(); col++) {
            int longCount = 0;
            int doubleCount = 0;
            int booleanCount = 0;
            int dateCount = 0;
            int timestampCount = 0;
            int jsonbCount = 0;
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
                    case "JSONB" -> jsonbCount++;
                    default -> {
                    }
                }
            }
            String type = "STRING";
            int best = 0;
            if (jsonbCount > 0 && jsonbCount == total) {
                type = "JSONB";
                best = jsonbCount;
            } else {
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

    private String inferType(String value) {
        if (value == null || value.isBlank()) {
            return "STRING";
        }
        String trimmed = value.trim();
        if ((trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
            return isValidJsonContainer(trimmed) ? "JSONB" : "STRING";
        }
        if (LONG_PATTERN.matcher(trimmed).matches()) return "LONG";
        if (DECIMAL_PATTERN.matcher(trimmed).matches()) return "DOUBLE";
        if (BOOLEAN_PATTERN.matcher(trimmed).matches()) return "BOOLEAN";
        if (DATETIME_PATTERN.matcher(trimmed).matches()) return "TIMESTAMP";
        if (DATE_PATTERN.matcher(trimmed).matches()) return "DATE";
        return "STRING";
    }

    private boolean isValidJsonContainer(String trimmed) {
        try {
            JsonNode parsed = strictReader.readTree(trimmed);
            return parsed != null && (parsed.isObject() || parsed.isArray());
        } catch (JsonProcessingException ex) {
            return false;
        }
    }

    private String conciseJsonError(JsonProcessingException ex) {
        String original = ex.getOriginalMessage();
        if (original == null || original.isBlank()) {
            return "JSON 语法错误";
        }
        return original.length() > 120 ? original.substring(0, 120) : original;
    }

    private String buildErrorSummary(int malformedCount, List<MalformedLine> malformedLines) {
        if (malformedCount <= 0) {
            return null;
        }
        String sampleLines = malformedLines.stream()
            .limit(10)
            .map(m -> String.valueOf(m.lineNumber()))
            .collect(Collectors.joining(", "));
        return malformedCount + " 行 JSON 解析失败（示例行号: " + sampleLines + "）";
    }
}
