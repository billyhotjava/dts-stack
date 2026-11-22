package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateMigrationService;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-authenticated internal migration endpoints invoked by formal upgrade scripts (F3/S16/T03).
 */
@RestController
@RequestMapping("/api/internal/modeling/ods-template-migrations")
@PreAuthorize("hasAuthority('" + AuthoritiesConstants.SERVICE_INTERNAL + "')")
public class OdsTemplateMigrationInternalResource {

    private final OdsTemplateMigrationService migrationService;

    public OdsTemplateMigrationInternalResource(OdsTemplateMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    @GetMapping("/preview")
    public ApiResponse<OdsTemplateMigrationService.PreviewResult> preview() {
        return ApiResponses.ok(migrationService.preview());
    }

    @PostMapping("/execute")
    public ApiResponse<OdsTemplateMigrationService.ExecuteResult> execute() {
        return ApiResponses.ok(migrationService.execute("system:upgrade-migration"));
    }

    @GetMapping("/verify")
    public ApiResponse<OdsTemplateMigrationService.VerifyResult> verify() {
        return ApiResponses.ok(migrationService.verify());
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> handleModelSpecException(ModelSpecException ex) {
        HttpStatus status = switch (ex.kind()) {
            case CONFLICT -> HttpStatus.CONFLICT;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(status.value(), ex.getMessage(), ex.code(), null));
    }
}
