package com.yuzhi.dts.platform.service.sql;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.explore.ExecEnums;
import com.yuzhi.dts.platform.domain.explore.QueryExecution;
import com.yuzhi.dts.platform.domain.explore.QueryExecutionChunk;
import com.yuzhi.dts.platform.domain.explore.ResultSet;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionChunkRepository;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionRepository;
import com.yuzhi.dts.platform.repository.explore.ResultSetRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.audit.SqlIdeAuditActions;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.service.sql.dto.SqlResultPageResponse;
import com.yuzhi.dts.platform.service.sql.dto.SqlResultPreview;
import com.yuzhi.dts.platform.service.sql.dto.SqlStatusResponse;
import com.yuzhi.dts.platform.service.sql.dto.SqlSubmitRequest;
import com.yuzhi.dts.platform.service.sql.dto.SqlSubmitResponse;
import com.yuzhi.dts.platform.service.sql.dto.SqlValidateRequest;
import com.yuzhi.dts.platform.service.sql.dto.SqlValidateResponse;
import java.security.Principal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SqlExecutionService {

    private static final Logger LOG = LoggerFactory.getLogger(SqlExecutionService.class);
    private static final int PREVIEW_LIMIT = 100;
    private static final int DEFAULT_PAGE_SIZE = 200;
    private static final int MAX_PAGE_SIZE = 1000;
    private static final int EXECUTION_VISIBILITY_RETRIES = 20;
    private static final long EXECUTION_VISIBILITY_RETRY_MILLIS = 50L;

    private static final int CHUNK_SIZE = 2000;

    private final QueryExecutionRepository queryExecutionRepository;
    private final ResultSetRepository resultSetRepository;
    private final QueryExecutionChunkRepository chunkRepository;
    private final AuditService auditService;
    private final QueryGateway queryGateway;
    private final JdbcSqlExecutor jdbcSqlExecutor;
    private final SqlValidationService validationService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate persistTransactionTemplate;
    private final InfraDataSourceRepository infraDataSourceRepository;
    private final DataSourceAccessGuard accessGuard;
    private final CatalogDatasetRepository catalogDatasetRepository;
    private final DatasetRowColumnPolicyEvaluator policyEvaluator;
    private final AccessChecker accessChecker;
    private final DatasetDataAccessApprovalService dataAccessApprovalService;
    private final SqlSubqueryService subqueryService;
    private final ConcurrentMap<UUID, CompletableFuture<Void>> runningTasks = new ConcurrentHashMap<>();
    private final Set<UUID> cancelRequested = ConcurrentHashMap.newKeySet();

    public SqlExecutionService(
        QueryExecutionRepository queryExecutionRepository,
        ResultSetRepository resultSetRepository,
        QueryExecutionChunkRepository chunkRepository,
        AuditService auditService,
        QueryGateway queryGateway,
        JdbcSqlExecutor jdbcSqlExecutor,
        SqlValidationService validationService,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        InfraDataSourceRepository infraDataSourceRepository,
        DataSourceAccessGuard accessGuard
    ) {
        this(
            queryExecutionRepository,
            resultSetRepository,
            chunkRepository,
            auditService,
            queryGateway,
            jdbcSqlExecutor,
            validationService,
            objectMapper,
            transactionManager,
            infraDataSourceRepository,
            accessGuard,
            null,
            null,
            null,
            null,
            null
        );
    }

    public SqlExecutionService(
        QueryExecutionRepository queryExecutionRepository,
        ResultSetRepository resultSetRepository,
        QueryExecutionChunkRepository chunkRepository,
        AuditService auditService,
        QueryGateway queryGateway,
        JdbcSqlExecutor jdbcSqlExecutor,
        SqlValidationService validationService,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        InfraDataSourceRepository infraDataSourceRepository,
        DataSourceAccessGuard accessGuard,
        SqlSubqueryService subqueryService
    ) {
        this(
            queryExecutionRepository,
            resultSetRepository,
            chunkRepository,
            auditService,
            queryGateway,
            jdbcSqlExecutor,
            validationService,
            objectMapper,
            transactionManager,
            infraDataSourceRepository,
            accessGuard,
            null,
            null,
            null,
            null,
            subqueryService
        );
    }

    public SqlExecutionService(
        QueryExecutionRepository queryExecutionRepository,
        ResultSetRepository resultSetRepository,
        QueryExecutionChunkRepository chunkRepository,
        AuditService auditService,
        QueryGateway queryGateway,
        JdbcSqlExecutor jdbcSqlExecutor,
        SqlValidationService validationService,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        InfraDataSourceRepository infraDataSourceRepository,
        DataSourceAccessGuard accessGuard,
        @Nullable CatalogDatasetRepository catalogDatasetRepository,
        @Nullable DatasetRowColumnPolicyEvaluator policyEvaluator
    ) {
        this(
            queryExecutionRepository,
            resultSetRepository,
            chunkRepository,
            auditService,
            queryGateway,
            jdbcSqlExecutor,
            validationService,
            objectMapper,
            transactionManager,
            infraDataSourceRepository,
            accessGuard,
            catalogDatasetRepository,
            policyEvaluator,
            null,
            null,
            null
        );
    }

    public SqlExecutionService(
        QueryExecutionRepository queryExecutionRepository,
        ResultSetRepository resultSetRepository,
        QueryExecutionChunkRepository chunkRepository,
        AuditService auditService,
        QueryGateway queryGateway,
        JdbcSqlExecutor jdbcSqlExecutor,
        SqlValidationService validationService,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        InfraDataSourceRepository infraDataSourceRepository,
        DataSourceAccessGuard accessGuard,
        @Nullable CatalogDatasetRepository catalogDatasetRepository,
        @Nullable DatasetRowColumnPolicyEvaluator policyEvaluator,
        @Nullable AccessChecker accessChecker,
        @Nullable DatasetDataAccessApprovalService dataAccessApprovalService
    ) {
        this(
            queryExecutionRepository,
            resultSetRepository,
            chunkRepository,
            auditService,
            queryGateway,
            jdbcSqlExecutor,
            validationService,
            objectMapper,
            transactionManager,
            infraDataSourceRepository,
            accessGuard,
            catalogDatasetRepository,
            policyEvaluator,
            accessChecker,
            dataAccessApprovalService,
            null
        );
    }

    @Autowired
    public SqlExecutionService(
        QueryExecutionRepository queryExecutionRepository,
        ResultSetRepository resultSetRepository,
        QueryExecutionChunkRepository chunkRepository,
        AuditService auditService,
        QueryGateway queryGateway,
        JdbcSqlExecutor jdbcSqlExecutor,
        SqlValidationService validationService,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        InfraDataSourceRepository infraDataSourceRepository,
        DataSourceAccessGuard accessGuard,
        @Nullable CatalogDatasetRepository catalogDatasetRepository,
        @Nullable DatasetRowColumnPolicyEvaluator policyEvaluator,
        @Nullable AccessChecker accessChecker,
        @Nullable DatasetDataAccessApprovalService dataAccessApprovalService,
        SqlSubqueryService subqueryService
    ) {
        this.queryExecutionRepository = queryExecutionRepository;
        this.resultSetRepository = resultSetRepository;
        this.chunkRepository = chunkRepository;
        this.auditService = auditService;
        this.queryGateway = queryGateway;
        this.jdbcSqlExecutor = jdbcSqlExecutor;
        this.validationService = validationService;
        this.objectMapper = objectMapper;
        this.persistTransactionTemplate = new TransactionTemplate(transactionManager);
        this.infraDataSourceRepository = infraDataSourceRepository;
        this.accessGuard = accessGuard;
        this.catalogDatasetRepository = catalogDatasetRepository;
        this.policyEvaluator = policyEvaluator;
        this.accessChecker = accessChecker;
        this.dataAccessApprovalService = dataAccessApprovalService;
        this.subqueryService = subqueryService;
    }

    @Transactional
    public SqlSubmitResponse submit(SqlSubmitRequest request, Principal principal) {
        return submit(request, principal, null);
    }

    @Transactional
    public SqlSubmitResponse submit(SqlSubmitRequest request, Principal principal, String activeDept) {
        String viewName = request.subqueryViewName();
        String viewOwner = null;
        String datasource = request.datasource();
        UUID datasetId = null;
        if (StringUtils.hasText(viewName)) {
            UUID sourceId = subqueryService.sourceExecutionId(viewName);
            QueryExecution source = queryExecutionRepository.findById(sourceId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "临时查询结果不存在或已过期"));
            datasource = source.getDatasource();
            datasetId = source.getDatasetId();
            viewOwner = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        }
        accessGuard.assertReadable(datasource, activeDept);
        Authentication callerAuth = SecurityContextHolder.getContext().getAuthentication();
        QueryExecution execution = new QueryExecution();
        // Resolve engine from the actual datasource type; fall back to POSTGRESQL (our only deployed DB).
        String resolvedDatasource = StringUtils.hasText(datasource) ? datasource : null;
        ExecEnums.ExecEngine resolvedEngine = resolveEngine(resolvedDatasource);
        execution.setEngine(resolvedEngine);
        execution.setDatasource(resolvedDatasource);
        execution.setDatasetId(datasetId);
        execution.setConnection(request.catalog());
        execution.setSqlText(request.sqlText());
        if (policyEvaluator != null && catalogDatasetRepository != null) {
            List<CatalogDataset> initialDatasets = policyEvaluator.resolveReferencedDatasets(
                request.sqlText(),
                parseDatasourceId(resolvedDatasource),
                request.schema(),
                catalogDatasetRepository
            );
            if (!initialDatasets.isEmpty()) {
                execution.setDatasetId(initialDatasets.get(0).getId());
            }
        }
        execution.setStatus(ExecEnums.ExecStatus.PENDING);
        execution.setLimitApplied(Boolean.FALSE);
        execution.setQueuePosition(Math.max(0, runningTasks.size()));
        execution.setStartedAt(Instant.now());
        QueryExecution saved = queryExecutionRepository.save(execution);
        recordSubmitAudit(saved, request);

        CompletableFuture<Void> future;
        String resultOwner = viewOwner;
        try {
            future = CompletableFuture
                .runAsync(() -> executeQueued(saved.getId(), request, principal, activeDept, callerAuth, resultOwner))
                .whenComplete((unused, throwable) -> {
                    runningTasks.remove(saved.getId());
                    cancelRequested.remove(saved.getId());
                    if (throwable != null) {
                        LOG.warn("sql async execution ended with exception executionId={}", saved.getId(), throwable);
                        // Don't let the QueryExecution row stay in PENDING/RUNNING forever when
                        // the async worker crashed before it could record FAILED itself.
                        markExecutionFailedIfNotFinal(saved.getId(), throwable);
                    }
                });
        } catch (java.util.concurrent.RejectedExecutionException rex) {
            // Defensive: the default ForkJoinPool doesn't reject, but if the executor is ever
            // swapped out for a bounded one, keep the PENDING row from being orphaned.
            markExecutionFailedIfNotFinal(saved.getId(), rex);
            throw rex;
        }
        runningTasks.put(saved.getId(), future);

        return new SqlSubmitResponse(saved.getId(), saved.getTrinoQueryId(), true, null, null);
    }

    @Transactional(readOnly = true)
    public SqlStatusResponse status(UUID executionId) {
        return status(executionId, null);
    }

    @Transactional(readOnly = true)
    public SqlStatusResponse status(UUID executionId, Principal principal) {
        QueryExecution execution = queryExecutionRepository
            .findById(executionId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "query execution not found"));

        SqlResultPreview preview = null;
        if (execution.getResultSetId() != null) {
            ResultSet rs = resultSetRepository.findById(execution.getResultSetId()).orElse(null);
            if (rs != null) {
                preview = parsePreview(rs.getPreviewColumns());
            }
        }

        return new SqlStatusResponse(
            execution.getId(),
            execution.getStatus(),
            execution.getElapsedMs(),
            execution.getRowCount(),
            execution.getBytesProcessed(),
            execution.getQueuePosition(),
            execution.getErrorMessage(),
            execution.getResultSetId(),
            null,
            preview
        );
    }

    @Transactional(readOnly = true)
    public SqlResultPageResponse resultPage(UUID executionId, Integer page, Integer pageSize) {
        return resultPage(executionId, page, pageSize, null);
    }

    /**
     * True pagination backed by {@link QueryExecutionChunk} rows. Previously this method
     * read from the 100-row preview blob and sliced in memory — pages beyond the first
     * would silently return empty even though {@code totalRows} advertised more data.
     */
    @Transactional(readOnly = true)
    public SqlResultPageResponse resultPage(UUID executionId, Integer page, Integer pageSize, Principal principal) {
        QueryExecution execution = queryExecutionRepository
            .findById(executionId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "query execution not found"));

        if (execution.getResultSetId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "执行记录尚未生成结果集");
        }
        ResultSet resultSet = resultSetRepository
            .findById(execution.getResultSetId())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "result set not found"));

        // Headers come from the preview blob (single source of truth for column metadata).
        StoredResult stored = parseStoredResult(resultSet.getPreviewColumns());
        List<String> headers = stored.headers();
        long totalRows = resultSet.getRowCount() != null ? resultSet.getRowCount() : stored.rowCount();

        int safePageSize = normalizePageSize(pageSize);
        int safePage = Math.max(1, page == null ? 1 : page);
        int totalPages = totalRows <= 0 ? 0 : (int) Math.ceil((double) totalRows / safePageSize);
        if (totalPages > 0 && safePage > totalPages) {
            safePage = totalPages;
        }

        long fromRow = Math.max(0L, (long) (safePage - 1) * safePageSize);
        long toRow = Math.min(totalRows, fromRow + safePageSize);
        List<Map<String, Object>> rows = fromRow >= toRow
            ? List.of()
            : readRowsFromChunks(executionId, fromRow, toRow, stored);

        return new SqlResultPageResponse(
            execution.getId(),
            execution.getResultSetId(),
            safePage,
            safePageSize,
            totalRows,
            totalPages,
            safePage < totalPages,
            headers,
            rows
        );
    }

    /**
     * Stream-read the row window {@code [fromRow, toRow)} from persisted chunks; falls back
     * to the preview blob when no chunks exist (e.g. older executions before chunk rollout).
     */
    private List<Map<String, Object>> readRowsFromChunks(
        UUID executionId, long fromRow, long toRow, StoredResult fallback
    ) {
        List<QueryExecutionChunk> chunks = chunkRepository
            .findByExecutionIdOrderByChunkIndexAsc(executionId);
        if (chunks == null || chunks.isEmpty()) {
            // Legacy path — slice the in-blob preview (bounded to PREVIEW_LIMIT rows).
            int localFrom = (int) Math.min(fallback.rows().size(), Math.max(0L, fromRow));
            int localTo = (int) Math.min(fallback.rows().size(), Math.max(0L, toRow));
            if (localFrom >= localTo) return List.of();
            return new ArrayList<>(fallback.rows().subList(localFrom, localTo));
        }

        List<Map<String, Object>> out = new ArrayList<>((int) (toRow - fromRow));
        for (QueryExecutionChunk chunk : chunks) {
            long chunkStart = chunk.getRowStart() != null ? chunk.getRowStart() : 0L;
            long chunkEnd = chunk.getRowEnd() != null ? chunk.getRowEnd() : chunkStart;
            if (chunkEnd <= fromRow || chunkStart >= toRow) {
                continue; // outside window
            }
            List<Map<String, Object>> chunkRows = parseChunkRows(chunk.getRowsJson());
            int localFrom = (int) Math.max(0L, fromRow - chunkStart);
            int localTo = (int) Math.min(chunkRows.size(), toRow - chunkStart);
            if (localFrom < localTo) {
                out.addAll(chunkRows.subList(localFrom, localTo));
            }
            if (out.size() >= (toRow - fromRow)) break;
        }
        return out;
    }

    private List<Map<String, Object>> parseChunkRows(String json) {
        if (!StringUtils.hasText(json)) return List.of();
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            return normalizeRows(parsed);
        } catch (Exception ex) {
            LOG.warn("failed to parse chunk rows json", ex);
            return List.of();
        }
    }

    @Transactional
    public void cancel(UUID executionId, Principal principal) {
        QueryExecution execution = queryExecutionRepository
            .findById(executionId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "query execution not found"));
        if (isFinalStatus(execution.getStatus())) {
            return;
        }
        cancelRequested.add(executionId);
        // Cancel the in-flight JDBC Statement (Critical #2: Statement.cancel() on the executing thread)
        jdbcSqlExecutor.cancel(executionId);
        CompletableFuture<Void> runningFuture = runningTasks.get(executionId);
        if (runningFuture != null) {
            runningFuture.cancel(true);
        }
        markCanceled(execution, "查询已被用户取消");
        recordCancelAudit(execution, principal);
    }

    private void executeQueued(
        UUID executionId,
        SqlSubmitRequest request,
        Principal principal,
        @Nullable String activeDept,
        @Nullable Authentication callerAuth,
        @Nullable String viewOwner
    ) {
        SecurityContext previousContext = SecurityContextHolder.getContext();
        try {
            if (callerAuth != null) {
                SecurityContext workerContext = SecurityContextHolder.createEmptyContext();
                workerContext.setAuthentication(callerAuth);
                SecurityContextHolder.setContext(workerContext);
            }
            executeQueuedInContext(executionId, request, principal, activeDept, viewOwner);
        } finally {
            if (previousContext != null && previousContext.getAuthentication() != null) {
                SecurityContextHolder.setContext(previousContext);
            } else {
                SecurityContextHolder.clearContext();
            }
        }
    }

    private void executeQueuedInContext(
        UUID executionId,
        SqlSubmitRequest request,
        Principal principal,
        @Nullable String activeDept,
        @Nullable String viewOwner
    ) {
        QueryExecution execution = awaitExecutionVisibility(executionId);
        if (execution == null) {
            LOG.warn("sql execution record not visible for async worker executionId={}", executionId);
            return;
        }
        if (cancelRequested.contains(executionId) || execution.getStatus() == ExecEnums.ExecStatus.CANCELED) {
            markCanceled(execution, "查询在执行前已取消");
            return;
        }
        execution.setStatus(ExecEnums.ExecStatus.RUNNING);
        execution.setQueuePosition(0);
        execution.setErrorMessage(null);
        queryExecutionRepository.save(execution);

        try {
            SqlValidateRequest validateRequest = new SqlValidateRequest(
                request.sqlText(),
                execution.getDatasource(),
                request.catalog(),
                request.schema(),
                request.clientRequestId()
            );
            SqlValidateResponse validation = validationService.validate(validateRequest, principal);
            if (!validation.executable()) {
                String reason = validation.violations().stream()
                    .filter(v -> v.blocking())
                    .map(v -> v.message())
                    .findFirst()
                    .orElse("SQL 被策略阻断");
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
            }

            UUID datasourceId = parseDatasourceId(execution.getDatasource());
            String effectiveSql = validation.rewrittenSql();
            String prePolicySql = effectiveSql;
            List<CatalogDataset> governedDatasets = List.of();
            if (policyEvaluator != null && catalogDatasetRepository != null) {
                governedDatasets = policyEvaluator.resolveReferencedDatasets(
                    effectiveSql,
                    datasourceId,
                    request.schema(),
                    catalogDatasetRepository
                );
                if (!governedDatasets.isEmpty()) {
                    if (execution.getDatasetId() == null) {
                        execution.setDatasetId(governedDatasets.get(0).getId());
                    }
                    for (CatalogDataset governed : governedDatasets) {
                        if (accessChecker != null && !accessChecker.canRead(governed)) {
                            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问数据集：" + datasetLabel(governed));
                        }
                        if (dataAccessApprovalService != null) {
                            DatasetDataAccessApprovalService.Decision decision = dataAccessApprovalService.checkDataAccess(
                                governed,
                                DatasetDataAccessApprovalService.DataAction.QUERY,
                                activeDept
                            );
                            if (!decision.allowed()) {
                                String reason = StringUtils.hasText(decision.message())
                                    ? decision.message()
                                    : "数据集访问尚未获得授权审批";
                                throw new ResponseStatusException(HttpStatus.FORBIDDEN, reason);
                            }
                        }
                    }
                    policyEvaluator.validateMaskedProjection(prePolicySql, governedDatasets, activeDept);
                    effectiveSql = policyEvaluator.rewriteSql(effectiveSql, governedDatasets, activeDept);
                }
            }

            execution.setLimitApplied(validation.limitInfo() != null && validation.limitInfo().enforced());
            queryExecutionRepository.save(execution);

            // T20: emit rewritten-hash audit now that we have policy-enforced effectiveSql
            String rawSqlHash = Integer.toHexString(request.sqlText() == null ? 0 : request.sqlText().hashCode());
            String rewrittenSqlHash = Integer.toHexString(effectiveSql == null ? 0 : effectiveSql.hashCode());
            java.util.Map<String, Object> submitPayload = new java.util.LinkedHashMap<>();
            submitPayload.put("engine", execution.getEngine() == null ? null : execution.getEngine().name());
            submitPayload.put("sqlHash", rawSqlHash);
            submitPayload.put("rewrittenHash", rewrittenSqlHash);
            submitPayload.put("actionCode", SqlIdeAuditActions.SQL_EXECUTE_SUBMIT);
            auditService.auditAction("SQL_IDE_EXECUTE_EXECUTE", AuditStage.SUCCESS, execution.getId().toString(), submitPayload);

            Map<String, Object> payload = viewOwner == null
                ? queryGateway.execute(effectiveSql, datasourceId, executionId)
                : subqueryService.executeOnView(request.subqueryViewName(), effectiveSql, viewOwner);

            if (cancelRequested.contains(executionId)) {
                markCanceled(execution, "查询执行过程中被取消");
                return;
            }

            List<String> headers = normalizeHeaders(payload.get("headers"));
            List<Map<String, Object>> rows = normalizeRows(payload.get("rows"));
            Long rowCountRaw = extractLong(payload.get("rowCount"));
            long totalRows = rowCountRaw != null ? rowCountRaw : rows.size();
            boolean truncated = Boolean.TRUE.equals(payload.get("truncated"));
            Long elapsedMs = extractLong(payload.get("queryMillis"));
            Long connectMs = extractLong(payload.get("connectMillis"));
            long totalElapsedMs = elapsedMs != null
                ? (connectMs != null ? connectMs + elapsedMs : elapsedMs)
                : 0L;

            final List<String> finalHeaders = headers;
            final List<Map<String, Object>> finalRows = rows;
            final List<CatalogDataset> finalGovernedDatasets = governedDatasets;
            final long finalTotalRows = totalRows;
            final boolean finalTruncated = truncated;
            final long finalElapsedMs = totalElapsedMs;
            // When JdbcQueryGateway pre-persisted chunks, chunkCount comes from the payload.
            // The explicit chunksPrePersisted flag is used — NOT inferring from finalRows.isEmpty()
            // (which would conflate an empty Hive result set with pre-persisted JDBC chunks).
            final Integer payloadChunkCount = payload.get("chunkCount") instanceof Integer n ? n : null;
            final boolean chunksPrePersisted = Boolean.TRUE.equals(payload.get("chunksPrePersisted"));

            final DatasetRowColumnPolicyEvaluator.PolicySnapshot finalProjectionPolicy = (
                policyEvaluator != null && !finalGovernedDatasets.isEmpty()
            )
                ? policyEvaluator.resolveProjectionPolicy(prePolicySql, finalGovernedDatasets, finalHeaders, activeDept)
                : null;
            if (finalProjectionPolicy != null && !finalRows.isEmpty()) {
                policyEvaluator.applyMasking(finalProjectionPolicy, finalHeaders, finalRows);
            }

            persistTransactionTemplate.executeWithoutResult(status -> {
                if (!finalHeaders.isEmpty()) {
                    List<Map<String, Object>> previewSourceRows = finalRows;
                    if (chunksPrePersisted && finalProjectionPolicy != null) {
                        List<QueryExecutionChunk> persistedChunks = chunkRepository
                            .findByExecutionIdOrderByChunkIndexAsc(execution.getId());
                        if (persistedChunks != null && !persistedChunks.isEmpty()) {
                            List<Map<String, Object>> collectedPreview = new ArrayList<>();
                            for (QueryExecutionChunk chunk : persistedChunks) {
                                List<Map<String, Object>> chunkRows = parseChunkRows(chunk.getRowsJson());
                                if (!chunkRows.isEmpty()) {
                                    policyEvaluator.applyMasking(finalProjectionPolicy, finalHeaders, chunkRows);
                                    try {
                                        chunk.setRowsJson(objectMapper.writeValueAsString(chunkRows));
                                    } catch (Exception ex) {
                                        LOG.warn(
                                            "failed to serialize masked chunk executionId={} chunkIndex={}",
                                            execution.getId(),
                                            chunk.getChunkIndex(),
                                            ex
                                        );
                                    }
                                    chunkRepository.save(chunk);
                                    if (collectedPreview.size() < PREVIEW_LIMIT) {
                                        int remaining = PREVIEW_LIMIT - collectedPreview.size();
                                        collectedPreview.addAll(chunkRows.subList(0, Math.min(remaining, chunkRows.size())));
                                    }
                                }
                            }
                            if (previewSourceRows.isEmpty() && !collectedPreview.isEmpty()) {
                                previewSourceRows = collectedPreview;
                            }
                        }
                    }

                    // Write chunk records (only when rows were not already persisted by JdbcSqlExecutor)
                    int chunkIndex = 0;
                    for (int offset = 0; offset < finalRows.size(); offset += CHUNK_SIZE) {
                        int end = Math.min(finalRows.size(), offset + CHUNK_SIZE);
                        QueryExecutionChunk chunk = new QueryExecutionChunk();
                        chunk.setExecutionId(execution.getId());
                        chunk.setChunkIndex(chunkIndex++);
                        try {
                            chunk.setRowsJson(objectMapper.writeValueAsString(finalRows.subList(offset, end)));
                        } catch (Exception ex) {
                            chunk.setRowsJson("[]");
                        }
                        chunk.setRowStart((long) offset);
                        chunk.setRowEnd((long) end);
                        chunk.setCreatedDate(Instant.now());
                        chunkRepository.save(chunk);
                    }
                    // If JdbcSqlExecutor pre-persisted the chunks, use the count it reported.
                    // Check the explicit flag — not finalRows.isEmpty() — to avoid conflating
                    // a genuine empty result from the Hive path with pre-persisted JDBC chunks.
                    int effectiveChunkCount = (chunksPrePersisted && payloadChunkCount != null)
                        ? payloadChunkCount
                        : chunkIndex;

                    // Legacy preview blob — first 100 rows kept for /api/sql/result-page v1 compatibility
                    List<Map<String, Object>> previewRows = previewSourceRows.size() <= PREVIEW_LIMIT
                        ? previewSourceRows
                        : previewSourceRows.subList(0, PREVIEW_LIMIT);

                    ResultSet rs = new ResultSet();
                    rs.setStorageUri("inline://result-set/pending");
                    rs.setStorageFormat(ResultSet.StorageFormat.JSON);
                    rs.setColumns(String.join(",", finalHeaders));
                    rs.setRowCount(finalTotalRows);
                    rs.setChunkCount(effectiveChunkCount);
                    rs.setPreviewColumns(buildStoredResultJson(finalHeaders, previewRows, finalTotalRows, payload.get("columnMeta")));
                    rs.setTtlDays(7);
                    rs.setExpiresAt(Instant.now().plus(7, ChronoUnit.DAYS));
                    rs = resultSetRepository.save(rs);
                    rs.setStorageUri("inline://result-set/" + rs.getId());
                    rs = resultSetRepository.save(rs);
                    execution.setResultSetId(rs.getId());
                }

                execution.setRowCount(finalTotalRows);
                if (finalElapsedMs > 0L) {
                    execution.setElapsedMs(finalElapsedMs);
                }
                execution.setLimitApplied(finalTruncated);
                execution.setStatus(ExecEnums.ExecStatus.SUCCESS);
                execution.setFinishedAt(Instant.now());
                execution.setErrorMessage(null);
                queryExecutionRepository.save(execution);
            });
            recordCompletionAudit(execution, "SUCCESS", null);
        } catch (Exception ex) {
            QueryExecution latest = queryExecutionRepository.findById(executionId).orElse(execution);
            if (latest.getStatus() == ExecEnums.ExecStatus.CANCELED || cancelRequested.contains(executionId)) {
                markCanceled(latest, "查询执行过程中被取消");
                return;
            }
            latest.setStatus(ExecEnums.ExecStatus.FAILED);
            latest.setErrorMessage(truncate(resolveMessage(ex), 1024));
            latest.setFinishedAt(Instant.now());
            queryExecutionRepository.save(latest);
            recordCompletionAudit(latest, "FAILED", resolveMessage(ex));
        }
    }

    /**
     * If the async worker was never able to move the execution out of PENDING/RUNNING,
     * mark it FAILED so polling clients don't wait forever. Called from the
     * {@code whenComplete} hook on the outer async chain.
     */
    private void markExecutionFailedIfNotFinal(UUID executionId, Throwable cause) {
        try {
            QueryExecution execution = queryExecutionRepository.findById(executionId).orElse(null);
            if (execution == null || isFinalStatus(execution.getStatus())) {
                return;
            }
            execution.setStatus(ExecEnums.ExecStatus.FAILED);
            execution.setErrorMessage(truncate("执行器异常: " + resolveMessage(cause instanceof Exception ex ? ex : new RuntimeException(cause)), 1024));
            execution.setFinishedAt(Instant.now());
            queryExecutionRepository.save(execution);
        } catch (Exception inner) {
            LOG.warn("failed to mark orphaned execution {} as FAILED", executionId, inner);
        }
    }

    private void markCanceled(QueryExecution execution, String message) {
        execution.setStatus(ExecEnums.ExecStatus.CANCELED);
        execution.setErrorMessage(truncate(message, 1024));
        execution.setFinishedAt(Instant.now());
        queryExecutionRepository.save(execution);
        recordCompletionAudit(execution, "CANCELED", message);
    }

    private boolean isFinalStatus(ExecEnums.ExecStatus status) {
        return status == ExecEnums.ExecStatus.SUCCESS || status == ExecEnums.ExecStatus.FAILED || status == ExecEnums.ExecStatus.CANCELED;
    }

    private void recordSubmitAudit(QueryExecution execution, SqlSubmitRequest request) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "提交 SQL 查询");
        if (execution.getDatasource() != null) {
            payload.put("datasource", execution.getDatasource());
        }
        if (execution.getConnection() != null) {
            payload.put("catalog", execution.getConnection());
        }
        if (request.schema() != null) {
            payload.put("schema", request.schema());
        }
        if (request.clientRequestId() != null) {
            payload.put("clientRequestId", request.clientRequestId());
        }
        if (request.fetchSize() != null) {
            payload.put("fetchSize", request.fetchSize());
        }
        if (request.dryRun() != null) {
            payload.put("dryRun", request.dryRun());
        }
        String sql = truncate(request.sqlText(), 2048);
        if (sql != null && !sql.isBlank()) {
            payload.put("sqlText", sql);
        }
        payload.put("status", execution.getStatus() != null ? execution.getStatus().name() : ExecEnums.ExecStatus.PENDING.name());
        auditService.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.SUCCESS, execution.getId().toString(), payload);
        // T20: rich SUBMIT audit (with rewrittenHash) is emitted in executeQueued after validation; no duplicate here.
    }

    private void recordCancelAudit(QueryExecution execution, Principal principal) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "停止 SQL 查询");
        if (principal != null && principal.getName() != null && !principal.getName().isBlank()) {
            payload.put("requestedBy", principal.getName());
        }
        if (execution.getTrinoQueryId() != null) {
            payload.put("trinoQueryId", execution.getTrinoQueryId());
        }
        if (execution.getElapsedMs() != null) {
            payload.put("elapsedMs", execution.getElapsedMs());
        }
        if (execution.getRowCount() != null) {
            payload.put("rowCount", execution.getRowCount());
        }
        if (execution.getBytesProcessed() != null) {
            payload.put("bytesProcessed", execution.getBytesProcessed());
        }
        payload.put("status", execution.getStatus() != null ? execution.getStatus().name() : ExecEnums.ExecStatus.CANCELED.name());
        auditService.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.SUCCESS, execution.getId().toString(), payload);
        // T20: structured action constant + reason for forward-compat with T18 timeout path
        java.util.Map<String, Object> cancelPayload = new java.util.LinkedHashMap<>();
        cancelPayload.put("reason", "user");
        cancelPayload.put("actionCode", SqlIdeAuditActions.SQL_EXECUTE_CANCEL);
        auditService.auditAction("SQL_IDE_EXECUTE_CANCEL", AuditStage.SUCCESS, execution.getId().toString(), cancelPayload);
    }

    private void recordCompletionAudit(QueryExecution execution, String phase, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "SQL 查询完成");
        payload.put("phase", phase);
        payload.put("status", execution.getStatus() != null ? execution.getStatus().name() : phase);
        if (execution.getRowCount() != null) {
            payload.put("rowCount", execution.getRowCount());
        }
        if (execution.getElapsedMs() != null) {
            payload.put("elapsedMs", execution.getElapsedMs());
        }
        if (StringUtils.hasText(message)) {
            payload.put("message", truncate(message, 1024));
        }
        auditService.auditAction("SQL_QUERY_READ", AuditStage.SUCCESS, execution.getId().toString(), payload);
        // T20: structured action constant with typed fields
        java.util.Map<String, Object> completePayload = new java.util.LinkedHashMap<>();
        completePayload.put("status", phase);
        completePayload.put("rows", execution.getRowCount() == null ? -1L : execution.getRowCount());
        completePayload.put("elapsedMs", execution.getElapsedMs() == null ? -1L : execution.getElapsedMs());
        completePayload.put("actionCode", SqlIdeAuditActions.SQL_EXECUTE_COMPLETE);
        auditService.auditAction("SQL_IDE_EXECUTE_EXECUTE", ("FAILED".equals(phase) || "FAIL".equals(phase)) ? AuditStage.FAIL : AuditStage.SUCCESS, execution.getId().toString(), completePayload);
    }

    private String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() <= maxLen) {
            return trimmed;
        }
        return trimmed.substring(0, maxLen);
    }

    private List<String> normalizeHeaders(Object raw) {
        if (raw instanceof List<?> list) {
            List<String> headers = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    String text = String.valueOf(item).trim();
                    if (!text.isEmpty()) {
                        headers.add(text);
                    }
                }
            }
            return headers;
        }
        return List.of();
    }

    private List<Map<String, Object>> normalizeRows(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return new ArrayList<>();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (entry.getKey() != null) {
                        row.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private String buildStoredResultJson(List<String> headers, List<Map<String, Object>> rows, long rowCount, Object columnMeta) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("headers", headers);
        payload.put("rows", rows);
        payload.put("rowCount", rowCount);
        if (columnMeta != null) payload.put("columnMeta", columnMeta);
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            return null;
        }
    }

    private SqlResultPreview parsePreview(String json) {
        StoredResult stored = parseStoredResult(json);
        int upper = Math.min(stored.rows().size(), PREVIEW_LIMIT);
        List<Map<String, Object>> previewRows = upper <= 0 ? List.of() : new ArrayList<>(stored.rows().subList(0, upper));
        return new SqlResultPreview(stored.headers(), previewRows, stored.rowCount(), stored.rowCount() > PREVIEW_LIMIT);
    }

    private StoredResult parseStoredResult(String json) {
        if (!StringUtils.hasText(json)) {
            return new StoredResult(List.of(), List.of(), 0L);
        }
        try {
            Map<?, ?> payload = objectMapper.readValue(json, Map.class);
            List<String> headers = normalizeHeaders(payload.get("headers"));
            List<Map<String, Object>> rows = normalizeRows(payload.get("rows"));
            Long rowCountRaw = extractLong(payload.get("rowCount"));
            long rowCount = rowCountRaw != null ? rowCountRaw : rows.size();
            return new StoredResult(headers, rows, rowCount);
        } catch (Exception ex) {
            return new StoredResult(List.of(), List.of(), 0L);
        }
    }

    private Long extractLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return null;
    }

    private String resolveMessage(Exception ex) {
        String message = ex.getMessage();
        if (message != null) {
            return message;
        }
        return ex.getClass().getSimpleName();
    }

    private int normalizePageSize(Integer pageSize) {
        if (pageSize == null || pageSize <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(pageSize, MAX_PAGE_SIZE);
    }

    private String datasetLabel(CatalogDataset dataset) {
        if (dataset == null) {
            return "unknown";
        }
        if (StringUtils.hasText(dataset.getName())) {
            return dataset.getName().trim();
        }
        if (StringUtils.hasText(dataset.getHiveDatabase()) && StringUtils.hasText(dataset.getHiveTable())) {
            return dataset.getHiveDatabase().trim() + "." + dataset.getHiveTable().trim();
        }
        if (StringUtils.hasText(dataset.getHiveTable())) {
            return dataset.getHiveTable().trim();
        }
        return dataset.getId() != null ? dataset.getId().toString() : "unknown";
    }

    private UUID parseDatasourceId(String datasource) {
        if (!StringUtils.hasText(datasource)) {
            return null;
        }
        try {
            return UUID.fromString(datasource);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private QueryExecution awaitExecutionVisibility(UUID executionId) {
        for (int attempt = 0; attempt < EXECUTION_VISIBILITY_RETRIES; attempt++) {
            QueryExecution execution = queryExecutionRepository.findById(executionId).orElse(null);
            if (execution != null) {
                return execution;
            }
            if (attempt + 1 >= EXECUTION_VISIBILITY_RETRIES || cancelRequested.contains(executionId)) {
                break;
            }
            try {
                Thread.sleep(EXECUTION_VISIBILITY_RETRY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return null;
    }

    /**
     * Resolve the execution engine from the datasource id string.
     * Falls back to {@link ExecEnums.ExecEngine#POSTGRESQL} when the datasource cannot be
     * resolved (the only engine deployed in this environment).
     */
    private ExecEnums.ExecEngine resolveEngine(String datasourceId) {
        if (datasourceId == null) {
            return ExecEnums.ExecEngine.POSTGRESQL;
        }
        UUID id;
        try {
            id = UUID.fromString(datasourceId);
        } catch (IllegalArgumentException ex) {
            return ExecEnums.ExecEngine.POSTGRESQL;
        }
        return infraDataSourceRepository
            .findById(id)
            .map(ds -> {
                if (ds.getType() == null) return ExecEnums.ExecEngine.POSTGRESQL;
                String type = ds.getType().trim().toUpperCase(java.util.Locale.ROOT);
                return switch (type) {
                    case "HIVE", "INCEPTOR" -> ExecEnums.ExecEngine.HIVE;
                    case "POSTGRESQL", "POSTGRES", "JDBC" -> ExecEnums.ExecEngine.POSTGRESQL;
                    default -> {
                        LOG.warn("Unknown datasource type '{}' for datasource {}, defaulting to POSTGRESQL",
                            type, ds.getId());
                        yield ExecEnums.ExecEngine.POSTGRESQL;
                    }
                };
            })
            .orElse(ExecEnums.ExecEngine.POSTGRESQL);
    }

    private record StoredResult(List<String> headers, List<Map<String, Object>> rows, long rowCount) {}
}
