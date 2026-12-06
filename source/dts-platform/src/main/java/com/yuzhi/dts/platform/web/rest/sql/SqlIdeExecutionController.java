package com.yuzhi.dts.platform.web.rest.sql;

import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.explore.QueryExecution;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.audit.SqlIdeAuditActions;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.service.security.SecurityGuardException;
import com.yuzhi.dts.platform.service.sql.SqlExecutionExportRateLimiter;
import com.yuzhi.dts.platform.service.sql.SqlResultStreamService;
import com.yuzhi.dts.platform.service.sql.dto.ColumnMetaDto;
import com.yuzhi.dts.platform.service.sql.dto.QueryLogDto;
import com.yuzhi.dts.platform.service.sql.dto.ResultMetaDto;
import com.yuzhi.dts.platform.service.sql.dto.ResultPageDto;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * REST endpoints for v2 chunked result access (Sprint-11 F4 T16).
 *
 * <p>GET /api/sql/v2/executions/{id}/meta  — column metadata + row/chunk counts
 * <p>GET /api/sql/v2/executions/{id}/page  — paginated rows from chunked storage
 *
 * <p>Audit codes are catalogued under {@code explore.sqlIde}; see
 * {@link SqlIdeAuditActions} for the canonical {@code SQL_IDE_*} identifiers.
 */
@RestController
@RequestMapping("/api/sql/v2/executions")
public class SqlIdeExecutionController {

    private final SqlResultStreamService streamService;
    private final AuditService auditService;
    private final SqlExecutionExportRateLimiter rateLimiter;
    private final QueryExecutionRepository executionRepository;
    private final CatalogDatasetRepository datasetRepository;
    private final AccessChecker accessChecker;
    private final DatasetRowColumnPolicyEvaluator policyEvaluator;
    private final ObjectMapper objectMapper;

    public SqlIdeExecutionController(
        SqlResultStreamService streamService,
        AuditService auditService,
        SqlExecutionExportRateLimiter rateLimiter,
        QueryExecutionRepository executionRepository,
        CatalogDatasetRepository datasetRepository,
        AccessChecker accessChecker
    ) {
        this(streamService, auditService, rateLimiter, executionRepository, datasetRepository, accessChecker, null, null);
    }

    @Autowired
    public SqlIdeExecutionController(
        SqlResultStreamService streamService,
        AuditService auditService,
        SqlExecutionExportRateLimiter rateLimiter,
        QueryExecutionRepository executionRepository,
        CatalogDatasetRepository datasetRepository,
        AccessChecker accessChecker,
        @Nullable DatasetRowColumnPolicyEvaluator policyEvaluator,
        @Nullable ObjectMapper objectMapper
    ) {
        this.streamService = streamService;
        this.auditService = auditService;
        this.rateLimiter = rateLimiter;
        this.executionRepository = executionRepository;
        this.datasetRepository = datasetRepository;
        this.accessChecker = accessChecker;
        this.policyEvaluator = policyEvaluator;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    @GetMapping("/{id}/meta")
    public ApiResponse<ResultMetaDto> getMeta(@PathVariable UUID id) {
        ResultMetaDto meta = streamService.getMeta(id);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("executionId", id.toString());
        if (meta != null) {
            payload.put("rowCount", meta.totalRows());
            payload.put("truncated", meta.truncated());
            if (meta.elapsedMs() != null) {
                payload.put("elapsedMs", meta.elapsedMs());
            }
        }
        auditService.auditAction(SqlIdeAuditActions.CODE_EXECUTION_META_VIEW, AuditStage.SUCCESS, id.toString(), payload);
        return ApiResponses.ok(meta);
    }

    @GetMapping("/{id}/page")
    public ApiResponse<ResultPageDto> getPage(
        @PathVariable UUID id,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "200") int size
    ) {
        ResultPageDto pageDto = streamService.getPage(id, page, size);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("executionId", id.toString());
        payload.put("page", page);
        payload.put("size", size);
        if (pageDto != null) {
            payload.put("returnedRows", pageDto.rows() == null ? 0 : pageDto.rows().size());
        }
        auditService.auditAction(SqlIdeAuditActions.CODE_EXECUTION_PAGE_VIEW, AuditStage.SUCCESS, id.toString(), payload);
        return ApiResponses.ok(pageDto);
    }

    @GetMapping("/{id}/log")
    public ApiResponse<QueryLogDto> log(@PathVariable UUID id) {
        return ApiResponses.ok(streamService.getLog(id));
    }

    @GetMapping("/{id}/export")
    public ResponseEntity<StreamingResponseBody> export(
        @PathVariable UUID id,
        @RequestParam(defaultValue = "csv") String format
    ) {
        ExportContext exportContext = requireExportAllowed(id);
        QueryExecution execution = exportContext.execution();
        List<CatalogDataset> datasets = exportContext.datasets();
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        if (!rateLimiter.tryAcquire(user)) {
            auditService.auditAction(
                SqlIdeAuditActions.CODE_RESULT_EXPORT,
                AuditStage.FAIL,
                id.toString(),
                Map.of("reason", "rate-limited", "format", format == null ? "" : format)
            );
            return ResponseEntity.status(429).build();
        }
        String fmt = format == null ? "csv" : format.toLowerCase(Locale.ROOT);
        String contentType;
        String ext;
        switch (fmt) {
            case "csv" -> { contentType = "text/csv; charset=utf-8"; ext = "csv"; }
            case "json" -> { contentType = "application/json"; ext = "json"; }
            case "xlsx", "excel" -> { contentType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"; ext = "xlsx"; }
            default -> {
                auditService.auditAction(
                    SqlIdeAuditActions.CODE_RESULT_EXPORT,
                    AuditStage.FAIL,
                    id.toString(),
                    Map.of("reason", "unsupported-format", "format", format)
                );
                return ResponseEntity.badRequest().build();
            }
        }
        DatasetRowColumnPolicyEvaluator.PolicySnapshot exportPolicy = policyEvaluator != null
            ? policyEvaluator.mergePolicySnapshots(
                datasets.stream().map(ds -> policyEvaluator.evaluate(ds, null)).toList()
            )
            : null;
        boolean hasActiveMasking = exportPolicy != null
            && !exportPolicy.bypassed()
            && !exportPolicy.maskingStrategies().isEmpty();
        final ResultMetaDto preloadedMeta;
        if (hasActiveMasking) {
            preloadedMeta = streamService.getMeta(id);
            List<String> metaHeaders = (preloadedMeta != null && preloadedMeta.columns() != null)
                ? preloadedMeta.columns().stream().map(ColumnMetaDto::name).toList()
                : null;
            try {
                exportPolicy = policyEvaluator.resolveProjectionPolicy(
                    execution.getSqlText(),
                    datasets,
                    metaHeaders,
                    null
                );
            } catch (SecurityGuardException ex) {
                auditService.auditAction(
                    SqlIdeAuditActions.CODE_RESULT_EXPORT,
                    AuditStage.FAIL,
                    id.toString(),
                    Map.of("reason", ex.getMessage())
                );
                throw new AccessDeniedException(ex.getMessage(), ex);
            }
        } else {
            preloadedMeta = null;
        }
        final DatasetRowColumnPolicyEvaluator.PolicySnapshot finalExportPolicy = exportPolicy;
        boolean applyExportMasking = finalExportPolicy != null
            && !finalExportPolicy.bypassed()
            && !finalExportPolicy.maskingStrategies().isEmpty();

        StreamingResponseBody body = out -> {
            if (applyExportMasking) {
                exportMasked(id, fmt, preloadedMeta, finalExportPolicy, out);
                return;
            }
            switch (fmt) {
                case "json" -> streamService.exportJson(id, out);
                case "xlsx", "excel" -> streamService.exportExcel(id, out);
                default -> streamService.exportCsv(id, out); // fmt already validated above
            }
        };
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("executionId", id.toString());
        payload.put("format", ext);
        auditService.auditAction(SqlIdeAuditActions.CODE_RESULT_EXPORT, AuditStage.SUCCESS, id + ":" + ext, payload);
        return ResponseEntity
            .ok()
            .header("Content-Type", contentType)
            .header("Content-Disposition", "attachment; filename=execution-" + id.toString().substring(0, 8) + "." + ext)
            .body(body);
    }

    private void exportMasked(
        UUID executionId,
        String fmt,
        @Nullable ResultMetaDto preloadedMeta,
        DatasetRowColumnPolicyEvaluator.PolicySnapshot exportPolicy,
        OutputStream out
    ) throws IOException {
        ResultMetaDto meta = preloadedMeta != null ? preloadedMeta : streamService.getMeta(executionId);
        if (meta == null || meta.columns() == null || meta.columns().isEmpty()) {
            switch (fmt) {
                case "json" -> streamService.exportJson(executionId, out);
                case "xlsx", "excel" -> streamService.exportExcel(executionId, out);
                default -> streamService.exportCsv(executionId, out);
            }
            return;
        }
        List<ColumnMetaDto> columns = meta.columns();
        List<String> headers = columns.stream().map(ColumnMetaDto::name).toList();
        switch (fmt) {
            case "json" -> exportMaskedJson(executionId, meta, headers, exportPolicy, out);
            case "xlsx", "excel" -> exportMaskedExcel(executionId, meta, headers, exportPolicy, out);
            default -> exportMaskedCsv(executionId, meta, headers, exportPolicy, out);
        }
    }

    private void exportMaskedCsv(
        UUID executionId,
        ResultMetaDto meta,
        List<String> headers,
        DatasetRowColumnPolicyEvaluator.PolicySnapshot exportPolicy,
        OutputStream out
    ) throws IOException {
        out.write(0xEF);
        out.write(0xBB);
        out.write(0xBF);
        PrintWriter writer = new PrintWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        writer.println(headers.stream().map(SqlIdeExecutionController::escapeCsv).reduce((a, b) -> a + "," + b).orElse(""));
        try (var stream = streamService.streamRange(executionId, 0, meta.totalRows())) {
            stream.forEach(rawRow -> {
                Map<String, Object> row = copyAndMaskRow(rawRow, headers, exportPolicy);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < headers.size(); i++) {
                    if (i > 0) sb.append(',');
                    Object v = row.get(headers.get(i));
                    sb.append(escapeCsv(v == null ? "" : String.valueOf(v)));
                }
                writer.println(sb);
            });
        }
        writer.flush();
    }

    private void exportMaskedJson(
        UUID executionId,
        ResultMetaDto meta,
        List<String> headers,
        DatasetRowColumnPolicyEvaluator.PolicySnapshot exportPolicy,
        OutputStream out
    ) throws IOException {
        JsonFactory factory = objectMapper.getFactory();
        try (JsonGenerator gen = factory.createGenerator(out, JsonEncoding.UTF8);
             var stream = streamService.streamRange(executionId, 0, meta.totalRows())) {
            gen.writeStartArray();
            stream.forEach(rawRow -> {
                Map<String, Object> row = copyAndMaskRow(rawRow, headers, exportPolicy);
                try {
                    gen.writeStartObject();
                    for (String col : headers) {
                        gen.writeFieldName(col);
                        objectMapper.writeValue(gen, row.get(col));
                    }
                    gen.writeEndObject();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            gen.writeEndArray();
            gen.flush();
        }
    }

    private void exportMaskedExcel(
        UUID executionId,
        ResultMetaDto meta,
        List<String> headers,
        DatasetRowColumnPolicyEvaluator.PolicySnapshot exportPolicy,
        OutputStream out
    ) throws IOException {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(100);
             var stream = streamService.streamRange(executionId, 0, meta.totalRows())) {
            Sheet sheet = wb.createSheet("results");
            Row header = sheet.createRow(0);
            for (int i = 0; i < headers.size(); i++) {
                header.createCell(i).setCellValue(headers.get(i));
            }
            int[] rowIndex = { 1 };
            stream.forEach(rawRow -> {
                Map<String, Object> row = copyAndMaskRow(rawRow, headers, exportPolicy);
                Row r = sheet.createRow(rowIndex[0]++);
                for (int c = 0; c < headers.size(); c++) {
                    Object v = row.get(headers.get(c));
                    if (v == null) {
                        r.createCell(c).setBlank();
                    } else if (v instanceof Number n) {
                        r.createCell(c).setCellValue(n.doubleValue());
                    } else if (v instanceof Boolean b) {
                        r.createCell(c).setCellValue(b);
                    } else {
                        r.createCell(c).setCellValue(String.valueOf(v));
                    }
                }
            });
            wb.write(out);
        }
    }

    private Map<String, Object> copyAndMaskRow(
        Map<String, Object> rawRow,
        List<String> headers,
        DatasetRowColumnPolicyEvaluator.PolicySnapshot exportPolicy
    ) {
        Map<String, Object> mutable = rawRow == null ? new LinkedHashMap<>() : new LinkedHashMap<>(rawRow);
        policyEvaluator.applyMaskingIdempotent(exportPolicy, headers, mutable);
        return mutable;
    }

    private static String escapeCsv(String v) {
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            return '"' + v.replace("\"", "\"\"") + '"';
        }
        return v;
    }

    private ExportContext requireExportAllowed(UUID executionId) {
        var execution = executionRepository
            .findById(executionId)
            .orElseThrow(() -> new AccessDeniedException("asset_action_not_allowed:EXPORT"));
        Map<UUID, CatalogDataset> datasetsById = new LinkedHashMap<>();
        if (execution.getDatasetId() != null) {
            CatalogDataset bound = datasetRepository.findById(execution.getDatasetId()).orElse(null);
            if (bound == null) {
                auditService.auditAction(
                    SqlIdeAuditActions.CODE_RESULT_EXPORT,
                    AuditStage.FAIL,
                    executionId.toString(),
                    Map.of("reason", "DATASET_NOT_FOUND", "datasetId", execution.getDatasetId().toString())
                );
                throw new AccessDeniedException("asset_action_not_allowed:" + AssetAction.EXPORT.code());
            }
            UUID key = bound.getId() != null ? bound.getId() : execution.getDatasetId();
            datasetsById.put(key, bound);
        }
        if (policyEvaluator != null && StringUtils.hasText(execution.getSqlText())) {
            List<CatalogDataset> referenced = policyEvaluator.resolveReferencedDatasets(
                execution.getSqlText(),
                parseUuid(execution.getDatasource()),
                null,
                datasetRepository
            );
            for (CatalogDataset ref : referenced) {
                UUID key = ref.getId() != null ? ref.getId() : UUID.randomUUID();
                datasetsById.putIfAbsent(key, ref);
            }
        }
        if (datasetsById.isEmpty()) {
            auditService.auditAction(
                SqlIdeAuditActions.CODE_RESULT_EXPORT,
                AuditStage.FAIL,
                executionId.toString(),
                Map.of("reason", "ASSET_ACTION_NOT_ALLOWED", "action", AssetAction.EXPORT.code())
            );
            throw new AccessDeniedException("asset_action_not_allowed:" + AssetAction.EXPORT.code());
        }
        for (CatalogDataset ds : datasetsById.values()) {
            if (!accessChecker.canPerform(ds, AssetAction.EXPORT) || !accessChecker.canRead(ds)) {
                auditService.auditAction(
                    SqlIdeAuditActions.CODE_RESULT_EXPORT,
                    AuditStage.FAIL,
                    executionId.toString(),
                    Map.of("reason", "ASSET_ACTION_NOT_ALLOWED", "action", AssetAction.EXPORT.code())
                );
                throw new AccessDeniedException("asset_action_not_allowed:" + AssetAction.EXPORT.code());
            }
        }
        return new ExportContext(execution, List.copyOf(datasetsById.values()));
    }

    private record ExportContext(QueryExecution execution, List<CatalogDataset> datasets) {}

    private UUID parseUuid(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
