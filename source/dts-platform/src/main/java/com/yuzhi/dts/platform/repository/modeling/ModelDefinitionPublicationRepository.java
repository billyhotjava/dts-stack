package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationContract.Action;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationContract.Event;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Only this model-local ledger owns definition publication selection; immutable content stays in ModelSpec revisions. */
@Repository
public class ModelDefinitionPublicationRepository {
    private final JdbcTemplate jdbc;
    public ModelDefinitionPublicationRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record ModelHead(int revision, String checksum, String status) {}

    public Optional<ModelHead> lockModel(String tenant, UUID modelId) {
        return jdbc.query("""
            select revision, current_checksum, status from modeling_model_spec
             where tenant_id = ? and id = ? and contract_version = 2 for update
            """, (rs, n) -> new ModelHead(rs.getInt(1), rs.getString(2), rs.getString(3)), tenant, modelId).stream().findFirst();
    }

    public Optional<Event> latest(String tenant, UUID modelId) {
        return jdbc.query("""
            select * from modeling_model_definition_event
             where tenant_id = ? and model_spec_id = ? order by event_order desc limit 1
            """, (rs, n) -> event(rs), tenant, modelId).stream().findFirst();
    }

    public Optional<Event> findCommand(String tenant, UUID modelId, Action action, String key) {
        return jdbc.query("""
            select * from modeling_model_definition_event
             where tenant_id = ? and model_spec_id = ? and action = ? and idempotency_key = ?
            """, (rs, n) -> event(rs), tenant, modelId, action.name(), key).stream().findFirst();
    }

    public Optional<Event> findPublication(String tenant, UUID modelId, UUID publicationId) {
        return jdbc.query("""
            select * from modeling_model_definition_event
             where tenant_id = ? and model_spec_id = ? and id = ? and action = 'PUBLISH'
            """, (rs, n) -> event(rs), tenant, modelId, publicationId).stream().findFirst();
    }

    public boolean withdrawn(String tenant, UUID modelId, UUID publicationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (select 1 from modeling_model_definition_event
             where tenant_id = ? and model_spec_id = ? and publication_id = ? and action = 'WITHDRAW')
            """, Boolean.class, tenant, modelId, publicationId));
    }

    public record PublishedVersion(Event publication, UUID withdrawalId, java.time.Instant withdrawnAt) {}

    public java.util.List<PublishedVersion> listPublished(String tenant, UUID modelId, Long beforeOrder, int limit) {
        String cursor=beforeOrder==null ? "" : " and publication.event_order < ?";
        var arguments=new java.util.ArrayList<Object>();
        arguments.add(tenant);arguments.add(modelId);
        if (beforeOrder!=null) arguments.add(beforeOrder);
        arguments.add(limit);
        return jdbc.query("""
            select publication.*, withdrawal.id as withdrawal_id, withdrawal.created_at as withdrawn_at
              from modeling_model_definition_event publication
              left join modeling_model_definition_event withdrawal
                on withdrawal.tenant_id=publication.tenant_id and withdrawal.model_spec_id=publication.model_spec_id
               and withdrawal.publication_id=publication.id and withdrawal.action='WITHDRAW'
             where publication.tenant_id=? and publication.model_spec_id=? and publication.action='PUBLISH'
            """+cursor+" order by publication.event_order desc limit ?",(rs,n) -> {
                Timestamp withdrawn=rs.getTimestamp("withdrawn_at");
                return new PublishedVersion(event(rs),rs.getObject("withdrawal_id",UUID.class),withdrawn==null ? null : withdrawn.toInstant());
            },arguments.toArray());
    }

    public Event append(Event event) {
        return jdbc.queryForObject("""
            insert into modeling_model_definition_event (
                id, tenant_id, model_spec_id, model_revision, model_checksum, action, publication_id, head_after_id,
                idempotency_key, request_hash, actor_id, comment_text, created_at
            ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning *
            """, (rs, n) -> event(rs), event.id(), event.tenantId(), event.modelSpecId(), event.revision(), event.checksum(),
            event.action().name(), event.publicationId(), event.headAfterId(), event.idempotencyKey(), event.requestHash(),
            event.actorId(), event.comment(), Timestamp.from(event.createdAt()));
    }

    public void appendInputs(Event publication,
        java.util.List<com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationContract.ModelRef> inputs) {
        jdbc.batchUpdate("""
            insert into modeling_model_definition_input (
                tenant_id, owner_model_id, publication_id, upstream_model_id, upstream_revision, upstream_checksum
            ) values (?, ?, ?, ?, ?, ?)
            """, inputs, 200, (statement, input) -> {
                statement.setString(1,publication.tenantId());statement.setObject(2,publication.modelSpecId());
                statement.setObject(3,publication.id());statement.setObject(4,input.modelSpecId());
                statement.setInt(5,input.revision());statement.setString(6,input.checksum());
            });
    }

    private static Event event(ResultSet rs) throws SQLException {
        return new Event(rs.getLong("event_order"), rs.getObject("id", UUID.class), rs.getString("tenant_id"),
            rs.getObject("model_spec_id", UUID.class), rs.getInt("model_revision"), rs.getString("model_checksum"),
            Action.valueOf(rs.getString("action")), rs.getObject("publication_id", UUID.class),
            rs.getObject("head_after_id", UUID.class), rs.getString("idempotency_key"), rs.getString("request_hash"),
            rs.getString("actor_id"), rs.getString("comment_text"), rs.getTimestamp("created_at").toInstant());
    }
}
