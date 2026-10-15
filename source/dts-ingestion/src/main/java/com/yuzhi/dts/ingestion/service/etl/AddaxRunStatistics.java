package com.yuzhi.dts.ingestion.service.etl;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Record statistics printed by an Addax job (S10DC-168).
 *
 * <p>Addax reports {@code Total N records, ... | Error M records, ...} periodically and once more
 * when the job finishes, followed by a summary block ({@code Number of rec : N},
 * {@code Failed record : M}). Rejected rows are logged as {@code The dirty data: {"exception":...}}.
 * The executor log is the only place these numbers exist, so they are parsed from it.
 *
 * @param totalRecords records read by the reader
 * @param errorRecords records rejected as dirty data (reader or writer side)
 * @param dirtySamples distinct rejection reasons, at most {@link #MAX_DIRTY_SAMPLES}
 */
public record AddaxRunStatistics(long totalRecords, long errorRecords, List<String> dirtySamples) {

    static final int MAX_DIRTY_SAMPLES = 3;
    private static final int MAX_SAMPLE_LENGTH = 300;

    private static final Pattern PROGRESS_LINE = Pattern.compile(
        "Total\\s+(\\d+)\\s+records,\\s*\\d+\\s+bytes.*?\\|\\s*Error\\s+(\\d+)\\s+records"
    );
    private static final Pattern SUMMARY_TOTAL = Pattern.compile("Number of rec\\s*:\\s*(\\d+)");
    private static final Pattern SUMMARY_FAILED = Pattern.compile("Failed record\\s*:\\s*(\\d+)");
    private static final Pattern DIRTY_EXCEPTION = Pattern.compile(
        "The dirty data:.*?\"exception\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\""
    );

    public AddaxRunStatistics {
        totalRecords = Math.max(0L, totalRecords);
        errorRecords = Math.max(0L, errorRecords);
        dirtySamples = dirtySamples == null ? List.of() : List.copyOf(dirtySamples);
    }

    /** Rows that reached the target: read minus rejected. */
    public long writtenRecords() {
        return Math.max(0L, totalRecords - errorRecords);
    }

    public boolean hasRejectedRecords() {
        return errorRecords > 0;
    }

    /**
     * Parses one task log. Returns empty when the log contains no Addax statistics (for example a
     * non-Addax task or a job that died before reporting).
     */
    public static Optional<AddaxRunStatistics> parse(String logText) {
        if (logText == null || logText.isBlank()) {
            return Optional.empty();
        }
        Long total = null;
        Long errors = null;
        Matcher progress = PROGRESS_LINE.matcher(logText);
        while (progress.find()) {
            total = Long.parseLong(progress.group(1));
            errors = Long.parseLong(progress.group(2));
        }
        Long summaryTotal = lastLong(SUMMARY_TOTAL, logText);
        Long summaryFailed = lastLong(SUMMARY_FAILED, logText);
        if (summaryTotal != null && summaryFailed != null) {
            total = summaryTotal;
            errors = summaryFailed;
        }
        if (total == null || errors == null) {
            return Optional.empty();
        }
        return Optional.of(new AddaxRunStatistics(total, errors, dirtySamples(logText)));
    }

    /** Sums statistics of several Addax tasks of one run (per-table DAGs). */
    public static Optional<AddaxRunStatistics> combine(List<AddaxRunStatistics> statistics) {
        if (statistics == null || statistics.isEmpty()) {
            return Optional.empty();
        }
        long total = 0L;
        long errors = 0L;
        Set<String> samples = new LinkedHashSet<>();
        for (AddaxRunStatistics item : statistics) {
            if (item == null) continue;
            total += item.totalRecords();
            errors += item.errorRecords();
            for (String sample : item.dirtySamples()) {
                if (samples.size() < MAX_DIRTY_SAMPLES) samples.add(sample);
            }
        }
        return Optional.of(new AddaxRunStatistics(total, errors, new ArrayList<>(samples)));
    }

    /** User-facing failure message for a run whose rejected records were not loaded. */
    public String rejectedRecordsMessage() {
        StringBuilder message = new StringBuilder()
            .append("执行器报告存在脏数据：读取 ")
            .append(totalRecords)
            .append(" 行，写入 ")
            .append(writtenRecords())
            .append(" 行，拒绝 ")
            .append(errorRecords)
            .append(" 行。被拒绝的记录未写入目标表，请修正源数据（字段类型、空值与格式）后重新执行；完整拒绝明细见执行日志中的 \"The dirty data\" 记录。");
        if (!dirtySamples.isEmpty()) {
            message.append(" 拒绝原因示例：").append(String.join("；", dirtySamples));
        }
        return message.toString();
    }

    private static Long lastLong(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        Long value = null;
        while (matcher.find()) {
            value = Long.parseLong(matcher.group(1));
        }
        return value;
    }

    private static List<String> dirtySamples(String logText) {
        Set<String> samples = new LinkedHashSet<>();
        Matcher matcher = DIRTY_EXCEPTION.matcher(logText);
        while (matcher.find() && samples.size() < MAX_DIRTY_SAMPLES) {
            String reason = matcher.group(1).replace("\\\"", "\"").replace("\\\\", "\\").trim();
            if (reason.isEmpty()) continue;
            if (reason.length() > MAX_SAMPLE_LENGTH) {
                reason = reason.substring(0, MAX_SAMPLE_LENGTH - 3) + "...";
            }
            samples.add(reason);
        }
        return new ArrayList<>(samples);
    }
}
