package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.infra.DefaultDestinationSyncService;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/file-scope-preview")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
public class FileScopePreviewProxyResource {
    public record Request(@Positive Long taskId, @NotNull UUID dataSourceId,
                          @NotBlank @Size(max = 255) String targetTable,
                          @NotBlank @Size(max = 128) String scopeCode, @NotBlank @Size(max = 128) String periodCode) {}

    private final IngestionServiceClient ingestion;
    private final IngestionAccessDecisionService access;
    private final DefaultDestinationSyncService destinations;

    public FileScopePreviewProxyResource(
        IngestionServiceClient ingestion, IngestionAccessDecisionService access, DefaultDestinationSyncService destinations
    ) {
        this.ingestion = ingestion;
        this.access = access;
        this.destinations = destinations;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<Object>> preview(@Valid @RequestBody Request request) {
        if (request.taskId() != null) access.requireTaskAccess(request.taskId(), true);
        access.requireDataSourceAccess(request.dataSourceId(), true);
        String table = request.targetTable().trim();
        Request scoped = table.contains(".") ? request : new Request(
            request.taskId(),
            request.dataSourceId(),
            destinations.previewDestinationSchema(request.dataSourceId()) + "." + table,
            request.scopeCode(),
            request.periodCode()
        );
        var response = access.sanitizeResponse(ingestion.previewFileScope(scoped));
        return ResponseEntity.status(response.getStatus()).cacheControl(CacheControl.noStore()).body(response);
    }
}
