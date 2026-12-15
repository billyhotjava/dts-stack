package com.yuzhi.dts.ingestion.service.etl;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.regex.Pattern;

/** RES-01 keeps source order and physical lines. Only the preview window is retained. */
public final class ResFileParser {
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[Ee][+-]?[0-9]+)?");
    private static final BigDecimal STEP = new BigDecimal("0.1");
    private static final Map<String, Variable> DICTIONARY = dictionary();
    private static final List<Variable> ABSENT = DICTIONARY.values().stream().filter(v -> v.field().isEmpty()).toList();
    private static final int WIDTH = DICTIONARY.size() - ABSENT.size();

    private ResFileParser() {}

    public record Variable(String code, String unit, String field, String description, String group, String status) {}
    public record Channel(Variable variable, int sourceColumn, int count, int zeros, double first, double last,
                          double min, double max, double mean) {}
    public record Profile(String templateVersion, String dictionaryVersion, int firstDataLine, int rowCount,
                          BigDecimal startTime, BigDecimal endTime, BigDecimal firstStep, int stepMismatchCount,
                          Integer firstMismatchLine, List<Channel> channels, List<Variable> notProvided) {
        @com.fasterxml.jackson.annotation.JsonProperty("landingMode")
        public String landingMode() { return "RES_APPEND"; }
    }
    record Result(Profile profile, List<List<String>> preview) {
        List<FileUploadService.FileColumn> columns() {
            return profile.channels().stream().map(Channel::variable)
                .map(v -> new FileUploadService.FileColumn(v.field(), v.code().equals("Time") ? "numeric" : "double", v.code()))
                .toList();
        }
    }
    record Header(String[] codes, int timeColumn, int firstDataLine) {}
    record SourceRowData(List<String> headers, List<String> values) {}

    private static Map<String, Variable> dictionary() {
        var fields = new HashSet<String>();
        var variables = new LinkedHashMap<String, Variable>();
        try (var reader = new BufferedReader(new InputStreamReader(
            ResFileParser.class.getResourceAsStream("/wind/res-01.tsv"), StandardCharsets.UTF_8))) {
            reader.readLine();
            for (String line; (line = reader.readLine()) != null;) {
                String[] c = line.split("\t", -1);
                String status = c[2].isEmpty() ? "RESERVED" : ("待释义".equals(c[3]) ? "PENDING" : "DEFINED");
                var v = new Variable(c[0], c[1], c[2], c[3], c[4], status);
                if (variables.put(v.code(), v) != null || (!v.field().isEmpty() && !fields.add(v.field()))) {
                    throw new IllegalStateException("RES-01 字典中存在重复变量或物理列");
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("无法读取 RES-01 字典", ex);
        }
        if (fields.size() != 189 || variables.size() != 201) throw new IllegalStateException("RES-01 字典不完整");
        return variables;
    }

    /** Kahan compensated summation keeps 6,001-row double means within 1e-10 relative tolerance. */
    private static final class Stats {
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY, first, last;
        double sum, compensation;
        int zeros;

        void add(double value, int n) {
            if (n == 1) first = value;
            last = value;
            if (value == 0) zeros++;
            min = Math.min(min, value);
            max = Math.max(max, value);
            double y = value - compensation;
            double t = sum + y;
            compensation = (t - sum) - y;
            sum = t;
        }

        double mean(int count) {
            if (min == max) return min;
            return (sum + compensation) / count;
        }
    }

    static List<String> fields() {
        return DICTIONARY.values().stream().map(Variable::field).filter(f -> !f.isEmpty()).toList();
    }

    interface RowSink<E extends Exception> {
        void accept(int line, String[] values) throws E;
    }

    static Result parse(byte[] bytes, String filename, int limit) {
        return parse(bytes, filename, limit, null);
    }

    static <E extends Exception> Result parse(byte[] bytes, String filename, int limit, RowSink<E> sink) throws E {
        FileParsingLimits.size(bytes.length, "res");
        try (var operation = FileParsingLimits.operation(); var reader = reader(bytes)) {
            Header parsedHeader = readHeader(reader, filename);
            String[] codes = parsedHeader.codes();
            int time = parsedHeader.timeColumn();
            int firstLine = parsedHeader.firstDataLine();
            var stats = new Stats[WIDTH];
            for (int i = 0; i < WIDTH; i++) stats[i] = new Stats();

            int rows = 0, mismatches = 0;
            Integer firstMismatch = null;
            BigDecimal start = null, previous = null, firstStep = null;
            var preview = new ArrayList<List<String>>();
            var number = NUMBER.matcher("");
            long chars = 0;
            for (String row; (row = reader.readLine()) != null;) {
                int actualLine = firstLine + rows;
                String[] values = cells(row, filename, actualLine);
                chars += row.length();
                if (++rows > FileParsingLimits.MAX_ROWS || (long) rows * WIDTH > FileParsingLimits.MAX_CELLS
                    || chars > FileParsingLimits.MAX_TEXT_CHARS || actualLine > FileParsingLimits.MAX_ROWS + 1) {
                    throw error(filename, actualLine, "超过文件处理限制");
                }
                for (int i = 0; i < WIDTH; i++) {
                    String value = values[i].strip();
                    if (value.length() > 128 || !number.reset(value).matches()) {
                        throw error(filename, actualLine, "第 " + (i + 1) + " 列 " + codes[i] + " 为空或不是有效数值");
                    }
                    double d = Double.parseDouble(value);
                    if (!Double.isFinite(d)) throw error(filename, actualLine, "第 " + (i + 1) + " 列 " + codes[i] + " 数值溢出");
                    stats[i].add(d, rows);
                    values[i] = value;
                }
                BigDecimal current;
                try {
                    current = new BigDecimal(values[time]);
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException(filename + " 第 " + actualLine + " 行 Time 超出十进制范围", ex);
                }
                if (Math.abs((long) current.scale()) > 400) throw error(filename, actualLine, "Time 指数超出范围");
                if (previous == null) start = current;
                else {
                    BigDecimal delta = current.subtract(previous);
                    if (delta.signum() <= 0) throw error(filename, actualLine, "Time 重复或倒序");
                    if (firstStep == null) firstStep = delta;
                    if (delta.compareTo(STEP) != 0) {
                        if (firstMismatch == null) firstMismatch = actualLine;
                        mismatches++;
                    }
                }
                previous = current;
                if (sink != null) sink.accept(actualLine, values);
                if (rows <= limit) preview.add(List.of(values));
            }
            if (rows == 0) throw error(filename, firstLine, "缺少数据行");
            var channels = new ArrayList<Channel>(WIDTH);
            for (int i = 0; i < WIDTH; i++) {
                Stats s = stats[i];
                channels.add(new Channel(DICTIONARY.get(codes[i]), i + 1, rows, s.zeros, s.first, s.last, s.min, s.max, s.mean(rows)));
            }
            return new Result(new Profile("RES-01", "RES-01-v1", firstLine, rows, start, previous, firstStep,
                mismatches, firstMismatch, channels, ABSENT), preview);
        } catch (IOException ex) {
            throw new IllegalArgumentException(filename + " 无法按 UTF-8 读取 RES 文件", ex);
        }
    }

    /** Lightweight lookup for a single physical data row without re-parsing all 189x6001 cells. */
    static SourceRowData readSourceRow(byte[] bytes, String filename, int lineNumber) {
        FileParsingLimits.size(bytes.length, "res");
        try (var reader = reader(bytes)) {
            Header header = readHeader(reader, filename);
            if (lineNumber < header.firstDataLine()) {
                throw new IllegalArgumentException("请输入 RES 数据行号");
            }
            String target = null;
            for (int currentLine = header.firstDataLine(); currentLine <= lineNumber; currentLine++) {
                target = reader.readLine();
                if (target == null) {
                    throw new NoSuchElementException("FILE_SOURCE_ROW_NOT_FOUND");
                }
            }
            if (target == null || target.isBlank()) {
                throw new NoSuchElementException("FILE_SOURCE_ROW_NOT_FOUND");
            }
            String[] values = cells(target, filename, lineNumber);
            return new SourceRowData(List.of(header.codes()), List.of(values));
        } catch (IOException ex) {
            throw new IllegalArgumentException("无法读取 RES 原始行", ex);
        }
    }

    private static Header readHeader(BufferedReader reader, String filename) throws IOException {
        int line = 1;
        String header = reader.readLine();
        if (header != null && header.startsWith("\uFEFF")) header = header.substring(1);
        while (header != null && header.isBlank()) {
            header = reader.readLine();
            line++;
        }
        String[] codes = cells(header, filename, line);
        String[] units = cells(reader.readLine(), filename, line + 1);
        var seen = new HashSet<String>();
        int time = -1;
        for (int i = 0; i < WIDTH; i++) {
            String code = codes[i].strip();
            Variable v = DICTIONARY.get(code);
            if (v == null || v.field().isEmpty()) throw error(filename, line, "第 " + (i + 1) + " 列变量名为空或不在 RES-01 模板中");
            if (!seen.add(code)) throw error(filename, line, "第 " + (i + 1) + " 列变量重复：" + code);
            codes[i] = code;
        }
        for (int i = 0; i < WIDTH; i++) {
            String code = codes[i];
            Variable v = DICTIONARY.get(code);
            if (!v.unit().equals(units[i].strip())) {
                throw error(filename, line + 1, "第 " + (i + 1) + " 列 " + code + " 单位应为 " + v.unit()
                    + "，实际为 " + units[i].strip().substring(0, Math.min(40, units[i].strip().length())));
            }
            if (code.equals("Time")) time = i;
        }
        return new Header(codes, time, line + 2);
    }

    private static BufferedReader reader(byte[] bytes) {
        return new BufferedReader(new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8.newDecoder()));
    }

    private static String[] cells(String row, String filename, int line) {
        if (row == null || row.isBlank()) throw error(filename, line, "缺少表头、单位或数据行");
        String[] values = row.split("\t", WIDTH + 1);
        if (values.length != WIDTH) throw error(filename, line, "应有 " + WIDTH + " 列，实际"
            + (values.length > WIDTH ? "超过 " + WIDTH : "为 " + values.length) + " 列");
        return values;
    }

    private static IllegalArgumentException error(String filename, int line, String reason) {
        return new IllegalArgumentException(filename + " 第 " + line + " 行：" + reason);
    }
}
