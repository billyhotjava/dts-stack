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
import java.util.regex.Pattern;

/** Frozen physical destination for a source-managed file; never invents a model version. */
final class ManagedFileTargetBinding {
    static final String KEY = "fileWriteBinding";
    static final String RECREATE_MODE = "FILE_RECREATE";
    private static final Pattern BOUNDED_VARCHAR = Pattern.compile("varchar\\(([1-9][0-9]*)\\)");

    private ManagedFileTargetBinding() {}

    static boolean candidate(IngestionTask task) {
        if (task == null || ModelTargetGuard.isBound(task) || !"full_refresh".equalsIgnoreCase(task.getSyncMode())
            || task.getSourceConfig() == null) return false;
        String mode = task.getSourceConfig().path("_fileLanding").path("landingMode").asText().trim();
        return "create_new".equals(mode) || "recreate_existing".equals(mode);
    }

    static boolean isRecreate(JsonNode binding) {
        return binding != null && RECREATE_MODE.equals(binding.path("mode").asText());
    }

    static JsonNode get(IngestionExecution execution) {
        return execution == null ? null : from(execution.getTargetTables());
    }

    static JsonNode from(JsonNode tables) {
        if (tables == null || !tables.isArray() || tables.size() != 1) return null;
        JsonNode binding = tables.get(0).path(KEY);
        return binding.isObject() && binding.path("schemaVersion").asInt() == 1 ? binding : null;
    }

    static void capture(Connection connection, boolean reuseExistingFileTarget, IngestionExecution execution, String dataSourceId,
        String schema, String table, Map<String, String> expectedTypes) throws SQLException {
        String target = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(table);
        var names = new java.util.HashSet<String>();
        try (var statement = connection.prepareStatement(
            "SELECT a.attname,format_type(a.atttypid,a.atttypmod) FROM pg_attribute a "
                + "WHERE a.attrelid=?::regclass AND a.attnum>0 AND NOT a.attisdropped")) {
            statement.setQueryTimeout(10);
            statement.setString(1, target);
            try (var columns = statement.executeQuery()) {
                while (columns.next()) {
                    String name = columns.getString(1);
                    names.add(name);
                    String expected = expectedTypes.get(name);
                    String actual = columns.getString(2);
                    if (expected != null && !matchesType(name, expected, actual, reuseExistingFileTarget)) {
                        throw new IllegalStateException("FILE_TARGET_SCHEMA_MISMATCH：已有目标字段 " + name
                            + " 的类型为 " + actual + "，接入要求 " + expected + "，请先调整结构或新建目标表");
                    }
                }
            }
        }
        if (!names.containsAll(java.util.List.of(DtsOdsTechnicalColumns.TASK_ID, DtsOdsTechnicalColumns.EXECUTION_ID)))
            throw new IllegalStateException(ModelFileBatch.MISSING_COLUMNS);
        freeze(execution, physicalBinding(connection, dataSourceId, schema, table));
    }

    static void captureRecreate(Connection connection, IngestionExecution execution, String dataSourceId, String schema,
        String table, Map<String, String> columns, boolean autoId, Map<String, String> comments) throws SQLException {
        ObjectNode binding = physicalBinding(connection, dataSourceId, schema, table)
            .put("mode", RECREATE_MODE)
            .put("recreateAutoId", autoId);
        ArrayNode recreateColumns = binding.putArray("recreateColumns");
        columns.forEach((name, type) -> recreateColumns.addObject().put("name", name).put("type", type));
        ObjectNode recreateComments = binding.putObject("recreateComments");
        comments.forEach(recreateComments::put);
        freeze(execution, binding);
    }

    private static ObjectNode physicalBinding(Connection connection, String dataSourceId, String schema, String table)
        throws SQLException {
        UUID.fromString(dataSourceId);
        String target = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(table);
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
        return binding;
    }

    private static void freeze(IngestionExecution execution, ObjectNode binding) {
        JsonNode frozen = get(execution);
        if (frozen != null) {
            for (String key : new String[]{"dataSourceId", "databaseName", "schemaName", "tableName", "objectId",
                "schemaFingerprint", "mode", "recreateAutoId", "recreateColumns", "recreateComments"})
                if (!frozen.path(key).equals(binding.path(key))) throw new IllegalStateException("FILE_TARGET_BINDING_CHANGED");
            binding.put("bindingId", frozen.path("bindingId").asText());
        }
        ArrayNode targets = execution.getTargetTables() != null && execution.getTargetTables().isArray()
            ? execution.getTargetTables().deepCopy() : JsonNodeFactory.instance.arrayNode();
        if (targets.isEmpty()) targets.addObject().put("role", "target").put("name", binding.path("tableName").asText())
            .put("qualifiedName", binding.path("schemaName").asText() + "." + binding.path("tableName").asText())
            .put("dataSourceId", binding.path("dataSourceId").asText());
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

    private static boolean matchesType(String name, String expectedType, String actualType, boolean reuseExistingFileTarget) {
        String expected = canonicalType(expectedType);
        String actual = canonicalType(actualType);
        if (expected.equals(actual)) return true;
        boolean technical = DtsOdsTechnicalColumns.isTechnicalColumn(name);
        if (!technical && !reuseExistingFileTarget) return false;
        int expectedCapacity = stringCapacity(expected);
        int actualCapacity = stringCapacity(actual);
        // Business values are validated by the strict file writer against a staging copy of the target.
        return expectedCapacity > 0 && actualCapacity > 0 && (!technical || actualCapacity >= expectedCapacity);
    }

    private static int stringCapacity(String type) {
        if ("text".equals(type) || "varchar".equals(type)) return Integer.MAX_VALUE;
        var bounded = BOUNDED_VARCHAR.matcher(type);
        return bounded.matches() ? Integer.parseInt(bounded.group(1)) : 0;
    }

    private static String canonicalType(String type) {
        return type.toLowerCase(java.util.Locale.ROOT).replace("character varying", "varchar")
            .replace("timestamp without time zone", "timestamp").replace("timestamp with time zone", "timestamptz")
            .replace("time without time zone", "time").replace("numeric", "decimal").replaceAll("\\s+", "");
    }
}
