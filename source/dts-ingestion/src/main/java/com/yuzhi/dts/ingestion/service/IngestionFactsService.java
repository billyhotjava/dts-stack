package com.yuzhi.dts.ingestion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Local submission facts only. Consumers own modeling, quality and analysis decisions. */
@Service
public class IngestionFactsService {
    private final IngestionTaskRepository tasks;
    private final IngestionExecutionRepository executions;
    private final IngestionTaskRevisionRepository revisions;
    private final com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor apiExecutions;

    public IngestionFactsService(IngestionTaskRepository tasks, IngestionExecutionRepository executions,
                                 IngestionTaskRevisionRepository revisions,
                                 com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor apiExecutions) {
        this.tasks = tasks;
        this.executions = executions;
        this.revisions = revisions;
        this.apiExecutions = apiExecutions;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Facts get(long taskId, String requestedEnvironment) {
        var task = tasks.findById(taskId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "接入任务不存在"));
        Target configured = target(task.getDestinationConfig(), task.getSourceConfig(), task.getTableMapping(), List.of(), "TASK_CONFIGURATION");
        String environment = configured.environment();
        if (requestedEnvironment != null && !requestedEnvironment.isBlank()) {
            if (environment == null || !requestedEnvironment.equals(environment)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该环境不存在此接入任务");
            }
        }
        var latest = executions.findLatestFactAttempt(taskId, environment, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
        var committed = executions.findLatestCommittedFact(taskId, environment, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
        return new Facts(1, taskId, task.getStatus(), Instant.now(), configured,
            latest == null ? null : attempt(latest), committed == null ? null : committed(committed),
            apiExecutions.workerFact(taskId, latest == null ? null : latest.getId()));
    }

    private Attempt attempt(IngestionExecution execution) {
        return new Attempt(execution.getId(), execution.getExecutionId(), execution.getBatchId(), execution.getStatus(),
            execution.getCreatedAt(), execution.getStartTime(), execution.getEndTime(), execution.getRowsRead(),
            execution.getRowsWritten(), execution.getTaskRevisionId(), execution.getFailureCategory());
    }

    private CommittedBatch committed(IngestionExecution execution) {
        JsonNode snapshot = null;
        String referenceStatus = "UNAVAILABLE";
        if (execution.getTaskRevisionId() != null) {
            var revision = revisions.findById(execution.getTaskRevisionId()).orElse(null);
            if (revision != null && revision.getTask() != null
                && execution.getTask().getId().equals(revision.getTask().getId())) {
                snapshot = revision.getTaskSnapshot();
                referenceStatus = snapshot != null && execution.getBatchId() != null ? "KNOWN" : "INCOMPLETE";
            }
        }
        List<TableReference> committedTables = tables(execution.getTargetTables());
        Target target = snapshot == null
            ? new Target("UNAVAILABLE", "UNAVAILABLE", null, null, null, null, null, null, null)
            : target(snapshot.path("destinationConfig"), snapshot.path("sourceConfig"), snapshot.path("tableMapping"),
                committedTables, "EXECUTION_REVISION");
        return new CommittedBatch(attempt(execution), referenceStatus, "UNSPECIFIED", target,
            committedTables, execution.getQualityWorkflowStatus(), execution.getQualityWorkflowId());
    }

    private Target target(JsonNode destination, JsonNode source, JsonNode tableMapping,
                          List<TableReference> committedTables, String basis) {
        JsonNode model = destination == null ? null : destination.path("modelTarget");
        if (model != null && model.isObject()) {
            return new Target("MODEL_DEPLOYED", basis, text(model, "environment"), text(model, "dataSourceId"),
                text(model, "schemaName"), text(model, "tableName"), text(model, "modelSpecId"),
                text(model, "physicalVersion"), model.path("objectId").isIntegralNumber() ? model.path("objectId").longValue() : null);
        }
        String dataSource = null;
        for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
            dataSource = text(destination, key);
            if (dataSource != null) break;
        }
        String rawTable = resolveSingleTargetTable(destination, source, tableMapping, committedTables);
        String configuredSchema = unquoteIdentifier(text(destination, "schema"));
        String schema = configuredSchema;
        String table = null;
        if (rawTable != null) {
            String[] parts = splitQualifiedTable(rawTable);
            if (parts[0] != null) {
                schema = parts[0];
            } else if (schema == null) {
                schema = "public";
            }
            table = parts[1];
        }
        return new Target("SOURCE_MANAGED", basis, null, dataSource, schema, table, null, null, null);
    }

    private String resolveSingleTargetTable(JsonNode destination, JsonNode source, JsonNode tableMapping,
                                            List<TableReference> committedTables) {
        String schema = text(destination, "schema");
        if (multipleTargets(destination == null ? null : destination.path("table"), null, schema)
            || multipleTargets(tableMapping, "target", schema)
            || multipleTargets(source == null ? null : source.path("resources"), "targetTable", schema)
            || committedTables.stream().map(table -> targetKey(table.qualifiedName() != null ? table.qualifiedName() : table.name(), schema))
                .distinct().count() > 1) return null;
        String fileTarget = source == null ? null : text(source.path("_fileLanding"), "targetTable");
        if (fileTarget != null) return fileTarget;
        if (destination != null) {
            JsonNode tableNode = destination.get("table");
            if (tableNode != null && tableNode.isTextual() && !tableNode.asText().isBlank()) {
                return tableNode.asText().trim();
            }
            if (tableNode != null && tableNode.isArray()) {
                if (!tableNode.isEmpty() && tableNode.get(0).isTextual() && !tableNode.get(0).asText().isBlank()) {
                    return tableNode.get(0).asText().trim();
                }
            }
        }
        if (tableMapping != null && tableMapping.isArray()) {
            if (!tableMapping.isEmpty()) {
                String mapped = text(tableMapping.get(0), "target");
                if (mapped != null) return mapped;
            }
        }
        if (source != null) {
            JsonNode resources = source.get("resources");
            if (resources != null && resources.isArray()) {
                if (!resources.isEmpty()) {
                    String apiTarget = text(resources.get(0), "targetTable");
                    if (apiTarget != null) return apiTarget;
                }
            }
            JsonNode singleResource = source.get("resource");
            if (singleResource != null && singleResource.isObject()) {
                String apiTarget = text(singleResource, "targetTable");
                if (apiTarget != null) return apiTarget;
            }
        }
        if (committedTables != null && !committedTables.isEmpty()) {
            TableReference only = committedTables.getFirst();
            return only.qualifiedName() != null ? only.qualifiedName() : only.name();
        }
        return null;
    }

    private boolean multipleTargets(JsonNode entries, String field, String schema) {
        if (entries == null || !entries.isArray()) return false;
        var targets = new java.util.HashSet<String>();
        for (JsonNode entry : entries) {
            String raw = field == null ? (entry.isTextual() ? entry.textValue() : null) : text(entry, field);
            if (raw != null) targets.add(targetKey(raw, schema));
        }
        return targets.size() > 1;
    }

    private static String targetKey(String raw, String schema) {
        String[] parts = splitQualifiedTable(raw);
        return (parts[0] == null ? schema == null ? "public" : unquoteIdentifier(schema) : parts[0]) + "." + parts[1];
    }

    private static String[] splitQualifiedTable(String raw) {
        String trimmed = raw.trim();
        int dot = trimmed.indexOf('.');
        if (dot <= 0 || dot >= trimmed.length() - 1) {
            return new String[] { null, unquoteIdentifier(trimmed) };
        }
        return new String[] {
            unquoteIdentifier(trimmed.substring(0, dot)),
            unquoteIdentifier(trimmed.substring(dot + 1))
        };
    }

    private static String unquoteIdentifier(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1).trim();
        }
        return value.isEmpty() ? null : value;
    }

    private List<TableReference> tables(JsonNode node) {
        if (node == null || !node.isArray()) return List.of();
        List<TableReference> result = new ArrayList<>();
        for (JsonNode item : node) {
            String name = item.isTextual() ? item.asText() : text(item, "name");
            String qualified = item.isObject() ? text(item, "qualifiedName") : null;
            if (name != null || qualified != null) result.add(new TableReference(name, qualified));
        }
        return List.copyOf(result);
    }

    private String text(JsonNode node, String key) {
        JsonNode value = node == null ? null : node.get(key);
        return value != null && value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }

    public record Facts(int schemaVersion, long taskId, String taskStatus, Instant observedAt, Target configuredTarget,
                        Attempt latestAttempt, CommittedBatch lastCommittedBatch,
                        com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor.WorkerFact apiWorker) {}
    public record Attempt(long id, String executionId, String batchId, String status, Instant createdAt,
                          Instant startTime, Instant endTime, Long rowsRead, Long rowsWritten,
                          Long taskRevisionId, String failureCategory) {}
    public record Target(String ownership, String basis, String environment, String dataSourceId,
                         String schemaName, String tableName, String modelSpecId, String physicalVersion, Long objectId) {}
    public record TableReference(String name, String qualifiedName) {}
    public record CommittedBatch(Attempt execution, String referenceStatus, String coverageStatus, Target target,
                                 List<TableReference> targetTables, String qualityWorkflowStatus, String qualityWorkflowId) {}
}
