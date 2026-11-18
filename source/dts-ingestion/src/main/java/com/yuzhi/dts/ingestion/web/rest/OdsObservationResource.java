package com.yuzhi.dts.ingestion.web.rest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Bounded read-only observations. Private snapshots, credentials and error values never leave ingestion. */
@RestController
@RequestMapping("/api/ingestion/internal/ods-maintenance/observations")
@PreAuthorize("hasAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).SERVICE_DTS_PLATFORM)")
public class OdsObservationResource {
    private static final Set<String> PHYSICAL_FIELDS = Set.of(
        "modelSpecId", "physicalVersion", "objectId", "dataSourceId", "databaseName", "schemaName", "tableName");
    private static final List<String> BINDING_FIELDS = List.of(
        "schemaVersion", "modelSpecId", "modelRevision", "modelChecksum", "implementationRevision",
        "implementationChecksum", "environment", "candidateId", "dataSourceId", "databaseName", "schemaName",
        "tableName", "objectId", "physicalVersion");
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;

    public OdsObservationResource(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.json = json;
    }

    public record Scope(@NotNull UUID scopeId, @NotNull UUID modelSpecId, @Size(max=64) String environment,
        JsonNode physicalTarget) {}
    public record Request(@NotEmpty @Size(max=500) List<@Valid @NotNull Scope> scopes) {}

    @PostMapping
    public JsonNode observations(@Valid @RequestBody Request request) throws JsonProcessingException {
        for (var scope : request.scopes()) {
            var target = scope.physicalTarget();
            if (target == null || target.isNull()) {
                if (scope.environment() == null || scope.environment().isBlank()) throw invalidScope();
            } else {
                if (!target.isObject() || target.size() != PHYSICAL_FIELDS.size()
                    || !scope.modelSpecId().toString().equals(target.path("modelSpecId").asText())) throw invalidScope();
                for (var key : PHYSICAL_FIELDS) if (!target.hasNonNull(key) || !target.get(key).isValueNode()) throw invalidScope();
            }
        }
        String binding = "(select jsonb_object_agg(key,value) from jsonb_each(%s) where key in ("
            + BINDING_FIELDS.stream().map(key -> "'" + key + "'").collect(java.util.stream.Collectors.joining(",")) + "))";
        String execution = """
            select e.id,e.task_id,e.task_revision_id,e.effective_config_checksum,
                   r.effective_config_checksum as revision_checksum,
                   r.runtime_snapshot is not null and r.runtime_snapshot_iv is not null as sealed,
                   r.task_snapshot->>'syncMode' as sync_mode,%s as binding,
                   e.status,e.rows_read,e.rows_written,e.rows_failed,e.end_time,
                   coalesce(e.error_message like '%%value too long%%',false) as overflow
              from ingestion_execution e join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
            """.formatted(binding.formatted("r.task_snapshot#>'{destinationConfig,modelTarget}'"));
        String sql = """
            select coalesce(jsonb_agg(jsonb_build_object('scopeId',q."scopeId",'task',to_jsonb(task),
                'latest',to_jsonb(run),'physical',to_jsonb(batch))), '[]'::jsonb)::text
            from jsonb_to_recordset(cast(:scopes as jsonb)) q("scopeId" uuid,"modelSpecId" uuid,environment text,"physicalTarget" jsonb)
            left join lateral (
                select it.id,%1$s as binding from ingestion_task it
                 where lower(it.status)<>'deleted'
                   and it.destination_config#>>'{modelTarget,modelSpecId}'=q."modelSpecId"::text
                   and it.destination_config#>>'{modelTarget,environment}'=q.environment
                 order by it.last_modified_date desc,it.id desc limit 1
            ) task on true
            left join lateral (
                %2$s
                 where r.task_snapshot#>>'{destinationConfig,modelTarget,modelSpecId}'=q."modelSpecId"::text
                   and r.task_snapshot#>>'{destinationConfig,modelTarget,environment}'=q.environment
                 order by e.id desc limit 1
            ) run on true
            left join lateral (
                %2$s
                 where q."physicalTarget" is not null
                   and r.task_snapshot#>'{destinationConfig,modelTarget}' @> q."physicalTarget"
                 order by e.id desc limit 1
            ) batch on true
            """.formatted(binding.formatted("it.destination_config->'modelTarget'"), execution);
        return json.readTree(jdbc.queryForObject(sql, Map.of("scopes",json.valueToTree(request.scopes()).toString()), String.class));
    }

    private static ResponseStatusException invalidScope() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid ODS observation scope");
    }
}
