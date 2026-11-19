package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelOdsIngestionObservation;
import com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Bounded read projection over model ledgers and read-only ingestion service observations. */
@Repository
public class ModelProgressObservationRepository {
    public static final int MAX_MODELS = 500;
    public record Root(UUID id, UUID planId, String name, String modelType, String layer,
        int revision, String checksum, String structuralFingerprint, String activeImplementationChecksum) {
        public Root(UUID id, UUID planId, String name, String modelType, String layer,
            int revision, String checksum) {
            this(id, planId, name, modelType, layer, revision, checksum, checksum, null);
        }
        public boolean ods() { return "SOURCE".equals(modelType) && "ODS".equals(layer); }
    }

    public record OdsTargetStatus(boolean suspended, String dataState) {}

    private final NamedParameterJdbcTemplate jdbc;

    private final OdsIngestionEvidenceClient ingestion;

    public ModelProgressObservationRepository(JdbcTemplate jdbc, OdsIngestionEvidenceClient ingestion) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.ingestion = ingestion;
    }

    public Map<UUID, Root> roots(String tenantId, List<UUID> ids) {
        requireWindow(ids);
        if (ids.isEmpty()) return Map.of();
        Map<UUID, Root> result = new LinkedHashMap<>();
        jdbc.query("""
            select s.id, s.plan_id, s.name, s.model_type, s.layer, s.revision, s.current_checksum,
                   r.snapshot_json::text as snapshot_json,
                   i.current_implementation_checksum
              from modeling_model_spec s
              left join modeling_model_spec_revision r
                on r.tenant_id = s.tenant_id and r.model_spec_id = s.id
               and r.revision = s.revision and r.content_checksum = s.current_checksum
               and r.contract_version = 2
              left join modeling_model_implementation i
                on i.tenant_id = s.tenant_id and i.model_spec_id = s.id and i.status = 'ACTIVE'
             where s.tenant_id = :tenant and s.id in (:ids)
               and s.contract_version = 2 and s.import_reset_id is null
            """, Map.of("tenant", tenantId, "ids", ids), r -> {
                String checksum = r.getString("current_checksum");
                String snapshot = r.getString("snapshot_json");
                String fingerprint = snapshot == null || snapshot.isBlank()
                    ? checksum
                    : com.yuzhi.dts.platform.service.modeling.ModelBuildFingerprint.fromSnapshotJson(snapshot);
                var root = new Root(r.getObject("id", UUID.class), r.getObject("plan_id", UUID.class),
                    r.getString("name"), r.getString("model_type"), r.getString("layer"),
                    r.getInt("revision"), checksum, fingerprint, r.getString("current_implementation_checksum"));
                result.put(root.id(), root);
            });
        return Map.copyOf(result);
    }

    public record Deployment(int revision, String checksum, int implementationRevision, String implementationChecksum,
        String structuralFingerprint) {
        public Deployment(int revision, String checksum, int implementationRevision, String implementationChecksum) {
            this(revision, checksum, implementationRevision, implementationChecksum, checksum);
        }
    }

    /** Latest verified physical build per model in this environment, including an older in-service revision. */
    public Map<UUID, Deployment> deployments(String tenant, String environment, String target, List<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<UUID, Deployment> result = new LinkedHashMap<>();
        jdbc.query("""
            select distinct on (e.model_spec_id) e.model_spec_id, e.revision, e.checksum,
                   e.implementation_revision, e.implementation_checksum,
                   rev.snapshot_json::text as snapshot_json
              from modeling_model_release_candidate c
              join modeling_model_release_candidate_entry e on e.tenant_id=c.tenant_id and e.candidate_id=c.id
              join lateral (%s) latest on true
              join modeling_pipeline_run pr on pr.tenant_id=c.tenant_id and pr.id=latest.pipeline_run_id
              join lateral (%s) o on true
              left join modeling_model_spec_revision rev
                on rev.tenant_id=c.tenant_id and rev.model_spec_id=e.model_spec_id
               and rev.revision=e.revision and rev.content_checksum=e.checksum and rev.contract_version=2
             where c.tenant_id=:tenant and c.environment=:environment and c.execution_target_key=:target
               and e.model_spec_id in (:ids) and e.status=c.status
               and c.status not in ('DRAFT','BUILDING','BUILD_FAILED','STALE','CANCELLED','REJECTED','ROLLED_BACK')
             order by e.model_spec_id, pr.created_date desc, o.created_date desc, pr.id desc
            """.formatted(CandidatePublicationEvidenceRepository.INGESTION_RUN_EVIDENCE_SQL,
                CandidatePublicationEvidenceRepository.SCOPED_OBSERVATION_SQL.formatted("")),
            Map.of("tenant", tenant, "environment", environment, "target", target, "ids", ids), row -> {
                String checksum = row.getString("checksum");
                String snapshot = row.getString("snapshot_json");
                String fingerprint = snapshot == null || snapshot.isBlank()
                    ? checksum
                    : com.yuzhi.dts.platform.service.modeling.ModelBuildFingerprint.fromSnapshotJson(snapshot);
                result.put(row.getObject("model_spec_id", UUID.class), new Deployment(row.getInt("revision"),
                    checksum, row.getInt("implementation_revision"), row.getString("implementation_checksum"), fingerprint));
            });
        return result;
    }

    /** Local platform-recorded ODS target state (no remote dts-ingestion calls). */
    public Map<UUID, OdsTargetStatus> odsTargetStatuses(String tenant, String target, List<UUID> ids) {
        requireWindow(ids);
        if (ids.isEmpty()) return Map.of();
        Map<UUID, OdsTargetStatus> result = new LinkedHashMap<>();
        jdbc.query("""
            select s.id,
                   exists(select 1 from modeling_ods_generation_fence f
                            left join modeling_ods_rebuild j on j.id = f.job_id
                           where f.tenant_id = s.tenant_id and f.model_spec_id = s.id
                             and (f.execution_target_key = :target or f.execution_target_key is null)
                             and (f.suspended or j.state = 'ACTIVE')) as suspended,
                   t.data_state
              from modeling_model_spec s
              left join lateral (
                  select ot.data_state from modeling_ods_target ot
                   where ot.tenant_id = s.tenant_id and ot.model_spec_id = s.id
                     and ot.execution_target_key = :target
                   order by ot.updated_at desc, ot.id limit 1
              ) t on true
             where s.tenant_id = :tenant and s.id in (:ids)
               and s.contract_version = 2 and s.model_type = 'SOURCE' and s.layer = 'ODS'
               and s.import_reset_id is null
            """, Map.of("tenant", tenant, "target", target, "ids", ids), row -> {
                result.put(row.getObject("id", UUID.class),
                    new OdsTargetStatus(row.getBoolean("suspended"), row.getString("data_state")));
            });
        return Map.copyOf(result);
    }

    /** One SQL request for every visible ODS in the selected environment. No business-table scans. */
    public Map<UUID, ModelOdsIngestionObservation> observations(String tenantId, String environment, List<UUID> ids) {
        requireWindow(ids);
        if (ids.isEmpty()) return Map.of();
        var scopes = roots(tenantId, ids).values().stream().filter(Root::ods)
            .map(root -> new OdsIngestionEvidenceClient.ObservationScope(root.id(),root.id(),environment,null)).toList();
        if (scopes.isEmpty()) return Map.of();
        String observations = ingestion.observations(scopes);
        String taskPin = pin("task.binding");
        String executionPin = pin("run.binding");
        String sql = """
            select s.id,coalesce(t.identifier,s.name) as table_name,
                   case when run.id is not null and not exists(select 1 from modeling_ods_ingestion_evidence proof
                       where proof.target_id=t.id and proof.physical_version=t.physical_version and proof.object_id=t.object_id
                         and proof.execution_id=run.id and proof.effective_checksum=run.effective_config_checksum)
                     then 'WAITING_INGESTION' else t.data_state end as data_state,
                   coalesce(t.object_id is not null and %1$s,false) as current_structure,
                   exists(select 1 from modeling_ods_generation_fence f
                       where f.tenant_id=s.tenant_id and f.model_spec_id=s.id and f.suspended) as suspended,
                   case when %3$s then run.task_id else task.id end as task_id,
                   coalesce((%2$s) or (%3$s),false) as current_binding,
                   run.id as execution_id,coalesce(%3$s,false) as current_execution,
                   coalesce(run.sealed and run.effective_config_checksum=run.revision_checksum,false) as sealed,
                   run.sync_mode,run.status,run.rows_read,run.rows_written,run.rows_failed,
                   coalesce(run.overflow,false) as overflow,run.end_time
              from modeling_model_spec s
              left join lateral (
                  select ot.* from modeling_ods_target ot
                   where ot.tenant_id=s.tenant_id and ot.model_spec_id=s.id
                   order by exists(select 1 from modeling_model_release_candidate ec
                       where ec.tenant_id=s.tenant_id and ec.plan_id=s.plan_id
                         and ec.environment=:environment and ec.execution_target_key=ot.execution_target_key) desc,
                       ot.updated_at desc,ot.id
                   limit 1
              ) t on true
              left join jsonb_to_recordset(cast(:observations as jsonb)) fact("scopeId" uuid,task jsonb,latest jsonb)
                on fact."scopeId"=s.id
              left join lateral jsonb_to_record(fact.task) task(id bigint,binding jsonb) on true
              left join lateral jsonb_to_record(fact.latest) run(id bigint,task_id bigint,status text,rows_read bigint,
                rows_written bigint,rows_failed bigint,end_time timestamptz,effective_config_checksum text,
                revision_checksum text,sealed boolean,sync_mode text,binding jsonb,overflow boolean) on true
             where s.tenant_id=:tenant and s.id in (:ids) and s.contract_version=2
               and s.model_type='SOURCE' and s.layer='ODS' and s.import_reset_id is null
            """.formatted(candidate(null), taskPin, executionPin);
        Map<UUID, ModelOdsIngestionObservation> result = new LinkedHashMap<>();
        jdbc.query(sql, Map.of("tenant", tenantId, "environment", environment, "ids", ids, "observations", observations), r -> {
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
                join modeling_model_release_candidate_entry e
                  on e.candidate_id=c.id and e.tenant_id=c.tenant_id and e.plan_id=c.plan_id and e.status=c.status
                where c.tenant_id=s.tenant_id and c.plan_id=s.plan_id and c.environment=:environment
                  and c.execution_target_key=t.execution_target_key
                  and e.model_spec_id=s.id
                  and c.status not in ('DRAFT','BUILDING','BUILD_FAILED','STALE','CANCELLED',
                      'REJECTED','ROLLED_BACK') and %s
            """.formatted(CandidatePublicationEvidenceRepository.VERIFIED_ODS_TARGET_SQL) + (binding == null ? ")" : """
                and c.id::text=(%1$s->>'candidateId')
                and %1$s @> jsonb_build_object('modelRevision',e.revision,'modelChecksum',e.checksum,
                    'implementationRevision',e.implementation_revision,'implementationChecksum',e.implementation_checksum))
                """.formatted(binding));
    }

    /** Every physical and design pin, never just a table name or mutable task status. */
    private static String pin(String binding) {
        return "(" + binding + """
             @> jsonb_build_object(
                 'schemaVersion',1,'modelSpecId',s.id::text,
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
