package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Only pre-provisioned PostgreSQL tables are eligible. Caller owns the single file transaction. */
final class ResSeriesWriter {
    private static final Map<String, String> COLUMNS = expectedColumns();

    private static Map<String, String> expectedColumns() {
        Map<String, String> columns = new HashMap<>();
        for (String field : ResFileParser.fields()) columns.put(field, "double precision");
        columns.put("time_s", "numeric");
        columns.put("revision_id", "uuid");
        columns.put("source_line", "integer");
        columns.put("_dts_file_id", "character varying(64)");
        columns.put("_dts_file_sha256", "character(64)");
        columns.put("_dts_task_id", "bigint");
        columns.put("_dts_execution_id", "bigint");
        columns.put("_dts_batch_id", "uuid");
        columns.put("_dts_ingested_at", "timestamp with time zone");
        return Map.copyOf(columns);
    }

    static java.util.List<String> checkTable(Connection connection, String table) throws SQLException {
        try (var statement = connection.prepareStatement("""
            SELECT a.attname, format_type(a.atttypid,a.atttypmod), a.attnotnull
              FROM pg_catalog.pg_attribute a JOIN pg_catalog.pg_class t ON t.oid=a.attrelid
             WHERE t.oid=to_regclass(?) AND t.relkind='r' AND a.attnum>0 AND NOT a.attisdropped
               AND obj_description(t.oid,'pg_class')='DTS RES-01 EXCLUSIVE'
               AND has_table_privilege(t.oid,'INSERT') AND has_table_privilege(t.oid,'SELECT')
               AND a.attgenerated='' AND a.attidentity=''
               AND (a.attname <> '_dts_ingested_at' OR a.atthasdef)
               AND (SELECT count(DISTINCT pg_get_constraintdef(c.oid)) FROM pg_constraint c
                     WHERE c.conrelid=t.oid AND c.contype='u' AND pg_get_constraintdef(c.oid)
                       IN ('UNIQUE (revision_id, time_s)','UNIQUE (revision_id, source_line)'))=2
             ORDER BY a.attnum
            """)) {
            statement.setString(1, table);
            Map<String, String> actual = new java.util.LinkedHashMap<>();
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String name = rows.getString(1);
                    if (rows.getBoolean(3) == "_dts_batch_id".equals(name)) throw schemaMismatch();
                    actual.put(name, rows.getString(2));
                }
            }
            if (!actual.equals(COLUMNS)) throw schemaMismatch();
            return java.util.List.copyOf(actual.keySet());
        }
    }

    private static IllegalStateException schemaMismatch() {
        return new IllegalStateException("TARGET_SCHEMA_MISMATCH: 请核对 RES-01 专用表、列类型、唯一约束及读写权限");
    }

    static void checkProfile(ResFileParser.Profile profile, JsonNode config) {
        JsonNode spec = config.path("_resCase");
        if (!profile.templateVersion().equals(spec.path("templateVersion").asText())
            || !profile.dictionaryVersion().equals(spec.path("dictionaryVersion").asText())) {
            throw new IllegalStateException("TEMPLATE_CHANGED: 请重新解析 RES 文件");
        }
        JsonNode coverage = spec.path("coverage");
        if (!"MANUAL".equals(coverage.path("source").asText()) || !coverage.path("confirmed").isBoolean()
            || !coverage.path("confirmed").asBoolean() || !coverage.path("expectedRows").isIntegralNumber()
            || !coverage.path("expectedRows").canConvertToInt() || coverage.path("expectedRows").asInt() != profile.rowCount()
            || profile.rowCount() < 2 || profile.stepMismatchCount() != 0
            || !matchesTime(profile.startTime(), coverage.path("startTimeS").asText())
            || !matchesTime(profile.endTime(), coverage.path("endTimeS").asText())) {
            throw new IllegalStateException("COVERAGE_UNCONFIRMED: 请核对起止时间、0.1 秒步长和预期行数");
        }
        JsonNode columns = config.path("_fileColumns");
        if (!columns.isArray() || columns.size() != profile.channels().size()) throw schemaMismatch();
        for (var c : profile.channels()) {
            if (!c.variable().field().equals(columns.path(c.sourceColumn() - 1).path("name").asText())) throw schemaMismatch();
        }
    }

    private static boolean matchesTime(BigDecimal actual, String value) {
        return value.matches("-?[0-9]{1,16}([.][0-9]{1,12})?") && actual.compareTo(new BigDecimal(value)) == 0;
    }

    static ResFileParser.Profile append(Connection connection, String table, JsonNode config, long taskId,
                                         long executionId, UUID revision, UUID batch, byte[] plain) throws SQLException {
        // Only dictionary identifiers enter SQL. The order is verified again against the decrypted header before commit.
        var fields = new ArrayList<String>();
        config.path("_fileColumns").forEach(column -> fields.add(column.path("name").asText()));
        var expected = ResFileParser.fields();
        if (fields.size() != expected.size() || !fields.containsAll(expected)) throw schemaMismatch();
        int time = fields.indexOf("time_s");
        String sql = "INSERT INTO " + table + " (revision_id,source_line,_dts_file_id,_dts_file_sha256,"
            + "_dts_task_id,_dts_execution_id,_dts_batch_id," + String.join(",", fields) + ") VALUES ("
            + String.join(",", Collections.nCopies(fields.size() + 7, "?")) + ")";
        try (var insert = connection.prepareStatement(sql)) {
            insert.setObject(1, revision);
            insert.setString(3, config.path("_fileId").asText());
            insert.setString(4, config.path("_fileHash").asText());
            insert.setLong(5, taskId);
            insert.setLong(6, executionId);
            insert.setObject(7, batch);
            var result = ResFileParser.<SQLException>parse(plain, "RES", 0, (line, values) -> {
                insert.setInt(2, line);
                for (int i = 0; i < values.length; i++) {
                    if (i == time) insert.setBigDecimal(i + 8, new BigDecimal(values[i]));
                    else insert.setDouble(i + 8, Double.parseDouble(values[i]));
                }
                insert.addBatch();
                if (line % 128 == 0) insert.executeBatch();
            });
            checkProfile(result.profile(), config);
            insert.executeBatch();
            return result.profile();
        }
    }

    static void verify(Connection connection, String table, UUID revision, ResFileParser.Profile profile) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT count(*), min(time_s), max(time_s), min(source_line), "
            + "max(source_line) FROM " + table + " WHERE revision_id=?")) {
            statement.setObject(1, revision);
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != profile.rowCount()
                    || profile.startTime().compareTo(rows.getBigDecimal(2)) != 0
                    || profile.endTime().compareTo(rows.getBigDecimal(3)) != 0
                    || rows.getInt(4) != profile.firstDataLine()
                    || rows.getInt(5) != profile.firstDataLine() + profile.rowCount() - 1) {
                    throw new IllegalStateException("RES_RECONCILIATION_FAILED: 目标行数、时间范围或物理行号不一致");
                }
            }
        }
    }
}
