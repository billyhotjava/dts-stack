package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateDiff;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateRevisionView;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateService;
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
 * User-facing read-only REST endpoints for ODS landing templates (F3/S16/T01).
 */
@RestController
@RequestMapping("/api/modeling/ods-templates")
public class OdsTemplateResource {

    private final OdsTemplateService service;

    public OdsTemplateResource(OdsTemplateService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<OdsTemplateView>> list(
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "domainId", required = false) UUID domainId,
        @RequestParam(value = "packageKey", required = false) String packageKey
    ) {
        return ApiResponses.ok(service.listForCurrentUser(keyword, domainId, packageKey));
    }

    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<OdsTemplateView> get(@PathVariable("id") String id) {
        return ApiResponses.ok(service.getForCurrentUser(id));
    }

    @GetMapping("/{id}/revisions")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<OdsTemplateRevisionView>> revisions(@PathVariable("id") String id) {
        return ApiResponses.ok(service.listRevisionsForCurrentUser(id));
    }

    @GetMapping("/{id}/diff")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<OdsTemplateDiff> diff(
        @PathVariable("id") String id,
        @RequestParam(value = "fromRevision", required = false) Integer fromRevision,
        @RequestParam(value = "toRevision", required = false) Integer toRevision
    ) {
        return ApiResponses.ok(service.diffForCurrentUser(id, fromRevision, toRevision));
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> handleModelSpecException(ModelSpecException ex) {
        HttpStatus status = switch (ex.kind()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case CONFLICT -> HttpStatus.CONFLICT;
            case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(status.value(), ex.getMessage(), ex.code(), null));
    }
}
