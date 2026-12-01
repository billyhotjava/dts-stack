package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.service.dto.ColumnInfo;
import com.yuzhi.dts.ingestion.service.dto.ParseResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Parser for .log / .txt files supporting built-in templates (NGINX, APP_LOG, KEY_VALUE),
 * guarded CUSTOM_REGEX extraction, and RAW_LINE fallback.
 */
@Service
public class LogParseService {

    public static final String TEMPLATE_AUTO = "AUTO";
    public static final String TEMPLATE_NGINX = "NGINX";
    public static final String TEMPLATE_APP_LOG = "APP_LOG";
    public static final String TEMPLATE_KEY_VALUE = "KEY_VALUE";
    public static final String TEMPLATE_CUSTOM_REGEX = "CUSTOM_REGEX";
    public static final String TEMPLATE_RAW_LINE = "RAW_LINE";

    private static final int MAX_ROWS = FileParsingLimits.MAX_ROWS;
    private static final int MAX_CUSTOM_REGEX_LENGTH = 500;
    private static final int MAX_UNMATCHED_SAMPLES = 50;
    private static final int AUTO_DETECT_SAMPLE_LINES = 20;
    private static final int REGEX_STEP_BUDGET_PER_LINE = 50_000;
    private static final int TYPE_CONFIDENCE_THRESHOLD = 80;

    private static final Pattern NGINX_PATTERN = Pattern.compile(
        "^(\\S+)\\s+\\S+\\s+(\\S+)\\s+\\[([^\\]]+)\\]\\s+\"([A-Z]+)\\s+([^\"\\s]+)(?:\\s+([^\"]+))?\"\\s+(\\d{3})\\s+(\\d+|-)(?:\\s+\"([^\"]*)\"\\s+\"([^\"]*)\")?.*$"
    );
    private static final List<String> NGINX_HEADERS = List.of(
        "remote_addr",
        "remote_user",
        "time_local",
        "method",
        "request_path",
        "protocol",
        "status",
        "body_bytes_sent",
        "http_referer",
        "http_user_agent"
    );

    private static final Pattern APP_LOG_PATTERN = Pattern.compile(
        "^(\\d{4}-\\d{2}-\\d{2}[T\\s]\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d{1,6})?(?:Z|[+-]\\d{2}:?\\d{2})?)\\s+\\[?(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL)\\]?\\s+(?:(\\d+)\\s+---\\s+)?(?:\\[([^\\]]+)\\]\\s+)?([A-Za-z0-9_.$#-]+)\\s*[:\\-]\\s*(.*)$"
    );
    private static final List<String> APP_LOG_HEADERS = List.of(
        "timestamp",
        "level",
        "pid",
        "thread",
        "logger",
        "message"
    );

    private static final Pattern KEY_VALUE_PAIR = Pattern.compile(
        "([A-Za-z_][A-Za-z0-9_.-]*)=(?:\"((?:[^\"\\\\]|\\\\.)*)\"|'((?:[^'\\\\]|\\\\.)*)'|([^\\s]+))"
    );

    private static final Pattern NAMED_GROUP_PATTERN = Pattern.compile("\\(\\?<([a-zA-Z][a-zA-Z0-9_]*)>");
    private static final Pattern NESTED_QUANTIFIER_GUARD = Pattern.compile("\\([^)]*[+*][^)]*\\)\\s*[+*?]");
    private static final Pattern BACKREFERENCE_GUARD = Pattern.compile("\\\\[1-9]");

    private static final Pattern LONG_PATTERN = Pattern.compile("^-?\\d+$");
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^-?\\d+\\.\\d+$");
    private static final Pattern BOOLEAN_PATTERN = Pattern.compile("^(?i:true|false)$");
    private static final Pattern DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern DATETIME_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}(:\\d{2})?.*$");

    public record LogParseOutput(
        ParseResult parseResult,
        String resolvedTemplate,
        int unmatchedCount,
        List<Integer> unmatchedLineNumbers,
        String errorSummary
    ) {}

    public ParseResult parse(InputStream inputStream, String template, String customRegex) throws IOException {
        return parseDetailed(inputStream, template, customRegex).parseResult();
    }

    public LogParseOutput parseDetailed(InputStream inputStream, String template, String customRegex) throws IOException {
        List<IndexedLine> lines = readLines(inputStream);
        if (lines.isEmpty()) {
            String fallbackTemplate = normalizeTemplate(template, customRegex);
            if (TEMPLATE_AUTO.equals(fallbackTemplate)) {
                fallbackTemplate = TEMPLATE_RAW_LINE;
            }
            return new LogParseOutput(
                new ParseResult(0, List.of(), List.of(), List.of(), List.of()),
                fallbackTemplate,
                0,
                List.of(),
                null
            );
        }

        String requested = normalizeTemplate(template, customRegex);
        String resolved = TEMPLATE_AUTO.equals(requested) ? autoDetectTemplate(lines) : requested;

        return switch (resolved) {
            case TEMPLATE_NGINX -> parseFixedPattern(lines, TEMPLATE_NGINX, NGINX_PATTERN, NGINX_HEADERS);
            case TEMPLATE_APP_LOG -> parseFixedPattern(lines, TEMPLATE_APP_LOG, APP_LOG_PATTERN, APP_LOG_HEADERS);
            case TEMPLATE_KEY_VALUE -> parseKeyValue(lines);
            case TEMPLATE_CUSTOM_REGEX -> parseCustomRegex(lines, customRegex);
            case TEMPLATE_RAW_LINE -> parseRawLines(lines);
            default -> throw new IllegalArgumentException("日志解析模板不受支持: " + resolved);
        };
    }

    public List<FileUploadService.FileColumn> parseHeaders(
        InputStream inputStream,
        String template,
        String customRegex
    ) throws IOException {
        LogParseOutput output = parseDetailed(inputStream, template, customRegex);
        List<FileUploadService.FileColumn> columns = new ArrayList<>();
        for (ColumnInfo info : output.parseResult().columns()) {
            String label = info.label() != null && !info.label().isBlank() ? info.label() : info.name();
            columns.add(new FileUploadService.FileColumn(
                info.name(),
                info.inferredType() == null ? "string" : info.inferredType().toLowerCase(Locale.ROOT),
                label
            ));
        }
        return columns;
    }

    public List<Map<String, Object>> listTemplates() {
        return List.of(
            Map.of(
                "id", TEMPLATE_AUTO,
                "label", "自动识别",
                "description", "自动探测 NGINX / APP_LOG / KEY_VALUE，未匹配时回退 RAW_LINE"
            ),
            Map.of(
                "id", TEMPLATE_NGINX,
                "label", "Nginx 访问日志",
                "columns", NGINX_HEADERS
            ),
            Map.of(
                "id", TEMPLATE_APP_LOG,
                "label", "应用日志 (Spring/Logback)",
                "columns", APP_LOG_HEADERS
            ),
            Map.of(
                "id", TEMPLATE_KEY_VALUE,
                "label", "键值对日志 (key=value)",
                "description", "按 key=value 自动抽取字段列"
            ),
            Map.of(
                "id", TEMPLATE_CUSTOM_REGEX,
                "label", "自定义正则",
                "description", "使用命名分组 (?<col>...) 或序号分组提取字段"
            ),
            Map.of(
                "id", TEMPLATE_RAW_LINE,
                "label", "原始行模式",
                "columns", List.of("line_no", "raw_line")
            )
        );
    }

    private String normalizeTemplate(String template, String customRegex) {
        if (!StringUtils.hasText(template)) {
            return StringUtils.hasText(customRegex) ? TEMPLATE_CUSTOM_REGEX : TEMPLATE_AUTO;
        }
        String normalized = template.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        return switch (normalized) {
            case "AUTO" -> TEMPLATE_AUTO;
            case "NGINX", "ACCESS", "ACCESS_LOG" -> TEMPLATE_NGINX;
            case "APP_LOG", "APPLOG", "APPLICATION", "LOGBACK", "JAVA" -> TEMPLATE_APP_LOG;
            case "KEY_VALUE", "KV", "KEYVALUE" -> TEMPLATE_KEY_VALUE;
            case "CUSTOM_REGEX", "REGEX", "CUSTOM" -> TEMPLATE_CUSTOM_REGEX;
            case "RAW_LINE", "RAW", "PLAIN" -> TEMPLATE_RAW_LINE;
            default -> throw new IllegalArgumentException(
                "日志模板不支持: " + template + "，可选值: AUTO, NGINX, APP_LOG, KEY_VALUE, CUSTOM_REGEX, RAW_LINE"
            );
        };
    }

    private String autoDetectTemplate(List<IndexedLine> lines) {
        int sampleSize = Math.min(AUTO_DETECT_SAMPLE_LINES, lines.size());
        int threshold = Math.max(1, (sampleSize + 1) / 2);

        int nginxMatches = 0;
        int appLogMatches = 0;
        int kvMatches = 0;
        for (int i = 0; i < sampleSize; i++) {
            String text = lines.get(i).text();
            if (NGINX_PATTERN.matcher(text).matches()) {
                nginxMatches++;
            }
            if (APP_LOG_PATTERN.matcher(text).matches()) {
                appLogMatches++;
            }
            if (extractKeyValuePairs(text).size() >= 2) {
                kvMatches++;
            }
        }
        if (nginxMatches >= threshold) {
            return TEMPLATE_NGINX;
        }
        if (appLogMatches >= threshold) {
            return TEMPLATE_APP_LOG;
        }
        if (kvMatches >= threshold) {
            return TEMPLATE_KEY_VALUE;
        }
        return TEMPLATE_RAW_LINE;
    }

    private LogParseOutput parseFixedPattern(
        List<IndexedLine> lines,
        String templateName,
        Pattern pattern,
        List<String> headers
    ) {
        List<List<String>> rows = new ArrayList<>();
        List<Integer> unmatchedLines = new ArrayList<>();
        int unmatchedCount = 0;
        for (IndexedLine line : lines) {
            Matcher matcher = pattern.matcher(line.text());
            if (!matcher.matches()) {
                unmatchedCount++;
                if (unmatchedLines.size() < MAX_UNMATCHED_SAMPLES) {
                    unmatchedLines.add(line.lineNumber());
                }
                continue;
            }
            List<String> row = new ArrayList<>(headers.size());
            for (int i = 1; i <= headers.size(); i++) {
                String value = i <= matcher.groupCount() ? matcher.group(i) : null;
                row.add("-".equals(value) ? null : value);
            }
            rows.add(row);
        }
        validateCellBudget(rows.size(), headers.size());
        List<ColumnInfo> columns = inferColumns(headers, rows);
        ParseResult parseResult = new ParseResult(rows.size(), columns, List.of(), List.of(), rows);
        return new LogParseOutput(
            parseResult,
            templateName,
            unmatchedCount,
            List.copyOf(unmatchedLines),
            buildUnmatchedSummary(templateName, unmatchedCount, unmatchedLines)
        );
    }

    private LogParseOutput parseKeyValue(List<IndexedLine> lines) {
        List<Map<String, String>> records = new ArrayList<>();
        LinkedHashSet<String> keySet = new LinkedHashSet<>();
        List<Integer> unmatchedLines = new ArrayList<>();
        int unmatchedCount = 0;
        for (IndexedLine line : lines) {
            Map<String, String> pairs = extractKeyValuePairs(line.text());
            if (pairs.size() < 2) {
                unmatchedCount++;
                if (unmatchedLines.size() < MAX_UNMATCHED_SAMPLES) {
                    unmatchedLines.add(line.lineNumber());
                }
                continue;
            }
            keySet.addAll(pairs.keySet());
            if (keySet.size() > FileParsingLimits.MAX_COLUMNS) {
                throw new IllegalArgumentException("日志字段列数过多，最大支持 " + FileParsingLimits.MAX_COLUMNS + " 列");
            }
            records.add(pairs);
        }
        List<String> headers = new ArrayList<>(keySet);
        validateCellBudget(records.size(), headers.size());
        List<List<String>> rows = new ArrayList<>(records.size());
        for (Map<String, String> record : records) {
            List<String> row = new ArrayList<>(headers.size());
            for (String header : headers) {
                row.add(record.get(header));
            }
            rows.add(row);
        }
        List<ColumnInfo> columns = inferColumns(headers, rows);
        ParseResult parseResult = new ParseResult(rows.size(), columns, List.of(), List.of(), rows);
        return new LogParseOutput(
            parseResult,
            TEMPLATE_KEY_VALUE,
            unmatchedCount,
            List.copyOf(unmatchedLines),
            buildUnmatchedSummary(TEMPLATE_KEY_VALUE, unmatchedCount, unmatchedLines)
        );
    }

    private LogParseOutput parseCustomRegex(List<IndexedLine> lines, String customRegex) {
        Pattern compiled = compileSafeCustomRegex(customRegex);
        List<String> namedGroups = extractNamedGroups(customRegex);
        int groupCount = compiled.matcher("").groupCount();

        List<String> headers = new ArrayList<>();
        boolean useNamed = !namedGroups.isEmpty();
        boolean useGroups = !useNamed && groupCount > 0;
        if (useNamed) {
            headers.addAll(namedGroups);
        } else if (useGroups) {
            for (int i = 1; i <= groupCount; i++) {
                headers.add("group_" + i);
            }
        } else {
            headers.add("line_no");
            headers.add("matched_text");
        }
        if (headers.size() > FileParsingLimits.MAX_COLUMNS) {
            throw new IllegalArgumentException("日志正则分组过多，最大支持 " + FileParsingLimits.MAX_COLUMNS + " 列");
        }

        List<List<String>> rows = new ArrayList<>();
        List<Integer> unmatchedLines = new ArrayList<>();
        int unmatchedCount = 0;
        for (IndexedLine line : lines) {
            try {
                BoundedCharSequence bounded = new BoundedCharSequence(line.text(), REGEX_STEP_BUDGET_PER_LINE);
                Matcher matcher = compiled.matcher(bounded);
                if (!matcher.find()) {
                    unmatchedCount++;
                    if (unmatchedLines.size() < MAX_UNMATCHED_SAMPLES) {
                        unmatchedLines.add(line.lineNumber());
                    }
                    continue;
                }
                List<String> row = new ArrayList<>(headers.size());
                if (useNamed) {
                    for (String name : namedGroups) {
                        row.add(matcher.group(name));
                    }
                } else if (useGroups) {
                    for (int i = 1; i <= groupCount; i++) {
                        row.add(matcher.group(i));
                    }
                } else {
                    row.add(String.valueOf(line.lineNumber()));
                    row.add(matcher.group(0));
                }
                rows.add(row);
            } catch (RegexStepBudgetExceededException ex) {
                throw new IllegalArgumentException(
                    "日志自定义正则在第 " + line.lineNumber() + " 行执行超时（疑似回溯复杂度过高），请简化表达式"
                );
            }
        }
        validateCellBudget(rows.size(), headers.size());
        List<ColumnInfo> columns = inferColumns(headers, rows);
        ParseResult parseResult = new ParseResult(rows.size(), columns, List.of(), List.of(), rows);
        return new LogParseOutput(
            parseResult,
            TEMPLATE_CUSTOM_REGEX,
            unmatchedCount,
            List.copyOf(unmatchedLines),
            buildUnmatchedSummary(TEMPLATE_CUSTOM_REGEX, unmatchedCount, unmatchedLines)
        );
    }

    private LogParseOutput parseRawLines(List<IndexedLine> lines) {
        List<String> headers = List.of("line_no", "raw_line");
        validateCellBudget(lines.size(), headers.size());
        List<List<String>> rows = new ArrayList<>(lines.size());
        for (IndexedLine line : lines) {
            rows.add(List.of(String.valueOf(line.lineNumber()), line.text()));
        }
        List<ColumnInfo> columns = List.of(
            new ColumnInfo("line_no", "LONG", 100, "line_no"),
            new ColumnInfo("raw_line", "STRING", 100, "raw_line")
        );
        ParseResult parseResult = new ParseResult(rows.size(), columns, List.of(), List.of(), rows);
        return new LogParseOutput(parseResult, TEMPLATE_RAW_LINE, 0, List.of(), null);
    }

    private Pattern compileSafeCustomRegex(String customRegex) {
        if (!StringUtils.hasText(customRegex)) {
            throw new IllegalArgumentException("日志模板为 CUSTOM_REGEX 时必须提供 logRegex");
        }
        String regex = customRegex.trim();
        if (regex.length() > MAX_CUSTOM_REGEX_LENGTH) {
            throw new IllegalArgumentException("日志自定义正则长度不能超过 " + MAX_CUSTOM_REGEX_LENGTH + " 字符");
        }
        if (NESTED_QUANTIFIER_GUARD.matcher(regex).find()) {
            throw new IllegalArgumentException("日志自定义正则包含高风险嵌套量词，请简化表达式");
        }
        if (BACKREFERENCE_GUARD.matcher(regex).find()) {
            throw new IllegalArgumentException("日志自定义正则不支持反向引用");
        }
        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException ex) {
            throw new IllegalArgumentException("日志自定义正则语法错误: " + ex.getDescription(), ex);
        }
    }

    private List<String> extractNamedGroups(String regex) {
        List<String> names = new ArrayList<>();
        Matcher m = NAMED_GROUP_PATTERN.matcher(regex);
        while (m.find()) {
            String name = m.group(1);
            if (!names.contains(name)) {
                names.add(name);
            }
        }
        return names;
    }

    private Map<String, String> extractKeyValuePairs(String line) {
        Map<String, String> pairs = new LinkedHashMap<>();
        Matcher matcher = KEY_VALUE_PAIR.matcher(line);
        while (matcher.find()) {
            String key = matcher.group(1);
            String value = matcher.group(2) != null
                ? unescape(matcher.group(2))
                : matcher.group(3) != null
                    ? unescape(matcher.group(3))
                    : matcher.group(4);
            pairs.put(key, value);
        }
        return pairs;
    }

    private String unescape(String text) {
        return text == null ? null : text.replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\");
    }

    private List<IndexedLine> readLines(InputStream inputStream) throws IOException {
        var decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        List<IndexedLine> result = new ArrayList<>();
        long textChars = 0;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            FileParsingLimits.bounded(inputStream, FileParsingLimits.CSV_BYTES, "日志"),
            decoder
        ))) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (lineNo == 1 && line.startsWith("\uFEFF")) {
                    line = line.substring(1);
                }
                if (line.isBlank()) {
                    continue;
                }
                if (line.length() > FileParsingLimits.MAX_CELL_CHARS) {
                    throw new IllegalArgumentException(
                        "日志单行内容过长，第 " + lineNo + " 行超过 " + FileParsingLimits.MAX_CELL_CHARS + " 字符"
                    );
                }
                textChars += line.length();
                if (textChars > FileParsingLimits.MAX_TEXT_CHARS) {
                    throw new IllegalArgumentException("日志文本总量超过接入上限");
                }
                if (result.size() >= MAX_ROWS) {
                    throw new IllegalArgumentException("日志行数过多，最大支持 " + MAX_ROWS + " 行");
                }
                result.add(new IndexedLine(lineNo, line));
            }
        } catch (java.nio.charset.CharacterCodingException ex) {
            throw new IllegalArgumentException("日志文件编码无效，请使用 UTF-8 编码", ex);
        }
        return result;
    }

    private void validateCellBudget(int rowCount, int colCount) {
        if ((long) rowCount * colCount > FileParsingLimits.MAX_CELLS) {
            throw new IllegalArgumentException("日志解析后的数据单元格超过接入上限");
        }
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

    private String buildUnmatchedSummary(String templateName, int unmatchedCount, List<Integer> sampleLines) {
        if (unmatchedCount <= 0) {
            return null;
        }
        String samples = sampleLines.stream().limit(10).map(String::valueOf).collect(Collectors.joining(", "));
        return unmatchedCount + " 行未匹配模板 " + templateName + "（示例行号: " + samples + "）";
    }

    private record IndexedLine(int lineNumber, String text) {}

    private static final class RegexStepBudgetExceededException extends RuntimeException {}

    private static final class BoundedCharSequence implements CharSequence {
        private final CharSequence delegate;
        private final int maxSteps;
        private int steps;

        private BoundedCharSequence(CharSequence delegate, int maxSteps) {
            this.delegate = delegate;
            this.maxSteps = maxSteps;
        }

        @Override
        public int length() {
            return delegate.length();
        }

        @Override
        public char charAt(int index) {
            if (++steps > maxSteps) {
                throw new RegexStepBudgetExceededException();
            }
            return delegate.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new BoundedCharSequence(delegate.subSequence(start, end), Math.max(1, maxSteps - steps));
        }

        @Override
        public String toString() {
            return delegate.toString();
        }
    }
}
