package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.IngestionExecutionCommandService;
import com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Cancellation uses the submitted revision and parent identity, never the task's current draft. */
@RestController
@RequestMapping("/internal/api-ingestion/submissions")
public class IngestionSubmissionControlResource {
    private final IngestionExecutionCommandService commands;

    public IngestionSubmissionControlResource(IngestionExecutionCommandService commands) { this.commands = commands; }

    public record CancelRequest(@NotNull @Positive Long taskId, @NotNull @Positive Long revisionId,
        @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String configChecksum,
        @NotBlank @Size(max = 250) String airflowDagId, @NotBlank @Size(max = 250) String airflowRunId) {}

    @PostMapping("/{executionId}/cancel")
    @PreAuthorize("hasAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).OP_ADMIN)"
        + " and hasAuthority('ROLE_SERVICE_DTS_AIRFLOW') and authentication.name.startsWith('service:')")
    public ResponseEntity<IngestionExecutionDTO> cancel(@PathVariable Long executionId,
        @Valid @RequestBody CancelRequest request) {
        return ResponseEntity.accepted().body(commands.cancelSubmission(request.taskId(), executionId, request.revisionId(),
            request.configChecksum(), request.airflowDagId(), request.airflowRunId()));
    }
}
