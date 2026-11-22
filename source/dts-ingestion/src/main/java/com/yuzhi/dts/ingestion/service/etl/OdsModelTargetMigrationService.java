package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.IngestionAccessContractService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Idempotent re-entrant ingestion-side migration for legacy {@code modelTarget} tasks and their
 * physical ODS warehouse tables (F3/S16/T03).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Physical ODS table OID and business rows remain strictly unchanged.</li>
 *   <li>Idempotently adds {@code _dts_task_id} and {@code _dts_execution_id} columns if missing.</li>
 *   <li>Backfills {@code _dts_task_id IS NULL} rows ONLY when a single legacy task exclusively targets that table.</li>
 *   <li>Converts {@code destinationConfig.modelTarget} to standard target table config + {@code odsTemplateRef},
 *       populates {@code ingestion_schema_snapshot}, and records a new task revision without touching historical executions.</li>
 * </ul>
 */
@Service
public class OdsModelTargetMigrationService {

    private static final Logger LOG = LoggerFactory.getLogger(OdsModelTargetMigrationService.class);
    private static final List<String> ACTIVE_STATUSES = List.of("preparing", "pending", "queued", "running", "cancel_requested");
    private static final String LEGACY_MIGRATION_SOURCE = "LEGACY_MIGRATION";

    private final IngestionTaskRepository taskRepository;
    private final IngestionExecutionRepository executionRepository;
    private final IngestionSourceResolver sourceResolver;
    private final JdbcMetadataService metadataService;
    private final IngestionSchemaSnapshotService schemaSnapshotService;
    private final IngestionAccessContractService accessContractService;
    private final ObjectMapper objectMapper;
    private PlatformInfraClient platformInfraClient;
    private IngestionTargetResolver targetResolver;

    public OdsModelTargetMigrationService(
        IngestionTaskRepository taskRepository,
        IngestionExecutionRepository executionRepository,
        IngestionSourceResolver sourceResolver,
        JdbcMetadataService metadataService,
        IngestionSchemaSnapshotService schemaSnapshotService,
        IngestionAccessContractService accessContractService,
        ObjectMapper objectMapper
    ) {
        this(
            taskRepository,
            executionRepository,
            sourceResolver,
            metadataService,
            schemaSnapshotService,
            accessContractService,
            objectMapper,
            null,
            null
        );
    }

    @Autowired
    public OdsModelTargetMigrationService(
        IngestionTaskRepository taskRepository,
        IngestionExecutionRepository executionRepository,
        IngestionSourceResolver sourceResolver,
        JdbcMetadataService metadataService,
        IngestionSchemaSnapshotService schemaSnapshotService,
        IngestionAccessContractService accessContractService,
        ObjectMapper objectMapper,
        PlatformInfraClient platformInfraClient,
        IngestionTargetResolver targetResolver
    ) {
        this.taskRepository = taskRepository;
        this.executionRepository = executionRepository;
        this.sourceResolver = sourceResolver;
        this.metadataService = metadataService;
        this.schemaSnapshotService = schemaSnapshotService;
        this.accessContractService = accessContractService;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        this.platformInfraClient = platformInfraClient;
        this.targetResolver = targetResolver;
    }

    public record ActiveExecutionBlocker(Long executionId, Long taskId, String taskName, String status) {}

    public record TableMigrationPreview(
        String dataSourceId,
        String schemaName,
        String tableName,
        boolean exists,
        Long oid,
        long rowCount,
        boolean hasTaskIdColumn,
        boolean hasExecutionIdColumn,
        long nullTaskIdRows,
        Long soleTaskId,
        List<Long> boundTaskIds,
        boolean willBackfillNullTaskId
    ) {}

    public record TaskMigrationPreview(
        Long taskId,
        String taskName,
        String status,
        String dataSourceId,
        String schemaName,
        String tableName,
        String legacyModelSpecId,
        String legacyPhysicalVersion
    ) {}

    public record MigrationPreviewResult(
        boolean canExecute,
        int totalModelTargetTasks,
        List<ActiveExecutionBlocker> activeExecutions,
        List<TableMigrationPreview> tables,
        List<TaskMigrationPreview> tasks,
        List<String> warnings
    ) {}

    public record TableExecutionResult(
        String dataSourceId,
        String schemaName,
        String tableName,
        boolean exists,
        Long oidBefore,
        Long oidAfter,
        long rowCountBefore,
        long rowCountAfter,
        boolean addedTechnicalColumns,
        long backfilledNullRows
    ) {}

    public record MigrationExecuteResult(
        boolean dryRun,
        int migratedTasks,
        int skippedTasks,
        List<TableExecutionResult> tables,
        List<String> warnings
    ) {}

    public record MigrationVerifyResult(
        boolean verified,
        int remainingModelTargetTasks,
        int checkedMigratedTasks,
        List<String> issues
    ) {}

    private record TableKey(String dataSourceId, String schemaName, String tableName) {}

    @Transactional(readOnly = true)
    public MigrationPreviewResult preview() {
        List<IngestionTask> legacyTasks = findLegacyModelTargetTasks();
        List<ActiveExecutionBlocker> blockers = findActiveExecutionBlockers(legacyTasks);
        List<String> warnings = new ArrayList<>();

        Map<TableKey, List<IngestionTask>> tasksByTable = new LinkedHashMap<>();
        List<TaskMigrationPreview> taskPreviews = new ArrayList<>();
        for (IngestionTask task : legacyTasks) {
            JsonNode mt = task.getDestinationConfig().path("modelTarget");
            String dsId = resolveDataSourceId(task, mt);
            String schema = IngestionTargetResolver.normalizeIdentifier(mt.path("schemaName").asText(null), IngestionTargetResolver.DEFAULT_SCHEMA);
            String table = IngestionTargetResolver.normalizeIdentifier(mt.path("tableName").asText(null), null);
            taskPreviews.add(new TaskMigrationPreview(
                task.getId(),
                task.getName(),
                task.getStatus(),
                dsId,
                schema,
                table,
                trimOrNull(mt.path("modelSpecId").asText(null)),
                trimOrNull(mt.path("physicalVersion").asText(null))
            ));
            if (StringUtils.hasText(dsId) && StringUtils.hasText(table)) {
                tasksByTable.computeIfAbsent(new TableKey(dsId, schema, table), k -> new ArrayList<>()).add(task);
            } else {
                warnings.add("任务 #" + task.getId() + " 缺少完整的 modelTarget 目标数据源或表名");
            }
        }

        // Also include other non-deleted tasks already targeting the same table to accurately determine sole ownership.
        Map<TableKey, Set<Long>> allTaskIdsByTable = collectAllTasksByTable();
        List<TableMigrationPreview> tablePreviews = new ArrayList<>();
        for (var entry : tasksByTable.entrySet()) {
            TableKey key = entry.getKey();
            List<Long> boundIds = entry.getValue().stream().map(IngestionTask::getId).toList();
            Set<Long> allTargeting = new LinkedHashSet<>(boundIds);
            allTargeting.addAll(allTaskIdsByTable.getOrDefault(key, Set.of()));
            Long soleTaskId = allTargeting.size() == 1 ? boundIds.getFirst() : null;
            TableMigrationPreview tp = inspectPhysicalTable(key, boundIds, soleTaskId, warnings);
            tablePreviews.add(tp);
            if (tp.exists() && tp.nullTaskIdRows() > 0 && soleTaskId == null) {
                warnings.add("表 " + key.schemaName() + "." + key.tableName() + " 关联多个任务且存在 "
                    + tp.nullTaskIdRows() + " 行 _dts_task_id IS NULL，迁移不会自动回填归属，请人工核对");
            }
        }

        boolean canExecute = blockers.isEmpty();
        return new MigrationPreviewResult(
            canExecute,
            legacyTasks.size(),
            List.copyOf(blockers),
            List.copyOf(tablePreviews),
            List.copyOf(taskPreviews),
            List.copyOf(warnings)
        );
    }

    @Transactional
    public MigrationExecuteResult execute(boolean dryRun) {
        MigrationPreviewResult preview = preview();
        if (!preview.canExecute()) {
            throw new IllegalStateException(
                "ODS_MIGRATION_ACTIVE_EXECUTION_BLOCKED：存在 " + preview.activeExecutions().size()
                    + " 个活动执行，请先停止后再执行存量 ODS 迁移"
            );
        }
        if (dryRun) {
            return new MigrationExecuteResult(true, 0, preview.totalModelTargetTasks(), List.of(), preview.warnings());
        }

        List<String> warnings = new ArrayList<>(preview.warnings());
        List<TableExecutionResult> tableResults = new ArrayList<>();

        // Step A: Idempotently add technical columns and backfill sole-owner NULL rows in warehouse ODS tables.
        for (TableMigrationPreview tp : preview.tables()) {
            if (!tp.exists()) {
                tableResults.add(new TableExecutionResult(
                    tp.dataSourceId(), tp.schemaName(), tp.tableName(), false, null, null, 0L, 0L, false, 0L
                ));
                continue;
            }
            tableResults.add(migratePhysicalTable(tp));
        }

        // Step B: Convert legacy modelTarget tasks in dts-ingestion metadata (never modify historical executions).
        int migratedCount = 0;
        int skippedCount = 0;
        for (IngestionTask task : findLegacyModelTargetTasks()) {
            if (!ModelTargetGuard.isBound(task)) {
                skippedCount++;
                continue;
            }
            migrateTaskMetadata(task, warnings);
            migratedCount++;
        }

        return new MigrationExecuteResult(false, migratedCount, skippedCount, List.copyOf(tableResults), List.copyOf(warnings));
    }

    @Transactional(readOnly = true)
    public MigrationVerifyResult verify() {
        List<IngestionTask> remaining = findLegacyModelTargetTasks();
        List<String> issues = new ArrayList<>();
        if (!remaining.isEmpty()) {
            issues.add("仍有 " + remaining.size() + " 个非删除任务包含 destinationConfig.modelTarget");
        }
        int checked = 0;
        for (IngestionTask task : taskRepository.findAll()) {
            if (task == null || "deleted".equalsIgnoreCase(task.getStatus())) continue;
            JsonNode dest = task.getDestinationConfig();
            if (dest == null || !dest.path("odsTemplateRef").isObject()) continue;
            if (!LEGACY_MIGRATION_SOURCE.equals(dest.path("odsTemplateRef").path("source").asText())) continue;
            checked++;
            if (ModelTargetGuard.isBound(task)) {
                issues.add("任务 #" + task.getId() + " 仍保留 modelTarget");
            }
            if (schemaSnapshotService != null && schemaSnapshotService.findByTask(task.getId()).isEmpty()) {
                issues.add("任务 #" + task.getId() + " 缺少 ingestion_schema_snapshot");
            }
            String dsId = resolveDataSourceId(task, null);
            String schema = IngestionTargetResolver.resolveEffectiveSchema(dest);
            String table = dest.path("odsTemplateRef").path("tableName").asText(null);
            if (StringUtils.hasText(dsId) && StringUtils.hasText(table)) {
                TableMigrationPreview tp = inspectPhysicalTable(new TableKey(dsId, schema, table), List.of(task.getId()), task.getId(), issues);
                if (tp.exists() && (!tp.hasTaskIdColumn() || !tp.hasExecutionIdColumn())) {
                    issues.add("物理表 " + schema + "." + table + " 缺少 _dts_task_id 或 _dts_execution_id 技术列");
                }
            }
        }
        return new MigrationVerifyResult(issues.isEmpty(), remaining.size(), checked, List.copyOf(issues));
    }

    private TableExecutionResult migratePhysicalTable(TableMigrationPreview tp) {
        UUID dsUuid = UUID.fromString(tp.dataSourceId());
        JdbcMetadataService.JdbcConnectionInfo info = sourceResolver.resolveJdbcInfo(dsUuid);
        String quotedTarget = AtomicModelRefreshPlan.quote(tp.schemaName()) + "." + AtomicModelRefreshPlan.quote(tp.tableName());
        boolean addedCols = false;
        long backfilled = 0L;
        Long oidAfter;
        long rowsAfter;
        try (Connection connection = metadataService.openConnection(info)) {
            connection.setAutoCommit(false);
            try {
                try (Statement stmt = connection.createStatement()) {
                    stmt.setQueryTimeout(30);
                    if (!tp.hasTaskIdColumn()) {
                        stmt.execute("ALTER TABLE " + quotedTarget + " ADD COLUMN IF NOT EXISTS \"_dts_task_id\" VARCHAR(64)");
                        addedCols = true;
                    }
                    if (!tp.hasExecutionIdColumn()) {
                        stmt.execute("ALTER TABLE " + quotedTarget + " ADD COLUMN IF NOT EXISTS \"_dts_execution_id\" VARCHAR(128)");
                        addedCols = true;
                    }
                }
                if (tp.soleTaskId() != null) {
                    try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + quotedTarget + " SET \"_dts_task_id\" = ? WHERE \"_dts_task_id\" IS NULL"
                    )) {
                        update.setQueryTimeout(60);
                        update.setString(1, tp.soleTaskId().toString());
                        backfilled = update.executeUpdate();
                    }
                }
                oidAfter = queryTableOid(connection, tp.schemaName(), tp.tableName());
                rowsAfter = queryRowCount(connection, quotedTarget);
                if (tp.oid() != null && !tp.oid().equals(oidAfter)) {
                    throw new IllegalStateException("ODS_MIGRATION_OID_CHANGED：迁移前后表 OID 发生变化 " + quotedTarget);
                }
                if (tp.rowCount() != rowsAfter) {
                    throw new IllegalStateException("ODS_MIGRATION_ROW_COUNT_CHANGED：迁移前后表行数发生变化 " + quotedTarget);
                }
                connection.commit();
            } catch (Exception ex) {
                try {
                    connection.rollback();
                } catch (Exception rollbackEx) {
                    ex.addSuppressed(rollbackEx);
                }
                throw ex;
            }
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("ODS_MIGRATION_WAREHOUSE_FAILED：迁移物理表 " + quotedTarget + " 失败：" + ex.getMessage(), ex);
        }
        return new TableExecutionResult(
            tp.dataSourceId(), tp.schemaName(), tp.tableName(), true,
            tp.oid(), oidAfter, tp.rowCount(), rowsAfter, addedCols, backfilled
        );
    }

    private void migrateTaskMetadata(IngestionTask task, List<String> warnings) {
        ObjectNode destConfig = (ObjectNode) task.getDestinationConfig().deepCopy();
        JsonNode mt = destConfig.path("modelTarget");
        String dsId = resolveDataSourceId(task, mt);
        String schema = IngestionTargetResolver.normalizeIdentifier(mt.path("schemaName").asText(null), IngestionTargetResolver.DEFAULT_SCHEMA);
        String table = IngestionTargetResolver.normalizeIdentifier(mt.path("tableName").asText(null), null);
        String qualified = schema + "." + table;

        if (StringUtils.hasText(dsId) && !destConfig.hasNonNull("targetDataSourceId")) {
            destConfig.put("targetDataSourceId", dsId);
        }
        if (StringUtils.hasText(schema) && !destConfig.hasNonNull("schema")) {
            destConfig.put("schema", schema);
        }
        if (StringUtils.hasText(table) && !destConfig.hasNonNull("table")) {
            destConfig.put("table", table);
        }
        ObjectNode templateRef = objectMapper.createObjectNode();
        JsonNode platformTemplate = platformInfraClient != null && StringUtils.hasText(table)
            ? platformInfraClient.fetchOdsTemplate(table)
            : null;
        if (platformTemplate != null && platformTemplate.isObject()) {
            String tplId = trimOrNull(platformTemplate.path("id").asText(null));
            String tplCode = trimOrNull(platformTemplate.path("code").asText(null));
            String pkgKey = trimOrNull(platformTemplate.path("packageKey").asText(null));
            if (tplId != null) templateRef.put("templateId", tplId);
            templateRef.put("templateCode", tplCode != null ? tplCode : (table != null ? table : ""));
            if (pkgKey != null) templateRef.put("packageKey", pkgKey);
            if (platformTemplate.hasNonNull("revision")) {
                templateRef.put("revision", platformTemplate.path("revision").asInt());
            } else if (mt.hasNonNull("modelRevision")) {
                templateRef.put("revision", mt.path("modelRevision").asText());
            }
        } else {
            templateRef.put("templateCode", table != null ? table : "");
            if (mt.hasNonNull("modelRevision")) templateRef.put("revision", mt.path("modelRevision").asText());
            if (platformInfraClient != null && StringUtils.hasText(table)) {
                warnings.add("任务 #" + task.getId() + " 未在平台找到对应的 ODS 模板 " + table + "，请确认已先执行平台侧 ODS 模板迁移");
            }
        }
        templateRef.put("tableName", table != null ? table : "");
        templateRef.put("source", LEGACY_MIGRATION_SOURCE);
        if (mt.hasNonNull("modelSpecId")) templateRef.put("legacyModelSpecId", mt.path("modelSpecId").asText());
        if (mt.hasNonNull("physicalVersion")) templateRef.put("legacyPhysicalVersion", mt.path("physicalVersion").asText());
        templateRef.put("migratedAt", Instant.now().toString());
        destConfig.set("odsTemplateRef", templateRef);
        destConfig.remove("modelTarget");
        task.setDestinationConfig(destConfig);

        // Ensure managed file landing points at the same physical table
        if (task.getSourceConfig() != null && task.getSourceConfig().path("_fileLanding").isObject()) {
            ObjectNode srcCopy = (ObjectNode) task.getSourceConfig().deepCopy();
            ObjectNode landing = (ObjectNode) srcCopy.path("_fileLanding");
            if (!StringUtils.hasText(landing.path("targetTable").asText(null)) && StringUtils.hasText(table)) {
                landing.put("targetTable", qualified);
            }
            if (!StringUtils.hasText(landing.path("landingMode").asText(null))) {
                landing.put("landingMode", "create_new");
            }
            task.setSourceConfig(srcCopy);
        }

        // Ensure tableMapping carries the target table
        if (StringUtils.hasText(table)) {
            JsonNode mapping = task.getTableMapping();
            if (mapping == null || !mapping.isArray() || mapping.isEmpty()) {
                ArrayNode arr = objectMapper.createArrayNode();
                arr.addObject().put("source", table).put("target", qualified);
                task.setTableMapping(arr);
            }
        }

        taskRepository.save(task);

        // Backfill ingestion_schema_snapshot from physical table columns if missing
        if (schemaSnapshotService != null && StringUtils.hasText(dsId) && StringUtils.hasText(table)) {
            try {
                if (schemaSnapshotService.findByTask(task.getId()).isEmpty()) {
                    var info = sourceResolver.resolveJdbcInfo(UUID.fromString(dsId));
                    List<JdbcMetadataService.ColumnMeta> cols = metadataService.getTableColumns(info, qualified);
                    if (!cols.isEmpty()) {
                        schemaSnapshotService.saveSnapshot(
                            task,
                            null,
                            task.getSourceType(),
                            null,
                            null,
                            table,
                            null,
                            schema,
                            table,
                            cols,
                            cols,
                            List.of(),
                            List.of(),
                            List.of()
                        );
                    }
                }
            } catch (Exception ex) {
                warnings.add("任务 #" + task.getId() + " 补齐 schema snapshot 失败: " + ex.getMessage());
            }
        }

        // Record new task revision without touching historical executions
        if (accessContractService != null) {
            try {
                boolean active = "active".equalsIgnoreCase(task.getStatus());
                accessContractService.recordDraftRevision(task, null, false);
                if (active) {
                    accessContractService.activateDraftRevision(task.getId());
                }
            } catch (Exception ex) {
                LOG.warn("Failed to record migrated revision for task={}: {}", task.getId(), ex.getMessage());
            }
        }
    }

    private List<IngestionTask> findLegacyModelTargetTasks() {
        List<IngestionTask> result = new ArrayList<>();
        for (IngestionTask task : taskRepository.findAll()) {
            if (task == null || "deleted".equalsIgnoreCase(task.getStatus())) continue;
            if (ModelTargetGuard.isBound(task)) {
                result.add(task);
            }
        }
        return result;
    }

    private List<ActiveExecutionBlocker> findActiveExecutionBlockers(List<IngestionTask> legacyTasks) {
        if (legacyTasks.isEmpty()) return List.of();
        Set<Long> legacyIds = new LinkedHashSet<>();
        for (IngestionTask t : legacyTasks) {
            if (t.getId() != null) legacyIds.add(t.getId());
        }
        List<ActiveExecutionBlocker> blockers = new ArrayList<>();
        for (IngestionExecution exec : executionRepository.findByStatusesIgnoreCase(ACTIVE_STATUSES)) {
            if (exec == null || exec.getTask() == null) continue;
            if (legacyIds.contains(exec.getTask().getId())) {
                blockers.add(new ActiveExecutionBlocker(
                    exec.getId(), exec.getTask().getId(), exec.getTask().getName(), exec.getStatus()
                ));
            }
        }
        return blockers;
    }

    private Map<TableKey, Set<Long>> collectAllTasksByTable() {
        Map<TableKey, Set<Long>> map = new LinkedHashMap<>();
        IngestionTargetResolver resolver = targetResolver != null ? targetResolver : new IngestionTargetResolver();
        for (IngestionTask task : taskRepository.findAll()) {
            if (task == null || task.getId() == null || "deleted".equalsIgnoreCase(task.getStatus())) continue;
            try {
                for (var target : resolver.resolveTaskTargets(task)) {
                    map.computeIfAbsent(new TableKey(target.effectiveDataSourceId(), target.effectiveSchema(), target.tableName()),
                        k -> new LinkedHashSet<>()).add(task.getId());
                }
            } catch (RuntimeException ignored) {
                // Unresolved unrelated tasks do not block sole-ownership check on modelTarget tables.
            }
        }
        return map;
    }

    private TableMigrationPreview inspectPhysicalTable(
        TableKey key,
        List<Long> boundIds,
        Long soleTaskId,
        List<String> warnings
    ) {
        try {
            UUID dsUuid = UUID.fromString(key.dataSourceId());
            JdbcMetadataService.JdbcConnectionInfo info = sourceResolver.resolveJdbcInfo(dsUuid);
            try (Connection connection = metadataService.openConnection(info)) {
                Long oid = queryTableOid(connection, key.schemaName(), key.tableName());
                if (oid == null) {
                    return new TableMigrationPreview(
                        key.dataSourceId(), key.schemaName(), key.tableName(), false, null, 0L,
                        false, false, 0L, soleTaskId, boundIds, false
                    );
                }
                Set<String> cols = queryColumnNames(connection, key.schemaName(), key.tableName());
                boolean hasTaskId = cols.contains(DtsOdsTechnicalColumns.TASK_ID);
                boolean hasExecId = cols.contains(DtsOdsTechnicalColumns.EXECUTION_ID);
                String quoted = AtomicModelRefreshPlan.quote(key.schemaName()) + "." + AtomicModelRefreshPlan.quote(key.tableName());
                long rowCount = queryRowCount(connection, quoted);
                long nullRows = hasTaskId ? queryNullTaskIdRows(connection, quoted) : rowCount;
                boolean willBackfill = soleTaskId != null && nullRows > 0;
                return new TableMigrationPreview(
                    key.dataSourceId(), key.schemaName(), key.tableName(), true, oid, rowCount,
                    hasTaskId, hasExecId, nullRows, soleTaskId, boundIds, willBackfill
                );
            }
        } catch (Exception ex) {
            warnings.add("检查物理表 " + key.schemaName() + "." + key.tableName() + " 失败: " + ex.getMessage());
            return new TableMigrationPreview(
                key.dataSourceId(), key.schemaName(), key.tableName(), false, null, 0L,
                false, false, 0L, soleTaskId, boundIds, false
            );
        }
    }

    private static Long queryTableOid(Connection connection, String schema, String table) throws Exception {
        try (PreparedStatement stmt = connection.prepareStatement(
            "SELECT c.oid::bigint FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE n.nspname = ? AND c.relname = ? AND c.relkind IN ('r', 'p')"
        )) {
            stmt.setQueryTimeout(10);
            stmt.setString(1, schema);
            stmt.setString(2, table);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static Set<String> queryColumnNames(Connection connection, String schema, String table) throws Exception {
        Set<String> cols = new LinkedHashSet<>();
        try (PreparedStatement stmt = connection.prepareStatement(
            "SELECT a.attname FROM pg_catalog.pg_attribute a JOIN pg_catalog.pg_class c ON c.oid = a.attrelid "
                + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE n.nspname = ? AND c.relname = ? AND a.attnum > 0 AND NOT a.attisdropped"
        )) {
            stmt.setQueryTimeout(10);
            stmt.setString(1, schema);
            stmt.setString(2, table);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    cols.add(rs.getString(1).toLowerCase(Locale.ROOT));
                }
            }
        }
        return cols;
    }

    private static long queryRowCount(Connection connection, String quotedTarget) throws Exception {
        try (Statement stmt = connection.createStatement()) {
            stmt.setQueryTimeout(15);
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + quotedTarget)) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static long queryNullTaskIdRows(Connection connection, String quotedTarget) throws Exception {
        try (Statement stmt = connection.createStatement()) {
            stmt.setQueryTimeout(15);
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + quotedTarget + " WHERE \"_dts_task_id\" IS NULL")) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static String resolveDataSourceId(IngestionTask task, JsonNode modelTarget) {
        if (modelTarget != null && modelTarget.hasNonNull("dataSourceId")) {
            String value = trimOrNull(modelTarget.path("dataSourceId").asText(null));
            if (value != null) return value;
        }
        if (task != null && task.getDestinationConfig() != null) {
            for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
                String value = trimOrNull(task.getDestinationConfig().path(key).asText(null));
                if (value != null) return value;
            }
        }
        return null;
    }

    private static String trimOrNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
