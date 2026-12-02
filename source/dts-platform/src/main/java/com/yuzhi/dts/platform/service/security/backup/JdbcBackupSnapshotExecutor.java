package com.yuzhi.dts.platform.service.security.backup;

import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Pure Java JDBC logical snapshot backup and verification/restore executor.
 *
 * <p>Produces real GZIP-compressed JSON snapshot files ({@code .json.gz}) directly via read-only
 * JDBC queries when container images do not bundle {@code pg_dump} or {@code bin/dts-backup}.
 */
@Component
public class JdbcBackupSnapshotExecutor {

    private static final Logger log = LoggerFactory.getLogger(JdbcBackupSnapshotExecutor.class);

    public static final String ENGINE_NAME = "JDBC_SNAPSHOT";
    public static final String SNAPSHOT_FORMAT = "dts-jdbc-snapshot-v1";
    public static final int DEFAULT_MAX_ROWS_PER_TABLE = 50_000;
    private static final int MAX_TABLES_PER_SNAPSHOT = 500;
    private static final int MAX_LOB_BYTES = 1024 * 1024;
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,127}$");
    private static final Pattern SAFE_ISOLATED_SCHEMA = Pattern.compile("^[a-z_][a-z0-9_]{0,62}$");
    private static final Pattern BACKUP_TS_PATTERN = Pattern.compile("^[0-9]{8}-[0-9]{6}$");
    private static final List<String> INCREMENTAL_TIME_COLUMNS = List.of(
        "last_modified_date",
        "updated_at"
    );
    private static final List<String> CONFIG_TABLE_PREFIXES = List.of(
        "security_",
        "iam_",
        "sys_",
        "system_",
        "portal_",
        "infra_",
        "config_",
        "dts_config",
        "ops_alert_rule",
        "gov_rule",
        "std_"
    );
    private static final List<String> CONFIG_TABLE_KEYWORDS = List.of(
        "config",
        "setting",
        "policy",
        "plan",
        "rule",
        "menu",
        "role",
        "dict"
    );

    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final Path fallbackDirectory;
    private final int maxRowsPerTable;

    public JdbcBackupSnapshotExecutor(@Nullable DataSource dataSource, ObjectMapper objectMapper) {
        this(dataSource, objectMapper, "", DEFAULT_MAX_ROWS_PER_TABLE);
    }

    @Autowired
    public JdbcBackupSnapshotExecutor(
        @Nullable DataSource dataSource,
        ObjectMapper objectMapper,
        @Value("${dts.backup.fallback-dir:}") String fallbackDir,
        @Value("${dts.backup.max-rows-per-table:50000}") int maxRowsPerTable
    ) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.fallbackDirectory = resolveFallbackDirectory(fallbackDir);
        this.maxRowsPerTable = maxRowsPerTable > 0 ? maxRowsPerTable : DEFAULT_MAX_ROWS_PER_TABLE;
    }

    public BackupCommandExecutor.BackupExecutionResult execute(BackupCommandExecutor.BackupExecutionRequest request) {
        if (request == null || request.targetArtifactPath() == null) {
            return new BackupCommandExecutor.BackupExecutionResult(-1, false, "", "", null, "JDBC 快照备份执行参数缺失");
        }
        if (dataSource == null) {
            return new BackupCommandExecutor.BackupExecutionResult(
                -1,
                false,
                "",
                "",
                request.targetArtifactPath(),
                "数据源 DataSource 不可用，无法执行内置 JDBC 逻辑快照备份"
            );
        }

        String requestedMode = normalizeBackupType(request.backupType());
        String scopeType = normalizeScopeType(request.scopeType());
        String targetKey = StringUtils.hasText(request.targetKey()) ? request.targetKey().trim() : "default";
        boolean hasIncrementalParent =
            "INCREMENTAL".equals(requestedMode) && request.baseRunId() != null && request.sinceTimestamp() != null;
        String effectiveMode = "INCREMENTAL".equals(requestedMode)
            ? (hasIncrementalParent ? "INCREMENTAL" : "FULL_BASELINE")
            : "FULL";

        ResolvedArtifactPath resolvedPath;
        try {
            resolvedPath = resolveWritableArtifactPath(request.targetArtifactPath());
        } catch (Exception ex) {
            return new BackupCommandExecutor.BackupExecutionResult(
                -1,
                false,
                "",
                "",
                request.targetArtifactPath(),
                "无法准备备份存储目录：" + ex.getMessage()
            );
        }

        Path finalArtifactPath = resolvedPath.actualPath();
        Path tempArtifactPath = finalArtifactPath.resolveSibling(finalArtifactPath.getFileName().toString() + ".tmp");
        Instant exportedAt = Instant.now();

        int exportedTables = 0;
        long totalRows = 0L;
        int truncatedTables = 0;

        try (Connection conn = dataSource.getConnection()) {
            boolean previousReadOnly = false;
            boolean changedReadOnly = false;
            try {
                previousReadOnly = conn.isReadOnly();
                if (!previousReadOnly) {
                    conn.setReadOnly(true);
                    changedReadOnly = true;
                }
            } catch (SQLException ignored) {
                // Some drivers or pooled proxies disallow toggling readOnly; queries remain strictly SELECT-only.
            }

            try {
                List<TableRef> allSafeTables = discoverSafeTables(conn);
                List<TableRef> selectedTables = filterTablesByScope(allSafeTables, scopeType, targetKey);
                if (selectedTables.size() > MAX_TABLES_PER_SNAPSHOT) {
                    selectedTables = selectedTables.subList(0, MAX_TABLES_PER_SNAPSHOT);
                }

                try (
                    OutputStream fileOut = Files.newOutputStream(tempArtifactPath);
                    BufferedOutputStream bufferedOut = new BufferedOutputStream(fileOut, 16384);
                    GZIPOutputStream gzipOut = new GZIPOutputStream(bufferedOut);
                    JsonGenerator gen = objectMapper.getFactory().createGenerator(gzipOut, JsonEncoding.UTF8)
                ) {
                    gen.writeStartObject();
                    gen.writeStringField("format", SNAPSHOT_FORMAT);

                    // Manifest
                    gen.writeObjectFieldStart("manifest");
                    gen.writeStringField("engine", ENGINE_NAME);
                    if (request.planId() != null) {
                        gen.writeStringField("planId", request.planId().toString());
                    }
                    gen.writeStringField("targetKey", targetKey);
                    gen.writeStringField("requestedMode", requestedMode);
                    gen.writeStringField("effectiveMode", effectiveMode);
                    gen.writeStringField("scopeType", scopeType);
                    gen.writeStringField("exportedAt", exportedAt.toString());
                    gen.writeNumberField("maxRowsPerTable", maxRowsPerTable);
                    gen.writeStringField("requestedStoragePath", resolvedPath.requestedPath());
                    gen.writeStringField("actualArtifactPath", finalArtifactPath.toAbsolutePath().toString());
                    gen.writeBooleanField("storageFallbackUsed", resolvedPath.fallbackUsed());
                    if (hasIncrementalParent) {
                        gen.writeStringField("parentRunId", request.baseRunId().toString());
                        if (StringUtils.hasText(request.baseArtifactUri())) {
                            gen.writeStringField("parentArtifactUri", request.baseArtifactUri().trim());
                        }
                        if (StringUtils.hasText(request.baseChecksum())) {
                            gen.writeStringField("parentChecksum", request.baseChecksum().trim());
                        }
                        gen.writeStringField("sinceTimestamp", request.sinceTimestamp().toString());
                    }
                    gen.writeEndObject();

                    // Tables
                    gen.writeArrayFieldStart("tables");
                    for (TableRef table : selectedTables) {
                        TableExportStats stats = exportSingleTable(
                            conn,
                            table,
                            effectiveMode,
                            hasIncrementalParent ? request.sinceTimestamp() : null,
                            exportedAt,
                            gen
                        );
                        exportedTables++;
                        totalRows += stats.rowCount();
                        if (stats.truncated()) {
                            truncatedTables++;
                        }
                    }
                    gen.writeEndArray();

                    // Summary
                    gen.writeObjectFieldStart("summary");
                    gen.writeNumberField("tableCount", exportedTables);
                    gen.writeNumberField("totalRows", totalRows);
                    gen.writeNumberField("truncatedTables", truncatedTables);
                    gen.writeEndObject();

                    gen.writeEndObject();
                    gen.flush();
                }

                Files.move(tempArtifactPath, finalArtifactPath, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                if (changedReadOnly) {
                    try {
                        conn.setReadOnly(previousReadOnly);
                    } catch (SQLException ignored) {
                        // ignore cleanup error
                    }
                }
            }
        } catch (Exception ex) {
            deleteQuietly(tempArtifactPath);
            log.warn("JDBC snapshot backup failed for plan={} target={}: {}", request.planId(), targetKey, ex.getMessage());
            return new BackupCommandExecutor.BackupExecutionResult(
                -1,
                false,
                "",
                ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName(),
                finalArtifactPath,
                "JDBC 逻辑快照备份失败：" + (StringUtils.hasText(ex.getMessage()) ? ex.getMessage() : ex.getClass().getSimpleName())
            );
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("engine", ENGINE_NAME);
        metadata.put("format", SNAPSHOT_FORMAT);
        metadata.put("requestedMode", requestedMode);
        metadata.put("effectiveMode", effectiveMode);
        metadata.put("scopeType", scopeType);
        metadata.put("tableCount", exportedTables);
        metadata.put("totalRows", totalRows);
        metadata.put("truncatedTables", truncatedTables);
        metadata.put("storageFallbackUsed", resolvedPath.fallbackUsed());
        metadata.put("requestedStoragePath", resolvedPath.requestedPath());
        metadata.put("actualArtifactPath", finalArtifactPath.toAbsolutePath().toString());
        if (hasIncrementalParent) {
            metadata.put("parentRunId", request.baseRunId().toString());
            if (StringUtils.hasText(request.baseArtifactUri())) {
                metadata.put("parentArtifactUri", request.baseArtifactUri().trim());
            }
            if (StringUtils.hasText(request.baseChecksum())) {
                metadata.put("parentChecksum", request.baseChecksum().trim());
            }
            metadata.put("sinceTimestamp", request.sinceTimestamp().toString());
        }

        String stdout = String.format(
            "engine=%s mode=%s scope=%s tables=%d rows=%d artifact=%s",
            ENGINE_NAME,
            effectiveMode,
            scopeType,
            exportedTables,
            totalRows,
            finalArtifactPath.toAbsolutePath()
        );
        return new BackupCommandExecutor.BackupExecutionResult(0, false, stdout, "", finalArtifactPath, null, metadata);
    }

    /**
     * Verifies the target backup artifact and its entire incremental chain (existence, streaming SHA-256
     * checksum equality, and GZIP JSON snapshot integrity). When {@code dryRun} is true, executes zero-write
     * verification and optional live schema compatibility check. When {@code dryRun} is false, replays the
     * full + incremental snapshot chain transactionally into an isolated restore schema (auto-derived as
     * {@code dts_restore_<runIdPrefix>} when {@code targetSchema} is omitted).
     */
    public Map<String, Object> verifyAndRestore(SecurityBackupRun run, List<SecurityBackupRun> chain, boolean dryRun) {
        return verifyAndRestore(run, chain, dryRun, null);
    }

    public Map<String, Object> verifyAndRestore(
        SecurityBackupRun run,
        List<SecurityBackupRun> chain,
        boolean dryRun,
        @Nullable String targetSchema
    ) {
        if (run == null) {
            throw new IllegalArgumentException("备份运行记录不能为空");
        }
        String validatedTargetSchema = validateIsolatedTargetSchema(targetSchema);

        List<SecurityBackupRun> orderedChain = normalizeChain(run, chain);
        List<Map<String, Object>> chainReports = new ArrayList<>();
        Map<String, AggregatedTable> aggregatedTables = new LinkedHashMap<>();
        List<TableSnapshotSlice> replaySlices = new ArrayList<>();

        String previousSha = null;
        String targetActualSha = null;
        String targetExpectedSha = null;
        long targetFileSize = 0L;
        String targetEffectiveMode = null;
        String targetEngine = null;
        String targetArtifactFormat = null;
        boolean targetIsSnapshot = false;

        for (int idx = 0; idx < orderedChain.size(); idx++) {
            SecurityBackupRun node = orderedChain.get(idx);
            String artifactUri = node.getArtifactUri();
            if (!StringUtils.hasText(artifactUri)) {
                throw new IllegalStateException("备份记录缺少制品文件路径（artifactUri），运行 ID=" + node.getId());
            }

            Path artifactPath = Path.of(artifactUri.trim());
            if (!Files.exists(artifactPath) || !Files.isRegularFile(artifactPath)) {
                throw new IllegalStateException("备份制品文件不存在：" + artifactPath.toAbsolutePath());
            }

            long fileSize;
            try {
                fileSize = Files.size(artifactPath);
            } catch (IOException ex) {
                throw new IllegalStateException("无法读取备份制品文件大小：" + artifactPath.toAbsolutePath(), ex);
            }
            if (fileSize <= 0L) {
                throw new IllegalStateException("备份制品文件为空（0 字节）：" + artifactPath.toAbsolutePath());
            }

            Map<String, Object> nodeDetails = parseJsonMap(node.getDetailsJson());
            String expectedChecksum = extractChecksum(nodeDetails);
            if (!StringUtils.hasText(expectedChecksum)) {
                throw new IllegalStateException("备份记录缺少 SHA-256 校验和，无法验证完整性，运行 ID=" + node.getId());
            }

            String actualChecksum;
            try {
                actualChecksum = computeFileSha256(artifactPath);
            } catch (IOException ex) {
                throw new IllegalStateException("计算备份制品 SHA-256 校验和失败：" + ex.getMessage(), ex);
            }

            if (!expectedChecksum.equalsIgnoreCase(actualChecksum)) {
                throw new IllegalStateException(
                    "备份制品 SHA-256 校验和不一致（文件可能已被篡改）：文件=" +
                    artifactPath.toAbsolutePath() +
                    "，期望=" +
                    expectedChecksum +
                    "，实际=" +
                    actualChecksum
                );
            }

            String nodeEngine = stringVal(nodeDetails.get("engine"));
            boolean expectSnapshot = isExpectedSnapshot(artifactPath, nodeEngine);
            boolean gzipMagic = hasGzipMagic(artifactPath);

            Map<String, Object> nodeReport = new LinkedHashMap<>();
            nodeReport.put("runId", node.getId() != null ? node.getId().toString() : null);
            nodeReport.put("artifactUri", artifactPath.toAbsolutePath().toString());
            nodeReport.put("checksum", actualChecksum);
            nodeReport.put("expectedChecksum", expectedChecksum);
            nodeReport.put("checksumMatched", Boolean.TRUE);
            nodeReport.put("fileSizeBytes", fileSize);

            if (expectSnapshot || gzipMagic) {
                JsonNode root = parseSnapshotJson(artifactPath, expectSnapshot);
                if (root != null) {
                    JsonNode manifest = root.path("manifest");
                    JsonNode tablesNode = root.path("tables");
                    if (!manifest.isObject() || !tablesNode.isArray()) {
                        throw new IllegalStateException("备份快照 JSON 结构不合法（缺少 manifest 或 tables）：" + artifactPath.toAbsolutePath());
                    }

                    String manifestParentChecksum = textOrNull(manifest.get("parentChecksum"));
                    String manifestParentUri = textOrNull(manifest.get("parentArtifactUri"));
                    if (StringUtils.hasText(manifestParentChecksum)) {
                        if (previousSha != null && !manifestParentChecksum.equalsIgnoreCase(previousSha)) {
                            throw new IllegalStateException(
                                "增量备份链父节点校验和不匹配：快照声明=" + manifestParentChecksum + "，实际父节点=" + previousSha
                            );
                        }
                        if (previousSha == null && StringUtils.hasText(manifestParentUri)) {
                            verifyParentFileDirectly(manifestParentUri, manifestParentChecksum);
                        }
                    }

                    String nodeMode = textOrNull(manifest.get("effectiveMode"));
                    int nodeTableCount = 0;
                    long nodeRowCount = 0L;
                    for (JsonNode tbl : tablesNode) {
                        String schema = textOrNull(tbl.get("schema"));
                        String tableName = textOrNull(tbl.get("table"));
                        if (!StringUtils.hasText(tableName)) {
                            throw new IllegalStateException("备份快照包含无效表定义（缺少 table 名称）");
                        }
                        String safeSchema = StringUtils.hasText(schema) ? schema : "public";
                        String key = safeSchema + "." + tableName;
                        String filterMode = textOrNull(tbl.get("filterMode"));
                        String primaryKeyColumn = textOrNull(tbl.get("primaryKeyColumn"));
                        if (primaryKeyColumn != null && !isSafeIdentifier(primaryKeyColumn)) {
                            primaryKeyColumn = null;
                        }
                        JsonNode rowsNode = tbl.path("rows");
                        long rowCount = rowsNode.isArray() ? rowsNode.size() : tbl.path("rowCount").asLong(0L);
                        List<ColumnMeta> colMetas = extractColumnMetas(tbl.path("columns"));
                        List<String> colNames = colMetas.stream().map(ColumnMeta::name).toList();

                        AggregatedTable agg = aggregatedTables.computeIfAbsent(key, k -> new AggregatedTable(safeSchema, tableName));
                        agg.addColumns(colNames);
                        agg.addRows(rowCount);
                        if (StringUtils.hasText(filterMode)) {
                            agg.setLastFilterMode(filterMode);
                        }
                        if (primaryKeyColumn != null) {
                            agg.setPrimaryKeyColumn(primaryKeyColumn);
                        }

                        if (!dryRun) {
                            List<Map<String, Object>> extractedRows = extractRows(rowsNode);
                            Set<String> activePks = extractActivePrimaryKeys(tbl.get("activePrimaryKeys"));
                            boolean activePksTruncated = tbl.path("activePrimaryKeysTruncated").asBoolean(false);
                            replaySlices.add(
                                new TableSnapshotSlice(
                                    safeSchema,
                                    tableName,
                                    StringUtils.hasText(filterMode) ? filterMode : (nodeMode != null ? nodeMode : "FULL"),
                                    primaryKeyColumn,
                                    colMetas,
                                    extractedRows,
                                    activePks,
                                    activePksTruncated
                                )
                            );
                        }
                        nodeTableCount++;
                        nodeRowCount += rowCount;
                    }

                    nodeReport.put("effectiveMode", nodeMode != null ? nodeMode : "FULL");
                    nodeReport.put("tableCount", nodeTableCount);
                    nodeReport.put("rowCount", nodeRowCount);

                    if (idx == orderedChain.size() - 1) {
                        targetIsSnapshot = true;
                        targetArtifactFormat = "DTS_JDBC_SNAPSHOT";
                        targetEngine = StringUtils.hasText(textOrNull(manifest.get("engine")))
                            ? textOrNull(manifest.get("engine"))
                            : ENGINE_NAME;
                        targetEffectiveMode = nodeMode != null ? nodeMode : stringVal(nodeDetails.get("effectiveMode"));
                    }
                } else {
                    String externalFormat = detectExternalFormat(artifactPath);
                    nodeReport.put("effectiveMode", stringVal(nodeDetails.get("backupType")));
                    nodeReport.put("tableCount", 0);
                    nodeReport.put("rowCount", 0);
                    if (idx == orderedChain.size() - 1) {
                        targetIsSnapshot = false;
                        targetArtifactFormat = externalFormat;
                        targetEngine = StringUtils.hasText(nodeEngine) ? nodeEngine : externalFormat;
                        targetEffectiveMode = stringVal(nodeDetails.get("backupType"));
                    }
                }
            } else {
                String externalFormat = detectExternalFormat(artifactPath);
                nodeReport.put("effectiveMode", stringVal(nodeDetails.get("backupType")));
                nodeReport.put("tableCount", 0);
                nodeReport.put("rowCount", 0);
                if (idx == orderedChain.size() - 1) {
                    targetIsSnapshot = false;
                    targetArtifactFormat = externalFormat;
                    targetEngine = StringUtils.hasText(nodeEngine) ? nodeEngine : externalFormat;
                    targetEffectiveMode = stringVal(nodeDetails.get("backupType"));
                }
            }

            chainReports.add(nodeReport);
            previousSha = actualChecksum;
            if (idx == orderedChain.size() - 1) {
                targetActualSha = actualChecksum;
                targetExpectedSha = expectedChecksum;
                targetFileSize = fileSize;
            }
        }

        Instant verifiedAt = Instant.now();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("verified", Boolean.TRUE);
        report.put("dryRun", dryRun);
        report.put("runId", run.getId() != null ? run.getId().toString() : null);
        report.put("planId", run.getPlan() != null && run.getPlan().getId() != null ? run.getPlan().getId().toString() : null);
        report.put("targetKey", run.getPlan() != null ? run.getPlan().getTargetKey() : null);
        report.put("artifactUri", run.getArtifactUri());
        report.put("artifactFormat", targetArtifactFormat);
        report.put("engine", targetEngine);
        report.put("effectiveMode", StringUtils.hasText(targetEffectiveMode) ? targetEffectiveMode : "FULL");
        report.put("checksum", targetActualSha);
        report.put("expectedChecksum", targetExpectedSha);
        report.put("checksumMatched", Boolean.TRUE);
        report.put("fileSizeBytes", targetFileSize);
        report.put("chainDepth", chainReports.size());
        report.put("chain", chainReports);
        report.put("verifiedAt", verifiedAt.toString());

        if (!targetIsSnapshot) {
            String tsHint = extractBackupTimestampHint(run.getArtifactUri());
            String restoreCmd = "EXTERNAL_PG_DUMP".equals(targetArtifactFormat)
                ? "pg_restore --clean --if-exists --no-owner -d \"$PGDATABASE\" \"" + run.getArtifactUri() + "\""
                : "bin/dts-backup --restore " + tsHint + " --target-dir /tmp/dts-restore-drill --confirm-apply";
            report.put("restored", Boolean.FALSE);
            report.put("restoreMode", "EXTERNAL_CLI_GUIDANCE");
            report.put("tableCount", 0);
            report.put("totalRows", 0L);
            report.put("tables", List.of());
            report.put("restoreCommand", restoreCmd);
            report.put(
                "restoreGuidance",
                "已完成外部归档文件存在性与 SHA-256 完整性校验；该制品为非 JDBC 快照二进制归档，请在具备数据库客户端工具的运维节点执行上述恢复命令。"
            );
            report.put(
                "message",
                String.format(
                    "外部归档校验通过（格式=%s，SHA-256 一致，大小=%d 字节），请按命令行指引执行恢复。",
                    targetArtifactFormat,
                    targetFileSize
                )
            );
            return report;
        }

        long totalRestorableRows = 0L;
        for (AggregatedTable t : aggregatedTables.values()) {
            totalRestorableRows += t.totalRows;
        }

        if (dryRun) {
            Map<String, Set<String>> liveTableColumns = null;
            if (dataSource != null) {
                try (Connection conn = dataSource.getConnection()) {
                    try {
                        if (!conn.isReadOnly()) {
                            conn.setReadOnly(true);
                        }
                    } catch (SQLException ignored) {
                        // ignore driver readOnly restriction during read-only check
                    }
                    liveTableColumns = loadLiveTableColumns(conn);
                } catch (SQLException ex) {
                    log.debug("Dry-run live schema compatibility lookup skipped: {}", ex.getMessage());
                }
            }

            List<Map<String, Object>> tableReports = new ArrayList<>();
            int compatibleCount = 0;
            int incompatibleCount = 0;
            for (AggregatedTable t : aggregatedTables.values()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("schema", t.schema);
                item.put("table", t.table);
                item.put("rowCount", t.totalRows);
                item.put("columnCount", t.columns.size());
                item.put("filterMode", t.lastFilterMode);
                if (t.primaryKeyColumn != null) {
                    item.put("primaryKeyColumn", t.primaryKeyColumn);
                }
                if (liveTableColumns != null) {
                    String fullKey = (t.schema + "." + t.table).toLowerCase(Locale.ROOT);
                    Set<String> liveCols = liveTableColumns.get(fullKey);
                    boolean exists = liveCols != null;
                    List<String> missingCols = new ArrayList<>();
                    if (exists) {
                        for (String col : t.columns) {
                            if (!liveCols.contains(col.toLowerCase(Locale.ROOT))) {
                                missingCols.add(col);
                            }
                        }
                    }
                    boolean compatible = exists && missingCols.isEmpty();
                    if (compatible) {
                        compatibleCount++;
                    } else {
                        incompatibleCount++;
                    }
                    item.put("existsInTarget", exists);
                    item.put("schemaCompatible", compatible);
                    item.put("missingColumns", missingCols);
                    item.put("status", !exists ? "TABLE_MISSING" : (compatible ? "READY_FOR_RESTORE" : "COLUMN_MISMATCH"));
                } else {
                    item.put("status", "READY_FOR_RESTORE");
                }
                tableReports.add(item);
            }
            report.put("restored", Boolean.FALSE);
            report.put("restoreMode", "VERIFY_ONLY");
            report.put("tableCount", tableReports.size());
            report.put("totalRows", totalRestorableRows);
            report.put("tables", tableReports);
            if (liveTableColumns != null) {
                report.put("schemaCompatible", incompatibleCount == 0);
                report.put("compatibleTables", compatibleCount);
                report.put("incompatibleTables", incompatibleCount);
            }
            report.put("restoreStatus", "DRY_RUN_PASSED");
            report.put(
                "message",
                String.format(
                    "快照校验与恢复预演通过（仅校验未写入）：增量链深度=%d，校验和一致，待恢复表=%d 张，总行数=%d 行。",
                    chainReports.size(),
                    tableReports.size(),
                    totalRestorableRows
                )
            );
            return report;
        }

        // dryRun == false: real isolated-schema transactional replay across full + incremental chain
        if (dataSource == null) {
            throw new IllegalStateException("数据源 DataSource 不可用，无法执行隔离 Schema 事务恢复回放");
        }
        String isolatedSchema = validatedTargetSchema != null ? validatedTargetSchema : deriveIsolatedSchema(run);
        ReplaySummary replaySummary = replayChainIntoIsolatedSchema(isolatedSchema, replaySlices);

        report.put("restored", Boolean.TRUE);
        report.put("restoreMode", "ISOLATED_RESTORE");
        report.put("isolatedSchema", isolatedSchema);
        report.put("replayedTables", replaySummary.replayedTables());
        report.put("replayedRows", replaySummary.replayedRows());
        report.put("deletedRowsReplayed", replaySummary.deletedRowsReplayed());
        report.put("restoredRows", replaySummary.finalRestoredRows());
        report.put("tableCount", replaySummary.tableReports().size());
        report.put("totalRows", replaySummary.finalRestoredRows());
        report.put("tables", replaySummary.tableReports());
        report.put("schemaCompatible", Boolean.TRUE);
        report.put("compatibleTables", replaySummary.replayedTables());
        report.put("incompatibleTables", 0);
        report.put("restoreStatus", "ISOLATED_RESTORED");
        report.put(
            "message",
            String.format(
                "隔离 Schema 事务恢复回放完成：目标 Schema=%s，增量链深度=%d，SHA-256 校验一致，回放表=%d 张，回放写入=%d 行，回放删除=%d 行，最终恢复=%d 行。",
                isolatedSchema,
                chainReports.size(),
                replaySummary.replayedTables(),
                replaySummary.replayedRows(),
                replaySummary.deletedRowsReplayed(),
                replaySummary.finalRestoredRows()
            )
        );
        return report;
    }

    public static String computeFileSha256(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            try (InputStream in = Files.newInputStream(file)) {
                int n;
                while ((n = in.read(buffer)) != -1) {
                    md.update(buffer, 0, n);
                }
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 算法不可用", ex);
        }
    }

    private void verifyParentFileDirectly(String parentArtifactUri, String expectedParentSha) {
        Path parentPath = Path.of(parentArtifactUri.trim());
        if (!Files.exists(parentPath) || !Files.isRegularFile(parentPath)) {
            throw new IllegalStateException("增量快照引用的父备份文件不存在：" + parentPath.toAbsolutePath());
        }
        try {
            String actualParentSha = computeFileSha256(parentPath);
            if (!expectedParentSha.equalsIgnoreCase(actualParentSha)) {
                throw new IllegalStateException(
                    "增量快照引用的父备份文件校验和不一致：文件=" +
                    parentPath.toAbsolutePath() +
                    "，期望=" +
                    expectedParentSha +
                    "，实际=" +
                    actualParentSha
                );
            }
        } catch (IOException ex) {
            throw new IllegalStateException("读取增量父备份文件失败：" + ex.getMessage(), ex);
        }
    }

    private TableExportStats exportSingleTable(
        Connection conn,
        TableRef table,
        String effectiveMode,
        @Nullable Instant sinceTimestamp,
        Instant exportedAt,
        JsonGenerator gen
    ) throws SQLException, IOException {
        List<ColumnMeta> discoveredColumns = discoverTableColumns(conn, table);
        String primaryKeyColumn = discoverSinglePrimaryKeyColumn(conn, table, discoveredColumns);
        String incrementalCol = "INCREMENTAL".equals(effectiveMode) && sinceTimestamp != null
            ? findIncrementalTimestampColumn(discoveredColumns)
            : null;

        gen.writeStartObject();
        gen.writeStringField("schema", table.schema());
        gen.writeStringField("table", table.table());
        gen.writeStringField("exportedAt", exportedAt.toString());

        String quotedTable = "\"" + table.schema() + "\".\"" + table.table() + "\"";
        String sql;
        String filterMode;
        if ("INCREMENTAL".equals(effectiveMode) && sinceTimestamp != null) {
            if (incrementalCol != null) {
                sql = "SELECT * FROM " + quotedTable + " WHERE \"" + incrementalCol + "\" >= ? ORDER BY \"" + incrementalCol + "\" ASC LIMIT ?";
                filterMode = "INCREMENTAL";
            } else {
                // No update timestamp column: fall back to full export so rows are never silently missed
                sql = "SELECT * FROM " + quotedTable + " LIMIT ?";
                filterMode = "FULL_FALLBACK";
            }
        } else {
            sql = "SELECT * FROM " + quotedTable + " LIMIT ?";
            filterMode = effectiveMode;
        }

        gen.writeStringField("filterMode", filterMode);
        if (incrementalCol != null) {
            gen.writeStringField("incrementalColumn", incrementalCol);
        } else {
            gen.writeNullField("incrementalColumn");
        }
        if (primaryKeyColumn != null) {
            gen.writeStringField("primaryKeyColumn", primaryKeyColumn);
        } else {
            gen.writeNullField("primaryKeyColumn");
        }

        long rowCount = 0L;
        boolean truncated = false;
        List<String> inlineActivePks = new ArrayList<>();
        boolean collectInlinePks = primaryKeyColumn != null && !"INCREMENTAL".equals(filterMode);

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            try {
                ps.setFetchSize(500);
            } catch (SQLException ignored) {
                // ignore driver-specific fetchSize rejection
            }
            try {
                ps.setMaxRows(maxRowsPerTable + 1);
            } catch (SQLException ignored) {
                // ignore
            }

            if (incrementalCol != null) {
                ps.setTimestamp(1, Timestamp.from(sinceTimestamp));
                ps.setInt(2, maxRowsPerTable + 1);
            } else {
                ps.setInt(1, maxRowsPerTable + 1);
            }

            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData rsMeta = rs.getMetaData();
                int colCount = rsMeta.getColumnCount();
                List<ColumnMeta> effectiveColumns = new ArrayList<>(colCount);
                int pkColIdx = -1;
                for (int i = 1; i <= colCount; i++) {
                    String colLabel = rsMeta.getColumnLabel(i);
                    if (!StringUtils.hasText(colLabel)) {
                        colLabel = rsMeta.getColumnName(i);
                    }
                    String typeName = rsMeta.getColumnTypeName(i);
                    int jdbcType = rsMeta.getColumnType(i);
                    effectiveColumns.add(new ColumnMeta(colLabel, typeName != null ? typeName : "unknown", jdbcType));
                    if (primaryKeyColumn != null && colLabel != null && colLabel.equalsIgnoreCase(primaryKeyColumn)) {
                        pkColIdx = i;
                    }
                }

                writeColumnsArray(gen, effectiveColumns.isEmpty() ? discoveredColumns : effectiveColumns);

                gen.writeArrayFieldStart("rows");
                while (rs.next()) {
                    if (rowCount >= maxRowsPerTable) {
                        truncated = true;
                        break;
                    }
                    gen.writeStartObject();
                    for (int i = 1; i <= colCount; i++) {
                        String colName = effectiveColumns.get(i - 1).name();
                        Object rawVal = rs.getObject(i);
                        Object normalized = normalizeJdbcValue(rawVal);
                        if (collectInlinePks && i == pkColIdx && normalized != null) {
                            inlineActivePks.add(String.valueOf(normalized));
                        }
                        gen.writeFieldName(colName);
                        writeJsonScalarOrStructured(gen, normalized);
                    }
                    gen.writeEndObject();
                    rowCount++;
                }
                gen.writeEndArray();
            }
        }

        if (primaryKeyColumn != null) {
            List<String> activePks;
            boolean activePksTruncated;
            if (collectInlinePks) {
                activePks = inlineActivePks;
                activePksTruncated = truncated;
            } else {
                ActivePrimaryKeyCapture captured = fetchActivePrimaryKeys(conn, table, primaryKeyColumn);
                activePks = captured.keys();
                activePksTruncated = captured.truncated();
            }
            gen.writeArrayFieldStart("activePrimaryKeys");
            for (String pk : activePks) {
                gen.writeString(pk);
            }
            gen.writeEndArray();
            gen.writeBooleanField("activePrimaryKeysTruncated", activePksTruncated);
        }

        gen.writeNumberField("rowCount", rowCount);
        gen.writeBooleanField("truncated", truncated);
        gen.writeEndObject();
        return new TableExportStats(rowCount, truncated);
    }

    @Nullable
    private String discoverSinglePrimaryKeyColumn(Connection conn, TableRef table, List<ColumnMeta> columns) {
        try {
            DatabaseMetaData meta = conn.getMetaData();
            if (meta == null) {
                return null;
            }
            Set<String> pkCols = new LinkedHashSet<>();
            try (ResultSet rs = meta.getPrimaryKeys(null, table.schema(), table.table())) {
                if (rs != null) {
                    while (rs.next()) {
                        String colName = rs.getString("COLUMN_NAME");
                        if (StringUtils.hasText(colName) && isSafeIdentifier(colName.trim())) {
                            pkCols.add(colName.trim());
                        }
                    }
                }
            }
            if (pkCols.size() != 1) {
                return null;
            }
            String pk = pkCols.iterator().next();
            for (ColumnMeta col : columns) {
                if (col.name().equalsIgnoreCase(pk)) {
                    return col.name();
                }
            }
            return pk;
        } catch (SQLException ex) {
            log.debug("Primary key discovery skipped for {}.{}: {}", table.schema(), table.table(), ex.getMessage());
            return null;
        }
    }

    private ActivePrimaryKeyCapture fetchActivePrimaryKeys(Connection conn, TableRef table, String primaryKeyColumn) {
        String sql =
            "SELECT \"" +
            primaryKeyColumn +
            "\" FROM \"" +
            table.schema() +
            "\".\"" +
            table.table() +
            "\" ORDER BY \"" +
            primaryKeyColumn +
            "\" ASC LIMIT ?";
        List<String> keys = new ArrayList<>();
        boolean truncated = false;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            try {
                ps.setFetchSize(500);
            } catch (SQLException ignored) {
                // ignore
            }
            try {
                ps.setMaxRows(maxRowsPerTable + 1);
            } catch (SQLException ignored) {
                // ignore
            }
            ps.setInt(1, maxRowsPerTable + 1);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (keys.size() >= maxRowsPerTable) {
                        truncated = true;
                        break;
                    }
                    Object val = normalizeJdbcValue(rs.getObject(1));
                    if (val != null) {
                        keys.add(String.valueOf(val));
                    }
                }
            }
        } catch (SQLException ex) {
            log.warn("Failed to capture activePrimaryKeys for {}.{}: {}", table.schema(), table.table(), ex.getMessage());
            return new ActivePrimaryKeyCapture(List.of(), true);
        }
        return new ActivePrimaryKeyCapture(keys, truncated);
    }

    private ReplaySummary replayChainIntoIsolatedSchema(String isolatedSchema, List<TableSnapshotSlice> allSlices) {
        Map<String, List<TableSnapshotSlice>> grouped = new LinkedHashMap<>();
        Map<String, Set<String>> schemasByTableName = new LinkedHashMap<>();
        for (TableSnapshotSlice slice : allSlices) {
            String key = (slice.sourceSchema() + "." + slice.table()).toLowerCase(Locale.ROOT);
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(slice);
            schemasByTableName
                .computeIfAbsent(slice.table().toLowerCase(Locale.ROOT), k -> new LinkedHashSet<>())
                .add(slice.sourceSchema().toLowerCase(Locale.ROOT));
        }

        List<Map<String, Object>> tableReports = new ArrayList<>();
        int replayedTables = 0;
        long totalReplayedRows = 0L;
        long totalDeletedRows = 0L;
        long totalFinalRows = 0L;

        try (Connection conn = dataSource.getConnection()) {
            boolean previousAutoCommit = true;
            boolean previousReadOnly = false;
            boolean changedReadOnly = false;
            boolean changedAutoCommit = false;
            try {
                previousReadOnly = conn.isReadOnly();
                if (previousReadOnly) {
                    conn.setReadOnly(false);
                    changedReadOnly = true;
                }
            } catch (SQLException ignored) {
                // ignore driver readOnly restriction
            }
            try {
                previousAutoCommit = conn.getAutoCommit();
                if (previousAutoCommit) {
                    conn.setAutoCommit(false);
                    changedAutoCommit = true;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("开启隔离恢复数据库事务失败：" + ex.getMessage(), ex);
            }

            try {
                executeDdl(conn, "CREATE SCHEMA IF NOT EXISTS \"" + isolatedSchema + "\"");

                for (List<TableSnapshotSlice> slices : grouped.values()) {
                    if (slices.isEmpty()) {
                        continue;
                    }
                    TableSnapshotSlice first = slices.get(0);
                    String sourceSchema = first.sourceSchema();
                    String sourceTable = first.table();
                    boolean tableNameCollides = schemasByTableName.getOrDefault(sourceTable.toLowerCase(Locale.ROOT), Set.of()).size() > 1;
                    String isolatedTable = tableNameCollides ? (sourceSchema + "_" + sourceTable) : sourceTable;
                    if (!isSafeIdentifier(isolatedTable)) {
                        throw new IllegalStateException("隔离恢复目标表名不合法：" + isolatedTable);
                    }

                    List<ColumnMeta> mergedCols = mergeColumnsAcrossSlices(slices);
                    if (mergedCols.isEmpty()) {
                        continue;
                    }
                    String effectivePk = resolvePrimaryKeyAcrossSlices(slices, mergedCols);
                    Map<String, String> colSqlTypes = new LinkedHashMap<>();
                    for (ColumnMeta col : mergedCols) {
                        colSqlTypes.put(col.name(), resolveIsolatedSqlType(col));
                    }

                    String quotedIsolated = "\"" + isolatedSchema + "\".\"" + isolatedTable + "\"";
                    executeDdl(conn, "DROP TABLE IF EXISTS " + quotedIsolated);
                    executeDdl(conn, buildCreateTableSql(quotedIsolated, mergedCols, colSqlTypes, effectivePk));

                    Set<String> activeKeysInTarget = new LinkedHashSet<>();
                    long tableReplayedRows = 0L;
                    long tableDeletedRows = 0L;
                    String lastFilterMode = first.filterMode();

                    String insertSql = buildInsertOrUpsertSql(quotedIsolated, mergedCols, effectivePk);
                    String plainInsertSql = buildPlainInsertSql(quotedIsolated, mergedCols);

                    for (int sliceIdx = 0; sliceIdx < slices.size(); sliceIdx++) {
                        TableSnapshotSlice slice = slices.get(sliceIdx);
                        lastFilterMode = slice.filterMode();
                        boolean isFullReplace = sliceIdx > 0 && isFullReplacementMode(slice.filterMode());

                        if (isFullReplace) {
                            if (effectivePk != null && slice.activePrimaryKeys() != null && !slice.activePrimaryKeysTruncated()) {
                                for (String existingKey : activeKeysInTarget) {
                                    if (!slice.activePrimaryKeys().contains(existingKey)) {
                                        tableDeletedRows++;
                                    }
                                }
                            }
                            executeDdl(conn, "TRUNCATE TABLE " + quotedIsolated);
                            activeKeysInTarget.clear();
                        }

                        if (!slice.rows().isEmpty()) {
                            for (Map<String, Object> row : slice.rows()) {
                                Object pkRaw = effectivePk != null ? findRowValue(row, effectivePk) : null;
                                boolean useUpsert = effectivePk != null && pkRaw != null;
                                String sqlToRun = useUpsert ? insertSql : plainInsertSql;
                                try (PreparedStatement ps = conn.prepareStatement(sqlToRun)) {
                                    for (int i = 0; i < mergedCols.size(); i++) {
                                        ColumnMeta col = mergedCols.get(i);
                                        Object rawVal = findRowValue(row, col.name());
                                        bindTypedValue(ps, i + 1, rawVal, colSqlTypes.get(col.name()));
                                    }
                                    ps.executeUpdate();
                                }
                                tableReplayedRows++;
                                if (useUpsert) {
                                    activeKeysInTarget.add(String.valueOf(pkRaw));
                                }
                            }
                        }

                        if (!isFullReplace && effectivePk != null && slice.activePrimaryKeys() != null && !slice.activePrimaryKeysTruncated()) {
                            List<String> deletedKeys = new ArrayList<>();
                            for (String existingKey : activeKeysInTarget) {
                                if (!slice.activePrimaryKeys().contains(existingKey)) {
                                    deletedKeys.add(existingKey);
                                }
                            }
                            if (!deletedKeys.isEmpty()) {
                                String deleteSql = "DELETE FROM " + quotedIsolated + " WHERE \"" + effectivePk + "\" = ?";
                                String pkSqlType = colSqlTypes.getOrDefault(effectivePk, "TEXT");
                                try (PreparedStatement deletePs = conn.prepareStatement(deleteSql)) {
                                    for (String delKey : deletedKeys) {
                                        bindTypedValue(deletePs, 1, delKey, pkSqlType);
                                        int deleted = deletePs.executeUpdate();
                                        tableDeletedRows += Math.max(0, deleted);
                                        activeKeysInTarget.remove(delKey);
                                    }
                                }
                            }
                        }
                    }

                    Long counted = countTableRows(conn, isolatedSchema, isolatedTable);
                    long finalRows = counted != null ? counted : (effectivePk != null ? activeKeysInTarget.size() : tableReplayedRows);

                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("schema", sourceSchema);
                    item.put("table", sourceTable);
                    item.put("isolatedSchema", isolatedSchema);
                    item.put("isolatedTable", isolatedTable);
                    item.put("columnCount", mergedCols.size());
                    item.put("filterMode", lastFilterMode);
                    if (effectivePk != null) {
                        item.put("primaryKeyColumn", effectivePk);
                    }
                    item.put("replayedRows", tableReplayedRows);
                    item.put("deletedRowsReplayed", tableDeletedRows);
                    item.put("restoredRows", finalRows);
                    item.put("rowCount", finalRows);
                    item.put("schemaCompatible", Boolean.TRUE);
                    item.put("status", "RESTORED");
                    tableReports.add(item);

                    replayedTables++;
                    totalReplayedRows += tableReplayedRows;
                    totalDeletedRows += tableDeletedRows;
                    totalFinalRows += finalRows;
                }

                conn.commit();
            } catch (Exception ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    log.warn("Rollback failed during isolated restore replay: {}", rollbackEx.getMessage());
                }
                if (ex instanceof IllegalStateException ise) {
                    throw ise;
                }
                throw new IllegalStateException("隔离 Schema 事务恢复回放失败：" + ex.getMessage(), ex);
            } finally {
                if (changedAutoCommit) {
                    try {
                        conn.setAutoCommit(previousAutoCommit);
                    } catch (SQLException ignored) {
                        // ignore cleanup error
                    }
                }
                if (changedReadOnly) {
                    try {
                        conn.setReadOnly(previousReadOnly);
                    } catch (SQLException ignored) {
                        // ignore cleanup error
                    }
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("隔离 Schema 恢复回放连接目标数据库失败：" + ex.getMessage(), ex);
        }

        return new ReplaySummary(replayedTables, totalReplayedRows, totalDeletedRows, totalFinalRows, tableReports);
    }

    private void executeDdl(Connection conn, String sql) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.execute();
        }
    }

    private List<ColumnMeta> mergeColumnsAcrossSlices(List<TableSnapshotSlice> slices) {
        Map<String, ColumnMeta> merged = new LinkedHashMap<>();
        for (TableSnapshotSlice slice : slices) {
            for (ColumnMeta col : slice.columns()) {
                if (col != null && isSafeIdentifier(col.name())) {
                    merged.put(col.name().toLowerCase(Locale.ROOT), col);
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    @Nullable
    private String resolvePrimaryKeyAcrossSlices(List<TableSnapshotSlice> slices, List<ColumnMeta> mergedCols) {
        String candidate = null;
        for (TableSnapshotSlice slice : slices) {
            if (StringUtils.hasText(slice.primaryKeyColumn()) && isSafeIdentifier(slice.primaryKeyColumn())) {
                candidate = slice.primaryKeyColumn();
            }
        }
        if (candidate == null) {
            return null;
        }
        for (ColumnMeta col : mergedCols) {
            if (col.name().equalsIgnoreCase(candidate)) {
                return col.name();
            }
        }
        return null;
    }

    private static String buildCreateTableSql(
        String quotedTable,
        List<ColumnMeta> columns,
        Map<String, String> sqlTypes,
        @Nullable String primaryKeyColumn
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("CREATE TABLE ").append(quotedTable).append(" (");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            ColumnMeta col = columns.get(i);
            sb.append("\"").append(col.name()).append("\" ").append(sqlTypes.getOrDefault(col.name(), "TEXT"));
        }
        if (primaryKeyColumn != null) {
            sb.append(", PRIMARY KEY (\"").append(primaryKeyColumn).append("\")");
        }
        sb.append(")");
        return sb.toString();
    }

    private static String buildPlainInsertSql(String quotedTable, List<ColumnMeta> columns) {
        StringBuilder cols = new StringBuilder();
        StringBuilder placeholders = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                cols.append(", ");
                placeholders.append(", ");
            }
            cols.append("\"").append(columns.get(i).name()).append("\"");
            placeholders.append("?");
        }
        return "INSERT INTO " + quotedTable + " (" + cols + ") VALUES (" + placeholders + ")";
    }

    private static String buildInsertOrUpsertSql(String quotedTable, List<ColumnMeta> columns, @Nullable String primaryKeyColumn) {
        String base = buildPlainInsertSql(quotedTable, columns);
        if (primaryKeyColumn == null) {
            return base;
        }
        List<String> updateAssignments = new ArrayList<>();
        for (ColumnMeta col : columns) {
            if (!col.name().equalsIgnoreCase(primaryKeyColumn)) {
                updateAssignments.add("\"" + col.name() + "\" = EXCLUDED.\"" + col.name() + "\"");
            }
        }
        if (updateAssignments.isEmpty()) {
            return base + " ON CONFLICT (\"" + primaryKeyColumn + "\") DO NOTHING";
        }
        return base + " ON CONFLICT (\"" + primaryKeyColumn + "\") DO UPDATE SET " + String.join(", ", updateAssignments);
    }

    private static String resolveIsolatedSqlType(ColumnMeta col) {
        int jdbcType = col.jdbcType();
        String typeName = col.typeName() != null ? col.typeName().trim().toLowerCase(Locale.ROOT) : "";
        if (jdbcType == Types.BOOLEAN || jdbcType == Types.BIT || "bool".equals(typeName) || "boolean".equals(typeName)) {
            return "BOOLEAN";
        }
        if (
            jdbcType == Types.TINYINT ||
            jdbcType == Types.SMALLINT ||
            jdbcType == Types.INTEGER ||
            jdbcType == Types.BIGINT ||
            "int2".equals(typeName) ||
            "int4".equals(typeName) ||
            "int8".equals(typeName) ||
            "smallint".equals(typeName) ||
            "integer".equals(typeName) ||
            "bigint".equals(typeName)
        ) {
            return "BIGINT";
        }
        if (
            jdbcType == Types.REAL ||
            jdbcType == Types.FLOAT ||
            jdbcType == Types.DOUBLE ||
            "float4".equals(typeName) ||
            "float8".equals(typeName) ||
            "real".equals(typeName) ||
            "double precision".equals(typeName)
        ) {
            return "DOUBLE PRECISION";
        }
        if (jdbcType == Types.NUMERIC || jdbcType == Types.DECIMAL || "numeric".equals(typeName) || "decimal".equals(typeName)) {
            return "NUMERIC";
        }
        return "TEXT";
    }

    private void bindTypedValue(PreparedStatement ps, int index, @Nullable Object rawVal, String isolatedSqlType) throws SQLException {
        if (rawVal == null) {
            ps.setNull(index, jdbcTypeForIsolatedType(isolatedSqlType));
            return;
        }
        switch (isolatedSqlType) {
            case "BOOLEAN" -> ps.setBoolean(
                index,
                rawVal instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(rawVal).trim())
            );
            case "BIGINT" -> ps.setLong(
                index,
                rawVal instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(rawVal).trim())
            );
            case "DOUBLE PRECISION" -> ps.setDouble(
                index,
                rawVal instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(rawVal).trim())
            );
            case "NUMERIC" -> ps.setBigDecimal(
                index,
                rawVal instanceof BigDecimal bd ? bd : new BigDecimal(String.valueOf(rawVal).trim())
            );
            default -> ps.setString(index, stringifyForTextColumn(rawVal));
        }
    }

    private static int jdbcTypeForIsolatedType(String isolatedSqlType) {
        return switch (isolatedSqlType) {
            case "BOOLEAN" -> Types.BOOLEAN;
            case "BIGINT" -> Types.BIGINT;
            case "DOUBLE PRECISION" -> Types.DOUBLE;
            case "NUMERIC" -> Types.NUMERIC;
            default -> Types.VARCHAR;
        };
    }

    private String stringifyForTextColumn(Object rawVal) {
        if (rawVal instanceof String s) {
            return s;
        }
        if (rawVal instanceof Collection<?> || rawVal instanceof Map<?, ?>) {
            try {
                return objectMapper.writeValueAsString(rawVal);
            } catch (Exception ignored) {
                return String.valueOf(rawVal);
            }
        }
        return String.valueOf(rawVal);
    }

    @Nullable
    private static Object findRowValue(Map<String, Object> row, String colName) {
        if (row.containsKey(colName)) {
            return row.get(colName);
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(colName)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static boolean isFullReplacementMode(@Nullable String filterMode) {
        if (!StringUtils.hasText(filterMode)) {
            return false;
        }
        String upper = filterMode.trim().toUpperCase(Locale.ROOT);
        return "FULL".equals(upper) || "FULL_BASELINE".equals(upper) || "FULL_FALLBACK".equals(upper);
    }

    private List<ColumnMeta> extractColumnMetas(@Nullable JsonNode colsNode) {
        List<ColumnMeta> cols = new ArrayList<>();
        if (colsNode != null && colsNode.isArray()) {
            for (JsonNode col : colsNode) {
                String colName = textOrNull(col.get("name"));
                if (StringUtils.hasText(colName) && isSafeIdentifier(colName)) {
                    String typeName = textOrNull(col.get("type"));
                    int jdbcType = col.path("jdbcType").asInt(Types.VARCHAR);
                    cols.add(new ColumnMeta(colName, typeName != null ? typeName : "varchar", jdbcType));
                }
            }
        }
        return cols;
    }

    private List<Map<String, Object>> extractRows(@Nullable JsonNode rowsNode) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (rowsNode == null || !rowsNode.isArray()) {
            return rows;
        }
        for (JsonNode rowNode : rowsNode) {
            if (rowNode == null || !rowNode.isObject()) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            var fields = rowNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                row.put(entry.getKey(), unwrapJsonNode(entry.getValue()));
            }
            rows.add(row);
        }
        return rows;
    }

    @Nullable
    private static Set<String> extractActivePrimaryKeys(@Nullable JsonNode pksNode) {
        if (pksNode == null || !pksNode.isArray()) {
            return null;
        }
        Set<String> keys = new LinkedHashSet<>();
        for (JsonNode item : pksNode) {
            if (item != null && !item.isNull()) {
                keys.add(item.asText());
            }
        }
        return keys;
    }

    @Nullable
    private Object unwrapJsonNode(@Nullable JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isTextual()) {
            return node.textValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isIntegralNumber()) {
            return node.longValue();
        }
        if (node.isFloatingPointNumber()) {
            return node.decimalValue();
        }
        return node.toString();
    }

    @Nullable
    static String validateIsolatedTargetSchema(@Nullable String rawTargetSchema) {
        if (!StringUtils.hasText(rawTargetSchema)) {
            return null;
        }
        String normalized = rawTargetSchema.trim();
        if (!SAFE_ISOLATED_SCHEMA.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                "隔离恢复 Schema 名称不合法（仅允许小写字母、数字和下划线，且以字母或下划线开头）：" + normalized
            );
        }
        if ("public".equals(normalized) || isSystemSchema(normalized)) {
            throw new IllegalArgumentException(
                "禁止将隔离恢复目标 Schema 指向生产默认 Schema 或系统 Schema：" + normalized
            );
        }
        return normalized;
    }

    private static String deriveIsolatedSchema(SecurityBackupRun run) {
        String idHex = run != null && run.getId() != null
            ? run.getId().toString().replace("-", "")
            : UUID.randomUUID().toString().replace("-", "");
        String prefix = idHex.substring(0, Math.min(8, idHex.length())).toLowerCase(Locale.ROOT);
        return "dts_restore_" + prefix;
    }

    private static String extractBackupTimestampHint(@Nullable String artifactUri) {
        if (!StringUtils.hasText(artifactUri)) {
            return "latest";
        }
        try {
            Path p = Path.of(artifactUri.trim());
            for (int i = p.getNameCount() - 1; i >= 0; i--) {
                String seg = p.getName(i).toString();
                if (BACKUP_TS_PATTERN.matcher(seg).matches()) {
                    return seg;
                }
            }
        } catch (Exception ignored) {
            // fallback to latest
        }
        return "latest";
    }

    private void writeColumnsArray(JsonGenerator gen, List<ColumnMeta> columns) throws IOException {
        gen.writeArrayFieldStart("columns");
        for (ColumnMeta col : columns) {
            gen.writeStartObject();
            gen.writeStringField("name", col.name());
            gen.writeStringField("type", col.typeName());
            gen.writeNumberField("jdbcType", col.jdbcType());
            gen.writeEndObject();
        }
        gen.writeEndArray();
    }

    private void writeJsonScalarOrStructured(JsonGenerator gen, Object value) throws IOException {
        if (value == null) {
            gen.writeNull();
        } else if (value instanceof String s) {
            gen.writeString(s);
        } else if (value instanceof Boolean b) {
            gen.writeBoolean(b);
        } else if (value instanceof Integer i) {
            gen.writeNumber(i);
        } else if (value instanceof Long l) {
            gen.writeNumber(l);
        } else if (value instanceof Short s) {
            gen.writeNumber(s);
        } else if (value instanceof Byte b) {
            gen.writeNumber(b);
        } else if (value instanceof Double d) {
            if (Double.isFinite(d)) {
                gen.writeNumber(d);
            } else {
                gen.writeString(d.toString());
            }
        } else if (value instanceof Float f) {
            if (Float.isFinite(f)) {
                gen.writeNumber(f);
            } else {
                gen.writeString(f.toString());
            }
        } else if (value instanceof BigDecimal bd) {
            gen.writeNumber(bd);
        } else if (value instanceof BigInteger bi) {
            gen.writeNumber(bi);
        } else if (value instanceof Collection<?> col) {
            gen.writeStartArray();
            for (Object elem : col) {
                writeJsonScalarOrStructured(gen, elem);
            }
            gen.writeEndArray();
        } else if (value instanceof Map<?, ?> map) {
            gen.writeStartObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                gen.writeFieldName(String.valueOf(entry.getKey()));
                writeJsonScalarOrStructured(gen, entry.getValue());
            }
            gen.writeEndObject();
        } else {
            gen.writeString(value.toString());
        }
    }

    private Object normalizeJdbcValue(Object value) {
        if (value == null) {
            return null;
        }
        if (
            value instanceof String ||
            value instanceof Boolean ||
            value instanceof Integer ||
            value instanceof Long ||
            value instanceof Short ||
            value instanceof Byte ||
            value instanceof Double ||
            value instanceof Float ||
            value instanceof BigDecimal ||
            value instanceof BigInteger
        ) {
            return value;
        }
        if (value instanceof UUID uuid) {
            return uuid.toString();
        }
        if (value instanceof Timestamp ts) {
            return ts.toInstant().toString();
        }
        if (value instanceof Date d) {
            return d.toLocalDate().toString();
        }
        if (value instanceof Time t) {
            return t.toLocalTime().toString();
        }
        if (value instanceof Temporal temporal) {
            return temporal.toString();
        }
        if (value instanceof byte[] bytes) {
            int len = Math.min(bytes.length, MAX_LOB_BYTES);
            byte[] slice = len == bytes.length ? bytes : java.util.Arrays.copyOf(bytes, len);
            return "base64:" + Base64.getEncoder().encodeToString(slice);
        }
        if (value instanceof Clob clob) {
            try {
                long len = Math.min(clob.length(), MAX_LOB_BYTES);
                return len > 0 ? clob.getSubString(1L, (int) len) : "";
            } catch (SQLException ex) {
                return "";
            }
        }
        if (value instanceof Blob blob) {
            try {
                long len = Math.min(blob.length(), MAX_LOB_BYTES);
                byte[] bytes = len > 0 ? blob.getBytes(1L, (int) len) : new byte[0];
                return "base64:" + Base64.getEncoder().encodeToString(bytes);
            } catch (SQLException ex) {
                return "";
            }
        }
        if (value instanceof Array sqlArray) {
            try {
                Object rawArr = sqlArray.getArray();
                if (rawArr instanceof Object[] arr) {
                    List<Object> list = new ArrayList<>(arr.length);
                    for (Object item : arr) {
                        list.add(normalizeJdbcValue(item));
                    }
                    return list;
                }
                return Objects.toString(rawArr, "");
            } catch (SQLException ex) {
                return "";
            } finally {
                try {
                    sqlArray.free();
                } catch (SQLException ignored) {
                    // ignore
                }
            }
        }
        return value.toString();
    }

    private List<TableRef> discoverSafeTables(Connection conn) throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        Map<String, TableRef> discovered = new LinkedHashMap<>();
        try (ResultSet rs = meta.getTables(null, null, "%", new String[] { "TABLE" })) {
            while (rs.next()) {
                String schema = rs.getString("TABLE_SCHEM");
                String table = rs.getString("TABLE_NAME");
                String effectiveSchema = StringUtils.hasText(schema) ? schema.trim() : "public";
                if (!StringUtils.hasText(table)) {
                    continue;
                }
                String trimmedTable = table.trim();
                if (isSystemSchema(effectiveSchema) || isSystemTable(trimmedTable)) {
                    continue;
                }
                if (!isSafeIdentifier(effectiveSchema) || !isSafeIdentifier(trimmedTable)) {
                    continue;
                }
                String key = effectiveSchema.toLowerCase(Locale.ROOT) + "." + trimmedTable.toLowerCase(Locale.ROOT);
                discovered.putIfAbsent(key, new TableRef(effectiveSchema, trimmedTable));
            }
        }
        List<TableRef> sorted = new ArrayList<>(discovered.values());
        sorted.sort(Comparator.comparing(TableRef::schema).thenComparing(TableRef::table));
        return sorted;
    }

    private List<ColumnMeta> discoverTableColumns(Connection conn, TableRef table) throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        List<ColumnMeta> cols = new ArrayList<>();
        try (ResultSet rs = meta.getColumns(null, table.schema(), table.table(), "%")) {
            while (rs.next()) {
                String colName = rs.getString("COLUMN_NAME");
                if (!StringUtils.hasText(colName) || !isSafeIdentifier(colName.trim())) {
                    continue;
                }
                String typeName = rs.getString("TYPE_NAME");
                int jdbcType = rs.getInt("DATA_TYPE");
                cols.add(new ColumnMeta(colName.trim(), typeName != null ? typeName : "unknown", jdbcType));
            }
        }
        return cols;
    }

    private Map<String, Set<String>> loadLiveTableColumns(Connection conn) throws SQLException {
        List<TableRef> liveTables = discoverSafeTables(conn);
        Map<String, Set<String>> map = new LinkedHashMap<>();
        for (TableRef ref : liveTables) {
            Set<String> colNames = new LinkedHashSet<>();
            for (ColumnMeta col : discoverTableColumns(conn, ref)) {
                colNames.add(col.name().toLowerCase(Locale.ROOT));
            }
            map.put((ref.schema() + "." + ref.table()).toLowerCase(Locale.ROOT), colNames);
        }
        return map;
    }

    private Long countTableRows(Connection conn, String schema, String table) {
        String sql = "SELECT COUNT(*) FROM \"" + schema + "\".\"" + table + "\"";
        try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return rs.getLong(1);
            }
        } catch (SQLException ex) {
            log.debug("Failed to count rows for {}.{}: {}", schema, table, ex.getMessage());
        }
        return null;
    }

    private List<TableRef> filterTablesByScope(List<TableRef> allSafeTables, String scopeType, String targetKey) {
        if (allSafeTables.isEmpty()) {
            return List.of();
        }
        String key = targetKey != null ? targetKey.trim() : "";
        String lowerKey = key.toLowerCase(Locale.ROOT);

        return switch (scopeType) {
            case "SCHEMA" -> {
                List<TableRef> exact = allSafeTables.stream()
                    .filter(t -> t.schema().equalsIgnoreCase(key))
                    .toList();
                if (!exact.isEmpty()) {
                    yield exact;
                }
                // Fallback to public schema for friendly target keys like "dts-platform-pg"
                if (key.isEmpty() || key.matches("^[A-Za-z0-9._-]+$")) {
                    List<TableRef> publicTables = allSafeTables.stream()
                        .filter(t -> "public".equalsIgnoreCase(t.schema()))
                        .toList();
                    if (!publicTables.isEmpty()) {
                        yield publicTables;
                    }
                }
                yield List.of();
            }
            case "CONFIG" -> {
                List<TableRef> configTables = allSafeTables.stream()
                    .filter(t -> isConfigTable(t.table(), lowerKey))
                    .toList();
                yield configTables.isEmpty() ? allSafeTables : configTables;
            }
            case "DATASET" -> {
                List<String> tokens = new ArrayList<>();
                for (String part : key.split("[,;\\s]+")) {
                    String trimmed = part.trim().toLowerCase(Locale.ROOT);
                    if (!trimmed.isEmpty()) {
                        tokens.add(trimmed);
                    }
                }
                if (tokens.isEmpty()) {
                    yield allSafeTables;
                }
                List<TableRef> exact = allSafeTables.stream()
                    .filter(t -> matchesDatasetExact(t, tokens))
                    .toList();
                if (!exact.isEmpty()) {
                    yield exact;
                }
                List<TableRef> prefix = allSafeTables.stream()
                    .filter(t -> matchesDatasetPrefix(t, tokens))
                    .toList();
                if (!prefix.isEmpty()) {
                    yield prefix;
                }
                yield allSafeTables.stream()
                    .filter(t -> {
                        String n = t.table().toLowerCase(Locale.ROOT);
                        return n.startsWith("catalog_") || n.startsWith("dataset_");
                    })
                    .toList();
            }
            default -> allSafeTables; // FULL_DB
        };
    }

    private boolean isConfigTable(String tableName, String lowerTargetKey) {
        String lower = tableName.toLowerCase(Locale.ROOT);
        for (String prefix : CONFIG_TABLE_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        for (String kw : CONFIG_TABLE_KEYWORDS) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return !lowerTargetKey.isEmpty() && lower.equals(lowerTargetKey);
    }

    private boolean matchesDatasetExact(TableRef t, List<String> tokens) {
        String full = (t.schema() + "." + t.table()).toLowerCase(Locale.ROOT);
        String name = t.table().toLowerCase(Locale.ROOT);
        for (String token : tokens) {
            if (full.equals(token) || name.equals(token)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesDatasetPrefix(TableRef t, List<String> tokens) {
        String name = t.table().toLowerCase(Locale.ROOT);
        for (String token : tokens) {
            if (name.startsWith(token) || name.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private String findIncrementalTimestampColumn(List<ColumnMeta> columns) {
        for (String candidate : INCREMENTAL_TIME_COLUMNS) {
            for (ColumnMeta col : columns) {
                if (col.name().equalsIgnoreCase(candidate) && isTemporalColumn(col) && isSafeIdentifier(col.name())) {
                    return col.name();
                }
            }
        }
        return null;
    }

    private boolean isTemporalColumn(ColumnMeta col) {
        int t = col.jdbcType();
        if (t == Types.TIMESTAMP || t == Types.TIMESTAMP_WITH_TIMEZONE || t == Types.DATE) {
            return true;
        }
        String typeName = col.typeName() != null ? col.typeName().toLowerCase(Locale.ROOT) : "";
        if (typeName.contains("timestamp") || typeName.contains("date")) {
            return true;
        }
        // Allow lightweight mocks where DATA_TYPE defaults to 0 and TYPE_NAME is unknown/empty
        return t == 0 && (typeName.isEmpty() || "unknown".equals(typeName));
    }

    private ResolvedArtifactPath resolveWritableArtifactPath(Path requestedPath) throws IOException {
        Path rawFileName = requestedPath.getFileName();
        String baseName = rawFileName != null ? rawFileName.toString() : ("backup-" + Instant.now().getEpochSecond());
        String snapshotFileName = ensureSnapshotExtension(baseName);
        String requestedStr = requestedPath.toAbsolutePath().toString();

        Path preferredDir = requestedPath.getParent();
        if (preferredDir != null && isDirectoryWritable(preferredDir)) {
            return new ResolvedArtifactPath(preferredDir.resolve(snapshotFileName).toAbsolutePath(), false, requestedStr);
        }

        Files.createDirectories(fallbackDirectory);
        if (!isDirectoryWritable(fallbackDirectory)) {
            throw new IOException("回退备份目录不可写：" + fallbackDirectory.toAbsolutePath());
        }
        return new ResolvedArtifactPath(fallbackDirectory.resolve(snapshotFileName).toAbsolutePath(), true, requestedStr);
    }

    private boolean isDirectoryWritable(Path dir) {
        try {
            Files.createDirectories(dir);
            if (!Files.isDirectory(dir) || !Files.isWritable(dir)) {
                return false;
            }
            Path probe = dir.resolve(".dts-backup-probe-" + UUID.randomUUID());
            Files.createFile(probe);
            Files.deleteIfExists(probe);
            return true;
        } catch (IOException | SecurityException ex) {
            return false;
        }
    }

    private static String ensureSnapshotExtension(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".json.gz")) {
            return fileName;
        }
        if (lower.endsWith(".bak")) {
            return fileName.substring(0, fileName.length() - 4) + ".json.gz";
        }
        return fileName + ".json.gz";
    }

    private static Path resolveFallbackDirectory(String configured) {
        if (StringUtils.hasText(configured)) {
            return Path.of(configured.trim());
        }
        String tmpDir = System.getProperty("java.io.tmpdir", "/tmp");
        return Path.of(tmpDir, "dts-backups");
    }

    private List<SecurityBackupRun> normalizeChain(SecurityBackupRun run, @Nullable List<SecurityBackupRun> chain) {
        List<SecurityBackupRun> list = new ArrayList<>();
        if (chain != null) {
            for (SecurityBackupRun item : chain) {
                if (item != null) {
                    list.add(item);
                }
            }
        }
        boolean containsTarget = list.stream().anyMatch(r -> r == run || (r.getId() != null && r.getId().equals(run.getId())));
        if (!containsTarget) {
            list.add(run);
        }
        return list;
    }

    private boolean isExpectedSnapshot(Path artifactPath, @Nullable String engine) {
        if (ENGINE_NAME.equalsIgnoreCase(engine)) {
            return true;
        }
        String name = artifactPath.getFileName() != null ? artifactPath.getFileName().toString().toLowerCase(Locale.ROOT) : "";
        return name.endsWith(".json.gz");
    }

    private boolean hasGzipMagic(Path path) {
        byte[] header = new byte[2];
        try (InputStream in = Files.newInputStream(path)) {
            int read = in.read(header);
            return read == 2 && (header[0] & 0xFF) == 0x1F && (header[1] & 0xFF) == 0x8B;
        } catch (IOException ex) {
            return false;
        }
    }

    private String detectExternalFormat(Path path) {
        byte[] header = new byte[5];
        try (InputStream in = Files.newInputStream(path)) {
            int read = in.read(header);
            if (read == 5 && "PGDMP".equals(new String(header, StandardCharsets.US_ASCII))) {
                return "EXTERNAL_PG_DUMP";
            }
        } catch (IOException ignored) {
            // ignore
        }
        return "EXTERNAL_BINARY";
    }

    private JsonNode parseSnapshotJson(Path path, boolean strict) {
        try (
            InputStream fileIn = Files.newInputStream(path);
            BufferedInputStream bufIn = new BufferedInputStream(fileIn, 16384);
            GZIPInputStream gzipIn = new GZIPInputStream(bufIn)
        ) {
            JsonNode root = objectMapper.readTree(gzipIn);
            if (root != null && root.isObject() && SNAPSHOT_FORMAT.equals(textOrNull(root.get("format")))) {
                return root;
            }
            if (strict) {
                throw new IllegalStateException("快照文件格式版本不合法，期望 " + SNAPSHOT_FORMAT + "：" + path.toAbsolutePath());
            }
            return null;
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            if (strict) {
                throw new IllegalStateException("快照文件解压或 JSON 解析失败：" + ex.getMessage(), ex);
            }
            return null;
        }
    }

    private Map<String, Object> parseJsonMap(@Nullable String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json, new TypeReference<>() {});
            return map != null ? map : Map.of();
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private static String extractChecksum(Map<String, Object> details) {
        String sha = stringVal(details.get("sha256"));
        if (StringUtils.hasText(sha)) {
            return sha;
        }
        return stringVal(details.get("checksum"));
    }

    private static String stringVal(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private static String textOrNull(@Nullable JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        String s = node.asText("").trim();
        return s.isEmpty() ? null : s;
    }

    private static boolean isSystemSchema(String schema) {
        String lower = schema.toLowerCase(Locale.ROOT);
        return "pg_catalog".equals(lower) || "information_schema".equals(lower) || lower.startsWith("pg_");
    }

    private static boolean isSystemTable(String table) {
        String lower = table.toLowerCase(Locale.ROOT);
        return lower.startsWith("pg_") || lower.startsWith("sql_");
    }

    static boolean isSafeIdentifier(String ident) {
        return ident != null && SAFE_IDENTIFIER.matcher(ident).matches();
    }

    private static String normalizeBackupType(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "FULL";
        }
        return "INCREMENTAL".equalsIgnoreCase(raw.trim()) ? "INCREMENTAL" : "FULL";
    }

    private static String normalizeScopeType(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "FULL_DB";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "FULL_DB", "SCHEMA", "CONFIG", "DATASET" -> upper;
            default -> "FULL_DB";
        };
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // ignore
        }
    }

    private record TableRef(String schema, String table) {}

    private record ColumnMeta(String name, String typeName, int jdbcType) {}

    private record TableExportStats(long rowCount, boolean truncated) {}

    private record ActivePrimaryKeyCapture(List<String> keys, boolean truncated) {}

    private record TableSnapshotSlice(
        String sourceSchema,
        String table,
        String filterMode,
        @Nullable String primaryKeyColumn,
        List<ColumnMeta> columns,
        List<Map<String, Object>> rows,
        @Nullable Set<String> activePrimaryKeys,
        boolean activePrimaryKeysTruncated
    ) {}

    private record ReplaySummary(
        int replayedTables,
        long replayedRows,
        long deletedRowsReplayed,
        long finalRestoredRows,
        List<Map<String, Object>> tableReports
    ) {}

    private record ResolvedArtifactPath(Path actualPath, boolean fallbackUsed, String requestedPath) {}

    private static final class AggregatedTable {

        private final String schema;
        private final String table;
        private final Set<String> columns = new LinkedHashSet<>();
        private long totalRows = 0L;
        private String lastFilterMode = "FULL";
        @Nullable
        private String primaryKeyColumn;

        private AggregatedTable(String schema, String table) {
            this.schema = schema;
            this.table = table;
        }

        private void addColumns(List<String> cols) {
            columns.addAll(cols);
        }

        private void addRows(long count) {
            if (count > 0) {
                totalRows += count;
            }
        }

        private void setLastFilterMode(String mode) {
            this.lastFilterMode = mode;
        }

        private void setPrimaryKeyColumn(@Nullable String pkCol) {
            this.primaryKeyColumn = pkCol;
        }
    }
}
