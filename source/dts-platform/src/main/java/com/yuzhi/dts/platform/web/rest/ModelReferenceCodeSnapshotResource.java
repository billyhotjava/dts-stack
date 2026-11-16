package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelReferenceCodeMapping;
import com.yuzhi.dts.platform.service.modeling.ModelReferenceCodeSnapshotService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/modeling/model-specs/{id}/reference-code-snapshot")
public class ModelReferenceCodeSnapshotResource {
    private final ModelReferenceCodeSnapshotService service;
    private final String tenant;
    public ModelReferenceCodeSnapshotResource(ModelReferenceCodeSnapshotService service,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service = service; this.tenant = tenant;
    }
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<ModelReferenceCodeMapping.Snapshot>> select(@PathVariable UUID id,
        @RequestParam String codeTypeId, @RequestParam String sourceSystem) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(service.select(tenant, id, codeTypeId, sourceSystem)));
    }
    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> invalid(ModelSpecException error) {
        int status = switch(error.kind()) { case BAD_REQUEST -> 400; case UNPROCESSABLE -> 422; case FORBIDDEN -> 403;
            case NOT_FOUND -> 404; case CONFLICT -> 409; case PRECONDITION_REQUIRED -> 428; };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(),error.getMessage(),error.code(),error.details()));
    }
}
