package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.OdsPreparationService;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Uses the same authenticated model scope as building; ownership is always explicit. */
@RestController
@RequestMapping("/api/modeling/model-specs/{id}/ods-preparation")
public class OdsPreparationResource {
    private final OdsPreparationService service;
    private final String tenant;
    public OdsPreparationResource(OdsPreparationService service,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service=service;this.tenant=tenant;
    }
    public record Confirmation(@NotBlank @Pattern(regexp="[a-f0-9]{64}") String fingerprint,
        @NotBlank @Size(max=321) String targetRelation) {}
    public record DataConfirmation(@NotBlank @Pattern(regexp="[a-f0-9]{64}") String fingerprint) {}
    @GetMapping
    public ApiResponse<OdsPreparationService.Preparation> inspect(@PathVariable UUID id) {
        return ApiResponses.ok(service.inspectForUser(tenant,id));
    }
    @PostMapping("/adopt")
    public ApiResponse<OdsPreparationService.Preparation> adopt(@PathVariable UUID id,@Valid @RequestBody Confirmation command) {
        return ApiResponses.ok(service.adopt(tenant,id,command.fingerprint(),command.targetRelation()));
    }
    @PostMapping("/confirm-data")
    public ApiResponse<OdsPreparationService.Preparation> confirmData(@PathVariable UUID id,@Valid @RequestBody DataConfirmation command) {
        return ApiResponses.ok(service.confirmData(tenant,id,command.fingerprint()));
    }
    @ExceptionHandler(ModelReleaseCandidateException.class)
    public ResponseEntity<ApiResponse<Object>> error(ModelReleaseCandidateException ex) {
        HttpStatus status=switch(ex.kind()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
            case CONFLICT -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(),ex.getMessage(),ex.code(),ex.details()));
    }
}
