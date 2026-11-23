package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.util.*;
import java.util.regex.Pattern;

/** Server-generated staging for atomic replacement of model-bound, managed-file, or shared-table database targets. */
final class AtomicModelRefreshPlan {
    private static final Pattern RECREATE_COLUMN_TYPE = Pattern.compile(
        "boolean|integer|bigint|real|double precision|decimal(?:\\([1-9][0-9]*,[0-9]+\\))?|date|time|timestamp(?: with time zone)?"
            + "|bytea|varchar\\([1-9][0-9]*\\)|uuid|jsonb?|text"
    );

    private AtomicModelRefreshPlan() {}

    static boolean required(IngestionTask task) {
        return ModelTargetGuard.isBound(task) && "full_refresh".equalsIgnoreCase(task.getSyncMode())
            && !com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes.isApiSourceType(task.getSourceType());
    }

    static boolean required(IngestionTask task, IngestionExecution execution) {
        return required(task)
            || (ManagedFileTargetBinding.candidate(task) && ManagedFileTargetBinding.get(execution) != null)
            || (SharedDatabaseTargetBinding.candidate(task) && SharedDatabaseTargetBinding.hasAny(execution));
    }

    static String fileMarker(String bindingId, long executionId) {
        return "dts:file-refresh:" + UUID.fromString(bindingId) + ":" + executionId;
    }

    static String sharedDbMarker(String bindingId, long executionId) {
        return "dts:db-refresh:" + UUID.fromString(bindingId) + ":" + executionId;
    }

    static String stageName(long executionId) {
        if (executionId <= 0) throw new IllegalArgumentException("MODEL_REFRESH_EXECUTION_REQUIRED");
        return "_dts_model_refresh_" + executionId;
    }

    static String stageName(long executionId, int index, int total) {
        String base = stageName(executionId);
        return total <= 1 ? base : base + "_" + index;
    }

    static String resolveStageTableName(Map<String, Object> binding, long executionId) {
        Object configured = binding == null ? null : binding.get("stageTableName");
        if (configured instanceof String text && !text.isBlank()) {
            return text.trim();
        }
        return stageName(executionId);
    }

    static String quote(String identifier) {
        if (identifier == null || identifier.isBlank() || identifier.indexOf(0) >= 0) {
            throw new IllegalArgumentException("MODEL_REFRESH_IDENTIFIER_REQUIRED");
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    static String marker(String model, String physicalVersion, long executionId) {
        String safeVersion = (physicalVersion == null || physicalVersion.isBlank() || "null".equalsIgnoreCase(physicalVersion))
            ? "unpinned"
            : UUID.fromString(physicalVersion).toString();
        return "dts:model-refresh:" + UUID.fromString(model) + ":" + safeVersion + ":" + executionId;
    }

    static String preparationSql(Map<String, Object> binding, long executionId) {
        return preparationSql(
            binding,
            executionId,
            stageName(executionId),
            marker(Objects.toString(binding.get("modelSpecId"), null),
                Objects.toString(binding.get("physicalVersion"), null), executionId)
        );
    }

    static String filePreparationSql(Map<String, Object> binding, long executionId) {
        String marker = fileMarker(Objects.toString(binding.get("bindingId"), null), executionId);
        String stageName = stageName(executionId);
        if (ManagedFileTargetBinding.RECREATE_MODE.equals(binding.get("mode"))) {
            if (stageName.equals(binding.get("tableName"))) throw new IllegalArgumentException("MODEL_REFRESH_STAGE_TARGET_COLLISION");
            String stage = quote(Objects.toString(binding.get("schemaName"), null)) + "." + quote(stageName);
            return stagePreparationSql(stage, executionId, marker, recreateStageSql(binding, stage), true);
        }
        return preparationSql(
            binding,
            executionId,
            stageName,
            marker
        );
    }

    static String sharedDbPreparationSql(Map<String, Object> binding, long executionId) {
        return preparationSql(
            binding,
            executionId,
            resolveStageTableName(binding, executionId),
            sharedDbMarker(Objects.toString(binding.get("bindingId"), null), executionId)
        );
    }

    private static String preparationSql(Map<String, Object> binding, long executionId, String stageTableName, String marker) {
        String schema = Objects.toString(binding.get("schemaName"), null);
        String table = Objects.toString(binding.get("tableName"), null);
        String target = quote(schema) + "." + quote(table);
        String stage = quote(schema) + "." + quote(stageTableName);
        if (stage.equals(target)) throw new IllegalArgumentException("MODEL_REFRESH_STAGE_TARGET_COLLISION");
        String createSql = "CREATE TABLE " + stage + " (LIKE " + target
            + " INCLUDING DEFAULTS INCLUDING IDENTITY INCLUDING GENERATED INCLUDING CONSTRAINTS); ";
        return stagePreparationSql(stage, executionId, marker, createSql, false);
    }

    private static String recreateStageSql(Map<String, Object> binding, String stage) {
        if (!(binding.get("recreateColumns") instanceof List<?> configuredColumns) || configuredColumns.isEmpty()
            || !(binding.get("recreateAutoId") instanceof Boolean autoId)
            || !(binding.get("recreateComments") instanceof Map<?, ?> comments)) {
            throw new IllegalStateException("FILE_RECREATE_STAGE_PLAN_REQUIRED：缺少已确认的重建表结构");
        }
        List<String> columns = new ArrayList<>();
        Set<String> names = new HashSet<>();
        StringBuilder commentSql = new StringBuilder();
        if (autoId) {
            names.add("id");
            columns.add(quote("id") + " bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY");
        }
        for (Object rawColumn : configuredColumns) {
            if (!(rawColumn instanceof Map<?, ?> column) || !(column.get("name") instanceof String name)
                || !(column.get("type") instanceof String type) || !RECREATE_COLUMN_TYPE.matcher(type).matches() || !names.add(name)) {
                throw new IllegalStateException("FILE_RECREATE_STAGE_PLAN_INVALID：重建表字段定义无效");
            }
            String identifier = quote(name);
            columns.add(identifier + " " + type);
            if (comments.get(name) instanceof String comment) {
                commentSql.append("COMMENT ON COLUMN ").append(stage).append('.').append(identifier).append(" IS E'")
                    .append(comment.replace("\\", "\\\\").replace("'", "''").replace("\u0000", "")).append("'; ");
            }
        }
        return "CREATE TABLE " + stage + " (" + String.join(", ", columns) + "); " + commentSql;
    }

    private static String stagePreparationSql(String stage, long executionId, String marker, String createSql, boolean restrictAccess) {
        String stageLiteral = "'" + stage.replace("'", "''") + "'";
        String commands = (restrictAccess ? " DECLARE dts_grant record;" : "")
            + " BEGIN IF to_regclass(" + stageLiteral + ") IS NOT NULL THEN "
            + "IF obj_description(to_regclass(" + stageLiteral + "),'pg_class') IS DISTINCT FROM '" + marker
            + "' THEN RAISE EXCEPTION 'MODEL_REFRESH_STAGE_COLLISION'; END IF; TRUNCATE TABLE " + stage
            + "; ELSE " + createSql + "COMMENT ON TABLE " + stage + " IS '" + marker + "'; END IF; "
            + (restrictAccess ? revokeRecreateStageGrants(stageLiteral) : "") + "END; ";
        String tag = "dts_refresh_" + executionId;
        while (commands.contains("$" + tag + "$")) tag += "_";
        String delimiter = "$" + tag + "$";
        return "DO " + delimiter + commands + delimiter;
    }

    private static String revokeRecreateStageGrants(String stageLiteral) {
        return """
            FOR dts_grant IN
                SELECT DISTINCT pg_catalog.format(
                    'REVOKE ALL PRIVILEGES%s ON %s %I.%I FROM %s CASCADE',
                    CASE WHEN grants.column_name IS NULL THEN '' ELSE pg_catalog.format(' (%I)', grants.column_name) END,
                    CASE WHEN c.relkind = 'S' THEN 'SEQUENCE' ELSE 'TABLE' END,
                    n.nspname, c.relname, CASE WHEN grants.grantee = 0 THEN 'PUBLIC' ELSE pg_catalog.format('%I', r.rolname) END
                ) AS statement
                FROM pg_catalog.pg_class c
                JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                CROSS JOIN LATERAL (
                    SELECT acl.grantee, NULL::name AS column_name FROM pg_catalog.aclexplode(c.relacl) acl
                    UNION ALL
                    SELECT acl.grantee, a.attname FROM pg_catalog.pg_attribute a, pg_catalog.aclexplode(a.attacl) acl
                    WHERE a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
                ) grants
                LEFT JOIN pg_catalog.pg_roles r ON r.oid = grants.grantee
                WHERE c.oid IN (pg_catalog.to_regclass(%1$s), pg_catalog.to_regclass(pg_catalog.pg_get_serial_sequence(%1$s, 'id')))
                  AND grants.grantee <> c.relowner
            LOOP
                EXECUTE dts_grant.statement;
            END LOOP;
            """.replace("%1$s", stageLiteral);
    }

    static void configure(Map<String, Object> job, Map<String, Object> binding, Map<String, Object> context) {
        if (context == null || context.get("executionId") == null) return;
        long executionId = Long.parseLong(context.get("executionId").toString());
        configurePrepared(job, binding, executionId, stageName(executionId), preparationSql(binding, executionId));
    }

    static void configureFile(Map<String, Object> job, Map<String, Object> binding, Map<String, Object> context) {
        if (context == null || context.get("executionId") == null) return;
        long executionId = Long.parseLong(context.get("executionId").toString());
        configurePrepared(job, binding, executionId, stageName(executionId), filePreparationSql(binding, executionId));
    }

    @SuppressWarnings("unchecked")
    static void configureSharedDb(Map<String, Object> job, List<Map<String, Object>> bindings, Map<String, Object> context) {
        if (context == null || context.get("executionId") == null || bindings == null || bindings.isEmpty()) return;
        long executionId = Long.parseLong(context.get("executionId").toString());
        Map<String, Map<String, Object>> byQualified = new LinkedHashMap<>();
        for (Map<String, Object> b : bindings) {
            String schema = Objects.toString(b.get("schemaName"), "public");
            String table = Objects.toString(b.get("tableName"), "");
            byQualified.put((schema + "." + table).toLowerCase(Locale.ROOT), b);
            byQualified.putIfAbsent(table.toLowerCase(Locale.ROOT), b);
        }
        Map<String, Object> body = (Map<String, Object>) job.get("job");
        List<Map<String, Object>> contents = (List<Map<String, Object>>) body.get("content");
        for (Map<String, Object> item : contents) {
            Map<String, Object> writer = (Map<String, Object>) item.get("writer");
            if (writer == null || !"postgresqlwriter".equals(writer.get("name"))) continue;
            Map<String, Object> parameters = (Map<String, Object>) writer.get("parameter");
            if (parameters == null) continue;
            List<Map<String, Object>> connections = (List<Map<String, Object>>) parameters.get("connection");
            if (connections == null || connections.size() != 1) continue;
            Object rawTables = connections.getFirst().get("table");
            String singleTable = null;
            if (rawTables instanceof List<?> list && list.size() == 1 && list.getFirst() != null) {
                singleTable = list.getFirst().toString();
            } else if (rawTables instanceof String text) {
                singleTable = text;
            }
            if (singleTable == null || singleTable.isBlank()) continue;
            String normalized = singleTable.trim().replace("\"", "").toLowerCase(Locale.ROOT);
            Map<String, Object> matched = byQualified.get(normalized);
            if (matched == null && !normalized.contains(".")) {
                matched = byQualified.get("public." + normalized);
            }
            if (matched == null && bindings.size() == 1 && contents.size() == 1) {
                matched = bindings.getFirst();
            }
            if (matched == null) continue;
            String schema = Objects.toString(matched.get("schemaName"), "public");
            String stageTable = resolveStageTableName(matched, executionId);
            String stage = quote(schema) + "." + quote(stageTable);
            String preparation = sharedDbPreparationSql(matched, executionId);
            connections.getFirst().put("table", List.of(stage));
            parameters.put("preSql", List.of(preparation));
            parameters.remove("postSql");
        }
    }

    @SuppressWarnings("unchecked")
    private static void configurePrepared(
        Map<String, Object> job,
        Map<String, Object> binding,
        long executionId,
        String stageTableName,
        String preparation
    ) {
        String stage = quote(Objects.toString(binding.get("schemaName"), null)) + "." + quote(stageTableName);
        Map<String, Object> body = (Map<String, Object>) job.get("job");
        List<Map<String, Object>> contents = (List<Map<String, Object>>) body.get("content");
        if (contents.size() != 1) throw new IllegalArgumentException("MODEL_REFRESH_SINGLE_TARGET_REQUIRED");
        Map<String, Object> writer = (Map<String, Object>) contents.getFirst().get("writer");
        Map<String, Object> parameters = (Map<String, Object>) writer.get("parameter");
        if (!"postgresqlwriter".equals(writer.get("name"))) throw new IllegalArgumentException("MODEL_REFRESH_POSTGRES_REQUIRED");
        List<Map<String, Object>> connections = (List<Map<String, Object>>) parameters.get("connection");
        if (connections.size() != 1) throw new IllegalArgumentException("MODEL_REFRESH_SINGLE_TARGET_REQUIRED");
        BoundTargetJobMetadata.strip(job);
        connections.getFirst().put("table", List.of(stage));
        parameters.put("preSql", List.of(preparation));
        parameters.remove("postSql");
    }
}
