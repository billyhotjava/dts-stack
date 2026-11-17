package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient.Evidence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

/**
 * Metadata-only readiness receipts; no update/delete of canonical ingestion or physical build
 * history.
 */
@Repository
public class OdsIngestionEvidenceRepository {
    private final JdbcTemplate jdbc;

    private final com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient ingestion;

    public OdsIngestionEvidenceRepository(JdbcTemplate jdbc, com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient ingestion) {
        this.jdbc = jdbc;
        this.ingestion = ingestion;
    }

    public record Pending(
            UUID id, String tenant, UUID model, UUID version, Long oid, String fingerprint) {}

    public record Window(UUID cursor, List<Pending> pending) {}

    /** One service batch per tick; skip already receipted targets without a per-target HTTP call. */
    public Window next(UUID after) {
        var scopes = jdbc.query("""
            select t.* from modeling_ods_target t where t.object_id is not null
             and t.data_state in ('WAITING_INGESTION','EXISTING_UNVERIFIED','READY_INGESTED','READY_EMPTY','READY_CONFIRMED')
             and (?::uuid is null or t.id>?::uuid)
             and not exists(select 1 from modeling_ods_generation_fence f
                 where f.tenant_id=t.tenant_id and f.model_spec_id=t.model_spec_id and f.suspended)
             order by t.id limit 100
            """, (row,index) -> OdsCurrentBatchSql.scope(row),after,after);
        if (scopes.isEmpty()) return new Window(null,List.of());
        String observations = ingestion.observations(scopes);
        var pending = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).query("""
            select t.* from modeling_ods_target t where t.id in (:ids)
             and (t.data_state in ('WAITING_INGESTION','EXISTING_UNVERIFIED')
              or (t.data_state in ('READY_INGESTED','READY_EMPTY','READY_CONFIRMED')
               and exists(select 1 from (%s) batch where lower(batch.status)='success'
                 and not exists(select 1 from modeling_ods_ingestion_evidence proof where proof.target_id=t.id
                   and proof.physical_version=t.physical_version and proof.execution_id=batch.id))))
             order by t.id limit 1
            """.formatted(OdsCurrentBatchSql.LATEST),
            java.util.Map.of("ids",scopes.stream().map(com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient.ObservationScope::scopeId).toList(),
                "observations",observations),
            (row,index) -> new Pending(row.getObject("id",UUID.class),row.getString("tenant_id"),
                row.getObject("model_spec_id",UUID.class),row.getObject("physical_version",UUID.class),
                row.getObject("object_id",Long.class),row.getString("schema_fingerprint")));
        return new Window(pending.isEmpty() ? scopes.getLast().scopeId() : pending.getFirst().id(),pending);
    }

    @Transactional
    public boolean record(Pending target, Evidence e, String receiptChecksum) {
        var matches =
                jdbc.queryForList(
                        """
select id from modeling_ods_target where id=? and tenant_id=? and model_spec_id=? and physical_version=? and object_id=?
 and schema_fingerprint=? and data_state in ('WAITING_INGESTION','EXISTING_UNVERIFIED','READY_INGESTED','READY_EMPTY','READY_CONFIRMED')
 and not exists(select 1 from modeling_ods_generation_fence f where f.tenant_id=modeling_ods_target.tenant_id
  and f.model_spec_id=modeling_ods_target.model_spec_id and f.suspended) for update
""",
                        UUID.class,
                        target.id(),
                        target.tenant(),
                        target.model(),
                        target.version(),
                        target.oid(),
                        target.fingerprint());
        if (matches.size() != 1) return false;
        jdbc.update(
                """
insert into modeling_ods_ingestion_evidence(id,target_id,physical_version,object_id,execution_id,task_revision_id,
 effective_checksum,completed_at,rows_written,evidence_checksum) values(?,?,?,?,?,?,?,?,?,?)
 on conflict(target_id,physical_version,execution_id) do nothing
""",
                UUID.randomUUID(),
                target.id(),
                target.version(),
                target.oid(),
                e.executionId(),
                e.revisionId(),
                e.effectiveChecksum(),
                Timestamp.from(e.completedAt()),
                e.rowsWritten(),
                receiptChecksum);
        return jdbc.update(
                        """
update modeling_ods_target set data_state=?,confirmed_by='service:dts-ingestion',confirmed_at=?,updated_at=current_timestamp
 where id=? and physical_version=? and object_id=? and schema_fingerprint=?
""",
                        e.rowsWritten() == 0 ? "READY_EMPTY" : "READY_INGESTED",
                        Timestamp.from(e.completedAt()),
                        target.id(),
                        target.version(),
                        target.oid(),
                        target.fingerprint())
                == 1;
    }
}
