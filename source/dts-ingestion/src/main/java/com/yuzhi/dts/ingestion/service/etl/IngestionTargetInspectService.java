package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.security.DepartmentVisibilitySupport;
import com.yuzhi.dts.ingestion.security.SecurityUtils;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Non-blocking read-only pre-save inspection for Database, API and File ingestion targets.
 */
@Service
@Transactional(readOnly = true)
public class IngestionTargetInspectService {

    public static final int MAX_TARGETS_PER_REQUEST = 1000;
    private static final Logger LOG = LoggerFactory.getLogger(IngestionTargetInspectService.class);
    private static final List<String> ACTIVE_EXECUTION_STATUSES = List.of(
        "preparing", "pending", "queued", "running", "cancel_requested"
    );
    private static final Set<String> API_RAW_REQUIRED_COLUMNS = Set.of(
        "_dts_raw_record", "_dts_source_resource", "_dts_record_hash"
    );

    private final IngestionTargetResolver targetResolver;
    private final IngestionTaskRepository taskRepository;
    private final IngestionExecutionRepository executionRepository;
    private final IngestionSourceResolver sourceResolver;
    private final JdbcMetadataService metadataService;
    private final PlatformInfraClient platformInfraClient;

    public IngestionTargetInspectService(
        IngestionTargetResolver targetResolver,
        IngestionTaskRepository taskRepository,
        IngestionExecutionRepository executionRepository,
        IngestionSourceResolver sourceResolver,
        JdbcMetadataService metadataService,
        PlatformInfraClient platformInfraClient
    ) {
        this.targetResolver = targetResolver;
        this.taskRepository = taskRepository;
        this.executionRepository = executionRepository;
        this.sourceResolver = sourceResolver;
        this.metadataService = metadataService;
        this.platformInfraClient = platformInfraClient;
    }

    public record InspectRequest(
        Long taskId,
        String targetDataSourceId,
        String kind,
        String syncMode,
        String landingMode,
        String schema,
        List<JsonNode> targets
    ) {}

    public record RelatedTaskInfo(
        Long taskId,
        String taskName,
        String displayLabel,
        String status,
        String sourceKind,
        String syncMode,
        boolean crossDepartment
    ) {}

    public record ActiveExecutionInfo(
        Long taskId,
        String taskName,
        String displayLabel,
        Long executionId,
        String status,
        Instant startTime
    ) {}

    public record DownstreamModelInfo(String modelName, String layer) {}

    public record InspectItem(
        String target,
        String schema,
        String table,
        String category,
        boolean forbidden,
        String forbiddenReason,
        boolean exists,
        boolean hasTaskIdColumn,
        boolean hasApiRawColumns,
        List<RelatedTaskInfo> relatedTasks,
        List<ActiveExecutionInfo> activeExecutions,
        List<DownstreamModelInfo> downstreamModels
    ) {}

    public record InspectResponse(
        boolean inspectionSkipped,
        boolean downstreamUnverified,
        List<InspectItem> items
    ) {}

    private record PhysicalTableInfo(boolean exists, boolean hasTaskIdColumn, boolean hasApiRawColumns) {}

    public InspectResponse inspect(InspectRequest request) {
        if (request == null || request.targets() == null || request.targets().isEmpty()) {
            return new InspectResponse(false, false, List.of());
        }
        if (request.targets().size() > MAX_TARGETS_PER_REQUEST) {
            throw new IllegalArgumentException(
                "INGESTION_TARGET_INSPECT_LIMIT_EXCEEDED：单次预检目标表数量不能超过 " + MAX_TARGETS_PER_REQUEST + " 张"
            );
        }

        String defaultSchema = IngestionTargetResolver.normalizeIdentifier(request.schema(), IngestionTargetResolver.DEFAULT_SCHEMA);
        String effectiveDs = targetResolver.resolveEffectiveDataSourceId(null, request.targetDataSourceId());

        List<IngestionTargetResolver.ResolvedTarget> requested = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        for (JsonNode entry : request.targets()) {
            IngestionTargetResolver.ResolvedTarget parsed = parseRequestTarget(entry, effectiveDs, defaultSchema);
            if (parsed != null && seenKeys.add(parsed.physicalKey())) {
                requested.add(parsed);
            }
        }
        if (requested.isEmpty()) {
            return new InspectResponse(false, false, List.of());
        }

        // 1. Inspect target database physical table existence and technical columns (non-blocking if unreachable)
        boolean inspectionSkipped = false;
        String resolvedDatabase = null;
        Map<String, PhysicalTableInfo> physicalByQualified = new LinkedHashMap<>();
        UUID dsUuid = requested.getFirst().dataSourceUuid();
        if (dsUuid == null || sourceResolver == null || metadataService == null) {
            inspectionSkipped = true;
        } else {
            try {
                JdbcMetadataService.JdbcConnectionInfo info = sourceResolver.resolveJdbcInfo(dsUuid);
                if (info == null || !StringUtils.hasText(info.jdbcUrl())) {
                    inspectionSkipped = true;
                } else {
                    try (Connection connection = metadataService.openConnection(info)) {
                        resolvedDatabase = connection.getCatalog();
                        physicalByQualified.putAll(inspectPhysicalTables(connection, requested));
                    }
                }
            } catch (Exception ex) {
                LOG.warn("Target database inspection skipped for dataSourceId={}: {}", dsUuid, ex.getMessage());
                inspectionSkipped = true;
            }
        }

        // 2. Read-only platform structure policy (only check non-system targets)
        List<PlatformInfraClient.TargetPolicyQuery> policyQueries = new ArrayList<>();
        for (var target : requested) {
            if (!IngestionTargetResolver.isForbiddenSystemOrInternal(target.effectiveSchema(), target.tableName())) {
                String db = StringUtils.hasText(resolvedDatabase)
                    ? resolvedDatabase
                    : (StringUtils.hasText(target.database()) ? target.database() : "default");
                policyQueries.add(new PlatformInfraClient.TargetPolicyQuery(db, target.effectiveSchema(), target.tableName()));
            }
        }
        PlatformInfraClient.TargetStructurePolicyResult policyResult = platformInfraClient == null
            ? PlatformInfraClient.TargetStructurePolicyResult.unreachable()
            : platformInfraClient.inspectTargetStructurePolicy(dsUuid, policyQueries, request.taskId());
        boolean downstreamUnverified = !policyResult.platformReachable();

        // 3. Collect related non-deleted tasks and active executions across all 3 task types
        boolean globalVisibility = SecurityUtils.hasGlobalDataVisibility();
        String viewerDept = SecurityUtils.getCurrentUserDepartment().orElse(null);

        Map<String, List<RelatedTaskInfo>> relatedByKey = new LinkedHashMap<>();
        List<IngestionTask> allTasks = taskRepository.findAll();
        for (IngestionTask task : allTasks) {
            if (task == null || task.getId() == null) continue;
            if ("deleted".equalsIgnoreCase(task.getStatus())) continue;
            if (Objects.equals(task.getId(), request.taskId())) continue;
            List<IngestionTargetResolver.ResolvedTarget> taskTargets;
            try {
                taskTargets = targetResolver.resolveTaskTargets(task);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (taskTargets.isEmpty()) continue;
            DepartmentVisibilitySupport.MaskedTaskIdentity identity = DepartmentVisibilitySupport.maskTask(
                task.getId(), task.getName(), task.getOwnerDept(), globalVisibility, viewerDept
            );
            String sourceKind = IngestionTargetResolver.resolveSourceKind(task.getSourceType(), task.getSourceConfig());
            RelatedTaskInfo info = new RelatedTaskInfo(
                task.getId(),
                identity.taskName(),
                identity.displayLabel(),
                task.getStatus(),
                sourceKind,
                task.getSyncMode(),
                identity.crossDepartment()
            );
            for (var tt : taskTargets) {
                if (seenKeys.contains(tt.physicalKey())) {
                    relatedByKey.computeIfAbsent(tt.physicalKey(), k -> new ArrayList<>()).add(info);
                }
            }
        }

        Map<String, List<ActiveExecutionInfo>> activeByKey = new LinkedHashMap<>();
        List<IngestionExecution> activeExecutions = executionRepository.findByStatusesIgnoreCase(ACTIVE_EXECUTION_STATUSES);
        for (IngestionExecution exec : activeExecutions) {
            if (exec == null || exec.getTask() == null || exec.getTask().getId() == null) continue;
            IngestionTask execTask = exec.getTask();
            List<IngestionTargetResolver.ResolvedTarget> execTargets;
            try {
                execTargets = targetResolver.resolveTaskTargets(execTask);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (execTargets.isEmpty()) continue;
            DepartmentVisibilitySupport.MaskedTaskIdentity identity = DepartmentVisibilitySupport.maskTask(
                execTask.getId(), execTask.getName(), execTask.getOwnerDept(), globalVisibility, viewerDept
            );
            ActiveExecutionInfo execInfo = new ActiveExecutionInfo(
                execTask.getId(),
                identity.taskName(),
                identity.displayLabel(),
                exec.getId(),
                exec.getStatus(),
                exec.getStartTime() != null ? exec.getStartTime() : exec.getCreatedAt()
            );
            for (var et : execTargets) {
                if (seenKeys.contains(et.physicalKey())) {
                    activeByKey.computeIfAbsent(et.physicalKey(), k -> new ArrayList<>()).add(execInfo);
                }
            }
        }

        // 4. Assemble per-target inspection items
        List<InspectItem> items = new ArrayList<>(requested.size());
        for (var target : requested) {
            String key = target.physicalKey();
            String qualified = target.qualifiedName();
            PhysicalTableInfo physical = physicalByQualified.getOrDefault(
                qualified.toLowerCase(Locale.ROOT),
                new PhysicalTableInfo(false, false, false)
            );
            List<RelatedTaskInfo> related = relatedByKey.getOrDefault(key, List.of());
            List<ActiveExecutionInfo> active = activeByKey.getOrDefault(key, List.of());

            String category;
            boolean forbidden;
            String forbiddenReason;
            List<DownstreamModelInfo> downstreamModels = List.of();

            if (IngestionTargetResolver.isForbiddenSystemOrInternal(target.effectiveSchema(), target.tableName())) {
                category = "SYSTEM_INTERNAL";
                forbidden = true;
                forbiddenReason = IngestionTargetResolver.forbiddenSystemOrInternalReason(
                    target.effectiveSchema(), target.tableName()
                );
            } else {
                PlatformInfraClient.TargetStructurePolicyItem policyItem =
                    policyResult.find(target.effectiveSchema(), target.tableName());
                if (policyItem != null && policyItem.downstreamModels() != null) {
                    downstreamModels = policyItem.downstreamModels().stream()
                        .map(m -> new DownstreamModelInfo(
                            DepartmentVisibilitySupport.canViewDepartment(m.ownerDept(), globalVisibility, viewerDept)
                                ? m.modelName()
                                : "其他部门模型",
                            m.layer()
                        ))
                        .toList();
                }
                if (policyItem != null && policyItem.isModelDerived()) {
                    category = "MODEL_DERIVED";
                    forbidden = true;
                    forbiddenReason = IngestionTargetResolver.forbiddenDerivedReason(
                        target.effectiveSchema(), target.tableName()
                    );
                } else {
                    category = (!physical.exists() || !related.isEmpty()) ? "SOURCE_MANAGED" : "EXTERNAL_UNREGISTERED";
                    forbidden = false;
                    forbiddenReason = null;
                }
            }

            items.add(new InspectItem(
                qualified,
                target.effectiveSchema(),
                target.tableName(),
                category,
                forbidden,
                forbiddenReason,
                physical.exists(),
                physical.hasTaskIdColumn(),
                physical.hasApiRawColumns(),
                related,
                active,
                downstreamModels
            ));
        }

        return new InspectResponse(inspectionSkipped, downstreamUnverified, List.copyOf(items));
    }

    private IngestionTargetResolver.ResolvedTarget parseRequestTarget(
        JsonNode entry,
        String effectiveDs,
        String defaultSchema
    ) {
        if (entry == null || entry.isNull()) {
            return null;
        }
        if (entry.isTextual()) {
            return targetResolver.parseQualifiedTarget(entry.asText(), effectiveDs, null, defaultSchema);
        }
        if (entry.isObject()) {
            String explicitSchema = text(entry, "schema", "schemaName");
            String explicitDb = text(entry, "database", "databaseName");
            String rawTable = text(entry, "qualifiedName", "target", "table", "tableName", "name");
            if (!StringUtils.hasText(rawTable)) {
                return null;
            }
            String schemaToUse = StringUtils.hasText(explicitSchema)
                ? IngestionTargetResolver.normalizeIdentifier(explicitSchema, defaultSchema)
                : defaultSchema;
            return targetResolver.parseQualifiedTarget(rawTable, effectiveDs, explicitDb, schemaToUse);
        }
        return null;
    }

    private Map<String, PhysicalTableInfo> inspectPhysicalTables(
        Connection connection,
        Collection<IngestionTargetResolver.ResolvedTarget> targets
    ) throws Exception {
        Map<String, Set<String>> columnsByTable = new LinkedHashMap<>();
        Set<String> existingTables = new LinkedHashSet<>();

        Set<String> schemas = new LinkedHashSet<>();
        Set<String> tables = new LinkedHashSet<>();
        for (var t : targets) {
            schemas.add(t.effectiveSchema());
            tables.add(t.tableName());
        }

        String sql = """
            SELECT n.nspname AS schema_name, c.relname AS table_name, a.attname AS column_name
              FROM pg_catalog.pg_class c
              JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
              LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
             WHERE c.relkind IN ('r', 'p', 'v', 'm', 'f')
               AND n.nspname = ANY (?)
               AND c.relname = ANY (?)
            """;
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setQueryTimeout(10);
            stmt.setArray(1, connection.createArrayOf("text", schemas.toArray(String[]::new)));
            stmt.setArray(2, connection.createArrayOf("text", tables.toArray(String[]::new)));
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    String schema = rs.getString("schema_name");
                    String table = rs.getString("table_name");
                    String col = rs.getString("column_name");
                    String key = (schema + "." + table).toLowerCase(Locale.ROOT);
                    existingTables.add(key);
                    if (StringUtils.hasText(col)) {
                        columnsByTable.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(col.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }

        Map<String, PhysicalTableInfo> result = new LinkedHashMap<>();
        for (String key : existingTables) {
            Set<String> cols = columnsByTable.getOrDefault(key, Set.of());
            boolean hasTaskId = cols.contains(DtsOdsTechnicalColumns.TASK_ID);
            boolean hasApiRaw = cols.containsAll(API_RAW_REQUIRED_COLUMNS);
            result.put(key, new PhysicalTableInfo(true, hasTaskId, hasApiRaw));
        }
        return result;
    }

    private static String text(JsonNode node, String... keys) {
        for (String key : keys) {
            JsonNode value = node.get(key);
            if (value != null && value.isValueNode() && !value.isNull() && StringUtils.hasText(value.asText())) {
                return value.asText().trim();
            }
        }
        return null;
    }
}
