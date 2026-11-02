package com.yuzhi.dts.ingestion.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;

/** A read-only proof from the latest sealed execution, never today's mutable task configuration. */
@RestController
@RequestMapping("/api/ingestion/internal/ods-maintenance/readiness")
@PreAuthorize(
        "hasAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).SERVICE_DTS_PLATFORM)")
public class OdsReadinessEvidenceResource {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public OdsReadinessEvidenceResource(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record Request(
            @NotNull UUID modelSpecId, @NotNull UUID physicalVersion, @NotNull Long objectId) {}

    public record Evidence(
            boolean found,
            Long executionId,
            Long revisionId,
            String effectiveChecksum,
            Instant completedAt,
            Long rowsWritten,
            JsonNode target) {
        static Evidence missing() {
            return new Evidence(false, null, null, null, null, null, null);
        }
    }

    @PostMapping
    public Evidence latest(@Valid @RequestBody Request command) {
        var values =
                jdbc.query(
                        """
select e.id,e.task_revision_id,e.effective_config_checksum,e.end_time,e.status,e.rows_read,e.rows_written,e.rows_failed,
 r.task_snapshot #> '{destinationConfig,modelTarget}' as target,
 r.task_snapshot->>'syncMode' as sync_mode, r.effective_config_checksum as revision_checksum,
             (r.runtime_snapshot is not null and r.runtime_snapshot_iv is not null) as sealed
from ingestion_execution e join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
where r.task_snapshot #>> '{destinationConfig,modelTarget,modelSpecId}'=?
 and r.task_snapshot #>> '{destinationConfig,modelTarget,physicalVersion}'=?
 and r.task_snapshot #>> '{destinationConfig,modelTarget,objectId}'=?
order by e.id desc limit 1
""",
                        (r, n) -> {
                            Long read = r.getObject("rows_read", Long.class),
                                    written = r.getObject("rows_written", Long.class),
                                    failed = r.getObject("rows_failed", Long.class);
                            if (!r.getBoolean("sealed") || !java.util.Objects.equals(r.getString("revision_checksum"),r.getString("effective_config_checksum")) || !"success".equalsIgnoreCase(r.getString("status"))
                                    || !"full_refresh".equalsIgnoreCase(r.getString("sync_mode"))
                                    || r.getTimestamp("end_time") == null
                                    || written == null
                                    || written < 0
                                    || !written.equals(read)
                                    || failed != null && failed != 0) return Evidence.missing();
                            try {
                                return new Evidence(
                                        true,
                                        r.getLong("id"),
                                        r.getLong("task_revision_id"),
                                        r.getString("effective_config_checksum"),
                                        r.getTimestamp("end_time").toInstant(),
                                        written,
                                        json.readTree(r.getString("target")));
                            } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
                                return Evidence.missing();
                            }
                        },
                        command.modelSpecId().toString(),
                        command.physicalVersion().toString(),
                        command.objectId().toString());
        return values.isEmpty() ? Evidence.missing() : values.getFirst();
    }
}
