package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Save-time checks for a managed file landing plan: target field names are plain identifiers, one
 * landing table is written by one task, and "新建目标表" never points at an existing table the task did
 * not create. {@link TargetTableProvisioner} repeats the table check before any DDL at execution.
 */
@Component
public class ManagedFileLandingGuard {

    private final IngestionTaskRepository taskRepository;
    private final TargetTableProvisioner provisioner;

    public ManagedFileLandingGuard(IngestionTaskRepository taskRepository, TargetTableProvisioner provisioner) {
        this.taskRepository = taskRepository;
        this.provisioner = provisioner;
    }

    /**
     * @param candidate the plan about to be saved
     * @param selfId    the task being updated, or null when the plan creates a task
     */
    public void validate(IngestionTask candidate, Long selfId) {
        JsonNode sourceConfig = candidate == null ? null : candidate.getSourceConfig();
        if (sourceConfig == null || !sourceConfig.path("_fileLanding").isObject()) {
            return;
        }
        String nameProblem = FileSourceColumnNames.describeInvalidTargetNames(
            FileSourceColumnNames.targetNames(sourceConfig.get("_fileColumns"))
        );
        if (nameProblem != null) {
            throw new IllegalStateException(nameProblem);
        }
        FileBatchScope.of(candidate); // Validate explicit coverage before accepting a saved plan.
        JsonNode landing = sourceConfig.path("_fileLanding");
        if (FileLoadMode.from(landing.path("loadMode").isValueNode() ? landing.path("loadMode").asText() : null) == FileLoadMode.APPEND
            && "recreate_existing".equals(landing.path("landingMode").asText())) {
            throw new IllegalStateException(TargetTableProvisioner.APPEND_RECREATE_CONFLICT);
        }
        if (ModelTargetGuard.isBound(candidate)) {
            return;
        }
        String target = normalizeTable(sourceConfig.path("_fileLanding").path("targetTable").asText(null), writerSchema(candidate));
        if (target == null) {
            return;
        }
        String targetDataSourceId = targetDataSourceId(candidate);
        for (IngestionTask other : taskRepository.findAll()) {
            if (other.getId() == null || Objects.equals(other.getId(), selfId) || "deleted".equalsIgnoreCase(other.getStatus())) {
                continue;
            }
            String otherDataSourceId = targetDataSourceId(other);
            if (targetDataSourceId != null && otherDataSourceId != null && !targetDataSourceId.equals(otherDataSourceId)) {
                continue;
            }
            if (targetTables(other).contains(target)) {
                throw new IllegalStateException(
                    "目标表 " + target + " 已被入湖任务“" + other.getName() + "”（ID " + other.getId() + "）使用；"
                        + "一张落地表只能由一个任务写入，请换一个表名，或先删除原任务"
                );
            }
        }
        String foreign = provisioner.findForeignCreateNewTarget(candidate);
        if (foreign != null) {
            throw new IllegalStateException(TargetTableProvisioner.foreignCreateNewTargetMessage(foreign));
        }
    }

    private Set<String> targetTables(IngestionTask task) {
        Set<String> tables = new LinkedHashSet<>();
        String schema = writerSchema(task);
        JsonNode mapping = task.getTableMapping();
        if (mapping != null && mapping.isArray()) {
            mapping.forEach(item -> addTable(tables, item.path("target"), schema));
        }
        if (task.getSourceConfig() != null) {
            addTable(tables, task.getSourceConfig().path("_fileLanding").path("targetTable"), schema);
        }
        JsonNode destination = task.getDestinationConfig();
        if (destination != null) {
            addTable(tables, destination.path("table"), schema);
            JsonNode connection = destination.path("connection");
            if (connection.isArray()) {
                connection.forEach(item -> addTable(tables, item.path("table"), schema));
            } else {
                addTable(tables, connection.path("table"), schema);
            }
        }
        return tables;
    }

    private void addTable(Set<String> tables, JsonNode node, String schema) {
        if (node.isArray()) {
            node.forEach(item -> addTable(tables, item, schema));
            return;
        }
        String table = normalizeTable(node.isTextual() ? node.asText() : null, schema);
        if (table != null) {
            tables.add(table);
        }
    }

    private String normalizeTable(String raw, String schema) {
        if (!StringUtils.hasText(raw) || raw.contains("${")) {
            return null;
        }
        String table = raw.trim().toLowerCase(Locale.ROOT);
        return table.contains(".") ? table : schema + "." + table;
    }

    private String writerSchema(IngestionTask task) {
        JsonNode destination = task.getDestinationConfig();
        String schema = destination == null ? null : destination.path("schema").asText(null);
        return StringUtils.hasText(schema) ? schema.trim().toLowerCase(Locale.ROOT) : "public";
    }

    private String targetDataSourceId(IngestionTask task) {
        JsonNode destination = task.getDestinationConfig();
        if (destination == null) {
            return null;
        }
        for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
            String value = destination.path(key).asText(null);
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }
}
