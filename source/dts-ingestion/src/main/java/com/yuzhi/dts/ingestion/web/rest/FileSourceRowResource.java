package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.FileSourceRowService;
import jakarta.validation.Valid;
import java.util.NoSuchElementException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/files/source-rows")
@PreAuthorize(
    "hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)" +
    " && hasAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).SERVICE_DTS_PLATFORM)" +
    " && !authentication.name.startsWith('service:')"
)
public class FileSourceRowResource {
    private static final Logger LOG = LoggerFactory.getLogger(FileSourceRowResource.class);
    private final FileSourceRowService service;

    public FileSourceRowResource(FileSourceRowService service) { this.service = service; }

    @PostMapping("/lookup")
    public ResponseEntity<FileSourceRowService.SourceRow> lookup(@Valid @RequestBody FileSourceRowService.Request request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.lookup(request));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<ApiResponse<Object>> missingRow() {
        return error(404, "原文件中不存在该行或记录", "FILE_SOURCE_ROW_NOT_FOUND");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Object>> invalidRow(IllegalArgumentException failure) {
        if (failure.getMessage() != null && failure.getMessage().startsWith("未找到上传文件")) {
            return error(404, "原文件不存在或已过留存期限", "FILE_SOURCE_NOT_FOUND");
        }
        return error(400, "原文件位置或内容无效，请检查工作表和行号", "FILE_SOURCE_ROW_INVALID");
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiResponse<Object>> unavailableFile(IllegalStateException failure) {
        if (failure.getMessage() != null && failure.getMessage().startsWith("FILE_CHECKSUM_MISMATCH:")) {
            return error(409, "原文件摘要与批次记录不一致，不能用于来源追溯", "FILE_SOURCE_CHECKSUM_MISMATCH");
        }
        LOG.error("event=file_source_read_failed errorType={}", failure.getClass().getSimpleName());
        return error(500, "原文件暂时无法读取", "FILE_SOURCE_UNAVAILABLE");
    }

    private ResponseEntity<ApiResponse<Object>> error(int status, String message, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
            .body(new ApiResponse<>(status, message, code, null));
    }
}
