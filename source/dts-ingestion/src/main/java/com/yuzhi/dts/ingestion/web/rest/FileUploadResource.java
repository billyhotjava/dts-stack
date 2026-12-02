package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.dto.ColumnInfo;
import com.yuzhi.dts.ingestion.service.etl.FileUploadService;
import com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/ingestion/files")
public class FileUploadResource {

    private static final Logger LOG = LoggerFactory.getLogger(FileUploadResource.class);

    private static final String INFRA_MAINTAINER_EXPRESSION =
        "hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)";
    private static final String UPLOAD_TRACE_HEADER = "X-DTS-Upload-Trace";

    private final FileUploadService fileUploadService;
    private ManagedOdsTableWriter odsTableWriter;

    public FileUploadResource(FileUploadService fileUploadService) {
        this.fileUploadService = fileUploadService;
    }

    @Autowired(required = false)
    void setOdsTableWriter(ManagedOdsTableWriter odsTableWriter) {
        this.odsTableWriter = odsTableWriter;
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public FileUploadService.FileUploadResult uploadFile(
        @RequestPart("file") MultipartFile file,
        @RequestHeader(value = UPLOAD_TRACE_HEADER, required = false) String uploadTraceId
    ) {
        String traceId = resolveTraceId(uploadTraceId);
        LOG.info(
            "Ingestion upload request received: traceId={}, operation=upload, size={}",
            traceId,
            file == null ? null : file.getSize()
        );
        FileUploadService.FileUploadResult result = fileUploadService.handleUpload(file, traceId);
        LOG.info(
            "Ingestion upload request completed: traceId={}, operation=upload, fileId={}, fileType={}, columns={}, rows={}",
            traceId,
            safeIdentifier(result.fileId()),
            result.fileType(),
            result.columns() == null ? 0 : result.columns().size(),
            result.rowCount()
        );
        return result;
    }

    public ResponseEntity<FileUploadService.FileUploadResult> uploadAndParse(
        MultipartFile file,
        Integer previewLimit,
        Integer sheetIndex,
        String sheetName,
        String uploadTraceId
    ) {
        return uploadAndParse(file, previewLimit, sheetIndex, sheetName, null, null, uploadTraceId);
    }

    @PostMapping(value = "/upload-and-parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<FileUploadService.FileUploadResult> uploadAndParse(
        @RequestPart("file") MultipartFile file,
        @RequestParam(value = "previewLimit", required = false) Integer previewLimit,
        @RequestParam(value = "sheetIndex", required = false) Integer sheetIndex,
        @RequestParam(value = "sheetName", required = false) String sheetName,
        @RequestParam(value = "logTemplate", required = false) String logTemplate,
        @RequestParam(value = "logRegex", required = false) String logRegex,
        @RequestHeader(value = UPLOAD_TRACE_HEADER, required = false) String uploadTraceId
    ) {
        String traceId = resolveTraceId(uploadTraceId);
        LOG.info(
            "Ingestion upload request received: traceId={}, operation=upload-and-parse, size={}, previewLimit={}",
            traceId,
            file == null ? null : file.getSize(),
            previewLimit
        );
        FileUploadService.FileUploadResult result = (logTemplate == null && logRegex == null)
            ? fileUploadService.handleUploadAndParse(file, previewLimit, sheetIndex, sheetName, traceId)
            : fileUploadService.handleUploadAndParse(file, previewLimit, sheetIndex, sheetName, logTemplate, logRegex, traceId);
        LOG.info(
            "Ingestion upload request completed: traceId={}, operation=upload-and-parse, fileId={}, fileType={}, columns={}, rows={}, errors={}",
            traceId,
            safeIdentifier(result.fileId()),
            result.fileType(),
            result.columns() == null ? 0 : result.columns().size(),
            result.rowCount(),
            result.errorCount()
        );
        return ResponseEntity.ok(result);
    }

    public record FileParseByIdRequest(
        String fileId,
        Integer previewLimit,
        Integer sheetIndex,
        String sheetName,
        String originalName,
        String logTemplate,
        String logRegex
    ) {
        public FileParseByIdRequest(
            String fileId,
            Integer previewLimit,
            Integer sheetIndex,
            String sheetName,
            String originalName
        ) {
            this(fileId, previewLimit, sheetIndex, sheetName, originalName, null, null);
        }
    }

    @PostMapping(value = "/parse")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<FileUploadService.FileUploadResult> parseUploadedFile(
        @RequestBody FileParseByIdRequest request,
        @RequestHeader(value = UPLOAD_TRACE_HEADER, required = false) String uploadTraceId
    ) {
        String traceId = resolveTraceId(uploadTraceId);
        if (request == null || !StringUtils.hasText(request.fileId())) {
            LOG.info("Ingestion upload parse request rejected: traceId={}, reason=missing_fileId", traceId);
            throw new IllegalArgumentException("请选择已上传的文件");
        }
        LOG.info(
            "Ingestion upload parse request received: traceId={}, fileId={}, previewLimit={}",
            traceId,
            safeIdentifier(request.fileId()),
            request.previewLimit()
        );
        FileUploadService.FileUploadResult result = (request.logTemplate() == null && request.logRegex() == null)
            ? fileUploadService.parseById(
                request.fileId(),
                request.previewLimit(),
                request.sheetIndex(),
                request.sheetName(),
                request.originalName()
            )
            : fileUploadService.parseById(
                request.fileId(),
                request.previewLimit(),
                request.sheetIndex(),
                request.sheetName(),
                request.originalName(),
                request.logTemplate(),
                request.logRegex()
            );
        LOG.info(
            "Ingestion upload parse request completed: traceId={}, fileId={}, fileType={}, columns={}, rows={}, errors={}",
            traceId,
            safeIdentifier(result.fileId()),
            result.fileType(),
            result.columns() == null ? 0 : result.columns().size(),
            result.rowCount(),
            result.errorCount()
        );
        return ResponseEntity.ok(result);
    }

    @GetMapping("/log-templates")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<List<Map<String, Object>>> listLogTemplates() {
        return ResponseEntity.ok(fileUploadService.listLogTemplates());
    }

    public record FileLandRequest(
        String fileId,
        String targetTable,
        UUID targetDataSourceId,
        String loadMode,
        Integer sheetIndex,
        String sheetName,
        String logTemplate,
        String logRegex,
        Long taskId
    ) {}

    public record FileLandResult(
        String fileId,
        String fileType,
        String targetTable,
        String batchId,
        long writtenRows,
        int errorCount,
        String parseErrorSummary,
        List<Integer> malformedLines,
        String logTemplate
    ) {}

    @PostMapping("/land")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<FileLandResult> landUploadedFile(
        @RequestBody FileLandRequest request,
        @RequestHeader(value = UPLOAD_TRACE_HEADER, required = false) String uploadTraceId
    ) {
        String traceId = resolveTraceId(uploadTraceId);
        if (request == null || !StringUtils.hasText(request.fileId())) {
            throw new IllegalArgumentException("请选择已上传的文件");
        }
        if (!StringUtils.hasText(request.targetTable())) {
            throw new IllegalArgumentException("目标 ODS 表名不能为空");
        }
        if (odsTableWriter == null) {
            throw new IllegalStateException("ODS 写入服务未就绪");
        }
        FileUploadService.ParsedFileRows parsed = fileUploadService.parseAllRowsById(
            request.fileId(),
            request.sheetIndex(),
            request.sheetName(),
            request.logTemplate(),
            request.logRegex()
        );
        if (parsed.columns() == null || parsed.columns().isEmpty()) {
            throw new IllegalArgumentException("文件未解析出有效字段，无法落地 ODS");
        }
        String batchId = "file-" + UUID.randomUUID().toString().substring(0, 12);
        Instant now = Instant.now();
        Set<String> used = new LinkedHashSet<>(Set.of(
            "_dts_source_file",
            "_dts_file_hash",
            "_dts_row_number",
            "_dts_import_time",
            "_dts_batch_id",
            "_dts_task_id"
        ));
        List<ManagedOdsTableWriter.ColumnDef> cols = new ArrayList<>();
        for (int i = 0; i < parsed.columns().size(); i++) {
            ColumnInfo col = parsed.columns().get(i);
            String colName = odsTableWriter.sanitizeColumnName(col.name(), i, used);
            String sqlType = odsTableWriter.resolveSafeColumnSqlType(col.inferredType(), parsed.rows(), i);
            cols.add(new ManagedOdsTableWriter.ColumnDef(colName, sqlType));
        }
        cols.add(new ManagedOdsTableWriter.ColumnDef("_dts_source_file", "VARCHAR(500)"));
        cols.add(new ManagedOdsTableWriter.ColumnDef("_dts_file_hash", "VARCHAR(128)"));
        cols.add(new ManagedOdsTableWriter.ColumnDef("_dts_row_number", "INTEGER"));
        cols.add(new ManagedOdsTableWriter.ColumnDef("_dts_import_time", "TIMESTAMPTZ"));
        cols.add(new ManagedOdsTableWriter.ColumnDef("_dts_batch_id", "VARCHAR(128)"));
        cols.add(new ManagedOdsTableWriter.ColumnDef("_dts_task_id", "VARCHAR(64)"));

        int bizColCount = parsed.columns().size();
        List<List<Object>> landRows = new ArrayList<>(parsed.rows().size());
        int rowNo = 0;
        for (List<String> srcRow : parsed.rows()) {
            rowNo++;
            List<Object> targetRow = new ArrayList<>(cols.size());
            for (int i = 0; i < bizColCount; i++) {
                targetRow.add(srcRow != null && i < srcRow.size() ? srcRow.get(i) : null);
            }
            targetRow.add(parsed.originalName());
            targetRow.add(parsed.fileHash());
            targetRow.add(rowNo);
            targetRow.add(now);
            targetRow.add(batchId);
            targetRow.add(request.taskId() == null ? null : String.valueOf(request.taskId()));
            landRows.add(targetRow);
        }

        boolean truncate = "REPLACE".equalsIgnoreCase(request.loadMode())
            || "FULL_REFRESH".equalsIgnoreCase(request.loadMode());
        Map<String, Object> dedupDeleteFilter = (!truncate && StringUtils.hasText(parsed.fileHash()))
            ? Map.of("_dts_file_hash", parsed.fileHash())
            : Map.of();
        try {
            ManagedOdsTableWriter.TableRef ref = odsTableWriter.parseAndValidateTarget(request.targetTable());
            long written = odsTableWriter.writeRows(
                request.targetDataSourceId(),
                request.targetTable(),
                cols,
                landRows,
                truncate,
                dedupDeleteFilter,
                List.of(),
                ManagedOdsTableWriter.ConflictMode.NONE
            );
            LOG.info(
                "Ingestion file direct ODS landing completed: traceId={}, fileId={}, fileType={}, rows={}, errors={}",
                traceId,
                safeIdentifier(parsed.fileId()),
                parsed.fileType(),
                written,
                parsed.errorCount()
            );
            return ResponseEntity.ok(new FileLandResult(
                parsed.fileId(),
                parsed.fileType(),
                ref.displayName(),
                batchId,
                written,
                parsed.errorCount(),
                parsed.parseErrorSummary(),
                parsed.malformedLines(),
                parsed.logTemplate()
            ));
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("文件落地 ODS 失败: " + ex.getMessage(), ex);
        }
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Object>> invalidFile(IllegalArgumentException failure) {
        String detail = failure.getMessage();
        String message = detail != null && (detail.startsWith("Excel") || detail.startsWith("CSV")
            || detail.startsWith("JSON") || detail.startsWith("日志")
            || detail.startsWith("上传文件") || detail.startsWith("工作表") || detail.startsWith("未找到指定工作表")
            || detail.startsWith("请选择") || detail.startsWith("目标") || detail.startsWith("文件未解析")
            || detail.startsWith("解析 Excel") || detail.startsWith("解析 CSV")
            || detail.startsWith("解析 JSON") || detail.startsWith("解析日志"))
            ? com.yuzhi.dts.ingestion.service.security.IngestionSensitiveConfigSupport.sanitizeText(detail)
            : "文件无效，请检查格式、编码和工作表配置";
        LOG.warn("event=ingestion_file_rejected errorType={}", failure.getClass().getSimpleName());
        return ResponseEntity.badRequest().body(new ApiResponse<>(400, message, "INGESTION_FILE_INVALID", null));
    }

    private String resolveTraceId(String uploadTraceId) {
        if (StringUtils.hasText(uploadTraceId)) {
            String candidate = uploadTraceId.trim();
            if (candidate.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) {
                return candidate;
            }
        }
        return UUID.randomUUID().toString();
    }

    private String safeIdentifier(String value) {
        if (!StringUtils.hasText(value)) {
            return "missing";
        }
        String candidate = value.trim();
        return candidate.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}") ? candidate : "invalid";
    }
}
