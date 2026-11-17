package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.DeletedModelTaskCleanupWorker;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/ingestion/internal/model-deletions")
@PreAuthorize("hasAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).SERVICE_DTS_PLATFORM)")
public class ModelDeletionInternalResource {
    private final DeletedModelTaskCleanupWorker cleanup;
    public ModelDeletionInternalResource(DeletedModelTaskCleanupWorker cleanup) {this.cleanup=cleanup;}
    public record Deleted(@NotNull UUID modelSpecId) {}
    @PostMapping
    public ResponseEntity<Void> modelDeleted(@Valid @RequestBody Deleted request) {
        cleanup.modelDeleted(request.modelSpecId());
        return ResponseEntity.accepted().build();
    }
}
