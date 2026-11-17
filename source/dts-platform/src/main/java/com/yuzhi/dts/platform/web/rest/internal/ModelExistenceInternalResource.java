package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/internal/modeling/model-specs")
@PreAuthorize("hasAuthority('ROLE_SERVICE_INTERNAL') and authentication.name == 'service:dts-ingestion'")
public class ModelExistenceInternalResource {
    private final ModelSpecRepository models;
    private final String tenant;
    public ModelExistenceInternalResource(ModelSpecRepository models,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.models=models;
        this.tenant=tenant;
    }
    public record Models(@NotNull @Size(min=1,max=200) List<@NotNull UUID> modelSpecIds) {}
    @PostMapping("/existence")
    @Transactional(readOnly=true)
    public ApiResponse<Set<UUID>> existing(@Valid @RequestBody Models request) {
        return ApiResponses.ok(models.existingIds(tenant,request.modelSpecIds()));
    }
}
