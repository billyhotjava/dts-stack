package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.service.etl.ResFileParser.Variable;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ResSeriesQueryService {
    private static final BigDecimal STEP = new BigDecimal("0.1");
    private final JdbcTemplate db;
    private final ResCaseService cases;
    private final ManagedOdsTableWriter targets;

    public ResSeriesQueryService(JdbcTemplate db, ResCaseService cases, ManagedOdsTableWriter targets) {
        this.db = db;
        this.cases = cases;
        this.targets = targets;
    }

    public record Cursor(UUID revisionId, String timeS) {}
    public record Page(Integer size, Cursor after) {}
    public enum Mode { OVERVIEW, STATS, PAGE, SERIES }
    public record Query(UUID targetDataSourceId, String targetTable, List<UUID> revisionIds, List<Long> taskIds,
                        List<String> variables, String timeFrom, String timeTo, Mode mode, Page page, Integer maxDisplayPoints) {}
    public record Row(UUID revisionId, String timeS, int sourceLine, Map<String, Double> values) {}
    public record Peak(double value, String timeS, int sourceLine) {}
    public record Stats(UUID revisionId, String caseKey, String variable, String unit, int count, int zeros,
                        Double min, Double max, Double mean, Double first, Double last, Peak peak) {}
    public record Gap(String left, String right) {}
    public record Series(UUID revisionId, String variable, String unit, int totalPoints, int displayedPoints,
                         boolean downsampled, List<List<Object>> points, List<Gap> gaps) {}
    public record Result(List<Variable> channels, List<Stats> stats, List<Series> series, List<Row> rows, Cursor next) {}
    public record Export(String filename, String csv, int rowCount) {}
    private record Revision(UUID id, String key, int version, String filename, String fileId, String hash,
                            long taskId, long executionId, UUID batchId, String template, String dictionary) {}
    private record Sample(String time, int line, double[] values, int segment) {}
    private record Window(String table, List<Revision> revisions, List<Variable> variables, BigDecimal from,
                          BigDecimal to, int size, Cursor after, int displayLimit) {}

    private static ResponseStatusException invalid(String code) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, code);
    }

    private static BigDecimal seconds(String text) {
        if (text == null || text.length() > 512 || !text.matches("[+-]?[0-9]+([.][0-9]+)?")) throw invalid("RANGE_INVALID");
        return new BigDecimal(text);
    }

    private static void checkItems(List<?> items, int max) {
        if (items == null || items.isEmpty()) throw invalid("RANGE_INVALID");
        if (items.size() > max) throw invalid("TOO_MANY_ITEMS");
        if (items.stream().anyMatch(java.util.Objects::isNull) || new HashSet<>(items).size() != items.size()) {
            throw invalid("RANGE_INVALID");
        }
    }

    private Window authorize(Query q) {
        checkItems(q.revisionIds(), 10);
        checkItems(q.taskIds(), 10);
        checkItems(q.variables(), 12);
        if (q.mode() == null || q.revisionIds().size() != q.taskIds().size()) throw invalid("RANGE_INVALID");
        BigDecimal from = seconds(q.timeFrom()), to = seconds(q.timeTo());
        int size = q.page() == null || q.page().size() == null ? 500 : q.page().size();
        int display = q.maxDisplayPoints() == null ? 2000 : q.maxDisplayPoints();
        if (from.compareTo(to) > 0 || display < 100 || display > 2000 || size < 1 || size > 1000) throw invalid("RANGE_INVALID");
        Cursor after = q.page() == null ? null : q.page().after();
        if (after != null) {
            var time = seconds(after.timeS());
            if (after.revisionId() == null || !q.revisionIds().contains(after.revisionId())
                || time.compareTo(from) < 0 || time.compareTo(to) > 0) throw invalid("RANGE_INVALID");
        }

        var project = cases.requireProject(q.targetDataSourceId(), q.targetTable());
        var target = targets.parseAndValidateTarget(project.table());
        var revisions = new ArrayList<Revision>();
        for (int i = 0; i < q.revisionIds().size(); i++) {
            var found = db.query("""
                SELECT revision_id,case_key,revision_no,source_file_name,file_id,file_sha256,task_id,
                       execution_id,batch_id,template_version,dictionary_version
                  FROM wind_res_effective_revision
                 WHERE scope_key=? AND target_datasource_id=? AND target_table=? AND revision_id=? AND task_id=?
                   AND template_version='RES-01' AND dictionary_version='RES-01-v1'
                """, (r, n) -> new Revision(r.getObject(1, UUID.class), r.getString(2), r.getInt(3), r.getString(4),
                    r.getString(5), r.getString(6), r.getLong(7), r.getLong(8), r.getObject(9, UUID.class), r.getString(10),
                    r.getString(11)), q.targetDataSourceId() + ":" + project.table(), q.targetDataSourceId(), project.table(),
                    q.revisionIds().get(i), q.taskIds().get(i));
            if (found.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看所选算例");
            revisions.add(found.get(0));
        }
        // PostgreSQL orders UUIDs by unsigned bytes. Java UUID.compareTo uses signed longs.
        revisions.sort(Comparator.comparing(r -> r.id().toString()));
        List<Variable> variables = q.variables().stream().map(code -> ResFileParser.variables().stream()
            .filter(v -> !v.field().isEmpty() && v.code().equals(code)).findFirst()
            .orElseThrow(() -> invalid("UNKNOWN_VARIABLE: " + code))).toList();
        return new Window(target.qualifiedName(), revisions, variables, from, to, size, after, display);
    }

    public Result query(Query q) throws Exception {
        Window window = authorize(q);
        if (q.mode() == Mode.OVERVIEW) return new Result(ResFileParser.variables(), List.of(), List.of(), List.of(), null);
        var stats = new ArrayList<Stats>();
        var series = new ArrayList<Series>();
        var rows = new ArrayList<Row>();
        boolean paged = q.mode() == Mode.PAGE;
        try (Connection connection = targets.openTargetConnection(q.targetDataSourceId())) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            for (var revision : window.revisions()) {
                Cursor cursor = paged ? window.after() : null;
                if (cursor != null && revision.id().toString().compareTo(cursor.revisionId().toString()) < 0) continue;
                int remaining = window.size() + 1 - rows.size();
                if (paged && remaining == 0) break;
                var samples = read(connection, window, revision, cursor, paged ? remaining : 0);
                if (!paged) {
                    for (int i = 0; i < window.variables().size(); i++) {
                        var variable = window.variables().get(i);
                        stats.add(statistics(revision, variable, samples, i));
                        if (q.mode() == Mode.SERIES) series.add(trace(revision, variable, samples, i, window.displayLimit()));
                    }
                }
                if (q.mode() != Mode.STATS) {
                    for (int i = 0; i < Math.min(samples.size(), remaining); i++) {
                        var point = samples.get(i);
                        var values = new LinkedHashMap<String, Double>();
                        for (int j = 0; j < window.variables().size(); j++) {
                            values.put(window.variables().get(j).code(), point.values()[j]);
                        }
                        rows.add(new Row(revision.id(), point.time(), point.line(), values));
                    }
                }
            }
        }
        Cursor next = null;
        if (rows.size() > window.size()) {
            rows.remove(window.size());
            var last = rows.get(window.size() - 1);
            next = new Cursor(last.revisionId(), last.timeS());
        }
        return new Result(List.of(), stats, series, rows, next);
    }

    private List<Sample> read(Connection connection, Window w, Revision revision, Cursor cursor, int limit) throws SQLException {
        boolean resume = cursor != null && revision.id().equals(cursor.revisionId());
        String fields = w.variables().stream().map(Variable::field).collect(Collectors.joining(","));
        String sql = "SELECT time_s,source_line," + fields + " FROM " + w.table()
            + " WHERE revision_id=? AND _dts_task_id=? AND _dts_execution_id=? AND _dts_file_id=? AND _dts_file_sha256=?"
            + " AND _dts_batch_id IS NOT DISTINCT FROM ? AND time_s BETWEEN ? AND ?"
            + (resume ? " AND time_s>?" : "") + " ORDER BY time_s" + (limit > 0 ? " LIMIT ?" : "");
        var samples = new ArrayList<Sample>();
        try (var statement = connection.prepareStatement(sql)) {
            statement.setFetchSize(512);
            statement.setObject(1, revision.id());
            statement.setLong(2, revision.taskId());
            statement.setLong(3, revision.executionId());
            statement.setString(4, revision.fileId());
            statement.setString(5, revision.hash());
            statement.setObject(6, revision.batchId());
            statement.setBigDecimal(7, w.from());
            statement.setBigDecimal(8, w.to());
            if (resume) statement.setBigDecimal(9, seconds(cursor.timeS()));
            if (limit > 0) statement.setInt(resume ? 10 : 9, limit);
            try (var rows = statement.executeQuery()) {
                BigDecimal previous = null;
                int segment = 0;
                while (rows.next()) {
                    BigDecimal time = rows.getBigDecimal(1);
                    if (previous != null && time.subtract(previous).compareTo(STEP) != 0) segment++;
                    previous = time;
                    double[] values = new double[w.variables().size()];
                    for (int i = 0; i < values.length; i++) {
                        values[i] = rows.getDouble(3 + i);
                        if (rows.wasNull() || !Double.isFinite(values[i])) throw new SQLException("RES 通道数据无效");
                    }
                    samples.add(new Sample(time.toPlainString(), rows.getInt(2), values, segment));
                }
            }
        }
        return samples;
    }

    private static Stats statistics(Revision r, Variable v, List<Sample> samples, int column) {
        int n = samples.size(), zeros = 0;
        if (n == 0) return new Stats(r.id(), r.key(), v.code(), v.unit(), 0, 0, null, null, null, null, null, null);
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY, sum = 0, correction = 0;
        Sample peak = samples.getFirst();
        for (var point : samples) {
            double value = point.values()[column];
            if (Math.abs(value) > Math.abs(peak.values()[column])) peak = point;
            if (value == 0) zeros++;
            min = Math.min(min, value);
            max = Math.max(max, value);
            double next = sum + value;
            correction += Math.abs(sum) >= Math.abs(value) ? (sum - next) + value : (value - next) + sum;
            sum = next;
        }
        return new Stats(r.id(), r.key(), v.code(), v.unit(), n, zeros, min, max, (sum + correction) / n,
            samples.getFirst().values()[column], samples.getLast().values()[column],
            new Peak(peak.values()[column], peak.time(), peak.line()));
    }

    private static Series trace(Revision revision, Variable variable, List<Sample> samples, int column, int limit) {
        var gaps = new ArrayList<Gap>();
        var boundaries = new ArrayList<Integer>();
        boundaries.add(0);
        for (int i = 1; i < samples.size(); i++) {
            var left = samples.get(i - 1);
            var right = samples.get(i);
            if (left.segment() != right.segment()) {
                gaps.add(new Gap(left.time(), right.time()));
                boundaries.add(i);
            }
        }
        int count = samples.size();
        List<Sample> displayed = samples;
        if (count > limit) {
            displayed = new ArrayList<>();
            // Reserve one bucket per contiguous run, then distribute remaining buckets by run length.
            // If even this cannot fit, retain extrema within the budget and signal every gap separately.
            int budget = limit / 2;
            if (boundaries.size() > budget) boundaries = new ArrayList<>(List.of(0));
            int extra = budget - boundaries.size();
            boundaries.add(count);
            for (int i = 1; i < boundaries.size(); i++) {
                int from = boundaries.get(i - 1), to = boundaries.get(i);
                int buckets = Math.min(to - from, 1 + to * extra / count - from * extra / count);
                for (int k = 0; k < buckets; k++) {
                    int start = from + k * (to - from) / buckets;
                    int end = from + (k + 1) * (to - from) / buckets;
                    int min = start, max = start;
                    for (int j = start + 1; j < end; j++) {
                        double value = samples.get(j).values()[column];
                        if (value < samples.get(min).values()[column]) min = j;
                        if (value >= samples.get(max).values()[column]) max = j;
                    }
                    displayed.add(samples.get(Math.min(min, max)));
                    if (min != max) displayed.add(samples.get(Math.max(min, max)));
                }
            }
        }
        var points = new ArrayList<List<Object>>();
        int previous = 0;
        for (var point : displayed) {
            points.add(List.of(point.time(), point.values()[column], point.line(), point.segment() != previous));
            previous = point.segment();
        }
        return new Series(revision.id(), variable.code(), variable.unit(), count, points.size(), count > limit, points, gaps);
    }

    public Export export(Query q) throws Exception {
        var window = authorize(q);
        var csv = new StringBuilder("caseKey,revisionId,version,taskId,fileId,fileName,fileSha256,templateVersion,dictionaryVersion,sourceLine,timeS(s)");
        for (var v : window.variables()) csv.append(',').append(v.code()).append(v.unit());
        csv.append("\r\n");
        int count = 0;
        try (Connection connection = targets.openTargetConnection(q.targetDataSourceId())) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            for (var r : window.revisions()) {
                String prefix = cell(r.key()) + "," + r.id() + "," + r.version() + "," + r.taskId() + "," + cell(r.fileId())
                    + "," + cell(r.filename()) + "," + r.hash() + "," + r.template() + "," + r.dictionary() + ",";
                for (var point : read(connection, window, r, null, 0)) {
                    csv.append(prefix).append(point.line()).append(',').append(point.time());
                    for (double value : point.values()) csv.append(',').append(value);
                    csv.append("\r\n");
                    count++;
                }
            }
        }
        return new Export("res-series.csv", csv.toString(), count);
    }

    private static String cell(String value) {
        String text = value.stripLeading();
        boolean formula = !text.isEmpty() && "=+-@".indexOf(text.charAt(0)) >= 0;
        return "\"" + (formula ? "'" : "") + value.replace("\"", "\"\"") + "\"";
    }
}
