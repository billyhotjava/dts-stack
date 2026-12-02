package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.postgresql.util.PGobject;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Minimal, safe PostgreSQL ODS table provisioner and batch writer shared by
 * structured file (JSON/Log) landing, Kafka MQ micro-batches, and realtime JDBC micro-batches.
 */
@Component
public class ManagedOdsTableWriter {

    private static final Pattern SAFE_IDENT = Pattern.compile("^[a-z_][a-z0-9_]{0,62}$");
    private static final int BATCH_SIZE = 500;
    private static final int QUERY_TIMEOUT_SECONDS = 30;
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    private final IngestionSourceResolver sourceResolver;
    private final JdbcMetadataService jdbcMetadataService;
    private final JdbcTemplate localJdbcTemplate;

    public ManagedOdsTableWriter(
        IngestionSourceResolver sourceResolver,
        JdbcMetadataService jdbcMetadataService,
        JdbcTemplate localJdbcTemplate
    ) {
        this.sourceResolver = sourceResolver;
        this.jdbcMetadataService = jdbcMetadataService;
        this.localJdbcTemplate = localJdbcTemplate;
    }

    public enum ConflictMode {
        NONE,
        DO_NOTHING,
        DO_UPDATE
    }

    public record ColumnDef(String name, String sqlType) {}

    public record TableRef(String schema, String table) {
        public String qualifiedName() {
            return quote(schema) + "." + quote(table);
        }

        public String displayName() {
            return schema + "." + table;
        }
    }

    public TableRef parseAndValidateTarget(String rawTargetTable) {
        if (!StringUtils.hasText(rawTargetTable)) {
            throw new IllegalArgumentException("目标 ODS 表名不能为空");
        }
        String trimmed = rawTargetTable.trim().toLowerCase(Locale.ROOT);
        String schema = IngestionTargetResolver.DEFAULT_SCHEMA;
        String table = trimmed;
        int dot = trimmed.indexOf('.');
        if (dot >= 0) {
            if (trimmed.indexOf('.', dot + 1) >= 0) {
                throw new IllegalArgumentException("目标表名格式无效（最多包含一段 schema.table）: " + rawTargetTable);
            }
            schema = trimmed.substring(0, dot).trim();
            table = trimmed.substring(dot + 1).trim();
        }
        if (!SAFE_IDENT.matcher(schema).matches() || !SAFE_IDENT.matcher(table).matches()) {
            throw new IllegalArgumentException("目标表名仅支持小写字母、数字和下划线: " + rawTargetTable);
        }
        IngestionTargetResolver.requireNotSystemOrInternal(schema, table);
        return new TableRef(schema, table);
    }

    public String sanitizeColumnName(String rawName, int index, Set<String> used) {
        if (StringUtils.hasText(rawName)) {
            String lower = rawName.trim().toLowerCase(Locale.ROOT);
            if (SAFE_IDENT.matcher(lower).matches() && (used == null || used.add(lower))) {
                return lower;
            }
        }
        return SqlFieldNameResolver.resolve(rawName, index, used);
    }

    public long writeRows(
        UUID targetDataSourceId,
        String rawTargetTable,
        List<ColumnDef> columns,
        List<List<Object>> rows,
        boolean truncateFirst,
        List<String> conflictColumns,
        ConflictMode conflictMode
    ) throws Exception {
        return writeRows(targetDataSourceId, rawTargetTable, columns, rows, truncateFirst, Map.of(), conflictColumns, conflictMode);
    }

    public long writeRows(
        UUID targetDataSourceId,
        String rawTargetTable,
        List<ColumnDef> columns,
        List<List<Object>> rows,
        boolean truncateFirst,
        Map<String, Object> deleteBeforeInsertEquals,
        List<String> conflictColumns,
        ConflictMode conflictMode
    ) throws Exception {
        TableRef target = parseAndValidateTarget(rawTargetTable);
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("写入列定义不能为空");
        }
        List<ColumnDef> validatedColumns = validateColumns(columns);
        List<String> validatedConflictCols = validateConflictColumns(conflictColumns, validatedColumns);
        Map<String, ColumnDef> columnByName = validatedColumns.stream()
            .collect(Collectors.toMap(ColumnDef::name, c -> c, (a, b) -> a, LinkedHashMap::new));
        Map<String, Object> validatedDeleteFilter = validateDeleteFilter(deleteBeforeInsertEquals, columnByName);
        ConflictMode effectiveConflict = validatedConflictCols.isEmpty() || conflictMode == null
            ? ConflictMode.NONE
            : conflictMode;

        try (Connection conn = openTargetConnection(targetDataSourceId)) {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                ensureTableAndColumns(conn, target, validatedColumns, validatedConflictCols);
                if (truncateFirst) {
                    try (Statement st = conn.createStatement()) {
                        st.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                        st.execute("TRUNCATE TABLE " + target.qualifiedName());
                    }
                } else if (!validatedDeleteFilter.isEmpty()) {
                    deleteMatchingRows(conn, target, validatedDeleteFilter, columnByName);
                }
                long written = 0L;
                if (rows != null && !rows.isEmpty()) {
                    String insertSql = buildInsertSql(target, validatedColumns, validatedConflictCols, effectiveConflict);
                    try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                        ps.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                        int pending = 0;
                        for (List<Object> row : rows) {
                            for (int i = 0; i < validatedColumns.size(); i++) {
                                Object val = row != null && i < row.size() ? row.get(i) : null;
                                bindValue(ps, i + 1, val, validatedColumns.get(i).sqlType());
                            }
                            ps.addBatch();
                            pending++;
                            if (pending >= BATCH_SIZE) {
                                written += countAffected(ps.executeBatch());
                                pending = 0;
                            }
                        }
                        if (pending > 0) {
                            written += countAffected(ps.executeBatch());
                        }
                    }
                }
                conn.commit();
                return written;
            } catch (Exception ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    ex.addSuppressed(rollbackEx);
                }
                throw ex;
            } finally {
                try {
                    conn.setAutoCommit(originalAutoCommit);
                } catch (SQLException ignored) {
                    // Connection is about to close.
                }
            }
        }
    }

    public String mapInferredTypeToSql(String inferredType) {
        return normalizeSqlType(inferredType);
    }

    /**
     * Resolves a safe PostgreSQL column SQL type from an inferred type and all parsed string rows.
     * Falls back to TEXT if any non-blank value cannot be parsed safely as the inferred strict type.
     */
    public String resolveSafeColumnSqlType(String inferredType, List<List<String>> rows, int colIndex) {
        String candidate = normalizeSqlType(inferredType);
        if ("TEXT".equals(candidate) || candidate.startsWith("VARCHAR(") || rows == null || rows.isEmpty()) {
            return candidate;
        }
        for (List<String> row : rows) {
            if (row == null || colIndex < 0 || colIndex >= row.size()) {
                continue;
            }
            String val = row.get(colIndex);
            if (val == null || val.isBlank()) {
                continue;
            }
            if (!matchesSqlType(val.trim(), candidate)) {
                return "TEXT";
            }
        }
        return candidate;
    }

    private boolean matchesSqlType(String trimmed, String sqlType) {
        try {
            return switch (sqlType) {
                case "BIGINT" -> {
                    Long.parseLong(trimmed);
                    yield true;
                }
                case "INTEGER" -> {
                    Integer.parseInt(trimmed);
                    yield true;
                }
                case "DOUBLE PRECISION" -> {
                    double parsed = Double.parseDouble(trimmed);
                    yield Double.isFinite(parsed);
                }
                case "NUMERIC" -> {
                    new BigDecimal(trimmed);
                    yield true;
                }
                case "BOOLEAN" -> "true".equalsIgnoreCase(trimmed) || "false".equalsIgnoreCase(trimmed);
                case "DATE" -> {
                    LocalDate.parse(trimmed);
                    yield true;
                }
                case "TIMESTAMPTZ" -> parseTimestamp(trimmed) != null;
                case "JSONB" -> isJsonContainerText(trimmed);
                default -> true;
            };
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean isJsonContainerText(String trimmed) {
        if (!((trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]")))) {
            return false;
        }
        try {
            JsonNode node = JSON_MAPPER.readTree(trimmed);
            return node != null && (node.isObject() || node.isArray());
        } catch (JsonProcessingException ex) {
            return false;
        }
    }

    private void deleteMatchingRows(
        Connection conn,
        TableRef target,
        Map<String, Object> filter,
        Map<String, ColumnDef> columnByName
    ) throws SQLException {
        List<Map.Entry<String, Object>> entries = new ArrayList<>(filter.entrySet());
        String whereClause = entries.stream()
            .map(entry -> quote(entry.getKey()) + " = ?")
            .collect(Collectors.joining(" AND "));
        String sql = "DELETE FROM " + target.qualifiedName() + " WHERE " + whereClause;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            for (int i = 0; i < entries.size(); i++) {
                Map.Entry<String, Object> entry = entries.get(i);
                ColumnDef def = columnByName.get(entry.getKey());
                bindValue(ps, i + 1, entry.getValue(), def == null ? "TEXT" : def.sqlType());
            }
            ps.executeUpdate();
        }
    }

    private Map<String, Object> validateDeleteFilter(
        Map<String, Object> rawFilter,
        Map<String, ColumnDef> columnByName
    ) {
        if (rawFilter == null || rawFilter.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> validated = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawFilter.entrySet()) {
            if (!StringUtils.hasText(entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            String lower = entry.getKey().trim().toLowerCase(Locale.ROOT);
            if (!SAFE_IDENT.matcher(lower).matches() || !columnByName.containsKey(lower)) {
                throw new IllegalArgumentException("清理条件列不在目标列中: " + entry.getKey());
            }
            validated.put(lower, entry.getValue());
        }
        return validated;
    }

    private Connection openTargetConnection(UUID targetDataSourceId) throws Exception {
        if (targetDataSourceId != null) {
            JdbcMetadataService.JdbcConnectionInfo info = sourceResolver.resolveJdbcInfo(targetDataSourceId);
            return jdbcMetadataService.openConnection(info);
        }
        DataSource dataSource = localJdbcTemplate == null ? null : localJdbcTemplate.getDataSource();
        if (dataSource == null) {
            throw new IllegalStateException("未找到可用的目标 ODS 数据源连接");
        }
        return dataSource.getConnection();
    }

    private void ensureTableAndColumns(
        Connection conn,
        TableRef target,
        List<ColumnDef> columns,
        List<String> conflictColumns
    ) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            if (!"public".equalsIgnoreCase(target.schema())) {
                st.execute("CREATE SCHEMA IF NOT EXISTS " + quote(target.schema()));
            }
            String colDefs = columns.stream()
                .map(c -> quote(c.name()) + " " + normalizeSqlType(c.sqlType()))
                .collect(Collectors.joining(", "));
            st.execute("CREATE TABLE IF NOT EXISTS " + target.qualifiedName() + " (" + colDefs + ")");
            for (ColumnDef col : columns) {
                st.execute(
                    "ALTER TABLE " + target.qualifiedName()
                        + " ADD COLUMN IF NOT EXISTS " + quote(col.name()) + " " + normalizeSqlType(col.sqlType())
                );
            }
            if (!conflictColumns.isEmpty()) {
                String idxName = buildUniqueIndexName(target.table(), conflictColumns);
                String idxCols = conflictColumns.stream().map(ManagedOdsTableWriter::quote).collect(Collectors.joining(", "));
                st.execute(
                    "CREATE UNIQUE INDEX IF NOT EXISTS " + quote(idxName)
                        + " ON " + target.qualifiedName() + " (" + idxCols + ")"
                );
            }
        }
    }

    private String buildInsertSql(
        TableRef target,
        List<ColumnDef> columns,
        List<String> conflictColumns,
        ConflictMode conflictMode
    ) {
        String colNames = columns.stream().map(c -> quote(c.name())).collect(Collectors.joining(", "));
        String placeholders = columns.stream().map(c -> "?").collect(Collectors.joining(", "));
        StringBuilder sql = new StringBuilder();
        sql.append("INSERT INTO ").append(target.qualifiedName())
            .append(" (").append(colNames).append(") VALUES (").append(placeholders).append(")");

        if (conflictMode == ConflictMode.DO_NOTHING && !conflictColumns.isEmpty()) {
            String conflictCols = conflictColumns.stream().map(ManagedOdsTableWriter::quote).collect(Collectors.joining(", "));
            sql.append(" ON CONFLICT (").append(conflictCols).append(") DO NOTHING");
        } else if (conflictMode == ConflictMode.DO_UPDATE && !conflictColumns.isEmpty()) {
            Set<String> keySet = new LinkedHashSet<>(conflictColumns);
            String conflictCols = conflictColumns.stream().map(ManagedOdsTableWriter::quote).collect(Collectors.joining(", "));
            List<String> updates = new ArrayList<>();
            for (ColumnDef col : columns) {
                if (!keySet.contains(col.name())) {
                    updates.add(quote(col.name()) + " = EXCLUDED." + quote(col.name()));
                }
            }
            if (updates.isEmpty()) {
                sql.append(" ON CONFLICT (").append(conflictCols).append(") DO NOTHING");
            } else {
                sql.append(" ON CONFLICT (").append(conflictCols).append(") DO UPDATE SET ")
                    .append(String.join(", ", updates));
            }
        }
        return sql.toString();
    }

    private List<ColumnDef> validateColumns(List<ColumnDef> columns) {
        Set<String> seen = new LinkedHashSet<>();
        List<ColumnDef> out = new ArrayList<>(columns.size());
        for (ColumnDef col : columns) {
            if (col == null || !StringUtils.hasText(col.name())) {
                throw new IllegalArgumentException("目标列名不能为空");
            }
            String lower = col.name().trim().toLowerCase(Locale.ROOT);
            if (!SAFE_IDENT.matcher(lower).matches()) {
                throw new IllegalArgumentException("目标列名不合法: " + col.name());
            }
            if (!seen.add(lower)) {
                throw new IllegalArgumentException("目标列名重复: " + lower);
            }
            out.add(new ColumnDef(lower, normalizeSqlType(col.sqlType())));
        }
        return out;
    }

    private List<String> validateConflictColumns(List<String> conflictColumns, List<ColumnDef> columns) {
        if (conflictColumns == null || conflictColumns.isEmpty()) {
            return List.of();
        }
        Set<String> available = columns.stream().map(ColumnDef::name).collect(Collectors.toSet());
        List<String> validated = new ArrayList<>(conflictColumns.size());
        for (String col : conflictColumns) {
            if (!StringUtils.hasText(col)) {
                continue;
            }
            String lower = col.trim().toLowerCase(Locale.ROOT);
            if (!SAFE_IDENT.matcher(lower).matches() || !available.contains(lower)) {
                throw new IllegalArgumentException("冲突键字段不在目标列中: " + col);
            }
            if (!validated.contains(lower)) {
                validated.add(lower);
            }
        }
        return validated;
    }

    private String normalizeSqlType(String sqlType) {
        if (!StringUtils.hasText(sqlType)) {
            return "TEXT";
        }
        String upper = sqlType.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "BIGINT", "LONG", "INT8" -> "BIGINT";
            case "INTEGER", "INT", "INT4", "SMALLINT", "INT2" -> "INTEGER";
            case "DOUBLE", "DOUBLE PRECISION", "FLOAT8", "FLOAT", "REAL", "FLOAT4" -> "DOUBLE PRECISION";
            case "NUMERIC", "DECIMAL" -> "NUMERIC";
            case "BOOLEAN", "BOOL" -> "BOOLEAN";
            case "DATE" -> "DATE";
            case "TIMESTAMP", "TIMESTAMPTZ", "TIMESTAMP WITH TIME ZONE", "TIMESTAMP WITHOUT TIME ZONE" -> "TIMESTAMPTZ";
            case "JSON", "JSONB" -> "JSONB";
            case "STRING", "TEXT" -> "TEXT";
            default -> upper.startsWith("VARCHAR(") && upper.matches("VARCHAR\\(\\d{1,5}\\)") ? upper : "TEXT";
        };
    }

    private String buildUniqueIndexName(String table, List<String> conflictColumns) {
        String raw = "ux_" + table + "_" + String.join("_", conflictColumns);
        String clean = raw.replaceAll("[^a-z0-9_]", "_");
        return clean.length() > 60 ? clean.substring(0, 60) : clean;
    }

    void bindValue(PreparedStatement ps, int index, Object value, String sqlType) throws SQLException {
        String normalizedType = normalizeSqlType(sqlType);
        if ("JSONB".equals(normalizedType)) {
            bindJsonbValue(ps, index, value);
            return;
        }
        if (value == null) {
            ps.setNull(index, jdbcTypeFor(normalizedType));
            return;
        }
        if (value instanceof String str) {
            if (!"TEXT".equals(normalizedType) && !normalizedType.startsWith("VARCHAR(") && str.isBlank()) {
                ps.setNull(index, jdbcTypeFor(normalizedType));
                return;
            }
            switch (normalizedType) {
                case "BIGINT" -> {
                    ps.setLong(index, Long.parseLong(str.trim()));
                    return;
                }
                case "INTEGER" -> {
                    ps.setInt(index, Integer.parseInt(str.trim()));
                    return;
                }
                case "DOUBLE PRECISION" -> {
                    ps.setDouble(index, Double.parseDouble(str.trim()));
                    return;
                }
                case "NUMERIC" -> {
                    ps.setBigDecimal(index, new BigDecimal(str.trim()));
                    return;
                }
                case "BOOLEAN" -> {
                    ps.setBoolean(index, Boolean.parseBoolean(str.trim()));
                    return;
                }
                case "DATE" -> {
                    ps.setDate(index, Date.valueOf(LocalDate.parse(str.trim())));
                    return;
                }
                case "TIMESTAMPTZ" -> {
                    Timestamp ts = parseTimestamp(str.trim());
                    if (ts != null) {
                        ps.setTimestamp(index, ts);
                        return;
                    }
                }
                default -> {
                    ps.setString(index, str);
                    return;
                }
            }
        }
        if (value instanceof Instant instant) {
            ps.setTimestamp(index, Timestamp.from(instant));
        } else if (value instanceof Timestamp ts) {
            ps.setTimestamp(index, ts);
        } else if (value instanceof LocalDate localDate) {
            ps.setDate(index, Date.valueOf(localDate));
        } else if (value instanceof Date date) {
            ps.setDate(index, date);
        } else if (value instanceof Integer i) {
            ps.setInt(index, i);
        } else if (value instanceof Long l) {
            ps.setLong(index, l);
        } else if (value instanceof Double d) {
            ps.setDouble(index, d);
        } else if (value instanceof Float f) {
            ps.setDouble(index, f.doubleValue());
        } else if (value instanceof BigDecimal bd) {
            ps.setBigDecimal(index, bd);
        } else if (value instanceof Boolean b) {
            ps.setBoolean(index, b);
        } else {
            ps.setString(index, String.valueOf(value));
        }
    }

    private void bindJsonbValue(PreparedStatement ps, int index, Object value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.OTHER);
            return;
        }
        String jsonText = toJsonbString(value);
        if (shouldUsePgObject(ps)) {
            PGobject pgObject = new PGobject();
            pgObject.setType("jsonb");
            pgObject.setValue(jsonText);
            ps.setObject(index, pgObject);
        } else {
            ps.setString(index, jsonText);
        }
    }

    private String toJsonbString(Object value) {
        if (value instanceof String str) {
            String trimmed = str.trim();
            if (!trimmed.isEmpty()) {
                try {
                    JSON_MAPPER.readTree(trimmed);
                    return trimmed;
                } catch (JsonProcessingException ignored) {
                    // Fall through to JSON string encoding for safety.
                }
            }
            try {
                return JSON_MAPPER.writeValueAsString(str);
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException("序列化 JSONB 字段失败", ex);
            }
        }
        try {
            return JSON_MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("序列化 JSONB 字段失败", ex);
        }
    }

    private boolean shouldUsePgObject(PreparedStatement ps) {
        try {
            Connection conn = ps.getConnection();
            if (conn == null) {
                return true;
            }
            String url = conn.getMetaData() == null ? null : conn.getMetaData().getURL();
            if (!StringUtils.hasText(url)) {
                return true;
            }
            return url.toLowerCase(Locale.ROOT).startsWith("jdbc:postgresql:");
        } catch (SQLException ex) {
            return true;
        }
    }

    private int jdbcTypeFor(String sqlType) {
        return switch (sqlType) {
            case "BIGINT" -> Types.BIGINT;
            case "INTEGER" -> Types.INTEGER;
            case "DOUBLE PRECISION" -> Types.DOUBLE;
            case "NUMERIC" -> Types.NUMERIC;
            case "BOOLEAN" -> Types.BOOLEAN;
            case "DATE" -> Types.DATE;
            case "TIMESTAMPTZ" -> Types.TIMESTAMP_WITH_TIMEZONE;
            case "JSONB" -> Types.OTHER;
            default -> Types.VARCHAR;
        };
    }

    private Timestamp parseTimestamp(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return Timestamp.from(Instant.parse(raw));
        } catch (DateTimeParseException ignored) {
            // Try offset/local datetime formats below.
        }
        try {
            return Timestamp.from(OffsetDateTime.parse(raw).toInstant());
        } catch (DateTimeParseException ignored) {
            // Try local datetime below.
        }
        try {
            String normalized = raw.replace(' ', 'T');
            return Timestamp.from(LocalDateTime.parse(normalized).toInstant(ZoneOffset.UTC));
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private long countAffected(int[] results) {
        if (results == null) {
            return 0L;
        }
        long count = 0L;
        for (int r : results) {
            if (r > 0) {
                count += r;
            } else if (r == Statement.SUCCESS_NO_INFO) {
                count++;
            }
        }
        return count;
    }

    private static String quote(String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }
}
