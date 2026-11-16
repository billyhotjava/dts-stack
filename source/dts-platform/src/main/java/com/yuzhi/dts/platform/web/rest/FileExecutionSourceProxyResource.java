package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/ingestion/tasks/{taskId}/executions/{executionId}/file-source")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
public class FileExecutionSourceProxyResource {
    private final IngestionServiceClient ingestion;
    private final IngestionAccessDecisionService access;
    private final CatalogClassificationService classifications;
    private final ClassificationUtils clearance;
    public FileExecutionSourceProxyResource(IngestionServiceClient ingestion, IngestionAccessDecisionService access,
        CatalogClassificationService classifications, ClassificationUtils clearance) {
        this.ingestion = ingestion; this.access = access;
        this.classifications = classifications; this.clearance = clearance;
    }
    @GetMapping
    public ResponseEntity<ApiResponse<Object>> get(@PathVariable long taskId, @PathVariable long executionId) {
        access.requireTaskAccess(taskId, true);
        var response = access.sanitizeResponse(ingestion.getExecutionFileSource(taskId, executionId));
        if (response.getStatus() == 200) {
            if (!(response.getData() instanceof Map<?, ?> source))
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "文件来源信息无效");
            if (source.get("fileId") instanceof String fileId) {
                var seal = classifications.resolve("FILE", "ingestion-upload:" + fileId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "原文件密级封存不存在"));
                String userLevel = clearance.getCurrentUserExplicitMaxLevel()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "当前用户未配置密级"));
                if (!SecurityLevelCatalog.isDataAtLeast(userLevel,
                    SecurityLevelCatalog.requireDataLevel(seal.getEffectiveLevel()).code()))
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "原文件密级超出当前用户权限");
                if (!CatalogClassificationService.STATUS_PROPAGATED.equals(seal.getPropagationStatus())
                    || !(source.get("fileHash") instanceof String checksum)
                    || !checksum.equalsIgnoreCase(seal.getEvidenceChecksum()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "原文件密级封存或摘要已变化，请重新核对文件");
            }
        }
        return ResponseEntity.status(response.getStatus()).cacheControl(CacheControl.noStore()).body(response);
    }
}
