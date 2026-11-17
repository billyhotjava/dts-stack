package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

/** Frozen physical destination for a source-managed file; never invents a model version. */
final class ManagedFileTargetBinding {
    static final String KEY = "fileWriteBinding";

    private ManagedFileTargetBinding() {}

    static boolean candidate(IngestionTask task) {
        return task != null && !ModelTargetGuard.isBound(task) && "full_refresh".equalsIgnoreCase(task.getSyncMode())
            && task.getSourceConfig() != null
            && "create_new".equals(task.getSourceConfig().path("_fileLanding").path("landingMode").asText());
    }

    static JsonNode get(IngestionExecution execution) {
        return execution == null ? null : from(execution.getTargetTables());
    }

    static JsonNode from(JsonNode tables) {
        if (tables == null || !tables.isArray() || tables.size() != 1) return null;
        JsonNode binding = tables.get(0).path(KEY);
        return binding.isObject() && binding.path("schemaVersion").asInt() == 1 ? binding : null;
    }

    static void capture(Connection connection, IngestionTask task, IngestionExecution execution, String dataSourceId,
        String schema, String table, Map<String, String> expectedTypes) throws SQLException {
        UUID.fromString(dataSourceId);
        String target = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(table);
        try (var statement = connection.prepareStatement(
            "SELECT a.attname,format_type(a.atttypid,a.atttypmod) FROM pg_attribute a "
                + "WHERE a.attrelid=?::regclass AND a.attnum>0 AND NOT a.attisdropped")) {
            statement.setQueryTimeout(10);
            statement.setString(1, target);
            try (var columns = statement.executeQuery()) {
                while (columns.next()) {
                    String expected = expectedTypes.get(columns.getString(1));
                    if (expected != null && !canonicalType(expected).equals(canonicalType(columns.getString(2))))
                        throw new IllegalStateException("FILE_TARGET_SCHEMA_MISMATCH：已有目标字段类型不同，请先调整结构或新建目标表");
                }
            }
        }
        // Unknown historical ownership cannot be guessed from the table name or task's current configuration.
        try (var statement = connection.createStatement()) {
            statement.setQueryTimeout(10);
            try (var row = statement.executeQuery("SELECT EXISTS(SELECT 1 FROM " + target + " WHERE "
                + AtomicModelRefreshPlan.quote(DtsOdsTechnicalColumns.TASK_ID) + " IS NULL)")) {
                row.next();
                if (row.getBoolean(1))
                    throw new IllegalStateException("FILE_TARGET_LEGACY_OWNERSHIP_REQUIRED：目标存在未标识归属的历史数据，请先核对或新建目标表");
            }
        }
        ObjectNode binding = JsonNodeFactory.instance.objectNode()
            .put("schemaVersion", 1).put("ownership", "SOURCE_MANAGED")
            .put("dataSourceId", dataSourceId).put("databaseName", connection.getCatalog())
            .put("schemaName", schema).put("tableName", table)
            .put("bindingId", UUID.randomUUID().toString());
        try (var statement = connection.prepareStatement("SELECT ?::regclass::oid::bigint")) {
            statement.setQueryTimeout(10); statement.setString(1, target);
            try (var row = statement.executeQuery()) { row.next(); binding.put("objectId", row.getLong(1)); }
        }
        binding.put("schemaFingerprint", fingerprint(connection, target));
        JsonNode frozen = get(execution);
        if (frozen != null) {
            for (String key : new String[]{"dataSourceId","databaseName","schemaName","tableName","objectId","schemaFingerprint"})
                if (!frozen.path(key).equals(binding.path(key))) throw new IllegalStateException("FILE_TARGET_BINDING_CHANGED");
            binding.put("bindingId", frozen.path("bindingId").asText());
        }
        ArrayNode targets = execution.getTargetTables() != null && execution.getTargetTables().isArray()
            ? execution.getTargetTables().deepCopy() : JsonNodeFactory.instance.arrayNode();
        if (targets.isEmpty()) targets.addObject().put("role", "target").put("name", table)
            .put("qualifiedName", schema + "." + table).put("dataSourceId", dataSourceId);
        if (targets.size() != 1 || !targets.get(0).isObject()) throw new IllegalStateException("FILE_SINGLE_TARGET_REQUIRED");
        ((ObjectNode) targets.get(0)).set(KEY, binding);
        execution.setTargetTables(targets);
    }

    static String fingerprint(Connection connection, String target) throws SQLException {
        try (var statement = connection.prepareStatement("""
            SELECT md5(string_agg(a.attname||':'||a.atttypid||':'||a.atttypmod||':'||a.attnotnull||':'
                ||a.attidentity::text||':'||a.attgenerated::text||':'||coalesce(pg_get_expr(d.adbin,d.adrelid),''),'|' ORDER BY a.attnum))
            FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
            WHERE a.attrelid=?::regclass AND a.attnum>0 AND NOT a.attisdropped
            """)) {
            statement.setQueryTimeout(10); statement.setString(1, target);
            try (var row = statement.executeQuery()) {
                row.next();
                String fingerprint = row.getString(1);
                if (fingerprint == null) throw new IllegalStateException("FILE_TARGET_SCHEMA_UNAVAILABLE");
                return fingerprint;
            }
        }
    }

    private static String canonicalType(String type) {
        return type.toLowerCase(java.util.Locale.ROOT).replace("character varying", "varchar")
            .replace("timestamp without time zone", "timestamp").replace("timestamp with time zone", "timestamptz")
            .replace("time without time zone", "time").replace("numeric", "decimal").replaceAll("\\s+", "");
    }
}
