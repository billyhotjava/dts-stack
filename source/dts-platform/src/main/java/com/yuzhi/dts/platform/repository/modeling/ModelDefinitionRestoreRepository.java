package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelDefinitionRestoreService.Provenance;
import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Records only lineage between two immutable canonical design revisions. */
@Repository
public class ModelDefinitionRestoreRepository {
    private final JdbcTemplate jdbc;
    public ModelDefinitionRestoreRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    @Transactional
    public Provenance append(String tenant, Provenance value) {
        return jdbc.queryForObject("""
            insert into modeling_model_definition_restore
                (tenant_id,model_spec_id,target_revision,target_checksum,source_revision,source_checksum,actor_id,comment_text,created_at)
            values (?,?,?,?,?,?,?,?,?)
            returning model_spec_id,target_revision,target_checksum,source_revision,source_checksum,actor_id,comment_text,created_at
            """,ModelDefinitionRestoreRepository::map,tenant,value.modelSpecId(),value.revision(),value.checksum(),value.sourceRevision(),value.sourceChecksum(),
            value.actorId(),value.comment(),Timestamp.from(value.createdAt()));
    }

    public Optional<Provenance> find(String tenant, UUID id, int revision) {
        return jdbc.query("""
            select model_spec_id,target_revision,target_checksum,source_revision,source_checksum,actor_id,comment_text,created_at
              from modeling_model_definition_restore
             where tenant_id=? and model_spec_id=? and target_revision=?
            """,ModelDefinitionRestoreRepository::map,
            tenant,id,revision).stream().findFirst();
    }

    private static Provenance map(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new Provenance(row.getObject("model_spec_id",UUID.class),row.getInt("target_revision"),
            row.getString("target_checksum"),row.getInt("source_revision"),row.getString("source_checksum"),
            row.getString("actor_id"),row.getString("comment_text"),row.getTimestamp("created_at").toInstant());
    }
}
