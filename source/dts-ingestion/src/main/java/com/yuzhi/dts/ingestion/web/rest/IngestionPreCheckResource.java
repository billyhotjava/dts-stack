package com.yuzhi.dts.ingestion.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.dto.ColumnInfo;
import com.yuzhi.dts.ingestion.service.dto.ParseResult;
import com.yuzhi.dts.ingestion.service.etl.CsvParseService;
import com.yuzhi.dts.ingestion.service.etl.ExcelParseService;
import com.yuzhi.dts.ingestion.service.etl.JsonParseService;
import com.yuzhi.dts.ingestion.service.etl.LogParseService;
import com.yuzhi.dts.ingestion.service.etl.StagingTableService;
import com.yuzhi.dts.ingestion.service.etl.FileUploadService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * REST controller for Excel pre-check flow on ingestion tasks.
 * Handles structural parsing, staging, governance quality pre-check, and submission.
 */
@RestController
@RequestMapping("/api/ingestion/tasks")
public class IngestionPreCheckResource {

    private static final Logger log = LoggerFactory.getLogger(IngestionPreCheckResource.class);

    private final IngestionTaskRepository taskRepository;
    private final ExcelParseService excelParseService;
    private final CsvParseService csvParseService;
    private final StagingTableService stagingTableService;
    private final PlatformInfraClient platformInfraClient;
    private final FileUploadService fileUploadService;
    private JsonParseService jsonParseService;
    private LogParseService logParseService;
    private com.yuzhi.dts.ingestion.service.IngestionAccessContractService accessContractService;

    public IngestionPreCheckResource(
        IngestionTaskRepository taskRepository,
        ExcelParseService excelParseService,
        CsvParseService csvParseService,
        StagingTableService stagingTableService,
        PlatformInfraClient platformInfraClient,
        FileUploadService fileUploadService
    ) {
        this.taskRepository = taskRepository;
        this.excelParseService = excelParseService;
        this.csvParseService = csvParseService;
        this.stagingTableService = stagingTableService;
        this.platformInfraClient = platformInfraClient;
        this.fileUploadService = fileUploadService;
    }

    @Autowired
    void setAccessContractService(com.yuzhi.dts.ingestion.service.IngestionAccessContractService accessContractService) {
        this.accessContractService = accessContractService;
    }

    @Autowired(required = false)
    void setJsonParseService(JsonParseService jsonParseService) {
        this.jsonParseService = jsonParseService;
    }

    @Autowired(required = false)
    void setLogParseService(LogParseService logParseService) {
        this.logParseService = logParseService;
    }

    // ----- DTOs for request / response -----

    public record ParseResponse(
        int totalRows,
        List<ColumnInfo> columns,
        String stagingTableName,
        int builtInErrorCount
    ) {}

    public record UpdateCellRequest(String column, String value) {}

    public record PreCheckResponse(
        String status,
        int totalRules,
        int passedRules,
        int failedRules,
        List<String> failedRuleNames,
        int totalRows,
        int passedRows,
        int failedRows
    ) {}

    private record DraftTaskContext(
        IngestionTask persistedTask,
        IngestionTask workingTask,
        boolean revisionBacked
    ) {}

    // ----- Endpoints -----

    /**
     * POST /api/ingestion/tasks/{id}/parse
     * Parse the uploaded Excel file, create a staging table, run built-in checks.
     */
    @PostMapping("/{id}/parse")
    @Transactional
    public ResponseEntity<ParseResponse> parse(@PathVariable Long id) {
        DraftTaskContext context = findDraftTaskContext(id, true);
        IngestionTask task = context.workingTask();

        // Get uploaded file path from sourceConfig._filePath
        String filePath = extractFilePath(task);
        if (filePath == null || filePath.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No uploaded file found for task " + id);
        }

        Path path = Paths.get(filePath);
        if (!Files.exists(path)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Uploaded file not found: " + filePath);
        }

        try {
            ParseResult parseResult;
            byte[] plain = fileUploadService.readPlainBytes(path);
            String sheetSelector = resolveSourceSheetSelector(task.getSourceConfig());
            String detectedType = resolveTaskFileType(task, path);
            if ("excel".equals(detectedType)) {
                if (StringUtils.hasText(sheetSelector)) {
                    excelParseService.validateFormulaCells(plain, sheetSelector);
                } else {
                    excelParseService.validateFormulaCells(plain);
                }
            }
            try (InputStream is = new ByteArrayInputStream(plain)) {
                if ("json".equals(detectedType)) {
                    JsonParseService parser = jsonParseService != null ? jsonParseService : new JsonParseService();
                    parseResult = parser.parse(is);
                } else if ("log".equals(detectedType)) {
                    LogParseService parser = logParseService != null ? logParseService : new LogParseService();
                    String logTemplate = resolveSourceConfigText(task.getSourceConfig(), "_logTemplate", "logTemplate");
                    String logRegex = resolveSourceConfigText(task.getSourceConfig(), "_logRegex", "logRegex");
                    parseResult = parser.parse(is, logTemplate, logRegex);
                } else if ("csv".equals(detectedType)) {
                    parseResult = csvParseService.parse(is);
                } else {
                    parseResult = excelParseService.parse(is, sheetSelector);
                }
            }

            if (task.getStagingTableName() != null && !task.getStagingTableName().isBlank()) {
                stagingTableService.drop(task.getStagingTableName());
            }
            UUID taskUuid = UUID.nameUUIDFromBytes(("ingestion-task-" + id).getBytes());
            String tableName = stagingTableService.create(taskUuid, id, parseResult.columns());
            stagingTableService.bulkInsert(tableName, parseResult.columns(), parseResult.rows());

            // Parsing is structural only. Business quality rules are resolved and
            // executed by the governance quality service in /pre-check.
            int errorCount = 0;

            // Update task
            task.setStagingTableName(tableName);
            task.setPreCheckStatus("PENDING");
            persistDraftState(context);

            return ResponseEntity.ok(new ParseResponse(
                parseResult.totalRows(),
                parseResult.columns(),
                tableName,
                errorCount
            ));
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("Failed to parse file for task {}", id, e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to parse file: " + e.getMessage());
        }
    }

    /**
     * POST /api/ingestion/tasks/{id}/pre-check
     * Run governance quality rules on the staging table data by calling
     * dts-platform's governance pre-check API via internal REST.
     */
    @PostMapping("/{id}/pre-check")
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public ResponseEntity<PreCheckResponse> preCheck(@PathVariable Long id) {
        DraftTaskContext context = findDraftTaskContext(id, true);
        IngestionTask task = context.workingTask();

        String tableName = task.getStagingTableName();
        if (tableName == null || tableName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "No staging table found. Run /parse first.");
        }

        task.setPreCheckStatus("CHECKING");

        try {
            UUID datasetId = extractPreCheckDatasetId(task);
            if (datasetId == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No target dataset configured for pre-check");
            }
            // Count rows via staging table query
            int totalRows = countStagingRows(tableName);

            Map<String, Object> result = platformInfraClient.preCheckStagingData(
                tableName, datasetId, totalRows);

            int passedRows = toInt(result.get("passedRows"));
            int failedRows = toInt(result.get("failedRows"));
            int total = result.containsKey("totalRows") ? toInt(result.get("totalRows")) : totalRows;

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> errorsByRule =
                result.get("errorsByRule") instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();

            List<Map<String, Object>> failedRuleResults = errorsByRule.stream()
                .filter(rule -> toInt(rule.get("failCount")) > 0)
                .toList();
            List<String> failedRuleNames = failedRuleResults.stream()
                .map(r -> r.get("ruleName"))
                .filter(n -> n != null)
                .map(String::valueOf)
                .toList();

            int failedRules = result.containsKey("failedRules")
                ? toInt(result.get("failedRules"))
                : failedRuleResults.size();
            int passedRules = result.containsKey("passedRules") ? toInt(result.get("passedRules")) : 0;
            int totalRules = result.containsKey("totalRules")
                ? toInt(result.get("totalRules"))
                : passedRules + failedRules;

            String status = failedRows > 0 || failedRules > 0 ? "FAILED" : "PASSED";
            task.setPreCheckStatus(status);
            persistDraftState(context);

            return ResponseEntity.ok(new PreCheckResponse(
                status,
                totalRules,
                passedRules,
                failedRules,
                failedRuleNames,
                total,
                passedRows,
                failedRows
            ));
        } catch (ResponseStatusException e) {
            task.setPreCheckStatus("FAILED");
            persistDraftState(context);
            throw e;
        } catch (Exception e) {
            log.error("Pre-check failed for task {} via platform API: {}", id, e.getMessage());
            task.setPreCheckStatus("FAILED");
            persistDraftState(context);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "Quality pre-check service unavailable: " + e.getMessage());
        }
    }

    /**
     * PUT /api/ingestion/tasks/{id}/staging/{rowNum}
     * Update a cell in the staging table.
     */
    @PutMapping("/{id}/staging/{rowNum}")
    @Transactional
    public ResponseEntity<Map<String, Object>> updateCell(
        @PathVariable Long id,
        @PathVariable int rowNum,
        @RequestBody UpdateCellRequest request
    ) {
        DraftTaskContext context = findDraftTaskContext(id, true);
        IngestionTask task = context.workingTask();

        String tableName = task.getStagingTableName();
        if (tableName == null || tableName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "No staging table found. Run /parse first.");
        }

        stagingTableService.updateCell(tableName, rowNum, request.column(), request.value());
        // Any manual correction invalidates only the optional quality result. The
        // ingestion plan remains active and executable without rerunning this check.
        task.setPreCheckStatus("PENDING");
        persistDraftState(context);

        return ResponseEntity.ok(Map.of(
            "rowNum", rowNum,
            "column", request.column(),
            "value", request.value()
        ));
    }

    /**
     * GET /api/ingestion/tasks/{id}/staging
     * Query parsed staging rows. Use errorsOnly=true to list bad rows.
     */
    @GetMapping("/{id}/staging")
    public ResponseEntity<Page<Map<String, Object>>> getStagingRows(
        @PathVariable Long id,
        @RequestParam(value = "errorsOnly", defaultValue = "false") boolean errorsOnly,
        Pageable pageable
    ) {
        IngestionTask task = findDraftTaskContext(id, false).workingTask();
        String tableName = requireStagingTable(task);
        return ResponseEntity.ok(stagingTableService.query(tableName, errorsOnly, pageable));
    }

    /**
     * GET /api/ingestion/tasks/{id}/staging/errors/summary
     * Return bad-row counts and samples for the execution/detail page.
     */
    @GetMapping("/{id}/staging/errors/summary")
    public ResponseEntity<StagingTableService.StagingErrorSummary> getBadRowSummary(
        @PathVariable Long id,
        @RequestParam(value = "limit", defaultValue = "20") int limit
    ) {
        IngestionTask task = findDraftTaskContext(id, false).workingTask();
        String tableName = requireStagingTable(task);
        return ResponseEntity.ok(stagingTableService.summarizeErrors(tableName, limit));
    }

    /**
     * GET /api/ingestion/tasks/{id}/staging/errors/download
     * Download current bad rows as CSV for offline fix and re-import.
     */
    @GetMapping(value = "/{id}/staging/errors/download", produces = "text/csv")
    public ResponseEntity<byte[]> downloadBadRows(@PathVariable Long id) {
        IngestionTask task = findDraftTaskContext(id, false).workingTask();
        String tableName = requireStagingTable(task);
        byte[] csv = stagingTableService.exportErrorRowsCsv(tableName);
        return ResponseEntity.ok()
            .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"bad_rows_task_" + id + ".csv\"")
            .body(csv);
    }

    /**
     * POST /api/ingestion/tasks/{id}/re-check
     * Re-run pre-check on edited staging data (same flow as pre-check).
     * After user fixes cells via PUT /staging/{rowNum}, this re-validates
     * the staging table against governance quality rules.
     */
    @PostMapping("/{id}/re-check")
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public ResponseEntity<PreCheckResponse> reCheck(@PathVariable Long id) {
        return preCheck(id);
    }

    /** Legacy direct-to-ODS submit endpoint retained only as an explicit compatibility tombstone. */
    @PostMapping("/{id}/submit")
    @Transactional
    public ResponseEntity<Map<String, Object>> submit(@PathVariable Long id) {
        throw new ResponseStatusException(
            HttpStatus.GONE,
            "Legacy staging submit has been removed; use /api/ingestion/tasks/{id}/admit then /execute"
        );
    }

    /**
     * DELETE /api/ingestion/tasks/{id}/staging
     * Drop the staging table and clear pre-check state.
     */
    @DeleteMapping("/{id}/staging")
    @Transactional
    public ResponseEntity<Void> dropStaging(@PathVariable Long id) {
        DraftTaskContext context = findDraftTaskContext(id, true);
        IngestionTask task = context.workingTask();

        String tableName = task.getStagingTableName();
        if (tableName != null && !tableName.isBlank()) {
            stagingTableService.drop(tableName);
        }

        task.setStagingTableName(null);
        task.setPreCheckStatus(null);
        persistDraftState(context);

        return ResponseEntity.noContent().build();
    }

    // ----- Helpers -----

    private IngestionTask findTaskOrThrow(Long id) {
        return taskRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found: " + id));
    }

    private DraftTaskContext findDraftTaskContext(Long id, boolean requireDraftForActiveTask) {
        IngestionTask persisted = findTaskOrThrow(id);
        if (accessContractService == null) {
            return new DraftTaskContext(persisted, persisted, false);
        }
        java.util.Optional<com.yuzhi.dts.ingestion.domain.IngestionTaskRevision> draft =
            accessContractService.findLatestDraftRevision(id);
        if (draft.isPresent()) {
            return new DraftTaskContext(persisted, accessContractService.materializeLatestDraft(persisted), true);
        }
        if (requireDraftForActiveTask && "active".equalsIgnoreCase(persisted.getStatus())) {
            // Quality detection is an optional side flow. It may attach staging
            // evidence to an active plan, but it never changes the active runtime
            // configuration or blocks ingestion.
            return new DraftTaskContext(persisted, persisted, false);
        }
        return new DraftTaskContext(persisted, persisted, false);
    }

    private void persistDraftState(DraftTaskContext context) {
        if (context.revisionBacked() && accessContractService != null) {
            accessContractService.recordDraftRevision(context.workingTask(), null, true);
            return;
        }
        taskRepository.save(context.workingTask());
    }

    private String resolveTaskFileType(IngestionTask task, Path path) {
        if (task.getSourceConfig() != null) {
            for (String key : List.of("_fileType", "fileType")) {
                String val = task.getSourceConfig().path(key).asText(null);
                String mapped = mapStructuredFileType(val);
                if (mapped != null) {
                    return mapped;
                }
            }
        }
        if (task.getSourceType() != null) {
            String mapped = mapStructuredFileType(task.getSourceType());
            if ("json".equals(mapped) || "log".equals(mapped) || "csv".equals(mapped)) {
                return mapped;
            }
        }
        String fileName = path.getFileName() == null ? "" : stripEncryptionSuffix(path.getFileName().toString().toLowerCase(java.util.Locale.ROOT));
        if (fileName.endsWith(".json") || fileName.endsWith(".jsonl") || fileName.endsWith(".ndjson")) {
            return "json";
        }
        if (fileName.endsWith(".log") || fileName.endsWith(".txt")) {
            return "log";
        }
        return isCsvTask(task, path) ? "csv" : "excel";
    }

    private String mapStructuredFileType(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String normalized = stripEncryptionSuffix(value.trim()).toLowerCase(java.util.Locale.ROOT);
        if ("json".equals(normalized) || "jsonl".equals(normalized) || "ndjson".equals(normalized) || "jsonreader".equals(normalized)) {
            return "json";
        }
        if ("log".equals(normalized) || "logreader".equals(normalized)) {
            return "log";
        }
        if (isCsvLikeFileType(normalized)) {
            return "csv";
        }
        if ("excel".equals(normalized) || "xlsx".equals(normalized) || "xls".equals(normalized) || "excelreader".equals(normalized)) {
            return "excel";
        }
        return null;
    }

    private String resolveSourceConfigText(JsonNode sourceConfig, String... keys) {
        if (sourceConfig == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            String val = sourceConfig.path(key).asText(null);
            if (StringUtils.hasText(val)) {
                return val.trim();
            }
        }
        return null;
    }

    private boolean isCsvTask(IngestionTask task, Path path) {
        if (task.getSourceConfig() != null) {
            String fileType = task.getSourceConfig().path("_fileType").asText(null);
            if (isCsvLikeFileType(fileType)) {
                return true;
            }
            if (StringUtils.hasText(fileType)) {
                return false;
            }
            String legacyFileType = task.getSourceConfig().path("fileType").asText(null);
            if (isCsvLikeFileType(legacyFileType)) {
                return true;
            }
            if (StringUtils.hasText(legacyFileType)) {
                return false;
            }
        }
        if (task.getSourceType() != null) {
            String lower = task.getSourceType().toLowerCase(java.util.Locale.ROOT);
            if (isCsvLikeFileType(lower)) {
                return true;
            }
        }
        String fileName = path.getFileName() == null ? "" : stripEncryptionSuffix(path.getFileName().toString().toLowerCase(java.util.Locale.ROOT));
        return fileName.endsWith(".csv") || fileName.endsWith(".tsv") || fileName.endsWith(".txt") || fileName.endsWith(".text");
    }

    private String requireStagingTable(IngestionTask task) {
        String tableName = task.getStagingTableName();
        if (tableName == null || tableName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "暂存表不存在，请先执行文件解析");
        }
        return tableName;
    }

    private int countStagingRows(String tableName) {
        return stagingTableService.countRows(tableName);
    }

    private int toInt(Object value) {
        if (value == null) return 0;
        if (value instanceof Number num) return num.intValue();
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String extractFilePath(IngestionTask task) {
        JsonNode sourceConfig = task.getSourceConfig();
        if (sourceConfig == null) {
            return null;
        }
        // Try host/container keys consistently with upload persistence, then legacy keys.
        JsonNode filePathNode = sourceConfig.get("hostPath");
        if (filePathNode == null) {
            filePathNode = sourceConfig.get("_containerPath");
        }
        if (filePathNode == null) {
            filePathNode = sourceConfig.get("containerPath");
        }
        if (filePathNode == null) {
            filePathNode = sourceConfig.get("_filePath");
        }
        if (filePathNode == null) {
            filePathNode = sourceConfig.get("filePath");
        }
        if (filePathNode == null) {
            filePathNode = sourceConfig.get("path");
        }
        return filePathNode != null ? filePathNode.asText() : null;
    }

    private boolean isCsvLikeFileType(String value) {
        if (!org.springframework.util.StringUtils.hasText(value)) {
            return false;
        }
        String normalized = stripEncryptionSuffix(value.trim()).toLowerCase(java.util.Locale.ROOT);
        return "csv".equals(normalized) || "tsv".equals(normalized) || "txt".equals(normalized) || "text".equals(normalized) || "txtfilereader".equals(normalized);
    }

    private String resolveSourceSheetSelector(JsonNode sourceConfig) {
        if (sourceConfig == null) {
            return null;
        }
        for (String key : List.of("_sheetName", "sheetName", "_sourceSheet", "sourceSheet", "sheet")) {
            String sheet = sourceConfig.path(key).asText(null);
            if (StringUtils.hasText(sheet)) {
                return sheet.trim();
            }
        }
        JsonNode sheetIndex = sourceConfig.path("_sheetIndex");
        if (sheetIndex.isMissingNode() || sheetIndex.isNull()) {
            sheetIndex = sourceConfig.path("sheetIndex");
        }
        if (sheetIndex.isInt()) {
            return String.valueOf(sheetIndex.intValue());
        }
        if (sheetIndex.isTextual() && StringUtils.hasText(sheetIndex.asText())) {
            return sheetIndex.asText().trim();
        }
        return null;
    }

    private String stripEncryptionSuffix(String value) {
        if (!org.springframework.util.StringUtils.hasText(value)) {
            return value;
        }
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".enc") ? lower.substring(0, lower.length() - 4) : value;
    }

    private UUID extractPreCheckDatasetId(IngestionTask task) {
        if (accessContractService != null && task != null && task.getId() != null) {
            try {
                java.util.Optional<UUID> revisionDataset = accessContractService.findQualityDatasetId(task.getId(), task.getStatus());
                if (revisionDataset.isPresent()) {
                    return revisionDataset.get();
                }
            } catch (IllegalArgumentException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
            }
        }
        JsonNode sourceConfig = task.getSourceConfig();
        if (sourceConfig != null) {
            JsonNode datasetNode = sourceConfig.get("_datasetId");
            if (datasetNode == null) {
                datasetNode = sourceConfig.get("datasetId");
            }
            if (datasetNode != null && !datasetNode.asText("").isBlank()) {
                try {
                    return UUID.fromString(datasetNode.asText());
                } catch (IllegalArgumentException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid target dataset id for pre-check");
                }
            }
        }
        return null;
    }
}
