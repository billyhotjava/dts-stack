package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Frozen physical destination for a shared-table database full_refresh execution.
 * Routes writes through an isolated staging table and atomically replaces only this task's rows
 * ({@code WHERE "_dts_task_id" = ?}) in a single transaction.
 */
final class SharedDatabaseTargetBinding {
    static final String KEY = "dbWriteBinding";

    private SharedDatabaseTargetBinding() {}

    static boolean candidate(IngestionTask task) {
        if (task == null || ModelTargetGuard.isBound(task)) {
            return false;
        }
        if (!"full_refresh".equalsIgnoreCase(task.getSyncMode())) {
            return false;
        }
        if (ApiConnectorTypes.isApiSourceType(task.getSourceType())) {
            return false;
        }
        return task.getSourceConfig() == null || !task.getSourceConfig().path("_fileLanding").isObject();
    }

    static boolean hasAny(IngestionExecution execution) {
        return !list(execution).isEmpty();
    }

    static List<JsonNode> list(IngestionExecution execution) {
        return execution == null ? List.of() : listFrom(execution.getTargetTables());
    }

    static List<JsonNode> listFrom(JsonNode tables) {
        if (tables == null || !tables.isArray()) {
            return List.of();
        }
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode entry : tables) {
            if (entry != null && entry.isObject()) {
                JsonNode binding = entry.path(KEY);
                if (binding.isObject() && binding.path("schemaVersion").asInt() == 1) {
                    result.add(binding);
                }
            }
        }
        return result;
    }

    static JsonNode findByStage(IngestionExecution execution, String schema, String stageTable) {
        for (JsonNode binding : list(execution)) {
            String expectedStage = binding.hasNonNull("stageTableName")
                ? binding.path("stageTableName").asText()
                : AtomicModelRefreshPlan.stageName(execution.getId());
            if (schema.equals(binding.path("schemaName").asText()) && stageTable.equals(expectedStage)) {
                return binding;
            }
        }
        return null;
    }

    static void capture(
        Connection connection,
        IngestionTask task,
        IngestionExecution execution,
        String dataSourceId,
        String schema,
        String table,
        String stageTableName
    ) throws SQLException {
        UUID.fromString(dataSourceId);
        String target = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(table);
        Set<String> names = new LinkedHashSet<>();
        try (var statement = connection.prepareStatement(
            "SELECT a.attname FROM pg_attribute a WHERE a.attrelid=?::regclass AND a.attnum>0 AND NOT a.attisdropped"
        )) {
            statement.setQueryTimeout(10);
            statement.setString(1, target);
            try (var columns = statement.executeQuery()) {
                while (columns.next()) {
                    names.add(columns.getString(1));
                }
            }
        }
        if (!names.containsAll(List.of(DtsOdsTechnicalColumns.TASK_ID, DtsOdsTechnicalColumns.EXECUTION_ID))) {
            throw new IllegalStateException(
                "DB_SHARED_REFRESH_TECHNICAL_COLUMNS_MISSING：共用目标表 "
                    + schema + "." + table
                    + " 缺少 _dts_task_id 或 _dts_execution_id 技术列，无法安全按任务隔离替换"
            );
        }
        ObjectNode binding = JsonNodeFactory.instance.objectNode()
            .put("schemaVersion", 1)
            .put("ownership", "SOURCE_MANAGED")
            .put("mode", "DB_SHARED_FULL_REFRESH")
            .put("dataSourceId", dataSourceId)
            .put("databaseName", connection.getCatalog())
            .put("schemaName", schema)
            .put("tableName", table)
            .put("stageTableName", stageTableName)
            .put("bindingId", UUID.randomUUID().toString());
        try (var statement = connection.prepareStatement("SELECT ?::regclass::oid::bigint")) {
            statement.setQueryTimeout(10);
            statement.setString(1, target);
            try (var row = statement.executeQuery()) {
                row.next();
                binding.put("objectId", row.getLong(1));
            }
        }
        binding.put("schemaFingerprint", ManagedFileTargetBinding.fingerprint(connection, target));

        ArrayNode targets = execution.getTargetTables() != null && execution.getTargetTables().isArray()
            ? execution.getTargetTables().deepCopy()
            : JsonNodeFactory.instance.arrayNode();
        String qualified = schema + "." + table;
        ObjectNode matched = null;
        for (JsonNode entry : targets) {
            if (entry != null && entry.isObject() && qualified.equalsIgnoreCase(entry.path("qualifiedName").asText())) {
                matched = (ObjectNode) entry;
                break;
            }
        }
        if (matched == null) {
            matched = targets.addObject()
                .put("role", "target")
                .put("name", table)
                .put("qualifiedName", qualified)
                .put("dataSourceId", dataSourceId);
        }
        JsonNode frozen = matched.path(KEY);
        if (frozen.isObject() && frozen.path("schemaVersion").asInt() == 1) {
            for (String key : new String[] { "dataSourceId", "databaseName", "schemaName", "tableName", "objectId", "schemaFingerprint" }) {
                if (!frozen.path(key).equals(binding.path(key))) {
                    throw new IllegalStateException("DB_SHARED_TARGET_BINDING_CHANGED");
                }
            }
            binding.put("bindingId", frozen.path("bindingId").asText());
        }
        matched.set(KEY, binding);
        execution.setTargetTables(targets);
    }
}
