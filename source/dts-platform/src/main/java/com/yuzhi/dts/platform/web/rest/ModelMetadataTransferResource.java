package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelMetadataTransferService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbookIO;

import jakarta.validation.Valid;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/modeling/model-metadata")
@PreAuthorize("isAuthenticated()")
public class ModelMetadataTransferResource {
    private final ModelMetadataTransferService service;
    private final String tenant;

    public ModelMetadataTransferResource(
            ModelMetadataTransferService service,
            @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service = service;
        this.tenant = tenant;
    }

    @GetMapping("/template")
    public ResponseEntity<byte[]> template() {
        byte[] bytes = service.template();
        return file(
                bytes,
                "model-metadata-v1.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                ModelWorkbookIO.sha256(bytes));
    }

    @PostMapping(value = "/inspect", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<ModelMetadataTransferService.Inspection> inspect(
            @RequestPart("file") MultipartFile file,
            @RequestParam String mode,
            @RequestParam String classification,
            @RequestHeader(value = "X-Active-Dept", required = false) String department,
            @RequestParam(defaultValue = "0") int sheetIndex,
            @RequestParam(defaultValue = "1") int headerRow)
            throws java.io.IOException {
        if (file == null
                || file.isEmpty()
                || file.getSize() > ModelWorkbookIO.MAX_UPLOAD_BYTES
                || file.getOriginalFilename() == null
                || !file.getOriginalFilename().toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx"))
            throw ModelWorkbookIO.invalid("请上传不超过5MB的xlsx文件");
        byte[] bytes;
        try (var in = file.getInputStream()) {
            bytes = in.readNBytes(ModelWorkbookIO.MAX_UPLOAD_BYTES + 1);
        }
        return ApiResponses.ok(
                service.inspect(bytes, mode, sheetIndex, headerRow, classification, department));
    }

    @PostMapping("/export")
    public ResponseEntity<byte[]> export(
            @Valid @RequestBody ModelMetadataTransferService.ExportCommand command) {
        var result = service.export(tenant, command);
        return file(result.bytes(), "model-metadata.zip", "application/zip", result.checksum());
    }

    private static ResponseEntity<byte[]> file(
            byte[] bytes, String name, String contentType, String checksum) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .contentLength(bytes.length)
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(name).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-SHA256", checksum)
                .header("X-Content-Type-Options", "nosniff")
                .body(bytes);
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> failure(ModelSpecException failure) {
        HttpStatus status =
                switch (failure.kind()) {
                    case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
                    case FORBIDDEN -> HttpStatus.FORBIDDEN;
                    case NOT_FOUND -> HttpStatus.NOT_FOUND;
                    case CONFLICT -> HttpStatus.CONFLICT;
                    case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
                    case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
                };
        return ResponseEntity.status(status)
                .body(
                        new ApiResponse<>(
                                ResultStatus.ERROR.getCode(),
                                failure.getMessage(),
                                failure.code(),
                                failure.details()));
    }
}
