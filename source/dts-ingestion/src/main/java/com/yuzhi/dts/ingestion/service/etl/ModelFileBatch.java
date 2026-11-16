package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A managed file batch committed into a model table that several tasks may write. The staged rows get
 * the task, execution, batch and file identity, and only rows of the same task are replaced: all of
 * them for {@link FileLoadMode#REPLACE}, those of the same file for {@link FileLoadMode#APPEND}.
 */
record ModelFileBatch(
    String taskId,
    String executionId,
    String batchId,
    String fileHash,
    String sourceFile,
    String sourceSheet,
    long rowOffset,
    FileLoadMode mode
) {
    static final String MISSING_COLUMNS =
        "MODEL_REFRESH_TECHNICAL_COLUMNS_MISSING：模型表缺少平台技术字段，无法只替换本任务的数据，原数据已保留";
    private static final Set<String> IDENTITY_COLUMNS = Set.of(
        DtsOdsTechnicalColumns.TASK_ID,
        DtsOdsTechnicalColumns.EXECUTION_ID,
        DtsOdsTechnicalColumns.BATCH_ID,
        DtsOdsTechnicalColumns.FILE_HASH,
        DtsOdsTechnicalColumns.SOURCE_FILE,
        DtsOdsTechnicalColumns.SOURCE_SHEET
    );

    /** The batch of a managed file task, or null for any other source. */
    static ModelFileBatch of(IngestionTask task, IngestionExecution execution) {
        JsonNode source = task == null ? null : task.getSourceConfig();
        if (source == null || !source.path("_fileLanding").isObject()) {
            return null;
        }
        if (task.getId() == null || execution == null || execution.getId() == null) {
            throw new IllegalStateException("MODEL_REFRESH_TASK_REQUIRED");
        }
        if (FileLoadMode.of(source) == FileLoadMode.APPEND && !hasText(text(source, "_fileHash")))
            throw new IllegalStateException("FILE_BATCH_HASH_REQUIRED：追加文件缺少原始摘要，请重新上传后执行");
        return new ModelFileBatch(
            task.getId().toString(),
            execution.getId().toString(),
            execution.getBatchId(),
            text(source, "_fileHash"),
            text(source, "_originalName"),
            text(source, "_sheetName"),
            rowOffset(source),
            FileLoadMode.of(source)
        );
    }

    /**
     * Deletes the rows this batch supersedes and copies the staged rows with the batch identity filled
     * in. {@code columns} maps every writable target column, in table order, to its SQL type.
     */
    int write(Connection connection, String target, String stage, Map<String, String> columns) throws SQLException {
        return write(connection, target, stage, columns, false);
    }

    int write(Connection connection, String target, String stage, Map<String, String> columns, boolean autoId) throws SQLException {
        return write(connection, target, stage, columns, autoId, null, null);
    }

    int write(Connection connection, String target, String stage, Map<String, String> columns, boolean autoId,
              FileBatchScope scope, IngestionExecution execution) throws SQLException {
        if (mode == FileLoadMode.REPLACE_SCOPE && scope == null)
            throw new IllegalStateException("FILE_SCOPE_CONFIRMATION_REQUIRED");
        if (scope != null && execution == null) throw new IllegalStateException("FILE_SCOPE_EXECUTION_REQUIRED");
        if (!columns.containsKey(DtsOdsTechnicalColumns.TASK_ID) || !columns.containsKey(DtsOdsTechnicalColumns.EXECUTION_ID)) {
            throw new IllegalStateException(MISSING_COLUMNS);
        }
        boolean verifiedRows = execution != null && execution.getFileSourceSnapshot() != null
            && execution.getFileSourceSnapshot().path("version").asInt() == 1
            && execution.getFileSourceSnapshot().path("positionVerified").asBoolean();
        if (verifiedRows) {
            if (!columns.containsKey(DtsOdsTechnicalColumns.ROW_NUMBER)) throw new IllegalStateException(MISSING_COLUMNS);
            String row = quote(DtsOdsTechnicalColumns.ROW_NUMBER);
            try (var statement = connection.createStatement()) {
                statement.setQueryTimeout(10);
                try (var counts = statement.executeQuery("SELECT count(*),count(" + row + "),count(DISTINCT " + row
                    + "),coalesce(min(" + row + "),1),coalesce(max(" + row + "),1) FROM " + stage)) {
                    counts.next();
                    if (counts.getLong(1) != counts.getLong(2) || counts.getLong(1) != counts.getLong(3)
                        || counts.getLong(4) < 1 || counts.getLong(5) > FileParsingLimits.MAX_ROWS + 1)
                        throw new IllegalStateException("FILE_SOURCE_ROW_REFERENCE_INVALID：本次来源行号不完整或重复，原有效批次已保留");
                }
            }
        }
        boolean sameFileOnly = mode == FileLoadMode.APPEND;
        if (sameFileOnly && !columns.containsKey(DtsOdsTechnicalColumns.FILE_HASH)) {
            throw new IllegalStateException(MISSING_COLUMNS);
        }
        if (scope != null) {
            if (!columns.containsKey(DtsOdsTechnicalColumns.BATCH_ID))
                throw new IllegalStateException(MISSING_COLUMNS);
            FileScopeLedger.deleteSuperseded(connection, target, this, scope, execution.getEffectiveConfigChecksum());
        } else {
            FileScopeLedger.preflight(connection, target, Long.valueOf(taskId), null, fileHash, null);
        }
        if (scope == null && (!sameFileOnly || hasText(fileHash))) {
            String delete = "DELETE FROM " + target + " WHERE CAST(" + quote(DtsOdsTechnicalColumns.TASK_ID) + " AS text) = ?"
                + (sameFileOnly ? " AND CAST(" + quote(DtsOdsTechnicalColumns.FILE_HASH) + " AS text) = ?" : "");
            try (PreparedStatement statement = connection.prepareStatement(delete)) {
                statement.setString(1, taskId);
                if (sameFileOnly) statement.setString(2, fileHash);
                statement.executeUpdate();
            }
        }
        List<String> names = new ArrayList<>();
        List<String> values = new ArrayList<>();
        List<String> parameters = new ArrayList<>();
        for (Map.Entry<String, String> column : columns.entrySet()) {
            String name = column.getKey();
            if (autoId && "id".equalsIgnoreCase(name)) continue; // Target assigns IDs after scoped deletion; staged IDs may collide with other tasks.
            String quoted = quote(name);
            String type = column.getValue();
            names.add(quoted);
            String constant = identity(name);
            if (constant != null) {
                values.add("CAST(? AS " + type + ")");
                parameters.add(constant);
            } else if (DtsOdsTechnicalColumns.IMPORT_TIME.equals(name)) {
                values.add("COALESCE(s." + quoted + ", CAST(CURRENT_TIMESTAMP AS " + type + "))");
            } else if (DtsOdsTechnicalColumns.ROW_NUMBER.equals(name)) {
                values.add(verifiedRows ? "s." + quoted :
                    "COALESCE(s." + quoted + ", CAST(row_number() OVER (ORDER BY s.ctid) + " + rowOffset + " AS " + type + "))");
            } else {
                values.add("s." + quoted);
            }
        }
        String insert = "INSERT INTO " + target + " (" + String.join(",", names) + ") OVERRIDING SYSTEM VALUE SELECT "
            + String.join(",", values) + " FROM " + stage + " s";
        try (PreparedStatement statement = connection.prepareStatement(insert)) {
            for (int index = 0; index < parameters.size(); index++) {
                statement.setString(index + 1, parameters.get(index));
            }
            int inserted = statement.executeUpdate();
            if (scope != null) FileScopeLedger.record(connection, target, this, scope, execution, inserted);
            return inserted;
        }
    }

    private String identity(String column) {
        if (!IDENTITY_COLUMNS.contains(column)) return null;
        return switch (column) {
            case DtsOdsTechnicalColumns.TASK_ID -> taskId;
            case DtsOdsTechnicalColumns.EXECUTION_ID -> executionId;
            case DtsOdsTechnicalColumns.BATCH_ID -> batchId;
            case DtsOdsTechnicalColumns.FILE_HASH -> fileHash;
            case DtsOdsTechnicalColumns.SOURCE_FILE -> sourceFile;
            default -> sourceSheet;
        };
    }

    private static String quote(String identifier) {
        return AtomicModelRefreshPlan.quote(identifier);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String text(JsonNode source, String field) {
        JsonNode value = source.path(field);
        return value.isValueNode() && !value.isNull() && hasText(value.asText()) ? value.asText().trim() : null;
    }

    private static long rowOffset(JsonNode source) {
        JsonNode offset = source.path("_rowNumberOffset");
        if (offset.isNumber()) return Math.max(offset.asLong(), 0);
        if (offset.isTextual()) {
            try {
                return Math.max(Long.parseLong(offset.asText().trim()), 0);
            } catch (NumberFormatException ignored) {
                // Managed files keep their header row.
            }
        }
        return 1;
    }
}
