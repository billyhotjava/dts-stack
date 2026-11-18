package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.AirflowClient;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Service-only, read-only quiescence proof. Never pauses tasks or resets source offsets implicitly.
 */
@RestController
@RequestMapping("/api/ingestion/internal/ods-maintenance")
@PreAuthorize(
        "hasAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).SERVICE_DTS_PLATFORM)")
public class OdsMaintenanceResource {
    private final JdbcTemplate jdbc;
    private final AirflowClient airflow;

    public OdsMaintenanceResource(JdbcTemplate jdbc, AirflowClient airflow) {
        this.jdbc = jdbc;
        this.airflow = airflow;
    }

    public record Targets(@NotNull UUID dataSourceId, @jakarta.validation.constraints.NotBlank String schema,
            @jakarta.validation.constraints.NotEmpty @jakarta.validation.constraints.Size(max = 500)
            List<@jakarta.validation.constraints.NotBlank String> tables) {}

    public record TargetUsage(String tableName, String department, long tasks, String version, List<String> taskIds, boolean sourceManaged, String taskName, List<String> columns) {}

    /** Use the same provisioning snapshots that ingestion uses to establish ownership of a landing table. */
    @PostMapping("/source-maintainers")
    public List<TargetUsage> sourceMaintainers(@Valid @RequestBody Targets command) {
        return new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).query("""
                with current_tasks as (
                    select t.id, t.name,t.owner_dept,t.destination_config as dest
                    from ingestion_task t where lower(coalesce(t.status,'')) <> 'deleted'
                ), targets as (
                    select distinct on (t.id,lower(s.ods_table)) t.id,t.name,t.owner_dept,lower(s.ods_table) as identifier,
                           s.schema_fingerprint as version,s.columns_json as columns,true as source_managed
                    from current_tasks t join ingestion_schema_snapshot s on s.task_id=t.id
                    where t.dest->'modelTarget' is null and lower(s.ods_table) in (:tables)
                      and coalesce(t.dest->>'targetDataSourceId',t.dest->>'destinationDataSourceId',t.dest->>'dataSourceId',:source)=:source
                      and lower(coalesce(nullif(s.ods_schema,''),'public'))=:schema
                    order by t.id,lower(s.ods_table),s.snapshot_version desc,s.id desc
                ), writers as (
                    select * from targets union all
                    select t.id,t.name,t.owner_dept,t.dest#>>'{modelTarget,tableName}',t.dest#>>'{modelTarget,physicalVersion}',
                           coalesce(s.columns_json,'[]'::jsonb),false
                      from current_tasks t left join lateral (
                        select columns_json from ingestion_schema_snapshot s where s.task_id=t.id
                          and lower(s.ods_table)=t.dest#>>'{modelTarget,tableName}'
                          and lower(coalesce(nullif(s.ods_schema,''),'public'))=:schema
                        order by s.snapshot_version desc,s.id desc limit 1) s on true
                     where t.dest#>>'{modelTarget,dataSourceId}'=:source and t.dest#>>'{modelTarget,schemaName}'=:schema
                       and t.dest#>>'{modelTarget,tableName}' in (:tables)
                )
                select w.*,array(select c->>'odsName' from jsonb_array_elements(w.columns) c where c->>'odsName' is not null) as mapped
                from writers w order by identifier,id
                """, java.util.Map.of("source", command.dataSourceId().toString(), "schema", command.schema(),
                    "tables", command.tables()), (row, index) -> new TargetUsage(row.getString("identifier"),
                        row.getString("owner_dept"),1,row.getString("version"),List.of(row.getString("id")),
                        row.getBoolean("source_managed"),row.getString("name"),List.of((String[]) row.getArray("mapped").getArray())));
    }

    public record Check(@NotNull UUID modelSpecId) {}

    public record Task(
            Long id,
            String name,
            String sourceType,
            String status,
            boolean scheduled,
            String dagId,
            boolean idle) {}

    public record Proof(boolean quiescent, List<Task> tasks, List<String> blockers) {}

    @PostMapping("/check")
    public Proof check(@Valid @RequestBody Check command) {
        var tasks =
                jdbc.query(
                        """
select t.id,t.name,t.source_type,t.status,t.airflow_enabled,t.airflow_dag_id,
 not exists(select 1 from ingestion_execution e where e.task_id=t.id
  and coalesce(lower(e.status),'') not in ('success','failed','cancelled','canceled','skipped')) as idle
from ingestion_task t where t.destination_config->'modelTarget'->>'modelSpecId'=? order by t.id limit 501
""",
                        (r, n) ->
                                new Task(
                                        r.getObject("id", Long.class),
                                        r.getString("name"),
                                        r.getString("source_type"),
                                        r.getString("status"),
                                        r.getBoolean("airflow_enabled"),
                                        r.getString("airflow_dag_id"),
                                        r.getBoolean("idle")),
                        command.modelSpecId().toString());
        List<String> blockers = new ArrayList<>();
        if (tasks.size() > 500) blockers.add("ODS_WRITER_INSPECTION_LIMIT");
        long scheduled = tasks.stream().filter(Task::scheduled).count();
        if (scheduled > 10) blockers.add("ODS_SCHEDULE_INSPECTION_LIMIT");
        for (var task : tasks) {
            if (!List.of("paused", "draft", "deleted")
                            .contains(String.valueOf(task.status()).toLowerCase())
                    || !task.idle()) blockers.add("ODS_WRITER_NOT_PAUSED");
            if (task.scheduled()
                    && scheduled <= 10
                    && !airflow.isQuiescentForOdsMaintenance(task.dagId()))
                blockers.add("ODS_SCHEDULE_NOT_QUIESCENT");
        }
        // An unbound active task may already hold an Addax job with hidden target credentials.
        // Its target cannot be proved from a model binding, so never assume it writes elsewhere.
        Boolean unknown =
                jdbc.queryForObject(
                        """
select exists(select 1 from ingestion_task t
 where nullif(t.destination_config->'modelTarget'->>'modelSpecId','') is null
   and (lower(t.status)='active' or nullif(t.airflow_dag_id,'') is not null or exists(select 1 from ingestion_execution e where e.task_id=t.id
    and coalesce(lower(e.status),'') not in ('success','failed','cancelled','canceled','skipped'))))
""",
                        Boolean.class);
        if (Boolean.TRUE.equals(unknown)) blockers.add("ODS_UNBOUND_WRITERS_REQUIRE_REVIEW");
        return new Proof(
                blockers.isEmpty(), List.copyOf(tasks), blockers.stream().distinct().toList());
    }
}
