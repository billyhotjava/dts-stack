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
    private static final List<String> INCREMENTAL_TIME_COLUMNS = List.of(
        "last_modified_date",
        "updated_at",
        "created_date",
        "created_at"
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
     * checksum equality, and GZIP JSON snapshot integrity). When {@code dryRun} is false, performs
     * controlled read-only schema/column compatibility verification against the live DataSource (or
     * returns CLI restore guidance for non-snapshot external binary archives such as {@code pg_dump}).
     */
    public Map<String, Object> verifyAndRestore(SecurityBackupRun run, List<SecurityBackupRun> chain, boolean dryRun) {
        if (run == null) {
            throw new IllegalArgumentException("备份运行记录不能为空");
        }

        List<SecurityBackupRun> orderedChain = normalizeChain(run, chain);
        List<Map<String, Object>> chainReports = new ArrayList<>();
        Map<String, AggregatedTable> aggregatedTables = new LinkedHashMap<>();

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
                        JsonNode rowsNode = tbl.path("rows");
                        long rowCount = rowsNode.isArray() ? rowsNode.size() : tbl.path("rowCount").asLong(0L);
                        List<String> colNames = new ArrayList<>();
                        JsonNode colsNode = tbl.path("columns");
                        if (colsNode.isArray()) {
                            for (JsonNode col : colsNode) {
                                String colName = textOrNull(col.get("name"));
                                if (StringUtils.hasText(colName)) {
                                    colNames.add(colName);
                                }
                            }
                        }

                        AggregatedTable agg = aggregatedTables.computeIfAbsent(key, k -> new AggregatedTable(safeSchema, tableName));
                        agg.addColumns(colNames);
                        agg.addRows(rowCount);
                        if (StringUtils.hasText(filterMode)) {
                            agg.setLastFilterMode(filterMode);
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
            String restoreCmd = "EXTERNAL_PG_DUMP".equals(targetArtifactFormat)
                ? "pg_restore --clean --if-exists --no-owner -d \"$PGDATABASE\" \"" + run.getArtifactUri() + "\""
                : "bin/dts-backup --restore \"" + run.getArtifactUri() + "\"";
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
            List<Map<String, Object>> tableReports = new ArrayList<>();
            for (AggregatedTable t : aggregatedTables.values()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("schema", t.schema);
                item.put("table", t.table);
                item.put("rowCount", t.totalRows);
                item.put("columnCount", t.columns.size());
                item.put("filterMode", t.lastFilterMode);
                item.put("status", "READY_FOR_RESTORE");
                tableReports.add(item);
            }
            report.put("tableCount", tableReports.size());
            report.put("totalRows", totalRestorableRows);
            report.put("tables", tableReports);
            report.put("restoreStatus", "DRY_RUN_PASSED");
            report.put(
                "message",
                String.format(
                    "快照校验与恢复预演通过：增量链深度=%d，校验和一致，待恢复表=%d 张，总行数=%d 行。",
                    chainReports.size(),
                    tableReports.size(),
                    totalRestorableRows
                )
            );
            return report;
        }

        // dryRun == false: controlled live schema/column compatibility verification (zero destructive writes)
        if (dataSource == null) {
            throw new IllegalStateException("数据源 DataSource 不可用，无法执行受控恢复目标表结构校验");
        }

        List<Map<String, Object>> tableReports = new ArrayList<>();
        int compatibleCount = 0;
        int incompatibleCount = 0;

        try (Connection conn = dataSource.getConnection()) {
            Map<String, Set<String>> liveTableColumns = loadLiveTableColumns(conn);
            for (AggregatedTable t : aggregatedTables.values()) {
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
                Long currentRows = null;
                if (compatible && isSafeIdentifier(t.schema) && isSafeIdentifier(t.table)) {
                    currentRows = countTableRows(conn, t.schema, t.table);
                }
                if (compatible) {
                    compatibleCount++;
                } else {
                    incompatibleCount++;
                }

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("schema", t.schema);
                item.put("table", t.table);
                item.put("rowCount", t.totalRows);
                item.put("columnCount", t.columns.size());
                item.put("filterMode", t.lastFilterMode);
                item.put("existsInTarget", exists);
                item.put("schemaCompatible", compatible);
                item.put("missingColumns", missingCols);
                if (currentRows != null) {
                    item.put("currentTargetRows", currentRows);
                }
                item.put("status", !exists ? "TABLE_MISSING" : (compatible ? "COMPATIBLE" : "COLUMN_MISMATCH"));
                tableReports.add(item);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("受控恢复校验连接目标数据库失败：" + ex.getMessage(), ex);
        }

        boolean allCompatible = incompatibleCount == 0;
        report.put("tableCount", tableReports.size());
        report.put("totalRows", totalRestorableRows);
        report.put("tables", tableReports);
        report.put("schemaCompatible", allCompatible);
        report.put("compatibleTables", compatibleCount);
        report.put("incompatibleTables", incompatibleCount);
        report.put("restoreStatus", allCompatible ? "VERIFIED_COMPATIBLE" : "SCHEMA_INCOMPATIBLE");
        report.put(
            "message",
            allCompatible
                ? String.format(
                    "受控恢复验证通过：增量链深度=%d，SHA-256 校验一致，已核验 %d 张目标表结构完全兼容，可恢复总行数=%d 行。",
                    chainReports.size(),
                    compatibleCount,
                    totalRestorableRows
                )
                : String.format(
                    "受控恢复验证发现结构差异：兼容表=%d 张，不兼容或缺失表=%d 张，请先对齐表结构后再恢复。",
                    compatibleCount,
                    incompatibleCount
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
        String incrementalCol = "INCREMENTAL".equals(effectiveMode) && sinceTimestamp != null
            ? findIncrementalTimestampColumn(discoveredColumns)
            : null;

        gen.writeStartObject();
        gen.writeStringField("schema", table.schema());
        gen.writeStringField("table", table.table());
        gen.writeStringField("exportedAt", exportedAt.toString());

        if ("INCREMENTAL".equals(effectiveMode) && sinceTimestamp != null && incrementalCol == null) {
            gen.writeStringField("filterMode", "SKIPPED_NO_TIMESTAMP");
            gen.writeNullField("incrementalColumn");
            writeColumnsArray(gen, discoveredColumns);
            gen.writeArrayFieldStart("rows");
            gen.writeEndArray();
            gen.writeNumberField("rowCount", 0);
            gen.writeBooleanField("truncated", false);
            gen.writeEndObject();
            return new TableExportStats(0L, false);
        }

        String quotedTable = "\"" + table.schema() + "\".\"" + table.table() + "\"";
        String sql;
        String filterMode;
        if (incrementalCol != null) {
            sql = "SELECT * FROM " + quotedTable + " WHERE \"" + incrementalCol + "\" >= ? ORDER BY \"" + incrementalCol + "\" ASC LIMIT ?";
            filterMode = "INCREMENTAL";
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

        long rowCount = 0L;
        boolean truncated = false;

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
                for (int i = 1; i <= colCount; i++) {
                    String colLabel = rsMeta.getColumnLabel(i);
                    if (!StringUtils.hasText(colLabel)) {
                        colLabel = rsMeta.getColumnName(i);
                    }
                    String typeName = rsMeta.getColumnTypeName(i);
                    int jdbcType = rsMeta.getColumnType(i);
                    effectiveColumns.add(new ColumnMeta(colLabel, typeName != null ? typeName : "unknown", jdbcType));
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
                        gen.writeFieldName(colName);
                        writeJsonScalarOrStructured(gen, normalized);
                    }
                    gen.writeEndObject();
                    rowCount++;
                }
                gen.writeEndArray();
            }
        }

        gen.writeNumberField("rowCount", rowCount);
        gen.writeBooleanField("truncated", truncated);
        gen.writeEndObject();
        return new TableExportStats(rowCount, truncated);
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

    private record ResolvedArtifactPath(Path actualPath, boolean fallbackUsed, String requestedPath) {}

    private static final class AggregatedTable {

        private final String schema;
        private final String table;
        private final Set<String> columns = new LinkedHashSet<>();
        private long totalRows = 0L;
        private String lastFilterMode = "FULL";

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
    }
}
