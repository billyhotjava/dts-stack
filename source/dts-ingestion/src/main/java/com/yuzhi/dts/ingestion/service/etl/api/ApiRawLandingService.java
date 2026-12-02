package com.yuzhi.dts.ingestion.service.etl.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class ApiRawLandingService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final String CHECKPOINT_TABLE = "dts_api_ingestion_checkpoint";
    // The built-in OPM login selects its account and application in the URL, with no login body.
    private static final Pattern OPM_LOGIN_SCOPE = Pattern.compile(
        "/nccloud/opm/accesstoken\\?grant_type=client_credentials&client_id=[A-Za-z0-9._~-]+&biz_center=[A-Za-z0-9._~-]+&client_secret=&signature="
    );

    private record SnapshotScope(String current, String legacyFull, String legacyOpm) {
        boolean matches(String stored) {
            return stored != null && (stored.equals(current) || stored.equals(legacyFull) || stored.equals(legacyOpm));
        }
    }

    private final JdbcMetadataService metadataService;
    private final IngestionSourceResolver sourceResolver;
    private final ObjectMapper objectMapper;
    private final CursorTracker cursorTracker = new CursorTracker();
    private final ApiProperties apiProperties;
    private final com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard modelTargets;
    private final org.springframework.jdbc.core.JdbcTemplate executionLedger;

    public ApiRawLandingService(JdbcMetadataService metadataService, ObjectMapper objectMapper) {
        this(metadataService, null, objectMapper, new ApiProperties());
    }

    public ApiRawLandingService(JdbcMetadataService metadataService, ObjectMapper objectMapper, ApiProperties apiProperties) {
        this(metadataService, null, objectMapper, apiProperties);
    }

    public ApiRawLandingService(
        JdbcMetadataService metadataService,
        IngestionSourceResolver sourceResolver,
        ObjectMapper objectMapper,
        ApiProperties apiProperties
    ) {
        this(metadataService, sourceResolver, objectMapper, apiProperties, null);
    }

    public ApiRawLandingService(JdbcMetadataService metadataService, IngestionSourceResolver sourceResolver,
        ObjectMapper objectMapper, ApiProperties apiProperties, com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard modelTargets) {
        this(metadataService, sourceResolver, objectMapper, apiProperties, modelTargets, null);
    }

    @Autowired
    public ApiRawLandingService(JdbcMetadataService metadataService, IngestionSourceResolver sourceResolver,
        ObjectMapper objectMapper, ApiProperties apiProperties, com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard modelTargets,
        org.springframework.jdbc.core.JdbcTemplate executionLedger) {
        this.executionLedger = executionLedger;
        this.modelTargets = modelTargets;
        this.metadataService = metadataService;
        this.sourceResolver = sourceResolver;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        this.apiProperties = apiProperties == null ? new ApiProperties() : apiProperties;
    }

    public LandingResult land(
        ExecutionPlan plan,
        IngestionTask task,
        IngestionExecution execution,
        List<ApiHttpEngine.ApiHttpResult> pages
    ) {
        try (LandingSession session = openSession(plan, task, execution, new ApiExecutionWorkers.Control(), loadCheckpoints(plan, task))) {
            for (ApiHttpEngine.ApiHttpResult page : pages) session.accept(page);
            return session.publish(result -> {});
        } catch (Exception failure) {
            throw new IllegalStateException("API落库会话失败", failure);
        }
    }

    LandingSession openSession(ExecutionPlan plan, IngestionTask task, IngestionExecution execution,
        ApiExecutionWorkers.Control control, Map<String, String> checkpoints) throws Exception {
        ApiBatchCommitReceipt.requireIdentity(task, execution);
        Map<String, Object> planPayload = safeMap(plan.payload());
        Map<String, Object> sourceConfig = safeMap(planPayload.get("sourceConfig"));
        Map<String, ResourceConfig> resources = resolveResources(sourceConfig, planPayload);
        validateUpsertResources(resources);
        ApiSnapshotConfig snapshot = ApiSnapshotConfig.resolve(
            sanitizeSourceConfigForSnapshotCheck(sourceConfig),
            firstText(planPayload, "syncMode")
        );
        if (snapshot != null && (isCursorCheckpoint(plan) || isBackfill(execution) || ModelTargetGuard.isBound(task))) {
            throw new IllegalArgumentException("API 快照替换仅用于非回补的独占 ODS 表");
        }
        LandingSession session = new LandingSession(plan, task, execution, control, sourceConfig, resources, checkpoints,
            snapshot, metadataService.openConnection(targetInfo(task)));
        try {
            session.claim();
            return session;
        } catch (Exception failure) {
            try {
                session.close();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    public enum CommitState { COMMITTED, NOT_COMMITTED, UNKNOWN }
    public record CommitObservation(CommitState state, ApiIngestionResult result) {}

    /** A target transaction lock drains the original publication before absence can be trusted. */
    public CommitObservation observeCommit(IngestionTask task, IngestionExecution execution) throws Exception {
        ApiBatchCommitReceipt.requireIdentity(task, execution);
        try (Connection connection = metadataService.openConnection(targetInfo(task))) {
            connection.setAutoCommit(false);
            try {
                if (!ApiBatchCommitReceipt.tryLease(connection, task, execution))
                    return new CommitObservation(CommitState.UNKNOWN, null);
                connection.rollback(); // Reset any pre-lease snapshot while retaining the session advisory lease.
                ApiIngestionResult result = ApiBatchCommitReceipt.read(connection, objectMapper, task, execution);
                return new CommitObservation(result == null ? CommitState.NOT_COMMITTED : CommitState.COMMITTED, result);
            } finally {
                connection.rollback();
            }
        }
    }

    /** One connection owns an isolated PostgreSQL temporary table; HTTP runs between page transactions. */
    final class LandingSession implements AutoCloseable {
        private final Connection connection;
        private final ExecutionPlan plan;
        private final IngestionTask task;
        private final IngestionExecution execution;
        private final ApiExecutionWorkers.Control control;
        private final Map<String, Object> sourceConfig;
        private final Map<String, ResourceConfig> configured;
        private final boolean hasUpsertResource;
        private final ApiSnapshotConfig snapshot;
        private final Map<String, ResourceConfig> seen = new LinkedHashMap<>();
        private final Map<String, String> cursors = new LinkedHashMap<>();
        private final Map<String, String> originalCursors;
        private final ApiPageStatistics statistics = new ApiPageStatistics();
        private final String stage = "dts_api_stage_" + UUID.randomUUID().toString().replace("-", "");
        private boolean initialized;
        private boolean published;
        private long bytes;
        private long snapshotRows;
        private SnapshotScope snapshotScope;

        private LandingSession(ExecutionPlan plan, IngestionTask task, IngestionExecution execution,
            ApiExecutionWorkers.Control control, Map<String, Object> sourceConfig,
            Map<String, ResourceConfig> configured, Map<String, String> checkpoints, ApiSnapshotConfig snapshot, Connection connection) {
            this.connection = connection;
            this.plan = plan;
            this.task = task;
            this.execution = execution;
            this.control = control;
            this.sourceConfig = sourceConfig;
            this.configured = configured;
            this.hasUpsertResource = configured != null && configured.values().stream().anyMatch(ResourceConfig::isUpsert);
            this.snapshot = snapshot;
            this.originalCursors = checkpoints;
            cursors.putAll(checkpoints);
        }

        private void claim() throws Exception {
            if (snapshot != null) {
                connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            }
            if (!ApiBatchCommitReceipt.tryLease(connection, task, execution))
                throw new ApiCommitUnconfirmedException("原API执行仍有目标会话，需先核对原执行结果", null);
            requireRunning();
        }

        private void requireRunning() {
            control.checkRunning();
            if (executionLedger == null) return; // Detached parser/landing constructors have no native execution ledger.
            String status = executionLedger.queryForObject(
                "select status from ingestion_execution where id=? and task_id=?", String.class, execution.getId(), task.getId());
            if ("cancel_requested".equalsIgnoreCase(status) || "cancelled".equalsIgnoreCase(status))
                throw new ApiHttpException("API_RUNTIME_CANCELLED", "API执行已请求取消", null, 0);
            if (!"running".equalsIgnoreCase(status))
                throw new IllegalStateException("API_EXECUTION_NOT_RUNNING");
        }

        void accept(ApiHttpEngine.ApiHttpResult page) {
            requireRunning();
            bytes += page.body() == null ? 0L : page.body().length;
            if (bytes > apiProperties.getLanding().getMaxStageBytes().toBytes())
                throw new ApiHttpException("API_RUNTIME_STAGE_LIMIT", "API 本次采集量超过暂存上限，请缩小采集范围", null, 0);
            String resourceId = page.resourceId();
            ResourceConfig resource = configured.getOrDefault(resourceId, ResourceConfig.fallback(resourceId, tablePrefix()));
            if (snapshot != null) {
                if (snapshot.paginated()) {
                    if (page.statusCode() != 200 || page.uri() == null || !snapshot.resourceId().equals(resourceId)) {
                        throw snapshotFailure("API_SNAPSHOT_INCOMPLETE", "API 分页快照响应无效或资源不匹配");
                    }
                    if (page.records() == null || page.records().stream().anyMatch(record -> record == null || !record.isObject())) {
                        throw snapshotFailure("API_SNAPSHOT_INVALID_RECORD", "API 快照的每条记录必须是 JSON 对象");
                    }
                } else {
                    if (initialized || page.pageNo() != 1 || page.statusCode() != 200 || page.uri() == null
                        || !snapshot.resourceId().equals(resourceId)) {
                        throw snapshotFailure("API_SNAPSHOT_INCOMPLETE", "API 快照必须且只能收到已配置资源的一页完整响应");
                    }
                    if (page.records() == null || page.records().stream().anyMatch(record -> record == null || !record.isObject())) {
                        throw snapshotFailure("API_SNAPSHOT_INVALID_RECORD", "API 快照的每条记录必须是 JSON 对象");
                    }
                    snapshotRows = page.records().size();
                    if (page.declaredTotal() == null || page.declaredTotal() != snapshotRows) {
                        throw snapshotFailure("API_SNAPSHOT_INCOMPLETE", "API 快照实际行数与源端总条数不一致");
                    }
                    if (snapshotRows == 0 && !snapshot.allowEmpty()) {
                        throw snapshotFailure("API_SNAPSHOT_EMPTY_REJECTED", "当前任务禁止用空快照覆盖旧数据");
                    }
                }
            }
            try {
                if (!initialized) {
                    createStage(true);
                    initialized = true;
                }
                ResourceConfig staged = new ResourceConfig(
                    resourceId,
                    "pg_temp." + stage,
                    resource.cursor(),
                    resource.writeMode(),
                    resource.businessKeyFields()
                );
                boolean preserveDuplicates = snapshot != null && !snapshot.paginated();
                long stagedRows = insertResourceRecords(connection, staged, sourceConfig, task, execution, page, preserveDuplicates);
                if (snapshot != null) {
                    if (snapshot.paginated()) {
                        snapshotRows += stagedRows;
                        if (snapshotScope == null) {
                            snapshotScope = snapshotScope(page);
                        }
                    } else {
                        if (stagedRows != snapshotRows) {
                            throw snapshotFailure("API_SNAPSHOT_ROW_LOSS", "API 快照暂存行数与源端总条数不一致");
                        }
                        snapshotScope = snapshotScope(page);
                    }
                }
                String candidate = cursorTracker.advance(page.records(), resource.cursor());
                String maximum = cursorTracker.maximum(cursors.get(resourceId), candidate, resource.cursor());
                if (maximum != null) cursors.put(resourceId, maximum);
                control.checkRunning();
                connection.commit();
                seen.put(resourceId, resource);
                statistics.accept(page);
            } catch (Exception failure) {
                rollback(connection, failure);
                throw new IllegalStateException("API 分页暂存失败: " + resourceId, failure);
            }
        }

        private void createStage(boolean uniqueHashes) throws java.sql.SQLException {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.setQueryTimeout(queryTimeoutSeconds());
                String businessKeyDdl = hasUpsertResource
                    ? ", _dts_business_key TEXT, UNIQUE (_dts_source_resource, _dts_business_key)"
                    : "";
                statement.execute("CREATE TEMPORARY TABLE " + quoteIdentifier(stage)
                    + " (_dts_raw_record JSONB NOT NULL, _dts_source_system TEXT, _dts_source_resource TEXT NOT NULL,"
                    + " _dts_endpoint TEXT, _dts_import_time TIMESTAMPTZ, _dts_batch_id TEXT, _dts_execution_id TEXT,"
                    + " _dts_task_id TEXT, _dts_page_no INTEGER, _dts_record_no INTEGER, _dts_cursor_value TEXT,"
                    + " _dts_record_hash TEXT NOT NULL"
                    + (uniqueHashes ? ", UNIQUE (_dts_source_resource, _dts_record_hash)" : "")
                    + businessKeyDdl + ") ON COMMIT PRESERVE ROWS");
            }
        }

        ApiSnapshotBodyReader snapshotReader() {
            if (snapshot == null || snapshot.paginated()) {
                return null;
            }
            return ApiSnapshotBodyReader.forSnapshot(snapshot);
        }

        ApiSnapshotBodyReader.Counts stageSnapshot(ApiSnapshotBodyReader reader, ApiHttpEngine.ApiHttpResult page,
            java.io.InputStream body, int maxResponseBytes) throws java.io.IOException {
            requireRunning();
            if (initialized || page.statusCode() != 200 || page.pageNo() != 1 || !snapshot.resourceId().equals(page.resourceId())) {
                throw snapshotFailure("API_SNAPSHOT_INCOMPLETE", "API 快照必须且只能收到已配置资源的一页完整响应");
            }
            ResourceConfig resource = configured.get(page.resourceId());
            String qualifiedStage = "pg_temp." + quoteIdentifier(stage);
            int batchSize = Math.max(1, apiProperties.getLanding().getBatchSize());
            try {
                createStage(false);
                ApiSnapshotBodyReader.Counts counts;
                try (PreparedStatement insert = connection.prepareStatement(insertSql(new TableId("pg_temp", stage), false))) {
                    insert.setQueryTimeout(queryTimeoutSeconds());
                    counts = reader.read(body, maxResponseBytes, apiProperties.getLanding().getMaxStageBytes().toBytes(), page.attempts(),
                        (row, number) -> {
                            control.checkRunning();
                            bindInsert(insert, resource, sourceConfig, task, execution, page, row, number, recordHash(row));
                            insert.addBatch();
                            if (number % batchSize == 0) {
                                requireRunning();
                                verifyBatch(insert, batchSize);
                            }
                        });
                    int tail = (int) (counts.rows() % batchSize);
                    if (tail > 0) verifyBatch(insert, tail);
                }
                if (counts.rows() == 0 && !snapshot.allowEmpty()) {
                    throw snapshotFailure("API_SNAPSHOT_EMPTY_REJECTED", "当前任务禁止用空快照覆盖旧数据");
                }
                // Number duplicate hashes in PostgreSQL, keeping the same #2, #3... identities across JDBC batches.
                try (Statement duplicates = connection.createStatement()) {
                    duplicates.setQueryTimeout(queryTimeoutSeconds());
                    duplicates.executeUpdate("WITH numbered AS (SELECT _dts_record_no, row_number() OVER "
                        + "(PARTITION BY _dts_record_hash ORDER BY _dts_record_no) AS occurrence FROM " + qualifiedStage
                        + ") UPDATE " + qualifiedStage + " AS staged SET _dts_record_hash = staged._dts_record_hash || '#' || numbered.occurrence "
                        + "FROM numbered WHERE numbered.occurrence > 1 AND numbered._dts_record_no = staged._dts_record_no");
                }
                snapshotScope = snapshotScope(page);
                requireRunning();
                connection.commit();
                initialized = true;
                snapshotRows = counts.rows();
                bytes = counts.bytes();
                seen.put(page.resourceId(), resource);
                statistics.accept(page, snapshotRows, bytes);
                return counts;
            } catch (Exception failure) {
                boolean rolledBack = rollback(connection, failure);
                if (rolledBack && failure instanceof java.io.IOException networkFailure) throw networkFailure;
                if (failure instanceof RuntimeException runtimeFailure) throw runtimeFailure;
                throw new IllegalStateException("API 快照暂存失败: " + resource.resourceId(), failure);
            }
        }

        private void verifyBatch(PreparedStatement statement, int expected) throws java.sql.SQLException {
            if (affectedRows(statement.executeBatch()) != expected) {
                throw snapshotFailure("API_SNAPSHOT_ROW_LOSS", "API 快照暂存行数与源端总条数不一致");
            }
        }

        LandingResult publish(java.util.function.Consumer<ApiIngestionResult> captureLineage) {
            requireRunning();
            if (!initialized) {
                if (snapshot != null) {
                    throw snapshotFailure("API_SNAPSHOT_INCOMPLETE", "API 快照缺少响应");
                }
                return new LandingResult(0L, List.of(), Map.of());
            }
            long written = 0L;
            Map<String, Object> metrics = new LinkedHashMap<>();
            boolean commitStarted = false;
            try {
                if (!ApiBatchCommitReceipt.tryLock(connection, task, execution))
                    throw new ApiCommitUnconfirmedException("原API批次仍在提交，需先核对原批次回执", null);
                ApiBatchCommitReceipt.ensure(connection);
                if (ApiBatchCommitReceipt.read(connection, objectMapper, task, execution) != null)
                    throw new ApiCommitUnconfirmedException("原API批次已提交，需恢复原执行记录", null);
                ensureCheckpointTable(connection);
                if (isCursorCheckpoint(plan) && !isBackfill(execution)) {
                    try (PreparedStatement lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                        lock.setQueryTimeout(queryTimeoutSeconds());
                        lock.setString(1, "dts-api-checkpoint:" + task.getId());
                        lock.execute();
                    }
                    try (PreparedStatement check = connection.prepareStatement(
                        "SELECT cursor_value FROM " + CHECKPOINT_TABLE + " WHERE task_id=? AND resource_id=?")) {
                        check.setQueryTimeout(queryTimeoutSeconds());
                        for (String resource : seen.keySet()) {
                            check.setLong(1, task.getId());
                            check.setString(2, resource);
                            try (ResultSet result = check.executeQuery()) {
                                String current = result.next() ? result.getString(1) : null;
                                if (!java.util.Objects.equals(current, originalCursors.get(resource)))
                                    throw new ApiHttpException("API_RUNTIME_CHECKPOINT_CHANGED", "API 游标已被其他执行推进，请重新采集", null, 0);
                            }
                        }
                    }
                }
                String baseColumns = "_dts_raw_record, _dts_source_system, _dts_source_resource, _dts_endpoint, _dts_import_time,"
                    + " _dts_batch_id, _dts_execution_id, _dts_page_no, _dts_record_no, _dts_cursor_value, _dts_record_hash";
                boolean boundTarget = com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.isBound(task);
                boolean includeTaskId = !boundTarget || modelTargetDeclaresColumn(task, "_dts_task_id");
                String columns = includeTaskId ? baseColumns + ", _dts_task_id" : baseColumns;
                for (ResourceConfig resource : seen.values()) {
                    control.checkRunning();
                    TableId target = TableId.parse(resource.targetTable());
                    String effectiveSchema = resolveEffectiveSchema(connection, target.schema());
                    if (snapshot != null) {
                        TableId snapshotTarget = new TableId(effectiveSchema, target.table());
                        written += snapshot.paginated()
                            ? replacePaginatedSnapshot(resource, snapshotTarget, columns, includeTaskId, metrics)
                            : replaceSnapshot(resource, snapshotTarget, columns, metrics);
                        continue;
                    }
                    boolean upsertResource = resource.isUpsert();
                    if (boundTarget) {
                        if (modelTargets == null) throw new IllegalStateException("MODEL_INGESTION_TARGET_VALIDATOR_UNAVAILABLE");
                        modelTargets.validate(task, connection, effectiveSchema, target.table(), modelWriteColumns(includeTaskId, upsertResource));
                    } else {
                        com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.UnboundTargetPolicy policy = modelTargets != null
                            ? modelTargets.checkUnboundTarget(task, connection, effectiveSchema, target.table())
                            : new com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.UnboundTargetPolicy(true, true, true);
                        boolean tableAlreadyExists = physicalTableExists(connection, effectiveSchema, target.table());
                        if (!tableAlreadyExists || policy.structureMutationAllowed()) {
                            ensureLandingTable(connection, resource.targetTable());
                            if (upsertResource) {
                                ensureBusinessKeyColumnAndIndex(connection, resource.targetTable());
                            }
                        }
                    }
                    if (upsertResource) {
                        String upsertColumns = columns + ", _dts_business_key";
                        String upsertSet = "_dts_raw_record = EXCLUDED._dts_raw_record, _dts_source_system = EXCLUDED._dts_source_system,"
                            + " _dts_endpoint = EXCLUDED._dts_endpoint, _dts_import_time = EXCLUDED._dts_import_time,"
                            + " _dts_batch_id = EXCLUDED._dts_batch_id, _dts_execution_id = EXCLUDED._dts_execution_id,"
                            + " _dts_page_no = EXCLUDED._dts_page_no, _dts_record_no = EXCLUDED._dts_record_no,"
                            + " _dts_cursor_value = EXCLUDED._dts_cursor_value, _dts_record_hash = EXCLUDED._dts_record_hash"
                            + (includeTaskId ? ", _dts_task_id = EXCLUDED._dts_task_id" : "");
                        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO " + target.qualifiedName()
                            + " (" + upsertColumns + ") SELECT " + upsertColumns + " FROM pg_temp." + quoteIdentifier(stage)
                            + " WHERE _dts_source_resource = ? ON CONFLICT (_dts_source_resource, _dts_business_key) DO UPDATE SET "
                            + upsertSet)) {
                            statement.setQueryTimeout(queryTimeoutSeconds());
                            statement.setString(1, resource.resourceId());
                            long affected = statement.executeLargeUpdate();
                            written += affected;
                            metrics.put(resource.resourceId() + ".rowsWritten", affected);
                            metrics.put(resource.resourceId() + ".writeMode", "upsert");
                            metrics.put(resource.resourceId() + ".businessKeyFields", resource.businessKeyFields());
                        }
                    } else {
                        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO " + target.qualifiedName()
                            + " (" + columns + ") SELECT " + columns + " FROM pg_temp." + quoteIdentifier(stage)
                            + " WHERE _dts_source_resource = ? ON CONFLICT (_dts_source_resource, _dts_record_hash) DO NOTHING")) {
                            statement.setQueryTimeout(queryTimeoutSeconds());
                            statement.setString(1, resource.resourceId());
                            long affected = statement.executeLargeUpdate();
                            written += affected;
                            metrics.put(resource.resourceId() + ".rowsWritten", affected);
                        }
                    }
                    writeCheckpointIfNeeded(connection, plan, task, execution, resource, cursors.get(resource.resourceId()));
                }
                metrics.putAll(statistics.metrics());
                metrics.put("engine", plan.engine());
                metrics.put("taskId", task.getId());
                metrics.put("executionId", execution.getId());
                metrics.put("rowsWritten", written);
                captureLineage.accept(ApiIngestionResult.success(statistics.rowsRead(), written, metrics));
                ApiBatchCommitReceipt.write(connection, objectMapper, task, execution,
                    statistics.rowsRead(), written, metrics);
                // A timeout before this point rolls back; once commit starts its actual result wins.
                requireRunning();
                control.beginCommit();
                commitStarted = true;
                connection.commit();
                published = true;
                return new LandingResult(written, List.of(), metrics);
            } catch (Exception failure) {
                boolean rolledBack = rollback(connection, failure);
                if (failure instanceof ApiCommitUnconfirmedException unconfirmed) throw unconfirmed;
                if (commitStarted || !rolledBack)
                    throw new ApiCommitUnconfirmedException("API 数据提交结果待原批次回执确认", failure);
                throw new IllegalStateException("API 批次发布失败", failure);
            }
        }

        private SnapshotScope snapshotScope(ApiHttpEngine.ApiHttpResult page) throws Exception {
            Map<String, Object> scope = new LinkedHashMap<>();
            scope.put("sourceDataSourceId", task.getSourceDataSourceId());
            scope.put("baseUrl", sourceConfig.get("baseUrl"));
            scope.put("endpoint", snapshot != null && snapshot.paginated() ? safeEndpoint(page.uri()) : page.uri().toASCIIString());
            for (String key : List.of("path", "method", "query", "bodyTemplate", "recordPath", "responsePolicy")) {
                scope.put(key, snapshot.resource().get(key));
            }
            scope.put("headers", snapshotHeaders(sourceConfig.get("defaultHeaders")));
            scope.put("resourceHeaders", snapshotHeaders(snapshot.resource().get("headers")));
            scope.put("authProvider", sourceConfig.get("authProvider"));
            Map<String, Object> auth = new LinkedHashMap<>(safeMap(sourceConfig.get("auth")));
            String login = firstText(auth, "loginUrl");
            if (login != null) {
                auth.put("loginUrl", login.replaceAll("(?i)([?&](?:signature|client_secret)=)[^&]*", "$1"));
            }
            String full = digestScope(scope, auth);
            Map<String, Object> reducedAuth = snapshotAuth(auth);
            boolean opm = "jwtLogin".equalsIgnoreCase(firstText(auth, "provider"))
                && OPM_LOGIN_SCOPE.matcher(String.valueOf(auth.get("loginUrl"))).matches()
                && firstText(auth, "loginBodyTemplate") == null
                && safeMap(auth.get("config")).isEmpty()
                && List.of("data.access_token", "$.data.access_token").contains(String.valueOf(auth.get("tokenPath")));
            if (opm) {
                String reduced = digestScope(scope, reducedAuth);
                return new SnapshotScope("v3:" + reduced, full, reduced);
            }
            // Unversioned receipts may use either historical algorithm. A reduced JWT hash cannot
            // prove the prior login body (e.g. tenant). Only accept a distinguishable full hash.
            String provider = firstText(auth, "provider");
            if (provider == null) provider = firstText(sourceConfig, "authProvider");
            boolean acceptFull = !auth.equals(reducedAuth) || provider == null || "none".equalsIgnoreCase(provider);
            return new SnapshotScope("v3:" + full, acceptFull ? full : null, null);
        }

        private String digestScope(Map<String, Object> scope, Map<String, Object> auth) throws Exception {
            scope.put("auth", auth);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(objectMapper.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(scope)));
        }

        private Map<String, Object> snapshotAuth(Map<String, Object> value) {
            // Reproduce the unversioned 502f0a58f fingerprint for known OPM client_credentials receipts.
            Map<String, Object> auth = new LinkedHashMap<>(value);
            auth.keySet().removeIf(key ->
                "expiresInPath".equalsIgnoreCase(key)
                    || "loginContentType".equalsIgnoreCase(key)
                    || "loginMethod".equalsIgnoreCase(key)
                    || "loginBodyTemplate".equalsIgnoreCase(key)
                    || "tokenPath".equalsIgnoreCase(key)
                    || "tokenPlacement".equalsIgnoreCase(key)
                    || "tokenHeaderName".equalsIgnoreCase(key)
                    || "secretRefs".equalsIgnoreCase(key)
                    || key.endsWith("Ref")
            );
            return auth;
        }

        private Map<String, Object> snapshotHeaders(Object value) {
            Map<String, Object> headers = safeMap(value);
            headers.keySet().removeIf(key -> "signature".equalsIgnoreCase(key) || "Idempotency-Key".equalsIgnoreCase(key));
            return headers;
        }

        private long replaceSnapshot(ResourceConfig resource, TableId target, String columns, Map<String, Object> metrics)
            throws Exception {
            if (modelTargets == null) {
                throw snapshotFailure("API_SNAPSHOT_TARGET_UNVERIFIED", "无法验证 API 快照目标表");
            }
            ModelTargetGuard.UnboundTargetPolicy policy = modelTargets.checkUnboundTarget(task, connection, target.schema(), target.table());
            if (!policy.allowed() || !policy.platformReachable() || !policy.structureMutationAllowed()) {
                throw snapshotFailure("API_SNAPSHOT_TARGET_UNVERIFIED", "API 快照目标表的写入权限未获验证");
            }
            String qualifiedTarget = target.qualifiedName();
            // Serialize first creation of the same table as well as other snapshot publications.
            try (var lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                lock.setQueryTimeout(queryTimeoutSeconds());
                lock.setString(1, "dts-api-snapshot:" + qualifiedTarget);
                lock.execute();
            }
            if (!physicalTableExists(connection, target.schema(), target.table())) {
                ensureLandingTable(connection, qualifiedTarget);
            }
            // Ordinary database writers also conflict with this lock. Readers remain concurrent.
            try (Statement lock = connection.createStatement()) {
                lock.setQueryTimeout(queryTimeoutSeconds());
                lock.execute("LOCK TABLE " + qualifiedTarget + " IN SHARE ROW EXCLUSIVE MODE");
                lock.execute("SET LOCAL row_security = off");
            }
            ApiBatchCommitReceipt.SnapshotPublication previous = ApiBatchCommitReceipt.latestSnapshot(connection, qualifiedTarget);
            if (previous != null) {
                if (previous.taskId() != task.getId() || !resource.resourceId().equals(previous.resourceId())) {
                    throw snapshotFailure("API_SNAPSHOT_TARGET_SHARED", "API 快照目标表已归属其他任务或资源");
                }
                if (!snapshotScope.matches(previous.scope())) {
                    throw snapshotFailure("API_SNAPSHOT_SCOPE_CHANGED", "API 快照取数范围已变更，请使用独占空表");
                }
                if (previous.executionId() >= execution.getId()) {
                    throw snapshotFailure("API_SNAPSHOT_STALE", "已有更新的 API 快照");
                }
            }
            String foreignRows = previous == null ? "" : " WHERE _dts_task_id IS DISTINCT FROM ?"
                + " OR _dts_source_resource IS DISTINCT FROM ? OR _dts_batch_id IS DISTINCT FROM ?";
            try (PreparedStatement check = connection.prepareStatement("SELECT 1 FROM " + qualifiedTarget + foreignRows + " LIMIT 1")) {
                check.setQueryTimeout(queryTimeoutSeconds());
                if (previous != null) {
                    check.setString(1, task.getId().toString());
                    check.setString(2, resource.resourceId());
                    check.setString(3, previous.batchId());
                }
                try (ResultSet rows = check.executeQuery()) {
                    if (rows.next()) {
                        throw snapshotFailure("API_SNAPSHOT_TARGET_SHARED", "API 快照目标表包含其他来源或无可验证归属的数据");
                    }
                }
            }
            control.checkRunning();
            long deleted = 0;
            if (previous != null) {
                try (PreparedStatement delete = connection.prepareStatement("DELETE FROM " + qualifiedTarget
                    + " WHERE _dts_task_id = ? AND _dts_source_resource = ? AND _dts_batch_id = ?")) {
                    delete.setQueryTimeout(queryTimeoutSeconds());
                    delete.setString(1, task.getId().toString());
                    delete.setString(2, resource.resourceId());
                    delete.setString(3, previous.batchId());
                    deleted = delete.executeLargeUpdate();
                }
            }
            long written;
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO " + qualifiedTarget + " (" + columns
                + ") SELECT " + columns + " FROM pg_temp." + quoteIdentifier(stage) + " WHERE _dts_source_resource = ?")) {
                insert.setQueryTimeout(queryTimeoutSeconds());
                insert.setString(1, resource.resourceId());
                written = insert.executeLargeUpdate();
            }
            if (written != snapshotRows) {
                throw snapshotFailure("API_SNAPSHOT_ROW_LOSS", "API 快照写入行数与源端总条数不一致");
            }
            try (PreparedStatement verify = connection.prepareStatement("SELECT count(*), count(*) FILTER (WHERE "
                + "_dts_task_id = ? AND _dts_source_resource = ? AND _dts_batch_id = ?) FROM " + qualifiedTarget)) {
                verify.setQueryTimeout(queryTimeoutSeconds());
                verify.setString(1, task.getId().toString());
                verify.setString(2, resource.resourceId());
                verify.setString(3, execution.getBatchId());
                try (ResultSet rows = verify.executeQuery()) {
                    rows.next();
                    if (rows.getLong(1) != snapshotRows || rows.getLong(2) != snapshotRows) {
                        throw snapshotFailure("API_SNAPSHOT_ROW_LOSS", "API 快照目标表行数或批次归属校验失败");
                    }
                }
            }
            metrics.put(resource.resourceId() + ".rowsDeleted", deleted);
            metrics.put(resource.resourceId() + ".rowsWritten", written);
            metrics.put("snapshot", Map.of("target", qualifiedTarget, "resource", resource.resourceId(), "scope", snapshotScope.current()));
            return written;
        }

        /**
         * Atomic multi-page full_refresh snapshot replacement: runs only after all pages
         * have been staged in {@code pg_temp} with the same {@code _dts_execution_id}.
         * Upserts current-run records and prunes stale prior-execution rows for the
         * resource inside a single table-locked PostgreSQL transaction.
         */
        private long replacePaginatedSnapshot(
            ResourceConfig resource,
            TableId target,
            String columns,
            boolean includeTaskId,
            Map<String, Object> metrics
        ) throws Exception {
            if (snapshotRows == 0 && !snapshot.allowEmpty()) {
                throw snapshotFailure("API_SNAPSHOT_EMPTY_REJECTED", "当前任务禁止用空快照覆盖旧数据");
            }
            if (modelTargets != null) {
                ModelTargetGuard.UnboundTargetPolicy policy = modelTargets.checkUnboundTarget(task, connection, target.schema(), target.table());
                if (!policy.allowed() || !policy.platformReachable() || !policy.structureMutationAllowed()) {
                    throw snapshotFailure("API_SNAPSHOT_TARGET_UNVERIFIED", "API 快照目标表的写入权限未获验证");
                }
            }
            String qualifiedTarget = target.qualifiedName();
            try (var lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                lock.setQueryTimeout(queryTimeoutSeconds());
                lock.setString(1, "dts-api-snapshot:" + qualifiedTarget);
                lock.execute();
            }
            if (!physicalTableExists(connection, target.schema(), target.table())) {
                ensureLandingTable(connection, qualifiedTarget);
            }
            try (Statement lock = connection.createStatement()) {
                lock.setQueryTimeout(queryTimeoutSeconds());
                lock.execute("LOCK TABLE " + qualifiedTarget + " IN SHARE ROW EXCLUSIVE MODE");
                lock.execute("SET LOCAL row_security = off");
            }
            ApiBatchCommitReceipt.SnapshotPublication previous = ApiBatchCommitReceipt.latestSnapshot(connection, qualifiedTarget);
            if (previous != null) {
                if (previous.taskId() != task.getId() || !resource.resourceId().equals(previous.resourceId())) {
                    throw snapshotFailure("API_SNAPSHOT_TARGET_SHARED", "API 快照目标表已归属其他任务或资源");
                }
                if (previous.executionId() >= execution.getId()) {
                    throw snapshotFailure("API_SNAPSHOT_STALE", "已有更新的 API 快照");
                }
            }
            control.checkRunning();
            String currentExecId = executionId(execution);
            String upsertSet = "_dts_raw_record = EXCLUDED._dts_raw_record, _dts_source_system = EXCLUDED._dts_source_system,"
                + " _dts_endpoint = EXCLUDED._dts_endpoint, _dts_import_time = EXCLUDED._dts_import_time,"
                + " _dts_batch_id = EXCLUDED._dts_batch_id, _dts_execution_id = EXCLUDED._dts_execution_id,"
                + " _dts_page_no = EXCLUDED._dts_page_no, _dts_record_no = EXCLUDED._dts_record_no,"
                + " _dts_cursor_value = EXCLUDED._dts_cursor_value"
                + (includeTaskId ? ", _dts_task_id = EXCLUDED._dts_task_id" : "");
            long written;
            try (PreparedStatement upsert = connection.prepareStatement(
                "INSERT INTO " + qualifiedTarget + " (" + columns + ") SELECT " + columns
                    + " FROM pg_temp." + quoteIdentifier(stage) + " WHERE _dts_source_resource = ?"
                    + " ON CONFLICT (_dts_source_resource, _dts_record_hash) DO UPDATE SET " + upsertSet
            )) {
                upsert.setQueryTimeout(queryTimeoutSeconds());
                upsert.setString(1, resource.resourceId());
                written = upsert.executeLargeUpdate();
            }
            long deleted;
            String deleteSql = "DELETE FROM " + qualifiedTarget
                + " WHERE _dts_source_resource = ? AND _dts_execution_id IS DISTINCT FROM ?"
                + (includeTaskId && task.getId() != null ? " AND (_dts_task_id IS NULL OR _dts_task_id = ?)" : "");
            try (PreparedStatement delete = connection.prepareStatement(deleteSql)) {
                delete.setQueryTimeout(queryTimeoutSeconds());
                delete.setString(1, resource.resourceId());
                delete.setString(2, currentExecId);
                if (includeTaskId && task.getId() != null) {
                    delete.setString(3, String.valueOf(task.getId()));
                }
                deleted = delete.executeLargeUpdate();
            }
            metrics.put(resource.resourceId() + ".rowsDeleted", deleted);
            metrics.put(resource.resourceId() + ".rowsWritten", written);
            Map<String, Object> snapshotMeta = new LinkedHashMap<>();
            snapshotMeta.put("target", qualifiedTarget);
            snapshotMeta.put("resource", resource.resourceId());
            if (snapshotScope != null) {
                snapshotMeta.put("scope", snapshotScope.current());
            }
            snapshotMeta.put("paginated", true);
            metrics.put("snapshot", snapshotMeta);
            return written;
        }

        @Override
        public void close() {
            try {
                connection.close(); // Session close also removes its private temporary table.
            } catch (java.sql.SQLException failure) {
                if (!published) throw new IllegalStateException("API 暂存连接关闭失败", failure);
                // The commit is already confirmed; cleanup failure cannot turn it into a failed write.
                org.slf4j.LoggerFactory.getLogger(ApiRawLandingService.class)
                    .warn("API batch committed but connection cleanup failed execution={}", execution.getId(), failure);
            }
        }
    }

    private static ApiHttpException snapshotFailure(String code, String message) {
        return new ApiHttpException(code, message, null, 0);
    }

    private boolean physicalTableExists(Connection connection, String schema, String table) throws Exception {
        try (PreparedStatement stmt = connection.prepareStatement(
            "SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE n.nspname = ? AND c.relname = ? AND c.relkind IN ('r', 'p'))"
        )) {
            stmt.setQueryTimeout(queryTimeoutSeconds());
            stmt.setString(1, schema);
            stmt.setString(2, table);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    private int queryTimeoutSeconds() {
        return Math.toIntExact(Math.max(1L, Math.min(Integer.MAX_VALUE, apiProperties.getReadTimeout().toSeconds())));
    }

    private static boolean rollback(Connection connection, Exception failure) {
        try {
            connection.rollback();
            return true;
        } catch (java.sql.SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
            return false;
        }
    }

    public Map<String, String> loadCheckpoints(ExecutionPlan plan, IngestionTask task) {
        if (!isCursorCheckpoint(plan) || task == null || task.getId() == null) {
            return Map.of();
        }
        try (Connection connection = metadataService.openConnection(targetInfo(task))) {
            ensureCheckpointTable(connection);
            Map<String, String> checkpoints = new LinkedHashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(
                "SELECT resource_id, cursor_value FROM " + CHECKPOINT_TABLE + " WHERE task_id = ?"
            )) {
                statement.setQueryTimeout(queryTimeoutSeconds());
                statement.setLong(1, task.getId());
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        String resourceId = resultSet.getString("resource_id");
                        String cursorValue = resultSet.getString("cursor_value");
                        if (StringUtils.hasText(resourceId) && StringUtils.hasText(cursorValue))
                            checkpoints.put(resourceId, cursorValue);
                    }
                }
            }
            return Map.copyOf(checkpoints);
        } catch (Exception failure) {
            throw new IllegalStateException("API checkpoint 读取失败", failure);
        }
    }

    private long insertResourceRecords(
        Connection connection,
        ResourceConfig resource,
        Map<String, Object> sourceConfig,
        IngestionTask task,
        IngestionExecution execution,
        ApiHttpEngine.ApiHttpResult page,
        boolean preserveDuplicates
    ) throws Exception {
        long rowsWritten = 0L;
        boolean upsertResource = resource.isUpsert();
        String sql = upsertResource
            ? insertUpsertStageSql(TableId.parse(resource.targetTable()))
            : insertSql(TableId.parse(resource.targetTable()), true);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(queryTimeoutSeconds());
            int batchSize = Math.max(1, apiProperties.getLanding().getBatchSize());
            int pending = 0;
            List<JsonNode> records = page.records() == null ? List.of() : page.records();
            Map<String, Integer> occurrences = preserveDuplicates ? new HashMap<>() : null;
            int recordNo = 1;
            for (JsonNode record : records) {
                if (Thread.currentThread().isInterrupted())
                    throw new ApiHttpException("API_RUNTIME_CANCELLED", "API 分页写入已请求停止", null, 0);
                String hash = recordHash(record);
                if (occurrences != null) {
                    int occurrence = occurrences.merge(hash, 1, Integer::sum);
                    if (occurrence > 1) {
                        hash += "#" + occurrence;
                    }
                }
                bindInsert(statement, resource, sourceConfig, task, execution, page, record, recordNo++, hash);
                if (upsertResource) {
                    statement.setString(13, computeBusinessKey(record, resource.businessKeyFields(), hash));
                }
                if (batchSize == 1) {
                    int affected = statement.executeUpdate();
                    if (affected > 0) {
                        rowsWritten += affected;
                    }
                } else {
                    statement.addBatch();
                    pending++;
                    if (pending >= batchSize) {
                        rowsWritten += affectedRows(statement.executeBatch());
                        pending = 0;
                    }
                }
            }
            if (pending > 0) {
                rowsWritten += affectedRows(statement.executeBatch());
            }
        }
        return rowsWritten;
    }

    private long affectedRows(int[] results) {
        if (results == null || results.length == 0) {
            return 0L;
        }
        long rows = 0L;
        for (int result : results) {
            if (result > 0) {
                rows += result;
            } else if (result == Statement.SUCCESS_NO_INFO) {
                rows++;
            }
        }
        return rows;
    }

    private void bindInsert(
        PreparedStatement statement,
        ResourceConfig resource,
        Map<String, Object> sourceConfig,
        IngestionTask task,
        IngestionExecution execution,
        ApiHttpEngine.ApiHttpResult page,
        JsonNode record,
        int recordNo,
        String hash
    ) throws Exception {
        String cursorValue = cursorValue(record, resource.cursor());
        statement.setString(1, objectMapper.writeValueAsString(record));
        statement.setString(2, sourceSystem(sourceConfig));
        statement.setString(3, resource.resourceId());
        statement.setString(4, safeEndpoint(page.uri()));
        statement.setTimestamp(5, Timestamp.from(Instant.now()));
        statement.setString(6, execution == null ? null : execution.getBatchId());
        statement.setString(7, executionId(execution));
        statement.setInt(8, page.pageNo());
        statement.setInt(9, recordNo);
        statement.setString(10, cursorValue);
        statement.setString(11, hash);
        statement.setString(12, task == null || task.getId() == null ? null : String.valueOf(task.getId()));
    }

    private String insertSql(TableId table, boolean deduplicate) {
        return "INSERT INTO "
            + table.qualifiedName()
            + " (_dts_raw_record, _dts_source_system, _dts_source_resource, _dts_endpoint, _dts_import_time, "
            + "_dts_batch_id, _dts_execution_id, _dts_page_no, _dts_record_no, _dts_cursor_value, _dts_record_hash, _dts_task_id) "
            + "VALUES (?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
            + (deduplicate ? "ON CONFLICT (_dts_source_resource, _dts_record_hash) DO NOTHING" : "");
    }

    private String insertUpsertStageSql(TableId table) {
        return "INSERT INTO "
            + table.qualifiedName()
            + " (_dts_raw_record, _dts_source_system, _dts_source_resource, _dts_endpoint, _dts_import_time, "
            + "_dts_batch_id, _dts_execution_id, _dts_page_no, _dts_record_no, _dts_cursor_value, _dts_record_hash, "
            + "_dts_task_id, _dts_business_key) "
            + "VALUES (?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
            + "ON CONFLICT (_dts_source_resource, _dts_business_key) DO UPDATE SET "
            + "_dts_raw_record = EXCLUDED._dts_raw_record, _dts_source_system = EXCLUDED._dts_source_system, "
            + "_dts_endpoint = EXCLUDED._dts_endpoint, _dts_import_time = EXCLUDED._dts_import_time, "
            + "_dts_batch_id = EXCLUDED._dts_batch_id, _dts_execution_id = EXCLUDED._dts_execution_id, "
            + "_dts_page_no = EXCLUDED._dts_page_no, _dts_record_no = EXCLUDED._dts_record_no, "
            + "_dts_cursor_value = EXCLUDED._dts_cursor_value, _dts_record_hash = EXCLUDED._dts_record_hash, "
            + "_dts_task_id = EXCLUDED._dts_task_id";
    }

    private void ensureCheckpointTable(Connection connection) throws Exception {
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(queryTimeoutSeconds());
            statement.execute(
                "CREATE TABLE IF NOT EXISTS "
                    + CHECKPOINT_TABLE
                    + " (task_id BIGINT NOT NULL, resource_id TEXT NOT NULL, cursor_value TEXT, "
                    + "updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(), PRIMARY KEY (task_id, resource_id))"
            );
        }
    }

    private static boolean modelTargetDeclaresColumn(IngestionTask task, String columnName) {
        if (task == null || task.getDestinationConfig() == null) return false;
        JsonNode columns = task.getDestinationConfig().path("modelTarget").path("columns");
        if (!columns.isArray()) return false;
        for (JsonNode column : columns) {
            if (columnName.equalsIgnoreCase(column.path("name").asText(""))) {
                return true;
            }
        }
        return false;
    }

    private static List<JdbcMetadataService.ColumnMeta> modelWriteColumns(boolean includeTaskId, boolean includeBusinessKey) {
        List<JdbcMetadataService.ColumnMeta> columns = new ArrayList<>();
        columns.add(new JdbcMetadataService.ColumnMeta("_dts_raw_record", java.sql.Types.OTHER, "jsonb", null, null));
        columns.add(new JdbcMetadataService.ColumnMeta("_dts_import_time", java.sql.Types.TIMESTAMP_WITH_TIMEZONE, "timestamptz", null, null));
        for (String name : List.of("_dts_source_system", "_dts_source_resource", "_dts_endpoint", "_dts_batch_id", "_dts_execution_id", "_dts_cursor_value", "_dts_record_hash"))
            columns.add(new JdbcMetadataService.ColumnMeta(name, java.sql.Types.VARCHAR, "text", Integer.MAX_VALUE, null));
        if (includeTaskId) {
            columns.add(new JdbcMetadataService.ColumnMeta("_dts_task_id", java.sql.Types.VARCHAR, "varchar", 64, null));
        }
        if (includeBusinessKey) {
            columns.add(new JdbcMetadataService.ColumnMeta("_dts_business_key", java.sql.Types.VARCHAR, "text", Integer.MAX_VALUE, null));
        }
        for (String name : List.of("_dts_page_no", "_dts_record_no")) columns.add(new JdbcMetadataService.ColumnMeta(name, java.sql.Types.INTEGER, "integer", null, null));
        return columns;
    }

    private void ensureLandingTable(Connection connection, String targetTable) throws Exception {
        TableId table = TableId.parse(targetTable);
        boolean exists;
        boolean taskColumn;
        boolean publicationIndex;
        try (PreparedStatement query = connection.prepareStatement("""
            WITH target AS (SELECT to_regclass(?) AS relation_id)
            SELECT relation.oid IS NOT NULL AS table_exists,
                   EXISTS (SELECT 1 FROM pg_catalog.pg_attribute column_meta
                           WHERE column_meta.attrelid=relation.oid AND column_meta.attname='_dts_task_id'
                             AND column_meta.attnum>0 AND NOT column_meta.attisdropped) AS task_column,
                   EXISTS (SELECT 1 FROM pg_catalog.pg_index index_meta
                           JOIN pg_catalog.pg_class index_relation ON index_relation.oid=index_meta.indexrelid
                           WHERE index_meta.indrelid=relation.oid AND index_meta.indisvalid AND index_meta.indisunique
                             AND index_relation.relnamespace=relation.relnamespace AND index_relation.relname=?) AS publication_index
              FROM target LEFT JOIN pg_catalog.pg_class relation ON relation.oid=target.relation_id
            """)) {
            query.setQueryTimeout(queryTimeoutSeconds());
            query.setString(1, table.qualifiedName());
            query.setString(2, indexName(table));
            try (ResultSet result = query.executeQuery()) {
                result.next();
                exists = result.getBoolean("table_exists");
                taskColumn = result.getBoolean("task_column");
                publicationIndex = result.getBoolean("publication_index");
            }
        }
        if (taskColumn && publicationIndex) return;
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(queryTimeoutSeconds());
            if (!exists && StringUtils.hasText(table.schema()) && !"public".equalsIgnoreCase(table.schema())) {
                statement.execute("CREATE SCHEMA IF NOT EXISTS " + quoteIdentifier(table.schema()));
            }
            if (!exists) statement.execute(
                "CREATE TABLE IF NOT EXISTS "
                    + table.qualifiedName()
                    + " (id BIGSERIAL PRIMARY KEY, _dts_raw_record JSONB NOT NULL, _dts_source_system TEXT, "
                    + "_dts_source_resource TEXT, _dts_endpoint TEXT, _dts_import_time TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(), "
                    + "_dts_batch_id TEXT, _dts_execution_id TEXT, _dts_task_id TEXT, _dts_page_no INTEGER, _dts_record_no INTEGER, "
                    + "_dts_cursor_value TEXT, _dts_record_hash TEXT NOT NULL)"
            );
            if (exists && !taskColumn) {
                statement.execute("ALTER TABLE " + table.qualifiedName() + " ADD COLUMN IF NOT EXISTS _dts_task_id TEXT");
            }
            if (!publicationIndex) statement.execute(
                "CREATE UNIQUE INDEX IF NOT EXISTS "
                    + quoteIdentifier(indexName(table))
                    + " ON "
                    + table.qualifiedName()
                    + " (_dts_source_resource, _dts_record_hash)"
            );
        }
    }

    private void ensureBusinessKeyColumnAndIndex(Connection connection, String targetTable) throws Exception {
        TableId table = TableId.parse(targetTable);
        boolean businessKeyColumn = false;
        boolean businessKeyIndex = false;
        try (PreparedStatement query = connection.prepareStatement("""
            WITH target AS (SELECT to_regclass(?) AS relation_id)
            SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_attribute column_meta
                           WHERE column_meta.attrelid=relation.oid AND column_meta.attname='_dts_business_key'
                             AND column_meta.attnum>0 AND NOT column_meta.attisdropped) AS business_key_column,
                   EXISTS (SELECT 1 FROM pg_catalog.pg_index index_meta
                           JOIN pg_catalog.pg_class index_relation ON index_relation.oid=index_meta.indexrelid
                           WHERE index_meta.indrelid=relation.oid AND index_meta.indisvalid AND index_meta.indisunique
                             AND index_relation.relnamespace=relation.relnamespace AND index_relation.relname=?) AS business_key_index
              FROM target LEFT JOIN pg_catalog.pg_class relation ON relation.oid=target.relation_id
            """)) {
            query.setQueryTimeout(queryTimeoutSeconds());
            query.setString(1, table.qualifiedName());
            query.setString(2, businessKeyIndexName(table));
            try (ResultSet result = query.executeQuery()) {
                if (result.next()) {
                    businessKeyColumn = result.getBoolean("business_key_column");
                    businessKeyIndex = result.getBoolean("business_key_index");
                }
            }
        }
        if (businessKeyColumn && businessKeyIndex) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(queryTimeoutSeconds());
            if (!businessKeyColumn) {
                statement.execute("ALTER TABLE " + table.qualifiedName() + " ADD COLUMN IF NOT EXISTS _dts_business_key TEXT");
            }
            if (!businessKeyIndex) {
                statement.execute(
                    "CREATE UNIQUE INDEX IF NOT EXISTS "
                        + quoteIdentifier(businessKeyIndexName(table))
                        + " ON "
                        + table.qualifiedName()
                        + " (_dts_source_resource, _dts_business_key)"
                );
            }
        }
    }

    private void writeCheckpointIfNeeded(
        Connection connection,
        ExecutionPlan plan,
        IngestionTask task,
        IngestionExecution execution,
        ResourceConfig resource,
        String cursorValue
    ) throws Exception {
        if (resource.cursor().isEmpty() || isBackfill(execution)) return;
        if (!StringUtils.hasText(cursorValue)) {
            return;
        }
        String policyType = plan == null || plan.checkpointPolicy() == null ? null : plan.checkpointPolicy().type();
        if (StringUtils.hasText(policyType) && !"cursor".equalsIgnoreCase(policyType)) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO "
                + CHECKPOINT_TABLE
                + "(task_id, resource_id, cursor_value, updated_at) VALUES (?, ?, ?, now()) "
                + "ON CONFLICT (task_id, resource_id) DO UPDATE SET cursor_value=EXCLUDED.cursor_value, updated_at=now()"
        )) {
            statement.setQueryTimeout(queryTimeoutSeconds());
            statement.setLong(1, task.getId());
            statement.setString(2, resource.resourceId());
            statement.setString(3, cursorValue);
            statement.executeUpdate();
        }
    }

    private JdbcMetadataService.JdbcConnectionInfo targetInfo(IngestionTask task) {
        Map<String, Object> destination = jsonNodeToMap(task == null ? null : task.getDestinationConfig());
        UUID targetDataSourceId = uuid(firstText(destination, "targetDataSourceId", "destinationDataSourceId", "dataSourceId"));
        if (targetDataSourceId != null) {
            if (sourceResolver == null) {
                throw new IllegalArgumentException("API raw landing 目标数据源解析器未初始化");
            }
            return sourceResolver.resolveJdbcInfo(targetDataSourceId);
        }
        String jdbcUrl = firstText(destination, "jdbcUrl", "url");
        if (!StringUtils.hasText(jdbcUrl)) {
            throw new IllegalArgumentException("API raw landing 目标库 jdbcUrl 不能为空");
        }
        return new JdbcMetadataService.JdbcConnectionInfo(
            jdbcUrl,
            firstText(destination, "username", "user"),
            firstText(destination, "password"),
            firstText(destination, "driverClass", "driver"),
            firstText(destination, "driverVersion"),
            stringMap(destination.get("jdbcProperties"))
        );
    }

    private Map<String, ResourceConfig> resolveResources(Map<String, Object> sourceConfig, Map<String, Object> planPayload) {
        Map<String, ResourceConfig> resources = new LinkedHashMap<>();
        Object raw = sourceConfig.get("resources");
        if (raw instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                ResourceConfig config = resourceConfig(safeMap(item), sourceConfig, planPayload);
                resources.put(config.resourceId(), config);
            }
        }
        Map<String, Object> single = safeMap(sourceConfig.get("resource"));
        if (!single.isEmpty()) {
            ResourceConfig config = resourceConfig(single, sourceConfig, planPayload);
            resources.put(config.resourceId(), config);
        }
        return resources;
    }

    private ResourceConfig resourceConfig(
        Map<String, Object> resource,
        Map<String, Object> sourceConfig,
        Map<String, Object> planPayload
    ) {
        String resourceId = firstText(resource, "resourceId", "id", "name");
        if (!StringUtils.hasText(resourceId)) {
            resourceId = normalizeIdentifier(firstText(resource, "path"));
        }
        String targetTable = firstText(resource, "targetTable");
        if (!StringUtils.hasText(targetTable)) {
            targetTable = tablePrefix() + normalizeIdentifier(resourceId);
        }
        Map<String, Object> landing = safeMap(resource.get("landing"));
        Map<String, Object> rootLanding = safeMap(sourceConfig.get("landing"));
        String writeMode = firstText(landing, "writeMode");
        if (!StringUtils.hasText(writeMode)) {
            writeMode = firstText(resource, "writeMode");
        }
        if (!StringUtils.hasText(writeMode)) {
            writeMode = firstText(rootLanding, "writeMode");
        }
        if (!StringUtils.hasText(writeMode)) {
            writeMode = firstText(sourceConfig, "writeMode");
        }
        if (!StringUtils.hasText(writeMode)) {
            writeMode = firstText(planPayload, "writeMode");
        }
        List<String> businessKeyFields = parseKeyFields(
            landing.get("businessKeyFields"),
            landing.get("primaryKeyFields"),
            landing.get("businessKey"),
            landing.get("primaryKey")
        );
        if (businessKeyFields.isEmpty()) {
            businessKeyFields = parseKeyFields(
                resource.get("businessKeyFields"),
                resource.get("primaryKeyFields"),
                resource.get("businessKey"),
                resource.get("primaryKey")
            );
        }
        if (businessKeyFields.isEmpty()) {
            businessKeyFields = parseKeyFields(
                rootLanding.get("businessKeyFields"),
                rootLanding.get("primaryKeyFields"),
                sourceConfig.get("businessKeyFields"),
                sourceConfig.get("primaryKeyFields")
            );
        }
        return new ResourceConfig(resourceId, targetTable, safeMap(resource.get("cursor")), writeMode, businessKeyFields);
    }

    private void validateUpsertResources(Map<String, ResourceConfig> resources) {
        if (resources == null || resources.isEmpty()) {
            return;
        }
        for (ResourceConfig resource : resources.values()) {
            if (isUpsertWriteMode(resource.writeMode()) && resource.businessKeyFields().isEmpty()) {
                throw new IllegalArgumentException(
                    "API Upsert 写入模式必须配置业务主键字段 (businessKeyFields / primaryKeyFields): " + resource.resourceId()
                );
            }
        }
    }

    private Map<String, Object> sanitizeSourceConfigForSnapshotCheck(Map<String, Object> sourceConfig) {
        if (sourceConfig == null || sourceConfig.isEmpty()) {
            return sourceConfig;
        }
        Map<String, Object> copy = new LinkedHashMap<>(sourceConfig);
        Object rawResources = sourceConfig.get("resources");
        if (rawResources instanceof List<?> list && !list.isEmpty()) {
            List<Object> sanitizedList = new ArrayList<>(list.size());
            for (Object item : list) {
                sanitizedList.add(sanitizeResourceForSnapshotCheck(item));
            }
            copy.put("resources", sanitizedList);
        }
        if (sourceConfig.get("resource") instanceof Map<?, ?> single) {
            copy.put("resource", sanitizeResourceForSnapshotCheck(single));
        }
        return copy;
    }

    private Object sanitizeResourceForSnapshotCheck(Object item) {
        if (!(item instanceof Map<?, ?> resource) || !(resource.get("landing") instanceof Map<?, ?> landing)) {
            return item;
        }
        if (!isUpsertWriteMode(landing.get("writeMode"))) {
            return item;
        }
        Map<String, Object> resourceCopy = new LinkedHashMap<>();
        resource.forEach((k, v) -> {
            if (k != null) {
                resourceCopy.put(String.valueOf(k), v);
            }
        });
        Map<String, Object> landingCopy = new LinkedHashMap<>();
        landing.forEach((k, v) -> {
            if (k != null) {
                landingCopy.put(String.valueOf(k), v);
            }
        });
        landingCopy.put("writeMode", "append_dedup");
        resourceCopy.put("landing", landingCopy);
        return resourceCopy;
    }

    static boolean isUpsertWriteMode(Object rawWriteMode) {
        if (!(rawWriteMode instanceof String text) || !StringUtils.hasText(text)) {
            return false;
        }
        String normalized = text.trim().toLowerCase(Locale.ROOT);
        return "upsert".equals(normalized)
            || "incremental_update".equals(normalized)
            || "incremental_update_bounded_replay".equals(normalized)
            || "business_key_upsert".equals(normalized);
    }

    static List<String> parseKeyFields(Object... candidates) {
        if (candidates == null) {
            return List.of();
        }
        for (Object candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            Set<String> fields = new LinkedHashSet<>();
            if (candidate instanceof Iterable<?> iterable) {
                for (Object item : iterable) {
                    if (item != null) {
                        appendSplitKeyFields(String.valueOf(item), fields);
                    }
                }
            } else {
                appendSplitKeyFields(String.valueOf(candidate), fields);
            }
            if (!fields.isEmpty()) {
                return List.copyOf(fields);
            }
        }
        return List.of();
    }

    private static void appendSplitKeyFields(String text, Set<String> target) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        for (String part : text.split("[,;，\n]+")) {
            String trimmed = part == null ? "" : part.trim();
            if (!trimmed.isEmpty()) {
                target.add(trimmed);
            }
        }
    }

    String computeBusinessKey(JsonNode record, List<String> keyFields, String fallbackHash) throws Exception {
        if (record == null || keyFields == null || keyFields.isEmpty()) {
            return null;
        }
        List<String> extracted = new ArrayList<>(keyFields.size());
        boolean anyPresent = false;
        for (String field : keyFields) {
            JsonNode node = JsonPathLite.read(record, field);
            if (node == null || node.isMissingNode() || node.isNull()) {
                extracted.add(null);
            } else {
                String text = node.isTextual() ? node.asText() : node.toString();
                if (StringUtils.hasText(text)) {
                    anyPresent = true;
                }
                extracted.add(text);
            }
        }
        if (!anyPresent) {
            return "__hash__:" + fallbackHash;
        }
        String rawKey = extracted.size() == 1 ? extracted.get(0) : objectMapper.writeValueAsString(extracted);
        if (rawKey.length() > 512) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return "sha256:" + HexFormat.of().formatHex(digest.digest(rawKey.getBytes(StandardCharsets.UTF_8)));
        }
        return rawKey;
    }

    private String tablePrefix() {
        String tablePrefix = apiProperties == null ? null : apiProperties.getTablePrefix();
        return StringUtils.hasText(tablePrefix) ? tablePrefix.trim() : ApiProperties.DEFAULT_TABLE_PREFIX;
    }

    static String safeEndpoint(java.net.URI uri) {
        if (uri == null) return null;
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort()) + uri.getRawPath();
    }

    private String cursorValue(JsonNode record, Map<String, Object> cursor) {
        String field = firstText(cursor, "field");
        if (!StringUtils.hasText(field)) {
            return null;
        }
        JsonNode node = JsonPathLite.read(record, field);
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        return node.isTextual() ? node.asText() : node.toString();
    }

    private String recordHash(JsonNode record) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(objectMapper.writeValueAsBytes(record)));
    }

    private String executionId(IngestionExecution execution) {
        if (execution == null) {
            return null;
        }
        if (StringUtils.hasText(execution.getExecutionId())) {
            return execution.getExecutionId();
        }
        return execution.getId() == null ? null : execution.getId().toString();
    }

    private String sourceSystem(Map<String, Object> sourceConfig) {
        String value = firstText(sourceConfig, "sourceSystem", "sourceApp", "appCode", "system");
        return StringUtils.hasText(value) ? value : "api";
    }

    private UUID uuid(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("API raw landing 目标数据源 ID 格式不合法: " + value, ex);
        }
    }

    private boolean isBackfill(IngestionExecution execution) {
        return execution != null && (execution.getBackfillWindowStart() != null || execution.getBackfillWindowEnd() != null);
    }

    private boolean isCursorCheckpoint(ExecutionPlan plan) {
        String policyType = plan == null || plan.checkpointPolicy() == null ? null : plan.checkpointPolicy().type();
        return "cursor".equalsIgnoreCase(policyType);
    }

    private Map<String, Object> jsonNodeToMap(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return Map.of();
        }
        return objectMapper.convertValue(node, MAP_TYPE);
    }

    private Map<String, Object> safeMap(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null) {
                result.put(String.valueOf(key), item);
            }
        });
        return result;
    }

    private Map<String, String> stringMap(Object value) {
        Map<String, Object> raw = safeMap(value);
        if (raw.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (StringUtils.hasText(key) && item != null) {
                result.put(key, String.valueOf(item));
            }
        });
        return result;
    }

    private String firstText(Map<String, Object> map, String... keys) {
        if (map == null) {
            return null;
        }
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null && StringUtils.hasText(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return null;
    }

    private String quoteIdentifier(String value) {
        if (!StringUtils.hasText(value)) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private String normalizeIdentifier(String value) {
        if (!StringUtils.hasText(value)) {
            return "api_resource";
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
        return StringUtils.hasText(normalized) ? normalized : "api_resource";
    }

    private String indexName(TableId table) {
        String base = ("ux_" + table.table() + "_dts_hash").replaceAll("[^A-Za-z0-9_]+", "_");
        return base.length() > 60 ? base.substring(0, 60) : base;
    }

    private String businessKeyIndexName(TableId table) {
        String base = ("ux_" + table.table() + "_dts_bizkey").replaceAll("[^A-Za-z0-9_]+", "_");
        return base.length() > 60 ? base.substring(0, 60) : base;
    }

    public record LandingResult(long rowsWritten, List<String> failedResources, Map<String, Object> metrics) {
        public LandingResult {
            failedResources = failedResources == null ? List.of() : List.copyOf(failedResources);
            metrics = metrics == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(metrics));
        }
    }

    private record ResourceConfig(
        String resourceId,
        String targetTable,
        Map<String, Object> cursor,
        String writeMode,
        List<String> businessKeyFields
    ) {
        private ResourceConfig(String resourceId, String targetTable, Map<String, Object> cursor) {
            this(resourceId, targetTable, cursor, null, List.of());
        }

        private ResourceConfig {
            cursor = cursor == null ? Map.of() : Map.copyOf(cursor);
            businessKeyFields = businessKeyFields == null ? List.of() : List.copyOf(businessKeyFields);
        }

        private boolean isUpsert() {
            return isUpsertWriteMode(writeMode) && !businessKeyFields.isEmpty();
        }

        private static ResourceConfig fallback(String resourceId, String tablePrefix) {
            String safeResourceId = StringUtils.hasText(resourceId) ? resourceId : "api_resource";
            String prefix = StringUtils.hasText(tablePrefix) ? tablePrefix.trim() : ApiProperties.DEFAULT_TABLE_PREFIX;
            return new ResourceConfig(safeResourceId, prefix + normalizeTablePart(safeResourceId), Map.of());
        }

        private static String normalizeTablePart(String value) {
            String normalized = value == null
                ? ""
                : value.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
            return StringUtils.hasText(normalized) ? normalized : "api_resource";
        }
    }

    private static String resolveEffectiveSchema(Connection connection, String configuredSchema) throws java.sql.SQLException {
        if (StringUtils.hasText(configuredSchema)) {
            return configuredSchema.trim();
        }
        String connectionSchema = connection == null ? null : connection.getSchema();
        return StringUtils.hasText(connectionSchema) ? connectionSchema.trim() : "public";
    }

    private record TableId(String schema, String table) {
        private static TableId parse(String value) {
            String normalized = StringUtils.hasText(value) ? value.trim() : "ods_api_resource";
            int idx = normalized.lastIndexOf('.');
            if (idx > 0 && idx < normalized.length() - 1) {
                return new TableId(unquote(normalized.substring(0, idx)), unquote(normalized.substring(idx + 1)));
            }
            return new TableId(null, unquote(normalized));
        }

        private static String unquote(String value) {
            String trimmed = value == null ? "" : value.trim();
            if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
                return trimmed.substring(1, trimmed.length() - 1).replace("\"\"", "\"");
            }
            return trimmed;
        }

        private String qualifiedName() {
            if (StringUtils.hasText(schema)) {
                return quote(schema) + "." + quote(table);
            }
            return quote(table);
        }

        private static String quote(String value) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
    }
}
