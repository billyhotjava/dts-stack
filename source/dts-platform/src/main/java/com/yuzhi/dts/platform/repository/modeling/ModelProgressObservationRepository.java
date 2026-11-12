package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelOdsIngestionObservation;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Bounded read projection over canonical ledgers; never copies or changes ingestion history. */
@Repository
public class ModelProgressObservationRepository {
    public static final int MAX_MODELS = 500;
    public record Root(UUID id, UUID planId, String name, String modelType, String layer,
        int revision, String checksum) {
        public boolean ods() { return "SOURCE".equals(modelType) && "ODS".equals(layer); }
    }

    private final NamedParameterJdbcTemplate jdbc;

    public ModelProgressObservationRepository(JdbcTemplate jdbc) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    public Map<UUID, Root> roots(String tenantId, List<UUID> ids) {
        requireWindow(ids);
        if (ids.isEmpty()) return Map.of();
        Map<UUID, Root> result = new LinkedHashMap<>();
        jdbc.query("""
            select id,plan_id,name,model_type,layer,revision,current_checksum
              from modeling_model_spec where tenant_id=:tenant and id in (:ids)
                and contract_version=2 and status<>'ARCHIVED' and import_reset_id is null
            """, Map.of("tenant", tenantId, "ids", ids), r -> {
                var root = new Root(r.getObject("id", UUID.class), r.getObject("plan_id", UUID.class),
                    r.getString("name"), r.getString("model_type"), r.getString("layer"),
                    r.getInt("revision"), r.getString("current_checksum"));
                result.put(root.id(), root);
            });
        return Map.copyOf(result);
    }

    /** One SQL request for every visible ODS in the selected environment. No business-table scans. */
    public Map<UUID, ModelOdsIngestionObservation> observations(String tenantId, String environment, List<UUID> ids) {
        requireWindow(ids);
        if (ids.isEmpty()) return Map.of();
        String taskPin = pin("task.binding");
        String executionPin = pin("run.binding");
        String sql = """
            select s.id,coalesce(t.identifier,s.name) as table_name,
                   case when run.id is not null and not exists(select 1 from modeling_ods_ingestion_evidence proof
                       where proof.target_id=t.id and proof.physical_version=t.physical_version and proof.object_id=t.object_id
                         and proof.execution_id=run.id and proof.effective_checksum=run.execution_checksum)
                     then 'WAITING_INGESTION' else t.data_state end as data_state,
                   coalesce(i.model_revision=s.revision and i.model_checksum=s.current_checksum
                       and t.object_id is not null and %1$s,false) as current_structure,
                   exists(select 1 from modeling_ods_generation_fence f
                       where f.tenant_id=s.tenant_id and f.model_spec_id=s.id and f.suspended) as suspended,
                   case when %3$s then run.task_id else task.id end as task_id,
                   coalesce((%2$s) or (%3$s),false) as current_binding,
                   run.id as execution_id,coalesce(%3$s,false) as current_execution,
                   coalesce(run.sealed and run.execution_checksum=run.revision_checksum,false) as sealed,
                   run.sync_mode,run.status,run.rows_read,run.rows_written,run.rows_failed,
                   coalesce(run.error_message like '%%value too long%%',false) as overflow,run.end_time
              from modeling_model_spec s
              left join modeling_model_implementation i
                on i.tenant_id=s.tenant_id and i.model_spec_id=s.id and i.status='ACTIVE'
              left join lateral (
                  select ot.* from modeling_ods_target ot
                   where ot.tenant_id=s.tenant_id and ot.model_spec_id=s.id
                   order by exists(select 1 from modeling_model_release_candidate ec
                       where ec.tenant_id=s.tenant_id and ec.plan_id=s.plan_id
                         and ec.environment=:environment and ec.execution_target_key=ot.execution_target_key) desc,
                       ot.updated_at desc,ot.id
                   limit 1
              ) t on true
              left join lateral (
                  select it.id,it.destination_config->'modelTarget' as binding
                    from ingestion_task it
                   where lower(it.status)<>'deleted'
                     and it.destination_config#>>'{modelTarget,modelSpecId}'=s.id::text
                     and it.destination_config#>>'{modelTarget,environment}'=:environment
                   order by it.last_modified_date desc,it.id desc limit 1
              ) task on true
              left join lateral (
                  select e.id,e.task_id,e.status,e.rows_read,e.rows_written,e.rows_failed,e.error_message,e.end_time,
                         e.effective_config_checksum as execution_checksum,
                         r.effective_config_checksum as revision_checksum,
                         r.runtime_snapshot is not null and r.runtime_snapshot_iv is not null as sealed,
                         r.task_snapshot->>'syncMode' as sync_mode,
                         r.task_snapshot#>'{destinationConfig,modelTarget}' as binding
                    from ingestion_execution e
                    join ingestion_task_revision r on r.id=e.task_revision_id and r.task_id=e.task_id
                   where r.task_snapshot#>>'{destinationConfig,modelTarget,modelSpecId}'=s.id::text
                     and r.task_snapshot#>>'{destinationConfig,modelTarget,environment}'=:environment
                   order by e.id desc limit 1
              ) run on true
             where s.tenant_id=:tenant and s.id in (:ids) and s.contract_version=2
               and s.model_type='SOURCE' and s.layer='ODS' and s.status<>'ARCHIVED' and s.import_reset_id is null
            """.formatted(candidate(null), taskPin, executionPin);
        Map<UUID, ModelOdsIngestionObservation> result = new LinkedHashMap<>();
        jdbc.query(sql, Map.of("tenant", tenantId, "environment", environment, "ids", ids), r -> {
            UUID id = r.getObject("id", UUID.class);
            result.put(id, new ModelOdsIngestionObservation(id, r.getString("table_name"), r.getString("data_state"),
                r.getBoolean("current_structure"), r.getBoolean("suspended"),
                r.getObject("task_id", Long.class), r.getBoolean("current_binding"),
                r.getObject("execution_id", Long.class), r.getBoolean("current_execution"), r.getBoolean("sealed"),
                r.getString("sync_mode"), r.getString("status"), r.getObject("rows_read", Long.class),
                r.getObject("rows_written", Long.class), r.getObject("rows_failed", Long.class),
                r.getBoolean("overflow"), instant(r, "end_time")));
        });
        return Map.copyOf(result);
    }

    private static String candidate(String binding) {
        return """
            exists(select 1 from modeling_model_release_candidate c
                join modeling_model_release_candidate_entry ce
                  on ce.candidate_id=c.id and ce.tenant_id=c.tenant_id and ce.plan_id=c.plan_id
                where c.tenant_id=s.tenant_id and c.plan_id=s.plan_id and c.environment=:environment
                  and c.execution_target_key=t.execution_target_key
                  and ce.model_spec_id=s.id and ce.revision=s.revision and ce.checksum=s.current_checksum
                  and ce.implementation_revision=i.implementation_revision
                  and ce.implementation_checksum=i.current_implementation_checksum
                  and c.status not in ('DRAFT','BUILDING','BUILD_FAILED','STALE','CANCELLED',
                      'REJECTED','ROLLED_BACK','STRUCTURE_FAILED')
            """ + (binding == null ? ")" : " and c.id::text=" + binding + "->>'candidateId')");
    }

    /** Every physical and design pin, never just a table name or mutable task status. */
    private static String pin(String binding) {
        return "(" + binding + """
             @> jsonb_build_object(
                 'schemaVersion',1,'modelSpecId',s.id::text,'modelRevision',s.revision,
                 'modelChecksum',s.current_checksum,'implementationRevision',i.implementation_revision,
                 'implementationChecksum',i.current_implementation_checksum,
                 'environment',cast(:environment as text),'dataSourceId',t.data_source_id::text,
                 'databaseName',t.database_name,'schemaName',t.schema_name,'tableName',t.identifier,
                 'objectId',t.object_id,'physicalVersion',t.physical_version::text)
            """ + " and " + candidate(binding) + ")";
    }

    private static java.time.Instant instant(ResultSet r, String column) throws SQLException {
        var value = r.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static void requireWindow(List<UUID> ids) {
        if (ids.size() > MAX_MODELS) throw new IllegalArgumentException("Model progress window exceeds 500");
    }
}
