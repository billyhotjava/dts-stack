package com.yuzhi.dts.platform.web.rest.catalog;

import com.yuzhi.dts.platform.service.catalog.UnstructuredAssetService;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/catalog/unstructured-assets")
@PreAuthorize("isAuthenticated()")
public class UnstructuredAssetResource {

    private final UnstructuredAssetService assetService;

    public UnstructuredAssetResource(UnstructuredAssetService assetService) {
        this.assetService = assetService;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> list(
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "category", required = false) String category,
        @RequestParam(value = "dataLevel", required = false) String dataLevel,
        @RequestParam(value = "page", defaultValue = "0") int page,
        @RequestParam(value = "size", defaultValue = "20") int size,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        return ApiResponses.ok(assetService.list(keyword, category, dataLevel, page, size, activeDept));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> get(
        @PathVariable UUID id,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        return ApiResponses.ok(assetService.get(id, activeDept));
    }

    @PostMapping(value = { "", "/upload" }, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> upload(
        @RequestPart("file") MultipartFile file,
        @RequestParam(value = "name", required = false) String name,
        @RequestParam(value = "category", required = false) String category,
        @RequestParam(value = "dataLevel", required = false) String dataLevel,
        @RequestParam(value = "domainId", required = false) UUID domainId,
        @RequestParam(value = "ownerDept", required = false) String ownerDept,
        @RequestParam(value = "tags", required = false) String tags,
        @RequestParam(value = "description", required = false) String description,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        UnstructuredAssetService.UploadMetadata metadata = new UnstructuredAssetService.UploadMetadata(
            name,
            category,
            dataLevel,
            domainId,
            ownerDept,
            tags,
            description
        );
        return ApiResponses.ok(assetService.upload(file, metadata, activeDept));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(
        @PathVariable UUID id,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        UnstructuredAssetService.DownloadPayload payload = assetService.prepareDownload(id, activeDept);
        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(payload.contentType());
        } catch (InvalidMediaTypeException ex) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        String disposition = ContentDisposition.attachment()
            .filename(payload.filename(), StandardCharsets.UTF_8)
            .build()
            .toString();
        return ResponseEntity.ok()
            .contentType(mediaType)
            .contentLength(payload.fileSize())
            .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
            .header("X-Content-Type-Options", "nosniff")
            .header(HttpHeaders.CACHE_CONTROL, "no-store, private")
            .body(payload.resource());
    }

    @PutMapping("/{id}")
    public ApiResponse<Map<String, Object>> update(
        @PathVariable UUID id,
        @RequestBody(required = false) UnstructuredAssetService.UpdateRequest body,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        return ApiResponses.ok(assetService.update(id, body, activeDept));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Object>> delete(
        @PathVariable UUID id,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        return ApiResponses.ok(assetService.delete(id, activeDept));
    }
}
