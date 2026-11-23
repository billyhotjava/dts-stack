package com.yuzhi.dts.ingestion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.domain.IngestionTaskRevision;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import com.yuzhi.dts.ingestion.security.SecurityUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Local submission facts only. Consumers own modeling, quality and analysis decisions. */
@Service
public class IngestionFactsService {
    private static final String IDENTIFIER = "[A-Za-z_][A-Za-z0-9_]{0,62}";
    private static final int BATCHES_PER_TABLE = 20;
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

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<BatchOption> searchCommittedBatches(BatchSearch request) {
        String department = visibleDepartment();
        var requested = new LinkedHashSet<>(request.tables());
        var ids = executions.findCommittedBatchCandidates(
            request.dataSourceId().toString(), request.environment(),
            requested.stream().map(BatchTarget::schema).toArray(String[]::new),
            requested.stream().map(BatchTarget::table).toArray(String[]::new),
            department, BATCHES_PER_TABLE * 3
        );
        if (ids.isEmpty()) return List.of();
        var matchingExecutions = executions.findAllById(ids).stream()
            .collect(Collectors.toMap(IngestionExecution::getId, Function.identity()));
        var executionRevisions = matchingExecutions.values().stream()
            .map(IngestionExecution::getTaskRevisionId).distinct().toList();
        var frozen = revisions.findAllById(executionRevisions).stream()
            .collect(Collectors.toMap(IngestionTaskRevision::getId, Function.identity()));
        var taskIds = matchingExecutions.values().stream().map(execution -> execution.getTask().getId()).distinct().toList();
        var visibleTasks = tasks.findAllById(taskIds).stream()
            .filter(task -> visible(task, department))
            .collect(Collectors.toMap(IngestionTask::getId, Function.identity()));

        var counts = new HashMap<BatchTarget, Integer>();
        var result = new ArrayList<BatchOption>();
        for (long id : ids) {
            var execution = matchingExecutions.get(id);
            var task = visibleTasks.get(execution.getTask().getId());
            if (task == null) continue;
            var commit = committed(execution, frozen.get(execution.getTaskRevisionId()));
            if (!usable(commit, request.environment()) || !request.dataSourceId().toString().equals(commit.target().dataSourceId())) {
                continue;
            }
            var target = new BatchTarget(commit.target().schemaName(), commit.target().tableName());
            if (requested.contains(target) && counts.getOrDefault(target, 0) < BATCHES_PER_TABLE) {
                result.add(new BatchOption(task.getId(), task.getName(), commit));
                counts.merge(target, 1, Integer::sum);
            }
        }
        return List.copyOf(result);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Facts getCommittedBatch(long taskId, long executionId, String environment) {
        String department = visibleDepartment();
        var execution = executions.findById(executionId)
            .filter(found -> found.getTask().getId().equals(taskId) && visible(found.getTask(), department))
            .orElseThrow(IngestionFactsService::batchNotFound);
        var selected = committed(execution);
        if (!usable(selected, environment)) throw batchNotFound();
        return new Facts(1, taskId, execution.getTask().getStatus(), Instant.now(), null, null, selected, null);
    }

    private static boolean usable(CommittedBatch batch, String environment) {
        var execution = batch.execution();
        var target = batch.target();
        return "KNOWN".equals(batch.referenceStatus())
            && "success".equalsIgnoreCase(execution.status())
            && execution.endTime() != null && execution.rowsWritten() != null && execution.rowsWritten() >= 0
            && execution.batchId().matches("[A-Za-z0-9_.:-]{1,200}")
            && target.dataSourceId() != null
            && target.schemaName() != null && target.schemaName().matches(IDENTIFIER)
            && target.tableName() != null && target.tableName().matches(IDENTIFIER)
            && (target.objectId() == null || target.objectId() > 0)
            && (environment == null || target.environment() == null || environment.equals(target.environment()))
            && batch.targetTables().stream().allMatch(table ->
                targetKey(table.qualifiedName() == null ? table.name() : table.qualifiedName(), target.schemaName())
                    .equals(target.schemaName() + "." + target.tableName()));
    }

    private static String visibleDepartment() {
        if (SecurityUtils.hasGlobalDataVisibility()) return null;
        return SecurityUtils.getCurrentUserDepartment().orElseThrow(
            () -> new ResponseStatusException(HttpStatus.FORBIDDEN, "缺少当前部门，无法读取接入批次"));
    }

    private static boolean visible(IngestionTask task, String department) {
        return !"deleted".equalsIgnoreCase(task.getStatus())
            && (department == null || department.equals(task.getOwnerDept()));
    }

    private static ResponseStatusException batchNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到可用的已提交接入批次");
    }

    private Attempt attempt(IngestionExecution execution) {
        return new Attempt(execution.getId(), execution.getExecutionId(), execution.getBatchId(), execution.getStatus(),
            execution.getCreatedAt(), execution.getStartTime(), execution.getEndTime(), execution.getRowsRead(),
            execution.getRowsWritten(), execution.getTaskRevisionId(), execution.getFailureCategory());
    }

    private CommittedBatch committed(IngestionExecution execution) {
        var revision = execution.getTaskRevisionId() == null ? null : revisions.findById(execution.getTaskRevisionId()).orElse(null);
        return committed(execution, revision);
    }

    private CommittedBatch committed(IngestionExecution execution, IngestionTaskRevision revision) {
        JsonNode snapshot = null;
        String referenceStatus = "UNAVAILABLE";
        if (revision != null && revision.getTask() != null
            && execution.getTask().getId().equals(revision.getTask().getId())) {
            snapshot = revision.getTaskSnapshot();
            referenceStatus = snapshot != null && execution.getBatchId() != null ? "KNOWN" : "INCOMPLETE";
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

    public record BatchSearch(@NotNull UUID dataSourceId, @Size(max = 64) String environment,
                              @NotEmpty @Size(max = 100) List<@NotNull @Valid BatchTarget> tables) {}
    public record BatchTarget(@NotBlank @Pattern(regexp = IDENTIFIER) String schema,
                              @NotBlank @Pattern(regexp = IDENTIFIER) String table) {}
    public record BatchOption(long taskId, String taskName, CommittedBatch committedBatch) {}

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
