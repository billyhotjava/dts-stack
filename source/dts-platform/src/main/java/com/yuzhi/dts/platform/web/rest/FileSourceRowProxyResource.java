package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Checks the existing upload classification seal before retrieving any original cell content. */
@RestController
@RequestMapping("/api/ingestion/files/source-rows")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
public class FileSourceRowProxyResource {
    public record Request(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{0,127}") String fileId,
        @NotBlank @Pattern(regexp = "[a-fA-F0-9]{64}") String fileChecksum,
        @Min(1) @Max(100001) int rowNumber,
        @Size(max = 31) String sheetName,
        @Min(0) Integer sheetIndex
    ) {}

    private final IngestionServiceClient ingestion;
    private final CatalogClassificationService classifications;
    private final ClassificationUtils clearance;

    public FileSourceRowProxyResource(IngestionServiceClient ingestion, CatalogClassificationService classifications,
                                     ClassificationUtils clearance) {
        this.ingestion = ingestion;
        this.classifications = classifications;
        this.clearance = clearance;
    }

    @PostMapping("/lookup")
    public ResponseEntity<ApiResponse<Object>> lookup(@Valid @RequestBody Request request) {
        var userLevel = clearance.getCurrentUserExplicitMaxLevel();
        if (userLevel.isEmpty()) return error(403, "当前用户未配置密级，不能查看原文件", "FILE_SOURCE_CLEARANCE_REQUIRED");
        var seal = classifications.resolve("FILE", "ingestion-upload:" + request.fileId());
        if (seal.isEmpty()) return error(404, "原文件密级封存不存在，请重新上传文件", "FILE_SOURCE_SEAL_NOT_FOUND");
        var snapshot = seal.orElseThrow();
        String fileLevel = SecurityLevelCatalog.requireDataLevel(snapshot.getEffectiveLevel()).code();
        if (!SecurityLevelCatalog.isDataAtLeast(userLevel.orElseThrow(), fileLevel)) {
            return error(403, "原文件密级超出当前用户权限", "FILE_SOURCE_CLASSIFICATION_FORBIDDEN");
        }
        if (!CatalogClassificationService.STATUS_PROPAGATED.equals(snapshot.getPropagationStatus())
            || !snapshot.getEvidenceChecksum().equalsIgnoreCase(request.fileChecksum())) {
            return error(409, "原文件密级封存或摘要已变化，请重新核对文件", "FILE_SOURCE_SEAL_STALE");
        }
        ApiResponse<Object> response = ingestion.lookupFileSourceRow(request);
        int status = response.getStatus();
        if (status == 200) {
            if (!(response.getData() instanceof Map<?, ?> row)
                || !request.fileId().equals(row.get("fileId"))
                || !(row.get("fileChecksum") instanceof String checksum) || !request.fileChecksum().equalsIgnoreCase(checksum)
                || !Integer.valueOf(request.rowNumber()).equals(row.get("rowNumber"))
                || !(row.get("cells") instanceof List<?>) || !(row.get("headerCells") instanceof List<?>)) {
                return error(502, "原文件查询结果与请求位置不一致", "FILE_SOURCE_RESPONSE_INVALID");
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
        }
        return switch (status) {
            case 400 -> error(400, "原文件位置或内容无效，请检查工作表和行号", "FILE_SOURCE_ROW_INVALID");
            case 404 -> error(404, "原文件或指定行不存在", "FILE_SOURCE_ROW_NOT_FOUND");
            case 409 -> error(409, "原文件摘要与批次记录不一致", "FILE_SOURCE_CHECKSUM_MISMATCH");
            default -> error(status >= 500 && status <= 599 ? status : 502, "原文件暂时无法读取", "FILE_SOURCE_UNAVAILABLE");
        };
    }

    private ResponseEntity<ApiResponse<Object>> error(int status, String message, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
            .body(new ApiResponse<>(status, message, code, null));
    }
}
