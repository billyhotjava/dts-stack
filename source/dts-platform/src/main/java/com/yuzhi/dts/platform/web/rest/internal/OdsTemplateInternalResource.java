package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateDiff;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateService;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service read-only REST endpoints for ODS templates consumed by dts-ingestion (F3/S16/T01).
 */
@RestController
@RequestMapping("/api/internal/modeling/ods-templates")
public class OdsTemplateInternalResource {

    private final OdsTemplateService service;

    public OdsTemplateInternalResource(OdsTemplateService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ROLE_SERVICE_INTERNAL')")
    public ApiResponse<List<OdsTemplateView>> list(
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "domainId", required = false) UUID domainId,
        @RequestParam(value = "packageKey", required = false) String packageKey
    ) {
        return ApiResponses.ok(service.listInternal(keyword, domainId, packageKey));
    }

    @GetMapping("/{codeOrTableName}")
    @PreAuthorize("hasAuthority('ROLE_SERVICE_INTERNAL')")
    public ApiResponse<OdsTemplateView> get(
        @PathVariable("codeOrTableName") String codeOrTableName,
        @RequestParam(value = "revision", required = false) Integer revision
    ) {
        return ApiResponses.ok(service.getInternal(codeOrTableName, revision));
    }

    @GetMapping("/{codeOrTableName}/diff")
    @PreAuthorize("hasAuthority('ROLE_SERVICE_INTERNAL')")
    public ApiResponse<OdsTemplateDiff> diff(
        @PathVariable("codeOrTableName") String codeOrTableName,
        @RequestParam(value = "fromRevision", required = false) Integer fromRevision,
        @RequestParam(value = "toRevision", required = false) Integer toRevision
    ) {
        return ApiResponses.ok(service.diffInternal(codeOrTableName, fromRevision, toRevision));
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> handleModelSpecException(ModelSpecException ex) {
        HttpStatus status = ex.kind() == ModelSpecException.Kind.NOT_FOUND ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(new ApiResponse<>(status.value(), ex.getMessage(), ex.code(), null));
    }
}
