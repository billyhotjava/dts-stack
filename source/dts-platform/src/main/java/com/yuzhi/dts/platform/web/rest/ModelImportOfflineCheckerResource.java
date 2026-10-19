package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.imports.kit.ModelImportOfflineCheckerDistribution;
import java.io.IOException;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/modeling/model-spec-imports")
public class ModelImportOfflineCheckerResource {
    private final ModelImportOfflineCheckerDistribution distribution;

    public ModelImportOfflineCheckerResource(ModelImportOfflineCheckerDistribution distribution) {
        this.distribution = distribution;
    }

    @GetMapping("/offline-checker")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).CATALOG_MAINTAINERS)")
    public ResponseEntity<Resource> download(@RequestParam UUID planId) throws IOException {
        Resource archive = distribution.download(planId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("dts-dbt-check.zip").build().toString())
            .contentType(MediaType.parseMediaType("application/zip")).contentLength(archive.contentLength()).body(archive);
    }
}
