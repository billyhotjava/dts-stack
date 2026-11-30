package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Target table policy guard.
 *
 * <p>For unbound tasks (all new tasks under F2/S14), rejects system/internal tables locally and
 * checks dts-platform read-only to reject model-derived tables (DWD/DWS/ADS/dim/stg). When
 * dts-platform is unreachable, ingestion is NOT blocked: existing tables accept DML without DDL
 * mutations and new tables may be created normally.</p>
 *
 * <p>Read-only validation for legacy {@code modelTarget} bindings is retained during the upgrade
 * transition until F3/S16/T03 migration completes.</p>
 */
@Service
public class ModelTargetGuard {
    private final PlatformInfraClient platform;

    public ModelTargetGuard(PlatformInfraClient platform) {
        this.platform = platform;
    }

    public record UnboundTargetPolicy(
        boolean allowed,
        boolean structureMutationAllowed,
        boolean platformReachable
    ) {}

    public record TargetRef(String schema, String table) {}

    public static boolean isBound(IngestionTask task) {
        return task != null
            && task.getDestinationConfig() != null
            && task.getDestinationConfig().hasNonNull("modelTarget")
            && task.getDestinationConfig().get("modelTarget").isObject();
    }

    public static boolean isBound(Map<String, Object> writer) {
        return writer != null && writer.get("modelTarget") instanceof Map<?, ?>;
    }

    /**
     * Checks whether an unbound ingestion task may write to {@code schema.table}.
     * Rejects system/internal tables locally and MODEL_DERIVED tables via dts-platform.
     * When dts-platform is unreachable, allows data writes without structure mutation on existing tables.
     */
    public UnboundTargetPolicy checkUnboundTarget(
        IngestionTask task,
        Connection connection,
        String schema,
        String table
    ) throws Exception {
        String effectiveSchema = IngestionTargetResolver.normalizeIdentifier(schema, IngestionTargetResolver.DEFAULT_SCHEMA);
        String normalizedTable = IngestionTargetResolver.normalizeIdentifier(table, table);
        if (!StringUtils.hasText(normalizedTable)) {
            throw failure("MODEL_INGESTION_TARGET_IDENTITY_REQUIRED");
        }
        IngestionTargetResolver.requireNotSystemOrInternal(effectiveSchema, normalizedTable);
        if (isBound(task)) {
            return new UnboundTargetPolicy(true, false, true);
        }
        if (platform == null) {
            return new UnboundTargetPolicy(true, true, true);
        }
        String database = connection == null ? null : connection.getCatalog();
        if (!StringUtils.hasText(database)) {
            database = "default";
        }
        UUID dataSourceId = extractDataSourceUuid(task);
        PlatformInfraClient.TargetStructurePolicyResult result = platform.inspectTargetStructurePolicy(
            dataSourceId,
            List.of(new PlatformInfraClient.TargetPolicyQuery(database, effectiveSchema, normalizedTable)),
            task == null ? null : task.getId()
        );
        if (result == null) {
            return new UnboundTargetPolicy(true, true, true);
        }
        if (!result.platformReachable()) {
            return new UnboundTargetPolicy(true, false, false);
        }
        PlatformInfraClient.TargetStructurePolicyItem item = result.find(effectiveSchema, normalizedTable);
        if (item != null && item.isModelDerived()) {
            throw new IllegalStateException(IngestionTargetResolver.forbiddenDerivedReason(effectiveSchema, normalizedTable));
        }
        return new UnboundTargetPolicy(true, true, true);
    }

    public void requireUnboundAllowed(IngestionTask task, Connection connection, String schema, String table) throws Exception {
        checkUnboundTarget(task, connection, schema, table);
    }

    /**
     * Batch-validates multiple unbound PostgreSQL targets using one policy lookup per batch
     * instead of N sequential HTTP calls to dts-platform.
     */
    public void requireUnboundAllowedBatch(IngestionTask task, Connection connection, List<TargetRef> targetRefs) throws Exception {
        if (targetRefs == null || targetRefs.isEmpty()) {
            return;
        }
        List<TargetRef> normalized = new java.util.ArrayList<>(targetRefs.size());
        Set<String> seen = new HashSet<>();
        for (TargetRef ref : targetRefs) {
            String effectiveSchema = IngestionTargetResolver.normalizeIdentifier(
                ref == null ? null : ref.schema(),
                IngestionTargetResolver.DEFAULT_SCHEMA
            );
            String normalizedTable = IngestionTargetResolver.normalizeIdentifier(
                ref == null ? null : ref.table(),
                ref == null ? null : ref.table()
            );
            if (!StringUtils.hasText(normalizedTable)) {
                throw failure("MODEL_INGESTION_TARGET_IDENTITY_REQUIRED");
            }
            IngestionTargetResolver.requireNotSystemOrInternal(effectiveSchema, normalizedTable);
            if (seen.add(effectiveSchema + "." + normalizedTable)) {
                normalized.add(new TargetRef(effectiveSchema, normalizedTable));
            }
        }
        if (isBound(task) || platform == null || normalized.isEmpty()) {
            return;
        }
        String database = connection == null ? null : connection.getCatalog();
        if (!StringUtils.hasText(database)) {
            database = "default";
        }
        UUID dataSourceId = extractDataSourceUuid(task);
        List<PlatformInfraClient.TargetPolicyQuery> queries = new java.util.ArrayList<>(normalized.size());
        for (TargetRef ref : normalized) {
            queries.add(new PlatformInfraClient.TargetPolicyQuery(database, ref.schema(), ref.table()));
        }
        PlatformInfraClient.TargetStructurePolicyResult result = platform.inspectTargetStructurePolicy(
            dataSourceId,
            queries,
            task == null ? null : task.getId()
        );
        if (result == null || !result.platformReachable()) {
            return;
        }
        for (TargetRef ref : normalized) {
            PlatformInfraClient.TargetStructurePolicyItem item = result.find(ref.schema(), ref.table());
            if (item != null && item.isModelDerived()) {
                throw new IllegalStateException(IngestionTargetResolver.forbiddenDerivedReason(ref.schema(), ref.table()));
            }
        }
    }

    private static UUID extractDataSourceUuid(IngestionTask task) {
        if (task == null || task.getDestinationConfig() == null) {
            return null;
        }
        for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
            JsonNode node = task.getDestinationConfig().get(key);
            if (node != null && node.isTextual() && StringUtils.hasText(node.asText())) {
                try {
                    return UUID.fromString(node.asText().trim());
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    public void validate(
        IngestionTask task,
        Connection connection,
        String schema,
        String table,
        List<JdbcMetadataService.ColumnMeta> writtenColumns
    ) throws Exception {
        JsonNode target = task.getDestinationConfig().get("modelTarget");
        if (target == null || !target.isObject()) throw failure("MODEL_INGESTION_TARGET_INVALID");
        platform.validateModelIngestionTarget(target);
        String sourceId = null;
        for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
            if (task.getDestinationConfig().hasNonNull(key)) {
                sourceId = task.getDestinationConfig().path(key).asText();
                break;
            }
        }
        if (!Objects.equals(sourceId, target.path("dataSourceId").asText())
            || !Objects.equals(schema, target.path("schemaName").asText())
            || !Objects.equals(table, target.path("tableName").asText())
            || !Objects.equals(connection.getCatalog(), target.path("databaseName").asText())) {
            throw failure("MODEL_INGESTION_TARGET_IDENTITY_MISMATCH");
        }
        validateColumns(
            connection,
            schema,
            table,
            target.hasNonNull("objectId") ? target.path("objectId").asLong() : null,
            target,
            writtenColumns
        );
    }

    void validateColumns(
        Connection connection,
        String schema,
        String table,
        Long oid,
        JsonNode target,
        List<JdbcMetadataService.ColumnMeta> writtenColumns
    ) throws Exception {
        Map<String, ActualColumn> actual = new HashMap<>();
        try (var query = connection.prepareStatement("""
            select c.oid::bigint as object_id, a.attname, pg_catalog.format_type(a.atttypid, a.atttypmod) as physical_type,
                   a.attnotnull, a.atthasdef or a.attidentity <> '' as has_default
              from pg_catalog.pg_attribute a
              join pg_catalog.pg_class c on c.oid=a.attrelid
              join pg_catalog.pg_namespace n on n.oid=c.relnamespace
             where n.nspname=? and c.relname=? and c.relkind='r' and a.attnum>0 and not a.attisdropped
            """)) {
            query.setString(1, schema);
            query.setString(2, table);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    if (oid != null && oid != rows.getLong("object_id")) {
                        throw failure("MODEL_INGESTION_TARGET_PHYSICAL_OBJECT_CHANGED");
                    }
                    actual.put(
                        rows.getString("attname"),
                        new ActualColumn(rows.getString("physical_type"), !rows.getBoolean("attnotnull"), rows.getBoolean("has_default"))
                    );
                }
            }
        }
        if (actual.isEmpty()) throw failure("MODEL_INGESTION_TARGET_NOT_MATERIALIZED");
        if (target != null) {
            Set<String> keys = new HashSet<>();
            try (var rows = connection.getMetaData().getPrimaryKeys(null, schema, table)) {
                while (rows.next()) keys.add(rows.getString("COLUMN_NAME"));
            }
            Set<String> declaredKeys = new HashSet<>();
            for (JsonNode column : target.path("columns")) {
                String name = column.path("name").asText();
                if (column.path("primaryKey").asBoolean()) declaredKeys.add(name);
                if (oid != null) continue;
                ActualColumn current = actual.get(name);
                if (current == null
                    || !type(current.type()).equals(type(column.path("dataType").asText()))
                    || current.nullable() != column.path("nullable").asBoolean()) {
                    throw failure("MODEL_INGESTION_TARGET_STRUCTURE_DRIFT: " + name);
                }
            }
            if (!declaredKeys.equals(keys)) throw failure("MODEL_INGESTION_TARGET_STRUCTURE_DRIFT");
        }
        Set<String> written = new HashSet<>();
        for (var column : writtenColumns) {
            written.add(column.name());
            ActualColumn destination = actual.get(column.name());
            if (destination == null || !compatible(column, destination.type())) {
                throw failure("MODEL_INGESTION_FIELD_MISMATCH: " + column.name());
            }
        }
        for (var column : actual.entrySet()) {
            if (!column.getValue().nullable() && !column.getValue().hasDefault() && !written.contains(column.getKey())) {
                throw failure("MODEL_INGESTION_REQUIRED_FIELD_MISSING: " + column.getKey());
            }
        }
    }

    static String type(String value) {
        return value.toLowerCase(Locale.ROOT)
            .replace("character varying", "varchar")
            .replace("timestamp without time zone", "timestamp")
            .replace("timestamp with time zone", "timestamptz")
            .replace("decimal", "numeric")
            .replace("int8", "bigint")
            .replace("int4", "integer")
            .replace("int2", "smallint")
            .replaceAll("\\s+", "");
    }

    static boolean compatible(JdbcMetadataService.ColumnMeta source, String targetType) {
        String target = type(targetType);
        return switch (source.jdbcType()) {
            case java.sql.Types.BIGINT -> target.equals("bigint");
            case java.sql.Types.INTEGER -> target.equals("integer") || target.equals("bigint");
            case java.sql.Types.SMALLINT, java.sql.Types.TINYINT -> Set.of("smallint", "integer", "bigint").contains(target);
            case java.sql.Types.BOOLEAN, java.sql.Types.BIT -> target.equals("boolean");
            case java.sql.Types.DATE -> target.equals("date");
            case java.sql.Types.TIMESTAMP -> target.equals("timestamp");
            case java.sql.Types.TIMESTAMP_WITH_TIMEZONE -> target.equals("timestamptz");
            case java.sql.Types.VARCHAR, java.sql.Types.LONGVARCHAR, java.sql.Types.NVARCHAR, java.sql.Types.CHAR ->
                target.equals("text") || target.equals("varchar")
                    || (target.matches("varchar\\([0-9]+\\)") && source.columnSize() != null
                        && source.columnSize() <= Integer.parseInt(target.substring(8, target.length() - 1)));
            case java.sql.Types.NUMERIC, java.sql.Types.DECIMAL -> target.equals("numeric")
                || (source.columnSize() != null && source.decimalDigits() != null
                    && target.equals("numeric(" + source.columnSize() + "," + source.decimalDigits() + ")"));
            case java.sql.Types.REAL -> target.equals("real") || target.equals("doubleprecision");
            case java.sql.Types.DOUBLE, java.sql.Types.FLOAT -> target.equals("doubleprecision");
            default -> type(source.typeName()).equals(target);
        };
    }

    private static IllegalStateException failure(String code) {
        return new IllegalStateException(code + "：请核对模型版本、目标身份及字段映射；接入不会修改模型表结构");
    }

    private record ActualColumn(String type, boolean nullable, boolean hasDefault) {}
}
