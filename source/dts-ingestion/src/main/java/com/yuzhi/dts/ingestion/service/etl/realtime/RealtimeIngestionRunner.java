package com.yuzhi.dts.ingestion.service.etl.realtime;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionRealtimeState;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionRealtimeStateRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter;
import com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService;
import com.yuzhi.dts.ingestion.service.etl.mq.KafkaSourceConnector;
import com.yuzhi.dts.ingestion.service.security.IngestionSensitiveConfigSupport;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Lightweight deployable realtime micro-batch runner managing RUNNING tasks in
 * {@code ingestion_realtime_state}. Supports {@code KAFKA_STREAM} and {@code DB_MICRO_BATCH}
 * without requiring Debezium, Flink, or Airbyte runtimes.
 */
@Service
public class RealtimeIngestionRunner {

    private static final Logger LOG = LoggerFactory.getLogger(RealtimeIngestionRunner.class);

    public static final String MODE_KAFKA_STREAM = "KAFKA_STREAM";
    public static final String MODE_DB_MICRO_BATCH = "DB_MICRO_BATCH";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_STOPPED = "STOPPED";
    public static final String STATUS_ERROR = "ERROR";
    public static final String STATUS_IDLE = "IDLE";

    private static final int DEFAULT_INTERVAL_SECONDS = 10;
    private static final int MIN_INTERVAL_SECONDS = 2;
    private static final int MAX_INTERVAL_SECONDS = 3600;
    private static final int DEFAULT_BATCH_SIZE = 500;
    static final int MAX_BATCH_SIZE = 10_000;
    private static final int MAX_CONFIGURABLE_KEYLESS_BATCH_SIZE = 100_000;
    private static final long DEFAULT_TIMESTAMP_LOOKBACK_SECONDS = 5L;
    private static final long MAX_LOOKBACK_SECONDS = 2_592_000L;
    private static final int SOURCE_QUERY_TIMEOUT_SECONDS = 15;
    static final String CONFIG_LAST_PK_KEY = "lastPk";
    static final String CONFIG_DRAIN_WATERMARK_KEY = "drainCursorWatermark";
    static final String CONFIG_LOOKBACK_SECONDS_KEY = "lookbackSeconds";
    static final String CONFIG_NUMERIC_LOOKBACK_KEY = "numericLookback";
    private static final String ROW_HASH_COLUMN = "_dts_row_hash";
    static final String KEYLESS_OVERFLOW_ERROR_PREFIX =
        "同水位记录数超过单批上限且无主键/确定性排序，请配置业务主键或调大单批上限";

    private static final Pattern SAFE_COLUMN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");
    private static final Pattern SAFE_TABLE = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}(\\.[A-Za-z_][A-Za-z0-9_]{0,62})?$");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final IngestionRealtimeStateRepository stateRepository;
    private final IngestionTaskRepository taskRepository;
    private final KafkaIngestionService kafkaIngestionService;
    private final IngestionSourceResolver sourceResolver;
    private final JdbcMetadataService jdbcMetadataService;
    private final ManagedOdsTableWriter odsTableWriter;
    private final ObjectMapper objectMapper;
    private final int maxBatchSize;

    private final AtomicBoolean pollActive = new AtomicBoolean(false);
    private final Set<Long> inFlightTaskIds = ConcurrentHashMap.newKeySet();

    @Autowired
    public RealtimeIngestionRunner(
        IngestionRealtimeStateRepository stateRepository,
        IngestionTaskRepository taskRepository,
        KafkaIngestionService kafkaIngestionService,
        IngestionSourceResolver sourceResolver,
        JdbcMetadataService jdbcMetadataService,
        ManagedOdsTableWriter odsTableWriter,
        ObjectMapper objectMapper
    ) {
        this(
            stateRepository,
            taskRepository,
            kafkaIngestionService,
            sourceResolver,
            jdbcMetadataService,
            odsTableWriter,
            objectMapper,
            MAX_BATCH_SIZE
        );
    }

    RealtimeIngestionRunner(
        IngestionRealtimeStateRepository stateRepository,
        IngestionTaskRepository taskRepository,
        KafkaIngestionService kafkaIngestionService,
        IngestionSourceResolver sourceResolver,
        JdbcMetadataService jdbcMetadataService,
        ManagedOdsTableWriter odsTableWriter,
        ObjectMapper objectMapper,
        int maxBatchSize
    ) {
        this.stateRepository = stateRepository;
        this.taskRepository = taskRepository;
        this.kafkaIngestionService = kafkaIngestionService;
        this.sourceResolver = sourceResolver;
        this.jdbcMetadataService = jdbcMetadataService;
        this.odsTableWriter = odsTableWriter;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        this.maxBatchSize = Math.max(1, maxBatchSize);
    }

    public record RealtimeStartRequest(
        String mode,
        Integer intervalSeconds,
        String initialCheckpoint,
        Map<String, Object> config
    ) {}

    public record RealtimeTaskStateDTO(
        Long id,
        Long taskId,
        String taskName,
        String mode,
        String status,
        Integer intervalSeconds,
        String checkpointValue,
        Long processedRows,
        Instant lastSyncAt,
        String lastError,
        Map<String, Object> config,
        Instant updatedAt
    ) {}

    @Scheduled(fixedDelayString = "${dts.ingestion.realtime.poll-ms:2000}")
    public void pollRunningTasks() {
        if (!pollActive.compareAndSet(false, true)) {
            return;
        }
        try {
            List<IngestionRealtimeState> runningTasks = stateRepository.findByStatusIgnoreCaseOrderByTaskIdAsc(STATUS_RUNNING);
            if (runningTasks.isEmpty()) {
                return;
            }
            Instant now = Instant.now();
            for (IngestionRealtimeState state : runningTasks) {
                Long taskId = state.getTaskId();
                if (taskId == null) {
                    continue;
                }
                int intervalSec = clampInterval(state.getIntervalSeconds());
                if (state.getLastSyncAt() != null
                    && Duration.between(state.getLastSyncAt(), now).getSeconds() < intervalSec) {
                    continue;
                }
                runTaskGuarded(state);
            }
        } catch (Exception ex) {
            LOG.warn("Realtime micro-batch poll loop error: {}", sanitizeError(ex.getMessage()));
        } finally {
            pollActive.set(false);
        }
    }

    @Transactional(readOnly = true)
    public List<RealtimeTaskStateDTO> listTasks() {
        return stateRepository.findAllByOrderByTaskIdAsc()
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Transactional(readOnly = true)
    public RealtimeTaskStateDTO getTaskStatus(Long taskId) {
        if (taskId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskId 不能为空");
        }
        Optional<IngestionRealtimeState> existing = stateRepository.findByTaskId(taskId);
        if (existing.isPresent()) {
            return toDto(existing.orElseThrow());
        }
        IngestionTask task = taskRepository.findById(taskId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "实时任务不存在: " + taskId));
        String inferredMode = KafkaSourceConnector.isKafkaSourceType(task.getSourceType())
            ? MODE_KAFKA_STREAM
            : MODE_DB_MICRO_BATCH;
        return new RealtimeTaskStateDTO(
            null,
            taskId,
            task.getName(),
            inferredMode,
            STATUS_IDLE,
            DEFAULT_INTERVAL_SECONDS,
            null,
            0L,
            null,
            null,
            Map.of(),
            task.getLastModifiedDate()
        );
    }

    @Transactional
    public RealtimeTaskStateDTO startTask(Long taskId, RealtimeStartRequest request) {
        if (taskId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskId 不能为空");
        }
        Optional<IngestionTask> taskOpt = taskRepository.findById(taskId);
        IngestionRealtimeState state = stateRepository.findByTaskId(taskId).orElseGet(() -> {
            IngestionRealtimeState created = new IngestionRealtimeState();
            created.setTaskId(taskId);
            created.setProcessedRows(0L);
            return created;
        });

        String resolvedMode = resolveMode(request == null ? null : request.mode(), state.getMode(), taskOpt.orElse(null));
        int interval = clampInterval(
            request != null && request.intervalSeconds() != null
                ? request.intervalSeconds()
                : state.getIntervalSeconds()
        );

        Map<String, Object> mergedConfig = new LinkedHashMap<>(jsonNodeToMap(state.getConfigJson()));
        if (request != null && request.config() != null && !request.config().isEmpty()) {
            mergedConfig.putAll(request.config());
        }
        validateConfigForStart(resolvedMode, mergedConfig, taskOpt.orElse(null));

        state.setMode(resolvedMode);
        state.setStatus(STATUS_RUNNING);
        state.setIntervalSeconds(interval);
        if (request != null && request.initialCheckpoint() != null) {
            state.setCheckpointValue(StringUtils.hasText(request.initialCheckpoint()) ? request.initialCheckpoint().trim() : null);
            if (request.config() == null
                || (!request.config().containsKey(CONFIG_LAST_PK_KEY) && !request.config().containsKey("_lastPk"))) {
                mergedConfig.remove(CONFIG_LAST_PK_KEY);
                mergedConfig.remove("_lastPk");
            }
            mergedConfig.remove(CONFIG_DRAIN_WATERMARK_KEY);
        }
        state.setLastError(null);
        state.setConfigJson(objectMapper.valueToTree(mergedConfig));
        IngestionRealtimeState saved = stateRepository.save(state);
        LOG.info("Realtime task started: taskId={} mode={} intervalSeconds={}", taskId, resolvedMode, interval);
        return toDto(saved);
    }

    @Transactional
    public RealtimeTaskStateDTO stopTask(Long taskId) {
        if (taskId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskId 不能为空");
        }
        IngestionRealtimeState state = stateRepository.findByTaskId(taskId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "实时任务状态不存在: " + taskId));
        state.setStatus(STATUS_STOPPED);
        IngestionRealtimeState saved = stateRepository.save(state);
        LOG.info("Realtime task stopped: taskId={}", taskId);
        return toDto(saved);
    }

    public RealtimeTaskStateDTO triggerOnce(Long taskId) {
        if (taskId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskId 不能为空");
        }
        IngestionRealtimeState state = stateRepository.findByTaskId(taskId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "实时任务状态不存在: " + taskId));
        runTaskGuarded(state);
        IngestionRealtimeState refreshed = stateRepository.findByTaskId(taskId).orElse(state);
        return toDto(refreshed);
    }

    private void runTaskGuarded(IngestionRealtimeState snapshot) {
        Long taskId = snapshot.getTaskId();
        if (!inFlightTaskIds.add(taskId)) {
            return;
        }
        try {
            if (MODE_KAFKA_STREAM.equalsIgnoreCase(snapshot.getMode())) {
                executeKafkaMicroBatch(snapshot);
            } else if (MODE_DB_MICRO_BATCH.equalsIgnoreCase(snapshot.getMode())) {
                executeDbMicroBatch(snapshot);
            } else {
                persistFailure(taskId, "不支持的实时同步模式: " + snapshot.getMode(), true);
            }
        } catch (IllegalArgumentException | FatalRealtimeBatchException ex) {
            LOG.warn("Realtime task fatal error taskId={}: {}", taskId, sanitizeError(ex.getMessage()));
            persistFailure(taskId, sanitizeError(ex.getMessage()), true);
        } catch (Exception ex) {
            LOG.warn("Realtime task batch error taskId={}: {}", taskId, sanitizeError(ex.getMessage()));
            persistFailure(taskId, sanitizeError(ex.getMessage()), false);
        } finally {
            inFlightTaskIds.remove(taskId);
        }
    }

    private void executeKafkaMicroBatch(IngestionRealtimeState state) {
        Long taskId = state.getTaskId();
        IngestionTask task = taskRepository.findById(taskId).orElse(null);
        Map<String, Object> cfg = effectiveConfig(state, task);

        UUID sourceDataSourceId = parseUuid(firstText(cfg, "sourceDataSourceId"));
        if (sourceDataSourceId == null && task != null) {
            sourceDataSourceId = task.getSourceDataSourceId();
        }
        String bootstrapServers = firstText(cfg, "bootstrapServers", "bootstrap_servers", "brokers");
        String topic = firstText(cfg, "topic", "topicName");
        String consumerGroup = firstText(cfg, "consumerGroup", "groupId");
        String securityProtocol = firstText(cfg, "securityProtocol");
        String saslMechanism = firstText(cfg, "saslMechanism");
        String saslUsername = firstText(cfg, "saslUsername");
        String saslPassword = firstText(cfg, "saslPassword");
        String autoOffsetReset = firstText(cfg, "autoOffsetReset");
        String targetTable = resolveTargetTable(cfg, task);
        UUID targetDataSourceId = resolveTargetDataSourceId(cfg, task);
        Integer maxBatchSize = parsePositiveInt(cfg.get("maxBatchSize"), parsePositiveInt(cfg.get("batchSize"), DEFAULT_BATCH_SIZE));
        Integer pollTimeoutMs = parsePositiveInt(cfg.get("pollTimeoutMs"), 3000);
        String dataFormat = firstText(cfg, "dataFormat", "format");
        String sslTruststoreLocation = firstText(cfg, "sslTruststoreLocation", "ssl.truststore.location");
        String sslTruststorePassword = firstText(cfg, "sslTruststorePassword", "ssl.truststore.password");
        String sslKeystoreLocation = firstText(cfg, "sslKeystoreLocation", "ssl.keystore.location");
        String sslKeystorePassword = firstText(cfg, "sslKeystorePassword", "ssl.keystore.password");
        String sslKeyPassword = firstText(cfg, "sslKeyPassword", "ssl.key.password");
        String sslEndpointIdentificationAlgorithm = cfg.containsKey("sslEndpointIdentificationAlgorithm")
            ? (cfg.get("sslEndpointIdentificationAlgorithm") == null ? null : String.valueOf(cfg.get("sslEndpointIdentificationAlgorithm")))
            : firstText(cfg, "ssl.endpoint.identification.algorithm");
        List<String> primaryKeyColumns = parseStringList(cfg.get("primaryKeyColumns"));
        if (primaryKeyColumns.isEmpty()) {
            primaryKeyColumns = parseStringList(cfg.get("primaryKeyColumn"));
        }

        KafkaIngestionService.KafkaPullRequest pullReq = new KafkaIngestionService.KafkaPullRequest(
            taskId,
            new KafkaIngestionService.KafkaConnectionConfig(
                sourceDataSourceId,
                bootstrapServers,
                topic,
                consumerGroup,
                securityProtocol,
                saslMechanism,
                saslUsername,
                saslPassword,
                autoOffsetReset,
                pollTimeoutMs,
                sslTruststoreLocation,
                sslTruststorePassword,
                sslKeystoreLocation,
                sslKeystorePassword,
                sslKeyPassword,
                sslEndpointIdentificationAlgorithm
            ),
            targetTable,
            targetDataSourceId,
            maxBatchSize,
            pollTimeoutMs,
            dataFormat,
            primaryKeyColumns.isEmpty() ? null : primaryKeyColumns
        );

        KafkaIngestionService.KafkaPullResult result = kafkaIngestionService.pullBatch(pullReq);
        if (!result.success()) {
            boolean fatal = "KAFKA_CONFIG_INVALID".equals(result.errorCode());
            persistFailure(taskId, result.errorSummary(), fatal);
            return;
        }
        String checkpointSummary = formatOffsetCheckpoint(result.committedOffsets());
        persistSuccess(taskId, checkpointSummary, result.writtenRows(), result.errorSummary());
    }

    private void executeDbMicroBatch(IngestionRealtimeState state) throws Exception {
        Long taskId = state.getTaskId();
        IngestionTask task = taskRepository.findById(taskId).orElse(null);
        Map<String, Object> cfg = effectiveConfig(state, task);

        UUID sourceDataSourceId = parseUuid(firstText(cfg, "sourceDataSourceId"));
        if (sourceDataSourceId == null && task != null) {
            sourceDataSourceId = task.getSourceDataSourceId();
        }
        String sourceTable = resolveSourceTable(cfg, task);
        String incrementalColumn = resolveIncrementalColumn(cfg, task);
        String incrementalTypeHint = firstText(cfg, "incrementalColumnType", "checkpointType", "incrementalType");
        String primaryKeyColumn = resolvePrimaryKeyColumn(cfg);
        if (!StringUtils.hasText(primaryKeyColumn) && hasCompositePolicyKeysWithoutSinglePk(cfg)) {
            throw new IllegalArgumentException(
                "DB_MICRO_BATCH 实时模式暂仅支持单列主键，请配置单列 primaryKeyColumn 或改用批处理"
            );
        }
        String pkTypeHint = firstText(cfg, "primaryKeyColumnType", "pkColumnType", "tieBreakerType");
        String targetTable = resolveTargetTable(cfg, task);
        UUID targetDataSourceId = resolveTargetDataSourceId(cfg, task);
        int batchSize = clampBatchSize(parsePositiveInt(cfg.get("batchSize"), DEFAULT_BATCH_SIZE));
        int keylessHardLimit = resolveKeylessHardLimit(cfg);

        if (!StringUtils.hasText(sourceTable) || !SAFE_TABLE.matcher(sourceTable).matches()) {
            throw new IllegalArgumentException("DB_MICRO_BATCH 源表名无效: " + sourceTable);
        }
        if (!StringUtils.hasText(incrementalColumn) || !SAFE_COLUMN.matcher(incrementalColumn).matches()) {
            throw new IllegalArgumentException("DB_MICRO_BATCH 增量字段名无效: " + incrementalColumn);
        }
        if (StringUtils.hasText(primaryKeyColumn) && !SAFE_COLUMN.matcher(primaryKeyColumn).matches()) {
            throw new IllegalArgumentException("DB_MICRO_BATCH 主键字段名无效: " + primaryKeyColumn);
        }
        odsTableWriter.parseAndValidateTarget(targetTable);

        JdbcMetadataService.JdbcConnectionInfo sourceInfo = resolveSourceJdbcInfo(sourceDataSourceId, cfg);
        String currentCheckpoint = state.getCheckpointValue();
        String normalizedCurrentCp = StringUtils.hasText(currentCheckpoint) ? currentCheckpoint.trim() : null;
        String currentLastPk = firstText(cfg, CONFIG_LAST_PK_KEY, "_lastPk");
        String currentDrainWatermark = firstText(cfg, CONFIG_DRAIN_WATERMARK_KEY);

        boolean hasPk = StringUtils.hasText(primaryKeyColumn);
        boolean hasDistinctPk = hasPk && !primaryKeyColumn.equalsIgnoreCase(incrementalColumn);
        boolean hasCheckpoint = normalizedCurrentCp != null;
        boolean pkDrainActive = hasPk
            && StringUtils.hasText(currentDrainWatermark)
            && (!hasDistinctPk || StringUtils.hasText(currentLastPk));
        boolean streamKeyless = !hasPk && isPostgreSqlJdbcUrl(sourceInfo.jdbcUrl());
        int effectiveKeylessSoftBatch = Math.min(batchSize, keylessHardLimit);

        List<ManagedOdsTableWriter.ColumnDef> targetCols = new ArrayList<>();
        List<List<Object>> rows = new ArrayList<>();
        String firstBatchInc = null;
        String batchMaxCheckpoint = null;
        String batchMaxPk = null;
        long streamedRowsRead = 0;
        long streamedRowsWritten = 0;
        boolean hasMoreRows = false;
        int incColIndex = -1;
        int incJdbcType = Types.VARCHAR;
        int pkColIndex = -1;
        int pkJdbcType = Types.VARCHAR;
        String resolvedPkTargetCol = null;
        Integer detectedIncJdbcType;

        try (Connection sourceConn = jdbcMetadataService.openConnection(sourceInfo)) {
            try {
                sourceConn.setReadOnly(true);
            } catch (Exception ignored) {
                // Some JDBC drivers ignore readOnly hint.
            }
            if (streamKeyless) {
                // PostgreSQL uses a server-side cursor with autocommit off and a positive fetch size.
                sourceConn.setAutoCommit(false);
            }

            detectedIncJdbcType = (hasCheckpoint || pkDrainActive)
                ? resolveColumnJdbcType(sourceInfo, sourceTable, incrementalColumn)
                : null;
            Integer detectedPkJdbcType = (hasDistinctPk && pkDrainActive)
                ? resolveColumnJdbcType(sourceInfo, sourceTable, primaryKeyColumn)
                : null;

            String quotedSource = quoteQualifiedTable(sourceTable, sourceInfo.jdbcUrl());
            String quotedInc = quoteIdent(incrementalColumn, sourceInfo.jdbcUrl());
            String quotedPk = hasDistinctPk ? quoteIdent(primaryKeyColumn, sourceInfo.jdbcUrl()) : null;
            String effectivePkLowerBound = null;
            String sql;
            if (hasDistinctPk) {
                if (pkDrainActive) {
                    sql = "SELECT * FROM " + quotedSource
                        + " WHERE (" + quotedInc + " > ? OR (" + quotedInc + " = ? AND " + quotedPk + " > ?))"
                        + " ORDER BY " + quotedInc + " ASC, " + quotedPk + " ASC";
                } else if (hasCheckpoint) {
                    // Steady-state bounded replay: re-scan [checkpoint - lookback, +inf) with PK DO_UPDATE
                    // so same-watermark lower-PK updates and late commits are never dropped.
                    effectivePkLowerBound = computePkLowerBound(
                        normalizedCurrentCp,
                        cfg,
                        incrementalTypeHint,
                        detectedIncJdbcType
                    );
                    sql = "SELECT * FROM " + quotedSource
                        + " WHERE " + quotedInc + " >= ?"
                        + " ORDER BY " + quotedInc + " ASC, " + quotedPk + " ASC";
                } else {
                    sql = "SELECT * FROM " + quotedSource
                        + " ORDER BY " + quotedInc + " ASC, " + quotedPk + " ASC";
                }
            } else if (hasPk) {
                if (pkDrainActive) {
                    sql = "SELECT * FROM " + quotedSource + " WHERE " + quotedInc + " > ? ORDER BY " + quotedInc + " ASC";
                } else if (hasCheckpoint) {
                    effectivePkLowerBound = computePkLowerBound(
                        normalizedCurrentCp,
                        cfg,
                        incrementalTypeHint,
                        detectedIncJdbcType
                    );
                    sql = "SELECT * FROM " + quotedSource + " WHERE " + quotedInc + " >= ? ORDER BY " + quotedInc + " ASC";
                } else {
                    sql = "SELECT * FROM " + quotedSource + " ORDER BY " + quotedInc + " ASC";
                }
            } else {
                // Revisit the checkpoint value to pick up late rows. On PostgreSQL drain the
                // entire watermark using one source snapshot before moving the checkpoint.
                sql = hasCheckpoint
                    ? "SELECT * FROM " + quotedSource + " WHERE " + quotedInc + " >= ? ORDER BY " + quotedInc + " ASC"
                    : "SELECT * FROM " + quotedSource + " ORDER BY " + quotedInc + " ASC";
            }

            int rowLimit = hasPk ? batchSize : keylessHardLimit;
            try (PreparedStatement ps = sourceConn.prepareStatement(sql)) {
                ps.setQueryTimeout(SOURCE_QUERY_TIMEOUT_SECONDS);
                if (streamKeyless) {
                    ps.setFetchSize(effectiveKeylessSoftBatch);
                } else {
                    ps.setMaxRows(rowLimit + 1);
                }
                if (hasDistinctPk && pkDrainActive) {
                    String drainCp = currentDrainWatermark.trim();
                    bindCheckpointParameter(ps, 1, drainCp, incrementalTypeHint, detectedIncJdbcType);
                    bindCheckpointParameter(ps, 2, drainCp, incrementalTypeHint, detectedIncJdbcType);
                    bindCheckpointParameter(ps, 3, currentLastPk.trim(), pkTypeHint, detectedPkJdbcType);
                } else if (hasPk && pkDrainActive) {
                    bindCheckpointParameter(ps, 1, currentDrainWatermark.trim(), incrementalTypeHint, detectedIncJdbcType);
                } else if (hasPk && hasCheckpoint) {
                    bindCheckpointParameter(ps, 1, effectivePkLowerBound, incrementalTypeHint, detectedIncJdbcType);
                } else if (!hasPk && hasCheckpoint) {
                    bindCheckpointParameter(ps, 1, normalizedCurrentCp, incrementalTypeHint, detectedIncJdbcType);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData meta = rs.getMetaData();
                    int colCount = meta.getColumnCount();
                    Set<String> used = new LinkedHashSet<>(Set.of("_dts_import_time", "_dts_task_id"));
                    if (!hasPk) {
                        used.add(ROW_HASH_COLUMN);
                    }
                    List<String> sanitizedNames = new ArrayList<>(colCount);
                    for (int i = 1; i <= colCount; i++) {
                        String colLabel = meta.getColumnLabel(i);
                        if (!StringUtils.hasText(colLabel)) {
                            colLabel = meta.getColumnName(i);
                        }
                        String safeCol = odsTableWriter.sanitizeColumnName(colLabel, i - 1, used);
                        sanitizedNames.add(safeCol);
                        int jdbcType = meta.getColumnType(i);
                        targetCols.add(new ManagedOdsTableWriter.ColumnDef(safeCol, mapJdbcTypeToPg(jdbcType)));
                        if (colLabel.equalsIgnoreCase(incrementalColumn) || safeCol.equalsIgnoreCase(incrementalColumn)) {
                            incColIndex = i;
                            incJdbcType = jdbcType;
                        }
                        if (hasPk && (colLabel.equalsIgnoreCase(primaryKeyColumn) || safeCol.equalsIgnoreCase(primaryKeyColumn))) {
                            pkColIndex = i;
                            pkJdbcType = jdbcType;
                            resolvedPkTargetCol = safeCol;
                        }
                    }
                    targetCols.add(new ManagedOdsTableWriter.ColumnDef("_dts_import_time", "TIMESTAMPTZ"));
                    targetCols.add(new ManagedOdsTableWriter.ColumnDef("_dts_task_id", "VARCHAR(64)"));
                    if (!hasPk) {
                        targetCols.add(new ManagedOdsTableWriter.ColumnDef(ROW_HASH_COLUMN, "VARCHAR(64)"));
                    }

                    Instant now = Instant.now();
                    Integer resolvedIncType = incColIndex > 0 ? incJdbcType : detectedIncJdbcType;
                    while (rs.next()) {
                        if (!streamKeyless && rows.size() >= rowLimit) {
                            hasMoreRows = true;
                            break;
                        }
                        String formattedInc = null;
                        if (incColIndex > 0) {
                            Object cpVal = rs.getObject(incColIndex);
                            formattedInc = formatCheckpointValue(cpVal, incJdbcType);
                        }
                        if (streamKeyless && !StringUtils.hasText(formattedInc)) {
                            throw new FatalRealtimeBatchException("无主键微批同步存在空水位，无法推进断点: " + sourceTable);
                        }
                        // For keyless tables, break cleanly at a watermark boundary once soft batchSize is reached
                        // and we have already progressed past currentCheckpoint.
                        if (!hasPk && (streamKeyless ? streamedRowsRead : rows.size()) >= effectiveKeylessSoftBatch
                            && !sameWatermark(formattedInc, batchMaxCheckpoint, incrementalTypeHint, resolvedIncType)
                            && (normalizedCurrentCp == null
                                || !sameWatermark(batchMaxCheckpoint, normalizedCurrentCp, incrementalTypeHint, resolvedIncType))) {
                            break;
                        }
                        List<Object> sourceValues = new ArrayList<>(colCount);
                        List<Object> row = new ArrayList<>(colCount + (hasPk ? 2 : 3));
                        for (int i = 1; i <= colCount; i++) {
                            Object val = normalizeCellValue(rs.getObject(i));
                            sourceValues.add(val);
                            row.add(val);
                        }
                        if (StringUtils.hasText(formattedInc)) {
                            if (firstBatchInc == null) {
                                firstBatchInc = formattedInc;
                            }
                            batchMaxCheckpoint = formattedInc;
                        }
                        if (hasDistinctPk && pkColIndex > 0) {
                            Object pkVal = rs.getObject(pkColIndex);
                            String formattedPk = formatCheckpointValue(pkVal, pkJdbcType);
                            if (StringUtils.hasText(formattedPk)) {
                                batchMaxPk = formattedPk;
                            }
                        }
                        row.add(now);
                        row.add(String.valueOf(taskId));
                        if (!hasPk) {
                            row.add(computeRowHash(sanitizedNames, sourceValues));
                        }
                        rows.add(row);
                        if (streamKeyless) {
                            streamedRowsRead++;
                            if (rows.size() >= rowLimit) {
                                streamedRowsWritten += writeKeylessRows(targetDataSourceId, targetTable, targetCols, rows);
                                rows.clear();
                            }
                        }
                    }
                }
            }
        }

        Integer resolvedIncType = incColIndex > 0 ? incJdbcType : detectedIncJdbcType;
        if (streamKeyless && streamedRowsRead > 0) {
            if (!rows.isEmpty()) {
                streamedRowsWritten += writeKeylessRows(targetDataSourceId, targetTable, targetCols, rows);
            }
            // Earlier chunks may already be in ODS if a later chunk failed. Keep the
            // checkpoint unchanged until the full snapshot range is written, then a
            // subsequent execution can safely retry with row-hash deduplication.
            String nextCheckpoint = maxWatermark(normalizedCurrentCp, batchMaxCheckpoint, incrementalTypeHint, resolvedIncType);
            persistSuccess(taskId, nextCheckpoint, streamedRowsWritten, null);
            return;
        }
        if (rows.isEmpty()) {
            persistSuccess(taskId, normalizedCurrentCp, hasDistinctPk ? currentLastPk : null, 0L, null);
            return;
        }

        String nextCheckpoint;
        String nextLastPk = null;
        String nextDrainWatermark = null;

        if (hasPk) {
            // Monotonic watermark advancement: a lookback batch must never move checkpointValue backwards.
            nextCheckpoint = maxWatermark(normalizedCurrentCp, batchMaxCheckpoint, incrementalTypeHint, resolvedIncType);
            if (hasDistinctPk) {
                nextLastPk = StringUtils.hasText(batchMaxPk) ? batchMaxPk : currentLastPk;
            }
            if (hasMoreRows) {
                if (!StringUtils.hasText(batchMaxCheckpoint) || (hasDistinctPk && !StringUtils.hasText(batchMaxPk))) {
                    throw new FatalRealtimeBatchException(
                        "带主键微批同步存在空水位或空主键记录，无法继续推进游标: sourceTable=" + sourceTable
                    );
                }
                nextDrainWatermark = batchMaxCheckpoint;
            }
        } else {
            if (hasMoreRows) {
                if (!StringUtils.hasText(batchMaxCheckpoint)) {
                    throw new FatalRealtimeBatchException(
                        KEYLESS_OVERFLOW_ERROR_PREFIX + " (sourceTable=" + sourceTable + ", limit=" + keylessHardLimit + ")"
                    );
                }
                if (sameWatermark(firstBatchInc, batchMaxCheckpoint, incrementalTypeHint, resolvedIncType)) {
                    throw new FatalRealtimeBatchException(
                        KEYLESS_OVERFLOW_ERROR_PREFIX
                            + " (watermark=" + batchMaxCheckpoint + ", limit=" + keylessHardLimit + ")"
                    );
                } else {
                    nextCheckpoint = maxWatermark(normalizedCurrentCp, batchMaxCheckpoint, incrementalTypeHint, resolvedIncType);
                }
            } else {
                nextCheckpoint = maxWatermark(normalizedCurrentCp, batchMaxCheckpoint, incrementalTypeHint, resolvedIncType);
            }
        }

        List<String> conflictCols;
        ManagedOdsTableWriter.ConflictMode conflictMode;
        if (hasPk) {
            String pkTargetCol = StringUtils.hasText(resolvedPkTargetCol)
                ? resolvedPkTargetCol
                : primaryKeyColumn.trim().toLowerCase(Locale.ROOT);
            conflictCols = List.of(pkTargetCol);
            conflictMode = ManagedOdsTableWriter.ConflictMode.DO_UPDATE;
        } else {
            conflictCols = List.of(ROW_HASH_COLUMN);
            conflictMode = ManagedOdsTableWriter.ConflictMode.DO_NOTHING;
        }

        long written = odsTableWriter.writeRows(
            targetDataSourceId,
            targetTable,
            targetCols,
            rows,
            false,
            conflictCols,
            conflictMode
        );
        persistSuccess(taskId, nextCheckpoint, nextLastPk, nextDrainWatermark, written, null);
    }

    private long writeKeylessRows(
        UUID targetDataSourceId, String targetTable, List<ManagedOdsTableWriter.ColumnDef> targetCols, List<List<Object>> rows
    ) throws Exception {
        return odsTableWriter.writeRows(
            targetDataSourceId, targetTable, targetCols, rows, false, List.of(ROW_HASH_COLUMN), ManagedOdsTableWriter.ConflictMode.DO_NOTHING
        );
    }

    @Transactional
    protected void persistSuccess(Long taskId, String checkpointValue, long writtenRows, String warning) {
        persistSuccess(taskId, checkpointValue, null, null, writtenRows, warning);
    }

    @Transactional
    protected void persistSuccess(Long taskId, String checkpointValue, String lastPkValue, long writtenRows, String warning) {
        persistSuccess(taskId, checkpointValue, lastPkValue, null, writtenRows, warning);
    }

    @Transactional
    protected void persistSuccess(
        Long taskId,
        String checkpointValue,
        String lastPkValue,
        String drainCursorWatermark,
        long writtenRows,
        String warning
    ) {
        stateRepository.findByTaskId(taskId).ifPresent(entity -> {
            if (StringUtils.hasText(checkpointValue)) {
                entity.setCheckpointValue(truncate(checkpointValue, 500));
            }
            Map<String, Object> existingCfg = jsonNodeToMap(entity.getConfigJson());
            Map<String, Object> updatedCfg = new LinkedHashMap<>(existingCfg);
            if (StringUtils.hasText(lastPkValue)) {
                updatedCfg.put(CONFIG_LAST_PK_KEY, truncate(lastPkValue.trim(), 255));
            }
            if (StringUtils.hasText(drainCursorWatermark)) {
                updatedCfg.put(CONFIG_DRAIN_WATERMARK_KEY, truncate(drainCursorWatermark.trim(), 500));
            } else {
                updatedCfg.remove(CONFIG_DRAIN_WATERMARK_KEY);
            }
            if (!updatedCfg.equals(existingCfg)) {
                entity.setConfigJson(objectMapper.valueToTree(updatedCfg));
            }
            long existingRows = entity.getProcessedRows() == null ? 0L : entity.getProcessedRows();
            entity.setProcessedRows(existingRows + Math.max(0L, writtenRows));
            entity.setLastSyncAt(Instant.now());
            entity.setLastError(truncate(warning, 1900));
            stateRepository.save(entity);
        });
    }

    @Transactional
    protected void persistFailure(Long taskId, String errorMessage, boolean markErrorStatus) {
        stateRepository.findByTaskId(taskId).ifPresent(entity -> {
            entity.setLastSyncAt(Instant.now());
            entity.setLastError(truncate(sanitizeError(errorMessage), 1900));
            if (markErrorStatus && STATUS_RUNNING.equalsIgnoreCase(entity.getStatus())) {
                entity.setStatus(STATUS_ERROR);
            }
            stateRepository.save(entity);
        });
    }

    private void validateConfigForStart(String mode, Map<String, Object> config, IngestionTask task) {
        Map<String, Object> effective = mergeWithTask(config, task);
        String targetTable = resolveTargetTable(effective, task);
        if (!StringUtils.hasText(targetTable)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "启动实时任务必须配置目标 ODS 表 targetTable");
        }
        try {
            odsTableWriter.parseAndValidateTarget(targetTable);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        }

        if (MODE_KAFKA_STREAM.equals(mode)) {
            String brokers = firstText(effective, "bootstrapServers", "bootstrap_servers", "brokers");
            UUID sourceDsId = parseUuid(firstText(effective, "sourceDataSourceId"));
            if (sourceDsId == null && task != null) {
                sourceDsId = task.getSourceDataSourceId();
            }
            String topic = firstText(effective, "topic", "topicName");
            if (!StringUtils.hasText(brokers) && sourceDsId == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "KAFKA_STREAM 模式必须配置 bootstrapServers 或 sourceDataSourceId");
            }
            if (!StringUtils.hasText(topic)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "KAFKA_STREAM 模式必须配置 topic");
            }
        } else if (MODE_DB_MICRO_BATCH.equals(mode)) {
            UUID sourceDsId = parseUuid(firstText(effective, "sourceDataSourceId"));
            if (sourceDsId == null && task != null) {
                sourceDsId = task.getSourceDataSourceId();
            }
            String sourceJdbcUrl = firstText(effective, "sourceJdbcUrl", "jdbcUrl");
            if (sourceDsId == null && !StringUtils.hasText(sourceJdbcUrl)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DB_MICRO_BATCH 模式必须配置 sourceDataSourceId");
            }
            String sourceTable = resolveSourceTable(effective, task);
            if (!StringUtils.hasText(sourceTable) || !SAFE_TABLE.matcher(sourceTable).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DB_MICRO_BATCH 模式必须配置合法的 sourceTable");
            }
            String incCol = resolveIncrementalColumn(effective, task);
            if (!StringUtils.hasText(incCol) || !SAFE_COLUMN.matcher(incCol).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DB_MICRO_BATCH 模式必须配置合法的 incrementalColumn");
            }
            String pkCol = resolvePrimaryKeyColumn(effective);
            if (!StringUtils.hasText(pkCol) && hasCompositePolicyKeysWithoutSinglePk(effective)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "DB_MICRO_BATCH 实时模式暂仅支持单列主键，请配置单列 primaryKeyColumn 或改用批处理"
                );
            }
            if (StringUtils.hasText(pkCol) && !SAFE_COLUMN.matcher(pkCol).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DB_MICRO_BATCH 模式主键字段名无效: " + pkCol);
            }
            Object rawLookback = effective.get(CONFIG_LOOKBACK_SECONDS_KEY);
            if (rawLookback != null && StringUtils.hasText(String.valueOf(rawLookback))) {
                try {
                    long parsed = rawLookback instanceof Number n
                        ? n.longValue()
                        : Long.parseLong(String.valueOf(rawLookback).trim());
                    if (parsed < 0L || parsed > MAX_LOOKBACK_SECONDS) {
                        throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "DB_MICRO_BATCH 模式 lookbackSeconds 须在 0~" + MAX_LOOKBACK_SECONDS + " 秒之间"
                        );
                    }
                } catch (NumberFormatException ex) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DB_MICRO_BATCH 模式 lookbackSeconds 必须为整数");
                }
            }
            Object rawNumericLookback = effective.get(CONFIG_NUMERIC_LOOKBACK_KEY);
            if (rawNumericLookback != null && StringUtils.hasText(String.valueOf(rawNumericLookback))) {
                try {
                    BigDecimal parsed = new BigDecimal(String.valueOf(rawNumericLookback).trim());
                    if (parsed.signum() <= 0) {
                        throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "DB_MICRO_BATCH 模式 numericLookback 必须大于 0"
                        );
                    }
                } catch (NumberFormatException ex) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DB_MICRO_BATCH 模式 numericLookback 必须为数字");
                }
            }
            for (String limitKey : List.of("keylessMaxBatchSize", "maxBatchSize")) {
                Object rawLimit = effective.get(limitKey);
                if (rawLimit != null && StringUtils.hasText(String.valueOf(rawLimit))) {
                    try {
                        long parsed = rawLimit instanceof Number n
                            ? n.longValue()
                            : Long.parseLong(String.valueOf(rawLimit).trim());
                        if (parsed < 1L || parsed > MAX_CONFIGURABLE_KEYLESS_BATCH_SIZE) {
                            throw new ResponseStatusException(
                                HttpStatus.BAD_REQUEST,
                                "DB_MICRO_BATCH 模式 " + limitKey + " 须在 1~" + MAX_CONFIGURABLE_KEYLESS_BATCH_SIZE + " 之间"
                            );
                        }
                    } catch (NumberFormatException ex) {
                        throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "DB_MICRO_BATCH 模式 " + limitKey + " 必须为整数"
                        );
                    }
                }
            }
        }
    }

    private String resolveMode(String requestedMode, String existingMode, IngestionTask task) {
        String candidate = StringUtils.hasText(requestedMode) ? requestedMode : existingMode;
        if (!StringUtils.hasText(candidate) && task != null) {
            candidate = KafkaSourceConnector.isKafkaSourceType(task.getSourceType())
                ? MODE_KAFKA_STREAM
                : MODE_DB_MICRO_BATCH;
        }
        if (!StringUtils.hasText(candidate)) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "必须指定实时同步模式 mode（KAFKA_STREAM 或 DB_MICRO_BATCH）"
            );
        }
        String normalized = candidate.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        return switch (normalized) {
            case "KAFKA_STREAM", "KAFKA", "MQ" -> MODE_KAFKA_STREAM;
            case "DB_MICRO_BATCH", "JDBC_MICRO_BATCH", "MICRO_BATCH", "JDBC" -> MODE_DB_MICRO_BATCH;
            default -> throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "不支持的实时同步模式: " + candidate + "，可选值: KAFKA_STREAM, DB_MICRO_BATCH"
            );
        };
    }

    private Map<String, Object> effectiveConfig(IngestionRealtimeState state, IngestionTask task) {
        return mergeWithTask(jsonNodeToMap(state.getConfigJson()), task);
    }

    private static final Set<String> POLICY_OVERRIDABLE_KEYS = Set.of(
        "primaryKeyColumn",
        "primaryKey",
        "pkColumn",
        "tieBreakerColumn",
        "primaryKeyColumns",
        "primaryKeyColumnType",
        "pkColumnType",
        "tieBreakerType",
        CONFIG_LOOKBACK_SECONDS_KEY,
        "watermarkLookbackSeconds",
        CONFIG_NUMERIC_LOOKBACK_KEY,
        "maxBatchSize",
        "keylessMaxBatchSize",
        "batchSize",
        "incrementalColumn",
        "cursorColumn",
        "watermarkColumn",
        "incrementalColumnType",
        "checkpointType",
        "incrementalType",
        "targetTable",
        "odsTable",
        "sourceTable",
        "table",
        "topic",
        "topicName"
    );

    private Map<String, Object> mergeWithTask(Map<String, Object> stateConfig, IngestionTask task) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (task != null) {
            merged.putAll(jsonNodeToMap(task.getSourceConfig()));
            Map<String, Object> syncCfg = jsonNodeToMap(task.getSyncConfig());
            projectIncrementalPolicyDefaults(merged, syncCfg.get("incrementalPolicy"));
            overlayConfigMap(merged, syncCfg, false);
        }
        if (stateConfig != null) {
            projectIncrementalPolicyDefaults(merged, stateConfig.get("incrementalPolicy"));
            overlayConfigMap(merged, stateConfig, true);
        }
        return merged;
    }

    private void projectIncrementalPolicyDefaults(Map<String, Object> target, Object rawPolicy) {
        if (!(rawPolicy instanceof Map<?, ?> policy)) {
            return;
        }
        List<String> keys = parseStringList(policy.get("keyColumns"));
        if (keys.size() == 1) {
            target.put("primaryKeyColumn", keys.get(0));
        }
        if (!keys.isEmpty()) {
            target.put("primaryKeyColumns", keys);
        }
        for (String key : List.of(CONFIG_LOOKBACK_SECONDS_KEY, CONFIG_NUMERIC_LOOKBACK_KEY, "maxBatchSize", "keylessMaxBatchSize", "batchSize")) {
            Object val = policy.get(key);
            if (hasNonBlankValue(val)) {
                target.put(key, val);
            }
        }
    }

    private void overlayConfigMap(Map<String, Object> target, Map<String, Object> source, boolean preserveExplicitSslNull) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (preserveExplicitSslNull && "sslEndpointIdentificationAlgorithm".equals(key)) {
                target.put(key, val);
                continue;
            }
            if (POLICY_OVERRIDABLE_KEYS.contains(key)) {
                if (hasNonBlankValue(val)) {
                    target.put(key, val);
                }
                continue;
            }
            if ("incrementalPolicy".equals(key)) {
                if (val != null) {
                    target.put(key, val);
                }
                continue;
            }
            target.put(key, val);
        }
    }

    private boolean hasNonBlankValue(Object val) {
        if (val == null) {
            return false;
        }
        if (val instanceof String text) {
            return StringUtils.hasText(text);
        }
        if (val instanceof java.util.Collection<?> col) {
            return !col.isEmpty();
        }
        if (val instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        return StringUtils.hasText(String.valueOf(val));
    }

    private String resolvePrimaryKeyColumn(Map<String, Object> cfg) {
        String direct = firstText(cfg, "primaryKeyColumn", "primaryKey", "pkColumn", "tieBreakerColumn");
        if (StringUtils.hasText(direct)) {
            return direct;
        }
        if (cfg != null && cfg.get("incrementalPolicy") instanceof Map<?, ?> policy) {
            List<String> keys = parseStringList(policy.get("keyColumns"));
            if (keys.size() == 1) {
                return keys.get(0);
            }
        }
        return null;
    }

    private boolean hasCompositePolicyKeysWithoutSinglePk(Map<String, Object> cfg) {
        if (cfg == null) {
            return false;
        }
        if (cfg.get("incrementalPolicy") instanceof Map<?, ?> policy) {
            return parseStringList(policy.get("keyColumns")).size() > 1;
        }
        return false;
    }

    private JdbcMetadataService.JdbcConnectionInfo resolveSourceJdbcInfo(UUID sourceDataSourceId, Map<String, Object> cfg) {
        if (sourceDataSourceId != null) {
            return sourceResolver.resolveJdbcInfo(sourceDataSourceId);
        }
        String jdbcUrl = firstText(cfg, "sourceJdbcUrl", "jdbcUrl");
        if (!StringUtils.hasText(jdbcUrl)) {
            throw new IllegalArgumentException("DB_MICRO_BATCH 缺少源数据源配置");
        }
        return new JdbcMetadataService.JdbcConnectionInfo(
            jdbcUrl,
            firstText(cfg, "sourceUsername", "username"),
            firstText(cfg, "sourcePassword", "password"),
            firstText(cfg, "driverClass", "driver"),
            firstText(cfg, "driverVersion"),
            Map.of()
        );
    }

    private Integer resolveColumnJdbcType(
        JdbcMetadataService.JdbcConnectionInfo sourceInfo,
        String sourceTable,
        String columnName
    ) {
        try {
            for (JdbcMetadataService.ColumnMeta col : jdbcMetadataService.getTableColumns(sourceInfo, sourceTable)) {
                if (col.name() != null && col.name().equalsIgnoreCase(columnName)) {
                    return col.jdbcType();
                }
            }
        } catch (Exception ignored) {
            // Fall back to type hint / heuristic parsing.
        }
        return null;
    }

    private void bindCheckpointParameter(
        PreparedStatement ps,
        int index,
        String value,
        String typeHint,
        Integer jdbcType
    ) throws Exception {
        String hint = typeHint == null ? "" : typeHint.trim().toUpperCase(Locale.ROOT);
        if ("TIMESTAMP".equals(hint) || "DATETIME".equals(hint) || "TIMESTAMPTZ".equals(hint)
            || (jdbcType != null && (jdbcType == Types.TIMESTAMP || jdbcType == Types.TIMESTAMP_WITH_TIMEZONE))) {
            ps.setTimestamp(index, parseTimestamp(value));
            return;
        }
        if ("DATE".equals(hint) || (jdbcType != null && jdbcType == Types.DATE)) {
            ps.setDate(index, Date.valueOf(LocalDate.parse(value.length() >= 10 ? value.substring(0, 10) : value)));
            return;
        }
        if ("NUMERIC".equals(hint) || "LONG".equals(hint) || "BIGINT".equals(hint) || "INTEGER".equals(hint)
            || (jdbcType != null && (jdbcType == Types.BIGINT || jdbcType == Types.INTEGER || jdbcType == Types.SMALLINT))) {
            try {
                ps.setLong(index, Long.parseLong(value));
                return;
            } catch (NumberFormatException ignored) {
                ps.setBigDecimal(index, new BigDecimal(value));
                return;
            }
        }
        if (jdbcType != null && (jdbcType == Types.NUMERIC || jdbcType == Types.DECIMAL || jdbcType == Types.DOUBLE || jdbcType == Types.FLOAT)) {
            ps.setBigDecimal(index, new BigDecimal(value));
            return;
        }
        // Heuristic fallback when JDBC metadata did not report type
        if (value.matches("^-?\\d+$")) {
            ps.setLong(index, Long.parseLong(value));
        } else if (value.matches("^-?\\d+\\.\\d+$")) {
            ps.setBigDecimal(index, new BigDecimal(value));
        } else if (value.matches("^\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}.*$")) {
            ps.setTimestamp(index, parseTimestamp(value));
        } else {
            ps.setString(index, value);
        }
    }

    private Timestamp parseTimestamp(String value) {
        try {
            return Timestamp.from(Instant.parse(value));
        } catch (Exception ignored) {
            try {
                return Timestamp.from(OffsetDateTime.parse(value).toInstant());
            } catch (Exception ignoredOffset) {
                try {
                    return Timestamp.valueOf(LocalDateTime.parse(value.replace(' ', 'T')));
                } catch (Exception ignoredLocal) {
                    return Timestamp.valueOf(value.replace('T', ' ').replace("Z", ""));
                }
            }
        }
    }

    private String formatCheckpointValue(Object val, int jdbcType) {
        if (val == null) {
            return null;
        }
        if (val instanceof Timestamp ts) {
            return ts.toInstant().toString();
        }
        if (val instanceof Instant instant) {
            return instant.toString();
        }
        if (val instanceof OffsetDateTime odt) {
            return odt.toInstant().toString();
        }
        if (val instanceof LocalDateTime ldt) {
            return ldt.toString();
        }
        if (val instanceof Date date) {
            return date.toLocalDate().toString();
        }
        if (val instanceof LocalDate ld) {
            return ld.toString();
        }
        return String.valueOf(val);
    }

    private Object normalizeCellValue(Object val) {
        if (val == null) {
            return null;
        }
        if (val instanceof OffsetDateTime odt) {
            return Timestamp.from(odt.toInstant());
        }
        if (val instanceof LocalDateTime ldt) {
            return Timestamp.valueOf(ldt);
        }
        if (val instanceof Timestamp || val instanceof Instant || val instanceof Integer || val instanceof Long
            || val instanceof Double || val instanceof BigDecimal || val instanceof Boolean || val instanceof String) {
            return val;
        }
        return String.valueOf(val);
    }

    private String computeRowHash(List<String> columnNames, List<Object> values) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            int size = Math.min(columnNames.size(), values.size());
            for (int i = 0; i < size; i++) {
                String name = columnNames.get(i);
                Object val = values.get(i);
                String encoded = formatRowHashValue(val);
                String part = name + "=" + (encoded == null ? "<null>" : encoded.length() + ":" + encoded) + ";";
                md.update(part.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception ex) {
            throw new IllegalStateException("无法计算无主键表行幂等哈希", ex);
        }
    }

    private String formatRowHashValue(Object val) {
        if (val == null) {
            return null;
        }
        if (val instanceof Timestamp ts) {
            return ts.toInstant().toString();
        }
        if (val instanceof Instant instant) {
            return instant.toString();
        }
        if (val instanceof BigDecimal bd) {
            return bd.stripTrailingZeros().toPlainString();
        }
        return String.valueOf(val);
    }

    private String mapJdbcTypeToPg(int jdbcType) {
        return switch (jdbcType) {
            case Types.BIGINT -> "BIGINT";
            case Types.INTEGER, Types.SMALLINT, Types.TINYINT -> "INTEGER";
            case Types.DOUBLE, Types.FLOAT, Types.REAL -> "DOUBLE PRECISION";
            case Types.NUMERIC, Types.DECIMAL -> "NUMERIC";
            case Types.BOOLEAN, Types.BIT -> "BOOLEAN";
            case Types.DATE -> "DATE";
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> "TIMESTAMPTZ";
            default -> "TEXT";
        };
    }

    private String formatOffsetCheckpoint(Map<Integer, Long> offsets) {
        if (offsets == null || offsets.isEmpty()) {
            return null;
        }
        return offsets.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(e -> "p" + e.getKey() + ":" + e.getValue())
            .collect(Collectors.joining(","));
    }

    private String resolveSourceTable(Map<String, Object> cfg, IngestionTask task) {
        String direct = firstText(cfg, "sourceTable", "table");
        if (StringUtils.hasText(direct)) {
            return direct;
        }
        if (task != null && task.getTableMapping() != null && task.getTableMapping().isArray() && !task.getTableMapping().isEmpty()) {
            String src = task.getTableMapping().get(0).path("source").asText(null);
            if (StringUtils.hasText(src)) {
                return src.trim();
            }
        }
        return null;
    }

    private String resolveTargetTable(Map<String, Object> cfg, IngestionTask task) {
        String direct = firstText(cfg, "targetTable", "odsTable");
        if (StringUtils.hasText(direct)) {
            return direct;
        }
        if (task != null && task.getTableMapping() != null && task.getTableMapping().isArray() && !task.getTableMapping().isEmpty()) {
            String tgt = task.getTableMapping().get(0).path("target").asText(null);
            if (StringUtils.hasText(tgt)) {
                return tgt.trim();
            }
        }
        if (task != null && task.getDestinationConfig() != null) {
            String table = task.getDestinationConfig().path("table").asText(null);
            if (StringUtils.hasText(table)) {
                return table.trim();
            }
        }
        return null;
    }

    private UUID resolveTargetDataSourceId(Map<String, Object> cfg, IngestionTask task) {
        UUID direct = parseUuid(firstText(cfg, "targetDataSourceId", "destinationDataSourceId"));
        if (direct != null) {
            return direct;
        }
        if (task != null && task.getDestinationConfig() != null) {
            for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
                UUID parsed = parseUuid(task.getDestinationConfig().path(key).asText(null));
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return null;
    }

    private String resolveIncrementalColumn(Map<String, Object> cfg, IngestionTask task) {
        String direct = firstText(cfg, "incrementalColumn", "cursorColumn", "watermarkColumn");
        if (StringUtils.hasText(direct)) {
            return direct;
        }
        if (task != null && task.getSyncConfig() != null) {
            String fromTask = task.getSyncConfig().path("incrementalColumn").asText(null);
            if (StringUtils.hasText(fromTask)) {
                return fromTask.trim();
            }
        }
        return null;
    }

    private RealtimeTaskStateDTO toDto(IngestionRealtimeState entity) {
        String taskName = entity.getTaskId() == null
            ? null
            : taskRepository.findById(entity.getTaskId()).map(IngestionTask::getName).orElse(null);
        return new RealtimeTaskStateDTO(
            entity.getId(),
            entity.getTaskId(),
            taskName,
            entity.getMode(),
            entity.getStatus(),
            entity.getIntervalSeconds(),
            entity.getCheckpointValue(),
            entity.getProcessedRows(),
            entity.getLastSyncAt(),
            entity.getLastError(),
            jsonNodeToMap(entity.getConfigJson()),
            entity.getUpdatedAt()
        );
    }

    private Map<String, Object> jsonNodeToMap(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return Map.of();
        }
        return objectMapper.convertValue(node, MAP_TYPE);
    }

    private String quoteQualifiedTable(String table, String jdbcUrl) {
        int dot = table.indexOf('.');
        if (dot > 0) {
            return quoteIdent(table.substring(0, dot), jdbcUrl) + "." + quoteIdent(table.substring(dot + 1), jdbcUrl);
        }
        return quoteIdent(table, jdbcUrl);
    }

    private String quoteIdent(String ident, String jdbcUrl) {
        if (isMySqlCompatibleJdbcUrl(jdbcUrl)) {
            return "`" + ident.replace("`", "``") + "`";
        }
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    private boolean isMySqlCompatibleJdbcUrl(String jdbcUrl) {
        if (!StringUtils.hasText(jdbcUrl)) {
            return false;
        }
        String lower = jdbcUrl.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("jdbc:mysql:") || lower.startsWith("jdbc:mariadb:");
    }

    private int clampInterval(Integer value) {
        if (value == null) {
            return DEFAULT_INTERVAL_SECONDS;
        }
        return Math.max(MIN_INTERVAL_SECONDS, Math.min(MAX_INTERVAL_SECONDS, value));
    }

    private int clampBatchSize(int value) {
        return Math.max(1, Math.min(maxBatchSize, value));
    }

    private int resolveKeylessHardLimit(Map<String, Object> cfg) {
        Object raw = cfg.get("keylessMaxBatchSize");
        if (!hasNonBlankValue(raw)) {
            raw = cfg.get("maxBatchSize");
        }
        if (!hasNonBlankValue(raw) && cfg.get("incrementalPolicy") instanceof Map<?, ?> policy) {
            raw = policy.get("keylessMaxBatchSize");
            if (!hasNonBlankValue(raw)) {
                raw = policy.get("maxBatchSize");
            }
        }
        if (!hasNonBlankValue(raw)) {
            return maxBatchSize;
        }
        int parsed = parsePositiveInt(raw, maxBatchSize);
        return Math.max(1, Math.min(MAX_CONFIGURABLE_KEYLESS_BATCH_SIZE, parsed));
    }

    private boolean isPostgreSqlJdbcUrl(String jdbcUrl) {
        return StringUtils.hasText(jdbcUrl)
            && jdbcUrl.trim().toLowerCase(Locale.ROOT).startsWith("jdbc:postgresql:");
    }

    private enum WatermarkKind {
        TIMESTAMP,
        DATE,
        NUMERIC,
        TEXT
    }

    private WatermarkKind classifyWatermarkKind(String value, String typeHint, Integer jdbcType) {
        String hint = typeHint == null ? "" : typeHint.trim().toUpperCase(Locale.ROOT);
        if ("TIMESTAMP".equals(hint) || "DATETIME".equals(hint) || "TIMESTAMPTZ".equals(hint)
            || (jdbcType != null && (jdbcType == Types.TIMESTAMP || jdbcType == Types.TIMESTAMP_WITH_TIMEZONE))) {
            return WatermarkKind.TIMESTAMP;
        }
        if ("DATE".equals(hint) || (jdbcType != null && jdbcType == Types.DATE)) {
            return WatermarkKind.DATE;
        }
        if ("NUMERIC".equals(hint) || "NUMBER".equals(hint) || "DECIMAL".equals(hint)
            || "LONG".equals(hint) || "BIGINT".equals(hint) || "INTEGER".equals(hint) || "INT".equals(hint)
            || (jdbcType != null && (jdbcType == Types.BIGINT || jdbcType == Types.INTEGER || jdbcType == Types.SMALLINT
                || jdbcType == Types.TINYINT || jdbcType == Types.NUMERIC || jdbcType == Types.DECIMAL
                || jdbcType == Types.DOUBLE || jdbcType == Types.FLOAT || jdbcType == Types.REAL))) {
            return WatermarkKind.NUMERIC;
        }
        if (StringUtils.hasText(value)) {
            String trimmed = value.trim();
            if (trimmed.matches("^-?\\d+(\\.\\d+)?$")) {
                return WatermarkKind.NUMERIC;
            }
            if (trimmed.matches("^\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}.*$")) {
                return WatermarkKind.TIMESTAMP;
            }
            if (trimmed.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
                return WatermarkKind.DATE;
            }
        }
        return WatermarkKind.TEXT;
    }

    private String computePkLowerBound(
        String checkpoint,
        Map<String, Object> cfg,
        String typeHint,
        Integer jdbcType
    ) {
        if (!StringUtils.hasText(checkpoint)) {
            return checkpoint;
        }
        String cp = checkpoint.trim();
        WatermarkKind kind = classifyWatermarkKind(cp, typeHint, jdbcType);
        if (kind == WatermarkKind.TIMESTAMP) {
            long lookbackSeconds = resolveLookbackSeconds(cfg, DEFAULT_TIMESTAMP_LOOKBACK_SECONDS);
            return lookbackSeconds <= 0L ? cp : subtractTimestampSeconds(cp, lookbackSeconds);
        }
        if (kind == WatermarkKind.DATE) {
            long lookbackSeconds = resolveLookbackSeconds(cfg, 0L);
            long days = lookbackSeconds / 86_400L;
            if (days <= 0L) {
                return cp;
            }
            try {
                LocalDate date = LocalDate.parse(cp.length() >= 10 ? cp.substring(0, 10) : cp);
                return date.minusDays(days).toString();
            } catch (Exception ignored) {
                return cp;
            }
        }
        if (kind == WatermarkKind.NUMERIC) {
            BigDecimal numericLookback = resolveNumericLookback(cfg);
            if (numericLookback == null || numericLookback.signum() <= 0) {
                return cp;
            }
            try {
                return new BigDecimal(cp).subtract(numericLookback).toPlainString();
            } catch (Exception ignored) {
                return cp;
            }
        }
        return cp;
    }

    private long resolveLookbackSeconds(Map<String, Object> cfg, long defaultSeconds) {
        Object raw = cfg.get(CONFIG_LOOKBACK_SECONDS_KEY);
        if (!hasNonBlankValue(raw)) {
            raw = cfg.get("watermarkLookbackSeconds");
        }
        if (!hasNonBlankValue(raw) && cfg.get("incrementalPolicy") instanceof Map<?, ?> policy) {
            raw = policy.get(CONFIG_LOOKBACK_SECONDS_KEY);
        }
        if (!hasNonBlankValue(raw)) {
            return defaultSeconds;
        }
        long parsed = parseNonNegativeLong(raw, defaultSeconds);
        return Math.min(MAX_LOOKBACK_SECONDS, parsed);
    }

    private BigDecimal resolveNumericLookback(Map<String, Object> cfg) {
        Object raw = cfg.get(CONFIG_NUMERIC_LOOKBACK_KEY);
        if (!hasNonBlankValue(raw) && cfg.get("incrementalPolicy") instanceof Map<?, ?> policy) {
            raw = policy.get(CONFIG_NUMERIC_LOOKBACK_KEY);
        }
        if (!hasNonBlankValue(raw)) {
            return null;
        }
        try {
            BigDecimal parsed = new BigDecimal(String.valueOf(raw).trim());
            return parsed.signum() > 0 ? parsed : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String subtractTimestampSeconds(String value, long lookbackSeconds) {
        if (lookbackSeconds <= 0L) {
            return value;
        }
        try {
            return Instant.parse(value).minusSeconds(lookbackSeconds).toString();
        } catch (Exception ignoredInstant) {
            try {
                return OffsetDateTime.parse(value).minusSeconds(lookbackSeconds).toInstant().toString();
            } catch (Exception ignoredOffset) {
                try {
                    return LocalDateTime.parse(value.replace(' ', 'T')).minusSeconds(lookbackSeconds).toString();
                } catch (Exception ignoredLocal) {
                    try {
                        return parseTimestamp(value).toInstant().minusSeconds(lookbackSeconds).toString();
                    } catch (Exception ignoredAll) {
                        return value;
                    }
                }
            }
        }
    }

    private boolean sameWatermark(String left, String right, String typeHint, Integer jdbcType) {
        return compareWatermarks(left, right, typeHint, jdbcType) == 0;
    }

    private String maxWatermark(String existing, String candidate, String typeHint, Integer jdbcType) {
        if (!StringUtils.hasText(existing)) {
            return candidate;
        }
        if (!StringUtils.hasText(candidate)) {
            return existing;
        }
        return compareWatermarks(candidate, existing, typeHint, jdbcType) >= 0 ? candidate : existing;
    }

    private int compareWatermarks(String a, String b, String typeHint, Integer jdbcType) {
        if (Objects.equals(a, b)) {
            return 0;
        }
        if (a == null) {
            return -1;
        }
        if (b == null) {
            return 1;
        }
        String left = a.trim();
        String right = b.trim();
        if (left.equals(right)) {
            return 0;
        }
        WatermarkKind kind = classifyWatermarkKind(left, typeHint, jdbcType);
        try {
            return switch (kind) {
                case TIMESTAMP -> parseTimestamp(left).toInstant().compareTo(parseTimestamp(right).toInstant());
                case DATE -> LocalDate.parse(left.length() >= 10 ? left.substring(0, 10) : left)
                    .compareTo(LocalDate.parse(right.length() >= 10 ? right.substring(0, 10) : right));
                case NUMERIC -> new BigDecimal(left).compareTo(new BigDecimal(right));
                case TEXT -> left.compareTo(right);
            };
        } catch (Exception ignored) {
            return left.compareTo(right);
        }
    }

    private long parseNonNegativeLong(Object val, long fallback) {
        if (val == null) {
            return fallback;
        }
        try {
            long parsed = val instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(val).trim());
            return parsed >= 0L ? parsed : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static final class FatalRealtimeBatchException extends RuntimeException {

        private FatalRealtimeBatchException(String message) {
            super(message);
        }
    }

    private int parsePositiveInt(Object val, int fallback) {
        if (val == null) {
            return fallback;
        }
        try {
            int parsed = val instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(val).trim());
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private UUID parseUuid(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private String firstText(Map<String, Object> map, String... keys) {
        if (map == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null && StringUtils.hasText(String.valueOf(val))) {
                return String.valueOf(val).trim();
            }
        }
        return null;
    }

    private String sanitizeError(String msg) {
        if (!StringUtils.hasText(msg)) {
            return "实时微批执行失败";
        }
        return IngestionSensitiveConfigSupport.sanitizeText(msg);
    }

    private String truncate(String val, int maxLen) {
        if (val == null || val.length() <= maxLen) {
            return val;
        }
        return val.substring(0, maxLen);
    }

    private List<String> parseStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof java.util.Collection<?> list) {
            for (Object item : list) {
                if (item != null && StringUtils.hasText(String.valueOf(item))) {
                    out.add(String.valueOf(item).trim());
                }
            }
        } else if (raw instanceof String text && StringUtils.hasText(text)) {
            for (String part : text.split("[,;]")) {
                if (StringUtils.hasText(part)) {
                    out.add(part.trim());
                }
            }
        }
        return out;
    }
}
