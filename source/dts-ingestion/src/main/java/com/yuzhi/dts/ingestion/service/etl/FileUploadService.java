package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.config.AddaxProperties;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FileUploadService {

    private static final Logger LOG = LoggerFactory.getLogger(FileUploadService.class);
    private static final String ADDAX_CONTAINER_DIR = "/opt/addax/jobs";
    private static final String UPLOADS_SUBDIR = "uploads";
    private static final int DEFAULT_PREVIEW_LIMIT = 20;
    private static final int MAX_PREVIEW_LIMIT = 2000;

    private final AddaxProperties properties;
    private final com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService settingsService;
    private final CsvParseService csvParseService;
    private final JsonParseService jsonParseService;
    private final LogParseService logParseService;
    private final com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService crypto;

    public FileUploadService(
        AddaxProperties properties,
        com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService settingsService,
        CsvParseService csvParseService,
        com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService crypto
    ) {
        this(properties, settingsService, csvParseService, crypto, new JsonParseService(), new LogParseService());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public FileUploadService(
        AddaxProperties properties,
        com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService settingsService,
        CsvParseService csvParseService,
        com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService crypto,
        JsonParseService jsonParseService,
        LogParseService logParseService
    ) {
        this.properties = properties;
        this.settingsService = settingsService;
        this.csvParseService = csvParseService;
        this.crypto = crypto;
        this.jsonParseService = jsonParseService == null ? new JsonParseService() : jsonParseService;
        this.logParseService = logParseService == null ? new LogParseService() : logParseService;
    }

    public record FileUploadResult(
        String hostPath,
        String containerPath,
        String fileType,
        List<FileColumn> columns,
        String originalName,
        String fileId,
        String batchCode,
        String sheetName,
        Integer sheetIndex,
        List<SheetMetadata> sheets,
        String keyVersion,
        boolean encrypted,
        String fileHash,
        Long fileSize,
        Integer rowCount,
        Integer errorCount,
        List<List<String>> preview,
        String delimiter,
        /** S10DC-173: readable default target table derived from the file name, e.g. 项目1014.xlsx -> project_1014. */
        String suggestedTableName,
        String parseErrorSummary,
        List<Integer> malformedLines,
        String logTemplate,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ResFileParser.Profile resProfile
    ) {
        public FileUploadResult(
            String hostPath,
            String containerPath,
            String fileType,
            List<FileColumn> columns,
            String originalName,
            String fileId,
            String batchCode,
            String sheetName,
            Integer sheetIndex,
            List<SheetMetadata> sheets,
            String keyVersion,
            boolean encrypted,
            String fileHash,
            Long fileSize,
            Integer rowCount,
            Integer errorCount,
            List<List<String>> preview,
            String delimiter,
            String suggestedTableName
        ) {
            this(
                hostPath,
                containerPath,
                fileType,
                columns,
                originalName,
                fileId,
                batchCode,
                sheetName,
                sheetIndex,
                sheets,
                keyVersion,
                encrypted,
                fileHash,
                fileSize,
                rowCount,
                errorCount,
                preview,
                delimiter,
                suggestedTableName,
                null,
                List.of(),
                null,
                null
            );
        }

        public FileUploadResult(
            String hostPath,
            String containerPath,
            String fileType,
            List<FileColumn> columns,
            String originalName,
            String fileId,
            String batchCode,
            String sheetName,
            Integer sheetIndex,
            List<SheetMetadata> sheets,
            String keyVersion,
            boolean encrypted,
            String fileHash,
            Long fileSize,
            Integer rowCount,
            Integer errorCount,
            List<List<String>> preview,
            String delimiter
        ) {
            this(
                hostPath,
                containerPath,
                fileType,
                columns,
                originalName,
                fileId,
                batchCode,
                sheetName,
                sheetIndex,
                sheets,
                keyVersion,
                encrypted,
                fileHash,
                fileSize,
                rowCount,
                errorCount,
                preview,
                delimiter,
                SqlFieldNameResolver.suggestTableName(originalName),
                null,
                List.of(),
                null,
                null
            );
        }
    }

    /** rowCount: data rows below the header that carry values (style-only rows excluded). */
    public record SheetMetadata(Integer index, String name, Integer rowCount) {
        public SheetMetadata(Integer index, String name) {
            this(index, name, null);
        }
    }

    public record FileColumn(String name, String type, String label) {}

    public record ParsedUploadPayload(
        String fileId,
        String hostPath,
        String fileType,
        byte[] plain,
        List<FileColumn> columns,
        List<SheetMetadata> sheets,
        String sheetName,
        Integer sheetIndex,
        Integer rowCount,
        Integer errorCount,
        List<List<String>> preview,
        String delimiter,
        String fileHash,
        Long fileSize,
        String keyVersion,
        String containerPath,
        String parseErrorSummary,
        List<Integer> malformedLines,
        String logTemplate,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ResFileParser.Profile resProfile
    ) {
        public ParsedUploadPayload(
            String fileId,
            String hostPath,
            String fileType,
            byte[] plain,
            List<FileColumn> columns,
            List<SheetMetadata> sheets,
            String sheetName,
            Integer sheetIndex,
            Integer rowCount,
            Integer errorCount,
            List<List<String>> preview,
            String delimiter,
            String fileHash,
            Long fileSize,
            String keyVersion,
            String containerPath
        ) {
            this(
                fileId,
                hostPath,
                fileType,
                plain,
                columns,
                sheets,
                sheetName,
                sheetIndex,
                rowCount,
                errorCount,
                preview,
                delimiter,
                fileHash,
                fileSize,
                keyVersion,
                containerPath,
                null,
                List.of(),
                null,
                null
            );
        }
    }

    public record ParsedFileRows(
        String fileId,
        String originalName,
        String fileType,
        String fileHash,
        List<com.yuzhi.dts.ingestion.service.dto.ColumnInfo> columns,
        List<List<String>> rows,
        int errorCount,
        String parseErrorSummary,
        List<Integer> malformedLines,
        String logTemplate
    ) {}

    public record ManagedUpload(
        String fileId,
        String hostPath,
        String containerPath,
        String fileHash
    ) {
    }

    public FileUploadResult handleUpload(MultipartFile file) {
        return handleUpload(file, null);
    }

    public FileUploadResult handleUpload(MultipartFile file, String uploadTraceId) {
        return handleUploadInternal(file, null, null, null, null, null, false, uploadTraceId);
    }

    public FileUploadResult handleUploadAndParse(MultipartFile file, Integer previewLimit, Integer sheetIndex, String sheetName) {
        return handleUploadAndParse(file, previewLimit, sheetIndex, sheetName, null);
    }

    public FileUploadResult handleUploadAndParse(
        MultipartFile file,
        Integer previewLimit,
        Integer sheetIndex,
        String sheetName,
        String uploadTraceId
    ) {
        return handleUploadInternal(file, previewLimit, sheetIndex, sheetName, null, null, true, uploadTraceId);
    }

    public FileUploadResult handleUploadAndParse(
        MultipartFile file,
        Integer previewLimit,
        Integer sheetIndex,
        String sheetName,
        String logTemplate,
        String logRegex,
        String uploadTraceId
    ) {
        return handleUploadInternal(file, previewLimit, sheetIndex, sheetName, logTemplate, logRegex, true, uploadTraceId);
    }

    public FileUploadResult parseById(String fileId, Integer previewLimit, Integer sheetIndex, String sheetName, String originalName) {
        return parseById(fileId, previewLimit, sheetIndex, sheetName, originalName, null, null);
    }

    public FileUploadResult parseById(
        String fileId,
        Integer previewLimit,
        Integer sheetIndex,
        String sheetName,
        String originalName,
        String logTemplate,
        String logRegex
    ) {
        LOG.info(
            "Ingestion uploaded file parse-by-id start: fileId={}, previewLimit={}, sheetIndex={}, sheetName={}, originalName={}, logTemplate={}",
            fileId,
            previewLimit,
            sheetIndex,
            sheetName,
            originalName,
            logTemplate
        );
        try {
            ParsedUploadPayload parsed = parseExistingUpload(fileId, previewLimit, sheetIndex, sheetName, logTemplate, logRegex);
            String resolvedOriginalName = resolveOriginalNameFromStoredFile(fileId, parsed.hostPath())
                .orElse(sanitizeOrDefault(originalName, parsed.fileId()));
            FileUploadResult result = buildResult(
                parsed.hostPath(),
                parsed.containerPath(),
                parsed.fileType(),
                parsed.columns(),
                resolvedOriginalName,
                parsed.fileId(),
                parsed.fileId(),
                parsed.sheetName(),
                parsed.sheetIndex(),
                parsed.sheets(),
                parsed.keyVersion(),
                true,
                parsed.fileHash(),
                parsed.fileSize(),
                parsed.rowCount(),
                parsed.errorCount(),
                parsed.preview(),
                parsed.delimiter(),
                parsed.parseErrorSummary(),
                parsed.malformedLines(),
                parsed.logTemplate(),
                parsed.resProfile()
            );
            LOG.info(
                "Ingestion uploaded file parse-by-id completed: fileId={}, fileType={}, columns={}, rows={}, errors={}, sheetIndex={}, sheetName={}, hostPath={}",
                result.fileId(),
                result.fileType(),
                result.columns() == null ? 0 : result.columns().size(),
                result.rowCount(),
                result.errorCount(),
                result.sheetIndex(),
                result.sheetName(),
                result.hostPath()
            );
            return result;
        } catch (RuntimeException ex) {
            LOG.info("Ingestion uploaded file parse-by-id failed: fileId={}, error={}", fileId, ex.getMessage(), ex);
            throw ex;
        }
    }

    public java.util.List<java.util.Map<String, Object>> listLogTemplates() {
        return logParseService.listTemplates();
    }

    /**
     * Decrypts a previously uploaded managed file and returns all parsed columns and rows
     * for direct managed ODS landing (supporting JSON, NDJSON, Log, CSV, and Excel).
     */
    public ParsedFileRows parseAllRowsById(
        String fileId,
        Integer sheetIndex,
        String sheetName,
        String logTemplate,
        String logRegex
    ) {
        try (var operation = FileParsingLimits.operation()) {
            if (!StringUtils.hasText(fileId)) {
                throw new IllegalArgumentException("fileId 不能为空");
            }
            Path hostPath = resolveUploadedPath(fileId);
            String fileType = detectFileTypeFromPath(hostPath);
            if (fileType == null) {
                throw new IllegalArgumentException("暂不支持的文件类型");
            }
            byte[] plain = readPlainBytes(hostPath);
            FileParsingLimits.size(plain.length, fileType);
            String originalName = resolveOriginalNameFromStoredFile(fileId, hostPath.toString()).orElse(fileId);
            String fileHash = sha256(plain);

            if ("json".equals(fileType)) {
                try {
                    var output = jsonParseService.parseDetailed(new ByteArrayInputStream(plain));
                    var pr = output.parseResult();
                    return new ParsedFileRows(
                        fileId,
                        originalName,
                        fileType,
                        fileHash,
                        pr.columns(),
                        pr.rows(),
                        output.malformedCount(),
                        output.errorSummary(),
                        output.malformedLineNumbers(),
                        null
                    );
                } catch (IllegalArgumentException ex) {
                    throw ex;
                } catch (Exception ex) {
                    throw new IllegalArgumentException("解析 JSON 文件失败: " + ex.getMessage(), ex);
                }
            }

            if ("log".equals(fileType)) {
                try {
                    var output = logParseService.parseDetailed(new ByteArrayInputStream(plain), logTemplate, logRegex);
                    var pr = output.parseResult();
                    if (pr.rows().isEmpty() && output.unmatchedCount() > 0) {
                        throw new IllegalArgumentException("日志未解析出有效记录，无法落地 ODS。" + output.errorSummary());
                    }
                    return new ParsedFileRows(
                        fileId,
                        originalName,
                        fileType,
                        fileHash,
                        pr.columns(),
                        pr.rows(),
                        output.unmatchedCount(),
                        output.errorSummary(),
                        output.unmatchedLineNumbers(),
                        output.resolvedTemplate()
                    );
                } catch (IllegalArgumentException ex) {
                    throw ex;
                } catch (Exception ex) {
                    throw new IllegalArgumentException("解析日志文件失败: " + ex.getMessage(), ex);
                }
            }

            if ("csv".equals(fileType)) {
                try {
                    var pr = csvParseService.parse(new ByteArrayInputStream(plain));
                    return new ParsedFileRows(
                        fileId,
                        originalName,
                        fileType,
                        fileHash,
                        pr.columns(),
                        pr.rows(),
                        0,
                        null,
                        List.of(),
                        null
                    );
                } catch (IllegalArgumentException ex) {
                    throw ex;
                } catch (Exception ex) {
                    throw new IllegalArgumentException("解析 CSV 文件失败: " + ex.getMessage(), ex);
                }
            }

            if ("excel".equals(fileType)) {
                try (Workbook workbook = FileParsingLimits.workbook(plain)) {
                    List<SheetMetadata> sheets = listExcelSheets(workbook);
                    int idx = resolveRequestedExcelSheetIndex(sheets, sheetIndex, sheetName);
                    String resolvedSheetName = resolveRequestedSheetNameFromMetadata(sheets, idx);
                    ParsedUploadPayload parsed = parseExcelPreview(
                        workbook,
                        plain,
                        fileId,
                        idx,
                        resolvedSheetName,
                        FileParsingLimits.MAX_ROWS,
                        sheets
                    );
                    List<com.yuzhi.dts.ingestion.service.dto.ColumnInfo> colInfos = parsed.columns().stream()
                        .map(c -> new com.yuzhi.dts.ingestion.service.dto.ColumnInfo(
                            c.name(),
                            c.type() == null ? "STRING" : c.type().toUpperCase(Locale.ROOT),
                            100,
                            c.label()
                        ))
                        .toList();
                    return new ParsedFileRows(
                        fileId,
                        originalName,
                        fileType,
                        fileHash,
                        colInfos,
                        parsed.preview(),
                        0,
                        null,
                        List.of(),
                        null
                    );
                } catch (java.io.IOException ex) {
                    throw new IllegalArgumentException("解析 Excel 文件失败: " + ex.getMessage(), ex);
                }
            }

            throw new IllegalArgumentException("暂不支持的文件类型: " + fileType);
        }
    }

    public List<FileColumn> parseHeadersForUploadedBytes(
        String fileType,
        byte[] plain,
        String sheetSelector,
        String logTemplate,
        String logRegex
    ) {
        return parseHeadersForUpload(plain, fileType, sheetSelector, logTemplate, logRegex);
    }

    private Optional<String> resolveOriginalNameFromStoredFile(String fileId, String containerPath) {
        if (!StringUtils.hasText(fileId) || !StringUtils.hasText(containerPath)) {
            return Optional.empty();
        }
        String fileName = Path.of(containerPath).getFileName().toString();
        int dotEnc = fileName.lastIndexOf(".enc");
        if (dotEnc > 0) {
            fileName = fileName.substring(0, dotEnc);
        }
        if (!fileName.startsWith(fileId + "_")) {
            return Optional.empty();
        }
        String originalName = fileName.substring(fileId.length() + 1);
        if (!StringUtils.hasText(originalName)) {
            return Optional.empty();
        }
        return Optional.of(originalName);
    }

    public byte[] readPlainBytes(Path filePath) {
        try {
            if (!Files.exists(filePath)) {
                throw new IllegalArgumentException("文件不存在: " + filePath);
            }
            if (Files.size(filePath) > FileParsingLimits.CSV_BYTES + 1024 * 1024) {
                throw new IllegalArgumentException("上传文件超过接入大小上限");
            }
            byte[] stored = Files.readAllBytes(filePath);
            if (isEncryptedFile(filePath.getFileName().toString(), stored)) {
                return decryptStoredPayload(stored);
            }
            return stored;
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("读取上传文件失败: " + ex.getMessage(), ex);
        }
    }

    public ManagedUpload verifyManagedUpload(String fileId, String expectedPlainSha256) {
        return verifyManagedUpload(fileId, expectedPlainSha256, plain -> {});
    }

    public ManagedUpload verifyManagedUpload(String fileId, String expectedPlainSha256,
                                             java.util.function.Consumer<byte[]> inspectPlain) {
        return inspectManagedUpload(fileId, expectedPlainSha256, (upload, plain) -> {
            inspectPlain.accept(plain);
            return upload;
        });
    }

    /** Reads the verified bytes in memory without a second decrypt or a plaintext temporary file. */
    <T> T inspectManagedUpload(String fileId, String expectedPlainSha256,
                              java.util.function.BiFunction<ManagedUpload, byte[], T> inspectPlain) {
        try (var operation = FileParsingLimits.operation()) {
        String normalizedFileId = StringUtils.hasText(fileId) ? fileId.trim() : null;
        if (
            !StringUtils.hasText(normalizedFileId)
                || !normalizedFileId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
        ) {
            throw new IllegalStateException("MANAGED_FILE_ID_INVALID: _fileId 无效");
        }
        if (!StringUtils.hasText(expectedPlainSha256)) {
            throw new IllegalStateException("FILE_CHECKSUM_REQUIRED: 文件封存缺少 fileChecksum");
        }

        try {
            Path uploadsDir = Paths.get(resolveJobDir(), UPLOADS_SUBDIR).toRealPath();
            Path resolved = resolveUploadedPath(normalizedFileId);
            if (
                Files.isSymbolicLink(resolved)
                    || !Files.isRegularFile(resolved, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || !resolved.getFileName().toString().endsWith(".enc")
            ) {
                throw new IllegalStateException("MANAGED_FILE_ENCRYPTION_REQUIRED: 受管上传必须是加密 .enc 文件");
            }
            Path canonicalHostPath = resolved.toRealPath(java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (!uploadsDir.equals(canonicalHostPath.getParent())) {
                throw new IllegalStateException("MANAGED_FILE_PATH_INVALID: 受管上传文件不在规范目录");
            }

            if (Files.size(canonicalHostPath) > FileParsingLimits.CSV_BYTES + 1024 * 1024) {
                throw new IllegalArgumentException("受管文件超过接入大小上限");
            }
            byte[] stored = Files.readAllBytes(canonicalHostPath);
            if (!isEncryptedFile(canonicalHostPath.getFileName().toString(), stored)) {
                throw new IllegalStateException("MANAGED_FILE_ENCRYPTION_REQUIRED: 受管上传不是有效密文");
            }
            byte[] plain = decryptStoredPayload(stored);
            FileParsingLimits.size(plain.length, detectFileTypeFromPath(canonicalHostPath));
            String actualPlainSha256 = sha256(plain);
            if (!expectedPlainSha256.trim().equalsIgnoreCase(actualPlainSha256)) {
                throw new IllegalStateException("FILE_CHECKSUM_MISMATCH: 文件明文摘要与密级封存不一致");
            }
            ManagedUpload upload = new ManagedUpload(
                normalizedFileId,
                canonicalHostPath.toString(),
                ADDAX_CONTAINER_DIR + "/" + UPLOADS_SUBDIR + "/" + canonicalHostPath.getFileName(),
                actualPlainSha256
            );
            return inspectPlain.apply(upload, plain);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("MANAGED_FILE_VERIFICATION_FAILED: " + ex.getMessage(), ex);
        }
        }
    }

    public String resolveJobDir() {
        String jobDir = properties.getJobDir();
        if (!StringUtils.hasText(jobDir)) {
            throw new IllegalStateException("未配置 Addax 作业目录");
        }
        return jobDir.trim();
    }

    private FileUploadResult handleUploadInternal(
        MultipartFile file,
        Integer previewLimit,
        Integer requestedSheetIndex,
        String requestedSheetName,
        String logTemplate,
        String logRegex,
        boolean includeParsed,
        String uploadTraceId
    ) {
        try (var operation = FileParsingLimits.operation()) {
        String traceId = normalizeTraceId(uploadTraceId);
        String requestName = file == null ? null : file.getOriginalFilename();
        Long declaredSize = file == null ? null : file.getSize();
        String contentType = file == null ? null : file.getContentType();
        LOG.info(
            "Ingestion file upload service received: traceId={}, name={}, declaredSize={}, contentType={}, includeParsed={}, previewLimit={}, requestedSheetIndex={}, requestedSheetName={}",
            traceId,
            requestName,
            declaredSize,
            contentType,
            includeParsed,
            previewLimit,
            requestedSheetIndex,
            requestedSheetName
        );
        if (file == null || file.isEmpty()) {
            LOG.info(
                "Ingestion file upload rejected: traceId={}, reason=empty_file, name={}, declaredSize={}, contentType={}",
                traceId,
                requestName,
                declaredSize,
                contentType
            );
            throw new IllegalArgumentException("上传文件不能为空");
        }
        if (!crypto.isEncryptionReady()) {
            LOG.info(
                "Ingestion file upload rejected: traceId={}, reason=encryption_not_ready, keyVersionPresent={}, name={}, declaredSize={}, contentType={}",
                traceId,
                StringUtils.hasText(crypto.currentKeyVersion()),
                requestName,
                declaredSize,
                contentType
            );
            throw new IllegalStateException("加密密钥未配置，禁止上传涉密文件");
        }
        String originalName = StringUtils.hasText(file.getOriginalFilename())
            ? file.getOriginalFilename().trim()
            : "upload";
        String fileId = UUID.randomUUID().toString();
        String extension = resolveExtension(originalName);
        String fileType = resolveFileType(extension);
        if (fileType == null) {
            LOG.info(
                "Ingestion file upload rejected: traceId={}, fileId={}, reason=unsupported_file_type, originalName={}, extension={}",
                traceId,
                fileId,
                originalName,
                extension
            );
            throw new IllegalArgumentException("不支持的文件类型: " + extension + "，仅支持 .xlsx, .xls, .res, .csv, .json, .jsonl, .ndjson, .log, .txt");
        }
        LOG.info(
            "Ingestion file upload classified: traceId={}, fileId={}, originalName={}, extension={}, fileType={}, encryptionReady={}, keyVersionPresent={}",
            traceId,
            fileId,
            originalName,
            extension,
            fileType,
            crypto.isEncryptionReady(),
            StringUtils.hasText(crypto.currentKeyVersion())
        );

        FileParsingLimits.size(file.getSize(), fileType);
        byte[] plain;
        try {
            plain = file.getBytes();
            FileParsingLimits.size(plain.length, fileType);
            LOG.info(
                "Ingestion file upload bytes read: traceId={}, fileId={}, declaredSize={}, actualSize={}, contentType={}",
                traceId,
                fileId,
                declaredSize,
                plain.length,
                contentType
            );
        } catch (java.io.IOException ex) {
            LOG.info(
                "Ingestion file upload bytes read failed: traceId={}, fileId={}, name={}, declaredSize={}, contentType={}, error={}",
                traceId,
                fileId,
                originalName,
                declaredSize,
                contentType,
                ex.getMessage(),
                ex
            );
            throw new IllegalStateException("读取上传文件失败: " + ex.getMessage(), ex);
        }

        String jobDir = resolveJobDir();
        Path uploadsDir = Paths.get(jobDir, UPLOADS_SUBDIR);
        try {
            Files.createDirectories(uploadsDir);
            LOG.info(
                "Ingestion file upload directory ready: traceId={}, fileId={}, jobDir={}, uploadsDir={}, tmpDir={}",
                traceId,
                fileId,
                jobDir,
                uploadsDir,
                System.getProperty("java.io.tmpdir")
            );
        } catch (Exception ex) {
            LOG.info(
                "Ingestion file upload directory failed: traceId={}, fileId={}, jobDir={}, uploadsDir={}, error={}",
                traceId,
                fileId,
                jobDir,
                uploadsDir,
                ex.getMessage(),
                ex
            );
            throw new IllegalStateException("无法创建上传目录: " + uploadsDir, ex);
        }

        String storedName = fileId + "_" + sanitizeFileName(originalName) + ".enc";
        Path hostPath = uploadsDir.resolve(storedName);
        byte[] iv = crypto.randomIv();
        String keyVersion = crypto.currentKeyVersion();
        if (!StringUtils.hasText(keyVersion)) {
            LOG.info("Ingestion file upload rejected: traceId={}, fileId={}, reason=missing_key_version", traceId, fileId);
            throw new IllegalStateException("加密密钥版本未配置，禁止上传涉密文件");
        }
        writeEncryptedPayload(hostPath, plain, keyVersion, iv);
        String containerPath = ADDAX_CONTAINER_DIR + "/" + UPLOADS_SUBDIR + "/" + storedName;
        LOG.info(
            "Ingestion file upload encrypted payload written: traceId={}, fileId={}, hostPath={}, containerPath={}, plainSize={}, storedSize={}, keyVersion={}",
            traceId,
            fileId,
            hostPath,
            containerPath,
            plain.length,
            storedFileSize(hostPath),
            keyVersion
        );

        try {
            String sheetName = null;
            Integer sheetIndex = null;
            List<SheetMetadata> sheets = List.of();
            int rowCount = 0;
            int errorCount = 0;
            List<FileColumn> columns;
            List<List<String>> preview = null;
            String delimiter = null;
            String parseErrorSummary = null;
            List<Integer> malformedLines = List.of();
            String resolvedLogTemplate = null;
            ResFileParser.Profile resProfile = null;

            if (includeParsed) {
                int normalizedPreviewLimit = normalizePreviewLimit(previewLimit);
                LOG.info(
                    "Ingestion file upload parse start: traceId={}, fileId={}, fileType={}, previewLimit={}, requestedSheetIndex={}, requestedSheetName={}",
                    traceId,
                    fileId,
                    fileType,
                    normalizedPreviewLimit,
                    requestedSheetIndex,
                    requestedSheetName
                );
                ParsedUploadPayload parsed = parseUploadedPayload(
                    plain,
                    fileId,
                    fileType,
                    requestedSheetIndex,
                    requestedSheetName,
                    logTemplate,
                    logRegex,
                    normalizedPreviewLimit,
                    originalName
                );
                columns = parsed.columns();
                sheets = parsed.sheets();
                sheetName = parsed.sheetName();
                sheetIndex = parsed.sheetIndex();
                rowCount = parsed.rowCount();
                errorCount = parsed.errorCount();
                preview = parsed.preview();
                delimiter = parsed.delimiter();
                parseErrorSummary = parsed.parseErrorSummary();
                malformedLines = parsed.malformedLines();
                resolvedLogTemplate = parsed.logTemplate();
                resProfile = parsed.resProfile();
                LOG.info(
                    "Ingestion file upload parse completed: traceId={}, fileId={}, fileType={}, columns={}, rows={}, errors={}, sheetIndex={}, sheetName={}, sheets={}, previewRows={}",
                    traceId,
                    fileId,
                    fileType,
                    columns == null ? 0 : columns.size(),
                    rowCount,
                    errorCount,
                    sheetIndex,
                    sheetName,
                    sheets == null ? 0 : sheets.size(),
                    preview == null ? 0 : preview.size()
                );
            } else {
                LOG.info(
                    "Ingestion file upload header scan start: traceId={}, fileId={}, fileType={}, requestedSheetIndex={}, requestedSheetName={}",
                    traceId,
                    fileId,
                    fileType,
                    requestedSheetIndex,
                    requestedSheetName
                );
                if ("excel".equals(fileType)) {
                    var parsed = parseUploadedPayload(plain, fileId, fileType, requestedSheetIndex, requestedSheetName, null, null, 0, originalName);
                    sheetIndex = parsed.sheetIndex();
                    sheetName = parsed.sheetName();
                    sheets = parsed.sheets();
                    columns = parsed.columns();
                } else {
                    columns = parseHeadersForUpload(plain, fileType, null, logTemplate, logRegex);
                }
                rowCount = 0;
                errorCount = 0;
                preview = null;
                delimiter = "csv".equals(fileType) ? "," : null;
                LOG.info(
                    "Ingestion file upload header scan completed: traceId={}, fileId={}, fileType={}, columns={}, sheetIndex={}, sheetName={}, sheets={}",
                    traceId,
                    fileId,
                    fileType,
                    columns == null ? 0 : columns.size(),
                    sheetIndex,
                    sheetName,
                    sheets == null ? 0 : sheets.size()
                );
            }

            String fileHash = sha256(plain);
            Long fileSize = (long) plain.length;

            return buildResult(
                hostPath.toString(),
                containerPath,
                fileType,
                columns,
                originalName,
                fileId,
                fileId,
                sheetName,
                sheetIndex,
                sheets,
                keyVersion,
                true,
                fileHash,
                fileSize,
                rowCount,
                errorCount,
                preview,
                delimiter,
                parseErrorSummary,
                malformedLines,
                resolvedLogTemplate,
                resProfile
            );
        } catch (RuntimeException ex) {
            LOG.info(
                "Ingestion file upload post-processing failed: traceId={}, fileId={}, fileType={}, hostPath={}, includeParsed={}, error={}",
                traceId,
                fileId,
                fileType,
                hostPath,
                includeParsed,
                ex.getMessage(),
                ex
            );
            deleteUploadQuietly(hostPath, "upload post-processing failed");
            throw ex;
        }
        }
    }

    private ParsedUploadPayload parseExistingUpload(
        String fileId,
        Integer previewLimit,
        Integer requestedSheetIndex,
        String requestedSheetName,
        String logTemplate,
        String logRegex
    ) {
        try (var operation = FileParsingLimits.operation()) {
        if (!StringUtils.hasText(fileId)) {
            throw new IllegalArgumentException("fileId 不能为空");
        }
        Path hostPath = resolveUploadedPath(fileId);
        String fileType = detectFileTypeFromPath(hostPath);
        byte[] plain = readPlainBytes(hostPath);
        int normalizedPreviewLimit = normalizePreviewLimit(previewLimit);
        ParsedUploadPayload parsed = parseUploadedPayload(
            plain,
            fileId,
            fileType,
            requestedSheetIndex,
            requestedSheetName,
            logTemplate,
            logRegex,
            normalizedPreviewLimit,
            resolveOriginalNameFromStoredFile(fileId, hostPath.toString()).orElse(fileId)
        );
        String keyVersion = parseStoredKeyVersion(hostPath);
        return new ParsedUploadPayload(
            fileId,
            hostPath.toString(),
            fileType,
            plain,
            parsed.columns(),
            parsed.sheets(),
            parsed.sheetName(),
            parsed.sheetIndex(),
            parsed.rowCount(),
            parsed.errorCount(),
            parsed.preview(),
            parsed.delimiter(),
            sha256(plain),
            (long) plain.length,
            keyVersion,
            ADDAX_CONTAINER_DIR + "/" + UPLOADS_SUBDIR + "/" + hostPath.getFileName(),
            parsed.parseErrorSummary(),
            parsed.malformedLines(),
            parsed.logTemplate(),
            parsed.resProfile()
        );
        }
    }

    private ParsedUploadPayload parseUploadedPayload(
        byte[] plain,
        String fileId,
        String fileType,
        Integer requestedSheetIndex,
        String requestedSheetName,
        String logTemplate,
        String logRegex,
        int previewLimit,
        String filename
    ) {
        FileParsingLimits.size(plain.length, fileType);
        if ("res".equals(fileType)) {
            var parsed = ResFileParser.parse(plain, filename, previewLimit);
            return new ParsedUploadPayload(
                fileId, "", fileType, plain, parsed.columns(), List.of(), null, null,
                parsed.profile().rowCount(), 0, parsed.preview(), "\t", sha256(plain), (long) plain.length,
                crypto.currentKeyVersion(), "", null, List.of(), null, parsed.profile()
            );
        }
        if ("excel".equals(fileType)) {
            try (var operation = FileParsingLimits.operation(); Workbook workbook = FileParsingLimits.workbook(plain)) {
                List<SheetMetadata> sheets = listExcelSheets(workbook);
                int sheetIndex = resolveRequestedExcelSheetIndex(sheets, requestedSheetIndex, requestedSheetName);
                String sheetName = resolveRequestedSheetNameFromMetadata(sheets, sheetIndex);
                return parseExcelPreview(workbook, plain, fileId, sheetIndex, sheetName, previewLimit, sheets);
            } catch (java.io.IOException ex) {
                throw new IllegalArgumentException("解析 Excel 文件失败: " + ex.getMessage(), ex);
            }
        }

        if ("csv".equals(fileType)) {
            try {
                var parseResult = csvParseService.parse(new ByteArrayInputStream(plain));
                List<FileColumn> columns = toFileColumns(parseResult.columns());
                int rowCount = parseResult.totalRows();
                List<List<String>> preview = parseResult.rows().stream().limit(previewLimit).toList();
                return new ParsedUploadPayload(
                    fileId,
                    "",
                    fileType,
                    plain,
                    columns,
                    List.of(),
                    null,
                    null,
                    rowCount,
                    0,
                    preview,
                    ",",
                    sha256(plain),
                    (long) plain.length,
                    crypto.currentKeyVersion(),
                    ""
                );
            } catch (Exception ex) {
                throw new IllegalArgumentException("解析 CSV 文件失败: " + ex.getMessage(), ex);
            }
        }

        if ("json".equals(fileType)) {
            try {
                var output = jsonParseService.parseDetailed(new ByteArrayInputStream(plain));
                var parseResult = output.parseResult();
                List<FileColumn> columns = toFileColumns(parseResult.columns());
                int rowCount = parseResult.totalRows();
                List<List<String>> preview = parseResult.rows().stream().limit(previewLimit).toList();
                return new ParsedUploadPayload(
                    fileId,
                    "",
                    fileType,
                    plain,
                    columns,
                    List.of(),
                    null,
                    null,
                    rowCount,
                    output.malformedCount(),
                    preview,
                    null,
                    sha256(plain),
                    (long) plain.length,
                    crypto.currentKeyVersion(),
                    "",
                    output.errorSummary(),
                    output.malformedLineNumbers(),
                    null,
                    null
                );
            } catch (IllegalArgumentException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new IllegalArgumentException("解析 JSON 文件失败: " + ex.getMessage(), ex);
            }
        }

        if ("log".equals(fileType)) {
            try {
                var output = logParseService.parseDetailed(new ByteArrayInputStream(plain), logTemplate, logRegex);
                var parseResult = output.parseResult();
                List<FileColumn> columns = toFileColumns(parseResult.columns());
                int rowCount = parseResult.totalRows();
                List<List<String>> preview = parseResult.rows().stream().limit(previewLimit).toList();
                return new ParsedUploadPayload(
                    fileId,
                    "",
                    fileType,
                    plain,
                    columns,
                    List.of(),
                    null,
                    null,
                    rowCount,
                    output.unmatchedCount(),
                    preview,
                    null,
                    sha256(plain),
                    (long) plain.length,
                    crypto.currentKeyVersion(),
                    "",
                    output.errorSummary(),
                    output.unmatchedLineNumbers(),
                    output.resolvedTemplate(),
                    null
                );
            } catch (IllegalArgumentException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new IllegalArgumentException("解析日志文件失败: " + ex.getMessage(), ex);
            }
        }

        throw new IllegalArgumentException("暂不支持的文件类型: " + fileType);
    }

    private List<FileColumn> parseHeadersForUpload(
        byte[] plain,
        String fileType,
        String sheetSelector,
        String logTemplate,
        String logRegex
    ) {
        FileParsingLimits.size(plain.length, fileType);
        if ("res".equals(fileType)) return ResFileParser.parse(plain, "RES", 0).columns();
        if ("excel".equals(fileType)) {
            try {
                return parseExcelHeaders(plain, sheetSelector);
            } catch (java.io.IOException failure) {
                throw new IllegalArgumentException("Excel 表头无法读取", failure);
            }
        }
        if ("json".equals(fileType)) {
            try (InputStream is = new ByteArrayInputStream(plain)) {
                return jsonParseService.parseHeaders(is);
            } catch (IllegalArgumentException ex) {
                throw ex;
            } catch (java.io.IOException ex) {
                throw new IllegalArgumentException("JSON 字段无法读取，请检查 UTF-8 编码", ex);
            }
        }
        if ("log".equals(fileType)) {
            try (InputStream is = new ByteArrayInputStream(plain)) {
                return logParseService.parseHeaders(is, logTemplate, logRegex);
            } catch (IllegalArgumentException ex) {
                throw ex;
            } catch (java.io.IOException ex) {
                throw new IllegalArgumentException("日志字段无法读取，请检查 UTF-8 编码", ex);
            }
        }
        return parseCsvHeaders(plain);
    }

    private List<FileColumn> toFileColumns(List<com.yuzhi.dts.ingestion.service.dto.ColumnInfo> columns) {
        List<FileColumn> result = new ArrayList<>();
        for (var column : columns) {
            String label = column.label() != null && !column.label().isBlank() ? column.label() : column.name();
            result.add(new FileColumn(column.name(), lowerType(column.inferredType()), label));
        }
        return result;
    }

    private ParsedUploadPayload parseExcelPreview(
        Workbook workbook,
        byte[] plain,
        String fileId,
        int sheetIndex,
        String sheetName,
        int previewLimit,
        List<SheetMetadata> sheets
    ) {
        Sheet sheet = resolveSheet(workbook, sheetIndex);
        Row headerRow = sheet == null ? null : sheet.getRow(0);
        if (sheet == null || headerRow == null) {
            return new ParsedUploadPayload(
                fileId,
                "",
                "excel",
                plain,
                List.of(),
                sheets,
                sheetName,
                sheetIndex,
                0,
                0,
                List.of(),
                null,
                sha256(plain),
                (long) plain.length,
                crypto.currentKeyVersion(),
                ""
            );
        }

        int colCount = Math.max(headerRow.getLastCellNum(), 0);
        Set<String> used = new LinkedHashSet<>();
        List<FileColumn> columns = new ArrayList<>();
        Row sampleRow = ExcelSheetSupport.firstDataRow(sheet);
        for (int i = 0; i < colCount; i++) {
            Cell headerCell = headerRow.getCell(i);
            String rawLabel = cellToString(headerCell);
            String label = rawLabel == null ? "" : rawLabel.trim();
            String name = SqlFieldNameResolver.resolve(label, i, used);
            String type = "string";
            if (sampleRow != null) {
                type = inferTypeFromCell(sampleRow.getCell(i));
            }
            columns.add(new FileColumn(name, type, label));
        }

        int dataStartRow = 1;
        int lastRowNum = sheet.getLastRowNum();
        int rowCount = 0;
        List<List<String>> preview = new ArrayList<>();
        for (int rowIndex = dataStartRow; rowIndex <= lastRowNum; rowIndex++) {
            Row row = sheet.getRow(rowIndex);
            if (ExcelSheetSupport.isBlankRow(row)) {
                // S10DC-167: style-only rows carry no values; never count or preview them.
                continue;
            }
            rowCount++;
            if (preview.size() < previewLimit) {
                preview.add(normalizeExcelRow(row, colCount));
            }
        }
        return new ParsedUploadPayload(
            fileId,
            "",
            "excel",
            plain,
            columns,
            sheets,
            sheetName,
            sheetIndex,
            rowCount,
            0,
            preview,
            null,
            sha256(plain),
            (long) plain.length,
            crypto.currentKeyVersion(),
            ""
        );
    }

    private String resolveRequestedSheetNameFromMetadata(List<SheetMetadata> sheets, int sheetIndex) {
        for (SheetMetadata meta : sheets) {
            if (Objects.equals(meta.index(), sheetIndex)) {
                return meta.name();
            }
        }
        return null;
    }

    private int resolveRequestedExcelSheetIndex(List<SheetMetadata> sheets, Integer requestedSheetIndex, String requestedSheetName) {
        if (requestedSheetIndex != null) {
            int index = requestedSheetIndex;
            for (SheetMetadata meta : sheets) {
                if (meta.index() == index) {
                    return index;
                }
            }
            throw new IllegalArgumentException("工作表序号超出范围");
        }
        if (StringUtils.hasText(requestedSheetName)) {
            for (SheetMetadata meta : sheets) {
                if (requestedSheetName.equals(meta.name())) {
                    return meta.index();
                }
            }
            throw new IllegalArgumentException("未找到指定工作表");
        }
        // S10DC-167: without an explicit choice prefer the first worksheet that holds data.
        for (SheetMetadata meta : sheets) {
            if (meta.rowCount() != null && meta.rowCount() > 0) {
                return meta.index();
            }
        }
        return sheets.isEmpty() ? 0 : sheets.get(0).index();
    }

    private List<SheetMetadata> listExcelSheets(Workbook workbook) {
        List<SheetMetadata> result = new ArrayList<>();
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            Sheet sheet = workbook.getSheetAt(i);
            FileParsingLimits.sheet(sheet);
            result.add(new SheetMetadata(i, sheet.getSheetName(), ExcelSheetSupport.countDataRows(sheet)));
        }
        return result;
    }

    private Sheet resolveSheet(Workbook workbook, int sheetIndex) {
        if (workbook == null || workbook.getNumberOfSheets() <= 0) {
            return null;
        }
        if (sheetIndex >= 0 && sheetIndex < workbook.getNumberOfSheets()) {
            return workbook.getSheetAt(sheetIndex);
        }
        return workbook.getSheetAt(0);
    }

    private FileUploadResult buildResult(
        String hostPath,
        String containerPath,
        String fileType,
        List<FileColumn> columns,
        String originalName,
        String fileId,
        String batchCode,
        String sheetName,
        Integer sheetIndex,
        List<SheetMetadata> sheets,
        String keyVersion,
        boolean encrypted,
        String fileHash,
        Long fileSize,
        Integer rowCount,
        Integer errorCount,
        List<List<String>> preview,
        String delimiter,
        String parseErrorSummary,
        List<Integer> malformedLines,
        String logTemplate,
        ResFileParser.Profile resProfile
    ) {
        LOG.info(
            "Uploaded encrypted file: {} -> {} ({} columns detected)",
            originalName,
            hostPath,
            columns == null ? 0 : columns.size()
        );
        return new FileUploadResult(
            hostPath,
            containerPath,
            fileType,
            columns,
            originalName,
            fileId,
            batchCode,
            sheetName,
            sheetIndex,
            sheets,
            keyVersion,
            encrypted,
            fileHash,
            fileSize,
            rowCount,
            errorCount,
            preview,
            delimiter,
            SqlFieldNameResolver.suggestTableName(originalName),
            parseErrorSummary,
            malformedLines == null ? List.of() : List.copyOf(malformedLines),
            logTemplate,
            resProfile
        );
    }

    private void writeEncryptedPayload(Path hostPath, byte[] plain, String keyVersion, byte[] iv) {
        try {
            byte[] cipher = crypto.encryptStrict(plain, iv);
            byte[] versionBytes = keyVersion.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (versionBytes.length > 255) {
                throw new IllegalStateException("keyVersion 过长，无法写入文件头: " + keyVersion);
            }
            try (
                OutputStream out = Files.newOutputStream(
                    hostPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
                )
            ) {
                out.write(versionBytes.length);
                out.write(versionBytes);
                out.write(iv);
                out.write(cipher);
            }
        } catch (Exception ex) {
            LOG.info(
                "Ingestion file upload encrypted payload write failed: hostPath={}, plainSize={}, keyVersion={}, error={}",
                hostPath,
                plain == null ? null : plain.length,
                keyVersion,
                ex.getMessage(),
                ex
            );
            deleteUploadQuietly(hostPath, "encrypted payload write failed");
            throw new IllegalStateException("文件加密保存失败: " + ex.getMessage(), ex);
        }
    }

    private void deleteUploadQuietly(Path hostPath, String reason) {
        if (hostPath == null) {
            return;
        }
        try {
            Files.deleteIfExists(hostPath);
        } catch (Exception cleanupEx) {
            LOG.warn("Failed to clean upload file after {}: {} ({})", reason, hostPath, cleanupEx.getMessage());
        }
    }

    private byte[] decryptStoredPayload(byte[] stored) {
        if (stored == null || stored.length < 14) {
            throw new IllegalStateException("文件内容不足，无法解析加密数据");
        }
        int versionLen = stored[0] & 0xFF;
        if (versionLen < 1 || versionLen > 64 || versionLen + 12 >= stored.length) {
            throw new IllegalStateException("加密文件头格式异常");
        }
        int ivStart = 1 + versionLen;
        int cipherStart = ivStart + 12;
        if (cipherStart >= stored.length) {
            throw new IllegalStateException("加密文件内容异常");
        }
        byte[] iv = java.util.Arrays.copyOfRange(stored, ivStart, cipherStart);
        byte[] cipherText = java.util.Arrays.copyOfRange(stored, cipherStart, stored.length);
        try {
            return crypto.decryptStrict(cipherText, iv);
        } catch (Exception ex) {
            throw new IllegalStateException("读取或解密文件失败: " + ex.getMessage(), ex);
        }
    }

    private String parseStoredKeyVersion(Path hostPath) {
        try {
            byte[] stored = Files.readAllBytes(hostPath);
            if (!isEncryptedFile(hostPath.getFileName().toString(), stored)) {
                return crypto.plaintextKeyVersion();
            }
            int versionLen = stored[0] & 0xFF;
            return new String(stored, 1, versionLen, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return crypto.currentKeyVersion();
        }
    }

    private boolean isEncryptedFile(String fileName, byte[] stored) {
        return StringUtils.hasText(fileName) && fileName.endsWith(".enc") && stored != null && stored.length > 13;
    }

    private int normalizePreviewLimit(Integer previewLimit) {
        if (previewLimit == null || previewLimit < 1) {
            return DEFAULT_PREVIEW_LIMIT;
        }
        if (previewLimit > MAX_PREVIEW_LIMIT) {
            return MAX_PREVIEW_LIMIT;
        }
        return previewLimit;
    }

    private String normalizeTraceId(String uploadTraceId) {
        return StringUtils.hasText(uploadTraceId) ? uploadTraceId.trim() : "-";
    }

    private Long storedFileSize(Path hostPath) {
        try {
            return hostPath == null || !Files.exists(hostPath) ? null : Files.size(hostPath);
        } catch (Exception ex) {
            LOG.debug("Failed to inspect stored upload size {}: {}", hostPath, ex.getMessage());
            return null;
        }
    }

    private String sanitizeOrDefault(String value, String fallback) {
        return StringUtils.hasText(value) ? value : fallback;
    }

    private Path resolveUploadedPath(String fileId) {
        String jobDir = resolveJobDir();
        Path uploadsDir = Paths.get(jobDir, UPLOADS_SUBDIR);
        String prefix = fileId + "_";
        try {
            try (var stream = Files.list(uploadsDir)) {
                return stream
                    .filter(path -> path.getFileName().toString().startsWith(prefix) && path.getFileName().toString().endsWith(".enc"))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("未找到上传文件，fileId=" + fileId));
            }
        } catch (java.nio.file.NoSuchFileException ex) {
            throw new IllegalArgumentException("未找到上传文件，fileId=" + fileId, ex);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("读取上传文件目录失败", ex);
        }
    }

    private String inferTypeFromCell(Cell cell) {
        if (cell == null) {
            return "string";
        }
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (type) {
            case NUMERIC -> DateUtil.isCellDateFormatted(cell) ? "date" : "double";
            case BOOLEAN -> "boolean";
            default -> "string";
        };
    }

    private String lowerType(String rawType) {
        if (!StringUtils.hasText(rawType)) {
            return "string";
        }
        return rawType.toLowerCase(Locale.ROOT);
    }

    private List<String> normalizeExcelRow(Row row, int colCount) {
        List<String> values = new ArrayList<>(colCount);
        for (int i = 0; i < colCount; i++) {
            if (row == null || row.getCell(i) == null) {
                values.add(null);
            } else {
                values.add(cellToString(row.getCell(i)));
            }
        }
        return values;
    }

    private String cellToString(Cell cell) {
        if (cell == null) {
            return null;
        }
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            if (cell instanceof org.apache.poi.xssf.usermodel.XSSFCell xssf && xssf.getRawValue() == null) {
                throw new IllegalArgumentException("公式单元格缺少已保存的计算结果（行 " + (cell.getRowIndex() + 1)
                    + "，列 " + (cell.getColumnIndex() + 1) + "），请在 Excel 中重新计算并保存后上传");
            }
            type = cell.getCachedFormulaResultType();
            if (type == CellType.ERROR || type == CellType._NONE) {
                throw new IllegalArgumentException("公式单元格的已保存结果无效（行 " + (cell.getRowIndex() + 1)
                    + "，列 " + (cell.getColumnIndex() + 1) + "），请修正并保存后上传");
            }
            if (type == CellType.BLANK) return null;
        }
        if (type == CellType.STRING) {
            return cell.getStringCellValue();
        }
        if (type == CellType.NUMERIC) {
            double val = cell.getNumericCellValue();
            if (val == Math.floor(val)) {
                return String.valueOf((long) val);
            }
            return String.valueOf(val);
        }
        if (type == CellType.BOOLEAN) return String.valueOf(cell.getBooleanCellValue());
        return cell.toString();
    }

    private String detectFileTypeFromPath(Path path) {
        String name = StringUtils.hasText(path.getFileName().toString()) ? path.getFileName().toString() : "";
        String baseName = name.endsWith(".enc") ? name.substring(0, Math.max(0, name.length() - 4)) : name;
        return resolveFileType(resolveExtension(baseName));
    }

    private String resolveFileType(String extension) {
        if (extension == null) {
            return null;
        }
        return switch (extension.toLowerCase(Locale.ROOT)) {
            case "xlsx", "xls" -> "excel";
            case "res" -> "res";
            case "csv" -> "csv";
            case "json", "jsonl", "ndjson" -> "json";
            case "log", "txt" -> "log";
            default -> null;
        };
    }

    private String resolveExtension(String filename) {
        if (!StringUtils.hasText(filename)) {
            return "";
        }
        int idx = filename.lastIndexOf('.');
        if (idx < 0 || idx >= filename.length() - 1) {
            return "";
        }
        return filename.substring(idx + 1);
    }

    private String sanitizeFileName(String name) {
        if (!StringUtils.hasText(name)) {
            return "upload";
        }
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    public List<FileColumn> parseExcelHeaders(byte[] plain) throws java.io.IOException {
        return parseExcelHeaders(plain, null);
    }

    /**
     * Header columns of the worksheet a task reads. A blank selector keeps the legacy first-sheet
     * behaviour; otherwise the selector is the saved sheet name or zero-based index (S10DC-167).
     */
    public List<FileColumn> parseExcelHeaders(byte[] plain, String sheetSelector) throws java.io.IOException {
        FileParsingLimits.size(plain.length, "excel");
        List<FileColumn> columns = new ArrayList<>();
        try (var operation = FileParsingLimits.operation(); Workbook workbook = FileParsingLimits.workbook(plain)) {
            Sheet sheet = ExcelSheetSupport.resolveSheet(workbook, sheetSelector);
            FileParsingLimits.sheet(sheet);
            if (sheet == null) {
                return columns;
            }
            Row headerRow = sheet.getRow(0);
            if (headerRow == null) {
                return columns;
            }
            Row sampleRow = ExcelSheetSupport.firstDataRow(sheet);
            Set<String> used = new LinkedHashSet<>();
            for (int i = 0; i < headerRow.getLastCellNum(); i++) {
                Cell headerCell = headerRow.getCell(i);
                String label = cellToString(headerCell);
                String name = SqlFieldNameResolver.resolve(label, i, used);
                String type = "string";
                if (sampleRow != null) {
                    Cell sampleCell = sampleRow.getCell(i);
                    type = inferTypeFromCell(sampleCell);
                }
                columns.add(new FileColumn(name.trim(), type, label == null ? "" : label.trim()));
            }
        }
        return columns;
    }

    private List<FileColumn> parseCsvHeaders(byte[] plain) {
        try (InputStream inputStream = new ByteArrayInputStream(plain)) {
            return parseCsvHeaders(inputStream);
        } catch (java.io.IOException ex) {
            throw new IllegalArgumentException("CSV 表头无法读取，请检查 UTF-8 编码", ex);
        }
    }

    private List<FileColumn> parseCsvHeaders(InputStream inputStream) throws java.io.IOException {
        return csvParseService.parseHeaders(inputStream);
    }

    private String sha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(data));
        } catch (Exception ex) {
            LOG.warn("Failed to calculate file hash: {}", ex.getMessage());
            return null;
        }
    }

    public List<String> cleanupForTask(com.yuzhi.dts.ingestion.domain.IngestionTask task) {
        if (task == null || task.getSourceConfig() == null) {
            return List.of();
        }
        var config = task.getSourceConfig();
        String fileId = config.path("_fileId").asText(null);
        if (!StringUtils.hasText(fileId) || !fileId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) {
            throw new IllegalStateException("MANAGED_FILE_ID_REQUIRED_FOR_DELETE");
        }
        try {
            Path configuredRoot = Paths.get(resolveJobDir(), UPLOADS_SUBDIR).toAbsolutePath().normalize();
            Path managedRoot = configuredRoot.toRealPath();
            String prefix = fileId + "_";
            List<Path> matches;
            try (var stream = Files.list(configuredRoot)) {
                matches = stream
                    .filter(path -> path.getFileName().toString().startsWith(prefix))
                    .filter(path -> path.getFileName().toString().endsWith(".enc"))
                    .toList();
            }
            if (matches.isEmpty()) {
                return List.of();
            }
            if (matches.size() != 1) {
                throw new IllegalStateException("MANAGED_FILE_DELETE_AMBIGUOUS");
            }
            Path path = matches.get(0).toAbsolutePath().normalize();
            if (!configuredRoot.equals(path.getParent())) {
                throw new IllegalStateException("MANAGED_FILE_PATH_OUTSIDE_ROOT");
            }
            java.nio.file.attribute.BasicFileAttributes attributes = Files.readAttributes(
                path,
                java.nio.file.attribute.BasicFileAttributes.class,
                java.nio.file.LinkOption.NOFOLLOW_LINKS
            );
            if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
                throw new IllegalStateException("MANAGED_FILE_DELETE_REJECTED_NON_REGULAR_FILE");
            }
            if (!managedRoot.equals(path.getParent().toRealPath())) {
                throw new IllegalStateException("MANAGED_FILE_PARENT_OUTSIDE_ROOT");
            }
            Files.delete(path);
            LOG.info("[rollback] Deleted managed upload fileId={}", fileId);
            return List.of(fileId);
        } catch (java.nio.file.NoSuchFileException ex) {
            return List.of();
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("MANAGED_FILE_DELETE_FAILED: " + ex.getMessage(), ex);
        }
    }
}
