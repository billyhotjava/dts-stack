package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateMigrationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administrative REST endpoints for idempotent ODS model -> template migration (F3/S16/T03).
 */
@RestController
@RequestMapping("/api/modeling/ods-template-migrations")
@PreAuthorize(
    "hasAnyAuthority('" + AuthoritiesConstants.ADMIN + "','" + AuthoritiesConstants.OP_ADMIN + "','" + AuthoritiesConstants.INST_DATA_OWNER + "')"
)
public class OdsTemplateMigrationResource {

    private final OdsTemplateMigrationService migrationService;

    public OdsTemplateMigrationResource(OdsTemplateMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    @GetMapping("/preview")
    public ApiResponse<OdsTemplateMigrationService.PreviewResult> preview() {
        return ApiResponses.ok(migrationService.preview());
    }

    @PostMapping("/execute")
    public ApiResponse<OdsTemplateMigrationService.ExecuteResult> execute() {
        String actor = SecurityUtils.getCurrentUserLogin().orElse("admin");
        return ApiResponses.ok(migrationService.execute(actor));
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
