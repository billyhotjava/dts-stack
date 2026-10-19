package com.yuzhi.dts.platform.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewJobService;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewJobService.Job;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/modeling/model-spec-imports/dbt/inspection-jobs")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).CATALOG_MAINTAINERS)")
public class ModelImportInspectionJobResource {
    private final ModelSpecImportPreviewJobService jobs;
    private final ModelImportLimits limits;
    public ModelImportInspectionJobResource(ModelSpecImportPreviewJobService jobs, ModelImportLimits limits) { this.jobs = jobs; this.limits = limits; }

    @PostMapping(consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<Job>> submit(@RequestParam UUID planId, @RequestPart("archive") MultipartFile archive) throws IOException {
        if (archive == null || archive.isEmpty() || archive.getSize() > limits.get(Limit.ARCHIVE_BYTES)) {
            throw new IllegalArgumentException("ZIP upload exceeds configured size");
        }
        // Bounded reading does not trust the multipart-declared size.
        byte[] bytes;
        try (var stream = archive.getInputStream()) { bytes = stream.readNBytes(Math.toIntExact(limits.get(Limit.ARCHIVE_BYTES) + 1)); }
        if (bytes.length > limits.get(Limit.ARCHIVE_BYTES)) throw new IllegalArgumentException("ZIP upload exceeds configured size");
        return ResponseEntity.accepted().body(ApiResponses.ok(jobs.submitInspection(planId, bytes)));
    }
    @GetMapping public ApiResponse<List<Job>> mine() { return ApiResponses.ok(jobs.inspections()); }
    @GetMapping("/{id}") public ApiResponse<Job> get(@PathVariable UUID id) { return ApiResponses.ok(jobs.get(id)); }
    @PostMapping("/{id}/cancel") public ApiResponse<Job> cancel(@PathVariable UUID id) { return ApiResponses.ok(jobs.cancel(id)); }
    @GetMapping("/{id}/result") public ApiResponse<JsonNode> result(@PathVariable UUID id) { return ApiResponses.ok(jobs.inspectionResult(id)); }

    @ExceptionHandler(ModelSpecImportPreviewException.class)
    public ResponseEntity<ApiResponse<Object>> handle(ModelSpecImportPreviewException failure) {
        int status = switch (failure.kind()) {
            case BAD_REQUEST -> 400; case FORBIDDEN -> 403; case NOT_FOUND -> 404; case GONE -> 410;
            case UNPROCESSABLE -> 422; case RATE_LIMITED -> 429;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(), failure.getMessage(), failure.code(), failure.details()));
    }
    @ExceptionHandler({ IllegalArgumentException.class, IOException.class })
    public ResponseEntity<ApiResponse<Object>> invalid(Exception failure) {
        return ResponseEntity.badRequest().body(ApiResponses.error("MODEL_IMPORT_ARCHIVE_INVALID", "ZIP 上传无效或超出限额，请检查后重试"));
    }
}
