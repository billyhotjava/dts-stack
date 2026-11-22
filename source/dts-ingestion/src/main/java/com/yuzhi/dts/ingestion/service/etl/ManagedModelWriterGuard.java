package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Checks the actual final JDBC writer even when legacy file tasks skip automatic provisioning. */
@Component
public class ManagedModelWriterGuard {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcMetadataService metadata;
    private final ModelTargetGuard targets;

    public ManagedModelWriterGuard(JdbcMetadataService metadata, ModelTargetGuard targets) {
        this.metadata = metadata;
        this.targets = targets;
    }

    public void requireAllowed(IngestionTask task, Map<String, Object> job) {
        requireAllowed(task, job, null);
    }

    public void requireAllowed(IngestionTask task, Map<String, Object> job, IngestionExecution execution) {
        if (task == null) throw new IllegalStateException("MODEL_INGESTION_TASK_REQUIRED");
        if (!(job.get("job") instanceof Map<?, ?> body)
            || !(body.get("content") instanceof List<?> contents)
            || contents.size() > 100) {
            throw new IllegalStateException("MODEL_INGESTION_JOB_INVALID");
        }
        boolean boundModel = ModelTargetGuard.isBound(task);
        boolean stagedFile = execution != null && !boundModel
            && ManagedFileTargetBinding.candidate(task) && ManagedFileTargetBinding.get(execution) != null;
        boolean stagedSharedDb = execution != null && !boundModel && !stagedFile
            && SharedDatabaseTargetBinding.candidate(task) && SharedDatabaseTargetBinding.hasAny(execution);
        boolean stagedSingle = (execution != null && AtomicModelRefreshPlan.required(task)) || stagedFile;
        if (stagedSingle && contents.size() != 1) throw new IllegalStateException("MODEL_REFRESH_SINGLE_TARGET_REQUIRED");

        for (Object item : contents) {
            if (!(item instanceof Map<?, ?> content)
                || !(content.get("writer") instanceof Map<?, ?> writer)
                || !(writer.get("parameter") instanceof Map<?, ?> p)) {
                throw new IllegalStateException("MODEL_INGESTION_JOB_INVALID");
            }
            String name = String.valueOf(writer.get("name")).toLowerCase(java.util.Locale.ROOT);
            if ((stagedSingle || stagedSharedDb) && !"postgresqlwriter".equals(name)) {
                throw new IllegalStateException("MODEL_REFRESH_POSTGRES_REQUIRED");
            }
            if (!name.contains("postgres") && !name.contains("rdbms")) continue;
            List<String> tables = new ArrayList<>();
            String url = text(p.get("jdbcUrl"));
            Object connections = p.get("connection");
            if (connections instanceof List<?> list) {
                if (list.size() != 1 || !(list.getFirst() instanceof Map<?, ?> c)) {
                    throw new IllegalStateException("MODEL_INGESTION_CONNECTION_AMBIGUOUS");
                }
                Object raw = c.get("jdbcUrl");
                url = raw instanceof List<?> urls && urls.size() == 1 ? text(urls.getFirst()) : text(raw);
                tableNames(c.get("table"), tables);
            }
            if (tables.isEmpty()) tableNames(p.get("table"), tables);
            if (url == null || url.isBlank()) {
                throw new IllegalStateException("MODEL_INGESTION_TARGET_IDENTITY_REQUIRED：缺少实际写入连接");
            }
            if (!url.startsWith("jdbc:postgresql:")) {
                if (name.contains("postgres")) {
                    throw new IllegalStateException("MODEL_INGESTION_TARGET_IDENTITY_REQUIRED：写入器与目标引擎不匹配");
                }
                continue;
            }
            if (tables.isEmpty() || tables.size() > 100) {
                throw new IllegalStateException("MODEL_INGESTION_TARGET_IDENTITY_REQUIRED");
            }
            var info = new JdbcMetadataService.JdbcConnectionInfo(
                url,
                text(p.get("username")),
                text(p.get("password")),
                "org.postgresql.Driver",
                null,
                Map.of()
            );
            try (var connection = metadata.openConnection(info)) {
                for (String table : tables) {
                    var actual = PostgresWriterIdentity.parse(table, connection.getSchema());
                    String schema = actual.schema();
                    String identifier = actual.table();
                    if (stagedSingle) {
                        JsonNode target = boundModel
                            ? task.getDestinationConfig().path("modelTarget")
                            : ManagedFileTargetBinding.get(execution);
                        if (tables.size() != 1
                            || !target.path("schemaName").asText().equals(schema)
                            || !AtomicModelRefreshPlan.stageName(execution.getId()).equals(identifier)
                            || !target.path("databaseName").asText().equals(connection.getCatalog())) {
                            throw new IllegalStateException("MODEL_INGESTION_TARGET_IDENTITY_MISMATCH");
                        }
                        Map<String, Object> binding = JSON.convertValue(target, new TypeReference<>() {});
                        String preparation = boundModel
                            ? AtomicModelRefreshPlan.preparationSql(binding, execution.getId())
                            : AtomicModelRefreshPlan.filePreparationSql(binding, execution.getId());
                        if (!List.of(preparation).equals(p.get("preSql")) || p.containsKey("postSql")) {
                            throw new IllegalStateException("MODEL_INGESTION_CUSTOM_SQL_FORBIDDEN");
                        }
                        identifier = target.path("tableName").asText();
                    } else if (stagedSharedDb) {
                        JsonNode dbTarget = SharedDatabaseTargetBinding.findByStage(execution, schema, identifier);
                        if (dbTarget != null) {
                            if (!dbTarget.path("databaseName").asText().equals(connection.getCatalog())) {
                                throw new IllegalStateException("MODEL_INGESTION_TARGET_IDENTITY_MISMATCH");
                            }
                            Map<String, Object> binding = JSON.convertValue(dbTarget, new TypeReference<>() {});
                            String preparation = AtomicModelRefreshPlan.sharedDbPreparationSql(binding, execution.getId());
                            if (!List.of(preparation).equals(p.get("preSql")) || p.containsKey("postSql")) {
                                throw new IllegalStateException("MODEL_INGESTION_CUSTOM_SQL_FORBIDDEN");
                            }
                            identifier = dbTarget.path("tableName").asText();
                        }
                    }
                    if (boundModel) {
                        targets.validate(
                            task,
                            connection,
                            schema,
                            identifier,
                            writerColumns(info, schema + "." + identifier, p.get("column"))
                        );
                        if (!stagedSingle) BoundTargetJobMetadata.strip(job);
                    } else {
                        // Unbound tasks: reject only system/internal and MODEL_DERIVED tables; unreachable platform does not block.
                        targets.requireUnboundAllowed(task, connection, schema, identifier);
                    }
                }
            } catch (IllegalStateException rejection) {
                String msg = rejection.getMessage();
                if (msg != null
                    && (msg.startsWith("MODEL_INGESTION_")
                        || msg.startsWith("MODEL_REFRESH_")
                        || msg.startsWith("INGESTION_TARGET_FORBIDDEN_"))) {
                    throw rejection;
                }
                throw new IllegalStateException(
                    "MODEL_INGESTION_TARGET_POLICY_UNAVAILABLE：无法核实目标保护，请核对服务与数仓连接", rejection
                );
            } catch (Exception failure) {
                throw new IllegalStateException(
                    "MODEL_INGESTION_TARGET_POLICY_UNAVAILABLE：无法核实目标保护，请核对服务与数仓连接", failure
                );
            }
        }
    }

    private List<JdbcMetadataService.ColumnMeta> writerColumns(
        JdbcMetadataService.JdbcConnectionInfo info,
        String relation,
        Object projection
    ) {
        var columns = metadata.getTableColumns(info, relation);
        if (projection == null || "*".equals(projection) || List.of("*").equals(projection)) return columns;
        if (!(projection instanceof List<?> names) || names.isEmpty()) {
            throw new IllegalStateException("MODEL_INGESTION_FIELD_MISMATCH");
        }
        var byName = columns.stream().collect(java.util.stream.Collectors.toMap(JdbcMetadataService.ColumnMeta::name, column -> column));
        List<JdbcMetadataService.ColumnMeta> result = new ArrayList<>();
        for (Object name : names) {
            if (!(name instanceof String value)) throw new IllegalStateException("MODEL_INGESTION_FIELD_MISMATCH");
            String key = value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2
                ? value.substring(1, value.length() - 1).replace("\"\"", "\"")
                : value.toLowerCase(java.util.Locale.ROOT);
            var column = byName.get(key);
            if (column == null) throw new IllegalStateException("MODEL_INGESTION_FIELD_MISMATCH: " + name);
            result.add(column);
        }
        return result;
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static void tableNames(Object value, List<String> result) {
        if (value instanceof List<?> list) list.forEach(v -> result.add(String.valueOf(v)));
        else if (value instanceof String name && !name.isBlank()) result.add(name);
    }
}
