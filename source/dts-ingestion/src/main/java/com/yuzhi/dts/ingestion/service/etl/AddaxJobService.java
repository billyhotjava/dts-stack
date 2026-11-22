package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class AddaxJobService {

    private static final Logger LOG = LoggerFactory.getLogger(AddaxJobService.class);
    private static final String ADDAX_CONTAINER_DIR = "/opt/addax/jobs";
    static final String SEALED_JOB_PREFIX = "DTS_ADDAX_JOB_SEALED_V1:";
    private static final int SEALED_JOB_IV_LENGTH = 12;
    private static final Set<java.nio.file.attribute.PosixFilePermission> JOB_FILE_PERMISSIONS =
        java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----");
    private static final String TABLE_PLACEHOLDER = "${table}";
    private static final List<String> CONNECTION_OVERRIDE_KEYS = List.of(
        "jdbcUrl",
        "url",
        "host",
        "port",
        "username",
        "password",
        "database",
        "db",
        "driver",
        "driverClass",
        "driverVersion",
        "jdbcProperties",
        "connection"
    );
    private static final Set<String> DESTINATION_METADATA_KEYS = Set.of(
        "targetDataSourceId",
        "destinationDataSourceId",
        "dataSourceId",
        "_managedDestination"
    );
    private final AddaxProperties properties;
    private final IngestionSettingsService settingsService;
    private final ObjectMapper objectMapper;
    private final JdbcMetadataService jdbcMetadataService;
    private final AddaxJdbcConfigNormalizer jdbcConfigNormalizer;
    private final org.springframework.core.env.Environment springEnv;
    private final InfraSettingsCryptoService cryptoService;
    private IngestionSourceResolver sourceResolver;
    @Autowired
    private ManagedModelWriterGuard managedWriterGuard;

    public AddaxJobService(
        AddaxProperties properties,
        IngestionSettingsService settingsService,
        ObjectMapper objectMapper,
        JdbcMetadataService jdbcMetadataService,
        AddaxJdbcConfigNormalizer jdbcConfigNormalizer,
        org.springframework.core.env.Environment springEnv,
        InfraSettingsCryptoService cryptoService
    ) {
        this.properties = properties;
        this.settingsService = settingsService;
        this.objectMapper = objectMapper;
        this.jdbcMetadataService = jdbcMetadataService;
        this.jdbcConfigNormalizer = jdbcConfigNormalizer;
        this.springEnv = springEnv;
        this.cryptoService = cryptoService;
    }

    @Autowired
    void setSourceResolver(IngestionSourceResolver sourceResolver) {
        this.sourceResolver = sourceResolver;
    }

    public record AddaxJobResult(String jobName, String jobPath, Map<String, Object> jobConfig) {}

    public record PerTableJob(String tableName, String containerJobPath, String hostJobPath) {}

    public AddaxJobResult createJob(
        String taskName,
        String readerType,
        Map<String, Object> readerConfig,
        String writerType,
        Map<String, Object> writerConfig,
        Map<String, Object> jobConfig
    ) {
        return createJob(taskName, readerType, readerConfig, writerType, writerConfig, jobConfig, null, null);
    }

    public AddaxJobResult createJob(
        String taskName,
        String readerType,
        Map<String, Object> readerConfig,
        String writerType,
        Map<String, Object> writerConfig,
        Map<String, Object> jobConfig,
        String syncMode
    ) {
        return createJob(taskName, readerType, readerConfig, writerType, writerConfig, jobConfig, syncMode, null);
    }

    public AddaxJobResult createJob(
        String taskName,
        String readerType,
        Map<String, Object> readerConfig,
        String writerType,
        Map<String, Object> writerConfig,
        Map<String, Object> jobConfig,
        String syncMode,
        Map<String, Object> runtimeReaderOverrides
    ) {
        return createJob(taskName, readerType, readerConfig, writerType, writerConfig, jobConfig, syncMode, runtimeReaderOverrides, null);
    }

    public AddaxJobResult createJob(
        String taskName,
        String readerType,
        Map<String, Object> readerConfig,
        String writerType,
        Map<String, Object> writerConfig,
        Map<String, Object> jobConfig,
        String syncMode,
        Map<String, Object> runtimeReaderOverrides,
        Map<String, Object> runtimeContext
    ) {
        Map<String, Object> resolvedJob = resolveJobConfig(readerType, readerConfig, writerType, writerConfig, jobConfig, runtimeContext);
        boolean stagedFile = runtimeContext != null && runtimeContext.get(ManagedFileTargetBinding.KEY) instanceof Map<?, ?>;
        boolean stagedSharedDb = runtimeContext != null && runtimeContext.get(SharedDatabaseTargetBinding.KEY) instanceof List<?> list && !list.isEmpty();
        if ("full_refresh".equalsIgnoreCase(syncMode) && !ModelTargetGuard.isBound(writerConfig)
                && !stagedFile && !stagedSharedDb) {
            applyFullRefreshPreSql(resolvedJob, runtimeContext, appendedFileHash(readerConfig));
        }
        applyReaderRuntimeOverridesToJob(resolvedJob, runtimeReaderOverrides);
        if (runtimeReaderOverrides != null)
            IncrementalReplayPolicy.configure(resolvedJob, runtimeReaderOverrides.get("_incrementalWriteKeys"));
        if (ModelTargetGuard.isBound(writerConfig)) {
            BoundTargetJobMetadata.strip(resolvedJob);
            if ("full_refresh".equalsIgnoreCase(syncMode)) {
                AtomicModelRefreshPlan.configure(resolvedJob,
                    objectMapper.convertValue(writerConfig.get("modelTarget"), new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {}),
                    runtimeContext);
            }
        }
        if (!ModelTargetGuard.isBound(writerConfig) && "full_refresh".equalsIgnoreCase(syncMode) && stagedFile) {
            @SuppressWarnings("unchecked")
            Map<String, Object> binding = (Map<String, Object>) runtimeContext.get(ManagedFileTargetBinding.KEY);
            AtomicModelRefreshPlan.configureFile(resolvedJob, binding, runtimeContext);
        }
        if (!ModelTargetGuard.isBound(writerConfig) && "full_refresh".equalsIgnoreCase(syncMode) && stagedSharedDb) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> bindings = (List<Map<String, Object>>) runtimeContext.get(SharedDatabaseTargetBinding.KEY);
            AtomicModelRefreshPlan.configureSharedDb(resolvedJob, bindings, runtimeContext);
        }
        ManagedExcelRowPlan.configure(resolvedJob, readerConfig);
        ManagedCsvRowPlan.configure(resolvedJob, readerConfig);
        ManagedFileIntegrityPlan.configure(resolvedJob, readerConfig);
        String jobDir = resolveJobDir();
        String jobName = buildJobName(taskName);
        Path dir = Paths.get(jobDir);
        try {
            if (Files.exists(dir) && !Files.isDirectory(dir)) {
                throw new IllegalStateException("Addax 作业目录不是有效目录: " + jobDir);
            }
            Files.createDirectories(dir);
            if (!Files.isWritable(dir)) {
                throw new IllegalStateException("Addax 作业目录不可写: " + jobDir);
            }
            Path jobPath = dir.resolve(jobName);
            writeSealedJob(jobPath, resolvedJob);
            return new AddaxJobResult(jobName, jobPath.toString(), resolvedJob);
        } catch (Exception ex) {
            LOG.warn("Failed to write Addax job {}: {}", jobName, ex.getMessage());
            throw new IllegalStateException("生成 Addax 作业失败: " + ex.getMessage(), ex);
        }
    }

    @SuppressWarnings("unchecked")
    private void applyReaderRuntimeOverridesToJob(Map<String, Object> jobConfig, Map<String, Object> runtimeReaderOverrides) {
        if (jobConfig == null || jobConfig.isEmpty() || runtimeReaderOverrides == null || runtimeReaderOverrides.isEmpty()) {
            return;
        }
        String globalWhere = normalizeText(runtimeReaderOverrides.get("where"));
        Map<String, String> perTableWhere = new java.util.LinkedHashMap<>();
        Object perTableObj = runtimeReaderOverrides.get("_perTableWhere");
        if (perTableObj instanceof Map<?, ?> tableMap) {
            for (Map.Entry<?, ?> entry : tableMap.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String key = normalizeText(entry.getKey().toString());
                String value = normalizeText(entry.getValue());
                if (StringUtils.hasText(key) && StringUtils.hasText(value)) {
                    perTableWhere.put(key, value);
                }
            }
        }
        if (!StringUtils.hasText(globalWhere) && perTableWhere.isEmpty()) {
            return;
        }
        Object jobObj = jobConfig.get("job");
        if (!(jobObj instanceof Map<?, ?> jobMap)) {
            if (!perTableWhere.isEmpty()) throw new IllegalStateException("INCREMENTAL_READ_RANGE_UNMATCHED：作业缺少表读取配置");
            return;
        }
        Object contentObj = jobMap.get("content");
        if (!(contentObj instanceof List<?> contentList)) {
            if (!perTableWhere.isEmpty()) throw new IllegalStateException("INCREMENTAL_READ_RANGE_UNMATCHED：作业缺少表读取配置");
            return;
        }
        int applied = 0;
        for (Object item : contentList) {
            if (!(item instanceof Map<?, ?> contentMap)) {
                if (!perTableWhere.isEmpty()) throw new IllegalStateException("INCREMENTAL_READ_RANGE_UNMATCHED：作业缺少表读取配置");
                continue;
            }
            Object readerObj = contentMap.get("reader");
            if (!(readerObj instanceof Map<?, ?> readerMap)) {
                if (!perTableWhere.isEmpty()) throw new IllegalStateException("INCREMENTAL_READ_RANGE_UNMATCHED：作业缺少表读取配置");
                continue;
            }
            Object parameterObj = readerMap.get("parameter");
            if (!(parameterObj instanceof Map<?, ?> parameterMap)) {
                if (!perTableWhere.isEmpty()) throw new IllegalStateException("INCREMENTAL_READ_RANGE_UNMATCHED：作业缺少表读取配置");
                continue;
            }
            Map<String, Object> params = new java.util.LinkedHashMap<>();
            parameterMap.forEach((k, v) -> {
                if (k != null) {
                    params.put(k.toString(), v);
                }
            });
            List<String> tables = extractTables(params);
            String where;
            if (!perTableWhere.isEmpty()) {
                if (hasReaderQuerySql(params) || tables.isEmpty()) {
                    throw new IllegalStateException("INCREMENTAL_READ_RANGE_UNSUPPORTED：当前读取配置无法应用逐表范围，请使用表模式");
                }
                Set<String> conditions = new java.util.LinkedHashSet<>();
                for (String table : tables) {
                    String condition = resolvePerTableWhere(perTableWhere, table);
                    if (!StringUtils.hasText(condition)) {
                        throw new IllegalStateException("INCREMENTAL_READ_RANGE_UNMATCHED：源表没有匹配的已保存范围，请核对表映射");
                    }
                    conditions.add(condition);
                }
                if (conditions.size() != 1) {
                    throw new IllegalStateException("INCREMENTAL_READ_RANGE_UNSUPPORTED：逐表范围不同，请按表映射配置读取");
                }
                where = conditions.iterator().next();
            } else {
                where = globalWhere;
            }
            if (!StringUtils.hasText(where)) {
                continue;
            }
            ((Map<Object, Object>) parameterMap).put("where", where);
            applied++;
        }
        if (!perTableWhere.isEmpty() && applied == 0) {
            throw new IllegalStateException("INCREMENTAL_READ_RANGE_UNMATCHED：作业缺少表读取配置");
        }
        if (applied > 0) {
            LOG.info("Applied runtime reader where override to {} content block(s)", applied);
        }
    }

    private boolean hasReaderQuerySql(Map<?, ?> config) {
        Object queries = config.get("querySql");
        if (queries instanceof Iterable<?> values) {
            for (Object value : values) if (StringUtils.hasText(normalizeText(value))) return true;
        } else if (StringUtils.hasText(normalizeText(queries))) {
            return true;
        }
        Object connections = config.get("connection");
        if (connections instanceof Map<?, ?> connection) return hasReaderQuerySql(connection);
        if (connections instanceof Iterable<?> values) {
            for (Object value : values) if (value instanceof Map<?, ?> connection && hasReaderQuerySql(connection)) return true;
        }
        return false;
    }

    private String resolvePerTableWhere(Map<String, String> perTableWhere, String table) {
        if (perTableWhere == null || perTableWhere.isEmpty() || !StringUtils.hasText(table)) {
            return null;
        }
        String normalized = table.trim();
        String lower = normalized.toLowerCase(Locale.ROOT);
        String stripped = stripSchema(normalized);
        String strippedLower = stripped == null ? null : stripped.toLowerCase(Locale.ROOT);
        if (perTableWhere.containsKey(normalized)) {
            return perTableWhere.get(normalized);
        }
        if (perTableWhere.containsKey(lower)) {
            return perTableWhere.get(lower);
        }
        if (StringUtils.hasText(stripped) && perTableWhere.containsKey(stripped)) {
            return perTableWhere.get(stripped);
        }
        if (StringUtils.hasText(strippedLower) && perTableWhere.containsKey(strippedLower)) {
            return perTableWhere.get(strippedLower);
        }
        return null;
    }

    private static final List<String> FILE_METADATA_KEYS = List.of(
        "_fileId", "_filePath", "_containerPath", "_fileType", "_fileColumns", "_originalName", "_autoId",
        "_fileHash", "fileHash", "_fileSize", "fileSize", "_sheetName", "sheetName", "_sheetIndex", "sheetIndex",
        "_sourceSheet", "sourceSheet", "_rowNumberOffset", "_keyVersion", "_encrypted", "_fileLanding"
    );
    private static final List<String> FILE_TYPE_HINT_KEYS = List.of(
        "_fileType",
        "fileType",
        "_originalName",
        "originalName",
        "fileName",
        "filename",
        "name",
        "_filePath",
        "filePath",
        "_containerPath",
        "containerPath",
        "path",
        "hostPath"
    );
    private static final Set<String> EXCEL_FILE_TYPES = Set.of("xlsx", "xls", "xlsm", "xlsb", "xltx", "xlt", "ods");
    private static final Set<String> CSV_FILE_TYPES = Set.of("csv", "tsv", "txt", "text");

    private static final List<String> COLUMN_RULE_KEYS = List.of(
        "_columnPrefix", "_columnSuffix", "_extraColumns"
    );
    private static final String RUNTIME_BATCH_ID = "batchId";
    private static final String RUNTIME_EXECUTION_ID = "executionId";
    private static final String RUNTIME_TASK_ID = "taskId";
    private static final String SOURCE_TABLE_VALUE_PLACEHOLDER = "${source_table}";

    private Map<String, Object> resolveJobConfig(
        String readerType,
        Map<String, Object> readerConfig,
        String writerType,
        Map<String, Object> writerConfig,
        Map<String, Object> jobConfig
    ) {
        return resolveJobConfig(readerType, readerConfig, writerType, writerConfig, jobConfig, null);
    }

    private Map<String, Object> resolveJobConfig(
        String readerType,
        Map<String, Object> readerConfig,
        String writerType,
        Map<String, Object> writerConfig,
        Map<String, Object> jobConfig,
        Map<String, Object> runtimeContext
    ) {
        boolean stagedFile = runtimeContext != null && runtimeContext.get(ManagedFileTargetBinding.KEY) instanceof Map<?,?>;
        boolean protectedWriter = ModelTargetGuard.isBound(writerConfig) || stagedFile;
        if (protectedWriter) {
            for (String sqlKey : List.of("preSql", "postSql")) {
                Object sql = writerConfig.get(sqlKey);
                if (sql != null && !sql.toString().isBlank() && !sql.toString().equals("[]")) throw new IllegalArgumentException("MODEL_INGESTION_CUSTOM_SQL_FORBIDDEN");
            }
        }
        if (jobConfig != null && !jobConfig.isEmpty()) {
            Map<String, Object> normalized = new LinkedHashMap<>(jobConfig);
            normalizeAddaxJobConfig(normalized);
            applyJobDefaults(normalized, readerType, readerConfig, writerType, writerConfig);
            return normalized;
        }
        readerType = normalizePluginName(readerType, "reader");
        writerType = normalizePluginName(writerType, "writer");
        if (!StringUtils.hasText(readerType) || !StringUtils.hasText(writerType)) {
            throw new IllegalArgumentException("缺少 Addax Reader/Writer 类型");
        }
        Map<String, Object> resolvedReader = safeMap(readerConfig);
        // Capture file columns before metadata keys are stripped
        List<Map<String, Object>> fileColumns = isFileReaderType(readerType) ? extractFileColumns(readerConfig) : List.of();
        boolean fileAutoId = isFileReaderType(readerType) && resolveFileAutoId(readerConfig);
        if (isFileReaderType(readerType)) {
            ensureFileReaderConfig(readerType, resolvedReader);
            applyDelimitedFileNullHandling(readerType, resolvedReader, fileColumns);
            stripFileMetadataKeys(resolvedReader);
            applyExcelSheetSelection(readerType, readerConfig, resolvedReader);
        } else {
            resolvedReader = ensureDriver(readerType, resolvedReader);
        }
        Map<String, Object> resolvedWriter = ensureDriver(writerType, safeMap(writerConfig));
        boolean managedDestination = Boolean.TRUE.equals(resolvedWriter.get("_managedDestination"));
        stripDestinationMetadata(resolvedWriter);
        // Fallback: inject data lake credentials if writer has no password
        if (!managedDestination && !StringUtils.hasText(normalizeText(resolvedWriter.get("password")))) {
            resolvedWriter.put("password", springEnv.getProperty("spring.datasource.password", ""));
        }
        if (!managedDestination && !StringUtils.hasText(normalizeText(resolvedWriter.get("username")))) {
            resolvedWriter.put("username", springEnv.getProperty("spring.datasource.username", "postgres"));
        }
        ensureWriterConnection(writerType, resolvedWriter);
        ensureDefaultExtraColumns(readerConfig, resolvedReader, resolvedWriter, readerType, writerType, runtimeContext);
        if (isFileReaderType(readerType) && protectedWriter) {
            Object prefix = resolvedWriter.get("_columnPrefix");
            Object suffix = resolvedWriter.get("_columnSuffix");
            List<String> columns = stagedFile && !ModelTargetGuard.isBound(writerConfig)
                ? FileSourceColumnNames.managedWriterTargetNames(fileColumns, prefix, suffix, fileAutoId)
                : FileSourceColumnNames.protectedWriterTargetNames(fileColumns, prefix, suffix);
            if (columns.isEmpty()) throw new IllegalArgumentException("MODEL_INGESTION_FILE_COLUMN_REQUIRED");
            resolvedWriter.put("column", columns.stream().map(this::quoteIdentifier).toList());
        }
        if (isFileReaderType(readerType) && !fileColumns.isEmpty() && !protectedWriter) {
            injectFileSourceCreateTablePreSql(
                resolvedWriter,
                fileColumns,
                fileAutoId,
                writerType,
                resolveSourceTableForExtra(readerConfig, resolvedReader, resolvedWriter)
            );
        }
        if (!isFileReaderType(readerType)) {
            replaceWriterTablePlaceholders(resolvedReader, resolvedWriter);
        }

        // Split into per-table content blocks to avoid Addax multi-table writer bugs
        List<Map<String, Object>> contentList = splitPerTable(readerType, resolvedReader, writerType, resolvedWriter);
        if (!protectedWriter) applyPerContentExtraColumns(contentList, writerType);
        stripColumnRuleKeys(contentList);

        Map<String, Object> job = new LinkedHashMap<>();
        job.put("setting", Map.of("speed", Map.of("channel", 1)));
        job.put("content", contentList);
        return Map.of("job", job);
    }

    /**
     * Split a multi-table reader/writer pair into per-table content blocks.
     * Addax PostgresqlWriter (and some other writers) do not reliably handle
     * multiple tables in a single content block, so we create one content block
     * per source→target table pair.
     */
    private List<Map<String, Object>> splitPerTable(
        String readerType,
        Map<String, Object> readerConfig,
        String writerType,
        Map<String, Object> writerConfig
    ) {
        List<String> readerTables = extractTables(readerConfig);
        List<String> writerTables = extractTables(writerConfig);

        if (!readerTables.isEmpty() && !writerTables.isEmpty() && readerTables.size() != writerTables.size()) {
            throw new IllegalStateException(
                "type mismatch: Reader/Writer 表数量不一致: reader="
                    + readerTables.size() + ", writer=" + writerTables.size()
            );
        }
        // File/query readers may not expose a table list. Keep their single content block.
        if (readerTables.size() <= 1) {
            Map<String, Object> content = new LinkedHashMap<>();
            content.put("reader", Map.of("name", readerType, "parameter", readerConfig));
            content.put("writer", Map.of("name", writerType, "parameter", writerConfig));
            return List.of(content);
        }

        List<Map<String, Object>> contentList = new java.util.ArrayList<>(readerTables.size());
        for (int i = 0; i < readerTables.size(); i++) {
            Map<String, Object> perReader = deepCopyConfig(readerConfig);
            setTables(perReader, List.of(readerTables.get(i)));

            Map<String, Object> perWriter = deepCopyConfig(writerConfig);
            setTables(perWriter, List.of(writerTables.get(i)));
            filterPerTableSql(perWriter, writerTables.get(i), writerTables);

            Map<String, Object> content = new LinkedHashMap<>();
            content.put("reader", Map.of("name", readerType, "parameter", perReader));
            content.put("writer", Map.of("name", writerType, "parameter", perWriter));
            contentList.add(content);
        }
        LOG.info("Split multi-table job into {} per-table content blocks", contentList.size());
        return contentList;
    }

    private void filterPerTableSql(Map<String, Object> writerConfig, String currentTable, List<String> allTables) {
        if (writerConfig == null || writerConfig.isEmpty()) {
            return;
        }
        List<String> filteredPreSql = filterSqlListForTable(writerConfig.get("preSql"), currentTable, allTables);
        if (filteredPreSql.isEmpty()) {
            writerConfig.remove("preSql");
        } else {
            writerConfig.put("preSql", filteredPreSql);
        }
        List<String> filteredPostSql = filterSqlListForTable(writerConfig.get("postSql"), currentTable, allTables);
        if (filteredPostSql.isEmpty()) {
            writerConfig.remove("postSql");
        } else {
            writerConfig.put("postSql", filteredPostSql);
        }
    }

    private void applyPerContentExtraColumns(List<Map<String, Object>> contentList, String writerType) {
        if (contentList == null || contentList.isEmpty()) {
            return;
        }
        for (Map<String, Object> content : contentList) {
            Map<String, Object> readerParams = contentParameters(content, "reader");
            Map<String, Object> writerParams = contentParameters(content, "writer");
            if (writerParams == null) {
                continue;
            }
            String sourceTable = resolveSourceTableForExtra(readerParams, readerParams, writerParams);
            if (!ModelTargetGuard.isBound(writerParams)) injectExtraColumnsPostSql(writerParams, writerType, sourceTable);
        }
    }

    private void stripColumnRuleKeys(List<Map<String, Object>> contentList) {
        if (contentList == null || contentList.isEmpty()) {
            return;
        }
        for (Map<String, Object> content : contentList) {
            Map<String, Object> writerParams = contentParameters(content, "writer");
            if (writerParams == null) {
                continue;
            }
            for (String key : COLUMN_RULE_KEYS) {
                writerParams.remove(key);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> contentParameters(Map<String, Object> content, String key) {
        if (content == null || !StringUtils.hasText(key)) {
            return null;
        }
        Object nodeObj = content.get(key);
        if (!(nodeObj instanceof Map<?, ?> nodeMap)) {
            return null;
        }
        Object parameterObj = nodeMap.get("parameter");
        if (parameterObj instanceof Map<?, ?> parameterMap) {
            return (Map<String, Object>) parameterMap;
        }
        return null;
    }

    private List<String> filterSqlListForTable(Object sqlObj, String currentTable, List<String> allTables) {
        if (!(sqlObj instanceof List<?> sqlList) || sqlList.isEmpty()) {
            return List.of();
        }
        List<String> filtered = new java.util.ArrayList<>();
        for (Object item : sqlList) {
            String sql = normalizeText(item);
            if (!StringUtils.hasText(sql)) {
                continue;
            }
            if (!sqlReferencesAnyTrackedTable(sql, allTables)) {
                filtered.add(sql);
                continue;
            }
            if (sqlReferencesTable(sql, currentTable)) {
                filtered.add(sql);
            }
        }
        return filtered;
    }

    private boolean sqlReferencesAnyTrackedTable(String sql, List<String> tables) {
        if (!StringUtils.hasText(sql) || tables == null || tables.isEmpty()) {
            return false;
        }
        for (String table : tables) {
            if (sqlReferencesTable(sql, table)) {
                return true;
            }
        }
        return false;
    }

    private boolean sqlReferencesTable(String sql, String table) {
        if (!StringUtils.hasText(sql) || !StringUtils.hasText(table)) {
            return false;
        }
        String normalizedSql = normalizeSqlForTableMatch(sql);
        List<String> tokens = buildTableMatchTokens(table);
        for (String token : tokens) {
            if (hasTokenBoundaryMatch(normalizedSql, token)) {
                return true;
            }
        }
        return false;
    }

    private String normalizeSqlForTableMatch(String sql) {
        if (!StringUtils.hasText(sql)) {
            return "";
        }
        return sql.toLowerCase(Locale.ROOT).replace("\"", "").replace("`", "");
    }

    private List<String> buildTableMatchTokens(String table) {
        String normalized = normalizeText(table);
        if (!StringUtils.hasText(normalized)) {
            return List.of();
        }
        String compact = normalized.toLowerCase(Locale.ROOT).replace("\"", "").replace("`", "");
        java.util.LinkedHashSet<String> tokens = new java.util.LinkedHashSet<>();
        if (StringUtils.hasText(compact)) {
            tokens.add(compact);
        }
        String stripped = stripSchema(compact);
        if (StringUtils.hasText(stripped)) {
            tokens.add(stripped);
        }
        return List.copyOf(tokens);
    }

    private boolean hasTokenBoundaryMatch(String text, String token) {
        if (!StringUtils.hasText(text) || !StringUtils.hasText(token)) {
            return false;
        }
        Pattern pattern = Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(token) + "(?![a-z0-9_])");
        return pattern.matcher(text).find();
    }

    private void applyJobDefaults(
        Map<String, Object> jobConfig,
        String readerType,
        Map<String, Object> readerConfig,
        String writerType,
        Map<String, Object> writerConfig
    ) {
        if (jobConfig == null || jobConfig.isEmpty()) {
            return;
        }
        Object jobObj = jobConfig.get("job");
        if (!(jobObj instanceof Map<?, ?> jobMap)) {
            return;
        }
        Object contentObj = jobMap.get("content");
        if (!(contentObj instanceof List<?> list) || list.isEmpty()) {
            return;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> contentMap)) {
                continue;
            }
            applyNodeDefaults(contentMap, "reader", readerType, readerConfig);
            applyNodeDefaults(contentMap, "writer", writerType, writerConfig);
        }
    }

    private void applyNodeDefaults(
        Map<?, ?> contentMap,
        String key,
        String pluginType,
        Map<String, Object> fallbackConfig
    ) {
        Object nodeObj = contentMap.get(key);
        if (!(nodeObj instanceof Map<?, ?> nodeMap)) {
            return;
        }
        Object paramObj = nodeMap.get("parameter");
        if (!(paramObj instanceof Map<?, ?> paramMap)) {
            return;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        paramMap.forEach((k, v) -> {
            if (k != null) {
                params.put(k.toString(), v);
            }
        });
        String normalizedPlugin = normalizePluginName(
            StringUtils.hasText(normalizeText(nodeMap.get("name"))) ? normalizeText(nodeMap.get("name")) : pluginType,
            key
        );
        Map<Object, Object> resolvedNode = new LinkedHashMap<>(nodeMap);
        if (StringUtils.hasText(normalizedPlugin)) {
            resolvedNode.put("name", normalizedPlugin);
        }
        if (fallbackConfig != null && !fallbackConfig.isEmpty()) {
            mergeMissing(params, fallbackConfig, "jdbcUrl");
            mergeMissing(params, fallbackConfig, "jdbc_url");
            mergeMissing(params, fallbackConfig, "url");
            mergeMissing(params, fallbackConfig, "jdbc");
            mergeMissing(params, fallbackConfig, "jdbcURL");
            mergeMissing(params, fallbackConfig, "username");
            mergeMissing(params, fallbackConfig, "password");
            mergeMissing(params, fallbackConfig, "host");
            mergeMissing(params, fallbackConfig, "port");
            mergeMissing(params, fallbackConfig, "database");
            mergeMissing(params, fallbackConfig, "schema");
            mergeMissing(params, fallbackConfig, "connection");
            mergeMissing(params, fallbackConfig, "table");
            mergeMissing(params, fallbackConfig, "tables");
            for (String authoritativeKey : CONNECTION_OVERRIDE_KEYS) {
                if (!"connection".equalsIgnoreCase(authoritativeKey)
                    && fallbackConfig.containsKey(authoritativeKey)) {
                    params.put(authoritativeKey, fallbackConfig.get(authoritativeKey));
                }
            }
        }
        ensureDriver(normalizedPlugin, params);
        if ("writer".equalsIgnoreCase(key)) {
            ensureWriterConnection(pluginType, params);
            stripDestinationMetadata(params);
        }
        resolvedNode.put("parameter", params);
        @SuppressWarnings("unchecked")
        Map<Object, Object> resolvedContent = (Map<Object, Object>) contentMap;
        resolvedContent.put(key, resolvedNode);
    }

    private void stripDestinationMetadata(Map<String, Object> writerConfig) {
        if (writerConfig == null || writerConfig.isEmpty()) {
            return;
        }
        DESTINATION_METADATA_KEYS.forEach(writerConfig::remove);
    }

    private void mergeMissing(Map<String, Object> target, Map<String, Object> source, String key) {
        if (target == null || source == null || !source.containsKey(key)) {
            return;
        }
        if (!target.containsKey(key) || !StringUtils.hasText(normalizeText(target.get(key)))) {
            target.put(key, source.get(key));
        }
    }

    private String resolveJobDir() {
        String jobDir = properties.getJobDir();
        if (!StringUtils.hasText(jobDir)) {
            throw new IllegalStateException("未配置 Addax 作业目录");
        }
        return jobDir.trim();
    }

    private String buildJobName(String taskName) {
        String base = StringUtils.hasText(taskName) ? taskName.trim().toLowerCase(Locale.ROOT) : "addax-job";
        base = base.replaceAll("[^a-z0-9-_]+", "-");
        if (!StringUtils.hasText(base)) {
            base = "addax-job";
        }
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return base + "-" + suffix + ".json";
    }

    public Path managedJobDirectory() { return Paths.get(resolveJobDir()).toAbsolutePath().normalize(); }

    public String toContainerJobPath(String jobPath) {
        if (!StringUtils.hasText(jobPath)) {
            return jobPath;
        }
        String normalized = jobPath.trim();
        if (normalized.startsWith(ADDAX_CONTAINER_DIR + "/")) {
            return normalized;
        }
        Path path = Paths.get(normalized);
        Path filename = path.getFileName();
        if (filename == null) {
            return normalized;
        }
        return ADDAX_CONTAINER_DIR + "/" + filename;
    }

    public List<String> listWriterTablesFromJob(String jobPath) {
        if (!StringUtils.hasText(jobPath)) {
            return List.of();
        }
        Path path = Paths.get(jobPath.trim());
        if (!Files.exists(path)) {
            return List.of();
        }
        try {
            Map<String, Object> jobConfig = readManagedJob(path);
            Object jobObj = jobConfig.get("job");
            if (!(jobObj instanceof Map<?, ?> jobMap)) {
                return List.of();
            }
            Object contentObj = jobMap.get("content");
            if (!(contentObj instanceof List<?> contentList)) {
                return List.of();
            }
            java.util.LinkedHashSet<String> tables = new java.util.LinkedHashSet<>();
            for (Object contentItem : contentList) {
                if (!(contentItem instanceof Map<?, ?> contentMap)) {
                    continue;
                }
                Object writerObj = contentMap.get("writer");
                if (!(writerObj instanceof Map<?, ?> writerMap)) {
                    continue;
                }
                Object parameterObj = writerMap.get("parameter");
                if (!(parameterObj instanceof Map<?, ?> parameterMap)) {
                    continue;
                }
                Map<String, Object> params = new LinkedHashMap<>();
                parameterMap.forEach((k, v) -> {
                    if (k != null) {
                        params.put(k.toString(), v);
                    }
                });
                tables.addAll(extractTables(params));
            }
            return new java.util.ArrayList<>(tables);
        } catch (Exception ex) {
            LOG.warn("Failed to read writer tables from Addax job {}: {}", jobPath, ex.getMessage());
            return List.of();
        }
    }

    private Map<String, Object> safeMap(Map<String, Object> value) {
        return value == null ? Map.of() : new LinkedHashMap<>(value);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> deepCopyConfig(Map<String, Object> source) {
        if (source == null) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> map) {
                copy.put(entry.getKey(), deepCopyConfig((Map<String, Object>) map));
            } else if (value instanceof List<?> list) {
                java.util.ArrayList<Object> listCopy = new java.util.ArrayList<>(list.size());
                for (Object item : list) {
                    if (item instanceof Map<?, ?> itemMap) {
                        listCopy.add(deepCopyConfig((Map<String, Object>) itemMap));
                    } else {
                        listCopy.add(item);
                    }
                }
                copy.put(entry.getKey(), listCopy);
            } else {
                copy.put(entry.getKey(), value);
            }
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private void normalizeAddaxJobConfig(Map<String, Object> jobConfig) {
        if (jobConfig == null || jobConfig.isEmpty()) {
            return;
        }
        Object jobObj = jobConfig.get("job");
        if (!(jobObj instanceof Map<?, ?> jobMap)) {
            return;
        }
        Object contentObj = jobMap.get("content");
        if (!(contentObj instanceof List<?> contentList)) {
            return;
        }
        List<Object> expanded = new java.util.ArrayList<>();
        for (Object item : contentList) {
            if (item instanceof Map<?, ?> contentMap) {
                Map<String, Object> readerParams = normalizeReaderWriter(contentMap, "reader");
                Map<String, Object> writerParams = normalizeReaderWriter(contentMap, "writer");
                replaceWriterTablePlaceholders(readerParams, writerParams);
                // Split multi-table content blocks into per-table blocks
                if (readerParams != null && writerParams != null) {
                    String rName = normalizeText(((Map<?, ?>) contentMap.get("reader")).get("name"));
                    String wName = normalizeText(((Map<?, ?>) contentMap.get("writer")).get("name"));
                    List<Map<String, Object>> split = splitPerTable(
                        rName != null ? rName : "", readerParams,
                        wName != null ? wName : "", writerParams
                    );
                    if (split.size() > 1) {
                        expanded.addAll(split);
                        continue;
                    }
                }
            }
            expanded.add(item);
        }
        if (expanded.size() != contentList.size()) {
            ((Map<Object, Object>) jobMap).put("content", expanded);
        }
    }

    private Map<String, Object> normalizeReaderWriter(Map<?, ?> contentMap, String key) {
        Object nodeObj = contentMap.get(key);
        if (!(nodeObj instanceof Map<?, ?> nodeMap)) {
            return null;
        }
        String pluginType = normalizeText(nodeMap.get("name"));
        String normalizedPlugin = normalizePluginName(pluginType, key);
        Object paramObj = nodeMap.get("parameter");
        if (!(paramObj instanceof Map<?, ?> paramMap)) {
            return null;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        paramMap.forEach((k, v) -> {
            if (k != null) {
                params.put(k.toString(), v);
            }
        });
        if (StringUtils.hasText(normalizedPlugin) && nodeMap instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<Object, Object> mutable = (Map<Object, Object>) nodeMap;
            mutable.put("name", normalizedPlugin);
            pluginType = normalizedPlugin;
        }
        ensureDriver(pluginType, params);
        if ("writer".equalsIgnoreCase(key)) {
            ensureWriterConnection(pluginType, params);
        }
        if ("writer".equalsIgnoreCase(key) && StringUtils.hasText(pluginType) && !StringUtils.hasText(normalizeText(params.get("writerType")))) {
            params.put("writerType", pluginType);
        }
        if (nodeMap instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<Object, Object> mutable = (Map<Object, Object>) nodeMap;
            mutable.put("parameter", params);
        }
        return params;
    }

    private String normalizePluginName(String pluginType, String key) {
        if (!StringUtils.hasText(pluginType)) {
            return pluginType;
        }
        String normalized = pluginType.trim();
        String lower = normalized.toLowerCase(Locale.ROOT);
        if ("dm".equals(lower) || "dameng".equals(lower) || "dm8".equals(lower) || "dameng8".equals(lower)) {
            return "reader".equalsIgnoreCase(key) ? "rdbmsreader" : "rdbmswriter";
        }
        if ("dmreader".equals(lower)) {
            return "rdbmsreader";
        }
        if ("dmwriter".equals(lower)) {
            return "rdbmswriter";
        }
        if ("reader".equalsIgnoreCase(key) && "rdbms".equals(lower)) {
            return "rdbmsreader";
        }
        if ("writer".equalsIgnoreCase(key) && "rdbms".equals(lower)) {
            return "rdbmswriter";
        }
        return normalized;
    }

    private void ensureWriterConnection(String pluginType, Map<String, Object> params) {
        jdbcConfigNormalizer.ensureWriterConnection(pluginType, params);
    }

    /**
     * Append {@code sslmode=disable} to PostgreSQL JDBC URLs that don't already
     * specify an SSL mode.  This avoids SSL handshake failures when the target
     * PostgreSQL server does not have SSL enabled.
     */
    private void ensurePostgresSslMode(Map<String, Object> params) {
        if (params == null) {
            return;
        }
        // top-level jdbcUrl
        Object topUrl = params.get("jdbcUrl");
        if (topUrl instanceof String s) {
            params.put("jdbcUrl", appendSslDisable(s));
        }
        // connection list
        Object conn = params.get("connection");
        if (conn instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?>) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) entry;
                    Object url = m.get("jdbcUrl");
                    if (url instanceof String s) {
                        m.put("jdbcUrl", appendSslDisable(s));
                    }
                }
            }
        }
    }

    private String appendSslDisable(String url) {
        if (url == null || !url.startsWith("jdbc:postgresql:")) {
            return url;
        }
        if (url.contains("sslmode=") || url.contains("ssl=")) {
            return url;
        }
        return url + (url.contains("?") ? "&" : "?") + "sslmode=disable";
    }

    private List<String> normalizeJdbcUrlList(Object value) {
        List<String> urls = new java.util.ArrayList<>();
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                String text = normalizeText(item);
                if (StringUtils.hasText(text)) {
                    urls.add(text);
                }
            }
        } else {
            String text = normalizeText(value);
            if (StringUtils.hasText(text)) {
                urls.add(text);
            }
        }
        return urls;
    }

    private Map<String, Object> ensureDriver(String pluginType, Map<String, Object> config) {
        return jdbcConfigNormalizer.ensureDriver(pluginType, config);
    }

    private void normalizeJdbcUrl(String pluginType, Map<String, Object> config) {
        jdbcConfigNormalizer.normalizeJdbcUrl(pluginType, config);
    }

    private Map<String, Object> toStringKeyMap(Map<?, ?> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (source == null || source.isEmpty()) {
            return copy;
        }
        source.forEach((k, v) -> {
            if (k != null) {
                copy.put(k.toString(), v);
            }
        });
        return copy;
    }

    private void fillJdbcUrlIfMissing(String pluginType, Map<?, ?> map) {
        if (map == null) {
            return;
        }
        Object direct = map.get("jdbcUrl");
        if (StringUtils.hasText(normalizeText(direct))) {
            return;
        }
        Object legacy = firstNonBlank(map.get("jdbc_url"), map.get("url"), map.get("jdbc"), map.get("jdbcURL"));
        String legacyUrl = normalizeText(legacy);
        if (StringUtils.hasText(legacyUrl) && map instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<Object, Object> mutable = (Map<Object, Object>) map;
            mutable.put("jdbcUrl", legacyUrl);
            return;
        }
        String host = normalizeText(map.get("host"));
        String port = normalizeText(map.get("port"));
        String database = normalizeText(map.get("database"));
        if (!StringUtils.hasText(database)) {
            database = normalizeText(map.get("db"));
        }
        if (!StringUtils.hasText(database)) {
            database = normalizeText(map.get("schema"));
        }
        if (!StringUtils.hasText(host) || !StringUtils.hasText(database)) {
            return;
        }
        String jdbcUrl = buildJdbcUrlFromParts(pluginType, host, port, database);
        if (StringUtils.hasText(jdbcUrl) && map instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<Object, Object> mutable = (Map<Object, Object>) map;
            mutable.put("jdbcUrl", jdbcUrl);
        }
    }

    private String buildJdbcUrlFromParts(String pluginType, String host, String port, String database) {
        if (!StringUtils.hasText(host) || !StringUtils.hasText(database)) {
            return null;
        }
        String type = normalizeText(pluginType).toLowerCase(Locale.ROOT);
        String resolvedPort = StringUtils.hasText(port) ? port : null;
        if (type.contains("postgres")) {
            return "jdbc:postgresql://" + host + (resolvedPort == null ? "" : ":" + resolvedPort) + "/" + database;
        }
        if (type.contains("mysql") || type.contains("mariadb")) {
            return "jdbc:mysql://" + host + (resolvedPort == null ? "" : ":" + resolvedPort) + "/" + database;
        }
        if (type.contains("oracle")) {
            return "jdbc:oracle:thin:@" + host + (resolvedPort == null ? "" : ":" + resolvedPort) + ":" + database;
        }
        if (type.contains("sqlserver") || type.contains("mssql")) {
            return "jdbc:sqlserver://" + host + (resolvedPort == null ? "" : ":" + resolvedPort) + ";databaseName=" + database;
        }
        if (type.contains("dm")) {
            return "jdbc:dm://" + host + (resolvedPort == null ? "" : ":" + resolvedPort);
        }
        if (type.contains("rdbms")) {
            return "jdbc:postgresql://" + host + (resolvedPort == null ? "" : ":" + resolvedPort) + "/" + database;
        }
        return null;
    }

    private Object firstNonBlank(Object... values) {
        if (values == null) {
            return null;
        }
        for (Object value : values) {
            String text = normalizeText(value);
            if (StringUtils.hasText(text)) {
                return value;
            }
        }
        return null;
    }

    private void normalizeJdbcUrlField(Map<?, ?> map, String key, boolean preferList) {
        if (map == null || !map.containsKey(key)) {
            return;
        }
        Object raw = map.get(key);
        Object normalized = normalizeJdbcUrlValue(raw, preferList);
        if (normalized != raw && map instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<Object, Object> mutable = (Map<Object, Object>) map;
            mutable.put(key, normalized);
        }
    }

    private Object normalizeJdbcUrlValue(Object raw, boolean preferList) {
        if (raw == null) {
            return raw;
        }
        if (raw instanceof List<?> list) {
            List<String> cleaned = list.stream()
                .map(this::normalizeText)
                .filter(StringUtils::hasText)
                .toList();
            if (cleaned.isEmpty()) {
                return raw;
            }
            return preferList ? cleaned : cleaned.get(0);
        }
        if (raw instanceof String str) {
            String trimmed = str.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                try {
                    List<String> parsed = objectMapper.readValue(
                        trimmed,
                        new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {}
                    );
                    List<String> cleaned = parsed.stream()
                        .map(this::normalizeText)
                        .filter(StringUtils::hasText)
                        .toList();
                    if (!cleaned.isEmpty()) {
                        return preferList ? cleaned : cleaned.get(0);
                    }
                } catch (Exception ex) {
                    LOG.debug("Failed to parse jdbcUrl array: {}", ex.getMessage());
                }
            }
            String url = normalizeText(trimmed);
            if (StringUtils.hasText(url) && preferList) {
                return List.of(url);
            }
            return url;
        }
        return raw;
    }

    private boolean isWriter(String pluginType) {
        if (!StringUtils.hasText(pluginType)) {
            return false;
        }
        return pluginType.toLowerCase(Locale.ROOT).contains("writer");
    }

    private String resolveJdbcUrl(Map<String, Object> config) {
        Object direct = config.get("jdbcUrl");
        String url = firstStringValue(direct);
        if (StringUtils.hasText(url)) {
            return url;
        }
        Object connection = config.get("connection");
        if (connection instanceof Map<?, ?> connMap) {
            Object connUrl = connMap.get("jdbcUrl");
            return firstStringValue(connUrl);
        }
        if (connection instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap) {
                    String candidate = firstStringValue(entryMap.get("jdbcUrl"));
                    if (StringUtils.hasText(candidate)) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    private String firstStringValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String str) {
            return normalizeText(str);
        }
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                String text = normalizeText(item);
                if (StringUtils.hasText(text)) {
                    return text;
                }
            }
        }
        return normalizeText(value);
    }

    private String normalizeText(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return StringUtils.hasText(text) ? text : null;
    }

    private void replaceWriterTablePlaceholders(Map<String, Object> readerConfig, Map<String, Object> writerConfig) {
        if (readerConfig == null || writerConfig == null) {
            return;
        }
        List<String> sourceTables = extractTables(readerConfig);
        if (sourceTables.isEmpty()) {
            return;
        }
        List<String> existingTargets = extractTables(writerConfig);
        boolean hadPlaceholder = hasTablePlaceholderInConfig(writerConfig);
        if (!hadPlaceholder && !existingTargets.isEmpty()) {
            // Keep explicit writer table mapping as-is (e.g. prefixed targets like ods_erp_*).
            return;
        }
        List<String> targetTables = normalizeWriterTables(writerConfig, sourceTables);
        replaceTableField(writerConfig, targetTables);
        Object connection = writerConfig.get("connection");
        if (connection instanceof Map<?, ?> map) {
            replaceTableField(map, targetTables);
        } else if (connection instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap) {
                    replaceTableField(entryMap, targetTables);
                }
            }
        }
        if (hadPlaceholder) {
            List<String> resolvedTargets = extractTables(writerConfig);
            LOG.info(
                "Resolved Addax writer table placeholder: sources={}, targets={}",
                summarizeTables(sourceTables),
                summarizeTables(resolvedTargets)
            );
        }
    }

    private List<String> normalizeWriterTables(Map<String, Object> writerConfig, List<String> sourceTables) {
        if (sourceTables == null || sourceTables.isEmpty()) {
            return List.of();
        }
        String prefix = normalizeText(writerConfig == null ? null : writerConfig.get("tablePrefix"));
        if (!StringUtils.hasText(prefix) && writerConfig != null) {
            prefix = normalizeText(writerConfig.get("prefix"));
        }
        if (!StringUtils.hasText(prefix) && writerConfig != null) {
            prefix = normalizeText(writerConfig.get("targetPrefix"));
        }
        List<String> normalized = new java.util.ArrayList<>(sourceTables.size());
        for (String source : sourceTables) {
            String value = normalizeText(source);
            if (!StringUtils.hasText(value)) {
                continue;
            }
            String base = value;
            if (value.contains(".")) {
                base = value.substring(value.lastIndexOf('.') + 1);
            }
            if (StringUtils.hasText(prefix)) {
                base = prefix + base;
            }
            normalized.add(base);
        }
        return normalized.isEmpty() ? sourceTables : normalized;
    }

    private boolean hasTablePlaceholderInConfig(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return false;
        }
        return extractTables(config).stream()
            .anyMatch(table -> table != null && table.contains(TABLE_PLACEHOLDER));
    }

    private String summarizeTables(List<String> tables) {
        if (tables == null || tables.isEmpty()) {
            return "[]";
        }
        int max = 10;
        if (tables.size() <= max) {
            return tables.toString();
        }
        return tables.subList(0, max).toString() + "...(" + tables.size() + ")";
    }

    private List<String> extractTables(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return List.of();
        }
        List<String> direct = extractTableValues(config.get("table"));
        if (!direct.isEmpty()) {
            return direct;
        }
        List<String> directAlt = extractTableValues(config.get("tables"));
        if (!directAlt.isEmpty()) {
            return directAlt;
        }
        Object connection = config.get("connection");
        if (connection instanceof Map<?, ?> map) {
            List<String> values = extractTableValues(map.get("table"));
            if (!values.isEmpty()) {
                return values;
            }
            List<String> altValues = extractTableValues(map.get("tables"));
            if (!altValues.isEmpty()) {
                return altValues;
            }
        } else if (connection instanceof List<?> list) {
            java.util.LinkedHashSet<String> collected = new java.util.LinkedHashSet<>();
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap) {
                    collected.addAll(extractTableValues(entryMap.get("table")));
                    collected.addAll(extractTableValues(entryMap.get("tables")));
                }
            }
            if (!collected.isEmpty()) {
                return List.copyOf(collected);
            }
        }
        return List.of();
    }

    private List<String> extractTableValues(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof String str) {
            String normalized = normalizeText(str);
            return StringUtils.hasText(normalized) ? List.of(normalized) : List.of();
        }
        if (value instanceof Iterable<?> iterable) {
            java.util.LinkedHashSet<String> collected = new java.util.LinkedHashSet<>();
            for (Object entry : iterable) {
                String normalized = normalizeText(entry);
                if (StringUtils.hasText(normalized)) {
                    collected.add(normalized);
                }
            }
            return List.copyOf(collected);
        }
        return List.of();
    }

    private void replaceTableField(Map<?, ?> map, List<String> sourceTables) {
        if (map == null || !map.containsKey("table")) {
            return;
        }
        Object raw = map.get("table");
        List<String> expanded = expandTableValue(raw, sourceTables);
        if (expanded == null || expanded.isEmpty()) {
            return;
        }
        if (map instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<Object, Object> mutable = (Map<Object, Object>) map;
            mutable.put("table", expanded);
        }
    }

    private List<String> expandTableValue(Object raw, List<String> sourceTables) {
        if (raw == null) {
            return List.of();
        }
        if (raw instanceof String str) {
            return expandTableTemplate(str, sourceTables);
        }
        if (raw instanceof Iterable<?> iterable) {
            java.util.LinkedHashSet<String> expanded = new java.util.LinkedHashSet<>();
            for (Object entry : iterable) {
                if (entry == null) {
                    continue;
                }
                expanded.addAll(expandTableTemplate(entry.toString(), sourceTables));
            }
            return List.copyOf(expanded);
        }
        return List.of();
    }

    private List<String> expandTableTemplate(String template, List<String> sourceTables) {
        String normalized = normalizeText(template);
        if (!StringUtils.hasText(normalized)) {
            return List.of();
        }
        if (!normalized.contains(TABLE_PLACEHOLDER)) {
            return List.of(normalized);
        }
        java.util.LinkedHashSet<String> resolved = new java.util.LinkedHashSet<>();
        for (String source : sourceTables) {
            if (!StringUtils.hasText(source)) {
                continue;
            }
            resolved.add(normalized.replace(TABLE_PLACEHOLDER, source));
        }
        return List.copyOf(resolved);
    }

    /**
     * 从IngestionTask实体创建Addax Job
     */
    public AddaxJobResult createJobFromTask(com.yuzhi.dts.ingestion.domain.IngestionTask task) {
        return createJobFromTask(task, null, null);
    }

    public AddaxJobResult createJobFromTask(
        com.yuzhi.dts.ingestion.domain.IngestionTask task,
        String readerTypeOverride,
        Map<String, Object> readerConfigOverride
    ) {
        return createJobFromTask(task, readerTypeOverride, readerConfigOverride, null);
    }

    public AddaxJobResult createJobFromTask(
        com.yuzhi.dts.ingestion.domain.IngestionTask task,
        String readerTypeOverride,
        Map<String, Object> readerConfigOverride,
        Map<String, Object> runtimeReaderOverrides
    ) {
        return createJobFromTask(task, readerTypeOverride, readerConfigOverride, runtimeReaderOverrides, null);
    }

    public AddaxJobResult createJobFromTask(
        com.yuzhi.dts.ingestion.domain.IngestionTask task,
        String readerTypeOverride,
        Map<String, Object> readerConfigOverride,
        Map<String, Object> runtimeReaderOverrides,
        Map<String, Object> runtimeContext
    ) {
        if (task == null) {
            throw new IllegalArgumentException("IngestionTask cannot be null");
        }

        // 将JsonNode转换为Map
        Map<String, Object> readerConfig = readerConfigOverride != null
            ? mergeReaderConfig(readerConfigOverride, task.getSourceConfig())
            : jsonNodeToMap(task.getSourceConfig());
        Map<String, Object> writerConfig = task.getDestinationConfig() != null
            ? jsonNodeToMap(task.getDestinationConfig())
            : Map.of();
        writerConfig = resolveManagedDestinationConfig(writerConfig);
        String writerType = normalizeWriterType(task.getDestinationType() != null ? task.getDestinationType() : "postgresqlwriter");
        applyTableMapping(task.getTableMapping(), readerConfig, writerConfig, writerType);
        Map<String, Object> jobConfig = task.getAddaxConfig() != null
            ? jsonNodeToMap(task.getAddaxConfig())
            : null;

        String resolvedReaderType = normalizeReaderType(StringUtils.hasText(readerTypeOverride) ? readerTypeOverride : task.getSourceType());
        // Map file source types to Addax plugin names
        if (StringUtils.hasText(resolvedReaderType)) {
            String lower = resolvedReaderType.toLowerCase(Locale.ROOT);
            if ("excel".equals(lower)) resolvedReaderType = "excelreader";
            else if ("csv".equals(lower)) resolvedReaderType = "txtfilereader";
        }
        String inferredFileReaderType = inferFileReaderTypeFromConfig(readerConfig);
        if (StringUtils.hasText(inferredFileReaderType)) {
            String normalizedResolved = StringUtils.hasText(resolvedReaderType) ? resolvedReaderType.toLowerCase(Locale.ROOT) : null;
            boolean hasFileHints = hasFileSourceHint(readerConfig);
            boolean resolvedIsFileReader = isFileReaderType(normalizedResolved);
            if (!StringUtils.hasText(normalizedResolved) || resolvedIsFileReader || hasFileHints) {
                if (!StringUtils.hasText(normalizedResolved) || !normalizedResolved.equals(inferredFileReaderType) || hasFileHints) {
                    LOG.warn(
                        "Task {} declared readerType '{}' but file metadata suggests '{}'; using '{}'.",
                        task.getName(),
                        normalizedResolved == null ? "<null>" : normalizedResolved,
                        inferredFileReaderType,
                        inferredFileReaderType
                    );
                    resolvedReaderType = inferredFileReaderType;
                }
            }
        }
        // BUG-003 fix: For file-based readers, always regenerate job config from current
        // column definitions. Using saved addaxConfig would skip DDL injection (DROP + CREATE),
        // causing stale table schema when columns are modified.
        if (isFileReaderType(resolvedReaderType)) {
            applyManagedFileLandingTarget(readerConfig, writerConfig, writerType);
            jobConfig = null;
        }
        if (ModelTargetGuard.isBound(writerConfig)) jobConfig = null;
        return createJob(
            task.getName(),
            resolvedReaderType,
            readerConfig,
            writerType,
            writerConfig,
            jobConfig,
            task.getSyncMode(),
            runtimeReaderOverrides,
            runtimeContext
        );
    }

    private Map<String, Object> resolveManagedDestinationConfig(Map<String, Object> config) {
        Map<String, Object> resolved = config == null ? new LinkedHashMap<>() : new LinkedHashMap<>(config);
        String rawId = null;
        for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
            String candidate = normalizeText(resolved.get(key));
            if (StringUtils.hasText(candidate)) {
                rawId = candidate;
                break;
            }
        }
        if (!StringUtils.hasText(rawId)) {
            return resolved;
        }
        if (sourceResolver == null) {
            throw new IllegalStateException("Managed destination resolver is unavailable");
        }
        UUID dataSourceId;
        try {
            dataSourceId = UUID.fromString(rawId);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid managed destination data source id");
        }
        JdbcMetadataService.JdbcConnectionInfo info = sourceResolver.resolveJdbcInfo(dataSourceId);
        resolved.put("_managedDestination", true);
        resolved.put("jdbcUrl", info.jdbcUrl());
        putOrRemove(resolved, "username", info.username());
        putOrRemove(resolved, "password", info.password());
        putOrRemove(resolved, "driverClass", info.driverClass());
        putOrRemove(resolved, "driverVersion", info.driverVersion());
        if (info.jdbcProperties() == null || info.jdbcProperties().isEmpty()) {
            resolved.remove("jdbcProperties");
        } else {
            resolved.put("jdbcProperties", new LinkedHashMap<>(info.jdbcProperties()));
        }
        return resolved;
    }

    private void applyManagedFileLandingTarget(
        Map<String, Object> readerConfig,
        Map<String, Object> writerConfig,
        String writerType
    ) {
        if (readerConfig == null || writerConfig == null) {
            return;
        }
        Object landingConfig = readerConfig.get("_fileLanding");
        if (!(landingConfig instanceof Map<?, ?> landing)) {
            return;
        }
        String landingMode = normalizeText(landing.get("landingMode"));
        if (!"create_new".equals(landingMode) && !"recreate_existing".equals(landingMode)) {
            throw new IllegalStateException("文件落地方式无效");
        }
        String targetTable = validateManagedFileTableName(landing.get("targetTable"), "目标表", writerType);
        if (FileLoadMode.from(landing.get("loadMode")) == FileLoadMode.APPEND && "recreate_existing".equals(landingMode)) {
            throw new IllegalStateException(TargetTableProvisioner.APPEND_RECREATE_CONFLICT);
        }
        if ("recreate_existing".equals(landingMode)) {
            String referenceTable = validateManagedFileTableName(landing.get("referenceTable"), "参考表", writerType);
            if (!sameManagedFileTable(targetTable, referenceTable, writerType)) {
                throw new IllegalStateException("全量重建必须使用已选择的原表名");
            }
            Object confirmed = landing.get("recreateConfirmed");
            boolean recreateConfirmed = Boolean.TRUE.equals(confirmed)
                || (confirmed instanceof String value && Boolean.parseBoolean(value.trim()));
            if (!recreateConfirmed) {
                throw new IllegalStateException("未确认全量重建原表");
            }
        }
        List<String> targetTables = List.of(targetTable);
        boolean topLevelUpdated = setExistingManagedFileTableFields(writerConfig, targetTables);
        Object connection = writerConfig.get("connection");
        boolean connectionUpdated = false;
        if (connection instanceof Map<?, ?> map) {
            setManagedFileTableFields(map, targetTables);
            connectionUpdated = true;
        } else if (connection instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap) {
                    setManagedFileTableFields(entryMap, targetTables);
                    connectionUpdated = true;
                }
            }
        }
        if (!topLevelUpdated && !connectionUpdated) {
            writerConfig.put("table", targetTables);
        }
    }

    private String validateManagedFileTableName(Object raw, String label, String writerType) {
        String tableName = normalizeText(raw);
        if (!StringUtils.hasText(tableName)) {
            throw new IllegalStateException("文件落地" + label + "不能为空");
        }
        String[] parts = tableName.split("\\.", -1);
        if (parts.length > 2) {
            throw new IllegalStateException("文件落地" + label + "格式不合法");
        }
        for (String part : parts) {
            if (!part.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalStateException("文件落地" + label + "格式不合法");
            }
        }
        return isPostgresWriter(writerType) ? tableName.toLowerCase(Locale.ROOT) : tableName;
    }

    private boolean sameManagedFileTable(String left, String right, String writerType) {
        if (!isPostgresWriter(writerType)) {
            return left.equals(right);
        }
        String normalizedLeft = left.contains(".") ? left : "public." + left;
        String normalizedRight = right.contains(".") ? right : "public." + right;
        return normalizedLeft.equals(normalizedRight);
    }

    private boolean setExistingManagedFileTableFields(Map<?, ?> config, List<String> targetTables) {
        boolean updated = false;
        if (config.containsKey("table")) {
            putManagedFileTableField(config, "table", targetTables);
            updated = true;
        }
        if (config.containsKey("tables")) {
            putManagedFileTableField(config, "tables", targetTables);
            updated = true;
        }
        return updated;
    }

    private void setManagedFileTableFields(Map<?, ?> config, List<String> targetTables) {
        if (!setExistingManagedFileTableFields(config, targetTables)) {
            putManagedFileTableField(config, "table", targetTables);
        }
    }

    @SuppressWarnings("unchecked")
    private void putManagedFileTableField(Map<?, ?> config, String field, List<String> targetTables) {
        ((Map<Object, Object>) config).put(field, targetTables);
    }

    private void putOrRemove(Map<String, Object> target, String key, String value) {
        if (value == null) {
            target.remove(key);
        } else {
            target.put(key, value);
        }
    }

    private boolean hasFileSourceHint(Map<String, Object> readerConfig) {
        if (readerConfig == null || readerConfig.isEmpty()) {
            return false;
        }
        for (String key : FILE_TYPE_HINT_KEYS) {
            if (StringUtils.hasText(firstStringValue(readerConfig.get(key)))) {
                return true;
            }
        }
        for (String key : FILE_METADATA_KEYS) {
            if (StringUtils.hasText(firstStringValue(readerConfig.get(key)))) {
                return true;
            }
        }
        return false;
    }

    private void applyReaderRuntimeOverrides(Map<String, Object> readerConfig, Map<String, Object> runtimeReaderOverrides) {
        if (readerConfig == null || runtimeReaderOverrides == null || runtimeReaderOverrides.isEmpty()) {
            return;
        }
        Map<String, Object> sanitized = sanitizeReaderOverrides(runtimeReaderOverrides);
        if (sanitized.isEmpty()) {
            return;
        }
        List<String> tables = extractTables(sanitized);
        sanitized.remove("table");
        sanitized.remove("tables");
        sanitized.remove("connection");
        readerConfig.putAll(sanitized);
        if (!tables.isEmpty()) {
            applyTables(readerConfig, tables);
        }
    }

    private boolean isFileReaderType(String readerType) {
        if (!StringUtils.hasText(readerType)) return false;
        String lower = readerType.toLowerCase(Locale.ROOT);
        return "txt".equals(lower)
            || "excelreader".equals(lower)
            || "txtfilereader".equals(lower)
            || "excel".equals(lower) || "csv".equals(lower);
    }

    private void ensureFileReaderConfig(String readerType, Map<String, Object> config) {
        if (config == null) return;
        String containerPath = normalizeText(config.get("_containerPath"));
        if (!StringUtils.hasText(containerPath)) {
            containerPath = normalizeText(config.get("path"));
        }
        if (!StringUtils.hasText(containerPath)) {
            containerPath = normalizeText(config.get("containerPath"));
        }
        if (!StringUtils.hasText(containerPath)) {
            containerPath = normalizeText(firstStringValue(config.get("hostPath")));
        }
        if (!StringUtils.hasText(containerPath)) {
            containerPath = normalizeText(firstStringValue(config.get("filePath")));
        }
        if (!StringUtils.hasText(containerPath)) {
            containerPath = normalizeText(firstStringValue(config.get("_filePath")));
        }
        if (!StringUtils.hasText(containerPath)) {
            throw new IllegalArgumentException("文件源缺少文件路径");
        }
        String lower = readerType.toLowerCase(Locale.ROOT);
        if ("excelreader".equals(lower) || "excel".equals(lower)) {
            config.putIfAbsent("path", List.of(containerPath));
            config.putIfAbsent("header", true);
        } else {
            // txtfilereader for CSV
            config.putIfAbsent("path", List.of(containerPath));
            config.putIfAbsent("encoding", "UTF-8");
            config.putIfAbsent("fieldDelimiter", ",");
            config.putIfAbsent("skipHeader", true);
            config.putIfAbsent("column", List.of("*"));
        }
        // Ensure path is a list containing the container path
        Object pathObj = config.get("path");
        if (pathObj instanceof String str) {
            config.put("path", List.of(str));
        }
    }

    /**
     * S10DC-168: empty cells of delimited files must land as SQL NULL instead of being rejected as
     * dirty records by non-text target columns (date, numeric, ...).
     *
     * <p>Addax txtfilereader maps {@code nullFormat} to NULL null-safely only on its typed column
     * path ({@code index} + {@code type}); the {@code "*"} path would hit a NullPointerException once
     * the CSV parser yields NULL for an empty field. The wizard's file columns are therefore projected
     * to explicit indexes. Values stay STRING so target-type conversion remains with the writer.
     * Columns without a name are skipped, matching the writer column list built from the same file
     * columns.
     */
    private void applyDelimitedFileNullHandling(
        String readerType,
        Map<String, Object> config,
        List<Map<String, Object>> fileColumns
    ) {
        if (config == null || !isDelimitedFileReaderType(readerType)) return;
        Object columnObj = config.get("column");
        if (columnObj == null || isWildcardColumn(columnObj)) {
            if (fileColumns == null || fileColumns.isEmpty()) return;
            List<Map<String, Object>> typedColumns = new java.util.ArrayList<>();
            for (int index = 0; index < fileColumns.size(); index++) {
                if (!StringUtils.hasText(FileSourceColumnNames.resolveName(fileColumns.get(index)))) continue;
                Map<String, Object> column = new LinkedHashMap<>();
                column.put("index", index);
                column.put("type", "string");
                typedColumns.add(column);
            }
            if (typedColumns.isEmpty()) return;
            config.put("column", typedColumns);
        } else if (!isTypedIndexColumnList(columnObj)) {
            return;
        }
        config.putIfAbsent("nullFormat", "");
    }

    private boolean isDelimitedFileReaderType(String readerType) {
        if (!StringUtils.hasText(readerType)) return false;
        String lower = readerType.toLowerCase(Locale.ROOT);
        return "txtfilereader".equals(lower) || "csv".equals(lower) || "txt".equals(lower);
    }

    private boolean isTypedIndexColumnList(Object columnObj) {
        if (!(columnObj instanceof List<?> list) || list.isEmpty()) return false;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> column)) return false;
            if (column.get("type") == null || (column.get("index") == null && column.get("value") == null)) return false;
        }
        return true;
    }

    private String inferFileReaderTypeFromConfig(Map<String, Object> readerConfig) {
        if (readerConfig == null || readerConfig.isEmpty()) {
            return null;
        }
        String typeHint = firstStringValue(readerConfig.get("_fileType"));
        String mapped = mapFileTypeHintToReader(typeHint);
        if (StringUtils.hasText(mapped)) {
            return mapped;
        }
        typeHint = firstStringValue(readerConfig.get("fileType"));
        mapped = mapFileTypeHintToReader(typeHint);
        if (StringUtils.hasText(mapped)) {
            return mapped;
        }
        for (String key : FILE_TYPE_HINT_KEYS) {
            String candidate = firstStringValue(readerConfig.get(key));
            mapped = mapFileTypeHintToReader(candidate);
            if (StringUtils.hasText(mapped)) {
                return mapped;
            }
            String fileTypeFromName = inferReaderTypeFromFilename(candidate);
            if (StringUtils.hasText(fileTypeFromName)) {
                return fileTypeFromName;
            }
        }
        return null;
    }

    private String mapFileTypeHintToReader(String fileTypeHint) {
        if (!StringUtils.hasText(fileTypeHint)) {
            return null;
        }
        String normalized = fileTypeHint.trim().toLowerCase(Locale.ROOT);
        if (normalized.contains("excel")) {
            return "excelreader";
        }
        if (normalized.contains("csv")) {
            return "txtfilereader";
        }
        if (normalized.contains("/")) {
            if (normalized.contains("spreadsheet") || normalized.contains("excel")) {
                return "excelreader";
            }
            if (normalized.contains("csv")) {
                return "txtfilereader";
            }
        }
        String normalizedFilename = stripEncryptionSuffix(normalized);
        int dot = normalizedFilename.lastIndexOf(".");
        if (dot >= 0 && dot < normalizedFilename.length() - 1) {
            String extension = normalizedFilename.substring(dot + 1);
            if (EXCEL_FILE_TYPES.contains(extension)) {
                return "excelreader";
            }
            if (CSV_FILE_TYPES.contains(extension)) {
                return "txtfilereader";
            }
        }
        return null;
    }

    private String inferReaderTypeFromFilename(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return mapFileTypeHintToReader(value);
    }

    private String stripEncryptionSuffix(String value) {
        if (!StringUtils.hasText(value)) {
            return value;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.endsWith(".enc") ? lower.substring(0, lower.length() - 4) : value;
    }

    private void stripFileMetadataKeys(Map<String, Object> config) {
        if (config == null) return;
        for (String key : FILE_METADATA_KEYS) {
            config.remove(key);
        }
        // Also remove non-Addax keys
        config.remove("readerType");
        config.remove("sourceSystem");
    }

    /**
     * Extract _fileColumns from readerConfig before metadata keys are stripped.
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractFileColumns(Map<String, Object> readerConfig) {
        if (readerConfig == null) return List.of();
        Object obj = readerConfig.get("_fileColumns");
        if (!(obj instanceof List<?> list) || list.isEmpty()) return List.of();
        List<Map<String, Object>> result = new java.util.ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> col = new LinkedHashMap<>();
                map.forEach((k, v) -> { if (k != null) col.put(k.toString(), v); });
                result.add(col);
            }
        }
        return result;
    }

    /**
     * For file source tasks, inject CREATE TABLE IF NOT EXISTS DDL into writer preSql.
     * This is necessary because dts-ingestion service cannot reach the target database,
     * but the Addax Docker container can. The DDL runs as part of the Addax job execution.
     */
    @SuppressWarnings("unchecked")
    private void injectFileSourceCreateTablePreSql(
        Map<String, Object> writerConfig,
        List<Map<String, Object>> fileColumns,
        boolean autoId,
        String writerType,
        String sourceTableName
    ) {
        if (writerConfig == null || fileColumns == null || fileColumns.isEmpty()) return;
        List<String> tables = extractTables(writerConfig);
        if (tables.isEmpty()) return;
        String rawTable = tables.get(0).toLowerCase(Locale.ROOT);
        String schema = normalizeText(writerConfig.get("schema"));

        // Parse schema.table if the table name contains a dot
        String tableName = rawTable;
        int dotIdx = rawTable.indexOf('.');
        if (dotIdx > 0 && dotIdx < rawTable.length() - 1) {
            String parsedSchema = rawTable.substring(0, dotIdx);
            tableName = rawTable.substring(dotIdx + 1);
            if (!StringUtils.hasText(schema)) {
                schema = parsedSchema;
            }
        }

        // Build qualified table reference
        String qualifiedTable = StringUtils.hasText(schema) && !"public".equalsIgnoreCase(schema)
            ? quoteIdentifier(schema) + "." + quoteIdentifier(tableName)
            : quoteIdentifier(tableName);

        // Resolve column prefix/suffix rules
        String colPrefix = normalizeText(writerConfig.get("_columnPrefix"));
        String colSuffix = normalizeText(writerConfig.get("_columnSuffix"));
        String safeColPrefix = StringUtils.hasText(colPrefix) ? colPrefix : "";
        String safeColSuffix = StringUtils.hasText(colSuffix) ? colSuffix : "";

        // Build CREATE TABLE IF NOT EXISTS DDL
        StringBuilder ddl = new StringBuilder("CREATE TABLE IF NOT EXISTS ");
        ddl.append(qualifiedTable).append(" (");
        boolean first = true;
        if (autoId && isPostgresWriter(writerType)) {
            ddl.append("\"id\" bigserial primary key");
            first = false;
        }
        // Source columns (with prefix/suffix applied)
        List<String> writerColNames = new java.util.ArrayList<>();
        List<String> writerColTypes = new java.util.ArrayList<>();
        Set<String> sourceColumnNames = FileSourceColumnNames.reservedTechnicalNames();
        Set<String> ddlColumnNames = new java.util.LinkedHashSet<>();
        if (autoId && isPostgresWriter(writerType)) {
            sourceColumnNames.add("id");
            ddlColumnNames.add("id");
        }
        for (Map<String, Object> col : fileColumns) {
            String colName = FileSourceColumnNames.resolveName(col);
            String colType = normalizeText(col.get("type"));
            if (!StringUtils.hasText(colName)) continue;
            String targetColName = FileSourceColumnNames.uniqueColumnName(
                safeColPrefix + colName + safeColSuffix,
                sourceColumnNames
            );
            ddlColumnNames.add(targetColName);
            if (!first) ddl.append(", ");
            first = false;
            ddl.append(quoteIdentifier(targetColName))
               .append(" ").append(mapFileTypeToPostgres(colType, col));
            writerColNames.add(quoteIdentifier(targetColName));
            writerColTypes.add(mapFileTypeToPostgres(colType, col));
        }
        // Extra columns (with DEFAULT values, not included in writer column list)
        Object extraObj = writerConfig.get("_extraColumns");
        if (extraObj instanceof List<?> extraList && !extraList.isEmpty()) {
            for (Object item : extraList) {
                if (!(item instanceof Map<?, ?> extraMap)) continue;
                String extraName = normalizeText(extraMap.get("name"));
                String extraType = normalizeText(extraMap.get("type"));
                String extraDefault = normalizeText(extraMap.get("defaultValue"));
                if (!StringUtils.hasText(extraName)) continue;
                String extraColumnName = extraName.toLowerCase(Locale.ROOT);
                if (!ddlColumnNames.add(extraColumnName)) continue;
                if (!first) ddl.append(", ");
                first = false;
                ddl.append(quoteIdentifier(extraColumnName))
                   .append(" ").append(mapExtraColumnType(extraType, (Map<?, ?>) item));
                String renderedDefault = renderExtraDefaultValue(extraDefault, tableName, sourceTableName);
                if (StringUtils.hasText(renderedDefault)) {
                    ddl.append(" DEFAULT ").append(renderedDefault);
                }
            }
        }
        ddl.append(")");

        // Keep the existing target intact until the new batch has been written successfully.
        List<String> preSql = new java.util.ArrayList<>();
        preSql.add(ddl.toString());

        if (autoId && isPostgresWriter(writerType)) {
            preSql.add("ALTER TABLE " + qualifiedTable + " ADD COLUMN IF NOT EXISTS \"id\" bigserial");
        }
        for (int i = 0; i < writerColNames.size(); i++) {
            String targetColName = writerColNames.get(i);
            preSql.add(
                "ALTER TABLE " + qualifiedTable + " ADD COLUMN IF NOT EXISTS " + targetColName
                    + " " + writerColTypes.get(i)
            );
        }
        if (extraObj instanceof List<?> extraList) {
            for (Object item : extraList) {
                if (!(item instanceof Map<?, ?> extraMap)) continue;
                String extraName = normalizeText(extraMap.get("name"));
                String extraType = normalizeText(extraMap.get("type"));
                if (!StringUtils.hasText(extraName)) continue;
                preSql.add(
                    "ALTER TABLE " + qualifiedTable + " ADD COLUMN IF NOT EXISTS "
                        + quoteIdentifier(extraName.toLowerCase(Locale.ROOT)) + " "
                        + mapExtraColumnType(extraType, extraMap)
                );
            }
        }

        // Preserve non-destructive existing preSql entries.
        Object existing = writerConfig.get("preSql");
        if (existing instanceof List<?> list) {
            for (Object item : list) {
                String s = normalizeText(item);
                String upper = s == null ? "" : s.toUpperCase(Locale.ROOT);
                if (StringUtils.hasText(s) && !upper.contains("TRUNCATE") && !upper.contains("DROP TABLE")) {
                    preSql.add(s);
                }
            }
        }
        writerConfig.put("preSql", preSql);

        // Set explicit writer columns (source columns with prefix/suffix, excluding extras)
        Object colObj = writerConfig.get("column");
        if ((colObj == null || isWildcardColumn(colObj)) && !writerColNames.isEmpty()) {
            writerConfig.put("column", writerColNames);
            LOG.info("Resolved writer columns to: {}", writerColNames);
        }

        LOG.info("Injected CREATE TABLE preSql for file source table: {}", tableName);
    }

    /**
     * If _extraColumns is configured, provision them and their insert defaults before loading.
     * Only row numbering runs after loading, scoped to rows from the current execution.
     */
    @SuppressWarnings("unchecked")
    private void injectExtraColumnsPostSql(Map<String, Object> writerConfig, String writerType, String sourceTableName) {
        if (writerConfig == null) return;
        Object extraObj = writerConfig.get("_extraColumns");
        if (!(extraObj instanceof List<?> extraList) || extraList.isEmpty()) return;
        if (!isPostgresWriter(writerType)) return;

        List<String> tables = extractTables(writerConfig);
        if (tables.isEmpty()) return;

        List<String> preSql = new java.util.ArrayList<>();
        Object existingPreSql = writerConfig.get("preSql");
        if (existingPreSql instanceof List<?> list) {
            for (Object item : list) {
                String s = normalizeText(item);
                if (StringUtils.hasText(s)) preSql.add(s);
            }
        }
        List<String> postSql = new java.util.ArrayList<>();
        // Preserve existing postSql
        Object existing = writerConfig.get("postSql");
        if (existing instanceof List<?> list) {
            for (Object item : list) {
                String s = normalizeText(item);
                if (StringUtils.hasText(s)) postSql.add(s);
            }
        }

        for (String rawTable : tables) {
            String tableName = rawTable.toLowerCase(Locale.ROOT);
            String schema = normalizeText(writerConfig.get("schema"));
            int dotIdx = tableName.indexOf('.');
            if (dotIdx > 0 && dotIdx < tableName.length() - 1) {
                if (!StringUtils.hasText(schema)) schema = tableName.substring(0, dotIdx);
                tableName = tableName.substring(dotIdx + 1);
            }
            String qualifiedTable = StringUtils.hasText(schema) && !"public".equalsIgnoreCase(schema)
                ? quoteIdentifier(schema) + "." + quoteIdentifier(tableName)
                : quoteIdentifier(tableName);

            Integer rowNumberOffset = null;
            String executionPredicate = null;
            for (Object item : extraList) {
                if (!(item instanceof Map<?, ?> colMap)) continue;
                String colName = normalizeText(colMap.get("name"));
                String colType = normalizeText(colMap.get("type"));
                String defaultVal = normalizeText(colMap.get("defaultValue"));
                if (!StringUtils.hasText(colName)) continue;
                String sqlType = mapExtraColumnType(colType, colMap);
                String quotedCol = quoteIdentifier(colName.toLowerCase(Locale.ROOT));
                if (DtsOdsTechnicalColumns.ROW_NUMBER.equalsIgnoreCase(colName)) {
                    rowNumberOffset = toInt(colMap.get("rowNumberOffset"), 0);
                }

                preSql.add("ALTER TABLE " + qualifiedTable
                    + " ADD COLUMN IF NOT EXISTS " + quotedCol + " " + sqlType);

                String renderedDefault = renderExtraDefaultValue(defaultVal, rawTable, sourceTableName);
                if (StringUtils.hasText(renderedDefault)) {
                    preSql.add(
                        "ALTER TABLE " + qualifiedTable + " ALTER COLUMN " + quotedCol
                            + " SET DEFAULT " + renderedDefault
                    );
                    if (DtsOdsTechnicalColumns.EXECUTION_ID.equalsIgnoreCase(colName)) {
                        executionPredicate = quotedCol + " = " + renderedDefault;
                    }
                }
            }
            if (rowNumberOffset != null) {
                postSql.add(buildRowNumberUpdateSql(qualifiedTable, rowNumberOffset, executionPredicate));
            }
        }

        if (!preSql.isEmpty()) {
            writerConfig.put("preSql", preSql);
            LOG.info("Injected extra column defaults as preSql: {}", preSql);
        }
        if (!postSql.isEmpty()) {
            writerConfig.put("postSql", postSql);
            LOG.info("Injected extra columns postSql: {}", postSql);
        }
    }

    private String buildRowNumberUpdateSql(String qualifiedTable, int rowNumberOffset, String executionPredicate) {
        String expression = "row_number() OVER (ORDER BY ctid)";
        if (rowNumberOffset > 0) {
            expression = expression + " + " + rowNumberOffset;
        }
        String column = quoteIdentifier(DtsOdsTechnicalColumns.ROW_NUMBER);
        String predicate = quoteIdentifier(DtsOdsTechnicalColumns.ROW_NUMBER) + " IS NULL";
        if (StringUtils.hasText(executionPredicate)) {
            predicate = "(" + predicate + ") AND (" + executionPredicate + ")";
        }
        return "WITH numbered AS (SELECT ctid, " + expression + " AS dts_row_number FROM " + qualifiedTable
            + " WHERE " + predicate + ") "
            + "UPDATE " + qualifiedTable + " t SET " + column + " = numbered.dts_row_number "
            + "FROM numbered WHERE t.ctid = numbered.ctid";
    }

    @SuppressWarnings("unchecked")
    private void ensureDefaultExtraColumns(
        Map<String, Object> rawReaderConfig,
        Map<String, Object> readerConfig,
        Map<String, Object> writerConfig,
        String readerType,
        String writerType,
        Map<String, Object> runtimeContext
    ) {
        if (writerConfig == null) {
            return;
        }
        java.util.List<Map<String, Object>> extras = new java.util.ArrayList<>();
        Map<String, Map<String, Object>> indexByName = new java.util.LinkedHashMap<>();
        Object existing = writerConfig.get("_extraColumns");
        if (existing instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> extra = new LinkedHashMap<>();
                    map.forEach((k, v) -> {
                        if (k != null) {
                            extra.put(k.toString(), v);
                        }
                    });
                    if (!extra.isEmpty()) {
                        extras.add(extra);
                        String name = normalizeText(extra.get("name"));
                        if (StringUtils.hasText(name)) {
                            indexByName.put(name.toLowerCase(Locale.ROOT), extra);
                        }
                    }
                }
            }
        }

        boolean changed = false;
        boolean fileSource = isFileReaderType(readerType);
        String sourceSystem = resolveSourceSystemForExtra(
            fileSource && rawReaderConfig != null ? rawReaderConfig : readerConfig,
            fileSource
        );
        String sourceTableDefault = fileSource
            ? quoteSqlString(resolveSourceTableForExtra(rawReaderConfig, readerConfig, writerConfig))
            : SOURCE_TABLE_VALUE_PLACEHOLDER;
        String importTimeExpr = resolveImportTimeDefault(writerType);
        changed |= upsertExtraColumn(
            extras,
            indexByName,
            DtsOdsTechnicalColumns.SOURCE_SYSTEM,
            "DTS来源系统",
            "string",
            quoteSqlString(sourceSystem)
        );
        changed |= upsertExtraColumn(
            extras,
            indexByName,
            DtsOdsTechnicalColumns.SOURCE_TABLE,
            "DTS来源表",
            "string",
            sourceTableDefault
        );
        changed |= upsertExtraColumn(
            extras,
            indexByName,
            DtsOdsTechnicalColumns.IMPORT_TIME,
            "DTS导入时间",
            "timestamp",
            importTimeExpr
        );
        changed |= upsertExtraColumn(
            extras,
            indexByName,
            DtsOdsTechnicalColumns.BATCH_ID,
            "DTS批次ID",
            "string",
            quoteSqlString(normalizeRuntimeValue(runtimeContext, RUNTIME_BATCH_ID, "unknown"))
        );
        changed |= upsertExtraColumn(
            extras,
            indexByName,
            DtsOdsTechnicalColumns.EXECUTION_ID,
            "DTS执行ID",
            "string",
            quoteSqlString(normalizeRuntimeValue(runtimeContext, RUNTIME_EXECUTION_ID, "unknown"))
        );
        changed |= upsertExtraColumn(
            extras,
            indexByName,
            DtsOdsTechnicalColumns.TASK_ID,
            "DTS任务ID",
            "string",
            quoteSqlString(normalizeRuntimeValue(runtimeContext, RUNTIME_TASK_ID, "unknown"))
        );
        if (fileSource) {
            Map<String, Object> fileMetadataConfig = rawReaderConfig != null ? rawReaderConfig : readerConfig;
            changed |= upsertExtraColumn(
                extras,
                indexByName,
                DtsOdsTechnicalColumns.SOURCE_FILE,
                "DTS来源文件",
                "string",
                quoteSqlString(resolveFileSourceSystem(fileMetadataConfig))
            );
            changed |= upsertExtraColumn(
                extras,
                indexByName,
                DtsOdsTechnicalColumns.SOURCE_SHEET,
                "DTS来源Sheet",
                "string",
                quoteOptionalSqlString(resolveFileSourceSheet(fileMetadataConfig))
            );
            changed |= upsertExtraColumn(
                extras,
                indexByName,
                DtsOdsTechnicalColumns.FILE_HASH,
                "DTS文件Hash",
                "string",
                quoteOptionalSqlString(resolveFileHash(fileMetadataConfig))
            );
            changed |= upsertExtraColumn(
                extras,
                indexByName,
                DtsOdsTechnicalColumns.ROW_NUMBER,
                "DTS文件行号",
                "integer",
                null
            );
            changed |= putExtraColumnValue(
                indexByName,
                DtsOdsTechnicalColumns.ROW_NUMBER,
                "rowNumberOffset",
                resolveFileRowNumberOffset(fileMetadataConfig, readerType)
            );
        }

        if (changed) {
            writerConfig.put("_extraColumns", extras);
        }
    }

    private boolean upsertExtraColumn(
        java.util.List<Map<String, Object>> extras,
        Map<String, Map<String, Object>> indexByName,
        String name,
        String label,
        String type,
        String defaultValue
    ) {
        if (!StringUtils.hasText(name)) {
            return false;
        }
        boolean changed = false;
        String key = name.toLowerCase(Locale.ROOT);
        Map<String, Object> column = indexByName.get(key);
        if (column == null) {
            column = new LinkedHashMap<>();
            column.put("name", name);
            extras.add(column);
            indexByName.put(key, column);
            changed = true;
        }
        if (!label.equals(normalizeText(column.get("label")))) {
            column.put("label", label);
            changed = true;
        }
        if (!type.equalsIgnoreCase(normalizeText(column.get("type")))) {
            column.put("type", type);
            changed = true;
        }
        if (StringUtils.hasText(defaultValue) && !defaultValue.equals(normalizeText(column.get("defaultValue")))) {
            column.put("defaultValue", defaultValue);
            changed = true;
        }
        return changed;
    }

    private boolean putExtraColumnValue(
        Map<String, Map<String, Object>> indexByName,
        String name,
        String key,
        Object value
    ) {
        if (indexByName == null || !StringUtils.hasText(name) || !StringUtils.hasText(key)) {
            return false;
        }
        Map<String, Object> column = indexByName.get(name.toLowerCase(Locale.ROOT));
        if (column == null) {
            return false;
        }
        Object existing = column.get(key);
        if (java.util.Objects.equals(existing, value)) {
            return false;
        }
        column.put(key, value);
        return true;
    }

    private String normalizeRuntimeValue(Map<String, Object> runtimeContext, String key, String fallback) {
        if (runtimeContext == null || runtimeContext.isEmpty()) {
            return fallback;
        }
        String value = normalizeText(runtimeContext.get(key));
        return StringUtils.hasText(value) ? value : fallback;
    }

    private String resolveSourceTableForExtra(
        Map<String, Object> rawReaderConfig,
        Map<String, Object> readerConfig,
        Map<String, Object> writerConfig
    ) {
        String sourceTable = resolveSourceTableFromConfig(rawReaderConfig);
        if (!StringUtils.hasText(sourceTable) && rawReaderConfig != readerConfig) {
            sourceTable = resolveSourceTableFromConfig(readerConfig);
        }
        if (!StringUtils.hasText(sourceTable)) {
            sourceTable = extractTables(writerConfig).stream().findFirst().orElse(null);
        }
        return StringUtils.hasText(sourceTable) ? sourceTable : "unknown";
    }

    private String resolveSourceTableFromConfig(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return null;
        }
        String sourceTable = extractTables(config).stream().findFirst().orElse(null);
        if (StringUtils.hasText(sourceTable)) {
            return sourceTable;
        }
        String fileName = resolveFileSourceSystem(config);
        return !"uploaded_file".equals(fileName) ? fileName : null;
    }

    private String renderExtraDefaultValue(String defaultValue, String rawTable, String sourceTableName) {
        if (!StringUtils.hasText(defaultValue)) {
            return null;
        }
        String trimmed = defaultValue.trim();
        if (SOURCE_TABLE_VALUE_PLACEHOLDER.equals(trimmed)) {
            String value = StringUtils.hasText(sourceTableName) ? sourceTableName : rawTable;
            return quoteSqlString(stripSchema(value));
        }
        if (TABLE_PLACEHOLDER.equals(trimmed)) {
            return quoteSqlString(stripSchema(rawTable));
        }
        return defaultValue;
    }

    private String resolveSourceSystemForExtra(Map<String, Object> readerConfig, boolean fileSource) {
        if (fileSource) {
            return resolveFileSourceSystem(readerConfig);
        }
        if (readerConfig == null || readerConfig.isEmpty()) {
            return "unknown";
        }
        String source = normalizeText(readerConfig.get("sourceSystem"));
        if (!StringUtils.hasText(source)) {
            source = normalizeText(readerConfig.get("sourceApp"));
        }
        if (!StringUtils.hasText(source)) {
            source = normalizeText(readerConfig.get("appCode"));
        }
        if (!StringUtils.hasText(source)) {
            source = normalizeText(readerConfig.get("system"));
        }
        if (!StringUtils.hasText(source)) {
            source = normalizeText(readerConfig.get("name"));
        }
        return StringUtils.hasText(source) ? source : "unknown";
    }

    private String resolveFileSourceSystem(Map<String, Object> readerConfig) {
        if (readerConfig == null || readerConfig.isEmpty()) {
            return "uploaded_file";
        }
        String source = extractFileNameFromAny(readerConfig.get("_originalName"));
        if (!StringUtils.hasText(source)) {
            source = extractFileNameFromAny(readerConfig.get("_filePath"));
        }
        if (!StringUtils.hasText(source)) {
            source = extractFileNameFromAny(readerConfig.get("_containerPath"));
        }
        if (!StringUtils.hasText(source)) {
            source = extractFileNameFromAny(readerConfig.get("path"));
        }
        if (!StringUtils.hasText(source)) {
            source = extractFileNameFromAny(readerConfig.get("sourceSystem"));
        }
        if (!StringUtils.hasText(source)) {
            source = normalizeText(readerConfig.get("sourceApp"));
        }
        return StringUtils.hasText(source) ? source : "uploaded_file";
    }

    /**
     * S10DC-167: hand the worksheet chosen in the access wizard to the DTS excelreader overlay
     * ({@code sheetName}/{@code sheetIndex}); without a saved choice Addax keeps reading the first
     * worksheet, which is what legacy tasks were previewed against.
     */
    private void applyExcelSheetSelection(
        String readerType,
        Map<String, Object> sourceConfig,
        Map<String, Object> resolvedReader
    ) {
        if (!"excelreader".equalsIgnoreCase(readerType) && !"excel".equalsIgnoreCase(readerType)) {
            return;
        }
        String sheetName = resolveFileSourceSheet(sourceConfig);
        if (StringUtils.hasText(sheetName)) {
            resolvedReader.put("sheetName", sheetName.trim());
        }
        Integer sheetIndex = resolveFileSourceSheetIndex(sourceConfig);
        if (sheetIndex != null) {
            resolvedReader.put("sheetIndex", sheetIndex);
        }
    }

    private Integer resolveFileSourceSheetIndex(Map<String, Object> readerConfig) {
        if (readerConfig == null || readerConfig.isEmpty()) {
            return null;
        }
        for (String key : List.of("_sheetIndex", "sheetIndex")) {
            Object value = readerConfig.get(key);
            if (value instanceof Number number) {
                return number.intValue() >= 0 ? number.intValue() : null;
            }
            String text = firstStringValue(value);
            if (StringUtils.hasText(text)) {
                try {
                    int parsed = Integer.parseInt(text.trim());
                    return parsed >= 0 ? parsed : null;
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private String resolveFileSourceSheet(Map<String, Object> readerConfig) {
        if (readerConfig == null || readerConfig.isEmpty()) {
            return null;
        }
        for (String key : List.of("_sheetName", "sheetName", "_sourceSheet", "sourceSheet", "sheet")) {
            String sheet = firstStringValue(readerConfig.get(key));
            if (StringUtils.hasText(sheet)) {
                return sheet;
            }
        }
        return null;
    }

    private String resolveFileHash(Map<String, Object> readerConfig) {
        if (readerConfig == null || readerConfig.isEmpty()) {
            return null;
        }
        for (String key : List.of("_fileHash", "fileHash", "hash", "sha256")) {
            String hash = firstStringValue(readerConfig.get(key));
            if (StringUtils.hasText(hash)) {
                return hash;
            }
        }
        String filePath = firstStringValue(readerConfig.get("_filePath"));
        if (!StringUtils.hasText(filePath)) {
            filePath = firstStringValue(readerConfig.get("path"));
        }
        if (!StringUtils.hasText(filePath)) {
            return null;
        }
        return sha256IfReadable(filePath);
    }

    private int resolveFileRowNumberOffset(Map<String, Object> readerConfig, String readerType) {
        if (readerConfig == null) {
            return 1;
        }
        String lower = StringUtils.hasText(readerType) ? readerType.toLowerCase(Locale.ROOT) : "";
        Object configuredOffset = readerConfig.get("_rowNumberOffset");
        if (configuredOffset instanceof Number number) {
            return Math.max(number.intValue(), 0);
        }
        if (configuredOffset != null) {
            try {
                return Math.max(Integer.parseInt(configuredOffset.toString().trim()), 0);
            } catch (NumberFormatException ignored) {
                // Fall through to reader defaults.
            }
        }
        Object header = lower.contains("txtfile") || "csv".equals(lower)
            ? readerConfig.get("skipHeader")
            : readerConfig.get("header");
        if (header instanceof Boolean flag) {
            return flag ? 1 : 0;
        }
        if (header != null) {
            String text = header.toString().trim();
            if ("false".equalsIgnoreCase(text)) {
                return 0;
            }
            if ("true".equalsIgnoreCase(text)) {
                return 1;
            }
        }
        return 1;
    }

    private String sha256IfReadable(String filePath) {
        // Sprint-37 L2: .enc 为密文，其 hash 与明文 sha256 语义不符，会误导 lineage——跳过，
        // 让调用方(resolveFileHash)退回 null 而非记录错误的密文哈希。明文 hash 应取 sourceConfig 的 _fileHash。
        if (filePath != null && filePath.endsWith(".enc")) {
            return null;
        }
        try {
            Path path = Paths.get(filePath);
            if (!Files.isRegularFile(path) || !Files.isReadable(path)) {
                return null;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            try (InputStream input = Files.newInputStream(path)) {
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if (read > 0) {
                        digest.update(buffer, 0, read);
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception ex) {
            LOG.debug("Could not calculate file hash for {}: {}", filePath, ex.getMessage());
            return null;
        }
    }

    private String extractFileName(String value) {
        String normalized = normalizeText(value);
        if (!StringUtils.hasText(normalized)) {
            return null;
        }
        int slash = Math.max(normalized.lastIndexOf('/'), normalized.lastIndexOf('\\'));
        String filename = slash >= 0 && slash < normalized.length() - 1
            ? normalized.substring(slash + 1)
            : normalized;
        return normalizeText(filename);
    }

    private String extractFileNameFromAny(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String str) {
            return extractFileName(str);
        }
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                String candidate = extractFileNameFromAny(item);
                if (StringUtils.hasText(candidate)) {
                    return candidate;
                }
            }
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            for (String key : List.of("_originalName", "originalName", "filename", "fileName", "name", "path", "value", "_filePath", "_containerPath")) {
                if (!map.containsKey(key)) {
                    continue;
                }
                String candidate = extractFileNameFromAny(map.get(key));
                if (StringUtils.hasText(candidate)) {
                    return candidate;
                }
            }
            for (Object entryValue : map.values()) {
                String candidate = extractFileNameFromAny(entryValue);
                if (StringUtils.hasText(candidate)) {
                    return candidate;
                }
            }
            return null;
        }
        return extractFileName(value.toString());
    }

    private String resolveImportTimeDefault(String writerType) {
        String type = normalizeText(writerType);
        String normalized = StringUtils.hasText(type) ? type.toLowerCase(Locale.ROOT) : "";
        if (normalized.contains("postgres")) {
            // PostgreSQL column DEFAULT does not reliably accept "AT TIME ZONE" form here.
            // Use timezone(text, now()) to get timestamp without time zone in Asia/Shanghai.
            return "timezone('Asia/Shanghai', now())";
        }
        return "CURRENT_TIMESTAMP";
    }

    private String quoteSqlString(String value) {
        String resolved = StringUtils.hasText(value) ? value : "unknown";
        return "'" + resolved.replace("'", "''") + "'";
    }

    private String quoteOptionalSqlString(String value) {
        return StringUtils.hasText(value) ? quoteSqlString(value) : null;
    }

    private String mapExtraColumnType(String type, Map<?, ?> colMap) {
        String name = normalizeText(colMap == null ? null : colMap.get("name"));
        String technicalType = DtsOdsTechnicalColumns.technicalSqlType(name);
        if (technicalType != null) return technicalType;
        if (!StringUtils.hasText(type)) return "TEXT";
        return switch (type.toLowerCase(Locale.ROOT)) {
            case "integer", "int" -> "INTEGER";
            case "long", "bigint" -> "BIGINT";
            case "double" -> "DOUBLE PRECISION";
            case "numeric", "decimal" -> "NUMERIC";
            case "boolean" -> "BOOLEAN";
            case "date" -> "DATE";
            case "timestamp" -> "TIMESTAMP";
            case "text" -> "TEXT";
            case "jsonb" -> "JSONB";
            default -> "VARCHAR(500)";
        };
    }

    private boolean resolveFileAutoId(Map<String, Object> readerConfig) {
        if (readerConfig == null) return false;
        Object value = readerConfig.get("_autoId");
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value != null) {
            String text = value.toString().trim();
            if ("true".equalsIgnoreCase(text)) return true;
            if ("false".equalsIgnoreCase(text)) return false;
        }
        return false;
    }

    private boolean isPostgresWriter(String writerType) {
        if (!StringUtils.hasText(writerType)) {
            return false;
        }
        String lower = writerType.toLowerCase(Locale.ROOT);
        return lower.contains("postgres");
    }

    private String quoteIdentifier(String name) {
        if (!StringUtils.hasText(name)) return name;
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    private String mapFileTypeToPostgres(String fileType, Map<String, Object> col) {
        int length = toInt(col.get("length"), 500);
        if (length <= 0) {
            length = 500;
        }
        return "varchar(" + length + ")";
    }

    private int toInt(Object value, int defaultValue) {
        if (value == null) return defaultValue;
        if (value instanceof Number num) return num.intValue();
        try { return Integer.parseInt(value.toString().trim()); } catch (NumberFormatException e) { return defaultValue; }
    }

    private String normalizeReaderType(String readerType) {
        if (!StringUtils.hasText(readerType)) {
            return readerType;
        }
        String normalized = readerType.trim();
        String lower = normalized.toLowerCase(Locale.ROOT);
        if ("txt".equals(lower)) {
            return "txtfilereader";
        }
        if ("dm".equals(lower) || "dameng".equals(lower) || "dm8".equals(lower) || "dameng8".equals(lower)) {
            return "rdbmsreader";
        }
        if ("dmreader".equalsIgnoreCase(normalized)) {
            return "rdbmsreader";
        }
        return normalized;
    }

    private String normalizeWriterType(String writerType) {
        if (!StringUtils.hasText(writerType)) {
            return writerType;
        }
        String normalized = writerType.trim();
        String lower = normalized.toLowerCase(Locale.ROOT);
        if ("dm".equals(lower) || "dameng".equals(lower) || "dm8".equals(lower) || "dameng8".equals(lower)) {
            return "rdbmswriter";
        }
        if ("dmwriter".equalsIgnoreCase(normalized)) {
            return "rdbmswriter";
        }
        return normalized;
    }

    private Map<String, Object> mergeReaderConfig(Map<String, Object> baseConfig, JsonNode overrideNode) {
        Map<String, Object> merged = baseConfig == null ? new LinkedHashMap<>() : new LinkedHashMap<>(baseConfig);
        if (overrideNode == null || overrideNode.isNull()) {
            return merged;
        }
        Map<String, Object> overrides = sanitizeReaderOverrides(jsonNodeToMap(overrideNode));
        if (overrides.isEmpty()) {
            return merged;
        }
        List<String> tables = extractTables(overrides);
        overrides.remove("table");
        overrides.remove("tables");
        overrides.remove("connection");
        merged.putAll(overrides);
        if (!tables.isEmpty()) {
            applyTables(merged, tables);
        }
        return merged;
    }

    private Map<String, Object> sanitizeReaderOverrides(Map<String, Object> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : overrides.entrySet()) {
            String key = entry.getKey();
            if (!StringUtils.hasText(key)) {
                continue;
            }
            if (isConnectionOverrideKey(key)) {
                continue;
            }
            if ("connection".equalsIgnoreCase(key)) {
                continue;
            }
            sanitized.put(key, entry.getValue());
        }
        List<String> tables = extractTables(overrides);
        if (!tables.isEmpty()) {
            sanitized.put("table", tables);
        }
        return sanitized;
    }

    private boolean isConnectionOverrideKey(String key) {
        if (!StringUtils.hasText(key)) {
            return false;
        }
        for (String candidate : CONNECTION_OVERRIDE_KEYS) {
            if (candidate.equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    private void applyTables(Map<String, Object> config, List<String> tables) {
        if (config == null || tables == null || tables.isEmpty()) {
            return;
        }
        Object connection = config.get("connection");
        if (connection instanceof Map<?, ?> map) {
            setTableField(map, tables);
            return;
        }
        if (connection instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap) {
                    setTableField(entryMap, tables);
                }
            }
            return;
        }
        config.put("table", tables);
    }

    public boolean isDriverMissing(com.yuzhi.dts.ingestion.domain.IngestionTask task) {
        if (task == null) {
            return false;
        }
        if (task.getAddaxConfig() != null && !task.getAddaxConfig().isNull()) {
            return false;
        }
        Map<String, Object> readerConfig = jsonNodeToMap(task.getSourceConfig());
        Map<String, Object> writerConfig = task.getDestinationConfig() != null
            ? jsonNodeToMap(task.getDestinationConfig())
            : Map.of();
        return requiresDriver(task.getSourceType(), readerConfig) || requiresDriver(task.getDestinationType(), writerConfig);
    }

    public boolean isJdbcUrlMalformed(com.yuzhi.dts.ingestion.domain.IngestionTask task) {
        if (task == null) {
            return false;
        }
        if (task.getAddaxConfig() != null && !task.getAddaxConfig().isNull()) {
            Map<String, Object> config = jsonNodeToMap(task.getAddaxConfig());
            return hasMalformedJdbcUrlInJob(config);
        }
        Map<String, Object> readerConfig = jsonNodeToMap(task.getSourceConfig());
        Map<String, Object> writerConfig = task.getDestinationConfig() != null
            ? jsonNodeToMap(task.getDestinationConfig())
            : Map.of();
        return hasMalformedJdbcUrl(readerConfig) || hasMalformedJdbcUrl(writerConfig);
    }

    public boolean needsJobRebuild(com.yuzhi.dts.ingestion.domain.IngestionTask task) {
        return isDriverMissing(task) || isJdbcUrlMalformed(task);
    }

    public boolean isJobConfigMalformed(String jobPath) {
        if (!StringUtils.hasText(jobPath)) {
            return false;
        }
        return isJobConfigMalformed(Paths.get(jobPath));
    }

    public boolean isJobConfigMalformed(Path jobPath) {
        if (jobPath == null || !Files.exists(jobPath)) {
            return false;
        }
        try {
            Map<String, Object> jobConfig = readManagedJob(jobPath);
            return hasMalformedJdbcUrlInJob(jobConfig) || hasTablePlaceholderInJob(jobConfig);
        } catch (Exception ex) {
            LOG.debug("Failed to parse Addax job {}: {}", jobPath, ex.getMessage());
            return true;
        }
    }

    private boolean hasMalformedJdbcUrlInJob(Map<String, Object> jobConfig) {
        if (jobConfig == null || jobConfig.isEmpty()) {
            return false;
        }
        Object jobObj = jobConfig.get("job");
        if (!(jobObj instanceof Map<?, ?> jobMap)) {
            return false;
        }
        Object contentObj = jobMap.get("content");
        if (!(contentObj instanceof List<?> contentList)) {
            return false;
        }
        for (Object item : contentList) {
            if (item instanceof Map<?, ?> contentMap) {
                Object readerObj = contentMap.get("reader");
                if (readerObj instanceof Map<?, ?> readerMap && hasMalformedJdbcUrlFromNode(readerMap, false)) {
                    return true;
                }
                Object writerObj = contentMap.get("writer");
                if (writerObj instanceof Map<?, ?> writerMap && hasMalformedJdbcUrlFromNode(writerMap, true)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasTablePlaceholderInJob(Map<String, Object> jobConfig) {
        if (jobConfig == null || jobConfig.isEmpty()) {
            return false;
        }
        Object jobObj = jobConfig.get("job");
        if (!(jobObj instanceof Map<?, ?> jobMap)) {
            return false;
        }
        Object contentObj = jobMap.get("content");
        if (!(contentObj instanceof List<?> contentList)) {
            return false;
        }
        for (Object item : contentList) {
            if (item instanceof Map<?, ?> contentMap) {
                Object writerObj = contentMap.get("writer");
                if (writerObj instanceof Map<?, ?> writerMap && hasTablePlaceholder(writerMap)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasTablePlaceholder(Map<?, ?> nodeMap) {
        Object paramObj = nodeMap.get("parameter");
        if (!(paramObj instanceof Map<?, ?> paramMap)) {
            return false;
        }
        Object tableObj = paramMap.get("table");
        if (tableObj instanceof String str) {
            return str.contains(TABLE_PLACEHOLDER);
        }
        if (tableObj instanceof Iterable<?> iterable) {
            for (Object entry : iterable) {
                if (entry != null && entry.toString().contains(TABLE_PLACEHOLDER)) {
                    return true;
                }
            }
        }
        Object connection = paramMap.get("connection");
        if (connection instanceof Iterable<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap) {
                    Object table = entryMap.get("table");
                    if (table instanceof String t && t.contains(TABLE_PLACEHOLDER)) {
                        return true;
                    }
                    if (table instanceof Iterable<?> tables) {
                        for (Object t : tables) {
                            if (t != null && t.toString().contains(TABLE_PLACEHOLDER)) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private boolean hasMalformedJdbcUrlFromNode(Map<?, ?> nodeMap, boolean writer) {
        Object paramObj = nodeMap.get("parameter");
        if (!(paramObj instanceof Map<?, ?> paramMap)) {
            return false;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        paramMap.forEach((k, v) -> {
            if (k != null) {
                params.put(k.toString(), v);
            }
        });
        if (writer && hasWriterJdbcUrlList(params)) {
            return true;
        }
        return hasMalformedJdbcUrl(params);
    }

    private boolean hasMalformedJdbcUrl(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return false;
        }
        return isMalformedJdbcUrlValue(config.get("jdbcUrl"))
            || isMalformedJdbcUrlValue(extractConnectionJdbcUrl(config));
    }

    private boolean hasWriterJdbcUrlList(Map<String, Object> config) {
        Object direct = config.get("jdbcUrl");
        if (direct instanceof List<?>) {
            return true;
        }
        Object connection = config.get("connection");
        if (connection instanceof Map<?, ?> map) {
            return map.get("jdbcUrl") instanceof List<?>;
        }
        if (connection instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap && entryMap.get("jdbcUrl") instanceof List<?>) {
                    return true;
                }
            }
        }
        return false;
    }

    private Object extractConnectionJdbcUrl(Map<String, Object> config) {
        Object connection = config.get("connection");
        if (connection instanceof Map<?, ?> map) {
            return map.get("jdbcUrl");
        }
        if (connection instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap) {
                    Object url = entryMap.get("jdbcUrl");
                    if (url != null) {
                        return url;
                    }
                }
            }
        }
        return null;
    }

    private boolean isMalformedJdbcUrlValue(Object value) {
        if (!(value instanceof String str)) {
            return false;
        }
        String trimmed = str.trim();
        return trimmed.startsWith("[") && trimmed.endsWith("]");
    }

    private boolean requiresDriver(String pluginType, Map<String, Object> config) {
        if (!StringUtils.hasText(pluginType) || config == null || config.isEmpty()) {
            return false;
        }
        String type = pluginType.toLowerCase(Locale.ROOT);
        boolean rdbms = type.contains("rdbms") || type.contains("jdbc") || type.contains("sql");
        if (!rdbms) {
            return false;
        }
        if (StringUtils.hasText(normalizeText(config.get("driver"))) || StringUtils.hasText(normalizeText(config.get("driverClass")))) {
            return false;
        }
        return StringUtils.hasText(resolveJdbcUrl(config));
    }

    @EventListener(ApplicationReadyEvent.class)
    public void migrateLegacyPlaintextJobFiles() {
        Path managedRoot = Paths.get(resolveJobDir()).toAbsolutePath().normalize();
        if (!Files.isDirectory(managedRoot, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        int migrated = 0;
        int verified = 0;
        int failures = 0;
        try (java.util.stream.Stream<Path> files = Files.list(managedRoot)) {
            for (Path path : files.filter(this::isManagedJsonCandidate).toList()) {
                try {
                    String stored = Files.readString(path, StandardCharsets.UTF_8);
                    if (isSealedJobToken(stored)) {
                        setSecureJobPermissions(path);
                        verified++;
                        continue;
                    }
                    if (!(stored.contains("\"job\"") && stored.contains("\"content\""))) {
                        continue;
                    }
                    Map<String, Object> config = parseManagedJob(stored);
                    if (!looksLikeAddaxJob(config)) {
                        continue;
                    }
                    writeSealedJob(path, config);
                    migrated++;
                } catch (Exception ex) {
                    failures++;
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException("ADDAX_JOB_SEAL_MIGRATION_SCAN_FAILED", ex);
        }
        if (failures > 0) {
            throw new IllegalStateException("ADDAX_JOB_SEAL_MIGRATION_FAILED: files=" + failures);
        }
        if (migrated > 0 || verified > 0) {
            LOG.info("Addax managed job sealing completed: migrated={}, verified={}", migrated, verified);
        }
    }

    private boolean isManagedJsonCandidate(Path path) {
        try {
            java.nio.file.attribute.BasicFileAttributes attributes = Files.readAttributes(
                path,
                java.nio.file.attribute.BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            Path fileName = path.getFileName();
            return attributes.isRegularFile()
                && !attributes.isSymbolicLink()
                && fileName != null
                && fileName.toString().toLowerCase(Locale.ROOT).endsWith(".json");
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean looksLikeAddaxJob(Map<String, Object> config) {
        if (config == null || !(config.get("job") instanceof Map<?, ?> job)) {
            return false;
        }
        return job.get("content") instanceof List<?>;
    }

    Map<String, Object> readManagedJob(Path path) throws Exception {
        return parseManagedJob(Files.readString(path, StandardCharsets.UTF_8));
    }

    private Map<String, Object> parseManagedJob(String stored) throws Exception {
        if (stored == null) {
            throw new IllegalArgumentException("Addax job content is required");
        }
        byte[] plain = null;
        try {
            plain = isSealedJobToken(stored)
                ? unsealManagedJob(stored.trim())
                : stored.getBytes(StandardCharsets.UTF_8);
            return objectMapper.readValue(
                plain,
                new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}
            );
        } finally {
            if (plain != null) {
                Arrays.fill(plain, (byte) 0);
            }
        }
    }

    private boolean isSealedJobToken(String value) {
        return value != null && value.trim().startsWith(SEALED_JOB_PREFIX);
    }

    private void writeSealedJob(Path requestedPath, Map<String, Object> config) throws Exception {
        byte[] plain = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(config);
        try {
            writeSealedTokenAtomically(requestedPath, sealManagedJob(plain));
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private String sealManagedJob(byte[] plain) throws Exception {
        if (cryptoService == null || !cryptoService.isEncryptionReady()) {
            throw new IllegalStateException("ADDAX_JOB_ENCRYPTION_KEY_REQUIRED");
        }
        String keyVersion = cryptoService.currentKeyVersion();
        byte[] versionBytes = keyVersion == null ? new byte[0] : keyVersion.getBytes(StandardCharsets.UTF_8);
        if (versionBytes.length == 0 || versionBytes.length > 255) {
            throw new IllegalStateException("ADDAX_JOB_ENCRYPTION_KEY_VERSION_INVALID");
        }
        byte[] iv = cryptoService.randomIv();
        byte[] cipherText = cryptoService.encryptStrict(plain, iv);
        ByteArrayOutputStream payload = new ByteArrayOutputStream(1 + versionBytes.length + iv.length + cipherText.length);
        payload.write(versionBytes.length);
        payload.writeBytes(versionBytes);
        payload.writeBytes(iv);
        payload.writeBytes(cipherText);
        return SEALED_JOB_PREFIX + Base64.getEncoder().encodeToString(payload.toByteArray());
    }

    private byte[] unsealManagedJob(String token) throws Exception {
        if (cryptoService == null || !cryptoService.isEncryptionReady()) {
            throw new IllegalStateException("ADDAX_JOB_ENCRYPTION_KEY_REQUIRED");
        }
        byte[] payload;
        try {
            payload = Base64.getDecoder().decode(token.substring(SEALED_JOB_PREFIX.length()));
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("ADDAX_JOB_SEALED_TOKEN_INVALID", ex);
        }
        if (payload.length < 1 + SEALED_JOB_IV_LENGTH + 16) {
            throw new IllegalStateException("ADDAX_JOB_SEALED_TOKEN_TOO_SHORT");
        }
        int versionLength = payload[0] & 0xFF;
        int ivStart = 1 + versionLength;
        if (versionLength == 0 || payload.length < ivStart + SEALED_JOB_IV_LENGTH + 16) {
            throw new IllegalStateException("ADDAX_JOB_SEALED_TOKEN_INVALID");
        }
        String keyVersion = new String(payload, 1, versionLength, StandardCharsets.UTF_8);
        if (!java.util.Objects.equals(keyVersion, cryptoService.currentKeyVersion())) {
            throw new IllegalStateException("ADDAX_JOB_ENCRYPTION_KEY_VERSION_MISMATCH");
        }
        byte[] iv = Arrays.copyOfRange(payload, ivStart, ivStart + SEALED_JOB_IV_LENGTH);
        byte[] cipherText = Arrays.copyOfRange(payload, ivStart + SEALED_JOB_IV_LENGTH, payload.length);
        try {
            return cryptoService.decryptStrict(cipherText, iv);
        } finally {
            Arrays.fill(payload, (byte) 0);
            Arrays.fill(cipherText, (byte) 0);
        }
    }

    private void writeSealedTokenAtomically(Path requestedPath, String token) throws Exception {
        Path managedRoot = Paths.get(resolveJobDir()).toAbsolutePath().normalize();
        Files.createDirectories(managedRoot);
        Path canonicalRoot = managedRoot.toRealPath();
        Path target = requestedPath.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent == null || !canonicalRoot.equals(parent.toRealPath())) {
            throw new IllegalStateException("ADDAX_JOB_PATH_OUTSIDE_MANAGED_ROOT");
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(target)) {
            throw new IllegalStateException("ADDAX_JOB_PATH_NOT_REGULAR_FILE");
        }
        Path temp = Files.createTempFile(
            canonicalRoot,
            ".addax-job-",
            ".tmp",
            java.nio.file.attribute.PosixFilePermissions.asFileAttribute(JOB_FILE_PERMISSIONS)
        );
        try {
            Files.writeString(
                temp,
                token,
                StandardCharsets.UTF_8,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING
            );
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            setSecureJobPermissions(target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private void setSecureJobPermissions(Path path) throws Exception {
        Files.setPosixFilePermissions(path, JOB_FILE_PERMISSIONS);
    }

    /**
     * 保存Job JSON到指定路径（用于更新已有任务）
     */
    public String saveJobJson(String jobJson, Long taskId) {
        String jobDir = resolveJobDir();
        String jobName = "task_" + taskId + "_" + java.util.UUID.randomUUID().toString().substring(0, 8) + ".json";
        Path dir = Paths.get(jobDir);
        try {
            Files.createDirectories(dir);
            Path jobPath = dir.resolve(jobName);
            Map<String, Object> jobConfig = parseManagedJob(jobJson);
            writeSealedJob(jobPath, jobConfig);
            return jobPath.toString();
        } catch (Exception ex) {
            LOG.warn("Failed to save job JSON for task {}: {}", taskId, ex.getMessage());
            throw new IllegalStateException("保存 Addax 作业失败: " + ex.getMessage(), ex);
        }
    }

    public boolean deleteJobIfExists(String jobPath) {
        if (!StringUtils.hasText(jobPath)) {
            return false;
        }
        try {
            Path configuredRoot = Paths.get(resolveJobDir()).toAbsolutePath().normalize();
            Path managedRoot = configuredRoot.toRealPath();
            Path path = Paths.get(jobPath.trim()).toAbsolutePath().normalize();
            if (!configuredRoot.equals(path.getParent())) {
                throw new IllegalStateException("ADDAX_JOB_PATH_OUTSIDE_MANAGED_ROOT");
            }
            java.nio.file.attribute.BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(
                    path,
                    java.nio.file.attribute.BasicFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS
                );
            } catch (java.nio.file.NoSuchFileException ex) {
                return false;
            }
            if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
                throw new IllegalStateException("ADDAX_JOB_PATH_NOT_REGULAR_FILE");
            }
            Path canonicalParent = path.getParent().toRealPath();
            if (!managedRoot.equals(canonicalParent)) {
                throw new IllegalStateException("ADDAX_JOB_PARENT_OUTSIDE_MANAGED_ROOT");
            }
            boolean deleted = Files.deleteIfExists(path);
            if (deleted) {
                LOG.info("Deleted managed Addax job file: {}", path.getFileName());
            }
            return deleted;
        } catch (Exception ex) {
            throw new IllegalStateException("ADDAX_JOB_DELETE_FAILED: " + ex.getMessage(), ex);
        }
    }

    /**
     * Split a multi-content-block job JSON into per-table JSON files.
     * Addax processes only the first content block in a job, so for multi-table tasks
     * we need one JSON file per table and one Airflow operator per file.
     *
     * @param baseJobPath path to the base job JSON (may have multiple content blocks)
     * @return list of per-table jobs; single-element list if only one content block
     */
    @SuppressWarnings("unchecked")
    public List<PerTableJob> splitJobIntoPerTableFiles(String baseJobPath) {
        if (!StringUtils.hasText(baseJobPath)) {
            return List.of();
        }
        Path basePath = Paths.get(baseJobPath.trim());
        if (!Files.exists(basePath)) {
            return List.of();
        }
        try {
            Map<String, Object> jobConfig = readManagedJob(basePath);
            Object jobObj = jobConfig.get("job");
            if (!(jobObj instanceof Map<?, ?> jobMap)) {
                return List.of(new PerTableJob("run", toContainerJobPath(baseJobPath), baseJobPath));
            }
            Object contentObj = jobMap.get("content");
            if (!(contentObj instanceof List<?> contentList)) {
                return List.of(new PerTableJob("run", toContainerJobPath(baseJobPath), baseJobPath));
            }
            if (contentList.size() <= 1) {
                String tableName = !contentList.isEmpty()
                    ? extractTableNameFromContent(contentList.get(0)) : "run";
                return List.of(new PerTableJob(
                    StringUtils.hasText(tableName) ? tableName : "run",
                    toContainerJobPath(baseJobPath),
                    baseJobPath
                ));
            }
            // Multiple content blocks — split into per-table files
            String baseName = basePath.getFileName().toString().replaceAll("\\.json$", "");
            Path dir = basePath.getParent();
            List<PerTableJob> results = new java.util.ArrayList<>();
            for (int i = 0; i < contentList.size(); i++) {
                Object content = contentList.get(i);
                String tableName = extractTableNameFromContent(content);
                if (!StringUtils.hasText(tableName)) {
                    tableName = "table_" + i;
                }
                String slug = tableName.toLowerCase(Locale.ROOT)
                    .replaceAll("[^a-z0-9]+", "_")
                    .replaceAll("^_+", "").replaceAll("_+$", "");
                if (!StringUtils.hasText(slug)) {
                    slug = "table_" + i;
                }
                Map<String, Object> perTableConfig = new LinkedHashMap<>();
                Map<String, Object> perJob = new LinkedHashMap<>();
                perJob.put("setting", jobMap.get("setting"));
                perJob.put("content", List.of(content));
                perTableConfig.put("job", perJob);
                String fileName = baseName + "_" + slug + ".json";
                Path filePath = dir.resolve(fileName);
                writeSealedJob(filePath, perTableConfig);
                results.add(new PerTableJob(tableName, toContainerJobPath(filePath.toString()), filePath.toString()));
            }
            LOG.info("Split base job {} into {} per-table job files", basePath.getFileName(), results.size());
            return results;
        } catch (Exception ex) {
            LOG.warn("Failed to split job into per-table files: {}", ex.getMessage());
            return List.of(new PerTableJob("run", toContainerJobPath(baseJobPath), baseJobPath));
        }
    }

    @SuppressWarnings("unchecked")
    private String extractTableNameFromContent(Object content) {
        if (!(content instanceof Map<?, ?> contentMap)) {
            return null;
        }
        // Try writer table first (target table name is more meaningful)
        Object writerObj = contentMap.get("writer");
        if (writerObj instanceof Map<?, ?> writerMap) {
            Object paramObj = writerMap.get("parameter");
            if (paramObj instanceof Map<?, ?> paramMap) {
                Map<String, Object> params = new LinkedHashMap<>();
                paramMap.forEach((k, v) -> { if (k != null) params.put(k.toString(), v); });
                List<String> tables = extractTables(params);
                if (!tables.isEmpty()) {
                    return tables.get(0);
                }
            }
        }
        // Fallback to reader table
        Object readerObj = contentMap.get("reader");
        if (readerObj instanceof Map<?, ?> readerMap) {
            Object paramObj = readerMap.get("parameter");
            if (paramObj instanceof Map<?, ?> paramMap) {
                Map<String, Object> params = new LinkedHashMap<>();
                paramMap.forEach((k, v) -> { if (k != null) params.put(k.toString(), v); });
                List<String> tables = extractTables(params);
                if (!tables.isEmpty()) {
                    return tables.get(0);
                }
            }
        }
        return null;
    }

    /**
     * Workaround for Addax 6.0.8 bug: DataBaseType.quoteColumn() returns null for PostgreSQL,
     * causing dealColumnConf to corrupt column ["*"] into [null, null, ...] → invalid SQL.
     * This method resolves omitted columns or ["*"] from the target database
     * in PostgreSQL writer configs so Addax skips its broken column resolution. When the
     * source is a DTS-managed ODS table, it also expands the reader columns without the
     * inherited DTS technical fields so reader and writer positions remain aligned.
     */
    public void resolveWriterColumnsIfNeeded(String jobPath, com.yuzhi.dts.ingestion.domain.IngestionTask task,
            com.yuzhi.dts.ingestion.domain.IngestionExecution execution) {
        if(managedWriterGuard==null) throw new IllegalStateException("MODEL_INGESTION_TARGET_VALIDATOR_UNAVAILABLE");
        Map<String,Object> job;
        try {
            job=readManagedJob(Paths.get(jobPath));
        } catch(Exception failure) { throw new IllegalStateException("MODEL_INGESTION_JOB_UNREADABLE",failure); }
        managedWriterGuard.requireAllowed(task,job,execution);
        resolveWriterColumnsIfNeeded(jobPath);
        var replay = IncrementalReplayPolicy.of(task);
        if (replay != null) {
            try {
                job = readManagedJob(Paths.get(jobPath));
            } catch (Exception unreadable) {
                throw new IllegalStateException("INCREMENTAL_JOB_UNREADABLE", unreadable);
            }
            IncrementalReplayPolicy.configure(job, replay.keys(), true);
        }
    }

    @SuppressWarnings("unchecked")
    public void resolveWriterColumnsIfNeeded(String jobPath) {
        if (!StringUtils.hasText(jobPath)) {
            return;
        }
        Path path = Paths.get(jobPath.trim());
        if (!Files.exists(path)) {
            return;
        }
        try {
            Map<String, Object> jobConfig = readManagedJob(path);
            Object jobObj = jobConfig.get("job");
            if (!(jobObj instanceof Map<?, ?> jobMap)) {
                return;
            }
            Object contentObj = jobMap.get("content");
            if (!(contentObj instanceof List<?> contentList)) {
                return;
            }
            boolean modified = false;
            for (Object item : contentList) {
                if (!(item instanceof Map<?, ?> contentMap)) {
                    continue;
                }
                Object writerObj = contentMap.get("writer");
                if (!(writerObj instanceof Map<?, ?> writerMap)) {
                    continue;
                }
                String writerName = normalizeText(writerMap.get("name"));
                if (!isPostgresWriter(writerName)) {
                    continue;
                }
                Object paramObj = writerMap.get("parameter");
                if (!(paramObj instanceof Map<?, ?> paramMap)) {
                    continue;
                }
                // Managed database plans omit columns; omission means automatic projection.
                // An explicitly empty projection is invalid, not an instruction to write every column.
                Object columnObj = paramMap.get("column");
                if ((columnObj instanceof List<?> list && list.isEmpty())
                    || (columnObj instanceof String text && text.isBlank())) {
                    throw new IllegalStateException("目标字段列表不能为空，请省略字段配置以自动映射，或提供明确字段列表");
                }
                if (columnObj != null && !isWildcardColumn(columnObj)) {
                    continue;
                }
                // Extract writer connection info
                Map<String, Object> params = new LinkedHashMap<>();
                paramMap.forEach((k, v) -> {
                    if (k != null) params.put(k.toString(), v);
                });
                String jdbcUrl = resolveJdbcUrl(params);
                if (!StringUtils.hasText(jdbcUrl)) {
                    throw new IllegalStateException("无法解析目标数据库连接，拒绝保存未解析的 Addax 字段配置");
                }
                // Get the target table name
                List<String> tables = extractTables(params);
                if (tables.isEmpty()) {
                    throw new IllegalStateException("无法解析目标表，拒绝保存未解析的 Addax 字段配置");
                }
                if (tables.size() != 1) {
                    throw new IllegalStateException("字段自动映射要求每个作业节点仅包含一张目标表");
                }
                String tableName = tables.get(0);
                // Query actual columns from target database
                JdbcMetadataService.JdbcConnectionInfo connInfo = metadataConnectionInfo(params, jdbcUrl);
                String metadataTable = tableName;
                if (tableName.startsWith("\"") && tableName.contains("\".\"")) {
                    var relation = PostgresWriterIdentity.parse(tableName, null);
                    metadataTable = relation.schema() + "." + relation.table();
                }
                List<JdbcMetadataService.ColumnMeta> columns = jdbcMetadataService.getTableColumns(connInfo, metadataTable);
                if (columns.isEmpty()) {
                    throw new IllegalStateException("无法解析目标表字段，拒绝保存未解析的 Addax 字段配置: " + tableName);
                }
                List<String> columnNames = columns.stream()
                    .map(JdbcMetadataService.ColumnMeta::name)
                    .map(name -> name != null ? name.toLowerCase(Locale.ROOT) : name)
                    .filter(name -> !DtsOdsTechnicalColumns.isTechnicalColumn(name))
                    .toList();
                if (columnNames.isEmpty()) {
                    throw new IllegalStateException("目标表没有可写入的业务字段: " + tableName);
                }
                // Resolve both sides before persisting, so column-count failures cannot seal a partial projection.
                resolveReaderColumnsForManagedOds(contentMap, columnNames);
                ((Map<String, Object>) paramMap).put("column", columnNames);
                modified = true;
                LOG.info("Resolved {} writer columns for table {}: {}", columnNames.size(), tableName,
                    columnNames.size() <= 20 ? columnNames : columnNames.subList(0, 20) + "...(" + columnNames.size() + ")");
            }
            if (modified) {
                writeSealedJob(path, jobConfig);
                LOG.info("Updated Addax job with resolved writer columns: {}", path);
            }
        } catch (IllegalStateException ex) {
            LOG.warn("Refused to persist inconsistent Addax columns for job {}: {}", jobPath, ex.getMessage());
            throw ex;
        } catch (Exception ex) {
            LOG.warn("Failed to resolve writer columns for job {}: {}", jobPath, ex.getMessage());
            throw new IllegalStateException("数据库字段解析失败: " + ex.getMessage(), ex);
        }
    }

    @SuppressWarnings("unchecked")
    private void resolveReaderColumnsForManagedOds(Map<?, ?> contentMap, List<String> writerColumns) {
        Object readerObj = contentMap.get("reader");
        if (!(readerObj instanceof Map<?, ?> readerMap)) {
            return;
        }
        String readerName = normalizeText(readerMap.get("name"));
        Object parameterObj = readerMap.get("parameter");
        if (!(parameterObj instanceof Map<?, ?> parameterMap)) {
            return;
        }
        int writerColumnCount = writerColumns == null ? 0 : writerColumns.size();
        Object configuredColumns = parameterMap.get("column");
        if (!isWildcardColumn(configuredColumns)) {
            List<String> readerColumns = new java.util.ArrayList<>();
            if (configuredColumns instanceof Iterable<?> iterable) {
                for (Object configuredColumn : iterable) {
                    String readerColumn = normalizeText(configuredColumn);
                    if (StringUtils.hasText(readerColumn)) {
                        readerColumns.add(readerColumn);
                    }
                }
            } else {
                String readerColumn = normalizeText(configuredColumns);
                if (StringUtils.hasText(readerColumn)) {
                    readerColumns.add(readerColumn);
                }
            }
            if (readerColumns.size() != writerColumnCount) {
                throw new IllegalStateException(
                    "type mismatch: 数据库 Reader/Writer 显式字段数量不一致，拒绝保存 Addax 字段配置: reader="
                        + readerColumns.size() + ", writer=" + writerColumnCount
                );
            }
            return;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        parameterMap.forEach((key, value) -> {
            if (key != null) {
                params.put(key.toString(), value);
            }
        });
        String jdbcUrl = resolveJdbcUrl(params);
        if (!StringUtils.hasText(jdbcUrl) && !isJdbcReader(readerName)) {
            return;
        }
        List<String> tables = extractTables(params);
        if (!StringUtils.hasText(jdbcUrl) || tables.isEmpty()) {
            throw new IllegalStateException("无法解析数据库 Reader 连接或源表，拒绝保存不对齐的 Addax 字段配置");
        }
        JdbcMetadataService.JdbcConnectionInfo sourceInfo = metadataConnectionInfo(params, jdbcUrl);
        List<JdbcMetadataService.ColumnMeta> sourceColumns = jdbcMetadataService.getTableColumns(sourceInfo, tables.get(0));
        if (sourceColumns.isEmpty()) {
            throw new IllegalStateException("无法解析数据库 Reader 源字段，拒绝保存不对齐的 Addax 字段配置: " + tables.get(0));
        }
        List<String> readerColumns = sourceColumns.stream()
            .map(JdbcMetadataService.ColumnMeta::name)
            .toList();
        if (readerColumns.size() != writerColumnCount) {
            throw new IllegalStateException(
                "type mismatch: 数据库 Reader/Writer 业务字段数量不一致，拒绝保存 Addax 字段配置: reader="
                    + readerColumns.size() + ", writer=" + writerColumnCount
            );
        }
        ((Map<String, Object>) parameterMap).put("column", readerColumns);
        LOG.info("Resolved {} reader columns for table {}", readerColumns.size(), tables.get(0));
    }

    private JdbcMetadataService.JdbcConnectionInfo metadataConnectionInfo(Map<String, Object> params, String jdbcUrl) {
        String driver = normalizeText(params.get("driverClass"));
        if (!StringUtils.hasText(driver)) {
            driver = normalizeText(params.get("driver"));
        }
        Map<String, String> jdbcProperties = new LinkedHashMap<>();
        if (params.get("jdbcProperties") instanceof Map<?, ?> configuredProperties) {
            configuredProperties.forEach((key, value) -> {
                if (key != null && value != null) {
                    jdbcProperties.put(key.toString(), value.toString());
                }
            });
        }
        return new JdbcMetadataService.JdbcConnectionInfo(
            jdbcUrl,
            normalizeText(params.get("username")),
            normalizeText(params.get("password")),
            driver,
            normalizeText(params.get("driverVersion")),
            jdbcProperties
        );
    }

    private boolean isJdbcReader(String readerName) {
        if (!StringUtils.hasText(readerName)) {
            return false;
        }
        String type = readerName.toLowerCase(Locale.ROOT);
        return type.contains("mysql")
            || type.contains("mariadb")
            || type.contains("postgres")
            || type.contains("oracle")
            || type.contains("sqlserver")
            || type.contains("mssql")
            || type.contains("clickhouse")
            || type.contains("db2")
            || type.contains("sqlite")
            || type.contains("rdbms")
            || type.contains("jdbc")
            || type.equals("dmreader")
            || type.contains("kingbase")
            || type.contains("gbase")
            || type.contains("hive")
            || type.contains("inceptor");
    }

    /**
     * For full_refresh, keep the last successful batch until the new batch is written, then
     * remove rows that do not belong to the current execution. This avoids an empty target
     * after a failed load and preserves table identity and dependent objects.
     */
    @SuppressWarnings("unchecked")
    /**
     * For a managed file task written in {@link FileLoadMode#APPEND} mode, the hash of its file: only
     * rows an earlier run of that file wrote are replaced ("" when the file has no hash, so nothing is
     * replaced). Null for every other plan, which keeps the latest batch only.
     */
    private String appendedFileHash(Map<String, Object> readerConfig) {
        if (readerConfig == null || !(readerConfig.get("_fileLanding") instanceof Map<?, ?> landing)) {
            return null;
        }
        if (FileLoadMode.from(landing.get("loadMode")) != FileLoadMode.APPEND) {
            return null;
        }
        String hash = resolveFileHash(readerConfig);
        return StringUtils.hasText(hash) ? hash.trim() : "";
    }

    private void applyFullRefreshPreSql(
        Map<String, Object> jobConfig,
        Map<String, Object> runtimeContext,
        String appendedFileHash
    ) {
        if (jobConfig == null || jobConfig.isEmpty()) {
            return;
        }
        Object jobObj = jobConfig.get("job");
        if (!(jobObj instanceof Map<?, ?> jobMap)) {
            return;
        }
        Object contentObj = jobMap.get("content");
        if (!(contentObj instanceof List<?> contentList)) {
            return;
        }
        for (Object item : contentList) {
            if (!(item instanceof Map<?, ?> contentMap)) {
                continue;
            }
            Object writerObj = contentMap.get("writer");
            if (!(writerObj instanceof Map<?, ?> writerMap)) {
                continue;
            }
            Object paramObj = writerMap.get("parameter");
            if (!(paramObj instanceof Map<?, ?> paramMap)) {
                continue;
            }
            Map<String, Object> params = new LinkedHashMap<>();
            paramMap.forEach((k, v) -> { if (k != null) params.put(k.toString(), v); });
            List<String> tables = extractTables(params);
            if (tables.isEmpty()) {
                continue;
            }
            List<String> safePreSql = new java.util.ArrayList<>();
            Object existingPreSql = params.get("preSql");
            if (existingPreSql instanceof List<?> list) {
                for (Object sqlObj : list) {
                    String sql = normalizeText(sqlObj);
                    String upper = sql == null ? "" : sql.toUpperCase(Locale.ROOT);
                    if (StringUtils.hasText(sql) && !upper.contains("TRUNCATE") && !upper.contains("DROP TABLE")) {
                        safePreSql.add(sql);
                    }
                }
            }
            String executionId = normalizeRuntimeValue(runtimeContext, RUNTIME_EXECUTION_ID, null);
            if (!StringUtils.hasText(executionId) || "unknown".equalsIgnoreCase(executionId)) {
                throw new IllegalStateException(
                    "type mismatch: full_refresh 缺少当前执行 ID，拒绝生成可能污染目标表的作业"
                );
            }
            String writerName = normalizeText(writerMap.get("name"));
            String targetJdbcUrl = resolveJdbcUrl(params);
            boolean postgresTarget = isPostgresWriter(writerName)
                || (StringUtils.hasText(targetJdbcUrl)
                    && targetJdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:postgresql:"));
            if (!postgresTarget) {
                throw new IllegalStateException(
                    "type mismatch: 非破坏 full_refresh 当前仅支持 PostgreSQL 目标，拒绝回退为预清空"
                );
            }
            String renderedExecutionId = quoteSqlString(executionId);
            String executionColumn = quoteIdentifier(DtsOdsTechnicalColumns.EXECUTION_ID);
            for (String table : tables) {
                if (!StringUtils.hasText(table)) continue;
                String tableMarker = "ALTER TABLE " + table.toUpperCase(Locale.ROOT) + " ";
                boolean executionColumnProvisioned = safePreSql.stream()
                    .map(sql -> sql.toUpperCase(Locale.ROOT))
                    .anyMatch(sql ->
                        sql.contains(tableMarker)
                            && sql.contains("ADD COLUMN IF NOT EXISTS \"_DTS_EXECUTION_ID\"")
                    );
                if (!executionColumnProvisioned) {
                    safePreSql.add(
                        "ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + executionColumn + " VARCHAR(128)"
                    );
                }
                safePreSql.add(
                    "ALTER TABLE " + table + " ALTER COLUMN " + executionColumn
                        + " SET DEFAULT " + renderedExecutionId
                );
            }
            ((Map<String, Object>) paramMap).put("preSql", safePreSql);

            List<String> postSql = new java.util.ArrayList<>();
            Object existingPostSql = params.get("postSql");
            if (existingPostSql instanceof List<?> list) {
                for (Object sqlObj : list) {
                    String sql = normalizeText(sqlObj);
                    if (StringUtils.hasText(sql)) postSql.add(sql);
                }
            }
            for (String table : tables) {
                if (!StringUtils.hasText(table)) continue;
                if (appendedFileHash == null) {
                    postSql.add(
                        "DELETE FROM " + table + " WHERE " + executionColumn + " <> " + renderedExecutionId
                            + " OR " + executionColumn + " IS NULL"
                    );
                } else if (!appendedFileHash.isEmpty()) {
                    postSql.add(
                        "DELETE FROM " + table + " WHERE (" + executionColumn + " <> " + renderedExecutionId
                            + " OR " + executionColumn + " IS NULL) AND "
                            + quoteIdentifier(DtsOdsTechnicalColumns.FILE_HASH) + " = " + quoteSqlString(appendedFileHash)
                    );
                }
            }
            if (!postSql.isEmpty()) {
                ((Map<String, Object>) paramMap).put("postSql", postSql);
                LOG.info("Added non-destructive full_refresh cleanup for tables: {}", tables);
            }
        }
    }

    private boolean isWildcardColumn(Object columnObj) {
        if (columnObj instanceof List<?> list) {
            return list.size() == 1 && "*".equals(normalizeText(list.get(0)));
        }
        if (columnObj instanceof String str) {
            return "*".equals(normalizeText(str));
        }
        return false;
    }

    /**
     * 将JsonNode转换为Map
     */
    private Map<String, Object> jsonNodeToMap(com.fasterxml.jackson.databind.JsonNode node) {
        if (node == null || node.isNull()) {
            return Map.of();
        }
        try {
            return objectMapper.convertValue(node, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            LOG.warn("Failed to convert JsonNode to Map: {}", e.getMessage());
            return Map.of();
        }
    }

    /** Use the job writer's exact schema/prefix resolution for failed-table selection. */
    public List<String> resolveMappedTargetTables(com.yuzhi.dts.ingestion.domain.IngestionTask task) {
        Map<String, Object> reader = jsonNodeToMap(task.getSourceConfig());
        Map<String, Object> writer = resolveManagedDestinationConfig(jsonNodeToMap(task.getDestinationConfig()));
        applyTableMapping(task.getTableMapping(), reader, writer, normalizeWriterType(task.getDestinationType()));
        return List.copyOf(extractTables(writer));
    }

    /** Narrow the detached runtime task, including configured writer tables used as mapping fallbacks. */
    public void restrictRuntimeTables(com.yuzhi.dts.ingestion.domain.IngestionTask task, List<Integer> indices) {
        Map<String, Object> reader = jsonNodeToMap(task.getSourceConfig());
        Map<String, Object> writer = resolveManagedDestinationConfig(jsonNodeToMap(task.getDestinationConfig()));
        applyTableMapping(task.getTableMapping(), reader, writer, normalizeWriterType(task.getDestinationType()));
        List<String> sources = extractTables(reader);
        List<String> targets = extractTables(writer);
        if (sources.size() != task.getTableMapping().size() || targets.size() != sources.size()) {
            throw new IllegalStateException("源表与目标表无法一一对应，请选择整批重跑");
        }
        var selected = objectMapper.createArrayNode();
        for (int index : indices) {
            var mapping = task.getTableMapping().get(index).deepCopy();
            if (!(mapping instanceof com.fasterxml.jackson.databind.node.ObjectNode entry)) {
                throw new IllegalStateException("表映射格式不完整，无法重试失败项");
            }
            entry.put("source", sources.get(index));
            entry.put("target", targets.get(index));
            selected.add(entry);
        }
        setTables(reader, indices.stream().map(sources::get).toList());
        setTables(writer, indices.stream().map(targets::get).toList());
        task.setSourceConfig(objectMapper.valueToTree(reader));
        task.setDestinationConfig(objectMapper.valueToTree(writer));
        task.setTableMapping(selected);
    }

    private void applyTableMapping(JsonNode tableMapping, Map<String, Object> readerConfig, Map<String, Object> writerConfig, String writerType) {
        if (readerConfig == null || writerConfig == null) {
            return;
        }
        String writerSchema = resolveSchema(writerConfig);
        List<String> configuredWriterTables = extractTables(writerConfig);
        List<TableMapping> mappings = parseTableMapping(tableMapping);
        if (!mappings.isEmpty()) {
            List<String> sourceTables = mappings.stream()
                .map(TableMapping::source)
                .filter(StringUtils::hasText)
                .toList();
            List<String> targetTables = mappings.stream()
                .map(TableMapping::target)
                .filter(StringUtils::hasText)
                .toList();
            if (!sourceTables.isEmpty()) {
                setTables(readerConfig, sourceTables);
            }
            if (!targetTables.isEmpty()) {
                String prefix = resolveTablePrefix(writerConfig);
                if (!StringUtils.hasText(prefix)) {
                    prefix = inferTablePrefixFromTargets(sourceTables, configuredWriterTables);
                }
                if (isSourceAlignedTables(sourceTables, targetTables)) {
                    if (!configuredWriterTables.isEmpty() && !isSourceAlignedTables(sourceTables, configuredWriterTables)) {
                        targetTables = configuredWriterTables;
                    } else {
                        final String resolvedPrefix = prefix;
                        targetTables = sourceTables.stream()
                            .map(source -> buildTargetTableName(source, resolvedPrefix))
                            .toList();
                    }
                }
                targetTables = resolveTargetTableNames(targetTables, writerSchema, writerType);
                setTables(writerConfig, targetTables);
            }
            return;
        }
        List<String> sourceTables = extractTables(readerConfig);
        if (sourceTables.isEmpty()) {
            return;
        }
        List<String> targetTables = extractTables(writerConfig);
        if (!targetTables.isEmpty() && isSourceAlignedTables(sourceTables, targetTables)) {
            String prefix = resolveTablePrefix(writerConfig);
            if (!StringUtils.hasText(prefix)) {
                prefix = inferTablePrefixFromTargets(sourceTables, configuredWriterTables);
            }
            if (StringUtils.hasText(prefix)) {
                final String resolvedPrefix = prefix;
                targetTables = sourceTables.stream()
                    .map(source -> buildTargetTableName(source, resolvedPrefix))
                    .toList();
            }
        }
        if (targetTables.isEmpty()) {
            String prefix = resolveTablePrefix(writerConfig);
            if (!StringUtils.hasText(prefix)) {
                prefix = inferTablePrefixFromTargets(sourceTables, configuredWriterTables);
            }
            final String resolvedPrefix = prefix;
            targetTables = sourceTables.stream()
                .map(table -> buildTargetTableName(table, resolvedPrefix))
                .toList();
        }
        targetTables = resolveTargetTableNames(targetTables, writerSchema, writerType);
        setTables(writerConfig, targetTables);
    }

    /**
     * Resolve final target table names:
     * - If table already has schema prefix (e.g. ERPDEMO.CUSTOMER), keep that schema
     * - If table has no schema, apply writerSchema as prefix
     * - For PostgreSQL writer, lowercase everything
     */
    private List<String> resolveTargetTableNames(List<String> tables, String writerSchema, String writerType) {
        if (tables == null || tables.isEmpty()) {
            return tables;
        }
        List<String> resolved = new java.util.ArrayList<>(tables.size());
        for (String table : tables) {
            String name = normalizeText(table);
            if (!StringUtils.hasText(name)) {
                continue;
            }
            String base = name;
            String schemaPart = null;
            int idx = name.indexOf('.');
            if (idx > 0 && idx < name.length() - 1) {
                schemaPart = name.substring(0, idx);
                base = name.substring(idx + 1);
            }
            if (StringUtils.hasText(writerSchema)) {
                if (!StringUtils.hasText(schemaPart) || !schemaPart.equalsIgnoreCase(writerSchema)) {
                    name = writerSchema.trim() + "." + base;
                } else {
                    name = writerSchema.trim() + "." + base;
                }
            } else if (StringUtils.hasText(schemaPart)) {
                // avoid leaking source schema into target when no writer schema is specified
                name = base;
            }
            resolved.add(name);
        }
        return lowercaseTablesForPostgres(resolved, writerType);
    }

    private boolean isSourceAlignedTables(List<String> sourceTables, List<String> targetTables) {
        if (sourceTables == null || targetTables == null || sourceTables.isEmpty() || targetTables.isEmpty()) {
            return false;
        }
        if (sourceTables.size() != targetTables.size()) {
            return false;
        }
        for (int i = 0; i < sourceTables.size(); i++) {
            String source = normalizeText(sourceTables.get(i));
            String target = normalizeText(targetTables.get(i));
            if (!StringUtils.hasText(source) || !StringUtils.hasText(target)) {
                return false;
            }
            if (source.equalsIgnoreCase(target)) {
                continue;
            }
            if (!stripSchema(source).equalsIgnoreCase(stripSchema(target))) {
                return false;
            }
        }
        return true;
    }

    private String buildTargetTableName(String sourceTable, String prefix) {
        String base = stripSchema(sourceTable);
        if (!StringUtils.hasText(base)) {
            return base;
        }
        return StringUtils.hasText(prefix) ? prefix + base : base;
    }

    private String inferTablePrefixFromTargets(List<String> sourceTables, List<String> targetTables) {
        if (sourceTables == null || targetTables == null || sourceTables.isEmpty() || targetTables.isEmpty()) {
            return null;
        }
        int size = Math.min(sourceTables.size(), targetTables.size());
        String inferred = null;
        for (int i = 0; i < size; i++) {
            String sourceBase = stripSchema(sourceTables.get(i));
            String targetBase = stripSchema(targetTables.get(i));
            if (!StringUtils.hasText(sourceBase) || !StringUtils.hasText(targetBase)) {
                continue;
            }
            String sourceLower = sourceBase.toLowerCase(Locale.ROOT);
            String targetLower = targetBase.toLowerCase(Locale.ROOT);
            if (!targetLower.endsWith(sourceLower)) {
                continue;
            }
            String candidate = targetBase.substring(0, targetBase.length() - sourceBase.length());
            if (!StringUtils.hasText(candidate)) {
                continue;
            }
            if (inferred == null) {
                inferred = candidate;
                continue;
            }
            if (!inferred.equals(candidate)) {
                return null;
            }
        }
        return inferred;
    }

    private String stripSchema(String table) {
        String normalized = normalizeText(table);
        if (!StringUtils.hasText(normalized)) {
            return normalized;
        }
        int idx = normalized.lastIndexOf('.');
        if (idx > -1 && idx < normalized.length() - 1) {
            return normalized.substring(idx + 1);
        }
        return normalized;
    }

    private List<TableMapping> parseTableMapping(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        try {
            List<TableMapping> mappings = objectMapper.convertValue(
                node,
                new com.fasterxml.jackson.core.type.TypeReference<List<TableMapping>>() {}
            );
            if (mappings == null) {
                return List.of();
            }
            return mappings.stream()
                .filter(mapping -> StringUtils.hasText(mapping.source()) || StringUtils.hasText(mapping.target()))
                .toList();
        } catch (Exception ex) {
            LOG.debug("Failed to parse table mapping: {}", ex.getMessage());
            return List.of();
        }
    }

    private void setTables(Map<String, Object> config, List<String> tables) {
        if (config == null || tables == null || tables.isEmpty()) {
            return;
        }
        if (config.containsKey("table")) {
            config.put("table", tables);
        }
        if (config.containsKey("tables")) {
            config.put("tables", tables);
        }
        Object connection = config.get("connection");
        if (connection instanceof Map<?, ?> map) {
            setTableField(map, tables);
        } else if (connection instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap) {
                    setTableField(entryMap, tables);
                }
            }
        } else if (!config.containsKey("table") && !config.containsKey("tables")) {
            config.put("table", tables);
        }
    }

    private void setTableField(Map<?, ?> map, List<String> tables) {
        if (map == null) {
            return;
        }
        if (map instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<Object, Object> mutable = (Map<Object, Object>) map;
            mutable.put("table", tables);
        }
    }

    private String resolveSchema(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return null;
        }
        String schema = normalizeText(config.get("schema"));
        if (StringUtils.hasText(schema)) {
            return schema;
        }
        Object schemas = config.get("schemas");
        if (schemas instanceof List<?> list && !list.isEmpty()) {
            String candidate = normalizeText(list.get(0));
            if (StringUtils.hasText(candidate)) {
                return candidate;
            }
        }
        Object connection = config.get("connection");
        if (connection instanceof Map<?, ?> map) {
            String candidate = normalizeText(map.get("schema"));
            if (StringUtils.hasText(candidate)) {
                return candidate;
            }
        } else if (connection instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> entryMap) {
                    String candidate = normalizeText(entryMap.get("schema"));
                    if (StringUtils.hasText(candidate)) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    private String resolveTablePrefix(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return null;
        }
        String prefix = normalizeText(config.get("tablePrefix"));
        if (StringUtils.hasText(prefix)) {
            return prefix;
        }
        prefix = normalizeText(config.get("prefix"));
        if (StringUtils.hasText(prefix)) {
            return prefix;
        }
        return normalizeText(config.get("targetPrefix"));
    }

    private List<String> applySchemaPrefix(List<String> tables, String schema) {
        if (!StringUtils.hasText(schema) || tables == null || tables.isEmpty()) {
            return tables;
        }
        String normalized = schema.trim();
        return tables.stream()
            .map(table -> {
                String name = normalizeText(table);
                if (!StringUtils.hasText(name) || name.contains(".")) {
                    return table;
                }
                return normalized + "." + name;
            })
            .toList();
    }

    private List<String> lowercaseTablesForPostgres(List<String> tables, String writerType) {
        if (tables == null || tables.isEmpty() || !isPostgresWriter(writerType)) {
            return tables;
        }
        return tables.stream()
            .map(table -> table != null ? table.toLowerCase(Locale.ROOT) : table)
            .toList();
    }

    private record TableMapping(String source, String target) {}
}
