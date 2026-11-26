package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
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
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Non-destructive ODS template alignment for existing ingestion tasks (F2/S14/T04).
 * Only adds nullable columns and widens existing column types; never drops columns or narrows types.
 */
@Service
public class OdsTemplateAlignmentService {

    private static final Logger LOG = LoggerFactory.getLogger(OdsTemplateAlignmentService.class);
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");
    private static final Pattern VARCHAR_LEN = Pattern.compile("^varchar\\((\\d+)\\)$");
    private static final Pattern CHAR_LEN = Pattern.compile("^(?:char|character|bpchar)\\((\\d+)\\)$");
    private static final Pattern NUMERIC_PS = Pattern.compile("^numeric\\((\\d+),(\\d+)\\)$");

    private final IngestionTaskRepository taskRepository;
    private final IngestionTargetResolver targetResolver;
    private final IngestionSourceResolver sourceResolver;
    private final JdbcMetadataService metadataService;
    private final ModelTargetGuard modelTargetGuard;
    private final PlatformInfraClient platformInfraClient;
    private final IngestionAccessContractService accessContractService;
    private final ObjectMapper objectMapper;

    @Autowired
    public OdsTemplateAlignmentService(
        IngestionTaskRepository taskRepository,
        IngestionTargetResolver targetResolver,
        IngestionSourceResolver sourceResolver,
        JdbcMetadataService metadataService,
        ModelTargetGuard modelTargetGuard,
        PlatformInfraClient platformInfraClient,
        IngestionAccessContractService accessContractService,
        ObjectMapper objectMapper
    ) {
        this.taskRepository = taskRepository;
        this.targetResolver = targetResolver;
        this.sourceResolver = sourceResolver;
        this.metadataService = metadataService;
        this.modelTargetGuard = modelTargetGuard;
        this.platformInfraClient = platformInfraClient;
        this.accessContractService = accessContractService;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    public record TemplateColumn(
        String name,
        String label,
        String dataType,
        Integer length,
        Integer precision,
        Integer scale,
        Boolean nullable,
        String comment,
        String description,
        Boolean primaryKey,
        Boolean identity,
        String defaultValue
    ) {}

    public record AlignTemplateRequest(
        String templateId,
        String templateCode,
        String tableName,
        String revision,
        Boolean strict,
        List<TemplateColumn> columns
    ) {}

    public record WidenedColumn(String name, String fromType, String toType) {}

    public record NarrowingSkipped(String name, String existingType, String requestedType, String reason) {}

    public record AlignTemplateResult(
        Long taskId,
        String targetTable,
        boolean tableCreated,
        List<String> addedColumns,
        List<WidenedColumn> widenedColumns,
        List<String> preservedExtraColumns,
        List<NarrowingSkipped> skippedNarrowingColumns,
        List<String> warnings,
        Map<String, Object> odsTemplateRef
    ) {}

    @Transactional
    public AlignTemplateResult alignTaskToTemplate(Long taskId, AlignTemplateRequest request) {
        if (taskId == null) {
            throw new IllegalArgumentException("INGESTION_TEMPLATE_ALIGN_TASK_REQUIRED：任务 ID 不能为空");
        }
        IngestionTask task = taskRepository.findByIdForUpdate(taskId)
            .orElseThrow(() -> new IllegalArgumentException("任务不存在: " + taskId));

        ResolvedTemplateSpec spec = resolveTemplateSpec(task, request);
        validateTemplateColumns(spec.columns());

        List<IngestionTargetResolver.ResolvedTarget> targets = targetResolver.resolveTaskTargets(task);
        IngestionTargetResolver.ResolvedTarget target;
        if (!targets.isEmpty()) {
            target = targets.getFirst();
        } else if (StringUtils.hasText(spec.tableName())) {
            target = targetResolver.resolveExplicitTarget(spec.tableName(), null, null, null, task.getDestinationConfig());
        } else {
            throw new IllegalStateException("INGESTION_TEMPLATE_ALIGN_TARGET_REQUIRED：任务尚未配置目标表");
        }

        IngestionTargetResolver.requireNotSystemOrInternal(target.effectiveSchema(), target.tableName());
        UUID dsUuid = target.dataSourceUuid();
        if (dsUuid == null) {
            throw new IllegalStateException("INGESTION_TEMPLATE_ALIGN_DATASOURCE_REQUIRED：任务缺少已登记的目标数据源 ID");
        }
        JdbcMetadataService.JdbcConnectionInfo targetInfo = sourceResolver.resolveJdbcInfo(dsUuid);
        if (targetInfo == null || !StringUtils.hasText(targetInfo.jdbcUrl())
            || !targetInfo.jdbcUrl().toLowerCase(Locale.ROOT).startsWith("jdbc:postgresql:")) {
            throw new IllegalStateException("INGESTION_TEMPLATE_ALIGN_POSTGRES_REQUIRED：按模板补齐结构仅支持 PostgreSQL 目标库");
        }

        boolean strict = Boolean.TRUE.equals(request != null ? request.strict() : null);
        boolean tableCreated = false;
        boolean physicalMetadataChanged = false;
        List<String> addedColumns = new ArrayList<>();
        List<WidenedColumn> widenedColumns = new ArrayList<>();
        List<String> preservedExtraColumns = new ArrayList<>();
        List<NarrowingSkipped> skippedNarrowing = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        try (Connection connection = metadataService.openConnection(targetInfo)) {
            if (modelTargetGuard != null) {
                ModelTargetGuard.UnboundTargetPolicy policy = modelTargetGuard.checkUnboundTarget(
                    task, connection, target.effectiveSchema(), target.tableName()
                );
                if (!policy.allowed()) {
                    throw new IllegalStateException(
                        IngestionTargetResolver.forbiddenDerivedReason(target.effectiveSchema(), target.tableName())
                    );
                }
            }

            connection.setAutoCommit(false);
            try {
                String schema = target.effectiveSchema();
                String table = target.tableName();
                String quotedSchema = AtomicModelRefreshPlan.quote(schema);
                String quotedTable = quotedSchema + "." + AtomicModelRefreshPlan.quote(table);

                Map<String, ExistingColumn> existingColumns = loadExistingColumns(connection, schema, table);
                if (existingColumns.isEmpty()) {
                    if (!spec.registered() && (spec.templateId() != null || spec.templateCode() != null)) {
                        spec = loadRegisteredTemplate(spec);
                        validateTemplateColumns(spec.columns());
                    }
                    createTableFromTemplate(connection, quotedSchema, quotedTable, spec.columns());
                    tableCreated = true;
                    for (TemplateColumn col : spec.columns()) {
                        addedColumns.add(col.name().trim().toLowerCase(Locale.ROOT));
                    }
                } else {
                    Set<String> templateColNames = new LinkedHashSet<>();
                    for (TemplateColumn col : spec.columns()) {
                        String colName = col.name().trim().toLowerCase(Locale.ROOT);
                        templateColNames.add(colName);
                        String desiredType = renderSqlType(col);
                        ExistingColumn current = existingColumns.get(colName);
                        if (current == null) {
                            try (Statement stmt = connection.createStatement()) {
                                stmt.setQueryTimeout(15);
                                stmt.execute("ALTER TABLE " + quotedTable + " ADD COLUMN IF NOT EXISTS "
                                    + AtomicModelRefreshPlan.quote(colName) + " " + desiredType);
                            }
                            applyColumnComment(connection, quotedTable, colName, resolveComment(col));
                            addedColumns.add(colName);
                        } else if (!canonicalType(current.type()).equals(canonicalType(desiredType))) {
                            String currentType = current.type();
                            if (isSafeWidening(currentType, desiredType)) {
                                try (Statement stmt = connection.createStatement()) {
                                    stmt.setQueryTimeout(30);
                                    stmt.execute("ALTER TABLE " + quotedTable + " ALTER COLUMN "
                                        + AtomicModelRefreshPlan.quote(colName) + " TYPE " + desiredType);
                                }
                                applyColumnComment(connection, quotedTable, colName, resolveComment(col));
                                widenedColumns.add(new WidenedColumn(colName, currentType, desiredType));
                            } else {
                                String reason = "拒绝自动收窄或不兼容变更：" + currentType + " -> " + desiredType;
                                if (strict) {
                                    throw new IllegalStateException(
                                        "INGESTION_TEMPLATE_ALIGN_NARROWING_FORBIDDEN：字段 " + colName + " " + reason
                                    );
                                }
                                skippedNarrowing.add(new NarrowingSkipped(colName, currentType, desiredType, reason));
                                warnings.add("字段 " + colName + " " + reason + "，已保留原类型");
                            }
                        } else {
                            String desiredComment = resolveComment(col);
                            if (desiredComment != null && !desiredComment.equals(current.comment())) {
                                applyColumnComment(connection, quotedTable, colName, desiredComment);
                                physicalMetadataChanged = true;
                            }
                        }
                    }
                    if (!existingColumns.keySet().containsAll(List.of(DtsOdsTechnicalColumns.TASK_ID, DtsOdsTechnicalColumns.EXECUTION_ID))) {
                        ensureTechnicalColumns(connection, quotedTable, existingColumns.keySet());
                        physicalMetadataChanged = true;
                    }
                    // Record preserved extra columns (never drop!)
                    for (String existingCol : existingColumns.keySet()) {
                        if (!templateColNames.contains(existingCol) && !existingCol.startsWith("_dts_")) {
                            preservedExtraColumns.add(existingCol);
                        }
                    }
                }
                connection.commit();
            } catch (Exception ddlEx) {
                try {
                    connection.rollback();
                } catch (Exception rollbackEx) {
                    ddlEx.addSuppressed(rollbackEx);
                }
                throw ddlEx;
            }
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("INGESTION_TEMPLATE_ALIGN_FAILED：按模板补齐目标表结构失败：" + ex.getMessage(), ex);
        }

        ObjectNode destConfig = task.getDestinationConfig() != null && task.getDestinationConfig().isObject()
            ? (ObjectNode) task.getDestinationConfig().deepCopy()
            : objectMapper.createObjectNode();
        JsonNode previousRef = destConfig.path("odsTemplateRef");
        ObjectNode refNode = objectMapper.createObjectNode();
        if (StringUtils.hasText(spec.templateId())) refNode.put("templateId", spec.templateId());
        if (StringUtils.hasText(spec.templateCode())) refNode.put("templateCode", spec.templateCode());
        refNode.put("tableName", StringUtils.hasText(spec.tableName()) ? spec.tableName() : target.tableName());
        if (StringUtils.hasText(spec.revision())) refNode.put("revision", spec.revision());
        boolean referenceChanged = List.of("templateId", "templateCode", "tableName", "revision").stream()
            .anyMatch(key -> !Objects.equals(previousRef.path(key).asText(null), refNode.path(key).asText(null)));
        if (referenceChanged || tableCreated || !addedColumns.isEmpty() || !widenedColumns.isEmpty() || physicalMetadataChanged) {
            refNode.put("alignedAt", Instant.now().toString());
            destConfig.set("odsTemplateRef", refNode);
            task.setDestinationConfig(destConfig);
            taskRepository.save(task);

            if (accessContractService != null) {
                try {
                    boolean active = "active".equalsIgnoreCase(task.getStatus());
                    accessContractService.recordDraftRevision(task, null, false);
                    if (active) {
                        accessContractService.activateDraftRevision(task.getId());
                    }
                } catch (Exception ex) {
                    LOG.warn("Skipped revision snapshot sync after template alignment for task={}: {}", taskId, ex.getMessage());
                }
            }
        } else if (previousRef.hasNonNull("alignedAt")) {
            refNode.set("alignedAt", previousRef.get("alignedAt"));
        }

        Map<String, Object> refMap = new LinkedHashMap<>();
        if (StringUtils.hasText(spec.templateId())) refMap.put("templateId", spec.templateId());
        if (StringUtils.hasText(spec.templateCode())) refMap.put("templateCode", spec.templateCode());
        refMap.put("tableName", refNode.path("tableName").asText());
        if (StringUtils.hasText(spec.revision())) refMap.put("revision", spec.revision());
        if (refNode.hasNonNull("alignedAt")) refMap.put("alignedAt", refNode.path("alignedAt").asText());

        return new AlignTemplateResult(
            taskId,
            target.qualifiedName(),
            tableCreated,
            List.copyOf(addedColumns),
            List.copyOf(widenedColumns),
            List.copyOf(preservedExtraColumns),
            List.copyOf(skippedNarrowing),
            List.copyOf(warnings),
            Map.copyOf(refMap)
        );
    }

    private record ResolvedTemplateSpec(
        String templateId,
        String templateCode,
        String tableName,
        String revision,
        List<TemplateColumn> columns,
        boolean registered
    ) {}

    private ResolvedTemplateSpec resolveTemplateSpec(IngestionTask task, AlignTemplateRequest request) {
        String templateId = request == null ? null : trimOrNull(request.templateId());
        String templateCode = request == null ? null : trimOrNull(request.templateCode());
        String tableName = request == null ? null : trimOrNull(request.tableName());
        String revision = request == null ? null : trimOrNull(request.revision());
        List<TemplateColumn> cols = request != null && request.columns() != null ? request.columns() : List.of();

        if (task.getDestinationConfig() != null && task.getDestinationConfig().path("odsTemplateRef").isObject()) {
            JsonNode existingRef = task.getDestinationConfig().path("odsTemplateRef");
            if (templateId == null) templateId = trimOrNull(existingRef.path("templateId").asText(null));
            if (templateCode == null) templateCode = trimOrNull(existingRef.path("templateCode").asText(null));
            if (tableName == null) tableName = trimOrNull(existingRef.path("tableName").asText(null));
        }

        var spec = new ResolvedTemplateSpec(templateId, templateCode, tableName, revision, cols, false);
        if (cols.isEmpty() && (templateId != null || templateCode != null || tableName != null)) {
            return loadRegisteredTemplate(spec);
        }
        return spec;
    }

    private ResolvedTemplateSpec loadRegisteredTemplate(ResolvedTemplateSpec spec) {
        String lookupKey = spec.templateId() != null ? spec.templateId()
            : spec.templateCode() != null ? spec.templateCode() : spec.tableName();
        Integer revision = null;
        if (spec.revision() != null) {
            try {
                revision = Integer.valueOf(spec.revision());
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("INGESTION_TEMPLATE_ALIGN_REVISION_INVALID：ODS 模板版本格式无效", ex);
            }
        }
        JsonNode fetched = platformInfraClient == null ? null : platformInfraClient.fetchOdsTemplate(lookupKey, revision);
        if (fetched == null || !fetched.path("columns").isArray() || fetched.path("columns").isEmpty()) {
            throw new IllegalStateException("INGESTION_TEMPLATE_ALIGN_TEMPLATE_UNAVAILABLE：无法读取已登记的 ODS 模板，请刷新后重试");
        }
        String templateId = trimOrNull(fetched.path("id").asText(null));
        String templateCode = trimOrNull(fetched.path("code").asText(null));
        String tableName = trimOrNull(fetched.path("tableName").asText(null));
        String fetchedRevision = trimOrNull(fetched.path("revision").asText(null));
        if ((spec.templateId() != null && !spec.templateId().equals(templateId))
            || (spec.templateCode() != null && !spec.templateCode().equals(templateCode))
            || (revision != null && !revision.toString().equals(fetchedRevision))) {
            throw new IllegalStateException("INGESTION_TEMPLATE_ALIGN_REVISION_CHANGED：ODS 模板已变化，请刷新后重试");
        }
        List<TemplateColumn> columns = new ArrayList<>();
        for (JsonNode c : fetched.path("columns")) {
            if (!c.isObject()) continue;
            columns.add(new TemplateColumn(
                trimOrNull(c.path("name").asText(null)),
                trimOrNull(c.path("label").asText(null)),
                trimOrNull(c.path("dataType").asText(null)),
                c.hasNonNull("length") ? c.path("length").asInt() : null,
                c.hasNonNull("precision") ? c.path("precision").asInt() : null,
                c.hasNonNull("scale") ? c.path("scale").asInt() : null,
                c.hasNonNull("nullable") ? c.path("nullable").asBoolean() : Boolean.TRUE,
                trimOrNull(c.path("comment").asText(null)),
                trimOrNull(c.path("description").asText(null)),
                c.path("primaryKey").asBoolean(false),
                c.path("identity").asBoolean(false),
                trimOrNull(c.path("defaultValue").asText(null))
            ));
        }
        return new ResolvedTemplateSpec(templateId, templateCode, tableName, fetchedRevision, columns, true);
    }

    private static void validateTemplateColumns(List<TemplateColumn> columns) {
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("INGESTION_TEMPLATE_COLUMNS_REQUIRED：模板字段列表不能为空");
        }
        for (TemplateColumn col : columns) {
            if (col == null || !StringUtils.hasText(col.name()) || !SAFE_IDENTIFIER.matcher(col.name().trim()).matches()) {
                throw new IllegalArgumentException(
                    "INGESTION_TEMPLATE_COLUMN_INVALID：非法模板字段名 " + (col == null ? "null" : col.name())
                );
            }
        }
    }

    private void createTableFromTemplate(
        Connection connection,
        String quotedSchema,
        String quotedTable,
        List<TemplateColumn> columns
    ) throws Exception {
        try (Statement stmt = connection.createStatement()) {
            stmt.setQueryTimeout(15);
            stmt.execute("CREATE SCHEMA IF NOT EXISTS " + quotedSchema);
            List<String> defs = new ArrayList<>();
            List<String> primaryKeys = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (TemplateColumn col : columns) {
                String name = col.name().trim().toLowerCase(Locale.ROOT);
                if (!seen.add(name)) continue;
                String quotedName = AtomicModelRefreshPlan.quote(name);
                String type = renderSqlType(col);
                String definition = quotedName + " " + type;
                if (Boolean.TRUE.equals(col.identity())) {
                    definition += " GENERATED BY DEFAULT AS IDENTITY";
                }
                definition += renderColumnDefault(col.defaultValue(), type);
                if (Boolean.FALSE.equals(col.nullable())) definition += " NOT NULL";
                defs.add(definition);
                if (Boolean.TRUE.equals(col.primaryKey())) primaryKeys.add(quotedName);
            }
            if (seen.add(DtsOdsTechnicalColumns.TASK_ID)) defs.add("\"_dts_task_id\" VARCHAR(64)");
            if (seen.add(DtsOdsTechnicalColumns.EXECUTION_ID)) defs.add("\"_dts_execution_id\" VARCHAR(128)");
            if (seen.add(DtsOdsTechnicalColumns.BATCH_ID)) defs.add("\"_dts_batch_id\" VARCHAR(128)");
            if (seen.add(DtsOdsTechnicalColumns.IMPORT_TIME)) defs.add("\"_dts_import_time\" TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP");
            if (!primaryKeys.isEmpty()) defs.add("PRIMARY KEY (" + String.join(", ", primaryKeys) + ")");
            stmt.execute("CREATE TABLE " + quotedTable + " (" + String.join(", ", defs) + ")");
        }
        for (TemplateColumn col : columns) {
            applyColumnComment(connection, quotedTable, col.name().trim().toLowerCase(Locale.ROOT), resolveComment(col));
        }
    }

    private static String renderColumnDefault(String defaultValue, String type) {
        // The ODS model contract accepts these two default tokens, never a SQL expression from a request.
        if ("CURRENT_TIMESTAMP".equals(defaultValue) && ("TIMESTAMP".equals(type) || "TIMESTAMPTZ".equals(type))) {
            return " DEFAULT CURRENT_TIMESTAMP";
        }
        if ("EXCEL_SOURCE".equals(defaultValue) && ("TEXT".equals(type) || type.startsWith("VARCHAR("))) {
            return " DEFAULT 'excel'";
        }
        return "";
    }

    private void ensureTechnicalColumns(Connection connection, String quotedTable, Set<String> existingCols) throws Exception {
        try (Statement stmt = connection.createStatement()) {
            stmt.setQueryTimeout(15);
            if (!existingCols.contains(DtsOdsTechnicalColumns.TASK_ID)) {
                stmt.execute("ALTER TABLE " + quotedTable + " ADD COLUMN IF NOT EXISTS \"_dts_task_id\" VARCHAR(64)");
            }
            if (!existingCols.contains(DtsOdsTechnicalColumns.EXECUTION_ID)) {
                stmt.execute("ALTER TABLE " + quotedTable + " ADD COLUMN IF NOT EXISTS \"_dts_execution_id\" VARCHAR(128)");
            }
        }
    }

    private void applyColumnComment(Connection connection, String quotedTable, String colName, String comment) {
        if (!StringUtils.hasText(comment)) return;
        String escaped = comment.replace("'", "''");
        try (Statement stmt = connection.createStatement()) {
            stmt.setQueryTimeout(10);
            stmt.execute("COMMENT ON COLUMN " + quotedTable + "." + AtomicModelRefreshPlan.quote(colName) + " IS '" + escaped + "'");
        } catch (Exception ex) {
            LOG.debug("Failed to set comment on {}.{}: {}", quotedTable, colName, ex.getMessage());
        }
    }

    private record ExistingColumn(String type, String comment) {}

    private Map<String, ExistingColumn> loadExistingColumns(Connection connection, String schema, String table) throws Exception {
        Map<String, ExistingColumn> result = new LinkedHashMap<>();
        try (PreparedStatement stmt = connection.prepareStatement("""
            SELECT a.attname, pg_catalog.format_type(a.atttypid, a.atttypmod) AS physical_type,
                   pg_catalog.col_description(c.oid, a.attnum) AS column_comment
              FROM pg_catalog.pg_attribute a
              JOIN pg_catalog.pg_class c ON c.oid = a.attrelid
              JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
             WHERE n.nspname = ? AND c.relname = ? AND c.relkind IN ('r', 'p')
               AND a.attnum > 0 AND NOT a.attisdropped
             ORDER BY a.attnum
            """)) {
            stmt.setQueryTimeout(10);
            stmt.setString(1, schema);
            stmt.setString(2, table);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    result.put(rs.getString("attname").toLowerCase(Locale.ROOT),
                        new ExistingColumn(rs.getString("physical_type"), rs.getString("column_comment")));
                }
            }
        }
        return result;
    }

    static String renderSqlType(TemplateColumn col) {
        String raw = col.dataType() == null ? "" : col.dataType().trim().toLowerCase(Locale.ROOT);
        if (raw.isEmpty() || "string".equals(raw) || "text".equals(raw)) {
            if (col.length() != null && col.length() > 0) {
                return "VARCHAR(" + col.length() + ")";
            }
            return "TEXT";
        }
        if ("varchar".equals(raw) || "character varying".equals(raw)) {
            return col.length() != null && col.length() > 0 ? "VARCHAR(" + col.length() + ")" : "TEXT";
        }
        if ("int".equals(raw) || "integer".equals(raw) || "int4".equals(raw)) return "INTEGER";
        if ("bigint".equals(raw) || "long".equals(raw) || "int8".equals(raw)) return "BIGINT";
        if ("smallint".equals(raw) || "short".equals(raw) || "int2".equals(raw)) return "SMALLINT";
        if ("boolean".equals(raw) || "bool".equals(raw)) return "BOOLEAN";
        if ("date".equals(raw)) return "DATE";
        if ("timestamp".equals(raw) || "datetime".equals(raw)) return "TIMESTAMP";
        if ("timestamptz".equals(raw) || "timestamp with time zone".equals(raw)) return "TIMESTAMPTZ";
        if ("double".equals(raw) || "double precision".equals(raw) || "float8".equals(raw)) return "DOUBLE PRECISION";
        if ("float".equals(raw) || "real".equals(raw) || "float4".equals(raw)) return "REAL";
        if ("decimal".equals(raw) || "numeric".equals(raw)) {
            if (col.precision() != null && col.precision() > 0) {
                int scale = col.scale() == null ? 0 : Math.max(0, col.scale());
                return "NUMERIC(" + col.precision() + "," + scale + ")";
            }
            return "NUMERIC";
        }
        if ("jsonb".equals(raw) || "json".equals(raw)) return raw.toUpperCase(Locale.ROOT);
        // Allow already-parameterized safe PostgreSQL type specs like varchar(255), numeric(18,4)
        if (raw.matches("^(varchar|character varying|numeric|decimal)\\(\\d+(?:,\\s*\\d+)?\\)$")) {
            return raw.toUpperCase(Locale.ROOT);
        }
        return "TEXT";
    }

    static String canonicalType(String raw) {
        if (raw == null) return "";
        return raw.toLowerCase(Locale.ROOT)
            .replace("character varying", "varchar")
            .replace("double precision", "doubleprecision")
            .replace("timestamp without time zone", "timestamp")
            .replace("timestamp with time zone", "timestamptz")
            .replace("decimal", "numeric")
            .replace("int8", "bigint")
            .replace("int4", "integer")
            .replace("int2", "smallint")
            .replace("float8", "doubleprecision")
            .replace("float4", "real")
            .replaceAll("\\s+", "");
    }

    /**
     * Returns true ONLY when changing {@code fromRaw} to {@code toRaw} is a strictly non-destructive widening.
     */
    static boolean isSafeWidening(String fromRaw, String toRaw) {
        String from = canonicalType(fromRaw);
        String to = canonicalType(toRaw);
        if (from.equals(to)) return true;

        // Integer hierarchy
        if ("smallint".equals(from) && Set.of("integer", "bigint", "numeric", "doubleprecision", "text").contains(to)) return true;
        if ("integer".equals(from) && Set.of("bigint", "numeric", "doubleprecision", "text").contains(to)) return true;
        if ("bigint".equals(from) && Set.of("numeric", "text").contains(to)) return true;

        // Floating point hierarchy
        if ("real".equals(from) && Set.of("doubleprecision", "numeric", "text").contains(to)) return true;
        if ("doubleprecision".equals(from) && Set.of("numeric", "text").contains(to)) return true;

        // Date / Timestamp widening
        if ("date".equals(from) && Set.of("timestamp", "timestamptz", "text").contains(to)) return true;
        if ("timestamp".equals(from) && Set.of("timestamptz", "text").contains(to)) return true;

        // String / varchar widening
        Matcher fromVarchar = VARCHAR_LEN.matcher(from);
        Matcher toVarchar = VARCHAR_LEN.matcher(to);
        if (fromVarchar.matches()) {
            if ("text".equals(to) || "varchar".equals(to)) return true;
            if (toVarchar.matches()) {
                return Integer.parseInt(toVarchar.group(1)) > Integer.parseInt(fromVarchar.group(1));
            }
        }
        Matcher fromChar = CHAR_LEN.matcher(from);
        if (fromChar.matches()) {
            if ("text".equals(to) || "varchar".equals(to)) return true;
            if (toVarchar.matches()) {
                return Integer.parseInt(toVarchar.group(1)) >= Integer.parseInt(fromChar.group(1));
            }
        }
        if ("varchar".equals(from) && "text".equals(to)) return true;

        // Numeric widening
        Matcher fromNum = NUMERIC_PS.matcher(from);
        Matcher toNum = NUMERIC_PS.matcher(to);
        if (fromNum.matches()) {
            if ("numeric".equals(to) || "text".equals(to)) return true;
            if (toNum.matches()) {
                int p1 = Integer.parseInt(fromNum.group(1));
                int s1 = Integer.parseInt(fromNum.group(2));
                int p2 = Integer.parseInt(toNum.group(1));
                int s2 = Integer.parseInt(toNum.group(2));
                return p2 >= p1 && s2 >= s1 && (p2 - s2) >= (p1 - s1);
            }
        }
        if ("numeric".equals(from) && "text".equals(to)) return true;

        return false;
    }

    private static String resolveComment(TemplateColumn col) {
        if (StringUtils.hasText(col.comment())) return col.comment().trim();
        if (StringUtils.hasText(col.label())) return col.label().trim();
        if (StringUtils.hasText(col.description())) return col.description().trim();
        return null;
    }

    private static String trimOrNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
