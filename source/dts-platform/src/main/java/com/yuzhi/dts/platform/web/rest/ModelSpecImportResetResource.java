package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.imports.reset.ModelSpecImportResetService;
import com.yuzhi.dts.platform.service.modeling.imports.reset.ModelSpecImportResetService.ResetPreview;
import com.yuzhi.dts.platform.service.modeling.imports.reset.ModelSpecImportResetService.ResetRequest;
import com.yuzhi.dts.platform.service.modeling.imports.reset.ModelSpecImportResetService.ResetResult;
import com.yuzhi.dts.platform.service.modeling.imports.reset.ModelSpecImportResetService.ResetScopeRequest;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Retires the models one dbt project imported into a plan so the same package can be imported again. */
@RestController
@RequestMapping("/api/modeling/model-spec-imports/resets")
public class ModelSpecImportResetResource {

    private static final String MODEL_MAINTAINER_EXPRESSION =
        "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_MAINTAINERS)";

    private final ModelSpecImportResetService service;
    private final WarehousePlanActorProvider actorProvider;
    private final String serverTenantId;

    public ModelSpecImportResetResource(
        ModelSpecImportResetService service,
        WarehousePlanActorProvider actorProvider,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String serverTenantId
    ) {
        this.service = service;
        this.actorProvider = actorProvider;
        this.serverTenantId = serverTenantId;
    }

    @PostMapping("/preview")
    @PreAuthorize(MODEL_MAINTAINER_EXPRESSION)
    public ApiResponse<ResetPreview> preview(@RequestBody(required = false) ResetScopeRequest request) {
        return ApiResponses.ok(service.preview(serverTenantId, actorId(), request));
    }

    @PostMapping
    @PreAuthorize(MODEL_MAINTAINER_EXPRESSION)
    public ApiResponse<ResetResult> reset(
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ResetRequest request
    ) {
        return ApiResponses.ok(service.reset(serverTenantId, actorId(), idempotencyKey, request));
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> handleModelSpecError(ModelSpecException exception) {
        HttpStatus status = switch (exception.kind()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
        };
        ApiResponse<Object> response = new ApiResponse<>(
            ResultStatus.ERROR.getCode(),
            exception.getMessage(),
            exception.code(),
            exception.details()
        );
        return ResponseEntity.status(status).body(response);
    }

    private String actorId() {
        WarehousePlanActorProvider.WarehousePlanActor actor = actorProvider.currentActor();
        return actor == null ? null : actor.ownerId();
    }
}
